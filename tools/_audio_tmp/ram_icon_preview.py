# -*- coding: utf-8 -*-
"""Visual check: how the 32x32 icon reads at 1x, at GUI size, and in a slot."""
import os

import numpy as np
from PIL import Image, ImageDraw

TEX = ("src/main/resources/assets/chinas-heavy-duty-steel-vehicles/"
       "textures/item/ram_rim116a.png")
OUT = "tools/_audio_tmp/ram_icon_check.png"

icon = Image.open(TEX).convert("RGBA")
assert icon.size == (32, 32)

# what the GPU effectively shows at 16x16 GUI size: box-filter of 2x2 blocks
gui = icon.resize((16, 16), Image.BOX)

# a vanilla-ish slot: 18x18 light grey with bevel
slot = Image.new("RGBA", (18, 18), (139, 139, 139, 255))
d = ImageDraw.Draw(slot)
d.rectangle([0, 0, 17, 17], outline=(55, 55, 55, 255))
d.line([1, 1, 16, 1], fill=(255, 255, 255, 60))
slot.alpha_composite(gui, (1, 1))

ZOOM = 8
panels = [
    ("texture 32x32", icon.resize((32 * ZOOM, 32 * ZOOM), Image.NEAREST)),
    ("gui 16x16 (box)", gui.resize((16 * ZOOM, 16 * ZOOM), Image.NEAREST)),
    ("in slot 18x18", slot.resize((18 * ZOOM, 18 * ZOOM), Image.NEAREST)),
]

pad, label_h = 16, 22
w = sum(p.width for _, p in panels) + pad * (len(panels) + 1)
h = max(p.height for _, p in panels) + pad * 2 + label_h
canvas = Image.new("RGBA", (w, h), (24, 28, 33, 255))
draw = ImageDraw.Draw(canvas)

x = pad
for label, p in panels:
    draw.text((x, pad - 4), label, fill=(190, 202, 212, 255))
    canvas.alpha_composite(p, (x, pad + label_h))
    x += p.width + pad

canvas.save(OUT)
print("saved", OUT, canvas.size)
print("icon alpha coverage: %.1f%%" % (100 * np.mean(np.array(icon)[:, :, 3] > 0)))
