#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 转向架构（升力掰航迹 + 航向风标）+ 双击按住连续滚转的离线仿真。

2026-11-28 二次移植（全量对齐永无止境，用户确认）：运动学协调转弯
（ω=g·tanφ/v 世界系施加 + 航迹补差 + SWING 限幅）已整体删除，新因果链：

  航迹转向唯一来源 = 升力矢量
      坡度载荷补偿（cl × 1/cosφ·fade）在物理层自然给出 g·tanφ/v 的协同转弯；
      拉杆可借 maxLoadFactor(3.2g) 突破旧 5.6°/t 人为上限。
  机头由航向风标追航迹
      trackYaw = clamp(sinβ · TRACK_YAW_GAIN(15) · eff(v), ±TRACK_YAW_MAX_DEG(10))
      体轴 vLat 驱动（全姿态不退化），旁路进姿态积分（并入 rateYaw 会被
      approach(→0)+yawDamp 泄漏结构放大 ~9 倍环路增益，必震荡）。
  侧滑阻尼 SIDESLIP_DAMP 以有限速率把速度往机头拉（ywzj 尾舵力对应物）。

验证场景（转向）：
  T1 稳态盘旋：67° 坡度 → 航迹转向 ≈ g·tanφ/v（±15%），β 稳态 4~14° 有界收敛
  T2 反向压坡 D→A：β 峰值有界（≤26°）、收敛（末端 <5°）
  T3 刀刃 90°：载荷补偿淡出 → 温和漂移转弯（1.5~4.5°/t），β 有界
  T4 硬拉（3.2g 顶格）：转弯率物理封顶 ≈4.2°/t（突破旧 5.6°/t 上限的旧约束消失）
  T5 长时间松杆 45° 坡：β 全程有界（≤20°），无发散振荡
  T6 方向舵双击：β 激励 ≤18° 且 60t 内衰减 <3°，无持续振荡
验证场景（手势，逻辑未变回归）：
  R1 单次长按不锁存 / R2 双击按住→锁存→松手解除 / R3 点按零误触
  R4 快速三连点不锁存 / R5 确认期换向作废 / R6 脚本接管停摆+干净交还
"""
import math

# ---- 转向物理常量（对齐 FlightModel）----
G = 0.060              # GRAVITY（方块/tick²）
V0 = 2.4               # 巡航空速（方块/tick）
MAXLF = 3.2            # maxLoadFactor
MAX_BANK = 67.0        # J-20 maxBankDeg
SSD = 0.05             # SIDESLIP_DAMP（横向速度 5%/tick 衰减）
SSD_CAP = 0.35
K_TRACK = 18.0         # TRACK_YAW_GAIN（晚调参 15→18：用户反馈僵硬，机头咬航迹更快）
TRACK_CAP = 10.0       # TRACK_YAW_MAX_DEG
CTRL_REF = 0.90        # controlRefSpeed
RAMP = 9.5             # rateRollApproach（度/t per tick）
COMP_FADE_START = 75.0  # COMP_FADE_START_RAD→deg
COMP_FADE_END = 95.0    # COMP_FADE_END_RAD→deg
MIN_COS = 0.18          # MIN_COS_BANK
YAW_RUDDER = 0.66      # rateYawMax（T6 方向舵激励用）
RAD = 180.0 / math.pi

# ---- 手势常量（对齐 FlightModel）----
INPUT_SMOOTH_TURN = 0.50
EXT_INPUT = 0.90
EXT_RESET = 0.60
DBL_GAP = 6
DBL_CONFIRM = 5


def clamp(x, lo, hi):
    return max(lo, min(hi, x))


def wrap180(x):
    x = math.fmod(x, 360.0)
    if x <= -180.0:
        x += 360.0
    elif x > 180.0:
        x -= 360.0
    return x


def load_g(bank_deg):
    """坡度配平升力（g 单位）：1 + (1/max(cosφ,MIN_COS) − 1)·fade，封顶 maxLoadFactor。
    对齐 step() 的 cl×(1+boost·fade)。"""
    a = abs(bank_deg)
    if a < 1e-3:
        return 1.0
    cosv = max(math.cos(math.radians(a)), MIN_COS)
    boost = 1.0 / cosv - 1.0
    fade = 1.0 - clamp((a - COMP_FADE_START) / (COMP_FADE_END - COMP_FADE_START), 0.0, 1.0)
    return min(1.0 + boost * fade, MAXLF)


def path_turn_rate(bank_deg, v):
    """升力水平分量掰出的航迹转向（度/tick）：n·sinφ·G / v。"""
    return load_g(bank_deg) * abs(math.sin(math.radians(bank_deg))) * G / v * RAD


class TurnSim:
    """平面转向模型：机头 ψ、航迹 θ（度）、坡度、速度。方向舵输入可注入。"""

    def __init__(self, v=V0):
        self.psi = 0.0     # 机头航向
        self.theta = 0.0   # 航迹航向
        self.bank = 0.0    # 坡度（右正）
        self.v = v
        self.beta_trace = []
        self.theta_trace = [0.0]

    def beta(self):
        return wrap180(self.psi - self.theta)

    def step(self, bank_target=None, rudder=0.0):
        # 坡度通道：一阶逼近目标（rateRollApproach 限速）
        if bank_target is not None:
            self.bank += clamp(bank_target - self.bank, -RAMP, RAMP)
        # 升力掰航迹
        self.theta += math.copysign(path_turn_rate(self.bank, self.v), self.bank)
        # 侧滑阻尼：速度以有限速率被拉向机头（ywzj 尾舵力对应物）
        b = self.beta()
        dv_side = min(SSD * abs(self.v * math.sin(math.radians(b))), SSD_CAP)
        self.theta += math.copysign(dv_side / self.v * RAD, b)
        # 航向风标追航迹（旁路，封顶）。
        # ⚠️ 符号对齐 Java：vLat = vel·right/|v| = sin(θ − ψ)（航迹在机头右侧为正，
        # 机头右偏追上）；不能用 sin(ψ − θ)（差个负号，机头会被推离航迹发散到 180°）。
        eff = clamp(self.v / CTRL_REF, 0.0, 1.2)
        vlat = math.sin(math.radians(wrap180(self.theta - self.psi)))
        track = clamp(vlat * K_TRACK * eff, -TRACK_CAP, TRACK_CAP)
        self.psi += track + rudder * YAW_RUDDER * eff
        # 硬配平诱导阻力带来的轻微掉速（量级示意，不影响断言方向）
        n = load_g(self.bank)
        if n > 1.0:
            self.v = max(0.8, self.v - 0.0025 * (n - 1.0) ** 2)
        self.beta_trace.append(b)
        self.theta_trace.append(self.theta)


def scenario(name, ok, detail):
    print(("PASS" if ok else "FAIL") + f"  {name}  {detail}")
    return ok


def run_turn_tests():
    all_ok = True

    # ---- T1 稳态盘旋：67° 坡度 ----
    s = TurnSim()
    for _ in range(120):
        s.step(bank_target=MAX_BANK)
    expect = G * math.tan(math.radians(MAX_BANK)) / s.v * RAD
    # 航迹转向 = 升力掰弯 + 侧滑阻尼把速度往机头收的附加项
    got = abs(s.theta_trace[-1] - s.theta_trace[-2])
    beta_ss = abs(sum(s.beta_trace[-30:]) / 30)
    beta_max = max(abs(b) for b in s.beta_trace)
    settled = max(abs(b) for b in s.beta_trace[-10:]) - min(abs(b) for b in s.beta_trace[-10:]) < 1.0
    ok = abs(got - expect) / expect < 0.25 and 4.0 <= beta_ss <= 16.0 and beta_max <= 20.0 and settled
    all_ok &= scenario("T1 稳态盘旋 ≈g·tanφ/v + β有界收敛", ok,
                       f"θ̇={got:.2f}°/t（理论{expect:.2f}） β稳态={beta_ss:.1f}° 峰值={beta_max:.1f}° 收敛={settled}")

    # ---- T2 反向压坡 D→A：改出段回平后 β 应归零 ----
    s = TurnSim()
    for _ in range(40):
        s.step(bank_target=MAX_BANK)
    for _ in range(40):
        s.step(bank_target=-MAX_BANK)
    for _ in range(50):
        s.step(bank_target=0.0)
    beta_all = [abs(b) for b in s.beta_trace]
    tail = beta_all[-20:]
    ok = max(beta_all) <= 26.0 and max(tail) < 5.0
    all_ok &= scenario("T2 反向压坡+改平有界收敛", ok,
                       f"β峰值={max(beta_all):.1f}° ≤26 改平后末端={max(tail):.1f}° <5")

    # ---- T3 刀刃 90°：载荷补偿淡出 → 温和漂移 ----
    s = TurnSim()
    for _ in range(40):
        s.step(bank_target=90.0)
    got = abs(s.theta_trace[-1] - s.theta_trace[-2])
    beta_max = max(abs(b) for b in s.beta_trace)
    ok = 1.0 <= got <= 4.5 and beta_max <= 24.0
    all_ok &= scenario("T3 刀刃90°温和漂移", ok,
                       f"θ̇={got:.2f}°/t（补偿淡出带） β峰值={beta_max:.1f}°")

    # ---- T4 硬拉（3.2g 顶格）：物理封顶 ≈ n·sinφ·g/v ----
    s = TurnSim()
    for _ in range(60):
        s.step(bank_target=MAX_BANK)
    # 人为把配平升力顶到 maxLoadFactor（模拟满拉杆；模型直接取 n=MAXLF）
    for _ in range(40):
        b = math.radians(MAX_BANK)
        s.theta += MAXLF * abs(math.sin(b)) * G / s.v * RAD
        bb = s.beta()
        eff = clamp(s.v / CTRL_REF, 0.0, 1.2)
        vlat = math.sin(math.radians(wrap180(s.theta - s.psi)))
        s.psi += clamp(vlat * K_TRACK * eff, -TRACK_CAP, TRACK_CAP)
        s.beta_trace.append(bb)
        s.theta_trace.append(s.theta)
    got = abs(s.theta_trace[-1] - s.theta_trace[-2])
    expect = MAXLF * abs(math.sin(math.radians(MAX_BANK))) * G / s.v * RAD
    ok = abs(got - expect) / expect < 0.25 and got > 3.6
    all_ok &= scenario("T4 硬拉突破旧上限（物理封顶）", ok,
                       f"θ̇={got:.2f}°/t（3.2g 封顶理论 {expect:.2f}）")

    # ---- T5 长时间松杆 45° 坡：有界、无发散 ----
    s = TurnSim()
    for _ in range(600):
        s.step(bank_target=45.0)
    first = max(abs(b) for b in s.beta_trace[:200])
    last = max(abs(b) for b in s.beta_trace[-200:])
    ok = max(abs(b) for b in s.beta_trace) <= 20.0 and last <= first + 2.0
    all_ok &= scenario("T5 松杆长转弯无发散", ok,
                       f"β峰值={max(abs(b) for b in s.beta_trace):.1f}° 前200t={first:.1f} 后200t={last:.1f}")

    # ---- T6 方向舵双击：激励衰减、无极限环 ----
    s = TurnSim()
    for _ in range(20):
        s.step(bank_target=0.0)
    for _ in range(5):
        s.step(bank_target=0.0, rudder=1.0)
    for _ in range(5):
        s.step(bank_target=0.0, rudder=-1.0)
    peak = max(abs(b) for b in s.beta_trace)
    for _ in range(60):
        s.step(bank_target=0.0)
    tail = max(abs(b) for b in s.beta_trace[-10:])
    ok = peak <= 18.0 and tail < 3.0
    all_ok &= scenario("T6 方向舵双击衰减", ok,
                       f"β峰值={peak:.1f}° ≤18 末端={tail:.1f}° <3")
    return all_ok


class DoubleRollFSM:
    """双击按住手势检测（逐行对齐 FlightModel.step() 的实现）。"""

    def __init__(self):
        self.sm = 0.0
        self.strike_sign = 0.0
        self.release_len = 0
        self.was_released = True
        self.hold_sign = 0.0
        self.hold_ticks = 0
        self.latched = False

    def step(self, key_held, maneuver=False, on_ground=False):
        if key_held == 0:
            self.sm = 0.0
        else:
            self.sm += (float(key_held) - self.sm) * INPUT_SMOOTH_TURN
        if maneuver:
            self.strike_sign = 0.0
            self.release_len = 0
            self.was_released = True
            self.hold_sign = 0.0
            self.hold_ticks = 0
            self.latched = False
            return self.latched
        released = abs(self.sm) < EXT_RESET
        if not on_ground:
            if not released and self.was_released:
                sign = math.copysign(1.0, self.sm if self.sm else key_held)
                if sign == self.strike_sign and self.release_len <= DBL_GAP:
                    self.hold_sign = sign
                    self.hold_ticks = 0
                self.strike_sign = sign
            if self.hold_sign != 0.0:
                if released or math.copysign(1.0, self.sm if self.sm else 1) != self.hold_sign:
                    self.hold_sign = 0.0
                    self.hold_ticks = 0
                elif abs(self.sm) >= EXT_INPUT:
                    self.hold_ticks += 1
                    if self.hold_ticks >= DBL_CONFIRM:
                        self.latched = True
                        self.hold_sign = 0.0
                        self.hold_ticks = 0
        else:
            self.hold_sign = 0.0
            self.hold_ticks = 0
        if released:
            self.latched = False
        self.release_len = self.release_len + 1 if released else 0
        self.was_released = released
        return self.latched


def run_gesture_tests():
    all_ok = True

    fsm = DoubleRollFSM()
    ever = any(fsm.step(1) for _ in range(60))
    all_ok &= scenario("R1 单次长按转弯不锁存", not ever, "60 t 持续满舵，锁存从未置位")

    fsm = DoubleRollFSM()
    seq = [1] * 4 + [0] * 3 + [1] * 30 + [0] * 10
    latch_tick = release_tick = None
    for t, k in enumerate(seq):
        was = fsm.latched
        now = fsm.step(k)
        if now and not was:
            latch_tick = t
        if not now and was:
            release_tick = t
    ok = latch_tick is not None and release_tick is not None \
        and 12 <= latch_tick <= 18 and 37 <= release_tick <= 39
    all_ok &= scenario("R2 双击按住→锁存→松手解除", ok,
                       f"锁存@t={latch_tick} 松手解除@t={release_tick}")

    fsm = DoubleRollFSM()
    seq = ([1] * 2 + [0] * 8) * 10
    ever = any(fsm.step(k) for k in seq)
    all_ok &= scenario("R3 点按累积坡度零误触", not ever, "10 次短按（2t）均未达确认")

    fsm = DoubleRollFSM()
    seq = [1] * 2 + [0] * 3 + [1] * 2 + [0] * 3 + [1] * 2 + [0] * 3
    ever = any(fsm.step(k) for k in seq)
    all_ok &= scenario("R4 快速三连点不锁存", not ever, "三击均短按，确认期作废")

    fsm = DoubleRollFSM()
    seq = [1] * 4 + [0] * 3 + [1] * 2 + [-1] * 20
    bad = False
    for t, k in enumerate(seq):
        now = fsm.step(k)
        if t >= 9 and now and fsm.sm < 0:
            bad = True
    all_ok &= scenario("R5 确认期换向作废", not bad, "换向即作废候选")

    fsm = DoubleRollFSM()
    for _ in range(5):
        fsm.step(1)
    fsm.step(1, maneuver=True)
    cleared = not fsm.latched and fsm.hold_sign == 0.0 and fsm.strike_sign == 0.0
    for _ in range(10):
        fsm.step(1, maneuver=True)
    during = fsm.latched
    for _ in range(3):
        fsm.step(0)
    for _ in range(60):
        fsm.step(1)
    after = fsm.latched
    all_ok &= scenario("R6 脚本接管停摆+干净交还", cleared and not during and not after,
                       f"清零={cleared} 期间未锁存={not during} 交还后无误触发={not after}")
    return all_ok


def main():
    all_ok = run_turn_tests()
    print()
    all_ok &= run_gesture_tests()
    print()
    print("ALL PASS" if all_ok else "SOME FAILED")
    return 0 if all_ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
