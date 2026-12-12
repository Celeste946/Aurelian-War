"""从烘焙网格直接渲染物品图标（透明底 64×64，含边缘轮廓光）。

为什么不用 AI 出图：物品图标必须与游戏内模型一致（形状 / 配色 / 部件数量），
生成模型容易「画得像但不是这架」。这里直接吃 `entity/*_mesh.json` +
`textures/entity/*.png`，正交 3/4 视角超采样后降到图标尺寸，做到逐面一致。

着色 = MC 实体公式（`0.4 + 0.6·(n·L0 + n·L1)`）压低对比 + **边缘轮廓光**
（`(1−|n·V|)^2`）。轮廓光是为了让 64px 图标在深色物品栏里仍能读出剪影——
没有它，暗涂装（AH-64 深橄榄 / B-2 暗蓝灰）会糊成一团。

用法：
    python tools/render_item_icon_from_mesh.py --mesh <json> --tex <png> \
        --out <png> --yaw 205 --pitch 22 [--size 64] [--sheet yaw,pitch;yaw,pitch]
"""
import argparse
import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from render_model_preview import collect, sample_nearest  # noqa: E402
from upscale_texture import read_png, write_png  # noqa: E402

L0 = (0.32, 0.86, -0.40)
L1 = (-0.55, 0.42, 0.72)


def _norm(v):
    l = math.sqrt(sum(c * c for c in v)) or 1.0
    return (v[0] / l, v[1] / l, v[2] / l)


def _dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def _cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2],
            a[0] * b[1] - a[1] * b[0])


def render(parts, tw, th, tex, size, yaw_deg, pitch_deg, ss=None, fill=0.86,
           rim_strength=0.55, ambient=0.34):
    """返回 size×size 的 RGBA bytearray。"""
    if ss is None:
        # 64 图标用 6× 超采样；512 参考图用 3×（再高只是徒增内存与耗时）
        ss = 6 if size <= 128 else 3
    W = size * ss
    yaw = math.radians(yaw_deg)
    pitch = math.radians(pitch_deg)
    # 相机基向量（正交）：forward 指向模型内部
    eye = _norm((math.cos(pitch) * math.sin(yaw), math.sin(pitch),
                 math.cos(pitch) * math.cos(yaw)))
    fwd = (-eye[0], -eye[1], -eye[2])
    right = _norm(_cross(fwd, (0.0, 1.0, 0.0)))
    up = _norm(_cross(right, fwd))

    tris = collect(parts)
    pts = []
    for _, vs in tris:
        for v in vs:
            pts.append((_dot(v[:3], right), _dot(v[:3], up)))
    minx = min(p[0] for p in pts)
    maxx = max(p[0] for p in pts)
    miny = min(p[1] for p in pts)
    maxy = max(p[1] for p in pts)
    span = max(maxx - minx, maxy - miny, 1e-6)
    scale = W * fill / span
    ox = (minx + maxx) * 0.5
    oy = (miny + maxy) * 0.5

    l0 = _norm(L0)
    l1 = _norm(L1)

    def project(p):
        sx = W * 0.5 + (_dot(p[:3], right) - ox) * scale
        sy = W * 0.5 - (_dot(p[:3], up) - oy) * scale
        sz = _dot(p[:3], fwd)
        return sx, sy, sz

    color = [None] * (W * W)
    for _, vs in tris:
        proj = [project(v) for v in vs]
        (x0, y0, _), (x1, y1, _), (x2, y2, _) = proj
        area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
        if abs(area) < 1e-9:
            continue
        minpx = max(0, int(min(x0, x1, x2)))
        maxpx = min(W - 1, int(max(x0, x1, x2)) + 1)
        minpy = max(0, int(min(y0, y1, y2)))
        maxpy = min(W - 1, int(max(y0, y1, y2)) + 1)
        z0, z1, z2 = proj[0][2], proj[1][2], proj[2][2]
        for yy in range(minpy, maxpy + 1):
            py = yy + 0.5
            for xx in range(minpx, maxpx + 1):
                px = xx + 0.5
                w0 = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) / area
                w1 = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) / area
                w2 = 1.0 - w0 - w1
                if w0 < -1e-6 or w1 < -1e-6 or w2 < -1e-6:
                    continue
                z = w0 * z0 + w1 * z1 + w2 * z2
                o = yy * W + xx
                old = color[o]
                # 正交投影：z 越小越靠近相机（fwd 指向模型内部）
                if old is not None and old[3] <= z:
                    continue
                u = w0 * vs[0][3] + w1 * vs[1][3] + w2 * vs[2][3]
                vv = w0 * vs[0][4] + w1 * vs[1][4] + w2 * vs[2][4]
                nx = w0 * vs[0][5] + w1 * vs[1][5] + w2 * vs[2][5]
                ny = w0 * vs[0][6] + w1 * vs[1][6] + w2 * vs[2][6]
                nz = w0 * vs[0][7] + w1 * vs[1][7] + w2 * vs[2][7]
                nl = math.sqrt(nx * nx + ny * ny + nz * nz) or 1.0
                nx, ny, nz = nx / nl, ny / nl, nz / nl
                diff = max(0.0, _dot((nx, ny, nz), l0)) * 0.65 \
                    + max(0.0, _dot((nx, ny, nz), l1)) * 0.45
                shade = min(1.35, ambient + diff)
                r, g, b = sample_nearest(tex, tw, th, u, vv)
                # 轮廓光：法线与视线越垂直越亮，给剪影描一圈冷白边
                facing = abs(_dot((nx, ny, nz), eye))
                rim = (max(0.0, 1.0 - facing) ** 2) * rim_strength
                color[o] = (min(255.0, r * shade + 255.0 * rim),
                            min(255.0, g * shade + 255.0 * rim),
                            min(255.0, b * shade + 255.0 * rim), z)

    # 超采样降采样（预乘 alpha 的盒式平均）
    out = bytearray(size * size * 4)
    for oy_i in range(size):
        for ox_i in range(size):
            ar = ag = ab = aa = 0.0
            for sy in range(ss):
                base = (oy_i * ss + sy) * W + ox_i * ss
                for sx in range(ss):
                    c = color[base + sx]
                    if c is None:
                        continue
                    ar += c[0]
                    ag += c[1]
                    ab += c[2]
                    aa += 255.0
            n = ss * ss
            if aa <= 0.0:
                continue
            cov = aa / n
            k = aa / 255.0
            o = (oy_i * size + ox_i) * 4
            out[o] = int(min(255.0, ar / k))
            out[o + 1] = int(min(255.0, ag / k))
            out[o + 2] = int(min(255.0, ab / k))
            out[o + 3] = int(min(255.0, cov))
    return out


def load(mesh_path, tex_path):
    doc = json.load(open(mesh_path, encoding="utf-8"))
    tw, th, tex = read_png(tex_path)
    parts = {p["name"]: p for p in doc["parts"]}
    return parts, tw, th, tex


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--mesh", required=True)
    ap.add_argument("--tex", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--yaw", type=float, default=205.0)
    ap.add_argument("--pitch", type=float, default=22.0)
    ap.add_argument("--size", type=int, default=64)
    ap.add_argument("--fill", type=float, default=0.86)
    ap.add_argument("--rim", type=float, default=0.55)
    ap.add_argument("--ambient", type=float, default=0.34)
    ap.add_argument("--sheet", default="",
                    help="额外输出多角度对比：'yaw,pitch;yaw,pitch'")
    a = ap.parse_args()

    parts, tw, th, tex = load(a.mesh, a.tex)
    os.makedirs(os.path.dirname(os.path.abspath(a.out)), exist_ok=True)
    write_png(a.out, a.size, a.size,
              render(parts, tw, th, tex, a.size, a.yaw, a.pitch,
                     fill=a.fill, rim_strength=a.rim, ambient=a.ambient))
    print(f"[icon] {os.path.basename(a.out)} {a.size}x{a.size} yaw={a.yaw} pitch={a.pitch}")

    if a.sheet:
        views = [tuple(float(x) for x in v.split(",")) for v in a.sheet.split(";") if v]
        cell = a.size
        sheet_w = cell * len(views)
        buf = bytearray(sheet_w * cell * 4)
        for i in range(sheet_w * cell):
            buf[i * 4:i * 4 + 4] = bytes((0x2B, 0x2B, 0x2B, 255))
        for idx, (yaw, pitch) in enumerate(views):
            icon = render(parts, tw, th, tex, cell, yaw, pitch,
                          fill=a.fill, rim_strength=a.rim, ambient=a.ambient)
            ox = idx * cell
            for y in range(cell):
                for x in range(cell):
                    si = (y * cell + x) * 4
                    al = icon[si + 3] / 255.0
                    if al <= 0.0:
                        continue
                    di = (y * sheet_w + ox + x) * 4
                    for c in range(3):
                        buf[di + c] = int(icon[si + c] * al + 0x2B * (1 - al))
        sheet_path = os.path.splitext(a.out)[0] + "_views.png"
        write_png(sheet_path, sheet_w, cell, buf)
        print(f"[icon] views {sheet_path} ({len(views)} 角度)")


if __name__ == "__main__":
    main()
