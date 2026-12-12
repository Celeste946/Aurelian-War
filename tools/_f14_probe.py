#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""F-14 接入前探测：贴图 alpha、部件分组、翼根铰链位置。

只读，不写任何产物。用于在改动 bake_aircraft.py 之前确认：
  1. 贴图是否含 Blockbench 全透明 padding（需要 fill_transparent）；
  2. 分组名是否会被父节点抢先命中（Lwing 会吞掉 LFlap）；
  3. 翼根铰链的精确 (x, z) —— 后掠动画的旋转中心。
"""

import base64
import importlib.util
import os
import struct
import sys
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)

_spec = importlib.util.spec_from_file_location("bg", os.path.join(HERE, "bake_gltf_assets.py"))
bg = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(bg)

GLTF = os.path.join(ROOT, "src/main/resources/assets/f-14/f-14.gltf")


def decode_png(raw):
    """最小 PNG 解码（只支持 8bit RGBA/RGB，Blockbench 导出即此）。"""
    assert raw[:8] == b"\x89PNG\r\n\x1a\n"
    pos = 8
    w = h = bit = ctype = None
    idat = b""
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
    assert bit == 8, f"仅支持 8bit，实际 {bit}"
    raw_px = zlib.decompress(idat)
    stride = w * ch
    out = bytearray(h * stride)
    prev = bytearray(stride)
    p = 0
    for y in range(h):
        f = raw_px[p]
        p += 1
        line = bytearray(raw_px[p:p + stride])
        p += stride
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

    # ---- 1. 贴图 alpha ----
    img = g["images"][0]
    raw = base64.b64decode(img["uri"].split(",", 1)[1])
    w, h, ch, px = decode_png(raw)
    print(f"[tex] {w}x{h} channels={ch} bytes={len(raw)}")
    if ch == 4:
        zero = sum(1 for i in range(3, len(px), 4) if px[i] == 0)
        semi = sum(1 for i in range(3, len(px), 4) if 0 < px[i] < 255)
        print(f"[tex] alpha=0 {zero}/{w*h} ({zero*100.0/(w*h):.1f}%)  "
              f"0<alpha<255 {semi} ({semi*100.0/(w*h):.1f}%)")
    else:
        print("[tex] 无 alpha 通道（不透明贴图）")

    # ---- 2. 分组（注意 dict 顺序） ----
    def grp(path):
        # 顺序即优先级：flap 必须先于 wing，否则 Lwing 会吞掉 LFlap
        order = [
            ("flapL", ("LFlap",)), ("flapR", ("RFlap",)),
            ("wingL", ("Lwing",)), ("wingR", ("Rwing",)),
            ("rudderL", ("VBLFlap",)), ("rudderR", ("VBRFlap",)),
            ("stabL", ("BLFlap",)), ("stabR", ("BRFlap",)),
            ("gearF", ("FGear",)), ("gearL", ("LGear",)), ("gearR", ("Rgear",)),
            ("doorF", ("FLGearHatch", "FRGearHatch")),
            ("doorL", ("LGearHatch3", "LGearHatch4")),
            ("doorR", ("RGearHatch3", "RGearHatch4")),
        ]
        for part, names in order:
            for n in names:
                if n in path:
                    return part
        return "body"

    groups = bg.walk_meshes(g, grp)
    total = 0
    for name, tris in groups.items():
        pts = [p for t in tris for p, _, _ in t]
        total += len(pts) // 3
        xs = [p[0] for p in pts]
        ys = [p[1] for p in pts]
        zs = [p[2] for p in pts]
        print(f"  {name:9s} tris={len(tris):5d} "
              f"x[{min(xs):7.2f},{max(xs):7.2f}] y[{min(ys):6.2f},{max(ys):6.2f}] "
              f"z[{min(zs):7.2f},{max(zs):7.2f}]")
    print(f"  TOTAL tris={total}")

    # ---- 3. 翼根铰链 ----
    for side in ("wingL", "wingR"):
        tris = groups[side]
        pts = [p for t in tris for p, _, _ in t]
        root_x = min(pts, key=lambda p: abs(p[0]))[0]
        root = [p for p in pts if abs(p[0] - root_x) < 0.35]
        zs = sorted(p[2] for p in root)
        print(f"\n[{side}] root_x={root_x:.3f} n={len(root)} "
              f"LE={zs[0]:.3f} TE={zs[-1]:.3f} chord={zs[-1]-zs[0]:.3f}")
        for frac in (0.20, 0.25, 0.30):
            print(f"   hinge@{frac:.0%} -> z={zs[0] + frac*(zs[-1]-zs[0]):.3f}")

    # ---- 4. 后掠角：前缘随展向的斜率 ----
    for side in ("wingL", "wingR"):
        pts = [p for t in groups[side] for p, _, _ in t]
        axs = sorted({round(abs(p[0]), 2) for p in pts})
        print(f"\n[{side}] |x| 分布: {axs[:6]} ... {axs[-4:]}")
        ring = []
        for lo in (2.6, 4.0, 6.0, 8.0, 9.5, 10.3):
            sub = [p for p in pts if abs(abs(p[0]) - lo) < 0.15]
            if sub:
                ring.append((lo, min(p[2] for p in sub), max(p[2] for p in sub)))
        for lo, le, te in ring:
            print(f"   |x|={lo:5.2f}  LE={le:6.2f}  TE={te:6.2f}")
        if len(ring) >= 2:
            d_le = (ring[-1][1] - ring[0][1]) / (ring[-1][0] - ring[0][0])
            d_te = (ring[-1][2] - ring[0][2]) / (ring[-1][0] - ring[0][0])
            import math
            print(f"   前缘后掠 = {math.degrees(math.atan(d_le)):.2f}°  "
                  f"后缘后掠 = {math.degrees(math.atan(d_te)):.2f}°")


if __name__ == "__main__":
    main()
