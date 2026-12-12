#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 翼下表面精确探测：三角形面片求交（xz 投影 + 重心 y 插值）。

顶点评测法（邻域找顶点）会被大三角形内部无顶点误导；这里对每个采样 (x,z)
遍历 body 全部三角形，做 xz 平面点在三角形内测试并插值 y，取最小 y
（= 该垂线上的下表面）。输出：
  1. 翼下表面等高图（可用于选挂点）；
  2. 候选挂点区段的连续下缘剖面；
  3. 按「下缘 − 弹半径 − 间隙」推贴合 y。
"""
import json
import math
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MESH = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/entity/j20_mesh.json")

with open(MESH, encoding="utf-8") as f:
    mesh = json.load(f)

body = next(p for p in mesh["parts"] if p["name"] == "body")
data = body["data"]
tris = body["tris"]

TRIS = []
for t in range(tris):
    pts = []
    for v in range(3):
        o = t * 24 + v * 8
        pts.append((data[o], data[o + 1], data[o + 2]))
    TRIS.append(pts)


def surface_at(x, z, want_max=False):
    """(x,z) 垂线与 body 相交的最小 y（下表面）；无交返回 None。"""
    best = None
    for (x1, y1, z1), (x2, y2, z2), (x3, y3, z3) in TRIS:
        d = (z2 - z3) * (x1 - x3) + (x3 - x2) * (z1 - z3)
        if abs(d) < 1.0e-9:
            continue
        a = ((z2 - z3) * (x - x3) + (x3 - x2) * (z - z3)) / d
        if a < -1.0e-6:
            continue
        b = ((z3 - z1) * (x - x3) + (x1 - x3) * (z - z3)) / d
        if b < -1.0e-6 or a + b > 1.0 + 1.0e-6:
            continue
        y = a * y1 + b * y2 + (1.0 - a - b) * y3
        if best is None or (y > best if want_max else y < best):
            best = y
    return best


print("===== 翼下表面等高图（下缘 y；'-' 无蒙皮）=====")
xs = [round(-4.75 + 0.5 * i, 2) for i in range(20)]
zs = [round(-5.0 + 0.5 * i, 1) for i in range(22)]
print("  z\\x  " + "".join(f"{x:>6.2f}" for x in xs))
grid = {}
for z in zs:
    row = f"{z:>6.1f} "
    for x in xs:
        y = surface_at(x, z)
        grid[(x, z)] = y
        row += "     -" if y is None else f"{y:>6.2f}"
    print(row)

print("\n===== 主翼下表面候选区剖面（z=2.5~4.5）=====")
for z in (2.5, 3.0, 3.5, 4.0, 4.5, 5.0):
    row = f"z={z:>4.1f}: "
    for x in (1.0, 1.5, 2.0, 2.5, 3.0, 3.5, 4.0, 4.5):
        y = surface_at(x, z)
        row += f"x{x:+.1f}={'  -  ' if y is None else f'{y:.2f}'}  "
    print(row)

print("\n===== 贴合 y 建议（主翼下表面，半径 0.16，间隙 0.02）=====")
for x in (1.2, 1.8, 2.4, 3.0, 3.6, 4.0):
    for z in (3.4, 3.8, 4.2):
        y = surface_at(x, z)
        if y is None:
            continue
        print(f"x={x:+.1f} z={z:+.1f}  下缘 {y:.2f} → 挂点 y = {y - 0.16 - 0.02:.2f}")
