#!/usr/bin/env python3
"""把设计稿裁切/合成/缩放为模组图标（默认 128x128）。

背景（为什么要这个脚本）：
  designkit 产出的设计稿是 2048x2048 的 RGBA，透明区占 74.5%，而且透明区的
  RGB 是暗色（0,0,0 附近）而非白色。直接 LANCZOS 下采样会把透明区的暗色渗进
  边缘，产生一圈黑边；所以必须先按 alpha 合成到目标底色，再裁切缩放。

  另外该稿的"白色分割线"其实是透明留白，不是白色描边：不透明区里近白像素数
  为 0。因此透明底版本放到深色模组列表里，炭黑甲片 (29,29,28) 会和深色背景
  糊在一起，可读性依赖浅色底。默认输出白底版本。

用法：
  python tools/make_mod_icon.py \
      --src designkit-artifacts/方案三_楔形装甲战术星_5c833d6d.png \
      --out src/main/resources/assets/chinas-heavy-duty-steel-vehicles/icon.png
  # 透明底变体（需要浅色宿主背景才好看）
  python tools/make_mod_icon.py --src ... --out ... --bg transparent
"""
from __future__ import annotations

import argparse
import os

from PIL import Image, ImageFilter

CONTENT_THRESHOLD = 245  # 合成后灰度低于该值视为"内容"，用于求 bbox
ALPHA_THRESHOLD = 24     # alpha 低于该值视为完全透明边缘噪点


def flatten(img: Image.Image, bg: str) -> Image.Image:
    """把可能带 alpha 的图合成到指定底色上，避免透明区暗色渗边。"""
    if img.mode not in ("RGBA", "LA"):
        img = img.convert("RGBA")
    if bg == "transparent":
        return img.copy()
    canvas = Image.new("RGB", img.size, (255, 255, 255))
    canvas.paste(img, mask=img.split()[-1])
    return canvas


def content_bbox(img: Image.Image) -> tuple[int, int, int, int]:
    if img.mode == "RGBA":
        # 设计稿的 alpha 边缘有一圈 1~20 的过渡噪点，直接用 getbbox() 会把
        # 4px 外的浮尘算进主体，导致裁切框偏大、主体被缩小。按阈值二值化后再求框。
        alpha = img.getchannel("A").point(lambda v: 255 if v >= ALPHA_THRESHOLD else 0)
        box = alpha.getbbox()
    else:
        gray = img.convert("L")
        mask = gray.point(lambda v: 0 if v >= CONTENT_THRESHOLD else 255)
        box = mask.getbbox()
    if box is None:
        raise SystemExit("源图无可见内容，无法定位主体")
    return box


def square_pad(img: Image.Image, box: tuple[int, int, int, int], margin: float, bg: str) -> Image.Image:
    x0, y0, x1, y1 = box
    w, h = x1 - x0, y1 - y0
    side = int(round(max(w, h) * (1.0 + 2.0 * margin)))
    base = (255, 255, 255) if bg == "white" else (0, 0, 0, 0)
    mode = "RGB" if bg == "white" else "RGBA"
    canvas = Image.new(mode, (side, side), base)
    canvas.paste(img.crop(box), (int(round(side / 2 - w / 2)), int(round(side / 2 - h / 2))))
    return canvas


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--size", type=int, default=128)
    ap.add_argument("--margin", type=float, default=0.04, help="四周留白占比")
    ap.add_argument("--bg", choices=("white", "transparent"), default="white")
    ap.add_argument("--unsharp", type=float, default=0.5, help="缩放后锐化强度，0 为关闭")
    args = ap.parse_args()

    src = flatten(Image.open(args.src), args.bg)
    box = content_bbox(src)
    print(f"source {src.size} mode={src.mode}  content-bbox {box}  w={box[2]-box[0]} h={box[3]-box[1]}")

    padded = square_pad(src, box, args.margin, args.bg)
    out = padded.resize((args.size, args.size), Image.LANCZOS)
    if args.unsharp > 0:
        out = out.filter(ImageFilter.UnsharpMask(radius=1.0, percent=int(args.unsharp * 100), threshold=2))
    out = out.convert("RGBA")
    print(f"padded {padded.size} -> {out.size} {out.mode} bg={args.bg}")

    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    out.save(args.out, optimize=True)
    print(f"wrote {args.out}")


if __name__ == "__main__":
    main()
