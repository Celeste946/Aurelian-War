#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""upscale_texture.py —— 纯 stdlib 的 PNG 放大 + 锐化（车体纹理清晰度修复）。

为什么需要：
  sapsan 源纹理是 512×512、16 px/方块（Blockbench 标准分辨率）。车体长 10.4 格，
  近距离观察时 16 px/block 会明显颗粒化；原版实体渲染默认 nearest + 无 mipmap，
  斜视角还会闪烁。这里把纹理放大 2×（1024）并做轻度 unsharp，让运行时
  linear filter / mipmap 有更高的采样密度，边缘更干净。

用法：
    python tools/upscale_texture.py --src sapsan.png --out sapsan_hd.png --scale 2 --sharpen 0.6
"""

import argparse
import math
import struct
import zlib


def read_png(path):
    raw = open(path, "rb").read()
    if raw[:8] != b"\x89PNG\r\n\x1a\n":
        raise RuntimeError("not a PNG")
    pos = 8
    idat = b""
    w = h = bd = ct = inter = None
    while pos < len(raw):
        ln = struct.unpack(">I", raw[pos:pos + 4])[0]
        typ = raw[pos + 4:pos + 8]
        data = raw[pos + 8:pos + 8 + ln]
        pos += 12 + ln
        if typ == b"IHDR":
            w, h, bd, ct, _comp, _filt, inter = struct.unpack(">IIBBBBB", data)
        elif typ == b"IDAT":
            idat += data
        elif typ == b"IEND":
            break
    if bd != 8 or ct != 6 or inter != 0:
        raise RuntimeError(f"仅支持 8-bit RGBA 非隔行 PNG（bd={bd}, ct={ct}, inter={inter}）")
    d = zlib.decompress(idat)
    bpp = 4
    stride = w * bpp
    out = bytearray(w * h * bpp)
    prev = bytearray(stride)
    p = 0
    for y in range(h):
        f = d[p]
        p += 1
        row = bytearray(d[p:p + stride])
        p += stride
        if f == 1:
            for i in range(bpp, stride):
                row[i] = (row[i] + row[i - bpp]) & 255
        elif f == 2:
            for i in range(stride):
                row[i] = (row[i] + prev[i]) & 255
        elif f == 3:
            for i in range(stride):
                a = row[i - bpp] if i >= bpp else 0
                row[i] = (row[i] + ((a + prev[i]) >> 1)) & 255
        elif f == 4:
            for i in range(stride):
                a = row[i - bpp] if i >= bpp else 0
                b = prev[i]
                c = prev[i - bpp] if i >= bpp else 0
                pp = a + b - c
                pa, pb, pc = abs(pp - a), abs(pp - b), abs(pp - c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                row[i] = (row[i] + pr) & 255
        out[y * stride:(y + 1) * stride] = row
        prev = row
    return w, h, out


def write_png(path, w, h, px):
    raw = bytearray()
    stride = w * 4
    for y in range(h):
        raw.append(0)
        raw += px[y * stride:(y + 1) * stride]

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
           + chunk(b"IEND", b""))
    with open(path, "wb") as f:
        f.write(png)


def bilinear(w, h, px, scale):
    nw, nh = w * scale, h * scale
    out = bytearray(nw * nh * 4)
    for y in range(nh):
        sy = (y + 0.5) / scale - 0.5
        y0 = math.floor(sy)
        fy = sy - y0
        y1 = min(h - 1, max(0, y0 + 1))
        y0 = min(h - 1, max(0, y0))
        for x in range(nw):
            sx = (x + 0.5) / scale - 0.5
            x0 = math.floor(sx)
            fx = sx - x0
            x1 = min(w - 1, max(0, x0 + 1))
            x0 = min(w - 1, max(0, x0))
            o = (y * nw + x) * 4
            for c in range(4):
                a = px[(y0 * w + x0) * 4 + c]
                b = px[(y0 * w + x1) * 4 + c]
                cc = px[(y1 * w + x0) * 4 + c]
                dd = px[(y1 * w + x1) * 4 + c]
                v = (a * (1 - fx) + b * fx) * (1 - fy) + (cc * (1 - fx) + dd * fx) * fy
                out[o + c] = int(v + 0.5)
    return nw, nh, out


def unsharp(w, h, px, amount):
    """3×3 高斯模糊后做 unsharp（仅 RGB；alpha 保持）。"""
    blur = bytearray(px)
    tmp = bytearray(px)
    # 水平 1-2-1
    for y in range(h):
        base = y * w * 4
        for x in range(w):
            o = base + x * 4
            xm = max(0, x - 1)
            xp = min(w - 1, x + 1)
            for c in range(3):
                tmp[o + c] = (px[base + xm * 4 + c] + 2 * px[o + c] + px[base + xp * 4 + c] + 2) >> 2
    # 垂直 1-2-1
    for y in range(h):
        ym = max(0, y - 1)
        yp = min(h - 1, y + 1)
        for x in range(w):
            o = (y * w + x) * 4
            om = (ym * w + x) * 4
            op = (yp * w + x) * 4
            for c in range(3):
                blur[o + c] = (tmp[om + c] + 2 * tmp[o + c] + tmp[op + c] + 2) >> 2
    for i in range(0, w * h * 4, 4):
        for c in range(3):
            v = px[i + c] + amount * (px[i + c] - blur[i + c])
            px[i + c] = 0 if v < 0 else (255 if v > 255 else int(v + 0.5))
    return px


def upscale_file(src, out, scale=2, sharpen=0.6):
    w, h, px = read_png(src)
    nw, nh, big = bilinear(w, h, px, scale)
    if sharpen > 0:
        big = unsharp(nw, nh, big, sharpen)
    write_png(out, nw, nh, big)
    print(f"[tex] {src} {w}x{h} -> {out} {nw}x{nh} (scale={scale}, sharpen={sharpen})")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--scale", type=int, default=2)
    ap.add_argument("--sharpen", type=float, default=0.6)
    a = ap.parse_args()
    upscale_file(a.src, a.out, a.scale, a.sharpen)


if __name__ == "__main__":
    main()
