# -*- coding: utf-8 -*-
"""Verification figure: waveform + spectrogram of four representative alerts."""
import os

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
import soundfile as sf
from scipy.signal import spectrogram

SR = 44100
OUT = "wt_aircraft_alerts"
FILES = ["warn_pull_up", "warn_missile", "sys_gear", "flavor_wing_hole"]

fig, axes = plt.subplots(len(FILES), 2, figsize=(15, 10.5),
                         gridspec_kw={"width_ratios": [1, 1.35]})
fig.patch.set_facecolor("#111418")

for row, name in enumerate(FILES):
    d, sr = sf.read(os.path.join(OUT, name + ".ogg"), dtype="float32")
    if d.ndim > 1:
        d = d.mean(axis=1)
    t = np.arange(d.size) / sr

    ax = axes[row][0]
    ax.set_facecolor("#181d22")
    ax.plot(t, d, color="#57d0ff", lw=0.5)
    ax.axhline(0, color="#2b343c", lw=0.6)
    ax.set_xlim(0, t[-1])
    ax.set_ylim(-1.05, 1.05)
    ax.set_title(f"{name}  waveform", color="#e8eef4", fontsize=10, loc="left")
    ax.tick_params(colors="#8b9aa8", labelsize=7)
    for s in ax.spines.values():
        s.set_color("#2b343c")

    ax2 = axes[row][1]
    ax2.set_facecolor("#181d22")
    f, tt, Sxx = spectrogram(d, sr, nperseg=1024, noverlap=768)
    Sxx = 10 * np.log10(Sxx + 1e-14)
    m = ax2.pcolormesh(tt, f, Sxx, shading="auto", cmap="magma",
                       vmin=np.percentile(Sxx, 40), vmax=np.percentile(Sxx, 99.5))
    ax2.set_ylim(0, 6000)
    ax2.set_title(f"{name}  spectrogram (0-6 kHz)", color="#e8eef4",
                  fontsize=10, loc="left")
    ax2.tick_params(colors="#8b9aa8", labelsize=7)
    for s in ax2.spines.values():
        s.set_color("#2b343c")
    cb = fig.colorbar(m, ax=ax2, pad=0.01)
    cb.ax.tick_params(colors="#8b9aa8", labelsize=6)

for ax in axes[-1]:
    ax.set_xlabel("time (s)", color="#8b9aa8", fontsize=8)

fig.suptitle("War-Thunder-style aircraft alerts - radio chain check "
             "(300-3500 Hz band, beeps, squelch)", color="#e8eef4", fontsize=12)
fig.tight_layout()
fig.savefig("tools/_audio_tmp/alerts_check.png", dpi=110,
            facecolor=fig.get_facecolor())
print("saved tools/_audio_tmp/alerts_check.png")
