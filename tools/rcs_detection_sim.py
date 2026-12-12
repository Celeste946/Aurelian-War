"""RCS → 雷达有效探测距离的数值复核（与 StealthState / RadarService 同一套公式）。

用途：
  1. 出参数表（给调参/文档用）；
  2. 断言单调性，防止公式写反（例如 stealth 反而拉长探测距离）。

公式：
    rcs        = baseRcs × stealthFactor × speedFactor × aspectFactor
    有效距离    = BASE_RANGE × antiStealth × √(rcs / RCS_REF)
"""
import math

RCS_REF = 1.0
STEALTH_FACTOR = 0.01
BASE_RANGE = 226.0
ANTI_STEALTH = 1.0

SPEED_SUB, SPEED_TRANS, SPEED_SUPER = 1.0, 1.8, 2.5
ASPECT_FRONT, ASPECT_SIDE, ASPECT_REAR = 0.5, 2.0, 1.5


def speed_factor(v):
    if v < 0.8:
        return SPEED_SUB
    return SPEED_TRANS if v <= 1.2 else SPEED_SUPER


def effective(base_rcs, speed, aspect, stealth=False, anti=ANTI_STEALTH):
    rcs = base_rcs * (STEALTH_FACTOR if stealth else 1.0) * speed_factor(speed) * aspect
    return BASE_RANGE * anti * math.sqrt(rcs / RCS_REF)


def main():
    airframes = [
        ("J-20", 0.5, True),
        ("B-2", 0.3, False),
        ("AH-64", 8.0, False),
    ]
    aspects = [("正对", ASPECT_FRONT), ("侧对", ASPECT_SIDE), ("尾追", ASPECT_REAR)]

    print("有效探测距离（格）· 亚音速 0.5 格/t")
    print(f"{'机型':<8}{'隐身':<6}" + "".join(f"{a[0]:>10}" for a in aspects))
    for name, base, capable in airframes:
        for stealth in ((False, True) if capable else (False,)):
            row = f"{name:<8}{'ON' if stealth else 'OFF':<6}"
            for _, asp in aspects:
                row += f"{effective(base, 0.5, asp, stealth):>10.0f}"
            print(row)

    print("\nJ-20 速度影响（正对，隐身 OFF / ON）")
    for v in (0.5, 1.0, 1.5):
        off = effective(0.5, v, ASPECT_FRONT, False)
        on = effective(0.5, v, ASPECT_FRONT, True)
        print(f"  v={v:<4}  OFF {off:6.0f}   ON {on:6.0f}")

    # ---- 断言 ----
    checks = []
    # 1) 隐身必须缩短探测距离（约 √0.01 = 1/10）
    a, b = effective(0.5, 0.5, ASPECT_SIDE, False), effective(0.5, 0.5, ASPECT_SIDE, True)
    checks.append(("隐身把侧向探测压到 1/10", abs(b / a - 0.1) < 1e-6))
    # 2) 姿态：正面 < 尾追 < 侧面
    f = effective(0.5, 0.5, ASPECT_FRONT)
    s = effective(0.5, 0.5, ASPECT_SIDE)
    r = effective(0.5, 0.5, ASPECT_REAR)
    checks.append(("正面 < 尾追 < 侧面", f < r < s))
    # 3) 速度：超音速必须比亚音速更容易被发现
    checks.append(("超音速更易被发现", effective(0.5, 1.5, ASPECT_SIDE) > effective(0.5, 0.5, ASPECT_SIDE)))
    # 4) 直升机 vs 轰炸机
    checks.append(("AH-64 比 B-2 更容易被探测", effective(8.0, 0.5, ASPECT_SIDE) > effective(0.9, 0.5, ASPECT_SIDE)))
    # 5) 反隐身系数对隐身体生效（3.0 → 3 倍距离）
    checks.append(("反隐身 ×3", abs(effective(0.5, 0.5, ASPECT_SIDE, True, 3.0)
                                    / effective(0.5, 0.5, ASPECT_SIDE, True) - 3.0) < 1e-6))

    print()
    for name, ok in checks:
        print(("PASS" if ok else "FAIL"), name)
    print("ALL PASS" if all(o for _, o in checks) else "HAS FAILURE")


if __name__ == "__main__":
    main()
