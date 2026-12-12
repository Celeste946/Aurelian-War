#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""OBB 命中箱几何校验（F-14 / J-20）。

读取烘焙后的模型网格，检查：
  1. 所有机体顶点是否落在至少一个 OBB 内（覆盖率应 ≈100%）；
  2. 机体之间的空白区域是否确实在盒外（不能出现「打空气也命中」）。

盒定义必须与 F14Entity#getOBBs / J20Entity#getOBBs 保持一致。
直接运行即可：python tools/f14_j20_obb_coverage.py
"""

import json
import os

ROOT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                    "src", "main", "resources", "assets",
                    "chinas-heavy-duty-steel-vehicles", "entity")


def load(fn):
    return json.load(open(os.path.join(ROOT, fn), encoding="utf-8"))


def verts(part):
    d = part["data"]
    out = []
    for t in range(part["tris"]):
        for v in range(3):
            o = t * 24 + v * 8
            out.append((d[o], d[o + 1], d[o + 2]))
    return out


def in_box(p, c, e):
    return all(abs(p[i] - c[i]) <= e[i] + 1e-6 for i in range(3))


def report(title, mesh_file, boxes, parts, probes):
    mesh = load(mesh_file)
    parts = {p["name"]: p for p in mesh["parts"]}
    print(f"== {title} ==")
    total_miss = 0
    for name in parts:
        if name not in parts:
            continue
        p = parts[name]
        # 起落架是收放机构，不纳入命中盒
        if name.startswith("gear"):
            continue
        vs = verts(p)
        miss = [v for v in vs if not any(in_box(v, c, e) for c, e in boxes)]
        total_miss += len(miss)
        flag = "" if not miss else f"  例: {miss[0]}"
        print(f"  {name:12s} {len(vs):5d} 顶点, 未覆盖 {len(miss):3d}{flag}")
    print("  空白探针（应全部 False）:",
          [any(in_box(p, c, e) for c, e in boxes) for p in probes])
    print(f"  ⇒ 未覆盖顶点合计 {total_miss}")
    print()


def main():
    # F-14：机身 + 左右机翼（20° 展开位）+ 平尾；机翼盒随后掠角绕翼根旋转。
    f14_boxes = [
        ((0.0, 1.94, 0.0), (2.33, 1.70, 6.90)),
        ((-4.35, 1.73, 1.68), (2.65, 0.10, 1.41)),
        ((4.35, 1.73, 1.68), (2.65, 0.10, 1.41)),
        ((0.0, 1.365, 5.12), (3.42, 0.08, 1.33)),
    ]
    report("F-14 OBB 覆盖率", "f14_mesh.json", f14_boxes, None,
           [(3.5, 3.0, 3.5), (-3.5, 0.5, -4.0), (0.0, 4.5, 0.0), (5.0, 1.0, 5.5)])

    # J-20：机身+三角翼（body 网格整体）+ 双垂尾。
    j20_boxes = [
        ((0.0, 1.535, 0.0), (4.75, 0.78, 6.85)),
        ((0.0, 2.715, 5.255), (2.47, 0.885, 1.155)),
    ]
    report("J-20 OBB 覆盖率", "j20_mesh.json", j20_boxes, None,
           [(0.0, 4.5, 0.0), (4.0, 2.5, -4.0), (0.0, 1.2, -8.0)])


if __name__ == "__main__":
    main()
