#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""icbm_remote_view_preview.py —— 远程战术跟拍 HUD 的离线近似预览（零第三方依赖）。

按 IcbmRemoteViewHud.java 的同一套布局/配色/公式逐像素复现：
计划抛物线、已飞轨迹、渐隐尾迹、弹体标记、发射点/目标、网格与遥测。
文字用内置 5x7 点阵画英文（游戏内 HUD 是中文，这里只作形态验证）。

这不是游戏截图，是上机前的视觉回归证据。
运行：python tools/icbm_remote_view_preview.py
输出：tools/icbm_remote_view_preview.png
"""
import math
import os
import struct
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)
OUT = artifact_path("previews", "icbm_remote_view_preview.png", subdir="icbm-tel")
W, H = 960, 540

FONT = {}
_GLYPHS = {
    "A": "01110 10001 10001 11111 10001 10001 10001",
    "B": "11110 10001 10001 11110 10001 10001 11110",
    "C": "01111 10000 10000 10000 10000 10000 01111",
    "D": "11110 10001 10001 10001 10001 10001 11110",
    "E": "11111 10000 10000 11110 10000 10000 11111",
    "F": "11111 10000 10000 11110 10000 10000 10000",
    "G": "01111 10000 10000 10111 10001 10001 01111",
    "H": "10001 10001 10001 11111 10001 10001 10001",
    "I": "01110 00100 00100 00100 00100 00100 01110",
    "J": "00111 00010 00010 00010 00010 10010 01100",
    "K": "10001 10010 10100 11000 10100 10010 10001",
    "L": "10000 10000 10000 10000 10000 10000 11111",
    "M": "10001 11011 10101 10101 10001 10001 10001",
    "N": "10001 11001 10101 10011 10001 10001 10001",
    "O": "01110 10001 10001 10001 10001 10001 01110",
    "P": "11110 10001 10001 11110 10000 10000 10000",
    "Q": "01110 10001 10001 10001 10101 10010 01101",
    "R": "11110 10001 10001 11110 10100 10010 10001",
    "S": "01111 10000 10000 01110 00001 00001 11110",
    "T": "11111 00100 00100 00100 00100 00100 00100",
    "U": "10001 10001 10001 10001 10001 10001 01110",
    "V": "10001 10001 10001 10001 10001 01010 00100",
    "W": "10001 10001 10001 10101 10101 10101 01010",
    "X": "10001 10001 01010 00100 01010 10001 10001",
    "Y": "10001 10001 01010 00100 00100 00100 00100",
    "Z": "11111 00001 00010 00100 01000 10000 11111",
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
    ":": "00000 00110 00110 00000 00110 00110 00000",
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
    x0, y0, x1, y1 = int(x0), int(y0), int(x1), int(y1)
    dx, dy = abs(x1 - x0), abs(y1 - y0)
    sx, sy = (1 if x0 < x1 else -1), (1 if y0 < y1 else -1)
    err = dx - dy
    guard = 0
    while guard < 4096:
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


def disc(cx, cy, r, rgb, a=1.0):
    for dy in range(-r, r + 1):
        half = int(math.sqrt(max(0, r * r - dy * dy)))
        rect(cx - half, cy + dy, half * 2 + 1, 1, rgb, a)


def text(x, y, s, rgb, scale=1, a=1.0):
    for i, ch in enumerate(s.upper()):
        glyph = FONT.get(ch, FONT[" "])
        for row, bits in enumerate(glyph):
            for col, bit in enumerate(bits):
                if bit == "1":
                    rect(x + (i * 6 + col) * scale, y + row * scale,
                         scale, scale, rgb, a)


def background():
    for y in range(H):
        k = y / H
        rgb = (int(10 + 18 * k * k), int(14 + 20 * k * k), int(22 + 24 * k * k))
        rect(0, y, W, 1, rgb)
    # 远山剪影：相机锚在本机附近，世界仍正常渲染
    for layer, (base, amp, col) in enumerate(
            [(430, 26, (28, 38, 32)), (462, 18, (20, 28, 24)), (492, 12, (14, 20, 17))]):
        for x in range(W):
            h = (math.sin(x * 0.007 + layer * 1.7) * 0.6
                 + math.sin(x * 0.017 + layer * 2.3) * 0.4) * amp
            rect(x, base + h, 1, H - (base + h), col)
    # 本机载具（左下角示意）
    rect(70, 466, 46, 12, (70, 86, 66))
    rect(78, 458, 30, 9, (92, 108, 82))
    rect(112, 430, 5, 30, (120, 132, 108))
    text(64, 486, "LOCAL WORLD LOADED", (122, 146, 116), 1)


def panel():
    X, Y, PW, PH = 170, 108, 620, 310
    rect(X - 1, Y - 1, PW + 2, PH + 2, (84, 107, 76))
    rect(X, Y, PW, PH, (16, 20, 16), 0.93)
    rect(X, Y, PW, 2, (127, 191, 106))
    text(X + 12, Y + 9, "REMOTE TACTICAL CHASE", (224, 176, 80), 2)
    text(X + PW - 74, Y + 11, "M EXIT", (154, 168, 154), 1)
    text(X + 12, Y + 26, "TARGET BEYOND LOADED CHUNKS - CAMERA ANCHORED AT LOCAL PLAYER",
         (127, 143, 122), 1)

    gx, gy, gw, gh = X + 14, Y + 42, PW - 28, 176
    rect(gx, gy, gw, gh, (9, 12, 10), 0.90)
    for i in range(1, 4):
        rect(gx, gy + gh * i // 4, gw, 1, (78, 107, 74), 0.20)
    for i in range(1, 8):
        rect(gx + gw * i // 8, gy, 1, gh, (78, 107, 74), 0.20)
    ground = gy + gh - 12
    rect(gx, ground, gw, 1, (78, 107, 74), 0.45)

    range_m = 6000.0
    apogee = 240.0
    max_h = 400.0

    def project(u, h):
        return (gx + int(u * gw),
                int(ground - max(0.0, min(1.0, h / max_h)) * (gh - 18)))

    # 计划抛物线（虚线）
    prev = None
    for i in range(0, 121):
        u = i / 120.0
        boost = 110.0 * min(1.0, u / 0.05) * (1.0 - u)
        h = boost + 10.0 + 4.0 * apogee * u * (1.0 - u) * 0.86
        p = project(u, h)
        if prev and (i % 4) < 3:
            line(prev[0], prev[1], p[0], p[1], (84, 107, 76), 0.55)
        prev = p

    # 已飞轨迹（真实弹道近似：助推垂直段 + 抛物线）
    progress = 0.62
    flown = []
    for i in range(0, 130):
        u = progress * i / 129.0
        boost = 110.0 * min(1.0, u / 0.05) * (1.0 - u)
        h = boost + 10.0 + 4.0 * apogee * u * (1.0 - u) * 0.86
        h += 2.5 * math.sin(u * 46.0)   # 真实轨迹的轻微扰动
        flown.append(project(u, h))
    for a, b in zip(flown, flown[1:]):
        line(a[0], a[1], b[0], b[1], (143, 224, 122), 0.95)
    # 渐隐尾迹
    tail = flown[-16:]
    for i, (a, b) in enumerate(zip(tail, tail[1:])):
        k = i / max(1, len(tail) - 1)
        line(a[0], a[1], b[0], b[1], (255, 128 - int(60 * (1 - k)), 48),
             0.25 + 0.7 * k)

    cx, cy = flown[-1]
    disc(cx, cy, 10, (255, 208, 112), 0.20)
    disc(cx, cy, 6, (255, 176, 64), 0.42)
    for d in range(-4, 5):
        half = 4 - abs(d)
        rect(cx - half, cy + d, half * 2 + 1, 1, (242, 246, 238))
    rect(cx - 1, cy + 5, 3, 3, (255, 160, 64))

    # 发射点 / 目标
    disc(gx + 2, ground - 8, 3, (127, 191, 106), 0.9)
    tx = gx + gw - 4
    disc(tx, ground - 8, 8, (255, 80, 48), 0.25)
    disc(tx, ground - 8, 3, (224, 96, 80), 0.95)
    text(gx + 6, gy + 6, "LAUNCH", (154, 168, 154), 1)
    text(tx - 44, gy + 6, "TARGET", (154, 168, 154), 1)
    text(gx + 6, ground - 26, "400", (154, 168, 154), 1)

    # 遥测（英文近似；游戏内为中文）
    ty = gy + gh + 8
    text(X + 12, ty, "PHASE COAST   ALT 386   VEL 90M/S   TO GO 2280M",
         (232, 232, 232), 1)
    text(X + 12, ty + 14, "RANGE 6000M   FLIGHT 42.1S   ETA 30S   X 3210  Z -880",
         (154, 168, 154), 1)
    text(X + 12, ty + 28, "TRACK 62PCT   PLANNED APOGEE 240   STATUS NOMINAL",
         (127, 191, 106), 1)
    text(X + 12, ty + 46, "M TO EXIT   MOUSE FREE   WORLD RENDERS NORMALLY",
         (110, 125, 105), 1)
    return X, Y, PW, PH


def badge():
    text(360, 20, "REMOTE CHASE - TACTICAL VIEW", (127, 191, 106), 2)
    text(360, 38, "CAMERA ANCHORED - DISTANT TERRAIN SHOWN AS PROFILE",
         (224, 176, 80), 1)


def write_png():
    raw = bytearray()
    for y in range(H):
        raw.append(0)
        raw += px[y * W * 3:(y + 1) * W * 3]

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", W, H, 8, 2, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
           + chunk(b"IEND", b""))
    with open(OUT, "wb") as f:
        f.write(png)
    # 写后全量解码校验
    pos, idat = 8, bytearray()
    while pos < len(png):
        ln = struct.unpack(">I", png[pos:pos + 4])[0]
        tag = png[pos + 4:pos + 8]
        crc = struct.unpack(">I", png[pos + 8 + ln:pos + 12 + ln])[0]
        assert crc == (zlib.crc32(tag + png[pos + 8:pos + 8 + ln]) & 0xFFFFFFFF)
        if tag == b"IDAT":
            idat += png[pos + 8:pos + 8 + ln]
        pos += 12 + ln
    dec = zlib.decompress(bytes(idat))
    assert len(dec) == (1 + 3 * W) * H, "预览 PNG IDAT 截断"
    print("[remote-view] %dx%d -> %s (%d KB)" %
          (W, H, os.path.relpath(OUT, ROOT), len(png) // 1024))


def main():
    background()
    badge()
    panel()
    write_png()


if __name__ == "__main__":
    main()
