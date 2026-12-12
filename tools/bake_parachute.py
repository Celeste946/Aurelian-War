#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""bake_parachute.py —— GeckoLib geo.json → 运行时网格（entity/parachute_mesh.json）。

为什么补这个脚本：降落伞网格此前是一次性烘焙的，改 bbmodel 后无法复现。
本脚本与 `bake_aircraft.py` / `bake_gltf_assets.py` 使用同一运行时约定：

    空间   Y 向上 / 挂点在原点 / 单位 = 方块（geo 的 1/16 方块换算）
    格式   {"texW","texH","parts":[{"name","pivot","tris","data":[...]}]}
    顶点   每顶点 8 float：x y z u v nx ny nz；每三角形 3 顶点

与 glTF 烘焙的差异：
  * geo 的立方体带逐面 UV（可为负 uv_size），按 Blockbench 的面朝向映射；
  * 骨骼/立方体旋转都在模型空间绕各自 pivot 施加，先立方体、后骨骼（子→父）；
  * 法线取「面轴 + 旋转」而不是叉积 —— 网格绕序是顺时针，叉积会翻面。

用法：
    python tools/bake_parachute.py            # 写入 entity/parachute_mesh.json
    python tools/bake_parachute.py --check    # 只与现有网格比对，不写盘
"""
import argparse
import json
import math
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "src/main/resources/assets/parachute/parachute.geo.json")
ASSET = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles")
OUT = os.path.join(ASSET, "entity/parachute_mesh.json")
PART = "parachute"

FACE_N = {
    "north": (0, 0, -1), "south": (0, 0, 1),
    "east": (1, 0, 0), "west": (-1, 0, 0),
    "up": (0, 1, 0), "down": (0, -1, 0),
}


def rot(p, deg):
    """XYZ 欧拉角（度）；单轴骨骼/立方体足够，顺序与 Blockbench 一致。"""
    x, y, z = p
    rx, ry, rz = (math.radians(a) for a in deg)
    if rx:
        c, s = math.cos(rx), math.sin(rx)
        y, z = y * c - z * s, y * s + z * c
    if ry:
        c, s = math.cos(ry), math.sin(ry)
        x, z = x * c + z * s, -x * s + z * c
    if rz:
        c, s = math.cos(rz), math.sin(rz)
        x, y = x * c - y * s, x * s + y * c
    return (x, y, z)


def face_quad(o, s, f):
    x0, y0, z0 = o
    x1, y1, z1 = o[0] + s[0], o[1] + s[1], o[2] + s[2]
    if f == "north":
        return [(x1, y1, z0), (x0, y1, z0), (x0, y0, z0), (x1, y0, z0)]
    if f == "south":
        return [(x0, y1, z1), (x1, y1, z1), (x1, y0, z1), (x0, y0, z1)]
    if f == "east":
        return [(x1, y1, z1), (x1, y1, z0), (x1, y0, z0), (x1, y0, z1)]
    if f == "west":
        return [(x0, y1, z0), (x0, y1, z1), (x0, y0, z1), (x0, y0, z0)]
    if f == "up":
        return [(x0, y1, z0), (x1, y1, z0), (x1, y1, z1), (x0, y1, z1)]
    return [(x0, y0, z1), (x1, y0, z1), (x1, y0, z0), (x0, y0, z0)]


def load_chain(bones):
    def chain(name):
        out = []
        while name:
            out.append(bones[name])
            name = bones[name].get("parent")
        return out
    return chain


def bake(geo_path):
    geo = json.load(open(geo_path, encoding="utf-8"))["minecraft:geometry"][0]
    desc = geo["description"]
    tw, th = desc["texture_width"], desc["texture_height"]
    bones = {b["name"]: b for b in geo["bones"]}
    chain = load_chain(bones)

    data = []
    tris = 0
    for bone in geo["bones"]:
        for cube in bone.get("cubes", []):
            o, s = cube["origin"], cube["size"]
            cp = cube.get("pivot", [0, 0, 0])
            cr = cube.get("rotation", [0, 0, 0])
            for f in ("north", "south", "east", "west", "up", "down"):
                uv = cube["uv"][f]
                u0, v0 = uv["uv"]
                w, h = uv["uv_size"]
                uvs = [(u0, v0), (u0 + w, v0), (u0 + w, v0 + h), (u0, v0 + h)]
                pts = []
                for p in face_quad(o, s, f):
                    if any(cr):
                        p = rot((p[0] - cp[0], p[1] - cp[1], p[2] - cp[2]), cr)
                        p = (p[0] + cp[0], p[1] + cp[1], p[2] + cp[2])
                    for b in chain(bone["name"]):
                        pv = b.get("pivot", [0, 0, 0])
                        p = rot((p[0] - pv[0], p[1] - pv[1], p[2] - pv[2]),
                                b.get("rotation", [0, 0, 0]))
                        p = (p[0] + pv[0], p[1] + pv[1], p[2] + pv[2])
                    pts.append(p)
                n = FACE_N[f]
                if any(cr):
                    n = rot(n, cr)
                for b in chain(bone["name"]):
                    n = rot(n, b.get("rotation", [0, 0, 0]))
                for idx in ((0, 1, 2), (0, 2, 3)):
                    for i in idx:
                        p = pts[i]
                        data.extend([p[0] / 16.0, p[1] / 16.0, p[2] / 16.0,
                                     uvs[i][0] / tw, uvs[i][1] / th,
                                     n[0], n[1], n[2]])
                    tris += 1

    return {
        "comment": "Parachute (8-gore canopy + suspension lines + steel harness); "
                   "Y-up / attach point at origin / unit=block; baked by tools/bake_parachute.py",
        "texW": tw, "texH": th,
        "parts": [{"name": PART, "pivot": [0.0, 0.0, 0.0], "tris": tris, "data": data}],
    }


def check(mesh, path):
    old = json.load(open(path, encoding="utf-8"))
    op = old["parts"][0]
    print("现有网格：tris=%d tex=%dx%d" % (op["tris"], old["texW"], old["texH"]))
    print("新烘网格：tris=%d tex=%dx%d" % (mesh["parts"][0]["tris"], mesh["texW"], mesh["texH"]))
    oldv = old["parts"][0]["data"]
    newv = mesh["parts"][0]["data"]
    oldset = {tuple(round(oldv[i + j], 3) for j in range(3)) for i in range(0, len(oldv), 8)}
    newset = {tuple(round(newv[i + j], 3) for j in range(3)) for i in range(0, len(newv), 8)}
    inter = len(oldset & newset)
    print("顶点位置集合：old=%d new=%d 交集=%d (%.1f%%)" % (
        len(oldset), len(newset), inter, 100.0 * inter / max(1, len(newset))))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    mesh = bake(SRC)
    if args.check:
        check(mesh, OUT)
        return
    with open(OUT, "w", encoding="utf-8") as f:
        json.dump(mesh, f, separators=(",", ":"))
        f.write("\n")
    print("写出 %s：%d tris，%.1f KB" % (OUT, mesh["parts"][0]["tris"],
                                       os.path.getsize(OUT) / 1024.0))


if __name__ == "__main__":
    main()
