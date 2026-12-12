#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""诊断：从 F-14 第一人称眼位看出去，哪些部件/朝向的三角形覆盖了视野。

目的：验证「机舱视角看不到其它实体与特效」是否由机舱盖玻璃在视野内被
正面绘制（游戏里 entityTranslucentCull 背面剔除 + 写深度 ⇒ 之后渲染的
实体/粒子被深度测试挡掉）。

用法：
    python tools/_f14_cockpit_occlusion_probe.py --mesh <f14_mesh.json>
"""

import argparse
import json
import math

EYE = (0.0, 2.30, -3.75)      # F14Entity.COCKPIT_EYE_OFFSET
FOV_DEG = 70.0
W, H = 480, 270


def norm(v):
    l = math.sqrt(sum(c * c for c in v)) or 1.0
    return (v[0] / l, v[1] / l, v[2] / l)


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0])


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def project(p):
    """模型空间（-Z 向前）→ 屏幕像素。相机在 EYE，朝 -Z。"""
    d = sub(p, EYE)
    depth = -d[2]
    if depth <= 0.05:
        return None
    focal = (H * 0.5) / math.tan(math.radians(FOV_DEG) * 0.5)
    sx = W * 0.5 + d[0] / depth * focal
    sy = H * 0.5 - d[1] / depth * focal
    return sx, sy, depth


def raster_hit(tri, mask, tag):
    """把三角形近似涂进覆盖率位图（最近深度不参与，只统计覆盖）。"""
    pts = [project(p) for p in tri]
    if any(p is None for p in pts):
        return
    (x0, y0, z0), (x1, y1, z1), (x2, y2, z2) = pts
    minx = max(0, int(min(x0, x1, x2)))
    maxx = min(W - 1, int(max(x0, x1, x2)) + 1)
    miny = max(0, int(min(y0, y1, y2)))
    maxy = min(H - 1, int(max(y0, y1, y2)) + 1)
    if minx > maxx or miny > maxy:
        return
    den = (y1 - y2) * (x0 - x2) + (x2 - x1) * (y0 - y2)
    if abs(den) < 1e-9:
        return
    for py in range(miny, maxy + 1):
        for px in range(minx, maxx + 1):
            qx, qy = px + 0.5, py + 0.5
            w1 = ((y1 - y2) * (qx - x2) + (x2 - x1) * (qy - y2)) / den
            w2 = ((y2 - y0) * (qx - x2) + (x0 - x2) * (qy - y2)) / den
            w3 = 1.0 - w1 - w2
            if w1 < 0 or w2 < 0 or w3 < 0:
                continue
            mask[py * W + px] = tag


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mesh", required=True)
    a = ap.parse_args()
    mesh = json.load(open(a.mesh, encoding="utf-8"))

    print(f"eye={EYE} fov={FOV_DEG} screen={W}x{H}")
    total = W * H
    for part in mesh["parts"]:
        name = part["name"]
        d = part["data"]
        n = part["tris"]
        mask = [0] * total
        n_front = n_back = 0
        for t in range(n):
            vs = []
            for v in range(3):
                o = t * 24 + v * 8
                vs.append((d[o], d[o + 1], d[o + 2]))
            c = ((vs[0][0] + vs[1][0] + vs[2][0]) / 3.0,
                 (vs[0][1] + vs[1][1] + vs[2][1]) / 3.0,
                 (vs[0][2] + vs[1][2] + vs[2][2]) / 3.0)
            nrm = norm(cross(sub(vs[1], vs[0]), sub(vs[2], vs[0])))
            # 正面判定：法线朝向相机（与 Minecraft CULL 的屏幕空间绕向等价，
            # 正交近似：dot(n, eye-c) > 0）
            facing = dot(nrm, sub(EYE, c)) > 0.0
            if facing:
                n_front += 1
                raster_hit(vs, mask, 1)
            else:
                n_back += 1
                raster_hit(vs, mask, 2)
        cover_front = mask.count(1)
        cover_back = mask.count(2)
        cover_any = sum(1 for v in mask if v)
        print(f"\n[{name}] tris={n} front(cull通过)={n_front} back={n_back}")
        print(f"  正面覆盖 {cover_front / total:6.1%}  背面覆盖 {cover_back / total:6.1%}"
              f"  合计 {cover_any / total:6.1%}")


if __name__ == "__main__":
    main()
