#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""j20_ordnance_preview.py —— J-20 翼下挂弹离线合成预览（核对挂点与弹体外观）。

<h2>为什么需要独立脚本</h2>
{@code render_model_preview.py} 一次只能吃一张贴图；J-20 与挂弹各有一套贴图，
分两次渲染再拼图无法处理「弹体被机翼遮挡」这种前后关系。这里把机体与所有挂弹
放进同一个 z-buffer，**每个三角形带自己的贴图**，逐像素在同一深度下比较 ——
等价于游戏内 {@code MultiBufferSource} 按 RenderType 分批但共享深度缓冲的效果。

<h2>坐标与门控</h2>
挂点与 {@code J20Renderer} 完全一致（{@code SRAM_PYLONS}/{@code AAM_PYLONS}），
弹体网格原点 = 几何中心、弹头 −Z，所以只需平移。默认按「满挂载」画 4 枚格斗弹
+ 4 个双联挂架，用来检查：

  * 弹体是否穿进机翼下表面（尾翼半径 ≥ 挂点余量就会穿）；
  * 超长弹（AIM-120 2.3 格）的弹头是否越过机翼前缘太多；
  * 内/外挂点的横向间距是否让弹体互相重叠。

用法：
    python tools/j20_ordnance_preview.py --sram aim9 --aam aim120 \
        --out tools/preview/j20_loadout.png --views "35,18;160,12;90,80"
"""
import argparse
import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from render_model_preview import collect, sample_nearest  # noqa: E402
from upscale_texture import read_png  # noqa: E402

L0 = (0.2, 1.0, -0.7)
L1 = (-0.2, 1.0, 0.7)

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MOD = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles")
ENTITY = os.path.join(MOD, "entity")
TEX = os.path.join(MOD, "textures/entity")

# 与 J20Renderer 的两张挂点表逐值一致（模型空间，Y-up / 机头 −Z）
SRAM_PYLONS = [
    (-3.4, 1.27, 3.9), (3.4, 1.27, 3.9),
    (-4.2, 1.27, 3.9), (4.2, 1.27, 3.9),
]
AAM_PYLONS = [
    (-1.9, 1.33, 3.65), (1.9, 1.33, 3.65),
    (-2.6, 1.33, 3.65), (2.6, 1.33, 3.65),
]


def _norm(v):
    l = math.sqrt(sum(c * c for c in v)) or 1.0
    return (v[0] / l, v[1] / l, v[2] / l)


def _cross(a, b):
    return (a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0])


def _dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def load_mesh(obj_id):
    path = os.path.join(ENTITY, f"{obj_id}_mesh.json")
    tex_path = os.path.join(TEX, f"{obj_id}.png")
    with open(path, encoding="utf-8") as f:
        doc = json.load(f)
    tw, th, px = read_png(tex_path)
    parts = {p["name"]: p for p in doc["parts"]}
    return parts, tw, th, px


def scene_layers(layers):
    """把 (部件字典, 贴图, 平移, 只取部件名) 展开成带贴图的三角形列表。"""
    out = []
    for parts, tw, th, tex, offsets, only in layers:
        picked = {k: v for k, v in parts.items() if only is None or k in only}
        tris = collect(picked)
        for (ox, oy, oz) in offsets:
            for _, vs in tris:
                moved = []
                for v in vs:
                    moved.append((v[0] + ox, v[1] + oy, v[2] + oz,
                                  v[3], v[4], v[5], v[6], v[7]))
                out.append((moved, (tw, th, tex)))
    return out


def render(tris, out_path, size=(1200, 700), yaw_deg=35.0, pitch_deg=18.0, fov_deg=50.0,
           focus=None, focus_radius=0.0):
    W, H = size
    allp = [v[:3] for t, _ in tris for v in t]
    if focus is not None:
        cx, cy, cz = focus
        radius = focus_radius
    else:
        cx = sum(p[0] for p in allp) / len(allp)
        cy = sum(p[1] for p in allp) / len(allp)
        cz = sum(p[2] for p in allp) / len(allp)
        span = [max(p[i] for p in allp) - min(p[i] for p in allp) for i in range(3)]
        radius = 0.5 * math.sqrt(sum(s * s for s in span))

    yaw = math.radians(yaw_deg)
    pitch = math.radians(pitch_deg)
    eye_dir = _norm((math.cos(pitch) * math.sin(yaw), math.sin(pitch),
                     math.cos(pitch) * math.cos(yaw)))
    d = (-eye_dir[0], -eye_dir[1], -eye_dir[2])
    right = _norm(_cross(d, (0.0, 1.0, 0.0)))
    up = _norm(_cross(right, d))

    half_v = math.radians(fov_deg) * 0.5
    half_h = math.atan(math.tan(half_v) * W / H)
    dist = radius / math.sin(min(half_v, half_h)) * 1.05
    cam = (cx + eye_dir[0] * dist, cy + eye_dir[1] * dist, cz + eye_dir[2] * dist)
    f = (H * 0.5) / math.tan(half_v)
    l0, l1 = _norm(L0), _norm(L1)

    def to_cam(p):
        v = (p[0] - cam[0], p[1] - cam[1], p[2] - cam[2])
        return (_dot(v, right), _dot(v, up), _dot(v, d))

    pix = [(30, 32, 36)] * (W * H)
    zbuf = [1e18] * (W * H)
    for vs, (tw, th, tex) in tris:
        cam_v = [to_cam(v[:3]) for v in vs]
        if min(c[2] for c in cam_v) < 0.05:
            continue
        proj = [(W * 0.5 + c[0] * f / c[2], H * 0.5 - c[1] * f / c[2]) for c in cam_v]
        (x0, y0), (x1, y1), (x2, y2) = proj
        area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
        if abs(area) < 1e-9:
            continue
        minx = int(max(0, min(x0, x1, x2)))
        maxx = int(min(W - 1, max(x0, x1, x2)))
        miny = int(max(0, min(y0, y1, y2)))
        maxy = int(min(H - 1, max(y0, y1, y2)))
        iz = [1.0 / c[2] for c in cam_v]
        for yy in range(miny, maxy + 1):
            for xx in range(minx, maxx + 1):
                ppx, ppy = xx + 0.5, yy + 0.5
                w0 = ((x1 - ppx) * (y2 - ppy) - (x2 - ppx) * (y1 - ppy)) / area
                w1 = ((x2 - ppx) * (y0 - ppy) - (x0 - ppx) * (y2 - ppy)) / area
                w2 = 1.0 - w0 - w1
                if w0 < -1e-6 or w1 < -1e-6 or w2 < -1e-6:
                    continue
                izp = w0 * iz[0] + w1 * iz[1] + w2 * iz[2]
                if izp <= 1e-9:
                    continue
                z = 1.0 / izp
                o = yy * W + xx
                if z >= zbuf[o]:
                    continue
                u = (w0 * vs[0][3] * iz[0] + w1 * vs[1][3] * iz[1]
                     + w2 * vs[2][3] * iz[2]) / izp
                vv = (w0 * vs[0][4] * iz[0] + w1 * vs[1][4] * iz[1]
                      + w2 * vs[2][4] * iz[2]) / izp
                n = (w0 * vs[0][5] * iz[0] + w1 * vs[1][5] * iz[1] + w2 * vs[2][5] * iz[2],
                     w0 * vs[0][6] * iz[0] + w1 * vs[1][6] * iz[1] + w2 * vs[2][6] * iz[2],
                     w0 * vs[0][7] * iz[0] + w1 * vs[1][7] * iz[1] + w2 * vs[2][7] * iz[2])
                nl = math.sqrt(n[0] ** 2 + n[1] ** 2 + n[2] ** 2)
                if nl > 1e-9:
                    n = (n[0] / nl, n[1] / nl, n[2] / nl)
                shade = min(1.0, (max(0.0, _dot(n, l0)) + max(0.0, _dot(n, l1)))
                            * 0.6 + 0.4)
                r, g, b = sample_nearest(tex, tw, th, u, vv)
                pix[o] = (int(r * shade), int(g * shade), int(b * shade))
                zbuf[o] = z

    buf = bytearray(W * H * 4)
    for i, (r, g, b) in enumerate(pix):
        o = i * 4
        buf[o], buf[o + 1], buf[o + 2], buf[o + 3] = r, g, b, 255
    from upscale_texture import write_png
    write_png(out_path, W, H, buf)
    print(f"[j20-preview] {os.path.basename(out_path)}  yaw={yaw_deg} pitch={pitch_deg}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--sram", default="aim9", help="格斗弹网格 id（aim9 / rocket）")
    ap.add_argument("--aam", default="aim120", help="中距弹网格 id（aim120 / rocket）")
    ap.add_argument("--out", required=True)
    ap.add_argument("--views", default="35,18;160,12;90,80")
    ap.add_argument("--focus", default="",
                    help="近景焦点 'x,y,z'（模型空间，方块）")
    ap.add_argument("--focus-radius", type=float, default=2.2,
                    help="近景取景半径（方块）")
    ap.add_argument("--no-ordnance", action="store_true")
    ap.add_argument("--no-body", action="store_true")
    a = ap.parse_args()

    focus = None
    if a.focus:
        focus = tuple(float(v) for v in a.focus.split(","))

    layers = []
    if not a.no_body:
        parts, tw, th, tex = load_mesh("j20")
        layers.append((parts, tw, th, tex, [(0.0, 0.0, 0.0)], {"body"}))
    if not a.no_ordnance:
        sparts, stw, sth, stex = load_mesh(a.sram)
        layers.append((sparts, stw, sth, stex, SRAM_PYLONS, {"body"}))
        aparts, atw, ath, atex = load_mesh(a.aam)
        layers.append((aparts, atw, ath, atex, AAM_PYLONS, {"body"}))
    tris = scene_layers(layers)

    stem = os.path.splitext(a.out)[0]
    for i, view in enumerate(a.views.split(";")):
        yaw, pitch = (float(x) for x in view.split(","))
        suffix = "" if i == 0 else f"_{i}"
        render(tris, f"{stem}{suffix}.png", yaw_deg=yaw, pitch_deg=pitch,
               focus=focus, focus_radius=a.focus_radius)


if __name__ == "__main__":
    main()
