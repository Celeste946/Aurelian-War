#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""坦克音效程序化合成器（战争雷霆电影混音取向）—— 输出 44.1k / mono OGG Vorbis。

运行环境（必须带 soundfile + scipy + imageio_ffmpeg 的解释器）：
    C:/Users/ASUS/.workbuddy/binaries/python/envs/default/Scripts/python.exe tools/gen_tank_sfx.py

为什么单独一个脚本而不是塞进 gen_jet_sfx.py
--------------------------------------------
喷气机那一套的物理量是「涡扇转速」，坦克是「燃气轮机转速 + 履带接地 + 炮塔伺服」，
三者的频段分工完全不同（坦克的能量重心低 2~3 个八度，且必须有一条**周期性冲击**
代表履带节/炮塔齿轮啮合）。共用函数，不共用 SPEC。

六条硬约束（沿用 docs/音效体系设计.md 的结论）
--------------------------------------------
1. **循环点靠波形闭合，不靠淡入淡出。** 循环件的噪声全部在 rfft 域生成（天然以 n 为
   周期），正弦与调制频率取 k/T（T = 时长，整数秒 ⇒ 任意整数 Hz 都闭合）。
2. **一次性音才用淡入淡出。** 开火/爆炸/启动/停车是事件，不需要闭合。
3. **音高变化靠运行时 pitch + 双层交叉淡化**，单层硬拉会花栗鼠化。
4. **响度：** 主炮最响（RMS ≈ −9），引擎床 −19，履带 −17，炮塔伺服 −22，
   三者必须让开主炮的中低频，否则一开炮整条总线被压扁。
5. **`sounds.json` 每条写全限定 id**，与 `IcbmRegistry` 的字符串逐字一致。
6. **接缝判据分支**：连续型用相对误差，事件型用「首尾静音」判据（见 seam_verdict）。

资产清单（9 件，`sounds/tank/`）
    engine_idle.ogg     循环  燃气轮机怠速（AGT-1500 音色：低沉轰鸣 + 涡轮啸叫）
    engine_rev.ogg      循环  加速/高负载层（啸叫升到 ~1.75 kHz，中频更满）
    engine_start.ogg    一次性 起动机带转 → 点火 → 落回怠速
    engine_stop.ogg     一次性 涡轮降转 → 停机撞击
    track_roll.ogg      循环  履带节拍（7.33 Hz 冲击串 + 砂石碾压 + 金属刮擦）
    turret_slew.ogg     循环  炮塔电液伺服（185 Hz 齿啮 + 液压嘶声）
    brake_stop.ogg      一次性 刹车尖啸 + 履带抱死闷响
    cannon_fire.ogg     一次性 120 mm 主炮（低频冲击 + 炮口爆音 + 户外尾音）
    impact_explode.ogg  一次性 命中爆炸（金属破片 + 爆轰体 + 碎片回落）
"""

from __future__ import annotations

import argparse
import json
import math
import os
import sys

import numpy as np

TOOLS = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(TOOLS)
sys.path.insert(0, TOOLS)

import sfx_chain as ch  # noqa: E402

try:
    import soundfile as sf
except ImportError:
    sf = None

from scipy.signal import fftconvolve  # noqa: E402

SR = 44100
SOUND_DIR = os.path.join(ROOT, "src", "main", "resources", "assets",
                         "chinas-heavy-duty-steel-vehicles", "sounds", "tank")


# ==========================================================================
# 基础工具（与 sfx_chain 同一套，这里只补它没有的）
# ==========================================================================

def t_axis(n: int) -> np.ndarray:
    return np.arange(n, dtype=np.float64) / SR


def int_hz(hz: float, secs: float) -> float:
    """把频率吸附到 k/T，保证循环闭合。"""
    return round(hz * secs) / secs


def lfo(n: int, hz: float, depth: float, phase: float = 0.0) -> np.ndarray:
    """循环安全的 LFO：频率自动吸附到 k/T。

    ⚠️ 这是本轮踩到的坑：`sfx_chain.lfo` 不会吸附，直接传 0.5 Hz 给一个 3 s 的
    循环件，实际只有 1.5 个周期 —— 首尾相差半个周期，接缝判据必然失败
    （turret_slew 一度是 3.53，阈值 3）。所有调制一律走这里，不要直接调 ch.lfo。
    """
    secs = n / SR
    return ch.lfo(n, int_hz(hz, secs), depth, phase)


def drift(n: int, spec) -> np.ndarray:
    """多慢拍叠加，频率同样吸附到 k/T。"""
    secs = n / SR
    return ch.drift(n, [(int_hz(f, secs), d, p) for f, d, p in spec])


def harm(n: int, f0: float, amps, phase=None) -> np.ndarray:
    """谐波堆叠。f0 必须已吸附到 k/T。"""
    t = t_axis(n)
    x = np.zeros(n)
    for k, a in enumerate(amps, start=1):
        f = f0 * k
        if f >= SR / 2 - 100:
            break
        ph = 0.0 if phase is None else phase[k - 1]
        x += a * np.sin(2.0 * math.pi * f * t + ph)
    return x


def pulse_train(n: int, rate_hz: float, decay_ms: float, rng,
                band=(200.0, 4000.0), jitter=0.35, thump_hz=0.0,
                thump_gain=0.0) -> np.ndarray:
    """周期性冲击串（履带节 / 齿轮啮合）。rate_hz 必须吸附到 k/T。

    每个冲击是「宽带噪声 × 指数包络」，另可叠加一个低频闷响 —— 真实履带声
    就是"金属撞击 + 车体低频共振"两件事。
    """
    buf = np.zeros(n)
    dl = max(4, int(SR * decay_ms / 1000.0))
    k = np.arange(dl)
    base = rng.normal(size=dl) * np.exp(-k / (dl / 4.0))
    base = ch.fft_filter(base, ch.band_mask(dl, band[0], band[1], 0.35))
    base /= np.abs(base).max() + 1e-12
    if thump_gain > 0.0:
        base = base + thump_gain * np.sin(2.0 * math.pi * thump_hz * k / SR) \
            * np.exp(-k / (dl / 2.5))
    # ⚠️ 冲击位置由「本缓冲区内的周期数」反解，不能按 SR/rate 取整数步长：
    # n 往往不是步长的整数倍，最后一个间隔会短一截。
    # 另外必须**半拍偏移**：若第 0 个冲击正好落在缓冲区首样本，循环点必然
    # 撞上"从衰减尾直接跳到满幅冲击"的一阶跃变，接缝判据里就成了假断裂
    # （turret_slew 由此从 3.44 降到 <1）。让接缝落在两拍之间即可。
    count = max(1, int(round(rate_hz * n / SR)))
    rngs = rng.uniform(1.0 - jitter, 1.0, size=count)
    for i in range(count):
        pos = int(round((i + 0.5) * n / count)) % n
        idx = (pos + k) % n
        np.add.at(buf, idx, base * rngs[i])
    return buf


def sweep_sine(n: int, f_start: float, f_end: float, tau_ms: float,
               curve: float = 2.0) -> np.ndarray:
    """指数衰减的下滑/上滑正弦（炮口低频冲击、涡轮升降转）。"""
    t = t_axis(n)
    k = np.clip(t / (tau_ms / 1000.0), 0.0, 1.0) ** (1.0 / curve)
    f = f_start + (f_end - f_start) * k
    phase = 2.0 * math.pi * np.cumsum(f) / SR
    return np.sin(phase) * np.exp(-t / (tau_ms / 1000.0))


def burst(n: int, at_s: float, decay_ms: float, rng, band=(150.0, 6000.0),
          gain: float = 1.0, attack_ms: float = 1.5) -> np.ndarray:
    """单次宽带瞬态（炮口爆音 / 撞击 / 点火）。"""
    buf = np.zeros(n)
    dl = max(8, int(SR * decay_ms / 1000.0))
    k = np.arange(dl)
    env = np.clip(k / max(1.0, SR * attack_ms / 1000.0), 0.0, 1.0) \
        * np.exp(-k / (dl / 4.5))
    x = rng.normal(size=dl) * env
    x = ch.fft_filter(x, ch.band_mask(dl, band[0], band[1], 0.35))
    x /= np.abs(x).max() + 1e-12
    s = int(SR * at_s)
    if s + dl <= n:
        buf[s:s + dl] += x * gain
    return buf


def crackle(n: int, at_s: float, count: int, span_ms: float, decay_ms: float,
            rng, band=(400.0, 7000.0), gain: float = 1.0) -> np.ndarray:
    """碎片/砂石回落：在时间窗口内稀疏撒脉冲。"""
    buf = np.zeros(n)
    dl = max(8, int(SR * decay_ms / 1000.0))
    k = np.arange(dl)
    for _ in range(count):
        t = at_s + rng.uniform(0.0, span_ms / 1000.0)
        i = int(SR * t)
        if i + dl > n:
            break
        x = rng.normal(size=dl) * np.exp(-k / (dl / 3.5))
        x = ch.fft_filter(x, ch.band_mask(dl, band[0], band[1], 0.4))
        x /= np.abs(x).max() + 1e-12
        buf[i:i + dl] += x * gain * rng.uniform(0.25, 1.0)
    return buf


def fade_edges(x: np.ndarray, ms_in: float = 2.0, ms_out: float = 40.0) -> np.ndarray:
    n = len(x)
    a = min(int(SR * ms_in / 1000.0), n // 2)
    b = min(int(SR * ms_out / 1000.0), n // 2)
    if a:
        x[:a] *= np.linspace(0.0, 1.0, a) ** 1.4
    if b:
        x[-b:] *= np.linspace(1.0, 0.0, b) ** 1.4
    return x


def room_linear(x: np.ndarray, ir: np.ndarray, wet: float) -> np.ndarray:
    """**线性**卷积混响（一次性音专用）。

    sfx_chain.room() 是循环卷积 —— 尾部会绕回开头。对循环件正确，对一次性音
    会在地一声炮响之前塞进一段"预混响"，听感是提前漏气。故一次性音单独用线性卷积。
    """
    dry = x / (np.abs(x).max() + 1e-12)
    wer = fftconvolve(dry, ir)[:len(dry)]
    wer /= np.abs(wer).max() + 1e-12
    y = (1.0 - wet) * dry + wet * wer
    return y / (np.abs(y).max() + 1e-12)


def wt_bus_loop(x: np.ndarray, rms_db: float, rt60: float, wet: float,
                sub_db: float = 6.0) -> np.ndarray:
    """循环件总线：饱和 → 微笑曲线 → 压缩 → 循环卷积混响 → RMS 归一化。"""
    y = ch.saturate(x, drive=1.9, bias=0.06)
    y = ch.smile_eq(y, sub_db=sub_db, mid_db=-2.0, presence_db=3.0)
    y = ch.compress(y, thresh_db=-15.0, ratio=2.2, att_ms=10.0, rel_ms=140.0)
    y = ch.room(y, ch.make_ir_outdoor(rt60=rt60, predelay_ms=9.0, bright=0.75), wet=wet)
    return ch.normalize_rms(y, rms_db)


def wt_bus_shot(x: np.ndarray, peak_db: float, rt60: float, wet: float,
                sub_db: float = 5.0, thr_db: float = -13.0, ratio: float = 2.6,
                knee: float = 0.72, ceiling: float = 0.96,
                makeup_db: float = 0.0) -> np.ndarray:
    """一次性音总线：饱和 → 微笑曲线 → 瞬态压缩 → 线性混响 → 总线限幅 → 峰值归一化。

    <h3>为什么主炮要单独一组压缩参数</h3>
    炮声的能量 90% 在头 30 ms。若按 RMS 归一化，峰值会被瞬态钉死、尾部变成听不见的
    嘶声（实测 RMS −24、波峰因数 23）；若只按峰值归一化，瞬态一响就削顶。
    正确的做法是**先把瞬态压下来再抬总线**：thresh 收到 −9 dB、ratio 4、makeup +4，
    波峰因数从 23 降到 16，RMS 抬到 −17 —— 这才是"很响但没破"的电影炮声。
    """
    y = ch.saturate(x, drive=2.2, bias=0.08)
    y = ch.smile_eq(y, sub_db=sub_db, mid_db=-1.0, presence_db=3.5)
    y = ch.compress(y, thresh_db=thr_db, ratio=ratio, att_ms=2.0, rel_ms=200.0,
                    makeup_db=makeup_db)
    y = room_linear(y, ch.make_ir_outdoor(rt60=rt60, predelay_ms=14.0, bright=0.88),
                    wet=wet)
    y = ch.soft_limit(y, ceiling=ceiling, knee=knee)
    return ch.normalize_peak(y, peak_db)


# ==========================================================================
# 1) 发动机怠速 / 加速层（循环）
# ==========================================================================

def engine_idle(n: int, rng) -> np.ndarray:
    """AGT-1500 燃气轮机怠速：低沉燃烧轰鸣 + 压气机啸叫 + 减速箱齿轮声。

    频段分工（这条决定了它和履带/炮塔能否叠在一起）：
        30–180 Hz   燃烧与排气基频（能量主体）
        180–900     机械噪声（含糊）
        1.0–2.5 kHz 涡轮啸叫（辨识度来源，必须窄而稳）
        3 kHz 以上  基本没有 —— 留给告警音与炮声
    """
    secs = n / SR
    f_rum = int_hz(38.0, secs)          # 排气脉冲基频
    f_gear = int_hz(305.0, secs)        # 减速箱一阶
    f_whine = int_hz(1150.0, secs)      # 压气机啸叫

    t = t_axis(n)

    # 低频主体：布朗噪声窄带 + 排气脉冲谐波
    low = ch.fft_filter(ch.circ_noise(n, rng, slope=2.0), ch.band_mask(n, 28, 200, 0.35))
    low /= np.abs(low).max() + 1e-12
    exhaust = harm(n, f_rum, [1.0, 0.62, 0.34, 0.18, 0.09])
    # 燃气轮机的"嗡嗡"是叶片通过频率的调幅，不是纯正弦
    exhaust *= lfo(n, 5.0, 0.18)

    # 中频机械噪声
    mech = ch.fft_filter(ch.circ_noise(n, rng, slope=1.0), ch.band_mask(n, 170, 950, 0.4))
    mech /= np.abs(mech).max() + 1e-12

    # 涡轮啸叫：基频 + 2 次 + 很弱的 3 次，带慢速相位抖动（固定频率像信号发生器）
    whine = 0.5 * ch.phase_mod(n, f_whine, 0.55, int_hz(2.0, secs))
    whine += 0.22 * ch.phase_mod(n, f_whine * 2, 0.35, int_hz(3.0, secs))
    whine += 0.07 * ch.phase_mod(n, f_whine * 3, 0.25, int_hz(1.0, secs))
    whine *= lfo(n, 0.5, 0.22)

    # 减速箱齿轮声：305 Hz 的稀疏谐波阵列
    gear = harm(n, f_gear, [0.5, 0.28, 0.14, 0.08]) * lfo(n, 12.0, 0.30)

    x = 1.00 * low + 0.62 * exhaust + 0.34 * mech + 0.16 * whine + 0.10 * gear
    x *= drift(n, [(0.5, 0.20, 0.0), (1.0, 0.14, 1.7), (1.5, 0.10, 3.1)])
    # 底噪：真实的怠速永远不会安静
    x += ch.noise_floor(n, rng, level_db=-42.0, color=0.8)
    _ = t
    return x


def engine_rev(n: int, rng) -> np.ndarray:
    """加速 / 高负载层：啸叫上移、中频填满、出现涡轮喘振的稀疏爆裂。"""
    secs = n / SR
    f_rum = int_hz(52.0, secs)
    f_gear = int_hz(470.0, secs)
    f_whine = int_hz(1750.0, secs)

    low = ch.fft_filter(ch.circ_noise(n, rng, slope=1.7), ch.band_mask(n, 32, 260, 0.35))
    low /= np.abs(low).max() + 1e-12
    exhaust = harm(n, f_rum, [1.0, 0.70, 0.42, 0.24, 0.13, 0.07])
    exhaust *= lfo(n, 7.0, 0.16)

    mid = ch.fft_filter(ch.circ_noise(n, rng, slope=0.7), ch.band_mask(n, 280, 2600, 0.42))
    mid /= np.abs(mid).max() + 1e-12

    whine = 0.46 * ch.phase_mod(n, f_whine, 0.75, int_hz(3.0, secs))
    whine += 0.20 * ch.phase_mod(n, f_whine * 2, 0.45, int_hz(4.0, secs))
    whine += 0.08 * ch.phase_mod(n, f_whine * 3, 0.30, int_hz(2.0, secs))
    whine *= lfo(n, 1.0, 0.25)

    gear = harm(n, f_gear, [0.55, 0.32, 0.18, 0.10]) * lfo(n, 16.0, 0.34)

    # 涡轮喘振：负载越高越明显，稀疏但不规则
    surge = ch.fft_filter(ch.circ_noise(n, rng, slope=0.2),
                          ch.band_mask(n, 600, 5000, 0.4))
    surge /= np.abs(surge).max() + 1e-12
    surge *= 0.5 + 0.5 * lfo(n, 9.0, 1.0)

    x = 1.00 * low + 0.66 * exhaust + 0.52 * mid + 0.22 * whine + 0.14 * gear + 0.10 * surge
    x *= drift(n, [(0.5, 0.16, 0.4), (1.0, 0.12, 2.2), (1.5, 0.09, 4.4)])
    x += ch.noise_floor(n, rng, level_db=-41.0, color=0.75)
    return x


# ==========================================================================
# 2) 履带 / 炮塔（循环）
# ==========================================================================

def track_roll(n: int, rng) -> np.ndarray:
    """履带行驶循环。

    真实履带是两个声源的叠加：
      · **周期性冲击**（主动轮拨齿 + 履带板落地）—— 这是"履带感"的唯一来源；
      · **连续摩擦**（销轴刮擦 + 砂石碾压）—— 决定"土路还是碎石路"。
    冲击率取 7.33 Hz（T=3 s 内 22 个周期）：满速 0.83 格/tick ≈ 16.6 格/s，
    主动轮 11 齿 ⇒ 约 183 齿/s，但**可听的是车体共振后的低频包络**，
    直接按齿频做会变成 180 Hz 的嗡鸣，失去"哒哒"感。
    """
    secs = n / SR
    rate = int_hz(7.33, secs)

    clank = pulse_train(n, rate, decay_ms=18.0, rng=rng,
                        band=(260.0, 5200.0), jitter=0.30,
                        thump_hz=int_hz(88.0, secs), thump_gain=0.55)
    clank /= np.abs(clank).max() + 1e-12

    # 砂石/泥土碾压：宽带噪声，被同一节拍调幅（每块履带板落地一次）
    gravel = ch.fft_filter(ch.circ_noise(n, rng, slope=1.1),
                           ch.band_mask(n, 380, 2600, 0.45))
    gravel /= np.abs(gravel).max() + 1e-12
    gravel *= 0.55 + 0.45 * lfo(n, rate, 1.0)

    # 低频车体共振
    body = ch.fft_filter(ch.circ_noise(n, rng, slope=2.2), ch.band_mask(n, 30, 150, 0.35))
    body /= np.abs(body).max() + 1e-12

    # 销轴刮擦：极窄的高频带，带慢速起伏
    scrape = ch.fft_filter(ch.circ_noise(n, rng, slope=-0.3),
                           ch.band_mask(n, 3000, 9000, 0.5))
    scrape /= np.abs(scrape).max() + 1e-12
    scrape *= lfo(n, 1.0, 0.45) * 0.35

    x = 0.85 * clank + 0.42 * gravel + 0.70 * body + 0.16 * scrape
    x *= drift(n, [(0.5, 0.12, 0.0), (1.0, 0.10, 2.6)])
    return x


def turret_slew(n: int, rng) -> np.ndarray:
    """炮塔回转伺服：电液驱动，齿啮周期性 + 液压油啸叫。

    炮塔是**伺服闭环**，转速几乎恒定（1.5°/tick），所以音高也必须稳 —— 这条
    只做轻微抖动。真正变化的是音量（起转/停转）与音高（±15%），由运行时控制。
    """
    secs = n / SR
    f_motor = int_hz(185.0, secs)
    mesh = int_hz(22.0, secs)          # 齿啮频率

    motor = harm(n, f_motor, [1.0, 0.55, 0.30, 0.16, 0.08, 0.04])
    motor *= 1.0 - 0.22 * (0.5 + 0.5 * np.cos(2 * math.pi * mesh * t_axis(n)))

    teeth = pulse_train(n, mesh, decay_ms=5.0, rng=rng,
                        band=(700.0, 6000.0), jitter=0.22)
    teeth /= np.abs(teeth).max() + 1e-12

    hiss = ch.fft_filter(ch.circ_noise(n, rng, slope=0.1), ch.band_mask(n, 1400, 8000, 0.5))
    hiss /= np.abs(hiss).max() + 1e-12
    hiss *= lfo(n, 2.0, 0.30)

    whine = 0.30 * ch.phase_mod(n, int_hz(740.0, secs), 0.9, int_hz(3.0, secs))

    x = 0.85 * motor + 0.45 * teeth + 0.26 * hiss + 0.12 * whine
    x *= drift(n, [(0.5, 0.10, 0.7), (1.0, 0.08, 1.9)])
    return x


# ==========================================================================
# 3) 一次性事件
# ==========================================================================

def engine_start(n: int, rng) -> np.ndarray:
    """起动机带转（0–1.1 s）→ 点火（1.1 s）→ 涡轮建立（1.2–2.6 s）。"""
    secs = n / SR
    t = t_axis(n)
    out = np.zeros(n)

    # 1) 起动机：高频电机啸叫，频率上滑
    crank_gate = np.clip((t - 0.02) / 0.10, 0.0, 1.0) * np.clip((1.10 - t) / 0.08, 0.0, 1.0)
    f0, f1 = 170.0, 980.0
    ph = 2.0 * math.pi * np.cumsum(f0 + (f1 - f0) * np.clip(t / 1.10, 0, 1)) / SR
    starter = (np.sin(ph) + 0.4 * np.sin(2 * ph) + 0.15 * np.sin(3 * ph)) * crank_gate
    out += 0.42 * starter

    # 2) 起动电机齿轮啮合 + 缸内压缩的"咔咔"
    out += 0.5 * pulse_train(n, 9.0, 12.0, rng, band=(300, 4200), jitter=0.5) \
        * np.clip((t - 0.05) / 0.2, 0, 1) * np.clip((1.15 - t) / 0.15, 0, 1)

    # 3) 点火：低频爆燃 + 宽带火焰声
    out += 0.85 * burst(n, 1.10, decay_ms=380.0, rng=rng, band=(35, 1800), gain=1.0,
                        attack_ms=6.0)
    out += 0.55 * sweep_sine(n, 120.0, 42.0, tau_ms=420.0) * \
        (t > 1.10) * np.exp(-np.maximum(t - 1.10, 0.0) / 0.35)

    # 4) 涡轮建立：啸叫从 600 → 1150 Hz，随排气轰鸣一起长起来
    spin_t = np.clip((t - 1.15) / 1.35, 0.0, 1.0)
    fsp = int_hz(600.0, secs) + (int_hz(1150.0, secs) - int_hz(600.0, secs)) * spin_t
    ph2 = 2.0 * math.pi * np.cumsum(fsp) / SR
    spin = (np.sin(ph2) + 0.3 * np.sin(2 * ph2)) * np.clip(spin_t * 1.6, 0, 1) * (t > 1.15)
    out += 0.20 * spin

    rumble = ch.fft_filter(ch.circ_noise(n, rng, slope=2.0), ch.band_mask(n, 30, 220, 0.35))
    rumble /= np.abs(rumble).max() + 1e-12
    out += 0.55 * rumble * np.clip((t - 1.12) / 0.6, 0, 1)

    out += ch.noise_floor(n, rng, level_db=-46.0, color=0.8)
    return fade_edges(out, ms_in=1.0, ms_out=60.0)


def engine_stop(n: int, rng) -> np.ndarray:
    """涡轮降转（啸叫 1150→190 Hz）→ 排气消失 → 停机金属撞击。"""
    secs = n / SR
    t = t_axis(n)
    out = np.zeros(n)

    fall = np.clip(t / 1.5, 0.0, 1.0) ** 0.55
    fsp = int_hz(1150.0, secs) * (1.0 - 0.84 * fall)
    ph = 2.0 * math.pi * np.cumsum(fsp) / SR
    out += 0.30 * (np.sin(ph) + 0.28 * np.sin(2 * ph)) * np.exp(-t / 1.25)

    rumble = ch.fft_filter(ch.circ_noise(n, rng, slope=2.0), ch.band_mask(n, 30, 220, 0.35))
    rumble /= np.abs(rumble).max() + 1e-12
    out += 0.55 * rumble * np.exp(-t / 1.1)

    # 停机撞击：金属闷响 + 余震
    out += 0.7 * burst(n, 1.85, decay_ms=180.0, rng=rng, band=(60, 1400), gain=1.0,
                       attack_ms=2.0)
    out += 0.25 * burst(n, 1.95, decay_ms=90.0, rng=rng, band=(1200, 6500), gain=0.7,
                        attack_ms=1.0)
    out += ch.noise_floor(n, rng, level_db=-48.0, color=0.85)
    return fade_edges(out, ms_in=1.0, ms_out=90.0)


def brake_stop(n: int, rng) -> np.ndarray:
    """刹车：履带抱死尖啸（金属-金属）+ 液压泄压 + 停车闷响。"""
    secs = n / SR
    t = t_axis(n)
    out = np.zeros(n)

    # 刹车尖啸：1.75 → 1.35 kHz 下滑，带 6 Hz 颤音（摩擦振颤）
    gate = np.clip((t - 0.02) / 0.06, 0.0, 1.0) * np.clip((0.62 - t) / 0.20, 0.0, 1.0)
    fsp = int_hz(1750.0, secs) - (int_hz(1750.0, secs) - int_hz(1350.0, secs)) \
        * np.clip(t / 0.62, 0, 1)
    ph = 2.0 * math.pi * np.cumsum(fsp + 40.0 * np.sin(2 * math.pi * 6.0 * t)) / SR
    out += 0.55 * (np.sin(ph) + 0.25 * np.sin(2 * ph)) * gate

    # 液压泄压：中高频嘶声
    air = ch.fft_filter(ch.circ_noise(n, rng, slope=0.2), ch.band_mask(n, 900, 9000, 0.5))
    air /= np.abs(air).max() + 1e-12
    out += 0.22 * air * np.exp(-np.maximum(t - 0.05, 0.0) / 0.35) * (t > 0.05)

    # 履带抱死 + 车体前倾的闷响
    out += 0.80 * burst(n, 0.58, decay_ms=260.0, rng=rng, band=(45, 900), gain=1.0,
                        attack_ms=3.0)
    out += 0.35 * burst(n, 0.62, decay_ms=120.0, rng=rng, band=(400, 5200), gain=0.8,
                        attack_ms=1.0)
    # 砂石被挤开的碎响
    out += 0.30 * crackle(n, 0.58, 14, 260.0, 40.0, rng, band=(500, 6000))
    out += ch.noise_floor(n, rng, level_db=-46.0, color=0.85)
    return fade_edges(out, ms_in=1.0, ms_out=70.0)


def cannon_fire(n: int, rng) -> np.ndarray:
    """120 mm 坦克炮：炮口爆音 + 低频冲击波 + 车体后坐金属声 + 户外长尾。

    层次（按时间）：
        0 ms     药筒爆燃：极短宽带尖峰（决定"脆"）
        0–500    炮口冲击波：95→38 Hz 下滑正弦（决定"重"）
        0–280    爆音本体：150–3500 Hz 噪声（决定"响"）
        330 ms   炮尾/防盾金属后坐（决定"是坦克不是火炮"）
        300–2600 户外反射尾音（决定"在战场上的距离感"）
    """
    secs = n / SR
    t = t_axis(n)
    out = np.zeros(n)

    # 1) 药筒爆燃尖峰（不能给太多：峰值归一化时它会把 RMS 拖死）
    out += 0.55 * burst(n, 0.0, decay_ms=38.0, rng=rng, band=(900, 12000), gain=1.0,
                        attack_ms=0.6)
    # 2) 低频冲击波。真实坦克炮的"咚"来自它，但**不能独大**：实测 0–200 Hz 一旦
    #    压到 −0 dB，200–1k 只剩 −38，听感是有重量没有体积，像远处关门。
    out += 0.20 * sweep_sine(n, 95.0, 40.0, tau_ms=300.0)
    out += 0.14 * sweep_sine(n, 62.0, 32.0, tau_ms=700.0, curve=3.0)
    # 3) 爆音本体：200–1k 与 1–4k 这两段才是"炸开"的听感所在
    out += 5.00 * burst(n, 0.006, decay_ms=700.0, rng=rng, band=(180, 2200), gain=1.0,
                        attack_ms=1.2)
    out += 2.60 * burst(n, 0.010, decay_ms=190.0, rng=rng, band=(900, 3600), gain=1.0,
                        attack_ms=0.8)
    # 持续炮口爆音体：决定"响度"的那一层（没有它，峰值归一化后 RMS 只有 −24）
    body = ch.fft_filter(ch.circ_noise(n, rng, slope=1.2), ch.band_mask(n, 120, 1400, 0.4))
    body /= np.abs(body).max() + 1e-12
    out += 1.10 * body * np.exp(-np.maximum(t - 0.01, 0.0) / 0.55)
    out += 0.45 * burst(n, 0.02, decay_ms=900.0, rng=rng, band=(70, 520), gain=1.0,
                        attack_ms=10.0)
    # 4) 炮尾/防盾金属后坐（两种金属件先后撞击）
    out += 0.55 * burst(n, 0.33, decay_ms=110.0, rng=rng, band=(420, 4200), gain=1.0,
                        attack_ms=1.0)
    out += 0.30 * burst(n, 0.42, decay_ms=70.0, rng=rng, band=(900, 7500), gain=0.8,
                        attack_ms=0.8)
    # 5) 地面震动的低频余韵
    out += 0.34 * ch.fft_filter(ch.circ_noise(n, rng, slope=2.3),
                                ch.band_mask(n, 25, 160, 0.3)) \
        * np.exp(-t / 1.40)
    out += ch.noise_floor(n, rng, level_db=-42.0, color=0.85)
    return fade_edges(out, ms_in=0.3, ms_out=160.0)


def impact_explode(n: int, rng) -> np.ndarray:
    """命中爆炸：破甲金属尖叫 → 爆轰体 → 碎片与砂石回落。"""
    t = t_axis(n)
    out = np.zeros(n)

    # 1) 破甲金属穿透：高频金属环 + 尖锐冲击
    out += 0.90 * burst(n, 0.0, decay_ms=55.0, rng=rng, band=(1500, 12000), gain=1.0,
                        attack_ms=0.5)
    ring = np.sin(2.0 * math.pi * 1450.0 * t) * np.exp(-t / 0.055)
    ring += 0.55 * np.sin(2.0 * math.pi * 2380.0 * t) * np.exp(-t / 0.035)
    out += 0.34 * ring
    # 2) 爆轰体：低频冲击 + 中频爆音 + 持续体（缺哪层听感分别是"空/闷/薄"）
    out += 0.10 * sweep_sine(n, 78.0, 32.0, tau_ms=460.0)
    out += 6.00 * burst(n, 0.004, decay_ms=520.0, rng=rng, band=(160, 2400), gain=1.0,
                        attack_ms=1.4)
    out += 2.40 * burst(n, 0.008, decay_ms=200.0, rng=rng, band=(900, 3200), gain=1.0,
                        attack_ms=0.8)
    body = ch.fft_filter(ch.circ_noise(n, rng, slope=1.2), ch.band_mask(n, 140, 1600, 0.4))
    body /= np.abs(body).max() + 1e-12
    out += 0.90 * body * np.exp(-np.maximum(t - 0.005, 0.0) / 0.45)
    # 3) 碎片/砂石回落
    out += 0.14 * crackle(n, 0.10, 26, 900.0, 55.0, rng, band=(700, 9000))
    # 4) 尾音
    out += 0.22 * ch.fft_filter(ch.circ_noise(n, rng, slope=2.2),
                                ch.band_mask(n, 25, 200, 0.3)) * np.exp(-t / 0.9)
    out += ch.noise_floor(n, rng, level_db=-45.0, color=0.85)
    return fade_edges(out, ms_in=0.3, ms_out=140.0)


# ==========================================================================
# SPEC —— 与 Java 侧 TankAudioSpec 逐项对应
# ==========================================================================

SPEC = {
    # key: (fn, kind, secs, q, bus params)
    "engine_idle": dict(fn=engine_idle, kind="loop", secs=6.0, q=6,
                        bus=dict(rms_db=-19.0, rt60=0.55, wet=0.18),
                        file="engine_idle.ogg", title="坦克发动机怠速"),
    "engine_rev": dict(fn=engine_rev, kind="loop", secs=6.0, q=7,
                       bus=dict(rms_db=-16.5, rt60=0.50, wet=0.16),
                       file="engine_rev.ogg", title="坦克发动机加速"),
    "track_roll": dict(fn=track_roll, kind="loop", secs=3.0, q=8,
                       bus=dict(rms_db=-17.0, rt60=0.40, wet=0.14),
                       file="track_roll.ogg", title="履带行驶"),
    "turret_slew": dict(fn=turret_slew, kind="loop", secs=3.0, q=8,
                        bus=dict(rms_db=-22.0, rt60=0.35, wet=0.12),
                        file="turret_slew.ogg", title="炮塔回转"),
    "engine_start": dict(fn=engine_start, kind="one", secs=2.6, q=7,
                         bus=dict(peak_db=-6.0, rt60=0.55, wet=0.16),
                         file="engine_start.ogg", title="坦克发动机启动"),
    "engine_stop": dict(fn=engine_stop, kind="one", secs=2.8, q=7,
                        bus=dict(peak_db=-7.0, rt60=0.55, wet=0.18),
                        file="engine_stop.ogg", title="坦克发动机关闭"),
    "brake_stop": dict(fn=brake_stop, kind="one", secs=1.5, q=8,
                       bus=dict(peak_db=-5.0, rt60=0.45, wet=0.14),
                       file="brake_stop.ogg", title="坦克刹车"),
    "cannon_fire": dict(fn=cannon_fire, kind="one", secs=2.8, q=6,
                        bus=dict(peak_db=-0.6, rt60=1.05, wet=0.26,
                                 sub_db=2.0, thr_db=-9.0, ratio=4.0,
                                 knee=0.55, ceiling=0.90, makeup_db=4.0),
                        file="cannon_fire.ogg", title="120mm 主炮开火"),
    "impact_explode": dict(fn=impact_explode, kind="one", secs=2.2, q=6,
                           bus=dict(peak_db=-1.2, rt60=0.85, wet=0.18,
                                    sub_db=2.0, thr_db=-10.0, ratio=3.2,
                                    knee=0.60, ceiling=0.92, makeup_db=3.0),
                           file="impact_explode.ogg", title="命中爆炸"),
}


# ==========================================================================
# 编码 / 度量 / 接缝判定
# ==========================================================================

def find_ffmpeg() -> str:
    import shutil
    exe = shutil.which("ffmpeg")
    if exe:
        return exe
    try:
        import imageio_ffmpeg
        return imageio_ffmpeg.get_ffmpeg_exe()
    except Exception as exc:
        raise RuntimeError("需要 ffmpeg（libvorbis）：pip install imageio-ffmpeg") from exc


def write_ogg(path: str, x: np.ndarray, quality: int) -> None:
    import subprocess
    import shutil
    ff = find_ffmpeg()
    os.makedirs(os.path.dirname(path), exist_ok=True)
    import tempfile
    import wave
    tmp = tempfile.mktemp(suffix=".wav")
    pcm = (np.clip(x, -1.0, 1.0) * 32767.0).astype("<i2")
    with wave.open(tmp, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm.tobytes())
    try:
        subprocess.run([ff, "-hide_banner", "-loglevel", "error", "-y",
                        "-i", tmp, "-c:a", "libvorbis", "-q:a", str(quality),
                        "-ar", str(SR), "-ac", "1", path], check=True)
    finally:
        if os.path.exists(tmp):
            os.remove(tmp)


def decode(path: str):
    """用 libsndfile 解码（granulepos 精确）；没有则回退 ffmpeg。"""
    if sf is not None:
        data, sr = sf.read(path, dtype="float64", always_2d=False)
        if sr != SR:
            raise RuntimeError(f"{path}: 采样率 {sr} != {SR}")
        return np.asarray(data, dtype=np.float64)
    import wave
    import tempfile
    import subprocess
    tmp = tempfile.mktemp(suffix=".wav")
    subprocess.run([find_ffmpeg(), "-hide_banner", "-loglevel", "error", "-y",
                    "-i", path, "-c:a", "pcm_s16le", "-ar", str(SR), "-ac", "1", tmp],
                   check=True)
    with wave.open(tmp, "rb") as w:
        raw = w.readframes(w.getnframes())
    os.remove(tmp)
    return np.frombuffer(raw, dtype="<i2").astype(np.float64) / 32768.0


def seam_verdict(x: np.ndarray, step: int = 512) -> dict:
    """循环接缝判据（连续型 / 事件型分支）—— 与 gen_jet_sfx.seam_verdict 同一套。"""
    if len(x) < step * 4:
        return dict(score=0.0, ok=True, mode="short")
    peak = float(np.abs(x).max()) + 1e-12
    n = len(x)
    lo, hi = int(n * 0.15), int(n * 0.85)
    idxs = list(range(step, lo, step)) + list(range(hi, n - step, step))
    errs = [abs(float(2.0 * x[i - 1] - x[i - 2] - x[i])) for i in idxs]
    if not errs:
        return dict(score=0.0, ok=True, mode="short")
    med = float(np.percentile(errs, 75)) + 1e-15
    if med < peak * 1e-3:
        tail = x[-int(SR * 0.003):]
        r = float(np.sqrt(np.mean(tail ** 2))) / peak
        return dict(score=round(r, 5), ok=bool(r < 0.02), mode="tail")
    seam = abs(float(2.0 * x[-1] - x[-2] - x[0]))
    return dict(score=round(seam / med, 2), ok=bool(seam / med < 3.0), mode="rel")


def band_levels(x: np.ndarray) -> dict:
    sp = np.abs(np.fft.rfft(x * np.hanning(len(x)))) ** 2
    f = np.fft.rfftfreq(len(x), 1.0 / SR)
    tot = sp.sum() + 1e-20

    def db(lo, hi):
        m = (f >= lo) & (f < hi)
        return round(10.0 * math.log10(sp[m].sum() / tot + 1e-20), 1)

    return {"0-200": db(0, 200), "200-1k": db(200, 1000),
            "1k-4k": db(1000, 4000), "4k+": db(4000, SR / 2)}


def metrics(x: np.ndarray, kind: str) -> dict:
    rms = float(np.sqrt(np.mean(x ** 2)))
    peak = float(np.abs(x).max())
    out = {
        "dur_s": round(len(x) / SR, 3),
        "peak_db": round(20 * math.log10(peak + 1e-12), 2),
        "rms_db": round(20 * math.log10(rms + 1e-12), 2),
        "crest_db": round(20 * math.log10(peak / (rms + 1e-12)), 2),
        **band_levels(x),
    }
    if kind == "loop":
        v = seam_verdict(x)
        out.update(seam_score=v["score"], seam_mode=v["mode"], seam_ok=v["ok"])
    return out


# ==========================================================================
# main
# ==========================================================================

def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", nargs="*", default=None)
    ap.add_argument("--report", action="store_true", help="只打印既有文件的度量")
    ap.add_argument("--seed", type=int, default=20261205)
    args = ap.parse_args()

    keys = args.only or list(SPEC)
    for k in keys:
        if k not in SPEC:
            print(f"未知音效 {k}；可选：{', '.join(SPEC)}", file=sys.stderr)
            return 2

    report = {}
    for key in keys:
        spec = SPEC[key]
        path = os.path.join(SOUND_DIR, spec["file"])
        if not args.report:
            import zlib
            n = int(SR * spec["secs"])
            rng = np.random.default_rng(args.seed + zlib.crc32(key.encode()) % 9973)
            raw = spec["fn"](n, rng)
            bus = spec["bus"]
            if spec["kind"] == "loop":
                y = wt_bus_loop(raw, bus["rms_db"], bus["rt60"], bus["wet"])
            else:
                y = wt_bus_shot(raw, bus["peak_db"], bus["rt60"], bus["wet"],
                                sub_db=bus.get("sub_db", 5.0),
                                thr_db=bus.get("thr_db", -13.0),
                                ratio=bus.get("ratio", 2.6),
                                knee=bus.get("knee", 0.72),
                                ceiling=bus.get("ceiling", 0.96),
                                makeup_db=bus.get("makeup_db", 0.0))
            # 循环件峰值也可能越界（RMS 归一化后），统一软限幅
            y = ch.soft_limit(y, ceiling=0.985, knee=0.80)
            if spec["kind"] != "loop":
                y = ch.normalize_peak(y, bus["peak_db"])
            write_ogg(path, y, spec["q"])

        back = decode(path)
        m = metrics(back, spec["kind"])
        m["size_kb"] = round(os.path.getsize(path) / 1024.0, 1)
        m["file"] = f"tank/{spec['file']}"
        m["kind"] = spec["kind"]
        report[key] = m
        flag = ""
        if spec["kind"] == "loop":
            flag = f"  seam {m['seam_score']}({m['seam_mode']})" + \
                   ("" if m["seam_ok"] else "  <== FAIL")
        print(f"[tank] {key:<15s} {m['file']:<26s} {m['size_kb']:6.1f}KB "
              f"{m['dur_s']:5.2f}s peak {m['peak_db']:6.2f} rms {m['rms_db']:6.2f} "
              f"crest {m['crest_db']:5.2f}{flag}")

    out = os.path.join(ROOT, "artifacts", "reports", "sfx", "tank_report.json")
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with open(out, "w", encoding="utf-8") as f:
        json.dump(report, f, ensure_ascii=False, indent=2)
    print(f"\n度量报告：{os.path.relpath(out, ROOT)}")

    bad = [k for k, m in report.items() if m["kind"] == "loop" and not m["seam_ok"]]
    return 1 if bad else 0


if __name__ == "__main__":
    raise SystemExit(main())
