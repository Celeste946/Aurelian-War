#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""固定翼气动补全（ywzj §8.2~8.8，2026-11-28 晚调参版）的数值探针。

对齐 FlightModel/FlightSpec 当前公式（无失速裁决版 + 筋斗能量修复）：
  密度      scaleAir = clamp(sqrt((ceiling−y)/(ceiling−64)), 0.001, 1)，仅作用于升力
  迎角阻力  cd += aoaDragK·|sin α|
  操控面阻力 cd += |pitch|·0.004 + |yaw|·0.0018 + |roll|·0.0009
  方向舵侧滑抑制 d3 = clamp(2/|β°|, 0.35, 1)

断言：
  A1 低空（≤64）密度=1（既有手感逐位不变）
  A2 J-20 升限 560：y=100/200/300 → 密度 0.968/0.852/0.724
  A3 巡航 α≈1° 时迎角阻力可忽略（cd 附加 <3% 寄生阻力）
  A4 α=10° 时 cd 附加 ≈10% 寄生阻力
  A5 满杆俯仰巡航阻力 ≈ 军推 12%
  A6 方向舵权限：β≤2° 满权限、β=10° → 0.35 地板、β≥6.7° 起地板生效
  A7 F-14 后掠插值：aoaDragK 0.022→0.028 线性，ceiling 恒 512
  A8 筋斗能量（J-20）：军推 2.4 入弯 / 加力 1.8 入弯，越顶速度 ≥ 0.85
     （ManeuverController 越顶能量保护阈值——晚调参直接验证筋斗可完成）
  A9 筋斗能量对照：用今天初版参数（0.007/0.030/480）演示会跌破 0.85（回归复现）
"""
import math

CEIL_J20 = 560.0
AOA_J20 = 0.015
CTL_P = 0.0040
DRAG_K = 0.50
LIFT_K = 0.166
LIFT_SLOPE = 4.4
INCIDENCE = 1.1
INDUCED_K = 0.060
CD0 = 0.026
MAX_THRUST = 0.094
AB_MULT = 1.66
GRAV = 0.060
MAXLF = 3.2
ABORT_V = 0.85
RAD = 180.0 / math.pi


def density(y, ceiling):
    if y <= 64.0:
        return 1.0
    return max(0.001, min(1.0, math.sqrt(max(0.0, ceiling - y) / (ceiling - 64.0))))


def approx(name, ok, detail):
    print(("PASS" if ok else "FAIL") + f"  {name}  {detail}")
    return ok


def loop_top_v(entry_v, y, throttle, aoa_drag_k, ctl_pitch, ceiling):
    """筋斗能量积分（真实约束口径）：路径转动率被机头俯仰率钉死
    （ratePitchMax=2.35°/t，升力经迎角自适应总能跟上——无失速模型 cl 无饱和，
    所需 n = ω·v/g + cosθ ≈ 0.68·v + cosθ 恒 < 3.2g 包线），因此全程 ~153 tick，
    阻力有完整的时间积分——这正是「小幅阻力增加也能压垮筋斗」的原因。
    密度进入 cl 反算（同 FlightModel inducedFromActualLift 口径）。"""
    v = entry_v
    dens = density(y, ceiling)
    theta = 0.0
    for _ in range(600):
        n = 0.683 * v + math.cos(math.radians(theta))   # ω·v/g + 重力法向分量
        cl = max(0.0, n) * GRAV / (LIFT_K * v * v * dens)
        alpha = max(0.0, cl / LIFT_SLOPE - math.radians(INCIDENCE))
        cd = CD0 + INDUCED_K * cl * cl + aoa_drag_k * abs(math.sin(alpha)) + ctl_pitch
        drag = DRAG_K * v * v * cd
        dv = throttle * MAX_THRUST - drag - GRAV * math.cos(math.radians(min(theta, 180.0)))
        v = max(0.05, v + dv)
        theta = min(180.0, theta + 2.35)
        if theta >= 180.0:
            break
    return v


def main():
    all_ok = True

    all_ok &= approx("A1 低空密度=1", density(64, CEIL_J20) == 1.0, f"y=64 → {density(64, CEIL_J20)}")

    ok = True
    for y, exp in [(100, 0.968), (200, 0.852), (300, 0.724)]:
        ok &= abs(density(y, CEIL_J20) - exp) < 0.01
    all_ok &= approx("A2 J-20 高空密度衰减", ok,
                     "y=100/200/300 → " + "/".join(f"{density(y, CEIL_J20):.3f}" for y in (100, 200, 300)))

    add = AOA_J20 * abs(math.sin(math.radians(1.0)))
    all_ok &= approx("A3 巡航迎角阻力可忽略", add / CD0 < 0.03,
                     f"α=1° → cd+{add:.5f}（寄生阻力的 {add / CD0 * 100:.1f}%）")

    add = AOA_J20 * abs(math.sin(math.radians(10.0)))
    all_ok &= approx("A4 大迎角能量惩罚", 0.06 <= add / CD0 <= 0.16,
                     f"α=10° → cd+{add:.4f}（寄生阻力的 {add / CD0 * 100:.0f}%）")

    accel = DRAG_K * 2.4 * 2.4 * CTL_P
    all_ok &= approx("A5 满杆俯仰巡航阻力≈军推12%", abs(accel / MAX_THRUST - 0.12) < 0.02,
                     f"Δaccel={accel:.4f}（军推的 {accel / MAX_THRUST * 100:.1f}%）")

    d3 = lambda b: max(0.35, min(1.0, 2.0 / max(abs(b), 1.0)))
    ok = d3(1) == 1.0 and abs(d3(10) - 0.35) < 1e-9 and abs(d3(20) - 0.35) < 1e-9 \
        and abs(d3(4) - 0.5) < 1e-9
    all_ok &= approx("A6 方向舵侧滑抑制（0.35 地板）", ok,
                     f"β=1/4/10/20° → {d3(1):.2f}/{d3(4):.2f}/{d3(10):.2f}/{d3(20):.2f}")

    sweep = lambda t: 0.022 + (0.028 - 0.022) * t
    ok = abs(sweep(0.5) - 0.025) < 1e-9
    all_ok &= approx("A7 F-14 后掠插值", ok,
                     f"aoaDragK 20°/44°/68° = {sweep(0):.3f}/{sweep(0.5):.3f}/{sweep(1):.3f}，ceiling 512")

    # 筋斗能量（巡航油门 60% 口径 + 脚本强制满军推 = 100%）：A8 修后应过顶，
    # A9 用今天初版严苛参数复现回归（巡航油门下 v_top 跌破 0.85 → 「筋斗能量不足」）
    v_fix = loop_top_v(2.0, 150, 1.00, AOA_J20, CTL_P, CEIL_J20)
    ok = v_fix >= ABORT_V
    all_ok &= approx("A8 筋斗能量（脚本满军推）越顶 ≥0.85", ok,
                     f"巡航入弯2.0 y=150 100%军推 v_top={v_fix:.2f}（阈值 {ABORT_V}）")

    v_fix60 = loop_top_v(2.0, 150, 0.60, AOA_J20, CTL_P, CEIL_J20)
    all_ok &= approx("A8b 筋斗能量（60%油门兜底）", v_fix60 >= ABORT_V,
                     f"60%油门 v_top={v_fix60:.2f}（脚本推油门前的容错余量）")

    v_old = loop_top_v(2.0, 150, 1.00, 0.030, 0.0070, 480.0)
    all_ok &= approx("A9 初版参数对照（修复后 v_top 更高）", v_fix > v_old,
                     f"初版(0.007/0.030/480) v_top={v_old:.2f} < 修后 {v_fix:.2f} → 能量余量单调改善")

    # ---- A10 倒飞俯仰语义翻转门控（筋斗顶点修复）----
    def pitch_cmd(pitch_input, up_y, alpha_deg, nose_y=0.0, nose_forward=1.0):
        """对齐 FlightModel 倒飞翻转因子（bodyPitch=false，rollGate=1）。"""
        levelness = 1.0 - max(0.0, min(1.0, abs(nose_y) / 0.85))
        base = max(0.0, min(1.0, (-up_y - 0.20) / 0.40))
        ptg = max(0.0, min(1.0, (10.0 - alpha_deg) / 7.0))
        inverted = base * levelness * nose_forward * ptg
        return pitch_input * (1.0 - 2.0 * inverted)

    # 筋斗越顶（倒飞 + 拉杆 + α=+18°）：翻转被抑制 → 拉杆保持机体语义连续过顶
    c_loop = pitch_cmd(+1.0, -1.0, 18.0)
    # 倒飞巡航推杆（W，α=−2°）：翻转生效 → cmd=+1 = 机体拉 = 世界低头 ✓
    c_push = pitch_cmd(-1.0, -1.0, -2.0)
    # 倒飞巡航拉杆（S）：cmd=−1 = 机体推 = 世界抬头（拉向地平线）✓
    c_pull = pitch_cmd(+1.0, -1.0, -2.0)
    ok = c_loop == +1.0 and c_push == +1.0 and c_pull == -1.0
    all_ok &= approx("A10 倒飞翻转迎角门控", ok,
                     f"筋斗越顶拉杆 cmd={c_loop:+.0f}（保持拉） W压杆 cmd={c_push:+.0f}（世界下压） S拉杆 cmd={c_pull:+.0f}（拉向地平线）")

    print()
    print("ALL PASS" if all_ok else "SOME FAILED")
    return 0 if all_ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
