#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""recipe_cost.py —— 合成配方图校验 + 基础料折算 + 工艺深度/高炉次数。

配方以「物品 id -> (站点, {原料: 数量}, 产出数量)」描述，原料既可以是本模组
新增的中间件，也可以是原版物品；原版子装配（TNT / 铁块 / 活塞 / 羊毛）在此展开。

输出：
  docs/_gen_recipes.md    合成总表（Markdown，按分级）
  docs/合成成本核算.csv   每个物品的完整基础料折算
"""
import csv
import json
import math
import os
import sys

# ---------------------------------------------------------------- 基础数据
VANILLA = {
    "minecraft:tnt": {"minecraft:gunpowder": 5, "minecraft:sand": 4},
    "minecraft:iron_block": {"minecraft:iron_ingot": 9},
    "minecraft:piston": {"minecraft:iron_ingot": 1, "minecraft:redstone": 1,
                          "minecraft:cobblestone": 4, "minecraft:oak_planks": 3},
    "minecraft:white_wool": {"minecraft:string": 4},
    "minecraft:black_dye": {"minecraft:ink_sac": 1},
}

# 手写配方（不在本图的生成范围内）：id 视作基础料叶子，只参与「是否已注册」与成本折算。
# 它们是原矿冶炼链与功能方块，配方文件由人维护（不是 emit_recipes.py 的产物）。
EXTERNAL = {
    "raw_titanium", "raw_tungsten", "tungsten_ingot",
    "aviation_fuel_canister", "power_cell",
    "aviation_fuel_pump", "power_supply", "refinery", "service_pipe",
}

# 显示名 / 分级 / 解锁门槛 / 用途
META = {}
def meta(iid, name, tier, gate, use, station=None, shape=None):
    META[iid] = dict(name=name, tier=tier, gate=gate, use=use, station=station, shape=shape)

# ---------------------------------------------------------------- 配方图
R = {}
def rec(iid, station, ing, out=1, time=0):
    R[iid] = dict(station=station, ing=ing, out=out, time=time)

# T1 冶金
rec("steel_ingot", "blast", {"minecraft:iron_ingot": 1}, 1, 100)
rec("steel_plate", "bench", {"steel_ingot": 2})
rec("parachute", "bench", {"minecraft:white_wool": 3, "minecraft:string": 2,
                            "minecraft:leather": 1, "steel_plate": 1})

# T2 结构 / 电子
rec("steel_frame", "bench", {"steel_plate": 4, "steel_ingot": 1})
rec("circuit_board", "bench", {"minecraft:copper_ingot": 2, "minecraft:gold_ingot": 1,
                                "minecraft:redstone": 2, "minecraft:quartz": 1}, 2)
rec("servo_motor", "bench", {"steel_ingot": 2, "minecraft:copper_ingot": 1,
                              "minecraft:redstone": 1, "circuit_board": 1})
rec("cannon_ammo", "bench", {"steel_plate": 1, "minecraft:gunpowder": 2,
                              "minecraft:copper_ingot": 2})

# T3 稀有合金
rec("titanium_mix", "bench", {"steel_ingot": 2, "minecraft:netherite_scrap": 1,
                               "minecraft:quartz": 2}, 2)
rec("titanium_alloy", "blast", {"titanium_mix": 1}, 1, 200)
rec("composite_panel", "bench", {"titanium_alloy": 4, "steel_plate": 4,
                                  "minecraft:honeycomb": 1}, 2)
rec("ram_coating", "bench", {"minecraft:phantom_membrane": 2, "minecraft:charcoal": 1,
                              "minecraft:black_dye": 1, "minecraft:slime_ball": 1}, 2)

# T4 动力 / 感知 / 战斗部
rec("jet_engine", "bench", {"steel_plate": 2, "titanium_alloy": 3,
                             "minecraft:blaze_rod": 1, "servo_motor": 2,
                             "circuit_board": 1})
rec("rocket_motor", "bench", {"steel_plate": 4, "titanium_alloy": 1,
                               "minecraft:gunpowder": 3, "minecraft:blaze_powder": 1})
rec("radar_module", "bench", {"minecraft:amethyst_shard": 4, "minecraft:gold_ingot": 2,
                               "circuit_board": 2, "minecraft:ender_pearl": 1})
rec("warhead_conventional", "bench", {"steel_plate": 4, "titanium_alloy": 1,
                                       "minecraft:tnt": 1})
rec("warhead_nuclear", "bench", {"titanium_alloy": 4, "minecraft:nether_star": 1,
                                  "circuit_board": 2, "warhead_conventional": 1,
                                  "minecraft:netherite_scrap": 1})

# T5 总成件
rec("airframe_kit_light", "bench", {"steel_frame": 4, "composite_panel": 4,
                                     "titanium_alloy": 1})
rec("airframe_kit_heavy", "bench", {"airframe_kit_light": 2, "composite_panel": 2,
                                     "titanium_alloy": 1, "ram_coating": 1})
rec("launch_chassis", "bench", {"steel_frame": 3, "steel_plate": 2, "servo_motor": 1,
                                 "minecraft:iron_block": 2, "composite_panel": 1})
rec("rotor_assembly", "bench", {"composite_panel": 4, "steel_plate": 2,
                                 "servo_motor": 1, "titanium_alloy": 2})
rec("swing_wing_assembly", "bench", {"composite_panel": 4, "titanium_alloy": 2,
                                      "servo_motor": 2, "steel_frame": 1})
rec("gatling_assembly", "bench", {"steel_plate": 5, "steel_frame": 1,
                                   "servo_motor": 2, "circuit_board": 1})
rec("missile_bus", "bench", {"steel_frame": 2, "composite_panel": 2,
                              "circuit_board": 1, "servo_motor": 1,
                              "titanium_alloy": 1})

# T5 地面弹药 / 点防御（2026-12-06 补全：M1A2 与 RAM Mk 49 此前无配方）
# 坦克弹药走「钨芯」：钨锭是原矿冶炼链的手写产物（见 EXTERNAL），
# 让钨矿除供电方块电极之外再有消耗端。
rec("tank_shell", "bench", {"tungsten_ingot": 1, "steel_plate": 3,
                            "minecraft:gunpowder": 3, "minecraft:copper_ingot": 1}, 4)
rec("tank_mg_belt", "bench", {"steel_plate": 1, "minecraft:copper_ingot": 2,
                              "minecraft:gunpowder": 3})
rec("ram_missile", "bench", {"rocket_motor": 1, "warhead_conventional": 1,
                             "radar_module": 1, "servo_motor": 1,
                             "circuit_board": 1, "steel_plate": 2})
rec("ram_mk49", "bench", {"steel_plate": 2, "radar_module": 1, "steel_frame": 2,
                          "servo_motor": 1, "circuit_board": 2, "titanium_alloy": 1})

# T6 战术载具
rec("ah64", "bench", {"rotor_assembly": 1, "airframe_kit_light": 1, "jet_engine": 1,
                       "radar_module": 1, "cannon_ammo": 1, "circuit_board": 1,
                       "steel_frame": 1, "composite_panel": 1, "servo_motor": 1})
rec("f14", "bench", {"swing_wing_assembly": 1, "airframe_kit_light": 1, "jet_engine": 1,
                      "radar_module": 1, "aim9_missile": 1, "circuit_board": 1,
                      "steel_frame": 1, "composite_panel": 1, "servo_motor": 1})
rec("icbm_tel", "bench", {"launch_chassis": 1, "jet_engine": 1, "radar_module": 1,
                           "minecraft:piston": 1, "servo_motor": 1, "circuit_board": 1,
                           "steel_frame": 1, "composite_panel": 1, "titanium_alloy": 1})
rec("type_1130", "bench", {"launch_chassis": 1, "gatling_assembly": 1, "radar_module": 1,
                            "cannon_ammo": 1, "servo_motor": 1, "circuit_board": 1,
                            "steel_frame": 1, "composite_panel": 1, "titanium_alloy": 1})
# 2026-12-06 补全：M1A2 此前只有物品/模型/贴图，没有配方。
# 与 TEL 同一条底盘链（launch_chassis 的定义本来就是「八轮/履带底盘总成」），
# 动力用唯一的燃气轮机件 jet_engine（AGT1500 同类），炮塔随动 servo_motor，
# 主炮位用一发 tank_shell 作为「炮 + 首弹」的引子（与 F-14 用 aim9_missile 同做法）。
rec("m1a2", "bench", {"launch_chassis": 1, "jet_engine": 1, "radar_module": 1,
                      "tank_shell": 1, "servo_motor": 1, "circuit_board": 1,
                      "steel_frame": 1, "composite_panel": 1, "titanium_alloy": 1})

# T6 战术弹药
rec("aim9_missile", "bench", {"rocket_motor": 1, "warhead_conventional": 1,
                               "circuit_board": 1, "servo_motor": 1,
                               "steel_plate": 3})
rec("aim120_missile", "bench", {"rocket_motor": 1, "warhead_conventional": 1,
                                 "radar_module": 1, "circuit_board": 1,
                                 "servo_motor": 2, "steel_plate": 2})
rec("pl10_missile", "bench", {"rocket_motor": 1, "warhead_conventional": 1,
                               "circuit_board": 2, "servo_motor": 2, "steel_plate": 3})
rec("pl11_missile", "bench", {"rocket_motor": 1, "warhead_conventional": 1,
                               "radar_module": 1, "circuit_board": 2,
                               "servo_motor": 2, "steel_plate": 2})
rec("pl12_missile", "bench", {"rocket_motor": 1, "warhead_conventional": 1,
                               "radar_module": 1, "circuit_board": 1,
                               "servo_motor": 2, "steel_plate": 2})

# T7 战略
rec("j20", "bench", {"airframe_kit_heavy": 1, "jet_engine": 1, "radar_module": 1,
                      "ram_coating": 1, "pl15_missile": 1, "circuit_board": 1,
                      "steel_frame": 1, "composite_panel": 1, "servo_motor": 1})
rec("b2", "bench", {"airframe_kit_heavy": 1, "airframe_kit_light": 1, "jet_engine": 1,
                     "radar_module": 1, "ram_coating": 1, "gbu57": 1,
                     "circuit_board": 1, "composite_panel": 1, "servo_motor": 1})
rec("pl15_missile", "bench", {"rocket_motor": 1, "warhead_conventional": 1,
                               "radar_module": 1, "servo_motor": 2,
                               "steel_plate": 2, "titanium_alloy": 2})
rec("gbu57", "bench", {"steel_plate": 4, "warhead_conventional": 1,
                        "titanium_alloy": 1, "circuit_board": 1})
rec("nuclearbomb", "bench", {"warhead_nuclear": 1, "steel_plate": 2,
                              "circuit_board": 1, "titanium_alloy": 1, "parachute": 1})
rec("icbm_missile", "bench", {"missile_bus": 1, "warhead_nuclear": 1, "radar_module": 1,
                               "titanium_alloy": 1, "rocket_motor": 1, "circuit_board": 1,
                               "steel_frame": 1, "composite_panel": 1, "servo_motor": 1})
rec("fattah_missile", "bench", {"missile_bus": 1, "warhead_conventional": 1,
                                 "ram_coating": 1, "titanium_alloy": 1, "radar_module": 1,
                                 "circuit_board": 1, "steel_frame": 1,
                                 "composite_panel": 1, "servo_motor": 1})
# 2026-12-06 补全：F-22 此前没有配方。与 J-20 同档（重型机体套件 + 吸波涂层），
# 主武器位换成它自己的弹舱弹药 AIM-120（6×AIM-120 主舱 + 2×AIM-9 侧舱）。
rec("f22", "bench", {"airframe_kit_heavy": 1, "jet_engine": 1, "radar_module": 1,
                      "ram_coating": 1, "aim120_missile": 1, "circuit_board": 1,
                      "steel_frame": 1, "composite_panel": 1, "servo_motor": 1})

# ---------------------------------------------------------------- 显示名与分级
meta("steel_ingot", "钢锭", 1, "获得铁锭", "所有钢制件的起点；高炉 1 铁 → 1 钢", "高炉")
meta("steel_plate", "钢板", 1, "获得钢锭", "结构板件；框架、装甲、弹药壳体", "工作台")
meta("parachute", "降落伞", 1, "获得钢板", "跳伞逃生；开伞不消耗，可装入弹舱末格", "工作台")
meta("steel_frame", "钢结构框架", 2, "获得钢板", "承力骨架；机体 / 车体 / 挂架", "工作台")
meta("circuit_board", "航电电路板", 2, "获得钢板", "所有电子件的基础；伺服、雷达、引信", "工作台")
meta("servo_motor", "伺服电机", 2, "获得电路板", "舵机、作动筒、炮塔随动", "工作台")
meta("cannon_ammo", "20mm 机炮弹箱", 2, "获得钢板", "F-14 机炮 110 发 / AH-64 机炮 / 1130 备弹", "工作台")
meta("titanium_mix", "钛合金配料", 3, "获得下界残骸", "钛合金的中间料；需高炉二次熔炼", "工作台")
meta("titanium_alloy", "钛合金锭", 3, "获得钛合金配料", "承力大梁、发动机热端、装甲内衬", "高炉")
meta("composite_panel", "复合装甲板", 3, "获得钛合金锭", "机翼蒙皮、弹体、轻量化结构", "工作台")
meta("ram_coating", "雷达吸波涂层", 3, "获得幻翼膜", "J-20 / B-2 / 高超弹头的隐身与耐热层", "工作台")
meta("jet_engine", "涡扇发动机", 4, "获得钛合金锭", "所有喷气机与发射车的动力包", "工作台")
meta("rocket_motor", "固体火箭发动机", 4, "获得钛合金锭", "所有导弹/火箭弹的主推进", "工作台")
meta("radar_module", "机载雷达组件", 4, "获得电路板 + 紫水晶", "火控雷达、主动雷达引头、近防搜索", "工作台")
meta("warhead_conventional", "常规战斗部", 4, "获得 TNT", "AIM/PL/GBU/法塔赫的战斗部", "工作台")
meta("warhead_nuclear", "核战斗部", 4, "获得下界之星", "核航弹与洲际导弹的唯一核装药", "工作台")
meta("airframe_kit_light", "轻型机体套件", 5, "获得钢结构框架", "AH-64 / F-14 的机体总成（含蒙皮与骨架）", "工作台")
meta("airframe_kit_heavy", "重型机体套件", 5, "获得轻型机体套件", "J-20 / B-2 的大型隐身机体总成", "工作台")
meta("launch_chassis", "发射车底盘", 5, "获得钢结构框架", "TEL 与 1130 的八轮/履带底盘总成", "工作台")
meta("rotor_assembly", "旋翼总成", 5, "获得复合装甲板", "AH-64 主旋翼+尾桨+传动", "工作台")
meta("swing_wing_assembly", "可变后掠翼总成", 5, "获得复合装甲板", "F-14 的翼盒、铰链与襟翼", "工作台")
meta("gatling_assembly", "十一管转管炮总成", 5, "获得钢板", "1130 近防炮的炮管束与供弹机", "工作台")
meta("missile_bus", "导弹总装段", 5, "获得钢结构框架", "ICBM / 法塔赫的弹体总装段", "工作台")
meta("ah64", "AH-64 武装直升机", 6, "获得旋翼总成", "双座武装直升机；机炮+火箭，260 HP", "工作台")
meta("f14", "F-14 雄猫战斗机", 6, "获得可变后掠翼总成", "可变后掠翼；AIM-9 + 20mm 机炮，320 HP", "工作台")
meta("icbm_tel", "洲际导弹车", 6, "获得发射车底盘", "机动发射 ICBM/法塔赫，可指定打击区，500 HP", "工作台")
meta("type_1130", "1130 近防炮", 6, "获得转管炮总成", "末端拦截来袭弹药；雷达/炮塔独立随动，220 HP", "工作台")
meta("aim9_missile", "AIM-9 响尾蛇", 6, "获得火箭发动机", "F-14 近距格斗弹（红外）", "工作台")
meta("pl10_missile", "PL-10 格斗弹", 7, "获得火箭发动机", "J-20 近距格斗弹（红外）", "工作台")
meta("pl11_missile", "PL-11 中距弹", 7, "获得机载雷达组件",
     "J-20 中距半主动雷达弹（与 AIM-120 共用 8 挂位）", "工作台")
meta("pl12_missile", "PL-12 中距弹", 7, "获得机载雷达组件",
     "J-20 中距主动雷达弹（与 AIM-120 共用 8 挂位）", "工作台")
meta("pl15_missile", "PL-15 中距弹", 7, "获得机载雷达组件", "J-20 中距雷达弹", "工作台")
meta("aim120_missile", "AIM-120 AMRAAM", 7, "获得机载雷达组件",
     "J-20 中距主动雷达弹（美制，与 PL-15 共用 8 挂位）", "工作台")
meta("gbu57", "GBU-57 钻地弹", 7, "获得常规战斗部", "B-2 弹舱；触地即爆，威力 5", "工作台")
meta("j20", "J-20 威龙战斗机", 7, "获得重型机体套件", "隐身战斗机；PL-10/PL-15，260 HP", "工作台")
meta("b2", "B-2 隐身轰炸机", 7, "获得重型机体套件", "飞翼隐身轰炸机；GBU-57/核航弹，420 HP", "工作台")
# ---- 2026-12-06 补全的 6 项（此前只有物品/实体/贴图，没有配方）----
meta("tank_shell", "120mm 穿甲弹", 6, "获得钨锭",
     "M1A2 主炮按发消耗；备弹 42 发，一次合成 4 发", "工作台")
meta("tank_mg_belt", "12.7mm 并列机枪弹链", 3, "获得钢板",
     "M1A2 并列机枪；一条 200 发，默认携行 6 条", "工作台")
meta("ram_missile", "RAM 防空导弹", 6, "获得火箭发动机",
     "RAM Mk 49 发射装置的弹药；每槽一发", "工作台")
meta("ram_mk49", "RAM Mk 49 发射装置", 5, "获得机载雷达组件",
     "固定式点防御；60 弹槽，自动拦截来袭弹药", "工作台")
meta("m1a2", "M1A2 艾布拉姆斯", 6, "获得发射车底盘",
     "主战坦克；120mm 主炮 + 12.7mm 并列机枪，3000 HP", "工作台")
meta("f22", "F-22 猛禽战斗机", 7, "获得重型机体套件",
     "隐身战斗机；6×AIM-120 主舱 + 2×AIM-9 侧舱，260 HP", "工作台")
meta("nuclearbomb", "核航弹", 7, "获得核战斗部", "B-2 挂载；威力 14 + 24 格冲击波", "工作台")
meta("icbm_missile", "洲际导弹弹体", 7, "获得核战斗部", "TEL 装填；两级、可分离助推器、核装药", "工作台")
meta("fattah_missile", "法塔赫高超音速导弹", 7, "获得导弹总装段", "TEL 装填；单级、乘波体、常规战斗部", "工作台")

# 形状（仅展示用；成本计算只用 ing）
SHAPES = {
    "steel_frame": ["· P ·", "P I P", "· P ·"],
    "circuit_board": ["C G C", "R Q R", "· · ·"],
    "radar_module": ["A G A", "C E C", "A G A"],
    "composite_panel": ["T S T", "S H S", "T S T"],
    "jet_engine": ["P T P", "T B T", "S C S"],
    "warhead_conventional": ["P T P", "· W ·", "P . P"],
    "warhead_nuclear": ["T N T", "C W C", "T S T"],
    "airframe_kit_light": ["F C F", "C T C", "F C F"],
    "launch_chassis": ["F F F", "P S P", "I C I"],
    "rotor_assembly": ["C C C", "P S P", "T C T"],
    "swing_wing_assembly": ["C T C", "S F S", "C T C"],
    "gatling_assembly": ["P P P", "P B P", "S C S"],
    "parachute": ["W W W", "S L S", "· P ·"],
    "ah64": ["R E J", "D A C", "F M S"],
    "f14": ["W E J", "D A C", "F M S"],
    "j20": ["H E J", "R P C", "F M S"],
    "b2": ["H E J", "L R C", "G M S"],
    "icbm_tel": ["D E J", "P S C", "F M T"],
    "type_1130": ["D G J", "A S C", "F M T"],
    "m1a2": ["T E J", "D S C", "F M P"],
    "ram_mk49": ["P J P", "F S F", "C T C"],
    "f22": ["H E J", "R A C", "F M S"],
    "gbu57": ["P P P", "· W ·", "T C P"],
    "icbm_missile": ["B N J", "T R C", "F M S"],
    "fattah_missile": ["B W R", "T J C", "F M S"],
}

# ---------------------------------------------------------------- 校验 + 计算
def check():
    errs = []
    known = set(R) | set(VANILLA) | set(EXTERNAL)
    for iid, r in R.items():
        for ing in r["ing"]:
            if ing not in known and not ing.startswith("minecraft:"):
                errs.append("未知原料 %s ← %s" % (ing, iid))
    # 环检测
    state = {}

    def dfs(i, stack):
        if i in VANILLA:
            return
        if state.get(i) == 1:
            errs.append("配方环: " + " → ".join(stack + [i]))
            return
        if state.get(i) == 2:
            return
        state[i] = 1
        for ing in R.get(i, {}).get("ing", {}):
            dfs(ing, stack + [i])
        state[i] = 2

    for iid in R:
        dfs(iid, [])
    return errs


def cost(iid, memo=None):
    """返回 (基础料 dict, 高炉次数, 工艺深度)"""
    if memo is None:
        memo = {}
    if iid in memo:
        return memo[iid]
    if iid in VANILLA:
        res = ({k: v for k, v in VANILLA[iid].items()}, 0.0, 0)
    elif iid not in R:
        res = ({iid: 1.0}, 0.0, 0)
    else:
        r = R[iid]
        total = {}
        smelts = 0.0
        depth = 0
        for ing, qty in r["ing"].items():
            c, s, d = cost(ing, memo)
            for k, v in c.items():
                total[k] = total.get(k, 0.0) + v * qty
            smelts += s * qty
            depth = max(depth, d)
        total = {k: v / r["out"] for k, v in total.items()}
        smelts = smelts / r["out"]
        if r["station"] == "blast":
            smelts += 1.0 / r["out"]
        res = (total, smelts, depth + 1)
    memo[iid] = res
    return res


VNAME = {
    "minecraft:iron_ingot": "铁锭", "minecraft:copper_ingot": "铜锭",
    "minecraft:gold_ingot": "金锭", "minecraft:redstone": "红石",
    "minecraft:quartz": "下界石英", "minecraft:netherite_scrap": "下界合金碎片",
    "minecraft:gunpowder": "火药", "minecraft:blaze_rod": "烈焰棒",
    "minecraft:blaze_powder": "烈焰粉", "minecraft:amethyst_shard": "紫水晶碎片",
    "minecraft:ender_pearl": "末影珍珠", "minecraft:nether_star": "下界之星",
    "minecraft:phantom_membrane": "幻翼膜", "minecraft:slime_ball": "粘液球",
    "minecraft:honeycomb": "蜜脾", "minecraft:ink_sac": "墨囊",
    "minecraft:leather": "皮革", "minecraft:string": "线",
    "minecraft:white_wool": "白色羊毛", "minecraft:charcoal": "木炭",
    "minecraft:black_dye": "黑色染料", "minecraft:tnt": "TNT",
    "minecraft:piston": "活塞", "minecraft:iron_block": "铁块",
    "minecraft:cobblestone": "圆石", "minecraft:oak_planks": "橡木木板",
    "minecraft:sand": "沙子", "minecraft:coal": "煤炭",
}

GROUPS = [
    ("铁锭", ["minecraft:iron_ingot"]),
    ("铜锭", ["minecraft:copper_ingot"]),
    ("金锭", ["minecraft:gold_ingot"]),
    ("红石", ["minecraft:redstone"]),
    ("石英", ["minecraft:quartz"]),
    ("下界残骸", ["minecraft:netherite_scrap"]),
    ("火药", ["minecraft:gunpowder"]),
    ("烈焰", ["minecraft:blaze_rod", "minecraft:blaze_powder"]),
    ("紫水晶", ["minecraft:amethyst_shard"]),
    ("末影珍珠", ["minecraft:ender_pearl"]),
    ("下界之星", ["minecraft:nether_star"]),
    ("幻翼膜", ["minecraft:phantom_membrane"]),
    ("粘液球", ["minecraft:slime_ball"]),
    ("蜜脾", ["minecraft:honeycomb"]),
    ("墨囊", ["minecraft:ink_sac"]),
    ("皮革", ["minecraft:leather"]),
    ("线", ["minecraft:string"]),
    ("圆石", ["minecraft:cobblestone"]),
    ("木板", ["minecraft:oak_planks"]),
    ("沙子", ["minecraft:sand"]),
]


def summarized(iid):
    c, s, d = cost(iid)
    out = []
    for label, keys in GROUPS:
        v = sum(c.get(k, 0) for k in keys)
        if v > 0.01:
            out.append((label, v))
    return out, s, d, c


def fmt_num(v):
    return str(int(math.ceil(v - 1e-6)))


# 手写产物（EXTERNAL）的显示名：它们不在 META 里，配方文本需要自己的名字表
EXT_NAME = {
    "tungsten_ingot": "钨锭", "raw_titanium": "钛原矿", "raw_tungsten": "钨原矿",
    "aviation_fuel_canister": "航空燃油罐", "power_cell": "储能电池",
    "aviation_fuel_pump": "燃油泵", "power_supply": "供电方块",
    "refinery": "提炼机", "service_pipe": "服务管道",
}


def ing_text(r):
    parts = []
    for k, v in r["ing"].items():
        nm = (META.get(k, {}).get("name") or EXT_NAME.get(k) or VNAME.get(k)
              or k.replace("minecraft:", ""))
        parts.append("%s×%d" % (nm, v))
    return " + ".join(parts)


TIER_NAMES = {1: "T1 钢铁冶金", 2: "T2 结构 / 电子", 3: "T3 稀有合金",
              4: "T4 动力 / 感知", 5: "T5 总成件", 6: "T6 战术载具",
              7: "T7 战略装备"}


def main():
    errs = check()
    print("配方校验：", "OK" if not errs else "%d 处错误" % len(errs))
    for e in errs:
        print("  -", e)

    rows = []
    by_tier = {}
    for iid in R:
        m = META[iid]
        by_tier.setdefault(m["tier"], []).append(iid)

    key = ["ah64", "f14", "icbm_tel", "type_1130", "j20", "b2",
           "aim9_missile", "pl15_missile", "gbu57",
           "nuclearbomb", "icbm_missile", "fattah_missile",
           "airframe_kit_light", "airframe_kit_heavy", "jet_engine",
           "warhead_nuclear", "steel_frame", "composite_panel"]

    md = ["# 合成总表（自动生成）", ""]
    for tier in sorted(by_tier):
        md.append("## %s" % TIER_NAMES[tier])
        md.append("")
        md.append("| 物品 | ID | 配方 | 方式 | 产出 | 前置 | 主要用途 |")
        md.append("|---|---|---|---|---|---|---|")
        for iid in sorted(by_tier[tier], key=lambda x: META[x]["name"]):
            m = META[iid]
            r = R[iid]
            station = "高炉" if r["station"] == "blast" else "工作台"
            md.append("| **%s** | `%s` | %s | %s | %d | %s | %s |" % (
                m["name"], iid, ing_text(r), station, r["out"], m["gate"], m["use"]))
        md.append("")

    md.append("## 成本核算（基础料折算）")
    md.append("")
    md.append("| 物品 | 铁 | 铜 | 金 | 红石 | 下界残骸 | 火药 | 其他关键料 | 高炉次数 | 工艺深度 |")
    md.append("|---|---|---|---|---|---|---|---|---|---|")
    for iid in key:
        m = META[iid]
        s, smelts, depth, raw = summarized(iid)
        d = dict(s)
        other = []
        for label in ("紫水晶", "末影珍珠", "下界之星", "幻翼膜", "粘液球", "蜜脾", "烈焰"):
            if label in d:
                other.append("%s %s" % (label, fmt_num(d[label])))
        md.append("| %s | %s | %s | %s | %s | %s | %s | %s | %s | %d |" % (
            m["name"], fmt_num(d.get("铁锭", 0)), fmt_num(d.get("铜锭", 0)),
            fmt_num(d.get("金锭", 0)), fmt_num(d.get("红石", 0)),
            fmt_num(d.get("下界残骸", 0)), fmt_num(d.get("火药", 0)),
            "、".join(other) if other else "—", fmt_num(smelts), depth))
    md.append("")

    if "--md" in sys.argv:
        out = sys.argv[sys.argv.index("--md") + 1] if len(sys.argv) > sys.argv.index("--md") + 1 else "docs/合成总表-自动生成.md"
        os.makedirs(os.path.dirname(out) or ".", exist_ok=True)
        open(out, "w", encoding="utf-8").write("\n".join(md) + "\n")
        print("写出", out)

    with open("docs/合成成本核算.csv", "w", newline="", encoding="utf-8-sig") as f:
        w = csv.writer(f)
        w.writerow(["id", "名称", "分级", "产出", "高炉次数", "工艺深度",
                    "铁", "铜", "金", "红石", "石英", "下界残骸", "火药",
                    "烈焰", "紫水晶", "末影珍珠", "下界之星", "幻翼膜",
                    "粘液球", "蜜脾", "墨囊", "皮革", "线", "圆石", "木板", "沙子"])
        for iid in sorted(R, key=lambda x: (META[x]["tier"], META[x]["name"])):
            s, smelts, depth, raw = summarized(iid)
            d = dict(s)
            w.writerow([iid, META[iid]["name"], META[iid]["tier"], R[iid]["out"],
                        fmt_num(smelts), depth] +
                       [fmt_num(d.get(lbl, 0)) for lbl, _ in GROUPS])

    print("生成 docs/合成成本核算.csv")
    for iid in key:
        s, smelts, depth, raw = summarized(iid)
        print("%-16s depth=%d smelts=%-4s iron=%-5s ti_scrap=%-3s" % (
            iid, depth, fmt_num(smelts), fmt_num(dict(s).get("铁锭", 0)),
            fmt_num(dict(s).get("下界残骸", 0))))


if __name__ == "__main__":
    main()
