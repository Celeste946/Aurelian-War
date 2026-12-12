"""导弹装填窗口的静态版式还原（与 TelMissileScreen 同一套数值，仅示意几何与配色）。

为什么做这张图：GUI 是「半透明无边框」的，边框一旦画错就变成普通窗口；离线用同
一套坐标先核对版式（面板 300×172、四格弹位 2×2/单格 30 + 间隔 4、背包 9×4、间隔 6），
再进游戏看效果。

字色约束：只有白/黄/红三种（0xFFFFFFFF / 0xFFFFD24A / 0xFFFF5A5A），本图同款。

输出：build/reports/tel_missile_gui.png（文字用色块占位，不伪造字体）
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from j20_uv_alpha_audit import decode_png  # noqa: E402
from pack_item_icons import write_png  # noqa: E402

# 与 Java 相同
PANEL_W, PANEL_H = 300, 172
CELL, CELL_GAP, SLOT = 30, 4, 18
SCREEN_W, SCREEN_H = 480, 270          # GUI 逻辑分辨率（再整体放大 2×）
SCALE = 2

PANEL_BG = (0x0E, 0x10, 0x14)
SLOT_BG = (0x3A, 0x3A, 0x3A)
USABLE = (0xD2, 0x9A, 0x2A)            # 黄（可装填）
HOVER = (0xFF, 0xD2, 0x4A)             # 亮黄（hover/选中）
TEXT_PH = (0xFF, 0xFF, 0xFF)           # 白（文字占位）
DIM_PH = (0xB0, 0xB0, 0xB0)            # 白（半透明占位）
ACCENT_PH = (0xFF, 0xD2, 0x4A)

ICON = "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/textures/item/fattah_missile.png"


class Canvas:
    def __init__(self, w, h):
        self.w, self.h = w, h
        self.px = bytearray(w * h * 4)

    def fill(self, x0, y0, x1, y1, c, alpha=255):
        for y in range(max(0, y0), min(self.h, y1)):
            for x in range(max(0, x0), min(self.w, x1)):
                i = (y * self.w + x) * 4
                self.px[i] = (self.px[i] * (255 - alpha) + c[0] * alpha) // 255
                self.px[i + 1] = (self.px[i + 1] * (255 - alpha) + c[1] * alpha) // 255
                self.px[i + 2] = (self.px[i + 2] * (255 - alpha) + c[2] * alpha) // 255
                self.px[i + 3] = 255

    def icon(self, path, x, y, size):
        """把任意尺寸的图标最近邻缩放到 size×size 再贴合（游戏内 item 图标恒为 16×16）。"""
        w, h, ch, px = decode_png(path)
        for dy in range(size):
            for dx in range(size):
                sx = dx * w // size
                sy = dy * h // size
                si = (sy * w + sx) * ch
                a = px[si + 3]
                if a < 8:
                    continue
                i = ((y + dy) * self.w + (x + dx)) * 4
                f = a / 255.0
                for c in range(3):
                    self.px[i + c] = int(px[si + c] * f + self.px[i + c] * (1 - f))
                self.px[i + 3] = 255


def main():
    cv = Canvas(SCREEN_W, SCREEN_H)
    # 背景：模拟游戏世界（深色棋盘），再压 40% 黑
    for y in range(SCREEN_H):
        for x in range(SCREEN_W):
            i = (y * SCREEN_W + x) * 4
            v = 60 + ((x // 16 + y // 16) % 2) * 12
            cv.px[i:i + 4] = bytes((v, v + 6, v - 4, 255))
    cv.fill(0, 0, SCREEN_W, SCREEN_H, (0, 0, 0), 0x66)

    px0 = (SCREEN_W - PANEL_W) // 2
    py0 = (SCREEN_H - PANEL_H) // 2
    # 无边框：只有底色
    cv.fill(px0, py0, px0 + PANEL_W, py0 + PANEL_H, PANEL_BG, 0xC8)

    # 标题占位（左：标题，右：副标题）
    cv.fill(px0 + 12, py0 + 10, px0 + 52, py0 + 15, TEXT_PH, 255)
    cv.fill(px0 + PANEL_W - 108, py0 + 10, px0 + PANEL_W - 12, py0 + 15, DIM_PH, 150)
    # 背包标题
    cv.fill(px0 + 112, py0 + 23, px0 + 130, py0 + 27, DIM_PH, 150)

    # 四格弹位（2×2）：0 号选中（黄框）、1 号有弹、2/3 号空
    gx, gy = px0 + 16, py0 + 32
    for i in range(4):
        x = gx + (i % 2) * (CELL + CELL_GAP)
        y = gy + (i // 2) * (CELL + CELL_GAP)
        cv.fill(x, y, x + CELL, y + CELL, SLOT_BG, 0x30)
        if i == 0:
            # 选中：黄底 + 1px 黄框
            cv.fill(x, y, x + CELL, y + CELL, HOVER, 0x35)
            for ex in range(x - 1, x + CELL + 1):
                for ey in (y - 1, y + CELL):
                    i2 = (ey * SCREEN_W + ex) * 4
                    cv.px[i2:i2 + 4] = bytes((*HOVER, 255))
            for ey in range(y - 1, y + CELL + 1):
                for ex in (x - 1, x + CELL):
                    i2 = (ey * SCREEN_W + ex) * 4
                    cv.px[i2:i2 + 4] = bytes((*HOVER, 255))
            cv.icon(ICON, x + 7, y + 5, 16)
            # 数量角标占位（白）
            cv.fill(x + CELL - 8, y + CELL - 8, x + CELL - 2, y + CELL - 3, TEXT_PH, 200)
        elif i == 1:
            cv.icon(ICON, x + 7, y + 5, 16)
        else:
            # 「空」占位
            cv.fill(x + 13, y + 13, x + 17, y + 17, DIM_PH, 120)

    # 弹位状态：型号（黄）/ 数量（黄）/ 合计（白）
    sy = gy + 2 * CELL + CELL_GAP + 6
    cv.fill(gx, sy, gx + 54, sy + 4, ACCENT_PH, 255)
    cv.fill(gx, sy + 10, gx + 34, sy + 14, ACCENT_PH, 220)
    cv.fill(gx, sy + 22, gx + 60, sy + 26, DIM_PH, 150)

    # 背包 9×4（主背包 + 快捷栏）
    inv_x, inv_y = px0 + 112, py0 + 32
    for row in range(4):
        yy = inv_y + row * SLOT + (6 if row == 3 else 0)
        for col in range(9):
            xx = inv_x + col * SLOT
            cv.fill(xx, yy, xx + SLOT - 2, yy + SLOT - 2, SLOT_BG, 0x30)
    # 三格「可装填」高亮 + 一格 hover
    for col, alpha in ((0, 0x30), (3, 0x30), (5, 0x55)):
        xx = inv_x + col * SLOT
        cv.fill(xx, inv_y, xx + SLOT - 2, inv_y + SLOT - 2, USABLE, alpha)
        cv.icon(ICON, xx + 1, inv_y + 1, 16)
    xx = inv_x + 3 * SLOT
    cv.fill(xx, inv_y + 3 * SLOT + 6, xx + SLOT - 2, inv_y + 4 * SLOT + 4, HOVER, 0x50)
    cv.icon(ICON, xx + 1, inv_y + 3 * SLOT + 7, 16)

    # 底部提示占位（白）
    cv.fill(px0 + 12, py0 + PANEL_H - 12, px0 + 170, py0 + PANEL_H - 8, DIM_PH, 140)

    # 放大
    W, H = SCREEN_W * SCALE, SCREEN_H * SCALE
    big = bytearray(W * H * 4)
    for y in range(H):
        for x in range(W):
            si = ((y // SCALE) * SCREEN_W + (x // SCALE)) * 4
            di = (y * W + x) * 4
            big[di:di + 4] = cv.px[si:si + 4]
    os.makedirs("build/reports", exist_ok=True)
    write_png("build/reports/tel_missile_gui.png", W, H, big)
    print("wrote build/reports/tel_missile_gui.png", W, H)


if __name__ == "__main__":
    main()
