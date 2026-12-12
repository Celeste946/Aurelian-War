#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""bake_f22.py —— F-22「猛禽」烘焙：Bedrock geo.json → 项目 IcbmMesh 网格。

源资产：`src/main/resources/assets/F-22/f-22.geo.json`（Blockbench Bedrock
geometry，format_version 1.12.0，613 cube / 31 bone）+ `f-22.png`（1024²）。

与 `bake_aircraft.py`（glTF 源）的差别：源是 **Bedrock 几何**，因此
cube 变换（origin/size + 绕 pivot 的多轴 rotation）、bone 层级旋转、
两种 UV 模式（box uv / 逐面 uv + 负 uv_size 翻转）都在本脚本内解析。

输出与既有管线完全同一套运行时约定（客户端 `IcbmMesh` 直接消费）：

    空间   Y 向上 / 机头 −Z / 单位 = 方块
    格式   {"texW","texH","parts":[{"name","pivot","axis","tris","data":[...]}]}
    顶点   每顶点 8 float：x y z u v nx ny nz；每三角形 3 顶点（绘制时补成 quad）

部件划分（部件名按**几何左右**命名：项目约定 L = −X / R = +X，
源模型的 RGear/LGear 命名与几何左右相反，故按 pivot 的 x 符号归类）：

    body        机体（main / group4 / group2 等，扣除舱门 cube）
    interior    座舱内饰（cockpit bone）
    canopy      座舱盖玻璃（group3，UV 重映射到专用玻璃 texel）
    gearF       前起落架（FGear 及其子 bone / 轮组）
    gearL/R     主起落架（按几何左右）
    stabL/R     全动平尾（BLFlap / BRFlap）
    rudderL/R   垂尾方向舵（VBLFlap / VBRFlap）
    flapL/R     机翼襟副翼（LFlap+LFlap2 / RFlap+RFlap2）
    bayMainL/R  机腹主武器舱门（main #1 / #92）
    baySideL/R  进气道侧武器舱门（main #89 / #102）

用法：
    python tools/bake_f22.py                    # 烘焙 + 写贴图
    python tools/bake_f22.py --rot-order zyx    # 旋转顺序（xyz / zyx）
    python tools/bake_f22.py --dry-run          # 只打印部件统计，不写文件
"""

import argparse
import json
import math
import os
import shutil

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
ASSETS = os.path.join(ROOT, "src", "main", "resources", "assets")
SRC_DIR = os.path.join(ASSETS, "F-22")
MODID = "chinas-heavy-duty-steel-vehicles"
OUT_ENTITY = os.path.join(ASSETS, MODID, "entity")
OUT_TEX = os.path.join(ASSETS, MODID, "textures", "entity")

# 目标翼展（方块）：与 J-20 / F-14（14.0）同量级，避免第三人称机位与挂点失衡。
TARGET_SPAN = 14.0

# 顶点旋转顺序：先绕 X、再绕 Y、最后绕 Z。
# 依据 GeckoLib 4.8.6 的 RenderUtils.rotateMatrixAroundBone 字节码：
# pose.mulPose(Z) → pose.mulPose(Y) → pose.mulPose(X)，即 M·Rz·Ry·Rx。
# ⚠️ 顺序本身不是首版散乱的根因（6 种顺序全试过都散），根因是漏了
#    「X 镜像 + x/y 角度取反」，见下方 bedrock_point / bedrock_rotation。
DEFAULT_ROT_ORDER = "xyz"

# 玻璃专用 texel（与 J-20 的 j20_glass 同思路：贴图 alpha 保持 255，
# 透明度由渲染器 tint 调制）。
GLASS_RGBA = (72, 92, 108, 255)
GLASS_BLOCK = 8

# 主武器舱门 / 侧武器舱门：源模型里没有独立 bone，按 cube 索引从 main 抽出。
# 索引由几何特征校验（见 _verify_door），不匹配直接报错，避免重烘焙后静默错位。
# hinge：outer = 铰链在远离中线的外缘（机腹水平舱门）；
#        bottom = 铰链在舱门下缘（机身侧面的竖直舱门）。
# ⚠️ sign 是**最终空间（X 镜像后）**的左右：源 main #1 在源坐标 +X 侧，
#    镜像后落在 −X 侧，因此是 bayMainL。
DOOR_SPECS = [
    # (部件名, bone, cube index, 最终空间 x 侧符号, hinge, 描述)
    ("bayMainL", "main", 1, -1, "outer", "机腹主舱门（−X 半侧）"),
    ("bayMainR", "main", 92, +1, "outer", "机腹主舱门（+X 半侧）"),
    ("baySideL", "main", 89, -1, "bottom", "机身侧舱门（−X）"),
    ("baySideR", "main", 102, +1, "bottom", "机身侧舱门（+X）"),
]


def _verify_door(part, hinge, sign, mn, mx, strict=True):
    """舱门 cube 的几何自检：防止源模型重导出后索引漂移导致挂错部件。"""
    if not strict:
        return
    dy = mx[1] - mn[1]
    dx = mx[0] - mn[0]
    dz = mx[2] - mn[2]
    if hinge == "outer":
        # 机腹水平薄板：y 方向必须很薄、z 方向长、跨到中线附近
        if dy > 12.0 or dz < 40.0:
            raise SystemExit("舱门 %s 几何不符（水平薄板）：dy=%.1f dz=%.1f" % (part, dy, dz))
        if (sign > 0 and mn[0] > 5.0) or (sign < 0 and mx[0] < -5.0):
            raise SystemExit("舱门 %s 未跨到中线：x[%.1f,%.1f]" % (part, mn[0], mx[0]))
    else:
        # 机身侧面竖直薄板：x 方向必须窄、y 方向高
        if dx > 30.0 or dy < 15.0:
            raise SystemExit("舱门 %s 几何不符（侧面竖板）：dx=%.1f dy=%.1f" % (part, dx, dy))
    if (sign > 0 and mx[0] <= 0.0) or (sign < 0 and mn[0] >= 0.0):
        raise SystemExit("舱门 %s 的 x 侧与声明不符：x[%.1f,%.1f]" % (part, mn[0], mx[0]))



# ---------------------------------------------------------------- 向量工具

def rot_x(v, deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    return (v[0], v[1] * c - v[2] * s, v[1] * s + v[2] * c)


def rot_y(v, deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    return (v[0] * c + v[2] * s, v[1], -v[0] * s + v[2] * c)


def rot_z(v, deg):
    a = math.radians(deg)
    c, s = math.cos(a), math.sin(a)
    return (v[0] * c - v[1] * s, v[0] * s + v[1] * c, v[2])


ROT_FN = {"x": rot_x, "y": rot_y, "z": rot_z}


def apply_euler(v, rot, origin, order):
    """绕 origin 按 order 依次旋转（order='zyx' ⇒ 先 Z 再 Y 最后 X）。"""
    p = (v[0] - origin[0], v[1] - origin[1], v[2] - origin[2])
    for axis in order:
        deg = rot["xyz".index(axis)]
        if abs(deg) > 1.0e-9:
            p = ROT_FN[axis](p, deg)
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


# ---------------------------------------------------------------- 面定义

def face_corners(frm, to):
    """每个面的 4 角点，顺序 = 从外侧看的 左上 → 右上 → 右下 → 左下。

    UV 按同一顺序分配 [(u,v),(u+du,v),(u+du,v+dv),(u,v+dv)]，
    因此 `uv_size` 为负时天然等价于「贴图翻转」（Blockbench 语义）。
    """
    x0, y0, z0 = frm
    x1, y1, z1 = to
    return {
        "north": [(x1, y1, z0), (x0, y1, z0), (x0, y0, z0), (x1, y0, z0)],
        "south": [(x0, y1, z1), (x1, y1, z1), (x1, y0, z1), (x0, y0, z1)],
        "east": [(x1, y1, z1), (x1, y1, z0), (x1, y0, z0), (x1, y0, z1)],
        "west": [(x0, y1, z0), (x0, y1, z1), (x0, y0, z1), (x0, y0, z0)],
        "up": [(x0, y1, z0), (x1, y1, z0), (x1, y1, z1), (x0, y1, z1)],
        # down 的角点顺序与 tools/bake_parachute.py（已实机验证的 Bedrock 烘焙）保持一致
        "down": [(x0, y0, z1), (x1, y0, z1), (x1, y0, z0), (x0, y0, z0)],
    }


FACE_NORMAL = {
    "north": (0.0, 0.0, -1.0),
    "south": (0.0, 0.0, 1.0),
    "east": (1.0, 0.0, 0.0),
    "west": (-1.0, 0.0, 0.0),
    "up": (0.0, 1.0, 0.0),
    "down": (0.0, -1.0, 0.0),
}


def box_uv_rects(uv, size, layout):
    """Bedrock box uv → 逐面 (u, v, du, dv)。"""
    u, v = uv
    sx, sy, sz = size
    if layout == "A":
        # Blockbench：上行 [up][down]，下行 [east][north][south][west]
        return {
            "up": (u, v, sx, sz),
            "down": (u + sx, v, sx, sz),
            "east": (u, v + sz, sz, sy),
            "north": (u + sz, v + sz, sx, sy),
            "south": (u + sz + sx, v + sz, sx, sy),
            "west": (u + 2 * sz + sx, v + sz, sz, sy),
        }
    # 布局 B（另一种常见排布）：下行 [north][east][south][west]
    return {
        "north": (u, v, sx, sy),
        "east": (u + sx, v, sz, sy),
        "south": (u + sx + sz, v, sx, sy),
        "west": (u + 2 * sx + sz, v, sz, sy),
        "up": (u, v + sy, sx, sz),
        "down": (u + sx, v + sy, sx, sz),
    }


def face_rects(cube, layout):
    uv = cube.get("uv")
    if isinstance(uv, dict):
        out = {}
        for name, d in uv.items():
            out[name] = (float(d["uv"][0]), float(d["uv"][1]),
                         float(d["uv_size"][0]), float(d["uv_size"][1]))
        return out
    return box_uv_rects((float(uv[0]), float(uv[1])),
                        tuple(float(v) for v in cube["size"]), layout)


# ---------------------------------------------------------------- 贴图

def load_texture(path):
    from PIL import Image
    import numpy as np
    with Image.open(path) as im:
        arr = np.array(im.convert("RGBA"))
    return arr


def opaque_ratio(arr, rects):
    """给定面矩形列表，返回落在不透明 texel 上的面积占比（用于 box uv 布局判定）。"""
    h, w = arr.shape[:2]
    hit = 0
    total = 0
    for (u, v, du, dv) in rects:
        x0, x1 = sorted((u, u + du))
        y0, y1 = sorted((v, v + dv))
        x0 = int(max(0, min(w, math.floor(x0))))
        x1 = int(max(0, min(w, math.ceil(x1))))
        y0 = int(max(0, min(h, math.floor(y0))))
        y1 = int(max(0, min(h, math.ceil(y1))))
        if x1 <= x0 or y1 <= y0:
            continue
        patch = arr[y0:y1, x0:x1, 3]
        hit += int((patch > 0).sum())
        total += patch.size
    return (hit / total) if total else 0.0


def pick_box_uv_layout(arr, cubes):
    """box uv 只有 12 个 cube：按不透明覆盖率在两种排布里选更优者。"""
    score = {"A": 0.0, "B": 0.0}
    for c in cubes:
        if isinstance(c.get("uv"), dict):
            continue
        for layout in score:
            score[layout] += opaque_ratio(arr, face_rects(c, layout).values())
    best = max(score, key=lambda k: score[k])
    return best, score


def find_free_block(arr, size):
    """找一块 size×size 的全透明区域（给玻璃专用 texel 用）。"""
    h, w = arr.shape[:2]
    alpha = arr[:, :, 3]
    for y in range(0, h - size, size):
        for x in range(0, w - size, size):
            if (alpha[y:y + size, x:x + size] == 0).all():
                return x, y
    return None


def fill_transparent(arr, max_passes=96):
    """把 alpha==0 的 padding 用最近的不透明颜色回填（避免 cutout 抠出破洞）。"""
    import numpy as np
    out = arr.copy()
    mask = out[:, :, 3] == 0
    for _ in range(max_passes):
        if not mask.any():
            break
        filled = out.copy()
        new_mask = mask.copy()
        for dy, dx in ((0, 1), (0, -1), (1, 0), (-1, 0),
                       (1, 1), (1, -1), (-1, 1), (-1, -1)):
            shifted = np.roll(out, (dy, dx), axis=(0, 1))
            shifted_mask = np.roll(mask, (dy, dx), axis=(0, 1))
            # 边界环绕的 texel 直接丢弃
            if dy > 0:
                shifted_mask[:dy, :] = True
            elif dy < 0:
                shifted_mask[dy:, :] = True
            if dx > 0:
                shifted_mask[:, :dx] = True
            elif dx < 0:
                shifted_mask[:, dx:] = True
            take = mask & (~shifted_mask)
            filled[take] = shifted[take]
            new_mask[take] = False
        out = filled
        mask = new_mask
    if mask.any():
        opaque = out[out[:, :, 3] > 0]
        mean = opaque.mean(axis=0) if len(opaque) else [128, 128, 128, 255]
        out[mask] = np.array([int(mean[0]), int(mean[1]), int(mean[2]), 255], dtype=out.dtype)
    return out


# ---------------------------------------------------------------- 几何构建

def bone_chain(bones, name):
    """从最近父节点到根的 (pivot, rotation, name) 链。"""
    out = []
    b = bones.get(name)
    while b is not None:
        rot = b.get("rotation") or [0.0, 0.0, 0.0]
        if any(abs(float(v)) > 1.0e-9 for v in rot):
            out.append((tuple(float(v) for v in (b.get("pivot") or (0.0, 0.0, 0.0))),
                        [float(v) for v in rot], b["name"]))
        parent = b.get("parent")
        b = bones.get(parent) if parent else None
    return out


def gear_root_of(bones, name):
    """起落架 bone 归到它所属的根（FGear / LGear / RGear）。"""
    b = bones.get(name)
    while b is not None:
        if b["name"] in ("FGear", "LGear", "RGear"):
            return b
        parent = b.get("parent")
        b = bones.get(parent) if parent else None
    return None


# ---------------------------------------------------------------- Bedrock → MC 空间换算
#
# ⛔ 这一节是本脚本的正确性核心，取自 GeckoLib 4.8.6 的字节码（项目 libs/maven 内的
#    geckolib-fabric-1.20.1-4.8.6.jar，GeckoLib 与 Bedrock Edition 用同一套约定渲染
#    这种 geo.json）：
#
#    BakedModelFactory$Builtin.constructCube：
#        origin'   = (-(origin.x + size.x), origin.y, origin.z)      ← 立方体 X 镜像
#        pivot'    = (-pivot.x, pivot.y, pivot.z)                     ← 枢轴 X 镜像
#        rotation' = (toRadians(-rot.x), toRadians(-rot.y), toRadians(rot.z))
#    BakedModelFactory$Builtin.constructBone：
#        pivot'    = (-pivot.x, pivot.y, pivot.z)
#        rotation' = (-rot.x, -rot.y, rot.z)
#    RenderUtils.rotateMatrixAroundBone：
#        pose.mulPose(Z) → pose.mulPose(Y) → pose.mulPose(X)
#        ⇒ 顶点依次绕 X、Y、Z 旋转（矩阵 M·Rz·Ry·Rx）
#
#    漏掉「X 镜像」或「x/y 角度取反」会让多轴旋转的立方体全部错位 —— 2026-12-05
#    首版烘焙就是因此整机散乱（当时只试了 6 种旋转顺序，全部无效）。

def bedrock_point(p):
    """Bedrock 坐标 → MC 模型空间（X 镜像）。"""
    return (-p[0], p[1], p[2])


def bedrock_rotation(rot):
    """Bedrock 旋转角 → MC 旋转角（x / y 取反，z 不变）。"""
    return (-rot[0], -rot[1], rot[2])


def part_of_bone(bones, bone_name):
    """按 bone 归类部件；左右一律按**最终空间**（镜像后）的枢轴 x 符号判定。"""

    def final_x(name):
        return -float(bones[name]["pivot"][0])

    if bone_name == "cockpit":
        return "interior"
    if bone_name == "group3":
        return "canopy"
    if bone_name in ("BLFlap", "BRFlap"):
        return "stabR" if final_x(bone_name) > 0 else "stabL"
    if bone_name in ("VBLFlap", "VBRFlap"):
        return "rudderR" if final_x(bone_name) > 0 else "rudderL"
    if bone_name in ("LFlap", "LFlap2", "RFlap", "RFlap2"):
        return "flapR" if final_x(bone_name) > 0 else "flapL"
    root = gear_root_of(bones, bone_name)
    if root is not None:
        if root["name"] == "FGear":
            return "gearF"
        return "gearR" if final_x(root["name"]) > 0 else "gearL"
    return "body"


def build(rot_order, tex_arr, verify_doors=True):
    with open(os.path.join(SRC_DIR, "f-22.geo.json"), encoding="utf-8") as f:
        model = json.load(f)
    geo = model["minecraft:geometry"][0]
    bones = {b["name"]: b for b in geo["bones"]}

    all_cubes = [(b["name"], idx, c)
                 for b in geo["bones"]
                 for idx, c in enumerate(b.get("cubes", []))]
    layout, layout_score = pick_box_uv_layout(tex_arr, [c for _b, _i, c in all_cubes])
    print("box uv 布局判定：%s（不透明覆盖 A=%.3f B=%.3f）"
          % (layout, layout_score["A"], layout_score["B"]))

    door_lookup = {}
    for part, bone, idx, sign, hinge, desc in DOOR_SPECS:
        door_lookup[(bone, idx)] = (part, sign, hinge, desc)

    tris_by_part = {}
    door_report = []
    mirror_count = 0
    for bone_name, cube_idx, cube in all_cubes:
        raw_origin = tuple(float(v) for v in cube["origin"])
        size = tuple(float(v) for v in cube["size"])
        # GeckoLib：立方体在 MC 空间里 X 镜像 ⇒ min.x = -(origin.x + size.x)
        frm = (-(raw_origin[0] + size[0]), raw_origin[1], raw_origin[2])
        to = (frm[0] + size[0], frm[1] + size[1], frm[2] + size[2])
        rot = bedrock_rotation([float(v) for v in (cube.get("rotation") or [0.0, 0.0, 0.0])])
        piv = bedrock_point(tuple(float(v) for v in (cube.get("pivot") or cube["origin"])))
        chain = [(bedrock_point(bpiv), bedrock_rotation(brot), bn)
                 for bpiv, brot, bn in bone_chain(bones, bone_name)]
        mirror = bool(cube.get("mirror"))
        if mirror:
            mirror_count += 1

        def xf(p):
            q = apply_euler(p, rot, piv, rot_order)
            for bpiv, brot, _n in chain:
                q = apply_euler(q, brot, bpiv, rot_order)
            return q

        def xf_dir(d):
            q = apply_euler(d, rot, (0.0, 0.0, 0.0), rot_order)
            for _piv, brot, _n in chain:
                q = apply_euler(q, brot, (0.0, 0.0, 0.0), rot_order)
            return q

        part = part_of_bone(bones, bone_name)
        door = door_lookup.get((bone_name, cube_idx))
        if door is not None:
            part = door[0]

        rects = face_rects(cube, layout)
        corners_by_face = face_corners(frm, to)
        for fname, corners in corners_by_face.items():
            rect = rects.get(fname)
            if rect is None:
                continue
            u, v, du, dv = rect
            if mirror:
                # mirror：水平翻转（u 方向镜像）
                u, du = u + du, -du
            uvs = [(u, v), (u + du, v), (u + du, v + dv), (u, v + dv)]
            pts = [xf(c) for c in corners]
            n = norm(xf_dir(FACE_NORMAL[fname]))
            if dot(cross(sub(pts[1], pts[0]), sub(pts[2], pts[0])), n) < 0.0:
                pts = [pts[0], pts[3], pts[2], pts[1]]
                uvs = [uvs[0], uvs[3], uvs[2], uvs[1]]
            tris_by_part.setdefault(part, []).append(
                (pts[0], pts[1], pts[2], n, uvs[0], uvs[1], uvs[2]))
            tris_by_part.setdefault(part, []).append(
                (pts[0], pts[2], pts[3], n, uvs[0], uvs[2], uvs[3]))

        if door is not None:
            corners = [xf((frm[0] + dx, frm[1] + dy, frm[2] + dz))
                       for dx in (0, size[0]) for dy in (0, size[1]) for dz in (0, size[2])]
            mn = [min(p[k] for p in corners) for k in range(3)]
            mx = [max(p[k] for p in corners) for k in range(3)]
            _verify_door(door[0], door[2], door[1], mn, mx, verify_doors)
            door_report.append((door[0], door[3], door[1], door[2], mn, mx))
    print("mirror cube：%d / %d" % (mirror_count, len(all_cubes)))

    # ---- 定标：整机等比缩放到目标翼展，原点取水平包围盒中心 + 最低点 y=0
    gmn = [1e9] * 3
    gmx = [-1e9] * 3
    for tris in tris_by_part.values():
        for t in tris:
            for p in t[:3]:
                for k in range(3):
                    gmn[k] = min(gmn[k], p[k])
                    gmx[k] = max(gmx[k], p[k])
    scale = TARGET_SPAN / (gmx[0] - gmn[0])
    cx = (gmn[0] + gmx[0]) * 0.5
    cz = (gmn[2] + gmx[2]) * 0.5
    y0 = gmn[1]

    def conv(p):
        return ((p[0] - cx) * scale, (p[1] - y0) * scale, (p[2] - cz) * scale)

    print("源包围盒 x[%.2f,%.2f] y[%.2f,%.2f] z[%.2f,%.2f] → 缩放 %.5f"
          % (gmn[0], gmx[0], gmn[1], gmx[1], gmn[2], gmx[2], scale))
    print("成品尺寸：翼展 %.3f × 高 %.3f × 长 %.3f 格"
          % ((gmx[0] - gmn[0]) * scale, (gmx[1] - gmn[1]) * scale, (gmx[2] - gmn[2]) * scale))

    # ---- 枢轴与自转轴（模型空间，已缩放；枢轴同样做 Bedrock → MC 的 X 镜像）
    def bone_pivot(name):
        return conv(bedrock_point(tuple(float(v) for v in bones[name]["pivot"])))

    def final_x(name):
        return -float(bones[name]["pivot"][0])

    pivots = {"body": (0.0, 0.0, 0.0), "interior": (0.0, 0.0, 0.0), "canopy": (0.0, 0.0, 0.0)}
    axes = {"body": (0.0, 1.0, 0.0), "interior": (0.0, 1.0, 0.0), "canopy": (0.0, 1.0, 0.0)}
    pivots["gearF"] = bone_pivot("FGear")
    axes["gearF"] = (1.0, 0.0, 0.0)
    for src in ("LGear", "RGear"):
        dst = "gearR" if final_x(src) > 0 else "gearL"
        pivots[dst] = bone_pivot(src)
        axes[dst] = (0.0, 0.0, 1.0)
    for src, base, axis in (("BLFlap", "stab", (1.0, 0.0, 0.0)),
                            ("BRFlap", "stab", (1.0, 0.0, 0.0)),
                            ("VBLFlap", "rudder", (0.0, 1.0, 0.0)),
                            ("VBRFlap", "rudder", (0.0, 1.0, 0.0)),
                            ("LFlap", "flap", (1.0, 0.0, 0.0)),
                            ("RFlap", "flap", (1.0, 0.0, 0.0))):
        dst = base + ("R" if final_x(src) > 0 else "L")
        pivots[dst] = bone_pivot(src)
        axes[dst] = axis

    for part, desc, sign, hinge, mn, mx in door_report:
        if hinge == "outer":
            # 铰链在舱门外缘（远离中线一侧），沿 Z 轴
            hx = mx[0] if sign > 0 else mn[0]
            hy = (mn[1] + mx[1]) * 0.5
        else:
            # 侧面竖直舱门：铰链在下缘
            hx = (mn[0] + mx[0]) * 0.5
            hy = mn[1]
        hz = (mn[2] + mx[2]) * 0.5
        pivots[part] = conv((hx, hy, hz))
        axes[part] = (0.0, 0.0, 1.0)
        print("舱门 %-10s %s：源 x[%.1f,%.1f] y[%.1f,%.1f] z[%.1f,%.1f] → 枢轴 %s"
              % (part, desc, mn[0], mx[0], mn[1], mx[1], mn[2], mx[2],
                 tuple(round(v, 3) for v in pivots[part])))

    return tris_by_part, conv, pivots, axes, scale


def pack(tris_by_part, conv, pivots, axes, tex_w, tex_h, glass_uv):
    parts = []
    total = 0
    for name in sorted(tris_by_part):
        tris = tris_by_part[name]
        data = []
        for (p0, p1, p2, n, uv0, uv1, uv2) in tris:
            for p, uv in ((p0, uv0), (p1, uv1), (p2, uv2)):
                q = conv(p)
                if name == "canopy" and glass_uv is not None:
                    uv = glass_uv
                data.extend((
                    round(q[0], 5), round(q[1], 5), round(q[2], 5),
                    round(uv[0] / tex_w, 5), round(uv[1] / tex_h, 5),
                    round(n[0], 5), round(n[1], 5), round(n[2], 5),
                ))
        parts.append({
            "name": name,
            "pivot": [round(v, 5) for v in pivots.get(name, (0.0, 0.0, 0.0))],
            "axis": [round(v, 5) for v in axes.get(name, (0.0, 1.0, 0.0))],
            "tris": len(tris),
            "data": data,
        })
        total += len(tris)
    return parts, total


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--rot-order", default=DEFAULT_ROT_ORDER,
                    choices=["xyz", "xzy", "yxz", "yzx", "zxy", "zyx"])
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--out-mesh", default=None, help="覆盖输出网格路径（调试用）")
    ap.add_argument("--out-tex", default=None, help="覆盖输出贴图路径（调试用）")
    ap.add_argument("--no-door-verify", action="store_true",
                    help="跳过舱门几何自检（仅用于旋转顺序标定等调试场景）")
    args = ap.parse_args()

    tex_src = os.path.join(SRC_DIR, "f-22.png")
    tex_arr = load_texture(tex_src)
    tex_h, tex_w = tex_arr.shape[:2]

    tris_by_part, conv, pivots, axes, scale = build(args.rot_order, tex_arr,
                                                  verify_doors=not args.no_door_verify)

    # ---- 玻璃专用 texel：找一块全透明区域涂玻璃色，canopy 的 UV 全部重映射到它
    block = find_free_block(tex_arr, GLASS_BLOCK)
    glass_uv = None
    out_arr = tex_arr.copy()
    if block is None:
        print("⚠ 找不到 %d×%d 全透明区域，canopy 保留原始 UV" % GLASS_BLOCK)
    else:
        gx, gy = block
        out_arr[gy:gy + GLASS_BLOCK, gx:gx + GLASS_BLOCK] = GLASS_RGBA
        glass_uv = ((gx + GLASS_BLOCK * 0.5) / tex_w, (gy + GLASS_BLOCK * 0.5) / tex_h)
        print("玻璃 texel：(%d,%d)+%d² → UV (%.5f, %.5f)"
              % (gx, gy, GLASS_BLOCK, glass_uv[0], glass_uv[1]))

    filled = fill_transparent(out_arr)

    parts, total = pack(tris_by_part, conv, pivots, axes, tex_w, tex_h, glass_uv)
    for p in parts:
        print("  部件 %-10s 三角形 %5d  枢轴 %s  轴 %s"
              % (p["name"], p["tris"], p["pivot"], p["axis"]))
    print("合计 %d 部件 / %d 三角形" % (len(parts), total))

    if args.dry_run:
        return

    mesh_path = args.out_mesh or os.path.join(OUT_ENTITY, "f22_mesh.json")
    tex_path = args.out_tex or os.path.join(OUT_TEX, "f22.png")
    os.makedirs(os.path.dirname(mesh_path), exist_ok=True)
    os.makedirs(os.path.dirname(tex_path), exist_ok=True)
    doc = {"texW": tex_w, "texH": tex_h, "parts": parts}
    with open(mesh_path, "w", encoding="utf-8") as f:
        json.dump(doc, f, separators=(",", ":"))

    from PIL import Image
    Image.fromarray(filled, "RGBA").save(tex_path)
    print("写出 %s（%.1f KB）与 %s"
          % (os.path.relpath(mesh_path, ROOT), os.path.getsize(mesh_path) / 1024.0,
             os.path.relpath(tex_path, ROOT)))


if __name__ == "__main__":
    main()
