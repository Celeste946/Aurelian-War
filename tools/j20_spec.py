#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""从 FlightSpec.java 解析机型参数 —— 仿真脚本的唯一真源。

背景：旧的一套 j20_*_sim.py 各自在文件头硬抄一份 FlightModel 常量，改一个数就
全家漂移（架构文档 §12.3 记录过：MAX_THRUST 0.075 vs 0.090、RATE_PITCH_MAX
1.60 vs 2.80、STALL_AOA_DEG 已删除但脚本还在跑）。2026-11-01 重构把机型数据
收进 FlightSpec 之后，仿真也改成解析源码，物理常数只有一处定义。

用法：
    from j20_spec import J20
    J20["liftK"]          # -> 0.166
    J20.aero["liftK"]     # 分组访问

解析方式是「去掉行注释 → 按顶层逗号切分 → 按声明顺序对号入座」，
因此 FlightSpec.java 里的字段顺序就是契约（record 的组件顺序本来就是契约）。
"""
import os
import re

_SPEC_PATH = os.path.join(
    os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
    "src", "main", "java", "chinese", "steel", "com", "entity", "FlightSpec.java")

# record 组件顺序（与 FlightSpec.java 的声明严格一致）
GROUPS = {
    "aero": ["maxThrust", "abThrustMult", "maxSpeed", "liftK", "liftSlope",
             "clLinearMax", "clMax", "cdPostStall", "dragK", "cd0", "inducedK",
             "cdGear", "wingIncidenceDeg"],
    "handling": ["controlRefSpeed", "authorityMin", "liftAuthSpeedRef",
                 "ratePitchMax", "rateRollMax", "rateYawMax", "rateResponse",
                 "stabPitch", "stabYaw", "yawDamp", "maxBankDeg", "bankPerSpeed",
                 "minBankLimitDeg", "bankGain", "bankDamp", "rateRollApproach",
                 "rateYawTurnMax", "coordMinSpeed"],
    "limits": ["maxLoadFactor", "stallSpeed", "compRollRateRef"],
    "ground": ["frictionRoll", "frictionIdle", "parkingFriction", "steer",
               "maxPitchDeg", "pitchRate", "pitchLevel", "rotateSpeed",
               "rotateFullSpeed", "liftOffSpeed", "liftOffReleaseSpeed",
               "thrustScale"],
}


def _strip_comments(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return re.sub(r"//[^\n]*", "", text)


def _split_top_level(text):
    parts, depth, buf = [], 0, []
    for ch in text:
        if ch in "([{":
            depth += 1
        elif ch in ")]}":
            depth -= 1
        if ch == "," and depth == 0:
            parts.append("".join(buf).strip())
            buf = []
        else:
            buf.append(ch)
    tail = "".join(buf).strip()
    if tail:
        parts.append(tail)
    return parts


def _numbers(call_text, count):
    """取 new X(a, b, c) 括号内的数值（按出现顺序）。"""
    inner = call_text[call_text.index("(") + 1: call_text.rindex(")")]
    vals = re.findall(r"-?\d+\.?\d*[fFdD]?", inner)
    if len(vals) != count:
        raise ValueError("期望 %d 个参数，实际 %d 个：%s" % (count, len(vals), inner))
    return [float(v.rstrip("fFdD")) for v in vals]


def load(spec_name="J20"):
    with open(_SPEC_PATH, encoding="utf-8") as f:
        src = _strip_comments(f.read())
    anchor = "FlightSpec " + spec_name + " = new FlightSpec("
    start = src.index(anchor) + len(anchor) - 1          # 指向 '('
    depth, end = 0, None
    for i in range(start, len(src)):
        if src[i] == "(":
            depth += 1
        elif src[i] == ")":
            depth -= 1
            if depth == 0:
                end = i + 1
                break
    args = _split_top_level(src[start + 1:end - 1])
    if len(args) != len(GROUPS):
        raise ValueError("FlightSpec 构造参数个数不符：%d" % len(args))

    out = {}
    for arg, (group, names) in zip(args, GROUPS.items()):
        nums = _numbers(arg, len(names))
        out[group] = dict(zip(names, nums))
        for k, v in out[group].items():
            out[k] = v
    return out


class _Spec(dict):
    def __getattr__(self, item):
        try:
            return self[item]
        except KeyError:
            raise AttributeError(item)


J20 = _Spec(load("J20"))
GRAVITY = 0.060          # FlightModel.GRAVITY：世界参数，不随机型变化


if __name__ == "__main__":
    for g, names in GROUPS.items():
        print("[%s]" % g)
        for n in names:
            print("  %-22s %s" % (n, J20[g][n]))
