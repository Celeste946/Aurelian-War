#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""F-14 转向瞬移仿真：验证「服务端 teleport 包 → 客户端 setPos」的位移跳变。

## 为什么瞬移只在转弯时出现

1.20.1 的 `ServerEntity.sendChanges` 有一条判定：本 tick 的位移平方 ≥ 7.0
（即 **2.646 格**）就改发 `ClientboundTeleportEntityPacket`（携带服务端绝对位置）。
F-14 的加力速度 2.95 格/tick 高于阈值 ⇒ **每 tick 一个 teleport 包**；
军推 2.27 低于阈值，走普通位置包（客户端忽略，无影响）。

服务端位置 = 客户端「1~2 tick 前」的位置 + 服务端自己积分的一步。
直线飞行时两条航迹重合，setPos 不产生位移；**转弯时两条航迹在曲线上分离**，
偏差每 tick 增长约 0.65 格，客户端被反复拉向滞后的航迹。

## 模型假设

- 客户端每 tick 沿半径 R 的圆弧前进 V 格；
- 服务端用「客户端 lag 个 tick 前」的航向积分（输入中转 + 网络单程各 1 tick）；
- 修复前：客户端位置每 tick 被设为服务端位置；
- 修复后：忽略（客户端权威），只在偏差 > 12 格时接受。

用法：
    python tools/F14_speed_teleport_sim.py
"""

import math

V = 2.95              # 格/tick（加力极速）
R = 45.0              # 盘旋半径（格）≈ 3G
OMEGA = V / R         # 角速度 rad/tick
TELEPORT_THRESHOLD = math.sqrt(7.0)     # ServerEntity: 位移平方 >= 7.0
ACCEPT_SQR = 144.0                      # F14Entity.TELEPORT_ACCEPT_SQR（12 格）


def traj(heading0, ticks, lag=0):
    """按航向角序列积分位置；lag = 该方的输入比对方滞后多少 tick。"""
    x = z = 0.0
    out = []
    for t in range(ticks):
        h = heading0 + OMEGA * (t - lag)
        x += -math.sin(h) * V
        z += math.cos(h) * V
        out.append((x, z))
    return out


def main():
    n = 16
    client = traj(0.0, n, lag=0)
    server = traj(0.0, n, lag=2)

    print(f"加力速度 {V} 格/tick，teleport 阈值 {TELEPORT_THRESHOLD:.3f} 格 ⇒ "
          f"{'每 tick 触发' if V > TELEPORT_THRESHOLD else '不触发'}")
    print(f"盘旋半径 {R:.0f} 格，每 tick 转 {math.degrees(OMEGA):.2f}°\n")
    print("tick  客户端位置          服务端位置          偏差   修复前位移偏离")
    worst_before = 0.0
    prev_client = (0.0, 0.0)
    rows = []
    for t in range(n):
        cx, cz = client[t]
        sx, sz = server[t]
        dev = math.hypot(cx - sx, cz - sz)
        # 修复前：客户端本 tick 位置 = 服务端位置；渲染位移相对匀速的偏离
        jump = math.hypot(sx - prev_client[0], sz - prev_client[1]) - V
        worst_before = max(worst_before, abs(jump))
        rows.append((t, cx, cz, sx, sz, dev, jump))
        prev_client = (cx, cz)

    for t, cx, cz, sx, sz, dev, jump in rows:
        if t % 2 == 0:
            print(f"{t:4d}  ({cx:8.2f},{cz:8.2f})  ({sx:8.2f},{sz:8.2f})  "
                  f"{dev:6.2f}  {jump:+9.2f}")

    print(f"\n修复前：每 tick 位移相对匀速的最大偏离 {worst_before:.2f} 格")
    print("修复后：0.00 格（客户端航迹连续，服务端包被忽略）")

    # ---- 12 格接受阈值的边界 ----
    print("\n---- 12 格接受阈值 vs 各类偏差 ----")
    cases = [
        ("正常飞行（1 tick 位移）", V),
        ("弱网 100 ms（2 tick 位移）", V * 2),
        ("弱网 200 ms（4 tick 位移）", V * 4),
        ("/tp 传送 30 格", 30.0),
        ("维度切换（坐标重置）", 1.0e6),
    ]
    for name, d in cases:
        verdict = "接受（强制传送）" if d * d > ACCEPT_SQR else "忽略（预测权威）"
        print(f"  {name:26s} {d:12.2f} 格 → {verdict}")


if __name__ == "__main__":
    main()
