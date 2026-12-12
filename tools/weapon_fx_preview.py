#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""武器特效离线预览（弹着 / 常规弹爆炸 / 炮口焰）。

为什么需要它
------------
这三类特效全部是「纯客户端、逐渲染帧推进」的粒子：尺寸曲线、alpha 曲线、
颜色插值、图集帧选取、混合方式（加色 / alpha）任何一项写错，在游戏里都表现为
「一团糊」或「看不见」，而编译期与顶点探针都查不出来。这里把 Java 侧的数学
逐项复刻到 Python，用**真实的贴图**（flare_glow / exhaust_smoke）合成出图，
先在离线环境里把观感调对，再上机。

复刻来源（改 Java 时必须同步改这里）
------------------------------------
- ``FxParticles.advance``：``f = drag ** dt``；``vy = vy*f - gravity*dt``；``pos += v*dt``
- ``FxParticles.quad``：``t = age/life``；``fadeOut = (1-t) ** fadePow``；
  ``fadeIn = min(1, t/fadeIn)``；``a = alpha*fadeIn*fadeOut``；
  ``size = size0 + (size1-size0)*t``；颜色线性插值；
  烟雾帧 ``round(frame0 + (frame1-frame0)*t)`` 钳到 0..17
- 图集：18 帧 / 6 列 / 帧 16px / 留白 2px（120×60）
- ``DetonationFx.emitTick`` / ``ImpactFx.emit`` / ``MuzzleFlashFx.spawn`` 的发射参数

混合方式
--------
- GLOW 批：加色（``LIGHTNING_TRANSPARENCY`` = SRC_ALPHA, ONE）→ ``dst += rgb * a``
- SMOKE 批：普通半透明 → ``dst = dst*(1-a) + rgb*a``
- 贴花：黑色 + 贴图 alpha，普通半透明

用法
----
    python tools/weapon_fx_preview.py            # 输出 tools/out/weapon_fx_preview.png
"""
import math
import os
import random

import numpy as np
from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TEX = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/textures/entity")
OUT = os.path.join(ROOT, "tools/out")

# ---- 图集（与 FxParticles / gen_*_texture.py 一致）----
FRAMES = 18
COLS = 6
FRAME_PX = 16
PAD = 2
CELL = FRAME_PX + PAD * 2
ATLAS_W = COLS * CELL
ATLAS_H = 3 * CELL

GLOW = np.asarray(Image.open(os.path.join(TEX, "flare_glow.png")).convert("RGBA"),
                  dtype=np.float32) / 255.0
SMOKE = np.asarray(Image.open(os.path.join(TEX, "exhaust_smoke.png")).convert("RGBA"),
                   dtype=np.float32) / 255.0

GLOW_BATCH = 0
SMOKE_BATCH = 1

SCALE = 26.0  # 像素 / 格


class P:
    __slots__ = ("x", "y", "z", "vx", "vy", "vz", "age", "life", "size0", "size1",
                 "c0", "c1", "alpha", "fade_in", "fade_pow", "gravity", "drag",
                 "batch", "stretch", "stretch_len", "axis_fixed", "axis", "axis_half",
                 "frame0", "frame1")

    def __init__(self, batch, x, y, z, vx, vy, vz, life, size0, size1, c0, c1, alpha):
        self.batch = batch
        self.x, self.y, self.z = x, y, z
        self.vx, self.vy, self.vz = vx, vy, vz
        self.age = 0.0
        self.life = life
        self.size0, self.size1 = size0, size1
        self.c0, self.c1 = c0, c1
        self.alpha = alpha
        self.fade_in = 0.0
        self.fade_pow = 1.0
        self.gravity = 0.0
        self.drag = 1.0
        self.stretch = False
        self.stretch_len = 1.6
        self.axis_fixed = False
        self.axis = (0.0, 1.0, 0.0)
        self.axis_half = 0.0
        self.frame0 = 0.0
        self.frame1 = FRAMES - 1


def rgb(v):
    return ((v >> 16) & 255) / 255.0, ((v >> 8) & 255) / 255.0, (v & 255) / 255.0


class Pool:
    def __init__(self, rnd):
        self.live = []
        self.rnd = rnd

    def glow(self, x, y, z, vx, vy, vz, life, s0, s1, c0, c1, a):
        p = P(GLOW_BATCH, x, y, z, vx, vy, vz, life, s0, s1, c0, c1, a)
        self.live.append(p)
        return p

    def smoke(self, x, y, z, vx, vy, vz, life, s0, s1, c0, c1, a):
        p = P(SMOKE_BATCH, x, y, z, vx, vy, vz, life, s0, s1, c0, c1, a)
        self.live.append(p)
        return p

    def advance(self, dt):
        keep = []
        for p in self.live:
            p.age += dt
            if p.age >= p.life:
                continue
            if dt > 0:
                f = 1.0 if p.drag >= 1.0 else (0.0 if p.drag <= 0.0 else p.drag ** dt)
                p.vx *= f
                p.vz *= f
                p.vy = p.vy * f - p.gravity * dt
                p.x += p.vx * dt
                p.y += p.vy * dt
                p.z += p.vz * dt
            keep.append(p)
        self.live = keep

    # ------------------------------------------------------------------ 出图
    def render(self, w, h, cam, decals=(), ground=None):
        canvas = np.zeros((h, w, 3), np.float32)
        if ground is not None:
            # 地面参照条：贴花是黑的，没有底色就看不出来
            gy = int(round(h / 2 - (ground - cam[1]) * SCALE))
            gy = max(0, min(h, gy))
            canvas[gy:, :, :] = np.array([0.42, 0.36, 0.27], np.float32)
        # 贴花先画（压暗表面）
        for d in decals:
            _blit(canvas, GLOW, d["cx"], d["cy"], d["r"], (0, 0, 0), d["a"], additive=False)
        # 粒子按 z 排序（远 → 近）；加色层后画叠在烟上
        for p in sorted(self.live, key=lambda q: (q.batch, q.z)):
            _draw_particle(canvas, p, cam)
        return np.clip(canvas, 0.0, 1.0)


def _blit(canvas, tex, cx, cy, half_px, color, alpha, additive):
    size = max(2, int(round(half_px * 2)))
    t = np.asarray(Image.fromarray((tex * 255).astype(np.uint8)).resize((size, size),
                                                                      Image.BILINEAR),
                   dtype=np.float32) / 255.0
    x0 = int(round(cx - size / 2))
    y0 = int(round(cy - size / 2))
    h, w = canvas.shape[:2]
    sx0, sy0 = max(0, x0), max(0, y0)
    sx1, sy1 = min(w, x0 + size), min(h, y0 + size)
    if sx1 <= sx0 or sy1 <= sy0:
        return
    sub = t[sy0 - y0:sy1 - y0, sx0 - x0:sx1 - x0]
    a = sub[..., 3] * alpha
    src = sub[..., :3] * np.array(color, np.float32)
    region = canvas[sy0:sy1, sx0:sx1]
    if additive:
        region += src * a[..., None]
    else:
        region *= (1.0 - a[..., None])
        region += src * a[..., None]


def _draw_particle(canvas, p, cam):
    t = 1.0 if p.life <= 0 else min(1.0, max(0.0, p.age / p.life))
    fade_out = (1.0 - t) if p.fade_pow <= 0 else (1.0 - t) ** p.fade_pow
    fade_in = min(1.0, t / p.fade_in) if p.fade_in > 0 else 1.0
    a = p.alpha * fade_in * fade_out
    if a <= 0.004:
        return
    size = p.size0 + (p.size1 - p.size0) * t
    c0, c1 = rgb(p.c0), rgb(p.c1)
    col = tuple(c0[i] + (c1[i] - c0[i]) * t for i in range(3))
    sx = canvas.shape[1] / 2 + (p.x - cam[0]) * SCALE
    sy = canvas.shape[0] / 2 - (p.y - cam[1]) * SCALE

    if p.batch == SMOKE_BATCH:
        frame = int(round(p.frame0 + (p.frame1 - p.frame0) * t))
        frame = min(FRAMES - 1, max(0, frame))
        col_i, row_i = frame % COLS, frame // COLS
        tex = SMOKE[row_i * CELL + PAD:row_i * CELL + PAD + FRAME_PX,
                    col_i * CELL + PAD:col_i * CELL + PAD + FRAME_PX]
        _blit(canvas, tex, sx, sy, size * SCALE, col, a, additive=False)
        return

    if p.axis_fixed:
        # 固定轴光条：屏幕空间里按轴向旋转的矩形（轴与视线近乎平行时退回 billboard）
        ax, ay = p.axis[0], p.axis[1]
        norm = math.hypot(ax, ay)
        if norm < 0.25:
            _blit(canvas, GLOW, sx, sy, size * SCALE, col, a, additive=True)
            return
        ang = math.degrees(math.atan2(-ay, ax))
        length = max(2, int(round(p.axis_half * 2 * SCALE)))
        width = max(2, int(round(size * 2 * SCALE)))
        sprite = Image.fromarray((GLOW * 255).astype(np.uint8)).resize((length, width),
                                                                     Image.BILINEAR)
        sprite = sprite.rotate(ang, expand=True, resample=Image.BILINEAR)
        arr = np.asarray(sprite, dtype=np.float32) / 255.0
        _blit_array(canvas, arr, sx, sy, col, a, additive=True)
        return

    if p.stretch:
        sp = math.hypot(p.vx, p.vy)
        if sp > 1e-4:
            length = max(size, math.hypot(p.vx, p.vy, p.vz) * p.stretch_len)
            ax, ay = p.vx / sp, p.vy / sp
            ang = math.degrees(math.atan2(-ay, ax))
            sprite = Image.fromarray((GLOW * 255).astype(np.uint8)).resize(
                (max(2, int(round(length * SCALE))), max(2, int(round(size * 2 * SCALE)))),
                Image.BILINEAR)
            sprite = sprite.rotate(ang, expand=True, resample=Image.BILINEAR)
            arr = np.asarray(sprite, dtype=np.float32) / 255.0
            _blit_array(canvas, arr, sx, sy, col, a, additive=True)
            return

    _blit(canvas, GLOW, sx, sy, size * SCALE, col, a, additive=True)


def _blit_array(canvas, arr, cx, cy, color, alpha, additive):
    h, w = arr.shape[:2]
    x0 = int(round(cx - w / 2))
    y0 = int(round(cy - h / 2))
    H, W = canvas.shape[:2]
    sx0, sy0 = max(0, x0), max(0, y0)
    sx1, sy1 = min(W, x0 + w), min(H, y0 + h)
    if sx1 <= sx0 or sy1 <= sy0:
        return
    sub = arr[sy0 - y0:sy1 - y0, sx0 - x0:sx1 - x0]
    a = sub[..., 3] * alpha
    src = sub[..., :3] * np.array(color, np.float32)
    region = canvas[sy0:sy1, sx0:sx1]
    if additive:
        region += src * a[..., None]
    else:
        region *= (1.0 - a[..., None])
        region += src * a[..., None]


def rand_unit(rnd):
    u = rnd.uniform(-1.0, 1.0)
    a = rnd.uniform(0.0, math.pi * 2.0)
    s = math.sqrt(max(0.0, 1.0 - u * u))
    return s * math.cos(a), u, s * math.sin(a)


def darken(v, k):
    r, g, b = rgb(v)
    return (int(r * k * 255) << 16) | (int(g * k * 255) << 8) | int(b * k * 255)


# ---------------------------------------------------------------- 发射器复刻

def emit_detonation_tick(pool, b, t):
    """DetonationFx.emitTick 的逐 tick 发射（div=1，即近距全量）。"""
    rnd = pool.rnd
    s = min(2.2, max(0.6, b["power"] / 3.5))
    cy = b["y"] + (0.35 if b["ground"] else 0.0)

    if t == 0:
        pool.glow(b["x"], cy, b["z"], 0, 0, 0, 3.0, 3.4 * s, 6.0 * s, 0xFFFFFF, 0xFFD9A0, 0.85)
        for _ in range(7):
            d = rand_unit(rnd)
            r = rnd.random() * 0.6 * s
            p = pool.glow(b["x"] + d[0] * r, cy + d[1] * r * 0.7, b["z"] + d[2] * r,
                          d[0] * 0.08, 0.05 + rnd.random() * 0.06, d[2] * 0.08,
                          7.0 + rnd.random() * 4.0, 1.6 * s, 3.4 * s, 0xFFF4C8, 0xFF7A22, 0.9)
            p.drag = 0.92
        for _ in range(16):
            d = rand_unit(rnd)
            if b["ground"] and d[1] < 0:
                d = (d[0], -d[1], d[2])
            sp = 0.25 + rnd.random() * 0.55
            p = pool.glow(b["x"], cy, b["z"],
                          d[0] * sp + b["dx"] * 0.10, d[1] * sp + 0.12, d[2] * sp + b["dz"] * 0.10,
                          8.0 + rnd.random() * 10.0, 0.28, 0.10, 0xFFE9A8, 0xFF5A1E, 1.0)
            p.gravity = 0.035
            p.drag = 0.96
            p.stretch = True
            p.stretch_len = 1.8

    if t <= 10:
        for _ in range(3):
            d = rand_unit(rnd)
            r = rnd.random() * 0.8 * s
            p = pool.glow(b["x"] + d[0] * r, cy + d[1] * r * 0.6, b["z"] + d[2] * r,
                          d[0] * 0.05, 0.04 + rnd.random() * 0.06, d[2] * 0.05,
                          6.0 + rnd.random() * 3.0, 1.6 * s, 3.8 * s, 0xFFC46B, 0xD94E1A, 0.65)
            p.drag = 0.90

    if t <= 26:
        decay = 1.0 - t / 30.0
        rr = (1.2 + t * 0.32) * s
        n = (4 if b["ground"] else 3) + 1
        dust = b["dust"]
        for _ in range(n):
            a = rnd.random() * math.pi * 2.0
            ca, sa = math.cos(a), math.sin(a)
            py = b["y"] + 0.25 if b["ground"] else cy
            p = pool.smoke(b["x"] + ca * rr, py, b["z"] + sa * rr,
                           ca * 0.28 * decay, 0.03, sa * 0.28 * decay,
                           16.0 + rnd.random() * 8.0, 0.45 * s, 1.5 * s,
                           dust, darken(dust, 0.6), 0.55 if b["ground"] else 0.38)
            p.drag = 0.90
            p.fade_pow = 1.2
            p.fade_in = 0.08

    if 2 <= t <= 40:
        for _ in range(3):
            ox = (rnd.random() - 0.5) * s
            oz = (rnd.random() - 0.5) * s
            p = pool.smoke(b["x"] + ox, cy + 0.2, b["z"] + oz,
                           (rnd.random() - 0.5) * 0.06, 0.10 + rnd.random() * 0.08,
                           (rnd.random() - 0.5) * 0.06,
                           45.0 + rnd.random() * 30.0, 0.7 * s, 2.4 * s,
                           0x4A443E, 0x1E1C1A, 0.60)
            p.drag = 0.985
            p.gravity = -0.002
            p.fade_in = 0.12


def emit_impact(pool, x, y, z, nx, ny, nz, surface, caliber):
    """ImpactFx.emit（近距全量）。"""
    rnd = pool.rnd
    c = min(2.0, max(0.6, caliber))
    pool.glow(x + nx * 0.05, y + ny * 0.05, z + nz * 0.05, 0, 0, 0,
              2.0, 0.50 * c, 0.95 * c, 0xFFFFFF, 0xFFD9A0, 0.9)
    if surface == "water":
        for _ in range(3):
            p = pool.smoke(x + (rnd.random() - 0.5) * 0.2, y + 0.1, z + (rnd.random() - 0.5) * 0.2,
                           (rnd.random() - 0.5) * 0.06, 0.18 + rnd.random() * 0.14,
                           (rnd.random() - 0.5) * 0.06,
                           10.0 + rnd.random() * 6.0, 0.10 * c, 0.42 * c,
                           0xD8ECF8, 0xBFD8E6, 0.55)
            p.gravity = 0.05
            p.drag = 0.92
        return
    table = {
        "dirt": (3, 4, 0, 0x7B6B56),
        "sand": (3, 4, 0, 0xC9B98E),
        "stone": (2, 5, 3, 0x8E8D89),
        "metal": (1, 2, 10, 0x9AA1A8),
        "wood": (2, 4, 0, 0x9C7C52),
        "glass": (1, 5, 0, 0xD6E6EE),
        "snow": (3, 2, 0, 0xF2F6FA),
    }
    smoke_n, _debris, spark_n, dust = table.get(surface, (1, 0, 4, 0x7B6B56))
    for i in range(smoke_n):
        off = 0.08 + 0.14 * i
        sp = 0.10 + rnd.random() * 0.10
        p = pool.smoke(x + nx * off, y + ny * off, z + nz * off,
                       nx * sp + (rnd.random() - 0.5) * 0.05,
                       ny * sp + 0.03 + (rnd.random() - 0.5) * 0.05,
                       nz * sp + (rnd.random() - 0.5) * 0.05,
                       12.0 + rnd.random() * 10.0, 0.30 * c, 1.00 * c,
                       dust, darken(dust, 0.65), 0.60)
        p.drag = 0.88
        p.gravity = 0.004
        p.fade_in = 0.10
    for _ in range(spark_n):
        d = rand_unit(rnd)
        dot = d[0] * nx + d[1] * ny + d[2] * nz
        if dot < 0:
            d = (d[0] - 2 * dot * nx, d[1] - 2 * dot * ny, d[2] - 2 * dot * nz)
        sp = 0.18 + rnd.random() * 0.35
        p = pool.glow(x + nx * 0.05, y + ny * 0.05, z + nz * 0.05,
                      d[0] * sp, d[1] * sp, d[2] * sp,
                      6.0 + rnd.random() * 8.0, 0.30 * c, 0.12, 0xFFF0B8, 0xFF6A20, 1.0)
        p.gravity = 0.04
        p.drag = 0.95
        p.stretch = True
        p.stretch_len = 1.5


def emit_muzzle(pool, x, y, z, dx, dy, dz, caliber):
    """MuzzleFlashFx.spawn（近距全量）。"""
    rnd = pool.rnd
    c = min(2.0, max(0.6, caliber))
    pool.glow(x + dx * 0.10 * c, y + dy * 0.10 * c, z + dz * 0.10 * c, 0, 0, 0,
              2.0, 0.80 * c, 1.30 * c, 0xFFFFFF, 0xFFE2B0, 1.0)
    jet = pool.glow(x + dx * 0.75 * c, y + dy * 0.75 * c, z + dz * 0.75 * c, 0, 0, 0,
                    2.0, 0.62 * c, 0.36 * c, 0xFFF6D0, 0xFF8A2A, 0.95)
    jet.axis_fixed = True
    jet.axis = (dx, dy, dz)
    jet.axis_half = 1.15 * c

    # 侧向星芒（与 Java 同式：ref × dir 取正交基，再随机旋转）
    if abs(dy) < 0.9:
        ref = (0.0, 1.0, 0.0)
    else:
        ref = (1.0, 0.0, 0.0)
    b1 = (ref[1] * dz - ref[2] * dy, ref[2] * dx - ref[0] * dz, ref[0] * dy - ref[1] * dx)
    n1 = math.sqrt(sum(v * v for v in b1)) or 1.0
    b1 = tuple(v / n1 for v in b1)
    b2 = (dy * b1[2] - dz * b1[1], dz * b1[0] - dx * b1[2], dx * b1[1] - dy * b1[0])
    ang = rnd.random() * math.pi
    ca, sa = math.cos(ang), math.sin(ang)
    s1 = tuple(b1[i] * ca + b2[i] * sa for i in range(3))
    s2 = tuple(b2[i] * ca - b1[i] * sa for i in range(3))
    for i in range(4):
        base = s1 if i % 2 == 0 else s2
        sign = 1.0 if i < 2 else -1.0
        a = tuple(v * sign for v in base)
        p = pool.glow(x + a[0] * 0.42 * c, y + a[1] * 0.42 * c, z + a[2] * 0.42 * c,
                      0, 0, 0, 1.6, 0.40 * c, 0.24 * c, 0xFFE9B0, 0xFF7A22, 0.85)
        p.axis_fixed = True
        p.axis = a
        p.axis_half = 0.62 * c

    sm = pool.smoke(x + dx * 0.25 * c, y + dy * 0.25 * c + 0.05, z + dz * 0.25 * c,
                    dx * 0.06 + (rnd.random() - 0.5) * 0.03, dy * 0.06 + 0.03,
                    dz * 0.06 + (rnd.random() - 0.5) * 0.03,
                    12.0 + rnd.random() * 6.0, 0.12 * c, 0.48 * c,
                    0xB8B2AA, 0x6A6660, 0.35)
    sm.drag = 0.90
    sm.fade_in = 0.15


# ---------------------------------------------------------------- 场景

def simulate(setup, ticks, snaps, cam, size, decals=(), ground=None, dt=0.25):
    """按 dt 推进，在跨过整数 tick 时发射；到达 snaps 里的时刻就地渲染一张图。

    ⚠️ 必须在推进循环里就地出图：粒子池是同一个可变对象，循环结束后再取
    「某一 tick 的画面」拿到的永远是最终状态（第一版预览就栽在这里 ——
    所有面板长得一模一样、弹着面板全黑）。
    """
    pool, emitter = setup()
    emitted = 0
    out = {}
    t = 0.0
    while t <= ticks:
        while emitted <= int(t):
            emitter(pool, emitted)
            emitted += 1
        pool.advance(dt)
        t += dt
        for s in snaps:
            if s not in out and t >= s - 1e-6:
                out[s] = pool.render(size[0], size[1], cam, decals, ground)
    return out


def to_image(arr):
    return Image.fromarray((np.clip(arr, 0, 1) * 255).astype(np.uint8))


def panel(title, arr, w, h):
    img = to_image(arr).resize((w, h), Image.LANCZOS)
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, w - 1, h - 1], outline=(70, 70, 70))
    d.text((6, 4), title, fill=(230, 230, 230))
    return img


def main():
    os.makedirs(OUT, exist_ok=True)
    W, H = 520, 360
    panels = []

    # ---- 地爆（power 3.5）----
    def boom_setup():
        pool = Pool(random.Random(7))
        b = {"x": 0.0, "y": 0.0, "z": 0.0, "ground": True, "power": 3.5,
             "dx": 0.0, "dy": -1.0, "dz": 0.0, "dust": 0x7B6B56}
        return pool, (lambda p, t: emit_detonation_tick(p, b, t))

    snaps = (0.25, 2, 6, 14, 28, 55)
    shots = simulate(boom_setup, 60, snaps, (0.0, 5.0), (W, H), ground=0.0)
    for tick in snaps:
        panels.append(panel(f"ground burst t={tick}", shots[tick], W, H))

    # ---- 空爆 ----
    def air_setup():
        pool = Pool(random.Random(11))
        b = {"x": 0.0, "y": 0.0, "z": 0.0, "ground": False, "power": 3.5,
             "dx": 1.0, "dy": 0.0, "dz": 0.0, "dust": 0x9AA1A8}
        return pool, (lambda p, t: emit_detonation_tick(p, b, t))

    snaps = (0.25, 4, 12)
    shots = simulate(air_setup, 30, snaps, (0.0, 3.5), (W, H))
    for tick in snaps:
        panels.append(panel(f"air burst t={tick}", shots[tick], W, H))

    # ---- 弹着（泥土 / 金属 / 水）：泥土与金属带焦痕贴花 ----
    for name, surf, n, decal in (("dirt", "dirt", (0.0, 1.0, 0.0), True),
                                 ("metal", "metal", (0.0, 1.0, 0.0), True),
                                 ("water", "water", (0.0, 1.0, 0.0), False)):
        def imp_setup(surf=surf, n=n):
            pool = Pool(random.Random(3))
            return pool, (lambda p, t: emit_impact(p, 0.0, 0.0, 0.0, n[0], n[1], n[2],
                                                   surf, 1.0) if t == 0 else None)

        decals = ()
        if decal:
            # 贴花：0.30 格半径、alpha 0.55（与 ImpactFx 一致），画在命中面上
            decals = ({"cx": W / 2, "cy": H / 2 + 1.2 * SCALE, "r": 0.30 * SCALE,
                       "a": 0.55},)
        snaps = (0.25, 4, 12)
        shots = simulate(imp_setup, 16, snaps, (0.0, 1.2), (W, H), decals, ground=0.0)
        for tick in snaps:
            panels.append(panel(f"impact {name} t={tick}", shots[tick], W, H))

    # ---- 炮口焰（20mm / 30mm，侧视 + 正视）----
    for label, cal, d in (("20mm side", 1.0, (1.0, 0.0, 0.0)),
                          ("30mm side", 1.5, (1.0, 0.0, 0.0)),
                          ("20mm front", 1.0, (0.0, 0.0, 1.0))):
        def muz_setup(cal=cal, d=d):
            pool = Pool(random.Random(5))
            return pool, (lambda p, t: emit_muzzle(p, 0.0, 0.0, 0.0, d[0], d[1], d[2], cal)
                          if t == 0 else None)

        snaps = (0.25, 1, 4)
        shots = simulate(muz_setup, 6, snaps, (0.0, 0.4), (W, H))
        for tick in snaps:
            panels.append(panel(f"muzzle {label} t={tick}", shots[tick], W, H))

    # ---- 焦痕贴花俯视（侧视投影里贴地贴花是「边对边」的，看不出形状）----
    decal_canvas = np.zeros((H, W, 3), np.float32)
    decal_canvas[:, :, :] = np.array([0.42, 0.36, 0.27], np.float32)
    for r, a, label in ((0.30 * SCALE, 0.55, "impact r=0.30"), (2.5 * SCALE, 0.60, "burst r=2.5")):
        _blit(decal_canvas, GLOW, W / 2, H / 2, r, (0, 0, 0), a, additive=False)
    panels.append(panel("scorch decal (top view)", decal_canvas, W, H))

    cols = 3
    rows = (len(panels) + cols - 1) // cols
    sheet = Image.new("RGB", (cols * W, rows * H), (12, 12, 14))
    for i, p in enumerate(panels):
        sheet.paste(p, ((i % cols) * W, (i // cols) * H))
    path = os.path.join(OUT, "weapon_fx_preview.png")
    sheet.save(path)
    print("wrote", path, sheet.size, "panels:", len(panels))


if __name__ == "__main__":
    main()
