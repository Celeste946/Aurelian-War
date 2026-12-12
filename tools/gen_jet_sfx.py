#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""喷气机音效程序化合成器 —— 输出 Minecraft 可用的 44.1k / mono OGG Vorbis。

设计要点
--------
1. **循环件在频域构造，采样级闭合**
   Minecraft 的 sounds.json 没有 loop start/end 字段，循环只能靠波形首尾相接。
   这里所有循环音的噪声都由 `rfft` 域生成再 `irfft` 回时域 —— 结果天然以样本数
   N 为周期；所有正弦频率取 `k / T`（本文件 T 均为整数秒，即任意整数 Hz 都成立）；
   所有 AM/LFO 频率同样取整数 Hz。因此 `x[N-1]` 与 `x[0]` 的一阶差分与内部相邻
   差分同量级，不存在接缝爆音。**不要用「裁剪 + 淡入淡出」替代这个做法**：
   淡入淡出会让循环件周期性掉音量，听感是「呼吸」。

2. **音色随转速变化，不靠 getPitch() 硬拉**
   三个层（怠速 / 军推 / 加力）各自是完整音色，运行时按转速曲线交叉淡化。
   单层变调在高转速会变成花栗鼠音，原因是重采样同时改变音高与共振峰位置。

3. **响度预算**
   引擎循环峰值 -12 dBFS，座舱风噪 -18，告警 -6，武器 -3。告警必须比引擎高
   至少 6 dB，否则被引擎掩蔽 —— 这是掩蔽效应，不是「感觉小声就调大」。

用法
----
    python tools/gen_jet_sfx.py            # 生成全部
    python tools/gen_jet_sfx.py --only engine_idle
    python tools/gen_jet_sfx.py --report   # 只打印已生成文件的度量

依赖：numpy；编码依赖 ffmpeg（含 libvorbis）。
"""

from __future__ import annotations

import argparse
import json
import math
import os
import shutil

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)
import subprocess
import sys
import tempfile
import wave

import zlib

import numpy as np

import sfx_chain as ch

try:
    import soundfile as sf
except ImportError:  # 校验阶段的精确解码器
    sf = None

SR = 44100
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SOUND_DIR = os.path.join(
    ROOT, "src", "main", "resources", "assets",
    "chinas-heavy-duty-steel-vehicles", "sounds",
)

FFMPEG_CANDIDATES = [
    shutil.which("ffmpeg"),
    r"C:/Users/ASUS/.lunarclient/launcher-cache/Badlion Client/ffmpeg.exe",
    r"C:/ffmpeg/bin/ffmpeg.exe",
]


def find_ffmpeg() -> str:
    for c in FFMPEG_CANDIDATES:
        if c and os.path.isfile(c):
            return c
    sys.exit("找不到 ffmpeg（需要 libvorbis）。请安装或修改 FFMPEG_CANDIDATES。")


# --------------------------------------------------------------------------
# 基础信号工具（全部可周期化）
# --------------------------------------------------------------------------

def t_axis(n: int) -> np.ndarray:
    return np.arange(n, dtype=np.float64) / SR


def circular_noise(n: int, rng: np.random.Generator, slope: float = 0.0) -> np.ndarray:
    """频域白噪声。结果以 n 为周期 —— 这是循环件的基石。

    slope: 功率谱斜率，0=白噪声，1=粉噪声近似，2=布朗噪声近似。
    """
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


def _smooth_step(x: np.ndarray, width: float) -> np.ndarray:
    return 1.0 / (1.0 + np.exp(-np.clip(x / width, -60, 60)))


def band_mask(n: int, lo: float, hi: float, soft_oct: float = 0.30) -> np.ndarray:
    """平滑带通掩模（频域）。软边沿避免砖墙滤波的时域振铃。"""
    f = np.fft.rfftfreq(n, 1.0 / SR)
    f = np.maximum(f, 1e-6)
    lo_g = _smooth_step(np.log2(f / lo), soft_oct)
    hi_g = _smooth_step(np.log2(hi / f), soft_oct)
    return lo_g * hi_g


def peak_mask(n: int, fc: float, q_oct: float) -> np.ndarray:
    """对数频域上的高斯共振峰。"""
    f = np.maximum(np.fft.rfftfreq(n, 1.0 / SR), 1e-6)
    return np.exp(-0.5 * (np.log2(f / fc) / q_oct) ** 2)


def fft_filter(x: np.ndarray, mask: np.ndarray) -> np.ndarray:
    return np.fft.irfft(np.fft.rfft(x) * mask, len(x))


def harmonic_stack(n: int, f0: float, amps, rng=None, jitter=0.0) -> np.ndarray:
    """谐波堆叠。f0 必须是 1/T 的整数倍（T=n/SR），否则循环会漂。

    真实涡扇的 BPF 谐波不是严格整数倍（叶片通过频率有轻微失谐），
    jitter 用来模拟这一点；但失谐会让循环无法闭合，所以这里只抖动相位，
    不抖动频率 —— 相位抖动不会破坏周期性。
    """
    t = t_axis(n)
    x = np.zeros(n)
    for k, a in enumerate(amps, start=1):
        f = f0 * k
        if f >= SR / 2:
            break
        ph = 0.0 if (rng is None or jitter == 0.0) else rng.uniform(0, 2 * math.pi)
        x += a * np.sin(2 * math.pi * f * t + ph)
    return x


def am(n: int, fm: float, depth: float, phase: float = 0.0) -> np.ndarray:
    """幅度调制。fm 必须是整数 Hz（循环要求）。"""
    t = t_axis(n)
    return 1.0 - depth * (0.5 + 0.5 * np.cos(2 * math.pi * fm * t + phase))


def crackle(n: int, rng, count: int, decay_ms: float, gain: float) -> np.ndarray:
    """稀疏脉冲串（加力燃烧的爆裂声）。写入定长缓冲区、模 n 环绕 ⇒ 仍然周期。"""
    buf = np.zeros(n)
    dl = int(SR * decay_ms / 1000.0)
    k = np.arange(dl)
    burst = (rng.normal(size=dl)) * np.exp(-k / (dl / 4.0))
    burst /= np.abs(burst).max() + 1e-12
    for _ in range(count):
        pos = int(rng.integers(0, n))
        idx = (pos + k) % n
        np.add.at(buf, idx, burst * gain * rng.uniform(0.3, 1.0))
    return buf


def dc_block(x: np.ndarray) -> np.ndarray:
    """20 Hz 高通，去掉直流与次声累积。"""
    n = len(x)
    X = np.fft.rfft(x)
    f = np.maximum(np.fft.rfftfreq(n, 1.0 / SR), 1e-6)
    X *= _smooth_step(np.log2(f / 20.0), 0.25)
    return np.fft.irfft(X, n)


def soft_clip(x: np.ndarray, drive: float = 1.0) -> np.ndarray:
    return np.tanh(x * drive) / np.tanh(drive)


def tilt(x: np.ndarray, fc: float, db_per_oct: float, sub_fc: float = 0.0,
         sub_db: float = 0.0) -> np.ndarray:
    """频谱倾斜：fc 以上按 db_per_oct 衰减，sub_fc 以下按 sub_db 提升。

    为什么必须做：三层引擎在 6–10 kHz 的宽带能量若与中频齐平，听感是"嘶"，
    而真实涡扇的能量重心在 500 Hz 以下。频谱图上表现为高频段与中频同样亮 ——
    这是肉眼可查的判据，不必依赖试听。
    """
    n = len(x)
    f = np.maximum(np.fft.rfftfreq(n, 1.0 / SR), 1e-6)
    g = np.ones_like(f)
    if db_per_oct:
        ratio = np.maximum(f / fc, 1.0) ** (db_per_oct / 6.0206)
        g *= np.where(f > fc, ratio, 1.0)
    if sub_db:
        g *= 1.0 + (10 ** (sub_db / 20.0) - 1.0) / (
            1.0 + (f / max(sub_fc, 1e-6)) ** 4)
    return np.fft.irfft(np.fft.rfft(x) * g, n)


def normalize_peak(x: np.ndarray, db: float) -> np.ndarray:
    peak = np.abs(x).max()
    if peak < 1e-9:
        return x
    return x / peak * (10.0 ** (db / 20.0))


def fade_edges(x: np.ndarray, ms_in: float, ms_out: float) -> np.ndarray:
    n = len(x)
    a = min(int(SR * ms_in / 1000.0), n // 2)
    b = min(int(SR * ms_out / 1000.0), n // 2)
    if a:
        x[:a] *= np.linspace(0.0, 1.0, a) ** 1.5
    if b:
        x[-b:] *= np.linspace(1.0, 0.0, b) ** 1.5
    return x


def exp_env(n: int, attack_ms: float, tau_ms: float) -> np.ndarray:
    t = t_axis(n) * 1000.0
    a = np.clip(t / max(attack_ms, 1e-6), 0.0, 1.0)
    return a * np.exp(-np.maximum(t - attack_ms, 0.0) / tau_ms)


# --------------------------------------------------------------------------
# 音效定义
# --------------------------------------------------------------------------

def engine_idle(n: int, rng) -> np.ndarray:
    """怠速：燃烧轰鸣 + 风扇基频 + 压气机哨音 + 排气噪声 + 结构振动。

    DCS 味的关键不是"多加几个谐波"，而是：
      · 基频用**相位调制**（±0.45 rad）让音高持续微飘 —— 固定频率像信号发生器；
      · 啸叫音量由 0.375 Hz 的 drift 缓慢起伏（涡扇转速本来就在 hunting）；
      · 混音后过饱和 + 压缩 + 座舱 IR + 底噪，一步都不能省。
    """
    t = np.arange(n) / SR

    roar = ch.fft_filter(ch.circ_noise(n, rng, 1.9), ch.band_mask(n, 26, 120))
    roar /= np.abs(roar).max() + 1e-12
    roar *= ch.drift(n, [(0.375, 0.12, 0.0), (0.875, 0.07, 1.9)])

    ph = 2 * math.pi * 470 * t + 0.45 * np.sin(2 * math.pi * 0.875 * t)
    bpf = np.sin(ph) + 0.42 * np.sin(2 * ph) + 0.20 * np.sin(3 * ph) + 0.09 * np.sin(4 * ph)
    # 失谐孪生：两台发动机/两级风扇不可能同频，3 Hz 拍频是"机械感"的主要来源之一。
    # 473 与 470 都是整数 Hz ⇒ 8 s 内都是整数周期，循环仍然严格闭合。
    ph2 = 2 * math.pi * 473 * t + 0.45 * np.sin(2 * math.pi * 0.875 * t + 0.3)
    bpf += 0.45 * (np.sin(ph2) + 0.42 * np.sin(2 * ph2) + 0.20 * np.sin(3 * ph2))
    bpf *= ch.drift(n, [(1.625, 0.10, 0.4)])
    bpf /= np.abs(bpf).max() + 1e-12

    whine = ch.fft_filter(ch.circ_noise(n, rng), ch.peak_mask(n, 3050, 0.07))
    whine /= np.abs(whine).max() + 1e-12
    whine += 0.55 * ch.phase_mod(n, 3050, 0.9, 0.375)
    whine *= ch.drift(n, [(0.375, 0.28, 2.2)])

    air = ch.fft_filter(ch.circ_noise(n, rng, 0.6), ch.band_mask(n, 180, 9500))
    air = ch.tilt(air, 1500, -4.0)
    air /= np.abs(air).max() + 1e-12

    frame = ch.fft_filter(ch.circ_noise(n, rng, 1.2), ch.band_mask(n, 62, 190, 0.4))
    frame /= np.abs(frame).max() + 1e-12

    x = 1.00 * roar + 0.34 * bpf + 0.20 * whine + 0.34 * air + 0.30 * frame
    # 战争雷霆取向：饱和 → 微笑曲线 → 压缩 → 户外混响 → 总线
    x = ch.saturate(x, 1.60, 0.07)
    x = ch.smile_eq(x, 6.0, -2.0, 4.5)
    x = ch.compress(x, -14.0, 2.6, 12.0, 180.0)
    x = ch.room(x, ch.make_ir_outdoor(0.85, 16.0, 0.90), 0.24)
    x = x + ch.noise_floor(n, rng, -44.0) + ch.hum(n, 318.0, -48.0)
    x = ch.bus_master(x, -15.0, 3.0)
    return dc_block(x)


def engine_mil(n: int, rng) -> np.ndarray:
    """军用推力：基频上移、排气噪声占比提高、饱和加深。"""
    t = np.arange(n) / SR

    roar = ch.fft_filter(ch.circ_noise(n, rng, 1.7), ch.band_mask(n, 34, 155))
    roar /= np.abs(roar).max() + 1e-12
    roar *= ch.drift(n, [(0.375, 0.10, 1.1), (1.625, 0.06, 0.3)])

    ph = 2 * math.pi * 760 * t + 0.55 * np.sin(2 * math.pi * 0.875 * t + 0.7)
    bpf = np.sin(ph) + 0.55 * np.sin(2 * ph) + 0.32 * np.sin(3 * ph) \
        + 0.18 * np.sin(4 * ph) + 0.09 * np.sin(5 * ph)
    ph2 = 2 * math.pi * 764 * t + 0.55 * np.sin(2 * math.pi * 0.875 * t + 1.0)
    bpf += 0.45 * (np.sin(ph2) + 0.55 * np.sin(2 * ph2) + 0.32 * np.sin(3 * ph2))
    bpf *= ch.drift(n, [(2.75, 0.10, 1.4)])
    bpf /= np.abs(bpf).max() + 1e-12

    whine = ch.fft_filter(ch.circ_noise(n, rng), ch.peak_mask(n, 4250, 0.09))
    whine /= np.abs(whine).max() + 1e-12
    whine += 0.40 * ch.phase_mod(n, 4250, 1.3, 0.875)
    whine *= ch.drift(n, [(0.875, 0.30, 0.9)])

    air = ch.fft_filter(ch.circ_noise(n, rng, 0.45), ch.band_mask(n, 260, 10500))
    air = ch.tilt(air, 1400, -3.4)
    air /= np.abs(air).max() + 1e-12

    frame = ch.fft_filter(ch.circ_noise(n, rng, 1.1), ch.band_mask(n, 70, 210, 0.4))
    frame /= np.abs(frame).max() + 1e-12

    x = 0.95 * roar + 0.30 * bpf + 0.16 * whine + 0.50 * air + 0.28 * frame
    x = ch.saturate(x, 1.75, 0.09)
    x = ch.smile_eq(x, 6.0, -2.0, 5.0)
    x = ch.compress(x, -13.0, 2.8, 10.0, 160.0)
    x = ch.room(x, ch.make_ir_outdoor(0.95, 16.0, 0.92), 0.25)
    x = x + ch.noise_floor(n, rng, -43.0) + ch.hum(n, 318.0, -48.0)
    x = ch.bus_master(x, -14.5, 3.2)
    return dc_block(x)


def engine_ab(n: int, rng) -> np.ndarray:
    """加力：低频 roar 主导 + 爆裂声 + 深饱和（真实加力的"撕裂感"来自非线性）。"""
    t = np.arange(n) / SR

    # 22–240：加力的轰鸣不是一个窄带，从次低频一路盖到 200 Hz 以上
    roar = ch.fft_filter(ch.circ_noise(n, rng, 2.0), ch.band_mask(n, 22, 240, 0.45))
    roar /= np.abs(roar).max() + 1e-12
    roar *= ch.drift(n, [(0.375, 0.09, 0.5), (0.875, 0.05, 2.4)])

    # 200–900 的燃烧中频：缺了这一段，加力会变成"低频 + 嘶声"中间空一块
    mid = ch.fft_filter(ch.circ_noise(n, rng, 1.5), ch.band_mask(n, 200, 950, 0.45))
    mid /= np.abs(mid).max() + 1e-12
    mid *= ch.drift(n, [(0.375, 0.12, 1.7)])

    ph = 2 * math.pi * 1150 * t + 0.70 * np.sin(2 * math.pi * 1.625 * t)
    bpf = np.sin(ph) + 0.62 * np.sin(2 * ph) + 0.40 * np.sin(3 * ph) \
        + 0.24 * np.sin(4 * ph) + 0.14 * np.sin(5 * ph)
    ph2 = 2 * math.pi * 1156 * t + 0.70 * np.sin(2 * math.pi * 1.625 * t + 0.6)
    bpf += 0.40 * (np.sin(ph2) + 0.62 * np.sin(2 * ph2) + 0.40 * np.sin(3 * ph2))
    bpf *= ch.drift(n, [(2.75, 0.12, 0.8)])
    bpf /= np.abs(bpf).max() + 1e-12

    air = ch.fft_filter(ch.circ_noise(n, rng, 0.25), ch.band_mask(n, 400, 13000))
    air = ch.tilt(air, 1600, -3.0)
    air /= np.abs(air).max() + 1e-12

    pops = crackle(n, rng, count=30, decay_ms=16, gain=0.5)

    x = 1.35 * roar + 0.55 * mid + 0.40 * bpf + 0.38 * air + 0.38 * pops
    x = ch.saturate(x, 2.25, 0.12)
    x = ch.smile_eq(x, 7.0, -2.5, 5.5)
    x = ch.compress(x, -12.0, 3.0, 8.0, 140.0)
    x = ch.room(x, ch.make_ir_outdoor(1.10, 15.0, 0.95), 0.26)
    x = x + ch.noise_floor(n, rng, -42.0)
    x = ch.bus_master(x, -13.5, 3.5)
    return dc_block(x)


def cockpit_wind(n: int, rng) -> np.ndarray:
    """座舱风噪：带通噪声 + 极缓慢调制，背景层，必须可长期听。"""
    body = fft_filter(circular_noise(n, rng, slope=0.9), band_mask(n, 220, 2400, 0.5))
    body /= np.abs(body).max() + 1e-12
    body *= am(n, 1, 0.18)

    hiss = fft_filter(circular_noise(n, rng), band_mask(n, 2600, 9000, 0.6))
    hiss /= np.abs(hiss).max() + 1e-12
    hiss *= am(n, 2, 0.30)

    return dc_block(tilt(0.78 * body + 0.22 * hiss, 3500, -3.5))


def lock_tone(n: int, rng) -> np.ndarray:
    """锁定音：0.5 s 循环，方波脉冲。运行时靠 getPitch() 微调音高。"""
    t = t_axis(n)
    gate = (_smooth_step(np.sin(2 * math.pi * 2 * t), 0.02)
            ).astype(np.float64)
    gate = np.clip(gate * 1.4 - 0.2, 0.0, 1.0)

    base = np.sin(2 * math.pi * 880 * t)
    harm = 0.35 * np.sin(2 * math.pi * 1760 * t) + 0.15 * np.sin(2 * math.pi * 2640 * t)
    tone = (base + harm) * gate
    return dc_block(tone)


def stall_warn(n: int, rng) -> np.ndarray:
    """失速告警：0.6 s 循环，三连咔嗒 + 停顿，机械感来自共振脉冲。"""
    buf = np.zeros(n)
    click_len = int(SR * 0.030)
    k = np.arange(click_len)
    body = np.sin(2 * math.pi * 1200 * k / SR) * np.exp(-k / (click_len / 3.0))
    body += 0.6 * np.sin(2 * math.pi * 2400 * k / SR) * np.exp(-k / (click_len / 4.0))
    body /= np.abs(body).max() + 1e-12

    for i, pos_ms in enumerate([0, 150, 300]):
        pos = int(SR * pos_ms / 1000.0) % n
        idx = (pos + k) % n
        np.add.at(buf, idx, body * (1.0 - 0.15 * i))
    return dc_block(buf)


def rwr_launch(n: int, rng) -> np.ndarray:
    """RWR 发射告警：0.35 s，双脉冲高音，带上升音头。"""
    t = t_axis(n)
    out = np.zeros(n)
    for start_ms, dur_ms in ((0, 90), (150, 90)):
        s = int(SR * start_ms / 1000.0)
        d = int(SR * dur_ms / 1000.0)
        tt = np.arange(d) / SR
        f = 1180 + 240 * (tt / (d / SR))
        seg = np.sin(2 * math.pi * f * tt) + 0.4 * np.sin(2 * math.pi * 2 * f * tt)
        env = np.minimum(tt / 0.004, 1.0) * np.exp(-np.maximum(tt - 0.004, 0) / 0.05)
        out[s:s + d] += seg * env
    return dc_block(fade_edges(out, 1.0, 6.0))


def bomb_release(n: int, rng) -> np.ndarray:
    """投弹：挂架解锁的金属撞击 + 气流掠过的啸声 + 第二声回弹。"""
    t = t_axis(n)
    out = np.zeros(n)

    clunk_len = int(SR * 0.22)
    k = np.arange(clunk_len)
    clunk = (np.sin(2 * math.pi * 170 * k / SR) * np.exp(-k / (clunk_len / 5.0))
             + 0.7 * np.sin(2 * math.pi * 430 * k / SR) * np.exp(-k / (clunk_len / 8.0)))
    clunk += 0.5 * rng.normal(size=clunk_len) * np.exp(-k / (clunk_len / 12.0))
    clunk /= np.abs(clunk).max() + 1e-12

    out[:clunk_len] += clunk * 1.0
    s2 = int(SR * 0.42)
    out[s2:s2 + clunk_len // 2] += clunk[:clunk_len // 2] * 0.35

    noise = circular_noise(n, rng, slope=0.8)
    sweep = band_mask(n, 300, 2600, 0.5)
    whoosh = fft_filter(noise, sweep)
    whoosh /= np.abs(whoosh).max() + 1e-12
    env = np.clip((t - 0.05) / 0.10, 0, 1) * np.exp(-np.maximum(t - 0.15, 0) / 0.42)
    out += whoosh * env * 0.55

    return dc_block(fade_edges(out, 0.5, 40.0))


def blast_tail(n: int, rng) -> np.ndarray:
    """爆炸尾音：低频下滑 + 噪声衰减 + 稀疏碎石，2.5 s。"""
    t = t_axis(n)
    f0 = 78.0 * np.exp(-t / 0.55) + 26.0
    phase = 2 * math.pi * np.cumsum(f0) / SR
    sub = np.sin(phase) * np.exp(-t / 0.70)

    body = fft_filter(circular_noise(n, rng, slope=1.7), band_mask(n, 60, 900, 0.5))
    body /= np.abs(body).max() + 1e-12
    body *= np.exp(-t / 0.45)

    debris = crackle(n, rng, count=18, decay_ms=12, gain=0.5)
    debris_env = np.exp(-t / 1.2)
    debris *= debris_env

    x = 0.95 * sub + 0.55 * body + 0.22 * debris
    return dc_block(fade_edges(x, 1.0, 120.0))


# --------------------------------------------------------------------------
# 规格表
# --------------------------------------------------------------------------

SPEC = {
    "engine_idle": dict(kind="loop", secs=8.0, gain_db=-12.0, rms_db=-16.5, fn=engine_idle,
                        subtitle="喷气发动机怠速"),
    "engine_mil": dict(kind="loop", secs=8.0, gain_db=-12.0, rms_db=-16.0, fn=engine_mil,
                       subtitle="喷气发动机军用推力"),
    "engine_ab": dict(kind="loop", secs=8.0, gain_db=-12.0, rms_db=-15.5, fn=engine_ab,
                      subtitle="喷气发动机加力"),
    "cockpit_wind": dict(kind="loop", secs=3.0, gain_db=-18.0, fn=cockpit_wind,
                         subtitle="座舱风噪"),
    "stall_warn": dict(kind="loop", secs=0.6, gain_db=-6.0, fn=stall_warn, q=8,
                       subtitle="失速告警"),
    "bomb_release": dict(kind="one", secs=1.2, gain_db=-3.0, fn=bomb_release,
                         subtitle="炸弹投放"),
    "blast_tail": dict(kind="one", secs=2.5, gain_db=-3.0, fn=blast_tail,
                       subtitle="爆炸尾音"),
}

LAYOUT = {
    "engine_idle": "engine/jet_idle.ogg",
    "engine_mil": "engine/jet_mil.ogg",
    "engine_ab": "engine/jet_ab.ogg",
    "cockpit_wind": "cockpit/wind.ogg",
    "stall_warn": "warn/aircraft/stall.ogg",
    "bomb_release": "weapon/bomb_release.ogg",
    "blast_tail": "fx/blast_tail.ogg",
}


# --------------------------------------------------------------------------
# 生成与校验
# --------------------------------------------------------------------------

def write_wav(path: str, x: np.ndarray) -> None:
    pcm = np.clip(x, -1.0, 1.0)
    pcm = (pcm * 32767.0).astype("<i2")
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm.tobytes())


def encode(ffmpeg: str, wav_path: str, ogg_path: str, quality: int = 6) -> None:
    os.makedirs(os.path.dirname(ogg_path), exist_ok=True)
    cmd = [ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
           "-i", wav_path, "-c:a", "libvorbis", "-q:a", str(quality),
           "-ar", str(SR), "-ac", "1", ogg_path]
    subprocess.run(cmd, check=True)


def decode(ffmpeg: str, ogg_path: str, wav_path: str) -> np.ndarray:
    """校验用解码。

    ⚠️ 必须用 libsndfile（libvorbisfile）而不是 ffmpeg：ffmpeg 的 ogg 解复用
    会把最后一个 packet 的 padding 也吐出来（实测 4 s 文件多 112 个样本、
    0.35 s 文件多 1013 个样本），用它判接缝会构造出**假的失败**。
    libsndfile 与 Minecraft 实际用的 OpenAL/granulepos 路径一致，样本数精确。
    """
    if sf is not None:
        data, sr = sf.read(ogg_path, dtype="float64", always_2d=False)
        if sr != SR:
            raise RuntimeError(f"{ogg_path}: 采样率 {sr} != {SR}")
        return np.asarray(data, dtype=np.float64)

    subprocess.run([ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
                    "-i", ogg_path, "-c:a", "pcm_s16le",
                    "-ar", str(SR), "-ac", "1", wav_path], check=True)
    with wave.open(wav_path, "rb") as w:
        raw = w.readframes(w.getnframes())
    return np.frombuffer(raw, dtype="<i2").astype(np.float64) / 32768.0


def _hp_rms(seg: np.ndarray, k: int = 32) -> float:
    """粗略高通后的 RMS。爆音是宽带瞬态，会在高频留下能量。"""
    if len(seg) <= k:
        return 0.0
    smooth = np.convolve(seg, np.ones(k) / k, mode="valid")
    return float(np.sqrt(np.mean((seg[k - 1:] - smooth) ** 2)))


def seam_verdict(x: np.ndarray, step: int = 512) -> dict:
    """循环接缝的最终判据（分支处理两类信号，二者不可混用同一阈值）。

    用末尾两点线性外推「第 n 拍」，与首样本之差即真实不连续量。

    · **连续型**（引擎、颤音、风噪）：内部处处有能量，误差基准取内部同位置误差
      的**中位数**，比值 < 3 即通过。绝对值不可用于此类 —— 12 kHz 成分的固有
      外推误差就接近峰值 10%，会把正常判成断裂（实测 jet_ab 达 0.106）。
    · **门控型**（哔声、咔嗒）：循环点在设计中就落在静音里，"静音→起音"是**合法
      的 attack**，用外推判据必然误伤（lock_tone 因此被误判为 0.026 的失败）。
      此类改判「尾部 3 ms 的 RMS / 峰值 < 0.02」—— 证明循环点确实在静音中，
      即尾部没有被截断的余音。

    分支依据：内部误差 **75 分位** < 峰值的 0.1% 视为门控型（用中位数会被
    占空 50% 的循环误判，见 lock_tone）。
    """
    if len(x) < step * 4:
        return dict(score=0.0, ok=True, mode="short")
    peak = float(np.abs(x).max()) + 1e-12
    # 基准只取接缝**附近**（首尾各 15%）：颤音/调幅会让误差沿文件变化，用全文件
    # 统计会把"接缝恰好落在最陡处"这种合法波形误判成断裂（实测 lock_hold 由
    # 0.22 被高估到 2.88）。
    n = len(x)
    lo, hi = int(n * 0.15), int(n * 0.85)
    idxs = list(range(step, lo, step)) + list(range(hi, n - step, step))
    errs = [abs(float(2.0 * x[i - 1] - x[i - 2] - x[i])) for i in idxs]
    if not errs:
        return dict(score=0.0, ok=True, mode="short")
    # 基准取 75 分位而不是中位数：占空比约 50% 的循环（如 lock_tone 的门控在
    # 接缝处半开）中位数会被静音段拉到 0，误判成"门控型"。
    med = float(np.percentile(errs, 75)) + 1e-15

    if med < peak * 1e-3:
        tail = x[-int(SR * 0.003):]
        r = float(np.sqrt(np.mean(tail ** 2))) / peak
        return dict(score=round(r, 5), ok=bool(r < 0.02), mode="tail")
    seam = abs(float(2.0 * x[-1] - x[-2] - x[0]))
    return dict(score=round(seam / med, 2), ok=bool(seam / med < 3.0), mode="rel")


def seam_score(x: np.ndarray, step: int = 512) -> float:
    """循环接缝的**相对**判据（最终判据，取代绝对值）。

    绝对外推误差有频率依赖的底噪：信号含 12 kHz 成分时，单样本线性外推的固有
    误差本身就接近峰值的 10%，会把"正常"判成"断裂"（实测 jet_ab 达 0.106）。

    这里用同一批内部位置的同类误差做基准：接缝误差 ÷ 内部误差中位数。
    平稳信号该比值 ≈1；真实相位断裂会达到 5~50，与频谱亮度无关。
    """
    if len(x) < step * 4:
        return 1.0
    seam = abs(float(2.0 * x[-1] - x[-2] - x[0]))
    errs = []
    for i in range(step, len(x) - step, step):
        errs.append(abs(float(2.0 * x[i - 1] - x[i - 2] - x[i])))
    base = float(np.median(errs)) + 1e-12
    return seam / base


def seam_error(x: np.ndarray) -> float:
    """循环相位连续性判据（首选判据）。

    用末尾两点线性外推「第 n 拍」应当等于首样本；两者的差即真实的不连续量。
    归一化到峰值后 < 0.05 视为相位连续（真实爆音会达到 0.5~2.0）。

    为什么优于 click_ratio：click_ratio 用「接缝高通能量 ÷ 内部窗口最大能量」，
    对连续型循环（如 FM 颤音）基准恒等于自身，比值会稳定落在 0.8~1.0 而无法
    区分「正常陡斜率」与「相位断裂」。外推误差直接测相位，与信号形态无关。
    """
    if len(x) < 3:
        return 0.0
    pred = 2.0 * x[-1] - x[-2]
    peak = float(np.abs(x).max()) + 1e-12
    return abs(float(pred - x[0])) / peak


def click_ratio(x: np.ndarray, win: int = 64) -> float:
    """接缝爆音判据：把 x[-win:] 与 x[:win] 直接拼起来，测其高通能量，
    再与内部同长窗口的高通能量最大值比较。比值 < 1.5 视为无爆音。

    为什么不用「跨接缝差分 vs 内部差分 P99」：低频主导的信号相邻差分本来就
    极小，该判据的基准值不稳定（实测同一批文件在 0.006~1.03 间乱跳）。
    """
    if len(x) < win * 8:
        return 0.0
    seam = np.concatenate([x[-win:], x[:win]])
    seam_e = _hp_rms(seam)
    interior = []
    for start in range(0, len(x) - 2 * win, win):
        interior.append(_hp_rms(x[start:start + 2 * win]))
    # 基准取内部窗口的**最大值**而不是 P95：像 stall 这种「3 声咔嗒 + 长静音」
    # 的循环，绝大多数窗口是静音，P95 会塌到 0，把正常的点击起始判成爆音。
    # 语义上也只有「接缝处出现比内部任何瞬态都响的跳变」才算爆音。
    base = float(np.max(interior)) + 1e-12
    return seam_e / base


def metrics(x: np.ndarray, kind: str, expect_n: int, src: np.ndarray | None = None) -> dict:
    rms = float(np.sqrt(np.mean(x ** 2)))
    peak = float(np.abs(x).max())
    out = {
        "samples": int(len(x)),
        "expect_samples": int(expect_n),
        "length_ok": bool(len(x) == expect_n),
        "dur_s": round(len(x) / SR, 4),
        "peak_dbfs": round(20 * math.log10(peak + 1e-12), 2),
        "rms_dbfs": round(20 * math.log10(rms + 1e-12), 2),
        "dc": round(float(np.mean(x)), 6),
    }
    if kind == "loop":
        # 编码前：合成结果必须严格周期。判据同 click_ratio —— 接缝处不得出现
        # 比内部瞬态更响的跳变。（不要用 |x[0]-x[-1]| 的绝对值衡量：含高频的
        # 信号相邻差分本来就有 0.05 量级，绝对值小而"闭合"是伪证。）
        if src is not None:
            out["src_click"] = round(click_ratio(src), 3)
        if len(x) == expect_n:
            ratio = click_ratio(x)
            out["seam_err"] = round(seam_error(x), 4)
            v = seam_verdict(x)
            out["seam_score"] = v["score"]
            out["seam_mode"] = v["mode"]
            out["click_ratio"] = round(ratio, 3)
            out["seam_ok"] = bool(v["ok"])
    return out


def render_preview(rows: list, out_png: str) -> None:
    """为每个音效画「波形 + 频谱」。频谱上能直接看到 BPF 谐波列与宽带噪声带，
    是判断"像不像发动机"最快的凭据 —— 听感无法在无音频设备时验证。"""
    import warnings
    warnings.filterwarnings("ignore", category=RuntimeWarning)
    try:
        import matplotlib
        matplotlib.use("Agg")
        import matplotlib.pyplot as plt
    except ImportError:
        print("[preview] 缺少 matplotlib，跳过")
        return

    n = len(rows)
    fig, axes = plt.subplots(n, 2, figsize=(13, 1.55 * n), dpi=110,
                             gridspec_kw={"width_ratios": [1.15, 1]})
    fig.patch.set_facecolor("#15171a")
    for i, (key, x, kind) in enumerate(rows):
        ax_w, ax_s = axes[i]
        for ax in (ax_w, ax_s):
            ax.set_facecolor("#15171a")
            for s in ax.spines.values():
                s.set_color("#3a3f46")
            ax.tick_params(colors="#8b949e", labelsize=7)
            ax.grid(False)

        t = np.arange(len(x)) / SR
        ax_w.plot(t, x, color="#5DCAA5", linewidth=0.35)
        ax_w.set_xlim(0, t[-1] if len(t) > 1 else 1)
        ax_w.set_yticks([])
        ax_w.set_title(f"{key}  {'loop' if kind in ('loop', 'wail') else 'one-shot'}  "
                       f"{len(x) / SR:.2f}s", color="#c9d1d9", fontsize=8,
                       loc="left", pad=2)

        ax_s.specgram(x, NFFT=2048, Fs=SR, noverlap=1536, cmap="magma",
                      vmin=-110, vmax=-20)
        ax_s.set_ylim(0, 12000)
        ax_s.set_yticks([0, 2000, 4000, 8000, 12000])
        ax_s.set_ylabel("Hz", color="#8b949e", fontsize=7)
        ax_s.tick_params(axis="y", labelsize=6)

    fig.tight_layout(pad=0.4)
    fig.savefig(out_png, facecolor=fig.get_facecolor())
    plt.close(fig)
    print(f"[preview] {out_png}")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", default=None, help="只生成一个（SPEC 的键）")
    ap.add_argument("--report", action="store_true", help="只打印既有文件度量")
    ap.add_argument("--quality", type=int, default=6, help="Vorbis 质量（默认 6）")
    ap.add_argument("--seed", type=int, default=20261114)
    args = ap.parse_args()

    ffmpeg = find_ffmpeg()
    tmp = tempfile.mkdtemp(prefix="sfx_")
    report = {}
    preview_rows = []

    keys = [args.only] if args.only else list(SPEC)
    for key in keys:
        if key not in SPEC:
            sys.exit(f"未知音效：{key}；可选：{', '.join(SPEC)}")
        spec = SPEC[key]
        n = int(SR * spec["secs"])
        rng = np.random.default_rng(args.seed + zlib.crc32(key.encode("utf-8")) % 10000)

        x = spec["fn"](n, rng)
        # 战争雷霆取向按 RMS 归一化（响度优先）；其余仍按峰值以守住告警梯子
        if spec.get("rms_db") is not None:
            x = ch.normalize_rms(x, spec["rms_db"])
        else:
            x = normalize_peak(x, spec["gain_db"])

        wav_path = os.path.join(tmp, f"{key}.wav")
        ogg_path = os.path.join(SOUND_DIR, LAYOUT[key])
        write_wav(wav_path, x)
        encode(ffmpeg, wav_path, ogg_path, spec.get("q", args.quality))

        back = decode(ffmpeg, ogg_path, os.path.join(tmp, f"{key}_rt.wav"))
        report[key] = {
            "file": LAYOUT[key],
            "kind": spec["kind"],
            "size_kb": round(os.path.getsize(ogg_path) / 1024, 1),
            **metrics(back, spec["kind"], n, src=x),
        }
        r = report[key]
        flag = ""
        if spec["kind"] == "loop":
            flag = (f"  seam {r.get('seam_score', 'NA')}({r.get('seam_mode', '?')})"
                    + ("" if r.get("seam_ok") else "  <== FAIL"))
        if not r["length_ok"]:
            flag += "  <== LENGTH"
        print(f"[gen] {LAYOUT[key]:28s} {r['size_kb']:6.1f} KB "
              f"{r['dur_s']:.3f}s  peak {r['peak_dbfs']:6.2f} dBFS{flag}")
        preview_rows.append((key, back, spec["kind"]))

    shutil.rmtree(tmp, ignore_errors=True)
    out_json = artifact_path("reports", "sfx_report.json", subdir="sfx")
    with open(out_json, "w", encoding="utf-8") as f:
        json.dump(report, f, ensure_ascii=False, indent=2)
    print(f"\n度量报告：{out_json}")

    if not args.only:
        render_preview(preview_rows, artifact_path("previews", "sfx_preview.png", subdir="hud"))


if __name__ == "__main__":
    main()
