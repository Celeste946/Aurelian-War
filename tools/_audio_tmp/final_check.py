# -*- coding: utf-8 -*-
"""Final integrity sweep + packaging for wt_aircraft_alerts."""
import glob
import os
import zipfile

import numpy as np
import soundfile as sf

OUT = "wt_aircraft_alerts"
files = sorted(f for f in glob.glob(os.path.join(OUT, "*.ogg")) if "_preview" not in f)

print(f"{'file':<26}{'dur':>7}{'sr':>7}{'ch':>4}{'fmt':>8}{'peak':>8}{'clip':>7}")
worst_clip = 0.0
for f in files + [os.path.join(OUT, "_preview_all.ogg")]:
    d, sr = sf.read(f, dtype="float32")
    info = sf.info(f)
    clip = float(np.mean(np.abs(d) > 0.995) * 100)
    worst_clip = max(worst_clip, clip)
    print(f"{os.path.basename(f):<26}{info.duration:7.2f}{sr:7d}"
          f"{info.channels:4d}{info.subtype:>8}{np.abs(d).max():8.3f}{clip:6.2f}%")

print(f"\nworst clipping ratio: {worst_clip:.3f}%")
assert worst_clip < 1.0, "clipping detected"
for f in files:
    info = sf.info(f)
    assert info.samplerate == 44100 and info.channels == 1 and info.subtype == "VORBIS"

readme = os.path.join(OUT, "README.txt")
with open(readme, "w", encoding="utf-8") as fh:
    fh.write(
        "War-Thunder-style aircraft cockpit alerts\n"
        "=========================================\n"
        "Original synthesized callouts (TTS + military comm-radio DSP).\n"
        "Not extracted from any game; no third-party audio assets.\n\n"
        "Format : OGG Vorbis, mono, 44.1 kHz, q6\n"
        "Level  : loudness-aligned, gated RMS ~ -13 dBFS, true peak <= -0.7 dBFS\n"
        "Chain  : 300-3500 Hz band-pass, presence EQ, tanh drive, speaker comb,\n"
        "         10-bit quantisation, squelch clicks, radio noise floor\n\n"
        "Files\n"
        "-----\n"
        "warn_*   critical warnings, 3 attention beeps before the voice\n"
        "sys_*    system callouts, 1 beep\n"
        "flavor_* no beep (easter egg)\n"
        "_preview_all.ogg  every line in sequence, 0.75 s apart\n\n"
        "Minecraft 1.20.1 drop-in\n"
        "------------------------\n"
        "assets/<modid>/sounds/  <- copy the .ogg files here\n"
        "assets/<modid>/sounds.json  <- one entry per sound event, e.g.\n"
        '  "aircraft.warn.pull_up": {"sounds": [{"name": "chinas-heavy-duty-steel-vehicles:aircraft/warn_pull_up"}]}\n'
        "Sound files must stay mono for positional attenuation.\n"
    )

zp = os.path.join(OUT, "..", "wt_aircraft_alerts.zip")
with zipfile.ZipFile(zp, "w", zipfile.ZIP_DEFLATED) as z:
    for f in files + [os.path.join(OUT, "_preview_all.ogg"), readme,
                      os.path.join(OUT, "manifest.txt")]:
        z.write(f, os.path.join("wt_aircraft_alerts", os.path.basename(f)))
print(f"zip: {os.path.abspath(zp)}  {os.path.getsize(zp)/1024:.0f} KB")
print("ALL CHECKS PASSED")
