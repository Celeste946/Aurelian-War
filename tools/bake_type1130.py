#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""bake_type1130.py —— Type 1130 近防炮（11 管 30mm CIWS）glTF → 运行时网格。

源：src/main/resources/assets/type_1130_aa/scene.gltf（Sketchfab, CC-BY-4.0, Lemper_Studio）

输出：
  assets/chinas-heavy-duty-steel-vehicles/entity/type1130_mesh.json
  assets/chinas-heavy-duty-steel-vehicles/textures/entity/type1130.png   (512, 下采样)
  assets/chinas-heavy-duty-steel-vehicles/textures/item/type1130.png     (16×16 图标)

坐标约定与 IcbmMesh 一致：Y 向上、车头 −Z、1 单位 = 1 方块。
源模型炮管朝 +Z，这里绕 Y 转 180° 变成 −Z，同时反转绕序保持外法线。

部件拆分（源模型自带命名节点，正好对应动画层级）：
  stand    底座              静态
  turret   Rotate_Z（炮塔）   绕 Y 回旋
  gun      Rotate_X 的 Z≤1.0  绕 X 俯仰
  barrels  Rotate_X 的 Z>1.0  随 gun 俯仰 + 绕炮管轴自转（加特林）
  radar    雷达               绕自身 Y 连续扫掠
  antenna  天线               随 turret

依赖 Pillow（仅用于纹理下采样与图标）。
"""
import json
import math
import os
import sys

from PIL import Image

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from bake_gltf_assets import load_gltf, walk_meshes

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "src/main/resources/assets/type_1130_aa/scene.gltf")
OUT = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles")

# 落地偏移在拿到烘焙后几何后动态计算（源模型各节点带平移矩阵，硬编码会错）
# Rotate_X 里 Z>1.0 的部分是 11 管炮束（0.22 直径圆柱），其余是炮架/供弹机
BARREL_SPLIT_Z = 1.0


def part_of(path):
    """节点路径 → 部件名。"""
    for name in path:
        if name.startswith("Stand"):
            return "stand"
        if name.startswith("Rotate_Z"):
            return "turret"
        if name.startswith("Rotate_X"):
            return "gun"          # 后面按 Z 再拆 barrels
        if name.startswith("radar"):
            return "radar"
        if name.startswith("Antena"):
            return "antenna"
    return None


def main():
    g, bins = load_gltf(SRC)
    g["_bins"] = bins
    groups = walk_meshes(g, part_of)

    # --- 绕 Y 转 180°：车头朝 −Z ---
    def xform(tri):
        out = []
        for (p, u, n) in tri:
            out.append(((-p[0], p[1], -p[2]), u, (-n[0], n[1], -n[2])))
        # 绕 Y 转 180° 是**真旋转**（行列式 +1），绕序不需要反转
        return out

    parts = {}
    for name, tris in groups.items():
        parts[name] = [xform(t) for t in tris]

    # --- 落地：整体平移，使最低点落在 y=0 ---
    min_y = min(v[0][1] for tris in parts.values() for tri in tris for v in tri)
    for name in list(parts):
        parts[name] = [[((v[0][0], v[0][1] - min_y, v[0][2]), v[1], v[2]) for v in tri]
                       for tri in parts[name]]

    # --- 把 Rotate_X 拆成 gun（炮架）+ barrels（11 管束）---
    gun, barrels = [], []
    for tri in parts.pop("gun", []):
        zavg = sum(v[0][2] for v in tri) / 3.0
        (barrels if zavg < -BARREL_SPLIT_Z else gun).append(tri)
    parts["gun"] = gun
    parts["barrels"] = barrels

    # --- 枢轴：**从烘焙后的几何反推**（节点矩阵已叠加，不能用原始坐标）---
    def bbox(tris):
        xs = [v[0][0] for tri in tris for v in tri]
        ys = [v[0][1] for tri in tris for v in tri]
        zs = [v[0][2] for tri in tris for v in tri]
        return min(xs), max(xs), min(ys), max(ys), min(zs), max(zs)

    tb = bbox(parts["turret"])
    bb = bbox(parts["barrels"])
    rb = bbox(parts["radar"])
    # 炮塔竖轴：过炮塔包围盒的水平中心
    PIV_TURRET = [round((tb[0] + tb[1]) / 2, 4), 0.0, round((tb[4] + tb[5]) / 2, 4)]
    # 炮耳：炮管束轴线的水平中心 + 炮管束尾端（炮架与炮管的接点）
    PIV_GUN = [round((bb[0] + bb[1]) / 2, 4), round((bb[2] + bb[3]) / 2, 4), round(bb[5], 4)]
    # 雷达：绕自身竖轴原地转
    PIV_RADAR = [round((rb[0] + rb[1]) / 2, 4), 0.0, round((rb[4] + rb[5]) / 2, 4)]
    PIVOTS = {
        "stand": [0.0, 0.0, 0.0],
        "turret": PIV_TURRET,
        "gun": PIV_GUN,
        "barrels": PIV_GUN,
        "radar": PIV_RADAR,
        "antenna": [0.0, 0.0, 0.0],
    }
    print(f"  落地偏移 {-min_y:+.3f}；炮塔轴 {PIV_TURRET}；炮耳/炮管轴 {PIV_GUN}；雷达轴 {PIV_RADAR}")

    # --- 纹理：4096 源图下采样到 512（2.4 格宽的物件，512 已经很奢侈）---
    tex_src = os.path.join(os.path.dirname(SRC), "textures/Tex_1130_baseColor.png")
    img = Image.open(tex_src).convert("RGBA")
    uw, uh = img.size
    tex_dst = os.path.join(OUT, "textures/entity/type1130.png")
    os.makedirs(os.path.dirname(tex_dst), exist_ok=True)
    # 源贴图是中性灰涂装，整体偏暗；提亮 + 提对比，避免实体光照 0.4 下限把暗面压成黑块
    from PIL import ImageEnhance
    img = ImageEnhance.Brightness(img).enhance(1.18)
    img = ImageEnhance.Contrast(img).enhance(1.08)
    # **纯黑区填充**：底座与部分炮管束的 UV 落在源贴图的纯黑背景上（median=0），
    # 进游戏会变成「像丢贴图」的死黑。填成暗枪灰并加一点噪声，保留一点金属质感。
    px = img.load()
    for y in range(img.size[1]):
        for x in range(img.size[0]):
            r, g, b, a = px[x, y]
            if max(r, g, b) <= 10:
                n = ((x * 73856093) ^ (y * 19349663)) & 7
                px[x, y] = (72 + n, 76 + n, 81 + n, 255)
    img.resize((512, 512), Image.LANCZOS).save(tex_dst, optimize=True)

    # --- 输出网格 ---
    doc = {
        "comment": "Type 1130 CIWS; Y-up / front -Z / unit=block; baked by tools/bake_type1130.py",
        "texW": 512,
        "texH": 512,
        "parts": [],
    }
    total = 0
    order = ["stand", "turret", "gun", "barrels", "radar", "antenna"]
    for name in order:
        tris = parts.get(name, [])
        data = []
        for tri in tris:
            for (p, u, n) in tri:
                data.extend((round(p[0], 4), round(p[1], 4), round(p[2], 4),
                             round(u[0], 6), round(u[1], 6),
                             round(n[0], 4), round(n[1], 4), round(n[2], 4)))
        doc["parts"].append({"name": name, "pivot": PIVOTS[name],
                             "tris": len(tris), "data": data})
        total += len(tris)
        print(f"  {name:8s} tris={len(tris):5d} pivot={PIVOTS[name]}")

    mesh_dst = os.path.join(OUT, "entity/type1130_mesh.json")
    os.makedirs(os.path.dirname(mesh_dst), exist_ok=True)
    with open(mesh_dst, "w", encoding="utf-8") as f:
        json.dump(doc, f, separators=(",", ":"))
    print(f"网格 {mesh_dst}  三角形 {total}  纹理源 {uw}×{uh} → 512")

    # --- 16×16 物品图标：用同一套光栅器把模型渲染成 96×96 再降采样 ---
    import importlib.util
    spec = importlib.util.spec_from_file_location(
        "rmp", os.path.join(os.path.dirname(os.path.abspath(__file__)),
                            "render_model_preview.py"))
    rmp = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(rmp)
    tex_tw, tex_th, tex_px = rmp.read_png(tex_dst)
    tmp_icon = os.path.join(OUT, "_type1130_icon_tmp.png")
    os.makedirs(OUT, exist_ok=True)
    rmp.render_game({p["name"]: p for p in doc["parts"]}, tex_tw, tex_th, tex_px,
                    tmp_icon, size=(96, 96), yaw_deg=34.0, pitch_deg=16.0, fov_deg=36.0)
    icon_dst = os.path.join(OUT, "textures/item/type1130.png")
    os.makedirs(os.path.dirname(icon_dst), exist_ok=True)
    Image.open(tmp_icon).convert("RGBA").resize((16, 16), Image.LANCZOS).save(icon_dst)
    os.remove(tmp_icon)
    print(f"图标 {icon_dst}")


if __name__ == "__main__":
    main()
