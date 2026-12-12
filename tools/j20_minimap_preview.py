"""J-20 圆形小地图的版式 + 着色器公式校验（地形是合成噪声，不是存档数据）。

片元部分按 `shaders/core/j20_minimap.fsh` **逐行移植**：圆盘 mask、雷达扫掠带、
0.33/0.66 距离环、暗角内环、2px 扫描线。这样图对不上，就说明 GLSL 写错了。

两件事：
  1. **数值**：世界坐标 → 像素的换算与 Java 完全同源（SIZE=100 / RANGE=160 /
     scale=3.2 格每像素），逐点断言；
  2. **版式**：底图 + 四角框 + 自机航向三角 + 三类目标标记 + 北向/读数，
     看清 100×100 里塞下这些东西是否还读得出来。

输出：build/reports/j20_minimap.png
"""
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from pack_item_icons import write_png  # noqa: E402

SIZE = 100
RANGE = 160.0
SCALE = RANGE * 2.0 / SIZE          # 3.2 格/像素
TEXEL = SCALE

GREEN_SOFT = (0x70, 0xC0, 0x70)
GREEN_DIM = (0x4A, 0x7A, 0x4A)
TEXT = (0xCD, 0xF5, 0xC4)
DANGER = (0xFF, 0x6B, 0x4A)
AIR = (0xFF, 0x4A, 0x3C)
GROUND = (0xFF, 0x9A, 0x3C)
MISSILE = (0xFF, 0xE0, 0x66)
MOB = (0xFF, 0x8A, 0x8A)


def noise(x, y, seed=0):
    """廉价值噪声（合成地形用）。

    ⚠️ 频率必须按「方块」而不是「像素」给：地图一个 texel = 3.2 格，
    用高频噪声会让底图变成彩色雪花（实测 0.11/block 就是这样）。
    这里取 0.018~0.03/block，特征尺度 30~50 格，接近真实地形起伏。
    """
    n = math.sin(x * 0.018 + seed) * math.cos(y * 0.021 - seed * 1.7)
    n += 0.55 * math.sin(x * 0.031 - y * 0.026 + seed * 3.1)
    n += 0.22 * math.cos(x * 0.055 + y * 0.047)
    return n


def glsl_fragment(col, u, v, t_sweep=0.6):
    """j20_minimap.fsh 的 CPU 版本（float 精度，不模拟 discard）。"""
    px, py = u - 0.5, v - 0.5
    r = math.hypot(px, py) * 2.0
    lum = 0.299 * col[0] + 0.587 * col[1] + 0.114 * col[2]
    col = [lum + (c - lum) * 0.82 for c in col]
    col = [col[0] * 0.94, col[1] * 1.00, col[2] * 0.94]

    ang = math.atan2(py, px)
    d = ang - t_sweep
    d = (d + math.pi) % (2 * math.pi) - math.pi
    band = math.exp(-((d / 0.42) ** 2))
    trail = math.exp(-((( -d + 2 * math.pi) % (2 * math.pi)) / 2.60))
    sweep = band * 0.55 + trail * 0.13
    for i in range(3):
        col[i] += (0.22, 0.62, 0.30)[i] * sweep * (1.0 - 0.45 * r)

    for i in (1, 2):
        rr = 0.3333 * i
        line = 1.0 - min(1.0, max(0.0, (abs(r - rr) - 0.0) / 0.016))
        for c in range(3):
            col[c] = col[c] * (1 - line * 0.55) + (col[c] * 0.72 + (0.10, 0.22, 0.12)[c]) * line * 0.55

    vig = 1.0 - 0.30 * min(1.0, max(0.0, (r - 0.78) / 0.22))
    col = [c * vig for c in col]
    inner = (1.0 if r >= 0.925 else 0.0) * (1.0 if r <= 0.955 else 0.0)
    if 0.905 <= r < 0.995:
        inner = min(1.0, max(0.0, (r - 0.905) / 0.02)) * (1.0 - min(1.0, max(0.0, (r - 0.955) / 0.04)))
    for c in range(3):
        col[c] = col[c] + ((0.46, 0.78, 0.50)[c] - col[c]) * inner * 0.55

    scan = 0.94 + 0.06 * math.sin(v * 300.0)
    col = [min(255.0, c * scan) for c in col]
    return col, r


def terrain_color(h, slope_e, slope_s, norm):
    """按高度分层给 MC 风格颜色 + 同一套 hillshade。"""
    if h < 46:
        base = (0x33, 0x55, 0x99)      # 水
    elif h < 62:
        base = (0x62, 0x8B, 0x3F)      # 草
    elif h < 76:
        base = (0x4E, 0x6B, 0x34)      # 深草/林
    elif h < 88:
        base = (0x7A, 0x77, 0x70)      # 岩
    else:
        base = (0xBF, 0xC6, 0xCC)      # 雪
    s = 1.0 + max(-0.30, min(0.34, (slope_e) * 0.045 * norm)) \
            + max(-0.22, min(0.26, (slope_s) * 0.045 * norm))
    s = max(0.55, min(1.45, s))
    return tuple(min(255, int(c * s)) for c in base)


class Canvas:
    def __init__(self, w, h, bg=(0x12, 0x16, 0x12)):
        self.w, self.h = w, h
        self.px = bytearray(w * h * 4)
        for i in range(w * h):
            self.px[i * 4:i * 4 + 4] = bytes((bg[0], bg[1], bg[2], 255))

    def put(self, x, y, c):
        if 0 <= x < self.w and 0 <= y < self.h:
            i = (y * self.w + x) * 4
            self.px[i:i + 3] = bytes(c)

    def fill(self, x0, y0, x1, y1, c):
        for y in range(y0, y1):
            for x in range(x0, x1):
                self.put(x, y, c)

    def hline(self, x, y, ln, c):
        self.fill(x, y, x + ln, y + 1, c)

    def vline(self, x, y, ln, c):
        self.fill(x, y, x + 1, y + ln, c)

    def line(self, x0, y0, x1, y1, c):
        dx, dy = x1 - x0, y1 - y0
        steps = int(max(abs(dx), abs(dy)))
        if steps <= 0:
            self.put(int(x0), int(y0), c)
            return
        for i in range(steps + 1):
            self.put(int(round(x0 + dx * i / steps)), int(round(y0 + dy * i / steps)), c)


def main():
    cv = Canvas(SIZE, SIZE)
    norm = 1.0 / math.sqrt(max(1.0, TEXEL))

    # 1) 地形采样（模拟 Java 的 world_surface + map color + hillshade）
    raw = [[(0, 0, 0)] * SIZE for _ in range(SIZE)]
    for pz in range(SIZE):
        wz = -RANGE + (pz + 0.5) * TEXEL
        for px in range(SIZE):
            wx = -RANGE + (px + 0.5) * TEXEL
            h = 74 + 22 * noise(wx, wz)
            he = 74 + 22 * noise(wx + TEXEL, wz)
            hs = 74 + 22 * noise(wx, wz + TEXEL)
            raw[px][pz] = terrain_color(h, he - h, hs - h, norm)

    # 2) 片元着色器（逐行移植）：圆盘 mask + 扫掠 + 距离环 + 暗角 + 扫描线
    R = SIZE / 2.0
    for pz in range(SIZE):
        v = (pz + 0.5) / SIZE
        for px in range(SIZE):
            u = (px + 0.5) / SIZE
            r = math.hypot(u - 0.5, v - 0.5) * 2.0
            if r >= 1.0:
                cv.put(px, pz, (0x0C, 0x10, 0x0C))      # mask=0：露出「世界」
                continue
            col, _ = glsl_fragment(raw[px][pz], u, v, t_sweep=0.9)
            # 贴图层的圆盘 alpha 再叠一次（与 Java circleMasked 一致）
            a = 255 if r <= 0.97 else max(0, int(255 * (1.0 - (r - 0.97) / 0.03)))
            bg = (0x0C, 0x10, 0x0C)
            cv.put(px, pz, tuple(int(col[c] * a / 255 + bg[c] * (1 - a / 255)) for c in range(3)))

    # 3) 外环 + 四方位刻线
    ccx = ccy = R
    seg = max(24, int(R * 2.2))
    for i in range(seg + 1):
        a0 = 2 * math.pi * i / seg
        a1 = 2 * math.pi * (i + 1) / seg
        cv.line(ccx + math.cos(a0) * (R - 0.5), ccy + math.sin(a0) * (R - 0.5),
                ccx + math.cos(a1) * (R - 0.5), ccy + math.sin(a1) * (R - 0.5),
                (0x55, 0x8A, 0x55))
    for k in range(4):
        a = k * math.pi / 2
        cv.line(ccx + math.cos(a) * (R + 1), ccy + math.sin(a) * (R + 1),
                ccx + math.cos(a) * (R + 5), ccy + math.sin(a) * (R + 5), (0x70, 0xC0, 0x70))

    # 4) 自机航向三角
    ux, uz = 0.86, -0.5
    tip = (ccx + ux * 6, ccy + uz * 6)
    left = (ccx - ux * 3 - uz * 3.5, ccy - uz * 3 + ux * 3.5)
    right = (ccx - ux * 3 + uz * 3.5, ccy - uz * 3 - ux * 3.5)
    for a, b in ((left, tip), (right, tip), (left, right)):
        cv.line(a[0], a[1], b[0], b[1], TEXT)

    # 5) 目标点（按 Java 规则裁剪到圆盘内）
    def to_px(wx, wz):
        return int(round(ccx + wx / SCALE)), int(round(ccy + wz / SCALE))

    def inside(p):
        return math.hypot(p[0] - ccx, p[1] - ccy) <= R - 2

    air1 = to_px(72, -96)
    air2 = to_px(-108, 44)
    ground = to_px(40, 120)
    miss = to_px(-24, -140)
    mob = to_px(130, 20)
    for (px, py) in (air1, air2):
        if not inside((px, py)):
            continue
        cv.fill(px - 1, py - 2, px + 2, py - 1, AIR)
        cv.fill(px - 2, py - 1, px + 3, py + 1, AIR)
        cv.fill(px - 1, py + 1, px + 2, py + 2, AIR)
    if inside(ground):
        cv.fill(ground[0] - 1, ground[1] - 1, ground[0] + 2, ground[1] + 2, GROUND)
    if inside(miss):
        px, py = miss
        for dx, dy in ((-2, -2), (2, -2), (-2, 2), (2, 2)):
            cv.fill(px + dx, py + dy, px + dx + 1, py + dy + 1, MISSILE)
        cv.fill(px, py, px + 1, py + 1, MISSILE)
    if inside(mob):
        cv.put(mob[0], mob[1], MOB)

    # 6) 读数占位
    cv.fill(SIZE // 2 - 1, 3, SIZE // 2, 6, GREEN_SOFT)               # "N"
    cv.fill(4, SIZE + 1, 30, SIZE + 2, DANGER)                        # "TGT 96m"
    cv.fill(SIZE - 24, SIZE + 1, SIZE - 4, SIZE + 2, GREEN_DIM)       # "160m"

    # 放大 5×
    S = 5
    big = Canvas(SIZE * S + 12, SIZE * S + 16, bg=(0x1B, 0x22, 0x2E))
    for y in range(SIZE):
        for x in range(SIZE):
            i = (y * SIZE + x) * 4
            for dy in range(S):
                for dx in range(S):
                    big.put(6 + x * S + dx, 6 + y * S + dy, cv.px[i:i + 3])
    os.makedirs("build/reports", exist_ok=True)
    write_png("build/reports/j20_minimap.png", big.w, big.h, big.px)

    # ---- 数值断言 ----
    checks = []
    for (wx, wz, expect) in ((0, 0, (50, 50)), (80, 0, (75, 50)),
                             (-80, 0, (25, 50)), (0, 80, (50, 75)),
                             (0, -80, (50, 25)), (160, 160, (100, 100))):
        px, py = to_px(wx, wz)
        checks.append((f"({wx},{wz}) -> ({px},{py})", (px, py) == expect))
    # 圆盘裁剪断言：可见半径 50px = 160 格，留 2px 余量 → 150 格在盘内、165 格被裁
    checks.append(("150 格在盘内", inside(to_px(0, 150))))
    checks.append(("165 格被裁掉", not inside(to_px(0, 165))))
    for name, ok in checks:
        print(("PASS" if ok else "FAIL"), name)
    print("ALL PASS" if all(o for _, o in checks) else "HAS FAILURE")
    print("wrote build/reports/j20_minimap.png", big.w, big.h)


if __name__ == "__main__":
    main()
