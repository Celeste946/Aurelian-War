#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""F-14 M61 机炮外弹道核对（纯 Python，无第三方依赖）。

用与 F14GunBulletEntity **完全相同的积分**（每 tick：pos += v; v.y -= g），
输出各距离的弹道下坠 / 下坠角 / 散布半径，并与卓越前线参考参数对照：

    参考：SuperbWarfare a_10a.json -> Cannon.Velocity=24 格/tick
          ProjectileEntity.gravity = 0.05 格/tick², Spread = 0.5°
    本体：GUN_MUZZLE_SPEED = 24, GRAVITY = 0.05, GUN_SPREAD_DEG = 0.5

⚠️ 这是**数值复算**，不是实机测量：验证弹道参数与参考一致、下坠量级合理。
   实机仍须试飞确认提前量手感（尤其 200-400 格的对空射击）。

用法：
    python tools/f14_gun_ballistics.py
"""

import math

MUZZLE = 24.0      # 格/tick（参考 Velocity: 24）
GRAVITY = 0.05     # 格/tick²（参考 ProjectileEntity.gravity）
LIFE = 40          # tick（F14GunBulletEntity.MAX_LIFE）
SPREAD_DEG = 0.5   # 参考 Spread: 0.5

SW_LIFE = 60       # 卓越前线 SmallCannonShell 的 ProjectileLife
SW_GRAVITY = 0.05


def simulate(speed, gravity, life):
    """返回 [(tick, x, y_drop, vx, vy)]，水平射击（初速朝 +x）。"""
    x, y, vy = 0.0, 0.0, 0.0
    rows = [(0, 0.0, 0.0, speed, 0.0)]
    for n in range(1, life + 1):
        x += speed
        y += vy
        vy -= gravity
        rows.append((n, x, y, speed, vy))
    return rows


def main():
    rows = simulate(MUZZLE, GRAVITY, LIFE)
    print("F-14 M61 外弹道（v0=%.0f 格/tick, g=%.2f 格/tick², life=%d tick）"
          % (MUZZLE, GRAVITY, LIFE))
    print("tick   距离(格)   下坠(格)   下坠角(°)   速度y(格/tick)")
    for n in (0, 1, 2, 4, 8, 12, 16, 20, 30, 40):
        _, x, y, _, vy = rows[n]
        ang = math.degrees(math.atan2(-y, x)) if x > 0 else 0.0
        print("%4d %10.1f %10.2f %11.2f %14.3f" % (n, x, y, ang, vy))

    print()
    print("关键距离读表（准星在屏幕中心 -> 需要玩家自己抬的提前量）")
    print("距离(格)  tick   下坠(格)  下坠角(°)  散布半径(格, ±%.1f°)" % SPREAD_DEG)
    for dist in (50, 100, 200, 300, 400, 600, 960):
        n = dist / MUZZLE
        drop = -GRAVITY * n * (n - 1) / 2.0
        ang = math.degrees(math.atan2(-drop, dist))
        spread = dist * math.tan(math.radians(SPREAD_DEG))
        print("%7d %6.1f %9.2f %10.2f %10.2f" % (dist, n, drop, ang, spread))

    print()
    print("与卓越前线 small_cannon_shell 对照（同式不同寿命）")
    sw = simulate(MUZZLE, SW_GRAVITY, SW_LIFE)
    for n in (LIFE, SW_LIFE):
        _, x, y, _, _ = sw[n]
        print("  %2d tick: 距离 %6.0f 格, 下坠 %6.1f 格" % (n, x, y))
    print("  -> 本类 life=%d 截短了射程（960 格），轨迹形状与参考完全同式。"
          % LIFE)

    # 自检：累计下坠公式 y = -g·n(n-1)/2 必须与逐 tick 模拟一致
    n = LIFE
    closed = -GRAVITY * n * (n - 1) / 2.0
    sim = rows[n][2]
    assert abs(closed - sim) < 1e-9, (closed, sim)
    print("  自检通过：闭式解 y=-g·n(n-1)/2 与逐 tick 积分一致（%.2f 格）" % sim)


if __name__ == "__main__":
    main()
