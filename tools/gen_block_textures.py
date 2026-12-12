#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""gen_block_textures.py —— 生成矿物/功能方块/新物品的 16×16 贴图。

只依赖标准库；输出到 assets/<ns>/textures/block 与 textures/item。
调色板与项目现有材质一致：钢灰 + 军绿 + 橙色警示 + 青色电量。
"""
import os
import struct
import zlib

NS = "chinas-heavy-duty-steel-vehicles"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BTEX = os.path.join(ROOT, "src/main/resources/assets", NS, "textures/block")
ITEX = os.path.join(ROOT, "src/main/resources/assets", NS, "textures/item")

STEEL_D = (72, 78, 84, 255)
STEEL = (108, 115, 122, 255)
STEEL_L = (152, 160, 168, 255)
DARK = (40, 44, 48, 255)
DARK2 = (56, 61, 66, 255)
ORANGE = (198, 98, 40, 255)
ORANGE_L = (232, 138, 66, 255)
CYAN = (110, 215, 230, 255)
CYAN_D = (38, 118, 132, 255)
COPPER = (168, 108, 58, 255)
COPPER_L = (212, 152, 92, 255)
STONE = (122, 122, 120, 255)
STONE_D = (102, 102, 100, 255)
STONE_L = (140, 140, 138, 255)
DSLATE = (76, 76, 80, 255)
DSLATE_D = (60, 60, 64, 255)
DSLATE_L = (92, 92, 96, 255)
TI_ORE = (196, 216, 232, 255)
TI_ORE_D = (132, 158, 180, 255)
W_ORE = (210, 174, 96, 255)
W_ORE_D = (154, 120, 58, 255)
OUT = (28, 30, 34, 255)


class Canvas:
    def __init__(self, size=16):
        self.n = size
        self.d = bytearray(size * size * 4)

    def put(self, x, y, c):
        if 0 <= x < self.n and 0 <= y < self.n:
            i = (y * self.n + x) * 4
            self.d[i:i + 4] = bytes(c)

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


def rnd(x, y, seed=0):
    h = (x * 374761393 + y * 668265263 + seed * 1442695040) & 0xFFFFFFFF
    h = (h ^ (h >> 13)) * 1274126177 & 0xFFFFFFFF
    return ((h ^ (h >> 16)) & 0xFFFFFFFF) / 4294967296.0


def write_png(path, c):
    raw = b"".join(b"\x00" + bytes(c.d[y * c.n * 4:(y + 1) * c.n * 4]) for y in range(c.n))

    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", c.n, c.n, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(raw, 9))
           + chunk(b"IEND", b""))
    open(path, "wb").write(png)


def stone_base(c, base, dark, light, seed):
    for y in range(16):
        for x in range(16):
            r = rnd(x, y, seed)
            c.put(x, y, dark if r < 0.24 else (light if r > 0.82 else base))


def ore(c, base, dark, light, ore_a, ore_b, seed):
    stone_base(c, base, dark, light, seed)
    clusters = [(3, 3), (10, 2), (5, 10), (12, 9), (8, 6)]
    for i, (cx, cy) in enumerate(clusters):
        c.put(cx, cy, ore_a)
        c.put(cx + 1, cy, ore_b)
        c.put(cx, cy + 1, ore_b)
        if i % 2 == 0:
            c.put(cx + 1, cy + 1, ore_a)
        if i % 3 == 0:
            c.put(cx - 1, cy + 1, ore_b)


def machine_side(c, accent):
    c.rect(0, 0, 15, 15, STEEL)
    for y in range(16):
        for x in range(16):
            r = rnd(x, y, 7)
            if r < 0.10:
                c.put(x, y, STEEL_D)
            elif r > 0.92:
                c.put(x, y, STEEL_L)
    c.rect(0, 0, 0, 15, STEEL_D)
    c.rect(15, 0, 15, 15, STEEL_D)
    c.rect(0, 0, 15, 0, STEEL_D)
    c.rect(0, 15, 15, 15, STEEL_D)
    c.line(5, 1, 5, 14, STEEL_D)
    c.line(10, 1, 10, 14, STEEL_D)
    for (x, y) in [(2, 2), (7, 2), (12, 2), (2, 12), (12, 12)]:
        c.rect(x, y, x + 1, y + 1, STEEL_L)
        c.put(x + 1, y + 1, STEEL_D)
    c.rect(0, 13, 15, 14, accent)


def machine_top(c, accent):
    c.rect(0, 0, 15, 15, STEEL)
    c.rect(0, 0, 15, 0, STEEL_L)
    c.rect(0, 15, 15, 15, STEEL_D)
    c.rect(3, 3, 12, 12, DARK2)
    c.rect(4, 4, 11, 11, STEEL_D)
    for i in range(4, 12, 2):
        c.line(4, i, 11, i, STEEL_D)
        c.put(i, 5, STEEL_L)
    c.rect(7, 7, 8, 8, accent)
    for (x, y) in [(1, 1), (14, 1), (1, 14), (14, 14)]:
        c.put(x, y, STEEL_L)


def machine_front(c, accent):
    c.rect(0, 0, 15, 15, DARK)
    c.rect(0, 0, 15, 0, STEEL)
    c.rect(0, 15, 15, 15, STEEL_D)
    c.rect(1, 1, 14, 14, DARK2)
    for y in range(11, 15, 2):
        for x in range(2, 14, 2):
            c.put(x, y, accent)
            c.put(x + 1, y, DARK)
    for (x, y) in [(2, 2), (13, 2)]:
        c.rect(x, y, x + 1, y + 1, STEEL_L)


def gauge(c, color, level):
    c.rect(0, 0, 15, 15, DARK2)
    c.rect(0, 0, 15, 0, STEEL)
    c.rect(0, 15, 15, 15, STEEL_D)
    c.rect(3, 2, 12, 13, (24, 26, 28, 255))
    h = round(11 * level / 4.0)
    if h > 0:
        c.rect(4, 13 - h, 11, 12, color)
        c.rect(4, 13 - h, 11, 13 - h, tuple(min(255, v + 24) for v in color[:3]) + (255,))
    for y in range(3, 13, 2):
        c.put(2, y, STEEL_L)
        c.put(13, y, STEEL_L)


def copper_coil(c):
    c.rect(0, 0, 15, 15, COPPER)
    for y in range(16):
        for x in range(16):
            r = rnd(x, y, 31)
            if r < 0.12:
                c.put(x, y, COPPER_L)
    for y in range(1, 15, 3):
        c.line(0, y, 15, y, (120, 72, 38, 255))
        c.line(0, y + 1, 15, y + 1, COPPER_L)
    c.rect(0, 0, 0, 15, (120, 72, 38, 255))
    c.rect(15, 0, 15, 15, (120, 72, 38, 255))


def refinery_glass(c):
    c.rect(0, 0, 15, 15, (36, 64, 70, 255))
    c.rect(1, 1, 14, 14, (52, 92, 98, 255))
    c.rect(1, 1, 1, 14, STEEL_D)
    c.rect(14, 1, 14, 14, STEEL_D)
    c.rect(1, 1, 14, 1, STEEL)
    c.rect(1, 14, 14, 14, STEEL_D)
    for x in (4, 8, 12):
        c.line(x, 2, x, 13, (86, 150, 158, 255))
    for y in (4, 7, 10):
        c.line(2, y, 13, y, (30, 54, 60, 255))
    c.rect(5, 3, 7, 3, (140, 210, 218, 255))


def pipe_texture_32(c):
    # 自定义管线材质：深枪灰橡胶钢丝软管 + 两道橙色警示环 + 铆钉
    for y in range(32):
        for x in range(32):
            v = 54 + int(10 * rnd(x, y, 61))
            c.put(x, y, (v, v + 4, v + 8, 255))
    # 环向编织纹（竖向 => 绕管一圈）
    for x in range(0, 32, 3):
        for y in range(32):
            c.put(x, y, (96, 102, 110, 255))
            c.put(x + 1, y, (40, 44, 50, 255))
    # 两道警示环
    for x0 in (9, 23):
        c.rect(x0, 0, x0 + 2, 31, (198, 98, 40, 255))
        c.rect(x0, 0, x0, 31, (232, 138, 66, 255))
        for y in range(0, 32, 4):
            c.line(x0 + 1, y, x0 + 2, y + 1, (36, 38, 40, 255))
    # 铆钉 / 边缘
    for (x, y) in [(2, 2), (29, 2), (2, 29), (29, 29)]:
        c.rect(x - 1, y - 1, x + 1, y + 1, (150, 158, 168, 255))
        c.put(x, y, (74, 80, 88, 255))
    c.rect(0, 0, 31, 0, (120, 128, 138, 255))
    c.rect(0, 31, 31, 31, (28, 32, 36, 255))


def pipe_texture(c):
    c.rect(0, 0, 15, 15, (128, 104, 66, 255))
    for y in range(16):
        for x in range(16):
            if rnd(x, y, 41) < 0.12:
                c.put(x, y, (160, 132, 86, 255))
    for y in range(1, 16, 3):
        c.line(0, y, 15, y, (176, 146, 96, 255))
        c.line(0, y + 1, 15, y + 1, (82, 64, 40, 255))
    c.rect(0, 0, 0, 15, (70, 54, 34, 255))
    c.rect(15, 0, 15, 15, (70, 54, 34, 255))


def raw_chunk(c, base, dark, light, seed):
    rows = [(5, 10), (3, 12), (2, 13), (2, 13), (3, 12), (4, 11), (5, 10)]
    for i, (x0, x1) in enumerate(rows):
        for x in range(x0, x1 + 1):
            c.put(x, 5 + i, base if rnd(x, i, seed) > 0.3 else dark)
    c.put(5, 6, light); c.put(9, 8, light); c.put(7, 10, light)
    c.put(11, 7, dark); c.put(4, 9, dark)


def ingot_icon(c, base, light, dark):
    rows = [(5, 10), (4, 11), (3, 12), (3, 12), (3, 12), (4, 11)]
    for i, (x0, x1) in enumerate(rows):
        c.rect(x0, 6 + i, x1, 6 + i, base)
    c.rect(4, 7, 7, 7, light)
    c.rect(3, 11, 8, 11, dark)


def canister_icon(c):
    c.rect(4, 3, 11, 5, STEEL_L)
    c.rect(5, 2, 10, 2, STEEL_D)
    c.rect(3, 5, 12, 14, STEEL)
    c.rect(4, 6, 11, 13, DARK2)
    c.rect(4, 8, 11, 11, ORANGE)
    c.rect(4, 8, 11, 8, ORANGE_L)
    c.put(4, 6, STEEL_L); c.put(11, 6, STEEL_L)
    c.rect(12, 7, 13, 10, STEEL_D)
    c.rect(6, 6, 9, 6, DARK)


def cell_icon(c):
    c.rect(4, 4, 11, 14, STEEL)
    c.rect(5, 5, 10, 13, DARK2)
    c.rect(5, 8, 10, 11, CYAN_D)
    c.rect(5, 8, 10, 8, CYAN)
    c.rect(6, 2, 9, 3, STEEL_L)
    c.rect(6, 2, 6, 2, CYAN)
    c.rect(4, 12, 4, 13, STEEL_L)
    c.rect(11, 12, 11, 13, STEEL_L)


def main():
    os.makedirs(BTEX, exist_ok=True)
    os.makedirs(ITEX, exist_ok=True)

    # 矿物
    c = Canvas(); ore(c, STONE, STONE_D, STONE_L, TI_ORE, TI_ORE_D, 11); write_png(os.path.join(BTEX, "titanium_ore.png"), c)
    c = Canvas(); ore(c, DSLATE, DSLATE_D, DSLATE_L, TI_ORE, TI_ORE_D, 12); write_png(os.path.join(BTEX, "deepslate_titanium_ore.png"), c)
    c = Canvas(); ore(c, STONE, STONE_D, STONE_L, W_ORE, W_ORE_D, 13); write_png(os.path.join(BTEX, "tungsten_ore.png"), c)
    c = Canvas(); ore(c, DSLATE, DSLATE_D, DSLATE_L, W_ORE, W_ORE_D, 14); write_png(os.path.join(BTEX, "deepslate_tungsten_ore.png"), c)

    # 燃油泵
    c = Canvas(); machine_side(c, ORANGE); write_png(os.path.join(BTEX, "fuel_pump_side.png"), c)
    c = Canvas(); machine_top(c, ORANGE); write_png(os.path.join(BTEX, "fuel_pump_top.png"), c)
    c = Canvas(); machine_front(c, ORANGE); write_png(os.path.join(BTEX, "fuel_pump_front.png"), c)
    for lv in range(5):
        c = Canvas(); gauge(c, ORANGE, lv); write_png(os.path.join(BTEX, "fuel_pump_gauge_%d.png" % lv), c)

    # 供电方块
    c = Canvas(); machine_side(c, CYAN_D); write_png(os.path.join(BTEX, "power_supply_side.png"), c)
    c = Canvas(); machine_top(c, CYAN); write_png(os.path.join(BTEX, "power_supply_top.png"), c)
    c = Canvas(); machine_front(c, CYAN_D); write_png(os.path.join(BTEX, "power_supply_front.png"), c)
    for lv in range(5):
        c = Canvas(); gauge(c, CYAN, lv); write_png(os.path.join(BTEX, "power_supply_gauge_%d.png" % lv), c)

    c = Canvas(); copper_coil(c); write_png(os.path.join(BTEX, "copper_coil.png"), c)

    # 提炼机 / 管道
    c = Canvas(); machine_side(c, ORANGE); write_png(os.path.join(BTEX, "refinery_side.png"), c)
    c = Canvas(); machine_top(c, ORANGE); write_png(os.path.join(BTEX, "refinery_top.png"), c)
    c = Canvas(); machine_front(c, ORANGE); write_png(os.path.join(BTEX, "refinery_front.png"), c)
    c = Canvas(); refinery_glass(c); write_png(os.path.join(BTEX, "refinery_glass.png"), c)
    c = Canvas(32); pipe_texture_32(c); write_png(os.path.join(BTEX, "pipe.png"), c)

    # 物品
    c = Canvas(); raw_chunk(c, TI_ORE_D, (96, 118, 138, 255), TI_ORE, 21); write_png(os.path.join(ITEX, "raw_titanium.png"), c)
    c = Canvas(); raw_chunk(c, W_ORE_D, (110, 84, 42, 255), W_ORE, 22); write_png(os.path.join(ITEX, "raw_tungsten.png"), c)
    c = Canvas(); ingot_icon(c, STEEL, STEEL_L, STEEL_D); write_png(os.path.join(ITEX, "tungsten_ingot.png"), c)
    c = Canvas(); canister_icon(c); write_png(os.path.join(ITEX, "aviation_fuel_canister.png"), c)
    c = Canvas(); cell_icon(c); write_png(os.path.join(ITEX, "power_cell.png"), c)

    print("block textures:", len(os.listdir(BTEX)))
    print("item textures:", len(os.listdir(ITEX)))


if __name__ == "__main__":
    main()
