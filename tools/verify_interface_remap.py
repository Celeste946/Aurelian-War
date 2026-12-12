#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""verify_interface_remap.py —— 自定义接口的 remap 安全回归（零第三方依赖）。

<h2>为什么需要</h2>
2026-11-07 服务器崩溃：
    AbstractMethodError: J20Entity does not define or inherit
    'abstract Vec3 getDeltaMovement()' of interface FlightBody

根因不是逻辑错误，而是 **Loom remap**：自定义接口 `FlightBody` 声明了与
`net.minecraft.world.entity.Entity` 同名的方法。源码编译期继承实现看起来成立；
remap 后 `Entity.getDeltaMovement` 变成 `method_18798`，而自定义接口不在 MC
映射表里、方法名保持 `getDeltaMovement` —— 运行期 JVM 在实现类方法表里找不到
同名方法，直接抛 `AbstractMethodError`。离线 harness 跑未 remap 的 class 文件，
完全发现不了。

<h2>本脚本检查什么</h2>
1. 源码里所有 `public interface` 的抽象方法名，不得落在 MC 常用 API 黑名单；
2. `<实现类> implements <接口>` 时，接口的每个抽象方法都必须由实现类**自己声明**
   （不能靠继承 MC 父类 —— remap 后继承的方法名对不上）；
3. remapped JAR 里接口的方法名与源码一致、实现类方法名与接口逐一对齐；
4. `FlightModel` 的 `invokeinterface` 目标方法都存在于对应接口。

运行：python tools/verify_interface_remap.py
"""
import os
import re
import subprocess
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
MAIN = os.path.join(ROOT, "src", "main", "java")
NS = "chinas-heavy-duty-steel-vehicles"
JAR = os.path.join(ROOT, "build", "libs", NS + "-1.0.0.jar")
JAVAP = os.path.join(os.environ.get("JAVA_HOME", "E:/java-25"), "bin", "javap")
if not os.path.isfile(JAVAP):
    JAVAP = "javap"

FAILURES = []

# MC Entity / Level / Player 常用 API（源码层 Mojang 名）。
# 命中的自定义接口方法在 remap 后必然与继承实现脱节。
MC_NAMES = {
    "getX", "getY", "getZ", "getYRot", "getXRot", "setYRot", "setXRot",
    "getDeltaMovement", "setDeltaMovement", "move", "onGround", "setOnGround",
    "position", "level", "isRemoved", "blockPosition", "getBoundingBox",
    "getBoundingBoxForCulling", "getBbWidth", "getBbHeight", "setPos", "setPosRaw",
    "getLookAngle", "getViewVector", "getEyePosition", "getEyeHeight",
    "getVehicle", "getRootVehicle", "getPassengers", "startRiding", "stopRiding",
    "isAlive", "hurt", "kill", "discard", "remove", "getUUID", "getId", "setId",
    "tick", "isPickable", "isPushable", "canBeCollidedWith", "getType", "getName",
    "getDisplayName", "isSpectator", "isCreative", "isShiftKeyDown", "isCrouching",
    "isSprinting", "isSwimming", "isFallFlying", "isInWater", "isInLava",
    "isOnFire", "getAirSupply", "setAirSupply", "getMaxAirSupply",
    "getArmorSlots", "getItemBySlot", "setItemSlot", "getLuck", "getAttribute",
    "getAttributes", "getData", "setData", "getEntityData", "isSilent",
    "setSilent", "isNoGravity", "setNoGravity", "hasGlowingTag", "setGlowingTag",
    "shouldRenderAtSqrDistance", "getDirection", "getMotionDirection", "getForward",
    "getPose", "setPose", "isInvisible", "setInvisible", "isGlowing", "setGlowing",
    "getTeam", "setTeam", "getTags", "addTag", "removeTag", "getCustomName",
    "setCustomName", "hasCustomName", "isCustomNameVisible",
}


def check(cond, label, detail=""):
    print("[%s] %s%s" % ("PASS" if cond else "FAIL", label,
                         ("  -- " + detail) if detail and not cond else ""))
    if not cond:
        FAILURES.append(label)


def source_interfaces():
    """返回 [(简单类名, 源码路径, [方法名...])]。"""
    out = []
    for dirpath, _, files in os.walk(MAIN):
        for fn in files:
            if not fn.endswith(".java"):
                continue
            path = os.path.join(dirpath, fn)
            with open(path, "r", encoding="utf-8") as f:
                src = f.read()
            if not re.search(r"public\s+interface\s+(\w+)", src):
                continue
            name = re.search(r"public\s+interface\s+(\w+)", src).group(1)
            # 抽象方法：行首（可带 public/default 之外的修饰） name(
            methods = []
            for m in re.finditer(r"^[ \t]+(?:public\s+)?(?!default\b|static\b)"
                                 r"[\w<>\[\], .]+\s+(\w+)\s*\(", src, re.M):
                methods.append(m.group(1))
            out.append((name, path, sorted(set(methods))))
    return out


def javap_methods(class_name):
    """javap -p 输出里 `public ... name(` 的方法名集合（只取自有方法）。"""
    proc = subprocess.run([JAVAP, "-p", "-classpath", JAR, class_name],
                          capture_output=True, text=True)
    names = set()
    for line in proc.stdout.splitlines():
        m = re.search(r"^\s+public\s+.*?\s(\w+)\(", line)
        if m:
            names.add(m.group(1))
    return names


def main():
    print("== 自定义接口 remap 安全回归 ==")
    interfaces = source_interfaces()
    check(len(interfaces) >= 3, "找到源码接口（%d 个）" % len(interfaces),
          str([i[0] for i in interfaces]))

    # 1. 接口方法不得与 MC API 同名
    offenders = []
    for name, path, methods in interfaces:
        bad = [m for m in methods if m in MC_NAMES]
        if bad:
            offenders.append("%s: %s" % (name, bad))
    check(not offenders, "接口方法名不与 MC Entity/Level API 冲突", str(offenders))

    # 2. 实现类必须自己声明接口方法（不能靠继承）
    impl_map = {"J20Entity": ["FlightBody", "ManeuverHost"],
                "TelLauncherEntity": ["ParkableVehicle"],
                "AbstractAircraftEntity": ["ParkableVehicle"]}
    for impl, ifaces in impl_map.items():
        impl_methods = javap_methods("chinese.steel.com.entity." + impl)
        for iface in ifaces:
            wanted = next((m for n, _, m in interfaces if n == iface), [])
            missing = [m for m in wanted if m not in impl_methods]
            # 只要求「当前源码里确实声明在接口上的方法」，实现类缺一即 FAIL
            check(not missing, "%s 显式实现 %s 的全部方法" % (impl, iface),
                  "missing=%s" % missing)

    # 3. remapped JAR 的接口方法名与源码一致
    for name, _, methods in interfaces:
        jar_methods = javap_methods("chinese.steel.com.entity." + name)
        missing = [m for m in methods if m not in jar_methods]
        check(not missing, "JAR 内 %s 方法名未被 remap 改写" % name,
              "missing=%s" % missing)

    # 4. FlightModel 的 invokeinterface 目标都存在
    proc = subprocess.run([JAVAP, "-c", "-p", "-classpath", JAR,
                           "chinese.steel.com.entity.FlightModel"],
                          capture_output=True, text=True)
    calls = set(re.findall(r"InterfaceMethod chinese/steel/com/entity/"
                           r"(\w+)\.(\w+):", proc.stdout))
    known = dict((n, set(m)) for n, _, m in interfaces)
    bad_calls = ["%s.%s" % (iface, m) for iface, m in calls
                 if iface in known and m not in known[iface]]
    check(not bad_calls, "FlightModel 的接口调用目标均存在", str(bad_calls))

    print("== %d failure(s) ==" % len(FAILURES))
    return 1 if FAILURES else 0


if __name__ == "__main__":
    raise SystemExit(main())
