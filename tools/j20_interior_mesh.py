#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 J-20 座舱内饰件（interior）—— 按射线实测的内腔尺寸新建低多边形内饰，
UV 直接落在 j-20_glow.png 的座椅盘 / 仪表面板 / 地板带。

为什么新建而不是重展原网格：j20_mesh.json 的座舱是**连续外壳**（没有独立内饰面），
整体重展会把机身蒙皮一起改掉；新建一组贴合内腔的四边形可控、可回退，且能用独立贴图。

实测依据（tools 里向下射线扫描，模型坐标 y 向上、机头 −z）：
    地板    z −4.34..−3.84  y 1.26  |x|<0.36
    座垫    z −3.82..−3.46  y 1.41  |x|<0.30
    椅背    z −3.46..−3.12  y 1.45..2.02
    面板    z −4.40（朝 +z） y 1.30..1.82  |x|<0.34
    侧台    |x| 0.34..0.40   y 1.46    z −4.20..−3.60

用法：
    python tools/j20_interior_mesh.py            # 写入 build/reports/j20_mesh_interior.json
    python tools/j20_interior_mesh.py --write    # 备份并写回正式 j20_mesh.json（追加 interior 部件）
"""
import argparse
import json
import os
import shutil

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MESH = os.path.join(ROOT, r"src/main/resources/assets/chinas-heavy-duty-steel-vehicles/entity/j20_mesh.json")
TEST = os.path.join(ROOT, "build/reports/j20_mesh_interior.json")

# ---- j-20_glow.png 内容区（1024²，v 向下）----
RECT_SEAT = (300, 838, 452, 988)          # 整张座椅盘
RECT_CUSHION = (300, 900, 452, 988)        # 盘下缘：座垫
RECT_BACK = (300, 838, 452, 946)           # 盘上缘：椅背
RECT_HEAD = (300, 838, 452, 892)           # 盘顶部：头枕
RECT_PANEL = (618, 772, 894, 936)
RECT_FLOOR = (626, 940, 894, 986)
RECT_RAIL = (368, 936, 392, 960)            # 近黑小块（RGB 12,7,3）：舱盖导轨

TEX = 1024.0


def uv(x_px, y_px):
    return (min(0.9995, max(0.0005, x_px / TEX)),
            min(0.9995, max(0.0005, y_px / TEX)))


def quad(p0, p1, p2, p3, rect, ax_u, ax_v, nrm):
    """四点四边形 → 2 个三角形；ax_u/ax_v 指定用哪两个坐标分量做投影。"""
    x0, y0, x1, y1 = rect
    pts = [p0, p1, p2, p3]
    us = [p[ax_u] for p in pts]
    vs = [p[ax_v] for p in pts]
    u0, u1 = min(us), max(us)
    v0, v1 = min(vs), max(vs)
    du = (x1 - x0) / (u1 - u0) if u1 - u0 > 1e-6 else 0.0
    dv = (y1 - y0) / (v1 - v0) if v1 - v0 > 1e-6 else 0.0
    out = []
    for i in (0, 1, 2, 0, 2, 3):
        p = pts[i]
        pu = x0 + (p[ax_u] - u0) * du
        pv = y0 + (p[ax_v] - v0) * dv
        out.append((p[0], p[1], p[2], uv(pu, pv)[0], uv(pu, pv)[1], nrm[0], nrm[1], nrm[2]))
    return out


def build():
    tris = []          # 常规光照部件
    panel = []         # 全亮部件（仪表面板 + 遮光罩）
    # 地板（法线 +y）
    tris += quad((-0.36, 1.268, -4.34), (0.36, 1.268, -4.34),
                 (0.36, 1.268, -3.84), (-0.36, 1.268, -3.84), RECT_FLOOR, 0, 2, (0, 1, 0))
    # 座垫（顶面 +y，前缘略微上翘）
    tris += quad((-0.30, 1.405, -3.82), (0.30, 1.405, -3.82),
                 (0.30, 1.415, -3.46), (-0.30, 1.415, -3.46), RECT_CUSHION, 0, 2, (0, 1, 0))
    # 座垫前立面（朝 −z，给腿部留出视觉厚度）
    tris += quad((-0.30, 1.30, -3.82), (0.30, 1.30, -3.82),
                 (0.30, 1.405, -3.82), (-0.30, 1.405, -3.82), RECT_CUSHION, 0, 1, (0, 0, -1))
    # 椅背（朝 +z，后倾斜面）
    tris += quad((-0.30, 1.415, -3.46), (0.30, 1.415, -3.46),
                 (0.30, 2.02, -3.14), (-0.30, 2.02, -3.14), RECT_BACK, 0, 1, (0, 0, 1))
    # 头枕（椅背上部，朝 +z）
    # ⚠️ 顶端不能高于 1.96 且不能贴到 z=-3.13：座舱盖在那个位置有缺口，
    # 射线测试证明 (±0.20, 2.04, -3.13) 上方没有玻璃 —— 会从外面看见一块棕色。
    tris += quad((-0.20, 1.80, -3.30), (0.20, 1.80, -3.30),
                 (0.20, 1.96, -3.22), (-0.20, 1.96, -3.22), RECT_HEAD, 0, 1, (0, 0, 1))
    # 仪表面板（朝 +z）
    panel += quad((-0.34, 1.30, -4.40), (0.34, 1.30, -4.40),
                 (0.34, 1.82, -4.40), (-0.34, 1.82, -4.40), RECT_PANEL, 0, 1, (0, 0, 1))
    # 面板上沿遮光罩（朝 +y 的窄条）
    panel += quad((-0.34, 1.82, -4.44), (0.34, 1.82, -4.44),
                 (0.34, 1.82, -4.36), (-0.34, 1.82, -4.36), RECT_PANEL, 0, 2, (0, 1, 0))
    # 舱盖导轨：封住座舱盖中线的通缝（实测 x ±0.03、z −4.16..−3.2 没有玻璃）。
    # 不封的话从外面俯视能透过缝看到棕色座椅，表现为舱盖上一条棕色细线。
    tris += quad((-0.10, 2.10, -4.26), (0.10, 2.10, -4.26),
                 (0.10, 2.10, -3.05), (-0.10, 2.10, -3.05), RECT_RAIL, 0, 2, (0, 1, 0))
    # 左右侧台（朝 +y）
    for sx in (-1.0, 1.0):
        tris += quad((sx * 0.34, 1.46, -4.20), (sx * 0.40, 1.46, -4.20),
                     (sx * 0.40, 1.46, -3.60), (sx * 0.34, 1.46, -3.60),
                     RECT_PANEL, 2, 0, (0, 1, 0))
    def pack(name, tri_list):
        data = []
        for t in tri_list:
            data.extend(round(float(v), 6) for v in t)
        return {"name": name, "pivot": [0.0, 0.0, 0.0], "axis": [0.0, 1.0, 0.0],
                "tris": len(tri_list) // 3, "data": data}

    # 面板单独一个 part：按「全亮」绘制（MFD 自发光），座椅/地板/侧台不发光
    return [pack("interior", tris), pack("interiorPanel", panel)]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--write", action="store_true")
    args = ap.parse_args()

    doc = json.load(open(MESH, encoding="utf-8"))
    doc["parts"] = [p for p in doc["parts"] if p["name"] not in ("interior", "interiorPanel")]
    parts = build()
    doc["parts"].extend(parts)
    print("内饰件：" + " / ".join("%s %d tris" % (p["name"], p["tris"]) for p in parts))

    target = MESH if args.write else TEST
    if args.write:
        bak = os.path.join(ROOT, ".workbuddy", "backups", "j20_mesh.json.bak")
        os.makedirs(os.path.dirname(bak), exist_ok=True)
        if not os.path.exists(bak):
            shutil.copy2(MESH, bak)
            print("备份 →", bak)
    json.dump(doc, open(target, "w", encoding="utf-8"), separators=(",", ":"))
    print("写入 →", target)


if __name__ == "__main__":
    main()
