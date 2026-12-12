#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 大坡度持续转弯的 3 自由度诊断仿真。

目的不是复刻画面，而是回答一个具体问题：
**压满坡度持续转弯时，机头转过的角度和速度矢量转过的角度是否一致？**

FlightModel.step() 的做法是：
  1. 姿态（四元数）按协调转弯角速度 ω = g·tanφ/v 绕**世界 Y 轴**旋转；
  2. 速度矢量**不直接旋转**，只靠升力的水平分量把速度掰弯。
若两者速率不一致，差值就是持续侧滑角（drift）：
  - drift > 0：机头指在转弯内侧、机体往圆外飘（转向不足 / 甩尾）；
  - drift < 0：机头甩在圆外（转向过度）。
drift 只能靠 SIDESLIP_DAMP=0.05 慢慢吃掉，而它同时也在消耗能量。

对齐的常量全部取自 FlightModel.java，改常量后请同步本脚本。
"""
import math

from j20_spec import J20

DEG = math.pi / 180.0
RAD = 180.0 / math.pi

# ---- 常数一律取自 FlightSpec.java（tools/j20_spec.py 解析），不再手抄 ----
GRAVITY = 0.060
MAX_THRUST = J20["maxThrust"]
AB_THRUST_MULT = J20["abThrustMult"]
THRUST = MAX_THRUST * AB_THRUST_MULT
LIFT_K = J20["liftK"]
LIFT_SLOPE = J20["liftSlope"]
CL_MAX = J20["clMax"]
CL_LINEAR_MAX = J20["clLinearMax"]
CD_POST_STALL = J20["cdPostStall"]
DRAG_K = J20["dragK"]
CD0 = J20["cd0"]
INDUCED_K = J20["inducedK"]
MAX_LOAD_FACTOR = J20["maxLoadFactor"]
SIDESLIP_DAMP = 0.05
SIDESLIP_DAMP_MIN_SPEED = 0.35
WING_INCIDENCE_DEG = J20["wingIncidenceDeg"]
MIN_COS_BANK = 0.18
COMP_FADE_START_RAD = 1.309
COMP_FADE_END_RAD = 1.658
AOA_KNEE = CL_LINEAR_MAX / LIFT_SLOPE * RAD - WING_INCIDENCE_DEG

# FBW
BANK_PER_SPEED = J20["bankPerSpeed"]
MIN_BANK_LIMIT_DEG = J20["minBankLimitDeg"]
MAX_BANK_DEG = J20["maxBankDeg"]
BANK_GAIN = J20["bankGain"]
BANK_DAMP = J20["bankDamp"]
RATE_ROLL_MAX = J20["rateRollMax"]
ROLL_RATE_APPROACH = J20["rateRollApproach"]
YAW_TURN_MAX = J20["rateYawTurnMax"]
COORD_MIN_SPEED = J20["coordMinSpeed"]
INPUT_SMOOTH_TURN = 0.62
CONTROL_REF_SPEED = J20["controlRefSpeed"]
AUTHORITY_MIN = J20["authorityMin"]
MAX_SPEED = J20["maxSpeed"]


def cl_soft(alpha_rad):
    """Cl：线性段 + 涡升饱和平台（与 FlightModel.step 同式）。"""
    raw = LIFT_SLOPE * (alpha_rad + WING_INCIDENCE_DEG * DEG)
    a = abs(raw)
    if a > CL_LINEAR_MAX:
        span = CL_MAX - CL_LINEAR_MAX
        a = CL_LINEAR_MAX + span * (1.0 - math.exp(-(a - CL_LINEAR_MAX) / span))
    return math.copysign(a, raw)


def turn_authority(speed):
    return clamp((speed / CONTROL_REF_SPEED) ** 0.65, 0.30, 1.0)


def clamp(v, lo, hi):
    return lo if v < lo else (hi if v > hi else v)


def approach(cur, tgt, step):
    d = tgt - cur
    if d > step:
        return cur + step
    if d < -step:
        return cur - step
    return tgt


def basis(heading_deg, pitch_deg, bank_deg):
    """返回 (nose, right, up) 单位向量（MC 约定：yaw 0 = +Z）。"""
    ps, th, ph = math.radians(heading_deg), math.radians(pitch_deg), math.radians(bank_deg)
    nose = (-math.sin(ps) * math.cos(th), math.sin(th), math.cos(ps) * math.cos(th))
    # 水平右向量 = forward × up（MC 约定：yaw 0 朝 +Z 时右手边是 -X）
    rx, ry, rz = -nose[2], 0.0, nose[0]
    rl = math.hypot(rx, rz) or 1.0
    r0 = (rx / rl, 0.0, rz / rl)
    # 机体上方 = right × nose
    u0 = (r0[1] * nose[2] - r0[2] * nose[1],
          r0[2] * nose[0] - r0[0] * nose[2],
          r0[0] * nose[1] - r0[1] * nose[0])
    c, s = math.cos(ph), math.sin(ph)
    right = (r0[0] * c - u0[0] * s, r0[1] * c - u0[1] * s, r0[2] * c - u0[2] * s)
    up = (u0[0] * c + r0[0] * s, u0[1] * c + r0[1] * s, u0[2] * c + r0[2] * s)
    return nose, right, up


def ln(v):
    return math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])


def heading_of(v):
    return math.degrees(math.atan2(-v[0], v[2]))


def simulate(speed0, ticks=240, hold=True, yaw_cap=YAW_TURN_MAX,
             bank_holds=True, blend_on=True, label=""):
    v = [0.0, 0.0, speed0]
    x = y = z = 0.0
    hdg = 0.0      # 姿态航向
    pitch = 0.0
    bank = 0.0
    rate = 0.0
    sm = 0.0
    throttle = 1.0
    rows = []
    prev_vel_hdg = heading_of(v)
    for t in range(ticks):
        speed = ln(v)
        nose, right, up = basis(hdg, pitch, bank)
        vhat = [v[0] / speed, v[1] / speed, v[2] / speed] if speed > 1e-6 else nose

        # ---- 升力 ----
        v_up = v[0] * up[0] + v[1] * up[1] + v[2] * up[2]
        v_fwd = v[0] * nose[0] + v[1] * nose[1] + v[2] * nose[2]
        alpha = math.atan2(-v_up, v_fwd) if speed > 1e-4 else 0.0
        cl = cl_soft(alpha)
        bank_abs = abs(bank * DEG)
        fade = 1.0 - clamp((bank_abs - COMP_FADE_START_RAD)
                           / (COMP_FADE_END_RAD - COMP_FADE_START_RAD), 0.0, 1.0)
        if fade > 0.0:
            boost = 1.0 / max(MIN_COS_BANK, math.cos(bank_abs)) - 1.0
            cl *= 1.0 + boost * fade
        fwd_factor = clamp(v_fwd / max(speed, 1e-4), 0.0, 1.0)
        lift = LIFT_K * speed * speed * cl * (0.30 + 0.70 * fwd_factor)
        lift = clamp(lift, -MAX_LOAD_FACTOR * GRAVITY, MAX_LOAD_FACTOR * GRAVITY)

        f = [nose[0] * throttle * THRUST, nose[1] * throttle * THRUST - GRAVITY,
             nose[2] * throttle * THRUST]
        if speed > 1e-4 and abs(lift) > 1e-6:
            udv = up[0] * vhat[0] + up[1] * vhat[1] + up[2] * vhat[2]
            lx, ly, lz = (up[0] - udv * vhat[0], up[1] - udv * vhat[1], up[2] - udv * vhat[2])
            ll = math.sqrt(lx * lx + ly * ly + lz * lz) or 1.0
            f[0] += lift * lx / ll
            f[1] += lift * ly / ll
            f[2] += lift * lz / ll
        if speed > 1e-4:
            cd = CD0 + INDUCED_K * cl * cl
            over = abs(math.degrees(alpha)) - AOA_KNEE
            if over > 0.0:
                cd += CD_POST_STALL * (1.0 - math.exp(-over / 18.0))
            drag = DRAG_K * speed * speed * cd
            f = [f[0] - drag * vhat[0], f[1] - drag * vhat[1], f[2] - drag * vhat[2]]
        if speed > SIDESLIP_DAMP_MIN_SPEED:
            sx, sy, sz = (v[0] - nose[0] * v_fwd, v[1] - nose[1] * v_fwd, v[2] - nose[2] * v_fwd)
            ss = math.sqrt(sx * sx + sy * sy + sz * sz)
            if ss > 1e-5:
                d = min(SIDESLIP_DAMP * ss, 0.35)
                f[0] -= sx * d
                f[1] -= sy * d
                f[2] -= sz * d

        v = [v[0] + f[0], v[1] + f[1], v[2] + f[2]]
        sp = ln(v)
        if sp > MAX_SPEED:
            v = [c * MAX_SPEED / sp for c in v]
        x += v[0]
        y += v[1]
        z += v[2]

        # ---- FBW（满舵持续转向）----
        sm += (1.0 - sm) * INPUT_SMOOTH_TURN
        speed = ln(v)
        bank_limit = clamp(speed * BANK_PER_SPEED, MIN_BANK_LIMIT_DEG, MAX_BANK_DEG)
        # 坡度保持棘轮：已建立的坡度不随空速回缩（FlightModel 同款）
        if hold and sm * bank > 0.0 and abs(bank) > bank_limit and abs(bank) <= MAX_BANK_DEG:
            bank_limit = abs(bank)
        tgt_bank = sm * bank_limit if hold else 0.0
        if bank_holds:
            err = clamp(tgt_bank - bank, -120.0, 120.0)
        else:
            err = 0.0
        # 速度剖面限幅（与 FlightModel.bankCommandChannel 同款）
        cap = min(RATE_ROLL_MAX, math.sqrt(2.0 * abs(err) * ROLL_RATE_APPROACH)) if bank_holds else RATE_ROLL_MAX
        tgt_rate = clamp(err * BANK_GAIN - rate * BANK_DAMP, -cap, cap)
        tgt_rate *= turn_authority(speed)
        rate = approach(rate, tgt_rate, ROLL_RATE_APPROACH)
        bank += rate

        # ---- 协调转弯 ----
        coord = 0.0
        bank_abs_deg = abs(bank)
        if bank_abs_deg > 3.0 and bank_abs_deg < 70.0:
            vhoriz = math.hypot(v[0], v[2])
            omega = GRAVITY * math.tan(bank * DEG) / max(vhoriz, COORD_MIN_SPEED) * RAD
            blend = (1.0 - min(abs(rate) / RATE_ROLL_MAX, 1.0)) if blend_on else 1.0
            coord = yaw_cap * math.tanh(omega / yaw_cap) * blend
        # 航迹补差（与 FlightModel 协调转弯段同款）：气动只掰了 path_rate，
        # 差值补到速度矢量上，保证「机头转多少、航迹就转多少」。
        path_rate = 0.0
        if math.hypot(v[0], v[2]) > 0.10:
            path_rate = heading_of(v) - prev_vel_hdg
            path_rate = (path_rate + 180.0) % 360.0 - 180.0
        deficit = coord - path_rate
        if abs(deficit) > 0.02:
            dd = math.radians(deficit)
            vx, vz = v[0], v[2]
            v[0] = vx * math.cos(dd) - vz * math.sin(dd)
            v[2] = vx * math.sin(dd) + vz * math.cos(dd)
        hdg += coord

        vel_hdg = heading_of(v)
        drift = math.degrees(math.atan2(math.sin(math.radians(hdg - vel_hdg)),
                                        math.cos(math.radians(hdg - vel_hdg))))
        if t % 10 == 0 or t == ticks - 1:
            rows.append((t, bank, speed, y - 0.0, math.hypot(v[0], v[2]), drift, alpha * RAD))
        prev_vel_hdg = vel_hdg
    return rows


def report(title, **kw):
    print(f"\n===== {title} =====")
    print(f"{'t':>4} {'坡度':>7} {'空速':>7} {'高度':>8} {'水平速':>7} {'侧滑':>7} {'迎角':>7}")
    for t, bank, spd, alt, vh, drift, aoa in simulate(**kw):
        print(f"{t:>4} {bank:>6.1f}° {spd:>7.3f} {alt:>8.1f} {vh:>7.3f} "
              f"{drift:>6.1f}° {aoa:>6.1f}°")


if __name__ == "__main__":
    report("现状：1.4 格/t 满舵持续转弯", speed0=1.4)
    report("现状：2.0 格/t 满舵持续转弯", speed0=2.0)
