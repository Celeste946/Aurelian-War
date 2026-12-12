#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把外部音频导入成 Minecraft 可用的资源（mono / 44.1 kHz / 指定峰值）。

为什么需要这一步而不是直接 copy
------------------------------
外部素材几乎总是这两种状态，直接丢进 resources 会出问题：

1. **立体声**：MC 的音效资源按单声道播放，立体声文件会被折叠并丢掉相位关系，
   左右不同的成分会互相抵消（听起来"薄了一半"）。必须显式降混。
2. **过载**：实测 `gsh30_fire.ogg` 峰值 **+2.7 dBFS** —— 已经削顶。
   MC 会做软限幅，但削顶的谐波会一直保留，在高音量下刺耳。
   归一化到 −3 dBFS 让它在混音里有 3 dB 余量。

用法
----
    python tools/import_sfx.py --src <源文件> --dst weapon/cannon_fire.ogg --peak -3
    python tools/import_sfx.py --src ... --dst ... --loop-ms 30   # 加等功率循环淡化
"""

from __future__ import annotations

import argparse
import math
import os
import shutil
import sys
import tempfile
import wave

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import gen_jet_sfx as core

SR = 44100
SOUND_DIR = os.path.join(
    os.path.dirname(HERE), "src", "main", "resources", "assets",
    "chinas-heavy-duty-steel-vehicles", "sounds")


def load_mono(src: str, ffmpeg: str, tmp: str) -> np.ndarray:
    wav = os.path.join(tmp, "in.wav")
    subprocess_args = [ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
                       "-i", src, "-c:a", "pcm_s16le", "-ar", str(SR), "-ac", "1", wav]
    import subprocess
    subprocess.run(subprocess_args, check=True)
    with wave.open(wav, "rb") as w:
        raw = w.readframes(w.getnframes())
    return np.frombuffer(raw, dtype="<i2").astype(np.float64) / 32768.0


def loop_crossfade(x: np.ndarray, ms: float) -> np.ndarray:
    f = int(SR * ms / 1000.0)
    if f * 2 >= len(x):
        return x
    body = x[:len(x) - f].copy()
    tail = x[len(x) - f:]
    t = np.linspace(0.0, math.pi / 2.0, f)
    body[:f] = body[:f] * np.sin(t) + tail * np.cos(t)
    return body


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", required=True)
    ap.add_argument("--dst", required=True, help="相对 sounds/ 的路径，如 weapon/cannon_fire.ogg")
    ap.add_argument("--peak", type=float, default=-3.0, help="目标峰值 dBFS（默认 −3）")
    ap.add_argument("--loop-ms", type=float, default=0.0,
                    help=">0 时做等功率循环淡化（连续音才需要；单发/整段连发不要加）")
    ap.add_argument("--from", dest="t0", type=float, default=0.0, help="裁剪起点（秒）")
    ap.add_argument("--to", dest="t1", type=float, default=0.0, help="裁剪终点（秒，0=到末尾）")
    ap.add_argument("--quality", type=int, default=8)
    args = ap.parse_args()

    ffmpeg = core.find_ffmpeg()
    tmp = tempfile.mkdtemp(prefix="imp_")
    x = load_mono(args.src, ffmpeg, tmp)
    if args.t1 > args.t0:
        # 裁剪是"把一个 6 秒的整段录音拆成起手段/稳态段"的唯一手段：
        # CIWS 录音 6 s 里有 4 s 是衰减尾，直接整段用会让每次点射拖尾 4 秒。
        x = x[int(args.t0 * SR):int(args.t1 * SR)].copy()

    src_peak = 20 * math.log10(float(np.abs(x).max()) + 1e-12)
    print(f"源：{os.path.basename(args.src)}  {len(x) / SR:.3f}s  "
          f"峰值 {src_peak:+.1f} dBFS{'  ⚠ 已削顶' if src_peak > -0.1 else ''}")

    if args.loop_ms > 0:
        x = loop_crossfade(x, args.loop_ms)
        print(f"    循环淡化 {args.loop_ms:.0f} ms → {len(x) / SR:.3f}s")

    # 顺序不能反：dc_block 是高通，会把低频能量重新分配、峰值抬回去
    # （实测先归一化到 −3、再去直流，峰值反弹到 −0.6）。必须先去直流再定峰值。
    x = core.dc_block(x)
    x = core.normalize_peak(x, args.peak)

    out = os.path.join(SOUND_DIR, args.dst)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    wav = os.path.join(tmp, "out.wav")
    core.write_wav(wav, x)
    core.encode(ffmpeg, wav, out, args.quality)
    print(f"    输出 {args.dst}  {os.path.getsize(out) / 1024:.1f} KB  "
          f"峰值 {20 * math.log10(float(np.abs(x).max())):+.1f} dBFS")
    shutil.rmtree(tmp, ignore_errors=True)


if __name__ == "__main__":
    main()
