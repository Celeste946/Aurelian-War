#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""OrbitCamera 几何复算与 360° 环绕示意（依赖 Pillow）。

用与 OrbitCamera **完全相同的公式** 验证三件事：

  1. 偏移方向 `dir = (cosP·sinY, sinP, −cosP·cosY)` 是单位向量；
  2. 相机与目标点的距离恒为 DISTANCE（球面轨迹，360° 无死角）；
  3. `setRotation(yaw, pitch)` 与「看向目标」严格等价 —— 即
     `−dir == MC 视线方向(yaw, pitch)`（这是相机不需要额外 look-at 反解的证明）。

同时输出一张俯视示意图：飞机居中、绕机 360° 的相机轨迹与 8 个方位角的视线。

用法：
    python tools/orbit_camera_check.py   # → build/orbit_camera_check.png
"""

import math
import os

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)

from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = artifact_path("previews", "orbit_camera_check.png", subdir="camera")

DISTANCE = 18.0
PITCH_LIMIT = 85.0


def dir_of(yaw_deg, pitch_deg):
    """相机相对目标的方向（yaw 0 = 机尾正后方）。"""
    y = math.radians(yaw_deg)
    p = math.radians(pitch_deg)
    cp = math.cos(p)
    return (cp * math.sin(y), math.sin(p), -cp * math.cos(y))


def mc_view(yaw_deg, pitch_deg):
    """MC 视线方向公式（pitch 正 = 低头）。"""
    y = math.radians(yaw_deg)
    p = math.radians(pitch_deg)
    cp = math.cos(p)
    return (-cp * math.sin(y), -math.sin(p), cp * math.cos(y))


def verify():
    ok = True
    max_norm_err = 0.0
    max_dist_err = 0.0
    max_view_err = 0.0

    for yaw in range(0, 360, 5):
        for pitch in range(-85, 86, 5):
            d = dir_of(yaw, pitch)
            norm = math.sqrt(sum(c * c for c in d))
            max_norm_err = max(max_norm_err, abs(norm - 1.0))

            # 相机位置 = 目标 + dir*D → 距离 = |dir*D| = D
            pos = tuple(c * DISTANCE for c in d)
            dist = math.sqrt(sum(c * c for c in pos))
            max_dist_err = max(max_dist_err, abs(dist - DISTANCE))

            # 看向目标：视线 = -dir 应与 MC(camYaw=yaw, camPitch=pitch) 一致
            look = tuple(-c for c in d)
            view = mc_view(yaw, pitch)
            err = math.sqrt(sum((a - b) ** 2 for a, b in zip(look, view)))
            max_view_err = max(max_view_err, err)

    print("单元向量误差  max|‖dir‖-1|      = %.3e" % max_norm_err)
    print("球面距离误差  max||pos|-DIST|     = %.3e" % max_dist_err)
    print("朝向一致性    max‖-dir - view‖    = %.3e" % max_view_err)
    ok = max_norm_err < 1e-9 and max_dist_err < 1e-9 and max_view_err < 1e-9
    print("结论:", "PASS" if ok else "FAIL")
    return ok


def draw_diagram():
    """俯视示意：飞机居中，相机轨迹为半径 18 的圆，画 8 个方位角。"""
    S = 720
    cx, cy = S // 2, S // 2
    scale = 12.0          # 1 格 = 12 px → 半径 18 格 = 216 px
    img = Image.new("RGBA", (S, S), (14, 18, 22, 255))
    d = ImageDraw.Draw(img)

    # 网格
    for g in range(0, S, 36):
        d.line([(g, 0), (g, S)], fill=(24, 30, 36, 255))
        d.line([(0, g), (S, g)], fill=(24, 30, 36, 255))

    r = int(DISTANCE * scale)
    # 轨迹圆
    d.ellipse([cx - r, cy - r, cx + r, cy + r], outline=(70, 96, 78, 255), width=2)
    # 半径标注
    d.line([(cx, cy), (cx + r, cy)], fill=(58, 78, 64, 255), width=1)

    # 飞机俯视剪影（简化的 F-14：机身 + 后掠翼 + 双垂尾）
    body = [(cx, cy - 26), (cx + 7, cy + 10), (cx + 4, cy + 30), (cx - 4, cy + 30),
            (cx - 7, cy + 10)]
    d.polygon(body, fill=(196, 204, 210, 255))
    d.polygon([(cx - 6, cy - 6), (cx - 70, cy + 26), (cx - 74, cy + 34),
               (cx - 10, cy + 14)], fill=(170, 180, 188, 255))
    d.polygon([(cx + 6, cy - 6), (cx + 70, cy + 26), (cx + 74, cy + 34),
               (cx + 10, cy + 14)], fill=(170, 180, 188, 255))
    d.polygon([(cx - 22, cy + 24), (cx - 14, cy + 30), (cx - 14, cy + 38),
               (cx - 22, cy + 34)], fill=(150, 160, 170, 255))
    d.polygon([(cx + 22, cy + 24), (cx + 14, cy + 30), (cx + 14, cy + 38),
               (cx + 22, cy + 34)], fill=(150, 160, 170, 255))

    # 8 个方位角：相机位置 + 指向飞机的视线
    labels = {0: "yaw 0° (tail)", 90: "90°", 180: "180° (nose)", 270: "270°"}
    for yaw in range(0, 360, 45):
        dx, _, dz = dir_of(yaw, 14.0)   # 俯视投影用水平分量
        px = cx + dx * r
        py = cy + dz * r                # 屏幕 y = 世界 z
        col = (255, 214, 120, 255) if yaw in labels else (120, 160, 130, 255)
        d.ellipse([px - 5, py - 5, px + 5, py + 5], fill=col)
        d.line([(px, py), (cx + (px - cx) * 0.18, cy + (py - cy) * 0.18)],
               fill=(90, 120, 96, 255), width=1)
        text = {0: "tail", 90: "90°", 180: "nose", 270: "270°"}.get(yaw, "")
        if text:
            d.text((px + 8, py - 6), text, fill=col)

    d.text((16, 16), "OrbitCamera: yaw 360°, pitch ±85°, distance %.0f blocks" % DISTANCE,
           fill=(170, 200, 176, 255))
    d.text((16, 34), "F-14 length 13.8 / span 14 -> framed at ~80% height",
           fill=(120, 150, 128, 255))
    img.save(OUT)
    print("diagram ->", OUT)


def main():
    ok = verify()
    draw_diagram()
    if not ok:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
