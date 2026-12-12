#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""gen_icbm_plume_texture.py —— 洲际导弹尾羽着色器的程序化贴图（零第三方依赖）。

产出两张 256² RGBA PNG：

  icbm_plume.png          自研程序的数据贴图
      R = 低频 fbm（大团结构）      G = 中频可平铺噪声（条纹/侵蚀）
      B = 细频可平铺噪声           A = 不规则软圆盘 alpha（billboard 边界）
  icbm_plume_compat.png   光影兼容路径的颜色贴图
      RGB = 中性灰白（由顶点色决定色相）  A = 同一软圆盘

设计约束：
  1. 兼容路径走 texture.rgb × vertexColor，颜色贴图不能携带数据通道，
     否则会像早期 J-20 尾焰那样出现灰绿色块；
  2. 噪声必须可平铺（fract 采样），用周期 lattice 值噪声；
  3. 写盘后全量解码校验 PNG（IDAT 长度 + 每行 filter=0），防止截断贴图
     导致游戏里整片白模。

运行：python tools/gen_icbm_plume_texture.py
"""
import math
import os
import struct
import zlib
from functools import lru_cache

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
ASSET = os.path.join(ROOT, "src", "main", "resources", "assets",
                     "chinas-heavy-duty-steel-vehicles", "textures", "entity")

N = 256


@lru_cache(maxsize=None)
def hash2(x, y):
    """确定性整数哈希 → [0,1)。"""
    v = (x * 73856093) ^ (y * 19349663)
    v = (v ^ (v >> 13)) * 1274126177 & 0xFFFFFFFF
    return ((v ^ (v >> 16)) & 0xFFFFFFFF) / 0xFFFFFFFF


def vnoise(x, y, period):
    """周期 lattice 值噪声：x/y 以 period 为周期，双线性 + smoothstep 插值。"""
    fx = math.floor(x)
    fy = math.floor(y)
    x0 = fx % period
    y0 = fy % period
    x1 = (x0 + 1) % period
    y1 = (y0 + 1) % period
    tx = x - fx
    ty = y - fy
    tx = tx * tx * (3.0 - 2.0 * tx)
    ty = ty * ty * (3.0 - 2.0 * ty)
    a = hash2(x0, y0)
    b = hash2(x1, y0)
    c = hash2(x0, y1)
    d = hash2(x1, y1)
    return a + (b - a) * tx + (c - a) * ty + (a - b - c + d) * tx * ty


def fbm(x, y, base, octaves):
    total = 0.0
    amp = 0.5
    norm = 0.0
    cells = base
    for _ in range(octaves):
        total += amp * vnoise(x * cells, y * cells, cells)
        norm += amp
        amp *= 0.5
        cells *= 2
    return total / norm


def smoothstep(a, b, x):
    t = max(0.0, min(1.0, (x - a) / (b - a)))
    return t * t * (3.0 - 2.0 * t)


def write_png(path, pixels):
    """pixels: N*N 个 (r,g,b,a) 元组，每通道 0..255。"""
    raw = bytearray()
    for y in range(N):
        raw.append(0)  # filter type 0
        row = pixels[y * N:(y + 1) * N]
        for r, g, b, a in row:
            raw += bytes((r & 255, g & 255, b & 255, a & 255))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", N, N, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
           + chunk(b"IEND", b""))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(png)
    validate_png(path, png)
    return len(png)


def validate_png(path, blob):
    """全量解码防线：CRC + IDAT 解压长度 + 每行 filter=0。"""
    assert blob[:8] == b"\x89PNG\r\n\x1a\n", "PNG magic broken"
    pos = 8
    idat = bytearray()
    width = height = None
    while pos < len(blob):
        length = struct.unpack(">I", blob[pos:pos + 4])[0]
        tag = blob[pos + 4:pos + 8]
        data = blob[pos + 8:pos + 8 + length]
        crc = struct.unpack(">I", blob[pos + 8 + length:pos + 12 + length])[0]
        assert crc == (zlib.crc32(tag + data) & 0xFFFFFFFF), "CRC mismatch in %s" % tag
        if tag == b"IHDR":
            width, height, depth, color, comp, filt, inter = struct.unpack(">IIBBBBB", data)
            assert (width, height, depth, color, inter) == (N, N, 8, 6, 0), "IHDR mismatch"
        if tag == b"IDAT":
            idat += data
        pos += 12 + length
    decoded = zlib.decompress(bytes(idat))
    stride = 1 + 4 * N
    assert len(decoded) == stride * N, "IDAT truncated: %d != %d" % (len(decoded), stride * N)
    for y in range(N):
        assert decoded[y * stride] == 0, "unexpected PNG filter at row %d" % y
    print("[validate] %s  %dx%d RGBA, IDAT %d -> %d bytes OK"
          % (os.path.basename(path), width, height, len(idat), len(decoded)))


def main():
    data_px = []
    compat_px = []
    for y in range(N):
        for x in range(N):
            u = (x + 0.5) / N
            v = (y + 0.5) / N
            cx = u * 2.0 - 1.0
            cy = v * 2.0 - 1.0
            r = math.sqrt(cx * cx + cy * cy)

            large = fbm(u, v, 3, 4)
            medium = fbm(u, v, 7, 3)
            fine = fbm(u, v, 15, 2)

            # 不规则软盘：低频噪声扰动半径，细噪声拉出絮状边缘
            edge_r = 0.62 + (large - 0.5) * 0.30 + (medium - 0.5) * 0.10
            soft = 1.0 - smoothstep(edge_r - 0.14, edge_r + 0.30, r + (fine - 0.5) * 0.06)
            alpha = int(255 * max(0.0, min(1.0, soft)) ** 0.85)

            data_px.append((int(255 * large), int(255 * medium),
                            int(255 * fine), alpha))
            # 兼容路径：中性灰白 + 轻微密度明暗，色相完全交给顶点色
            g = int(255 * (0.78 + 0.22 * large))
            compat_px.append((g, g, min(255, g + 6), alpha))

    p1 = os.path.join(ASSET, "icbm_plume.png")
    p2 = os.path.join(ASSET, "icbm_plume_compat.png")
    s1 = write_png(p1, data_px)
    s2 = write_png(p2, compat_px)
    print("[plume-tex] %dx%d -> %s (%d KB), %s (%d KB)"
          % (N, N, os.path.relpath(p1, ROOT), s1 // 1024,
             os.path.relpath(p2, ROOT), s2 // 1024))


if __name__ == "__main__":
    main()
