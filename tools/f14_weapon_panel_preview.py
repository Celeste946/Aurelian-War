#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""F-14 右下角武器面板的版式与过渡动画预览（依赖 Pillow）。

用与 F14WeaponPanel **完全相同的常量** 合成三种状态：

    状态 A（blend=0）：机炮选中 —— 左边框全白、图标全亮、指示条在左
    状态 B（blend=0.5）：切换中 —— 两格半亮、指示条在中间
    状态 C（blend=1）：导弹选中 —— 右边框全白、图标全亮、指示条在右

⚠️ 几何复算，不是实机截图：字体用 PIL 位图字体近似 MC 字体，
   面板底色/边框 alpha 与 Java 侧一致（0x28 底 / 0x44→0xFF 边框）。
"""

import os

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)

from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TEX = os.path.join(ROOT, "src", "main", "resources", "assets",
                   "chinas-heavy-duty-steel-vehicles", "textures", "gui", "weapon")
OUT = artifact_path("previews", "f14_weapon_panel_preview.png", subdir="hud")

# ---- 与 F14WeaponPanel 一致 ----
PANEL = 38
GAP = 5
MARGIN = 12
ICON = 26

# 预览画布（模拟 960×540 GUI，取右下角局部放大 4×）
GUI_W, GUI_H = 960, 540
CROP_W, CROP_H = 170, 96
SCALE = 4


def frame(draw, x, y, w, h, color):
    draw.line([(x, y), (x + w - 1, y)], fill=color)
    draw.line([(x, y + h - 1), (x + w - 1, y + h - 1)], fill=color)
    draw.line([(x, y), (x, y + h - 1)], fill=color)
    draw.line([(x + w - 1, y), (x + w - 1, y + h - 1)], fill=color)


def draw_panel(canvas, draw, font, x, y, icon, tag, ammo, sel, pulse=0.0):
    # 透明底（黑 16%）
    draw.rectangle([x, y, x + PANEL - 1, y + PANEL - 1], fill=(0, 0, 0, 40))

    border_alpha = int(0x44 + (0xFF - 0x44) * sel)
    glow = int(90 * (sel * 0.5 + pulse))
    if glow > 0:
        frame(draw, x - 1, y - 1, PANEL + 2, PANEL + 2, (255, 255, 255, glow))
    frame(draw, x, y, PANEL, PANEL, (255, 255, 255, border_alpha))

    # 图标（按 sel 压暗：50% → 100%）
    lum = 0.62 + 0.38 * sel
    icon_img = icon.copy()
    alpha = icon_img.getchannel("A")
    tinted = Image.new("RGBA", icon_img.size, (255, 255, 255, 255))
    tinted.putalpha(alpha.point(lambda v: int(v * lum)))
    canvas.alpha_composite(tinted, (x + (PANEL - ICON) // 2, y + 2))

    # 顶部标签
    la = int(0x70 + 0x8F * sel)
    draw.text((x + (PANEL - draw.textlength(tag, font=font)) / 2, y - 11),
              tag, font=font, fill=(221, 238, 221, la))
    # 弹药数（右下）
    color = (221, 255, 221, int(0x90 + 0x6F * sel)) if ammo > 0 else (255, 90, 74, 255)
    draw.text((x + PANEL - 2 - draw.textlength(str(ammo), font=font), y + PANEL - 10),
              str(ammo), font=font, fill=color)


def render_state(gun_icon, msl_icon, font, blend):
    # 只渲染右下角局部，再放大
    img = Image.new("RGBA", (GUI_W, GUI_H), (26, 34, 30, 255))
    draw = ImageDraw.Draw(img)
    x0 = GUI_W - MARGIN - PANEL * 2 - GAP
    y0 = GUI_H - MARGIN - PANEL

    draw_panel(img, draw, font, x0, y0, gun_icon, "M61", 660, 1.0 - blend)
    draw_panel(img, draw, font, x0 + PANEL + GAP, y0, msl_icon, "AAM", 16, blend)

    # 指示条
    bar_x = round(x0 + blend * (PANEL + GAP))
    draw.rectangle([bar_x, y0 + PANEL + 3, bar_x + PANEL - 1, y0 + PANEL + 4],
                   fill=(255, 255, 255, 255))

    crop = img.crop((GUI_W - CROP_W, GUI_H - CROP_H, GUI_W, GUI_H))
    return crop.resize((CROP_W * SCALE, CROP_H * SCALE), Image.NEAREST)


def main():
    gun_icon = Image.open(os.path.join(TEX, "gun.png")).convert("RGBA")
    msl_icon = Image.open(os.path.join(TEX, "missile.png")).convert("RGBA")
    font = ImageFont.load_default()

    states = [
        ("GUN selected (blend=0)", 0.0),
        ("transition (blend=0.5)", 0.5),
        ("MISSILE selected (blend=1)", 1.0),
    ]
    panels = [render_state(gun_icon, msl_icon, font, b) for _, b in states]

    pad = 10
    pw, ph = panels[0].size
    sheet = Image.new("RGBA", (pw + pad * 2, ph * 3 + pad * 4), (12, 16, 14, 255))
    for i, p in enumerate(panels):
        sheet.alpha_composite(p, (pad, pad + i * (ph + pad)))
    sheet.save(OUT)
    print("OK ->", OUT, sheet.size)
    for label, _ in states:
        print("  -", label)


if __name__ == "__main__":
    main()
