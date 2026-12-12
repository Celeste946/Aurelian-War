#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成热诱弹特效贴图（纯 Python，无 PIL 依赖）。

产物（64×64 RGBA）：
  entity/flare_glow.png   白热核心→透明的径向光晕，R/G/B 全白（色相由顶点色控制）
  entity/flare_smoke.png  柔和噪声烟团，灰度密度 + alpha 径向衰减

运行：python tools/gen_flare_textures.py
"""

import math
import os
import struct
import zlib

N = 64
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TEX = os.path.join(ROOT, "src", "main", "resources", "assets",
                   "chinas-heavy-duty-steel-vehicles", "textures", "entity")


def clamp01(x):
    return max(0.0, min(1.0, x))


def smoothstep(a, b, x):
    t = clamp01((x - a) / (b - a))
    return t * t * (3.0 - 2.0 * t)


def hash2(x, y):
    n = (x * 374761393 + y * 668265263) & 0xFFFFFFFF
    n = (n ^ (n >> 13)) * 1274126177 & 0xFFFFFFFF
    return ((n ^ (n >> 16)) & 0xFFFFFF) / float(0xFFFFFF)


def value_noise(x, y):
    xi, yi = int(math.floor(x)), int(math.floor(y))
    xf, yf = x - xi, y - yi
    u = xf * xf * (3 - 2 * xf)
    v = yf * yf * (3 - 2 * yf)
    a = hash2(xi, yi)
    b = hash2(xi + 1, yi)
    c = hash2(xi, yi + 1)
    d = hash2(xi + 1, yi + 1)
    return (a * (1 - u) + b * u) * (1 - v) + (c * (1 - u) + d * u) * v


def fbm(x, y, octaves=4):
    total = 0.0
    amp = 0.5
    norm = 0.0
    for _ in range(octaves):
        total += value_noise(x, y) * amp
        norm += amp
        x *= 2.03
        y *= 2.01
        amp *= 0.5
    return total / norm


def write_png(path, pixels):
    """pixels: N*N 个 (r,g,b,a) 元组，每通道 0..255。"""
    raw = bytearray()
    for y in range(N):
        raw.append(0)
        row = pixels[y * N:(y + 1) * N]
        for r, g, b, a in row:
            raw += bytes((r & 255, g & 255, b & 255, a & 255))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    blob = (b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", struct.pack(">IIBBBBB", N, N, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
            + chunk(b"IEND", b""))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(blob)
    validate_png(path, blob)
    return len(blob)


def validate_png(path, blob):
    """写后全量解码：CRC + IDAT 长度 + 每行 filter=0（防 IDAT 截断白模）。"""
    assert blob[:8] == b"\x89PNG\r\n\x1a\n"
    pos, idat, width, height = 8, bytearray(), None, None
    while pos < len(blob):
        length = struct.unpack(">I", blob[pos:pos + 4])[0]
        tag = blob[pos + 4:pos + 8]
        data = blob[pos + 8:pos + 8 + length]
        crc = struct.unpack(">I", blob[pos + 8 + length:pos + 12 + length])[0]
        assert crc == (zlib.crc32(tag + data) & 0xFFFFFFFF), "CRC %s" % tag
        if tag == b"IHDR":
            width, height, depth, color, comp, filt, inter = struct.unpack(
                ">IIBBBBB", data)
            assert (width, height, depth, color, inter) == (N, N, 8, 6, 0)
        if tag == b"IDAT":
            idat += data
        pos += 12 + length
    decoded = zlib.decompress(bytes(idat))
    assert len(decoded) == (1 + 4 * N) * N, "IDAT truncated"
    for y in range(N):
        assert decoded[y * (1 + 4 * N)] == 0
    print("[validate] %s  %dx%d RGBA OK (%d bytes)" %
          (os.path.basename(path), width, height, len(blob)))


def gen_glow():
    px = []
    for y in range(N):
        for x in range(N):
            u = (x + 0.5) / N * 2.0 - 1.0
            v = (y + 0.5) / N * 2.0 - 1.0
            r = math.hypot(u, v)
            # 主体：平滑径向衰减；额外叠加一个极小的白热核
            body = clamp01(1.0 - r) ** 2.1
            core = math.exp(-(r * 7.5) ** 2) * 0.75
            a = clamp01(body + core)
            # 四向细芒（让光晕不是纯圆盘，像真实照明弹的星芒）
            star = math.exp(-(min(abs(u), abs(v)) * 16.0) ** 2) \
                * clamp01(1.0 - r) ** 3.0 * 0.22
            a = clamp01(a + star)
            px.append((255, 252, 245, int(a * 255)))
    return write_png(os.path.join(TEX, "flare_glow.png"), px)


def gen_smoke():
    px = []
    for y in range(N):
        for x in range(N):
            u = (x + 0.5) / N * 2.0 - 1.0
            v = (y + 0.5) / N * 2.0 - 1.0
            r = math.hypot(u, v)
            if r >= 1.0:
                px.append((0, 0, 0, 0))
                continue
            # 三层噪声：大团块 + 细节 + 细碎边缘
            n = (0.62 * fbm(u * 2.4 + 7.1, v * 2.4 + 3.7, 4)
                 + 0.38 * fbm(u * 6.0 + 1.3, v * 6.0 + 9.2, 3))
            falloff = clamp01(1.0 - r) ** 1.5
            edge = smoothstep(0.0, 0.18, 1.0 - r)
            a = clamp01(falloff * (0.40 + 0.60 * n) * edge)
            g = int(150 + 85 * n)
            px.append((g, g, g, int(a * 255)))
    return write_png(os.path.join(TEX, "flare_smoke.png"), px)


if __name__ == "__main__":
    os.makedirs(TEX, exist_ok=True)
    print("glow  bytes:", gen_glow())
    print("smoke bytes:", gen_smoke())
