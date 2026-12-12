#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 F-14 武器面板的 26×26 像素图标（机炮 / 导弹）。

<h2>为什么不用 AI 缩图</h2>
AI 出的高清线稿缩到 32×32 后，线条只剩 1 px；而 HUD 里以 26×26 绘制时
NEAREST 采样（MC GUI 纹理默认不模糊）会直接丢掉这些 1 px 线 —— 实机表现为
「白色一团 / 灰色横条」。像素图标必须**按绘制尺寸 1:1 原生绘制**。

<h2>画法</h2>
单色白剪影 + **透明分割线**（alpha=0 的 1 px 槽）表达结构：
在深色面板上，挖空的细槽读作暗色描边，比再画一条白线更清晰，也不会糊。
26×26 的预算下每件武器只保留 3~4 条结构线（管束 / 弹体分段 / 尾翼）。

用法：
    python tools/gen_weapon_icons.py            # 覆盖 textures/gui/weapon/*.png
    python tools/gen_weapon_icons.py --preview  # 同时输出 8× 放大预览
"""

import os
import sys

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)

from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_DIR = os.path.join(ROOT, "src", "main", "resources", "assets",
                       "chinas-heavy-duty-steel-vehicles", "textures", "gui", "weapon")
PREVIEW = artifact_path("previews", "weapon_icons_preview.png", subdir="icons")

SIZE = 26
WHITE = (255, 255, 255, 255)
CLEAR = (0, 0, 0, 0)


def new_canvas():
    return Image.new("RGBA", (SIZE, SIZE), CLEAR)


def draw_gun():
    """
    M61 六管机炮（侧视，炮口朝右）。

         ██████████████████        ← 枪管束（4 槽 / 5 条白筋）
    ██▓▓████████████████████
         ██████████████████
    机匣（左）            枪管（右）
    """
    img = new_canvas()
    d = ImageDraw.Draw(img)

    # 枪管束：y 9..17 的实心条，挖 3 条水平槽（每 2 px 一条）表达 6 管
    d.rectangle([10, 9, 24, 17], fill=WHITE)
    for y in (11, 13, 15):
        d.line([(11, y), (23, y)], fill=CLEAR)

    # 机匣：x 3..10，略高（y 8..18），与枪管之间留 1 px 透明缝
    d.rectangle([3, 8, 9, 18], fill=WHITE)
    d.line([(3, 13), (9, 13)], fill=CLEAR)      # 机匣分隔（上下两半）
    d.line([(10, 8), (10, 18)], fill=CLEAR)     # 机匣/枪管分界

    # 尾部供弹口：x 1..2
    d.rectangle([1, 10, 2, 16], fill=WHITE)

    # 炮口：最右端留 1 px 缺口，读作枪口
    d.line([(24, 11), (24, 15)], fill=CLEAR)

    return img


def draw_missile():
    """
    AIM 系列空空导弹（侧视，弹头朝右）。

         ██
    ███  ███████████▌
    ███  ███████████▌
         ██
    """
    img = new_canvas()
    d = ImageDraw.Draw(img)

    # 弹体：x 4..21，y 10..16
    d.rectangle([4, 10, 21, 16], fill=WHITE)

    # 弹头：从 21 收尖到 25,13
    d.polygon([(21, 10), (25, 13), (21, 16)], fill=WHITE)

    # 尾翼：左侧上下两片（三角），与弹体之间留缝
    d.polygon([(2, 7), (5, 10), (5, 12), (2, 9)], fill=WHITE)
    d.polygon([(2, 19), (5, 16), (5, 14), (2, 17)], fill=WHITE)

    # 弹体分段：中部 1 px 竖槽（战斗部与发动机段）
    d.line([(13, 11), (13, 15)], fill=CLEAR)
    # 弹体中线：读作弹身明暗分界
    d.line([(5, 13), (20, 13)], fill=CLEAR)

    return img


def draw_tank_cannon():
    """
    120mm 坦克主炮（侧视，炮口朝右）。

    █████▌  ████████████████████
    █████▌  ████████████████████   ← 炮管（4 px 粗）+ 中段抽烟装置鼓包
    █████▌  ████████████████████
    炮尾/炮闩（左）              炮口（右）
    """
    img = new_canvas()
    d = ImageDraw.Draw(img)

    # 炮管：x 7..24，y 11..14（比机枪粗一倍，读作大口径）
    d.rectangle([7, 11, 24, 14], fill=WHITE)
    # 抽烟装置：炮管中段上下各鼓 1 px
    d.rectangle([13, 10, 17, 15], fill=WHITE)
    d.line([(13, 10), (13, 15)], fill=CLEAR)     # 鼓包左缘
    d.line([(17, 10), (17, 15)], fill=CLEAR)     # 鼓包右缘
    # 炮管明暗分界
    d.line([(8, 12), (12, 12)], fill=CLEAR)
    d.line([(18, 12), (23, 12)], fill=CLEAR)

    # 炮尾 / 炮闩：x 1..6，y 8..17
    d.rectangle([1, 8, 6, 17], fill=WHITE)
    d.line([(1, 12), (6, 12)], fill=CLEAR)       # 炮闩上下分界
    d.line([(7, 8), (7, 17)], fill=CLEAR)        # 炮尾 / 炮管分界

    # 炮口：最右端留 1 px 缺口
    d.line([(24, 12), (24, 13)], fill=CLEAR)
    return img


def draw_coax_mg():
    """
    12.7mm 并列机枪（侧视，枪口朝右）：细枪管 + 机匣 + 下方弹箱。

         ███████▌  ████████████████
         ███████▌  ████████████████
         ███████▌
         ██████        ← 弹箱（与机匣留 1 px 透明缝）
    """
    img = new_canvas()
    d = ImageDraw.Draw(img)

    # 枪管：x 11..23，y 12..13（2 px 细）
    d.rectangle([11, 12, 23, 13], fill=WHITE)
    # 枪口制退器：x 22..24，y 11..14
    d.rectangle([22, 11, 24, 14], fill=WHITE)
    d.line([(22, 11), (22, 14)], fill=CLEAR)
    d.line([(24, 12), (24, 13)], fill=CLEAR)

    # 机匣：x 3..10，y 10..15
    d.rectangle([3, 10, 10, 15], fill=WHITE)
    d.line([(3, 12), (9, 12)], fill=CLEAR)       # 机匣上盖分界
    d.line([(11, 10), (11, 15)], fill=CLEAR)     # 机匣 / 枪管分界

    # 弹箱：机匣正下方，留 1 px 透明缝
    d.rectangle([4, 17, 9, 21], fill=WHITE)
    d.line([(4, 19), (9, 19)], fill=CLEAR)       # 弹链分层
    return img


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    gun = draw_gun()
    msl = draw_missile()
    cannon = draw_tank_cannon()
    mg = draw_coax_mg()
    gun.save(os.path.join(OUT_DIR, "gun.png"))
    msl.save(os.path.join(OUT_DIR, "missile.png"))
    cannon.save(os.path.join(OUT_DIR, "tank_cannon.png"))
    mg.save(os.path.join(OUT_DIR, "coax_mg.png"))
    print("gun         ->", os.path.join(OUT_DIR, "gun.png"), gun.size)
    print("missile     ->", os.path.join(OUT_DIR, "missile.png"), msl.size)
    print("tank_cannon ->", os.path.join(OUT_DIR, "tank_cannon.png"), cannon.size)
    print("coax_mg     ->", os.path.join(OUT_DIR, "coax_mg.png"), mg.size)

    if "--preview" in sys.argv:
        scale = 10
        pad = 12
        cell = SIZE * scale
        icons = (gun, msl, cannon, mg)
        sheet = Image.new("RGBA", (cell * len(icons) + pad * (len(icons) + 1),
                                   cell + pad * 2), (18, 24, 20, 255))
        for i, icon in enumerate(icons):
            big = icon.resize((cell, cell), Image.NEAREST)
            sheet.alpha_composite(big, (pad + i * (cell + pad), pad))
        sheet.save(PREVIEW)
        print("preview ->", PREVIEW, sheet.size)


if __name__ == "__main__":
    main()
