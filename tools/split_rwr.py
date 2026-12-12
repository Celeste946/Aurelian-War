#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把一整段真实 F-14 RWR 录音切成 4 个状态音，替换掉程序化合成版。

为什么不能"按静音切"了事
------------------------
静音间隙能给出**大概**边界，但两类错误会立刻听出来：

1. **起点在声音上**：段 1 的静音到 0.23 s 就结束了，直接切会从波形中段起播，
   产生"啪"的一下起音。必须在静音内起切，再加 4 ms 淡入。
2. **循环接缝**：`lock` 是一段**连续音**（2.37–5.48 s 之间没有静音），
   切完首尾直接相接 = 相位跳变 → 每个循环周期"嗒"一次。
   所以连续段必须做**等功率交叉淡化**（把尾部 20 ms 混进头部），
   而不是简单首尾相接。

响度策略
--------
**不逐段拉平**。原始录音里 launch 比 search 高 6 dB，这本身就是真实系统的
分级表达；只乘一个全局增益，把最响的 launch 对齐到 −4 dBFS，其余保持相对关系。
逐段拉平会把"越紧急越响"这条信息抹掉。

用法
----
    python tools/split_rwr.py --src "D:/下载/f-14-rwr.ogg"
    python tools/split_rwr.py --src ... --dry-run     # 只分析不写文件
"""

from __future__ import annotations

import argparse
import json
import math
import os
import subprocess
import sys
import tempfile
import wave

import numpy as np

from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import gen_jet_sfx as core
import sfx_chain as ch

SR = 44100
SOUND_DIR = os.path.join(
    os.path.dirname(HERE), "src", "main", "resources", "assets",
    "chinas-heavy-duty-steel-vehicles", "sounds")

# 切点：全部取自实测静音/音调变化位置（见类说明）
#   (键, 起, 止, 是否连续段需要交叉淡化, 目标峰值)
CUTS = [
    ("rwr_search", 0.200, 0.950, False, -15.5),
    ("rwr_track",  1.800, 2.370, False, -14.0),
    ("rwr_lock",   2.650, 5.450, True,  -12.5),
    ("rwr_launch", 5.600, 7.130, False, -10.0),
]

XFADE_MS = 20.0


def load_mono_44k(src: str, ffmpeg: str, tmp: str) -> np.ndarray:
    """解码成 44.1 kHz 单声道。

    原文件是 48 kHz 立体声：采样率必须转（Minecraft 统一 44.1k），
    声道必须合（MC 的音效是单声道资源，立体声会按单声道播放并丢相位信息）。
    """
    wav = os.path.join(tmp, "src.wav")
    subprocess.run([ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
                    "-i", src, "-c:a", "pcm_s16le", "-ar", str(SR), "-ac", "1", wav],
                   check=True)
    with wave.open(wav, "rb") as w:
        raw = w.readframes(w.getnframes())
    return np.frombuffer(raw, dtype="<i2").astype(np.float64) / 32768.0


def fade(x: np.ndarray, ms_in: float = 4.0, ms_out: float = 4.0) -> np.ndarray:
    n = len(x)
    a = min(int(SR * ms_in / 1000.0), n // 2)
    b = min(int(SR * ms_out / 1000.0), n // 2)
    if a:
        x[:a] *= np.linspace(0.0, 1.0, a) ** 1.2
    if b:
        x[-b:] *= np.linspace(1.0, 0.0, b) ** 1.2
    return x


def loop_crossfade(x: np.ndarray, ms: float = XFADE_MS) -> np.ndarray:
    """等功率交叉淡化：把尾部混进头部，返回长度 N−fade 的可无缝循环体。

    连续音（如锁定音）不能靠"首尾相接"闭合 —— 相位不连续会每个周期响一次。
    交叉淡化让接缝处的能量互补（sin/cos 权重），听不出切换点。
    """
    f = int(SR * ms / 1000.0)
    if f * 2 >= len(x):
        return x
    body = x[:len(x) - f].copy()
    tail = x[len(x) - f:]
    t = np.linspace(0.0, math.pi / 2.0, f)
    body[:f] = body[:f] * np.sin(t) + tail * np.cos(t)
    return body


def measure(x: np.ndarray) -> dict:
    m = ch.metrics(x)
    return {
        "dur_s": round(len(x) / SR, 3),
        "peak_db": m["peak_db"],
        "rms_db": m["rms_db"],
        "crest_db": m["crest_db"],
    }


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True)
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--quality", type=int, default=8,
                    help="短件默认 q8（见 docs §9：q6 的末块边界误差会每个循环响一次）")
    args = ap.parse_args()

    ffmpeg = core.find_ffmpeg()
    tmp = tempfile.mkdtemp(prefix="rwr_")
    x = load_mono_44k(args.src, ffmpeg, tmp)
    print(f"源：{os.path.basename(args.src)}  {len(x) / SR:.2f}s @ {SR} Hz mono")

    pieces = []
    for key, a, b, continuous, rms_target in CUTS:
        seg = x[int(a * SR):int(b * SR)].copy()
        if continuous:
            seg = loop_crossfade(seg)
        seg = fade(seg)
        pieces.append((key, seg, continuous, rms_target))
        print(f"  {key:12s} {a:.2f}–{b:.2f}s → {len(seg) / SR:.3f}s"
              f"{'  [交叉淡化闭合]' if continuous else ''}")

    print()
    report = {}
    for key, seg, continuous, rms_target in pieces:
        # 先按录音内部关系归一化，再抬到该级的目标 RMS
        seg = seg / (np.abs(seg).max() + 1e-12)
        y = core.dc_block(ch.normalize_rms(seg, rms_target))
        y = ch.soft_limit(y, 0.93, 0.70)
        path = os.path.join(SOUND_DIR, "warn", "rwr", f"{key}.ogg")
        info = measure(y)
        if continuous:
            v = core.seam_verdict(y)
            info["seam_score"] = v["score"]
            info["seam_mode"] = v["mode"]
            info["seam_ok"] = v["ok"]
        report[key] = info
        print(f"  [{'dry' if args.dry_run else 'cut'}] {key:12s} {info['dur_s']:5.3f}s "
              f"peak {info['peak_db']:6.2f}  rms {info['rms_db']:6.2f}"
              + (f"  seam {info['seam_score']}({info['seam_mode']}) "
                 f"{'OK' if info['seam_ok'] else 'FAIL'}" if continuous else ""))
        if not args.dry_run:
            wav = os.path.join(tmp, f"{key}.wav")
            core.write_wav(wav, y)
            core.encode(ffmpeg, wav, path, args.quality)

    if not args.dry_run:
        out = artifact_path("reports", "rwr_split_report.json", subdir="rwr")
        with open(out, "w", encoding="utf-8") as f:
            json.dump(report, f, ensure_ascii=False, indent=2)
        print(f"\n报告：{out}")

    import shutil
    shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    main()
