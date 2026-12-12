# -*- coding: utf-8 -*-
"""Rebuild the preview reel from finished OGG files and emit an analysis report."""
import glob
import os
import sys

import numpy as np
import soundfile as sf

SR = 44100
OUT = "wt_aircraft_alerts"

log = open("tools/_audio_tmp/pv.log", "w", encoding="utf-8")


def p(*a):
    log.write(" ".join(str(x) for x in a) + "\n")
    log.flush()


files = sorted(f for f in glob.glob(os.path.join(OUT, "*.ogg"))
               if "_preview" not in f)
p("source files:", len(files))

parts = []
sr_ref = None
for f in files:
    d, sr = sf.read(f, dtype="float32")
    sr_ref = sr
    if d.ndim > 1:
        d = d.mean(axis=1)
    parts.append(d.astype(np.float64))
    parts.append(np.zeros(int(0.75 * SR)))

full = np.concatenate(parts[:-1])
p("reel: %.2fs  nan=%s  peak=%.3f" %
  (full.size / SR, np.isnan(full).any(), np.abs(full).max()))

norm = full / (np.abs(full).max() + 1e-9) * 0.89
path = os.path.join(OUT, "_preview_all.ogg")
sf.write(path, norm.astype(np.float32), SR, format="OGG", subtype="VORBIS")
info = sf.info(path)
p("wrote %s  frames=%d  %.2fs  %d bytes" %
  (path, info.frames, info.duration, os.path.getsize(path)))

# ---- per-file band analysis ------------------------------------------------
p("")
p("%-26s %6s %7s %7s %7s %7s %7s" %
  ("file", "dur", "lo%", "mid%", "hi%", "cent", "zcr"))
for f in files:
    d, _ = sf.read(f, dtype="float32")
    if d.ndim > 1:
        d = d.mean(axis=1)
    spec = np.abs(np.fft.rfft(d * np.hanning(d.size)))
    freqs = np.fft.rfftfreq(d.size, 1.0 / SR)
    tot = spec.sum() + 1e-12
    lo = spec[(freqs >= 300) & (freqs < 1000)].sum() / tot * 100
    mid = spec[(freqs >= 1000) & (freqs < 2500)].sum() / tot * 100
    hi = spec[(freqs >= 2500)].sum() / tot * 100
    cent = (spec * freqs).sum() / tot
    zcr = np.mean(np.abs(np.diff(np.sign(d)))) / 2
    p("%-26s %6.2f %7.1f %7.1f %7.1f %7.0f %7.3f" %
      (os.path.basename(f), d.size / SR, lo, mid, hi, cent, zcr))

# ---- onset map for one critical file --------------------------------------
d, _ = sf.read(os.path.join(OUT, "warn_pull_up.ogg"), dtype="float32")
env = np.abs(d)
win = int(0.020 * SR)
n = env.size // win
e = env[: n * win].reshape(n, win).max(axis=1)
th = e.max() * 0.20
p("")
p("warn_pull_up onset map (20 ms bins, threshold %.2f):" % th)
marks = []
for i, v in enumerate(e):
    if v > th and (i == 0 or e[i - 1] <= th):
        marks.append(i * win / SR)
p("  onsets at s:", ", ".join("%.2f" % t for t in marks))

log.close()
print("done")
