#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""icbm_detonate_timeline.py —— 核爆演出时间线对比图（旧 vs 新，2026-12-06）。

不是游戏截图：把 IcbmFlash 的双闪包络与 IcbmAirburstFx 的火球演化按代码里的
同一套公式画成曲线，用于离线核对「改了什么、为什么更像核爆」。

运行：python tools/icbm_detonate_timeline.py
输出：artifacts/previews/icbm-tel/icbm_detonate_timeline.png
"""
import math
import os
import sys

from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)
from artifact_paths import artifact_path  # noqa: E402

OUT = artifact_path("previews", "icbm_detonate_timeline.png", subdir="icbm-tel")

W, H = 960, 420
PAD = 46
FLASH_TICKS_OLD = 3
AFTERGLOW = 55
PEAK = 1
TROUGH_END = 3
SECOND_END = 42


def lerp(a, b, k):
    return a + (b - a) * k


def clamp(x, a=0.0, b=1.0):
    return a if x < a else (b if x > b else x)


# ---------------------------------------------------------------- 曲线
def flash_old(t):
    """旧实现：单闪 3 tick 漂白 → 55 tick 线性余晖。"""
    if t <= FLASH_TICKS_OLD:
        return 240.0 * clamp(1.0 - t / FLASH_TICKS_OLD)
    k = 1.0 - (t - FLASH_TICKS_OLD) / float(AFTERGLOW - FLASH_TICKS_OLD)
    return 76.0 * clamp(k)


def flash_new(t):
    """新实现：第一闪 → 暗谷 → 第二闪（指数衰减）→ 尾部余晖。"""
    if t <= PEAK:
        return 255.0 * clamp(t / PEAK, 0.32, 1.0)
    if t <= TROUGH_END:
        k = (t - PEAK) / (TROUGH_END - PEAK)
        return lerp(255.0, 30.0, k)
    if t <= SECOND_END:
        k = (t - TROUGH_END) / (SECOND_END - TROUGH_END)
        rise = clamp(k / 0.10)
        return (30.0 + 160.0 * rise) * math.exp(-k * 3.4)
    k = clamp((t - SECOND_END) / float(AFTERGLOW - SECOND_END))
    return 52.0 * (1.0 - k) * (1.0 - k)


def fire_radius_old(t):
    return 3.0 + t * 0.34


def fire_radius_new(t):
    """新实现：随冷却收缩 22%，且表面按方位瓣起伏（这里取瓣的均值 1.0）。"""
    cool = clamp((t - 6.0) / 24.0)
    return (3.0 + t * 0.34) * (1.0 - 0.22 * cool)


def hot_fraction_old(t):
    """旧实现火球里「白热粒子」占比：t<8 时 FLAME/LAVA 为主。"""
    if t < 8:
        return 0.80
    if t < 16:
        return 0.45
    return 0.0


def hot_fraction_new(t):
    """新实现：前 6 tick 白热（LAVA 50% + FLAME 22%），6~16 转橙，之后只剩暗红余火。"""
    if t < 6:
        return 0.72
    if t < 16:
        return 0.42
    if t < 30:
        return 0.30
    return 0.0


# ---------------------------------------------------------------- 绘图
def curve(d, box, fn, xmax, ymax, color, width=2, samples=None):
    x0, y0, x1, y1 = box
    n = samples or (x1 - x0)
    pts = []
    for i in range(n + 1):
        t = xmax * i / n
        v = fv = fn(t)
        px = x0 + (x1 - x0) * (t / xmax)
        py = y1 - (y1 - y0) * clamp(v / ymax)
        pts.append((px, py))
    d.line(pts, fill=color, width=width, joint="curve")


def main():
    img = Image.new("RGB", (W, H), (18, 20, 24))
    d = ImageDraw.Draw(img)
    try:
        font = ImageFont.truetype("arial.ttf", 13)
        small = ImageFont.truetype("arial.ttf", 11)
    except OSError:
        font = ImageFont.load_default()
        small = font

    d.text((PAD, 12), "ICBM detonation: flash envelope (old vs new)", fill=(235, 238, 245), font=font)
    d.text((PAD, 30), "new = double flash: 1st peak (t<=1) -> blackout trough (t 1..3) -> 2nd flash (t 3..42) -> tail",
           fill=(150, 158, 172), font=small)

    # ---- 左：闪光包络 ----
    box = (PAD, 66, PAD + 520, 200)
    d.rectangle(box, outline=(58, 64, 76))
    for i in range(0, 6):
        y = box[3] - (box[3] - box[1]) * i / 5.0
        d.line([(box[0], y), (box[2], y)], fill=(34, 38, 46))
        d.text((box[0] - 26, y - 6), "%d" % (255 * i // 5), fill=(120, 128, 140), font=small)
    curve(d, box, flash_old, AFTERGLOW, 255.0, (150, 120, 90), width=2)
    curve(d, box, flash_new, AFTERGLOW, 255.0, (255, 236, 200), width=3)
    d.text((box[0] + 6, box[3] + 4), "t (game ticks, 20/s)", fill=(120, 128, 140), font=small)
    d.text((box[0] + 150, box[3] + 4), "old: single 3-tick flash", fill=(150, 120, 90), font=small)
    d.text((box[0] + 330, box[3] + 4), "new: double flash", fill=(255, 236, 200), font=small)

    # ---- 右：火球 ----
    box2 = (PAD + 560, 66, W - PAD, 200)
    d.text((box2[0], 46), "fireball radius / hot-core fraction", fill=(235, 238, 245), font=small)
    d.rectangle(box2, outline=(58, 64, 76))
    for i in range(0, 6):
        y = box2[3] - (box2[3] - box2[1]) * i / 5.0
        d.line([(box2[0], y), (box2[2], y)], fill=(34, 38, 46))
    curve(d, box2, fire_radius_old, 30, 14.0, (150, 120, 90), width=2)
    curve(d, box2, fire_radius_new, 30, 14.0, (255, 170, 90), width=3)
    d.text((box2[0], box2[3] + 4), "radius 0..14 blocks (brown old / orange new)",
           fill=(150, 158, 172), font=small)

    # ---- 下：热粒子占比条 ----
    y0 = 250
    d.text((PAD, y0 - 20), "hot-core particle fraction (white-hot / orange / embers)", fill=(235, 238, 245),
           font=small)
    for row, (label, fn, col) in enumerate(((("old", hot_fraction_old, (150, 120, 90))),
                                            (("new", hot_fraction_new, (255, 170, 90))))):
        yy = y0 + row * 54
        d.text((PAD, yy + 12), label, fill=col, font=font)
        x0 = PAD + 46
        span = W - PAD - x0
        for i in range(31):
            t = i
            v = fn(t)
            bar = span / 31.0
            d.rectangle([x0 + i * bar, yy + 8, x0 + (i + 1) * bar - 1, yy + 34],
                        fill=(int(col[0] * v), int(col[1] * v), int(col[2] * v)))
        d.text((x0, yy + 38), "t=0", fill=(110, 118, 130), font=small)
        d.text((x0 + span - 30, yy + 38), "t=30", fill=(110, 118, 130), font=small)

    d.text((PAD, H - 26),
           "new: hot core only 6 ticks (LAVA-dominant), then orange, then embers -> fireball cools instead of "
           "staying uniformly bright", fill=(150, 158, 172), font=small)
    img.save(OUT)
    print("->", OUT, img.size)


if __name__ == "__main__":
    main()
