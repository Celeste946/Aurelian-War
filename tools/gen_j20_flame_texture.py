#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""gen_j20_flame_texture.py —— J-20 尾焰着色器的 128² 程序化贴图。

通道分工（j20_flame.fsh 消费）：
  R  软圆盘径向衰减（^1.5）—— 光影兼容路径的基色形态
  G  可平铺双层值噪声 —— 自研片元的湍流源
  B  紧核心径向（^3）—— 亮核参考
  A  径向 alpha（smoothstep）—— 兼容路径的软边
"""
import math
import os
import struct
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
OUT = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles",
                   "textures/entity/j20_flame.png")

N = 128


def hash2(x, y):
    v = (x * 73856093) ^ (y * 19349663)
    v = (v ^ (v >> 13)) * 1274126177 & 0xFFFFFFFF
    return ((v ^ (v >> 16)) & 0xFFFFFFFF) / 0xFFFFFFFF


def vnoise(x, y, period):
    """周期 lattice 值噪声（可平铺）。"""
    x0 = int(math.floor(x)) % period
    y0 = int(math.floor(y)) % period
    x1 = (x0 + 1) % period
    y1 = (y0 + 1) % period
    fx = x - math.floor(x)
    fy = y - math.floor(y)
    fx = fx * fx * (3 - 2 * fx)
    fy = fy * fy * (3 - 2 * fy)
    a = hash2(x0, y0)
    b = hash2(x1, y0)
    c = hash2(x0, y1)
    d = hash2(x1, y1)
    return a + (b - a) * fx + (c - a) * fy + (a - b - c + d) * fx * fy


def smoothstep(e0, e1, x):
    t = max(0.0, min(1.0, (x - e0) / (e1 - e0)))
    return t * t * (3 - 2 * t)


def main():
    px = []
    for y in range(N):
        for x in range(N):
            u = (x + 0.5) / N * 2 - 1
            v = (y + 0.5) / N * 2 - 1
            r = math.sqrt(u * u + v * v)
            disc = max(0.0, 1.0 - r)
            R = int(255 * (disc ** 1.5))
            B = int(255 * (disc ** 3))
            A = int(255 * smoothstep(1.0, 0.25, r))
            # 两层可平铺噪声：4 周期粗层 + 9 周期细层
            n1 = vnoise(x / N * 4, y / N * 4, 4)
            n2 = vnoise(x / N * 9, y / N * 9, 9)
            G = int(255 * min(1.0, n1 * 0.65 + n2 * 0.35))
            px.append((R, G, B, A))

    raw = bytearray()
    for y in range(N):
        raw.append(0)
        for x in range(N):
            r, g, b, a = px[y * N + x]
            raw += bytes((r & 255, g & 255, b & 255, a & 255))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", N, N, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
           + chunk(b"IEND", b""))
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "wb") as f:
        f.write(png)
    print("[flame-tex] %dx%d -> %s (%d KB)" % (N, N, os.path.relpath(OUT, ROOT),
                                               os.path.getsize(OUT) // 1024))


if __name__ == "__main__":
    main()
