#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""诊断：按 Minecraft/OpenGL 的「屏幕空间绕向」判定玻璃正面（而不是法线属性）。

OpenGL 默认 glFrontFace(GL_CCW)、glCullFace(GL_BACK)，RenderType 里
entityTranslucentCull 只画正面。这里直接算投影后三角形的有向面积符号：
  - 面积为正（按窗口坐标 y 向下换算后的 CCW）→ 正面 → 会被绘制。
分别从「座舱眼位」与「机外第三人称」两个相机看，报告覆盖率。
"""

import argparse
import json
import math

EYE_INSIDE = (0.0, 2.30, -3.75)      # 舱内眼位
EYE_OUTSIDE = (0.0, 4.2, -9.5)       # 机头斜上方（第三人称）
W, H = 480, 270
FOV = 70.0


def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def project(p, eye, fwd, right, up, focal):
    d = sub(p, eye)
    vz = d[0] * fwd[0] + d[1] * fwd[1] + d[2] * fwd[2]
    if vz <= 0.05:
        return None
    vx = d[0] * right[0] + d[1] * right[1] + d[2] * right[2]
    vy = d[0] * up[0] + d[1] * up[1] + d[2] * up[2]
    return (W * 0.5 + vx / vz * focal, H * 0.5 - vy / vz * focal, vz)


def norm(v):
    l = math.sqrt(sum(c * c for c in v)) or 1.0
    return (v[0] / l, v[1] / l, v[2] / l)


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mesh", required=True)
    ap.add_argument("--eye", default="0,2.30,-3.75", help="舱内眼位 x,y,z")
    a = ap.parse_args()
    mesh = json.load(open(a.mesh, encoding="utf-8"))
    global EYE_INSIDE
    EYE_INSIDE = tuple(float(x) for x in a.eye.split(","))

    focal = (H * 0.5) / math.tan(math.radians(FOV) * 0.5)

    for label, eye, target in (("INSIDE", EYE_INSIDE, (0.0, 2.3, -60.0)),
                               ("OUTSIDE", EYE_OUTSIDE, (0.0, 2.0, -3.0))):
        fwd = norm(sub(target, eye))
        up_w = (0.0, 1.0, 0.0)
        right = norm(cross(fwd, up_w))
        up = cross(right, fwd)
        print(f"\n=== {label} eye={eye} ===")
        for part in mesh["parts"]:
            if part["name"] not in ("body", "canopyGlass", "canopy"):
                continue
            d, n = part["data"], part["tris"]
            mask = bytearray(W * H)
            drawn = 0
            for t in range(n):
                pts = []
                for v in range(3):
                    o = t * 24 + v * 8
                    pts.append(project((d[o], d[o + 1], d[o + 2]), eye, fwd, right, up, focal))
                if any(p is None for p in pts):
                    continue
                (x0, y0, _), (x1, y1, _), (x2, y2, _) = pts
                # 窗口坐标 y 向下：CCW（GL 正面）在这里对应负面积，故取 < 0
                area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
                if area >= 0.0:
                    continue
                drawn += 1
                minx = max(0, int(min(x0, x1, x2)))
                maxx = min(W - 1, int(max(x0, x1, x2)) + 1)
                miny = max(0, int(min(y0, y1, y2)))
                maxy = min(H - 1, int(max(y0, y1, y2)) + 1)
                if minx > maxx or miny > maxy:
                    continue
                den = (y1 - y2) * (x0 - x2) + (x2 - x1) * (y0 - y2)
                if abs(den) < 1e-9:
                    continue
                for py in range(miny, maxy + 1):
                    for px in range(minx, maxx + 1):
                        qx, qy = px + 0.5, py + 0.5
                        w1 = ((y1 - y2) * (qx - x2) + (x2 - x1) * (qy - y2)) / den
                        w2 = ((y2 - y0) * (qx - x2) + (x0 - x2) * (qy - y2)) / den
                        w3 = 1.0 - w1 - w2
                        if w1 < 0 or w2 < 0 or w3 < 0:
                            continue
                        mask[py * W + px] = 1
            print(f"  [{part['name']:12s}] tris={n:4d} 按绕向可绘制={drawn:4d}"
                  f"  屏幕覆盖={sum(mask) / (W * H):6.1%}")


if __name__ == "__main__":
    main()
