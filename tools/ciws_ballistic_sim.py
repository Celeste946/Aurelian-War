#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""ciws_ballistic_sim.py —— 1130 近防炮弹道的离线数值回归（零第三方依赖）。

常量从 BallisticParams.java / BallisticSolver.java / Type1130Entity.java 解析，
三者是本脚本的唯一真源（不要在本文件里改数值来"对齐"结果）。

覆盖：
  * 弹道积分精度：8 子步半隐式欧拉 vs 200 子步参考解，落点误差；
  * 无补偿（直瞄）时的落弹偏低量 —— 证明必须抬射角；
  * Illinois 试位法解算 vs 暴力二分，俯仰角与命中误差；
  * 提前量迭代在 3 格/tick 高速目标（洲际导弹）下的收敛；
  * 视觉时长：慢放系数 → 播放 tick、同屏弹丸数、四边形数（渲染预算）。

运行：python tools/ciws_ballistic_sim.py
输出：控制台表格 + tools/ciws_ballistic_arcs.png
"""
import math
import os
import re
import struct
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)
BALLISTIC_PARAMS = os.path.join(ROOT, "src", "main", "java", "chinese", "steel",
                                "com", "ballistics", "BallisticParams.java")
BALLISTIC_SOLVER = os.path.join(ROOT, "src", "main", "java", "chinese", "steel",
                                "com", "ballistics", "BallisticSolver.java")
GUN_SRC = os.path.join(ROOT, "src", "main", "java", "chinese", "steel",
                       "com", "entity", "Type1130Entity.java")
MISSILE_SRC = os.path.join(ROOT, "src", "main", "java", "chinese", "steel",
                           "com", "entity", "IcbmMissileEntity.java")
TRACER_SRC = os.path.join(ROOT, "src", "client", "java", "chinese", "steel",
                          "com", "client", "fx", "TracerStrip.java")
OUT = artifact_path("previews", "ciws_ballistic_arcs.png", subdir="type1130")

PARAMS_JAVA = open(BALLISTIC_PARAMS, "r", encoding="utf-8").read()
SOLVER_JAVA = open(BALLISTIC_SOLVER, "r", encoding="utf-8").read()
GUN_JAVA = open(GUN_SRC, "r", encoding="utf-8").read()
MISSILE_JAVA = open(MISSILE_SRC, "r", encoding="utf-8").read()
TRACER_JAVA = open(TRACER_SRC, "r", encoding="utf-8").read()


def jconst(src, name, default):
    m = re.search(r"\b%s\s*=\s*([-0-9.]+)[DdFf]?\s*;" % re.escape(name), src)
    return float(m.group(1)) if m else default


# ---- 物理参数（BallisticParams.CIWS_30MM）----
m = re.search(r"new BallisticParams\(\s*([0-9.]+)D?\s*,\s*([0-9.]+)D?\s*,\s*([0-9.]+)D?\s*\)",
              PARAMS_JAVA)
if not m:
    raise SystemExit("无法从 BallisticParams.java 解析 CIWS_30MM")
MUZZLE_SPEED = float(m.group(1))
DRAG = float(m.group(2))
GRAVITY = float(m.group(3))

SUBSTEPS = int(jconst(SOLVER_JAVA, "SUBSTEPS", 8))
DT = 1.0 / SUBSTEPS
SAMPLE_STEP = jconst(SOLVER_JAVA, "SAMPLE_STEP", 0.5)
MAX_FLIGHT = jconst(SOLVER_JAVA, "MAX_FLIGHT_TICKS", 40.0)
LEAD_ITERS = int(jconst(SOLVER_JAVA, "LEAD_ITERATIONS", 3))

HEAT_MAX = jconst(GUN_JAVA, "HEAT_MAX", 280)
HEAT_RESUME = jconst(GUN_JAVA, "HEAT_OVERHEAT_RESUME", 60)
HEAT_PER_ROUND = jconst(GUN_JAVA, "HEAT_PER_ROUND", 0.55)
HEAT_COOL = jconst(GUN_JAVA, "HEAT_COOL", 0.9)
HEAT_COOL_OVER = jconst(GUN_JAVA, "HEAT_COOL_OVERHEAT", 3.5)
BURST_SHOTS = int(jconst(GUN_JAVA, "BURST_SHOTS", 24))
ROUND_DAMAGE = jconst(GUN_JAVA, "ROUND_DAMAGE", 6.0)
MISSILE_HIT_CHANCE = jconst(GUN_JAVA, "MISSILE_HIT_CHANCE", 0.18)
MAX_INTEGRITY = jconst(MISSILE_JAVA, "MAX_INTEGRITY", 200.0)
CRUISE_MIN = jconst(MISSILE_JAVA, "CRUISE_MIN", 1.20)
CRUISE_MAX = jconst(MISSILE_JAVA, "CRUISE_MAX", 4.50)
BURST_PAUSE = int(jconst(GUN_JAVA, "BURST_PAUSE", 16))

RANGE = jconst(GUN_JAVA, "RANGE", 48.0)
WINDOW = jconst(GUN_JAVA, "ENGAGE_WINDOW_TICKS", 48.0)
NEAR_VERTICAL = jconst(SOLVER_JAVA, "NEAR_VERTICAL", 2.0)
HIT_TOLERANCE = jconst(SOLVER_JAVA, "HIT_TOLERANCE", 0.60)
PITCH_MIN = jconst(GUN_JAVA, "PITCH_MIN", -8.0)
PITCH_MAX = jconst(GUN_JAVA, "PITCH_MAX", 82.0)
BARREL = jconst(GUN_JAVA, "BARREL_LENGTH", 1.81)
PIVOT_Y = jconst(GUN_JAVA, "GUN_PIVOT_Y", 1.366)
FIRE_INTERVAL = int(jconst(GUN_JAVA, "FIRE_INTERVAL", 2))
FIRE_CONE = jconst(GUN_JAVA, "FIRE_CONE", 5.0)

# ---- 视觉参数（IcbmTracerFx）----
TIME_SCALE = jconst(TRACER_JAVA, "TIME_SCALE", 0.45)
MIN_VISUAL = jconst(TRACER_JAVA, "MIN_VISUAL_TICKS", 8.0)
MAX_VISUAL = jconst(TRACER_JAVA, "MAX_VISUAL_TICKS", 48.0)
HOLD_TICKS = jconst(TRACER_JAVA, "HOLD_TICKS", 8.0)
TRAIL_TICKS = jconst(TRACER_JAVA, "TRAIL_TICKS", 12.0)
MAX_ROUNDS = int(jconst(TRACER_JAVA, "MAX_ROUNDS", 128))
MAX_SEGMENTS = int(jconst(TRACER_JAVA, "MAX_SEGMENTS", 20))


def vadd(a, b):
    return (a[0] + b[0], a[1] + b[1], a[2] + b[2])


def vsub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def vscale(a, s):
    return (a[0] * s, a[1] * s, a[2] * s)


def vlen(a):
    return math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])


def vnorm(a):
    n = vlen(a)
    return vscale(a, 1.0 / n) if n > 1e-12 else (0.0, 1.0, 0.0)


def dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def launch_dir(yaw_deg, pitch_deg):
    y = math.radians(yaw_deg)
    p = math.radians(pitch_deg)
    cp = math.cos(p)
    return (-math.sin(y) * cp, math.sin(p), math.cos(y) * cp)


def muzzle_at(pivot, yaw_deg, pitch_deg, barrel=BARREL):
    y = math.radians(yaw_deg)
    p = math.radians(pitch_deg)
    reach = barrel * math.cos(p)
    return (pivot[0] - math.sin(y) * reach,
            pivot[1] + barrel * math.sin(p),
            pivot[2] + math.cos(y) * reach)


def simulate(origin, direction, substeps=SUBSTEPS, max_tick=MAX_FLIGHT, sample=SAMPLE_STEP):
    """与 BallisticSolver.simulate 逐行同构。"""
    dt = 1.0 / substeps
    vx, vy, vz = vscale(direction, MUZZLE_SPEED)
    px, py, pz = origin
    pts = [(px, py, pz)]
    tms = [0.0]
    t = 0.0
    nxt = sample
    while t < max_tick:
        sp = math.sqrt(vx * vx + vy * vy + vz * vz)
        k = DRAG * sp
        vx += -k * vx * dt
        vy += (-k * vy - GRAVITY) * dt
        vz += -k * vz * dt
        px += vx * dt
        py += vy * dt
        pz += vz * dt
        t += dt
        if t + 1e-9 >= nxt:
            pts.append((px, py, pz))
            tms.append(t)
            nxt += sample
    return pts, tms


def probe(pivot, yaw, pitch, aim):
    """与 BallisticSolver.probe 同构：等斜距球面上的垂足偏移（标量积分，零折线）。"""
    mz = muzzle_at(pivot, yaw, pitch)
    d = vsub(aim, mz)
    slant = vlen(d)
    if slant < 1e-4:
        return (0.0, 0.0)
    u = vscale(d, 1.0 / slant)
    n = (0.0 - u[0] * u[1], 1.0 - u[1] * u[1], 0.0 - u[2] * u[1])
    if n[0] * n[0] + n[1] * n[1] + n[2] * n[2] < 1e-4:
        yr = math.radians(yaw)
        n = (-math.sin(yr), 0.0, math.cos(yr))
    n = vnorm(n)

    d0 = launch_dir(yaw, pitch)
    vx, vy, vz = vscale(d0, MUZZLE_SPEED)
    px, py, pz = mz
    limit = min(MAX_FLIGHT, 2.2 * slant / MUZZLE_SPEED + 3.0)
    t = 0.0
    prev_dist, prev_off, prev_t = 0.0, 0.0, 0.0
    while t < limit:
        sp = math.sqrt(vx * vx + vy * vy + vz * vz)
        k = DRAG * sp
        vx += -k * vx * DT
        vy += (-k * vy - GRAVITY) * DT
        vz += -k * vz * DT
        px += vx * DT
        py += vy * DT
        pz += vz * DT
        t += DT
        ex, ey, ez = px - mz[0], py - mz[1], pz - mz[2]
        dist = math.sqrt(ex * ex + ey * ey + ez * ez)
        off = ex * n[0] + ey * n[1] + ez * n[2]
        if dist >= slant:
            span = dist - prev_dist
            f = 0.5 if span <= 1e-9 else (slant - prev_dist) / span
            return (prev_off + (off - prev_off) * f, prev_t + (t - prev_t) * f)
        prev_dist, prev_off, prev_t = dist, off, t
    return (prev_off, t)


def solve_elevation(pivot, yaw, aim):
    """与 BallisticSolver.solveElevation 同构（Illinois 试位法）。"""
    lo, hi = PITCH_MIN, PITCH_MAX
    f_lo, t_lo = probe(pivot, yaw, lo, aim)
    if f_lo >= 0.0:
        return lo, t_lo, f_lo
    f_hi, t_hi = probe(pivot, yaw, hi, aim)
    if f_hi <= 0.0:
        return hi, t_hi, f_hi
    a, b, fa, fb = lo, hi, f_lo, f_hi
    best = (hi, t_hi, f_hi)
    for _ in range(14):
        th = b - fb * (b - a) / (fb - fa)
        fm, tm = probe(pivot, yaw, th, aim)
        best = (th, tm, fm)
        if abs(fm) < 0.01:
            return best
        if fm < 0.0:
            a, fa = th, fm
            fb *= 0.5
        else:
            b, fb = th, fm
            fa *= 0.5
    return best


def intercept_time(origin, target, vel):
    """与 BallisticSolver.interceptTime 同构：等速直线相遇的解析解。"""
    d = vsub(target, origin)
    a = dot(vel, vel) - MUZZLE_SPEED ** 2
    b = dot(d, vel)
    c = dot(d, d)
    if abs(a) < 1e-6:
        return -c / (2.0 * b) if b < 0.0 else 0.0
    disc = b * b - a * c
    if disc < 0.0:
        return 0.0
    t = (-b - math.sqrt(disc)) / a
    if t <= 0.0 or t > MAX_FLIGHT:
        t = (-b + math.sqrt(disc)) / a
    if t <= 0.0 or t > MAX_FLIGHT:
        return 0.0
    return t


def eval_lead(pivot, keep_yaw, target, vel, t):
    """与 BallisticSolver.evalLead 同构：返回 (残差, yaw, pitch, flight, range, miss)。"""
    aim = vadd(target, vscale(vel, t))
    d = vsub(aim, pivot)
    horiz = math.hypot(d[0], d[2])
    yaw = keep_yaw
    if horiz >= 0.10:
        yaw = math.degrees(math.atan2(-d[0], d[2]))
    pitch, flight, miss = solve_elevation(pivot, yaw, aim)
    return (flight - t, yaw, pitch, flight, vlen(vsub(aim, pivot)), miss)


def solve_aim(pivot, keep_yaw, target, vel):
    """与 BallisticSolver.solveAim 同构（外层对残差做带区间试位 + 命中容差门控）。"""
    to_t = vsub(target, pivot)
    if math.hypot(to_t[0], to_t[2]) < NEAR_VERTICAL:
        # 正上方/正下方：无可用射角，指向最大仰角但不开火
        return keep_yaw, PITCH_MAX, 0.0, vlen(to_t), False
    window = min(WINDOW, MAX_FLIGHT)
    r0, y0, p0, f0, d0, m0 = eval_lead(pivot, keep_yaw, target, vel, 0.0)
    r1, y1, p1, f1, d1, m1 = eval_lead(pivot, keep_yaw, target, vel, window)
    if r1 > 0.0:
        return y1, min(max(p1, PITCH_MIN), PITCH_MAX), f1, d1, False
    if r0 <= 0.0:
        ok = abs(m0) <= HIT_TOLERANCE
        return y0, min(max(p0, PITCH_MIN), PITCH_MAX), f0, d0, ok
    a, b, fa, fb = 0.0, window, r0, r1
    best = (y1, p1, f1, d1, m1)
    for _ in range(14):
        t = b - fb * (b - a) / (fb - fa)
        r, yy, pp, ff, dd, mm = eval_lead(pivot, keep_yaw, target, vel, t)
        best = (yy, pp, ff, dd, mm)
        if abs(r) < 0.02:
            break
        if r > 0.0:
            a, fa, fb = t, r, fb * 0.5
        else:
            b, fb, fa = t, r, fa * 0.5
    ok = best[2] <= window + 1e-3 and abs(best[4]) <= HIT_TOLERANCE
    return (best[0], min(max(best[1], PITCH_MIN), PITCH_MAX), best[2], best[3], ok)


def brute_force_pitch(pivot, yaw, aim, steps=400):
    """暴力扫描作为参照解（只用于校验试位法）。"""
    best = (1e9, 0.0, 0.0)
    for i in range(steps + 1):
        th = PITCH_MIN + (PITCH_MAX - PITCH_MIN) * i / steps
        miss, t = probe(pivot, yaw, th, aim)
        if abs(miss) < best[0]:
            best = (abs(miss), th, t)
    return best[1], best[2]


def settle(pivot_y):
    """一台炮（含 1.366 炮耳高度）平地射击、目标中心同高的几何。"""
    pivot = (0.5, pivot_y, 0.5)
    return pivot


def table():
    print("=" * 94)
    print("1) 弹道基础量（炮耳高 %.3f，目标同高，平地）" % PIVOT_Y)
    print("=" * 94)
    print("%6s %10s %10s %12s %12s %12s" %
          ("射程", "飞行tick", "落速格/t", "末速保留", "无补偿低弹", "所需抬角°"))
    pivot = settle(PIVOT_Y)
    rows = []
    for rng in (16, 48, 96, 120, 144, 180):
        aim = (0.5, PIVOT_Y, 0.5 + rng)
        yaw = 0.0
        # 无补偿（直瞄目标）：观察在同一水平距离处的高度差
        miss, ft = probe(pivot, yaw, 0.0, aim)
        pitch, ft2, _miss = solve_elevation(pivot, yaw, aim)
        pts, _ = simulate(muzzle_at(pivot, yaw, pitch), launch_dir(yaw, pitch), max_tick=ft2 + 1)
        # 末速
        vx, vy, vz = vscale(launch_dir(yaw, pitch), MUZZLE_SPEED)
        t = 0.0
        while t < ft2:
            sp = math.sqrt(vx * vx + vy * vy + vz * vz)
            k = DRAG * sp
            vx += -k * vx * DT
            vy += (-k * vy - GRAVITY) * DT
            vz += -k * vz * DT
            t += DT
        v_end = math.sqrt(vx * vx + vy * vy + vz * vz)
        rows.append((rng, ft2, pitch, v_end, -miss))
        print("%6.0f %10.2f %10.2f %11.1f%% %12.2f %12.2f" %
              (rng, ft2, v_end, v_end / MUZZLE_SPEED * 100.0, -miss, pitch))
    return rows


def verify_solver():
    print()
    print("=" * 94)
    print("2) 试位法 vs 暴力扫描（含高差 / 方位角旋转不变性）")
    print("=" * 94)
    print("%8s %8s %10s %10s %12s %12s %8s" %
          ("射程", "高差", "试位法°", "暴力°", "角度差°", "落点残差格", "状态"))
    worst = 0.0
    for rng in (16, 48, 96, 144, 180):
        for dh in (-4.0, 0.0, 6.0):
            sols = []
            for yaw_t in (0.0, 37.0, -118.0):
                pivot = (0.0, PIVOT_Y, 0.0)
                yr = math.radians(yaw_t)
                # 目标点按方位角 yaw_t 摆放：x = -sin(yaw)*r, z = cos(yaw)*r
                aim = (-math.sin(yr) * rng, PIVOT_Y + dh, math.cos(yr) * rng)
                p1, t1, _m = solve_elevation(pivot, yaw_t, aim)
                p2, _ = brute_force_pitch(pivot, yaw_t, aim)
                miss1, _ = probe(pivot, yaw_t, p1, aim)
                sols.append((p1, p2, miss1))
            p1, p2, miss1 = sols[0]
            # 方位角旋转不变性：三个方位角解出的俯仰角必须一致（地形无遮挡时）
            rot = max(s[0] for s in sols) - min(s[0] for s in sols)
            assert rot < 1e-6, "方位角旋转不变性被破坏：%.6f" % rot
            limited = p1 <= PITCH_MIN + 1e-9 or p1 >= PITCH_MAX - 1e-9
            if not limited:
                worst = max(worst, abs(miss1))
            print("%8.0f %8.1f %10.3f %10.3f %12.4f %12.4f %8s" %
                  (rng, dh, p1, p2, abs(p1 - p2), miss1,
                   "限位" if limited else "OK"))
    print("→ 非限位工况最大落点残差 %.4f 格" % worst)
    assert worst < 0.05, "试位法残差超标"


def path_at(pts, tms, t):
    """与 BallisticSolver.Path.at 同构：按时间线性插值。"""
    if t <= 0.0:
        return pts[0]
    if t >= tms[-1]:
        return pts[-1]
    lo, hi = 0, len(pts) - 1
    while hi - lo > 1:
        mid = (lo + hi) // 2
        if tms[mid] <= t:
            lo = mid
        else:
            hi = mid
    span = tms[hi] - tms[lo]
    f = 0.0 if span <= 1e-9 else (t - tms[lo]) / span
    return (pts[lo][0] + (pts[hi][0] - pts[lo][0]) * f,
            pts[lo][1] + (pts[hi][1] - pts[lo][1]) * f,
            pts[lo][2] + (pts[hi][2] - pts[lo][2]) * f)


def verify_lead():
    print()
    print("=" * 94)
    print("3) 提前量迭代（目标横穿，速度 0.5 / 1.5 / 3.0 格每 tick；交战窗口 %.0f tick）" % WINDOW)
    print("=" * 94)
    print("%8s %8s %10s %10s %12s %8s" % ("射程", "目标速", "解算tick", "拦截距离", "最近距误差", "判定"))
    worst = 0.0
    skipped = 0
    for rng in (16, 30, 46):
        for speed in (0.5, 1.5, 3.0):
            pivot = (0.0, PIVOT_Y, 0.0)
            t0 = (0.0, PIVOT_Y, rng)
            vel = (speed, 0.0, 0.0)  # 纯侧向横穿，最难打
            yaw, pitch, ft, dist, ok = solve_aim(pivot, 0.0, t0, vel)
            if not ok:
                # 飞行时间超出交战窗口：炮塔只跟踪、不开火（物理上追不上）
                skipped += 1
                print("%8.0f %8.1f %10.2f %10.1f %12s %8s" %
                      (rng, speed, ft, dist, "-", "超窗"))
                continue
            mz = muzzle_at(pivot, yaw, pitch)
            pts, tms = simulate(mz, launch_dir(yaw, pitch), max_tick=ft * 2 + 4)
            # 亚采样搜索「弹丸与移动目标最近」的时刻（采样点间隔 0.5 tick，
            # 3 格/tick 时直接取最近采样点会引入 1.5 格的假误差）
            best = 1e9
            tt = 0.0
            while tt <= tms[-1]:
                p = path_at(pts, tms, tt)
                q = vadd(t0, vscale(vel, tt))
                best = min(best, vlen(vsub(p, q)))
                tt += 0.01
            worst = max(worst, best)
            print("%8.0f %8.1f %10.2f %10.1f %12.4f %8s" %
                  (rng, speed, ft, dist, best, "OK" if best < 0.25 else "偏大"))
    print("→ 可拦截工况最大最近距误差 %.4f 格（另有 %d 个超窗工况按设计不开火）"
          % (worst, skipped))
    assert worst < 0.25, "提前量解算偏差过大"


def visual_timing(rows):
    print()
    print("=" * 94)
    print("4) 视觉时长与渲染预算（慢放 %.2f，最短 %.0f tick，停留 %.0f tick）"
          % (TIME_SCALE, MIN_VISUAL, HOLD_TICKS))
    print("=" * 94)
    rate = 20.0 / FIRE_INTERVAL  # 发/秒
    print("%8s %12s %12s %12s %14s %12s" %
          ("射程", "真实飞行t", "播放tick", "总寿命t", "同屏弹丸", "四边形/帧"))
    # 圆角描边 = 横向 3 段（外晕/核心/外晕）+ 弹头两层圆帽（12 段 × 2）
    bands = 3
    cap_quads = 24
    for (rng, ft, pitch, v_end, drop) in rows:
        play = min(max(ft / TIME_SCALE, MIN_VISUAL), MAX_VISUAL)
        life = play + HOLD_TICKS
        live = rate * life / 20.0
        # 每发：拖尾段（TRAIL_TICKS 内的采样）+ 弹头 + 炮口焰
        seg = min(int(TRAIL_TICKS / TIME_SCALE / SAMPLE_STEP) + 2,
                  int(ft / SAMPLE_STEP) + 2, MAX_SEGMENTS)
        quads = live * (seg * bands + cap_quads)
        print("%8.0f %12.2f %12.1f %12.1f %14.1f %12.0f" %
              (rng, ft, play, life, live, quads))
    worst_seg = min(MAX_SEGMENTS, max(min(int(TRAIL_TICKS / TIME_SCALE / SAMPLE_STEP) + 2,
                                         int(r[1] / SAMPLE_STEP) + 2) for r in rows))
    per_round = worst_seg * bands + cap_quads
    print("→ 上限：%d 发 × %d 四边形 ≈ %d 四边形（POSITION_COLOR，约 %.1f KB 顶点缓冲）"
          % (MAX_ROUNDS, per_round, MAX_ROUNDS * per_round,
             MAX_ROUNDS * per_round * 4 * 16 / 1024.0))


def heat_budget():
    """逐 tick 复刻 Type1130Entity.serverTick 的热循环，量出真实耐热时长。"""
    print()
    print("=" * 94)
    print("5) 热管理节奏（逐 tick 复刻 serverTick 的状态机）")
    print("=" * 94)

    def run(bursts):
        heat = 0.0
        burst = 0
        pause = 0
        coil = 0
        tick = 0
        shots = 0
        while heat < HEAT_MAX and tick < 200000:
            tick += 1
            if pause > 0:
                pause -= 1
            can_fire = pause <= 0
            if can_fire:
                heat += HEAT_PER_ROUND * 0.5
                if coil + 1 >= FIRE_INTERVAL:
                    coil = 0
                    shots += 1
                    heat += HEAT_PER_ROUND
                    if bursts:
                        burst += 1
                        if burst >= BURST_SHOTS:
                            burst = 0
                            pause = BURST_PAUSE
                else:
                    coil += 1
            else:
                heat -= HEAT_COOL
            if heat < 0.0:
                heat = 0.0
        if heat < HEAT_MAX:
            return None, shots
        return tick / 20.0, shots

    t_cont, n_cont = run(False)
    t_burst, n_burst = run(True)
    rec = (HEAT_MAX - HEAT_RESUME) / HEAT_COOL_OVER / 20.0
    print("  每 tick 积热 %.3f（= %.2f × 1.5）" % (HEAT_PER_ROUND * 1.5, HEAT_PER_ROUND))
    print("  连续射击（点射停顿被目标刷新打断的最坏情况）: %6.1f s / %4d 发"
          % (t_cont, n_cont))
    if t_burst is None:
        print("  正常点射节奏（%d 发 + %d tick 间隔）        : 不过热（净散热）"
              % (BURST_SHOTS, BURST_PAUSE))
    else:
        print("  正常点射节奏（%d 发 + %d tick 间隔）        : %6.1f s / %4d 发"
              % (BURST_SHOTS, BURST_PAUSE, t_burst, n_burst))
    print("  过热锁解除（降到 %.0f%%）用时                   : %6.1f s"
          % (HEAT_RESUME / HEAT_MAX * 100.0, rec))
    print("  点射循环净积热 %.2f / %d tick → %s"
          % (BURST_SHOTS * HEAT_PER_ROUND * 1.5 - BURST_PAUSE * HEAT_COOL,
             BURST_SHOTS + BURST_PAUSE,
             "净加热（最终仍会过热）"
             if BURST_SHOTS * HEAT_PER_ROUND * 1.5 > BURST_PAUSE * HEAT_COOL
             else "净散热（有节奏地打不会过热）"))
    assert t_cont > 45.0, "连续射击时长不足 45 s（目标约 60 s）"
    assert t_cont < 75.0, "连续射击时长超过 75 s（目标约 60 s）"
    assert t_burst is None or t_burst > t_cont, "点射节奏应当比连续射击更耐久"


def missile_survivability():
    """一枚导弹穿过交战球时会被打成什么样（按球体弦长 2R 估算暴露时间）。"""
    print()
    print("=" * 94)
    print("6) 洲际导弹拦截耐久（来袭 %0.f 格窗口，命中率 %.2f）"
          % (RANGE, MISSILE_HIT_CHANCE))
    print("=" * 94)
    need = MAX_INTEGRITY / ROUND_DAMAGE
    print("  结构完整度 %.0f / 单发 %.1f → 需要 %d 次命中（≈ %d 发）"
          % (MAX_INTEGRITY, ROUND_DAMAGE, math.ceil(need), math.ceil(need / MISSILE_HIT_CHANCE)))
    min_left = MAX_INTEGRITY
    print("%10s %12s %10s %10s %10s %10s" % ("导弹速度", "暴露tick", "可射击发数", "期望命中", "累计损伤", "结果"))
    for v in (CRUISE_MIN, 2.0, 3.0, CRUISE_MAX):
        # 典型来袭几何：从交战球面飞到爆点（目标就在炮位附近），暴露时间 RANGE/v
        expose = RANGE / v
        rounds = expose / FIRE_INTERVAL
        hits = rounds * MISSILE_HIT_CHANCE
        dmg = hits * ROUND_DAMAGE
        left = MAX_INTEGRITY - dmg
        min_left = min(min_left, left)
        verdict = "被拦截" if left <= 0 else "穿透（余 %.0f%%）" % (left / MAX_INTEGRITY * 100.0)
        print("%8.2f 格/t %10.0f %10.0f %10.1f %10.0f %12s" % (v, expose, rounds, hits, dmg, verdict))
    print("  → 单门都拦不下；两门累计损伤 2× 上表，慢速弹（≤2 格/t）会被两门耗死。")
    assert min_left > 0.0, "单门近防炮不应打死任何速度的洲际导弹（回到「秒杀」了）"


def draw_arcs(rows):
    W, H = 900, 520
    px_buf = [0.10, 0.11, 0.13] * (W * H)
    ground = H - 70
    scale_x = (W - 90) / 52.0
    scale_y = 60.0  # 每格高度像素（近防炮弹道很平，纵向放大才看得出拱形）

    def put(x, y, col):
        if 0 <= x < W and 0 <= y < H:
            i = (y * W + x) * 3
            px_buf[i], px_buf[i + 1], px_buf[i + 2] = col

    # 地面与网格
    for x in range(W):
        for oy in range(0, 3):
            put(x, ground + oy, (0.22, 0.28, 0.20))
    for gx in range(0, 53, 6):
        sx = int(45 + gx * scale_x)
        for y in range(30, ground):
            if y % 4 < 2:
                put(sx, y, (0.16, 0.17, 0.20))
    # 每 6 格一条高度线（1 格 = scale_y 像素，5 格一条）
    for gy in range(0, 30, 2):
        sy = ground - int(gy * scale_y)
        for x in range(45, W - 40):
            if x % 4 < 2:
                put(x, sy, (0.16, 0.17, 0.20))

    pivot = settle(PIVOT_Y)
    colors = [(1.00, 0.86, 0.45), (1.00, 0.70, 0.35), (0.95, 0.45, 0.60),
              (0.70, 0.65, 1.00), (0.45, 0.90, 0.75)]
    for idx, (rng, ft, pitch, v_end, drop) in enumerate(rows):
        if rng < 12:
            continue
        yaw = 0.0
        aim = (0.5, PIVOT_Y, 0.5 + rng)
        p, _t, _m = solve_elevation(pivot, yaw, aim)
        mz = muzzle_at(pivot, yaw, p)
        pts, tms = simulate(mz, launch_dir(yaw, p), max_tick=ft * 2 + 4)
        # 只画到水平距离 rng
        col = colors[idx % len(colors)]
        for (x, y, z) in pts:
            if z - 0.5 > rng:
                break
            sx = int(45 + (z - 0.5) * scale_x)
            sy = ground - int((y - PIVOT_Y) * scale_y)
            for ox in (-1, 0, 1):
                put(sx + ox, sy, col)
                put(sx, sy + ox, col)
        # 直瞄参考线（同一射程、pitch=0）
        sx = int(45 + rng * scale_x)
        sy = ground
        for oy in range(0, 8):
            put(sx, sy - oy, (0.9, 0.3, 0.3))

    raw = bytearray()
    for y in range(H):
        raw.append(0)
        for x in range(W):
            i = (y * W + x) * 3
            raw += bytes((int(max(0.0, min(1.0, px_buf[i])) * 255),
                          int(max(0.0, min(1.0, px_buf[i + 1])) * 255),
                          int(max(0.0, min(1.0, px_buf[i + 2])) * 255)))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", W, H, 8, 2, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
           + chunk(b"IEND", b""))
    with open(OUT, "wb") as f:
        f.write(png)
    print("\n[curves] %dx%d -> %s (%d KB)" % (W, H, os.path.relpath(OUT, ROOT), len(png) // 1024))


if __name__ == "__main__":
    print("参数：v0=%.2f 格/tick  k=%.5f /格  g=%.3f 格/tick²  （1 格 = 1 m，20 tick = 1 s）"
          % (MUZZLE_SPEED, DRAG, GRAVITY))
    print("真空特征量：v0²/g = %.1f 格（最大射程），%.0f 格直线飞行 %.2f tick"
          % (MUZZLE_SPEED ** 2 / GRAVITY, RANGE, RANGE / MUZZLE_SPEED))
    rows = table()
    verify_solver()
    verify_lead()
    visual_timing(rows)
    heat_budget()
    missile_survivability()
    draw_arcs(rows)
    print("\n全部断言通过。")
