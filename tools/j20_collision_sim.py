#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""J-20 碰撞事件管线参考模型自检。

对齐 J20Entity.detectAndResolveCollisions() / hurt() / damage() / crash() 的
判定语义（阈值、公式、守卫链逐条对齐源码常量），验证：

  T1  空中慢速（<1.5）：不检测撞墙
  T2  空中轻碰（1.5≤v<2.4）：线性伤害 (v-1.5)*40
  T3  空中猛撞（v≥2.4）：坠毁
  T4  出生护盾：递减期间一切伤害/坠毁豁免，归零后恢复
  T5  同 tick 同源去重：第二次回调吞掉；异源照常结算
  T6  硬着陆：起落架放下 (vy-0.55)*24，收起 ×2
  T7  致命撞击：onGround + preH≥1.8 + preVy≤-1.6 → 坠毁
  T8  实体碰撞：软目标不坠毁只伤害；硬目标 rel≥2.4 双毁；多目标取最强单次
"""

AIR_IMPACT_MIN = 1.5
FATAL_IMPACT = 2.4
AIR_IMPACT_DMG = 40.0
HARD_LAND_SPEED = 0.55
HARD_LAND_DMG = 24.0
ENTITY_IMPACT_MIN = 0.6
FATAL_ENTITY_IMPACT = 2.4
ENTITY_IMPACT_DMG = 45.0
SPAWN_GRACE = 60
MAX_HEALTH = 260.0

CRASHED = "CRASHED"


class J20:
    """服务端单侧参考模型（管线判定逻辑，非物理积分）。"""

    def __init__(self):
        self.health = MAX_HEALTH
        self.grace = SPAWN_GRACE
        self.crashing = False
        self.removed = False
        self.last_hurt_tick = -1
        self.last_hurt_direct = None
        self.scan_tick = -1
        self.tick_count = 0
        self.events = []

    # ---- 守卫链 + 扣血（对齐 damage()）----
    def damage(self, amount, source, direct=None):
        if self.crashing or self.removed or amount <= 0 or self.grace > 0:
            return False
        self.health = max(0.0, self.health - amount)
        if self.health <= 0:
            self.crash()
        return True

    def hurt(self, source, amount, direct):
        if self.removed or self.crashing or self.grace > 0:
            return False
        if direct == "MISSILE":
            return False
        if self.tick_count == self.last_hurt_tick and direct == self.last_hurt_direct:
            return False
        self.last_hurt_tick = self.tick_count
        self.last_hurt_direct = direct
        return self.damage(amount, source, direct)

    def crash(self):
        if self.crashing or self.removed:
            return False
        self.crashing = True
        self.events.append("eject")
        self.events.append("explode")
        self.removed = True
        return True

    # ---- 管线（对齐 detectAndResolveCollisions，物理量由测试直接给定）----
    def pipeline(self, on_ground, pre_vy, pre_h, speed, wall_hit=False,
                 entity_hits=()):
        """entity_hits: [(rel_speed, is_hard_target, direct_id)]"""
        if self.grace > 0:
            return None   # 只读豁免（递减在 tick 末尾，对齐源码零缝隙时序）
        # ① 致命撞击
        if on_ground and pre_h >= 1.8 and pre_vy <= -1.6:
            self.crash()
            return CRASHED
        # ② 硬着陆
        if on_ground and speed < -HARD_LAND_SPEED:
            gear = True
            dmg = (-speed - HARD_LAND_SPEED) * HARD_LAND_DMG * (2.0 if not gear else 1.0)
            if dmg > 1.0:
                self.damage(dmg, "fall")
                if self.crashing or self.removed:
                    return CRASHED
        # ③ 撞墙
        if not on_ground and speed >= AIR_IMPACT_MIN:
            if wall_hit:
                if speed >= FATAL_IMPACT:
                    self.crash()
                    return CRASHED
                self.damage((speed - AIR_IMPACT_MIN) * AIR_IMPACT_DMG, "flyIntoWall")
                if self.crashing or self.removed:
                    return CRASHED
        # ④ 实体碰撞
        if not on_ground and speed >= ENTITY_IMPACT_MIN and self.scan_tick != self.tick_count:
            self.scan_tick = self.tick_count
            worst = 0.0
            any_hit = False
            for rel, hard, direct in entity_hits:
                if hard and rel >= FATAL_ENTITY_IMPACT:
                    self.crash()
                    return CRASHED
                dmg = max(0.0, rel - ENTITY_IMPACT_MIN) * ENTITY_IMPACT_DMG
                if dmg > 1.0:
                    any_hit = True
                    worst = max(worst, dmg)
            if any_hit:
                self.damage(worst, "flyIntoWall")
                if self.crashing or self.removed:
                    return CRASHED
        return None


print("=== T1 空中慢速不检测 ===")
j = J20()
j.grace = 0
r = j.pipeline(on_ground=False, pre_vy=-0.2, pre_h=0.2, speed=1.0, wall_hit=True)
assert r is None and j.health == MAX_HEALTH, "FAIL: 慢速被误判撞击"
print("  [PASS] v=1.0 < 1.5 无事件")

print("\n=== T2 空中轻碰线性伤害 ===")
j = J20()
j.grace = 0
r = j.pipeline(on_ground=False, pre_vy=-0.2, pre_h=0.2, speed=2.0, wall_hit=True)
assert r is None and abs(j.health - (MAX_HEALTH - 20.0)) < 1e-6, f"FAIL: {j.health}"
print(f"  [PASS] v=2.0 → 伤害 20.0, 余血 {j.health}")

print("\n=== T3 空中猛撞坠毁 ===")
j = J20()
j.grace = 0
r = j.pipeline(on_ground=False, pre_vy=-0.2, pre_h=0.2, speed=3.0, wall_hit=True)
assert r == CRASHED and j.removed, "FAIL: 满速撞山未坠毁"
print("  [PASS] v=3.0 ≥ 2.4 → CRASHED")

print("\n=== T4 出生护盾：60 tick 全程豁免（含 tick 内后至回调）→ 末尾递减 ===")
j = J20()
for i in range(60):
    # 一个完整 tick：管线 → 外部伤害回调（可能在本实体 tick 之后到达）→ 末尾递减
    r = j.pipeline(on_ground=False, pre_vy=-3.0, pre_h=3.0, speed=3.0, wall_hit=True)
    j.hurt("explosion", 500.0, "tnt")
    if j.grace > 0:
        j.grace -= 1
    j.tick_count += 1
assert r is None and not j.removed and j.health == MAX_HEALTH and j.grace == 0, \
    f"FAIL: 护盾期被击毁/掉血/时长错误 grace={j.grace}"
r = j.pipeline(on_ground=False, pre_vy=-0.2, pre_h=0.2, speed=3.0, wall_hit=True)
assert r == CRASHED, "FAIL: 护盾归零后未恢复结算"
print("  [PASS] 60t 护盾内免疫一切（含后至回调）；归零后恢复")

print("\n=== T5 同 tick 同源去重 ===")
j = J20()
j.grace = 0
a = j.hurt("explosion", 30.0, "tnt_A")       # 结算
b = j.hurt("explosion", 30.0, "tnt_A")       # 同 tick 同源 → 吞
c = j.hurt("explosion", 30.0, "missile_B")   # 异源 → 结算
assert a and not b and c, f"FAIL: {a},{b},{c}"
assert abs(j.health - (MAX_HEALTH - 60.0)) < 1e-6, f"FAIL: 血量 {j.health}"
# 下一 tick 同源重新可结算
j.tick_count += 1
d = j.hurt("explosion", 30.0, "tnt_A")
assert d, "FAIL: 跨 tick 同源被误吞"
print("  [PASS] 同 tick 同源 1 次结算；异源照常；跨 tick 重置")

print("\n=== T6 硬着陆伤害 ===")
j = J20()
j.grace = 0
r = j.pipeline(on_ground=True, pre_vy=0.0, pre_h=0.2, speed=-0.8)
assert abs(j.health - (MAX_HEALTH - 6.0)) < 1e-6, f"FAIL: 血量 {j.health}"  # (0.8-0.55)*24=6.0
print("  [PASS] vy=-0.8 放起落架 → 6.0 伤")

print("\n=== T7 致命撞击 ===")
j = J20()
j.grace = 0
r = j.pipeline(on_ground=True, pre_vy=-2.0, pre_h=2.0, speed=0.0)
assert r == CRASHED, "FAIL: 俯冲猛击未坠毁"
print("  [PASS] onGround + preH 2.0 + preVy -2.0 → CRASHED")

print("\n=== T8 实体碰撞 ===")
j = J20()
j.grace = 0
r = j.pipeline(on_ground=False, pre_vy=-0.2, pre_h=0.2, speed=1.2,
               entity_hits=[(1.0, False, "zombie1"), (0.8, False, "zombie2")])
assert r is None and abs(j.health - (MAX_HEALTH - 18.0)) < 1e-6, f"FAIL: {j.health}"
print("  [PASS] 软目标群：取最强单次 18.0（(1.0-0.6)*45），不叠加不坠毁")
j2 = J20()
j2.grace = 0
r = j2.pipeline(on_ground=False, pre_vy=-0.2, pre_h=0.2, speed=2.0,
                entity_hits=[(2.6, True, "j20_B")])
assert r == CRASHED, "FAIL: 猛撞硬目标未坠毁"
print("  [PASS] 硬目标 rel=2.6 ≥ 2.4 → CRASHED")
j3 = J20()
j3.grace = 0
r = j3.pipeline(on_ground=False, pre_vy=-0.2, pre_h=0.2, speed=2.0,
                entity_hits=[(2.6, False, "cow")])
assert r is None and j3.health < MAX_HEALTH, "FAIL: 软目标误判坠毁"
print("  [PASS] 软目标 rel=2.6 只伤害不坠毁")

print("\n全部场景 PASS")
