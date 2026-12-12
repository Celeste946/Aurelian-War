"""把 fattah_hypersonic_missile 的 glTF 烘焙成运行时网格（fattah_mesh.json）。

与 `bake_gltf_assets.py::bake_icbm` 同一套约定与坐标系：
    Y 向上 / 弹头 −Z / 单位 = 方块 / 原点在弹体中心 / 长度 14 格（与现役 ICBM 一致）

差异：
  * 源模型 19 732 三角形，按 8 000 面做**顶点聚类抽稀**；聚类键带 UV 分桶
    （--uv-bucket 32），避免跨 UV 岛焊接把弹体标识抹成噪点；
  * 单级弹（无助推器）→ 只输出一个 `body` 部件；
  * 贴图用源 PBR baseColor，先用 `tools/ImgDownscale.java` 降到 1024（4096² 会吃掉
    64 MB 显存，而弹体在游戏里最大也就占屏幕 1/4）。

用法：
    python tools/bake_fattah_missile.py                 # 默认 8000 面 + UV 分桶 32
    python tools/bake_fattah_missile.py --target 0      # 不抽稀
"""
import argparse
import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from bake_gltf_assets import load_gltf, walk_meshes, norm  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "src/main/resources/assets/fattah_hypersonic_missile/scene.gltf")
ASSET = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles")
OUT = os.path.join(ASSET, "entity/fattah_mesh.json")

TARGET_LEN = 14.0     # 与 icbm_mesh 的 z[-7.00, 7.00] 对齐
TEX_SIZE = 1024


def rot_to_z(p, axis):
    """把最长轴旋转到 Z（纯旋转，位置与法线同用）。"""
    if axis == 2:
        return p
    if axis == 0:
        return (p[2], p[1], -p[0])
    return (p[0], p[2], -p[1])


def simplify(tris, target, uv_bucket=0):
    """顶点聚类抽稀：按空间网格合并顶点，返回三角形汤（保留 UV/法线）。

    uv_bucket>0 时把 UV 也纳入聚类键，避免跨 UV 岛焊接造成接缝拉花；
    代价是同样目标面数需要更大的 cell。
    """
    def build(cell):
        keymap = {}
        pos, uvs, nms, cnt = [], [], [], []
        out = []
        for tri in tris:
            ids = []
            for p, uv, n in tri:
                k = (round(p[0] / cell), round(p[1] / cell), round(p[2] / cell))
                if uv_bucket:
                    k += (int(uv[0] * uv_bucket), int(uv[1] * uv_bucket))
                idx = keymap.get(k)
                if idx is None:
                    idx = len(pos)
                    keymap[k] = idx
                    pos.append([0.0, 0.0, 0.0])
                    uvs.append([0.0, 0.0])
                    nms.append([0.0, 0.0, 0.0])
                    cnt.append(0)
                pos[idx][0] += p[0]; pos[idx][1] += p[1]; pos[idx][2] += p[2]
                uvs[idx][0] += uv[0]; uvs[idx][1] += uv[1]
                nms[idx][0] += n[0]; nms[idx][1] += n[1]; nms[idx][2] += n[2]
                cnt[idx] += 1
                ids.append(idx)
            if len(set(ids)) == 3:
                out.append(tuple(ids))
        seen = set()
        uniq = []
        for t in out:
            key = tuple(sorted(t))
            if key in seen:
                continue
            seen.add(key)
            uniq.append(t)
        P = [(p[0] / c, p[1] / c, p[2] / c) for p, c in zip(pos, cnt)]
        U = [(u[0] / c, u[1] / c) for u, c in zip(uvs, cnt)]
        N = [norm((n[0], n[1], n[2])) if any(n) else (0.0, 1.0, 0.0) for n in nms]
        soup = []
        for a, b, c in uniq:
            soup.append((P[a], U[a], N[a]))
            soup.append((P[b], U[b], N[b]))
            soup.append((P[c], U[c], N[c]))
        return soup

    lo, hi = 1e-4, 4.0
    best = None
    for _ in range(26):
        cell = (lo + hi) * 0.5
        out = build(cell)
        if len(out) // 3 > target:
            lo = cell
        else:
            hi = cell
            best = out
    if best is None:
        best = build(hi)
    return best, hi


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--target", type=int, default=8000, help="目标三角形数（0=不抽稀）")
    ap.add_argument("--out", default=OUT)
    ap.add_argument("--uv-bucket", type=int, default=32,
                    help="UV 分桶数；0 会让跨 UV 岛的顶点焊接，纹理出现噪点")
    args = ap.parse_args()

    g, bins = load_gltf(SRC)
    g["_bins"] = bins
    tris = walk_meshes(g, lambda path: "all")["all"]
    print(f"[fattah] 源三角形 {len(tris)}")

    xs = [p[0] for tri in tris for p, _, _ in tri]
    ys = [p[1] for tri in tris for p, _, _ in tri]
    zs = [p[2] for tri in tris for p, _, _ in tri]
    dims = [max(xs) - min(xs), max(ys) - min(ys), max(zs) - min(zs)]
    axis = dims.index(max(dims))
    print(f"[fattah] 包围盒 {dims[0]:.1f} × {dims[1]:.1f} × {dims[2]:.1f}，长轴 = {'XYZ'[axis]}")

    tris = [tuple((rot_to_z(p, axis), u, norm(rot_to_z(n, axis))) for p, u, n in tri)
            for tri in tris]

    # 弹头判定：两端各取 5% 长度，平均半径小的一端是弹尖（有尾翼的一端半径大）
    zs = [p[2] for tri in tris for p, _, _ in tri]
    zmin, zmax = min(zs), max(zs)
    slab = (zmax - zmin) * 0.05

    def mean_r(lo, hi):
        rs = [math.hypot(p[0], p[1]) for tri in tris for p, _, _ in tri if lo <= p[2] <= hi]
        return sum(rs) / max(len(rs), 1)

    r_lo, r_hi = mean_r(zmin, zmin + slab), mean_r(zmax - slab, zmax)
    if r_lo > r_hi:
        # 弹尖在 +Z → 绕 Y 转 180°，把弹尖放到 −Z
        tris = [tuple(((-p[0], p[1], -p[2]), u, (-n[0], n[1], -n[2])) for p, u, n in tri)
                for tri in tris]
        print(f"[fattah] 弹尖在 +Z（r {r_lo:.1f} vs {r_hi:.1f}）→ 旋转 180°")
    else:
        print(f"[fattah] 弹尖已朝 −Z（r {r_lo:.1f} vs {r_hi:.1f}）")

    # 缩放 + 居中
    xs = [p[0] for tri in tris for p, _, _ in tri]
    ys = [p[1] for tri in tris for p, _, _ in tri]
    zs = [p[2] for tri in tris for p, _, _ in tri]
    length = max(zs) - min(zs)
    scale = TARGET_LEN / length
    cx = (min(xs) + max(xs)) * 0.5
    cy = (min(ys) + max(ys)) * 0.5
    cz = (min(zs) + max(zs)) * 0.5

    scaled = [
        tuple((((p[0] - cx) * scale, (p[1] - cy) * scale, (p[2] - cz) * scale), u, n)
              for p, u, n in tri)
        for tri in tris
    ]
    before = len(scaled)
    cell = 0.0
    if args.target and before > args.target:
        soup, cell = simplify(scaled, args.target, args.uv_bucket)
        print(f"[fattah] 抽稀 {before} → {len(soup) // 3} tris "
              f"(cell={cell:.4f}, uv_bucket={args.uv_bucket})")
    else:
        soup = [v for tri in scaled for v in tri]

    data = []
    for p, u, n in soup:
        data.extend([round(p[0], 4), round(p[1], 4), round(p[2], 4),
                     round(u[0], 5), round(u[1], 5),
                     round(n[0], 4), round(n[1], 4), round(n[2], 4)])

    doc = {
        "comment": "Fattah hypersonic; Y-up / nose -Z / unit=block"
                   + ("; clustered by tools/bake_fattah_missile.py" if cell else ""),
        "texW": TEX_SIZE,
        "texH": TEX_SIZE,
        "scale": round(scale, 6),
        "parts": [{
            "name": "body",
            "pivot": [0.0, 0.0, 0.0],
            "axis": [0.0, 1.0, 0.0],
            "tris": len(soup) // 3,
            "data": data,
        }],
    }
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(doc, f, separators=(",", ":"))
    bb = [(min(xs) - cx) * scale, (max(xs) - cx) * scale,
          (min(ys) - cy) * scale, (max(ys) - cy) * scale,
          (min(zs) - cz) * scale, (max(zs) - cz) * scale]
    print(f"[fattah] 写出 {args.out}  scale={scale:.5f}  "
          f"x[{bb[0]:.2f},{bb[1]:.2f}] y[{bb[2]:.2f},{bb[3]:.2f}] z[{bb[4]:.2f},{bb[5]:.2f}]  "
          f"{os.path.getsize(args.out) // 1024} KB")


if __name__ == "__main__":
    main()
