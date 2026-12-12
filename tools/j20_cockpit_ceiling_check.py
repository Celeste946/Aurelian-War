#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 座舱内视角射线渲染对比（修复前 / 修复后）。

从真实眼位 `COCKPIT_EYE_OFFSET = (0, 2.00, −3.80)` 平视发射射线，只对座舱相关
部件求交（interior / interiorPanel / canopy / canopyFrame），按贴图颜色 + 简易
光照着色：

  * BEFORE：包含 interior 的 tri10/tri11（眼位正上方 0.1 格的水平内衬面）
            + canopy tint (58,78,96) 压暗 → 顶部是一块深褐色不透明板
  * AFTER ：剔除该水平面片 + canopy tint 改白 → 顶部是半透明座舱盖玻璃

用法：
    python tools/j20_cockpit_ceiling_check.py   # → build/j20_cockpit_ceiling.png
"""

import json
import math
import os

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)

from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MESH = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/entity/j20_mesh.json")
TEX_DIR = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/textures/entity")
OUT = artifact_path("previews", "j20_cockpit_ceiling.png", subdir="j20")

W, H = 200, 112
FOV = 70.0
CAM = (0.0, 2.00, -3.80)
# 光照：与项目 minecraft_mix_light 同量级（上方主光 + 下方补光），下限 0.4
LIGHT = (0.30, 1.00, -0.42)
LIGHT2 = (-0.20, -1.00, 0.35)


def norm(v):
    ln = math.sqrt(sum(c * c for c in v)) or 1.0
    return tuple(c / ln for c in v)


L1 = norm(LIGHT)
L2 = norm(LIGHT2)

mesh = json.load(open(MESH, encoding="utf-8"))
TEX = {
    "interior": Image.open(os.path.join(TEX_DIR, "j20_interior.png")).convert("RGBA"),
    "interiorPanel": Image.open(os.path.join(TEX_DIR, "j20_interior.png")).convert("RGBA"),
    "canopy": Image.open(os.path.join(TEX_DIR, "j20.png")).convert("RGBA"),
    "canopyFrame": Image.open(os.path.join(TEX_DIR, "j20.png")).convert("RGBA"),
}


def collect(skip_ceiling):
    out = []
    for part in mesh["parts"]:
        if part["name"] not in TEX:
            continue
        d = part["data"]
        n = len(d) // 24
        for t in range(n):
            if skip_ceiling and part["name"] == "interior" and t in (10, 11):
                continue
            base = t * 24
            v = []
            for i in range(3):
                o = base + i * 8
                v.append(((d[o], d[o + 1], d[o + 2]), (d[o + 3], d[o + 4]),
                          (d[o + 5], d[o + 6], d[o + 7])))
            out.append((part["name"], t, v))
    return out


def ray_tri(o, dv, a, b, c):
    e1 = (b[0] - a[0], b[1] - a[1], b[2] - a[2])
    e2 = (c[0] - a[0], c[1] - a[1], c[2] - a[2])
    h = (dv[1] * e2[2] - dv[2] * e2[1], dv[2] * e2[0] - dv[0] * e2[2], dv[0] * e2[1] - dv[1] * e2[0])
    det = e1[0] * h[0] + e1[1] * h[1] + e1[2] * h[2]
    if abs(det) < 1e-9:
        return None
    inv = 1.0 / det
    s = (o[0] - a[0], o[1] - a[1], o[2] - a[2])
    u = (s[0] * h[0] + s[1] * h[1] + s[2] * h[2]) * inv
    if u < 0 or u > 1:
        return None
    q = (s[1] * e1[2] - s[2] * e1[1], s[2] * e1[0] - s[0] * e1[2], s[0] * e1[1] - s[1] * e1[0])
    v = (dv[0] * q[0] + dv[1] * q[1] + dv[2] * q[2]) * inv
    if v < 0 or u + v > 1:
        return None
    t = (e2[0] * q[0] + e2[1] * q[1] + e2[2] * q[2]) * inv
    return (t, u, v) if t > 0.01 else None


def shade(part, tri_index, hit, tri, tint, alpha_mul):
    t, u, v = hit
    p0, uv0, n0 = tri[0]
    p1, uv1, _ = tri[1]
    p2, uv2, _ = tri[2]
    uu = uv0[0] + (uv1[0] - uv0[0]) * u + (uv2[0] - uv0[0]) * v
    vv = uv0[1] + (uv1[1] - uv0[1]) * u + (uv2[1] - uv0[1]) * v
    tex = TEX[part]
    x = min(tex.size[0] - 1, max(0, int(uu * tex.size[0])))
    y = min(tex.size[1] - 1, max(0, int(vv * tex.size[1])))
    r, g, b, a = tex.getpixel((x, y))
    # 光照（与项目 minecraft_mix_light 同式：两个方向，各 0.6，下限 0.4）
    n = norm(n0)
    extra_light = int(tri_index)  # noqa: F841  (保留索引便于扩展)
    d1 = max(0.0, n[0] * L1[0] + n[1] * L1[1] + n[2] * L1[2])
    d2 = max(0.0, n[0] * L2[0] + n[1] * L2[1] + n[2] * L2[2])
    lum = max(0.4, d1 * 0.6 + d2 * 0.6 + 0.4)
    r = min(255, int(r * lum * tint[0] / 255))
    g = min(255, int(g * lum * tint[1] / 255))
    b = min(255, int(b * lum * tint[2] / 255))
    alpha = a * alpha_mul / 255.0
    return r, g, b, alpha


def render(skip_ceiling, canopy_tint):
    tris = collect(skip_ceiling)
    img = Image.new("RGB", (W, H))
    px = img.load()
    focal = (H * 0.5) / math.tan(math.radians(FOV * 0.5))
    for py in range(H):
        for pxx in range(W):
            # 天空渐变（画面上方亮、地平线附近更亮）
            k = py / H
            sky = (int(120 + 70 * (1 - k)), int(175 + 50 * (1 - k)), int(225 + 25 * (1 - k)))
            dv = norm(((pxx - W * 0.5) / focal, -(py - H * 0.5) / focal, -1.0))
            best = None
            for part, t_idx, tri in tris:
                hit = ray_tri(CAM, dv, tri[0][0], tri[1][0], tri[2][0])
                if hit and (best is None or hit[0] < best[0][0]):
                    best = (hit, part, t_idx, tri)
            color = sky
            if best:
                hit, part, t_idx, tri = best
                if part == "canopy":
                    tint, amul = canopy_tint, 1.0
                elif part == "canopyFrame":
                    tint, amul = (255, 255, 255), 95 / 255.0
                elif part == "interiorPanel":
                    tint, amul = (255, 255, 255), 1.0
                else:
                    tint, amul = (255, 255, 255), 1.0
                r, g, b, a = shade(part, t_idx, hit, tri, tint, amul)
                a = min(1.0, max(0.0, a))
                color = (int(r * a + sky[0] * (1 - a)),
                         int(g * a + sky[1] * (1 - a)),
                         int(b * a + sky[2] * (1 - a)))
            px[pxx, py] = color
    return img


def main():
    before = render(skip_ceiling=False, canopy_tint=(58, 78, 96))
    after = render(skip_ceiling=True, canopy_tint=(255, 255, 255))

    gap = 8
    sheet = Image.new("RGB", (W * 2 + gap * 3, H + gap * 2 + 18), (16, 18, 20))
    sheet.paste(before, (gap, gap))
    sheet.paste(after, (W + gap * 2, gap))
    d = ImageDraw.Draw(sheet)
    d.text((gap + 4, gap + H + 3), "BEFORE  ceiling panel (tri10/11) + dark tint", fill=(230, 120, 100))
    d.text((W + gap * 2 + 4, gap + H + 3), "AFTER  ceiling removed + white tint", fill=(130, 220, 150))
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    sheet = sheet.resize((sheet.width * 2, sheet.height * 2), Image.NEAREST)
    sheet.save(OUT)
    print("OK ->", OUT, sheet.size)


if __name__ == "__main__":
    main()
