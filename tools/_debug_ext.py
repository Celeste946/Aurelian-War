# -*- coding: utf-8 -*-
"""临时调试：逐步跟踪 S2 扩展滚转触发链。"""
INPUT_SMOOTH = 0.45
GAIN = 0.28
DAMP = 0.55
RATE_MAX = 10.0
APPROACH = 6.0
BANK_PER_SPEED = 38.0
MIN_BANK = 24.0
MAX_BANK = 60.0
INV_HALF = 90.0
INV_RATE_MAX = 8.0
EXT_INPUT = 0.90
EXT_RESET = 0.35
EXT_WINDOW = 15
EXT_MARGIN = 2.0


def approach(cur, tgt, step):
    d = tgt - cur
    if d > step:
        return cur + step
    if d < -step:
        return cur - step
    return tgt


sm = 0.0
rate = 0.0
bank = 0.0
press = 999
latched = False
speed = 1.4
script = [(1.0)] * 40 + [(0.0)] * 3 + [(1.0)] * 77
for t, cmd in enumerate(script):
    sm += (cmd - sm) * INPUT_SMOOTH
    bl = min(max(speed * BANK_PER_SPEED, MIN_BANK), MAX_BANK)
    inverted_half = abs(bank) > INV_HALF
    if abs(sm) < EXT_RESET:
        press = 0
        latched = False
    else:
        press += 1
    cond_a = not inverted_half
    cond_b = 1 <= press <= EXT_WINDOW
    cond_c = abs(sm) >= EXT_INPUT
    cond_d = abs(bank) >= bl - EXT_MARGIN
    if cond_a and cond_b and cond_c and cond_d:
        latched = True
    if latched or inverted_half:
        channel = "rate"
        if abs(sm) < 0.01:
            tgt_rate = -rate * DAMP
        else:
            tgt_rate = max(-RATE_MAX, min(RATE_MAX, sm * INV_RATE_MAX))
    else:
        channel = "bank"
        tgt_bank = sm * bl
        err = max(-120.0, min(120.0, tgt_bank - bank))
        tgt_rate = max(-RATE_MAX, min(RATE_MAX, err * GAIN - rate * DAMP))
    rate = approach(rate, tgt_rate, APPROACH)
    bank += rate
    if 40 <= t <= 60 or (50 <= t <= 90 and t % 5 == 0):
        print(f"t={t:3d} sm={sm:.3f} bank={bank:7.2f} press={press:3d} "
              f"latch={str(latched):5s} ch={channel} tr={tgt_rate:6.2f} rate={rate:5.2f} "
              f"[a={cond_a} b={cond_b} c={cond_c} d={cond_d}]")
