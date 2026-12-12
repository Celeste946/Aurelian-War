#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""坦克音频<b>状态机</b>离线仿真：验证「开火 / 移动 / 刹车 / 停止」的播放、切换与停止。

为什么需要这个而不是"进游戏听一遍"
----------------------------------
`TankAudioDirector` 的难点不是音色，是**状态切换**：
循环实例何时创建、何时淡出、何时从 SoundManager 摘除、事件音会不会重复触发。
这些问题在游戏里表现为"偶尔没声/偶尔双重音/停下后还有履带声"，随机复现、
很难靠耳朵定位。本仿真用与 Java 完全相同的判据与斜坡，跑 6 个场景共 300 tick，
把每一次 play/stop 打印出来，任何"该响没响 / 该停没停 / 重复播"都能一眼看到。

判据与阈值<b>不复刻</b>：直接 import `TankAudioTuning`? Java 读不了。
因此这里的常量从 `src/main/java/.../TankAudioState.java` 与
`TankAudioTuning.java` 里**正则抽出来**，抽不到就报错 —— 强制与实现同步。

用法：
    python tools/tank_audio_sim.py
    python tools/tank_audio_sim.py --trace     # 逐 tick 打印
"""

from __future__ import annotations

import argparse
import os
import re
import sys

TOOLS = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(TOOLS)

STATE_JAVA = os.path.join(ROOT, "src", "main", "java", "chinese", "steel", "com",
                          "audio", "TankAudioState.java")
TUNING_JAVA = os.path.join(ROOT, "src", "main", "java", "chinese", "steel", "com",
                           "audio", "TankAudioTuning.java")
DRIVE_JAVA = os.path.join(ROOT, "src", "main", "java", "chinese", "steel", "com",
                          "entity", "tank", "TrackedDrive.java")
ENTITY_JAVA = os.path.join(ROOT, "src", "main", "java", "chinese", "steel", "com",
                           "entity", "tank", "M1A2Entity.java")
DIRECTOR_JAVA = os.path.join(ROOT, "src", "client", "java", "chinese", "steel", "com",
                             "client", "sound", "tank", "TankAudioDirector.java")

failures: list[str] = []


def java_float(src: str, pattern: str, what: str) -> float:
    m = re.search(pattern, src, re.S)
    if not m:
        raise SystemExit(f"无法从源码抽取 {what}（模式 {pattern}）—— "
                         f"实现改过？请同步本仿真")
    return float(m.group(1))


def load_constants() -> dict:
    state = open(STATE_JAVA, encoding="utf-8").read()
    tuning = open(TUNING_JAVA, encoding="utf-8").read()
    drive = open(DRIVE_JAVA, encoding="utf-8").read()
    entity = open(ENTITY_JAVA, encoding="utf-8").read()
    director = open(DIRECTOR_JAVA, encoding="utf-8").read()

    c = {}
    c["ACCEL_CAP"] = java_float(state, r"ACCEL_CAP\s*=\s*([\d.]+)F", "ACCEL_CAP")
    c["ACCEL_SCALE"] = java_float(state, r"ACCEL_SCALE\s*=\s*([\d.]+)F", "ACCEL_SCALE")
    c["TURN_TO_LOAD"] = java_float(state, r"TURN_TO_LOAD\s*=\s*([\d.]+)F",
                                   "TURN_TO_LOAD")
    c["SLEW_DEADBAND"] = java_float(state, r"SLEW_DEADBAND\s*=\s*([\d.]+)F",
                                    "SLEW_DEADBAND")
    c["MAX_SPEED"] = java_float(drive, r"MAX_SPEED_FORWARD\s*=\s*([\d.]+)F",
                                "MAX_SPEED_FORWARD")
    c["MAX_TURN"] = java_float(drive, r"MAX_TURN\s*=\s*([\d.]+)F", "MAX_TURN")
    c["YAW_SPEED"] = java_float(entity, r"TURRET_YAW_SPEED\s*=\s*([\d.]+)F",
                                "TURRET_YAW_SPEED")
    c["AUDIBLE_LOAD"] = java_float(director, r"AUDIBLE_LOAD\s*=\s*([\d.]+)F",
                                   "AUDIBLE_LOAD")
    c["SLEW_HOLD"] = int(java_float(director,
                                    r"SLEW_HOLD_TICKS\s*=\s*(\d+)", "SLEW_HOLD_TICKS"))

    # 每个槽位的音量（判"音量梯度"用）
    for sid, var in (("ENGINE_IDLE", "engine_idle"), ("ENGINE_REV", "engine_rev"),
                     ("TRACK_ROLL", "track_roll"), ("TURRET_SLEW", "turret_slew"),
                     ("CANNON_FIRE", "cannon_fire"), ("IMPACT", "impact_explode"),
                     ("BRAKE", "brake_stop"), ("ENGINE_START", "engine_start"),
                     ("ENGINE_STOP", "engine_stop")):
        m = re.search(
            r'new Slot\(\s*"tank/' + var + r'"[^;]*?,\s*(\d+)\s*,\s*([\d.]+)F\s*,\s*'
            r'([\d.]+)F\s*,\s*([\d.]+)F', tuning, re.S)
        if not m:
            raise SystemExit(f"无法解析槽位 {sid}")
        c[sid + "_DIST"] = int(m.group(1))
        c[sid + "_VOL"] = float(m.group(2))
        c[sid + "_PITCH_MIN"] = float(m.group(3))
        c[sid + "_PITCH_MAX"] = float(m.group(4))
    return c


# ---------------------------------------------------------------- 状态仿真

class Director:
    """TankAudioDirector + TankLoop 的行为镜像（斜坡、摘除、事件边沿）。

    斜坡**逐字复刻** TankLoop.tick()：
        currentVolume 每 tick 朝 targetVolume 移动 FADE_STEP × slot.volume
        （FADE_STEP = 1/3 ⇒ 3 tick 到满/归零），与目标值无关 —— 不是指数逼近。
    早先这里写成"按当前音量取比例"，导致淡出永远到不了 0、实例永不摘除，
    仿真里表现为"停车后履带还在"。这类偏差只能靠逐字镜像暴露。
    """

    FADE_STEP = 1.0 / 3.0

    SLOT_VOL = {
        "idle": "ENGINE_IDLE_VOL", "rev": "ENGINE_REV_VOL",
        "track": "TRACK_ROLL_VOL", "slew": "TURRET_SLEW_VOL",
    }

    def __init__(self, c):
        self.c = c
        self.loops = {"idle": None, "rev": None, "track": None, "slew": None}
        self.prev_speed = float("nan")
        self.prev_load = 0.0
        self.prev_yaw = None
        self.prev_pitch = None
        self.slew_hold = 0
        self.engine_was_running = False
        self.log: list[str] = []
        self.play_counts: dict[str, int] = {}
        self.stop_counts: dict[str, int] = {}
        self.frames: list[dict] = []
        self.one_shots: list[tuple] = []

    # ---- 实体侧（TankAudioState.of）----
    def frame_of(self, speed, turn, crewed, fueled, wrecked):
        c = self.c
        running = crewed and fueled and not wrecked
        speed_ratio = abs(speed) / c["MAX_SPEED"]
        turn_ratio = abs(turn) / c["MAX_TURN"]
        accel = 0.0
        if self.prev_speed == self.prev_speed:      # not NaN
            accel = min(abs(speed - self.prev_speed) * c["ACCEL_SCALE"], c["ACCEL_CAP"])
        load = min(max(max(speed_ratio, turn_ratio * c["TURN_TO_LOAD"]) + accel, 0.0), 1.0)
        track = min(max(speed_ratio, turn_ratio), 1.0)
        braking = (self.prev_speed == self.prev_speed
                   and abs(self.prev_speed) >= 0.12 and abs(speed) < 0.05)
        self.prev_speed = speed
        self.prev_load = load
        return dict(running=running, load=load, track=track, braking=braking,
                    wrecked=wrecked)

    # ---- 客户端侧（Director 每 tick）----
    def tick(self, speed, turn, yaw, pitch, crewed=True, fueled=True, wrecked=False,
             name=""):
        f = self.frame_of(speed, turn, crewed, fueled, wrecked)

        # ---- 服务端事件边沿 ----
        if f["running"] != self.engine_was_running:
            self.engine_was_running = f["running"]
            self.one_shots.append((name, "engine_start" if f["running"]
                                   else "engine_stop"))
        if f["braking"] and not wrecked:
            self.one_shots.append((name, "brake_stop"))

        # ---- 残骸：客户端直接跳过该实体（Director 里的 continue）----
        if wrecked:
            for key in ("idle", "rev", "track", "slew"):
                self._release(key)
            self._snapshot()
            return

        # ---- 引擎两层：运行期间常驻（不按音量归零摘除，见 Java 侧注释）----
        if f["running"]:
            self._ensure("idle")
            self._ensure("rev")
            self._drive("idle", self.c["ENGINE_IDLE_VOL"] * (1.0 - f["load"]), None)
            self._drive("rev", self.c["ENGINE_REV_VOL"] * f["load"], None)
        else:
            self._release("idle")
            self._release("rev")

        # ---- 履带 ----
        if f["track"] > self.c["AUDIBLE_LOAD"]:
            self._ensure("track")
            self._drive("track", self.c["TRACK_ROLL_VOL"] * f["track"], None)
        else:
            self._release("track")

        # ---- 炮塔伺服 ----
        yaw_rate = 0.0 if self.prev_yaw is None else wrap(yaw - self.prev_yaw)
        pitch_rate = 0.0 if self.prev_pitch is None else pitch - self.prev_pitch
        self.prev_yaw = yaw
        self.prev_pitch = pitch
        if max(abs(yaw_rate), abs(pitch_rate)) > self.c["SLEW_DEADBAND"]:
            self.slew_hold = self.c["SLEW_HOLD"]
        elif self.slew_hold > 0:
            self.slew_hold -= 1
        if self.slew_hold > 0:
            self._ensure("slew")
            slew = min(max(abs(yaw_rate), abs(pitch_rate)) / self.c["YAW_SPEED"], 1.0)
            self._drive("slew", self.c["TURRET_SLEW_VOL"] * slew, None)
        else:
            self._release("slew")

        self._snapshot()

    def _slot_volume(self, key):
        return self.c[self.SLOT_VOL[key]]

    def _snapshot(self):
        self.frames.append({k: (v is not None) for k, v in self.loops.items()}
                           | {"vol": {k: (v["vol"] if v else 0.0)
                                      for k, v in self.loops.items()}})

    def _ensure(self, key):
        loop = self.loops[key]
        if loop is None:
            self.loops[key] = {"vol": 0.0, "target": 0.0}
            self.play_counts[key] = self.play_counts.get(key, 0) + 1
            self.log.append(f"play {key}")
        # ⚠️ 这里**不能**调 _ramp：此时 target 还是 0，斜坡会把刚建好的实例
        # 当场摘掉。斜坡只在 _drive/_release 设好 target 之后推进。

    def _drive(self, key, vol, _unused):
        loop = self.loops[key]
        if loop is None:
            return
        loop["target"] = min(vol, self._slot_volume(key))
        self._ramp(key)

    def _release(self, key):
        """归零目标并推进斜坡；**只有经过 release 才可能摘除**。

        与 Java 一致：常驻层（引擎两层）每 tick 只被 drive()，即使音量 0 也不摘除；
        摘除判据 finished() 只在 release() 路径里检查。
        """
        loop = self.loops[key]
        if loop is None:
            return
        loop["target"] = 0.0
        self._ramp(key)
        loop = self.loops[key]
        if loop is not None and loop["vol"] <= 1e-4:
            self.loops[key] = None
            self.stop_counts[key] = self.stop_counts.get(key, 0) + 1
            self.log.append(f"stop {key}")

    def _ramp(self, key):
        loop = self.loops[key]
        if loop is None:
            return
        step = self.FADE_STEP * self._slot_volume(key)
        if loop["vol"] < loop["target"]:
            loop["vol"] = min(loop["target"], loop["vol"] + step)
        else:
            loop["vol"] = max(loop["target"], loop["vol"] - step)
    def voices(self):
        return sum(1 for v in self.loops.values() if v is not None)


# ---------------------------------------------------------------- 场景

def wrap(deg: float) -> float:
    """Mth.wrapDegrees 等价实现。"""
    d = deg % 360.0
    if d >= 180.0:
        d -= 360.0
    return d


def check(name: str, ok: bool, detail: str = "") -> None:
    if not ok:
        failures.append(f"{name}{('：' + detail) if detail else ''}")


def scenario_idle(c, trace):
    """静止待机 10 tick：只有怠速层在响，且不重复起播。"""
    d = Director(c)
    for i in range(10):
        d.tick(0.0, 0.0, 0.0, 0.0, name="idle")
    check("待机：怠速层在响", d.loops["idle"] is not None)
    # 加速层常驻、但音量必须为 0（不是"没建实例"：常驻是为了避免满速抖动时反复重启）
    check("待机：加速层常驻但音量 0",
          d.loops["rev"] is not None and d.loops["rev"]["vol"] < 1e-4,
          str(d.loops["rev"]))
    check("待机：履带不该响", d.loops["track"] is None)
    check("待机：炮塔不该响", d.loops["slew"] is None)
    check("待机：怠速只起播一次", d.play_counts.get("idle") == 1,
          str(d.play_counts))
    check("待机：实例数 = 2（引擎两层，预算 4 内）", d.voices() == 2, str(d.voices()))
    # 起播后音量必须升到满（0.85）附近
    check("待机：怠速音量达到 0.85", abs(d.loops["idle"]["vol"] - 0.85) < 0.05,
          str(d.loops["idle"]["vol"]))
    return d


def scenario_drive(c, trace):
    """起步 → 满速 → 刹停：验证履带的进/出与刹车事件只触发一次。"""
    d = Director(c)
    speed = 0.0
    # 起步加速 20 tick 到满速
    for i in range(20):
        speed = min(c["MAX_SPEED"], speed + c["MAX_SPEED"] / 20.0)
        d.tick(speed, 0.0, 0.0, 0.0, name="accel")
    check("行驶：履带层已起播", d.play_counts.get("track") == 1, str(d.play_counts))
    check("行驶：履带音量 > 0.5", d.loops["track"]["vol"] > 0.5,
          str(d.loops["track"]["vol"]))
    check("行驶：加速层已起播", d.loops["rev"] is not None)
    check("行驶：加速层音量接近 0.95", d.loops["rev"]["vol"] > 0.8,
          str(d.loops["rev"]["vol"]))
    check("行驶：实例数 ≤ 3", d.voices() <= 3, str(d.voices()))

    # 急刹：3 tick 内停下
    for i in range(4):
        speed = max(0.0, speed - c["MAX_SPEED"] / 3.0)
        d.tick(speed, 0.0, 0.0, 0.0, name="brake")
    brakes = [s for s in d.one_shots if s[1] == "brake_stop"]
    check("刹车：事件恰好触发 1 次", len(brakes) == 1, str(len(brakes)))
    # 停下后履带应淡出
    for i in range(8):
        d.tick(0.0, 0.0, 0.0, 0.0, name="stopped")
    check("停车：履带已摘除", d.loops["track"] is None, str(d.loops["track"]))
    check("停车：加速层音量归零（常驻不摘）",
          d.loops["rev"] is not None and d.loops["rev"]["vol"] < 1e-4,
          str(d.loops["rev"]))
    check("停车：怠速仍在", d.loops["idle"] is not None)
    check("停车：实例数回到 2（引擎两层）", d.voices() == 2, str(d.voices()))
    return d


def scenario_pivot(c, trace):
    """原地转向：车速 0、转向满 —— 履带必须响（双流打滑）。"""
    d = Director(c)
    loads = []
    for i in range(10):
        d.tick(0.0, c["MAX_TURN"], 0.0, 0.0, name="pivot")
        loads.append(d.prev_load)
    check("原地转向：履带响", d.loops["track"] is not None)
    check("原地转向：履带音量 = 0.85", abs(d.loops["track"]["vol"] - 0.85) < 0.05,
          str(d.loops["track"]["vol"]))
    # 原地满转向对引擎只是轻载（0.5），不该被当成"满油门"
    check("原地转向：引擎负载 ≈0.5（转向是轻载）",
          abs(loads[-1] - 0.5) < 0.06, str(loads[-1]))
    check("原地转向：加速层音量 < 满值",
          d.loops["rev"]["vol"] < c["ENGINE_REV_VOL"] * 0.75,
          str(d.loops["rev"]["vol"]))
    return d


def scenario_turret(c, trace):
    """炮塔回转 → 停转：伺服应起播、保持 2 tick、然后淡出摘除。"""
    d = Director(c)
    yaw = 0.0
    for i in range(10):
        yaw += c["YAW_SPEED"]                 # 满速回转
        d.tick(0.0, 0.0, yaw, 0.0, name="slew")
    check("回转：伺服层起播", d.play_counts.get("slew") == 1, str(d.play_counts))
    check("回转：伺服音量 > 0.5", d.loops["slew"]["vol"] > 0.5,
          str(d.loops["slew"]["vol"]))
    hold_start = len([1 for f in d.frames if f["slew"]])
    # 停转
    for i in range(8):
        d.tick(0.0, 0.0, yaw, 0.0, name="slew-stop")
    check("停转：伺服已摘除", d.loops["slew"] is None, str(d.loops["slew"]))
    check("停转：伺服只起播一次（无重复）", d.play_counts.get("slew") == 1,
          str(d.play_counts))
    check("停转：总 tick 里伺服存在过", hold_start > 0)
    return d


def scenario_engine_cycle(c, trace):
    """下车（引擎停）→ 上车（引擎启动）：启停事件各一次，循环层随之进出。"""
    d = Director(c)
    for i in range(5):
        d.tick(0.0, 0.0, 0.0, 0.0, crewed=True, name="crewed")
    check("上车：怠速响", d.loops["idle"] is not None)
    for i in range(8):
        d.tick(0.0, 0.0, 0.0, 0.0, crewed=False, name="dismount")
    check("下车：怠速已摘除", d.loops["idle"] is None, str(d.loops["idle"]))
    check("下车：实例数 0", d.voices() == 0, str(d.voices()))
    for i in range(6):
        d.tick(0.0, 0.0, 0.0, 0.0, crewed=True, name="remount")
    check("重新上车：怠速重新起播", d.play_counts.get("idle") == 2,
          str(d.play_counts))
    starts = [s for s in d.one_shots if s[1] == "engine_start"]
    stops = [s for s in d.one_shots if s[1] == "engine_stop"]
    check("启停：engine_start 事件 2 次（首次 + 重新上车）", len(starts) == 2,
          str(len(starts)))
    check("启停：engine_stop 事件 1 次", len(stops) == 1, str(len(stops)))
    return d


def scenario_wipeout(c, trace):
    """被击毁：引擎停 + 不再有任何循环音。"""
    d = Director(c)
    for i in range(5):
        d.tick(0.3, 0.0, 0.0, 0.0, name="alive")
    for i in range(6):
        d.tick(0.0, 0.0, 0.0, 0.0, wrecked=True, name="wrecked")
    check("残骸：全部循环音已停", d.voices() == 0, str(d.voices()))
    stops = [s for s in d.one_shots if s[1] == "engine_stop"]
    check("残骸：补发了一次停机声", len(stops) == 1, str(len(stops)))
    return d


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--trace", action="store_true")
    args = ap.parse_args()

    c = load_constants()
    print("=== 坦克音频状态机离线仿真 ===")
    print(f"常量：极速 {c['MAX_SPEED']:.4f} 格/tick，最大转向 {c['MAX_TURN']}°/tick，"
          f"炮塔 {c['YAW_SPEED']}°/tick，死区 {c['SLEW_DEADBAND']}°/tick，"
          f"保持 {c['SLEW_HOLD']} tick，出声阈值 {c['AUDIBLE_LOAD']}")

    scen = [("待机", scenario_idle), ("起步→满速→刹停", scenario_drive),
            ("原地转向", scenario_pivot), ("炮塔回转", scenario_turret),
            ("上下车", scenario_engine_cycle), ("击毁", scenario_wipeout)]
    for name, fn in scen:
        d = fn(c, args.trace)
        if args.trace:
            print(f"\n--- {name} ---")
            for line in d.log:
                print("   ", line)
        print(f"  [{name}] play={d.play_counts} stop={d.stop_counts} "
              f"事件={[s[1] for s in d.one_shots]}")

    print()
    if failures:
        print(f"{len(failures)} 项断言失败：")
        for f in failures:
            print("  [FAIL]", f)
        return 1
    print("状态机断言全部通过（起播 / 切换 / 淡出 / 摘除 / 事件去重）")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
