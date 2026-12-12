#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""j20_gear_bay_preview.py —— J-20 起落架收起位离线渲染验证。

对齐 J20Renderer.drawSpun 语义：T(pivot)·R(axis,θ)·T(−pivot)，再整体平移。
对比「放下态 / 当前收起参数 / 候选收起参数」多视角渲染图。

用法：
    python tools/j20_gear_bay_preview.py
输出：tools/preview/j20_gear/*.png
"""
import json
import math
import os

from artifact_paths import artifact_dir, artifact_path  # noqa: E402
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from render_model_preview import render_game
from upscale_texture import read_png

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MESH = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/entity/j20_mesh.json")
TEX = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/textures/entity/j20.png")
OUT_DIR = artifact_dir("previews", "j20/gear")

GEAR_FOLD_DEG = 92.0

doc = json.load(open(MESH, encoding="utf-8"))
tw, th, tex = read_png(TEX)
BASE = {p["name"]: p for p in doc["parts"]}

GEAR_PARTS = ("gearF", "gearL", "gearR")
DOOR_PARTS = ("doorF", "doorL", "doorR")


def transform_part(part, deg, dx, dy, dz=0.0):
    """绕 pivot 转 deg（真实 axis），再平移 (dx, dy, dz)。返回新 part 副本。"""
    px, py, pz = part["pivot"]
    ax, ay, az = part["axis"]
    L = math.sqrt(ax * ax + ay * ay + az * az)
    ax, ay, az = ax / L, ay / L, az / L
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    d = list(part["data"])
    for o in range(0, len(d), 8):
        x, y, z = d[o] - px, d[o + 1] - py, d[o + 2] - pz
        nx, ny, nz = d[o + 5], d[o + 6], d[o + 7]
        for src, dst in (((x, y, z), 0), ((nx, ny, nz), 5)):
            vx, vy, vz = src
            dot = vx * ax + vy * ay + vz * az
            cx = ay * vz - az * vy
            cy = az * vx - ax * vz
            cz = ax * vy - ay * vx
            d[o + dst + 0] = vx * c + cx * s + ax * dot * (1 - c) + px + dx
            d[o + dst + 1] = vy * c + cy * s + ay * dot * (1 - c) + py + dy
            d[o + dst + 2] = vz * c + cz * s + az * dot * (1 - c) + pz + dz
    q = dict(part)
    q["data"] = d
    return q


def build(gear_f_lift, gear_side_dx, gear_side_dy, name_suffix):
    """gear=1（完全收起）。doorL/R 跳绘、doorF 关闭 95°（与现渲染器一致）。"""
    parts = {k: v for k, v in BASE.items() if k not in GEAR_PARTS and k not in DOOR_PARTS}
    parts["gearF"] = transform_part(BASE["gearF"], -GEAR_FOLD_DEG, 0.0, gear_f_lift)
    parts["gearL"] = transform_part(BASE["gearL"], GEAR_FOLD_DEG, gear_side_dx, gear_side_dy)
    parts["gearR"] = transform_part(BASE["gearR"], GEAR_FOLD_DEG, -gear_side_dx, gear_side_dy)
    parts["doorF"] = transform_part(BASE["doorF"], -95.0, 0.0, 0.0)
    # 正侧视（看机身侧面凸起）+ 左前下仰视（看机腹裸露）+ 正下方仰视
    render_game(parts, tw, th, tex, os.path.join(OUT_DIR, f"retract_{name_suffix}.png"),
                yaw_deg=90, pitch_deg=0)
    render_game(parts, tw, th, tex, os.path.join(OUT_DIR, f"retract_{name_suffix}_2.png"),
                yaw_deg=30, pitch_deg=-35)
    render_game(parts, tw, th, tex, os.path.join(OUT_DIR, f"retract_{name_suffix}_3.png"),
                yaw_deg=90, pitch_deg=-15)


def build_down():
    """放下态基准（gear=0，门全绘）。"""
    parts = dict(BASE)
    render_game(parts, tw, th, tex, os.path.join(OUT_DIR, "down.png"), yaw_deg=90, pitch_deg=0)
    render_game(parts, tw, th, tex, os.path.join(OUT_DIR, "down_2.png"), yaw_deg=30, pitch_deg=-35)
    render_game(parts, tw, th, tex, os.path.join(OUT_DIR, "down_3.png"), yaw_deg=90, pitch_deg=-15)


def build_final():
    """最终落码参数（与 J20Renderer 一致）：主起内移0.6+前移1.2（不上提）；前起内移0.2+上提0.25；
    主舱门板常绘。含俯视角专项检查（轮子穿出机背）。"""
    parts = {k: v for k, v in BASE.items() if k not in GEAR_PARTS}
    parts["gearF"] = transform_part(BASE["gearF"], -GEAR_FOLD_DEG, 0.20, 0.25)
    parts["gearL"] = transform_part(BASE["gearL"], GEAR_FOLD_DEG, 0.60, 0.0, -1.20)
    parts["gearR"] = transform_part(BASE["gearR"], GEAR_FOLD_DEG, -0.60, 0.0, -1.20)
    parts["doorF"] = transform_part(BASE["doorF"], -95.0, 0.0, 0.0)
    render_game(parts, tw, th, tex, os.path.join(OUT_DIR, "final.png"), yaw_deg=90, pitch_deg=0)
    render_game(parts, tw, th, tex, os.path.join(OUT_DIR, "final_2.png"), yaw_deg=30, pitch_deg=-35)
    render_game(parts, tw, th, tex, os.path.join(OUT_DIR, "final_3.png"), yaw_deg=90, pitch_deg=-15)
    # 俯视：pitch>0 = 相机在上方，检查轮子是否穿出机背
    render_game(parts, tw, th, tex, os.path.join(OUT_DIR, "final_top.png"), yaw_deg=0, pitch_deg=55)
    render_game(parts, tw, th, tex, os.path.join(OUT_DIR, "final_top_2.png"), yaw_deg=90, pitch_deg=60)


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    build_down()
    build(0.25, 0.0, 0.0, "current")        # 当前：前起上提0.25，主起无平移
    build(0.25, 0.40, 0.40, "cand_a")       # 候选A：主起内移0.40+上提0.40
    build(0.55, 0.30, 0.40, "cand_b")       # 候选B：另加前起上提0.55
    build_final()
    print("done ->", OUT_DIR)


if __name__ == "__main__":
    main()
