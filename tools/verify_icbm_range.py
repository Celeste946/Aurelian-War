#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""verify_icbm_range.py —— 超远打击链路 / 惯性弹道的静态回归（零第三方依赖）。

检查「选点 → 锁定 → 飞行 → 引爆 → 反馈」整条链路的关键不变量，
并调用 icbm_ballistic_sim.py 做数值回归。任何一项 FAIL 都返回非零退出码。

运行：python tools/verify_icbm_range.py
"""
import os
import subprocess
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
MAIN = os.path.join(ROOT, "src", "main", "java", "chinese", "steel", "com")
CLIENT = os.path.join(ROOT, "src", "client", "java", "chinese", "steel", "com", "client")
NS = "chinas-heavy-duty-steel-vehicles"
JAR = os.path.join(ROOT, "build", "libs", NS + "-1.0.0.jar")

FAILURES = []


def text(path):
    with open(path, "r", encoding="utf-8") as f:
        return f.read()


def check(cond, label, detail=""):
    print("[%s] %s%s" % ("PASS" if cond else "FAIL", label,
                         ("  -- " + detail) if detail and not cond else ""))
    if not cond:
        FAILURES.append(label)


def has(path, *needles):
    s = text(path)
    missing = [n for n in needles if n not in s]
    check(not missing, "包含 %s" % " / ".join(needles[:2]) + ("…" if len(needles) > 2 else ""),
          "missing=%s" % missing)
    return s


def lacks(path, *needles):
    s = text(path)
    found = [n for n in needles if n in s]
    check(not found, "不含 %s" % " / ".join(needles), "found=%s" % found)
    return s


def main():
    print("== ICBM 超远打击 / 惯性弹道回归 ==")
    screen = os.path.join(CLIENT, "gui", "IcbmTargetScreen.java")
    tel = os.path.join(MAIN, "entity", "TelLauncherEntity.java")
    missile = os.path.join(MAIN, "entity", "IcbmMissileEntity.java")
    net = os.path.join(MAIN, "net", "IcbmNetwork.java")
    status = os.path.join(MAIN, "net", "IcbmStatusPayload.java")
    cmd = os.path.join(MAIN, "command", "IcbmCommand.java")
    cli = os.path.join(CLIENT, "IcbmClient.java")
    store = os.path.join(CLIENT, "track", "MissileTrackStore.java")
    burst = os.path.join(CLIENT, "fx", "IcbmAirburstFx.java")
    cam = os.path.join(CLIENT, "camera", "IcbmMissileCam.java")
    badge = os.path.join(CLIENT, "hud", "IcbmFollowBadge.java")
    impact_hud = os.path.join(CLIENT, "hud", "IcbmImpactHud.java")

    # 1. UI：不再把「已加载区块」当作可打击条件
    s = text(screen)
    body = s[s.find("private boolean strikable("):]
    body = body[:body.find("\n    }")]
    check("locallyLoaded" not in body and "strikeArea().contains" not in body,
          "strikable() 不再依赖已加载区块")
    lacks(screen, "不在打击范围", "该区域未加载 · 打击范围仅限")
    has(screen, "INFO_H = 78", "flightSecondsFor", "apogeeFor",
        "sendLockAtSurface(this.tel, this.pendingX, this.pendingZ)")

    # 2. 服务端锁定：未加载区块也能给高度，并回报射程/飞行时间
    lacks(tel, "目标区块未加载 · 需先由玩家加载该区域")
    has(tel, "surfaceHeightAt", "getBaseHeight", "flightSecondsFor",
        "OCEAN_FLOOR_WG")

    # 3. 弹道：惯性抛物线 + 自适应寿命 + 落点票据 + 线段命中
    m = has(missile, "planBallistic", "planCoast", "segmentHitsTarget",
            "ensureTargetTicket", "refineImpactHeight", "broadcastImpact",
            "MAX_LIFE_TICKS = 12000", "CRUISE_MAX = 4.50D", "PHASE_IMPACT")
    coast = m[m.find("} else if (phase == PHASE_COAST)"):]
    coast = coast[:coast.find("} else {")]
    check("turnTowards" not in coast and "COAST_ACCEL" not in coast,
          "COAST 段纯惯性（无转向 / 无持续加速）")
    check("velocity = this.velocity.add(0.0D, -this.gravity, 0.0D);" in coast,
          "COAST 段只积分重力")

    # 4. 网络 / 状态 / 诊断
    has(net, "broadcastGlobal")
    has(status, "PHASE_IMPACT = -2")
    has(cmd, "{6000, 0}", "{0, -12000}", "debugLifeTicks()")

    # 5. 客户端反馈：命中横幅 + 远距闷响 + 相机收尾
    has(cli, "IcbmImpactHud.register()", "512.0D * 512.0D",
        "SoundEvents.LIGHTNING_BOLT_THUNDER")
    has(store, "PHASE_IMPACT", "t.ticks > 140")
    has(burst, "512.0D * 512.0D")
    has(cam, "t.phase < 0")
    has(badge, "PHASE_IMPACT")
    check(os.path.isfile(impact_hud), "新增 IcbmImpactHud.java")

    # 6. 产物
    if os.path.isfile(JAR):
        with zipfile.ZipFile(JAR) as z:
            names = set(z.namelist())
        needed = ["chinese/steel/com/client/hud/IcbmImpactHud.class",
                  "chinese/steel/com/entity/IcbmMissileEntity.class"]
        check(all(n in names for n in needed), "JAR 含命中 HUD 与重编译弹道类",
              "missing=%s" % [n for n in needed if n not in names])
    else:
        check(False, "产物 JAR 存在", JAR)

    # 7. 数值回归
    sim = os.path.join(HERE, "icbm_ballistic_sim.py")
    proc = subprocess.run([sys.executable, sim], capture_output=True, text=True)
    ok = proc.returncode == 0 and "0 failure(s)" in proc.stdout
    check(ok, "离线弹道仿真 7 档射程 + 高度误差场景全 PASS",
          (proc.stdout + proc.stderr)[-400:])
    for line in proc.stdout.splitlines():
        if line.startswith(("300 ", "6000 ", "20000 ")) or "目标 12000" in line:
            print("      " + line.strip())

    print("== %d failure(s) ==" % len(FAILURES))
    return 1 if FAILURES else 0


if __name__ == "__main__":
    raise SystemExit(main())
