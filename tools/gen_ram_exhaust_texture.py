#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""gen_ram_exhaust_texture.py —— RAM-RIM116A 尾焰图集（纯 Python，无第三方依赖）。

产物
----
``textures/entity/ram_exhaust.png``
    4 列 × 2 行 = 8 帧，每格 128×128，内容 120×120（四周内缩 4 px）。
    每格内是**一条完整的射流剖面**：t=0（顶部）为喷口根部，白热；t=1（底部）
    为焰梢，收细并熄火。片元只做「分格采样 + 相邻帧交叉淡化」，所以贴图必须
    自带全部形态学（核心亮度、湍流瓣、暗缝、马赫钻石），不能靠着色器现算。

``tools/out/ram_exhaust_preview.png``
    离线侧视预览：把图集按着色器的采样公式合成到尾焰几何上，再叠一层弹体
    剪影，用来在不开游戏的前提下判断「尺寸是否压住弹体 / 近场是否过曝」。

运行：``python tools/gen_ram_exhaust_texture.py``
"""

import math
import os
import struct
import zlib

# ------------------------------------------------------------------ 图集规格

COLS = 4
ROWS = 2
CELL = 128
PAD = 4
CONTENT = CELL - PAD * 2
FRAMES = COLS * ROWS

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
TEX_DIR = os.path.join(ROOT, "src", "main", "resources", "assets",
                       "chinas-heavy-duty-steel-vehicles", "textures", "entity")
OUT_TEX = os.path.join(TEX_DIR, "ram_exhaust.png")
OUT_PREVIEW = os.path.join(HERE, "out", "ram_exhaust_preview.png")
ATLAS_W = COLS * CELL
ATLAS_H = ROWS * CELL


def clamp01(x):
    return 0.0 if x < 0.0 else (1.0 if x > 1.0 else x)


def smoothstep(a, b, x):
    t = clamp01((x - a) / (b - a))
    return t * t * (3.0 - 2.0 * t)


def mix(a, b, k):
    return a + (b - a) * k


def hash2(x, y):
    n = (x * 374761393 + y * 668265263) & 0xFFFFFFFF
    n = (n ^ (n >> 13)) * 1274126177 & 0xFFFFFFFF
    return ((n ^ (n >> 16)) & 0xFFFFFF) / float(0xFFFFFF)


def value_noise(x, y):
    xi, yi = int(math.floor(x)), int(math.floor(y))
    xf, yf = x - xi, y - yi
    u = xf * xf * (3.0 - 2.0 * xf)
    v = yf * yf * (3.0 - 2.0 * yf)
    a = hash2(xi, yi)
    b = hash2(xi + 1, yi)
    c = hash2(xi, yi + 1)
    d = hash2(xi + 1, yi + 1)
    return (a * (1.0 - u) + b * u) * (1.0 - v) + (c * (1.0 - u) + d * u) * v


def fbm(x, y, octaves=3):
    total = 0.0
    amp = 0.5
    norm = 0.0
    for _ in range(octaves):
        total += value_noise(x, y) * amp
        norm += amp
        x *= 2.03
        y *= 1.97
        amp *= 0.5
    return total / norm


def write_png(path, width, height, pixels):
    """pixels: 行优先 (r,g,b,a) 0..255 的扁平列表。"""
    raw = bytearray()
    for y in range(height):
        raw.append(0)
        for x in range(width):
            r, g, b, a = pixels[y * width + x]
            raw += bytes((r & 255, g & 255, b & 255, a & 255))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    blob = (b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
            + chunk(b"IEND", b""))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as fp:
        fp.write(blob)


# ------------------------------------------------------------------ 单帧火焰

def flame_pixel(s, t, frame):
    """一帧内 (s=横向 0..1, t=轴向 0=喷口 1=焰梢) 处的 RGBA（0..1 浮点）。

    形态学分开处理「轮廓」与「细节」：
      * 轮廓 = 核心柱（高斯）+ 外晕（高斯 × 噪声破碎），α 全程连续衰减到 0，
        因此带状几何的两端不会出现直边；
      * 细节 = 两层沿 t 漂移的 fbm，帧间只改变相位，不改整体亮度/长度 —— 否则
        相邻帧交叉淡化会被看成「整团呼吸」而不是「湍流翻滚」。

    第一版把轮廓写成 `1 - smoothstep(0.52, 1, |dx|)`，结果是 52% 宽度以上的
    α≈1、只有 2 px 软边的实心梯形，加上横向条带看起来像「扇子」—— 这里改为
    径向高斯 + 阈值化噪声，边缘才会碎成羽状瓣。
    """
    # 摆动：焰梢偏向一侧，t 越大摆幅越大（喷口是固定的）
    sway = 0.075 * math.sin(t * 4.2 - frame * 0.78) * (t ** 1.4)
    center = 0.5 + sway
    # r：0 = 中轴，1 = 图幅半宽
    r = abs(s - center) / 0.5
    if r >= 1.0:
        return 0.0, 0.0, 0.0, 0.0

    # 核心柱：向焰梢收细，但根部必须占满（喷口与弹体之间不许露缝）
    core_w = 0.26 * (1.0 - 0.42 * t)
    core = math.exp(-(r / max(core_w, 1.0e-3)) ** 2) * (1.0 - 0.30 * t)

    # 外晕：明显宽于核心，随 t 先张开再收束（真实羽流的「鼓包」）
    plume_w = 0.46 + 0.36 * t - 0.24 * t * t
    plume = math.exp(-(r / plume_w) ** 2)

    n1 = fbm(s * 4.6 + frame * 2.7, t * 5.8 - frame * 1.35)
    n2 = fbm(s * 12.0 - frame * 1.7, t * 14.0 - frame * 2.4)
    # 核心柱也要吃湍流：只做「连续白棒」会让尾焰看起来像一块光滑的布
    core *= 0.68 + 0.52 * n1
    # 破碎只作用于外晕：核心保持连续，边缘才碎成羽状瓣
    broken = plume * (0.52 + 0.92 * n1) * (0.78 + 0.34 * n2)
    broken = smoothstep(0.020, 0.140, broken) * (0.62 + 0.48 * n2)

    # 焰梢撕裂：让 t 的衰减阈值随噪声前后浮动，末端才不会收成一个光滑针尖
    tip_t = 0.72 + 0.22 * n1
    axial = smoothstep(-0.03, 0.05, t) * (1.0 - smoothstep(tip_t - 0.18, tip_t, t) * 0.92)
    axial *= max(1.0 - t, 0.0) ** 0.55

    # 马赫钻石：根部驻波，只出现在核心柱内、且是离散亮点而非横向整条亮带
    diamond = (max(math.sin(t * 21.0 - frame * 1.9), 0.0) ** 10) * core * (1.0 - t * 0.9)
    diamond = max(diamond, 0.0)

    alpha = axial * (broken * 0.95 + core * 0.45)
    alpha = clamp01(alpha + axial * diamond * 0.14)

    # 配色：白热核 → 金黄 → 橙 → 暗红尾；暗色区必须同时降 α，否则会糊成褐色雾
    heat = clamp01(0.18 + core * 0.85 + 0.36 * (1.0 - t) - 0.55 * r)
    r0 = mix(0.45, 1.00, smoothstep(0.06, 0.42, heat))
    g0 = mix(0.06, 0.52, smoothstep(0.10, 0.52, heat))
    b0 = mix(0.01, 0.10, smoothstep(0.16, 0.60, heat))
    r0 = mix(r0, 1.00, smoothstep(0.50, 0.74, heat))
    g0 = mix(g0, 0.78, smoothstep(0.50, 0.74, heat))
    b0 = mix(b0, 0.34, smoothstep(0.50, 0.74, heat))
    r0 = mix(r0, 1.00, smoothstep(0.78, 0.95, heat))
    g0 = mix(g0, 0.96, smoothstep(0.78, 0.95, heat))
    b0 = mix(b0, 0.88, smoothstep(0.78, 0.95, heat))
    r0 = clamp01(r0 + diamond * 0.34)
    g0 = clamp01(g0 + diamond * 0.30)
    b0 = clamp01(b0 + diamond * 0.22)

    # 边缘与暗部按 heat 衰减不透明度：暗红只做薄薄一层余焰
    alpha *= 0.30 + 0.70 * smoothstep(0.10, 0.55, heat)
    return r0, g0, b0, clamp01(alpha)


def build_atlas():
    pixels = [(0, 0, 0, 0)] * (ATLAS_W * ATLAS_H)
    for frame in range(FRAMES):
        cx = (frame % COLS) * CELL + PAD
        cy = (frame // COLS) * CELL + PAD
        for iy in range(CONTENT):
            t = (iy + 0.5) / CONTENT
            for ix in range(CONTENT):
                s = (ix + 0.5) / CONTENT
                r, g, b, a = flame_pixel(s, t, frame)
                px = cx + ix
                py = cy + iy
                pixels[py * ATLAS_W + px] = (
                    int(round(r * 255)), int(round(g * 255)),
                    int(round(b * 255)), int(round(a * 255)))
    return pixels


# ------------------------------------------------------------------ 离线预览

def sample_atlas(pixels, frame, s, t):
    """复刻 ram_exhaust.fsh 的 tile() 采样（双线性，最近邻退化）。"""
    if s < 0.0 or s > 1.0 or t < 0.0 or t > 1.0:
        return 0.0, 0.0, 0.0, 0.0
    cx = (frame % COLS) * CELL + PAD + s * (CONTENT - 1)
    cy = (frame // COLS) * CELL + PAD + t * (CONTENT - 1)
    x0, y0 = int(cx), int(cy)
    fx, fy = cx - x0, cy - y0
    x1, y1 = min(x0 + 1, ATLAS_W - 1), min(y0 + 1, ATLAS_H - 1)

    def px(x, y):
        r, g, b, a = pixels[y * ATLAS_W + x]
        return r / 255.0, g / 255.0, b / 255.0, a / 255.0

    c00, c10, c01, c11 = px(x0, y0), px(x1, y0), px(x0, y1), px(x1, y1)
    out = []
    for k in range(4):
        top = mix(c00[k], c10[k], fx)
        bot = mix(c01[k], c11[k], fx)
        out.append(mix(top, bot, fy))
    return tuple(out)


def render_preview(pixels):
    """侧视：弹体 + 理想圆柱带状尾焰（与 RamExhaustFx.emit 的剖面一致）。"""
    W, H = 900, 420
    canvas = [[(0.0, 0.0, 0.0) for _ in range(W)] for _ in range(H)]

    # 背景：夜空渐变 + 一层薄云，便于判断加色尾焰的真实亮度
    for y in range(H):
        k = y / (H - 1)
        base = (0.055 + 0.10 * k, 0.075 + 0.11 * k, 0.125 + 0.13 * k)
        for x in range(W):
            canvas[y][x] = base

    # 弹体：长 1.76 格、半径 0.143 格；比例尺 150 px/格
    scale = 150.0
    body_r = 0.143 * scale
    nozzle_x = 360.0
    body_len = 1.76 * scale
    cy = H * 0.46

    def blend_px(x, y, rgb, a):
        if 0 <= x < W and 0 <= y < H and a > 0.0:
            r, g, b = canvas[y][x]
            canvas[y][x] = (r + rgb[0] * a, g + rgb[1] * a, b + rgb[2] * a)

    # 尾焰：外焰 + 白热内核两层（与 RamExhaustFx.emit 的两层参数一致）。
    # 合成公式与 ram_exhaust.fsh 逐项一致：帧交叉淡化、圆柱厚度、喷口 bloom、
    # 马赫钻石、tipFade —— 保证预览即片元行为的真实采样。
    layers = (
        # (长度格, 半径比例, 强度, 透明度)
        (2.05, 2.10, 0.94, 0.92),
        (1.15, 0.95, 1.00, 1.00),
    )
    # 马赫钻石（与 fsh 相同的相位式，这里按静止帧取 time=0）
    def shader_math(t, dy, s, core_layer):
        tt = clamp01(t)
        fr = 2.4
        c0 = sample_atlas(pixels, int(fr), s, tt)
        c1 = sample_atlas(pixels, int(fr) + 1, s, tt)
        k = fr - int(fr)
        rgb = tuple(mix(c0[j], c1[j], k) for j in range(3))
        ta = mix(c0[3], c1[3], k)
        thick = math.sqrt(max(1.0 - dy * dy, 0.0))
        thick = mix(0.50, 1.0, thick)
        tip = 1.0 - smoothstep(0.88, 1.0, tt)
        a = ta * 0.92 * thick * tip * (0.55 + 0.65 * 0.94)
        # col = tex.rgb × (0.78 + 0.55×strength) + bloom + diamond
        gain = 0.78 + 0.55 * 0.94
        col = [rgb[j] * gain for j in range(3)]
        bloom = math.exp(-tt * 3.2) * 0.94 * (0.25 + 0.35 * 0.94)
        col[0] += bloom
        col[1] += bloom * 0.93
        col[2] += bloom * 0.80
        dia = (max(math.sin(tt * 23.0), 0.0) ** 12) * math.exp(-tt * 6.0) * thick
        col[0] += 1.00 * dia * (0.20 + 0.30 * 0.94)
        col[1] += 0.86 * dia * (0.20 + 0.30 * 0.94)
        col[2] += 0.62 * dia * (0.20 + 0.30 * 0.94)
        return col, min(a, 1.0)

    for (length_b, width_k, strength, opacity) in layers:
        length = length_b * scale
        r0 = body_r * width_k
        for ix in range(int(length) + 2):
            t = ix / length
            if t < -0.06 or t > 1.0:
                continue
            profile = (0.86 + 0.72 * t) * (1.0 - 0.82 * (t ** 1.25))
            half = max(r0 * profile, 0.35)
            sway = math.sin(t * 5.6 + 0.21 * 30) * r0 * 0.20 * t
            x = int(nozzle_x + ix)
            for iy in range(int(cy - half - 2), int(cy + half + 3)):
                dy = (iy - cy - sway) / half
                if abs(dy) > 1.0:
                    continue
                s = dy * 0.5 + 0.5
                col, a = shader_math(t, dy, s, width_k < 1.0)
                blend_px(x, iy, tuple(col), a)

    # 弹体剪影（尾焰根部必须被弹尾压住，否则会看出「火焰浮在弹后」）
    for ix in range(int(body_len)):
        t = ix / body_len
        # 头锥在左（22% 渐变），尾段平截
        rad = body_r * (0.26 + 0.74 * smoothstep(0.0, 0.20, t))
        if t > 0.88:
            rad *= 1.0 - 0.18 * ((t - 0.88) / 0.12)
        x = int(nozzle_x - body_len + ix)
        for iy in range(int(cy - rad), int(cy + rad) + 1):
            dy = (iy - cy) / max(rad, 0.5)
            shade = 0.30 + 0.24 * (1.0 - abs(dy))
            if abs(dy) > 0.86:
                shade *= 0.62
            canvas[iy][x] = (shade * 1.02, shade * 1.00, shade * 0.96)

    # 尾部截面（喷口环）：一圈暖光，交代火焰出处
    ring_r = body_r
    for iy in range(int(cy - ring_r - 2), int(cy + ring_r + 3)):
        dy = (iy - cy) / ring_r
        if abs(dy) > 1.0:
            continue
        for d in range(2):
            a = 0.55 - 0.25 * d
            blend_px(int(nozzle_x - d), iy, (1.0, 0.55, 0.22), a * (1.0 - abs(dy) ** 2))

    # 远景视图（60 格外的观感）：缩放 1/4，贴在右上角
    return canvas, W, H


def write_preview(canvas, W, H, path=OUT_PREVIEW):
    pixels = []
    for y in range(H):
        for x in range(W):
            r, g, b = canvas[y][x]
            # 简易 ACES 压缩，避免加色叠加后直接削顶成纯白死区
            def tone(v):
                v = max(v, 0.0)
                return int(round(clamp01((v * (2.51 * v + 0.03)) / (v * (2.43 * v + 0.59) + 0.14)) * 255))
            pixels.append((tone(r), tone(g), tone(b), 255))
    write_png(path, W, H, pixels)


def main():
    pixels = build_atlas()
    write_png(OUT_TEX, ATLAS_W, ATLAS_H, pixels)
    print("wrote", OUT_TEX, ATLAS_W, "x", ATLAS_H, "frames", FRAMES)
    canvas, w, h = render_preview(pixels)
    write_preview(canvas, w, h)
    print("wrote", OUT_PREVIEW, w, "x", h)
    # 远处观感（>64 格，LOD=1）：按 6× 盒式滤波缩到 1/6 —— 检验尾焰在
    # 屏幕上只占十几像素时是否仍读得出「一根亮柱」而不是一粒光点。
    far = downscale(canvas, w, h, 6)
    fw, fh = w // 6, h // 6
    plate = [[(0.05, 0.06, 0.09) for _ in range(fw + 40)] for _ in range(fh + 40)]
    for y in range(fh):
        for x in range(fw):
            plate[y + 20][x + 20] = far[y][x]
    write_preview(plate, fw + 40, fh + 40, OUT_PREVIEW.replace(".png", "_far.png"))
    print("wrote", OUT_PREVIEW.replace(".png", "_far.png"), fw + 40, "x", fh + 40)


def downscale(canvas, w, h, factor):
    ow, oh = w // factor, h // factor
    out = [[(0.0, 0.0, 0.0) for _ in range(ow)] for _ in range(oh)]
    for y in range(oh):
        for x in range(ow):
            rs = gs = bs = 0.0
            n = 0
            for dy in range(factor):
                for dx in range(factor):
                    r, g, b = canvas[y * factor + dy][x * factor + dx]
                    rs += r
                    gs += g
                    bs += b
                    n += 1
            out[y][x] = (rs / n, gs / n, bs / n)
    return out


if __name__ == "__main__":
    main()
