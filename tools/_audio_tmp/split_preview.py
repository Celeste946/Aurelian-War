# -*- coding: utf-8 -*-
"""Split _preview_all.ogg into individual callouts, then verify against sources.

Why not loudness-based splitting:
    Intra-clip pauses ("Pull up! ... Pull up!") are ~0.75 s, exactly the same
    length as the gap inserted between clips. Any RMS gate therefore cuts
    mid-clip. The reliable discriminator is that inter-clip gaps are *digital
    zero* (each clip is faded to 0 at both ends, the gap is a literal
    np.zeros buffer), while intra-clip pauses still carry the -49 dBFS radio
    noise floor. Threshold at 1e-5 separates the two cleanly.

Verification: duration delta plus zero-padded normalised correlation. Padding
to the longer length matters: a truncated segment would otherwise still score
~0.999 on the overlap.
"""
import os

import numpy as np
import soundfile as sf

PREVIEW = "wt_aircraft_alerts/_preview_all.ogg"
SRC_DIR = "wt_aircraft_alerts"
OUT_DIR = "wt_aircraft_alerts/_split"

ORDER = [
    "warn_pull_up", "warn_terrain", "warn_stall", "warn_missile",
    "warn_radar_lock", "warn_fire", "warn_overspeed", "warn_altitude",
    "sys_eject", "sys_gear", "sys_flaps", "sys_ammo_out", "sys_reloading",
    "sys_fuel_low", "sys_bingo", "sys_overheat", "sys_enemy_six",
    "sys_target_destroyed", "flavor_wing_hole",
]

SR = 44100
DIGITAL_ZERO = 1e-5
MIN_GAP_S = 0.35

x, sr_in = sf.read(PREVIEW, dtype="float32")
assert sr_in == SR, sr_in
if x.ndim > 1:
    x = x.mean(axis=1)
x = x.astype(np.float64)

# ---- digital-silence runs ---------------------------------------------------
quiet = np.abs(x) < DIGITAL_ZERO
runs, i, n = [], 0, x.size
while i < n:
    if quiet[i]:
        j = i
        while j < n and quiet[j]:
            j += 1
        if (j - i) / SR >= MIN_GAP_S:
            runs.append((i, j))
        i = j
    else:
        i += 1

print(f"preview {x.size/SR:.2f}s, {len(runs)} digital-silence runs "
      f">= {MIN_GAP_S}s")
print("  lengths: " + ", ".join(f"{(b-a)/SR:.2f}" for a, b in runs))

cuts = [(a + b) // 2 for a, b in runs]
bounds = [0] + cuts + [x.size]
segments = [x[bounds[k]:bounds[k + 1]] for k in range(len(bounds) - 1)]
print(f"segments: {len(segments)} (expected {len(ORDER)})")

# ---- trim residual digital silence at both ends -----------------------------
def trim(seg):
    nz = np.flatnonzero(np.abs(seg) >= DIGITAL_ZERO)
    if nz.size == 0:
        return seg
    return seg[max(0, nz[0] - 40): nz[-1] + 40]


segments = [trim(s) for s in segments]

os.makedirs(OUT_DIR, exist_ok=True)


def best_corr(a, b, max_lag=3000):
    """Normalised correlation at the best integer lag (FFT cross-correlation).

    A plain zero-lag dot product is useless here: the split and the source are
    only aligned to within a few hundred samples, and a 1 kHz-rich signal
    decorrelates completely over a few samples. Lag must be searched.
    """
    a = a - a.mean()
    b = b - b.mean()
    n = a.size + b.size
    size = 1 << (n - 1).bit_length()
    fa = np.fft.rfft(a, size)
    fb = np.fft.rfft(b, size)
    cc = np.fft.irfft(fa * np.conj(fb), size)
    cc = np.concatenate((cc[-(b.size - 1):], cc[:a.size]))
    lags = np.arange(-(b.size - 1), a.size)
    sel = np.abs(lags) <= max_lag
    idx = int(np.argmax(np.abs(cc[sel])))
    lag = int(lags[sel][idx])
    den = np.linalg.norm(a) * np.linalg.norm(b) + 1e-12
    return float(abs(cc[sel][idx]) / den), lag


print(f"\n{'#':>2} {'id':<22}{'split':>8}{'src':>8}{'diff':>8}{'corr':>8}{'lag':>6}")
ok = True
for k, seg in enumerate(segments):
    name = ORDER[k] if k < len(ORDER) else f"extra{k}"
    path = os.path.join(SRC_DIR, name + ".ogg")
    if not os.path.exists(path):
        print(f"{k:>2} {name:<22}{seg.size/SR:8.2f}{'--':>8}{'--':>8}{'--':>8}  <-- NO SOURCE")
        ok = False
        continue
    src, _ = sf.read(path, dtype="float32")
    if src.ndim > 1:
        src = src.mean(axis=1)
    src = src.astype(np.float64)
    c, lag = best_corr(seg, src)
    d = seg.size / SR - src.size / SR
    bad = not (abs(d) < 0.05 and c > 0.97)
    ok = ok and not bad
    print(f"{k:>2} {name:<22}{seg.size/SR:8.2f}{src.size/SR:8.2f}"
          f"{d:+8.3f}{c:8.4f}{lag:6d}{'  <-- CHECK' if bad else ''}")
    y = seg / (np.abs(seg).max() + 1e-9) * 0.94
    sf.write(os.path.join(OUT_DIR, name + ".ogg"), y.astype(np.float32),
             SR, format="OGG", subtype="VORBIS")

print(f"\nverdict: {'PASS' if ok else 'FAIL'}")
print(f"written to {OUT_DIR}/ ({len(segments)} files)")
