#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""DCS 风格信号链：把"合成出来的音"处理成"座舱里录到的音"。

为什么需要这一层
----------------
纯振荡器 + 包络听起来"干净"，而真实座舱录音有四个无法回避的特征：

1. **永远是活的**：转速、燃烧、气流都在缓慢起伏。静态循环听起来像电风扇。
2. **永远是脏的**：麦克风、耳机、功放都会饱和，产生偶次/奇次谐波。
   干净的正弦在飞机上是不存在的。
3. **永远在空间里**：座舱是混响很短但早期反射密的小空间，声音有"壳感"。
4. **永远不静音**：风噪、液压、电子设备噪声构成一条底噪，安静时也在。

本模块只做这四件事，且**全部保持循环周期性**（供引擎/告警的 loop 使用）：

- 噪声一律在 `rfft` 域生成 → 天然以样本数 N 为周期；
- 混响用**循环卷积**（IR 补零到 N）→ 尾部绕回开头，正是循环需要的；
- 压缩的包络检测跑两遍（tile 后取后半），使边界处状态已收敛；
- 任何调制都用**整数周期 LFO**（频率取 k/T），不用随机游走。

⚠️ 与 gen_jet_sfx.py 里的同名工具是刻意的重复：两者互为上下层，
若本模块反向 import 会形成环。这里只保留本层需要的最小集合。
"""

from __future__ import annotations

import math

import numpy as np

SR = 44100


# --------------------------------------------------------------------------
# 频域原语（全部循环安全）
# --------------------------------------------------------------------------

def circ_noise(n: int, rng: np.random.Generator, slope: float = 0.0) -> np.ndarray:
    """周期性噪声。slope: 0 白 / 1 粉 / 2 布朗。"""
    bins = n // 2 + 1
    spec = rng.normal(size=bins) + 1j * rng.normal(size=bins)
    spec[0] = 0.0
    spec[-1] = spec[-1].real
    if slope:
        f = np.fft.rfftfreq(n, 1.0 / SR)
        gain = np.maximum(f, 1.0) ** (-slope / 2.0)
        gain[0] = 0.0
        spec *= gain
    x = np.fft.irfft(spec, n)
    return x / (np.abs(x).max() + 1e-12)


def _step(x: np.ndarray, width: float) -> np.ndarray:
    return 1.0 / (1.0 + np.exp(-np.clip(x / width, -60, 60)))


def band_mask(n: int, lo: float, hi: float, soft_oct: float = 0.30) -> np.ndarray:
    f = np.maximum(np.fft.rfftfreq(n, 1.0 / SR), 1e-6)
    return _step(np.log2(f / lo), soft_oct) * _step(np.log2(hi / f), soft_oct)


def peak_mask(n: int, fc: float, q_oct: float) -> np.ndarray:
    f = np.maximum(np.fft.rfftfreq(n, 1.0 / SR), 1e-6)
    return np.exp(-0.5 * (np.log2(f / fc) / q_oct) ** 2)


def fft_filter(x: np.ndarray, mask: np.ndarray) -> np.ndarray:
    return np.fft.irfft(np.fft.rfft(x) * mask, len(x))


def tilt(x: np.ndarray, fc: float, db_per_oct: float,
         sub_fc: float = 0.0, sub_db: float = 0.0) -> np.ndarray:
    """频谱倾斜：fc 以上按 db_per_oct 衰减，sub_fc 以下按 sub_db 提升。"""
    n = len(x)
    f = np.maximum(np.fft.rfftfreq(n, 1.0 / SR), 1e-6)
    g = np.ones_like(f)
    if db_per_oct:
        g *= np.where(f > fc, np.maximum(f / fc, 1.0) ** (db_per_oct / 6.0206), 1.0)
    if sub_db:
        g *= 1.0 + (10 ** (sub_db / 20.0) - 1.0) / (1.0 + (f / max(sub_fc, 1e-6)) ** 4)
    return np.fft.irfft(np.fft.rfft(x) * g, n)


# --------------------------------------------------------------------------
# 调制：只用整数周期 LFO（否则循环会漂）
# --------------------------------------------------------------------------

def lfo(n: int, freq: float, depth: float, phase: float = 0.0) -> np.ndarray:
    """1 − depth·(0.5+0.5cos) —— freq 必须是 1/T 的整数倍才能闭合。"""
    t = np.arange(n) / SR
    return 1.0 - depth * (0.5 + 0.5 * np.cos(2 * math.pi * freq * t + phase))


def drift(n: int, spec) -> np.ndarray:
    """多个慢 LFO 相乘：制造"转速在微微起伏"的错觉。

    spec: [(freq_hz, depth, phase), ...]。用三条互不整除的周期（如 0.375 / 0.875 / 1.625 Hz
    在 8 s 循环内分别是 3 / 7 / 13 个周期），叠加后重复感极低，却仍严格以 T 为周期。
    """
    out = np.ones(n)
    for freq, depth, phase in spec:
        out = out * lfo(n, freq, depth, phase)
    return out


def phase_mod(n: int, freq: float, pm_depth: float, pm_freq: float) -> np.ndarray:
    """相位调制过的正弦——等价于频率轻微抖动，但相位仍是时间的单值函数，周期不受影响。

    真实涡轮的啸叫频率永远在飘（±1~3%），固定频率听起来像信号发生器。
    """
    t = np.arange(n) / SR
    return np.sin(2 * math.pi * freq * t + pm_depth * np.sin(2 * math.pi * pm_freq * t))


# --------------------------------------------------------------------------
# 非线性：饱和与压缩
# --------------------------------------------------------------------------

def saturate(x: np.ndarray, drive: float = 2.0, bias: float = 0.0) -> np.ndarray:
    """非对称 tanh 饱和。

    bias ≠ 0 时产生**偶次谐波**（真实的"厚度"来源）；bias = 0 只有奇次谐波，
    听起来是"硬"，不是"暖"。机械与管机的声音都偏偶次。
    """
    y = np.tanh((x + bias) * drive) - math.tanh(bias * drive)
    peak = float(np.abs(y).max())
    return y / peak if peak > 1e-9 else y


def soft_limit(x: np.ndarray, ceiling: float = 0.95, knee: float = 0.65) -> np.ndarray:
    """拐点式软限幅：只压接近满刻度的部分，保留瞬态。"""
    a = np.abs(x)
    over = a > knee
    y = x.copy()
    if np.any(over):
        span = max(ceiling - knee, 1e-6)
        y[over] = np.sign(x[over]) * (
            knee + span * np.tanh((a[over] - knee) / span))
    return y


def _env_follow(x: np.ndarray, att_ms: float, rel_ms: float, decim: int = 16) -> np.ndarray:
    """包络跟随（降采样实现，够准且快）。

    循环安全：把信号拼两遍、只取后半 —— 边界处的包络状态已经完全收敛，
    否则循环点会因包络突变产生"呼吸"。
    """
    xx = np.concatenate([x, x])
    k = decim
    m = len(xx) // k
    a = np.abs(xx[:m * k]).reshape(m, k).max(axis=1)

    att = 1.0 - math.exp(-1000.0 / (att_ms * SR / k))
    rel = 1.0 - math.exp(-1000.0 / (rel_ms * SR / k))
    e = np.empty(m)
    prev = 0.0
    for i in range(m):
        v = a[i]
        prev += (v - prev) * (att if v > prev else rel)
        e[i] = prev
    e = e[m // 2:]
    idx = np.arange(len(x)) / k
    return np.interp(idx, np.arange(len(e)), e)


def compress(x: np.ndarray, thresh_db: float = -18.0, ratio: float = 3.0,
             att_ms: float = 8.0, rel_ms: float = 160.0,
             makeup_db: float = 0.0) -> np.ndarray:
    """前向压缩。存在的意义不是"变响"，而是把动态压平到像录音。

    峰值归一化只改峰值，RMS 仍然随内容跳；压缩后 RMS 稳定，听感才是"一直在响"。
    """
    env = _env_follow(x, att_ms, rel_ms) + 1e-9
    env_db = 20 * np.log10(env)
    over = np.maximum(env_db - thresh_db, 0.0)
    gain_db = -over * (1.0 - 1.0 / ratio) + makeup_db
    return x * (10 ** (gain_db / 20.0))


# --------------------------------------------------------------------------
# 空间：合成座舱脉冲响应 + 循环卷积
# --------------------------------------------------------------------------

def make_ir(rt60: float = 0.20, predelay_ms: float = 2.5,
            bright: float = 0.55, seed: int = 7) -> np.ndarray:
    """合成 IR：预延迟 + 几个离散早期反射 + 指数衰减扩散尾。

    座舱空间很小（1~2 m），所以 RT60 取 0.15~0.25 s；早期反射密而不散，
    听感是"壳"而不是"大厅"。
    """
    rng = np.random.default_rng(seed)
    n = int(SR * (rt60 * 1.5 + predelay_ms / 1000.0))
    ir = np.zeros(n)
    t = np.arange(n) / SR
    decay = np.exp(-6.9 * np.maximum(t - predelay_ms / 1000.0, 0.0) / rt60)
    tail = rng.normal(size=n) * decay
    # 高频衰减比低频快（空气与吸声材料）→ 尾音自然变暗
    tail = fft_filter(tail, band_mask(n, 120, 6000 * bright, 0.4))
    ir += tail
    # 离散早期反射：座舱内壁、仪表板、舱盖
    for delay_ms, gain in ((1.7, 0.55), (2.9, -0.42), (4.4, 0.30),
                           (6.1, -0.22), (8.3, 0.15)):
        i = int(SR * (predelay_ms + delay_ms) / 1000.0)
        if i < n:
            ir[i] += gain * (1.0 if delay_ms < 5 else -1.0)
    return ir / (np.abs(ir).max() + 1e-12)


def convolve_circ(x: np.ndarray, ir: np.ndarray) -> np.ndarray:
    """循环卷积：把 IR 补零到 len(x) 后频域相乘。

    尾部会绕回开头 —— 对循环音这正是需要的：一次循环的余响延续到下一次。
    """
    n = len(x)
    irp = np.zeros(n)
    m = min(len(ir), n)
    irp[:m] = ir[:m]
    return np.fft.irfft(np.fft.rfft(x) * np.fft.rfft(irp), n)


def room(x: np.ndarray, ir: np.ndarray, wet: float = 0.15) -> np.ndarray:
    dry = x / (np.abs(x).max() + 1e-12)
    wer = convolve_circ(dry, ir)
    wer /= np.abs(wer).max() + 1e-12
    y = (1.0 - wet) * dry + wet * wer
    return y / (np.abs(y).max() + 1e-12)


# --------------------------------------------------------------------------
# 底噪与设备声
# --------------------------------------------------------------------------

def noise_floor(n: int, rng: np.random.Generator, level_db: float = -44.0,
                color: float = 0.9) -> np.ndarray:
    """座舱底噪：风噪残压 + 电子嘶声。真实耳机里永远有它。"""
    x = circ_noise(n, rng, slope=color)
    x = fft_filter(x, band_mask(n, 60, 11000, 0.5))
    x /= np.abs(x).max() + 1e-12
    return x * (10 ** (level_db / 20.0))


def hum(n: int, base: float = 320.0, level_db: float = -46.0,
        drift_spec=((0.375, 0.15, 0.0),)) -> np.ndarray:
    """设备交流哼声：基频 + 2/3 次谐波，随 drift 轻微起伏。"""
    t = np.arange(n) / SR
    w = np.sin(2 * math.pi * base * t) + 0.45 * np.sin(4 * math.pi * base * t) \
        + 0.2 * np.sin(6 * math.pi * base * t)
    w *= drift(n, drift_spec)
    w /= np.abs(w).max() + 1e-12
    return w * (10 ** (level_db / 20.0))


def clock_click(n: int, at_s: float, gain: float = 0.5,
                rng: np.random.Generator | None = None) -> np.ndarray:
    """开关/继电器的机械嗒声：宽带瞬态 + 250 Hz 短促共振。"""
    buf = np.zeros(n)
    d = int(SR * 0.012)
    k = np.arange(d)
    r = (rng.normal(size=d) if rng is not None else np.random.default_rng(0).normal(size=d))
    c = r * np.exp(-k / (d / 6.0)) + 0.6 * np.sin(2 * math.pi * 250 * k / SR) \
        * np.exp(-k / (d / 4.0))
    c /= np.abs(c).max() + 1e-12
    s = int(SR * at_s)
    if s + d <= n:
        buf[s:s + d] += c * gain
    return buf


def normalize_peak(x: np.ndarray, db: float) -> np.ndarray:
    peak = float(np.abs(x).max())
    return x if peak < 1e-9 else x / peak * (10 ** (db / 20.0))


def metrics(x: np.ndarray) -> dict:
    """录音感相关的四个指标（离线判断风格是否到位）。"""
    rms = float(np.sqrt(np.mean(x ** 2)))
    peak = float(np.abs(x).max())
    n = int(SR * 0.05)
    env = np.array([np.sqrt((x[i:i + n] ** 2).mean()) for i in range(0, len(x) - n, n)])
    sp = np.abs(np.fft.rfft(x * np.hanning(len(x))))
    fax = np.fft.rfftfreq(len(x), 1.0 / SR)
    return {
        "peak_db": round(20 * math.log10(peak + 1e-12), 2),
        "rms_db": round(20 * math.log10(rms + 1e-12), 2),
        "crest_db": round(20 * math.log10(peak / (rms + 1e-12)), 2),
        "floor_db": round(20 * math.log10(float(np.percentile(env, 5)) + 1e-9), 2),
        "centroid_hz": int((sp * fax).sum() / (sp.sum() + 1e-12)),
    }


# --------------------------------------------------------------------------
# 战争雷霆风格的总线处理（"电影混音"而非"录音回放"）
# --------------------------------------------------------------------------
#
# 与 DCS 取向的差异（同一批素材，两个终点）：
#
#               DCS（录音回放）            战争雷霆（电影混音）
#   频谱        平直、低频自然             微笑曲线：低频 +6 dB、8 kHz +4 dB、800 Hz 微退
#   空间        RT60 0.2 s 座舱，湿声 13%   RT60 0.7~1.2 s 户外，湿声 22~26%，预延迟更长
#   动态        宽，峰值归一化             窄，**RMS 归一化**（响度优先，像预告片）
#   瞬态        保留原始斜率               总线压缩 + 软限幅，峰值密度更高
#
# 一句话：DCS 让玩家听清发生了什么，战争雷霆让玩家觉得"很猛"。

def normalize_rms(x: np.ndarray, db: float) -> np.ndarray:
    """按 RMS 归一化。

    峰值归一化会让"段落感"很强（安静段太安静），而战争雷霆的混音是把响度
    钉死在一个水平上 —— 引擎怠速与加力的 RMS 差距只有几 dB，靠音色而非音量区分。
    """
    rms = float(np.sqrt(np.mean(x ** 2)))
    return x if rms < 1e-9 else x * (10 ** (db / 20.0)) / rms


def smile_eq(x: np.ndarray, sub_db: float = 6.0, mid_db: float = -2.0,
             presence_db: float = 4.5) -> np.ndarray:
    """微笑曲线：低频抬、中频轻退、高频抬。

    这是"消费级/电影级"混音最典型的指纹。真实录音棚不会这么做，
    但游戏、预告片、影院全都这么做 —— 它让声音在小喇叭/耳机上也"有存在感"。
    """
    n = len(x)
    f = np.maximum(np.fft.rfftfreq(n, 1.0 / SR), 1e-6)

    # 低频：80 Hz 以下整体抬升
    low = 1.0 + (10 ** (sub_db / 20.0) - 1.0) / (1.0 + (f / 90.0) ** 4)
    # 中频：以 800 Hz 为中心、很宽的一个浅坑
    mid = 1.0 - (1.0 - 10 ** (mid_db / 20.0)) * np.exp(
        -0.5 * (np.log2(f / 800.0) / 1.1) ** 2)
    # 高频：3 kHz 以上抬 presence
    high = 1.0 + (10 ** (presence_db / 20.0) - 1.0) / (1.0 + (3200.0 / f) ** 3)

    return np.fft.irfft(np.fft.rfft(x) * (low * mid * high), n)


def make_ir_outdoor(rt60: float = 0.85, predelay_ms: float = 16.0,
                    bright: float = 0.9, seed: int = 21) -> np.ndarray:
    """户外 IR：长预延迟、稀疏早期反射、长而亮的尾。

    座舱 IR 的早期反射密（几毫秒内十几个），户外则稀疏且更晚（地面、机库、
    山体各来一次），尾音长且高频保留得多 —— 听感是"开阔"，不是"壳"。
    """
    rng = np.random.default_rng(seed)
    n = int(SR * (rt60 * 1.4 + predelay_ms / 1000.0))
    t = np.arange(n) / SR
    decay = np.exp(-6.9 * np.maximum(t - predelay_ms / 1000.0, 0.0) / rt60)
    tail = rng.normal(size=n) * decay
    tail = fft_filter(tail, band_mask(n, 90, 9000 * bright, 0.5))
    ir = tail
    for delay_ms, gain in ((28.0, 0.42), (63.0, -0.30), (112.0, 0.22),
                           (180.0, -0.14), (260.0, 0.09)):
        i = int(SR * (predelay_ms + delay_ms) / 1000.0)
        if i < n:
            ir[i] += gain
    return ir / (np.abs(ir).max() + 1e-12)


def bus_master(x: np.ndarray, thresh_db: float = -16.0, ratio: float = 3.0,
               ceiling: float = 0.96) -> np.ndarray:
    """总线：压缩 + 软限幅。目的不是变响，而是让峰值密集、听感"贴脸"。"""
    y = compress(x, thresh_db, ratio, 4.0, 90.0, makeup_db=2.0)
    y = y / (np.abs(y).max() + 1e-12)
    return soft_limit(y * 1.15, ceiling, 0.72)
