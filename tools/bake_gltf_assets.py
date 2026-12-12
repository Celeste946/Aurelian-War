#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""bake_gltf_assets.py —— 洲际导弹车 / 洲际导弹 glTF → 运行时紧凑网格。

为什么离线烘焙（与基础模组 tools/gltf2missile.py 同一决策）：
  * 运行时不解析 glTF、不建节点树，只读「三角形 + UV + 法线」扁平数组；
  * 导弹源模型 65.7 万三角形 / 39 MB bin，必须做 LOD 抽稀后才能进游戏；
  * sapsan 的发射筒是独立节点（missilepod），按节点拆成可动部件并给出枢轴。

输出约定（客户端 IcbmMeshModel 直接消费）：
    空间：Y 向上 / 车头 −Z（导弹弹头 −Z）/ 单位 = 方块（sapsan 原生单位即方块）
    格式：{"texW","texH","parts":[{"name","pivot":[x,y,z],"tris":n,"data":[pos3,uv2,normal3 ×3]}]}
    纹理：sapsan 内嵌 PNG 原样导出；导弹无贴图，生成程序化金属贴图。

用法：
    python tools/bake_gltf_assets.py
    python tools/bake_gltf_assets.py --preview      # 额外输出 tools/preview/*.png
"""

import argparse
import base64
import json
import math
import os
import struct
import sys
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
from artifact_paths import artifact_dir  # noqa: E402  (同目录)
ASSET = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles")
ENTITY = os.path.join(ASSET, "entity")
TEX = os.path.join(ASSET, "textures/entity")
PREVIEW = artifact_dir("previews", "icbm-tel")  # Sapsan TEL / ICBM 预览

SRC_ASSETS = os.path.join(ROOT, "src/main/resources/assets")
SAPSAN_SRC = os.path.join(SRC_ASSETS, "sapsan/sapsan.gltf")
ICBM_SRC = os.path.join(SRC_ASSETS, "intercontinental missile/scene.gltf")

CT = {5120: ("b", 1), 5121: ("B", 1), 5122: ("h", 2),
      5123: ("H", 2), 5125: ("I", 4), 5126: ("f", 4)}
NC = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4, "MAT4": 16}


# ---------------------------------------------------------------- glTF 基础

def load_gltf(path):
    with open(path, encoding="utf-8") as f:
        g = json.load(f)
    base = os.path.dirname(os.path.abspath(path))
    bins = []
    for b in g["buffers"]:
        uri = b.get("uri", "")
        if uri.startswith("data:"):
            bins.append(base64.b64decode(uri.split(",", 1)[1]))
        elif uri:
            with open(os.path.join(base, uri), "rb") as fh:
                bins.append(fh.read())
        else:
            raise RuntimeError("buffer 无 uri（GLB 需先解包）")
    return g, bins


def read_accessor(g, bins, idx):
    a = g["accessors"][idx]
    bv = g["bufferViews"][a["bufferView"]]
    ncomp = NC[a["type"]]
    fmt, size = CT[a["componentType"]]
    stride = bv.get("byteStride", ncomp * size)
    off = bv.get("byteOffset", 0) + a.get("byteOffset", 0)
    data = bins[bv["buffer"]]
    return [struct.unpack_from("<" + fmt * ncomp, data, off + i * stride)
            for i in range(a["count"])]


def node_matrix(n):
    if "matrix" in n:
        m = n["matrix"]
        return [[m[c * 4 + r] for c in range(4)] for r in range(4)]
    out = [[1.0 if i == j else 0.0 for j in range(4)] for i in range(4)]
    t = n.get("translation", [0, 0, 0])
    x, y, z, w = n.get("rotation", [0, 0, 0, 1])
    rot = [
        [1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
        [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
        [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)],
    ]
    s = n.get("scale", [1, 1, 1])
    for i in range(3):
        out[i][3] = t[i]
        for j in range(3):
            out[i][j] = rot[i][j] * s[i]
    return out


def mat_mul(a, b):
    return [[sum(a[i][k] * b[k][j] for k in range(4)) for j in range(4)] for i in range(4)]


def apply(m, v):
    return (m[0][0] * v[0] + m[0][1] * v[1] + m[0][2] * v[2] + m[0][3],
            m[1][0] * v[0] + m[1][1] * v[1] + m[1][2] * v[2] + m[1][3],
            m[2][0] * v[0] + m[2][1] * v[1] + m[2][2] * v[2] + m[2][3])


def normal_matrix(m):
    """3×3 逆转置；节点只含旋转/均匀缩放时退化为旋转矩阵，足够本项目使用。"""
    a = [[m[i][j] for j in range(3)] for i in range(3)]
    det = (a[0][0] * (a[1][1] * a[2][2] - a[1][2] * a[2][1])
           - a[0][1] * (a[1][0] * a[2][2] - a[1][2] * a[2][0])
           + a[0][2] * (a[1][0] * a[2][1] - a[1][1] * a[2][0]))
    if abs(det) < 1e-12:
        return [[1.0 if i == j else 0.0 for j in range(3)] for i in range(3)]
    inv = [
        [(a[1][1] * a[2][2] - a[1][2] * a[2][1]) / det,
         (a[0][2] * a[2][1] - a[0][1] * a[2][2]) / det,
         (a[0][1] * a[1][2] - a[0][2] * a[1][1]) / det],
        [(a[1][2] * a[2][0] - a[1][0] * a[2][2]) / det,
         (a[0][0] * a[2][2] - a[0][2] * a[2][0]) / det,
         (a[0][2] * a[1][0] - a[0][0] * a[1][2]) / det],
        [(a[1][0] * a[2][1] - a[1][1] * a[2][0]) / det,
         (a[0][1] * a[2][0] - a[0][0] * a[2][1]) / det,
         (a[0][0] * a[1][1] - a[0][1] * a[1][0]) / det],
    ]
    return [[inv[j][i] for j in range(3)] for i in range(3)]


def apply3(m, v):
    return (m[0][0] * v[0] + m[0][1] * v[1] + m[0][2] * v[2],
            m[1][0] * v[0] + m[1][1] * v[1] + m[1][2] * v[2],
            m[2][0] * v[0] + m[2][1] * v[1] + m[2][2] * v[2])


def norm(v):
    l = math.sqrt(v[0] ** 2 + v[1] ** 2 + v[2] ** 2)
    if l < 1e-9:
        return (0.0, 1.0, 0.0)
    return (v[0] / l, v[1] / l, v[2] / l)


def walk_meshes(g, group_fn):
    """遍历场景节点，按 group_fn(path) 分组，输出 {group: [(pos,uv,nrm) ×3 三角形]}。"""
    out = {}

    def walk(idx, parent, path, flip):
        n = g["nodes"][idx]
        world = mat_mul(parent, node_matrix(n))
        nm = normal_matrix(world)
        p = path + [n.get("name", "")]
        if "mesh" in n:
            key = group_fn(p)
            if key is not None:
                bucket = out.setdefault(key, [])
                flip_local = bool(flip) or (world[0][0] * world[1][1] * world[2][2]
                                            - world[0][0] * world[1][2] * world[2][1]
                                            - world[0][1] * world[1][0] * world[2][2]
                                            + world[0][1] * world[1][2] * world[2][0]
                                            + world[0][2] * world[1][0] * world[2][1]
                                            - world[0][2] * world[1][1] * world[2][0]) < 0
                for prim in g["meshes"][n["mesh"]]["primitives"]:
                    if prim.get("mode", 4) != 4:
                        raise RuntimeError("仅支持三角形图元")
                    pos = read_accessor(g, g["_bins"], prim["attributes"]["POSITION"])
                    nrm = (read_accessor(g, g["_bins"], prim["attributes"]["NORMAL"])
                           if "NORMAL" in prim["attributes"] else None)
                    uv = (read_accessor(g, g["_bins"], prim["attributes"]["TEXCOORD_0"])
                          if "TEXCOORD_0" in prim["attributes"] else None)
                    idxs = ([int(i[0]) for i in read_accessor(g, g["_bins"], prim["indices"])]
                            if "indices" in prim else list(range(len(pos))))
                    for k in range(0, len(idxs) - 2, 3):
                        tri = []
                        need_geo = False
                        for vi in idxs[k:k + 3]:
                            p3 = apply(world, pos[vi])
                            u = uv[vi] if uv else (0.0, 0.0)
                            if nrm:
                                raw = apply3(nm, nrm[vi])
                                if raw[0] ** 2 + raw[1] ** 2 + raw[2] ** 2 > 1e-6:
                                    nn = norm(raw)
                                else:
                                    nn = None
                                    need_geo = True
                            else:
                                nn = None
                                need_geo = True
                            tri.append((p3, u, nn))
                        if flip_local:
                            tri = [tri[0], tri[2], tri[1]]
                        # 零/缺失法线兜底：用几何面法线（绕序即外法线）。
                        # 用 (0,1,0) 兜底会把竖直面当顶面着色 → 游戏内亮斑/花斑。
                        if need_geo:
                            p0, p1, p2 = tri[0][0], tri[1][0], tri[2][0]
                            gn = norm((((p1[1] - p0[1]) * (p2[2] - p0[2])
                                        - (p1[2] - p0[2]) * (p2[1] - p0[1])),
                                       ((p1[2] - p0[2]) * (p2[0] - p0[0])
                                        - (p1[0] - p0[0]) * (p2[2] - p0[2])),
                                       ((p1[0] - p0[0]) * (p2[1] - p0[1])
                                        - (p1[1] - p0[1]) * (p2[0] - p0[0]))))
                            tri = [(v[0], v[1], gn if v[2] is None else v[2]) for v in tri]
                        bucket.append(tri)
        for c in n.get("children", []):
            walk(c, world, p, flip)

    I = [[1.0 if i == j else 0.0 for j in range(4)] for i in range(4)]
    for r in g["scenes"][g.get("scene", 0)]["nodes"]:
        walk(r, I, [], False)
    return out


# ---------------------------------------------------------------- PNG

def write_png(path, w, h, pixels):
    """pixels: list[(r,g,b)] 行优先。纯 stdlib 写 PNG。"""
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        for x in range(w):
            r, gg, b = pixels[y * w + x]
            raw += bytes((r & 255, gg & 255, b & 255))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
           + chunk(b"IEND", b""))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(png)


def copy_texture(g, bins, out_path):
    img = g["images"][0]
    if "uri" in img and img["uri"].startswith("data:"):
        raw = base64.b64decode(img["uri"].split(",", 1)[1])
    elif "bufferView" in img:
        bv = g["bufferViews"][img["bufferView"]]
        off = bv.get("byteOffset", 0)
        raw = bins[bv["buffer"]][off:off + bv["byteLength"]]
    else:
        raise RuntimeError("不支持的外部纹理 URI")
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "wb") as f:
        f.write(raw)
    w, h = struct.unpack(">II", raw[16:24])
    return w, h


# ---------------------------------------------------------------- 预览渲染

def render_preview(triangles, out_path, size=(900, 560), yaw_deg=35.0, pitch_deg=18.0):
    """正交投影 + z-buffer + 平面着色，仅用于人工核对轮廓，不参与运行时。"""
    if not triangles:
        return
    allp = [p for tri in triangles for p, _, _ in tri]
    cx = sum(p[0] for p in allp) / len(allp)
    cy = sum(p[1] for p in allp) / len(allp)
    cz = sum(p[2] for p in allp) / len(allp)
    yaw = math.radians(yaw_deg)
    pitch = math.radians(pitch_deg)
    cam = (math.cos(pitch) * math.sin(yaw), math.sin(pitch), math.cos(pitch) * math.cos(yaw))
    fwd = (-cam[0], -cam[1], -cam[2])
    right = norm((fwd[2], 0.0, -fwd[0]))
    up = (fwd[1] * right[2] - fwd[2] * right[1],
          fwd[2] * right[0] - fwd[0] * right[2],
          fwd[0] * right[1] - fwd[1] * right[0])
    W, H = size
    # 归一化到画布
    def local(p):
        d = (p[0] - cx, p[1] - cy, p[2] - cz)
        return (sum(d[i] * right[i] for i in range(3)),
                sum(d[i] * up[i] for i in range(3)),
                sum(d[i] * fwd[i] for i in range(3)))

    pts = [local(p) for p in allp]
    span_x = max(p[0] for p in pts) - min(p[0] for p in pts)
    span_y = max(p[1] for p in pts) - min(p[1] for p in pts)
    scale = min(W * 0.86 / max(span_x, 1e-6), H * 0.86 / max(span_y, 1e-6))
    ox = (max(p[0] for p in pts) + min(p[0] for p in pts)) * 0.5
    oy = (max(p[1] for p in pts) + min(p[1] for p in pts)) * 0.5
    pix = [(28, 30, 34)] * (W * H)
    zbuf = [1e18] * (W * H)
    light = norm((0.45, 0.8, 0.35))

    def project(q):
        return (W * 0.5 + (q[0] - ox) * scale, H * 0.5 - (q[1] - oy) * scale, q[2])

    for tri in triangles:
        vs = [project(local(p)) for p, _, _ in tri]
        (x0, y0, z0), (x1, y1, z1), (x2, y2, z2) = vs
        area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
        if abs(area) < 1e-9:
            continue
        n = norm(((tri[1][0][0] - tri[0][0][0]) * (tri[2][0][1] - tri[0][0][1])
                  - (tri[1][0][1] - tri[0][0][1]) * (tri[2][0][0] - tri[0][0][0]),
                  (tri[1][0][1] - tri[0][0][1]) * (tri[2][0][2] - tri[0][0][2])
                  - (tri[1][0][2] - tri[0][0][2]) * (tri[2][0][1] - tri[0][0][1]),
                  (tri[1][0][2] - tri[0][0][2]) * (tri[2][0][0] - tri[0][0][0])
                  - (tri[1][0][0] - tri[0][0][0]) * (tri[2][0][2] - tri[0][0][2])))
        shade = 0.35 + 0.65 * abs(sum(n[i] * light[i] for i in range(3)))
        col = (int(150 * shade), int(160 * shade), int(150 * shade))
        minx, maxx = int(max(0, min(x0, x1, x2))), int(min(W - 1, max(x0, x1, x2)))
        miny, maxy = int(max(0, min(y0, y1, y2))), int(min(H - 1, max(y0, y1, y2)))
        for y in range(miny, maxy + 1):
            for x in range(minx, maxx + 1):
                px, py = x + 0.5, y + 0.5
                w0 = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) / area
                w1 = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) / area
                w2 = 1.0 - w0 - w1
                if w0 < 0 or w1 < 0 or w2 < 0:
                    continue
                z = w0 * z0 + w1 * z1 + w2 * z2
                o = y * W + x
                if z < zbuf[o]:
                    zbuf[o] = z
                    pix[o] = col
    write_png(out_path, W, H, pix)


# ---------------------------------------------------------------- sapsan

def _tri_area_q(t):
    """flatten 量化（4 位小数）后的三角形面积，用于剔除量化后才塌缩的退化面。"""
    p = [tuple(round(c, 4) for c in v[0]) for v in t]
    e1 = (p[1][0] - p[0][0], p[1][1] - p[0][1], p[1][2] - p[0][2])
    e2 = (p[2][0] - p[0][0], p[2][1] - p[0][1], p[2][2] - p[0][2])
    cr = (e1[1] * e2[2] - e1[2] * e2[1],
          e1[2] * e2[0] - e1[0] * e2[2],
          e1[0] * e2[1] - e1[1] * e2[0])
    return math.sqrt(cr[0] ** 2 + cr[1] ** 2 + cr[2] ** 2) / 2


def bake_sapsan(preview=False):
    g, bins = load_gltf(SAPSAN_SRC)
    g["_bins"] = bins

    def group(path):
        if "missilepod" in path:
            return "canister"
        return "body"

    groups = walk_meshes(g, group)
    body = groups.get("body", [])
    can = groups.get("canister", [])
    if not body or not can:
        raise RuntimeError(f"sapsan 分组失败: {[(k, len(v)) for k, v in groups.items()]}")

    def bbox(tris):
        xs = [p[0] for tri in tris for p, _, _ in tri]
        ys = [p[1] for tri in tris for p, _, _ in tri]
        zs = [p[2] for tri in tris for p, _, _ in tri]
        return ([min(xs), min(ys), min(zs)], [max(xs), max(ys), max(zs)])

    bmin, bmax = bbox(body + can)
    cmin, cmax = bbox(can)
    # 起竖枢轴：发射筒前端下沿（筒体绕该点绕 X 轴抬起尾端）
    pivot = [round((cmin[0] + cmax[0]) * 0.5, 4), round(cmin[1], 4), round(cmin[2], 4)]

    # 车辆原点对齐：最低点 y=0，横向中心 x=0（模型本来如此，这里显式归一）
    dx = -round((bmin[0] + bmax[0]) * 0.5, 4)
    dz = -round((bmin[2] + bmax[2]) * 0.5, 4)
    for tri in body + can:
        for i in range(3):
            p, u, n = tri[i]
            tri[i] = ((p[0] + dx, p[1] - bmin[1], p[2] + dz), u, n)
    pivot[0] += dx
    pivot[1] -= bmin[1]
    pivot[2] += dz

    # 只剔除量化后真正退化的零面积面。
    #
    # **不要**再做「共面重叠面微外推」：源模型是水密网格（0 条边界边），而恰好
    # 共面、法线相反的两片小三角形（轮拱外侧的斜撑）如果各推开 2mm，会把这些
    # 三角形从相邻面上撕下来 —— 实测产生 50 条边界边 / 15 个三角形裂缝，
    # 游戏内正是「纹理出现三角形、面却镂空」。那 16 对背靠背小面每对只有约
    # 20cm² 重叠，深度冲突的视觉影响远小于裂缝，保持原样反而正确。
    before = len(body) + len(can)
    body = [t for t in body if _tri_area_q(t) > 1e-6]
    can = [t for t in can if _tri_area_q(t) > 1e-6]
    degenerate = before - len(body) - len(can)

    tw, th = copy_texture(g, bins, os.path.join(TEX, "sapsan.png"))
    doc = {
        "comment": "Sapsan TEL; Y-up / front -Z / unit=block; baked by tools/bake_gltf_assets.py",
        "texW": tw, "texH": th,
        "parts": [
            {"name": "body", "pivot": [0.0, 0.0, 0.0], "tris": len(body),
             "data": flatten(body)},
            {"name": "canister", "pivot": pivot, "tris": len(can),
             "data": flatten(can)},
        ],
    }
    out = os.path.join(ENTITY, "sapsan_mesh.json")
    with open(out, "w", encoding="utf-8") as f:
        json.dump(doc, f, separators=(",", ":"))

    # 贴图修复（需要先有网格 JSON 才能算 UV 掩膜）：
    #   内绘被采样到的纯黑区域（源图 17,986 个黑洞 texel 全被 UV 覆盖），
    #   浅棕迷彩收敛为橄榄绿，×1.12 提亮，2× 上采样 + 锐化 + 边缘膨胀。
    try:
        from fix_vehicle_texture import fix as fix_vehicle_texture
        fix_vehicle_texture(os.path.join(TEX, "sapsan.png"),
                            os.path.join(ENTITY, "sapsan_mesh.json"),
                            os.path.join(TEX, "sapsan_fixed.png"),
                            scale=2)
    except Exception as e:
        print(f"[sapsan] 纹理修复步骤跳过: {e}")

    print(f"[sapsan] body {len(body)} tris / canister {len(can)} tris | "
          f"退化面剔除 {degenerate} | "
          f"bbox {round(bmax[0]-bmin[0],2)} × {round(bmax[1]-bmin[1],2)} × "
          f"{round(bmax[2]-bmin[2],2)} blocks | pivot {pivot} | tex {tw}×{th}")
    print(f"[sapsan] -> {os.path.relpath(out, ROOT)} ({os.path.getsize(out)//1024} KB)")
    if preview:
        render_preview(body + can, os.path.join(PREVIEW, "sapsan.png"))
        render_preview(can, os.path.join(PREVIEW, "sapsan_canister.png"))
        render_preview(body + can, os.path.join(PREVIEW, "sapsan_side.png"), yaw_deg=90.0, pitch_deg=0.0)
        print("[sapsan] preview -> tools/preview/sapsan.png / sapsan_canister.png / sapsan_side.png")
    return pivot, (bmax[0] - bmin[0], bmax[1] - bmin[1], bmax[2] - bmin[2])


def flatten(tris):
    data = []
    for tri in tris:
        for p, u, n in tri:
            data.extend((round(p[0], 4), round(p[1], 4), round(p[2], 4),
                         round(u[0], 6), round(u[1], 6),
                         round(n[0], 4), round(n[1], 4), round(n[2], 4)))
    return data


# ---------------------------------------------------------------- 洲际导弹

def bake_icbm(cell=0.42, target_blocks=14.0, preview=False):
    g, bins = load_gltf(ICBM_SRC)
    g["_bins"] = bins
    groups = walk_meshes(g, lambda path: "all")
    tris = groups["all"]
    print(f"[icbm] 源三角形 {len(tris)//3}")

    # 1) 长度轴（X）→ Z，并让弹头朝 −Z
    xs = [p[0] for tri in tris for p, _, _ in tri]
    ys = [p[1] for tri in tris for p, _, _ in tri]
    zs = [p[2] for tri in tris for p, _, _ in tri]
    dims = [max(xs) - min(xs), max(ys) - min(ys), max(zs) - min(zs)]
    axis = dims.index(max(dims))

    def to_z(p):
        """长度轴 → Z 的纯旋转（同一矩阵作用于位置与法线）。"""
        if axis == 2:
            return p
        if axis == 0:
            return (p[2], p[1], -p[0])
        return (p[0], p[2], -p[1])

    tris = [tuple((to_z(p), u, norm(to_z(n))) for p, u, n in tri) for tri in tris]
    zs = [p[2] for tri in tris for p, _, _ in tri]
    zmin, zmax = min(zs), max(zs)
    slab = (zmax - zmin) * 0.05

    def mean_r(lo, hi):
        rs = [math.hypot(p[0], p[1]) for tri in tris for p, _, _ in tri if lo <= p[2] <= hi]
        return sum(rs) / max(len(rs), 1)

    if mean_r(zmax - slab, zmax) < mean_r(zmin, zmin + slab):
        tris = [tuple(((-p[0], p[1], -p[2]), u, (-n[0], n[1], -n[2])) for p, u, n in tri)
                for tri in tris]
        print("[icbm] 弹尖在 +Z → 旋转 180°")
    else:
        print("[icbm] 弹尖已朝 −Z")

    # 2) 顶点聚类抽稀：网格量化 → 同格合并 → 去退化三角形
    verts = [p for tri in tris for p, _, _ in tri]
    mn = [min(v[i] for v in verts) for i in range(3)]
    cells = {}
    reps = []
    tri_idx = []
    for tri in tris:
        ids = []
        for p, _, _ in tri:
            key = (int((p[0] - mn[0]) / cell), int((p[1] - mn[1]) / cell),
                   int((p[2] - mn[2]) / cell))
            idx = cells.get(key)
            if idx is None:
                idx = len(reps)
                cells[key] = idx
                reps.append([0.0, 0.0, 0.0, 0])
            r = reps[idx]
            r[0] += p[0]; r[1] += p[1]; r[2] += p[2]; r[3] += 1
            ids.append(idx)
        if len(set(ids)) == 3:
            tri_idx.append(tuple(ids))
    pts = [(r[0] / r[3], r[1] / r[3], r[2] / r[3]) for r in reps]
    # 去重（同三个顶点、顺序无关）
    seen = set()
    uniq = []
    for t in tri_idx:
        k = tuple(sorted(t))
        if k in seen:
            continue
        seen.add(k)
        uniq.append(t)
    print(f"[icbm] 聚类 cell={cell} → 顶点 {len(pts)} / 三角形 {len(uniq)}"
          f"（目标 ≤ 12000）")

    # 3) 平滑法线（面积加权）→ 归一化
    nsum = [[0.0, 0.0, 0.0] for _ in pts]
    for a, b, c in uniq:
        pa, pb, pc = pts[a], pts[b], pts[c]
        u = (pb[0] - pa[0], pb[1] - pa[1], pb[2] - pa[2])
        v = (pc[0] - pa[0], pc[1] - pa[1], pc[2] - pa[2])
        n = (u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0])
        # 朝外：与「三角形质心 − 轴心」同向
        gx = (pa[0] + pb[0] + pc[0]) / 3.0
        gy = (pa[1] + pb[1] + pc[1]) / 3.0
        if n[0] * gx + n[1] * gy < 0:
            n = (-n[0], -n[1], -n[2])
        for i in (a, b, c):
            nsum[i][0] += n[0]; nsum[i][1] += n[1]; nsum[i][2] += n[2]

    # 4) 归一化尺寸：长度 → target_blocks，弹体轴心居中（x/z 居中，y 居中）
    xs = [p[0] for p in pts]; ys = [p[1] for p in pts]; zs = [p[2] for p in pts]
    cx = (min(xs) + max(xs)) * 0.5
    cy = (min(ys) + max(ys)) * 0.5
    cz = (min(zs) + max(zs)) * 0.5
    scale = target_blocks / (max(zs) - min(zs))
    pts = [((p[0] - cx) * scale, (p[1] - cy) * scale, (p[2] - cz) * scale) for p in pts]
    nrm = [norm(n) for n in nsum]

    # 5) 按尾段切分：z > split → booster（助推器残骸）
    zs = [p[2] for p in pts]
    zmin, zmax = min(zs), max(zs)
    split = zmin + (zmax - zmin) * 0.74
    body_tris, boost_tris = [], []
    for a, b, c in uniq:
        czc = (pts[a][2] + pts[b][2] + pts[c][2]) / 3.0
        (boost_tris if czc > split else body_tris).append((a, b, c))

    def pack(tlist):
        data = []
        for a, b, c in tlist:
            for i in (a, b, c):
                p = pts[i]
                # 程序化金属贴图 UV：沿周向展开（简单三平面近似）
                u = (math.atan2(p[2], math.hypot(p[0], p[1])) / (2 * math.pi)) + 0.5
                v = (p[2] - zmin) / max(zmax - zmin, 1e-6)
                data.extend((round(p[0], 4), round(p[1], 4), round(p[2], 4),
                             round(u, 6), round(v, 6),
                             round(nrm[i][0], 4), round(nrm[i][1], 4), round(nrm[i][2], 4)))
        return data

    # 助推器部件以自身包围盒中心为枢轴：分离后作为独立实体渲染时，
    # 残骸原点就是这个中心；未分离时渲染器不做平移，几何仍在原位。
    bverts = {i for t in boost_tris for i in t}
    if bverts:
        bxs = [pts[i][0] for i in bverts]
        bys = [pts[i][1] for i in bverts]
        bzs = [pts[i][2] for i in bverts]
        bpivot = [round((min(bxs) + max(bxs)) * 0.5, 4),
                  round((min(bys) + max(bys)) * 0.5, 4),
                  round((min(bzs) + max(bzs)) * 0.5, 4)]
    else:
        bpivot = [0.0, 0.0, 0.0]

    doc = {
        "comment": "ICBM; Y-up / nose -Z / unit=block; grid-decimated by tools/bake_gltf_assets.py",
        "texW": 128, "texH": 128,
        "parts": [
            {"name": "body", "pivot": [0.0, 0.0, 0.0], "tris": len(body_tris),
             "data": pack(body_tris)},
            {"name": "booster", "pivot": bpivot, "tris": len(boost_tris),
             "data": pack(boost_tris)},
        ],
    }
    out = os.path.join(ENTITY, "icbm_mesh.json")
    with open(out, "w", encoding="utf-8") as f:
        json.dump(doc, f, separators=(",", ":"))
    print(f"[icbm] body {len(body_tris)} tris / booster {len(boost_tris)} tris | boosterPivot {bpivot} | "
          f"尺寸 {target_blocks} × {round((max(ys)-min(ys))*scale,2)} × "
          f"{round((max(xs)-min(xs))*scale,2)} blocks | split z={round(split,2)}")
    print(f"[icbm] -> {os.path.relpath(out, ROOT)} ({os.path.getsize(out)//1024} KB)")
    if preview:
        preview_tris = []
        for a, b, c in uniq:
            preview_tris.append(tuple((pts[i], (0.0, 0.0), nrm[i]) for i in (a, b, c)))
        render_preview(preview_tris, os.path.join(PREVIEW, "icbm.png"))
        print("[icbm] preview -> tools/preview/icbm.png")


# ---------------------------------------------------------------- 纹理 / 图标

def make_metal_texture():
    W = H = 128
    px = []
    for y in range(H):
        for x in range(W):
            # 基础金属灰 + 细噪声 + 横向面板缝
            n = ((x * 73856093) ^ (y * 19349663)) & 255
            base = 118 + int((n / 255.0) * 26)
            if y % 32 == 0:
                base -= 34
            if x % 64 == 3:
                base -= 12
            px.append((base, base, min(255, base + 6)))
    write_png(os.path.join(TEX, "icbm.png"), W, H, px)
    # 再入辉光贴图：橙白渐变（供 RenderType.eyes 叠加）
    px = []
    for y in range(32):
        for x in range(32):
            t = (x + y) / 62.0
            r = 255
            g = int(120 + 110 * t)
            b = int(40 + 120 * t)
            px.append((r, min(255, g), min(255, b)))
    write_png(os.path.join(TEX, "icbm_glow.png"), 32, 32, px)
    print("[tex] icbm.png / icbm_glow.png 生成")


def make_icon():
    """32×32 TEL 侧视剪影（深绿车体 + 竖起发射筒 + 橙红弹头）。"""
    W = H = 32
    px = [(0, 0, 0)] * (W * H)

    def rect(x0, y0, x1, y1, col):
        for y in range(y0, y1 + 1):
            for x in range(x0, x1 + 1):
                if 0 <= x < W and 0 <= y < H:
                    px[y * W + x] = col

    green = (74, 96, 62)
    dgreen = (52, 70, 44)
    dark = (38, 40, 38)
    glass = (96, 128, 140)
    orange = (206, 96, 48)
    rect(2, 21, 29, 26, green)          # 底盘
    rect(3, 25, 28, 27, dark)            # 轮组阴影
    for wx in (4, 9, 19, 24):            # 车轮
        rect(wx, 26, wx + 3, 29, dark)
        rect(wx + 1, 27, wx + 2, 28, (20, 20, 20))
    rect(22, 14, 29, 21, green)          # 驾驶室
    rect(23, 15, 26, 18, glass)
    rect(6, 6, 9, 21, dgreen)            # 起竖筒（竖直）
    rect(6, 6, 9, 8, orange)             # 弹头
    rect(5, 9, 10, 11, (60, 60, 60))
    rect(7, 21, 12, 22, dark)            # 液压支臂
    write_png(os.path.join(ASSET, "textures/item/icbm_tel.png"), W, H, px)
    print("[icon] textures/item/icbm_tel.png 生成")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--preview", action="store_true")
    ap.add_argument("--cell", type=float, default=0.42)
    a = ap.parse_args()
    os.makedirs(ENTITY, exist_ok=True)
    os.makedirs(TEX, exist_ok=True)
    if a.preview:
        os.makedirs(PREVIEW, exist_ok=True)
    bake_sapsan(a.preview)
    bake_icbm(a.cell, preview=a.preview)
    make_metal_texture()
    make_icon()


if __name__ == "__main__":
    main()
