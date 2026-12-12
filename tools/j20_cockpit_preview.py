#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 座舱内部贴图核对：把 j-20_glow.png 按不同合成语义叠到 j20.png 上，
渲染「卸掉座舱盖」的机头视角，用来判断新图与既有 UV / 美术是否对得上。

用法：
    python tools/j20_cockpit_preview.py
输出：
    build/reports/j20_cockpit_base.png      现有图集
    build/reports/j20_cockpit_alpha.png     内部图按 alpha 叠加（半透明覆盖）
    build/reports/j20_cockpit_opaque.png    内部图不透明覆盖（当作重绘版）
"""
import json
import os
import sys

from artifact_paths import artifact_dir, artifact_path  # noqa: E402

from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import render_model_preview as R  # noqa: E402
from upscale_texture import read_png  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MESH = os.path.join(ROOT, r"src/main/resources/assets/chinas-heavy-duty-steel-vehicles/entity/j20_mesh.json")
BASE = os.path.join(ROOT, r"src/main/resources/assets/chinas-heavy-duty-steel-vehicles/textures/entity/j20.png")
GLOW = os.path.join(ROOT, r"src/main/resources/assets/j-20/j-20_glow.png")
OUT = artifact_dir("reports", "render")
TMP = os.path.join(OUT, "_j20_tex_%s.png")


def compose(mode):
    base = Image.open(BASE).convert("RGBA")
    glow = Image.open(GLOW).convert("RGBA")
    if mode == "base":
        return base
    if mode == "alpha":                       # 半透明覆盖：等价于 TRANSLUCENT 混合
        out = base.copy()
        out.alpha_composite(glow)
        return out
    if mode == "opaque":                      # 只按 alpha>8 当遮罩，内容不透明写入
        out = base.copy()
        px = out.load()
        gp = glow.load()
        w, h = glow.size
        for y in range(h):
            for x in range(w):
                r, g, b, a = gp[x, y]
                if a > 8:
                    px[x, y] = (r, g, b, 255)
        return out
    raise SystemExit(mode)


def main():
    import argparse
    ap = argparse.ArgumentParser()
    ap.add_argument("--mesh", default=MESH)
    ap.add_argument("--tex", default=None, help="不给则按 base/alpha/opaque 三种合成各出一张")
    ap.add_argument("--out", default=os.path.join(OUT, "j20_cockpit"))
    ap.add_argument("--yaw", type=float, default=180.0)
    ap.add_argument("--pitch", type=float, default=42.0)
    args = ap.parse_args()

    os.makedirs(OUT, exist_ok=True)
    doc = json.load(open(args.mesh, encoding="utf-8"))
    parts = {p["name"]: p for p in doc["parts"]}
    # 卸掉座舱盖，否则玻璃会把内部盖住（正式渲染里它是 20% 透明）
    for k in ("canopy", "canopyFrame"):
        parts.pop(k, None)

    modes = [args.tex] if args.tex else ["base", "alpha", "opaque"]
    for mode in modes:
        if args.tex:
            tmp, tag = args.tex, "custom"
        else:
            tmp = TMP % mode
            compose(mode).save(tmp)
            tag = mode
        tw, th, tex = read_png(tmp)
        R.render_game(parts, tw, th, tex, "%s_%s.png" % (args.out, tag),
                      size=(1400, 800), yaw_deg=args.yaw, pitch_deg=args.pitch,
                      skip=(), tube_deg=0.0)
        print("wrote", "%s_%s.png" % (args.out, tag))


if __name__ == "__main__":
    main()
