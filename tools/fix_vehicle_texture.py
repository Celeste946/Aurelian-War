#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""fix_vehicle_texture.py v5 —— sapsan 车体贴图完整修复（2026-10-18 定稿）。

v5 关键修正（针对游戏内「暗面成片发黑 = 错乱」）：
  * MC 实体光照对朝下/背光面给 0.4 系数（minecraft_mix_light 下限）。v4 的迷彩
    基色 (64,80,64) 在 0.4 下塌成 (26,32,26) 近黑 —— 下倾装甲裙板因此成片变黑，
    远看像「纹理丢失/错乱」。
  * v5 把色阶 LUT 的中低段整体抬升（基色 → ≈(119,139,119)）：顶面 1.0 亮军绿、
    侧面 0.5 ≈(60,70,60)、朝下面 0.4 ≈(48,56,48)，暗面仍保留迷彩细节。
  * 轮胎 (48,50,53)±7 与玻璃 (56,62,74) 改为 **LUT 之后**上色，保住深色语义；
    分类检测仍在 LUT 前用源色完成。

对源贴图 + 烘焙网格的定量分析结论（v3 复盘）：
  * 源图 512²、16 px/方块、全不透明、单材质（glTF 1 image / 1 material / MASK）。
  * UV 采样区 101,568 texel，其中 17,986 个纯黑（max RGB < 30）。连通分量 +
    3D 包围盒分析证明：**16,320 个是 10 只车轮的黑色轮胎纹理**（48 面/轮，
    |x|≥0.81 且 y≤0.91），**只有 1,666 个是真·贴图缺失**（车头保险杠/前围，
    z −4.84..−3.85）。两类区域在纹理空间零重叠。
  * 源图对比度塌陷：被采样 texel 亮度 p25..p99 全部挤在 65~69，必须色阶拉伸。

管线（全部确定性、可离线重跑，已接入 bake_gltf_assets.py）：
  1. UV 掩膜；2. 黑面连通分量 → 轮胎/缺失分类；3. 浅棕 → 军卡其；
  4. 缺失区 BFS 内绘；5. 色阶 LUT（v5 抬升版）；6. 轮胎橡胶色；7. 玻璃深色；
  8. 输出 512 原生（游戏端 nearest / 无 mipmap）。

用法：
    python tools/fix_vehicle_texture.py \
        --src .../sapsan.png --mesh .../sapsan_mesh.json --out .../sapsan_fixed.png
"""

import argparse
import json
import math
import os
import sys
from collections import defaultdict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from upscale_texture import read_png, write_png  # noqa: E402


def clamp(v, lo=0, hi=255):
    return lo if v < lo else (hi if v > hi else int(v + 0.5))


# ---------------------------------------------------------------- UV 掩膜

def _inside(u, v, tri):
    (ax, ay), (bx, by), (cx, cy) = tri
    d1 = (bx - ax) * (v - ay) - (by - ay) * (u - ax)
    d2 = (cx - bx) * (v - by) - (cy - by) * (u - bx)
    d3 = (ax - cx) * (v - cy) - (ay - cy) * (u - cx)
    has_neg = d1 < 0 or d2 < 0 or d3 < 0
    has_pos = d1 > 0 or d2 > 0 or d3 > 0
    return not (has_neg and has_pos)


def used_mask(w, h, mesh_path):
    """光栅化网格全部三角形 UV → 掩膜（True = 被 FaceData 采样）。"""
    doc = json.load(open(mesh_path, encoding="utf-8"))
    mask = [False] * (w * h)
    for part in doc.get("parts", []):
        a = part["data"]
        for t in range(part["tris"]):
            o = t * 24
            tri = ((a[o + 3], a[o + 4]), (a[o + 11], a[o + 12]), (a[o + 19], a[o + 20]))
            xs = [p[0] * w for p in tri]
            ys = [p[1] * h for p in tri]
            x0 = max(0, int(math.floor(min(xs))))
            x1 = min(w - 1, int(math.ceil(max(xs))))
            y0 = max(0, int(math.floor(min(ys))))
            y1 = min(h - 1, int(math.ceil(max(ys))))
            for yy in range(y0, y1 + 1):
                for xx in range(x0, x1 + 1):
                    if _inside((xx + 0.5) / w, (yy + 0.5) / h, tri):
                        mask[yy * w + xx] = True
    return mask


def _raster_uv_tri(tri, w, h, tgt):
    xs = [p[0] * w for p in tri]
    ys = [p[1] * h for p in tri]
    for yy in range(max(0, int(min(ys))), min(h - 1, int(max(ys))) + 1):
        for xx in range(max(0, int(min(xs))), min(w - 1, int(max(xs))) + 1):
            if _inside((xx + 0.5) / w, (yy + 0.5) / h, tri):
                tgt[yy * w + xx] = True


# ------------------------------------------------ 黑面分量 → 轮胎/缺失分类

def is_black(px, i):
    return max(px[i * 4], px[i * 4 + 1], px[i * 4 + 2]) < 30


def classify_black(w, h, px, mask, mesh_path):
    """返回 (tire_texel, hole_texel) 两个布尔掩膜。

    黑面（≥2 个顶点 UV 落在被采样的纯黑 texel 上）按共享顶点做连通分量，
    再用 3D 包围盒判定：轮胎分量 = max_y ≤ 0.95 且 max|x| ≥ 0.78
    （实测 10 轮全部满足，车头缺失区 y≥0.89 且 |x|≤0.94 全部被 max_y 排除）。
    """
    doc = json.load(open(mesh_path, encoding="utf-8"))
    faces, vmap = [], {}

    def vid(p):
        k = (round(p[0], 3), round(p[1], 3), round(p[2], 3))
        if k not in vmap:
            vmap[k] = len(vmap)
        return vmap[k]

    for part in doc.get("parts", []):
        a = part["data"]
        for t in range(part["tris"]):
            o = t * 24
            vs = [(a[o + vi * 8], a[o + vi * 8 + 1], a[o + vi * 8 + 2],
                   a[o + vi * 8 + 3], a[o + vi * 8 + 4]) for vi in range(3)]
            nb = 0
            for v in vs:
                x = min(w - 1, max(0, int(v[3] * w)))
                y = min(h - 1, max(0, int(v[4] * h)))
                if mask[y * w + x] and is_black(px, y * w + x):
                    nb += 1
            if nb >= 2:
                faces.append(([vid(v[:3]) for v in vs], vs))

    vert_faces = defaultdict(list)
    for fi, (ids, _) in enumerate(faces):
        for v in set(ids):
            vert_faces[v].append(fi)
    comp = [-1] * len(faces)
    cid = 0
    for fi in range(len(faces)):
        if comp[fi] != -1:
            continue
        stack = [fi]
        comp[fi] = cid
        while stack:
            f = stack.pop()
            for v in set(faces[f][0]):
                for g in vert_faces[v]:
                    if comp[g] == -1:
                        comp[g] = cid
                        stack.append(g)
        cid += 1

    tire_comp = set()
    comp_pts = defaultdict(list)
    for fi, (ids, vs) in enumerate(faces):
        comp_pts[comp[fi]].extend(v[:3] for v in vs)
    for c, pts in comp_pts.items():
        max_y = max(p[1] for p in pts)
        max_ax = max(abs(p[0]) for p in pts)
        if max_y <= 0.95 and max_ax >= 0.78:
            tire_comp.add(c)

    cov_tire = [False] * (w * h)
    cov_hole = [False] * (w * h)
    for fi, (_, vs) in enumerate(faces):
        tri = ((vs[0][3], vs[0][4]), (vs[1][3], vs[1][4]), (vs[2][3], vs[2][4]))
        _raster_uv_tri(tri, w, h, cov_tire if comp[fi] in tire_comp else cov_hole)

    tire = [False] * (w * h)
    hole = [False] * (w * h)
    for i in range(w * h):
        if mask[i] and is_black(px, i):
            if cov_tire[i] and not cov_hole[i]:
                tire[i] = True
            else:
                hole[i] = True
    return tire, hole


# ---------------------------------------------------------------- 区域修复

def _hash_noise(i, amp):
    """确定性逐 texel 噪声（同输入同输出，跨机器一致）。"""
    return (((i * 2654435761) & 0xFF) - 128) * amp // 128


def paint_tires(w, h, px, tire):
    """轮胎 → 深橡胶 + 细噪声（在 LUT 之后调用，保持深色语义，不随提亮变浅）。"""
    n = 0
    for i in range(w * h):
        if not tire[i]:
            continue
        d = _hash_noise(i, 7)
        px[i * 4] = clamp(48 + d)
        px[i * 4 + 1] = clamp(50 + d)
        px[i * 4 + 2] = clamp(53 + d)
        px[i * 4 + 3] = 255
        n += 1
    return n


def find_glass(w, h, px, mask):
    """检测中性灰 texel（窗玻璃/舱盖）。需在 LUT 前用源色判定，返回索引。"""
    idx = []
    for i in range(w * h):
        if not mask[i]:
            continue
        r, g, b = px[i * 4], px[i * 4 + 1], px[i * 4 + 2]
        mx, mn = max(r, g, b), min(r, g, b)
        if 56 <= mx <= 80 and mx - mn < 14:
            idx.append(i)
    return idx


def paint_glass(w, h, px, idx):
    """深玻璃蓝灰（在 LUT 之后调用，前脸 0.74 系数下仍读作暗玻璃）。"""
    for i in idx:
        px[i * 4], px[i * 4 + 1], px[i * 4 + 2], px[i * 4 + 3] = 56, 62, 74, 255
    return len(idx)


def recolor_tan(w, h, px, mask):
    """浅棕迷彩 → 军卡其：保留为浅色迷彩色块，远看不再像破洞。"""
    n = 0
    for i in range(w * h):
        if not mask[i]:
            continue
        r, g, b = px[i * 4], px[i * 4 + 1], px[i * 4 + 2]
        if (r > 145 and g > 125 and b > 95 and (r - b) > 25
                and (max(r, g, b) - min(r, g, b)) < 70):
            px[i * 4] = clamp(r * 0.18 + 108 * 0.82)
            px[i * 4 + 1] = clamp(g * 0.18 + 112 * 0.82)
            px[i * 4 + 2] = clamp(b * 0.18 + 86 * 0.82)
            n += 1
    return n


def inpaint_holes(w, h, px, hole):
    """BFS 波前内绘：缺失区取 8 邻域均值 + 细噪声，迷彩自然流入。"""
    bad = set(i for i in range(w * h) if hole[i])
    if not bad:
        return 0
    total = len(bad)
    OFFS = [(-1, 0), (1, 0), (0, -1), (0, 1), (-1, -1), (1, -1), (-1, 1), (1, 1)]
    guard = 0
    while bad and guard < 512:
        guard += 1
        layer = []
        for i in bad:
            x, y = i % w, i // w
            rs = gs = bs = cnt = 0
            for dx, dy in OFFS:
                nx, ny = x + dx, y + dy
                if 0 <= nx < w and 0 <= ny < h:
                    j = ny * w + nx
                    if j not in bad:
                        rs += px[j * 4]
                        gs += px[j * 4 + 1]
                        bs += px[j * 4 + 2]
                        cnt += 1
            if cnt:
                d = _hash_noise(i, 5)
                layer.append((i, clamp(rs / cnt + d), clamp(gs / cnt + d), clamp(bs / cnt + d)))
        if not layer:
            break
        for i, r, g, b in layer:
            px[i * 4] = r
            px[i * 4 + 1] = g
            px[i * 4 + 2] = b
            px[i * 4 + 3] = 255
            bad.discard(i)
    for i in bad:  # 兜底：孤岛用军绿均值
        px[i * 4], px[i * 4 + 1], px[i * 4 + 2], px[i * 4 + 3] = 82, 96, 76, 255
    return total


# ---------------------------------------------------------------- 色阶 LUT

# v5 锚点（相对 v4 整体抬升中低亮度）：游戏内实体光照对朝下/背光面只给 0.4 系数，
# v4 的迷彩基色 (64,80,64) 在该系数下塌成 (26,32,26) 近黑，被误认为「纹理丢失」。
# 抬升后基色 ≈(119,139,119)：顶面 1.0 亮军绿、侧面 0.5 ≈(60,70,60)、朝下面 0.4
# ≈(48,56,48)，暗面仍可读出迷彩细节。高光保留（车灯 240/尾灯橙）。
_LUT_ANCHORS = [(0, 4), (16, 30), (40, 72), (55, 105), (70, 128), (90, 150),
                (110, 168), (140, 188), (170, 204), (200, 220), (235, 240), (255, 250)]


def _build_lut():
    lut = [0] * 256
    for (x0, y0), (x1, y1) in zip(_LUT_ANCHORS, _LUT_ANCHORS[1:]):
        for x in range(x0, x1 + 1):
            t = (x - x0) / max(1, x1 - x0)
            lut[x] = clamp(y0 + (y1 - y0) * t)
    return lut


_LUT = _build_lut()


def apply_lut(w, h, px, mask):
    n = 0
    for i in range(w * h):
        if not mask[i]:
            continue
        px[i * 4] = _LUT[px[i * 4]]
        px[i * 4 + 1] = _LUT[px[i * 4 + 1]]
        px[i * 4 + 2] = _LUT[px[i * 4 + 2]]
        n += 1
    return n


# ---------------------------------------------------------------- 主流程

def fix(src, mesh, out, scale=1):
    """scale 参数保留仅为兼容 bake CLI；v5 固定输出 512 原生分辨率。"""
    w, h, px = read_png(src)
    mask = used_mask(w, h, mesh)
    used_cnt = sum(mask)

    tire, hole = classify_black(w, h, px, mask, mesh)
    n_tire = sum(tire)
    n_hole = sum(hole)

    # 顺序关键：LUT 前做几何/材质分类与内绘；LUT 后单独上轮胎/玻璃色，
    # 保证深色语义不被提亮曲线冲掉。
    glass_idx = find_glass(w, h, px, mask)
    tan = recolor_tan(w, h, px, mask)
    filled = inpaint_holes(w, h, px, hole)
    lutted = apply_lut(w, h, px, mask)
    tires = paint_tires(w, h, px, tire)
    glass = paint_glass(w, h, px, glass_idx)

    write_png(out, w, h, px)
    print(f"[fix v5] {os.path.basename(src)}：UV 覆盖 {used_cnt}，"
          f"黑 texel {n_tire + n_hole}（轮胎 {n_tire} / 缺失 {n_hole}），"
          f"浅棕收敛 {tan}，内绘 {filled}，LUT {lutted}，"
          f"轮胎 {tires}，玻璃 {glass} -> {os.path.basename(out)} {w}x{h}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True)
    ap.add_argument("--mesh", required=True, help="sapsan_mesh.json（UV 掩膜来源）")
    ap.add_argument("--out", required=True)
    ap.add_argument("--scale", type=int, default=2)
    a = ap.parse_args()
    fix(a.src, a.mesh, a.out, a.scale)


if __name__ == "__main__":
    main()
