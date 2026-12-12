#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""render_model_preview.py —— 纹理映射离线预览（复现游戏内观感）。

两种模式：
  * game （默认，迭代贴图/诊断「游戏内错乱」用）：
      - 透视投影（垂直 FOV 50°）；
      - 透视校正 UV 插值（与 GPU 光栅一致，大面片不出现仿射畸变）；
      - 逐像素使用 1.20.1 实体着色公式 minecraft_mix_light：
            shade = min(1, (max(0,n·L0) + max(0,n·L1)) * 0.6 + 0.4)
        L0/L1 ≈ (0.2,1,-0.7)/(-0.2,1,0.7)（world 空间近似；游戏内为 view 空间，
        旋转视角时明暗会有细微差异）；
      - 使用**烘焙顶点法线**、不做「翻向相机」修正 —— 法线错误会像游戏里一样
        表现为暗面/花斑，不会被预览掩盖；
      - 双面绘制（entityCutoutNoCull 语义），背面用同一法线着色。
  * ortho：正交投影，仅用于快速看轮廓/UV 分布。

用法：
    python tools/render_model_preview.py --mesh .../sapsan_mesh.json \
        --tex .../sapsan_fixed.png --out tools/preview/game.png
    python tools/render_model_preview.py ... --mode ortho --views "35,18;90,0"
"""

import argparse
import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from upscale_texture import read_png, write_png

# 1.20.1 Lighting.DEFAULT_LIGHT_0/1（未归一化常量）
L0 = (0.2, 1.0, -0.7)
L1 = (-0.2, 1.0, 0.7)


def norm3(v):
    l = math.sqrt(v[0] ** 2 + v[1] ** 2 + v[2] ** 2) or 1.0
    return (v[0] / l, v[1] / l, v[2] / l)


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0])


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def sample_nearest(px, tw, th, u, v):
    """MC 实体贴图默认 NEAREST/NEAREST、无 mipmap：直接取 texel。"""
    x = int(u * tw)
    y = int(v * th)
    x = min(tw - 1, max(0, x))
    y = min(th - 1, max(0, y))
    o = (y * tw + x) * 4
    return px[o], px[o + 1], px[o + 2]


def collect(parts, skip=(), tube_deg=0.0):
    """收集三角形；tube_deg ≠ 0 时按渲染器约定旋转发射筒（绕枢轴 X 轴 −deg）。"""
    tris = []
    ang = math.radians(-tube_deg)
    ca, sa = math.cos(ang), math.sin(ang)
    for name, part in parts.items():
        if name in skip:
            continue
        a = part["data"]
        pv = part.get("pivot", [0.0, 0.0, 0.0])
        for t in range(part["tris"]):
            vs = []
            for vi in range(3):
                o = t * 24 + vi * 8
                p = [a[o], a[o + 1], a[o + 2]]
                n = [a[o + 5], a[o + 6], a[o + 7]]
                if tube_deg:
                    py = p[1] - pv[1]
                    pz = p[2] - pv[2]
                    p = [p[0], pv[1] + py * ca - pz * sa, pv[2] + py * sa + pz * ca]
                    ny, nz = n[1], n[2]
                    n = [n[0], ny * ca - nz * sa, ny * sa + nz * ca]
                vs.append((p[0], p[1], p[2], a[o + 3], a[o + 4], n[0], n[1], n[2]))
            tris.append((name, vs))
    return tris


def write_rgb(out_path, w, h, pix):
    buf = bytearray(w * h * 4)
    for i, (r, g, b) in enumerate(pix):
        o = i * 4
        buf[o] = r
        buf[o + 1] = g
        buf[o + 2] = b
        buf[o + 3] = 255
    os.makedirs(os.path.dirname(out_path) or ".", exist_ok=True)
    write_png(out_path, w, h, buf)


def render_game(parts, tw, th, tex, out_path, size=(1100, 640),
                yaw_deg=35.0, pitch_deg=18.0, fov_deg=50.0, skip=(), tube_deg=0.0):
    """透视 + MC 实体着色（game 语义）。"""
    W, H = size
    tris = collect(parts, skip, tube_deg)
    allp = [v[:3] for _, vs in tris for v in vs]
    cx = sum(p[0] for p in allp) / len(allp)
    cy = sum(p[1] for p in allp) / len(allp)
    cz = sum(p[2] for p in allp) / len(allp)
    span = [max(p[i] for p in allp) - min(p[i] for p in allp) for i in range(3)]
    radius = 0.5 * math.sqrt(sum(s * s for s in span))

    yaw = math.radians(yaw_deg)
    pitch = math.radians(pitch_deg)
    eye_dir = norm3((math.cos(pitch) * math.sin(yaw), math.sin(pitch),
                     math.cos(pitch) * math.cos(yaw)))          # 模型 → 相机
    d = (-eye_dir[0], -eye_dir[1], -eye_dir[2])                  # 视线方向
    right = norm3(cross(d, (0.0, 1.0, 0.0)))
    up = norm3(cross(right, d))

    half_v = math.radians(fov_deg) * 0.5
    half_h = math.atan(math.tan(half_v) * W / H)
    dist = radius / math.sin(min(half_v, half_h)) * 1.08
    cam = (cx + eye_dir[0] * dist, cy + eye_dir[1] * dist, cz + eye_dir[2] * dist)
    f = (H * 0.5) / math.tan(half_v)

    l0 = norm3(L0)
    l1 = norm3(L1)

    def to_cam(p):
        v = (p[0] - cam[0], p[1] - cam[1], p[2] - cam[2])
        return (dot(v, right), dot(v, up), dot(v, d))

    pix = [(30, 32, 36)] * (W * H)
    zbuf = [1e18] * (W * H)
    for _, vs in tris:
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
                # minecraft_mix_light：不翻向相机，法线错误会如实变暗
                shade = min(1.0, (max(0.0, dot(n, l0)) + max(0.0, dot(n, l1))) * 0.6 + 0.4)
                r, g, b = sample_nearest(tex, tw, th, u, vv)
                pix[o] = (int(r * shade), int(g * shade), int(b * shade))
                zbuf[o] = z
    write_rgb(out_path, W, H, pix)
    print(f"[preview-game] {os.path.basename(out_path)}  yaw={yaw_deg} pitch={pitch_deg}")


def render_ortho(parts, tw, th, tex, out_path, size=(1100, 640),
                 yaw_deg=35.0, pitch_deg=18.0, skip=(), tube_deg=0.0):
    """正交投影 + 同款着色（只看轮廓/UV 分布）。"""
    W, H = size
    yaw = math.radians(yaw_deg)
    pitch = math.radians(pitch_deg)
    cam = norm3((math.cos(pitch) * math.sin(yaw), math.sin(pitch),
                 math.cos(pitch) * math.cos(yaw)))
    fwd = (-cam[0], -cam[1], -cam[2])
    right = norm3(cross(fwd, (0.0, 1.0, 0.0)))
    up = norm3(cross(right, fwd))
    l0 = norm3(L0)
    l1 = norm3(L1)
    tris = collect(parts, skip, tube_deg)
    allp = [v[:3] for _, vs in tris for v in vs]
    cx = sum(p[0] for p in allp) / len(allp)
    cy = sum(p[1] for p in allp) / len(allp)
    cz = sum(p[2] for p in allp) / len(allp)

    def local(p):
        q = (p[0] - cx, p[1] - cy, p[2] - cz)
        return (dot(q, right), dot(q, up), dot(q, fwd))

    pts = [local(p) for p in allp]
    span_x = max(p[0] for p in pts) - min(p[0] for p in pts)
    span_y = max(p[1] for p in pts) - min(p[1] for p in pts)
    scale = min(W * 0.86 / max(span_x, 1e-6), H * 0.86 / max(span_y, 1e-6))
    ox = (max(p[0] for p in pts) + min(p[0] for p in pts)) * 0.5
    oy = (max(p[1] for p in pts) + min(p[1] for p in pts)) * 0.5

    pix = [(30, 32, 36)] * (W * H)
    zbuf = [1e18] * (W * H)
    for _, vs in tris:
        q = [local(v[:3]) for v in vs]
        p0 = (W * 0.5 + (q[0][0] - ox) * scale, H * 0.5 - (q[0][1] - oy) * scale, q[0][2])
        p1 = (W * 0.5 + (q[1][0] - ox) * scale, H * 0.5 - (q[1][1] - oy) * scale, q[1][2])
        p2 = (W * 0.5 + (q[2][0] - ox) * scale, H * 0.5 - (q[2][1] - oy) * scale, q[2][2])
        area = (p1[0] - p0[0]) * (p2[1] - p0[1]) - (p2[0] - p0[0]) * (p1[1] - p0[1])
        if abs(area) < 1e-9:
            continue
        e1 = (vs[1][0] - vs[0][0], vs[1][1] - vs[0][1], vs[1][2] - vs[0][2])
        e2 = (vs[2][0] - vs[0][0], vs[2][1] - vs[0][1], vs[2][2] - vs[0][2])
        n = norm3(cross(e1, e2))
        shade = min(1.0, (max(0.0, dot(n, l0)) + max(0.0, dot(n, l1))) * 0.6 + 0.4)
        minx = int(max(0, min(p0[0], p1[0], p2[0])))
        maxx = int(min(W - 1, max(p0[0], p1[0], p2[0])))
        miny = int(max(0, min(p0[1], p1[1], p2[1])))
        maxy = int(min(H - 1, max(p0[1], p1[1], p2[1])))
        for yy in range(miny, maxy + 1):
            for xx in range(minx, maxx + 1):
                ppx, ppy = xx + 0.5, yy + 0.5
                w0 = ((p1[0] - ppx) * (p2[1] - ppy) - (p2[0] - ppx) * (p1[1] - ppy)) / area
                w1 = ((p2[0] - ppx) * (p0[1] - ppy) - (p0[0] - ppx) * (p2[1] - ppy)) / area
                w2 = 1.0 - w0 - w1
                if w0 < -1e-6 or w1 < -1e-6 or w2 < -1e-6:
                    continue
                z = w0 * p0[2] + w1 * p1[2] + w2 * p2[2]
                o = yy * W + xx
                if z >= zbuf[o]:
                    continue
                u = w0 * vs[0][3] + w1 * vs[1][3] + w2 * vs[2][3]
                vv = w0 * vs[0][4] + w1 * vs[1][4] + w2 * vs[2][4]
                r, g, b = sample_nearest(tex, tw, th, u, vv)
                pix[o] = (int(r * shade), int(g * shade), int(b * shade))
                zbuf[o] = z
    write_rgb(out_path, W, H, pix)
    print(f"[preview-ortho] {os.path.basename(out_path)}  yaw={yaw_deg} pitch={pitch_deg}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mesh", required=True)
    ap.add_argument("--tex", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--mode", default="game", choices=["game", "ortho"])
    ap.add_argument("--views", default="35,18;90,0;180,10;0,5")
    ap.add_argument("--raise-tube", action="store_true", help="跳过发射筒（旧行为）")
    ap.add_argument("--tube-deg", type=float, default=0.0, help="发射筒起竖角（0~90）")
    a = ap.parse_args()

    doc = json.load(open(a.mesh, encoding="utf-8"))
    tw, th, tex = read_png(a.tex)
    parts = {p["name"]: p for p in doc["parts"]}
    skip = ("canister",) if a.raise_tube else ()
    fn = render_game if a.mode == "game" else render_ortho
    stem = os.path.splitext(a.out)[0]
    for i, view in enumerate(a.views.split(";")):
        yaw, pitch = (float(x) for x in view.split(","))
        suffix = "" if i == 0 else f"_{i}"
        fn(parts, tw, th, tex, f"{stem}{suffix}.png",
           yaw_deg=yaw, pitch_deg=pitch, skip=skip, tube_deg=a.tube_deg)


if __name__ == "__main__":
    main()
