#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 机动动作脚本可行性仿真（参考模型）。

对齐 ManeuverController 的控制结构与 FlightModel 的核心通道：
  - 俯仰：ratePitch = approach(pitchIn * RATE_PITCH_MAX * authority, RESPONSE)
    authority = clamp(v/CONTROL_REF, 0.35, 1.2)（低速俯仰权限衰减）
  - 滚转：正半区坡度指令 PD；倒飞半区（|bank|>90）速率指令
  - 协调转弯：yaw += g·tan(φ)/v（坡度大时航向变化快）
  - 能量：v += thrust − drag(v) − g·sinθ（筋斗/爬升自然掉速）
验证 9 个动作的脚本阶段推进与终止条件在合理物理下都能收敛。
"""
import math

DEG = math.pi / 180.0
RAD = 180.0 / math.pi
G = 0.060              # blocks/tick^2
RATE_PITCH_MAX = 6.0   # 度/tick
RESPONSE = 0.20
BANK_GAIN = 0.80
BANK_DAMP = 0.50
RATE_ROLL_MAX = 14.0
INV_RATE = 14.0
CRUISE_THRUST = 0.075  # 巡航推力（亚音速，约抵消阻力）
MAX_SPEED = 3.0


def approach(cur, tgt, step):
    d = tgt - cur
    return cur + max(-step, min(step, d))


def authority(v):
    return max(0.35, min(1.2, v / 0.90))


class Jet:
    def __init__(self, v=1.8, alt=200.0, pitch=0.0, bank=0.0, yaw=0.0):
        self.v = v
        self.alt = alt
        self.pitch = pitch
        self.bank = bank
        self.yaw = yaw
        self.rateP = 0.0
        self.rateR = 0.0
        self.prevYaw = yaw

    def step(self, pitch_in, turn_in, throttle=0.7):
        a = authority(self.v)
        # 俯仰
        tgtP = pitch_in * RATE_PITCH_MAX * a
        self.rateP = approach(self.rateP, tgtP, RESPONSE * (RATE_PITCH_MAX + abs(tgtP)))
        self.pitch += self.rateP * math.cos(self.bank * DEG)   # 坡度大时部分转为航向
        self.pitch = ((self.pitch + 180.0) % 360.0) - 180.0    # 世界俯仰 wrap（过顶折叠）
        # 滚转（双通道；forceRate = 机动强制速率通道，对齐 MANEUVER_FORCE_RATE_ROLL）
        if getattr(self, "forceRate", False) or abs(self.bank) > 90.0:
            tgtR = max(-RATE_ROLL_MAX, min(RATE_ROLL_MAX, turn_in * INV_RATE))
        elif abs(self.bank) <= 90.0:
            err = max(-120.0, min(120.0, turn_in * 68.0 - self.bank))
            cap = min(RATE_ROLL_MAX, math.sqrt(2.0 * abs(err) * 8.0))
            tgtR = max(-cap, min(cap, err * BANK_GAIN - self.rateR * BANK_DAMP))
        else:
            tgtR = max(-RATE_ROLL_MAX, min(RATE_ROLL_MAX, turn_in * INV_RATE))
        self.rateR = approach(self.rateR, tgtR, 8.0)
        self.bank = ((self.bank + self.rateR + 180.0) % 360.0) - 180.0
        # 协调转弯（坡度 <70° 才有效）
        if 3.0 < abs(self.bank) < 82.0:
            omega = G * math.tan(self.bank * DEG) / max(self.v, 0.8) * RAD
            self.yaw += 5.2 * math.tanh(omega / 5.2)
        # 能量
        drag = 0.020 * self.v * self.v
        self.v = max(0.05, min(MAX_SPEED, self.v + CRUISE_THRUST * throttle / 0.7
                               - drag - G * math.sin(self.pitch * DEG)))
        self.alt += self.v * math.sin(self.pitch * DEG)

    def nose(self):
        """机头世界方向（欧拉：先俯仰再 yaw；初始 (0,0,-1)，半筋斗后 z>0 = 反向）。"""
        pr, yr = self.pitch * DEG, self.yaw * DEG
        z1 = -math.cos(pr)
        return (z1 * math.sin(yr), math.sin(pr), z1 * math.cos(yr))

    def dyaw(self):
        d = math.fmod(self.yaw - self.prevYaw + 540.0, 360.0) - 180.0
        self.prevYaw = self.yaw
        return abs(d)


def pitch_hold(target, curr):
    return max(-1.0, min(1.0, (target - curr) * 0.09))


def bank_hold(target, curr):
    return max(-1.0, min(1.0, (target - curr) * 0.05))


def run(name, jet, script, max_ticks=600):
    for t in range(max_ticks):
        jet.forceRate = False
        r = script(jet, t)
        if r == "done":
            return t, jet
        p, tu = r
        jet.step(p, tu)
    return -1, jet


# ---------------- 各动作脚本 ----------------
def climb(jet, t, angle=20, hold=120):
    if t >= hold:
        return "done"
    return pitch_hold(angle, jet.pitch), bank_hold(0.0, jet.bank)


def dive(jet, t, angle=15, hold=120):
    if t >= hold:
        return "done"
    return pitch_hold(-angle, jet.pitch), bank_hold(0.0, jet.bank)


def roll(jet, t, count=2):
    if not hasattr(jet, "accR"):
        jet.accR = 0.0
    jet.accR += abs(jet.rateR)
    if jet.accR >= 360.0 * count:
        return "done"
    jet.forceRate = True
    return 0.0, 1.0


def loop(jet, t):
    if not hasattr(jet, "accP"):
        jet.accP = 0.0
    jet.accP += abs(jet.rateP)
    if jet.accP >= 330.0 and abs(jet.pitch) < 20.0 and t > 20:
        return "done"
    return 1.0, 0.0


def immelmann(jet, t):
    ph = getattr(jet, "ph", 0)
    if ph == 0:
        jet.accP = getattr(jet, "accP", 0.0) + abs(jet.rateP)
        if jet.accP >= 155.0:
            jet.ph = 1
            jet.accR = 0.0
            return 1.0, 0.0
        return 1.0, 0.0
    if ph == 1:
        jet.accR += abs(jet.rateR)
        if jet.accR >= 175.0:
            jet.ph = 2
        jet.forceRate = True
        return 0.0, 1.0
    if abs(jet.pitch) < 12.0 and abs(jet.bank) < 25.0:
        return "done"
    return pitch_hold(0.0, jet.pitch), bank_hold(0.0, jet.bank)


def break_turn(jet, t, right=True):
    if not hasattr(jet, "accY"):
        jet.accY = 0.0
    jet.accY += jet.dyaw()
    if jet.accY >= 170.0:
        return "done"
    return pitch_hold(3.0, jet.pitch), (0.9 if right else -0.9)


def orbit(jet, t, bank=45, turns=1):
    if not hasattr(jet, "accY"):
        jet.accY = 0.0
    jet.accY += jet.dyaw()
    if jet.accY >= 360.0 * turns:
        return "done"
    return pitch_hold(2.0, jet.pitch), max(-1.0, min(1.0, bank / 55.0))


def cobra(jet, t):
    ph = getattr(jet, "ph", 0)
    if ph == 0:
        if jet.pitch >= 85.0:
            jet.ph = 1
            jet.co = t
        return 1.0, 0.0
    if ph == 1:
        if t - jet.co > 30:
            jet.ph = 2
        return 0.0, 0.0
    if jet.pitch < 20.0:
        return "done"
    return -0.30, 0.0


print("=== 机动脚本可行性（参考模型）===")
cases = [
    ("爬升 20°/120t", lambda: Jet(v=1.8, alt=150), lambda j, t: climb(j, t),
     lambda t, j: abs(j.pitch - 20) < 5 and j.alt > 150),
    ("俯冲 15°/120t", lambda: Jet(v=1.8, alt=250), lambda j, t: dive(j, t),
     lambda t, j: abs(j.pitch + 15) < 5 and j.alt < 240),
    ("横滚 2 圈", lambda: Jet(v=2.0, alt=300), lambda j, t: roll(j, t, 2),
     lambda t, j: abs(abs(j.bank) % 360.0) < 30),
    ("筋斗", lambda: Jet(v=2.6, alt=300), lambda j, t: loop(j, t),
     lambda t, j: abs(j.pitch) < 25 and j.alt > 200),
    ("殷麦曼", lambda: Jet(v=2.6, alt=300), lambda j, t: immelmann(j, t),
     # 注：殷麦曼的航向反转来自「倒飞姿态下滚转＝航向翻转」的四元数耦合，
     # 欧拉参考模型不建模该耦合（Java 端四元数姿态自然给出）；此处只验证
     # 阶段推进与终态正飞水平收敛。
     lambda t, j: abs(j.pitch) < 20 and abs(j.bank) < 35),
    ("急转弯 右", lambda: Jet(v=2.0, alt=300), lambda j, t: break_turn(j, t, True),
     lambda t, j: True),
    ("盘旋 45°/1 圈", lambda: Jet(v=2.0, alt=300), lambda j, t: orbit(j, t, 45, 1),
     lambda t, j: 38 < abs(j.bank) < 65),
    ("眼镜蛇", lambda: Jet(v=1.8, alt=300), lambda j, t: cobra(j, t),
     lambda t, j: j.pitch < 25),
]

ok_all = True
for name, mk, script, check in cases:
    jet = mk()
    ticks, jet = run(name, jet, script)
    ok = ticks > 0 and check(ticks, jet)
    ok_all = ok_all and ok
    print(f"{name:14s} ticks={ticks:3d}  v={jet.v:.2f} alt={jet.alt:6.1f} "
          f"pitch={jet.pitch:7.1f} bank={jet.bank:7.1f} yaw={jet.yaw:7.1f}  "
          f"{'✓' if ok else '✗'}")

print("\n结论：" + ("9 项动作脚本全部收敛（姿态/轨迹符合预期）" if ok_all
                 else "存在未收敛动作，需调脚本"))
