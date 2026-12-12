# -*- coding: utf-8 -*-
"""Install the RAM-RIM116A item icon.

Source: ram_rim116a_item_32_preview.png (256x256) — verified to be an exact
8x nearest-neighbour upscale of a 32x32 icon (round-trip is bit-identical),
so downscaling with NEAREST recovers the authored pixel grid losslessly.

The item currently renders as a 3D box model (12 elements over a 256x256 UV
atlas). Switching to a flat icon means that model is archived rather than
overwritten, and the atlas is left in place so the archived model still
resolves its texture.
"""
import json
import os
import shutil

import numpy as np
from PIL import Image

SRC = ("E:/实战项目/3D模型/模组开发/制作模型/RAM-ICONS/"
       "ram_rim116a_item_32_preview.png")
ASSETS = "src/main/resources/assets/chinas-heavy-duty-steel-vehicles"
TEX = os.path.join(ASSETS, "textures/item/ram_rim116a.png")
MODEL = os.path.join(ASSETS, "models/item/ram_missile.json")
ARCHIVE = os.path.join(ASSETS, "models/item/ram_missile_3d.json")
NS = "chinas-heavy-duty-steel-vehicles"

im = Image.open(SRC).convert("RGBA")
assert im.size == (256, 256), im.size

icon = im.resize((32, 32), Image.NEAREST)
assert np.array_equal(np.array(icon.resize((256, 256), Image.NEAREST)),
                      np.array(im)), "not an exact nearest-neighbour upscale"

os.makedirs(os.path.dirname(TEX), exist_ok=True)
icon.save(TEX, format="PNG", optimize=True)

# archive the 3D model once (never clobber an existing archive)
if os.path.exists(MODEL) and not os.path.exists(ARCHIVE):
    shutil.copyfile(MODEL, ARCHIVE)

with open(MODEL, "w", encoding="utf-8") as fh:
    json.dump({
        "parent": "item/generated",
        "textures": {"layer0": f"{NS}:item/ram_rim116a"},
    }, fh, indent=2)
    fh.write("\n")

a = np.array(Image.open(TEX))
print(f"texture  {TEX}")
print(f"         {a.shape[1]}x{a.shape[0]}  mode=RGBA  "
      f"opaque={int((a[:, :, 3] == 255).sum())}  "
      f"transparent={int((a[:, :, 3] == 0).sum())}  "
      f"colors={len(np.unique(a.reshape(-1, 4), axis=0))}")
print(f"         bbox={Image.open(TEX).getbbox()}  "
      f"({os.path.getsize(TEX)} bytes)")
print(f"model    {MODEL} -> item/generated / item/ram_rim116a")
print(f"archived {ARCHIVE}")
