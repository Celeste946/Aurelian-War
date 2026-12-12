"""目标指示框（TargetDesignator）的静态还原 —— 设计核对用，不是游戏内截图。

几何与 Java 侧逐条对应（单位：HUD 逻辑像素）：
    half      = 20（候选 / 来袭弹）  22（已锁定），× scale 由调用方给
    arm       = max(4, round(half * 0.76))
    名称      (cx-half, cy-half-13)
    距离      (cx+half+4, cy-half-4)
    速度      (cx+half+4, cy+half-4)
    相对高度  (cx-half, cy+half+4)
    图标      (cx-half, cy+half+16)

出图按 S 倍最近邻放大（模拟 GUI Scale 2 的观感），所有绘制原语仍用逻辑像素。

输出：build/reports/target_designator.png
用法：
    python tools/target_designator_preview.py
    python tools/target_designator_preview.py --bg dark
    python tools/target_designator_preview.py --bg skyline
"""
import argparse
import os

from PIL import Image, ImageDraw, ImageFont

# HUD 逻辑像素 → 出图像素
S = 2
RED = (0xFF, 0x3B, 0x30)
WHITE = (0xFF, 0xFF, 0xFF)
SHADOW = (0x14, 0x14, 0x14)
ARM_RATIO = 0.76

FONT_CANDIDATES = [
    r"C:\Windows\Fonts\msyh.ttc",
    r"C:\Windows\Fonts\simhei.ttf",
    r"C:\Windows\Fonts\simsun.ttc",
]
FONT_SIZE = 16


def load_font():
    for path in FONT_CANDIDATES:
        if os.path.exists(path):
            return ImageFont.truetype(path, FONT_SIZE)
    raise SystemExit("找不到可用的中文字体（msyh/simhei/simsun）")


def hline(d, x, y, ln, color):
    d.rectangle([x * S, y * S, (x + ln) * S - 1, (y + 1) * S - 1], fill=color)


def vline(d, x, y, ln, color):
    d.rectangle([x * S, y * S, (x + 1) * S - 1, (y + ln) * S - 1], fill=color)


def text(d, font, s, x, y, color):
    # MC 字体 9 px 行高、顶对齐；TTF 的 em 盒上方留有空隙，这里上提 3 逻辑 px 对齐。
    ox, oy = x * S, (y - 3) * S
    d.text((ox + 2, oy + 2), s, font=font, fill=SHADOW, anchor="lt")
    d.text((ox, oy), s, font=font, fill=color, anchor="lt")


def brackets(d, cx, cy, half, color=RED):
    arm = max(4, int(round(half * ARM_RATIO)))
    x0, x1 = cx - half, cx + half
    y0, y1 = cy - half, cy + half
    hline(d, x0, y0, arm, color)
    vline(d, x0, y0, arm, color)
    hline(d, x1 - arm + 1, y0, arm, color)
    vline(d, x1, y0, arm, color)
    hline(d, x0, y1, arm, color)
    vline(d, x0, y1 - arm + 1, arm, color)
    hline(d, x1 - arm + 1, y1, arm, color)
    vline(d, x1, y1 - arm + 1, arm, color)


def icon(d, kind, x, y):
    if kind == "aircraft":
        d.rectangle([(x + 5) * S, y * S, (x + 6) * S - 1, (y + 1) * S - 1], fill=WHITE)
        d.rectangle([(x + 4) * S, (y + 1) * S, (x + 7) * S - 1, (y + 3) * S - 1], fill=WHITE)
        d.rectangle([x * S, (y + 3) * S, (x + 11) * S - 1, (y + 4) * S - 1], fill=WHITE)
        d.rectangle([(x + 4) * S, (y + 4) * S, (x + 7) * S - 1, (y + 6) * S - 1], fill=WHITE)
        d.rectangle([(x + 3) * S, (y + 6) * S, (x + 8) * S - 1, (y + 7) * S - 1], fill=WHITE)
        d.rectangle([(x + 4) * S, (y + 7) * S, (x + 7) * S - 1, (y + 8) * S - 1], fill=WHITE)
        d.rectangle([(x + 5) * S, (y + 8) * S, (x + 6) * S - 1, (y + 9) * S - 1], fill=WHITE)
    elif kind == "missile":
        ox = x + 2
        d.rectangle([(ox + 3) * S, y * S, (ox + 4) * S - 1, (y + 1) * S - 1], fill=WHITE)
        d.rectangle([(ox + 2) * S, (y + 1) * S, (ox + 5) * S - 1, (y + 2) * S - 1], fill=WHITE)
        vline(d, ox + 3, y + 2, 4, WHITE)
        vline(d, ox + 2, y + 5, 3, WHITE)
        vline(d, ox + 4, y + 5, 3, WHITE)
    else:
        hline(d, x + 3, y + 2, 5, WHITE)
        hline(d, x + 3, y + 6, 5, WHITE)
        vline(d, x + 3, y + 2, 5, WHITE)
        vline(d, x + 7, y + 2, 5, WHITE)


def fit(font, s, max_w):
    """与 TargetDesignator.fit 同义：超宽按字符裁到 max_w 并补 ".."。"""
    if font.getlength(s) / S <= max_w:
        return s
    budget = max_w - font.getlength("..") / S
    out = ""
    for ch in s:
        if font.getlength(out + ch) / S > budget:
            break
        out += ch
    return out + ".."


def labels(d, font, cx, cy, half, kind, name, dist, speed, alt):
    text(d, font, fit(font, name, half * 2 + 30), cx - half, cy - half - 16, WHITE)
    text(d, font, dist, cx + half + 4, cy - half - 4, WHITE)
    text(d, font, speed, cx + half + 4, cy + half - 4, WHITE)
    text(d, font, alt, cx - half, cy + half + 4, WHITE)
    icon(d, kind, cx - half, cy + half + 15)


def diamond(d, cx, cy, r):
    for i in range(r + 1):
        w = r - i
        hline(d, cx - w, cy - i, 2 * w + 1, RED)
        hline(d, cx - w, cy + i, 2 * w + 1, RED)


def cell(d, font, origin_x, cw, ch, half, kind, name, dist, speed, alt,
         lock=False, seek=None, color=WHITE):
    cx = origin_x // S + cw // 2
    cy = ch // 2
    r = half + int(round((1.0 - seek) * 20)) if seek is not None else half
    brackets(d, cx, cy, r, color)
    labels(d, font, cx, cy, half, kind, name, dist, speed, alt)
    if lock:
        diamond(d, cx + 40, cy + 30, 4)
        for t in range(half + 2, 40, 5):     # 提前量虚线（朝右下，避开右侧读数）
            yy = cy + int(t * 0.5)
            d.rectangle([(cx + t) * S, yy * S, (cx + t + 1) * S - 1, (yy + 1) * S - 1], fill=color)
        text(d, font, "LOCK", cx - 12, cy + half + 28, WHITE)
    if seek is not None:
        w = half * 2
        x0 = cx - half
        y0 = cy + half + 26
        hline(d, x0, y0, w, (0x55, 0x55, 0x55))
        hline(d, x0, y0, max(1, int(w * seek)), color)
        text(d, font, "SEEKING", cx - 24, y0 + 4, WHITE)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="build/reports/target_designator.png")
    ap.add_argument("--bg", default="sky", choices=["sky", "dark", "skyline"])
    args = ap.parse_args()

    font = load_font()
    cw, ch = 220, 150
    states = [
        dict(half=20, kind="missile", name="AIM-54 不死鸟", dist="8.8 km",
             speed="216 m/s", alt="-0.3 km", color=RED),
        dict(half=20, kind="aircraft", name="苏-27", dist="8.8 km",
             speed="216 m/s", alt="-0.3 km", color=WHITE),
        dict(half=20, kind="aircraft", name="苏-27", dist="2.4 km",
             speed="198 m/s", alt="+0.6 km", seek=0.55, color=WHITE),
        dict(half=22, kind="aircraft", name="苏-27", dist="8.8 km",
             speed="216 m/s", alt="-0.3 km", lock=True, color=RED),
    ]
    total_w, total_h = cw * len(states) * S, ch * S
    img = Image.new("RGB", (total_w, total_h), (0x88, 0xA8, 0xC0))
    d = ImageDraw.Draw(img)
    for y in range(total_h):
        k = y / total_h
        if args.bg == "dark":
            c = (int(26 + 26 * k), int(30 + 22 * k), int(28 + 18 * k))
        elif args.bg == "skyline":
            if y < ch * 0.55 * S:
                c = (int(150 + 40 * (1 - k)), int(170 + 35 * (1 - k)), int(190 + 25 * (1 - k)))
            else:
                c = (int(88 + 24 * k), int(102 + 20 * k), int(88 + 14 * k))
        else:
            c = (int(196 - 34 * k), int(210 - 30 * k), int(220 - 22 * k))
        d.line([(0, y), (total_w, y)], fill=c)

    for i, st in enumerate(states):
        cell(d, font, i * cw * S, cw, ch, st["half"], st["kind"], st["name"],
             st["dist"], st["speed"], st["alt"],
             lock=st.get("lock", False), seek=st.get("seek"),
             color=st.get("color", WHITE))
        if i:
            d.line([(i * cw * S, 0), (i * cw * S, total_h)], fill=(0, 0, 0))
        d.line([(i * cw * S, total_h - 1), ((i + 1) * cw * S, total_h - 1)], fill=(0, 0, 0))

    out = args.out if args.bg == "sky" else args.out.replace(".png", f"_{args.bg}.png")
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    img.save(out)
    print("wrote", out, img.size, [s["name"] for s in states])


if __name__ == "__main__":
    main()
