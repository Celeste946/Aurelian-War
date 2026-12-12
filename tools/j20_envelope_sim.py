#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 包线复算（架构文档 §7 的方法，常数直接读 FlightSpec.java）。

逐 tick 复现 FlightModel.step() 的「力 + 抬轮 + 离地门」部分，跳过碰撞，用于
在进游戏之前回答四个问题：

  1. 平飞最小速度 / 军推极速 / 加力极速 是否仍落在可用区间；
  2. 地面滑跑极速是否高于抬轮速度 VR（否则永远抬不起头）；
  3. 加力起飞时序（离地 tick / 滑跑距离）是否合理，且「不拉杆不离地」仍成立；
  4. 各坡度稳定盘旋的需用 Cl 是否越界（软饱和下 clMax 是渐近值）。

用法：
    python tools/j20_envelope_sim.py            # 新参数
    python tools/j20_envelope_sim.py --old      # 打印重构前基线做对照
"""
import math
import sys

from j20_spec import J20, GRAVITY

DEG = math.pi / 180.0
RAD = 180.0 / math.pi

A = J20["aero"]
H = J20["handling"]
L = J20["limits"]
G = J20["ground"]


# ------------------------------------------------------------------ 基础模型

def cl_soft(alpha_deg):
    """升力系数：线性段 + 涡升饱和平台（与 FlightModel.step 同式）。"""
    raw = A["liftSlope"] * (alpha_deg * DEG + A["wingIncidenceDeg"] * DEG)
    a = abs(raw)
    if a > A["clLinearMax"]:
        span = A["clMax"] - A["clLinearMax"]
        a = A["clLinearMax"] + span * (1.0 - math.exp(-(a - A["clLinearMax"]) / span))
    return math.copysign(a, raw)


AOA_KNEE = A["clLinearMax"] / A["liftSlope"] * RAD - A["wingIncidenceDeg"]


def cd_total(cl, alpha_deg=0.0, ground=False, gear=False):
    cd = A["cd0"] + A["inducedK"] * cl * cl
    if ground:
        cd += 0.02
    elif gear:
        cd += A["cdGear"]
    over = abs(alpha_deg) - AOA_KNEE
    if over > 0:
        cd += A["cdPostStall"] * (1.0 - math.exp(-over / 18.0))
    return cd


def drag(v, cl, **kw):
    return A["dragK"] * v * v * cd_total(cl, **kw)


def lift(v, cl):
    return min(A["liftK"] * v * v * cl, L["maxLoadFactor"] * GRAVITY)


def thrust(throttle=1.0, ab=False, ground=False):
    t = throttle * A["maxThrust"] * (A["abThrustMult"] if ab else 1.0)
    if ground:
        t *= G["thrustScale"]
    return t


def v_min():
    """升力极限（cl → clMax 的渐近）对应的平飞速度。"""
    return math.sqrt(GRAVITY / (A["liftK"] * A["clMax"]))


def level_speed(throttle=1.0, ab=False, max_iter=200):
    """平飞极速：T = D，Cl 由配平决定（cl = G / (k v²)）。"""
    lo, hi = 0.2, 6.0
    for _ in range(max_iter):
        mid = 0.5 * (lo + hi)
        cl = GRAVITY / (A["liftK"] * mid * mid)
        d = drag(mid, cl, gear=False)
        if d < thrust(throttle, ab):
            lo = mid
        else:
            hi = mid
    return 0.5 * (lo + hi)


def ground_roll_speed(throttle=1.0, ab=True):
    """地面滑跑极速：解 v = f·(v + T − D)，f = frictionRoll。"""
    lo, hi = 0.2, 4.0
    f = G["frictionRoll"]
    for _ in range(200):
        mid = 0.5 * (lo + hi)
        cl = cl_soft(0.0)
        acc = thrust(throttle, ab, ground=True) - drag(mid, cl, ground=True)
        nxt = (mid + acc) * f
        if nxt > mid:
            lo = mid
        else:
            hi = mid
    return 0.5 * (lo + hi)


# ------------------------------------------------------------------ 起飞时序

def takeoff(ab=True, rotate=True, throttle=1.0, max_ticks=1200):
    """滑跑 → 抬轮 → 离地。油门按 0.035/tick 建立（≈29 tick 到满），
    这是「时间对不上」的常见漏项：旧脚本不计油门建立会低估约 1.4 s。"""
    v, pitch, dist, on_ground, thr = 0.0, 0.0, 0.0, True, 0.0
    for t in range(1, max_ticks + 1):
        thr = min(throttle, thr + 0.035)
        if on_ground:
            cl = cl_soft(pitch)
            a = thrust(thr, ab, ground=True) - drag(v, cl, ground=True)
            v = (v + a) * G["frictionRoll"]
            dist += v
            if rotate and v >= G["rotateSpeed"]:
                auth = min(1.0, max(0.0, (v - G["rotateSpeed"])
                                    / (G["rotateFullSpeed"] - G["rotateSpeed"])))
                pitch = min(G["maxPitchDeg"] * auth, pitch + G["pitchRate"])
            gate = min(1.0, max(0.0, (v - G["liftOffSpeed"])
                                / (G["liftOffReleaseSpeed"] - G["liftOffSpeed"])))
            lf = A["liftK"] * v * v * cl_soft(pitch) * gate
            if lf > GRAVITY:
                return dict(ticks=t, v=v, dist=dist, pitch=pitch)
        else:
            break
    return None


# ------------------------------------------------------------------ 盘旋

def turn_table():
    """稳定盘旋。ω 先按 ω = g·tanφ/v 求出物理需求，再过 FlightModel 的 tanh
    软饱和（rateYawTurnMax）—— 后者才是游戏里实际拿到的航向角速度。"""
    rows = []
    cap = H["rateYawTurnMax"]
    # 顶层坡度取机型真实上限（FlightSpec.maxBankDeg），不再写死 68：
    # 参数下调后表里仍列 68° 会让人误以为该姿态还能飞出来。
    banks = sorted({30, 45, 60, int(round(H["maxBankDeg"]))})
    for bank in banks:
        b = bank * DEG
        n = 1.0 / math.cos(b)
        for v in (1.2, 1.5, 2.0, 2.5, 3.0):
            cl_req = n * GRAVITY / (A["liftK"] * v * v)
            omega_raw = GRAVITY * math.tan(b) / v          # rad/tick（航迹）
            omega_soft = cap * math.tanh(omega_raw * RAD / cap)   # 度/tick
            omega_dps = omega_soft * 20.0
            radius = v / (omega_soft * DEG)
            ok_load = n <= L["maxLoadFactor"] + 1e-6
            ok_cl = cl_req <= A["clMax"]
            rows.append((bank, v, n, cl_req, omega_raw * RAD * 20.0, omega_dps,
                         radius, 360.0 / omega_dps, ok_load, ok_cl))
    return rows


def main():
    print("=== J-20 包线复算（常数源：FlightSpec.java）===")
    print("  平飞最小速度（cl→clMax）  %.3f 格/t = %.1f m/s = %.0f km/h"
          % (v_min(), v_min() * 20, v_min() * 72))
    print("  军推平飞极速              %.3f 格/t = %.0f km/h" % (level_speed(), level_speed() * 72))
    ab_v = level_speed(ab=True)
    print("  加力平飞极速（阻力极限）  %.3f 格/t = %.0f km/h%s"
          % (ab_v, ab_v * 72, "（被 maxSpeed %.2f 截断）" % A["maxSpeed"] if ab_v > A["maxSpeed"] else ""))
    print("  地面滑跑极速（加力）      %.3f 格/t（VR=%.2f，需 > VR 才能抬满）"
          % (ground_roll_speed(ab=True), G["rotateSpeed"]))
    print("  地面滑跑极速（军推）      %.3f 格/t" % ground_roll_speed(ab=False))
    ge = ground_roll_speed(ab=True)
    margin = A["liftK"] * ge * ge * cl_soft(0.0) / GRAVITY
    print("  不拉杆的最大升力/重力       %.2f（必须 <1，否则推油门就起飞）" % margin)

    print("\n--- 起飞时序 ---")
    for label, kw in (("加力 + VR 拉杆", dict(ab=True, rotate=True)),
                      ("军推 + VR 拉杆", dict(ab=False, rotate=True)),
                      ("加力 不拉杆", dict(ab=True, rotate=False)),
                      ("军推 不拉杆", dict(ab=False, rotate=False))):
        r = takeoff(**kw)
        if r:
            print("  %-16s 离地 %3d tick（%.2f s）v=%.2f 滑跑 %.1f 格 俯仰 %.1f°"
                  % (label, r["ticks"], r["ticks"] * 0.05, r["v"], r["dist"], r["pitch"]))
        else:
            print("  %-16s 未离地" % label)

    print("\n--- 稳定盘旋（航迹） ---")
    print("  坡度  空速    n    需用Cl  ω物理  ω实际  半径(格) 360°(s)  判定")
    for bank, v, n, clr, wraw, w, r, t360, okn, okc in turn_table():
        verdict = "ok" if (okn and okc) else ("过载超限" if not okn else "升力不足")
        print("  %3d°  %.1f  %.2f  %.3f  %5.1f  %5.1f  %7.1f  %6.1f  %s"
              % (bank, v, n, clr, wraw, w, r, t360, verdict))

    print("\n--- 大迎角升力/阻力（软饱和） ---")
    print("    α°    Cl    升力(v=1.0)  cd      cl/cd")
    for a in (0, 8, 12, 16.6, 20, 25, 30, 40, 60, 90):
        cl = cl_soft(a)
        cd = cd_total(cl, a)
        print("  %5.1f  %.3f   %.3f     %.4f  %.2f" % (a, cl, A["liftK"] * cl, cd, cl / cd))


if __name__ == "__main__":
    main()
