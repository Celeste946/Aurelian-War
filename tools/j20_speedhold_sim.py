#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 减速保持（speed hold）闭环仿真。

对齐 FlightModel 的实现：
  - 减速板（ACT_BRAKE）按住：额外阻力 DRAG_K·v²·0.10
  - 松开瞬间抓取当前速度作为 speedHoldTarget（新基准）
  - 自动油门：err>+0.06 → 油门 +0.018/t；err<−0.06 → 油门 −0.018/t
  - 退出：玩家油门指令 / 落地 / 速度出 [0.60, 3.40]

断言（用户诉求）：
  ① 减速板松开后速度稳定在基准 ±0.08，不自动回到减速前的速度；
  ② 松开 120 tick 内不超出基准 +0.15；
  ③ 玩家按空格（加油门）→ 保持解除 → 可重新加速；
  ④ 减速板按住期间不进入保持。
"""
from j20_spec import J20

MAX_THRUST = J20["maxThrust"]   # 单一真源：tools/j20_spec.py
DRAG_K = J20["dragK"]
CD0 = J20["cd0"]
BRAKE_CD = 0.10
DEADBAND = 0.06
GAIN = 0.12
MAX_RATE = 0.06
MIN_SPEED = 0.60
MAX_SPEED_HOLD = 3.40   # 与 FlightModel.SPEED_HOLD_MAX_SPEED 同步


class Jet:
    def __init__(self, v=2.5, throttle=1.0):
        self.v = v
        self.throttle = throttle
        self.hold = False
        self.target = 0.0
        self.prev_brake = False
        self.just = False

    def step(self, brake: bool, throttle_input: bool = False):
        # 玩家油门指令（空格=THROTTLE_UP+AFTERBURNER）：每 tick +0.035，并解除保持
        if throttle_input:
            self.throttle = min(1.0, self.throttle + 0.035)
        # ---- 减速保持状态机（对齐 FlightModel）----
        if brake and not self.prev_brake:
            self.hold = False
        elif not brake and self.prev_brake:
            if MIN_SPEED <= self.v <= MAX_SPEED_HOLD:
                self.hold = True
                self.target = self.v
                self.just = True
        self.prev_brake = brake
        if self.hold:
            if throttle_input or self.v < MIN_SPEED or self.v > MAX_SPEED_HOLD:
                self.hold = False
            else:
                if self.just:   # 前馈：平飞配平油门一步到位
                    self.just = False
                    self.throttle = max(0.0, min(1.0, DRAG_K * self.v * self.v * CD0 / MAX_THRUST))
                err = self.target - self.v
                if abs(err) > DEADBAND:
                    d = max(-MAX_RATE, min(MAX_RATE, err * GAIN))
                    self.throttle = max(0.0, min(1.0, self.throttle + d))
        # ---- 纵向速度积分（平飞：推力 vs 阻力）----
        cd = CD0 + (BRAKE_CD if brake else 0.0)
        acc = self.throttle * MAX_THRUST - DRAG_K * self.v * self.v * cd
        self.v = max(0.05, self.v + acc)


print("=== 场景①：满油门巡航 2.5 → 减速板减到 ~1.5 → 松开 → 保持 ===")
j = Jet(v=2.5, throttle=1.0)
for t in range(120):                       # 按住减速板直到明显减速
    j.step(brake=True)
    if j.v <= 1.55:
        break
print(f"  减速板按住 {t}t 后 v={j.v:.2f}")
hold_v0 = j.v
j.step(brake=False)                        # 松开瞬间抓取基准
print(f"  松开瞬间：hold={j.hold} target={j.target:.2f}")
assert j.hold and abs(j.target - hold_v0) < 1e-6, "FAIL: 松开未抓取基准"

trace = []
for t in range(120):
    j.step(brake=False)
    trace.append(j.v)
final = j.v
print(f"  松开后 120t：v={final:.2f}  min={min(trace):.2f} max={max(trace):.2f} "
      f"target={j.target:.2f}")
assert abs(final - j.target) <= 0.08, f"FAIL: 未稳定在基准（{final:.2f} vs {j.target:.2f}）"
assert max(trace) <= j.target + 0.15, "FAIL: 速度自动回升超过容差"
print("  [PASS] 保持稳定在减速后的基准速度，不回弹")

print("\n=== 场景②：保持中按空格（加油门）→ 解除保持并加速 ===")
before = j.v
for _ in range(40):
    j.step(brake=False, throttle_input=True)
print(f"  按空格 40t：v {before:.2f} -> {j.v:.2f} hold={j.hold} throttle={j.throttle:.2f}")
assert not j.hold and j.v > before + 0.15, "FAIL: 加油门未解除保持/未加速"
print("  [PASS] 玩家油门指令优先，保持解除")

print("\n=== 场景③：减速板按住期间不进入保持 ===")
j2 = Jet(v=2.0, throttle=1.0)
j2.step(brake=True)
assert not j2.hold, "FAIL: 按住减速板竟进入保持"
for _ in range(10):
    j2.step(brake=True)
    assert not j2.hold
print(f"  [PASS] 减速板按住 10t 保持关闭（v={j2.v:.2f}）")

print("\n=== 场景④：低速松开（<0.60）不启用保持 ===")
j3 = Jet(v=0.55, throttle=0.3)
j3.step(brake=True)
j3.step(brake=False)
assert not j3.hold, "FAIL: 低速仍启用保持（会锁死在失速区）"
print("  [PASS] 低于下限不启用保持")

print("\n全部场景 PASS：减速结果作为新基准速度稳定生效")
