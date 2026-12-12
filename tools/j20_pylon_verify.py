#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 翼下挂点最终验证：弹体包围盒 vs 翼下表面最小间隙。

对每个挂点采样弹体投影（x±半径、z±半长）范围内的下缘 y，输出：
  最小间隙 = 下缘 − 弹顶（>0 = 不穿模；0~0.05 = 紧贴；>0.2 = 明显悬空）
"""
import json
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MESH = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/entity/j20_mesh.json")

with open(MESH, encoding="utf-8") as f:
    mesh = json.load(f)
body = next(p for p in mesh["parts"] if p["name"] == "body")
data, tris = body["data"], body["tris"]

TRIS = []
for t in range(tris):
    TRIS.append([(data[t * 24 + v * 8], data[t * 24 + v * 8 + 1], data[t * 24 + v * 8 + 2])
                 for v in range(3)])


def surface_at(x, z):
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
        if best is None or y < best:
            best = y
    return best


PYLONS = [
    ("SRAM 内 L", -3.4, 1.27, 3.9, 0.16, 0.90),
    ("SRAM 内 R", 3.4, 1.27, 3.9, 0.16, 0.90),
    ("SRAM 外 L", -4.2, 1.27, 3.9, 0.16, 0.90),
    ("SRAM 外 R", 4.2, 1.27, 3.9, 0.16, 0.90),
    ("AAM 1 L", -1.9, 1.33, 3.65, 0.16, 0.80),
    ("AAM 1 R", 1.9, 1.33, 3.65, 0.16, 0.80),
    ("AAM 2 L", -2.6, 1.33, 3.65, 0.16, 0.80),
    ("AAM 2 R", 2.6, 1.33, 3.65, 0.16, 0.80),
]

print("挂点            弹顶   最小下缘  最小间隙  判定")
ok = True
for name, x, y, z, r, hl in PYLONS:
    lo = None
    for i in range(9):
        sx = x - r + 2.0 * r * i / 8.0
        for j in range(17):
            sz = z - hl + 2.0 * hl * j / 16.0
            s = surface_at(sx, sz)
            if s is not None and (lo is None or s < lo):
                lo = s
    top = y + r
    if lo is None:
        print(f"{name:12s} {top:.2f}    （投影内无蒙皮）")
        ok = False
        continue
    gap = lo - top
    if gap < -0.005:
        verdict = "✗ 穿模"
        ok = False
    elif gap <= 0.10:
        verdict = "✓ 贴合"
    elif gap <= 0.20:
        verdict = "~ 略悬空"
    else:
        verdict = "✗ 悬空过远"
        ok = False
    print(f"{name:12s} {top:.2f}   {lo:.2f}     {gap:+.3f}    {verdict}")

print("\n结论：" + ("全部挂点贴合（间隙 0~0.1，无穿模）" if ok else "存在不合格挂点，需调 y/z"))
