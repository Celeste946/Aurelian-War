#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""verify_icbm_chase.py —— 超远段导弹跟拍修复的静态 + 数值回归（零第三方依赖）。

覆盖：
  1. 服务端保活链路（区块票据 radius / 强引用飞行集合 / 状态包精确速度）；
  2. 客户端 LOCAL↔REMOTE 切换、战术 HUD、鼠标交还；
  3. 5Hz 状态包在丢 1~4 包时的二阶外推误差（对照旧一阶 + 6 tick 冻结）；
  4. 产物 JAR 与离线预览图。

运行：python tools/verify_icbm_chase.py
"""
import math
import os
import subprocess
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
from artifact_paths import artifact_path  # noqa: E402  (同目录，sys.path[0] 即 tools/)
MAIN = os.path.join(ROOT, "src", "main", "java", "chinese", "steel", "com")
CLIENT = os.path.join(ROOT, "src", "client", "java", "chinese", "steel", "com", "client")
NS = "chinas-heavy-duty-steel-vehicles"
JAR = os.path.join(ROOT, "build", "libs", NS + "-1.0.0.jar")
PREVIEW = artifact_path("previews", "icbm_remote_view_preview.png", subdir="icbm-tel")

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


def lacks(path, *needles):
    s = text(path)
    found = [n for n in needles if n in s]
    check(not found, "不含 %s" % " / ".join(needles), "found=%s" % found)


# ---------------------------------------------------------------- 外推数值仿真
def extrapolation_sim():
    """解析抛物线 + 5Hz 包：对比旧一阶差分(6tick 冻结) 与新二阶外推(20tick)。"""
    g = 0.00108          # 6000 格目标的缩尺等效重力
    vx, vy0 = 4.50, 0.66
    y0 = 140.0
    step = 4             # 5Hz

    def state(t):
        return (vx * t, y0 + vy0 * t - 0.5 * g * t * t), (vx, vy0 - g * t)

    print("\n-- 状态包丢包时的跟拍机位误差（6000 格中段）--")
    print("%-10s %-14s %-14s %-10s" % ("等待tick", "旧一阶误差(格)", "新二阶误差(格)", "改善"))
    worst_new = 0.0
    worst_old = 0.0
    for lost in range(0, 5):
        wait = step * (lost + 1)          # 4..20 tick
        T = 400.0                         # 最后一次包的服务端 tick
        pT, vT = state(T)
        pPrev, vPrev = state(T - step)
        pTrue, _ = state(T + wait)

        # 旧版：相邻包位移差分估速度，且最多外推 6 tick 后冻结
        vOld = ((pT[0] - pPrev[0]) / step, (pT[1] - pPrev[1]) / step)
        tOld = min(wait, 6.0)
        estOld = (pT[0] + vOld[0] * tOld, pT[1] + vOld[1] * tOld)

        # 新版：服务端精确速度 + 相邻包速度差估加速度，全量二阶外推
        a = ((vT[0] - vPrev[0]) / step, (vT[1] - vPrev[1]) / step)
        estNew = (pT[0] + vT[0] * wait + 0.5 * a[0] * wait * wait,
                  pT[1] + vT[1] * wait + 0.5 * a[1] * wait * wait)

        eOld = math.hypot(pTrue[0] - estOld[0], pTrue[1] - estOld[1])
        eNew = math.hypot(pTrue[0] - estNew[0], pTrue[1] - estNew[1])
        worst_old = max(worst_old, eOld)
        worst_new = max(worst_new, eNew)
        ratio = "精确" if eNew < 1.0E-6 else "%.0fx" % (eOld / eNew)
        print("%-10d %-14.2f %-14.4f %-10s" % (wait, eOld, eNew, ratio))
    check(worst_new < 0.01, "二阶外推在 20 tick 丢包下误差 < 0.01 格",
          "worst=%.4f" % worst_new)
    check(worst_old > worst_new * 50, "旧一阶 + 6tick 冻结的误差显著更大",
          "old=%.2f new=%.4f" % (worst_old, worst_new))
    return worst_old, worst_new


def main():
    print("== ICBM 超远段跟拍修复回归 ==")
    missile = os.path.join(MAIN, "entity", "IcbmMissileEntity.java")
    ticker = os.path.join(MAIN, "entity", "IcbmFlightTicker.java")
    status = os.path.join(MAIN, "net", "IcbmStatusPayload.java")
    store = os.path.join(CLIENT, "track", "MissileTrackStore.java")
    cam = os.path.join(CLIENT, "camera", "IcbmMissileCam.java")
    hud = os.path.join(CLIENT, "hud", "IcbmRemoteViewHud.java")
    badge = os.path.join(CLIENT, "hud", "IcbmFollowBadge.java")
    mouse = os.path.join(CLIENT, "mixin", "MouseHandlerMixin.java")
    cli = os.path.join(CLIENT, "IcbmClient.java")

    # 1. 服务端保活：票据等级 / 强引用 / 精确速度
    has(missile, "addRegionTicket(TicketType.UNKNOWN, now, 2, now)",
        "radius 必须 ≥ 2", "(float) this.velocity.x", "this.age);")
    lacks(ticker, "WeakHashMap")
    has(ticker, "ConcurrentHashMap.newKeySet()", "isRemoved()")
    has(status, "float vx, float vy, float vz, int age", "buf.readVarInt()",
        "buf.writeVarInt(this.age)")

    # 2. 客户端状态流 + 二阶外推 + 历史
    has(store, "MAX_EXTRAPOLATE = 20.0F", "0.5D * this.ax * t * t",
        "history(int id)", "MAX_HISTORY = 512", "p.age()")

    # 3. LOCAL / REMOTE 切换
    has(cam, "enum Mode { LOCAL, REMOTE }", "REMOTE_SWITCH_TICKS = 8",
        "LOCAL_SWITCH_TICKS = 30", "private static void updateMode(",
        "private static void remoteAnchor(", "isRemote()", "mc.level.hasChunk(")
    check(os.path.isfile(hud), "新增 IcbmRemoteViewHud.java")
    has(hud, "IcbmMissileCam.isRemote()", "MissileTrackStore.history(",
        "IcbmMissileEntity.apogeeFor(", "远程战术跟拍")
    has(badge, "IcbmMissileCam.isRemote()", "远程战术跟拍")
    has(mouse, "IcbmMissileCam.isRemote()")
    has(cli, "IcbmRemoteViewHud.register()")

    # 4. 产物
    if os.path.isfile(JAR):
        with zipfile.ZipFile(JAR) as z:
            names = set(z.namelist())
        check("chinese/steel/com/client/hud/IcbmRemoteViewHud.class" in names,
              "JAR 含远程战术 HUD 类")
    else:
        check(False, "产物 JAR 存在", JAR)

    # 5. 数值
    extrapolation_sim()

    # 6. 离线视觉预览
    preview_script = os.path.join(HERE, "icbm_remote_view_preview.py")
    if os.path.isfile(preview_script):
        proc = subprocess.run([sys.executable, preview_script],
                              capture_output=True, text=True)
        ok = proc.returncode == 0 and os.path.isfile(PREVIEW)
        check(ok, "远程战术视图离线预览生成", (proc.stdout + proc.stderr)[-300:])
    else:
        check(False, "预览脚本存在", preview_script)

    print("\n== %d failure(s) ==" % len(FAILURES))
    return 1 if FAILURES else 0


if __name__ == "__main__":
    raise SystemExit(main())
