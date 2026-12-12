#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 座舱内部 UV 重映射 —— 把内壁三角形重新展到 j-20_glow.png 的对应美术区。

依据（向下射线扫描 j20_mesh.json 得到的实测结构，模型坐标 y 向上、机头 −z）：
    z −4.32..−3.86  y≈1.26   座舱地板
    z −4.40..−4.20  y≈1.26..2.08  前端仪表罩（面板在竖直面上，朝 +z）
    z −3.80..−3.44  y≈1.41   座垫
    z −3.42..−3.06  y≈1.90..2.10  椅背/头枕（高出台面）
    |x|≈0.40        y≈1.62   两侧舱沿

映射规则（按三角形质心 + 主法线轴做平面投影，写回 UV）：
    座垫 + 椅背 → 座椅盘 (300,838)-(452,988)
    仪表面板    → 面板区 (618,772)-(894,936)
    地板        → 地板带 (626,940)-(894,986)
    其余内壁    → 不动（保留原蒙皮 UV，避免把外壳也改了）

用法：
    python tools/j20_cockpit_remap.py            # 只出测试网格 build/reports/j20_mesh_remap.json
    python tools/j20_cockpit_remap.py --write     # 备份并写入正式 j20_mesh.json
"""
import argparse
import json
import os
import shutil

import numpy as np

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MESH = os.path.join(ROOT, r"src/main/resources/assets/chinas-heavy-duty-steel-vehicles/entity/j20_mesh.json")
TEST = os.path.join(ROOT, "build/reports/j20_mesh_remap.json")

RECT_SEAT = (300, 838, 452, 988)
RECT_PANEL = (618, 772, 894, 936)
RECT_FLOOR = (626, 940, 894, 986)
TEX = 1024.0


def classify(c, n):
    """返回每个三角形的区域编号：0 不动 / 1 座垫 / 2 椅背 / 3 面板 / 4 地板。"""
    in_tub = (np.abs(c[:, 0]) < 0.46) & (c[:, 2] > -4.60) & (c[:, 2] < -3.02)
    kind = np.zeros(len(c), dtype=int)

    # 座垫：水平朝上、座舱后段、低于椅背高度
    kind[in_tub & (n[:, 1] > 0.45) & (c[:, 1] < 1.62)
         & (c[:, 2] > -3.86) & (c[:, 2] < -3.30)] = 1
    # 椅背：竖直朝前（−z 方向法线朝机头）、高台
    kind[in_tub & (n[:, 2] > 0.35) & (c[:, 1] > 1.55) & (c[:, 2] > -3.50)] = 2
    # 仪表面板：竖直朝后（+z，给飞行员看）、在座舱最前端
    kind[in_tub & (n[:, 2] < -0.30) & (c[:, 2] < -4.12) & (c[:, 1] > 1.20)] = 3
    # 地板：水平朝上、座垫之前、低处
    kind[in_tub & (n[:, 1] > 0.45) & (c[:, 1] < 1.42)
         & (c[:, 2] <= -3.86) & (c[:, 2] > -4.60)] = 4
    return kind


def project_tri(P, kind):
    """按区域把三角形三个顶点投影到目标矩形；返回新 UV（只改非 0 区域）。"""
    out = np.zeros((len(P), 3, 2), dtype=float)
    rects = {1: RECT_SEAT, 2: RECT_SEAT, 3: RECT_PANEL, 4: RECT_FLOOR}
    for t in np.where(kind > 0)[0]:
        x0, y0, x1, y1 = rects[kind[t]]
        v = P[t]
        e1 = v[1] - v[0]
        e2 = v[2] - v[0]
        n = np.cross(e1, e2)
        ln = np.linalg.norm(n)
        n = n / ln if ln > 1e-12 else np.array([0.0, 1.0, 0.0])
        ax = int(np.argmax(np.abs(n)))
        if ax == 1:        # 水平面：x→u, z→v
            a0, a1 = v[:, 0], v[:, 2]
        elif ax == 0:      # 侧面：z→u, y→v
            a0, a1 = v[:, 2], v[:, 1]
        else:              # 前后面：x→u, y→v
            a0, a1 = v[:, 0], v[:, 1]
        p0, p1 = float(a0.min()), float(a0.max())
        q0, q1 = float(a1.min()), float(a1.max())
        su = (x1 - x0) / (p1 - p0) if p1 - p0 > 1e-6 else 0.0
        sv = (y1 - y0) / (q1 - q0) if q1 - q0 > 1e-6 else 0.0
        for i in range(3):
            u = x0 + (a0[i] - p0) * su
            w = y0 + (a1[i] - q0) * sv
            out[t, i, 0] = min(0.9995, max(0.0005, u / TEX))
            out[t, i, 1] = min(0.9995, max(0.0005, w / TEX))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--write", action="store_true", help="写回正式 j20_mesh.json（会先备份）")
    args = ap.parse_args()

    doc = json.load(open(MESH, encoding="utf-8"))
    body = [p for p in doc["parts"] if p["name"] == "body"][0]
    arr = np.array(body["data"], dtype=float).reshape(-1, 8)
    tri = arr.reshape(-1, 3, 8)
    P = tri[:, :, 0:3]
    c = P.mean(axis=1)
    n = tri[:, :, 5:8].mean(axis=1)
    ln = np.linalg.norm(n, axis=1)
    ln[ln < 1e-9] = 1.0
    n = n / ln[:, None]

    kind = classify(c, n)
    names = {0: "不动", 1: "座垫", 2: "椅背", 3: "面板", 4: "地板"}
    print("三角形 %d：" % len(P) + "，".join(
        "%s %d" % (names[k], int((kind == k).sum())) for k in (1, 2, 3, 4)))

    newUV = project_tri(P, kind)
    out = arr.copy().reshape(-1, 3, 8)
    sel = kind > 0
    out[sel, :, 3:5] = newUV[sel]
    body["data"] = [round(float(x), 6) for x in out.reshape(-1)]

    target = MESH if args.write else TEST
    if args.write:
        bak = os.path.join(ROOT, ".workbuddy", "backups", "j20_mesh.json.bak")
        os.makedirs(os.path.dirname(bak), exist_ok=True)
        if not os.path.exists(bak):
            shutil.copy2(MESH, bak)
            print("备份 →", bak)
    os.makedirs(os.path.dirname(target), exist_ok=True)
    json.dump(doc, open(target, "w", encoding="utf-8"), separators=(",", ":"))
    print("写入 →", target)


if __name__ == "__main__":
    main()
