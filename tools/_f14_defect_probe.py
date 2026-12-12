#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""F-14 缺陷诊断：座舱盖 / 轮子的 UV 落点与源贴图颜色。

只读，不改产物。回答三个问题：
  1. canopy（cokpit）的 UV 落在贴图的哪块区域、那些像素是什么颜色
     —— 决定「玻璃」能否用「按亮度降 alpha」的方式识别，而不是把 UV 塌缩成单色板；
  2. gearF / gearL / gearR 的轮子部分（FwheelL / wheelL / wheelR）UV 落点与颜色
     —— 查「轮子纹理不对」是 UV 落到 padding 被回填，还是本来就该是深色；
  3. 统计每个部件有多少 UV 落在全透明 padding 上（回填会改变原色）。
"""

import base64
import importlib.util
import math
import os
import struct
import sys
import zlib
from collections import Counter

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)

_spec = importlib.util.spec_from_file_location("bg", os.path.join(HERE, "bake_gltf_assets.py"))
bg = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(bg)

GLTF = os.path.join(ROOT, "src/main/resources/assets/f-14/f-14.gltf")


def decode_png(raw):
    assert raw[:8] == b"\x89PNG\r\n\x1a\n"
    pos, idat = 8, b""
    w = h = bit = ctype = None
    while pos < len(raw):
        ln = struct.unpack(">I", raw[pos:pos + 4])[0]
        tag = raw[pos + 4:pos + 8]
        data = raw[pos + 8:pos + 8 + ln]
        if tag == b"IHDR":
            w, h, bit, ctype = struct.unpack(">IIBB", data[:10])
        elif tag == b"IDAT":
            idat += data
        elif tag == b"IEND":
            break
        pos += 12 + ln
    ch = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[ctype]
    rawpx = zlib.decompress(idat)
    stride = w * ch
    out = bytearray(h * stride)
    prev = bytearray(stride)
    p = 0
    for y in range(h):
        f = rawpx[p]; p += 1
        line = bytearray(rawpx[p:p + stride]); p += stride
        for i in range(stride):
            a = line[i - ch] if i >= ch else 0
            b = prev[i]
            c = prev[i - ch] if i >= ch else 0
            if f == 1:
                line[i] = (line[i] + a) & 255
            elif f == 2:
                line[i] = (line[i] + b) & 255
            elif f == 3:
                line[i] = (line[i] + (a + b) // 2) & 255
            elif f == 4:
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pr) & 255
        out[y * stride:(y + 1) * stride] = line
        prev = line
    return w, h, ch, out


def main():
    g, bins = bg.load_gltf(GLTF)
    g["_bins"] = bins
    img = g["images"][0]
    raw = base64.b64decode(img["uri"].split(",", 1)[1])
    w, h, ch, px = decode_png(raw)
    print(f"[tex] {w}x{h} ch={ch}")

    # 按路径最后两级分组，便于定位部件
    def grp(path):
        return ">".join(path[1:]) if len(path) > 1 else path[0]

    groups = bg.walk_meshes(g, grp)

    def sample(u, v):
        """UV → 像素（glTF 约定：v 向下，与 PNG 行序一致）。"""
        x = min(w - 1, max(0, int(u * w)))
        y = min(h - 1, max(0, int(v * h)))
        i = (y * w + x) * ch
        a = px[i + 3] if ch == 4 else 255
        return (px[i], px[i + 1], px[i + 2], a)

    targets = ("cokpit", "FwheelL", "wheelL", "wheelR", "FGear", "LGear", "Rgear")
    print("\n=== 部件 UV 统计（采样 = 每三角形 3 个顶点 UV）===")
    for key in sorted(groups):
        if not any(t in key for t in targets):
            continue
        tris = groups[key]
        cols = Counter()
        zero = 0
        total = 0
        us, vs = [], []
        for tri in tris:
            for _p, uv, _n in tri:
                r, gg, b, a = sample(uv[0], uv[1])
                us.append(uv[0]); vs.append(uv[1])
                total += 1
                if a < 8:
                    zero += 1
                else:
                    # 量化到 16 级，便于聚色
                    cols[(r // 32, gg // 32, b // 32)] += 1
        top = ", ".join(
            f"#{r*32:02x}{gg*32:02x}{b*32:02x}×{n}" for (r, gg, b), n in cols.most_common(4))
        print(f"\n[{key}] tris={len(tris)} verts={total} padding={zero} ({zero*100.0/max(total,1):.0f}%)")
        if us:
            print(f"   UV 范围 u[{min(us):.3f},{max(us):.3f}] v[{min(vs):.3f},{max(vs):.3f}]")
        print(f"   主色: {top}")

    # ---- 座舱盖：按亮度分桶，看是否存在「浅色玻璃 vs 深色框架」的双峰 ----
    print("\n=== cokpit 亮度分布（用于区分玻璃 / 框架）===")
    tris = groups.get("main>bone5>cokpit", [])
    if not tris:
        for k in groups:
            if "cokpit" in k and "bone13" not in k:
                tris = groups[k]
                print(f"   (使用 key={k})")
                break
    buckets = Counter()
    samples = []
    for tri in tris:
        for _p, uv, _n in tri:
            r, gg, b, a = sample(uv[0], uv[1])
            lum = int(0.2126 * r + 0.7152 * gg + 0.0722 * b)
            buckets[lum // 16] += 1
            samples.append((uv[0], uv[1], r, gg, b, a, lum))
    for k in sorted(buckets):
        print(f"  亮度 {k*16:3d}-{k*16+15:3d}: {buckets[k]:4d}  {'#' * min(60, buckets[k] // 2)}")
    samples.sort(key=lambda s: s[6])
    print("  最暗 3 个:", [(round(s[0], 3), round(s[1], 3), s[2:6]) for s in samples[:3]])
    print("  最亮 3 个:", [(round(s[0], 3), round(s[1], 3), s[2:6]) for s in samples[-3:]])


if __name__ == "__main__":
    main()
