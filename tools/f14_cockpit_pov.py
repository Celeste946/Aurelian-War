#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""F-14 座舱内视角渲染（透视 + 深度缓冲），用于验收内饰在机内的真实观感。

与 `f14_cockpit_closeup.py` 的区别：那个是**正交**外部特写；本脚本是
**针孔透视相机**放在眼位上（默认 0,2.30,−3.75，即 F14Entity.COCKPIT_EYE_OFFSET），
所以看到的就是游戏里第一人称看到的画面 —— 判断「仪表台挡不挡视线 / 座椅有没有
穿帮 / 舱盖玻璃会不会糊成一片」只有这个视角靠得住。

用法：
    python tools/f14_cockpit_pov.py --mesh M --tex T --out O
    python tools/f14_cockpit_pov.py --mesh M --tex T --out O \
        --eye 0,2.30,-3.75 --look 0,1.55,-4.85 --fov 70 --size 900
"""
import argparse
import json
import math
import struct
import zlib


# ---------------- PNG ----------------
def read_png(path):
    data = open(path, "rb").read()
    pos, idat, w, h, ct = 8, b"", 0, 0, 6
    while pos < len(data):
        ln, tag = struct.unpack(">I4s", data[pos:pos + 8])
        pos += 8
        chunk = data[pos:pos + ln]
        pos += ln + 4
        if tag == b"IHDR":
            w, h, _d, ct = struct.unpack(">IIBB", chunk[:10])
        elif tag == b"IDAT":
            idat += chunk
        elif tag == b"IEND":
            break
    raw = zlib.decompress(idat)
    bpp = {0: 1, 2: 3, 4: 2, 6: 4}[ct]
    stride = w * bpp
    prev = bytearray(stride)
    out = bytearray(w * h * 4)
    off = 0

    def paeth(a, b, c):
        p = a + b - c
        pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
        return a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)

    for y in range(h):
        f = raw[off]
        off += 1
        line = bytearray(raw[off:off + stride])
        off += stride
        if f == 1:
            for i in range(bpp, stride):
                line[i] = (line[i] + line[i - bpp]) & 0xFF
        elif f == 2:
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 0xFF
        elif f == 3:
            for i in range(stride):
                a = line[i - bpp] if i >= bpp else 0
                line[i] = (line[i] + ((a + prev[i]) >> 1)) & 0xFF
        elif f == 4:
            for i in range(stride):
                a = line[i - bpp] if i >= bpp else 0
                c = prev[i - bpp] if i >= bpp else 0
                line[i] = (line[i] + paeth(a, prev[i], c)) & 0xFF
        prev = line
        for x in range(w):
            o = x * bpp
            d = (y * w + x) * 4
            if ct == 6:
                out[d:d + 4] = line[o:o + 4]
            elif ct == 2:
                out[d], out[d + 1], out[d + 2], out[d + 3] = line[o], line[o + 1], line[o + 2], 255
            else:
                g = line[o]
                out[d], out[d + 1], out[d + 2], out[d + 3] = g, g, g, 255
    return w, h, out


def write_png(path, w, h, rgba):
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        raw += rgba[y * w * 4:(y + 1) * w * 4]

    def chunk(tag, payload):
        return (struct.pack(">I", len(payload)) + tag + payload
                + struct.pack(">I", zlib.crc32(tag + payload) & 0xFFFFFFFF))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(bytes(raw), 6))
           + chunk(b"IEND", b""))
    open(path, "wb").write(png)


# ---------------- 向量 ----------------
def norm(v):
    l = math.sqrt(sum(c * c for c in v)) or 1.0
    return (v[0] / l, v[1] / l, v[2] / l)


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


GLASS_PART = "canopyGlass"
NEAR = 0.05


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mesh", required=True)
    ap.add_argument("--tex", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--eye", default="0,2.30,-3.75")
    ap.add_argument("--look", default="0,1.55,-4.85")
    ap.add_argument("--fov", type=float, default=70.0)
    ap.add_argument("--size", type=int, default=900)
    ap.add_argument("--range", type=float, default=2.4, help="只渲染眼位球内的三角形")
    ap.add_argument("--no-glass", action="store_true")
    ap.add_argument("--probe-px", default="", help="调试：'x,y' 打印该像素命中三角形的来源")
    a = ap.parse_args()

    mesh = json.load(open(a.mesh, encoding="utf-8"))
    tw, th, tex = read_png(a.tex)
    eye = tuple(float(x) for x in a.eye.split(","))
    look = tuple(float(x) for x in a.look.split(","))
    fwd = norm(tuple(look[i] - eye[i] for i in range(3)))
    right = norm(cross(fwd, (0.0, 1.0, 0.0)))
    up = cross(right, fwd)
    S = a.size
    focal = (S * 0.5) / math.tan(math.radians(a.fov) * 0.5)

    L0 = norm((0.2, 1.0, -0.7))
    L1 = norm((-0.2, 1.0, 0.7))

    def sample(uv, nrm):
        u = uv[0] % 1.0
        v = uv[1] % 1.0
        tx = min(tw - 1, max(0, int(u * tw)))
        ty = min(th - 1, max(0, int(v * th)))
        i = (ty * tw + tx) * 4
        k = min(1.0, (max(0.0, dot(nrm, L0)) + max(0.0, dot(nrm, L1))) * 0.6 + 0.4)
        return (tex[i] * k, tex[i + 1] * k, tex[i + 2] * k, tex[i + 3])

    tris = []
    r2 = a.range * a.range
    for part in mesh["parts"]:
        if a.no_glass and part["name"] == GLASS_PART:
            continue
        d = part["data"]
        for t in range(part["tris"]):
            o = t * 24
            vs = []
            ok = True
            for v in range(3):
                p = (d[o + v * 8], d[o + v * 8 + 1], d[o + v * 8 + 2])
                dv = (p[0] - eye[0], p[1] - eye[1], p[2] - eye[2])
                if dot(dv, dv) > r2:
                    ok = False
                    break
                vs.append((p, (d[o + v * 8 + 3], d[o + v * 8 + 4]),
                           (d[o + v * 8 + 5], d[o + v * 8 + 6], d[o + v * 8 + 7])))
            if ok:
                tris.append((part["name"], vs))

    zbuf = [1e9] * (S * S)
    owner = [None] * (S * S)
    probe = None
    if a.probe_px:
        _x, _y = (int(v) for v in a.probe_px.split(","))
        probe = _y * S + _x
    img = bytearray(S * S * 4)
    for i in range(3, len(img), 4):
        img[i] = 255

    def project(p):
        d = (p[0] - eye[0], p[1] - eye[1], p[2] - eye[2])
        vz = dot(d, fwd)
        if vz <= NEAR:
            return None
        return (S * 0.5 + dot(d, right) / vz * focal,
                S * 0.5 - dot(d, up) / vz * focal, vz)

    def draw(tri, opaque):
        # 近平面裁剪：眼位在座舱内部，地板/侧壁/舱盖大量三角形会跨过相机平面。
        # 不裁的话「有顶点在背后 ⇒ 整张三角形被丢掉」，地板上就会出现一条
        # 透出下层结构的假亮带（这不是模型问题，是渲染器问题）。
        poly = []
        vs = tri[1]
        for i in range(3):
            p, uv, vn = vs[i]
            d = (p[0] - eye[0], p[1] - eye[1], p[2] - eye[2])
            poly.append((p, uv, vn, dot(d, fwd)))
        out_poly = []
        for i in range(3):
            cur = poly[i]
            nxt = poly[(i + 1) % 3]
            cur_in = cur[3] > NEAR
            nxt_in = nxt[3] > NEAR
            if cur_in:
                out_poly.append(cur)
            if cur_in != nxt_in:
                t = (NEAR - cur[3]) / (nxt[3] - cur[3])
                p = tuple(cur[0][j] + (nxt[0][j] - cur[0][j]) * t for j in range(3))
                uv = tuple(cur[1][j] + (nxt[1][j] - cur[1][j]) * t for j in range(2))
                vn = tuple(cur[2][j] + (nxt[2][j] - cur[2][j]) * t for j in range(3))
                out_poly.append((p, uv, vn, NEAR))
        if len(out_poly) < 3:
            return
        for k in range(1, len(out_poly) - 1):
            draw_clipped([out_poly[0], out_poly[k], out_poly[k + 1]], opaque, tri[0])

    def draw_clipped(poly3, opaque, part_name):
        pts = [project(v[0]) for v in poly3]
        if any(p is None for p in pts):
            return
        (x0, y0, z0), (x1, y1, z1), (x2, y2, z2) = pts
        minx = max(0, int(min(x0, x1, x2)))
        maxx = min(S - 1, int(max(x0, x1, x2)) + 1)
        miny = max(0, int(min(y0, y1, y2)))
        maxy = min(S - 1, int(max(y0, y1, y2)) + 1)
        if minx > maxx or miny > maxy:
            return
        den = (y1 - y2) * (x0 - x2) + (x2 - x1) * (y0 - y2)
        if abs(den) < 1e-9:
            return
        p0, p1, p2 = poly3[0][0], poly3[1][0], poly3[2][0]
        nrm = norm(cross((p1[0] - p0[0], p1[1] - p0[1], p1[2] - p0[2]),
                         (p2[0] - p0[0], p2[1] - p0[1], p2[2] - p0[2])))
        for py in range(miny, maxy + 1):
            for px in range(minx, maxx + 1):
                qx, qy = px + 0.5, py + 0.5
                w1 = ((y1 - y2) * (qx - x2) + (x2 - x1) * (qy - y2)) / den
                w2 = ((y2 - y0) * (qx - x2) + (x0 - x2) * (qy - y2)) / den
                w3 = 1.0 - w1 - w2
                # 容差不能取 0：共享对角线上的像素会被两个三角形同时判为「外部」，
                # 那条 1px 裂缝会透出背景，看起来像模型上有一条亮线。
                if w1 < -1e-7 or w2 < -1e-7 or w3 < -1e-7:
                    continue
                # 透视正确插值：1/z 加权
                iz = w1 / z0 + w2 / z1 + w3 / z2
                if iz <= 0:
                    continue
                z = 1.0 / iz
                idx = py * S + px
                aw1, aw2, aw3 = (w1 / z0) / iz, (w2 / z1) / iz, (w3 / z2) / iz
                uv = tuple(aw1 * poly3[0][1][i] + aw2 * poly3[1][1][i]
                           + aw3 * poly3[2][1][i] for i in range(2))
                col = sample(uv, nrm)
                if opaque:
                    if z >= zbuf[idx]:
                        continue
                    if col[3] < 250:
                        continue
                    zbuf[idx] = z
                    if idx == probe:
                        owner[idx] = (part_name, poly3[0][0], poly3[1][0], poly3[2][0],
                                      uv, col, z)
                        print("[probe]", owner[idx])
                    o = idx * 4
                    img[o], img[o + 1], img[o + 2] = int(col[0]), int(col[1]), int(col[2])
                else:
                    if z > zbuf[idx] + 1e-4:
                        continue
                    al = col[3] / 255.0
                    if al <= 0.01:
                        continue
                    o = idx * 4
                    img[o] = int(col[0] * al + img[o] * (1 - al))
                    img[o + 1] = int(col[1] * al + img[o + 1] * (1 - al))
                    img[o + 2] = int(col[2] * al + img[o + 2] * (1 - al))

    for tri in tris:
        if tri[0] != GLASS_PART:
            draw(tri, True)
    glass = [t for t in tris if t[0] == GLASS_PART]
    glass.sort(key=lambda t: -sum(dot((v[0][0] - eye[0], v[0][1] - eye[1], v[0][2] - eye[2]), fwd)
                                  for v in t[1]) / 3.0)
    for tri in glass:
        draw(tri, False)

    write_png(a.out, S, S, img)
    print(f"[pov] {a.out}  {S}x{S}  tris={len(tris)}  eye={eye} fov={a.fov}")


if __name__ == "__main__":
    main()
