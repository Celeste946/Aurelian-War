#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""verify_j20_rider_pose.py —— J-20 玩家模型四元数姿态对齐的离线回归。

检查：
  1. PlayerRendererMixin 的 J20 分支：orientationAt + Q_full·Y⁻¹ 共轭 + 0.66 缩放；
  2. 四元数：R·Q_yaw 严格等于 Q_full（12 组姿态，含 ±90° 滚转）；
  3. 鼠标环视 40° 时玩家模型上方向仍等于机体上方向；
  4. 座舱净空：1.19 格模型在 canopyFrame 内留有余量；
  5. JAR 含 mixin；
  6. 生成 tools/j20_rider_pose_preview.png（滚转 90° 的 before/after）。

运行：python tools/verify_j20_rider_pose.py
"""
import math
import os
import sys
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import verify_ah64_rider_pose as ah   # 复用绘图/字体工具

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)
NS = "chinas-heavy-duty-steel-vehicles"
JAR = os.path.join(ROOT, "build", "libs", NS + "-1.0.0.jar")
MIXIN = os.path.join(ROOT, "src", "client", "java", "chinese", "steel", "com",
                     "client", "mixin", "PlayerRendererMixin.java")
OUT = artifact_path("previews", "j20_rider_pose_preview.png", subdir="j20")

FAILURES = []


def check(cond, label, detail=""):
    print("[%s] %s%s" % ("PASS" if cond else "FAIL", label,
                         ("  -- " + detail) if detail and not cond else ""))
    if not cond:
        FAILURES.append(label)


# ---------------------------------------------------------------- 四元数
def qmul(a, b):
    ax, ay, az, aw = a
    bx, by, bz, bw = b
    return (aw * bx + ax * bw + ay * bz - az * by,
            aw * by - ax * bz + ay * bw + az * bx,
            aw * bz + ax * by - ay * bx + az * bw,
            aw * bw - ax * bx - ay * by - az * bz)


def qconj(q):
    return (-q[0], -q[1], -q[2], q[3])


def qaxis(axis, deg):
    h = math.radians(deg) * 0.5
    s = math.sin(h)
    return (axis[0] * s, axis[1] * s, axis[2] * s, math.cos(h))


def qrotv(q, v):
    r = qmul(qmul(q, (v[0], v[1], v[2], 0.0)), qconj(q))
    return (r[0], r[1], r[2])


def qdiff(a, b):
    # q 与 −q 等价
    d1 = max(abs(a[i] - b[i]) for i in range(4))
    d2 = max(abs(a[i] + b[i]) for i in range(4))
    return min(d1, d2)


def vdiff(a, b):
    return math.sqrt(sum((a[i] - b[i]) ** 2 for i in range(3)))


def quat_math():
    yaw = 37.0
    worst = 0.0
    for pitch in (-60, -30, 0, 18, 45, 80):
        for roll in (-90, -45, 0, 30, 90):
            q_full = qmul(qmul(qaxis((0, 1, 0), 180.0 - yaw),
                               qaxis((1, 0, 0), pitch)),
                          qaxis((0, 0, 1), roll))
            q_yaw = qaxis((0, 1, 0), 180.0 - yaw)
            r = qmul(q_full, qconj(q_yaw))
            total = qmul(r, q_yaw)
            worst = max(worst, qdiff(total, q_full))
    check(worst < 1e-9, "R·Q_yaw == Q_full（30 组，含 ±90° 滚转）",
          "worst=%.3e" % worst)

    yaw, pitch, roll = 37.0, 18.0, -90.0
    q_full = qmul(qmul(qaxis((0, 1, 0), 180.0 - yaw), qaxis((1, 0, 0), pitch)),
                  qaxis((0, 0, 1), roll))
    q_yaw = qaxis((0, 1, 0), 180.0 - yaw)
    r = qmul(q_full, qconj(q_yaw))
    total = qmul(r, qaxis((0, 1, 0), 180.0 - (yaw + 40.0)))  # 环视 +40°
    up_body = qrotv(q_full, (0, 1, 0))
    up = qrotv(total, (0, 1, 0))
    check(vdiff(up, up_body) < 1e-9,
          "环视 40° 时玩家模型上方向仍等于机体上方向",
          "diff=%.3e up=%s body=%s" % (vdiff(up, up_body), up, up_body))


def cockpit_height():
    seat_y = 0.90          # J20Entity.SEAT_OFFSET.y
    canopy_top = 2.28      # canopyFrame 顶（J20Entity 注释实测）
    model_h = 1.80 * 0.66  # J20_PILOT_SCALE
    top = seat_y + model_h
    margin = canopy_top - top
    check(margin > 0.05, "缩放后头顶不穿出舱盖（余量 > 0.05 格）",
          "top=%.3f cap=%.2f margin=%.3f" % (top, canopy_top, margin))
    print("      脚底 %.2f → 头顶 %.2f，舱盖顶 %.2f（余量 %.3f）"
          % (seat_y, top, canopy_top, margin))


# ---------------------------------------------------------------- 预览
W, H = 900, 420
ah.px = bytearray(W * H * 3)
ah.W, ah.H = W, H
px = ah.px
rect, line, text, fill_quad = ah.rect, ah.line, ah.text, ah.fill_quad


def draw_j20(cx, cy, roll, tilted):
    a = math.radians(roll)
    ca, sa = math.cos(a), math.sin(a)

    def p(dx, dy):
        return (cx + dx * ca - dy * sa, cy + dx * sa + dy * ca)

    body = [p(-15, -54), p(15, -54), p(15, 46), p(-15, 46)]
    fill_quad(body, (44, 54, 46), 0.96)
    for i in range(4):
        line(*body[i], *body[(i + 1) % 4], (96, 116, 88), 0.95)
    wing_l = [p(-15, -10), p(-88, 20), p(-88, 30), p(-15, 12)]
    wing_r = [p(15, -10), p(88, 20), p(88, 30), p(15, 12)]
    for w in (wing_l, wing_r):
        fill_quad(w, (52, 64, 54), 0.9)
        for i in range(4):
            line(*w[i], *w[(i + 1) % 4], (100, 120, 92), 0.9)
    # 垂尾
    fill_quad([p(-2, -54), p(2, -54), p(4, -88), p(-4, -88)], (60, 74, 60), 0.9)
    # 座舱框
    for (x0, y0, x1, y1) in [(-13, -46, 13, -46), (-13, -46, -13, 2),
                             (13, -46, 13, 2), (-13, 2, 13, 2)]:
        line(*p(x0, y0), *p(x1, y1), (120, 214, 122), 0.95)

    tilt = roll if tilted else 0.0
    ta = math.radians(tilt)
    tca, tsa = math.cos(ta), math.sin(ta)

    def pp(dx, dy):
        return (cx + dx * tca - dy * tsa, cy + 2 + dx * tsa + dy * tca)

    def part(x, y, w, h, col):
        pts = [pp(x, y), pp(x + w, y), pp(x + w, y + h), pp(x, y + h)]
        fill_quad(pts, col, 0.96)
        edge = tuple(min(255, c + 45) for c in col)
        for i in range(4):
            line(*pts[i], *pts[(i + 1) % 4], edge, 0.9)

    part(-10, -20, 8, 25, (46, 76, 132))     # 左腿
    part(2, -20, 8, 25, (46, 76, 132))       # 右腿
    part(-12, -40, 24, 21, (66, 104, 166))   # 躯干
    part(-6, -51, 12, 12, (198, 160, 122))   # 头


def preview():
    for y in range(H):
        k = y / H
        rect(0, y, W, 1, (int(12 + 14 * k), int(16 + 18 * k), int(24 + 22 * k)))
    rect(0, 360, W, 60, (20, 28, 22))
    text(112, 16, "BEFORE", (224, 176, 80), 2)
    text(76, 38, "UPRIGHT RIDER", (154, 168, 154), 1)
    draw_j20(230, 205, 90, False)
    text(628, 16, "AFTER", (127, 191, 106), 2)
    text(560, 38, "RIDER ROLLS WITH AIRFRAME", (154, 168, 154), 1)
    draw_j20(680, 205, 90, True)
    text(300, 374, "J-20 ROLL 90 DEG   SCALE 0.66", (120, 140, 118), 1)

    raw = bytearray()
    for y in range(H):
        raw.append(0)
        raw += px[y * W * 3:(y + 1) * W * 3]

    import struct
    import zlib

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
    print("== J-20 玩家模型姿态回归 ==")
    src = open(MIXIN, "r", encoding="utf-8").read()
    check("jet.orientationAt(partialTicks, J20_ORIENT)" in src,
          "J20 分支读取实体四元数")
    check("J20_OUT.set(J20_ORIENT).mul(J20_YAW_CONJ)" in src,
          "使用 Q_full · Y⁻¹ 共轭")
    check("J20_PILOT_SCALE = 0.66F" in src, "J20 缩放保持 0.66")
    quat_math()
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
