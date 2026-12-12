"""导弹锁定 HUD 的三帧静态还原（设计核对用，不是游戏内截图）。

用与 Java 侧完全相同的几何公式画三帧：
    角标半径 r = half + (1 - progress) * CONVERGE_PX
    half = 20 * scale（候选）/ 22 * scale（锁定）
复核收拢动画是否连续、锁定态框体是否闭合、文字与框的相对位置是否打架。

输出：build/reports/lock_hud_states.png
"""
import os
import sys
import zlib
import struct

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from pack_item_icons import write_png  # noqa: E402

SCALE = 2.0
HALF = int(20 * SCALE)
LOCK_HALF = int(22 * SCALE)
CONVERGE = 20.0 * SCALE
CELL_W, CELL_H = 220, 190
GREEN_SOFT = (0x70, 0xC0, 0x70)
# 候选态（未索敌）改用白色：HUD 常规元素用白、报警用琥珀/红，绿留给"已确认"之外的
# 状态会与锁定色混淆；与 AircraftHud.drawCandidateBox 的 CANDIDATE 色保持一致。
WHITE = (0xFF, 0xFF, 0xFF)
GREEN_DIM = (0x4A, 0x7A, 0x4A)
WARN = (0xFF, 0xC2, 0x4A)
DANGER = (0xFF, 0x6B, 0x4A)
TEXT = (0xCD, 0xF5, 0xC4)


class Canvas:
    def __init__(self, w, h, bg=(0x10, 0x14, 0x10)):
        self.w, self.h = w, h
        self.px = bytearray()
        for _ in range(w * h):
            self.px += bytes(bg)

    def put(self, x, y, c):
        if 0 <= x < self.w and 0 <= y < self.h:
            i = (y * self.w + x) * 3
            self.px[i:i + 3] = bytes(c)

    def hline(self, x, y, ln, c):
        for i in range(ln):
            self.put(x + i, y, c)

    def vline(self, x, y, ln, c):
        for i in range(ln):
            self.put(x, y + i, c)

    def fill(self, x0, y0, x1, y1, c):
        for y in range(y0, y1):
            for x in range(x0, x1):
                self.put(x, y, c)

    def corner_box(self, cx, cy, half, ln, c):
        self.hline(cx - half, cy - half, ln, c)
        self.vline(cx - half, cy - half, ln, c)
        self.hline(cx + half - ln + 1, cy - half, ln, c)
        self.vline(cx + half, cy - half, ln, c)
        self.hline(cx - half, cy + half, ln, c)
        self.vline(cx - half, cy + half - ln + 1, ln, c)
        self.hline(cx + half - ln + 1, cy + half, ln, c)
        self.vline(cx + half, cy + half - ln + 1, ln, c)

    def diamond(self, cx, cy, r, c):
        for i in range(r + 1):
            w = r - i
            self.hline(cx - w, cy - i, 2 * w + 1, c)
            self.hline(cx - w, cy + i, 2 * w + 1, c)

    def blit(self, other, ox, oy):
        for y in range(other.h):
            for x in range(other.w):
                i = (y * other.w + x) * 3
                self.put(ox + x, oy + y, other.px[i:i + 3])

    def to_rgba(self):
        out = bytearray(self.w * self.h * 4)
        for i in range(self.w * self.h):
            out[i * 4:i * 4 + 3] = self.px[i * 3:i * 3 + 3]
            out[i * 4 + 3] = 255
        return out


def draw_candidate(c, cx, cy, progress, seeking):
    half = HALF
    color = WARN if seeking else WHITE
    r = half + int(round((1.0 - progress) * CONVERGE))
    c.corner_box(cx, cy, r, max(3, int(5 * SCALE)), color)
    if seeking:
        w = half * 2
        x0 = cx - half
        y0 = cy + half + 26
        c.fill(x0, y0, x0 + w, y0 + 1, GREEN_DIM)
        c.fill(x0, y0, x0 + int(w * progress), y0 + 2, WARN)
    # 目标投影点（十字）
    c.hline(cx - 2, cy, 5, color)
    c.vline(cx, cy - 2, 5, color)


def draw_locked(c, cx, cy):
    half = LOCK_HALF
    c.corner_box(cx, cy, half, max(4, int(7 * SCALE)), DANGER)
    c.diamond(cx + 34, cy - 18, max(3, int(4 * SCALE)), DANGER)
    # 提前量虚线
    for t in range(half + 2, 40, 5):
        c.put(cx + t, cy - int(t * 0.5), DANGER)
    c.hline(cx - 2, cy, 5, DANGER)
    c.vline(cx, cy - 2, 5, DANGER)


def main():
    import argparse
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="build/reports/lock_hud_states.png")
    ap.add_argument("--scale", type=int, default=1, help="整图最近邻放大倍数（看像素用）")
    args = ap.parse_args()

    cells = [
        ("候选 · 未索敌", lambda c, cx, cy: draw_candidate(c, cx, cy, 0.0, False)),
        ("索敌中 · 55%", lambda c, cx, cy: draw_candidate(c, cx, cy, 0.55, True)),
        ("索敌中 · 90%", lambda c, cx, cy: draw_candidate(c, cx, cy, 0.9, True)),
        ("已锁定", draw_locked),
    ]
    sheet = Canvas(CELL_W * len(cells), CELL_H, bg=(0x12, 0x16, 0x14))
    for i, (_, fn) in enumerate(cells):
        cell = Canvas(CELL_W, CELL_H, bg=(0x12, 0x16, 0x14))
        fn(cell, CELL_W // 2, CELL_H // 2)
        sheet.blit(cell, i * CELL_W, 0)
        sheet.vline(i * CELL_W, 0, CELL_H, (0x2A, 0x3A, 0x2A))
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    if args.scale <= 1:
        write_png(args.out, sheet.w, sheet.h, sheet.to_rgba())
        print("wrote", args.out, sheet.w, sheet.h, [t for t, _ in cells])
        return
    k = args.scale
    big = Canvas(sheet.w * k, sheet.h * k)
    for y in range(sheet.h):
        for x in range(sheet.w):
            i = (y * sheet.w + x) * 3
            c = sheet.px[i:i + 3]
            for dy in range(k):
                for dx in range(k):
                    big.put(x * k + dx, y * k + dy, c)
    write_png(args.out, big.w, big.h, big.to_rgba())
    print("wrote", args.out, big.w, big.h, [t for t, _ in cells])


if __name__ == "__main__":
    main()
