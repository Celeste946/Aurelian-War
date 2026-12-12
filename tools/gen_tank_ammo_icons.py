#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""gen_tank_ammo_icons.py —— 由写实源图烘坦克弹药物品图标。

两个作业（`--only` 可单跑）：

  * `tank_shell`   —— **所有坦克通用的主炮炮弹**。源图是两发竖直并排的 120mm 炮弹，
    只取**第二发**（橄榄绿破甲弹头那一发，用户指定「图中第三个」）；第一发穿甲弹不用。
  * `tank_mg_belt` —— 12.7mm 机枪弹链（黄铜弹壳 + 钢链节）。

流程（与 `gen_pl_item_icons.py` 同一降采样口径）：
  1. 抹掉右下角 AI 水印区（否则会被当成前景拉进包围盒）；
  2. 从四条边界做**连通**泛洪抠白底 —— 只去与边界相连的近白像素，
     弹体上的金属高光 / 黄铜反光不会被误抠（逐像素阈值法会一起吃掉）；
  3. 需要时按列空隙把源图拆成多个部件，按作业取其中一个；
  4. 按 alpha 包围盒裁切 → **各向异性**拉进 inner×inner（炮弹长径比 1:4 ~ 1:6，
     等比缩到 16 px 只有 2~3 px 宽，读不出弹种；纵向撑满、横向按 stretch 放大）；
  5. 预乘 alpha 的 BOX 降采样（1 px 结构线在 NEAREST 下会丢）；
  6. 对比 / 饱和度提升 + 调色板量化（量化前把透明区填成主体均值色，
     否则预乘后的纯黑会占掉调色板名额，主体被拉灰）。

16 px 版本**不加描边**（14×14 里描边挤掉结构像素、反而更糊）；
32 px 版本加 1 px 深色描边，浅色箱子格里轮廓更清楚。

用法：
    python tools/gen_tank_ammo_icons.py                        # 两个作业，16×16
    python tools/gen_tank_ammo_icons.py --size 32 --outline    # 32×32（带描边）
    python tools/gen_tank_ammo_icons.py --only tank_shell
"""

import argparse
import os
from collections import deque

import numpy as np
from PIL import Image, ImageEnhance

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
GEN = os.path.join(ROOT, "generated-images")
OUT = os.path.join(
    ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/textures/item")
PREVIEW = os.path.join(ROOT, "artifacts/icons")

SIZE = 16
MARGIN = 1
BG_TOL = 30      # 与纯白的最大通道差
BG_SAT = 0.10    # 饱和度上限（近白 + 低饱和才算背景候选）

# name → (源图, 取第几个部件（None = 整张一个部件）, 横向放大系数)
JOBS = {
    "tank_shell": (
        "Two_separate_120mm_tank_main_g_2026-12-05T14-47-37.png", 1, 2.4),
    "tank_mg_belt": (
        "A_single_military_12_7mm_heavy_2026-12-05T14-56-04.png", None, 1.0),
}


def key_background(rgb):
    """边界泛洪抠白底，返回 0/255 的 alpha 掩码（HxW uint8）。"""
    h, w, _ = rgb.shape
    arr = rgb.astype(np.int16)
    diff = 255 - arr.min(axis=2)
    mx = arr.max(axis=2).astype(np.float32)
    mn = arr.min(axis=2).astype(np.float32)
    sat = np.where(mx > 0, (mx - mn) / np.maximum(mx, 1.0), 0.0)
    candidate = (diff <= BG_TOL) & (sat <= BG_SAT)

    bg = np.zeros((h, w), dtype=bool)
    q = deque()
    for x in range(w):
        for y in (0, h - 1):
            if candidate[y, x] and not bg[y, x]:
                bg[y, x] = True
                q.append((y, x))
    for y in range(h):
        for x in (0, w - 1):
            if candidate[y, x] and not bg[y, x]:
                bg[y, x] = True
                q.append((y, x))
    while q:
        y, x = q.popleft()
        for dy, dx in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            ny, nx = y + dy, x + dx
            if 0 <= ny < h and 0 <= nx < w and candidate[ny, nx] and not bg[ny, nx]:
                bg[ny, nx] = True
                q.append((ny, nx))
    return np.where(bg, 0, 255).astype(np.uint8)


def split_columns(alpha, min_gap=8):
    """按列占用把掩码拆成若干 (x0, x1) 段；段间空隙 >= min_gap 才算分开。"""
    occupied = (alpha > 0).any(axis=0)
    runs = []
    start = None
    for x, on in enumerate(occupied):
        if on and start is None:
            start = x
        elif not on and start is not None:
            runs.append([start, x])
            start = None
    if start is not None:
        runs.append([start, len(occupied)])
    merged = []
    for r in runs:
        if merged and r[0] - merged[-1][1] < min_gap:
            merged[-1][1] = r[1]
        else:
            merged.append(r)
    return [(a, b) for a, b in merged if b - a >= 8]


def polish(canvas, contrast, saturation, colors, outline):
    """对比 / 饱和度提升 + 调色板量化 + 可选 1 px 深色描边。"""
    arr = np.asarray(canvas).astype(np.float32)
    a = arr[..., 3]
    opaque = a > 200.0
    rgb = arr[..., :3].copy()
    if opaque.any():
        rgb[~opaque] = rgb[opaque].mean(axis=0)
    img = Image.fromarray(rgb.astype(np.uint8), "RGB")
    img = ImageEnhance.Contrast(img).enhance(contrast)
    img = ImageEnhance.Color(img).enhance(saturation)
    img = img.quantize(colors=colors, method=Image.MEDIANCUT,
                       dither=Image.NONE).convert("RGB")
    out = np.dstack([np.asarray(img), a.astype(np.uint8)])

    if outline:
        alpha = out[..., 3] > 0
        edge = np.zeros_like(alpha)
        edge[1:, :] |= alpha[:-1, :]
        edge[:-1, :] |= alpha[1:, :]
        edge[:, 1:] |= alpha[:, :-1]
        edge[:, :-1] |= alpha[:, 1:]
        ring = edge & ~alpha
        out[ring] = (18, 20, 14, 255)
    return Image.fromarray(out, "RGBA")


def build_icon(part, size, stretch, contrast, saturation, colors, outline):
    """单个部件 → size×size 图标。"""
    margin = MARGIN if size <= 16 else MARGIN * 2
    inner = size - 2 * margin
    cw, ch = part.size
    th = inner
    tw = int(round(inner * (cw / ch) * stretch))
    tw = max(3, min(inner, tw))
    small = part.convert("RGBa").resize((tw, th), Image.BOX).convert("RGBA")
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    canvas.paste(small, (margin + (inner - tw) // 2, margin))
    return polish(canvas, contrast, saturation, colors, outline)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", action="append", choices=sorted(JOBS))
    ap.add_argument("--size", type=int, default=SIZE)
    ap.add_argument("--contrast", type=float, default=1.40)
    ap.add_argument("--saturation", type=float, default=1.35)
    ap.add_argument("--colors", type=int, default=16)
    ap.add_argument("--outline", action="store_true", default=False)
    args = ap.parse_args()

    names = args.only or sorted(JOBS)
    size = args.size
    os.makedirs(OUT, exist_ok=True)
    os.makedirs(PREVIEW, exist_ok=True)
    scale = max(4, 128 // size)
    tiles = []

    for name in names:
        src_name, part_index, stretch = JOBS[name]
        src = Image.open(os.path.join(GEN, src_name)).convert("RGB")
        w, h = src.size
        src.paste((255, 255, 255), (int(w * 0.84), int(h * 0.90), w, h))   # 水印区
        alpha = key_background(np.asarray(src))
        img = Image.fromarray(np.dstack([np.asarray(src), alpha]), "RGBA")

        if part_index is None:
            part = img
            origin = "整图"
        else:
            runs = split_columns(alpha)
            if part_index >= len(runs):
                raise SystemExit("%s：源图只拆出 %d 个部件：%s" % (name, len(runs), runs))
            x0, x1 = runs[part_index]
            part = img.crop((x0, 0, x1, h))
            origin = "部件 %d（列 %d..%d）" % (part_index, x0, x1)

        box = part.getbbox()
        if box is None:
            raise SystemExit("%s 抠底后为空" % name)
        part = part.crop(box)
        icon = build_icon(part, size, stretch, args.contrast,
                          args.saturation, args.colors, args.outline)
        suffix = "" if size == 16 else "_%d" % size
        path = os.path.join(OUT, name + suffix + ".png")
        icon.save(path)
        print("[icon] %s %dx%d ← %s %s（裁切 %s）"
              % (os.path.relpath(path, ROOT), size, size, src_name, origin, box))
        tiles.append(icon)
        if size == 16:
            part.resize((96, max(1, int(96 * part.size[1] / part.size[0]))),
                        Image.LANCZOS).save(os.path.join(PREVIEW, name + "_src.png"))

    # 预览：放大 + 深 / 浅底对照
    big = [t.resize((size * scale, size * scale), Image.NEAREST) for t in tiles]
    sheet = Image.new("RGBA", (len(big) * (size * scale + 8) * 2 + 8,
                               size * scale + 16), (0, 0, 0, 0))
    x = 8
    for icon in big:
        for bgc in ((28, 28, 32, 255), (198, 198, 198, 255)):
            tile = Image.new("RGBA", icon.size, bgc)
            tile.alpha_composite(icon)
            sheet.paste(tile, (x, 8))
            x += size * scale + 8
    tag = "" if size == 16 else "_%d" % size
    sheet.save(os.path.join(PREVIEW, "tank_ammo%s_preview.png" % tag))
    print("[preview] artifacts/icons/tank_ammo%s_preview.png" % tag)


if __name__ == "__main__":
    main()
