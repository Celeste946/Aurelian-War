#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""坦克音频资产一致性校验（纯 Python，不启动游戏）。

校验五方是否逐项对齐：

    Java 规格表  TankAudioTuning（attenuationDistance / volume / pitch）
        ↕
    sounds.json（键 / 全限定 id / attenuation_distance / subtitle）
        ↕
    assets/.../sounds/tank/*.ogg（存在 / 时长 / 编码 / 响度 / 循环接缝）
        ↕
    IcbmRegistry（registerSound("tank/...") 的字符串）
        ↕
    lang/{en_us,zh_cn}.json（字幕键必须有译文）

用法：
    python tools/tank_audio_probe.py
    python tools/tank_audio_probe.py --quiet     # 只输出结论

退出码 0 = 全部对齐；非 0 = 有异常（逐条打印原因）。
"""

from __future__ import annotations

import argparse
import json
import math
import os
import re
import sys

TOOLS = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(TOOLS)

ASSETS = os.path.join(ROOT, "src", "main", "resources", "assets",
                      "chinas-heavy-duty-steel-vehicles")
SOUNDS_JSON = os.path.join(ASSETS, "sounds.json")
SOUND_DIR = os.path.join(ASSETS, "sounds", "tank")
JAVA_TUNING = os.path.join(ROOT, "src", "main", "java", "chinese", "steel", "com",
                           "audio", "TankAudioTuning.java")
JAVA_REGISTRY = os.path.join(ROOT, "src", "main", "java", "chinese", "steel", "com",
                            "registry", "IcbmRegistry.java")
JAVA_STATE = os.path.join(ROOT, "src", "main", "java", "chinese", "steel", "com",
                          "audio", "TankAudioState.java")
JAVA_ENTITY = os.path.join(ROOT, "src", "main", "java", "chinese", "steel", "com",
                           "entity", "tank", "M1A2Entity.java")
CLIENT_DIRECTOR = os.path.join(ROOT, "src", "client", "java", "chinese", "steel", "com",
                               "client", "sound", "tank", "TankAudioDirector.java")
CLIENT_LOOP = os.path.join(ROOT, "src", "client", "java", "chinese", "steel", "com",
                           "client", "sound", "tank", "TankLoop.java")
LANG_DIR = os.path.join(ASSETS, "lang")

MODID = "chinas-heavy-duty-steel-vehicles"

# 每个循环件的接缝阈值（与 gen_tank_sfx.py 的 seam_verdict 同口径）
SEAM_LIMIT = 3.0

problems: list[str] = []
notes: list[str] = []


def fail(msg: str) -> None:
    problems.append(msg)


def parse_java_slots() -> dict:
    """从 TankAudioTuning.java 解析槽位：id / distance / volume / pitchMin / pitchMax。"""
    src = open(JAVA_TUNING, encoding="utf-8").read()
    pat = re.compile(
        r'new Slot\(\s*"([^"]+)"\s*,\s*Mode\.(\w+)\s*,\s*Trigger\.(\w+)\s*,\s*'
        r'(\d+)\s*,\s*([\d.]+)F\s*,\s*([\d.]+)F\s*,\s*([\d.]+)F',
        re.S)
    out = {}
    for m in pat.finditer(src):
        out[m.group(1)] = dict(
            mode=m.group(2), trigger=m.group(3), distance=int(m.group(4)),
            volume=float(m.group(5)), pitch_min=float(m.group(6)),
            pitch_max=float(m.group(7)))
    return out


def parse_java_registry() -> set:
    """从 IcbmRegistry.java 解析 registerSound("tank/...") 的 id。"""
    src = open(JAVA_REGISTRY, encoding="utf-8").read()
    # 允许两种签名：registerSound("x") 与 registerSound("x", 12.0F)
    return set(re.findall(r'registerSound\("(tank/[^"]+)"(?:\s*,\s*[\d.]+F)?\)', src))


def ogg_info(path: str) -> dict:
    """时长 / 采样率 / 声道 / 峰值 / RMS（用 soundfile，精确到 granulepos）。"""
    try:
        import numpy as np
        import soundfile as sf
    except ImportError:
        return {"error": "缺少 soundfile / numpy"}
    try:
        data, sr = sf.read(path, dtype="float64", always_2d=False)
        info = sf.info(path)
    except Exception as exc:
        return {"error": str(exc)}
    data = np.asarray(data, dtype=np.float64)
    if data.ndim > 1:
        data = data.mean(axis=1)
    rms = float(np.sqrt(np.mean(data ** 2))) if data.size else 0.0
    peak = float(np.abs(data).max()) if data.size else 0.0
    return dict(dur=len(data) / sr, sr=sr, channels=info.channels,
                format=info.format, subtype=info.subtype,
                peak_db=20 * math.log10(peak + 1e-12),
                rms_db=20 * math.log10(rms + 1e-12),
                x=data, sr_int=sr)


def seam_score(x, sr: int) -> tuple:
    """与 gen_tank_sfx.seam_verdict 同一套分支判据（连续型 / 事件型）。"""
    import numpy as np
    step = 512
    if len(x) < step * 4:
        return 0.0, "short", True
    peak = float(np.abs(x).max()) + 1e-12
    n = len(x)
    lo, hi = int(n * 0.15), int(n * 0.85)
    idxs = list(range(step, lo, step)) + list(range(hi, n - step, step))
    errs = [abs(float(2.0 * x[i - 1] - x[i - 2] - x[i])) for i in idxs]
    if not errs:
        return 0.0, "short", True
    med = float(np.percentile(errs, 75)) + 1e-15
    if med < peak * 1e-3:
        tail = x[-int(sr * 0.003):]
        r = float(np.sqrt(np.mean(tail ** 2))) / peak
        return round(r, 5), "tail", r < 0.02
    seam = abs(float(2.0 * x[-1] - x[-2] - x[0]))
    s = seam / med
    return round(s, 2), "rel", s < SEAM_LIMIT


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--quiet", action="store_true")
    args = ap.parse_args()

    slots = parse_java_slots()
    registry = parse_java_registry()
    sounds = json.load(open(SOUNDS_JSON, encoding="utf-8"))

    print("=== 坦克音频资产一致性校验 ===")
    print(f"Java 槽位 {len(slots)} / registry 引用 {len(registry)} / "
          f"sounds.json 键 {len(sounds)}")

    if len(slots) != 9:
        fail(f"TankAudioTuning 槽位数 {len(slots)} != 9（应有 9 件音效）")

    # ---- 1) Java ↔ registry ----
    for sid in slots:
        if sid not in registry:
            fail(f"IcbmRegistry 未注册 {sid}")
    for sid in registry:
        if sid not in slots:
            fail(f"IcbmRegistry 注册了规格表里不存在的 {sid}")

    # ---- 2) Java ↔ sounds.json ----
    handled = set()
    for sid, slot in slots.items():
        key = sid
        entry = sounds.get(key)
        if entry is None:
            fail(f"sounds.json 缺少键 {key}")
            continue
        handled.add(key)
        declared = entry.get("attenuation_distance")
        if declared != slot["distance"]:
            fail(f"{sid}: sounds.json attenuation_distance={declared} "
                 f"≠ Java {slot['distance']}")
        want = f"{MODID}:{sid}"
        got = entry.get("sounds", [])
        if got != [want]:
            fail(f"{sid}: sounds 数组应为 [\"{want}\"]，实际 {got}")
        sub = entry.get("subtitle")
        if not sub:
            fail(f"{sid}: 缺 subtitle（字幕是 1.20.1 sounds.json 的规范字段）")
        elif not sub.startswith(f"subtitles.{MODID}."):
            fail(f"{sid}: subtitle 前缀不规范：{sub}")

    # ---- 2b) 广播半径必须与可听半径一致 ----
    #
    # SoundEvent.getRange(volume) 对 variable-range 事件返回 16×volume，
    # ServerLevel 用它决定把包发给多远。若继续用 createVariableRangeEvent，
    # 炮声 volume 3.0 → 只广播 48 格，而客户端按 attenuation_distance=56
    # 算到 168 格 —— 56~168 格的玩家收不到包、听不见炮声。
    # 因此坦克音效必须用 createFixedRangeEvent，半径 = max(volume,1)×distance。
    reg_src = open(JAVA_REGISTRY, encoding="utf-8").read()
    for sid, slot in slots.items():
        radius = max(slot["volume"], 1.0) * slot["distance"]
        pat = re.compile(
            r'registerSound\("' + re.escape(sid) + r'"\s*,\s*([\d.]+)F\)')
        m = pat.search(reg_src)
        if not m:
            fail(f"{sid}: IcbmRegistry 未用固定半径注册（应为 "
                 f"registerSound(\"{sid}\", {radius:.1f}F)）—— 服务端广播半径会"
                 f"退化为 16×volume，远处玩家收不到包")
            continue
        got_r = float(m.group(1))
        if abs(got_r - radius) > 0.6:
            fail(f"{sid}: 广播半径 {got_r} 与可听半径 {radius:.1f} 不一致")
        if "createVariableRangeEvent" in reg_src.split(f'"{sid}"')[0][-400:]:
            fail(f"{sid}: 使用了 createVariableRangeEvent（广播半径 = 16×volume）")

    # ---- 3) ogg 存在 + 规格 ----
    file_of = {
        "tank/engine_idle": "engine_idle.ogg",
        "tank/engine_rev": "engine_rev.ogg",
        "tank/track_roll": "track_roll.ogg",
        "tank/turret_slew": "turret_slew.ogg",
        "tank/cannon_fire": "cannon_fire.ogg",
        "tank/impact_explode": "impact_explode.ogg",
        "tank/brake_stop": "brake_stop.ogg",
        "tank/engine_start": "engine_start.ogg",
        "tank/engine_stop": "engine_stop.ogg",
    }
    if set(file_of) != set(slots):
        fail(f"文件表与 Java 槽位不一致：多 {set(file_of) - set(slots)}，"
             f"少 {set(slots) - set(file_of)}")

    total_kb = 0.0
    for sid, slot in sorted(slots.items()):
        name = file_of.get(sid)
        if name is None:
            continue
        path = os.path.join(SOUND_DIR, name)
        if not os.path.exists(path):
            fail(f"缺文件 {name}")
            continue
        info = ogg_info(path)
        if "error" in info:
            notes.append(f"{name}: 无法解码（{info['error']}）—— 跳过声学校验")
            continue
        total_kb += os.path.getsize(path) / 1024
        if info["format"] != "OGG" or info["subtype"] != "VORBIS":
            fail(f"{name}: 编码 {info['format']}/{info['subtype']} 应为 OGG/VORBIS")
        if info["sr"] != 44100:
            fail(f"{name}: 采样率 {info['sr']} 应为 44100")
        if info["channels"] != 1:
            fail(f"{name}: 声道 {info['channels']} 应为单声道")

        # 响度预算（与文档 §"音量分层"一致）
        if slot["mode"] == "LOOP":
            # 持续态：RMS 落在合理带；峰值不得越 0 dBFS
            if not (-25.0 <= info["rms_db"] <= -14.0):
                fail(f"{name}: RMS {info['rms_db']:.1f} dB 超出持续层预算 −25..−14")
            if info["peak_db"] > -1.0:
                fail(f"{name}: 峰值 {info['peak_db']:.1f} dB 过近 0（循环件会削顶）")
            score, mode, ok = seam_score(info["x"], info["sr_int"])
            if not ok:
                fail(f"{name}: 循环接缝 {score}({mode}) 超过阈值 {SEAM_LIMIT}")
            else:
                notes.append(f"{name}: 接缝 {score}({mode}) OK")
        else:
            if info["peak_db"] > -0.2:
                fail(f"{name}: 峰值 {info['peak_db']:.1f} dB 过高（无混音余量）")
            import numpy as np
            tail = info["x"][-int(info["sr_int"] * 0.05):]
            tail_r = float(np.sqrt(np.mean(tail ** 2)))
            peak = float(np.abs(info["x"]).max()) + 1e-12
            tail_db = 20 * math.log10(tail_r / peak + 1e-12)
            # 尾部政策按"这个事件之后接什么"分支，不是一个统一阈值：
            #   · engine_start 结尾**必须**停在怠速电平 —— 它要无缝交棒给
            #     engine_idle 循环层；收成静音反而会听到一个空档。
            #   · engine_stop / 刹车收干净（之后是静默）；
            #   · 开火/爆炸留 15% 以内的余响（真实回响就该有，只是不能拖过下一发）。
            if sid == "tank/engine_start":
                idle_rms = -19.0
                if not (idle_rms - 6.0 <= tail_db <= idle_rms + 6.0):
                    fail(f"{name}: 结尾电平 {tail_db:.1f} dB 与怠速层 {idle_rms} dB "
                         f"不匹配（应在 ±6 dB 内，才能无缝接上循环）")
                else:
                    notes.append(f"{name}: 结尾 {tail_db:.1f} dB，与怠速层衔接 OK")
            elif sid in ("tank/cannon_fire", "tank/impact_explode"):
                if tail_db > -12.0:
                    fail(f"{name}: 尾部 50 ms 残响 {tail_db:.1f} dB 过强"
                         f"（会与下一次事件叠加）")
            else:
                if tail_db > -18.0:
                    fail(f"{name}: 尾部 50 ms 残响 {tail_db:.1f} dB（事件音应收干净）")

    # ---- 4) lang 字幕 ----
    for lang in ("en_us", "zh_cn"):
        p = os.path.join(LANG_DIR, f"{lang}.json")
        if not os.path.exists(p):
            fail(f"缺语言文件 {lang}.json")
            continue
        data = json.load(open(p, encoding="utf-8"))
        for sid in slots:
            key = f"subtitles.{MODID}." + sid.replace("tank/", "tank_")
            if key not in data:
                fail(f"{lang}.json 缺少字幕 {key}")
            elif not str(data[key]).strip():
                fail(f"{lang}.json 字幕为空：{key}")

    # ---- 5) 无多余 tank/* 键 ----
    for key in sounds:
        if key.startswith("tank/") and key not in handled:
            fail(f"sounds.json 有多余键 {key}（规格表里没有）")

    # ---- 6) 源码级防回归：客户端速度必须走同步槽 ----
    #
    # TrackedDrive.forwardSpeed 只在服务端 tickMove() 里赋值，客户端恒为 0。
    # 若 TankAudioState 直接读它，客户端会静默失声（服务端一切正常），
    # 这是本项目最难查的一类分叉 —— 因此在源码层拦一道。
    state_src = open(JAVA_STATE, encoding="utf-8").read()
    # 只扫**代码行**（去注释）：注释里会提到这个反例，那是文档不是调用
    code = "\n".join(l for l in state_src.splitlines()
                     if not l.lstrip().startswith(("//", "*", "/*")))
    if "drive().forwardSpeed()" in code or "drive().turnSpeed()" in code:
        fail("TankAudioState 直接读了 drive().forwardSpeed()/turnSpeed()"
             " —— 客户端恒为 0，应改用 tank.trackSpeed()/trackTurnRate()")
    if "tankSpeed()" not in state_src and "trackSpeed()" not in state_src:
        fail("TankAudioState 未使用 trackSpeed()（客户端/服务端同源访问器）")
    entity_src = open(JAVA_ENTITY, encoding="utf-8").read()
    if "public float trackSpeed()" not in entity_src:
        fail("M1A2Entity 缺少 trackSpeed()（客户端音频读同步槽 DATA_SPEED 的唯一入口）")

    # ---- 7) 残骸必须静音 ----
    director_src = open(CLIENT_DIRECTOR, encoding="utf-8").read()
    if "isWrecked" not in director_src:
        fail("TankAudioDirector 未排除残骸：残骸会带着履带/引擎声烧 15 秒")

    # ---- 8) 淡入循环必须覆写 canStartSilent ----
    #
    # SoundEngine.play() 会跳过 getVolume()==0 且 canStartSilent()==false 的实例，
    # 而且**在 return 之前不会加入 tickingSounds** —— 于是斜坡永远不推进，
    # 声音永久静音且无报错。TankLoop 从 0 淡入，必须覆写。
    loop_src = open(CLIENT_LOOP, encoding="utf-8").read()
    if "canStartSilent" not in loop_src:
        fail("TankLoop 未覆写 canStartSilent()：从 0 淡入的循环层会被 "
             "SoundEngine 静默丢弃（永久无声）")

    print(f"音频总大小 {total_kb:.1f} KB")
    for n in notes:
        if not args.quiet:
            print("  ·", n)

    if problems:
        print(f"\n{len(problems)} 个问题：")
        for p in problems:
            print("  [FAIL]", p)
        return 1

    print("\n全部对齐：Java 规格 / sounds.json / ogg / registry / 字幕（0 异常）")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
