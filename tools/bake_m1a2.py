#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""bake_m1a2.py —— M1A2 Abrams（Blockbench **skinned** glTF）→ 运行时紧凑网格。

与 tools/bake_gltf_assets.py 同一决策：运行时不解析 glTF、不建节点树、不做蒙皮，
只读「按骨骼拆好的部件 + 三角形 + UV + 法线」扁平数组（IcbmMesh 格式）。

## skinned glTF 的关键事实（已用脚本实测，勿再猜）

1. `jointWorld(在带 mesh+skin 的根节点处截断) × inverseBindMatrices` 对全部 45 个关节
   **恒等于单位阵**（最大偏差 3e-8）⇒ `POSITION` 访问器**已经**是关节根（Vehicle）
   空间，**不需要**对顶点套关节矩阵 —— 12 片 `Barrel_Fxx` 管壁的 rotZ 已经烘进 POSITION。
2. 但**必须**加上带 mesh 的根节点自身的变换（`T = [0, 0.5, 0]`）；加上并 ×2 后
   履带底面正好落在 y = 0（约定 y=0 为履带接地）。
3. `JOINTS_0` 的有效槽是 **argmax(WEIGHTS_0)**（本模型全部顶点都是第 1 槽）；
   直接读 `JOINTS_0[0]` 会把所有顶点全判给 Vehicle。
4. `JOINTS_0` 的值是 **skins[0].joints 的下标**，不是节点下标。

## 几何体为空的骨骼也要出部件（tris = 0）

2026-12-05 重新导出的模型把炮管改成了「12 片管壁拼成的圆管」：骨骼层级变成
`Turret → Gun → GunBarrel → Barrel_F00..F11`，其中 **`Gun` 自己没有任何 cube**
（`CubeListBuilder.create()` 空骨骼），几何体全在 `GunBarrel`（炮口内膛塞）与
12 片 `Barrel_Fxx` 上。

若照旧「无三角形就跳过」，`Gun` 部件会从 mesh JSON 里消失，渲染器拿不到火炮
俯仰 / 后座要用的枢轴，火炮会整体不画。因此这里对**所有**关节都出部件：
没有几何体的写 `tris = 0 / data = []`，只携带 `pivot`（运行时零三角形不产生
任何像素，包围盒退化为空，渲染器只读 pivot）。

## 比例

模型 1 Blockbench 单位 = 0.125 m（16 单位 = 2 m），而 glTF 数值 = 单位 / 16，
因此 **glTF 坐标 ×2 = 方块**（1 单位 = 1 m）。

用法：
    python tools/bake_m1a2.py
    python tools/bake_m1a2.py --preview
"""

import argparse
import json
import os
import sys

TOOLS = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(TOOLS)
sys.path.insert(0, TOOLS)

from artifact_paths import artifact_dir  # noqa: E402
from bake_gltf_assets import (  # noqa: E402
    load_gltf, read_accessor, node_matrix, mat_mul, apply, apply3, norm,
    copy_texture, render_preview, flatten, _tri_area_q,
)

ASSET = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles")
ENTITY = os.path.join(ASSET, "entity")
TEX = os.path.join(ASSET, "textures/entity")
SRC = os.path.join(ROOT, "src/main/resources/assets/M1A2-Abrams/M1A2_Abrams.gltf")

# glTF 坐标 → 方块（1 Blockbench 单位 = 0.125 m）
SCALE = 2.0
AXIS_X = [1.0, 0.0, 0.0]
AXIS_Y = [0.0, 1.0, 0.0]
# 绕 +X 自转的部件：轮组 / 主动轮 / 诱导轮 / 舱盖 / 火炮（含 GunBarrel 与 12 片 Barrel_F 管壁，
# 它们都随火炮俯仰绕炮耳 +X 转）
X_AXIS_PREFIXES = ("Wheel_", "Sprocket_", "Idler_", "Hatch_", "Gun", "Barrel_")


def find_mesh_node(g):
    """带 mesh（+skin）的节点下标。"""
    for i, n in enumerate(g["nodes"]):
        if "mesh" in n:
            return i
    raise RuntimeError("glTF 中没有带 mesh 的节点")


def parent_map(g):
    parent = {}
    for i, n in enumerate(g["nodes"]):
        for c in n.get("children", []):
            parent[c] = i
    return parent


def chain_matrix(g, parent, idx, stop):
    """自 idx 起向上累加节点矩阵，**不含** stop 节点（stop 为带 mesh 的根）。"""
    m = node_matrix(g["nodes"][idx])
    while idx in parent and parent[idx] != stop:
        idx = parent[idx]
        m = mat_mul(node_matrix(g["nodes"][idx]), m)
    return m


def joint_pivot(g, parent, node_idx, mesh_node):
    """关节枢轴（方块）：关节链平移（不含 mesh 根）先套 mesh 根节点变换，再 × SCALE。

    几何用的是 `apply(mesh_offset, POSITION)`，枢轴必须落在同一空间，
    否则会整体少一个 mesh 根的平移（本模型为 y += 0.5 ⇒ ×2 后 1.0 格）。
    """
    m = chain_matrix(g, parent, node_idx, mesh_node)
    w = apply(node_matrix(g["nodes"][mesh_node]), (m[0][3], m[1][3], m[2][3]))
    return [round(w[0] * SCALE, 4), round(w[1] * SCALE, 4), round(w[2] * SCALE, 4)]


def walk_skinned(g, bins):
    """读唯一 primitive，按关节分组输出 {关节名: [((p,uv,n) ×3) 三角形]}。"""
    mesh_node = find_mesh_node(g)
    mesh_offset = node_matrix(g["nodes"][mesh_node])
    skin = g["skins"][0]
    joints = skin["joints"]
    prim = g["meshes"][g["nodes"][mesh_node]["mesh"]]["primitives"][0]
    if prim.get("mode", 4) != 4:
        raise RuntimeError("仅支持三角形图元")
    attrs = prim["attributes"]
    pos = read_accessor(g, bins, attrs["POSITION"])
    nrm = read_accessor(g, bins, attrs["NORMAL"]) if "NORMAL" in attrs else None
    uv = read_accessor(g, bins, attrs["TEXCOORD_0"]) if "TEXCOORD_0" in attrs else None
    jn = read_accessor(g, bins, attrs["JOINTS_0"])
    wt = read_accessor(g, bins, attrs["WEIGHTS_0"])
    idxs = ([int(i[0]) for i in read_accessor(g, bins, prim["indices"])]
            if "indices" in prim else list(range(len(pos))))

    groups = {}
    for k in range(0, len(idxs) - 2, 3):
        tri = []
        names = []
        for vi in idxs[k:k + 3]:
            slot = max(range(len(wt[vi])), key=lambda i: wt[vi][i])
            node = joints[int(jn[vi][slot])]
            names.append(g["nodes"][node]["name"])
            # POSITION 已在关节根空间（jointWorld×IBM = I），只需套 mesh 根节点变换
            w = apply(mesh_offset, pos[vi])
            p = (w[0] * SCALE, w[1] * SCALE, w[2] * SCALE)
            u = uv[vi] if uv else (0.0, 0.0)
            n = norm(apply3(mesh_offset, nrm[vi])) if nrm else None
            tri.append((p, u, n))
        # Blockbench 的 cube 不会跨骨骼；万一跨了，按首顶点归属（保守且确定）
        key = names[0]
        if nrm is None:
            p0, p1, p2 = tri[0][0], tri[1][0], tri[2][0]
            gn = norm(((p1[1] - p0[1]) * (p2[2] - p0[2]) - (p1[2] - p0[2]) * (p2[1] - p0[1]),
                       (p1[2] - p0[2]) * (p2[0] - p0[0]) - (p1[0] - p0[0]) * (p2[2] - p0[2]),
                       (p1[0] - p0[0]) * (p2[1] - p0[1]) - (p1[1] - p0[1]) * (p2[0] - p0[0])))
            tri = [(v[0], v[1], gn) for v in tri]
        groups.setdefault(key, []).append(tuple(tri))
    return groups, mesh_node


def part_axis(name):
    if name.startswith(X_AXIS_PREFIXES):
        return AXIS_X
    if name == "Turret":
        return AXIS_Y
    return None


def bake(preview=False):
    g, bins = load_gltf(SRC)
    parent = parent_map(g)
    groups, mesh_node = walk_skinned(g, bins)

    skin = g["skins"][0]
    # 部件顺序 = skin.joints 顺序（稳定、与模型一致）。
    # 几何体为空的关节（Gun / Vehicle）也要出部件：只带 pivot、tris=0，
    # 否则渲染器拿不到火炮俯仰与后座的枢轴（详见模块 docstring）。
    ordered = [g["nodes"][j]["name"] for j in skin["joints"]]

    parts = []
    total = 0
    degenerate = 0
    empty = 0
    all_tris = []
    for name in ordered:
        tris = groups.get(name) or []
        before = len(tris)
        tris = [t for t in tris if _tri_area_q(t) > 1e-6]
        degenerate += before - len(tris)
        node_idx = next(i for i, n in enumerate(g["nodes"]) if n.get("name") == name)
        part = {
            "name": name,
            "pivot": joint_pivot(g, parent, node_idx, mesh_node),
            "tris": len(tris),
            "data": flatten(tris),
        }
        axis = part_axis(name)
        if axis is not None:
            part["axis"] = axis
        parts.append(part)
        total += len(tris)
        all_tris.extend(tris)
        if not tris:
            empty += 1

    xs = [p[0] for t in all_tris for p, _, _ in t]
    ys = [p[1] for t in all_tris for p, _, _ in t]
    zs = [p[2] for t in all_tris for p, _, _ in t]

    tw, th = copy_texture(g, bins, os.path.join(TEX, "m1a2.png"))

    doc = {
        "comment": "M1A2 Abrams; Y-up / front -Z / unit=block (1 Blockbench unit = 0.125 m); "
                   "skinned glTF baked by tools/bake_m1a2.py",
        "texW": tw, "texH": th,
        "parts": parts,
    }
    out = os.path.join(ENTITY, "m1a2_mesh.json")
    os.makedirs(ENTITY, exist_ok=True)
    with open(out, "w", encoding="utf-8") as f:
        json.dump(doc, f, separators=(",", ":"))

    print("[m1a2] 部件 %d（其中空几何 %d）/ 三角形 %d（退化面剔除 %d）| 纹理 %d×%d"
          % (len(parts), empty, total, degenerate, tw, th))
    print("[m1a2] bbox x[%.4f, %.4f] y[%.4f, %.4f] z[%.4f, %.4f]"
          % (min(xs), max(xs), min(ys), max(ys), min(zs), max(zs)))
    for p in parts:
        print("        %-16s tris=%-5d pivot=%s%s"
              % (p["name"], p["tris"], p["pivot"],
                 (" axis=%s" % p["axis"]) if "axis" in p else ""))
    print("[m1a2] -> %s (%d KB)" % (os.path.relpath(out, ROOT), os.path.getsize(out) // 1024))

    if preview:
        pv = artifact_dir("previews", "m1a2")
        render_preview(all_tris, os.path.join(pv, "m1a2.png"))
        render_preview(all_tris, os.path.join(pv, "m1a2_side.png"), yaw_deg=90.0, pitch_deg=0.0)
        render_preview(all_tris, os.path.join(pv, "m1a2_top.png"), yaw_deg=0.0, pitch_deg=80.0)
        print("[m1a2] preview -> %s" % os.path.relpath(pv, ROOT))
    return doc


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--preview", action="store_true")
    args = ap.parse_args()
    bake(args.preview)


if __name__ == "__main__":
    main()
