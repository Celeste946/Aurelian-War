#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""gen_j20_flame_compat_texture.py —— J-20 尾焰「光影兼容路径」专用贴图。

为什么要单独一张：
  j20_flame.png 是给自研片元用的**数据贴图**（R=软圆盘径向、G=可平铺噪声、
  B=紧核心、A=径向 alpha）。自研着色器只取它的 .g 当湍流源，颜色在片元里
  程序化生成。但光影包启用时会回退到原版 rendertype_entity_translucent_emissive，
  那条管线做的是 texture.rgb × vertexColor —— 于是把「噪声通道」当成颜色采样，
  火焰变成一团灰绿/黄绿（截图症状）。

  所以兼容路径必须有自己的一张**真正的颜色贴图**：白色亮度梯度 + alpha，
  色相交给顶点色（外锥橙红、内核白蓝），加色混合时两层自然叠出白热核心。

UV 约定（与几何一致）：
  u = 周向角 / 2π（必须无接缝 —— 只用可平铺噪声，不引入左右梯度）
  v = 轴向 t（0 = 喷口，1 = 尾端）
"""
import math
import os
import struct
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
OUT = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles",
                   "textures/entity/j20_flame_compat.png")

N = 128
# 轴向亮度：喷口最亮，尾端收尖。指数越大衰减越快（1.5 ≈ 中段仍有 35%）
AXIAL_POW = 1.5
# 兼容路径没有 1/|N·V| 厚度项，整体亮度靠这张贴图的 alpha 兜住
ALPHA_PEAK = 0.92


def hash2(x, y):
    v = (x * 73856093) ^ (y * 19349663)
    v = (v ^ (v >> 13)) * 1274126177 & 0xFFFFFFFF
    return ((v ^ (v >> 16)) & 0xFFFFFFFF) / 0xFFFFFFFF


def vnoise(x, y, period):
    """周期 lattice 值噪声（可平铺，保证 u 方向无接缝）。"""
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
    return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy


def main():
    px = []
    for y in range(N):
        v = (y + 0.5) / N                     # 0 = 喷口, 1 = 尾端
        axial = max(0.0, 1.0 - v) ** AXIAL_POW
        # 喷口白热环：v 极小处再抬一点，模拟喷口砖的温度
        axial += 0.35 * math.exp(-v * 26.0)
        axial = min(1.0, axial)
        for x in range(N):
            u = (x + 0.5) / N
            # 两层可平铺噪声：3 周期粗层打散轮廓 + 7 周期细层做纹理
            n = vnoise(u * 3, v * 3, 3) * 0.6 + vnoise(u * 7, v * 7, 7) * 0.4
            # 湍流只调制亮度，不改变色相（色相来自顶点色）
            lum = axial * (0.72 + 0.28 * n)
            a = ALPHA_PEAK * axial * (0.80 + 0.20 * n)
            # 尾端做软收边，避免锥壳末端出现一圈硬边
            tail = min(1.0, (1.0 - v) / 0.12)
            a *= tail
            g = int(255 * min(1.0, lum))
            px.append((g, g, g, int(255 * min(1.0, a))))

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
    print("[flame-compat-tex] %dx%d -> %s (%d KB)" % (
        N, N, os.path.relpath(OUT, ROOT), os.path.getsize(OUT) // 1024))


if __name__ == "__main__":
    main()
