#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""verify_ah64_rider_pose.py —— AH-64 玩家模型姿态对齐的离线回归（零第三方依赖）。

检查：
  1. PlayerRendererMixin 的 AH-64 分支、共轭旋转、缩放常量；
  2. 共轭矩阵 R = Y·X·Z·Y⁻¹ 与原版 Y 相乘后严格等于机体 Y·X·Z（36 组）；
  3. 鼠标环视偏移下，玩家模型「上方向」仍等于机体上方向；
  4. 缩放后头顶高度 ≤ 座舱盖顶并留余量；
  5. JAR 内含 mixin 类；
  6. 生成 tools/ah64_rider_pose_preview.png（第三人称 before/after）。

运行：python tools/verify_ah64_rider_pose.py
"""
import math
import os
import re
import struct
import sys
import zipfile
import zlib

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
try:
    import icbm_remote_view_preview as rv   # 复用完整 5x7 字库
    FONT = rv.FONT
except Exception:                            # 字库缺失时退化为空（仅影响预览）
    FONT = {}

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)
NS = "chinas-heavy-duty-steel-vehicles"
JAR = os.path.join(ROOT, "build", "libs", NS + "-1.0.0.jar")
MIXIN = os.path.join(ROOT, "src", "client", "java", "chinese", "steel", "com",
                     "client", "mixin", "PlayerRendererMixin.java")
ENTITY = os.path.join(ROOT, "src", "main", "java", "chinese", "steel", "com",
                      "entity", "AbstractAircraftEntity.java")
AH64 = os.path.join(ROOT, "src", "main", "java", "chinese", "steel", "com",
                    "entity", "Ah64Entity.java")
OUT = artifact_path("previews", "ah64_rider_pose_preview.png", subdir="ah64")

FAILURES = []


def check(cond, label, detail=""):
    print("[%s] %s%s" % ("PASS" if cond else "FAIL", label,
                         ("  -- " + detail) if detail and not cond else ""))
    if not cond:
        FAILURES.append(label)


# ---------------------------------------------------------------- 3x3 矩阵
def rot_x(deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    return [[1, 0, 0], [0, c, -s], [0, s, c]]


def rot_y(deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    return [[c, 0, s], [0, 1, 0], [-s, 0, c]]


def rot_z(deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    return [[c, -s, 0], [s, c, 0], [0, 0, 1]]


def mul(a, b):
    return [[sum(a[i][k] * b[k][j] for k in range(3)) for j in range(3)]
            for i in range(3)]


def transpose(a):
    return [[a[j][i] for j in range(3)] for i in range(3)]


def apply(m, v):
    return [sum(m[i][k] * v[k] for k in range(3)) for i in range(3)]


def max_diff(a, b):
    return max(abs(a[i][j] - b[i][j]) for i in range(3) for j in range(3))


def pose_math():
    worst = 0.0
    for pitch in (-45, -20, 0, 12, 35, 60):
        for roll in (-60, -30, -12, 0, 15, 45):
            body_yaw = 37.0
            entity_yaw = body_yaw
            y = rot_y(180.0 - body_yaw)
            x = rot_x(pitch)
            z = rot_z(roll)
            r = mul(mul(mul(y, x), z), transpose(y))
            total = mul(r, rot_y(180.0 - entity_yaw))
            expected = mul(mul(y, x), z)
            worst = max(worst, max_diff(total, expected))
    check(worst < 1e-9, "共轭旋转 + 原版 Y == 机体 Y·X·Z（36 组）",
          "worst=%.3e" % worst)

    body_yaw, entity_yaw = 37.0, 77.0      # 鼠标环视 +40°
    pitch, roll = 12.0, -30.0
    y = rot_y(180.0 - body_yaw)
    r = mul(mul(mul(y, rot_x(pitch)), rot_z(roll)), transpose(y))
    total = mul(r, rot_y(180.0 - entity_yaw))
    body_up = apply(mul(mul(y, rot_x(pitch)), rot_z(roll)), [0, 1, 0])
    up = apply(total, [0, 1, 0])
    err = math.sqrt(sum((up[i] - body_up[i]) ** 2 for i in range(3)))
    check(err < 1e-9, "鼠标环视 40° 时玩家模型上方向仍等于机体上方向",
          "err=%.3e up=%s body=%s" % (err, up, body_up))


def cockpit_height():
    """从 Ah64Entity.MODEL_SCALE 现算座舱几何，缩放调整后无需手改常量。"""
    ent = open(AH64, "r", encoding="utf-8").read()
    m = re.search(r"MODEL_SCALE\s*=\s*([0-9.]+)D", ent)
    s = float(m.group(1)) if m else 1.0
    seat_y = 0.60 * s + 1.62 * (s - 1.0)
    cap_top = 2.24 * s
    model_h = 1.80
    scale = 0.84
    top = seat_y + model_h * scale
    margin = cap_top - top
    check(margin > 0.05, "缩放后头顶不穿出座舱盖（余量 > 0.05 格）",
          "top=%.3f cap=%.2f margin=%.3f" % (top, cap_top, margin))
    print("      MODEL_SCALE %.2f：脚底 %.2f → 头顶 %.2f，盖顶 %.2f（余量 %.3f）"
          % (s, seat_y, top, cap_top, margin))


# ---------------------------------------------------------------- 预览图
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


def fill_quad(pts, rgb, a=1.0):
    ys = [p[1] for p in pts]
    for y in range(int(min(ys)), int(max(ys)) + 1):
        xs = []
        for i in range(len(pts)):
            x0, y0 = pts[i]
            x1, y1 = pts[(i + 1) % len(pts)]
            if (y0 <= y < y1) or (y1 <= y < y0):
                xs.append(x0 + (y - y0) * (x1 - x0) / (y1 - y0))
        xs.sort()
        for i in range(0, len(xs) - 1, 2):
            rect(int(xs[i]), y, max(1, int(xs[i + 1] - xs[i])), 1, rgb, a)


def draw_heli(cx, cy, roll, tilted):
    """后视示意：机身 + 短翼 + 旋翼 + 座舱框 + 玩家模型。"""
    a = math.radians(roll)
    ca, sa = math.cos(a), math.sin(a)

    def p(dx, dy):
        return (cx + dx * ca - dy * sa, cy + dx * sa + dy * ca)

    body = [p(-52, -32), p(52, -32), p(52, 36), p(-52, 36)]
    fill_quad(body, (34, 44, 38), 0.96)
    for i in range(4):
        line(*body[i], *body[(i + 1) % 4], (96, 116, 88), 0.95)
    line(*p(-92, -2), *p(-52, -2), (112, 130, 102), 0.9)
    line(*p(52, -2), *p(92, -2), (112, 130, 102), 0.9)
    line(*p(-118, -56), *p(118, -56), (166, 182, 152), 0.6)
    line(*p(0, -56), *p(0, -34), (124, 140, 114), 0.8)
    # 座舱框：亮绿，明显区别于机身
    for (x0, y0, x1, y1) in [(-30, -28, 30, -28), (-30, -28, -30, 10),
                             (30, -28, 30, 10), (-30, 10, 30, 10)]:
        line(*p(x0, y0), *p(x1, y1), (120, 214, 122), 0.95)

    # 玩家：脚底在机体 (0, 10)，1.8 格 ≈ 62px
    tilt = roll if tilted else 0.0
    ta = math.radians(tilt)
    tca, tsa = math.cos(ta), math.sin(ta)

    def pp(dx, dy):
        return (cx + dx * tca - dy * tsa, cy + 10 + dx * tsa + dy * tca)

    def part(x, y, w, h, col):
        pts = [pp(x, y), pp(x + w, y), pp(x + w, y + h), pp(x, y + h)]
        fill_quad(pts, col, 0.96)
        edge = tuple(min(255, c + 45) for c in col)
        for i in range(4):
            line(*pts[i], *pts[(i + 1) % 4], edge, 0.9)

    part(-11, -24, 9, 34, (46, 76, 132))     # 左腿
    part(2, -24, 9, 34, (46, 76, 132))       # 右腿
    part(-13, -50, 26, 28, (66, 104, 166))   # 躯干
    part(-7, -64, 14, 15, (198, 160, 122))   # 头


def preview():
    for y in range(H):
        k = y / H
        rect(0, y, W, 1, (int(12 + 14 * k), int(16 + 18 * k), int(24 + 22 * k)))
    rect(0, H - 46, W, 46, (20, 28, 22))

    text(120, 16, "BEFORE", (224, 176, 80), 2)
    text(74, 38, "UPRIGHT RIDER", (154, 168, 154), 1)
    draw_heli(225, 200, -30, False)

    text(622, 16, "AFTER", (127, 191, 106), 2)
    text(560, 38, "RIDER LEANS WITH AIRFRAME", (154, 168, 154), 1)
    draw_heli(675, 200, -30, True)

    text(318, H - 24, "AH-64 ROLL -30 DEG   SCALE 0.84", (120, 140, 118), 1)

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
    dec = zlib.decompress(png[png.find(b"IDAT") + 4:png.find(b"IEND") - 8])
    assert len(dec) == (1 + 3 * W) * H
    print("[preview] %dx%d -> %s (%d KB)" %
          (W, H, os.path.relpath(OUT, ROOT), len(png) // 1024))


def main():
    print("== AH-64 玩家模型姿态回归 ==")
    src = open(MIXIN, "r", encoding="utf-8").read()
    check("Ah64Entity" in src and "AH64_PILOT_SCALE = 0.84F" in src,
          "PlayerRendererMixin 含 AH-64 分支与缩放常量")
    check("BODY_YAW_CONJ.set(BODY_YAW).conjugate()" in src
          and "BODY_OUT.set(BODY_YAW).mul(BODY_ROT).mul(BODY_YAW_CONJ)" in src,
          "使用 Y·X·Z·Y⁻¹ 共轭旋转")
    check("Mth.rotLerp(partialTicks, heli.yRotO, heli.getYRot())" in src,
          "用机体插值 yaw 作为共轭基准")
    ent = open(ENTITY, "r", encoding="utf-8").read()
    check("positionRider" in ent
          and "bodyOffset(0.0D, this.seatY(), -this.seatForward())" in ent,
          "positionRider 已按完整机体变换放置乘客")
    check("cockpitEyeOffset" in ent, "第一人称眼位走机体变换")

    pose_math()
    cockpit_height()

    if os.path.isfile(JAR):
        with zipfile.ZipFile(JAR) as z:
            names = set(z.namelist())
        check("chinese/steel/com/client/mixin/PlayerRendererMixin.class" in names,
              "JAR 含 PlayerRendererMixin")
    else:
        check(False, "产物 JAR 存在", JAR)

    preview()
    print("== %d failure(s) ==" % len(FAILURES))
    return 1 if FAILURES else 0


if __name__ == "__main__":
    raise SystemExit(main())
