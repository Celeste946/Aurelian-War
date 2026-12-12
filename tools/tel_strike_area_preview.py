"""打击范围叠层的静态还原（与 IcbmTargetScreen.renderStrikeArea 同一套换算）。

目的：在不开游戏的前提下核对
  1. 区块方形 → 屏幕矩形的边界是否正确（不会左右/上下颠倒、不会差一个区块）；
  2. 淡绿范围框与「载具标记 / 目标准星 / 网格」的叠放关系是否可读。

输出：build/reports/tel_strike_area.png
"""
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from pack_item_icons import write_png  # noqa: E402

# 与 Java 同名的常量
MAP_W, MAP_H = 960, 540
CENTER_X, CENTER_Z = 0.0, 0.0          # 地图中心（世界坐标）
BPP = 4.0                               # 格/像素
MIN_LOCK_DISTANCE = 24.0

# 服务端会下发的方形：以玩家所在区块为中心 + 半径（区块）
AREAS = [
    (-2, -1, 11, "驾驶员"),
    (34, 8, 9, "队友 A"),
    (-46, 30, 7, "队友 B"),
]
TEL = (-8.0, 4.0)          # 载具位置（方块）
TARGET_IN = (120.0, 60.0)  # 范围内的目标点
TARGET_OUT = (-420.0, -230.0)


def w2sx(x):
    return MAP_W // 2 + int(round((x - CENTER_X) / BPP))


def w2sy(z):
    return MAP_H // 2 + int(round((z - CENTER_Z) / BPP))


class Canvas:
    def __init__(self, w, h, bg):
        self.w, self.h = w, h
        self.px = bytearray()
        for _ in range(w * h):
            self.px += bytes(bg)

    def put(self, x, y, c):
        if 0 <= x < self.w and 0 <= y < self.h:
            i = (y * self.w + x) * 3
            self.px[i:i + 3] = bytes(c)

    def fill(self, x0, y0, x1, y1, c):
        for y in range(max(0, y0), min(self.h, y1)):
            for x in range(max(0, x0), min(self.w, x1)):
                self.put(x, y, c)

    def hline(self, x, y, ln, c):
        self.fill(x, y, x + ln, y + 1, c)

    def vline(self, x, y, ln, c):
        self.fill(x, y, x + 1, y + ln, c)

    def rect(self, x0, y0, x1, y1, c):
        self.hline(x0, y0, x1 - x0, c)
        self.hline(x0, y1 - 1, x1 - x0, c)
        self.vline(x0, y0, y1 - y0, c)
        self.vline(x1 - 1, y0, y1 - y0, c)

    def cross(self, cx, cy, gap, ln, c):
        self.hline(cx - gap - ln, cy, ln, c)
        self.hline(cx + gap, cy, ln, c)
        self.vline(cx, cy - gap - ln, ln, c)
        self.vline(cx, cy + gap, ln, c)

    def circle_dash(self, cx, cy, r, c):
        steps = max(48, int(r))
        for i in range(0, steps, 3):
            a = 2 * math.pi * i / steps
            self.put(cx + int(math.cos(a) * r), cy + int(math.sin(a) * r), c)


def to_rgba(c):
    out = bytearray(c.w * c.h * 4)
    for i in range(c.w * c.h):
        out[i * 4:i * 4 + 3] = c.px[i * 3:i * 3 + 3]
        out[i * 4 + 3] = 255
    return out


def main():
    cv = Canvas(MAP_W, MAP_H, (0x1B, 0x22, 0x2E))     # 未加载区域的深蓝灰

    # 视野网格（每 128 格一条淡线）
    for gx in range(-512, 513, 128):
        cv.vline(w2sx(gx), 0, MAP_H, (0x2A, 0x34, 0x42))
    for gz in range(-512, 513, 128):
        cv.hline(0, w2sy(gz), MAP_W, (0x2A, 0x34, 0x42))

    # 打击范围（与 Java renderStrikeArea 同公式：区块 c 覆盖 [c*16, c*16+16)）
    for cx, cz, r, _ in AREAS:
        x0 = (cx - r) * 16.0
        z0 = (cz - r) * 16.0
        x1 = (cx + r + 1) * 16.0
        z1 = (cz + r + 1) * 16.0
        sx0, sx1 = w2sx(x0), w2sx(x1)
        sy0, sy1 = w2sy(z0), w2sy(z1)
        cv.fill(sx0, sy0, sx1, sy1, (0x1E, 0x3A, 0x28))     # 0x1255FF55 叠在深底上的效果
        cv.rect(sx0, sy0, sx1, sy1, (0x55, 0xFF, 0x55))

    # 最小打击半径
    cv.circle_dash(w2sx(TEL[0]), w2sy(TEL[1]), int(MIN_LOCK_DISTANCE / BPP), (0x55, 0xFF, 0x55))

    # 载具
    tx, ty = w2sx(TEL[0]), w2sy(TEL[1])
    cv.fill(tx - 3, ty - 3, tx + 4, ty + 4, (0x55, 0xFF, 0x55))

    # 范围内目标（可打击）/ 范围外目标（拒绝）
    ix, iy = w2sx(TARGET_IN[0]), w2sy(TARGET_IN[1])
    cv.cross(ix, iy, 3, 7, (0xFF, 0x40, 0x30))
    ox, oy = w2sx(TARGET_OUT[0]), w2sy(TARGET_OUT[1])
    cv.cross(ox, oy, 3, 7, (0x80, 0x30, 0x20))
    cv.rect(ox - 14, oy - 14, ox + 15, oy + 15, (0x60, 0x20, 0x18))

    os.makedirs("build/reports", exist_ok=True)
    write_png("build/reports/tel_strike_area.png", cv.w, cv.h, to_rgba(cv))
    print("wrote build/reports/tel_strike_area.png",
          [(f"{c},{z} r={r}", name) for c, z, r, name in AREAS])


if __name__ == "__main__":
    main()
