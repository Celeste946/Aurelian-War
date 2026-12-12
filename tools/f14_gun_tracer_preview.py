#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""F-14 第一人称机炮曳光可见性离线对比（纯 Python，无第三方依赖）。

在同一套第一人称相机（座舱位置、FOV 70°）下，把一个 tick 的弹流分别按
**修复前**（暖白 2.16 格）与**修复后**（饱和黄 10.8 格）投影到屏幕，
用来说明为什么旧参数在第一人称「看不到轨迹」：

    弹速 24 格/tick，60 fps → 每渲染帧弹丸前进 8 格。
    曳光 2.16 格 < 8 格 → 相邻帧之间没有覆盖，屏幕上是一串闪烁的点；
    200 格处张角 1.08°（约 13 像素），第一人称读不出「一条弹道」。

坐标与常量与 F14GunBulletFx / F14Entity.fireGunRound 一致：
    出膛点 (0, 0.30, -3.30)（模型系），机体外推 1 tick（PositionAuthority 补偿）
    相机 (0, 1.20, -1.50)，视线 -Z，FOV 70°

⚠️ 几何复算，不是实机截图：验证可见性量级，不验证 GL 混合与像素覆盖。

用法：
    python tools/f14_gun_tracer_preview.py   # → build/f14_gun_tracer_preview.png
"""

import math
import os

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)
import struct
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
OUT = artifact_path("previews", "f14_gun_tracer_preview.png", subdir="fx")

PANEL_W, PANEL_H = 960, 540     # 单联尺寸（16:9）；最终输出 2×1 并排
W, H = PANEL_W, PANEL_H         # 渲染 pass 临时切换
FOV_DEG = 70.0
CAM = (0.0, 1.20, -1.50)      # 座舱相机（模型系：+Y 上，-Z 机头）
MUZZLE = (0.0, 0.30, -3.30)   # 旧出膛点（机身内部，修复前）
MUZZLE_FIXED = (0.0, 0.55, -7.00)  # 新出膛点（机头尖端外 0.1 格）
SPEED = 24.0                  # 格/tick
GRAVITY = 0.05
LIFE = 40
PRINT_TICK = 16               # 取 t=16 tick 的弹流快照（16 颗弹在飞）

# 两套曳光参数（旧 / 新）
#   k         物理长度系数（×弹速）
#   per_dist  距离线性补偿（格/格）
#   min_px    屏幕最小长度（像素，0 = 不补偿）
#   world_max 世界长度上限（格）
BEFORE = dict(k=0.09, per_dist=0.008, min_px=0.0, world_max=6.0,
              min_head_px=0.0, muzzle=MUZZLE,
              rgb=(255, 240, 205), core=(255, 252, 240))
# k=1.0 = 曳光覆盖「上一 tick → 本 tick」的 24 格位移（出膛段可见的关键）
AFTER = dict(k=1.0, per_dist=0.002, min_px=0.0, world_max=64.0,
             min_head_px=5.0, muzzle=MUZZLE_FIXED,
             rgb=(255, 222, 39), core=(255, 246, 180))


def project(p):
    """模型系 → 屏幕（相机在 CAM，朝 -Z）。返回 (sx, sy, depth) 或 None。"""
    dx, dy, dz = p[0] - CAM[0], p[1] - CAM[1], p[2] - CAM[2]
    depth = -dz                     # 相机前方距离
    if depth <= 0.05:
        return None
    focal = (H * 0.5) / math.tan(math.radians(FOV_DEG * 0.5))
    return (W * 0.5 + dx / depth * focal,
            H * 0.5 - dy / depth * focal, depth)


def focal_len():
    return (H * 0.5) / math.tan(math.radians(FOV_DEG * 0.5))


def trail(window, depth):
    """曳光长度（格），与 Java 侧同一公式。"""
    physical = SPEED * window["k"] + depth * window["per_dist"]
    screen_min = window["min_px"] * depth * (1.0 / focal_len())
    max_streak = min(depth - 0.8, depth * 0.75)   # 近平面/张角钳制
    return min(min(max(physical, screen_min), window["world_max"]), max_streak)


def head_radius(window, depth):
    """弹头光点世界半径，与 Java 侧同一公式。"""
    return max(0.09, window["min_head_px"] * 0.5 * depth * (1.0 / focal_len()))


def bullets_at(t, window):
    """t tick 时在飞的弹丸：每 tick 一颗，返回 [(head_model, dir_model, age)]。"""
    muzzle = window["muzzle"]
    out = []
    for n in range(0, t + 1):
        # 第 n tick 出膛，已经飞了 t-n 个 tick
        age = t - n
        # 位置：沿 -Z，重力累计（y = -g·age(age-1)/2）
        z = muzzle[2] - SPEED * age
        y = muzzle[1] - GRAVITY * age * (age - 1) / 2.0
        out.append(((muzzle[0], y, z), (0.0, 0.0, -1.0), age))
    return out


px = bytearray(W * H * 3)


def blend(x, y, rgb, a):
    x, y = int(x), int(y)
    if not (0 <= x < W and 0 <= y < H):
        return
    i = (y * W + x) * 3
    for c in range(3):
        px[i + c] = int(max(0, min(255, px[i + c] * (1 - a) + rgb[c] * a)))


def rect(x, y, w, h, rgb, a=1.0):
    for yy in range(int(y), int(y + h)):
        for xx in range(int(x), int(x + w)):
            blend(xx, yy, rgb, a)


def line_thick(x0, y0, x1, y1, rgb, width, a):
    """带线宽的屏幕空间线段（沿法向堆叠）。"""
    dx, dy = x1 - x0, y1 - y0
    ln = math.hypot(dx, dy)
    if ln < 1e-4:
        return
    nx, ny = -dy / ln, dx / ln
    n = max(1, int(round(width)))
    for i in range(n):
        off = i - (n - 1) * 0.5
        line(x0 + nx * off, y0 + ny * off, x1 + nx * off, y1 + ny * off, rgb, a)


def line(x0, y0, x1, y1, rgb, a):
    x0, y0, x1, y1 = int(round(x0)), int(round(y0)), int(round(x1)), int(round(y1))
    dx, dy = abs(x1 - x0), abs(y1 - y0)
    sx, sy = (1 if x0 < x1 else -1), (1 if y0 < y1 else -1)
    err = dx - dy
    guard = 0
    while guard < 8192:
        guard += 1
        blend(x0, y0, rgb, a)
        if x0 == x1 and y0 == y1:
            break
        e2 = err * 2
        if e2 > -dy:
            err -= dy
            x0 += sx
        if e2 < dx:
            err += dx
            y0 += sy


def draw_sky():
    for y in range(H):
        k = y / H
        rect(0, y, W, 1, (int(96 + 40 * k), int(150 + 30 * k), int(206 + 20 * k)))
    # 假地平线 + 云带，给曳光提供背景参照
    rect(0, int(H * 0.72), W, int(H * 0.28), (86, 122, 74))
    for i in range(6):
        cx = int(W * (0.12 + 0.16 * i))
        cy = int(H * (0.30 + 0.05 * math.sin(i * 1.7)))
        for dx in range(-90, 91):
            hh = int(18 * math.sqrt(max(0, 1 - (dx / 90) ** 2)))
            rect(cx + dx, cy, 1, hh, (232, 238, 246), 0.75)


def draw_reticle():
    """大圆准星（与 HUD 同尺寸），提供中央参照。"""
    cx, cy = W // 2, H // 2
    for r, seg in ((27 * 2, 48), (9 * 2, 32)):
        prev = None
        for i in range(seg + 1):
            a = math.pi * 2 * i / seg - math.pi / 2
            p = (cx + math.cos(a) * r, cy + math.sin(a) * r)
            if prev:
                line(prev[0], prev[1], p[0], p[1], (143, 224, 138), 0.9)
            prev = p
    line(cx - 192, cy, cx - 58, cy, (143, 224, 138), 0.9)
    line(cx + 58, cy, cx + 192, cy, (143, 224, 138), 0.9)


def draw_panel(window):
    """把当前 tick 的弹流画到当前 px 画布，返回画出的弹数。"""
    bullets = bullets_at(PRINT_TICK, window)
    drawn = 0
    for head, direction, age in bullets:
        p_head = project(head)
        if p_head is None:
            continue
        depth = p_head[2]
        length = trail(window, depth)
        tail_world = (head[0], head[1], head[2] + length)
        p_tail = project(tail_world)
        if p_tail is None:
            continue
        line_thick(p_tail[0], p_tail[1], p_head[0], p_head[1],
                   window["rgb"], 3, 0.92)
        core_world = (head[0], head[1], head[2] + length * 0.4)
        p_core = project(core_world)
        if p_core:
            line_thick(p_core[0], p_core[1], p_head[0], p_head[1],
                       window["core"], 2, 1.0)
        # 弹头光点（屏幕最小直径补偿）
        r_world = head_radius(window, depth)
        r_px = max(1.0, r_world / depth * focal_len())
        for dy in range(-int(r_px), int(r_px) + 1):
            for dx in range(-int(r_px), int(r_px) + 1):
                if dx * dx + dy * dy <= r_px * r_px:
                    blend(p_head[0] + dx, p_head[1] + dy, (255, 252, 210), 1.0)
        drawn += 1
    return drawn


def render_pass(w, h, window):
    """在独立画布上渲染一联完整的第一人称视野。"""
    global W, H, px
    W, H = w, h
    px = bytearray(w * h * 3)
    draw_sky()
    draw_reticle()
    n = draw_panel(window)
    return bytes(px), n


def main():
    global W, H, px
    before, n_before = render_pass(PANEL_W, PANEL_H, BEFORE)
    after, n_after = render_pass(PANEL_W, PANEL_H, AFTER)

    # 左右并排
    W, H = PANEL_W * 2, PANEL_H
    px = bytearray(W * H * 3)
    for y in range(H):
        row = y * W * 3
        px[row:row + PANEL_W * 3] = before[y * PANEL_W * 3:(y + 1) * PANEL_W * 3]
        px[row + PANEL_W * 3:row + W * 3] = after[y * PANEL_W * 3:(y + 1) * PANEL_W * 3]

    # 中缝分隔 + 顶栏色标（左=旧色暖白 / 右=新色黄）
    for y in range(H):
        blend(PANEL_W, y, (250, 250, 250), 0.55)
    for x in range(PANEL_W):
        for dy in range(4):
            blend(x, dy, BEFORE["rgb"], 0.95)
            blend(PANEL_W + x, dy, AFTER["rgb"], 0.95)

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    raw = b"".join(b"\x00" + bytes(px[y * W * 3:(y + 1) * W * 3]) for y in range(H))

    def chunk(tag, data):
        c = tag + data
        return struct.pack(">I", len(data)) + c + struct.pack(">I", zlib.crc32(c))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", W, H, 8, 2, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(raw, 9))
           + chunk(b"IEND", b""))
    with open(OUT, "wb") as f:
        f.write(png)
    print("OK ->", OUT, "(%dx%d)" % (W, H))
    print("左 = 修复前（%.1f 格暖白 / %d 颗），右 = 修复后（%.1f 格饱和黄 / %d 颗）"
          % (SPEED * BEFORE["k"], n_before, SPEED * AFTER["k"], n_after))


if __name__ == "__main__":
    main()
