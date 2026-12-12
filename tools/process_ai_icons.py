#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""AI 生成素材 → Minecraft 资源后处理（依赖 Pillow）。

处理三张 GPT Image 产物：

  1. F-14 物品图标  → textures/item/f14.png           64×64，保留深色渐变感（无背景）
  2. 机炮 HUD 图标  → textures/gui/weapon/gun.png      32×32，白色线稿 + 透明底
  3. 导弹 HUD 图标  → textures/gui/weapon/missile.png  32×32，白色线稿 + 透明底

三个必须处理的坑：
  * **右下角「AI 生成 / WORKBUDDY」水印**：先裁掉右下 12% 再找主体 bbox；
  * **导弹图背景是近白 (#F5F5F5)**，与白线同色 —— 从四边 flood fill 抠除
    背景色 ±8 的连通区域，白线核心（255）和灰描边（<247）保留；
  * **主体 bbox 居中 + 统一边距**：MC 物品图标按 16 逻辑像素绘制，主体必须
    撑满画布但留 1~2 px 透明边，否则背包里贴边、HUD 里被面板边框压住。

用法：
    python tools/process_ai_icons.py
"""

import os

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)
from collections import deque

from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "build", "ai_art")

ITEM_OUT = os.path.join(ROOT, "src", "main", "resources", "assets",
                        "chinas-heavy-duty-steel-vehicles", "textures", "item", "f14.png")
PREVIEW = artifact_path("previews", "ai_icons_preview.png", subdir="icons")

F14_SRC = os.path.join(SRC, "Minecraft_mod_item_icon__an_F__2026-11-15T01-23-13.png")


def strip_watermark(img):
    """裁掉右下角水印区域（右下 14% 宽 × 10% 高）。"""
    w, h = img.size
    return img.crop((0, 0, int(w * 0.86), int(h * 0.90)))


def strip_watermark_bottom(img):
    """只裁底边 10% —— 水印在 (0.86w, 0.90h) 之后，而 F-14 主体宽到 x≈0.96w，
    裁掉右 14% 会切掉右侧翼尖。裁到 y < 0.90h 即可完整去掉水印。"""
    w, h = img.size
    return img.crop((0, 0, w, int(h * 0.90)))


def largest_component_mask(mask):
    """返回 mask 中面积最大的 4-连通域（只保留主体，丢弃背景噪点小岛）。"""
    w, h = mask.size
    src = mask.load()
    seen = bytearray(w * h)
    best = None
    best_size = 0
    for y0 in range(h):
        base = y0 * w
        for x0 in range(w):
            if seen[base + x0] or src[x0, y0] == 0:
                continue
            stack = [(x0, y0)]
            seen[base + x0] = 1
            cells = []
            while stack:
                x, y = stack.pop()
                cells.append((x, y))
                if x + 1 < w and not seen[y * w + x + 1] and src[x + 1, y]:
                    seen[y * w + x + 1] = 1
                    stack.append((x + 1, y))
                if x > 0 and not seen[y * w + x - 1] and src[x - 1, y]:
                    seen[y * w + x - 1] = 1
                    stack.append((x - 1, y))
                if y + 1 < h and not seen[(y + 1) * w + x] and src[x, y + 1]:
                    seen[(y + 1) * w + x] = 1
                    stack.append((x, y + 1))
                if y > 0 and not seen[(y - 1) * w + x] and src[x, y - 1]:
                    seen[(y - 1) * w + x] = 1
                    stack.append((x, y - 1))
            if len(cells) > best_size:
                best_size = len(cells)
                best = cells
    out = Image.new("L", (w, h), 0)
    px = out.load()
    if best is not None:
        for x, y in best:
            px[x, y] = 255
    return out


def cutout_subject(img, bg=None, tolerance=10, soften=0.6):
    """
    抠掉近纯色背景（带噪点），<b>不伤主体</b>：

      1. 前景 = 与背景色最大通道差 &gt; tolerance；
      2. 开运算（MinFilter→MaxFilter）去掉背景噪点与孤立高光；
      3. 取<b>最大连通域</b> —— 飞机本体；背景小岛全部丢弃；
      4. 从四边 flood fill「非主体」区域得到外部背景 → alpha=0；
         主体内部的暗色孔洞不连通外部，因此完整保留；
      5. 轻高斯软化 alpha，边缘抗锯齿（NEAREST 缩到 64 也不会锯齿成毛边）。

    ⛔ 不要用简单 flood fill + 固定容差：AI 背景是<b>带噪点</b>的浅灰
    （R std ≈ 18），容差小则残留满屏碎屑，容差大则从机身高光的缝隙渗进去。
    连通域法把「主体完整性」和「背景干净」同时保住。
    """
    img = img.convert("RGBA")
    w, h = img.size
    if bg is None:
        # 背景参考色 = 四角 24×24 块的中位数（避开角落可能的水印/暗角）
        for corner in ((0, 0), (w - 24, 0), (0, h - 24), (w - 24, h - 24)):
            block = img.crop((corner[0], corner[1], corner[0] + 24, corner[1] + 24))
            pixels = list(block.getdata())
            if len(pixels) >= 64:
                bg = tuple(sorted(p[c] for p in pixels)[len(pixels) // 2] for c in range(3))
                break
        if bg is None:
            bg = (244, 243, 243)

    rgb = img.convert("RGB")
    src = rgb.load()
    fg = Image.new("L", (w, h), 0)
    fp = fg.load()
    for y in range(h):
        for x in range(w):
            r, g, b = src[x, y]
            if max(abs(r - bg[0]), abs(g - bg[1]), abs(b - bg[2])) > tolerance:
                fp[x, y] = 255

    fg = fg.filter(ImageFilter.MinFilter(3)).filter(ImageFilter.MaxFilter(3))
    keep = largest_component_mask(fg)

    # 外部背景 = 从四边可达的「非 keep」像素
    kp = keep.load()
    exterior = bytearray(w * h)
    stack = []
    for x in range(w):
        for y in (0, h - 1):
            if not kp[x, y] and not exterior[y * w + x]:
                exterior[y * w + x] = 1
                stack.append((x, y))
    for y in range(h):
        for x in (0, w - 1):
            if not kp[x, y] and not exterior[y * w + x]:
                exterior[y * w + x] = 1
                stack.append((x, y))
    while stack:
        x, y = stack.pop()
        for nx, ny in ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)):
            if 0 <= nx < w and 0 <= ny < h:
                j = ny * w + nx
                if not exterior[j] and not kp[nx, ny]:
                    exterior[j] = 1
                    stack.append((nx, ny))

    alpha = Image.new("L", (w, h), 255)
    ap = alpha.load()
    for y in range(h):
        base = y * w
        for x in range(w):
            if exterior[base + x]:
                ap[x, y] = 0
    if soften > 0:
        alpha = alpha.filter(ImageFilter.GaussianBlur(soften))
    img.putalpha(alpha)
    return img


def bbox_alpha(img, threshold=8):
    """按 alpha 找主体包围盒；全透明时返回 None。"""
    a = img.getchannel("A")
    return a.point(lambda v: 255 if v > threshold else 0).getbbox()


def fit_square(img, size, pad_ratio=0.04):
    """主体 bbox → 居中正方形画布（透明边距）→ LANCZOS 缩放。"""
    box = bbox_alpha(img)
    if box is None:
        raise SystemExit("主体全透明，检查源图")
    subject = img.crop(box)
    sw, sh = subject.size
    side = int(max(sw, sh) * (1.0 + pad_ratio * 2.0))
    canvas = Image.new("RGBA", (side, side), (0, 0, 0, 0))
    canvas.paste(subject, ((side - sw) // 2, (side - sh) // 2), subject)
    return canvas.resize((size, size), Image.LANCZOS)


def knock_out_flat_background(img, tolerance=8):
    """
    从四边 flood fill 抠除与角落同色的连通区域（用于近白背景的白线稿）。

    只清理「与角落像素亮度差 ≤ tolerance」的连通区；线条核心（255）与
    灰描边（≈220）都保留 —— 后者是白线在浅背景上唯一可见的轮廓。
    """
    img = img.convert("RGBA")
    w, h = img.size
    px = img.load()

    corners = [(0, 0), (w - 1, 0), (0, h - 1), (w - 1, h - 1)]
    seeds = []
    for cx, cy in corners:
        r, g, b, a = px[cx, cy]
        seeds.append((r, g, b))

    def matches(x, y, ref):
        r, g, b, a = px[x, y]
        if a == 0:
            return True
        return (abs(r - ref[0]) <= tolerance
                and abs(g - ref[1]) <= tolerance
                and abs(b - ref[2]) <= tolerance)

    visited = bytearray(w * h)
    queue = deque()
    for i, (cx, cy) in enumerate(corners):
        if matches(cx, cy, seeds[i]):
            queue.append((cx, cy))

    while queue:
        x, y = queue.popleft()
        idx = y * w + x
        if visited[idx]:
            continue
        visited[idx] = 1
        r, g, b, a = px[x, y]
        # 取最近角落色作为参考；四角色一般同色，用第一个角落即可
        if not matches(x, y, seeds[0]):
            continue
        px[x, y] = (r, g, b, 0)
        for nx, ny in ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)):
            if 0 <= nx < w and 0 <= ny < h and not visited[ny * w + nx]:
                queue.append((nx, ny))

    return img


def knock_out_by_luminance(img, max_luma):
    """
    按亮度全局抠除暗背景（用于带噪点的深灰底白线稿）。

    flood fill 对 AI 生成的「噪点底」无效：背景并非严格纯色，容差内的
    只清掉一部分，剩下整片黑白杂色。白线稿是「暗底 + 亮线」的单峰分布，
    直接按亮度阈值切更稳：线核心 255、灰描边 &gt;180 都保留。
    """
    img = img.convert("RGBA")
    px = img.load()
    w, h = img.size
    for y in range(h):
        for x in range(w):
            r, g, b, a = px[x, y]
            luma = 0.299 * r + 0.587 * g + 0.114 * b
            if luma < max_luma:
                px[x, y] = (r, g, b, 0)
    return img


def main():

    # ---- 1. F-14 物品图标 ----
    # 透明背景：AI 生成的是带噪点的浅灰底，且体素机身高光（~253）与背景（~243）
    # 只差 10 —— 简单阈值/flood fill 都会打穿或残留。改用「开运算 + 最大连通域」
    # 抠图（见 cutout_subject）：主体完整、背景全清。
    f14 = Image.open(F14_SRC).convert("RGBA")
    f14 = strip_watermark_bottom(f14)
    f14 = cutout_subject(f14, bg=(244, 243, 243), tolerance=10, soften=0.6)
    f14 = fit_square(f14, 64, pad_ratio=0.02)
    os.makedirs(os.path.dirname(ITEM_OUT), exist_ok=True)
    f14.save(ITEM_OUT)
    print("item icon   ->", ITEM_OUT, f14.size)

    # ---- 预览图：棋盘格（验证透明）+ 深色底两联，6× 放大 ----
    scale = 6
    cell = 64 * scale
    gap = 12
    pw = cell * 2 + gap * 3
    ph = cell + gap * 2
    preview = Image.new("RGBA", (pw, ph), (18, 24, 20, 255))

    # 左：棋盘格（透明处会露出灰白格）
    checker = Image.new("RGBA", (cell, cell), (200, 200, 200, 255))
    cd = ImageDraw.Draw(checker)
    step = cell // 8
    for cy in range(0, cell, step):
        for cx in range(0, cell, step):
            if ((cx // step) + (cy // step)) % 2 == 0:
                cd.rectangle([cx, cy, cx + step - 1, cy + step - 1], fill=(150, 150, 150, 255))
    big = f14.resize((cell, cell), Image.NEAREST)
    checker.alpha_composite(big)
    preview.alpha_composite(checker, (gap, gap))

    # 右：深色底（等同游戏内背包/创造栏）
    dark = Image.new("RGBA", (cell, cell), (26, 30, 36, 255))
    dark.alpha_composite(f14.resize((cell, cell), Image.NEAREST))
    preview.alpha_composite(dark, (gap * 2 + cell, gap))

    preview.save(PREVIEW)
    print("preview     ->", PREVIEW, preview.size)


if __name__ == "__main__":
    main()
