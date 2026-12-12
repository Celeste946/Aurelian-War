#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""座舱特写渲染：验证半透明玻璃 + 不透明框架。

与 render_model_preview.py 的区别只有两点：
  1. **alpha 混合**：先画不透明（alpha≥250），再按深度从远到近画半透明；
  2. **只渲染包围球内的三角形**并按该球自动定取景 —— 座舱盖在整机里只占几像素，
     整机预览根本看不出「有没有洞」。

用法：
    python tools/f14_cockpit_closeup.py --mesh .../f14_mesh.json --tex .../f14.png \
        --out tools/preview/f14_cockpit.png --center 0,2.0,-3.0 --radius 2.2
"""

import argparse
import json
import math
import struct
import sys
import zlib


def read_png(path):
    data = open(path, "rb").read()
    pos, idat, w, h, ct = 8, b"", 0, 0, 6
    while pos < len(data):
        ln, tag = struct.unpack(">I4s", data[pos:pos + 8])
        pos += 8
        chunk = data[pos:pos + ln]
        pos += ln + 4
        if tag == b"IHDR":
            w, h, _d, ct = struct.unpack(">IIBB", chunk[:10])
        elif tag == b"IDAT":
            idat += chunk
        elif tag == b"IEND":
            break
    raw = zlib.decompress(idat)
    bpp = {0: 1, 2: 3, 4: 2, 6: 4}[ct]
    stride = w * bpp
    prev = bytearray(stride)
    out = bytearray(w * h * 4)
    off = 0

    def paeth(a, b, c):
        p = a + b - c
        pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
        return a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)

    for y in range(h):
        f = raw[off]
        off += 1
        line = bytearray(raw[off:off + stride])
        off += stride
        for i in range(stride):
            a = line[i - bpp] if i >= bpp else 0
            b = prev[i]
            c = prev[i - bpp] if i >= bpp else 0
            if f == 1:
                line[i] = (line[i] + a) & 255
            elif f == 2:
                line[i] = (line[i] + b) & 255
            elif f == 3:
                line[i] = (line[i] + (a + b) // 2) & 255
            elif f == 4:
                line[i] = (line[i] + paeth(a, b, c)) & 255
        for x in range(w):
            s = x * bpp
            d = (y * w + x) * 4
            if bpp == 4:
                out[d] = line[s]
                out[d + 1] = line[s + 1]
                out[d + 2] = line[s + 2]
                out[d + 3] = line[s + 3]
            else:
                out[d] = line[s]
                out[d + 1] = line[s + 1] if bpp >= 3 else line[s]
                out[d + 2] = line[s + 2] if bpp >= 3 else line[s]
                out[d + 3] = 255
        prev = line
    return w, h, out


def write_png(path, w, h, rgb):
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        raw += rgb[y * w * 3:(y + 1) * w * 3]

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(bytes(raw), 6))
           + chunk(b"IEND", b""))
    open(path, "wb").write(png)


def norm(v):
    l = math.sqrt(sum(c * c for c in v)) or 1.0
    return (v[0] / l, v[1] / l, v[2] / l)


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


# 玻璃部件名：只有它做背面剔除（游戏里玻璃走 entityTranslucentCull，机身走 NoCull）。
GLASS_PART = "canopyGlass"

# ---- 玻璃菲涅尔参数（必须与 F14Renderer 的常量一致）----
# 2026-11-13「脏灰罩子」修复：菲涅尔 180→70、正视 38→28、高光 46→60，
# 反射色 k 项与 sky 压暗 —— 与 F14Renderer.glassArgb 同一条公式。
GLASS_CLEAR_ALPHA = 28.0
GLASS_FRESNEL_ALPHA = 70.0
GLASS_SPEC_ALPHA = 60.0
GLASS_LIGHT = None      # 在 main() 里归一化后填


def glass_shade(col, nrm, p, eye):
    """把玻璃 texel 颜色按「逐顶点菲涅尔」调制 —— 与游戏内 F14Renderer.glassArgb 同一条公式。

    贴图只提供中性底色（alpha 240），真实的透过率/反光由这里算：
      正视（|N·V|≈1）→ alpha ≈ 24（几乎全透）；掠射（|N·V|≈0）→ alpha ≈ 214（强反射）。
    2026-11-13 起游戏内改成逐顶点插值（F14Renderer.GLASS_FLAT_SHADING=false），
    预览同样对玻璃三角形的三个顶点分别求值、再按重心坐标插值。
    """
    v = (eye[0] - p[0], eye[1] - p[1], eye[2] - p[2])
    vl = math.sqrt(sum(c * c for c in v)) or 1.0
    ndv = abs(dot(nrm, v)) / vl
    f = max(0.0, 1.0 - min(1.0, ndv)) ** 3
    # 反射方向 R = V − 2(V·N)N（V 为相机→顶点方向，即入射方向）
    r = (-v[0] / vl, -v[1] / vl, -v[2] / vl)
    dn = dot(r, nrm)
    rr = (r[0] - 2 * dn * nrm[0], r[1] - 2 * dn * nrm[1], r[2] - 2 * dn * nrm[2])
    spec = max(0.0, dot(rr, GLASS_LIGHT)) ** 16
    k = min(1.0, f + 0.75 * spec)
    sky = 0.66 + 0.22 * max(0.0, min(1.0, nrm[1] * 0.5 + 0.5))
    a_vertex = min(240.0, GLASS_CLEAR_ALPHA + GLASS_FRESNEL_ALPHA * f + GLASS_SPEC_ALPHA * spec)
    scale = a_vertex / 255.0
    return (col[0] * (0.55 + 0.30 * k) * sky,
            col[1] * (0.62 + 0.26 * k) * sky,
            col[2] * (0.68 + 0.20 * k) * sky,
            col[3] * scale)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mesh", required=True)
    ap.add_argument("--tex", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--center", default="0,2.0,-3.0")
    ap.add_argument("--radius", type=float, default=2.2)
    ap.add_argument("--eye", default="0.75,0.55,-0.75", help="相机方向（从中心指向相机）")
    ap.add_argument("--size", type=int, default=760)
    ap.add_argument("--bg", default="26", help="合成背景灰度（0-255）。"
                   "复现实机「亮背景下的脏灰罩子」用 26 之外的亮色，如 200")
    ap.add_argument("--parts", default="", help="只渲染指定部件（逗号分隔），诊断用")
    a = ap.parse_args()
    only = {p for p in a.parts.split(",") if p}

    mesh = json.load(open(a.mesh, encoding="utf-8"))
    global GLASS_LIGHT
    GLASS_LIGHT = norm((0.30, 0.92, -0.25))
    tw, th, tex = read_png(a.tex)
    cx, cy, cz = (float(x) for x in a.center.split(","))

    eye_dir = norm(tuple(float(x) for x in a.eye.split(",")))
    target = (cx, cy, cz)
    eye = tuple(target[i] + eye_dir[i] * 12.0 for i in range(3))
    fwd = norm(tuple(target[i] - eye[i] for i in range(3)))
    up_world = (0.0, 1.0, 0.0)
    right = norm(cross(fwd, up_world))
    up = cross(right, fwd)

    S = a.size
    scale = (S * 0.46) / a.radius
    zbuf = [1e9] * (S * S)   # 存最近距离（vz 越小越近）
    rgba = bytearray(S * S * 4)      # 预乘前：直接存 r,g,b,a

    def project(p):
        d = (p[0] - eye[0], p[1] - eye[1], p[2] - eye[2])
        vx, vy, vz = dot(d, right), dot(d, up), dot(d, fwd)
        sx = S * 0.5 + vx * scale
        sy = S * 0.5 - vy * scale
        return sx, sy, vz

    tris = []
    for part in mesh["parts"]:
        if only and part["name"] not in only:
            continue
        d = part["data"]
        n = part["tris"]
        for t in range(n):
            vs = []
            for v in range(3):
                o = t * 24 + v * 8
                vs.append(((d[o], d[o + 1], d[o + 2]), (d[o + 3], d[o + 4]),
                           (d[o + 5], d[o + 6], d[o + 7])))
            # 包围球粗筛
            mx = sum(v[0][0] for v in vs) / 3.0
            my = sum(v[0][1] for v in vs) / 3.0
            mz = sum(v[0][2] for v in vs) / 3.0
            if (mx - cx) ** 2 + (my - cy) ** 2 + (mz - cz) ** 2 > (a.radius * 1.6) ** 2:
                continue
            tris.append((part["name"], vs))

    def shade_and_sample(uv, nrm):
        u = uv[0] % 1.0
        v = uv[1] % 1.0
        tx = min(tw - 1, max(0, int(u * tw)))
        ty = min(th - 1, max(0, int(v * th)))
        i = (ty * tw + tx) * 4
        r, g, b, al = tex[i], tex[i + 1], tex[i + 2], tex[i + 3]
        # 1.20.1 实体光照近似（与 render_model_preview 同一套）
        L0 = norm((0.2, 1.0, -0.7))
        L1 = norm((-0.2, 1.0, 0.7))
        # 与 1.20.1 的 minecraft_mix_light 完全一致：max(0, n·L)，背面只剩 0.4 底光。
        # ⛔ 不要用 abs()：那会让背光面比游戏里亮一倍，"预览清楚、游戏发黑"的头号假象。
        k = min(1.0, (max(0.0, dot(nrm, L0)) + max(0.0, dot(nrm, L1))) * 0.6 + 0.4)
        return (r * k, g * k, b * k, al)

    def blend(idx, col):
        al = col[3] / 255.0
        if al <= 0.004:
            return
        o = idx * 4
        dr, dg, db, da = rgba[o], rgba[o + 1], rgba[o + 2], rgba[o + 3]
        out_a = al + da / 255.0 * (1 - al)
        if out_a <= 1e-6:
            return
        rgba[o] = int((col[0] * al + dr * (da / 255.0) * (1 - al)) / out_a)
        rgba[o + 1] = int((col[1] * al + dg * (da / 255.0) * (1 - al)) / out_a)
        rgba[o + 2] = int((col[2] * al + db * (da / 255.0) * (1 - al)) / out_a)
        rgba[o + 3] = int(out_a * 255)

    def draw(tri, opaque):
        vs = tri[1]
        pts = [project(v[0]) for v in vs]
        (x0, y0, z0), (x1, y1, z1), (x2, y2, z2) = pts
        minx = max(0, int(min(x0, x1, x2)))
        maxx = min(S - 1, int(max(x0, x1, x2)) + 1)
        miny = max(0, int(min(y0, y1, y2)))
        maxy = min(S - 1, int(max(y0, y1, y2)) + 1)
        den = (y1 - y2) * (x0 - x2) + (x2 - x1) * (y0 - y2)
        if abs(den) < 1e-9:
            return
        # 面法线（世界空间，用于着色）
        p0, p1, p2 = vs[0][0], vs[1][0], vs[2][0]
        nrm = norm(cross((p1[0] - p0[0], p1[1] - p0[1], p1[2] - p0[2]),
                         (p2[0] - p0[0], p2[1] - p0[1], p2[2] - p0[2])))
        # 背面剔除：**只对玻璃**（游戏里玻璃走 entityTranslucentCull，机身走
        # entityCutoutNoCull）。座舱盖是双层壳，不剔除会前后壳同深度打架 ⇒
        # 预览里一片麻点，而游戏里根本没有这个问题。
        if tri[0] == GLASS_PART:
            cx = (p0[0] + p1[0] + p2[0]) / 3.0
            cy = (p0[1] + p1[1] + p2[1]) / 3.0
            cz = (p0[2] + p1[2] + p2[2]) / 3.0
            if dot(nrm, (eye[0] - cx, eye[1] - cy, eye[2] - cz)) <= 0.0:
                return
        # 玻璃：逐顶点求值，再在三角形内部按重心坐标插值
        # （与游戏内 drawShaded 的顶点属性插值一致；面法线只用于背面剔除）。
        vcols = None
        if not opaque and tri[0] == GLASS_PART:
            vcols = []
            for p, uv, vn in vs:
                vcols.append(glass_shade(shade_and_sample(uv, vn), vn, p, eye))
        for py in range(miny, maxy + 1):
            for px in range(minx, maxx + 1):
                qx, qy = px + 0.5, py + 0.5
                w1 = ((y1 - y2) * (qx - x2) + (x2 - x1) * (qy - y2)) / den
                w2 = ((y2 - y0) * (qx - x2) + (x0 - x2) * (qy - y2)) / den
                w3 = 1.0 - w1 - w2
                if w1 < 0 or w2 < 0 or w3 < 0:
                    continue
                z = w1 * z0 + w2 * z1 + w3 * z2
                idx = py * S + px
                if opaque:
                    if z >= zbuf[idx]:
                        continue
                    uv = tuple(w1 * vs[0][1][i] + w2 * vs[1][1][i] + w3 * vs[2][1][i]
                               for i in range(2))
                    col = shade_and_sample(uv, nrm)
                    if col[3] < 250:
                        continue        # 半透明走第二遍
                    zbuf[idx] = z
                    o = idx * 4
                    rgba[o], rgba[o + 1], rgba[o + 2], rgba[o + 3] = (
                        int(col[0]), int(col[1]), int(col[2]), 255)
                else:
                    if z > zbuf[idx] + 1e-4:
                        continue        # 比最近的不透明面更远 ⇒ 被挡住
                    if vcols is not None:
                        col = tuple(w1 * vcols[0][i] + w2 * vcols[1][i]
                                    + w3 * vcols[2][i] for i in range(4))
                    else:
                        uv = tuple(w1 * vs[0][1][i] + w2 * vs[1][1][i] + w3 * vs[2][1][i]
                                   for i in range(2))
                        col = shade_and_sample(uv, nrm)
                        if col[3] >= 250:
                            continue
                    blend(idx, col)

    for tri in tris:
        draw(tri, True)
    # 半透明按平均深度从远到近
    trans = []
    for tri in tris:
        vs = tri[1]
        mz = sum(project(v[0])[2] for v in vs) / 3.0
        trans.append((mz, tri))
    trans.sort(key=lambda t: t[0])
    for _z, tri in trans:
        draw(tri, False)

    out_rgb = bytearray(S * S * 3)
    bg = int(a.bg)
    for i in range(S * S):
        o = i * 4
        a_ = rgba[o + 3] / 255.0
        out_rgb[i * 3] = int(rgba[o] * a_ + bg * (1 - a_))
        out_rgb[i * 3 + 1] = int(rgba[o + 1] * a_ + bg * (1 - a_))
        out_rgb[i * 3 + 2] = int(rgba[o + 2] * a_ + bg * (1 - a_))
    write_png(a.out, S, S, out_rgb)
    print(f"[cockpit] {a.out}  {S}x{S}  tris={len(tris)}  "
          f"center=({cx},{cy},{cz}) r={a.radius}")


if __name__ == "__main__":
    main()
