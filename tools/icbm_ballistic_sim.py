#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""icbm_ballistic_sim.py —— 洲际导弹惯性弹道的离线数值回归（零第三方依赖）。

常量与公式从 IcbmMissileEntity.java 解析/复刻，作为唯一真源。覆盖：
  * 近距 300 / 中距 800 / 远距 1500 / 洲际 6000 / 超远 12000 / 极远 20000 格；
  * 助推程序转弯 → 关机点解析抛物线 → 纯惯性中段 → 再入末制导；
  * 自适应寿命余量、实际拱顶、命中 tick、落点误差；
  * 「未侦察目标」场景：服务端生成基准高度与真实地表差 ±40 格，
    末段 refineImpactHeight 修正后检验 TERMINAL 能否吸收；
  * 旧版固定 2400 tick 寿命在超远射程下的截断量（对照）。

运行：python tools/icbm_ballistic_sim.py
输出：控制台表格 + tools/icbm_ballistic_curves.png（各射程弹道形状）
"""
import math
import os
import re
import struct
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)
SRC = os.path.join(ROOT, "src", "main", "java", "chinese", "steel",
                   "com", "entity", "IcbmMissileEntity.java")
OUT = artifact_path("previews", "icbm_ballistic_curves.png", subdir="icbm-tel")

JAVA = open(SRC, "r", encoding="utf-8").read()


def jconst(name, default):
    m = re.search(r"\b%s\s*=\s*([0-9.]+)[DdFf]?\s*;" % re.escape(name), JAVA)
    return float(m.group(1)) if m else default


BOOST_TICKS = int(jconst("BOOST_TICKS", 100))
VERTICAL_TICKS = int(jconst("VERTICAL_TICKS", 16))
MAX_LIFE_TICKS = int(jconst("MAX_LIFE_TICKS", 12000))
CRUISE_MIN = jconst("CRUISE_MIN", 1.20)
CRUISE_MAX = jconst("CRUISE_MAX", 4.50)
CRUISE_PER_BLOCK = jconst("CRUISE_PER_BLOCK", 0.0006)
APOGEE_MAX = jconst("APOGEE_MAX", 240.0)
APOGEE_MIN = jconst("APOGEE_MIN", 46.0)
APOGEE_RATIO = jconst("APOGEE_RATIO", 0.18)
TERMINAL_RANGE = jconst("TERMINAL_RANGE", 240.0)
TERMINAL_FRACTION = jconst("TERMINAL_FRACTION", 0.94)
TERMINAL_GRAVITY_MULT = jconst("TERMINAL_GRAVITY_MULT", 2.5)
TERMINAL_TURN_DEG = jconst("TERMINAL_TURN_DEG", 2.5)
IMPACT_HEIGHT_REFINE_RANGE = jconst("IMPACT_HEIGHT_REFINE_RANGE", 360.0)
OLD_LIFE_TICKS = 2400
OLD_CRUISE_MAX = 3.00


def clamp(v, a, b):
    return a if v < a else (b if v > b else v)


def vadd(a, b):
    return (a[0] + b[0], a[1] + b[1], a[2] + b[2])


def vscale(a, s):
    return (a[0] * s, a[1] * s, a[2] * s)


def vlen(a):
    return math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])


def vnorm(a):
    n = vlen(a)
    return (a[0] / n, a[1] / n, a[2] / n) if n > 1e-12 else (0.0, 1.0, 0.0)


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def lerp_dir(a, b, t):
    return vnorm(vadd(vscale(a, 1.0 - t), vscale(b, t)))


UP = (0.0, 1.0, 0.0)


def cruise_for(r):
    return clamp(CRUISE_MIN + r * CRUISE_PER_BLOCK, CRUISE_MIN, CRUISE_MAX)


def apogee_for(r):
    return clamp(r * APOGEE_RATIO, APOGEE_MIN, APOGEE_MAX)


def simulate_boost(start, target_dir, final_speed, accel):
    p = start
    speed = 0.45
    for t in range(1, BOOST_TICKS + 1):
        f = clamp((t - VERTICAL_TICKS) / (BOOST_TICKS - VERTICAL_TICKS), 0.0, 1.0)
        ease = f * f * (3.0 - 2.0 * f)
        d = lerp_dir(UP, target_dir, ease)
        speed = min(speed + accel, final_speed)
        p = vadd(p, vscale(d, speed))
    return p


def plan(start, target, loft_scale=1.0, lateral_bias=0.0):
    dx, dz = target[0] - start[0], target[2] - start[2]
    horiz = math.hypot(dx, dz)
    h = (dx / horiz, 0.0, dz / horiz) if horiz > 1e-6 else (0.0, 0.0, -1.0)
    ca, sa = math.cos(lateral_bias), math.sin(lateral_bias)
    coast_dir = vnorm((h[0] * ca - h[2] * sa, 0.0, h[0] * sa + h[2] * ca))
    cruise = cruise_for(horiz)
    coast_ticks = clamp(horiz / cruise, 240.0, 9000.0)
    apogee = apogee_for(horiz) * loft_scale
    gravity = 8.0 * apogee / (coast_ticks * coast_ticks)
    guess = vnorm((coast_dir[0], 0.30, coast_dir[2]))
    burnout = start
    v0 = 1.0
    boost_accel = 0.01
    for _ in range(3):
        rx = max(1.0, math.hypot(target[0] - burnout[0], target[2] - burnout[2]))
        vx = rx / coast_ticks
        vy = (target[1] - burnout[1]) / coast_ticks + gravity * coast_ticks * 0.5
        v0 = math.hypot(vx, vy)
        guess = vnorm((coast_dir[0] * vx, vy, coast_dir[2] * vx))
        boost_accel = (v0 - 0.45) / BOOST_TICKS
        burnout = simulate_boost(start, guess, v0, boost_accel)
    life = int(min(MAX_LIFE_TICKS, BOOST_TICKS + coast_ticks * 1.55 + 260.0))
    return dict(cruise=cruise, coast_ticks=coast_ticks, apogee=apogee,
                gravity=gravity, target_dir=guess, final_speed=v0,
                boost_accel=boost_accel, life=life, coast_dir=coast_dir)


def turn_towards(a, b, max_rad):
    d = clamp(dot(a, b), -1.0, 1.0)
    ang = math.acos(d)
    if ang < 1e-5:
        return b
    t = min(1.0, max_rad / ang)
    return vnorm(vadd(vscale(a, 1.0 - t), vscale(b, t)))


def segment_hits(a, b, target):
    step = (b[0] - a[0], b[1] - a[1], b[2] - a[2])
    l2 = dot(step, step)
    if l2 < 1e-8:
        return (b[0] - target[0]) ** 2 + (b[1] - target[1]) ** 2 + (b[2] - target[2]) ** 2 < 16.0
    u = clamp(dot((target[0] - a[0], target[1] - a[1], target[2] - a[2]), step) / l2, 0.0, 1.0)
    c = vadd(a, vscale(step, u))
    return sum((c[i] - target[i]) ** 2 for i in range(3)) < 16.0


def run(horizontal, height_error=0.0, loft_scale=1.0, lateral_bias=0.0):
    """height_error: 服务端基准高度与真实地表的差；末段会被修正为 0。"""
    start = (0.0, 140.0, 0.0)
    true_y = 64.0
    target = [float(horizontal), true_y + height_error, 0.0]
    P = plan(start, tuple(target), loft_scale, lateral_bias)
    p = start
    speed = 0.45
    velocity = (0.0, 0.45, 0.0)
    phase = 0
    age = 0
    max_y = p[1]
    refined = False
    hit_at = None
    while age < P["life"]:
        age += 1
        if phase == 0:
            f = clamp((age - VERTICAL_TICKS) / (BOOST_TICKS - VERTICAL_TICKS), 0.0, 1.0)
            ease = f * f * (3.0 - 2.0 * f)
            d = lerp_dir(UP, P["target_dir"], ease)
            speed = min(speed + P["boost_accel"], P["final_speed"])
            delta = vscale(d, speed)
            if age >= BOOST_TICKS:
                # 关机点重解（与 Java planCoast 同源）
                dx, dz = target[0] - p[0], target[2] - p[2]
                rx = math.hypot(dx, dz)
                h = (dx / rx, 0.0, dz / rx) if rx > 1e-6 else P["coast_dir"]
                t = max(60.0, P["coast_ticks"])
                vx = max(1e-4, rx / t)
                vy = (target[1] - p[1]) / t + P["gravity"] * t * 0.5
                velocity = (h[0] * vx, vy, h[2] * vx)
                speed = vlen(velocity)
                phase = 1
        elif phase == 1:
            velocity = (velocity[0], velocity[1] - P["gravity"], velocity[2])
            delta = velocity
            hd = math.hypot(target[0] - p[0], target[2] - p[2])
            if hd < TERMINAL_RANGE or (age - BOOST_TICKS) / P["coast_ticks"] > TERMINAL_FRACTION:
                phase = 2
        else:
            alt = max(0.0, p[1] - target[1])
            atmos = 1.0 - clamp(alt / 200.0, 0.0, 1.0)
            drag = 0.0008 + 0.0035 * atmos
            v = (velocity[0] * (1 - drag),
                 velocity[1] * (1 - drag) - P["gravity"] * TERMINAL_GRAVITY_MULT,
                 velocity[2] * (1 - drag))
            desired = vnorm((target[0] - p[0], target[1] - p[1], target[2] - p[2]))
            velocity = vscale(turn_towards(vnorm(v), desired,
                                           math.radians(TERMINAL_TURN_DEG)), vlen(v))
            delta = velocity
        nxt = vadd(p, delta)

        # refineImpactHeight：末段把标称高度改成真实地表
        if (not refined and phase >= 1 and height_error != 0.0
                and math.hypot(target[0] - p[0], target[2] - p[2])
                < IMPACT_HEIGHT_REFINE_RANGE):
            target[1] = true_y
            refined = True

        if segment_hits(p, nxt, target):
            # 记录实体实际位置：近炸半径 4 格，实体未必正好压在目标上
            hit_at = nxt
            break
        p = nxt
        max_y = max(max_y, p[1])
        if p[1] < -60.0:
            break
    err = (math.sqrt(sum((hit_at[i] - target[i]) ** 2 for i in range(3)))
           if hit_at else float("inf"))
    remain = math.hypot(target[0] - p[0], target[2] - p[2])
    return dict(range=horizontal, height_error=height_error, plan=P,
                age=age, max_y=max_y, err=err, hit=hit_at is not None,
                remain=remain, refined=refined,
                life_margin=P["life"] - age)


def legacy_reach(horizontal):
    """旧版链路的两道硬上限（与源码常量一致）。

    1. UI：strikable() 只允许「本地已加载 ∪ 玩家已加载区块」，
       服务端 MAX_AREA_RADIUS_CHUNKS=16 → 约 256 格；
    2. 弹道：MAX_LIFE_TICKS=2400 × 巡航上限 3.0 格/tick = 7200 格理论值
       （旧 COAST 持续转向 + S 形绕路，实际还要打折）。
    """
    return min(16 * 16, OLD_LIFE_TICKS * OLD_CRUISE_MAX)


# ---------------------------------------------------------------- 轨迹图
W, H = 900, 420
CURVES = []


def draw_curves(cases):
    px = [0.0] * (W * H * 3)
    # 背景
    for y in range(H):
        for x in range(W):
            i = (y * W + x) * 3
            px[i], px[i + 1], px[i + 2] = 0.055, 0.065, 0.085
    # 地面线
    gy = H - 46
    for x in range(W):
        for d in range(2):
            i = ((gy + d) * W + x) * 3
            px[i], px[i + 1], px[i + 2] = 0.24, 0.30, 0.22
    colors = [(0.35, 0.85, 0.55), (0.95, 0.78, 0.30), (1.00, 0.45, 0.32),
              (0.55, 0.70, 1.00), (0.90, 0.55, 1.00), (1.00, 1.00, 1.00)]
    for idx, (r, samples, max_y) in enumerate(cases):
        col = colors[idx % len(colors)]
        for (rx, y) in samples:
            sx = int(40 + rx * (W - 80))
            # 总高约 420 格（助推爬升 + 中段拱顶），量程留到 460 格
            sy = int(gy - (y - 64.0) / 460.0 * (gy - 30))
            if not (0 <= sx < W and 0 <= sy < H):
                continue
            for oy in (-1, 0, 1):
                yy = sy + oy
                if 0 <= yy < H:
                    i = (yy * W + sx) * 3
                    px[i], px[i + 1], px[i + 2] = col
    raw = bytearray()
    for y in range(H):
        raw.append(0)
        for x in range(W):
            i = (y * W + x) * 3
            raw += bytes((int(clamp(px[i], 0.0, 1.0) * 255),
                          int(clamp(px[i + 1], 0.0, 1.0) * 255),
                          int(clamp(px[i + 2], 0.0, 1.0) * 255)))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", W, H, 8, 2, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
           + chunk(b"IEND", b""))
    with open(OUT, "wb") as f:
        f.write(png)
    print("[curves] %dx%d -> %s (%d KB)" % (W, H, os.path.relpath(OUT, ROOT),
                                            len(png) // 1024))


def run_with_samples(horizontal):
    """重跑一次并采样归一化轨迹（与 run 同公式，额外记录点）。"""
    res = run(horizontal)
    start = (0.0, 140.0, 0.0)
    target = (float(horizontal), 64.0, 0.0)
    P = res["plan"]
    p, speed, phase, age = start, 0.45, 0, 0
    velocity = (0.0, 0.45, 0.0)
    samples = []
    while age < P["life"]:
        age += 1
        if phase == 0:
            f = clamp((age - VERTICAL_TICKS) / (BOOST_TICKS - VERTICAL_TICKS), 0.0, 1.0)
            ease = f * f * (3.0 - 2.0 * f)
            d = lerp_dir(UP, P["target_dir"], ease)
            speed = min(speed + P["boost_accel"], P["final_speed"])
            delta = vscale(d, speed)
            if age >= BOOST_TICKS:
                dx, dz = target[0] - p[0], target[2] - p[2]
                rx = math.hypot(dx, dz)
                h = (dx / rx, 0.0, dz / rx)
                t = max(60.0, P["coast_ticks"])
                vx = max(1e-4, rx / t)
                vy = (target[1] - p[1]) / t + P["gravity"] * t * 0.5
                velocity, speed, phase = (h[0] * vx, vy, h[2] * vx), vlen(velocity), 1
        elif phase == 1:
            velocity = (velocity[0], velocity[1] - P["gravity"], velocity[2])
            delta = velocity
            if (math.hypot(target[0] - p[0], target[2] - p[2]) < TERMINAL_RANGE
                    or (age - BOOST_TICKS) / P["coast_ticks"] > TERMINAL_FRACTION):
                phase = 2
        else:
            alt = max(0.0, p[1] - target[1])
            atmos = 1.0 - clamp(alt / 200.0, 0.0, 1.0)
            drag = 0.0008 + 0.0035 * atmos
            v = (velocity[0] * (1 - drag),
                 velocity[1] * (1 - drag) - P["gravity"] * TERMINAL_GRAVITY_MULT,
                 velocity[2] * (1 - drag))
            desired = vnorm((target[0] - p[0], target[1] - p[1], target[2] - p[2]))
            velocity = vscale(turn_towards(vnorm(v), desired,
                                           math.radians(TERMINAL_TURN_DEG)), vlen(v))
            delta = velocity
        nxt = vadd(p, delta)
        if segment_hits(p, nxt, target):
            break
        p = nxt
        if horizontal > 0 and age % max(1, P["life"] // 700) == 0:
            samples.append((p[0] / horizontal, p[1]))
    return res, samples


def main():
    print("== ICBM 惯性弹道离线回归（常量解析自 IcbmMissileEntity.java）==")
    print("BOOST_TICKS=%d  CRUISE=%.2f..%.2f  APOGEE=%.0f..%.0f  LIFE<=%d"
          % (BOOST_TICKS, CRUISE_MIN, CRUISE_MAX, APOGEE_MIN, APOGEE_MAX, MAX_LIFE_TICKS))
    print("%-9s %-8s %-8s %-10s %-9s %-8s %-8s %-8s %-7s" %
          ("射程(格)", "巡航", "重力", "拱顶(计划)", "实最高", "命中tick", "寿命余量",
           "落点误差", "结论"))
    header = "%-9s %-8s %-8s %-10s %-9s %-8s %-8s %-8s %-7s"
    ranges = [300, 800, 1500, 3000, 6000, 12000, 20000]
    cases = []
    failures = []
    for r in ranges:
        res = run(r)
        P = res["plan"]
        ok = res["hit"] and res["err"] < 4.01 and res["life_margin"] > 0
        if not ok:
            failures.append(r)
        print("%-9d %-8.2f %-8.5f %-10.0f %-9.0f %-8d %-8d %-8.2f %-7s" %
              (r, P["cruise"], P["gravity"], P["apogee"], res["max_y"],
               res["age"], res["life_margin"], res["err"], "PASS" if ok else "FAIL"))
        if r in (300, 1500, 6000, 20000):
            res2, samples = run_with_samples(r)
            cases.append((r, samples, res2["max_y"]))
    print("\n-- 未侦察目标：服务端基准高度误差 ±40 格，末段修正 --")
    print("%-9s %-12s %-10s %-10s %-7s" % ("射程(格)", "高度误差", "命中tick", "落点误差", "结论"))
    for r, dh in ((1500, 40), (1500, -40), (6000, 40), (12000, 40), (20000, -40)):
        res = run(r, height_error=dh)
        ok = res["hit"] and res["err"] < 4.01
        if not ok:
            failures.append("h%d@%d" % (dh, r))
        print("%-9d %-12d %-10d %-10.2f %-7s" %
              (r, dh, res["age"], res["err"], "PASS" if ok else "FAIL"))
    print("\n-- 旧版链路的可达上限（UI 半径 256 格 / 2400tick×3.0=7200 格）--")
    for r in (1500, 3000, 6000, 12000, 20000):
        reach = legacy_reach(r)
        print("  目标 %6d 格 → 旧版可锁定 %4.0f 格，超出 %6.0f 格 %s；"
              "旧版 2400 tick 理论上限 %5.0f 格 %s"
              % (r, reach, max(0.0, r - reach), "（禁止选点）" if r > reach else "",
                 OLD_LIFE_TICKS * OLD_CRUISE_MAX,
                 "（寿命不够）" if r > OLD_LIFE_TICKS * OLD_CRUISE_MAX else "（够）"))
    draw_curves(cases)
    print("\n== %d failure(s) ==" % len(failures))
    return 1 if failures else 0


if __name__ == "__main__":
    raise SystemExit(main())
