#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""bake_pl_missile.py —— PL 系列空空导弹（PL-10 / PL-11 / PL-12 / PL-15）烘焙。

源资产：`src/main/resources/assets/pl{10,11,12,15}/pl*.json` + 同名 png，
是 Blockbench 风格的 **cube 导出**（`groups` 层级 + `cubes[].from/to/rotation/
origin/faces`），坐标单位是「模型单位」（弹长 48~64、直径 4、翼展半径 ≈8.7~9.5），
弹头朝 −Z、挂耳朝 +Y。

输出与 `bake_aircraft.py` / `bake_gltf_assets.py` 完全同一套运行时约定
（客户端 `IcbmMesh` 直接消费）：

    空间   Y 向上 / 弹头 −Z / 单位 = 方块
    格式   {"texW","texH","parts":[{"name","pivot","axis","tris","data":[...]}]}
    顶点   每顶点 8 float：x y z u v nx ny nz；每三角形 3 顶点（绘制时补成 quad）

与航空器烘焙的差别：导弹不需要可动部件，**全部几何并进单个 `body` 部件**
（`AamRenderer` / `J20Renderer.drawWingOrdnance` 都只取 `part("body")`）。

定标：按 `TARGET_LEN` 把弹长缩放到目标方块数（与既有 AIM-9 = 1.80 /
AIM-120 = 2.30 同量级，避免挂点与发射包线失衡），缩放后把 z 方向包围盒中心
对齐原点（挂点表里的 y/z 语义是「弹体几何中心」），x/y 保持弹轴在原点。

UV：源 `faces` 的 4 个数是 [u1, v1, u2, v2] 像素坐标（v 自贴图顶部向下），
纵向面（up/east/west）的 v 随 +z 递增（已由 nose 段 v 递减方向验证）。

用法：
    python tools/bake_pl_missile.py                 # 烘焙全部四型
    python tools/bake_pl_missile.py --only pl10     # 只烘焙一型
"""

import argparse
import json
import math
import os
import shutil

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
ASSETS = os.path.join(ROOT, "src", "main", "resources", "assets")
MODID = "chinas-heavy-duty-steel-vehicles"
OUT_ENTITY = os.path.join(ASSETS, MODID, "entity")
OUT_TEX = os.path.join(ASSETS, MODID, "textures", "entity")

MODELS = ["pl10", "pl11", "pl12", "pl15"]

# 目标弹长（方块）。SRAM 挂架沿用 AIM-9 的 1.80；中距弹按真实弹长比例略分档，
# 都落在 AIM-120（2.30）附近，翼下挂点的前后余量不变。
TARGET_LEN = {
    "pl10": 1.80,
    "pl11": 2.20,
    "pl12": 2.30,
    "pl15": 2.40,
}


# ---------------------------------------------------------------- 向量工具

def rot_x(v, deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    x, y, z = v
    return (x, y * c - z * s, y * s + z * c)


def rot_y(v, deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    x, y, z = v
    return (x * c + z * s, y, -x * s + z * c)


def rot_z(v, deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    x, y, z = v
    return (x * c - y * s, x * s + y * c, z)


def apply_euler(v, rot, origin=(0.0, 0.0, 0.0)):
    """绕 origin 依次按 X → Y → Z 旋转（源数据每格只绕单轴，顺序无关）。"""
    rx, ry, rz = rot
    p = (v[0] - origin[0], v[1] - origin[1], v[2] - origin[2])
    if abs(rx) > 1.0e-9:
        p = rot_x(p, rx)
    if abs(ry) > 1.0e-9:
        p = rot_y(p, ry)
    if abs(rz) > 1.0e-9:
        p = rot_z(p, rz)
    return (p[0] + origin[0], p[1] + origin[1], p[2] + origin[2])


def sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def cross(a, b):
    return (a[1] * b[2] - a[2] * b[1],
            a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0])


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def norm(v):
    l = math.sqrt(dot(v, v))
    if l < 1.0e-12:
        return (0.0, 1.0, 0.0)
    return (v[0] / l, v[1] / l, v[2] / l)


# ---------------------------------------------------------------- 几何

def face_defs(frm, to):
    """立方体 6 个面：角点顺序 + 外法线（局部空间）。

    UV 角点顺序统一为 [(u1,v1), (u2,v1), (u2,v2), (u1,v2)]：
      up/down  : u ↔ x，v ↔ z
      east/west: u ↔ y，v ↔ z
      north/south: u ↔ x，v ↔ y
    """
    x0, y0, z0 = frm
    x1, y1, z1 = to
    return {
        "up": ([(x0, y1, z0), (x1, y1, z0), (x1, y1, z1), (x0, y1, z1)], (0.0, 1.0, 0.0)),
        "down": ([(x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1)], (0.0, -1.0, 0.0)),
        "east": ([(x1, y0, z0), (x1, y1, z0), (x1, y1, z1), (x1, y0, z1)], (1.0, 0.0, 0.0)),
        "west": ([(x0, y0, z0), (x0, y1, z0), (x0, y1, z1), (x0, y0, z1)], (-1.0, 0.0, 0.0)),
        "north": ([(x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0)], (0.0, 0.0, -1.0)),
        "south": ([(x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1)], (0.0, 0.0, 1.0)),
    }


def build_tris(model):
    """返回 (三角形列表, 贴图尺寸)。三角形 = (p0,p1,p2, n, uv0,uv1,uv2)，坐标未缩放。"""
    groups = {g["name"]: g for g in model["groups"]}

    def chain(name):
        """从最近父节点到根的 (pivot, rotation) 链。"""
        out = []
        g = groups.get(name)
        while g is not None:
            rot = g.get("rotation") or [0.0, 0.0, 0.0]
            if any(abs(v) > 1.0e-9 for v in rot):
                out.append((tuple(g.get("pivot") or (0.0, 0.0, 0.0)), rot))
            parent = g.get("parent")
            g = groups.get(parent) if parent else None
        return out

    tris = []
    for cube in model["cubes"]:
        frm = tuple(float(v) for v in cube["from"])
        to = tuple(float(v) for v in cube["to"])
        rot = [float(v) for v in (cube.get("rotation") or [0.0, 0.0, 0.0])]
        origin = tuple(float(v) for v in (cube.get("origin") or [0.0, 0.0, 0.0]))
        chain_rot = chain(cube.get("group"))

        def xf(p):
            q = apply_euler(p, rot, origin)
            for pivot, grot in chain_rot:
                q = apply_euler(q, grot, pivot)
            return q

        def xf_dir(d):
            q = apply_euler(d, rot, (0.0, 0.0, 0.0))
            for _pivot, grot in chain_rot:
                q = apply_euler(q, grot, (0.0, 0.0, 0.0))
            return q

        for fname, (corners, outward) in face_defs(frm, to).items():
            rect = cube["faces"].get(fname)
            if rect is None:
                continue
            u1, v1, u2, v2 = (float(v) for v in rect)
            uvs = [(u1, v1), (u2, v1), (u2, v2), (u1, v2)]
            pts = [xf(c) for c in corners]
            n = norm(xf_dir(outward))
            # 绕向与外法线一致（逆时针 = 正面朝外）
            if dot(cross(sub(pts[1], pts[0]), sub(pts[2], pts[0])), n) < 0.0:
                pts = [pts[0], pts[3], pts[2], pts[1]]
                uvs = [uvs[0], uvs[3], uvs[2], uvs[1]]
            tris.append((pts[0], pts[1], pts[2], n, uvs[0], uvs[1], uvs[2]))
            tris.append((pts[0], pts[2], pts[3], n, uvs[0], uvs[2], uvs[3]))
    return tris


def bake(name, target_len, out_dir_entity, out_dir_tex):
    src_dir = os.path.join(ASSETS, name)
    with open(os.path.join(src_dir, name + ".json"), encoding="utf-8") as f:
        model = json.load(f)

    tris = build_tris(model)

    # 贴图尺寸（用 PIL 读；缺失时按 256 兜底并告警）
    tex_path = os.path.join(src_dir, name + ".png")
    tex_w = tex_h = 256
    try:
        from PIL import Image
        with Image.open(tex_path) as im:
            tex_w, tex_h = im.size
    except Exception as exc:  # noqa: BLE001
        print("  ⚠ 读不到贴图尺寸（%s），按 256×256 处理" % exc)

    mn = [1e9] * 3
    mx = [-1e9] * 3
    for t in tris:
        for p in t[:3]:
            for k in range(3):
                mn[k] = min(mn[k], p[k])
                mx[k] = max(mx[k], p[k])
    length = mx[2] - mn[2]
    scale = target_len / length
    zc = (mn[2] + mx[2]) * 0.5

    data = []
    for (p0, p1, p2, n, uv0, uv1, uv2) in tris:
        for p, uv in ((p0, uv0), (p1, uv1), (p2, uv2)):
            data.extend((
                round(p[0] * scale, 5),
                round(p[1] * scale, 5),
                round((p[2] - zc) * scale, 5),
                round(uv[0] / tex_w, 5),
                round(uv[1] / tex_h, 5),
                round(n[0], 5),
                round(n[1], 5),
                round(n[2], 5),
            ))

    out = {
        "texW": tex_w,
        "texH": tex_h,
        "parts": [{
            "name": "body",
            "pivot": [0.0, 0.0, 0.0],
            "axis": [0.0, 1.0, 0.0],
            "tris": len(tris),
            "data": data,
        }],
    }
    os.makedirs(out_dir_entity, exist_ok=True)
    os.makedirs(out_dir_tex, exist_ok=True)
    mesh_path = os.path.join(out_dir_entity, name + "_mesh.json")
    with open(mesh_path, "w", encoding="utf-8") as f:
        json.dump(out, f, separators=(",", ":"))
    shutil.copyfile(tex_path, os.path.join(out_dir_tex, name + ".png"))

    half = (mx[2] - mn[2]) * scale * 0.5
    print("%-5s 三角形 %4d | 源长 %.2f → %.3f 方块 | 半径 x %.3f y %.3f | "
          "z ±%.3f | 顶 y %.3f | %s"
          % (name, len(tris), length, target_len,
             max(abs(mn[0]), abs(mx[0])) * scale,
             max(abs(mn[1]), abs(mx[1])) * scale,
             half, mx[1] * scale, os.path.relpath(mesh_path, ROOT)))
    return mesh_path


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", action="append", choices=MODELS)
    args = ap.parse_args()
    names = args.only or MODELS
    for n in names:
        bake(n, TARGET_LEN[n], OUT_ENTITY, OUT_TEX)


if __name__ == "__main__":
    main()
