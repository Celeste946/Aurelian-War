# -*- coding: utf-8 -*-
"""End-to-end check: registry constant -> sounds.json key -> ogg inside the JAR.

Catches the three ways this integration can silently fail:
  1. a SoundEvent registered without a sounds.json key -> silence, no log line
  2. a sounds.json entry pointing at a missing .ogg -> "Unable to play unknown soundEvent"
  3. an .ogg present but never referenced -> dead weight
"""
import glob
import json
import re
import zipfile

jar = [p for p in glob.glob("build/libs/*.jar") if "sources" not in p][0]
print("jar:", jar)

REG = "src/main/java/chinese/steel/com/registry/IcbmRegistry.java"
src = open(REG, encoding="utf-8").read()

# AIRCRAFT_* = registerSound("warn/aircraft/voice/xxx")
pair = re.findall(
    r'(AIRCRAFT_[A-Z_]+)\s*=\s*\n?\s*registerSound\("(warn/aircraft/voice/[a-z_]+)"\)',
    src)
print(f"registry constants: {len(pair)}")
assert len(pair) == 19, len(pair)

with zipfile.ZipFile(jar) as z:
    names = set(z.namelist())
    sj = json.loads(z.read(
        "assets/chinas-heavy-duty-steel-vehicles/sounds.json").decode("utf-8"))
    oggs = {n for n in names
            if "/sounds/warn/aircraft/voice/" in n and n.endswith(".ogg")}
    classes = [n for n in names if "AircraftAlertSound" in n]

    print(f"sounds.json keys: {len(sj)}   aircraft voice ogg: {len(oggs)}")
    print(f"compiled class(es): {classes}")

    bad = 0
    print(f"\n{'constant':<24}{'event id':<34}{'json':<6}{'ogg':<6}")
    for const, path in pair:
        entry = sj.get(path)
        ref = entry["sounds"][0].split(":", 1)[1] if entry else None
        ogg = f"assets/chinas-heavy-duty-steel-vehicles/sounds/{ref}.ogg" if ref else None
        has_json = entry is not None
        has_ogg = ogg in names
        if not (has_json and has_ogg):
            bad += 1
        print(f"{const:<24}{path:<34}{'ok' if has_json else 'MISS':<6}"
              f"{'ok' if has_ogg else 'MISS':<6}")

    # subtitle keys must exist in both languages
    lang = {}
    for loc in ("en_us", "zh_cn"):
        lang[loc] = json.loads(z.read(
            f"assets/chinas-heavy-duty-steel-vehicles/lang/{loc}.json").decode("utf-8"))
    missing_sub = []
    for path, entry in sj.items():
        if not path.startswith("warn/aircraft/voice/"):
            continue
        key = entry.get("subtitle")
        for loc, table in lang.items():
            if key not in table:
                missing_sub.append((loc, key))
    print(f"\nmissing subtitle keys: {missing_sub if missing_sub else 'none'}")

    unused = {n for n in oggs
              if n.split("sounds/", 1)[1][:-4] not in sj}
    print(f"orphan ogg (no json key): {sorted(unused) if unused else 'none'}")

ok = bad == 0 and not missing_sub and not unused and classes
print(f"\nverdict: {'PASS' if ok else 'FAIL'}")
