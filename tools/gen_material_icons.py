#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""gen_material_icons.py —— 生成 21 个合成链中间件的 16×16 像素图标与 item model。

只依赖标准库（zlib/struct），输出：
    src/main/resources/assets/<modid>/textures/item/<id>.png
    src/main/resources/assets/<modid>/models/item/<id>.json
    docs/preview_material_icons.png   （8× 拼图，便于目检）

设计约束：透明背景、1 px 深色外描边、每件 2–3 个色阶，与现有 16×16 弹药图标同风格。
"""
import json
import math
import os
import struct
import zlib

NS = "chinas-heavy-duty-steel-vehicles"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TEX = os.path.join(ROOT, "src/main/resources/assets", NS, "textures/item")
MODEL = os.path.join(ROOT, "src/main/resources/assets", NS, "models/item")
DOC = os.path.join(ROOT, "docs")

OUT = (30, 32, 26, 255)
STEEL_D = (92, 98, 104, 255)
STEEL = (140, 147, 154, 255)
STEEL_L = (190, 198, 206, 255)
TI_D = (118, 130, 144, 255)
TI = (168, 180, 194, 255)
TI_L = (224, 232, 242, 255)
GLINT = (150, 220, 240, 255)
OLIVE_D = (56, 64, 40, 255)
OLIVE = (94, 104, 66, 255)
OLIVE_L = (134, 146, 92, 255)
ORANGE_D = (150, 66, 24, 255)
ORANGE = (198, 98, 40, 255)
ORANGE_L = (232, 138, 66, 255)
GOLD = (214, 178, 74, 255)
GOLD_L = (246, 216, 126, 255)
GREEN_D = (40, 78, 50, 255)
GREEN = (62, 107, 69, 255)
CYAN = (110, 180, 190, 255)
BLACK = (36, 36, 34, 255)
WHITE = (226, 226, 210, 255)
YELLOW = (224, 195, 65, 255)
WOOD = (124, 100, 62, 255)
WOOD_L = (158, 130, 84, 255)
WOOD_D = (92, 72, 44, 255)


class Canvas:
    def __init__(self):
        self.d = bytearray(16 * 16 * 4)

    def put(self, x, y, c):
        if 0 <= x < 16 and 0 <= y < 16:
            i = (y * 16 + x) * 4
            self.d[i:i + 4] = bytes(c)

    def clear(self, x, y):
        if 0 <= x < 16 and 0 <= y < 16:
            i = (y * 16 + x) * 4
            self.d[i:i + 4] = b"\x00\x00\x00\x00"

    def rect(self, x0, y0, x1, y1, c):
        for y in range(min(y0, y1), max(y0, y1) + 1):
            for x in range(min(x0, x1), max(x0, x1) + 1):
                self.put(x, y, c)

    def line(self, x0, y0, x1, y1, c):
        dx, dy = abs(x1 - x0), -abs(y1 - y0)
        sx = 1 if x0 < x1 else -1
        sy = 1 if y0 < y1 else -1
        err = dx + dy
        while True:
            self.put(x0, y0, c)
            if x0 == x1 and y0 == y1:
                break
            e2 = 2 * err
            if e2 >= dy:
                err += dy
                x0 += sx
            if e2 <= dx:
                err += dx
                y0 += sy

    def disc(self, cx, cy, r, c):
        for y in range(cy - r, cy + r + 1):
            for x in range(cx - r, cx + r + 1):
                if (x - cx) ** 2 + (y - cy) ** 2 <= r * r + r * 0.5:
                    self.put(x, y, c)

    def ring(self, cx, cy, r, c):
        for i in range(720):
            a = math.radians(i / 2)
            self.put(round(cx + math.cos(a) * r), round(cy + math.sin(a) * r), c)

    def poly(self, pts, c):
        ys = [p[1] for p in pts]
        for y in range(min(ys), max(ys) + 1):
            xs = []
            for i in range(len(pts)):
                x0, y0 = pts[i]
                x1, y1 = pts[(i + 1) % len(pts)]
                if (y0 <= y < y1) or (y1 <= y < y0):
                    xs.append(x0 + (y - y0) * (x1 - x0) / (y1 - y0))
            xs.sort()
            for i in range(0, len(xs) - 1, 2):
                for x in range(int(math.ceil(xs[i])), int(math.floor(xs[i + 1])) + 1):
                    self.put(x, y, c)

    def outline(self, c=OUT):
        src = bytes(self.d)
        def a(x, y):
            if not (0 <= x < 16 and 0 <= y < 16):
                return 0
            return src[(y * 16 + x) * 4 + 3]
        for y in range(16):
            for x in range(16):
                if a(x, y) == 0 and (a(x - 1, y) or a(x + 1, y) or a(x, y - 1) or a(x, y + 1)):
                    self.put(x, y, c)


# ---------------------------------------------------------------- 图标
def ingot(c, base, light, dark):
    rows = [(5, 10), (4, 11), (3, 12), (3, 12), (3, 12), (4, 11)]
    for i, (x0, x1) in enumerate(rows):
        c.rect(x0, 6 + i, x1, 6 + i, base)
    c.rect(4, 7, 7, 7, light)
    c.rect(3, 11, 8, 11, dark)
    c.rect(9, 6, 10, 6, light)


def i_steel_ingot(c):
    ingot(c, STEEL, STEEL_L, STEEL_D)


def i_steel_plate(c):
    for i, (x0, y) in enumerate([(3, 3), (4, 6), (3, 9)]):
        c.rect(x0, y, x0 + 8, y + 2, STEEL)
        c.rect(x0, y, x0 + 8, y, STEEL_L)
        c.rect(x0, y + 2, x0 + 8, y + 2, STEEL_D)


def i_steel_frame(c):
    c.rect(2, 2, 13, 13, STEEL)
    for y in range(6, 10):
        for x in range(6, 10):
            c.clear(x, y)
    for (x, y) in [(3, 3), (11, 3), (3, 11), (11, 11)]:
        c.rect(x, y, x + 1, y + 1, STEEL_L)


def i_titanium_mix(c):
    for i, (x0, x1) in enumerate([(4, 11), (4, 11), (5, 10), (5, 10), (5, 10), (6, 9)]):
        c.rect(x0, 8 + i, x1, 8 + i, STEEL_D if i else STEEL)
    c.rect(3, 7, 12, 7, STEEL_L)
    c.rect(5, 4, 10, 6, TI)
    c.rect(6, 3, 9, 3, TI_L)
    c.line(12, 5, 13, 3, ORANGE)
    c.put(12, 4, ORANGE_L)


def i_titanium_alloy(c):
    ingot(c, TI, TI_L, TI_D)
    c.line(5, 8, 8, 8, GLINT)


def i_composite_panel(c):
    c.rect(2, 4, 13, 12, OLIVE_D)
    c.rect(3, 5, 12, 11, OLIVE)
    c.rect(3, 5, 12, 5, OLIVE_L)
    for (x, y) in [(4, 7), (7, 7), (10, 7), (5, 9), (8, 9), (11, 9)]:
        c.rect(x, y, x + 1, y + 1, OLIVE_D)


def i_ram_coating(c):
    c.rect(3, 6, 9, 13, STEEL_D)
    c.rect(4, 7, 8, 12, (44, 46, 42, 255))
    c.rect(2, 5, 10, 6, STEEL)
    c.rect(3, 4, 9, 4, STEEL_L)
    c.line(12, 4, 13, 9, WOOD)
    c.rect(10, 9, 13, 11, BLACK)
    c.put(11, 9, (90, 90, 84, 255))


def i_circuit_board(c):
    c.rect(2, 3, 13, 12, GREEN_D)
    c.rect(3, 4, 12, 11, GREEN)
    c.rect(5, 6, 8, 9, BLACK)
    c.rect(6, 5, 7, 5, GOLD)
    c.rect(6, 10, 7, 10, GOLD)
    c.line(4, 5, 4, 10, GOLD)
    c.line(4, 10, 9, 10, GOLD)
    c.line(10, 4, 12, 4, GOLD)
    c.put(12, 8, GOLD_L)
    c.put(4, 4, GOLD_L)


def i_servo_motor(c):
    c.rect(2, 6, 9, 11, STEEL_D)
    c.rect(3, 7, 9, 10, STEEL)
    c.rect(3, 7, 9, 7, STEEL_L)
    c.disc(4, 9, 2, STEEL_D)
    c.disc(11, 8, 3, GOLD)
    c.disc(11, 8, 1, STEEL_D)
    for (x, y) in [(11, 4), (11, 12), (7, 8), (15, 8)]:
        c.put(x, y, GOLD_L)


def i_radar_module(c):
    c.rect(2, 5, 13, 10, STEEL_D)
    c.rect(3, 6, 12, 9, (58, 86, 96, 255))
    for y in (7, 8):
        c.line(4, y, 11, y, CYAN)
    c.line(4, 9, 9, 9, (170, 230, 240, 255))
    c.rect(7, 11, 8, 13, STEEL_D)


def i_jet_engine(c):
    c.disc(8, 8, 6, STEEL_D)
    c.disc(8, 8, 5, STEEL)
    c.disc(8, 8, 4, (54, 58, 62, 255))
    for k in range(8):
        a = math.radians(k * 45)
        c.line(8, 8, round(8 + math.cos(a) * 4), round(8 + math.sin(a) * 4), STEEL_L)
    c.disc(8, 8, 1, GOLD)
    c.put(8, 8, GOLD_L)


def i_rocket_motor(c):
    c.rect(5, 3, 10, 9, STEEL)
    c.rect(5, 3, 10, 3, STEEL_L)
    c.rect(5, 8, 10, 9, ORANGE)
    c.rect(6, 10, 9, 10, STEEL_D)
    c.rect(5, 11, 10, 11, STEEL_D)
    c.rect(4, 12, 11, 13, (56, 56, 52, 255))
    c.rect(6, 12, 9, 12, ORANGE_D)


def bomb(c, body, band, trefoil=False):
    c.disc(8, 5, 3, body)
    c.rect(5, 5, 10, 10, body)
    c.disc(8, 10, 3, body)
    c.rect(3, 11, 4, 13, STEEL_D)
    c.rect(11, 11, 12, 13, STEEL_D)
    c.rect(7, 12, 8, 14, STEEL_D)
    if trefoil:
        c.rect(5, 7, 10, 9, BLACK)
        c.put(8, 8, YELLOW)
        c.put(6, 9, YELLOW)
        c.put(10, 9, YELLOW)
        c.put(8, 6, YELLOW)
    else:
        c.rect(5, 8, 10, 9, band)


def i_warhead_conventional(c):
    bomb(c, OLIVE, YELLOW)


def i_warhead_nuclear(c):
    bomb(c, OLIVE_D, BLACK, trefoil=True)


def crate(c, base, light, dark, stencil):
    c.rect(2, 3, 13, 13, base)
    c.rect(2, 3, 13, 3, light)
    c.rect(2, 7, 13, 7, dark)
    c.rect(2, 11, 13, 11, dark)
    c.rect(2, 3, 2, 13, dark)
    c.rect(13, 3, 13, 13, dark)
    c.line(4, 9, 10, 9, stencil)
    c.line(7, 7, 7, 11, stencil)
    c.put(11, 8, stencil)


def i_airframe_kit_light(c):
    crate(c, WOOD, WOOD_L, WOOD_D, WHITE)


def i_airframe_kit_heavy(c):
    crate(c, OLIVE, OLIVE_L, OLIVE_D, WHITE)
    for (x, y) in [(3, 4), (12, 4), (3, 12), (12, 12)]:
        c.put(x, y, STEEL_L)
    c.poly([(8, 5), (12, 9), (8, 8), (4, 9)], WHITE)


def i_launch_chassis(c):
    c.rect(1, 7, 14, 9, OLIVE_D)
    c.rect(1, 4, 5, 7, OLIVE)
    c.rect(2, 5, 4, 6, (86, 110, 118, 255))
    c.rect(6, 8, 13, 10, OLIVE)
    for x in (3, 7, 11, 14):
        c.disc(x, 11, 2, (44, 44, 42, 255))
        c.disc(x, 11, 1, STEEL_D)


def i_rotor_assembly(c):
    for (dx, dy) in [(-1, -1), (1, -1), (-1, 1), (1, 1)]:
        c.line(8, 8, 8 + dx * 5, 8 + dy * 5, STEEL)
        c.line(8 + dx, 8 + dy, 8 + dx * 5, 8 + dy * 5, STEEL_L)
    c.disc(8, 8, 2, STEEL_D)
    c.disc(8, 8, 1, GOLD)


def i_swing_wing_assembly(c):
    c.rect(7, 2, 8, 13, STEEL_D)
    c.poly([(7, 4), (2, 9), (3, 11), (7, 10)], TI)
    c.poly([(8, 4), (13, 9), (12, 11), (8, 10)], TI)
    c.line(3, 9, 7, 7, TI_L)
    c.line(12, 9, 8, 7, TI_L)
    c.put(5, 10, ORANGE)
    c.put(10, 10, ORANGE)


def i_gatling_assembly(c):
    c.disc(8, 8, 6, STEEL_D)
    c.disc(8, 8, 5, STEEL)
    for k in range(7):
        a = math.radians(-90 + k * 360 / 7)
        c.disc(round(8 + math.cos(a) * 3), round(8 + math.sin(a) * 3), 1, (46, 48, 46, 255))
    c.disc(8, 8, 1, GOLD)


def i_missile_bus(c):
    c.rect(6, 2, 9, 13, STEEL)
    c.rect(7, 1, 8, 1, STEEL_L)
    c.rect(6, 4, 9, 5, ORANGE)
    c.rect(6, 9, 9, 10, ORANGE)
    c.rect(7, 2, 8, 3, STEEL_L)
    c.rect(7, 12, 8, 13, STEEL_D)


ICONS = {
    "steel_ingot": i_steel_ingot,
    "steel_plate": i_steel_plate,
    "steel_frame": i_steel_frame,
    "titanium_mix": i_titanium_mix,
    "titanium_alloy": i_titanium_alloy,
    "composite_panel": i_composite_panel,
    "ram_coating": i_ram_coating,
    "circuit_board": i_circuit_board,
    "servo_motor": i_servo_motor,
    "radar_module": i_radar_module,
    "jet_engine": i_jet_engine,
    "rocket_motor": i_rocket_motor,
    "warhead_conventional": i_warhead_conventional,
    "warhead_nuclear": i_warhead_nuclear,
    "airframe_kit_light": i_airframe_kit_light,
    "airframe_kit_heavy": i_airframe_kit_heavy,
    "launch_chassis": i_launch_chassis,
    "rotor_assembly": i_rotor_assembly,
    "swing_wing_assembly": i_swing_wing_assembly,
    "gatling_assembly": i_gatling_assembly,
    "missile_bus": i_missile_bus,
}


def write_png(path, w, h, data):
    raw = b"".join(b"\x00" + bytes(data[y * w * 4:(y + 1) * w * 4]) for y in range(h))

    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(raw, 9))
           + chunk(b"IEND", b""))
    open(path, "wb").write(png)


def main():
    os.makedirs(TEX, exist_ok=True)
    os.makedirs(MODEL, exist_ok=True)
    os.makedirs(DOC, exist_ok=True)

    for iid, fn in ICONS.items():
        c = Canvas()
        fn(c)
        c.outline()
        write_png(os.path.join(TEX, iid + ".png"), 16, 16, c.d)
        model = {
            "parent": "item/generated",
            "textures": {"layer0": "%s:item/%s" % (NS, iid)},
        }
        with open(os.path.join(MODEL, iid + ".json"), "w", encoding="utf-8") as f:
            json.dump(model, f, indent=2)
            f.write("\n")

    # 8× 拼图，7 列，深灰棋盘底，便于目检
    cols, scale, pad = 7, 8, 8
    rows = (len(ICONS) + cols - 1) // cols
    cell = 16 * scale
    W = cols * (cell + pad) + pad
    H = rows * (cell + pad) + pad
    sheet = bytearray(W * H * 4)
    for y in range(H):
        for x in range(W):
            i = (y * W + x) * 4
            v = 58 if ((x // 8 + y // 8) % 2 == 0) else 44
            sheet[i:i + 4] = bytes((v, v, v, 255))
    for idx, iid in enumerate(ICONS):
        c = Canvas()
        ICONS[iid](c)
        c.outline()
        ox = pad + (idx % cols) * (cell + pad)
        oy = pad + (idx // cols) * (cell + pad)
        for y in range(16):
            for x in range(16):
                si = (y * 16 + x) * 4
                a = c.d[si + 3]
                if a == 0:
                    continue
                for dy in range(scale):
                    for dx in range(scale):
                        di = ((oy + y * scale + dy) * W + (ox + x * scale + dx)) * 4
                        sheet[di:di + 4] = c.d[si:si + 4]
    write_png(os.path.join(DOC, "preview_material_icons.png"), W, H, sheet)
    print("icons=%d sheet=%dx%d" % (len(ICONS), W, H))


if __name__ == "__main__":
    main()
