#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""gen_pl_item_icons.py —— 由 PL 导弹网格直接生成 16×16 物品图标。

与 `render_item_icon_from_mesh.py` 同一渲染器（逐面一致，图标 = 游戏内模型），
差别只在出图流程：

  1. 正交侧视（yaw=90 → 弹头朝屏幕右）渲染 128×128；
  2. 逆时针旋转 90° → 弹头朝上（与既有 aim9 / aim120 / pl10 / pl15 图标同向）；
  3. 按 alpha 包围盒裁切后**各向异性**拉进 14×14（四周留 1 px）：
     真实弹体长径比 13:1，等比缩到 16 px 只剩 1 px 宽的白条（实测），
     与既有导弹图标一样把径向放大，弹体 / 弹翼才读得出来；
  4. 预乘 alpha 的 BOX 降采样（与 `pack_item_icons.py` 同一口径，
     避免 1 px 结构线在 NEAREST 采样下丢失）。

用法：
    python tools/gen_pl_item_icons.py                 # 生成 pl11 / pl12
    python tools/gen_pl_item_icons.py --only pl10     # 指定型号
"""

import argparse
import os
import sys

from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from render_item_icon_from_mesh import load, render  # noqa: E402
from upscale_texture import write_png  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ENT = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/entity")
TEX = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/textures/entity")
OUT = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/textures/item")

# 既有导弹物品图标均为 16×16（aim9 / aim120 / pl10 / pl15），保持一致。
SIZE = 16
MARGIN = 1
SS_SIZE = 128
DEFAULT = ["pl11", "pl12"]


def rotate_ccw90(rgba, size):
    """逆时针旋转 90°（弹头由朝右转为朝上）。"""
    out = bytearray(size * size * 4)
    for y in range(size):
        for x in range(size):
            si = (y * size + x) * 4
            dx, dy = y, size - 1 - x
            di = (dy * size + dx) * 4
            out[di:di + 4] = rgba[si:si + 4]
    return out


def to_image(rgba, size):
    return Image.frombytes("RGBA", (size, size), bytes(rgba))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", action="append")
    ap.add_argument("--yaw", type=float, default=90.0)
    ap.add_argument("--pitch", type=float, default=10.0)
    ap.add_argument("--ambient", type=float, default=0.58)
    ap.add_argument("--rim", type=float, default=0.35)
    args = ap.parse_args()
    names = args.only or DEFAULT

    os.makedirs(OUT, exist_ok=True)
    inner = SIZE - 2 * MARGIN
    for name in names:
        parts, tw, th, tex = load(os.path.join(ENT, name + "_mesh.json"),
                                  os.path.join(TEX, name + ".png"))
        big = render(parts, tw, th, tex, SS_SIZE, args.yaw, args.pitch, fill=0.92,
                     rim_strength=args.rim, ambient=args.ambient)
        img = to_image(rotate_ccw90(big, SS_SIZE), SS_SIZE)
        box = img.getbbox()
        if box is None:
            raise SystemExit("%s 渲染结果为空" % name)
        cropped = img.crop(box)
        # RGBa = 预乘 alpha；BOX = 面积平均，边缘不会发黑
        small = cropped.convert("RGBa").resize((inner, inner), Image.BOX).convert("RGBA")
        canvas = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
        canvas.paste(small, (MARGIN, MARGIN))
        path = os.path.join(OUT, name + "_missile.png")
        write_png(path, SIZE, SIZE, bytearray(canvas.tobytes()))
        print("[icon] %s %dx%d ← %s_mesh.json（裁切 %s）"
              % (os.path.relpath(path, ROOT), SIZE, SIZE, name, box))


if __name__ == "__main__":
    main()
