#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""pl_pylon_verify.py —— PL 系列导弹挂在 J-20 翼下挂点时的穿模 / 悬空验证。

与 `j20_pylon_verify.py` 同一口径：对挂点附近采样 (x, z)，取
  * 机体网格在该列的**最低** y（翼下表面）
  * 弹体网格在该列的**最高** y（弹顶，含弹翼）
间隙 = 翼下表面 − 弹顶。>0 不穿模；0~0.05 紧贴；>0.2 明显悬空。

渲染侧（J20Renderer.drawWingOrdnance）按「弹顶对齐参考净空」摆放：
    drawY = 挂点 y − (弹顶 maxY − 参考弹顶)
参考弹顶取既有已验证配置：格斗弹 AIM-9 = 0.16、中距弹 AIM-120 = 0.143。
本脚本按同一公式计算实际间隙，因此与游戏内一致。
"""

import json
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ENT = os.path.join(ROOT, "src/main/resources/assets/chinas-heavy-duty-steel-vehicles/entity")

# J-20 挂点（与 J20Stations 一致）：名称, x, y, z, 参考弹顶
STATIONS = [
    ("SRAM 内 L", -3.4, 1.27, 3.9, 0.16),
    ("SRAM 内 R", 3.4, 1.27, 3.9, 0.16),
    ("SRAM 外 L", -4.2, 1.27, 3.9, 0.16),
    ("SRAM 外 R", 4.2, 1.27, 3.9, 0.16),
    ("AAM 1 L", -1.9, 1.33, 3.65, 0.143),
    ("AAM 1 R", 1.9, 1.33, 3.65, 0.143),
    ("AAM 2 L", -2.6, 1.33, 3.65, 0.143),
    ("AAM 2 R", 2.6, 1.33, 3.65, 0.143),
]

# 弹种 → 使用的挂点表
CASES = [
    ("pl10", "SRAM"), ("pl11", "AAM"), ("pl12", "AAM"), ("pl15", "AAM"),
    ("aim9", "SRAM"), ("aim120", "AAM"),
]


def load_tris(name):
    with open(os.path.join(ENT, name + "_mesh.json"), encoding="utf-8") as f:
        mesh = json.load(f)
    part = next(p for p in mesh["parts"] if p["name"] == "body")
    data, n = part["data"], part["tris"]
    return [[(data[t * 24 + v * 8], data[t * 24 + v * 8 + 1], data[t * 24 + v * 8 + 2])
             for v in range(3)] for t in range(n)]


def column_y(tris, x, z, pick):
    best = None
    for (x1, y1, z1), (x2, y2, z2), (x3, y3, z3) in tris:
        d = (z2 - z3) * (x1 - x3) + (x3 - x2) * (z1 - z3)
        if abs(d) < 1.0e-9:
            continue
        a = ((z2 - z3) * (x - x3) + (x3 - x2) * (z - z3)) / d
        if a < -1.0e-6:
            continue
        b = ((z3 - z1) * (x - x3) + (x1 - x3) * (z - z3)) / d
        if b < -1.0e-6 or a + b > 1.0 + 1.0e-6:
            continue
        y = a * y1 + b * y2 + (1.0 - a - b) * y3
        if best is None:
            best = y
        elif pick == "min" and y < best:
            best = y
        elif pick == "max" and y > best:
            best = y
    return best


def main():
    jet = load_tris("j20")
    print("%-7s %-9s %7s %7s %9s %9s  判定" % ("弹种", "挂点", "弹顶", "绘制y", "翼下缘", "最小间隙"))
    bad = 0
    for name, rack in CASES:
        tris = load_tris(name)
        top = max(p[1] for t in tris for p in t)
        bot = min(p[1] for t in tris for p in t)
        for (label, sx, sy, sz, ref_top) in STATIONS:
            if not label.startswith(rack):
                continue
            draw_y = sy - (top - ref_top)
            worst = None
            for i in range(13):
                x = sx - 0.30 + 0.60 * i / 12.0
                for j in range(25):
                    z = sz - 1.30 + 2.60 * j / 24.0
                    wing = column_y(jet, x, z, "min")
                    if wing is None:
                        continue
                    mt = column_y(tris, x - sx, z - sz, "max")
                    if mt is None:
                        continue
                    gap = wing - (mt + draw_y)
                    if worst is None or gap < worst:
                        worst = gap
            if worst is None:
                verdict = "无覆盖"
            elif worst < 0.0:
                verdict = "❌ 穿模"
                bad += 1
            elif worst < 0.05:
                verdict = "紧贴"
            elif worst > 0.20:
                verdict = "⚠ 悬空"
            else:
                verdict = "OK"
            print("%-7s %-9s %7.3f %7.3f %9s %9s  %s"
                  % (name, label, top, draw_y,
                     "-" if worst is None else "%.3f" % worst,
                     "-" if worst is None else "%.3f" % worst, verdict))
        print("        （弹体 y 范围 %.3f ~ %.3f）" % (bot, top))
    print("\n穿模挂点：%d" % bad)


if __name__ == "__main__":
    main()
