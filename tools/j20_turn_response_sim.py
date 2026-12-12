#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 横滚/协调转弯 FBW 链阶跃响应仿真。

对齐 FlightModel.step() 的实现语义：
  1. 客户端输入低通  smooth += (cmd - smooth) * INPUT_SMOOTH
  2. 坡度指令        targetBank = smooth * bankLimit(speed)
  3. PD 滚转率       tgtRate = clamp(bankErr*GAIN - rate*DAMP, +/-RATE_MAX)
  4. 率一阶逼近      rate = approach(rate, tgtRate, APPROACH)
  5. 坡度积分        bank += rate
  6. 协调转弯        omega = clamp(g*tan(bank)/v, +/-YAW_MAX) * (1 - |rate|/RATE_MAX)

对比旧参数与优化参数在满舵 D 下的 bank(t) / heading(t)。
"""
import math

DEG = math.pi / 180.0
RAD = 180.0 / math.pi
GRAVITY = 0.060  # blocks/tick^2


def approach(cur, tgt, step):
    d = tgt - cur
    if d > step:
        return cur + step
    if d < -step:
        return cur - step
    return tgt


def simulate(speed, params, ticks=60):
    sm = 0.0   # 平滑输入
    rate = 0.0 # 滚转率 deg/tick
    bank = 0.0 # 坡度 deg
    hdg = 0.0  # 航向 deg
    rows = []
    marks = {}
    for t in range(ticks):
        sm += (1.0 - sm) * params["INPUT_SMOOTH"]
        bank_limit = min(max(speed * params["BANK_PER_SPEED"],
                             params["MIN_BANK"], ), params["MAX_BANK"])
        tgt_bank = sm * bank_limit
        err = max(-120.0, min(120.0, tgt_bank - bank))
        tgt_rate = max(-params["RATE_MAX"],
                       min(params["RATE_MAX"], err * params["GAIN"] - rate * params["DAMP"]))
        rate = approach(rate, tgt_rate, params["APPROACH"])
        bank += rate
        blend = 1.0 - min(abs(rate) / params["RATE_MAX"], 1.0)
        omega = 0.0
        if abs(bank) > 0.05 and abs(bank) < 70.0:
            vh = speed  # 近似水平速度
            coord = GRAVITY * math.tan(bank * DEG) / max(vh, 0.8) * RAD
            omega = max(-params["YAW_MAX"], min(params["YAW_MAX"], coord)) * blend
        hdg += omega
        if t % 5 == 0:
            rows.append((t, sm, bank, rate, omega, hdg))
        for gate, label in ((30.0, "bank30"), (55.0, "bank55")):
            if label not in marks and bank >= gate:
                marks[label] = t
        if "hdg30" not in marks and hdg >= 30.0:
            marks["hdg30"] = t
    return rows, marks


OLD = dict(INPUT_SMOOTH=0.28, BANK_PER_SPEED=30.0, MIN_BANK=20.0, MAX_BANK=60.0,
           GAIN=0.16, DAMP=0.75, RATE_MAX=8.0, APPROACH=3.0, YAW_MAX=3.5)
NEW = dict(INPUT_SMOOTH=0.45, BANK_PER_SPEED=38.0, MIN_BANK=24.0, MAX_BANK=60.0,
           GAIN=0.28, DAMP=0.55, RATE_MAX=10.0, APPROACH=6.0, YAW_MAX=4.5)

for speed in (1.0, 1.4, 2.0):
    old_rows, old_marks = simulate(speed, OLD)
    new_rows, new_marks = simulate(speed, NEW)
    print(f"\n===== 巡航空速 {speed:.1f} blocks/tick，满舵 D =====")
    print(f"{'t':>3} | {'OLD bank':>9} {'OLD hdg':>8} | {'NEW bank':>9} {'NEW hdg':>8}")
    for (t, sm1, b1, r1, o1, h1), (_, sm2, b2, r2, o2, h2) in zip(old_rows, new_rows):
        print(f"{t:>3} | {b1:>8.1f}° {h1:>7.1f}° | {b2:>8.1f}° {h2:>7.1f}°")
    print(f"  达 30° 坡度: OLD t={old_marks.get('bank30','>60')}  NEW t={new_marks.get('bank30','>60')}")
    print(f"  达 55° 坡度: OLD t={old_marks.get('bank55','>60')}  NEW t={new_marks.get('bank55','>60')}")
    print(f"  航向转 30°:  OLD t={old_marks.get('hdg30','>60')}  NEW t={new_marks.get('hdg30','>60')}")

# 稳定性快检：线性区特征根
for name, p in (("OLD", OLD), ("NEW", NEW)):
    tr = 1.0 + p["DAMP"] - p["GAIN"]
    det = p["DAMP"]
    disc = tr * tr - 4 * det
    if disc >= 0:
        r1 = (tr + math.sqrt(disc)) / 2
        r2 = (tr - math.sqrt(disc)) / 2
        print(f"\n[{name}] 特征根(实): {r1:.3f}, {r2:.3f}  |λ|max={max(abs(r1),abs(r2)):.3f}")
    else:
        mod = math.sqrt(det)
        print(f"\n[{name}] 特征根(复): |λ|={mod:.3f} (每 tick 衰减 {(1-mod)*100:.0f}%)")
