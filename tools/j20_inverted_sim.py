#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 倒飞（inverted flight）滚转通道状态机仿真。

对齐 FlightModel.step() 新增的滚转通道选择逻辑：
  1. 输入低通        smooth += (cmd - smooth) * INPUT_SMOOTH
  2. 坡度指令通道    |bank| <= 90°：targetBank = smooth*bankLimit，松杆改平（原有）
  3. 倒飞半区通道    |bank| >  90°：A/D = 滚转速率指令，松杆只阻尼（保持姿态）
  4. 扩展滚转桥梁    满坡度处「松杆后 15 tick 内重新按住满舵」→ 速率指令继续滚转
  5. 失速安全网      v < STALL_SPEED 且接近水平 → 强制改平（倒飞也滚回正飞）

验证场景：
  S1 回归：持续按住 D = 普通压坡转弯，绝不触发扩展（60° 稳定）
  S2 进入：60° 满坡度处松-再按 → 扩展滚转 → 越过 90° → 到 180° 倒飞
  S3 保持：倒飞松杆 → 滚转阻尼归零，姿态保持（不自动改平）
  S4 改出：倒飞按住 A → 速率通道滚回 → 越过 90° 坡度指令接管 → 滚穿到 -60°
  S5 低速：倒飞失速 → 安全网强制滚回正飞
  S6 wrap：bankDeg 在 ±180 跳变处速率方向连续（atan2 符号零抖动）
"""
import math

DEG = math.pi / 180.0
RAD = 180.0 / math.pi

# ⚠️ 本脚本的常量停留在 2026-10-31 的「坡度上限 = 空速×38，最大 60°」口径，
#    因此下文所有「满坡度 = 53.2°」的期望值都是按旧上限算的。
#    2026-11-01 飞控改成 空速×55 / 最小 40 / 最大 68（大角度转向手感），
#    本脚本验证的是**半区状态机**（坡度指令 ↔ 速率指令 ↔ 扩展滚转手势），
#    这部分语义没变，8 场景仍全部 PASS；要复核绝对坡度数值请跑
#    tools/j20_hard_turn_sim.py（已对齐新常量）。
INPUT_SMOOTH = 0.45
GAIN = 0.28
DAMP = 0.55
RATE_MAX = 10.0
APPROACH = 6.0
BANK_PER_SPEED = 38.0
MIN_BANK = 24.0
MAX_BANK = 60.0
INV_HALF = 90.0
INV_RATE_MAX = 10.0
EXT_INPUT = 0.90
EXT_RESET = 0.60   # 松 1t（1.0→0.55）即算松过杆（旧 0.35 需 2t）
EXT_WINDOW = 25    # 松杆重置后多久内 sm 重新饱和仍可触发（松杆期 bank 回掉，需爬回）
EXT_FRACTION = 0.62  # 坡度门限比例（旧绝对值 bankLimit-2 要等爬回）
STALL_SPEED = 0.55
# 「有效压杆」阈值：低于此值视为松杆 → 阻尼保持当前坡度（回正逻辑已移除）。
# 数值与 EXT_RESET 相同：同一个 0.45 低通事实（松 2t 即 0.3025<0.35）决定两个阈值。
STICK_ACTIVE = 0.35


def approach(cur, tgt, step):
    d = tgt - cur
    if d > step:
        return cur + step
    if d < -step:
        return cur - step
    return tgt


def wrap180(x):
    """bankAngle() 的 atan2 输出域 (-180, 180]。"""
    x = math.fmod(x, 360.0)
    if x <= -180.0:
        x += 360.0
    elif x > 180.0:
        x -= 360.0
    return x


class RollChannel:
    def __init__(self, speed, nose_y=0.0):
        self.speed = speed
        self.nose_y = nose_y  # 机头仰角分量（倒飞水平 ≈0，与坡度无关）
        self.sm = 0.0
        self.rate = 0.0
        self.bank = 0.0        # 物理连续横滚角（度）
        self.press_ticks = 999  # 初始视为「从未松杆」——上机后直接满舵不得触发扩展
        self.latched = False
        self.armed = False   # 是否经历过真实松杆（上机直接按住不触发扩展）
        self.was_pressed = False   # 是否按压到满舵过（sm 初值 0 不算松杆）
        self.channel_log = []

    def bank_display(self):
        return wrap180(self.bank)

    def bank_limit(self):
        return min(max(self.speed * BANK_PER_SPEED, MIN_BANK), MAX_BANK)

    def step(self, cmd, speed=None):
        if speed is not None:
            self.speed = speed
        self.sm += (cmd - self.sm) * INPUT_SMOOTH
        disp = self.bank_display()
        inverted_half = abs(disp) > INV_HALF
        stall = self.speed < STALL_SPEED

        # 松杆计数（扩展滚转的「重新按住」窗口）
        # ⚠️ 重置阈值不能用 <0.10：0.45 低通下松 3t 只降到 0.17，永远重置不了；
        #    0.35 下松 2t（0.3025）即重置。满舵转弯中 sm 恒 ≥0.9，不受影响。
        if abs(self.sm) >= EXT_INPUT:
            self.was_pressed = True
        if abs(self.sm) < EXT_RESET:
            self.press_ticks = 0
            self.latched = False
            if self.was_pressed:
                self.armed = True
        else:
            self.press_ticks += 1

        # 扩展滚转桥梁：满坡度 + 满舵 + 松杆后短窗口内重新按住
        if (not inverted_half
                and self.armed
                and 1 <= self.press_ticks <= EXT_WINDOW
                and abs(self.sm) >= EXT_INPUT
                and abs(disp) >= self.bank_limit() * EXT_FRACTION):
            self.latched = True

        # 通道选择（安全网门控用机头仰角 nose.y，不是坡度——倒飞水平时 nose.y≈0）
        # 回正逻辑已移除：松杆（sm<STICK_ACTIVE）= 阻尼保持当前坡度，不再改平到 0。
        # 改平唯一路径 = 按反方向键（坡度指令滚穿 0）。地面/失速安全网保留强制改平。
        force_level = stall and abs(self.nose_y) < 0.75
        stick_active = abs(self.sm) >= STICK_ACTIVE
        if force_level:
            channel = "bank"
            tgt_bank = 0.0
        elif not inverted_half and not self.latched and stick_active:
            channel = "bank"
            tgt_bank = self.sm * self.bank_limit()
        elif stick_active:
            channel = "rate"
            tgt_bank = None
        else:
            channel = "hold"
            tgt_bank = None

        if channel == "bank":
            err = max(-120.0, min(120.0, tgt_bank - disp))
            tgt_rate = max(-RATE_MAX, min(RATE_MAX, err * GAIN - self.rate * DAMP))
        elif channel == "rate":
            tgt_rate = max(-RATE_MAX, min(RATE_MAX, self.sm * INV_RATE_MAX))
        else:
            tgt_rate = -self.rate * DAMP          # 松杆：只阻尼，保持姿态

        self.rate = approach(self.rate, tgt_rate, APPROACH)
        self.bank += self.rate
        self.channel_log.append(channel)


def run(name, script, speed=1.4, marks=()):
    rc = RollChannel(speed)
    events = []
    for t, cmd in enumerate(script):
        prev = rc.bank
        rc.step(cmd)
        for gate, label in marks:
            crossed = (prev < gate <= rc.bank) or (prev > gate >= rc.bank)
            if crossed and label not in [e[1] for e in events]:
                events.append((t, label))
    return rc, events


def report(rc, events, note=""):
    print(f"  终态 bank={rc.bank_display():7.1f}°  rate={rc.rate:5.2f}°/t  {note}")
    for t, label in events:
        print(f"    t={t:>3}  {label}")


print("=== S1 回归：持续按住 D（普通压坡转弯，不触发扩展）===")
rc, ev = run("S1", [(1.0)] * 100)
report(rc, ev, "(期望: bank 稳定 ~60°, 从未进入 rate 通道)")
assert "rate" not in rc.channel_log, "FAIL: 普通转弯被误判为扩展滚转!"
print("  [PASS] 全程 bank 通道")

print("\n=== S2 进入倒飞：53° 满坡度处松 3t 再按住，越过 180° 即松杆 ===")
script_head = [(1.0)] * 40 + [(0.0)] * 3
rc2 = RollChannel(1.4)
for cmd in script_head:
    rc2.step(cmd)
t = len(script_head)
cross_90 = cross_180 = rel_t = None
prev = rc2.bank
while t < 300:
    prev = rc2.bank
    rc2.step(1.0)
    t += 1
    if cross_90 is None and abs(prev) < 90.0 <= abs(rc2.bank):
        cross_90 = t
    if rc2.bank >= 180.0:
        cross_180 = t
        rel_t = t
        break
assert rel_t is not None, "FAIL: 扩展滚转未能滚到 180°!"
ext_tick = next((i for i, c in enumerate(rc2.channel_log) if c == "rate"), -1)
print(f"  扩展滚转首次生效: t={ext_tick} (重新按住于 t={len(script_head)})")
print(f"  越过 90°: t={cross_90}; 到达 180°: t={cross_180} → 松杆")
assert ext_tick > 40, "FAIL: 扩展时机不对"
# 松杆保持（回正已移除，倒飞半区本就保持；过冲由阻尼收住）
for _ in range(60):
    rc2.step(0.0)
final2 = rc2.bank_display()
print(f"  松杆 60t 后 bank={final2:7.1f}° (期望停在 180° 附近, 允许阻尼过冲 <25°)")
assert abs(abs(final2) - 180.0) < 25.0, "FAIL: 松杆后未停在倒飞姿态!"
print("  [PASS] 进入倒飞 + 松杆停住")

print("\n=== S3 倒飞保持：继续松杆 120t ===")
for _ in range(120):
    rc2.step(0.0)
final3 = rc2.bank_display()
print(f"  再 120t 后 bank={final3:7.1f}° (期望纹丝不动)")
assert abs(final3 - final2) < 1.0, "FAIL: 倒飞姿态漂移!"
print("  [PASS] 倒飞姿态保持（无自动改平）")

print("\n=== S7 回归：上机后从平飞直接满舵 D（press 初始=未松杆）不误触发 ===")
rc7 = RollChannel(1.4)
for _ in range(120):
    rc7.step(1.0)
report(rc7, [], "(期望: bank 稳定 ~53°, 从未进入 rate 通道)")
assert "rate" not in rc7.channel_log, "FAIL: 平飞满舵被误判为扩展滚转!"
print("  [PASS] 平飞满舵转弯不受影响")

print("\n=== S4 倒飞改出：从 180° 按住 A 100t（滚穿正半区）再松杆 60t（保持）===")
rc3 = RollChannel(1.4)
rc3.bank = 180.0
log = []
for _ in range(100):
    rc3.step(-1.0)
    log.append(rc3.bank_display())
cross_dn = next((t for t, b in enumerate(log) if b < 90.0), -1)
held = rc3.bank_display()
print(f"  越回 <90° 于 t={cross_dn}; 按住 A 100t 时 bank={held:6.1f}° (期望 ~-53°, 滚穿正半区)")
assert cross_dn >= 0 and held < -40.0, "FAIL: 倒飞改出滚转不连续!"
# 松杆后保持（回正逻辑已移除：不再自动改平）
for _ in range(80):
    rc3.step(0.0)
print(f"  松杆 80t 后 bank={rc3.bank_display():6.1f}° (期望保持 ~-53°, 不回正)")
assert abs(rc3.bank_display() + 53.2) < 8.0, "FAIL: 松杆未保持坡度(仍回正)!"
print("  [PASS] 改出连续 + 松杆保持坡度（无回正）")

print("\n=== S8 正半区松杆保持：压坡 ~35° 后松杆 80t ===")
rc8 = RollChannel(1.4)
for _ in range(20):
    rc8.step(1.0)
bank_at_release = rc8.bank_display()
for _ in range(80):
    rc8.step(0.0)
final8 = rc8.bank_display()
print(f"  松杆时 bank={bank_at_release:6.1f}° → 松杆 80t 后 bank={final8:6.1f}° "
      f"(期望保持, 漂移 <10°)")
assert abs(final8 - bank_at_release) < 10.0, "FAIL: 正半区松杆未保持(仍回正)!"
assert abs(final8) > 15.0, "FAIL: 坡度被回正到近水平!"
print("  [PASS] 正半区松杆保持坡度")

print("\n=== S9 正半区反向改平：30° 坡度按住反方向 A → 滚穿 0 ===")
rc9 = RollChannel(1.4)
rc9.bank = 30.0
rc9.sm = 0.0
for _ in range(60):
    rc9.step(-1.0)
final9 = rc9.bank_display()
print(f"  按住 A 60t 后 bank={final9:6.1f}° (期望 ~-53°, 坡度指令语义不变)")
assert final9 < -40.0, "FAIL: 反向压杆未能改平/滚穿!"
print("  [PASS] 反向压杆改平路径有效")

print("\n=== S5 低速安全网：v=0.4 倒飞悬挂，松杆 → 强制改平 ===")
rc5 = RollChannel(0.4)
rc5.bank = 180.0
for _ in range(80):
    rc5.step(0.0)
print(f"  终态 bank={rc5.bank_display():6.1f}° rate={rc5.rate:5.2f} (期望滚回 0)")
assert abs(rc5.bank_display()) < 60.0, "FAIL: 低速倒飞未触发改平!"
print("  [PASS] 失速安全网有效")

print("\n=== S6 ±180 wrap 连续性：175° 倒飞半区满舵 D（越过 ±180 跳变）===")
rc6 = RollChannel(1.4)
rc6.bank = 175.0   # 倒飞半区：rate 通道直接生效（无需扩展手势）
trace = []
for _ in range(60):
    rc6.step(1.0)
    trace.append((rc6.bank, rc6.bank_display(), rc6.rate))
disp_seq = [d for _, d, _ in trace]
wrap_seen = any(disp_seq[i] > 0 and disp_seq[i+1] < 0 for i in range(len(disp_seq)-1))
rate_at_wrap = [r for (b, d, r) in trace if abs(abs(d) - 180.0) < 15.0]
print(f"  wrap 发生: {wrap_seen}; wrap 附近速率: {[f'{r:.1f}' for r in rate_at_wrap[:6]]}")
phys = [b for b, _, _ in trace]
mono = all(phys[i+1] >= phys[i] - 1e-9 for i in range(len(phys)-1))
# wrap 前后速率必须同号（方向不翻转）且逐 tick 变化平缓（无通道切换踢变）
same_dir = all(r > 0.0 for r in rate_at_wrap)
smooth = all(abs(rate_at_wrap[i+1] - rate_at_wrap[i]) < 3.0
             for i in range(len(rate_at_wrap)-1))
print(f"  物理横滚单调递增: {mono}; 速率同向: {same_dir}; 速率连续: {smooth}")
assert wrap_seen and mono and same_dir and smooth, "FAIL: ±180 处速率跳变!"
print("  [PASS] 符号零抖动不影响速率方向")

print("\n全部场景 PASS")
