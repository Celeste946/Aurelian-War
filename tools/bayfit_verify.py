#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""bayfit_verify.py —— 三架喷气式战机「每导弹槽一个挂点」的全组合穿模验证。

口径与 tools/pl_pylon_verify.py 一致，但覆盖面更广：
  * 6 种导弹 × 全部挂点（不是「每个挂点只验它原本该挂的那一种」）；
  * 除机体穿模外，额外检查任意两挂点的弹体互相重叠。

渲染公式（与 AamRenderer.drawAtStation 完全一致）：
    s     = min(maxScale, budget / 弹体半宽)   # 放不下时等比缩小（仅外观）
    drawY = y - (弹顶 * s - refTop)            # 弹顶恒落在 y + refTop

判定：某 (挂点, 弹种) 只要有一个采样列上「机体表面 y 落在弹体 y 区间内」即穿模；
      任意两挂点的弹体 AABB 相交即重叠。两者都必须为 0。
"""
import json
import os

import numpy as np

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ENT = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/entity")

KINDS = ["aim9", "aim120", "pl10", "pl11", "pl12", "pl15"]


def load_all(name):
    m = json.load(open(os.path.join(ENT, name + "_mesh.json"), encoding="utf-8"))
    out = {}
    for p in m["parts"]:
        d, n = p["data"], p["tris"]
        arr = np.zeros((n, 3, 3), dtype=np.float64)
        for t in range(n):
            for v in range(3):
                o = t * 24 + v * 8
                arr[t, v] = (d[o], d[o + 1], d[o + 2])
        out[p["name"]] = arr
    return out


def ys_at(tri, x, z):
    p1, p2, p3 = tri[:, 0], tri[:, 1], tri[:, 2]
    d = (p2[:, 2] - p3[:, 2]) * (p1[:, 0] - p3[:, 0]) + (p3[:, 0] - p2[:, 0]) * (p1[:, 2] - p3[:, 2])
    ok = np.abs(d) > 1.0e-12
    dd = np.where(ok, d, 1.0)
    a = ((p2[:, 2] - p3[:, 2]) * (x - p3[:, 0]) + (p3[:, 0] - p2[:, 0]) * (z - p3[:, 2])) / dd
    b = ((p3[:, 2] - p1[:, 2]) * (x - p3[:, 0]) + (p1[:, 0] - p3[:, 0]) * (z - p3[:, 2])) / dd
    m = ok & (a >= -1.0e-9) & (b >= -1.0e-9) & (a + b <= 1.0 + 1.0e-9)
    if not m.any():
        return np.empty(0)
    return a[m] * p1[m, 1] + b[m] * p2[m, 1] + (1.0 - a[m] - b[m]) * p3[m, 1]


MIS = {k: load_all(k)["body"] for k in KINDS}
MB = {k: (MIS[k].reshape(-1, 3).min(axis=0), MIS[k].reshape(-1, 3).max(axis=0)) for k in KINDS}


def hw(k):
    return max(abs(MB[k][0][0]), abs(MB[k][1][0]))


def scale_for(kind, st):
    return min(st[5], st[4] / hw(kind))


def clip_columns(air, kind, st, nx=13, nz=25):
    """该 (挂点, 弹种) 的穿模列数。st = (x, y, z, refTop, budget, maxScale)。"""
    lo3, hi3 = MB[kind]
    s = scale_for(kind, st)
    dy = st[1] - (hi3[1] * s - st[3])
    bad = 0
    for i in range(nx):
        lx = lo3[0] + (hi3[0] - lo3[0]) * i / (nx - 1.0)
        for j in range(nz):
            lz = lo3[2] + (hi3[2] - lo3[2]) * j / (nz - 1.0)
            my = ys_at(MIS[kind], lx, lz)
            if my.size == 0:
                continue
            lo = dy + my.min() * s
            hi = dy + my.max() * s
            for tris in air.values():
                ay = ys_at(tris, st[0] + lx * s, st[2] + lz * s)
                if ay.size and ((ay >= lo - 1.0e-6) & (ay <= hi + 1.0e-6)).any():
                    bad += 1
                    break
    return bad


def box(kind, st):
    lo3, hi3 = MB[kind]
    s = scale_for(kind, st)
    dy = st[1] - (hi3[1] * s - st[3])
    return ((st[0] + lo3[0] * s, dy + lo3[1] * s, st[2] + lo3[2] * s),
            (st[0] + hi3[0] * s, dy + hi3[1] * s, st[2] + hi3[2] * s))


def overlap(a, b):
    return all(a[0][i] < b[1][i] - 1.0e-6 and b[0][i] < a[1][i] - 1.0e-6 for i in range(3))


# ---------------------------------------------------------------- 挂点表真源
# 顺序与取值必须与 J20Stations / F22Stations / F14Stations 的 SLOT_STATIONS 逐项一致
# （索引 = 弹药舱导弹槽序号）。
J20 = [(-4.35, 1.32, 3.65, 0.143, 0.245, 1.0), (4.35, 1.32, 3.65, 0.143, 0.245, 1.0),
       (-3.86, 1.31, 3.65, 0.143, 0.245, 1.0), (3.86, 1.31, 3.65, 0.143, 0.245, 1.0),
       (-1.90, 1.40, 3.65, 0.143, 0.245, 1.0), (1.90, 1.40, 3.65, 0.143, 0.245, 1.0),
       (-2.39, 1.38, 3.65, 0.143, 0.245, 1.0), (2.39, 1.38, 3.65, 0.143, 0.245, 1.0),
       (-2.88, 1.36, 3.65, 0.143, 0.245, 1.0), (2.88, 1.36, 3.65, 0.143, 0.245, 1.0),
       (-3.37, 1.34, 3.65, 0.143, 0.245, 1.0), (3.37, 1.34, 3.65, 0.143, 0.245, 1.0)]

_B, _MS = 0.2011, 0.70
F22 = ([(s * 2.32, y, -2.04, 0.0, _B, _MS) for y in (1.750, 2.182) for s in (-1, 1)]
       + [(round((c - 2.5) * 0.4022, 4), 1.930, z, 0.0, _B, _MS)
          for z in (0.079, 1.759) for c in range(6)]
       + [(round((c - 2.0) * 0.4022, 4), 2.362, z, 0.0, _B, _MS)
          for z in (0.079, 1.759) for c in range(5)])

F14 = [(x, y, z, 0.0, _B, _MS)
       for (z, y) in ((-1.500, 0.940), (0.180, 0.770), (1.860, 0.820),
                      (3.540, 0.800), (5.220, 0.850))
       for x in (-0.6033, -0.2011, 0.2011, 0.6033)]

CASES = [("J-20", "j20", J20), ("F-22", "f22", F22), ("F-14", "f14", F14)]


def main():
    total_clip = 0
    total_overlap = 0
    for title, mesh, stations in CASES:
        air = load_all(mesh)
        print("### %s（%d 个导弹挂点）" % (title, len(stations)))
        print("%-4s %8s %8s %8s %8s %7s %7s  %s"
              % ("#", "x", "y", "z", "refTop", "budget", "maxS", "各弹种穿模列数"))
        for i, st in enumerate(stations):
            counts = [clip_columns(air, k, st) for k in KINDS]
            total_clip += sum(counts)
            print("%-4d %+8.3f %8.3f %+8.3f %8.3f %7.4f %7.2f  %s"
                  % (i, st[0], st[1], st[2], st[3], st[4], st[5],
                     " ".join("%s:%d" % (k, c) for k, c in zip(KINDS, counts))))
        n = 0
        for i in range(len(stations)):
            for j in range(i + 1, len(stations)):
                for ka in KINDS:
                    for kb in KINDS:
                        if overlap(box(ka, stations[i]), box(kb, stations[j])):
                            n += 1
                            if n <= 8:
                                print("  ✗ 挂点 %d(%s) × 挂点 %d(%s) 重叠" % (i, ka, j, kb))
        total_overlap += n
        print("  弹体重叠组合：%d\n" % n)
    print("穿模列合计：%d   弹体重叠合计：%d" % (total_clip, total_overlap))
    print("RESULT: " + ("PASS" if total_clip == 0 and total_overlap == 0 else "FAIL"))
    return 0 if total_clip == 0 and total_overlap == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
