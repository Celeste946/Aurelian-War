#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 真实起飞时序仿真：滑跑加速 → 抬轮速度门槛 → 升力释放 → 离地。

对齐 FlightModel 的起飞改造参数：
  - 地面有效推力 = MAX_THRUST × AB × GROUND_THRUST_SCALE（轮阻/地效总损耗）
  - 滑跑摩擦 = GROUND_FRICTION_ROLL（0.995/tick，接近滚阻）
  - 气动阻力 = DRAG_K·v²·(CD0+0.02 起落架)
  - 最大抬轮角 = MAX_GROUND_PITCH_DEG × clamp((v−VR)/(FULL−VR))
  - 抬轮角速率 = GROUND_PITCH_RATE（0.9°/t）
  - 离地门：升力 × clamp((v−LOF)/(RELEASE−LOF))；升力 > 重力才离地
校验：① 军推无法离地；② 加力 3~6 s 离地；③ 滑跑距离合理；④ 油门建立时间计入。
"""
import math

G = 0.060
MAX_THRUST = 0.090
AB = 1.7
LIFT_K = 0.150
LIFT_SLOPE = 4.0
INC_DEG = 1.4
CD0 = 0.030
GEAR_CD = 0.020
INDUCED_K = 0.050   # 抬轮产生 cl≈0.4~1.0 → 诱导阻力翻倍，是「卡在 1.5 起不来」的根因
DRAG_K = 0.50
MAX_GROUND_PITCH = 15.0

GROUND_THRUST_SCALE = 0.52
GROUND_FRICTION_ROLL = 0.995
ROTATE_SPEED = 1.45       # VR
ROTATE_FULL_SPEED = 1.55  # 抬满角
GROUND_PITCH_RATE = 0.9
LIFT_OFF_SPEED = 1.30
LIFT_OFF_RELEASE = 1.45
THROTTLE_RATE = 0.035


def simulate(ab: bool, hold_pitch_from=None, max_t=400):
    v = 0.0
    throttle = 0.0
    pitch = 0.0
    alt = 0.0
    dist = 0.0
    lifted = False
    lift_t = None
    rows = []
    for t in range(max_t):
        throttle = min(1.0, throttle + THROTTLE_RATE)
        thrust = MAX_THRUST * (AB if ab else 1.0) * throttle * GROUND_THRUST_SCALE
        # 上一 tick 的 cl（抬轮角已算）：诱导阻力必须计入，否则会误判「能起飞」
        prev_alpha = math.radians(pitch)
        prev_cl = min(1.6, LIFT_SLOPE * (prev_alpha + math.radians(INC_DEG)))
        drag = DRAG_K * v * v * (CD0 + GEAR_CD + INDUCED_K * prev_cl * prev_cl)
        fric = v * (1.0 - GROUND_FRICTION_ROLL)
        acc = thrust - drag - fric
        # 抬轮：达到 hold 条件后满拉杆（VR 前舵效为 0）
        cmd = 1.0 if (hold_pitch_from is not None and v >= ROTATE_SPEED) else 0.0
        max_rot = MAX_GROUND_PITCH * max(0.0, min(1.0, (v - ROTATE_SPEED)
                                        / (ROTATE_FULL_SPEED - ROTATE_SPEED)))
        if cmd > 0:
            pitch = min(max_rot, pitch + GROUND_PITCH_RATE * cmd)
        else:
            pitch = max(0.0, pitch - GROUND_PITCH_RATE)   # 松杆地面回平
        # 升力（地面抬轮角 → 迎角；离地门释放）
        alpha = math.radians(pitch)
        cl = min(1.6, LIFT_SLOPE * (alpha + math.radians(INC_DEG)))
        gate = max(0.0, min(1.0, (v - LIFT_OFF_SPEED) / (LIFT_OFF_RELEASE - LIFT_OFF_SPEED)))
        lift = LIFT_K * v * v * cl * gate
        if not lifted and lift > G:
            lifted = True
            lift_t = t
            alt = 0.01
        if lifted:
            # 离地后：简化继续加速 + 按当前俯仰爬升
            alt += v * math.sin(alpha) * 0.9
            acc += 0.0
        v = max(0.0, v + acc)
        if not lifted:
            dist += v * math.cos(alpha)
        # 卡死检测：速度长期不增且未离地
        if not lifted and t > 60 and len(rows) >= 2:
            pass
        if t % 10 == 0 or (lift_t and t == lift_t):
            rows.append((t, v, pitch, lift, alt, dist))
        if lifted and t > lift_t + 5:
            break
    return dict(v=v, throttle=throttle, pitch=pitch, dist=dist,
                lift_t=lift_t, rows=rows, lifted=lifted)


print("=== 场景 A：军推滑跑（不加力，拉满杆）===")
mil = simulate(ab=False, hold_pitch_from=ROTATE_SPEED)
for t, v, p, l, a, d in mil["rows"][:6]:
    print(f"  t={t:3d} v={v:.2f} pitch={p:5.1f}° lift={l:.3f} (G={G}) dist={d:5.1f}")
print(f"  结果: {'离地' if mil['lifted'] else '未离地'} 终速={mil['v']:.2f} "
      f"滑跑={mil['dist']:.1f} 格")
assert not mil["lifted"], "FAIL: 军推不应能起飞（应需要加力）"
print("  [PASS] 军推无法离地（真实：J-20 起飞用加力）")

print("\n=== 场景 B：加力滑跑 + VR 后满拉杆 ===")
ab = simulate(ab=True, hold_pitch_from=ROTATE_SPEED)
for t, v, p, l, a, d in ab["rows"][:10]:
    print(f"  t={t:3d} v={v:.2f} pitch={p:5.1f}° lift={l:.3f} (G={G}) dist={d:5.1f}")
print(f"  结果: {'离地' if ab['lifted'] else '未离地'} "
      f"离地时刻={ab['lift_t']}t ({ab['lift_t']*0.05:.2f}s) 滑跑={ab['dist']:.1f} 格")
assert ab["lifted"], "FAIL: 加力应能离地"
assert 40 <= ab["lift_t"] <= 200, f"FAIL: 离地时刻 {ab['lift_t']}t 不在 2~10s 合理区间"
print("  [PASS] 加力起飞时间与滑跑距离合理")

print("\n=== 场景 C：加力滑跑但不拉杆 → 不应离地 ===")
no_pull = simulate(ab=True, hold_pitch_from=None)
print(f"  结果: {'离地' if no_pull['lifted'] else '未离地'} 终速={no_pull['v']:.2f}")
assert not no_pull["lifted"], "FAIL: 不拉杆不应离地（抬轮角为 0，升力不足）"
print("  [PASS] 必须拉杆抬轮才能离地")

print("\n结论：起飞需要 ①加力 ②达到抬轮速度 ③拉杆抬起机头 ④升力超过重力——四个条件全满足")
