#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""AI 生成图 → 物品图标（64×64，透明底），通用深/浅底抠图。

为什么不用 ``process_ai_icons.py`` 的 f14 管线直接套：那张图是<b>单色浅底</b>，
本批 AI 输出的第一版是<b>棋盘格两色底</b>，且机身最亮像素 (246,249,251) 与
浅格 (252,251,250) 只差 6 —— 任何颜色阈值都会把机身高光打成筛子。改用第二版
<b>纯深底</b>（实测边框亮度 51~55，σ≈0.9）后，抠图才有可靠判据。

算法要点：

  1. **背景参考色**取四边 32px 条带的中位色，容差按条带 std 自适应 —— 深底/浅底
     同一套代码，不用手填色值；
  2. **外部背景 = 接触图像边界的背景候选连通域**，而不是简单 flood fill：
     AI 在机翼与机身之间、机头下方画了比底色更暗的投影（30~50 < 51），暗侧必须
     一律算背景，否则图标上会多出几块矩形肉体；机身内部的暗部（座舱玻璃、进气道
     内壁）虽同样暗，但不接触边界，判不回背景；
  3. **只填小洞**（≤4000px）把被包围的暗部补回不透明。⛔ 不能无条件
     ``binary_fill_holes``：机翼后缘 + 机身 + 平尾在 2D 投影里围出数万像素的封闭
     空隙，全填会让机翼下方长出一块实心；
  4. **边缘去背景污染**（matte decontamination）：抗锯齿边缘像素是「机身色 × a
     + 深底色 × (1−a)」，直接缩到 64 会带一圈黑边 —— 按已知底色反解
     ``C = (P − (1−a)·bg) / a``；
  5. **64px polish**：对比拉伸 + UnsharpMask + 边缘环压暗（反解会把翼缘提亮，
     缩到 64 变成一圈白描边，深色物品栏里像发光贴纸）。

用法：
    python tools/gen_f22_item_icon.py --src <ai图>.png --out .../textures/item/f22.png \
        --preview build/previews/icons/f22_icon_preview.png
"""

import argparse
import os
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFilter
from scipy import ndimage

# 右下角 WORKBUDDY 水印起点 y ≈ 0.94h；机头最低到 0.80h，裁 0.90 两边都安全
WATERMARK_CROP = 0.90
BAND = 32


def crop_watermark(img):
    w, h = img.size
    return img.crop((0, 0, w, int(h * WATERMARK_CROP)))


def bg_reference(rgb):
    """四边 32px 条带的中位色 + 噪声水平（std），排除水印造成的离群值。"""
    bands = [rgb[:BAND, :, :], rgb[-BAND:, :, :], rgb[:, :BAND, :], rgb[:, -BAND:, :]]
    px = np.concatenate([b.reshape(-1, 3) for b in bands], axis=0).astype(np.float32)
    bg = np.median(px, axis=0)
    # 只用靠近中位色的像素估噪声，水印/主体边缘不参与
    d = np.abs(px - bg).max(axis=1)
    near = px[d <= 24]
    noise = float(near.std()) if len(near) > 64 else 1.0
    tol = max(10.0, min(28.0, noise * 4.0 + 8.0))
    return bg, noise, tol


def external_background(rgb, bg, tol):
    """
    与背景色差 ≤ tol **或整体暗于背景** 且连通到图像边界的像素 = 外部背景。

    只比「亮侧」的关键原因：AI 在机翼与机身之间、机头下方画了<b>比底色更暗的
    投影</b>（亮度 30~50 < 底色 51）。若按对称容差判，这些投影差 > tol 会被当成
    主体，图标上就会多出几块矩形肉体。投影是「暗于底色」的，所以暗侧一律算背景；
    机身内部的暗部（座舱玻璃、进气道内壁）虽同样暗，但被亮色包住不接触边界，
    由 ``fill_small_holes`` 补回不透明。
    """
    bg_luma = float(bg.mean())
    luma = rgb.mean(axis=2)
    diff = np.abs(rgb - bg).max(axis=2)
    cand = (diff <= tol) | (luma < bg_luma - 2.0)
    lab, n = ndimage.label(cand)
    if n == 0:
        return np.zeros(cand.shape, dtype=bool)
    border = np.concatenate([lab[0, :], lab[-1, :], lab[:, 0], lab[:, -1]])
    ids = np.unique(border)
    ids = ids[ids != 0]
    return np.isin(lab, ids)


def fill_small_holes(fg, max_area=4000):
    """
    只填「小洞」，<b>不能</b>用 ``binary_fill_holes`` 全填：

    机翼后缘 + 机身 + 平尾在 2D 投影里围出一个<b>封闭的大空隙</b>（数万像素），
    全填会把它封成实心 —— 图标上表现为机翼下方多出一块矩形肉体。
    真正的洞只有「机身浅色被误判成背景」的零碎小块（几十~几百像素）。
    """
    filled = ndimage.binary_fill_holes(fg)
    holes = filled & ~fg
    lab, n = ndimage.label(holes)
    if n == 0:
        return fg
    sizes = ndimage.sum(holes, lab, range(1, n + 1))
    keep = np.concatenate([[False], sizes <= max_area])
    return fg | keep[lab]


def subject_mask(rgb, min_island=600):
    bg, noise, tol = bg_reference(rgb)
    print(f"background  rgb={tuple(int(v) for v in bg)}  noise={noise:.2f}  tol={tol:.1f}")

    ext = external_background(rgb, bg, tol)
    fg = ~ext
    # 封轮廓窄缝：暗部与外部背景一旦连通就会被整块判成背景
    fg = ndimage.binary_closing(fg, structure=np.ones((3, 3)), iterations=2)

    lab, count = ndimage.label(fg)
    if count == 0:
        raise SystemExit("没有找到主体：检查背景容差")
    sizes = ndimage.sum(fg, lab, range(1, count + 1))
    fg = lab == (int(np.argmax(sizes)) + 1)
    if sizes.max() < min_island:
        raise SystemExit(f"主体过小（{sizes.max():.0f}px），疑似抠图失败")

    fg = fill_small_holes(fg, max_area=4000)
    fg = ndimage.binary_opening(fg, structure=np.ones((3, 3)), iterations=1)
    return fg, bg


def alpha_from_mask(fg, soften=0.6):
    alpha = fg.astype(np.float32) * 255.0
    if soften > 0:
        alpha = ndimage.gaussian_filter(alpha, soften)
    return alpha


def decontaminate(rgb, alpha, bg):
    """
    边缘反解：P = C·a + bg·(1−a) ⇒ C = (P − bg·(1−a)) / a（a>0.2 才解）。
    不解会让 64px 缩略图带一圈深底黑边，深色物品栏里剪影发脏。
    """
    a = (alpha / 255.0)[..., None]
    safe = np.maximum(a, 0.2)
    c = (rgb.astype(np.float32) - bg * (1.0 - a)) / safe
    c = np.where(a > 0.2, c, rgb.astype(np.float32))
    return np.clip(c, 0, 255)


def polish(icon, contrast=1.22, pivot=78.0, lift=5.0, sharp_pct=62, edge_dim=0.86):
    """
    64px 成品的最后一公里（都在图标尺寸上做，避免二次重采样糊掉）：

      * 对比拉伸 —— AI 图的机身中间调挤在 90~150，放到 64px 就是一片糊灰；
      * UnsharpMask —— 把面板缝从「平均掉的噪点」拉回可读；
      * **边缘压暗** —— 机翼上表面本来就浅，抗锯齿边缘再被反解提亮，缩到 64 会
        变成一圈白描边（在深色物品栏里像发光贴纸）。只压 alpha 边缘环，不动主体。
    """
    a = np.asarray(icon).astype(np.float32)
    c, al = a[..., :3], a[..., 3:]
    c = np.clip((c - pivot) * contrast + pivot + lift, 0, 255)
    out = Image.fromarray(np.concatenate([c.astype(np.uint8), al.astype(np.uint8)], axis=2),
                          mode="RGBA")
    if sharp_pct > 0:
        out = out.filter(ImageFilter.UnsharpMask(radius=0.9, percent=sharp_pct, threshold=1))
    if edge_dim < 1.0:
        arr = np.asarray(out).astype(np.float32)
        alpha = arr[..., 3]
        opaque = alpha >= 250
        ring = ndimage.binary_dilation(alpha > 10, np.ones((3, 3))) & ~ndimage.binary_erosion(
            opaque, np.ones((3, 3)))
        soft = ndimage.binary_dilation(ring, np.ones((3, 3))) & ~ring
        mid = 1.0 - (1.0 - edge_dim) * 0.45
        arr[..., :3] = np.where(ring[..., None], arr[..., :3] * edge_dim, arr[..., :3])
        arr[..., :3] = np.where(soft[..., None], arr[..., :3] * mid, arr[..., :3])
        out = Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8), mode="RGBA")
    return out


def bbox_alpha(img, threshold=8):
    a = img.getchannel("A")
    return a.point(lambda v: 255 if v > threshold else 0).getbbox()


def fit_square(img, size, pad_ratio=0.02):
    box = bbox_alpha(img)
    if box is None:
        raise SystemExit("主体全透明，检查抠图结果")
    subject = img.crop(box)
    sw, sh = subject.size
    side = int(max(sw, sh) * (1.0 + pad_ratio * 2.0))
    canvas = Image.new("RGBA", (side, side), (0, 0, 0, 0))
    canvas.paste(subject, ((side - sw) // 2, (side - sh) // 2), subject)
    return canvas.resize((size, size), Image.LANCZOS)


def build_preview(icon, scale=6):
    cell = icon.size[0] * scale
    gap = 12
    preview = Image.new("RGBA", (cell * 2 + gap * 3, cell + gap * 2), (18, 24, 20, 255))

    checker = Image.new("RGBA", (cell, cell), (200, 200, 200, 255))
    cd = ImageDraw.Draw(checker)
    step = cell // 8
    for cy in range(0, cell, step):
        for cx in range(0, cell, step):
            if ((cx // step) + (cy // step)) % 2 == 0:
                cd.rectangle([cx, cy, cx + step - 1, cy + step - 1], fill=(150, 150, 150, 255))
    checker.alpha_composite(icon.resize((cell, cell), Image.NEAREST))
    preview.alpha_composite(checker, (gap, gap))

    dark = Image.new("RGBA", (cell, cell), (26, 30, 36, 255))
    dark.alpha_composite(icon.resize((cell, cell), Image.NEAREST))
    preview.alpha_composite(dark, (gap * 2 + cell, gap))
    return preview


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True, help="AI 生成的原图")
    ap.add_argument("--out", required=True, help="图标输出路径")
    ap.add_argument("--preview", default=None)
    ap.add_argument("--size", type=int, default=64)
    ap.add_argument("--pad", type=float, default=0.02)
    ap.add_argument("--no-grade", action="store_true", help="跳过 64px 对比/锐化/边缘压暗")
    args = ap.parse_args()

    src = Image.open(args.src).convert("RGBA")
    print("source     ", src.size)
    src = crop_watermark(src)
    print("after crop ", src.size)

    rgb = np.asarray(src.convert("RGB")).astype(np.float32)
    fg, bg = subject_mask(rgb)
    print(f"subject     {fg.mean() * 100:.1f}% of canvas")

    alpha = alpha_from_mask(fg)
    color = decontaminate(rgb, alpha, bg)

    rgba = np.concatenate([color, alpha[..., None]], axis=2).astype(np.uint8)
    icon = Image.fromarray(rgba, mode="RGBA")
    icon = fit_square(icon, args.size, pad_ratio=args.pad)
    if not args.no_grade:
        icon = polish(icon)

    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    icon.save(args.out)
    print("icon       ", args.out, icon.size)

    if args.preview:
        os.makedirs(os.path.dirname(os.path.abspath(args.preview)), exist_ok=True)
        build_preview(icon).save(args.preview)
        print("preview    ", args.preview)


if __name__ == "__main__":
    sys.exit(main())
