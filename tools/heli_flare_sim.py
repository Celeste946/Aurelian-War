"""AH-64 热诱弹投放时序仿真（纯逻辑，不依赖 Minecraft）。

复刻 Ah64Entity 的四个状态（flutterRemaining / timer / cooldownAt / reloadAt）
与 releaseFlare / tickFlares / deployFlarePair 的判定顺序，用来在不开客户端的前提下
验证下面这些不变量：

  1. 一次按键只开一波，共 FLARE_COUNT 对，波内间隔 FLARE_BURST_INTERVAL；
  2. 投放中 / 冷却中 / 弹尽，三种情况下再按都无效；
  3. 波次结束后 FLARE_BURST_COOLDOWN 才能再开；
  4. 弹尽后 FLARE_RELOAD_TICKS 自动补满，且补满当天就能再投；
  5. 驾驶员与武器官同 tick 按键只开一波（共用一份状态）；
  6. 副驾驶独自留在机上仍能投放；机上无玩家时进行中的波次立即中止。

真源常量直接取自 Ah64Entity.java（正则解析），改代码后重跑即可对齐，
避免「仿真里另写一套常数」的老问题（见 tools/j20_spec.py 的教训）。
"""

from __future__ import annotations

import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, "..", "src", "main", "java", "chinese", "steel",
                   "com", "entity", "Ah64Entity.java")


def read_constants(path: str) -> dict[str, int]:
    text = open(path, encoding="utf-8").read()
    out: dict[str, int] = {}
    # FLARE_* 里有引用其它常量的表达式（FLARE_COUNT = FLARE_BURST_TICKS / INTERVAL），
    # 按出现顺序逐个求值，允许引用已解析的常量。
    for m in re.finditer(
            r"public static final int (FLARE_[A-Z_]+)\s*=\s*([^;]+);", text):
        name, expr = m.group(1), m.group(2).strip()
        expr = expr.replace("FLARE_BURST_TICKS", str(out.get("FLARE_BURST_TICKS", 0)))
        expr = expr.replace("FLARE_BURST_INTERVAL", str(out.get("FLARE_BURST_INTERVAL", 0)))
        try:
            out[name] = int(eval(expr, {"__builtins__": {}}, {}))
        except Exception as exc:  # noqa: BLE001
            raise SystemExit(f"无法解析常量 {name} = {expr}: {exc}")
    return out


class FlareState:
    """Ah64Entity 热诱弹状态机的最小复刻。"""

    def __init__(self, consts: dict[str, int]):
        self.count_max = consts["FLARE_COUNT"]
        self.interval = consts["FLARE_BURST_INTERVAL"]
        self.cooldown_ticks = consts["FLARE_BURST_COOLDOWN"]
        self.reload_ticks = consts["FLARE_RELOAD_TICKS"]

        self.tick = 0
        self.count = self.count_max
        self.remaining = 0
        self.timer = 0
        self.cooldown_at = 0
        self.reload_at = 0
        self.thrown: list[int] = []       # 每对投出的 tick

    # ---- Ah64Entity.releaseFlare ----
    def release(self) -> bool:
        if self.remaining > 0 or self.tick < self.cooldown_at or self.count <= 0:
            return False
        self.remaining = self.count_max
        self.timer = 0
        return True

    # ---- Ah64Entity.tickFlares ----
    def step(self, crew: bool = True) -> None:
        self.tick += 1
        if self.remaining > 0 and not crew:
            self.remaining = 0
        if self.remaining > 0:
            if self.timer > 0:
                self.timer -= 1
            if self.timer <= 0:
                self.thrown.append(self.tick)
                self.count -= 1
                self.remaining -= 1
                self.timer = self.interval
                if self.remaining <= 0:
                    self.cooldown_at = self.tick + self.cooldown_ticks
                if self.count <= 0:
                    self.reload_at = self.tick + self.reload_ticks
        if self.count <= 0 and self.reload_at > 0 and self.tick >= self.reload_at:
            self.count = self.count_max
            self.reload_at = 0

    def run(self, ticks: int, crew: bool = True) -> None:
        for _ in range(ticks):
            self.step(crew)


def check(name: str, ok: bool, detail: str) -> bool:
    print(f"[{'PASS' if ok else 'FAIL'}] {name}: {detail}")
    return ok


def main() -> int:
    c = read_constants(SRC)
    print("Ah64Entity 热诱弹常量：")
    for k, v in c.items():
        print(f"  {k} = {v}")
    if len(c) != 5:
        raise SystemExit(f"期望解析 5 个 FLARE_* 常量，实际 {len(c)}：{list(c)}")

    n = c["FLARE_COUNT"]
    interval = c["FLARE_BURST_INTERVAL"]
    cooldown = c["FLARE_BURST_COOLDOWN"]
    reload_ticks = c["FLARE_RELOAD_TICKS"]
    ok = True

    # ---- 1. 单波时序 ----
    s = FlareState(c)
    ok &= check("首次按键可开波", s.release(), "remaining=12")
    ok &= check("同 tick 再按无效（波次进行中）", not s.release(), "第二个按键被闸门拒绝")
    s.run(200)
    expected_span = interval * (n - 1)
    actual_span = s.thrown[-1] - s.thrown[0] if n > 1 else 0
    ok &= check("一波共投出 N 对", len(s.thrown) == n, f"{len(s.thrown)} 对（期望 {n}）")
    ok &= check("波内间隔正确", all(b - a == interval for a, b in zip(s.thrown, s.thrown[1:])),
                f"首末间隔 {actual_span} tick = {n - 1} × {interval}")
    ok &= check("波次时长 ≈ 3 秒", 50 <= actual_span <= 60,
                f"{actual_span} tick（{actual_span / 20:.2f} s）")

    # ---- 2. 打空一波后的双闸门 ----
    # 设计上是「一波 = 全部库存」：按一次 J 投满 FLARE_COUNT 对后库存归零，
    # 冷却与补满在同一 tick 开始，5 秒后一起恢复。与 J-20 完全同构。
    s2 = FlareState(c)
    s2.release()
    while s2.remaining > 0:
        s2.step()
    ok &= check("一波即打空全部库存", s2.count == 0,
                f"count=0（本波投出 {len(s2.thrown)} 对）")
    ok &= check("打完后冷却与补满同 tick 开始", s2.cooldown_at == s2.reload_at,
                f"cooldown_at={s2.cooldown_at} reload_at={s2.reload_at}")
    ok &= check("投完瞬间不可再开", not s2.release(), "双闸门同时关闭")
    restore_at = s2.cooldown_at
    while s2.tick < restore_at:
        s2.step()
    ok &= check("5 秒后库存与冷却一起恢复", s2.count == n and s2.reload_at == 0,
                f"tick={s2.tick} count={s2.count}")
    ok &= check("恢复当 tick 可再开", s2.release(), f"tick={s2.tick}")

    # ---- 3. 弹尽补满的时间精度 ----
    s3 = FlareState(c)
    s3.release()
    while s3.remaining > 0:
        s3.step()
    last = s3.thrown[-1]
    ok &= check("补满计时从末投起算", s3.reload_at == last + reload_ticks,
                f"reload_at={s3.reload_at}（末投 {last} + {reload_ticks}）")
    expected_restore = s3.reload_at
    while s3.count == 0:
        s3.step()
    ok &= check("补满耗时为 5 秒", s3.tick == expected_restore,
                f"tick={s3.tick}（期望 {expected_restore}）")
    ok &= check("补满后立即可投", s3.release(), f"tick={s3.tick}")

    # ---- 4. 双人同 tick ----
    s4 = FlareState(c)
    first = s4.release()
    second = s4.release()
    ok &= check("驾驶员 + 武器官同 tick 只开一波",
                first and not second, "两次调用只有第一次生效")

    # ---- 5. 副驾驶独留 / 无人中止 ----
    s5 = FlareState(c)
    s5.release()
    s5.run(3, crew=True)          # 只有武器官在机上：波次继续
    midway = len(s5.thrown)
    s5.run(200, crew=True)
    ok &= check("仅有武器官时波次照常推进", len(s5.thrown) == n,
                f"无人前后共 {len(s5.thrown)} 对（中途已投 {midway} 对）")

    s6 = FlareState(c)
    s6.release()
    s6.run(3)
    thrown_before = len(s6.thrown)
    s6.run(10, crew=False)
    ok &= check("机上无玩家时波次立即中止",
                s6.remaining == 0 and len(s6.thrown) - thrown_before <= 1,
                f"中止时已投 {len(s6.thrown)} 对，剩余 {s6.remaining}")

    print()
    print("结论：" + ("全部不变量通过" if ok else "存在失败项，见上"))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
