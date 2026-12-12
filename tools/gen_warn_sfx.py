#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""武器 / 雷达 / RWR 告警音生成器。

统一设计（"同族可辨、跨族不混"）
--------------------------------
所有告警由一张**梯子表**推导，不允许逐个手调参数：

    L0 解除   440 Hz  单次      —       2 谐波  -11 dBFS（软起音，刻意低于告警）
    L1 注意   660 Hz  1.60 s    1 脉冲  2 谐波  -7 dBFS
    L2 警告   880 Hz  0.80 s    2 脉冲  3 谐波  -6 dBFS
    L3 严重  1100 Hz  0.40 s    3 脉冲  4 谐波  -5 dBFS
    L4 危急  1320 Hz  0.20 s    4 脉冲  5 谐波  -4 dBFS

四个维度**同步**升级（音高 / 重复率 / 脉冲密度 / 响度），任何一维失效仍可靠
其余三维分辨等级 —— 这是"区分度"的工程定义，不是听感描述。

族签名（同一等级下区分是谁在报）：

    RWR 族   固定频率 + 方波门控       被动照射，频率不动
    雷达族   脉冲内上行滑音 8~10%      主动扫描，音头向上挑
    武器族   双音交替 f0 / 1.5f0       操作反馈，两音来回

**循环 / 单次的分界**（重要，别混）：
    循环 —— RWR 威胁状态（照射持续就一直在响）、武器导引头状态
    单次 —— 雷达事件提示（发现/跟踪/锁定是一瞬间的事，循环会变成噪音）
            以及解除、开机、发射、无效发射

循环件的周期闭合：脉冲在 [0, T) 内按固定偏移放置，每个脉冲自身包络起止为 0，
因此 x(t) = x(t+T) 恒成立。不要在末尾加淡出 —— 那会让循环周期性掉音量（"呼吸"）。

语音只在**需要立即改变操作**的状态出现（L3 及以上、以及本机武器动作）：
    MISSILE  被导弹攻击 / LOCKED 已被锁定 / LOCK 本机锁定成功
L0–L2 一律纯音：低威胁加语音会变成噪音污染，反而压低高等级语音的辨识度。

用法
----
    python tools/gen_warn_sfx.py
    python tools/gen_warn_sfx.py --only rwr_lock
    python tools/gen_warn_sfx.py --no-voice      # 跳过网络 TTS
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

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import gen_jet_sfx as core  # 复用已验证的 DSP 原语与编解码
import sfx_chain as ch      # DCS 风格信号链（饱和/压缩/座舱 IR/底噪）

SR = core.SR
SOUND_DIR = core.SOUND_DIR

# --------------------------------------------------------------------------
# 梯子表
# --------------------------------------------------------------------------

LADDER = {
    0: dict(base=440.0, period=0.0, pulses=0, harm=2, noise=0.00, drive=1.00, peak=-9.0),
    1: dict(base=660.0, period=1.60, pulses=1, harm=2, noise=0.00, drive=1.00, peak=-7.0),
    2: dict(base=880.0, period=0.80, pulses=2, harm=3, noise=0.06, drive=1.10, peak=-6.0),
    3: dict(base=1100.0, period=0.40, pulses=3, harm=4, noise=0.14, drive=1.30, peak=-5.0),
    4: dict(base=1320.0, period=0.20, pulses=4, harm=5, noise=0.26, drive=1.70, peak=-4.0),
}


def burst(n: int, offset: float, dur: float, f0: float, harm: int,
          sweep: float = 0.0, noise: float = 0.0, rng=None, drive: float = 1.0) -> np.ndarray:
    """在长度 n 的周期缓冲内放一个音脉冲（越界部分环绕，保证仍是单周期）。

    sweep: 脉冲内部的上行滑音比例（雷达族签名），0.08 表示末尾比音头高 8%。
    """
    buf = np.zeros(n)
    d = int(SR * dur)
    if d <= 0:
        return buf
    t = np.arange(d) / SR
    inst = f0 * (1.0 + sweep * t / dur) if sweep else np.full(d, f0)
    ph = 2 * math.pi * np.cumsum(inst) / SR

    w = np.sin(ph)
    for k in range(2, harm + 1):
        w += (1.0 / k) * np.sin(k * ph)

    if noise and rng is not None:
        nz = core.circular_noise(d, rng)
        nz = core.fft_filter(nz, core.band_mask(d, f0 * 0.8, min(f0 * 6, 12000), 0.4))
        nz /= np.abs(nz).max() + 1e-12
        w += noise * nz

    atk = max(1, int(SR * 0.004))
    rel = max(1, int(SR * 0.012))
    env = np.ones(d)
    env[:atk] = np.linspace(0, 1, atk) ** 1.2
    env[-rel:] *= np.linspace(1, 0, rel) ** 0.8
    env *= np.exp(-np.maximum(t - 0.004, 0) / max(dur * 0.45, 1e-3))

    w *= env
    w /= np.abs(w).max() + 1e-12
    w = core.soft_clip(w, drive)

    s = int(SR * offset) % n
    idx = (s + np.arange(d)) % n
    np.add.at(buf, idx, w)
    return buf


def make_loop(level: int, signature: str, rng, dur_override: float | None = None):
    """一个循环告警。signature ∈ {rwr, wpn}。"""
    spec = LADDER[level]
    T = dur_override or spec["period"]
    n = int(SR * T)

    f0 = spec["base"]
    harm = spec["harm"]
    noise = spec["noise"]
    drive = spec["drive"]
    buf = np.zeros(n)

    if signature == "wpn":
        # 双音交替：A 音长、B 音短，形成 "dah-dit" 节奏
        if level >= 3:
            pat = [(0.00, 0.075, f0), (0.22 * T, 0.045, f0 * 1.5),
                   (0.44 * T, 0.075, f0), (0.66 * T, 0.045, f0 * 1.5)]
        else:
            pat = [(0.00, 0.110, f0), (0.34 * T, 0.055, f0 * 1.5)]
        for off, d, f in pat:
            buf += burst(n, off, d, f, harm, 0.0, noise, rng, drive)
    else:
        pulses = spec["pulses"]
        step = T / max(pulses, 1)
        pdur = min(step * 0.55, 0.16)
        for i in range(pulses):
            buf += burst(n, i * step, pdur, f0, harm, 0.0, noise, rng, drive)

    return core.normalize_peak(core.dc_block(buf), spec["peak"])


def make_wail(rng, T: float = 0.50, fc: float = 1166.0, dev: float = 154.0,
              fm: float = 4.0):
    """L4 危急：连续双音颤音（"woo-woo"），不是"更快的哔"。

    为什么必须换类别：脉冲串超过约 10 次/秒就会被听觉融合成嗡鸣 —— L4 若继续
    按梯子加速到 20 pps，听起来反而像稳定噪声，紧急感不如 L3 的三连哔。
    因此 L4 在**时间维度饱和**，改由"连续颤音"这一新形态表达最高等级：
    频率在 fc±dev 之间以 fm 摆动，无门控（持续发声），叠加噪声层。

    周期闭合：T=0.5 时 ∫f dt = fc·T（正弦项整周期积分为 0）= 583 个整周期，
    故 φ(T) 是 2π 的整数倍，波形严格以 T 为周期。
    """
    n = int(SR * T)
    t = np.arange(n) / SR
    inst = fc + dev * np.sin(2 * math.pi * fm * t)
    # 相位起点归零 ⇒ 所有谐波在首样本处为 0，播放起点不产生阶跃。
    # 整体减一个常数不改变 φ(n)−φ(0)，周期性不受影响。
    ph = 2 * math.pi * (np.cumsum(inst) - inst[0]) / SR

    w = np.sin(ph) + 0.30 * np.sin(2 * ph) + 0.14 * np.sin(3 * ph)
    w *= 1.0 - 0.12 * (0.5 + 0.5 * np.cos(2 * math.pi * fm * t))

    nz = core.circular_noise(n, rng)
    nz = core.fft_filter(nz, core.band_mask(n, 600, 9000, 0.45))
    nz /= np.abs(nz).max() + 1e-12
    w += 0.20 * nz

    w = core.soft_clip(w / (np.abs(w).max() + 1e-12), LADDER[4]["drive"])
    return core.normalize_peak(core.dc_block(w), LADDER[4]["peak"])


def make_rwr_lock_dcs(rng, T: float = 0.40, f0: float = 1100.0, pulses: int = 3):
    """RWR 锁定（DCS 风格）：带通方波 + 重饱和 + 脉冲失谐 + 耳机底噪。

    与"干净三连哔"的区别全在信号链上：
      · 波形取**限带方波**而不是正弦 —— 真实 RWR 驱动的是耳机/扬声器，
        谐波丰富、听起来有攻击性；
      · 三个脉冲的频率各自差 1~2% —— 振荡器不会三次一模一样；
      · 每个脉冲前 2.5 ms 的宽带瞬态是继电器/耳机的 click；
      · 输出**永远有 −40 dBFS 的底噪**，两拍之间不是数字静音。
    """
    n = int(SR * T)
    buf = np.zeros(n)
    step = T / pulses
    pdur = min(step * 0.50, 0.14)
    d = int(SR * pdur)
    t = np.arange(d) / SR

    for i in range(pulses):
        fi = f0 * (1.0 + (0.018 if i % 2 else -0.012))
        w = np.sign(np.sin(2 * math.pi * fi * t + 0.25 * np.sin(2 * math.pi * 40.0 * t)))
        # 战争雷霆取向：通带更宽更高（500–6500），方波的高次谐波全部保留
        w = ch.fft_filter(w, ch.band_mask(d, 500, 6500, 0.22))
        w += 0.45 * ch.circ_noise(d, rng) * np.exp(-t / 0.0025)
        env = np.minimum(t / 0.002, 1.0) * np.exp(-np.maximum(t - 0.002, 0) / 0.09)
        env[-int(SR * 0.008):] *= np.linspace(1, 0, int(SR * 0.008))
        w *= env
        w /= np.abs(w).max() + 1e-12
        s0 = int(SR * (i * step))
        np.add.at(buf, (s0 + np.arange(d)) % n, w)

    x = ch.saturate(buf, 3.4, 0.05)
    x = ch.smile_eq(x, 4.0, -1.5, 6.0)
    x = ch.compress(x, -11.0, 2.2, 3.0, 70.0)
    x = ch.bus_master(x, -12.0, 2.8)
    x += ch.noise_floor(n, rng, -44.0, 0.6)
    # 峰值对齐 L3（-5 dBFS）：方波在同峰值下 RMS 比正弦高约 2.5 dB，
    # 因此听感会明显比同级的正弦哔更"响"——这正是要的效果，但峰值必须守梯子。
    return core.normalize_peak(core.dc_block(x), LADDER[3]["peak"])


def make_lock_confirm(rng, dur: float = 0.45):
    """本机火控锁定确认（一次性）。

    真实逻辑：锁定瞬间不是"再响一声哔"，而是**从搜索音过渡到一个稳定音**——
    飞行员靠"音调是否稳住"判断锁是否还在。因此本音由两段构成：
      0~0.15s  900→1300 Hz 上行扫入（表示捕获）
      0.15~0.45s 1300 Hz 稳定音 + 6 Hz 颤音（与 radar_lock_hold 完全同参数）
    尾部参数与 hold 一致，接上循环时听不出接缝。
    """
    n = int(SR * dur)
    t = np.arange(n) / SR
    split = 0.15

    f = np.where(t < split,
                 900.0 + (1300.0 - 900.0) * (t / split),
                 1300.0 + 22.0 * np.sin(2 * math.pi * 6.0 * (t - split)))
    ph = 2 * math.pi * np.cumsum(f) / SR

    w = np.sin(ph) + 0.34 * np.sin(2 * ph) + 0.16 * np.sin(3 * ph)

    atk = int(SR * 0.006)
    rel = int(SR * 0.030)
    env = np.ones(n)
    env[:atk] = np.linspace(0, 1, atk) ** 0.9
    env[-rel:] *= np.linspace(1, 0, rel) ** 0.9

    w *= env
    x = w / (np.abs(w).max() + 1e-12)
    x = ch.saturate(x, 1.55, 0.05)
    x = ch.room(x, ch.make_ir(0.16, 1.5, 0.62), 0.10)
    # 扳开关/按压扳机的机械声：真实座舱里锁定一定伴随这个，而不是凭空响起
    x = x + ch.clock_click(n, 0.0, 0.30, rng)
    # 战争雷霆的锁定音有一个"砸下来"的次低频冲击：真实座舱没有，
    # 但它是这类混音最有效的"分量感"来源（影院 sub drop 的同款手法）。
    thump_t = np.arange(n) / SR
    x += 0.55 * np.sin(2 * math.pi * 46.0 * thump_t) * np.exp(-thump_t / 0.085)
    x = ch.smile_eq(x, 6.0, -2.0, 5.0)
    x = ch.bus_master(x, -13.0, 3.0)
    return core.normalize_peak(core.dc_block(x), -4.0)


def make_lock_hold(rng, T: float = 0.60):
    """锁定保持（循环）：稳定的 1300 Hz 颤音。

    "音调稳住"= 锁还在；一旦目标脱离跟踪门，这个音就停 —— 所以它必须是
    低信息量、可长期听的音，不能有节奏脉冲（那会被误读为新的告警）。

    周期闭合：T=0.6 时 1300×0.6=780 整周期；颤音 6 Hz×0.6=3.6 周期 —— 非整数，
    因此改用 5 Hz（3 周期）与 5/3 Hz 的慢幅调（1 周期），二者都整除 T。
    """
    n = int(SR * T)
    t = np.arange(n) / SR
    inst = 1300.0 + 22.0 * np.sin(2 * math.pi * 5.0 * t)
    # 同上：首样本落在零交叉，避免 SoundInstance 起播时的阶跃噪声
    ph = 2 * math.pi * (np.cumsum(inst) - inst[0]) / SR

    w = np.sin(ph) + 0.30 * np.sin(2 * ph) + 0.14 * np.sin(3 * ph)
    w *= 1.0 - 0.10 * (0.5 + 0.5 * np.cos(2 * math.pi * (5.0 / 3.0) * t))

    nz = core.circular_noise(n, rng)
    nz = core.fft_filter(nz, core.band_mask(n, 1800, 7000, 0.45))
    nz /= np.abs(nz).max() + 1e-12
    w += 0.04 * nz

    w = core.soft_clip(w / (np.abs(w).max() + 1e-12), 1.15)
    return core.normalize_peak(core.dc_block(w), -5.0)


def make_clear_soft(rng):
    """威胁解除（一次性）：下行双音，慢起慢落。

    与告警的**根本区别**在包络，不在音高：告警用 4~10 ms 硬起音（抓注意力），
    解除用 30 ms 软起音 + 长衰减（不抢占注意力）。峰值也刻意低 4 dB ——
    降级提示若和告警一样响，玩家会继续紧张，等于没解除。
    """
    n = int(SR * 0.90)
    buf = np.zeros(n)
    # tau 控制衰减速度：第二段不能是"平的电平"，否则听感是持续音而非"解除"。
    # 指数衰减到 0.45 s 时约 37%，配合末尾 90 ms 收尾才像"渐息"而不是"断掉"。
    for off, f, dur, g, tau in ((0.00, 950.0, 0.20, 0.85, 0.30),
                                (0.17, 700.0, 0.55, 1.00, 0.45)):
        d = int(SR * dur)
        t = np.arange(d) / SR
        w = np.sin(2 * math.pi * f * t) + 0.22 * np.sin(4 * math.pi * f * t)
        atk = int(SR * 0.030)
        rel = int(SR * 0.090)
        env = np.ones(d)
        env[:atk] = np.linspace(0, 1, atk) ** 1.6
        env *= np.exp(-np.maximum(t - 0.030, 0.0) / tau)
        env[-rel:] *= np.linspace(1, 0, rel) ** 1.4
        w *= env
        w /= np.abs(w).max() + 1e-12
        s = int(SR * off)
        buf[s:s + d] += w * g
    return core.normalize_peak(core.dc_block(core.fade_edges(buf, 3.0, 60.0)), -11.0)


def make_radar_on(rng):
    """开机扫掠：220→660 Hz 上行，带轻微噪声，1.0 s。"""
    n = int(SR * 1.0)
    t = np.arange(n) / SR
    f = 220 * np.exp(t * math.log(3.0))
    ph = 2 * math.pi * np.cumsum(f) / SR
    w = np.sin(ph) + 0.35 * np.sin(2 * ph) + 0.15 * np.sin(3 * ph)
    env = np.clip(t / 0.05, 0, 1) * np.exp(-np.maximum(t - 0.05, 0) / 0.35)
    nz = core.fft_filter(core.circular_noise(n, rng), core.band_mask(n, 400, 6000, 0.4))
    nz /= np.abs(nz).max() + 1e-12
    x = (w * env) / (np.abs(w * env).max() + 1e-12) + 0.12 * nz * env
    return core.normalize_peak(core.dc_block(core.fade_edges(x, 3.0, 60.0)), -9.0)


def make_ping(level: int, rng):
    """雷达事件提示（单次）：1 单哔 / 2 双哔 / 3 三连上行 + 实心尾。"""
    spec = LADDER[level]
    if level == 3:
        n = int(SR * 0.75)
        buf = np.zeros(n)
        for i, f in enumerate((spec["base"] * 0.90, spec["base"], spec["base"] * 1.12)):
            buf += burst(n, i * 0.10, 0.070, f, spec["harm"], 0.06, spec["noise"], rng, spec["drive"])
        buf += burst(n, 0.34, 0.34, spec["base"] * 1.18, spec["harm"], 0.02,
                     spec["noise"], rng, spec["drive"]) * 0.9
    else:
        n = int(SR * (0.30 if level == 1 else 0.46))
        buf = np.zeros(n)
        for i in range(1 if level == 1 else 2):
            buf += burst(n, i * 0.14, 0.085, spec["base"], spec["harm"],
                         0.10, spec["noise"], rng, spec["drive"])
    return core.normalize_peak(core.dc_block(buf), spec["peak"])


def make_dry(rng):
    """无效发射：两声低沉闷响，无音调感，像空仓碰撞。"""
    n = int(SR * 0.42)
    buf = np.zeros(n)
    for off, g in ((0.0, 0.9), (0.13, 0.55)):
        d = int(SR * 0.11)
        k = np.arange(d)
        thud = (np.sin(2 * math.pi * 150 * k / SR) * np.exp(-k / (d / 4.0))
                + 0.5 * np.sin(2 * math.pi * 233 * k / SR) * np.exp(-k / (d / 6.0)))
        thud += 0.35 * rng.normal(size=d) * np.exp(-k / (d / 9.0))
        thud /= np.abs(thud).max() + 1e-12
        s = int(SR * off)
        buf[s:s + d] += thud * g
    return core.normalize_peak(core.dc_block(core.fade_edges(buf, 1.0, 40.0)), -7.0)


def make_release(rng):
    """导弹发射：解锁撞击 + 推力建立 + 低频尾，0.9 s。"""
    n = int(SR * 0.9)
    t = np.arange(n) / SR
    buf = np.zeros(n)

    d = int(SR * 0.16)
    k = np.arange(d)
    clunk = (np.sin(2 * math.pi * 210 * k / SR) * np.exp(-k / (d / 4.0))
             + 0.6 * rng.normal(size=d) * np.exp(-k / (d / 10.0)))
    clunk /= np.abs(clunk).max() + 1e-12
    buf[:d] += clunk

    body = core.fft_filter(core.circular_noise(n, rng, slope=0.5),
                           core.band_mask(n, 300, 7000, 0.45))
    body /= np.abs(body).max() + 1e-12
    env = np.clip((t - 0.04) / 0.08, 0, 1) * np.exp(-np.maximum(t - 0.12, 0) / 0.30)
    buf += body * env * 1.05

    buf += 0.30 * np.sin(2 * math.pi * 78 * t) * np.exp(-np.maximum(t - 0.10, 0) / 0.18)

    x = core.soft_clip(buf, 1.2)
    return core.normalize_peak(core.dc_block(core.fade_edges(x, 1.0, 70.0)), -4.0)


# --------------------------------------------------------------------------
# 语音（edge-tts 神经语音，离线烘焙进仓库，运行时不依赖网络）
# --------------------------------------------------------------------------

VOICES = {
    # level 与所伴随的告警同级：missile=L4，另两条陪 L3 状态
    "call_missile": dict(text="Missile", rate="+22%", pitch="+18Hz", peak=-5.0, level=4),
    "call_locked": dict(text="Locked", rate="+18%", pitch="+16Hz", peak=-5.0, level=3),
    "call_lock": dict(text="Lock", rate="+25%", pitch="+16Hz", peak=-5.0, level=3),
}


def trim_silence(x: np.ndarray, thresh_db: float = -42.0) -> np.ndarray:
    thr = 10 ** (thresh_db / 20.0)
    idx = np.where(np.abs(x) > thr)[0]
    if len(idx) == 0:
        return x
    a = max(0, idx[0] - int(SR * 0.006))
    b = min(len(x), idx[-1] + int(SR * 0.020))
    return x[a:b]


def tts_wav(text: str, rate: str, pitch: str, out_wav: str, ffmpeg: str) -> None:
    """合成 → 解码 → 裁静音 → 座舱扬声器音色 → 写 wav。"""
    tmp = tempfile.mkdtemp(prefix="tts_")
    try:
        mp3 = os.path.join(tmp, "v.mp3")
        subprocess.run(
            [sys.executable, "-m", "edge_tts", "--voice", "en-US-AriaNeural",
             f"--rate={rate}", f"--pitch={pitch}", "--text", text, "--write-media", mp3],
            check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)

        raw = os.path.join(tmp, "v.wav")
        subprocess.run([ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", mp3,
                        "-c:a", "pcm_s16le", "-ar", str(SR), "-ac", "1", raw], check=True)
        with wave.open(raw, "rb") as w:
            x = np.frombuffer(w.readframes(w.getnframes()), dtype="<i2").astype(np.float64) / 32768.0
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    x = trim_silence(x)
    n = len(x)
    # 座舱扬声器：去掉 190 Hz 以下的浑浊与 6.5 kHz 以上的齿音，再加一点饱和
    x = core.fft_filter(x, core.band_mask(n, 190, 6500, 0.35))
    x = core.soft_clip(x / (np.abs(x).max() + 1e-12) * 1.25, 1.0)
    x = core.fade_edges(x, 4.0, 25.0)
    core.write_wav(out_wav, core.normalize_peak(x, -6.0))


# --------------------------------------------------------------------------
# 规格表
# --------------------------------------------------------------------------

SPEC: dict[str, dict] = {}


def _reg(key, kind, level, path, sig, note, dur=None):
    SPEC[key] = dict(kind=kind, level=level, path=path, sig=sig, note=note, dur=dur)


# RWR：持续威胁 → 循环
_reg("rwr_search", "loop", 1, "warn/rwr/rwr_search.ogg", "rwr", "敌方雷达扫描照射本机")
_reg("rwr_track", "loop", 2, "warn/rwr/rwr_track.ogg", "rwr", "被单目标跟踪 STT")
_reg("rwr_lock", "rwr_lock_dcs", 3, "warn/rwr/rwr_lock.ogg", None,
     "已被锁定 · 限带方波 + 重饱和 + 耳机底噪")
_reg("rwr_launch", "wail", 4, "warn/rwr/rwr_launch.ogg", None, "检测到导弹发射")
_reg("rwr_clear", "clear_soft", 0, "warn/rwr/rwr_clear.ogg", None,
     "威胁解除 · 照射中断满 CLEAR_DWELL 后播一次")

# 雷达：事件提示 → 单次
_reg("radar_on", "on", 0, "warn/radar/radar_on.ogg", None, "本机雷达开机")
_reg("radar_contact", "ping", 1, "warn/radar/radar_contact.ogg", None, "发现新目标")
_reg("radar_track", "ping", 2, "warn/radar/radar_track.ogg", None, "进入跟踪")
_reg("radar_lock", "lock_confirm", 3, "warn/radar/radar_lock.ogg", None,
     "本机火控锁定确认 · 视线锥内持续 1 s 达成")
_reg("radar_lock_hold", "lock_hold", 3, "warn/radar/radar_lock_hold.ogg", None,
     "锁定保持 · 循环，脱离跟踪门即停")

# 武器：导引头状态循环 + 动作单次
_reg("wpn_seek", "loop", 1, "warn/wpn/wpn_seek.ogg", "wpn", "导引头搜索中", dur=0.90)
_reg("wpn_lock", "loop", 2, "warn/wpn/wpn_lock.ogg", "wpn", "导引头锁定，可发射", dur=0.45)
_reg("wpn_release", "release", 2, "warn/wpn/wpn_release.ogg", None, "导弹发射")
_reg("wpn_dry", "dry", 1, "warn/wpn/wpn_dry.ogg", None, "无弹 / 无效发射")

for _k, _v in VOICES.items():
    SPEC[_k] = dict(kind="voice", level=_v["level"], path=f"voice/{_k.replace('call_', '')}.ogg",
                    sig=None, note=f"语音 {_v['text']}", dur=None)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", default=None)
    ap.add_argument("--no-voice", action="store_true")
    # 告警件多为 0.2~1 s 的短循环，Vorbis 末块边界误差在 q6 下达 0.014（峰值
    # 的 2%），连续型告警（颤音）会因此每个循环周期听到一次极轻的"嗒"。
    # 实测 q8 把边界误差压到 0.0007（20 倍改善），体积只增 3~5 KB，故短件默认 8。
    ap.add_argument("--quality", type=int, default=8)
    ap.add_argument("--seed", type=int, default=20261114)
    args = ap.parse_args()

    ffmpeg = core.find_ffmpeg()
    tmp = tempfile.mkdtemp(prefix="warn_")
    report = {}
    rows = []
    voice_rows = []

    keys = [args.only] if args.only else list(SPEC)
    for key in keys:
        if key not in SPEC:
            sys.exit(f"未知音效：{key}")
        spec = SPEC[key]
        kind = spec["kind"]
        wav = os.path.join(tmp, f"{key}.wav")

        if kind == "voice":
            if args.no_voice:
                continue
            v = VOICES[key]
            tts_wav(v["text"], v["rate"], v["pitch"], wav, ffmpeg)
        else:
            rng = np.random.default_rng(args.seed + zlib.crc32(key.encode("utf-8")) % 10000)
            lvl = spec["level"]
            if kind == "loop":
                x = make_loop(lvl, spec["sig"], rng, spec["dur"])
            elif kind == "clear_soft":
                x = make_clear_soft(rng)
            elif kind == "rwr_lock_dcs":
                x = make_rwr_lock_dcs(rng)
            elif kind == "lock_confirm":
                x = make_lock_confirm(rng)
            elif kind == "lock_hold":
                x = make_lock_hold(rng)
            elif kind == "on":
                x = make_radar_on(rng)
            elif kind == "ping":
                x = make_ping(lvl, rng)
            elif kind == "wail":
                x = make_wail(rng)
            elif kind == "dry":
                x = make_dry(rng)
            elif kind == "release":
                x = make_release(rng)
            else:
                sys.exit(f"未知类型 {kind}")
            core.write_wav(wav, x)

        ogg = os.path.join(SOUND_DIR, spec["path"])
        core.encode(ffmpeg, wav, ogg, args.quality)
        back = core.decode(ffmpeg, ogg, os.path.join(tmp, f"{key}_rt.wav"))

        entry = {
            "file": spec["path"], "kind": kind, "level": spec["level"],
            "note": spec["note"],
            "size_kb": round(os.path.getsize(ogg) / 1024, 1),
            "dur_s": round(len(back) / SR, 3),
            "peak_dbfs": round(20 * math.log10(np.abs(back).max() + 1e-12), 2),
        }
        flag = ""
        # wail 也是循环件（连续颤音持续播放），必须同样过接缝判据
        if kind in ("loop", "wail", "lock_hold", "rwr_lock_dcs"):
            entry["seam_err"] = round(core.seam_error(back), 4)
            v = core.seam_verdict(back)
            entry["seam_score"] = v["score"]
            entry["seam_mode"] = v["mode"]
            entry["seam_ok"] = bool(v["ok"])
            flag = (f"  seam {v['score']}({v['mode']})" +
                    ("" if entry["seam_ok"] else "  <== FAIL"))
        report[key] = entry
        print(f"[gen] L{spec['level']} {spec['path']:30s} {entry['size_kb']:6.1f} KB "
              f"{entry['dur_s']:.3f}s  peak {entry['peak_dbfs']:6.2f}{flag}")
        (voice_rows if kind == "voice" else rows).append(
            (f"L{spec['level']} {key}", back, kind))

    shutil.rmtree(tmp, ignore_errors=True)
    out_json = artifact_path("reports", "warn_report.json", subdir="sfx")
    with open(out_json, "w", encoding="utf-8") as f:
        json.dump(report, f, ensure_ascii=False, indent=2)
    print(f"\n度量报告：{out_json}")
    if not args.only and rows:
        core.render_preview(rows, artifact_path("previews", "warn_preview.png", subdir="hud"))
    if not args.only and voice_rows:
        core.render_preview(voice_rows, artifact_path("previews", "warn_voice_preview.png", subdir="hud"))


if __name__ == "__main__":
    main()
