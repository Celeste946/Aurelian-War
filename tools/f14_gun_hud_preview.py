#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""F-14 第一人称机炮 HUD 离线预览（纯 Python，无第三方依赖）。

用与 AircraftHud.renderTomcatGunHud **完全相同的坐标常量**，把新版式合成到一张
模拟座舱背景上，用来在没有启动客户端时校验：

  * 大圆机炮准星（外圈 27 / 内圈 9 / 圆内左右刻度 / 水平横杆 ±96）；
  * 俯仰梯双侧数字、正角实线 / 负角虚线、地平线缺口；
  * 准星正下方滚转刻度弧（pivot = cy+48, r = 96）与指针；
  * 左速度框 / 右高度框 / 左侧油门标尺 / 左下 Vy-M-G / 右下 SWEEP / 底部武器行。

⚠️ 这是**几何复算**，不是实机截图：字体用 5×7 字模近似（实机是 MC 字体），
   中文文案在预览里以英文占位（NO FLARE / 20MM M61 GUN）。
   实机仍须看一眼（GUI Scale 2/3 下的占屏比例与可读性）。

用法：
    python tools/f14_gun_hud_preview.py   # → build/f14_gun_hud_preview.png
"""

import math
import os

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)
import struct
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
OUT = artifact_path("previews", "f14_gun_hud_preview.png", subdir="hud")
# 960×540 = 1080p + GUI Scale 2 的 GUI 坐标（与实机元素占屏比例一致），输出放大 2×
W, H = 960, 540
OUT_SCALE = 2

# ---------------------------------------------------------------- 与 Java 代码一致
CX, CY = W // 2, H // 2
PITCH, ROLL = 5.0, -12.0          # 示例姿态：微抬头、左压坡度
SPEED_KMH = 130
ALT = 49
THROTTLE = 0.72
SWEEP = 35.0
FLARE_LEFT, FLARE_MAX = 0, 12     # 0 → 右中红字（英文占位）
GUN_AMMO = 512

GREEN = (0x8F, 0xE0, 0x8A)
GREEN_SOFT = (0x70, 0xC0, 0x70)
GREEN_DIM = (0x4A, 0x7A, 0x4A)
TEXT = (0xCD, 0xF5, 0xC4)
DANGER = (0xFF, 0x6B, 0x4A)

FONT = {}
_GLYPHS = {
    "A": "01110 10001 10001 11111 10001 10001 10001",
    "B": "11110 10001 10001 11110 10001 10001 11110",
    "D": "11110 10001 10001 10001 10001 10001 11110",
    "E": "11111 10000 10000 11110 10000 10000 11111",
    "F": "11111 10000 10000 11110 10000 10000 10000",
    "G": "01111 10000 10000 10111 10001 10001 01111",
    "H": "10001 10001 10001 11111 10001 10001 10001",
    "I": "01110 00100 00100 00100 00100 00100 01110",
    "K": "10001 10010 10100 11000 10100 10010 10001",
    "L": "10000 10000 10000 10000 10000 10000 11111",
    "M": "10001 11011 10101 10101 10001 10001 10001",
    "N": "10001 11001 10101 10011 10001 10001 10001",
    "O": "01110 10001 10001 10001 10001 10001 01110",
    "P": "11110 10001 10001 11110 10000 10000 10000",
    "R": "11110 10001 10001 11110 10100 10010 10001",
    "S": "01111 10000 10000 01110 00001 00001 11110",
    "T": "11111 00100 00100 00100 00100 00100 00100",
    "U": "10001 10001 10001 10001 10001 10001 01110",
    "V": "10001 10001 10001 10001 10001 01010 00100",
    "W": "10001 10001 10001 10101 10101 10101 01010",
    "Y": "10001 10001 01010 00100 00100 00100 00100",
    "0": "01110 10001 10011 10101 11001 10001 01110",
    "1": "00100 01100 00100 00100 00100 00100 01110",
    "2": "01110 10001 00001 00010 00100 01000 11111",
    "3": "11111 00010 00100 00010 00001 10001 01110",
    "4": "00010 00110 01010 10010 11111 00010 00010",
    "5": "11111 10000 11110 00001 00001 10001 01110",
    "6": "00110 01000 10000 11110 10001 10001 01110",
    "7": "11111 00001 00010 00100 01000 01000 01000",
    "8": "01110 10001 10001 01110 10001 10001 01110",
    "9": "01110 10001 10001 01111 00001 00010 01100",
    " ": "00000 00000 00000 00000 00000 00000 00000",
    ".": "00000 00000 00000 00000 00000 00110 00110",
    "-": "00000 00000 00000 11111 00000 00000 00000",
    "/": "00001 00010 00010 00100 01000 01000 10000",
    "%": "11001 11010 00010 00100 01000 01011 10011",
    "+": "00000 00100 00100 11111 00100 00100 00000",
}
for _k, _v in _GLYPHS.items():
    FONT[_k] = _v.split()

px = bytearray(W * H * 3)


def blend(x, y, rgb, a=1.0):
    if not (0 <= x < W and 0 <= y < H):
        return
    i = (y * W + x) * 3
    for c in range(3):
        px[i + c] = int(max(0, min(255, px[i + c] * (1 - a) + rgb[c] * a)))


def rect(x, y, w, h, rgb, a=1.0):
    for yy in range(int(y), int(y + h)):
        for xx in range(int(x), int(x + w)):
            blend(xx, yy, rgb, a)


def line(x0, y0, x1, y1, rgb, a=1.0):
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


def hline(x, y, length, rgb):
    """对齐 HudGfx.hline：length 可为负（向左）。"""
    x2 = x + length
    rect(min(x, x2), y, abs(length), 1, rgb)


def vline(x, y, length, rgb):
    y2 = y + length
    rect(x, min(y, y2), 1, abs(length), rgb)


def dash_line(x0, y0, x1, y1, rgb):
    """对齐 HudGfx.dashLine：每 4px 画 2px（水平简化版）。"""
    step = 4 if x0 <= x1 else -4
    x = x0
    while (x < x1) if step > 0 else (x > x1):
        end = min(x + 2, x1) if step > 0 else max(x - 2, x1)
        hline(min(x, end), y0, abs(end - x), rgb)
        x += step


def circle_seg(cx, cy, r, segments, rgb):
    prev = (cx, cy - r)
    for i in range(1, segments + 1):
        a = math.pi * 2 * i / segments - math.pi / 2
        p = (cx + math.cos(a) * r, cy + math.sin(a) * r)
        line(prev[0], prev[1], p[0], p[1], rgb)
        prev = p


def text(x, y, s, rgb, scale=1):
    for i, ch in enumerate(s.upper()):
        glyph = FONT.get(ch, FONT[" "])
        for row, bits in enumerate(glyph):
            for col, bit in enumerate(bits):
                if bit == "1":
                    rect(x + (i * 6 + col) * scale, y + row * scale, scale, scale, rgb)


def text_centered(cx, y, s, rgb, scale=1):
    text(cx - len(s) * 6 * scale // 2, y, s, rgb, scale)


def text_right(x_right, y, s, rgb, scale=1):
    text(x_right - len(s) * 6 * scale, y, s, rgb, scale)


def background():
    """天空渐变 + 仪表台剪影（模拟第一人称座舱视野）。"""
    for y in range(H):
        k = y / H
        rect(0, y, W, 1, (int(96 + 40 * k), int(150 + 30 * k), int(206 + 20 * k)))
    # 仪表台（深灰梯形）
    for y in range(int(H * 0.78), H):
        k = (y - H * 0.78) / (H * 0.22)
        half = int(W * (0.30 + 0.16 * k))
        rect(CX - half, y, half * 2, 1, (38, 40, 42))
    rect(CX - 260, int(H * 0.78) - 14, 520, 14, (46, 48, 52))


# ---------------------------------------------------------------- HUD 元素（坐标 = Java 代码）

def compass(yaw_deg):
    """f14Compass(cx, 18, yaw, 150)：5° 密刻度 / 15° 中刻度 / 30° 标签。"""
    y, half_w = 18, 150
    px_per_deg = half_w / 60.0
    hline(CX - half_w, y, half_w * 2, GREEN_DIM)
    for deg in range(-60, 61, 5):
        x = int(round(CX + deg * px_per_deg))
        major = deg % 30 == 0
        mid = deg % 15 == 0
        ln = 6 if major else (4 if mid else 2)
        vline(x, y - ln, ln, GREEN if major else GREEN_SOFT)
        if major:
            heading = int(round(yaw_deg) + deg) % 360
            label = {0: "S", 90: "W", 180: "N", 270: "E"}.get(heading, "%02d" % (heading // 10))
            text_centered(x, y + 4, label, TEXT)
    rect(CX - 2, y - 9, 5, 2, TEXT)
    vline(CX, y - 7, 6, TEXT)


def readout(x, y, width, value, unit, align_right, rgb):
    """HudGfx.readout：18px 高框 + 数字 + 单位。"""
    hline(x, y, width, GREEN_DIM)
    hline(x, y + 17, width, GREEN_DIM)
    vline(x, y, 18, GREEN_DIM)
    vline(x + width - 1, y, 18, GREEN_DIM)
    # 字模 5px 高（MC 字体 8px），贴 y+5
    if align_right:
        text(x + width - 5 - len(value) * 6, y + 5, value, rgb)
        text(x + width - 5 - len(value) * 6 - 3 - len(unit) * 6, y + 5, unit, GREEN_SOFT)
    else:
        text(x + 5, y + 5, value, rgb)
        text(x + 5 + len(value) * 6 + 3, y + 5, unit, GREEN_SOFT)


def thrust_ruler(x, top, height, throttle):
    """thrustRuler(x, top, height, ...)"""
    text_centered(x + 2, top - 11, "THR", GREEN)
    vline(x, top, height, GREEN_DIM)
    for i in range(11):
        y = top + int(round(height * i / 10.0))
        major = i % 5 == 0
        hline(x - 5, y, 5, GREEN_SOFT if major else GREEN_DIM)
        if major:
            text_right(x - 7, y - 4, str(i * 10), GREEN_DIM)
    fill = int(round(height * throttle))
    rect(x + 4, top + height - fill, 4, fill, GREEN)
    text(x + 12, top + height - 4, "%d%%" % int(round(throttle * 100)), TEXT)


def tomcat_ladder():
    """tomcatLadder(cx, cy, pitch, roll)：绕中心旋转 -roll。"""
    px_per_deg = 3.2
    th = math.radians(-ROLL)

    def rot(x, y):
        dx, dy = x - CX, y - CY
        return (CX + dx * math.cos(th) - dy * math.sin(th),
                CY + dx * math.sin(th) + dy * math.cos(th))

    for deg in range(-40, 41, 10):
        y = CY + (PITCH - deg) * px_per_deg
        if abs(y - CY) > 130:
            continue
        label = str(deg)
        if deg == 0:
            for sx in (-1, 1):
                x_in = CX + sx * 34
                x_out = CX + sx * 96
                line(x_in, y, x_out, y, GREEN)
                line(x_out, y, x_out, y + 4, GREEN)
            p = rot(CX - 98, y - 4)
            text_right(int(p[0]), int(p[1]), label, GREEN)
            p = rot(CX + 98, y - 4)
            text(int(p[0]), int(p[1]), label, GREEN)
            continue
        for sx in (-1, 1):
            x_in, x_out = CX + sx * 40, CX + sx * 92
            if deg > 0:
                line(x_in, y, x_out, y, GREEN_SOFT)
                line(x_out, y, x_out, y - 4, GREEN_SOFT)
            else:
                dash_line(x_in, y, x_out, y, GREEN_SOFT)
                line(x_out, y, x_out, y + 4, GREEN_SOFT)
        p = rot(CX - 98, y - 4)
        text_right(int(p[0]), int(p[1]), label, GREEN_SOFT)
        p = rot(CX + 98, y - 4)
        text(int(p[0]), int(p[1]), label, GREEN_SOFT)


def gun_reticle():
    """gunReticle(cx, cy)"""
    circle_seg(CX, CY, 27, 36, GREEN)
    circle_seg(CX, CY, 9, 24, GREEN)
    rect(CX - 1, CY - 1, 2, 2, GREEN)
    hline(CX - 24, CY, 8, GREEN)
    hline(CX + 16, CY, 8, GREEN)
    hline(CX - 96, CY, 67, GREEN)
    hline(CX + 29, CY, 67, GREEN)
    vline(CX, CY + 29, 6, GREEN)


def roll_scale():
    """rollScale(cx, cy, roll)"""
    pivot_y, r = CY + 48, 96
    for a in range(-60, 61, 15):
        t = math.radians(a)
        sin, cos = math.sin(t), math.cos(t)
        ln = 6 if (a == 0 or abs(a) == 30) else 4
        line(CX + (r - ln) * sin, pivot_y + (r - ln) * cos,
             CX + r * sin, pivot_y + r * cos, GREEN_DIM)
    t = math.radians(max(-60.0, min(60.0, -ROLL)))
    sin, cos = math.sin(t), math.cos(t)
    ppx, ppy = CX + r * sin, pivot_y + r * cos
    tipx, tipy = CX + (r - 8) * sin, pivot_y + (r - 8) * cos
    line(ppx, ppy, tipx, tipy, TEXT)
    rect(ppx - 2, ppy - 2, 5, 5, TEXT)


def main():
    background()

    compass(135.0)
    readout(CX - 190, CY - 64, 78, str(SPEED_KMH), "KM/H", False, TEXT)
    readout(CX + 112, CY - 64, 78, str(ALT), "M", True, TEXT)
    thrust_ruler(CX - 118, CY - 32, 76, THROTTLE)

    tomcat_ladder()
    gun_reticle()
    roll_scale()

    # 左下读数
    text(CX - 105, CY + 58, "+2.1", TEXT)
    text(CX - 105, CY + 68, "M", GREEN_SOFT)
    text(CX - 96, CY + 68, "0.7", TEXT)
    text(CX - 105, CY + 76, "G", GREEN_SOFT)
    text(CX - 96, CY + 76, "1.0", TEXT)

    # 右下 SWEEP
    text(CX + 76, CY + 58, "SW %2.0f" % SWEEP, GREEN)
    text(CX + 76, CY + 66, "SPL+STAB", GREEN_DIM)

    # 热诱弹（0 发 → 红字；实机为中文「无可可用干扰弹」）
    if FLARE_LEFT > 0:
        text(CX + 60, CY - 30, "FLR %d/%d" % (FLARE_LEFT, FLARE_MAX), GREEN_SOFT)
    else:
        text(CX + 60, CY - 30, "NO FLARE", DANGER)

    # 底部武器行（实机为「20毫米M61机炮 N」）
    text_centered(CX, CY + 84, "20MM M61 GUN %d" % GUN_AMMO, TEXT)
    text_centered(CX, CY + 106, "AIM-54 6/6 - AIM-7 6/6 - AIM-9 4/4 - GEAR UP", GREEN_DIM)

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    if OUT_SCALE > 1:
        scaled = bytearray(W * OUT_SCALE * H * OUT_SCALE * 3)
        sw = W * OUT_SCALE
        for y in range(H):
            for dy in range(OUT_SCALE):
                dst_row = ((y * OUT_SCALE + dy) * sw) * 3
                src_row = (y * W) * 3
                for x in range(W):
                    seg = px[src_row + x * 3: src_row + x * 3 + 3] * OUT_SCALE
                    scaled[dst_row + x * OUT_SCALE * 3:
                           dst_row + x * OUT_SCALE * 3 + len(seg)] = seg
        buf, w_out, h_out = scaled, W * OUT_SCALE, H * OUT_SCALE
    else:
        buf, w_out, h_out = px, W, H
    raw = b"".join(b"\x00" + bytes(buf[y * w_out * 3:(y + 1) * w_out * 3])
                   for y in range(h_out))

    def chunk(tag, data):
        c = tag + data
        return struct.pack(">I", len(data)) + c + struct.pack(">I", zlib.crc32(c))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", w_out, h_out, 8, 2, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(raw, 9))
           + chunk(b"IEND", b""))
    with open(OUT, "wb") as f:
        f.write(png)
    print("OK ->", OUT, "(%dx%d)" % (w_out, h_out))


if __name__ == "__main__":
    main()
