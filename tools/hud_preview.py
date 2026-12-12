#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""HUD 离线预览（纯 Python，无第三方依赖）。

用与 RadarHud / RwrHud **完全相同的常量与公式**，把「左下扇形雷达盘 + 右上 RWR
表盘」合成到一张模拟座舱背景上，用来在没有启动客户端时校验：

  * 扇形顶点 / 半径 / 面板尺寸的换算（TEX_VX/VY/R × k）；
  * 目标符号的极坐标落点与「贴边钳制」；
  * RWR 表盘的符号分布半径、LOCK 脉冲环、角标位置；
  * 亮背景下的可读性（机头朝上、量程环、绿色系对比度）。

⚠️ 这是**几何复算**，不是实机截图：它验证版式与坐标，不验证 GL 混合/字体光栅。
   实机仍须看一眼（尤其 GUI Scale=2/3 下的占屏比例）。

用法：
    python tools/hud_preview.py            # → build/hud_preview.png
"""

import math
import os
import struct
import sys

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TEX_DIR = os.path.join(ROOT, "src", "client", "resources", "assets",
                       "chinas-heavy-duty-steel-vehicles", "textures", "hud")
OUT = artifact_path("previews", "hud_preview.png", subdir="hud")

# ---- 与 RadarHud 严格一致 ----
RANGE = 160.0
SECTOR_HALF = 60.0
TEX_W, TEX_H = 1024, 576
TEX_VX, TEX_VY, TEX_R = 512.0, 560.0, 500.0
BASE_W = 208
BASE_VIEW_W = 960.0
MARGIN_X, MARGIN_TOP = 10, 10
MOB_BLIP_DIST = 80.0

# ---- 与 RwrHud 严格一致 ----
RWR_BASE = 96
RWR_MARGIN = 10
RWR_RANGE = 240.0
SYM_R_MIN, SYM_R_MAX = 11.0, 39.0
RWR_TEX = 512

COL_THREAT = (0xFF, 0x3B, 0x30)
COL_PLAYER = (0x4D, 0xFF, 0x7A)
COL_MOB = (0x9F, 0xB8, 0xA4)
COL_SWEEP = (0x5C, 0xFF, 0x8A)
COL_LABEL = (0x5F, 0xD0, 0x8A)
COL_TRACK = (0xFF, 0x8A, 0x3C)
COL_SEARCH = (0x7C, 0xFF, 0xA0)

GUI_W, GUI_H = 960, 540

# True = 模拟「纹理 alpha 被压成 0/1」的最坏情况（2026-11-14 实机症状）。
# 用来确认即使 alpha 失效，仪表也不会糊成一圈实心绿。
FORCE_OPAQUE = False
ALPHA_CUT = 0.10


# ---------------------------------------------------------------- PNG 读写

def read_png(path):
    """读 RGBA8 非隔行 PNG（本项目纹理均由 gen_hud_textures.py 生成，filter 恒为 0）。"""
    with open(path, "rb") as f:
        data = f.read()
    assert data[:8] == b"\x89PNG\r\n\x1a\n", "not a png"
    pos, idat = 8, bytearray()
    w = h = 0
    while pos < len(data):
        length = struct.unpack(">I", data[pos:pos + 4])[0]
        tag = data[pos + 4:pos + 8]
        body = data[pos + 8:pos + 8 + length]
        if tag == b"IHDR":
            w, h, depth, ctype = struct.unpack(">IIBB", body[:10])
            assert depth == 8 and ctype == 6, "expect RGBA8"
        elif tag == b"IDAT":
            idat += body
        elif tag == b"IEND":
            break
        pos += 12 + length
    raw = zlib.decompress(bytes(idat))
    stride = w * 4
    out = bytearray(w * h * 4)
    for y in range(h):
        base = y * (stride + 1)
        assert raw[base] == 0, "only filter 0 supported"
        out[y * stride:(y + 1) * stride] = raw[base + 1:base + 1 + stride]
    return w, h, out


def write_png(path, w, h, buf):
    raw = bytearray()
    stride = w * 4
    for y in range(h):
        raw.append(0)
        raw += buf[y * stride:(y + 1) * stride]

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    out = b"\x89PNG\r\n\x1a\n"
    out += chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
    out += chunk(b"IDAT", zlib.compress(bytes(raw), 9))
    out += chunk(b"IEND", b"")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(out)
    print("  -> %s  (%dx%d)" % (path, w, h))


# ---------------------------------------------------------------- 画布

class Canvas:
    def __init__(self, w, h):
        self.w, self.h = w, h
        self.buf = bytearray(w * h * 4)

    def blend(self, x, y, rgb, alpha):
        if alpha <= 0.0 or x < 0 or y < 0 or x >= self.w or y >= self.h:
            return
        i = (y * self.w + x) * 4
        a = min(1.0, alpha)
        for c in range(3):
            self.buf[i + c] = int(self.buf[i + c] * (1.0 - a) + rgb[c] * a + 0.5)
        self.buf[i + 3] = 255

    def fill(self, x0, y0, x1, y1, rgb, alpha=1.0):
        for y in range(int(y0), int(y1)):
            for x in range(int(x0), int(x1)):
                self.blend(x, y, rgb, alpha)

    def line(self, x0, y0, x1, y1, rgb, alpha=1.0):
        """HudGfx.line：DDA 逐像素。"""
        dx, dy = x1 - x0, y1 - y0
        steps = int(max(abs(dx), abs(dy)))
        if steps <= 0:
            self.blend(int(round(x0)), int(round(y0)), rgb, alpha)
            return
        for i in range(steps + 1):
            self.blend(int(round(x0 + dx * i / steps)),
                       int(round(y0 + dy * i / steps)), rgb, alpha)

    def line_thick(self, x0, y0, x1, y1, thickness, rgb, alpha=1.0):
        """HudGfx.lineThick：沿法向平移堆叠 n 条 1px 线。"""
        n = max(1, int(round(thickness)))
        if n == 1:
            self.line(x0, y0, x1, y1, rgb, alpha)
            return
        dx, dy = x1 - x0, y1 - y0
        length = math.hypot(dx, dy)
        if length < 1e-4:
            return
        nx, ny = -dy / length, dx / length
        half = (n - 1) * 0.5
        for i in range(n):
            off = i - half
            self.line(x0 + nx * off, y0 + ny * off, x1 + nx * off, y1 + ny * off, rgb, alpha)

    def blit_scaled(self, img, dst_x, dst_y, dst_w, dst_h):
        """面积平均缩放（等价于线性过滤的近似）。"""
        sw, sh, src = img
        for dy in range(dst_h):
            sy0 = dy * sh / dst_h
            sy1 = (dy + 1) * sh / dst_h
            for dx in range(dst_w):
                sx0 = dx * sw / dst_w
                sx1 = (dx + 1) * sw / dst_w
                acc = [0.0, 0.0, 0.0, 0.0]
                area = 0.0
                for sy in range(int(sy0), min(sh, int(math.ceil(sy1)))):
                    wy = min(sy1, sy + 1) - max(sy0, sy)
                    if wy <= 0:
                        continue
                    for sx in range(int(sx0), min(sw, int(math.ceil(sx1)))):
                        wx = min(sx1, sx + 1) - max(sx0, sx)
                        if wx <= 0:
                            continue
                        wgt = wx * wy
                        i = (sy * sw + sx) * 4
                        acc[0] += src[i] * wgt
                        acc[1] += src[i + 1] * wgt
                        acc[2] += src[i + 2] * wgt
                        acc[3] += src[i + 3] * wgt
                        area += wgt
                if area > 0:
                    a = acc[3] / area / 255.0
                    if FORCE_OPAQUE:
                        a = 1.0 if a >= ALPHA_CUT else 0.0
                    self.blend(dst_x + dx, dst_y + dy, (acc[0] / area, acc[1] / area, acc[2] / area), a)


def tint(rgb, alpha):
    """返回 (rgb, alpha)，对应 Java 侧的 tint(argb, factor)。"""
    return rgb, alpha


# ---------------------------------------------------------------- 背景

def draw_background(c):
    for y in range(c.h):
        t = y / (c.h - 1.0)
        if t < 0.62:
            k = t / 0.62
            rgb = (138 + 40 * k, 176 + 24 * k, 210 + 16 * k)
        else:
            k = (t - 0.62) / 0.38
            rgb = (108 - 34 * k, 126 - 26 * k, 96 - 18 * k)
        for x in range(c.w):
            i = (y * c.w + x) * 4
            c.buf[i] = int(rgb[0])
            c.buf[i + 1] = int(rgb[1])
            c.buf[i + 2] = int(rgb[2])
            c.buf[i + 3] = 255
    # 一条地平线，检验 HUD 在明暗交界处是否仍然可读
    c.line(0, int(c.h * 0.62), c.w, int(c.h * 0.62), (60, 72, 58), 0.55)


# ---------------------------------------------------------------- 扇形雷达

def radar_preview(c, sector_img, t):
    scale = min(1.15, max(0.70, GUI_W / BASE_VIEW_W))
    k = BASE_W * scale / TEX_W
    panel_w = int(round(TEX_W * k))
    panel_h = int(round(TEX_H * k))
    x0 = MARGIN_X
    y0 = MARGIN_TOP
    px = x0 + TEX_VX * k
    py = y0 + TEX_VY * k
    radius = TEX_R * k

    c.blit_scaled(sector_img, int(x0), int(y0), panel_w, panel_h)

    # 扫描线（三角波）
    phase = (t / 3.6) % 1.0
    tri = phase * 2.0 if phase < 0.5 else 2.0 - phase * 2.0
    sweep = -SECTOR_HALF + tri * SECTOR_HALF * 2.0
    sa = math.radians(sweep)
    c.line_thick(px, py, px + math.sin(sa) * radius * 0.97,
                 py - math.cos(sa) * radius * 0.97, 1.5, COL_SWEEP, 0.34)

    # 目标：(分类, 方位°, 距离)
    targets = [
        ("plane", 25.0, 90.0),
        ("player", -40.0, 50.0),
        ("missile", 74.0, 210.0),      # 超张角超量程 → 贴边
        ("mob", -8.0, 40.0),
        ("mob", 10.0, 120.0),          # 超过 80 格 → 不画
    ]
    for kind, bearing, dist in targets:
        if kind == "mob" and dist > MOB_BLIP_DIST:
            continue
        clamped = False
        if dist > RANGE:
            dist, clamped = RANGE, True
        if abs(bearing) > SECTOR_HALF:
            bearing, clamped = math.copysign(SECTOR_HALF, bearing), True
        rr = dist / RANGE * radius
        br = math.radians(bearing)
        bx = px + math.sin(br) * rr
        by = py - math.cos(br) * rr
        color = {"player": COL_PLAYER, "mob": COL_MOB}.get(kind, COL_THREAT)
        alpha = 1.0
        if clamped:
            alpha *= 0.5
        if kind == "missile":
            alpha *= 0.45 + 0.55 * (0.5 + 0.5 * math.sin(t * 12.0))
        d = 2.6 if kind == "missile" else (1.5 if kind == "mob" else 2.0)
        size = max(1, int(round(d)))
        c.fill(round(bx - d * 0.5), round(by - d * 0.5),
               round(bx - d * 0.5) + size, round(by - d * 0.5) + size, color, alpha)

    return x0, y0, panel_w, panel_h


# ---------------------------------------------------------------- RWR

def rwr_preview(c, dial_img, t):
    scale = min(1.15, max(0.70, GUI_W / BASE_VIEW_W))
    size = int(round(RWR_BASE * scale))
    x0 = GUI_W - RWR_MARGIN - size
    y0 = RWR_MARGIN
    cx = x0 + size * 0.5
    cy = y0 + size * 0.5
    sym_min, sym_max = SYM_R_MIN * scale, SYM_R_MAX * scale

    c.blit_scaled(dial_img, x0, y0, size, size)

    sources = [("missile", -140.0, 120.0), ("track", 55.0, 205.0),
               ("search", 10.0, 60.0)]

    for kind, bearing, dist in sources:
        rr = sym_min + (sym_max - sym_min) * min(1.0, dist / RWR_RANGE)
        br = math.radians(bearing)
        bx = cx + math.sin(br) * rr
        by = cy - math.cos(br) * rr
        if kind in ("missile", "track"):
            c.line(cx, cy, bx, by, COL_THREAT if kind == "missile" else COL_TRACK, 0.30)
        if kind == "missile":
            alpha = 0.55 + 0.45 * (0.5 + 0.5 * math.sin(t * 10.0))
            r = 4.24
            ri = int(round(r))
            for i in range(ri + 1):
                w = ri - i
                c.fill(round(bx) - w, round(by) - i, round(bx) + w + 1, round(by) - i + 1,
                       COL_THREAT, alpha)
                c.fill(round(bx) - w, round(by) + i, round(bx) + w + 1, round(by) + i + 1,
                       COL_THREAT, alpha)
        elif kind == "track":
            c.fill(round(bx) - 3, round(by) - 3, round(bx) + 4, round(by) - 2, COL_TRACK)
            c.fill(round(bx) - 3, round(by) + 3, round(bx) + 4, round(by) + 4, COL_TRACK)
            c.fill(round(bx) - 3, round(by) - 3, round(bx) - 2, round(by) + 4, COL_TRACK)
            c.fill(round(bx) + 3, round(by) - 3, round(bx) + 4, round(by) + 4, COL_TRACK)
        else:
            c.fill(round(bx) - 1, round(by) - 1, round(bx) + 2, round(by) + 2, COL_SEARCH)

    # LOCK 脉冲环（24 段 + 同心圆加粗：法向偏移 1px 线在 45° 附近仍会呈虚线）
    pulse = 0.45 + 0.55 * (0.5 + 0.5 * math.sin(t * 9.0))
    r0 = size * 0.5 - 2.0 * scale
    rings = max(1, int(round(2.0 * scale)))
    for k in range(rings):
        r = r0 - (rings - 1) * 0.5 + k
        prev = (cx, cy - r)
        for i in range(1, 25):
            a = math.pi * 2 * i / 24 - math.pi / 2
            cur = (cx + math.cos(a) * r, cy + math.sin(a) * r)
            c.line(prev[0], prev[1], cur[0], cur[1], COL_THREAT, 0.75 * pulse)
            prev = cur
    # LOCK 文字条（用一段短线占位，避免引入字体光栅化）
    if (t % 0.6) < 0.4:
        c.fill(int(cx) - 13, y0 + size + 2, int(cx) + 13, y0 + size + 4, COL_THREAT, 0.95)

    return x0, y0, size


def zoom_out(src, rects, factor, gap=8):
    """把若干矩形按 factor 最近邻放大后并排拼成一张图（便于逐像素核对版式）。"""
    tiles = []
    for (x, y, w, h) in rects:
        tiles.append((w * factor, h * factor, (x, y)))
    out_w = sum(t[0] for t in tiles) + gap * (len(tiles) + 1)
    out_h = max(t[1] for t in tiles) + gap * 2
    c = Canvas(out_w, out_h)
    c.fill(0, 0, out_w, out_h, (18, 20, 24), 1.0)
    ox = gap
    for (dw, dh, (sx, sy)) in tiles:
        for dy in range(dh):
            for dx in range(dw):
                sxp = sx + dx // factor
                syp = sy + dy // factor
                si = (syp * src.w + sxp) * 4
                di = ((gap + dy) * out_w + (ox + dx)) * 4
                c.buf[di:di + 4] = src.buf[si:si + 4]
        ox += dw + gap
    return c


def main():
    global GUI_W, GUI_H, FORCE_OPAQUE, OUT
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    FORCE_OPAQUE = "--opaque" in sys.argv
    if len(args) >= 2:
        GUI_W, GUI_H = int(args[0]), int(args[1])
    suffix = "_opaque" if FORCE_OPAQUE else ""
    if GUI_W != 960:
        OUT = artifact_path("previews", "hud_preview_%dx%d%s.png" % (GUI_W, GUI_H, suffix), subdir="hud")

    print("[hud_preview] 读取烘焙纹理 →", TEX_DIR)
    sector = read_png(os.path.join(TEX_DIR, "radar_sector.png"))
    dial = read_png(os.path.join(TEX_DIR, "rwr_dial.png"))

    c = Canvas(GUI_W, GUI_H)
    draw_background(c)
    t = 1.35           # 扫描线在 +30°，导弹脉动处于高亮
    rx, ry, rw, rh = radar_preview(c, sector, t)
    dx, dy, dsize = rwr_preview(c, dial, t)

    write_png(OUT, GUI_W, GUI_H, c.buf)
    zoom = zoom_out(c, [(rx, ry - 6, rw, rh + 12), (dx - 4, dy - 4, dsize + 8, dsize + 8)], 4)
    write_png(OUT.replace(".png", "_zoom.png"), zoom.w, zoom.h, zoom.buf)
    print("[hud_preview] 雷达面板 x=%d..%d y=%d..%d（占屏 %.1f%% 宽）"
          % (rx, rx + rw, ry, ry + rh, 100.0 * rw / GUI_W))
    print("[hud_preview] RWR 表盘 x=%d..%d y=%d..%d"
          % (dx, dx + dsize, dy, dy + dsize))
    if FORCE_OPAQUE:
        print("[hud_preview] ⚠ 已开启「alpha 压成 0/1」模拟（实机症状复现）")


if __name__ == "__main__":
    main()
