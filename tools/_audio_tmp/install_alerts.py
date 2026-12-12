# -*- coding: utf-8 -*-
"""Install the aircraft alert callouts into the mod resource tree.

Uses the first-generation encodes (wt_aircraft_alerts/*.ogg) rather than the
re-split copies: the split proves separability, but those are a second Vorbis
pass over a file that was already Vorbis. Same audio, one less transcode.
"""
import os
import shutil

import numpy as np
import soundfile as sf

SRC = "wt_aircraft_alerts"
DST = ("src/main/resources/assets/chinas-heavy-duty-steel-vehicles/"
       "sounds/warn/aircraft/voice")

MAP = [
    ("warn_pull_up", "pull_up"),
    ("warn_terrain", "terrain"),
    ("warn_stall", "stall"),
    ("warn_missile", "missile"),
    ("warn_radar_lock", "radar_lock"),
    ("warn_fire", "fire"),
    ("warn_overspeed", "overspeed"),
    ("warn_altitude", "altitude"),
    ("sys_eject", "eject"),
    ("sys_gear", "gear"),
    ("sys_flaps", "flaps"),
    ("sys_ammo_out", "ammo_out"),
    ("sys_reloading", "reloading"),
    ("sys_fuel_low", "fuel_low"),
    ("sys_bingo", "bingo"),
    ("sys_overheat", "overheat"),
    ("sys_enemy_six", "enemy_six"),
    ("sys_target_destroyed", "target_destroyed"),
    ("flavor_wing_hole", "wing_hole"),
]

os.makedirs(DST, exist_ok=True)

print(f"{'src':<24}{'-> dst':<22}{'dur':>7}{'peak':>7}{'size':>8}")
for src_id, dst_id in MAP:
    src = os.path.join(SRC, src_id + ".ogg")
    dst = os.path.join(DST, dst_id + ".ogg")
    shutil.copyfile(src, dst)
    d, sr = sf.read(dst, dtype="float32")
    info = sf.info(dst)
    assert info.samplerate == 44100 and info.channels == 1
    assert info.subtype == "VORBIS"
    print(f"{src_id:<24}{dst_id:<22}{info.duration:7.2f}"
          f"{np.abs(d).max():7.3f}{os.path.getsize(dst)//1024:7d}K")

print(f"\ninstalled {len(MAP)} files -> {DST}")
