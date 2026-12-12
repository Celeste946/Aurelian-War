#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""render_item_icon.py —— 用烘焙网格离线渲染「物品图标」（RGBA / 透明背景）。

为什么单独一个脚本：
  * `render_model_preview.py` 输出 RGB、深色背景，用于核对模型观感；
  * 物品图标需要 **透明背景 + 抗锯齿 + 小尺寸（32×32）**，而且要让 3 格长的导弹
    斜放在方框里（正视会让它顶满整个图标）。

做法：正交投影 + z-buffer + 最近邻采样 + 1.20.1 实体着色公式，先按 4 倍超采样
渲染再做 alpha 加权降采样，得到边缘干净的 32×32 图标。

用法：
    python tools/render_item_icon.py --mesh .../gbu57_mesh.json --tex .../gbu57.png \
        --out .../textures/item/gbu57.png --size 32 --yaw 32 --pitch 16
"""

import argparse
import json
import math
import os
import struct
import sys
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.join(ROOT, "tools"))

# 1.20.1 Lighting.DEFAULT_LIGHT_0/1
L0 = (0.2, 1.0, -0.7)
L1 = (-0.2, 1.0, 0.7)


def norm3(v):
    ln = math.sqrt(v[0] ** 2 + v[1] ** 2 + v[2] ** 2) or 1.0
    return (v[0] / ln, v[1] / ln, v[2] / ln)


def read_png(path):
    """支持 RGB / RGBA、非隔行、8bit（模型贴图两种都可能出现）。"""
    raw = open(path, "rb").read()
    if raw[:8] != b"\x89PNG\r\n\x1a\n":
        raise RuntimeError("not a PNG")
    pos = 8
    idat = b""
    w = h = ct = None
    while pos < len(raw):
        ln = struct.unpack(">I", raw[pos:pos + 4])[0]
        typ = raw[pos + 4:pos + 8]
        data = raw[pos + 8:pos + 8 + ln]
        pos += 12 + ln
        if typ == b"IHDR":
            w, h, bd, ct, _comp, _filt, inter = struct.unpack(">IIBBBBB", data)
            if bd != 8 or inter != 0:
                raise RuntimeError("仅支持 8-bit 非隔行 PNG")
        elif typ == b"IDAT":
            idat += data
        elif typ == b"IEND":
            break
    data = zlib.decompress(idat)
    bpp = 4 if ct == 6 else 3
    stride = w * bpp
    out = bytearray(w * h * 4)
    prev = bytearray(stride)
    p = 0
    for y in range(h):
        f = data[p]
        p += 1
        line = bytearray(data[p:p + stride])
        p += stride
        for i in range(stride):
            a = line[i - bpp] if i >= bpp else 0
            b = prev[i]
            c = prev[i - bpp] if i >= bpp else 0
            if f == 1:
                line[i] = (line[i] + a) & 255
            elif f == 2:
                line[i] = (line[i] + b) & 255
            elif f == 3:
                line[i] = (line[i] + ((a + b) >> 1)) & 255
            elif f == 4:
                pp = a + b - c
                pa, pb, pc = abs(pp - a), abs(pp - b), abs(pp - c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pr) & 255
        prev = line
        for x in range(w):
            o = (y * w + x) * 4
            s = x * bpp
            out[o] = line[s]
            out[o + 1] = line[s + 1]
            out[o + 2] = line[s + 2]
            out[o + 3] = line[s + 3] if bpp == 4 else 255
    return w, h, out


def write_rgba(path, w, h, px):
    raw = bytearray()
    stride = w * 4
    for y in range(h):
        raw.append(0)
        raw += px[y * stride:(y + 1) * stride]

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
           + chunk(b"IEND", b""))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(png)


def sample(px, tw, th, u, v):
    x = min(tw - 1, max(0, int(u * tw)))
    y = min(th - 1, max(0, int(v * th)))
    o = (y * tw + x) * 4
    return px[o], px[o + 1], px[o + 2], px[o + 3]


def render(tris, tex, tw, th, size, yaw_deg, pitch_deg, gamma=1.0, lift=0.62, ss=4):
    # 顶点集合 → 居中
    pts = [p for tri in tris for p, _, _ in tri]
    cx = sum(p[0] for p in pts) / len(pts)
    cy = sum(p[1] for p in pts) / len(pts)
    cz = sum(p[2] for p in pts) / len(pts)

    yaw = math.radians(yaw_deg)
    pitch = math.radians(pitch_deg)
    cam = (math.cos(pitch) * math.sin(yaw), math.sin(pitch), math.cos(pitch) * math.cos(yaw))
    fwd = (-cam[0], -cam[1], -cam[2])
    right = norm3((fwd[2], 0.0, -fwd[0]))
    up = (fwd[1] * right[2] - fwd[2] * right[1],
          fwd[2] * right[0] - fwd[0] * right[2],
          fwd[0] * right[1] - fwd[1] * right[0])

    def local(p):
        d = (p[0] - cx, p[1] - cy, p[2] - cz)
        return (sum(d[i] * right[i] for i in range(3)),
                sum(d[i] * up[i] for i in range(3)),
                sum(d[i] * fwd[i] for i in range(3)))

    proj = [local(p) for p in pts]
    span_x = max(q[0] for q in proj) - min(q[0] for q in proj)
    span_y = max(q[1] for q in proj) - min(q[1] for q in proj)
    W = H = size * ss
    scale = min(W * 0.86 / max(span_x, 1e-6), H * 0.86 / max(span_y, 1e-6))
    ox = (max(q[0] for q in proj) + min(q[0] for q in proj)) * 0.5
    oy = (max(q[1] for q in proj) + min(q[1] for q in proj)) * 0.5

    pix = bytearray(W * H * 4)  # 全透明
    zbuf = [1e18] * (W * H)

    def project(q):
        return (W * 0.5 + (q[0] - ox) * scale, H * 0.5 - (q[1] - oy) * scale, q[2])

    for tri in tris:
        vs = []
        for p, u, n in tri:
            sx, sy, sz = project(local(p))
            vs.append((sx, sy, sz, u, n))
        (x0, y0, z0, _, _), (x1, y1, z1, _, _), (x2, y2, z2, _, _) = vs
        area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
        if abs(area) < 1e-9:
            continue
        # 面法线（几何）与顶点法线取平均用于着色
        geo = norm3(((y1 - y0) * (z2 - z0) - (z1 - z0) * (y2 - y0),
                     (z1 - z0) * (x2 - x0) - (x1 - x0) * (z2 - z0),
                     (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0)))
        minx = int(max(0, math.floor(min(x0, x1, x2))))
        maxx = int(min(W - 1, math.ceil(max(x0, x1, x2))))
        miny = int(max(0, math.floor(min(y0, y1, y2))))
        maxy = int(min(H - 1, math.ceil(max(y0, y1, y2))))
        for y in range(miny, maxy + 1):
            for x in range(minx, maxx + 1):
                px_, py_ = x + 0.5, y + 0.5
                w0 = ((x1 - px_) * (y2 - py_) - (x2 - px_) * (y1 - py_)) / area
                w1 = ((x2 - px_) * (y0 - py_) - (x0 - px_) * (y2 - py_)) / area
                w2 = 1.0 - w0 - w1
                if w0 < 0 or w1 < 0 or w2 < 0:
                    continue
                z = w0 * z0 + w1 * z1 + w2 * z2
                o = y * W + x
                if z >= zbuf[o]:
                    continue
                u = w0 * tri[0][1][0] + w1 * tri[1][1][0] + w2 * tri[2][1][0]
                v = w0 * tri[0][1][1] + w1 * tri[1][1][1] + w2 * tri[2][1][1]
                r, g, b, a = sample(tex, tw, th, u, v)
                if a < 128:  # cutout：透明像素不写深度
                    continue
                if gamma != 1.0:
                    # 源贴图太暗时（GBU-57 中位亮度只有 28）先做 gamma 提亮，
                    # 否则 32×32 图标只剩一团黑。
                    r = int(255 * (r / 255.0) ** (1.0 / gamma))
                    g = int(255 * (g / 255.0) ** (1.0 / gamma))
                    b = int(255 * (b / 255.0) ** (1.0 / gamma))
                n = norm3((w0 * tri[0][2][0] + w1 * tri[1][2][0] + w2 * tri[2][2][0],
                           w0 * tri[0][2][1] + w1 * tri[1][2][1] + w2 * tri[2][2][1],
                           w0 * tri[0][2][2] + w1 * tri[1][2][2] + w2 * tri[2][2][2]))
                d0 = max(0.0, sum(n[i] * L0[i] for i in range(3)))
                d1 = max(0.0, sum(n[i] * L1[i] for i in range(3)))
                # 图标专用光照：比游戏内实体更亮（实体有 0.4 下限是为了暗部细节，
                # 32×32 的小图标要保证轮廓一眼可辨，所以把暗部抬到 0.62）
                lit = min(1.0, (d0 + d1) * 0.6 + 0.4)
                shade = lift + (1.0 - lift) * lit
                zbuf[o] = z
                pix[o * 4] = min(255, int(r * shade))
                pix[o * 4 + 1] = min(255, int(g * shade))
                pix[o * 4 + 2] = min(255, int(b * shade))
                pix[o * 4 + 3] = 255

    # 超采样 → 目标尺寸（alpha 加权平均，避免边缘发黑）
    out = bytearray(size * size * 4)
    for y in range(size):
        for x in range(size):
            rs = gs = bs = as_ = 0
            for dy in range(ss):
                for dx in range(ss):
                    o = ((y * ss + dy) * W + (x * ss + dx)) * 4
                    a = pix[o + 3]
                    if a == 0:
                        continue
                    rs += pix[o]
                    gs += pix[o + 1]
                    bs += pix[o + 2]
                    as_ += a
            if as_ == 0:
                continue
            n = as_ // 255
            if n == 0:
                continue
            d = (y * size + x) * 4
            out[d] = min(255, rs // n)
            out[d + 1] = min(255, gs // n)
            out[d + 2] = min(255, bs // n)
            out[d + 3] = min(255, as_ // (ss * ss))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mesh", required=True)
    ap.add_argument("--tex", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--size", type=int, default=32)
    ap.add_argument("--yaw", type=float, default=32.0)
    ap.add_argument("--pitch", type=float, default=16.0)
    ap.add_argument("--gamma", type=float, default=1.0,
                    help="贴图提亮 gamma（1=原样，2.2 适合很暗的贴图）")
    ap.add_argument("--lift", type=float, default=0.62,
                    help="暗部下限（0.4≈游戏内实体，0.62 更醒目）")
    a = ap.parse_args()

    doc = json.load(open(a.mesh, encoding="utf-8"))
    tris = []
    for part in doc["parts"]:
        d = part["data"]
        for i in range(0, len(d), 24):
            tris.append(tuple((d[i + k * 8:i + k * 8 + 8]) for k in range(3)))
    norm = []
    for tri in tris:
        norm.append(tuple(((v[0], v[1], v[2]), (v[3], v[4]), (v[5], v[6], v[7])) for v in tri))
    tw, th, tex = read_png(a.tex)
    pix = render(norm, tex, tw, th, a.size, a.yaw, a.pitch, a.gamma, a.lift)
    write_rgba(a.out, a.size, a.size, pix)
    print(f"[icon] {os.path.relpath(a.out, ROOT)}  {a.size}×{a.size}  "
          f"({len(tris)} tris, tex {tw}×{th})")


if __name__ == "__main__":
    main()
