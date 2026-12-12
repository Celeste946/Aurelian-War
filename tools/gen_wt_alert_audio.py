#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Generate War-Thunder-style aircraft cockpit alert callouts.

Pipeline
--------
1. Neural TTS (edge-tts) -> 24 kHz MP3, cached under tools/_audio_tmp/tts
2. Trim silence, resample to 44.1 kHz
3. Composite: squelch click + attention beeps + voice
4. Military comm-radio DSP: 300-3500 Hz band-pass, presence EQ, tanh drive,
   speaker comb, 10-bit quantisation, noise floor
5. Peak-normalise, encode OGG Vorbis (mono, 44.1 kHz)

Usage
-----
    python tools/gen_wt_alert_audio.py                # generate everything
    python tools/gen_wt_alert_audio.py --force        # re-synthesise TTS
    python tools/gen_wt_alert_audio.py --only warn_pull_up sys_gear
"""

from __future__ import annotations

import argparse
import asyncio
import os
import sys
import time

import numpy as np
import soundfile as sf
from scipy.signal import butter, lfilter, sosfilt, resample_poly

# --------------------------------------------------------------------------
# configuration
# --------------------------------------------------------------------------

SR = 44100
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CACHE_DIR = os.path.join(ROOT, "tools", "_audio_tmp", "tts")
OUT_DIR = os.path.join(ROOT, "wt_aircraft_alerts")
VOICE = "en-US-AriaNeural"

# cat: critical -> 3 beeps, system -> 1 beep, flavor -> none
LINES = [
    # ---- critical warnings -------------------------------------------------
    dict(id="warn_pull_up",        cat="critical", beeps=3, rate="+14%", text="Pull up! Pull up!"),
    dict(id="warn_terrain",        cat="critical", beeps=3, rate="+14%", text="Terrain! Terrain!"),
    dict(id="warn_stall",          cat="critical", beeps=3, rate="+12%", text="Stall! Stall!"),
    dict(id="warn_missile",        cat="critical", beeps=3, rate="+12%", text="Warning! Missile launch!"),
    dict(id="warn_radar_lock",     cat="critical", beeps=3, rate="+8%",  text="Warning. Radar lock."),
    dict(id="warn_fire",           cat="critical", beeps=3, rate="+12%", text="Fire! Fire in the engine!"),
    dict(id="warn_overspeed",      cat="critical", beeps=3, rate="+12%", text="Over speed! Over speed!"),
    dict(id="warn_altitude",       cat="critical", beeps=3, rate="+12%", text="Altitude! Altitude!"),
    dict(id="sys_eject",           cat="critical", beeps=2, rate="+10%", text="Eject! Eject!"),
    # ---- system callouts ---------------------------------------------------
    dict(id="sys_gear",            cat="system",   beeps=1, rate="+6%",  text="Landing gear."),
    dict(id="sys_flaps",           cat="system",   beeps=1, rate="+6%",  text="Flaps."),
    dict(id="sys_ammo_out",        cat="system",   beeps=1, rate="+8%",  text="Out of ammunition."),
    dict(id="sys_reloading",       cat="system",   beeps=1, rate="+6%",  text="Ammunition reloaded."),
    dict(id="sys_fuel_low",        cat="system",   beeps=1, rate="+6%",  text="Fuel low."),
    dict(id="sys_bingo",           cat="system",   beeps=1, rate="+6%",  text="Bingo fuel."),
    dict(id="sys_overheat",        cat="system",   beeps=1, rate="+6%",  text="Engine overheating."),
    dict(id="sys_enemy_six",       cat="system",   beeps=1, rate="+8%",  text="Enemy on your six."),
    dict(id="sys_target_destroyed", cat="system",  beeps=1, rate="+6%",  text="Target destroyed."),
    # ---- flavour -----------------------------------------------------------
    dict(id="flavor_wing_hole",    cat="flavor",   beeps=0, rate="+2%",  text="You have a hole in your left wing!"),
]

# --------------------------------------------------------------------------
# stage 1 - TTS
# --------------------------------------------------------------------------


async def _synthesise(text: str, voice: str, rate: str, out_path: str) -> None:
    import edge_tts

    comm = edge_tts.Communicate(text, voice, rate=rate)
    await comm.save(out_path)


async def synthesise_all(lines, force: bool) -> None:
    os.makedirs(CACHE_DIR, exist_ok=True)
    import edge_tts  # noqa: F401  (fail fast if missing)

    for line in lines:
        mp3 = os.path.join(CACHE_DIR, line["id"] + ".mp3")
        if os.path.exists(mp3) and not force:
            print(f"  [tts] cache hit  {line['id']}")
            continue
        for attempt in range(1, 4):
            try:
                await _synthesise(line["text"], VOICE, line["rate"], mp3)
                size = os.path.getsize(mp3)
                print(f"  [tts] {line['id']:<24} {size/1024:6.1f} KB  "
                      f"{line['text']}")
                break
            except Exception as exc:  # network hiccup / rate limit
                print(f"  [tts] retry {attempt}/3 {line['id']}: {exc}")
                await asyncio.sleep(1.5 * attempt)
        else:
            raise RuntimeError(f"TTS failed for {line['id']}")


# --------------------------------------------------------------------------
# stage 2 - DSP helpers
# --------------------------------------------------------------------------


def resample(x: np.ndarray, sr_in: int, sr_out: int = SR) -> np.ndarray:
    if sr_in == sr_out:
        return x.astype(np.float64)
    from math import gcd

    g = gcd(int(sr_in), int(sr_out))
    return resample_poly(x, sr_out // g, sr_in // g).astype(np.float64)


def trim_silence(x: np.ndarray, thresh_db: float = -46.0,
                 head_ms: float = 45.0, tail_ms: float = 90.0) -> np.ndarray:
    """Cut leading/trailing dead air, keeping a little breathing room."""
    if x.size == 0:
        return x
    win = max(1, int(0.010 * SR))
    n = x.size // win
    if n == 0:
        return x
    frames = x[: n * win].reshape(n, win)
    rms = np.sqrt(np.mean(frames ** 2, axis=1) + 1e-12)
    thresh = 10 ** (thresh_db / 20.0)
    voiced = np.flatnonzero(rms > thresh)
    if voiced.size == 0:
        return x
    start = max(0, voiced[0] * win - int(head_ms / 1000 * SR))
    end = min(x.size, (voiced[-1] + 1) * win + int(tail_ms / 1000 * SR))
    return x[start:end]


def peaking_eq(x: np.ndarray, f0: float, gain_db: float, q: float) -> np.ndarray:
    """RBJ peaking EQ biquad."""
    amp = 10.0 ** (gain_db / 40.0)
    w0 = 2.0 * np.pi * f0 / SR
    alpha = np.sin(w0) / (2.0 * q)
    b = np.array([1.0 + alpha * amp, -2.0 * np.cos(w0), 1.0 - alpha * amp])
    a = np.array([1.0 + alpha / amp, -2.0 * np.cos(w0), 1.0 - alpha / amp])
    return lfilter(b / a[0], a / a[0], x)


def radio_chain(x: np.ndarray) -> np.ndarray:
    """Comm-radio voicing: narrow band + drive + speaker resonance + grit."""
    x = x - np.mean(x)

    # 1. transmission band 300-3500 Hz
    sos = butter(4, [290.0, 3500.0], btype="band", fs=SR, output="sos")
    y = sosfilt(sos, x)

    # 2. intelligibility / tin-can presence
    y = peaking_eq(y, 1750.0, 4.0, 1.1)
    y = peaking_eq(y, 640.0, 2.0, 1.0)

    # 3. valve-style saturation (also acts as a limiter)
    peak = np.max(np.abs(y)) + 1e-9
    drive = 2.4
    y = np.tanh(drive * y / peak) / np.tanh(drive)

    # 4. cockpit speaker resonance
    delay = int(0.0042 * SR)
    y = y.copy()
    y[delay:] += 0.16 * y[:-delay]

    # 5. 10-bit quantisation for grit, then tame the added harmonics
    y = np.round(y * 700.0) / 700.0
    sos2 = butter(4, 4300.0, btype="low", fs=SR, output="sos")
    return sosfilt(sos2, y)


def rms_normalise(x: np.ndarray, target_db: float = -20.0) -> np.ndarray:
    rms = np.sqrt(np.mean(x ** 2) + 1e-12)
    return x * (10 ** (target_db / 20.0) / rms)


def make_beeps(count: int) -> np.ndarray:
    """Attention tone cluster, WT-style rapid triple beep."""
    if count <= 0:
        return np.zeros(0)
    f = 1040.0
    on, gap = int(0.082 * SR), int(0.052 * SR)
    ramp = int(0.005 * SR)
    segs = []
    for _ in range(count):
        t = np.arange(on) / SR
        env = np.ones(on)
        env[:ramp] = np.linspace(0.0, 1.0, ramp)
        env[-ramp:] = np.linspace(1.0, 0.0, ramp)
        segs.append(np.sin(2.0 * np.pi * f * t) * env * 0.42)
        segs.append(np.zeros(gap))
    return np.concatenate(segs)


def make_squelch(ms: float, amp: float) -> np.ndarray:
    n = int(ms / 1000.0 * SR)
    t = np.arange(n) / SR
    env = np.exp(-t / (ms / 1000.0 / 3.0))
    return np.random.randn(n) * env * amp


def build_composite(voice: np.ndarray, beeps: int) -> np.ndarray:
    rng_state = np.random.get_state()
    np.random.seed(20261129)
    head = make_squelch(7.0, 0.26)
    lead = np.zeros(int(0.018 * SR))
    tail_gap = np.zeros(int(0.075 * SR))
    tail = make_squelch(14.0, 0.22)
    np.random.set_state(rng_state)

    parts = [head, lead]
    parts.append(make_beeps(beeps))
    if beeps:
        parts.append(np.zeros(int(0.070 * SR)))
    parts.append(voice)
    parts.append(tail_gap)
    parts.append(tail)
    x = np.concatenate(parts)

    # static noise floor across the whole transmission
    np.random.seed(7788)
    x = x + np.random.randn(x.size) * 0.0035
    return x


def gated_rms(x: np.ndarray, frame_ms: float = 20.0,
              gate_db: float = -42.0) -> float:
    """RMS over active frames only, so pause length does not affect loudness."""
    win = int(frame_ms / 1000.0 * SR)
    n = x.size // win
    if n == 0:
        return float(np.sqrt(np.mean(x ** 2) + 1e-12))
    frames = x[: n * win].reshape(n, win)
    r = np.sqrt(np.mean(frames ** 2, axis=1))
    active = r > 10 ** (gate_db / 20.0)
    if not active.any():
        return float(np.sqrt(np.mean(x ** 2) + 1e-12))
    return float(np.sqrt(np.mean(frames[active] ** 2)))


def soft_clip(x: np.ndarray, knee: float = 0.82) -> np.ndarray:
    """Cubic-ish knee: linear below `knee`, asymptotic to 1.0 above."""
    a = np.abs(x)
    out = x.copy()
    m = a > knee
    if m.any():
        out[m] = np.sign(x[m]) * (
            knee + (1.0 - knee) * np.tanh((a[m] - knee) / (1.0 - knee))
        )
    return out


def finish(x: np.ndarray, target_db: float = -13.5) -> np.ndarray:
    """Loudness-align the whole set, then soft-limit and fade."""
    gain = 10 ** (target_db / 20.0) / (gated_rms(x) + 1e-12)
    gain = float(np.clip(gain, 10 ** (-10 / 20), 10 ** (10 / 20)))
    y = soft_clip(x * gain, knee=0.82)
    peak = np.max(np.abs(y))
    if peak > 0.99:            # trim only, never renormalise upwards
        y = y * (0.99 / peak)
    f = int(0.006 * SR)
    y[:f] *= np.linspace(0.0, 1.0, f)
    y[-f:] *= np.linspace(1.0, 0.0, f)
    return np.clip(y, -1.0, 1.0)


# --------------------------------------------------------------------------
# stage 3 - build
# --------------------------------------------------------------------------


def render(line) -> np.ndarray:
    mp3 = os.path.join(CACHE_DIR, line["id"] + ".mp3")
    raw, sr_in = sf.read(mp3, dtype="float32", always_2d=False)
    if raw.ndim > 1:
        raw = raw.mean(axis=1)
    raw = raw.astype(np.float64)

    voice = resample(raw, sr_in, SR)
    voice = trim_silence(voice)
    voice = rms_normalise(radio_chain(voice), target_db=-19.0)

    comp = build_composite(voice, line.get("beeps", 0))
    comp = radio_chain(comp)
    return finish(comp)


def _ffmpeg_exe() -> str:
    """Locate a real ffmpeg with libvorbis (libsndfile's encoder crashes >=20 s)."""
    import shutil

    exe = shutil.which("ffmpeg")
    if exe:
        return exe
    try:
        import imageio_ffmpeg

        return imageio_ffmpeg.get_ffmpeg_exe()
    except Exception as exc:  # pragma: no cover
        raise RuntimeError(
            "ffmpeg with libvorbis is required (pip install imageio-ffmpeg)"
        ) from exc


def write_ogg(path: str, data: np.ndarray, quality: int = 6) -> None:
    """Encode mono float32 -> OGG Vorbis through ffmpeg stdin."""
    import subprocess

    raw = np.ascontiguousarray(data.astype(np.float32)).tobytes()
    cmd = [
        _ffmpeg_exe(), "-hide_banner", "-loglevel", "error", "-y",
        "-f", "f32le", "-ar", str(SR), "-ac", "1", "-i", "pipe:0",
        "-c:a", "libvorbis", "-q:a", str(quality),
        "-ar", str(SR), "-ac", "1", "-f", "ogg", path,
    ]
    proc = subprocess.run(cmd, input=raw, capture_output=True)
    if proc.returncode != 0 or not os.path.exists(path):
        raise RuntimeError(f"ffmpeg encode failed for {path}: "
                           f"{proc.stderr.decode('utf-8', 'replace')[:400]}")


def main() -> int:
    sys.stdout.reconfigure(line_buffering=True)
    ap = argparse.ArgumentParser()
    ap.add_argument("--force", action="store_true", help="re-synthesise TTS")
    ap.add_argument("--only", nargs="*", default=None)
    args = ap.parse_args()

    lines = LINES
    if args.only:
        wanted = set(args.only)
        lines = [l for l in LINES if l["id"] in wanted]
        if not lines:
            print("no matching id", file=sys.stderr)
            return 2

    print(f"[1/3] synthesising {len(lines)} line(s) with {VOICE}")
    asyncio.run(synthesise_all(lines, args.force))

    print("[2/3] processing")
    os.makedirs(OUT_DIR, exist_ok=True)
    rendered = []
    rendered_by_id = {}
    t0 = time.time()
    for line in lines:
        buf = render(line)
        rendered_by_id[line["id"]] = buf
        out = os.path.join(OUT_DIR, line["id"] + ".ogg")
        write_ogg(out, buf)
        dur = buf.size / SR
        rms_db = 20 * np.log10(np.sqrt(np.mean(buf ** 2)) + 1e-12)
        grms_db = 20 * np.log10(gated_rms(buf) + 1e-12)
        peak_db = 20 * np.log10(np.max(np.abs(buf)) + 1e-12)
        size_kb = os.path.getsize(out) / 1024
        print(f"  {line['id']:<24} {dur:5.2f}s  {size_kb:6.1f} KB  "
              f"gated {grms_db:6.1f}  rms {rms_db:6.1f}  peak {peak_db:5.1f}")
        rendered.append((line, buf))
    print(f"  rendered in {time.time() - t0:.1f}s")

    # preview reel
    gap = np.zeros(int(0.75 * SR))
    reel = []
    for _, buf in rendered:
        reel.append(buf)
        reel.append(gap)
    preview = np.concatenate(reel[:-1]) if reel else np.zeros(SR)
    peak = np.max(np.abs(preview)) + 1e-9
    write_ogg(os.path.join(OUT_DIR, "_preview_all.ogg"), preview / peak * 0.89)

    # manifest
    with open(os.path.join(OUT_DIR, "manifest.txt"), "w", encoding="utf-8") as fh:
        fh.write("# War-Thunder-style aircraft alert callouts\n")
        fh.write(f"# {len(lines)} files, mono 44.1 kHz OGG Vorbis\n")
        fh.write("# id\tcategory\ttext\n")
        for line in lines:
            fh.write(f"{line['id']}\t{line['cat']}\t{line['text']}\n")

    print(f"[3/3] done -> {OUT_DIR}")

    # verify every encoded file decodes back to the expected length
    bad = 0
    for line in lines:
        out = os.path.join(OUT_DIR, line["id"] + ".ogg")
        info = sf.info(out)
        expect = rendered_by_id[line["id"]].size / SR
        if info.format != "OGG" or info.subtype != "VORBIS" or abs(info.duration - expect) > 0.02:
            print(f"  ! verify failed {line['id']}: {info.format}/{info.subtype} "
                  f"{info.duration:.3f}s vs {expect:.3f}s")
            bad += 1
    print(f"  verify: {len(lines) - bad}/{len(lines)} ok"
          + ("" if not bad else f"  ({bad} FAILED)"))
    return 1 if bad else 0


if __name__ == "__main__":
    raise SystemExit(main())
