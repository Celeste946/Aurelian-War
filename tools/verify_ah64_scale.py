#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""verify_ah64_scale.py —— AH-64 整体缩放的离线回归（零第三方依赖）。

检查：
  1. MODEL_SCALE 是唯一缩放源，碰撞箱/座位/枪口/火箭/打桨/剔除盒/渲染/相机
     全部乘同一系数（没有遗留魔数）；
  2. 放大后的几何数值：旋翼直径、机身长/高、座舱眼位/盖顶/玩家头顶余量、
     第三人称距离、碰撞箱、打桨半径；
  3. 生成 tools/ah64_scale_preview.png（放大前后同比例轮廓 + 玩家身高参照）。

运行：python tools/verify_ah64_scale.py
"""
import math
import os
import re
import struct
import sys
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
try:
    import icbm_remote_view_preview as rv
    FONT = rv.FONT
except Exception:
    FONT = {}

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)
ENTITY = os.path.join(ROOT, "src", "main", "java", "chinese", "steel", "com",
                      "entity", "Ah64Entity.java")
RENDERER = os.path.join(ROOT, "src", "client", "java", "chinese", "steel", "com",
                        "client", "render", "Ah64Renderer.java")
CAMERA = os.path.join(ROOT, "src", "client", "java", "chinese", "steel", "com",
                      "client", "mixin", "CameraMixin.java")
PILOT = os.path.join(ROOT, "src", "client", "java", "chinese", "steel", "com",
                     "client", "mixin", "PlayerRendererMixin.java")
OUT = artifact_path("previews", "ah64_scale_preview.png", subdir="ah64")

FAILURES = []


def check(cond, label, detail=""):
    print("[%s] %s%s" % ("PASS" if cond else "FAIL", label,
                         ("  -- " + detail) if detail and not cond else ""))
    if not cond:
        FAILURES.append(label)


# ---------------------------------------------------------------- 绘图
W, H = 900, 420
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
    for _ in range(4096):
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


def text(x, y, s, rgb, scale=1):
    for i, ch in enumerate(s.upper()):
        for row, bits in enumerate(FONT.get(ch, FONT.get(" ", []))):
            for col, b in enumerate(bits):
                if b == "1":
                    rect(x + (i * 6 + col) * scale, y + row * scale,
                         scale, scale, rgb)


def draw_side(cx, cy, length_m, height_m, scale_px, rgb, label):
    """侧视轮廓：机身 + 尾梁 + 旋翼 + 尾桨 + 1.8 格玩家参照。"""
    L = length_m * scale_px
    Hh = height_m * scale_px
    x0 = cx - L * 0.5
    y0 = cy - Hh
    # 尾梁
    rect(x0, y0 + Hh * 0.42, L * 0.36, Hh * 0.20, rgb, 0.55)
    # 机身
    rect(x0 + L * 0.30, y0 + Hh * 0.30, L * 0.44, Hh * 0.42, rgb, 0.72)
    # 机鼻
    line(x0 + L * 0.74, y0 + Hh * 0.30, x0 + L * 0.86, y0 + Hh * 0.44, rgb, 0.9)
    line(x0 + L * 0.86, y0 + Hh * 0.44, x0 + L * 0.74, y0 + Hh * 0.72, rgb, 0.9)
    # 旋翼
    line(cx - L * 0.30, y0 + Hh * 0.06, cx + L * 0.22, y0 + Hh * 0.06, rgb, 0.9)
    line(cx - L * 0.04, y0 + Hh * 0.06, cx - L * 0.04, y0 + Hh * 0.30, rgb, 0.7)
    # 尾桨
    line(x0 + L * 0.04, y0 + Hh * 0.24, x0 + L * 0.04, y0 + Hh * 0.62, rgb, 0.8)
    # 起落架
    line(x0 + L * 0.50, y0 + Hh * 0.72, x0 + L * 0.50, y0 + Hh, rgb, 0.8)
    line(x0 + L * 0.58, y0 + Hh * 0.72, x0 + L * 0.58, y0 + Hh, rgb, 0.8)
    # 玩家身高参照（1.8 格）
    ph = 1.8 * scale_px
    line(x0 - 14, y0 + Hh - ph, x0 - 14, y0 + Hh, (198, 160, 122), 0.9)
    line(x0 - 18, y0 + Hh, x0 - 10, y0 + Hh, (198, 160, 122), 0.9)
    text(cx - 40, y0 - 20, label, rgb, 1)


def preview(base_long, base_high, rotor_old, rotor_new, scale):
    for y in range(H):
        k = y / H
        rect(0, y, W, 1, (int(12 + 14 * k), int(16 + 18 * k), int(24 + 22 * k)))
    rect(0, 340, W, 80, (20, 28, 22))
    sp = 21.0     # 21 px / 格
    text(60, 18, "BEFORE", (224, 176, 80), 2)
    text(40, 40, "%.1f X %.1f  ROTOR %.1f" % (base_long, base_high, rotor_old),
         (154, 168, 154), 1)
    draw_side(220, 300, base_long, base_high, sp, (150, 168, 140), "OLD")
    text(520, 18, "AFTER", (127, 191, 106), 2)
    text(500, 40, "%.1f X %.1f  ROTOR %.1f" %
         (base_long * scale, base_high * scale, rotor_new), (154, 168, 154), 1)
    draw_side(700, 300, base_long * scale, base_high * scale, sp,
              (127, 200, 110), "NEW")
    text(250, 362, "AH-64 MODEL SCALE %.2f   COLLISION %.1f   CAMERA %.1f"
         % (scale, 3.0 * scale, 10.0 * scale), (120, 140, 118), 1)
    text(250, 380, "PLAYER 1.8 M REFERENCE (AMBER BAR)", (120, 140, 118), 1)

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
    dec = zlib.decompress(png[png.index(b"IDAT") + 4:png.index(b"IEND") - 8])
    assert len(dec) == (1 + 3 * W) * H
    print("[preview] %dx%d -> %s (%d KB)" %
          (W, H, os.path.relpath(OUT, ROOT), len(png) // 1024))


def main():
    print("== AH-64 整体缩放回归 ==")
    ent = open(ENTITY, "r", encoding="utf-8").read()
    m = re.search(r"MODEL_SCALE\s*=\s*([0-9.]+)D", ent)
    check(m is not None, "解析到 MODEL_SCALE")
    scale = float(m.group(1)) if m else 1.0
    check(scale > 1.0, "确实放大了（MODEL_SCALE > 1）", "scale=%.2f" % scale)

    need = [
        ("WIDTH = 3.0F * (float) MODEL_SCALE", "碰撞箱宽度随缩放"),
        ("HEIGHT = 3.0F * (float) MODEL_SCALE", "碰撞箱高度随缩放"),
        ("return 3.75D * MODEL_SCALE;", "座位前移随缩放"),
        ("0.60D * MODEL_SCALE + 1.62D * (MODEL_SCALE - 1.0D)", "座位高度含眼高补偿"),
        ("ROTOR_HUB_Y = 2.8714D * MODEL_SCALE", "旋翼毂随缩放"),
        ("GUN_PIVOT_Y = 1.3644D * MODEL_SCALE", "机炮枢轴随缩放"),
        ("GUN_BARREL = 0.26D * MODEL_SCALE", "炮管长度随缩放"),
        ("ROTOR_STRIKE_RADIUS = 4.6D * MODEL_SCALE", "旋翼打桨半径随缩放"),
        ("sign * 2.05D * MODEL_SCALE", "火箭发射点随缩放"),
        ("5.9D * s", "剔除盒随缩放"),
    ]
    for needle, label in need:
        check(needle in ent, label)

    ren = open(RENDERER, "r", encoding="utf-8").read()
    check("pose.scale(s, s, s)" in ren and "Ah64Entity.MODEL_SCALE" in ren,
          "渲染模型整体缩放")
    check("4.0F * (float) Ah64Entity.MODEL_SCALE" in ren, "阴影半径随缩放")
    cam = open(CAMERA, "r", encoding="utf-8").read()
    check("10.0D * Ah64Entity.MODEL_SCALE" in cam, "第三人称相机距离随缩放")
    pilot = open(PILOT, "r", encoding="utf-8").read()
    check("AH64_PILOT_SCALE = 0.84F" in pilot
          and "0.84F *" not in pilot, "玩家模型保持世界尺寸（不随座舱放大）")

    # ---- 几何数值 ----
    long0, high0, rotor0 = 12.44, 3.76, 11.0
    seat_y = 0.60 * scale + 1.62 * (scale - 1.0)
    cap = 2.24 * scale
    eye = seat_y + 1.62
    head = seat_y + 1.80 * 0.84
    print("      机身 %.2f → %.2f 格；高 %.2f → %.2f；旋翼 %.1f → %.1f"
          % (long0, long0 * scale, high0, high0 * scale, rotor0, rotor0 * scale))
    print("      座舱：脚底 %.2f 眼 %.2f 盖顶 %.2f 头顶 %.2f（余量 %.3f）"
          % (seat_y, eye, cap, head, cap - head))
    check(abs(eye - cap) < 0.06, "眼睛仍贴在盖顶附近（±0.06 格）",
          "eye=%.3f cap=%.3f" % (eye, cap))
    check(head < cap - 0.05, "玩家头顶仍在盖内（余量 > 0.05）",
          "head=%.3f cap=%.3f" % (head, cap))
    check(3.0 * scale > 3.0, "碰撞箱已增大", "%.2f" % (3.0 * scale))

    preview(long0, high0, rotor0, rotor0 * scale, scale)
    print("== %d failure(s) ==" % len(FAILURES))
    return 1 if FAILURES else 0


if __name__ == "__main__":
    raise SystemExit(main())
