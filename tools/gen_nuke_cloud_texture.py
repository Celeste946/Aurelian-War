"""生成核爆蘑菇云使用的软烟团贴图（512x512 RGBA，可重复旋转/缩放）。

运行：
    python tools/gen_nuke_cloud_texture.py

输出：
    src/main/resources/assets/chinas-heavy-duty-steel-vehicles/textures/entity/nuke_cloud.png
"""
from pathlib import Path

import numpy as np
from PIL import Image

SIZE = 512
SEED = 20261024
OUT = (Path(__file__).resolve().parent.parent
       / "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/textures/entity/nuke_cloud.png")


def smoothstep(a, b, x):
    t = np.clip((x - a) / (b - a), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def value_noise(rng, cells, x, y):
    """双线性插值的 value noise，x/y ∈ [-1, 1]。"""
    g = rng.random((cells + 1, cells + 1)).astype(np.float32)
    fx = (x + 1.0) * 0.5 * cells
    fy = (y + 1.0) * 0.5 * cells
    ix = np.floor(fx).astype(np.int32)
    iy = np.floor(fy).astype(np.int32)
    tx = fx - ix
    ty = fy - iy
    tx = tx * tx * (3.0 - 2.0 * tx)
    ty = ty * ty * (3.0 - 2.0 * ty)
    ix = np.clip(ix, 0, cells - 1)
    iy = np.clip(iy, 0, cells - 1)
    a = g[iy, ix]
    b = g[iy, ix + 1]
    c = g[iy + 1, ix]
    d = g[iy + 1, ix + 1]
    return (a * (1 - tx) + b * tx) * (1 - ty) + (c * (1 - tx) + d * tx) * ty


def fbm(rng, x, y, octaves, base_cells):
    total = np.zeros_like(x, dtype=np.float32)
    amp = 0.5
    cells = base_cells
    norm = 0.0
    for _ in range(octaves):
        total += amp * value_noise(rng, cells, x, y)
        norm += amp
        amp *= 0.5
        cells *= 2
    return total / norm


def main():
    rng = np.random.default_rng(SEED)
    yy, xx = np.mgrid[0:SIZE, 0:SIZE].astype(np.float32)
    x = (xx + 0.5) / SIZE * 2.0 - 1.0
    y = (yy + 0.5) / SIZE * 2.0 - 1.0
    r = np.sqrt(x * x + y * y)

    large = fbm(rng, x, y, 5, 3)
    medium = fbm(rng, x, y, 4, 7)
    fine = fbm(rng, x, y, 4, 14)

    # 不规则的球状边界：半径受低频噪声扰动，边缘拉出絮状
    edge_r = 0.58 + (large - 0.5) * 0.30 + (medium - 0.5) * 0.12
    edge = 1.0 - smoothstep(edge_r - 0.12, 1.02, r + (fine - 0.5) * 0.08)

    # 中心密、边缘薄；再挖出一些孔洞/丝缕
    dens = (0.30 + 0.70 * large) * (0.55 + 0.45 * medium)
    dens *= smoothstep(0.10, 0.46, medium * 0.65 + fine * 0.35)
    alpha = edge * dens
    alpha = np.clip(alpha, 0.0, 1.0) ** 0.82

    # 灰度细节：顶点色负责冷暖，贴图只提供密度/明暗层次
    gray = 0.72 + 0.28 * np.clip(large * 0.6 + fine * 0.4, 0.0, 1.0)
    # 中心略亮，边缘压暗，增加体积感
    gray *= 0.88 + 0.12 * (1.0 - np.clip(r, 0.0, 1.0))
    rgb = np.stack([gray, gray, gray], axis=-1)
    rgba = np.concatenate([rgb, alpha[..., None]], axis=-1)
    img = Image.fromarray((np.clip(rgba, 0.0, 1.0) * 255.0 + 0.5).astype(np.uint8), "RGBA")

    OUT.parent.mkdir(parents=True, exist_ok=True)
    img.save(OUT)
    print(f"wrote {OUT} ({OUT.stat().st_size} bytes, {SIZE}x{SIZE})")


if __name__ == "__main__":
    main()
