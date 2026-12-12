#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""icbm_plume_preview.py —— 尾羽片元着色器的 CPU 复现预览（零第三方依赖）。

这不是游戏截图：脚本按 icbm_plume.fsh 的同一套公式（噪声侵蚀、温度配色、
马赫钻石驻波、体积包络、加色/普通混合）逐像素计算，用于在上机前验证
配色与形态没有跑偏。真实几何由 IcbmPlumeFx 在 GPU 上生成，本图只做
「一帧发射场景」的近似合成。

运行：python tools/icbm_plume_preview.py
输出：_tmp_model_preview/icbm_plume_preview.png
"""
import math
import os
import struct
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)
NS = "chinas-heavy-duty-steel-vehicles"
TEX = os.path.join(ROOT, "src", "main", "resources", "assets", NS,
                   "textures", "entity", "icbm_plume.png")
OUT = artifact_path("previews", "icbm_plume_preview.png", subdir="icbm-tel")

W, H = 720, 480
N = 256
TIME = 1200.0  # 对应 shader 的 GameTime * 2400


# ---------------------------------------------------------------- 贴图
def load_texture(path):
    with open(path, "rb") as f:
        blob = f.read()
    pos = 8
    idat = bytearray()
    while pos < len(blob):
        ln = struct.unpack(">I", blob[pos:pos + 4])[0]
        tag = blob[pos + 4:pos + 8]
        if tag == b"IDAT":
            idat += blob[pos + 8:pos + 8 + ln]
        pos += 12 + ln
    raw = zlib.decompress(bytes(idat))
    stride = 1 + 4 * N
    assert len(raw) == stride * N, "贴图 IDAT 截断"
    ch = [bytearray(N * N) for _ in range(4)]
    for y in range(N):
        base = y * stride + 1
        for x in range(N):
            p = base + 4 * x
            i = y * N + x
            ch[0][i] = raw[p]
            ch[1][i] = raw[p + 1]
            ch[2][i] = raw[p + 2]
            ch[3][i] = raw[p + 3]
    return ch


TEX_CH = None


def sample(u, v, channel):
    """最近邻采样，u/v 可为任意实数（fract 平铺由调用方处理）。"""
    x = int(u * N) % N
    y = int(v * N) % N
    return TEX_CH[channel][y * N + x] / 255.0


def clamp(x, a=0.0, b=1.0):
    return a if x < a else (b if x > b else x)


def smoothstep(a, b, x):
    t = clamp((x - a) / (b - a))
    return t * t * (3.0 - 2.0 * t)


def fract(x):
    return x - math.floor(x)


# ---------------------------------------------------------------- 画布
canvas = [0.0] * (W * H * 3)


def put(x, y, r, g, b):
    i = (y * W + x) * 3
    canvas[i] = clamp(r)
    canvas[i + 1] = clamp(g)
    canvas[i + 2] = clamp(b)


def blend(x, y, r, g, b, a):
    i = (y * W + x) * 3
    canvas[i] = clamp(canvas[i] * (1 - a) + r * a)
    canvas[i + 1] = clamp(canvas[i + 1] * (1 - a) + g * a)
    canvas[i + 2] = clamp(canvas[i + 2] * (1 - a) + b * a)


def add(x, y, r, g, b, a):
    i = (y * W + x) * 3
    canvas[i] = clamp(canvas[i] + r * a)
    canvas[i + 1] = clamp(canvas[i + 1] + g * a)
    canvas[i + 2] = clamp(canvas[i + 2] + b * a)


def background():
    for y in range(H):
        t = y / H
        # 夜空 → 地平线暖光 → 暗地面
        if t < 0.78:
            k = t / 0.78
            r = 0.035 + 0.10 * k * k
            g = 0.045 + 0.09 * k * k
            b = 0.075 + 0.10 * k * k
        else:
            k = (t - 0.78) / 0.22
            r = 0.135 - 0.07 * k
            g = 0.135 - 0.08 * k
            b = 0.175 - 0.10 * k
        for x in range(W):
            glow = math.exp(-((x - W * 0.5) / 300.0) ** 2) * 0.045
            put(x, y, r + glow, g + glow * 0.7, b + glow * 0.3)


# ---------------------------------------------------------------- shader 复现
def shade_smoke(u, v, layer, heat, age, seed, alpha):
    """icbm_plume.fsh 的烟/尘分支。返回 (r,g,b,a)，a<=0 表示丢弃。"""
    if u < 0 or u > 1 or v < 0 or v > 1:
        return None
    flowx = math.sin(TIME * 0.010 + seed * 17.0) * 0.030
    flowy = math.cos(TIME * 0.008 + seed * 23.0) * 0.030
    tex_a = sample(clamp(u + flowx), clamp(v + flowy), 3)
    q1 = (fract(u * 2.13 + seed * 0.37), fract(v * 2.13 - TIME * 0.0019))
    q2 = (fract(u * 4.27 - TIME * 0.0027), fract(v * 4.27 - seed * 0.21))
    q3 = (fract(u * 8.11 + seed * 0.71), fract(v * 8.11 + TIME * 0.0033))
    d1 = sample(q1[0], q1[1], 0)
    # 低频作域扭曲扰动中频（对应 shader 的 q2w）：伪卷曲、零额外采样
    q2w = (fract(q2[0] + (d1 - 0.5)), fract(q2[1] + (d1 - 0.5) * 0.6))
    density = (d1 * 0.56
               + sample(q2w[0], q2w[1], 1) * 0.30
               + sample(q3[0], q3[1], 2) * 0.14)
    erosion = 0.10 + 0.46 * age
    erode = smoothstep(erosion, erosion + 0.32, density)
    radial = math.hypot(u - 0.5, v - 0.5) * 2.0
    edge = 1.0 - smoothstep(0.30, 1.02, radial)
    top_light = 0.72 + 0.34 * (1.0 - clamp(v))
    if layer == 5:
        col = (0.82, 0.88, 0.97)
        col = tuple(c * (0.82 + 0.18 * density) for c in col)
    elif layer == 3:
        k = heat * 0.72
        col = (0.19 + (0.64 - 0.19) * k, 0.19 + (0.42 - 0.19) * k,
               0.20 + (0.27 - 0.20) * k)
        glow = 0.30 * heat * smoothstep(0.15, 0.85, 1.0 - v)
        col = (col[0] + glow, col[1] + glow * 0.33, col[2] + glow * 0.10)
        # 贴地扩散的环形锋面：尘云外缘更密更亮
        ring = smoothstep(0.34, 0.58, radial) * (1.0 - smoothstep(0.74, 1.04, radial))
        col = tuple(c * (0.84 + 0.30 * ring) for c in col)
        col = tuple(c * top_light * (0.82 + 0.18 * density) for c in col)
    else:
        k = smoothstep(0.05, 0.78, heat)
        col = (0.27 + (0.90 - 0.27) * k, 0.28 + (0.78 - 0.28) * k,
               0.30 + (0.64 - 0.30) * k)
        white = smoothstep(0.74, 1.0, heat) * 0.62
        col = tuple(c + (target - c) * white for c, target in
                    zip(col, (1.00, 0.96, 0.88)))
        col = tuple(c * top_light * (0.80 + 0.20 * density) for c in col)
    lobe_mask = smoothstep(0.28, 0.86, d1)
    if layer == 3:
        a = (tex_a * edge * (0.18 + 0.82 * erode) * alpha
             * (0.88 + 0.26 * ring) * (0.80 + 0.30 * lobe_mask) * (1.0 - 0.30 * age))
    else:
        a = (tex_a * edge * (0.18 + 0.82 * erode) * alpha
             * (0.80 + 0.34 * lobe_mask) * (1.0 - 0.30 * age))
    if a < 0.008:
        return None
    return col[0], col[1], col[2], clamp(a)


def draw_puff(cx, cy, size, layer, heat, age, seed, alpha):
    """相机朝向 billboard 的屏幕近似：旋转后的椭圆包围盒 + shader 片元。"""
    rot = seed * 6.2831855 + age * 9.0
    cs, sn = math.cos(rot), math.sin(rot)
    sw = size * (0.80 + 0.40 * seed)
    sh = size * (1.90 - (0.80 + 0.40 * seed))
    reach = math.hypot(sw, sh)
    x0 = max(0, int(cx - reach))
    x1 = min(W - 1, int(cx + reach))
    y0 = max(0, int(cy - reach))
    y1 = min(H - 1, int(cy + reach))
    for y in range(y0, y1 + 1):
        dy = y - cy
        for x in range(x0, x1 + 1):
            dx = x - cx
            # 逆旋转回 billboard 局部坐标
            lu = (dx * cs + dy * sn) / (2 * sw) + 0.5
            lv = (-dx * sn + dy * cs) / (2 * sh) + 0.5
            if lu < 0 or lu > 1 or lv < 0 or lv > 1:
                continue
            out = shade_smoke(lu, lv, layer, heat, age, seed, alpha)
            if out:
                blend(x, y, out[0], out[1], out[2], out[3])


def shade_flame(u, t, layer, strength, seed, alpha):
    """icbm_plume.fsh 的火焰分支（把锥壳沿视线积分近似成一张 billboard）。

    与 GLSL 逐项对应：低频 lobe 调制 / 中频为主条纹 / 递增节距的激波节 /
    贴喷口 bloom / 白热→橙→暗红三段温度梯度 / 尾端余烬稀薄。
    """
    lobe = sample(fract(u * 1.15 + seed * 2.70),
                  fract(t * 0.55 - TIME * 0.006), 0)
    f1u = fract(u * 2.5 + seed * 5.3)
    f1v = fract(t * 1.4 - TIME * (0.010 + 0.014 * strength))
    f2u = fract(u * 5.5 - TIME * (0.018 + 0.020 * strength))
    f2v = fract(t * 3.1 - seed * 1.7)
    streak = sample(f1u, f1v, 1) * 0.80 + sample(f2u, f2v, 2) * 0.20
    env = (1.0 - t) ** 1.15

    # 激波节：节距沿轴递增、幅度 exp(-1.9t)
    phase = t * 26.0 + t * t * 12.0 - TIME * 0.030 + seed * 6.0
    gain = 1.00 if layer == 0 else (0.18 if layer == 1 else 0.10)
    diamond = gain * (max(math.sin(phase), 0.0) ** 7) \
        * smoothstep(0.04, 0.16, t) * math.exp(-t * 1.9) \
        * (0.45 + 0.55 * strength) * 1.30
    bloom = math.exp(-t * 16.0) * (0.36 + 0.64 * strength)

    if layer == 0:
        white_hot = tuple(a + (b - a) * strength for a, b in
                          zip((0.78, 0.88, 1.00), (1.00, 0.99, 0.94)))
        orange = tuple(a + (b - a) * strength for a, b in
                       zip((1.00, 0.52, 0.12), (1.00, 0.74, 0.30)))
        col = tuple(a + (b - a) * smoothstep(0.12, 0.52, t)
                    for a, b in zip(white_hot, orange))
        k = smoothstep(0.62, 1.00, t)
        col = tuple(a + (b - a) * k for a, b in zip(col, (0.36, 0.09, 0.03)))
    else:
        outer = tuple(a + (b - a) * strength for a, b in
                      zip((1.00, 0.44, 0.08), (1.00, 0.70, 0.26)))
        k = smoothstep(0.30, 0.92, t)
        col = tuple(a + (b - a) * k for a, b in zip(outer, (0.26, 0.06, 0.02)))

    col = tuple(c * (0.72 + 0.46 * lobe) for c in col)
    col = (col[0] + diamond,
           col[1] + diamond * 0.90,
           col[2] + diamond * 0.66)
    col = (col[0] + bloom * 0.92, col[1] + bloom * 0.96, col[2] + bloom)
    flicker = 0.90 + 0.10 * math.sin(TIME * 0.90 + seed * 37.0 + u * 6.0)
    col = tuple(c * flicker for c in col)

    # 体积厚度：中心比轮廓亮；横向软边模拟圆锥壳的视线积分（避免矩形硬边）
    radial = abs(u - 0.5) * 2.0
    thick = 0.55 + 0.45 * (1.0 - radial) ** 0.6
    lateral = 1.0 - smoothstep(0.55, 1.0, radial)
    a = (env * (0.46 + 0.54 * streak) * alpha * thick
         + diamond * 0.26 + bloom * 0.30)
    a *= 0.85 + 0.35 * lobe
    a *= 1.0 - 0.45 * smoothstep(0.70, 1.00, t)
    return col[0], col[1], col[2], clamp(a * lateral)


def draw_flame(cx, y_top, length, half_width, strength, seed):
    for y in range(int(y_top), min(H, int(y_top + length))):
        t = (y - y_top) / length
        profile = (0.85 + 0.75 * t) * (1.0 - 0.80 * t ** 1.30)
        w = half_width * profile
        for x in range(max(0, int(cx - w)), min(W, int(cx + w) + 1)):
            for layer, scale, a in ((1, 1.0, 0.42), (0, 0.50, 0.74)):
                ww = w * scale
                if abs(x - cx) > ww:
                    continue
                uu = (x - (cx - ww)) / max(1.0, 2 * ww)
                out = shade_flame(uu, t, layer, strength, seed, a)
                # 真实渲染里圆锥壳正反两面 + 10 环 × 12 边会多次叠亮；
                # 这里用一张 billboard 近似，因此不额外打折
                add(x, y, out[0], out[1], out[2], out[3] * 0.95)


# ---------------------------------------------------------------- 场景
def hash01(i, salt):
    h = i * 0x9E3779B9 + salt * 0x85EBCA6B
    h ^= h >> 16
    h *= 0x7FEB352D
    h &= 0xFFFFFFFF
    h ^= h >> 15
    return (h & 0x7FFFFFFF) / float(0x7FFFFFFF)


def scene():
    background()
    cx = W * 0.5
    # 1) 空中烟柱：从弹尾向下越来越老、越大、越冷（与 Trail 的 age 语义一致）
    # 高空风切变方向（对应 Trail#windX/windZ）：整条柱子在顶部弯出去
    # 预览是 2D 投影：把 3D 风矢量投影到「屏幕右轴」，再按 45° 视角取一个
    # 有代表性的可见分量（真实游戏里弯向哪个方向取决于观察方位，这是合理的）。
    wind_a = hash01(7, 71) * math.pi * 2.0
    wind_mag = 0.55 + 0.45 * hash01(7, 73)
    wind_x = (1.0 if math.cos(wind_a) >= 0.0 else -1.0) * wind_mag * 22.0 * 4.0
    wind_z = math.sin(wind_a) * wind_mag
    puffs = []
    for i in range(84):
        f = i / 83.0
        age = 0.06 + 0.88 * f
        cy = 232.0 + 228.0 * f
        size = 18.0 + 66.0 * f
        # 与 emitTrailSmoke 同式：横向散布 ≈ age×2.6 格，风切变 ≈ age²×22 格。
        # 旧预览把散布画成 18+80f（远大于实现值），把切变的弯头压没了。
        scatter_px = age * 2.6 * 4.0
        shear = (age * age) * wind_x
        px = cx + (hash01(i, 11) - 0.5) * scatter_px + shear
        heat = (1.0 - age) * 0.92
        alpha = 0.52 * (1.0 - age) * (1.0 - 0.45 * age)
        puffs.append((px, cy, size, 2, heat, age,
                      hash01(i, 13) * 0.9, alpha * 4.0))
    # 由老到新绘制
    for p in reversed(puffs):
        draw_puff(*p)

    # 2) 发射台尘云：贴地外翻的暖褐烟环
    for i in range(30):
        h1, h2, h3 = hash01(i, 31), hash01(i, 32), hash01(i, 33)
        ang = 2 * math.pi * (h1 + i * 0.6180339887)
        rr = 120.0 * (0.42 + 0.72 * h2)
        px = cx + math.cos(ang) * rr
        py = 446.0 + h3 * 18.0 - abs(math.sin(ang)) * 10.0
        size = 30.0 + 26.0 * h3
        draw_puff(px, py, size, 3, 0.45, 0.42, h2, 0.72)

    # 3) 双层锥焰（加色）
    draw_flame(cx, 196.0, 190.0, 44.0, 1.0, 0.31)

    # 4) 弹体剪影
    for y in range(58, 196):
        half = 9.0 if y < 92 else 10.0
        if y < 92:
            half = 10.0 * (y - 58) / 34.0
        for x in range(int(cx - half), int(cx + half) + 1):
            shade = 0.62 + 0.22 * (1.0 - (x - (cx - half)) / max(1.0, 2 * half))
            blend(x, y, shade * 0.86, shade * 0.89, shade * 0.94, 0.97)


def write_png(path):
    raw = bytearray()
    for y in range(H):
        raw.append(0)
        base = y * W * 3
        for x in range(W):
            i = base + x * 3
            raw += bytes((int(clamp(canvas[i]) * 255),
                          int(clamp(canvas[i + 1]) * 255),
                          int(clamp(canvas[i + 2]) * 255)))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", W, H, 8, 2, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
           + chunk(b"IEND", b""))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(png)
    # 写后校验：解码 IDAT 并逐行确认 filter=0
    pos = 8
    idat = bytearray()
    while pos < len(png):
        ln = struct.unpack(">I", png[pos:pos + 4])[0]
        if png[pos + 4:pos + 8] == b"IDAT":
            idat += png[pos + 8:pos + 8 + ln]
        pos += 12 + ln
    dec = zlib.decompress(bytes(idat))
    assert len(dec) == (1 + 3 * W) * H, "预览 PNG IDAT 截断"
    for y in range(H):
        assert dec[y * (1 + 3 * W)] == 0
    print("[preview] %dx%d -> %s (%d KB)" %
          (W, H, os.path.relpath(path, ROOT), len(png) // 1024))


def main():
    global TEX_CH
    TEX_CH = load_texture(TEX)
    scene()
    write_png(OUT)


if __name__ == "__main__":
    main()
