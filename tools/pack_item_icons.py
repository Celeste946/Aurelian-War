"""把 AI 生成的物品图标（白底 RGB）处理成 MC 物品贴图（透明底 64×64 RGBA）。

流程：
  1. 手工解码 PNG（标准库，无 PIL/numpy）；
  2. 从四条边做洪水填充，抠掉与边缘同色的背景（容差可调），内部白色高光保留；
  3. 按 alpha 包围盒裁切 → 补成正方形 → 预留边距；
  4. 预乘 alpha 的盒式降采样到 64×64（1024/16 = 16×16 区块均值，自带抗锯齿）；
  5. 纯标准库写回 PNG（RGBA8，filter 0）。

用法：
  python tools/pack_item_icons.py <src.png> <dst.png> [size]
"""
import os
import struct
import sys
import zlib

EXPOSURE = 1.08
PAD_RATIO = 0.08

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from j20_uv_alpha_audit import decode_png  # noqa: E402


def write_png(path, width, height, rgba):
    raw = bytearray()
    stride = width * 4
    for y in range(height):
        raw.append(0)
        raw += rgba[y * stride:(y + 1) * stride]

    def chunk(tag, payload):
        return (struct.pack(">I", len(payload)) + tag + payload
                + struct.pack(">I", zlib.crc32(tag + payload) & 0xFFFFFFFF))

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    data = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr)
            + chunk(b"IDAT", zlib.compress(bytes(raw), 9)) + chunk(b"IEND", b""))
    with open(path, "wb") as f:
        f.write(data)


def key_background(width, height, px, tol=26):
    """从四周洪水填充，把与边缘同色的像素标记为透明。返回 alpha 列表。"""
    def rgb(x, y):
        i = (y * width + x) * 3
        return px[i], px[i + 1], px[i + 2]

    def near_white(c):
        return c[0] >= 255 - tol and c[1] >= 255 - tol and c[2] >= 255 - tol

    alpha = bytearray(b"\xff" * (width * height))
    stack = []
    for x in range(width):
        stack.append((x, 0))
        stack.append((x, height - 1))
    for y in range(height):
        stack.append((0, y))
        stack.append((width - 1, y))
    seen = bytearray(width * height)
    while stack:
        x, y = stack.pop()
        if x < 0 or y < 0 or x >= width or y >= height:
            continue
        k = y * width + x
        if seen[k]:
            continue
        seen[k] = 1
        if not near_white(rgb(x, y)):
            continue
        alpha[k] = 0
        stack.append((x + 1, y))
        stack.append((x - 1, y))
        stack.append((x, y + 1))
        stack.append((x, y - 1))
    return alpha


def _grade(r, g, b):
    """提亮 EXPOSURE + 饱和度 ×1.18（保持色相）。

    深色涂装（B-2 的哑光炭灰）在 64px 下会糊成一块黑，实测需要单独加曝光——
    命令行第 4 个参数可覆盖。
    """
    lum = 0.299 * r + 0.587 * g + 0.114 * b
    r = lum + (r - lum) * 1.18
    g = lum + (g - lum) * 1.18
    b = lum + (b - lum) * 1.18
    k = EXPOSURE
    return tuple(max(0.0, min(255.0, v * k)) for v in (r, g, b))


def main():
    global EXPOSURE
    src, dst = sys.argv[1], sys.argv[2]
    size = int(sys.argv[3]) if len(sys.argv) > 3 else 64
    global PAD_RATIO
    if len(sys.argv) > 4:
        EXPOSURE = float(sys.argv[4])
    if len(sys.argv) > 5:
        PAD_RATIO = float(sys.argv[5])
    w, h, ch, px = decode_png(src)
    if ch == 3:
        rgb = px
        alpha = key_background(w, h, px)
    elif ch == 4:
        rgb = bytearray(w * h * 3)
        alpha = bytearray(w * h)
        for i in range(w * h):
            rgb[i * 3:i * 3 + 3] = px[i * 4:i * 4 + 3]
            alpha[i] = px[i * 4 + 3]
    else:
        raise SystemExit(f"unsupported channels {ch}")

    # 包围盒
    minx, miny, maxx, maxy = w, h, -1, -1
    for y in range(h):
        row = y * w
        for x in range(w):
            if alpha[row + x] > 8:
                if x < minx:
                    minx = x
                if x > maxx:
                    maxx = x
                if y < miny:
                    miny = y
                if y > maxy:
                    maxy = y
    if maxx < 0:
        raise SystemExit("empty alpha after keying")
    bw, bh = maxx - minx + 1, maxy - miny + 1
    side = max(bw, bh)
    # 留 PAD_RATIO 边距，保持正方形（扁宽物体如 B-2 机翼用默认 8% 会在格子里显小，
    # 命令行第 5 个参数可按图调整）
    pad = max(1, int(round(side * PAD_RATIO)))
    side += pad * 2
    cx = (minx + maxx) // 2
    cy = (miny + maxy) // 2
    x0 = cx - side // 2
    y0 = cy - side // 2

    # 预乘 alpha 的盒式降采样（源正方形 → size×size）
    out = bytearray(size * size * 4)
    for oy in range(size):
        sy0 = y0 + oy * side // size
        sy1 = y0 + (oy + 1) * side // size
        for ox in range(size):
            sx0 = x0 + ox * side // size
            sx1 = x0 + (ox + 1) * side // size
            r = g = b = a = n = 0
            for sy in range(sy0, sy1):
                if sy < 0 or sy >= h:
                    continue
                for sx in range(sx0, sx1):
                    if sx < 0 or sx >= w:
                        continue
                    k = sy * w + sx
                    av = alpha[k]
                    if av == 0:
                        n += 1
                        continue
                    f = av / 255.0
                    i = k * 3
                    r += rgb[i] * f
                    g += rgb[i + 1] * f
                    b += rgb[i + 2] * f
                    a += av
                    n += 1
            if n == 0:
                continue
            aavg = a / n
            if aavg <= 0.5:
                continue
            f = aavg / 255.0
            o = (oy * size + ox) * 4
            cr, cg, cb = r / n / f, g / n / f, b / n / f
            # 轻微提亮 + 提高饱和度：1024 → 64 的盒式平均会压暗并「糊成泥」，
            # 不做这一步，物品栏里就是一团深灰。
            cr, cg, cb = _grade(cr, cg, cb)
            out[o] = min(255, int(round(cr)))
            out[o + 1] = min(255, int(round(cg)))
            out[o + 2] = min(255, int(round(cb)))
            out[o + 3] = min(255, int(round(aavg)))

    os.makedirs(os.path.dirname(os.path.abspath(dst)), exist_ok=True)
    write_png(dst, size, size, out)
    kept = sum(1 for i in range(size * size) if out[i * 4 + 3] > 8)
    print(f"{os.path.basename(src)} → {dst}  {size}x{size}  不透明像素 {kept}/{size * size} "
          f"({kept * 100.0 / (size * size):.0f}%)  bbox {bw}x{bh}")


if __name__ == "__main__":
    main()
