"""J-20 贴图 alpha 审计：统计每个部件三角形 UV 是否采样到透明 texel。

背景：J-20 渲染器用 RenderType.entityCutoutNoCull，走 alpha test
（alpha < 0.1 直接丢弃片元）。烘焙贴图里存在大片 alpha=0 的 padding，
若三角形顶点/重心落在这些区域，游戏内表现就是「面被抠洞 / 顶点失效」。

本脚本纯标准库实现（无 PIL / numpy）：手工解码 PNG（zlib + 五种过滤器），
对每个三角形的三个顶点 UV + 重心 UV 采样 alpha，输出命中透明像素的比例。
"""
import json
import struct
import sys
import zlib

BASE = "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/"


def decode_png(path):
    data = open(path, "rb").read()
    assert data[:8] == b"\x89PNG\r\n\x1a\n", "not png"
    i = 8
    width = height = bitdepth = colortype = None
    idat = bytearray()
    while i < len(data):
        ln = struct.unpack(">I", data[i:i + 4])[0]
        typ = data[i + 4:i + 8]
        chunk = data[i + 8:i + 8 + ln]
        if typ == b"IHDR":
            width, height, bitdepth, colortype, _, _, interlace = struct.unpack(">IIBBBBB", chunk)
            assert interlace == 0, "interlaced png unsupported"
        elif typ == b"IDAT":
            idat += chunk
        elif typ == b"IEND":
            break
        i += 12 + ln
    assert bitdepth == 8, f"bitdepth {bitdepth} unsupported"
    channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[colortype]
    raw = zlib.decompress(bytes(idat))
    stride = width * channels
    out = bytearray(height * stride)
    prev = bytearray(stride)
    pos = 0
    for y in range(height):
        ft = raw[pos]
        pos += 1
        line = bytearray(raw[pos:pos + stride])
        pos += stride
        if ft == 0:
            pass
        elif ft == 1:
            for x in range(channels, stride):
                line[x] = (line[x] + line[x - channels]) & 0xFF
        elif ft == 2:
            for x in range(stride):
                line[x] = (line[x] + prev[x]) & 0xFF
        elif ft == 3:
            for x in range(stride):
                left = line[x - channels] if x >= channels else 0
                line[x] = (line[x] + ((left + prev[x]) >> 1)) & 0xFF
        elif ft == 4:
            for x in range(stride):
                a = line[x - channels] if x >= channels else 0
                b = prev[x]
                c = prev[x - channels] if x >= channels else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[x] = (line[x] + pr) & 0xFF
        else:
            raise ValueError(f"filter {ft}")
        out[y * stride:(y + 1) * stride] = line
        prev = line
    return width, height, channels, out


def alpha_at(px, width, height, channels, u, v):
    if u is None or v is None:
        return 0
    x = int(min(max(u, 0.0), 0.999999) * width)
    y = int(min(max(v, 0.0), 0.999999) * height)
    if channels == 4:
        return px[(y * width + x) * 4 + 3]
    return 255


def main():
    name = sys.argv[1] if len(sys.argv) > 1 else "j20"
    mesh = json.load(open(BASE + f"entity/{name}_mesh.json"))
    w, h, ch, px = decode_png(BASE + f"textures/entity/{name}.png")
    print(f"{name}: png {w}x{h} channels={ch} mesh tex {mesh['texW']}x{mesh['texH']}")
    # 重心坐标栅格：n=5 → 每个三角形 15 个内部采样点（片段级 alpha test 近似）
    bary = []
    n = 5
    for i in range(n + 1):
        for j in range(n + 1 - i):
            k = n - i - j
            bary.append(((i + 1 / 3.0) / (n + 1), (j + 1 / 3.0) / (n + 1),
                         (k + 1 / 3.0) / (n + 1)))

    transparent_verts = 0
    for part in mesh["parts"]:
        tris = part["tris"]
        data = part["data"]
        bad_vert = 0
        bad_frag_tris = 0
        bad_frags = 0
        total_frags = 0
        worst = 0.0
        for t in range(tris):
            base = t * 24
            us = []
            vs = []
            for v in range(3):
                o = base + v * 8
                u, vv = data[o + 3], data[o + 4]
                us.append(u)
                vs.append(vv)
                if alpha_at(px, w, h, ch, u, vv) < 26:
                    bad_vert += 1
            miss = 0
            for (b0, b1, b2) in bary:
                cu = us[0] * b0 + us[1] * b1 + us[2] * b2
                cv = vs[0] * b0 + vs[1] * b1 + vs[2] * b2
                total_frags += 1
                if alpha_at(px, w, h, ch, cu, cv) < 26:
                    miss += 1
            if miss:
                bad_frag_tris += 1
                bad_frags += miss
                worst = max(worst, miss / float(len(bary)))
        transparent_verts += bad_vert
        print(f"  {part['name']:<14} tris={tris:<5} "
              f"顶点透明 {bad_vert}/{tris * 3}  "
              f"含透明片元的三角形 {bad_frag_tris}/{tris} "
              f"({bad_frag_tris * 100.0 / max(tris, 1):.1f}%)  "
              f"透明片元 {bad_frags}/{total_frags} "
              f"({bad_frags * 100.0 / max(total_frags, 1):.1f}%)")
    print(f"合计透明顶点 {transparent_verts}")


if __name__ == "__main__":
    main()
