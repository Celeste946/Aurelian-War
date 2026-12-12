#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 翼下挂弹点探测：从 j20_mesh.json 的 body 顶点反推翼下表面高度。

背景：J20Renderer.SRAM_PYLONS/AAM_PYLONS 初版坐标凭 bbox 估算，实际渲染
「弹没有贴合机翼」。可能有两种故障：
  1. 挂点在机翼投影之外（后掠翼前缘附近翼展变窄）→ 弹悬在空气中；
  2. 挂点 y 高于局部蒙皮下缘 → 弹体上半嵌入翼面（穿模）。
本脚本按 (x,z) 垂线邻域采样 body 顶点，输出下缘/上缘高度与顶点数，
并验证弹体包围盒（长 L、半径 R）是否与蒙皮顶点相交。

输出：
  - 当前两套挂点坐标的诊断（覆盖性 + 穿模量）；
  - 翼下表面扫描表（x 每 0.5、z 每 0.5），供重新选点；
  - 按「下缘 − 半径 − 间隙」推得的贴合 y 建议值。
"""
import json
import math
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MESH = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/entity/j20_mesh.json")

with open(MESH, encoding="utf-8") as f:
    mesh = json.load(f)

body = next(p for p in mesh["parts"] if p["name"] == "body")
data = body["data"]
tris = body["tris"]
verts = []
for t in range(tris):
    for v in range(3):
        o = t * 24 + v * 8
        verts.append((data[o], data[o + 1], data[o + 2]))
print(f"body 顶点 {len(verts)}（{tris} 三角形）  bbox 参考 {mesh['bbox']}")

# 候选挂点：(名称, x, z, 弹长, 弹半径)
CURRENT = [
    ("SRAM L内", -3.9, -1.8, 1.8, 0.16),
    ("SRAM R内", 3.9, -1.8, 1.8, 0.16),
    ("SRAM L外", -4.4, -1.0, 1.8, 0.16),
    ("SRAM R外", 4.4, -1.0, 1.8, 0.16),
    ("AAM L1", -1.0, -1.0, 1.6, 0.16),
    ("AAM R1", 1.0, -1.0, 1.6, 0.16),
    ("AAM L2", -1.7, -1.0, 1.6, 0.16),
    ("AAM R2", 1.7, -1.0, 1.6, 0.16),
    ("AAM L3", -2.4, -1.0, 1.6, 0.16),
    ("AAM R3", 2.4, -1.0, 1.6, 0.16),
    ("AAM L4", -3.1, -1.0, 1.6, 0.16),
    ("AAM R4", 3.1, -1.0, 1.6, 0.16),
]

CURRENT_Y = {"SRAM": 0.45, "AAM": 0.28}


def local_surface(x, z, r=0.55):
    """(x,z) 邻域 body 顶点的 y 分布。"""
    ys = [vy for vx, vy, vz in verts
          if (vx - x) ** 2 + (vz - z) ** 2 <= r * r]
    if not ys:
        return None
    return min(ys), max(ys), len(ys)


print("\n===== 当前挂点诊断 =====")
for name, x, z, elen, erad in CURRENT:
    surf = local_surface(x, z)
    key = "SRAM" if name.startswith("SRAM") else "AAM"
    y = CURRENT_Y[key]
    if surf is None:
        print(f"{name:10s} x={x:+.1f} z={z:+.1f}  y={y:.2f}  ✗ 该垂线无蒙皮顶点（挂点悬空/在翼外）")
        continue
    lo, hi, n = surf
    top = y + erad
    overlap = top - lo
    tag = "✗ 穿模" if overlap > 0.0 else "✓ 悬空间隙"
    print(f"{name:10s} x={x:+.1f} z={z:+.1f}  y={y:.2f}  下缘={lo:.2f} 上缘={hi:.2f} "
          f"n={n:3d}  弹顶={top:.2f}  穿模量={overlap:+.2f}  {tag}")

print("\n===== 翼下表面扫描（下缘 y；'-' 无蒙皮）=====")
xs = [round(-4.5 + 0.5 * i, 1) for i in range(19)]
zs = [round(-5.0 + 0.5 * i, 1) for i in range(21)]
header = "  z\\x  " + "".join(f"{x:>6.1f}" for x in xs)
print(header)
for z in zs:
    row = f"{z:>6.1f} "
    for x in xs:
        s = local_surface(x, z, r=0.45)
        if s is None:
            row += "     -"
        else:
            row += f"{s[0]:>6.2f}"
    print(row)

print("\n===== 贴合 y 建议（y = 下缘 − 半径 − 0.02 间隙）=====")
for name, x, z, elen, erad in CURRENT:
    s = local_surface(x, z)
    if s is None:
        print(f"{name:10s} 悬空，需重选 x/z")
        continue
    print(f"{name:10s} x={x:+.1f} z={z:+.1f} → y={s[0] - erad - 0.02:.2f}"
          f"（下缘 {s[0]:.2f}）")
