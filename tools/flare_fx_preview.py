#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""热诱弹特效的离线视觉预览（纯 Python 软件合成，不依赖游戏）。

按 FlareDecoyRenderer / FlareDecoyFx 的同一套配色与衰减公式，把
「三层加色光晕 + 体积烟团 + 火星」合成到一张图里，用于迭代观感：

    python tools/flare_fx_preview.py
    -> tools/flare_fx_preview.png
"""

import math
import os
import random
import struct
import zlib

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)

W, H = 900, 420
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TEX = os.path.join(ROOT, "src", "main", "resources", "assets",
                   "chinas-heavy-duty-steel-vehicles", "textures", "entity")
OUT = artifact_path("previews", "flare_fx_preview.png", subdir="fx")


def read_png(path):
    data = open(path, "rb").read()
    pos, idat, w, h = 8, b"", 0, 0
    while pos < len(data):
        ln = struct.unpack(">I", data[pos:pos + 4])[0]
        tag = data[pos + 4:pos + 8]
        chunk = data[pos + 8:pos + 8 + ln]
        if tag == b"IHDR":
            w, h = struct.unpack(">II", chunk[:8])
        if tag == b"IDAT":
            idat += chunk
        pos += 12 + ln
    raw = zlib.decompress(idat)
    stride = 1 + 4 * w
    px = []
    for y in range(h):
        row = raw[y * stride + 1:(y + 1) * stride]
        for x in range(w):
            px.append(tuple(row[x * 4:x * 4 + 4]))
    return w, h, px


def write_png(path, w, h, px):
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        for x in range(w):
            raw += bytes(px[y * w + x])

    def ch(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    blob = (b"\x89PNG\r\n\x1a\n"
            + ch(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
            + ch(b"IDAT", zlib.compress(bytes(raw), 9))
            + ch(b"IEND", b""))
    open(path, "wb").write(blob)


def smoothstep(a, b, x):
    t = max(0.0, min(1.0, (x - a) / (b - a)))
    return t * t * (3 - 2 * t)


class Canvas:
    def __init__(self, w, h):
        self.w, self.h = w, h
        self.px = [[0.0, 0.0, 0.0] for _ in range(w * h)]

    def add(self, x, y, r, g, b):
        if 0 <= x < self.w and 0 <= y < self.h:
            p = self.px[y * self.w + x]
            p[0] += r
            p[1] += g
            p[2] += b

    def blend(self, x, y, r, g, b, a):
        if 0 <= x < self.w and 0 <= y < self.h:
            p = self.px[y * self.w + x]
            p[0] = p[0] * (1 - a) + r * a
            p[1] = p[1] * (1 - a) + g * a
            p[2] = p[2] * (1 - a) + b * a


def draw_billboard(canvas, tex, cx, cy, size, color, alpha, additive, rot=0.0):
    tw, th, tpx = tex
    x0, y0 = int(cx - size), int(cy - size)
    steps = int(size * 2)
    ca, sa = math.cos(rot), math.sin(rot)
    for iy in range(steps):
        for ix in range(steps):
            u = (ix + 0.5) / steps * 2 - 1
            v = (iy + 0.5) / steps * 2 - 1
            ru = u * ca - v * sa
            rv = u * sa + v * ca
            if abs(ru) >= 1 or abs(rv) >= 1:
                continue
            tx = int((ru * 0.5 + 0.5) * (tw - 1))
            ty = int((rv * 0.5 + 0.5) * (th - 1))
            r, g, b, a = tpx[ty * tw + tx]
            a = a / 255.0 * alpha
            if a <= 0.002:
                continue
            if additive:
                canvas.add(x0 + ix, y0 + iy,
                           r / 255.0 * color[0] * a,
                           g / 255.0 * color[1] * a,
                           b / 255.0 * color[2] * a)
            else:
                canvas.blend(x0 + ix, y0 + iy,
                             r / 255.0 * color[0],
                             g / 255.0 * color[1],
                             b / 255.0 * color[2], a)


def main():
    glow = read_png(os.path.join(TEX, "flare_glow.png"))
    smoke = read_png(os.path.join(TEX, "flare_smoke.png"))
    canvas = Canvas(W, H)
    # 夜空背景
    for y in range(H):
        t = y / (H - 1)
        r = (10 + 10 * (1 - t)) / 255.0
        g = (14 + 16 * (1 - t)) / 255.0
        b = (24 + 26 * (1 - t)) / 255.0
        for x in range(W):
            canvas.px[y * W + x] = [r, g, b]
    rng = random.Random(7)
    for _ in range(90):
        x, y = rng.randrange(W), rng.randrange(H // 2)
        v = rng.uniform(60, 150) / 255.0
        canvas.px[y * W + x] = [v, v, v]

    # 三枚处于不同燃烧阶段的诱饵：新投放 / 中段 / 将熄
    flares = [
        (250, 300, 6, 1.00),
        (450, 235, 62, 0.95),
        (655, 300, 146, 0.70),
    ]
    for (fx, fy, age, scale) in flares:
        life_t = age / 200.0
        ramp = min(1.0, age / 4.0)
        fade = 1.0 - smoothstep(0.82, 1.0, life_t)
        alpha = ramp * fade
        heat = max(0.0, 1.0 - age / 70.0)

        # 烟团：沿投放方向后方铺开，越老越大越淡
        for k in range(9):
            t = k / 9.0
            px = fx - 8 - t * 92 * scale
            py = fy + 8 + t * 26 * scale
            size = (12 + t * 34) * scale
            a = 0.34 * (1 - t) ** 1.4
            draw_billboard(canvas, smoke, px, py, size,
                           (0.72, 0.70, 0.72), a, False,
                           rot=rng.uniform(0, 6.28))
        # 火星
        for _ in range(14):
            ang = rng.uniform(0, 6.28)
            dist = rng.uniform(6, 46) * scale
            sx = fx + math.cos(ang) * dist
            sy = fy + math.sin(ang) * dist * 0.7 + 12
            a = rng.uniform(0.25, 0.85) * alpha
            draw_billboard(canvas, glow, sx, sy, rng.uniform(2.5, 6.0),
                           (1.0, 0.62, 0.25), a, True)
        # 三层光晕（与渲染器同色/同比例）
        draw_billboard(canvas, glow, fx, fy, 34 * scale,
                       (1.00, 0.42, 0.10), 0.50 * alpha, True)
        draw_billboard(canvas, glow, fx, fy, 21 * scale,
                       (1.00, 0.68, 0.26), 0.78 * alpha, True)
        draw_billboard(canvas, glow, fx, fy, 10.5 * scale,
                       (1.00, 0.55 + 0.42 * heat, 0.18 + 0.70 * heat),
                       alpha, True)

    px = []
    for y in range(H):
        for x in range(W):
            r, g, b = canvas.px[y * W + x]
            px.append((min(255, int(r * 255.0)),
                       min(255, int(g * 255.0)),
                       min(255, int(b * 255.0)), 255))
    write_png(OUT, W, H, px)
    print("wrote", OUT)


if __name__ == "__main__":
    main()
