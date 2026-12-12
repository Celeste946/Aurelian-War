#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""gen_block_data.py —— 矿物/功能方块的掉落、配方、标签、世界生成与语言。

生成后可直接 `/reload`（数据包）与 `./gradlew build`（资源包）。
"""
import json
import os

NS = "chinas-heavy-duty-steel-vehicles"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DATA = os.path.join(ROOT, "src/main/resources/data", NS)
MC_TAGS = os.path.join(ROOT, "src/main/resources/data/minecraft/tags/blocks")
LANG = os.path.join(ROOT, "src/main/resources/assets", NS, "lang")

ORES = [
    ("titanium_ore", "raw_titanium"),
    ("deepslate_titanium_ore", "raw_titanium"),
    ("tungsten_ore", "raw_tungsten"),
    ("deepslate_tungsten_ore", "raw_tungsten"),
]
MACHINES = ["aviation_fuel_pump", "power_supply", "refinery"]
DECOR = ["service_pipe"]


def write(path, obj):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(obj, f, indent=2, ensure_ascii=False)
        f.write("\n")


def item(iid):
    # 已带命名空间的（minecraft:...）原样输出，不能二次加前缀
    return {"item": iid if ":" in iid else "%s:%s" % (NS, iid)}


def loot_ore(block, raw):
    return {
        "type": "minecraft:block",
        "pools": [{
            "rolls": 1,
            "entries": [{
                "type": "minecraft:alternatives",
                "children": [
                    {
                        "type": "minecraft:item",
                        "name": "%s:%s" % (NS, block),
                        "conditions": [{
                            "condition": "minecraft:match_tool",
                            "predicate": {"enchantments": [{
                                "enchantment": "minecraft:silk_touch",
                                "levels": {"min": 1},
                            }]},
                        }],
                    },
                    {
                        "type": "minecraft:item",
                        "name": "%s:%s" % (NS, raw),
                        "functions": [
                            {"function": "minecraft:apply_bonus",
                             "enchantment": "minecraft:fortune",
                             "formula": "minecraft:ore_drops"},
                            {"function": "minecraft:explosion_decay"},
                        ],
                    },
                ],
            }],
        }],
    }


def loot_self(block):
    return {
        "type": "minecraft:block",
        "pools": [{
            "rolls": 1,
            "entries": [{"type": "minecraft:item", "name": "%s:%s" % (NS, block)}],
            "conditions": [{"condition": "minecraft:survives_explosion"}],
        }],
    }


def shaped(pattern, keys, result, count=1):
    return {
        "type": "minecraft:crafting_shaped",
        "pattern": pattern,
        "key": {k: item(v) for k, v in keys.items()},
        "result": {"item": "%s:%s" % (NS, result), "count": count},
    }


def shapeless(ings, result, count=1):
    return {
        "type": "minecraft:crafting_shapeless",
        "ingredients": [item(i) for i in ings],
        "result": {"item": "%s:%s" % (NS, result), "count": count},
    }


def blasting(raw, result, time=200):
    return {
        "type": "minecraft:blasting",
        "ingredient": item(raw),
        "result": "%s:%s" % (NS, result),
        "experience": 0.7,
        "cookingtime": time,
    }


def smelting(raw, result, time=200):
    return {
        "type": "minecraft:smelting",
        "ingredient": item(raw),
        "result": "%s:%s" % (NS, result),
        "experience": 0.7,
        "cookingtime": time,
    }


def advancement(recipe, gate):
    gid = gate if ":" in gate else "%s:%s" % (NS, gate)
    return {
        "parent": "minecraft:recipes/root",
        "criteria": {
            "has_the_recipe": {
                "trigger": "minecraft:recipe_unlocked",
                "conditions": {"recipe": "%s:%s" % (NS, recipe)},
            },
            "has_gate": {
                "trigger": "minecraft:inventory_changed",
                "conditions": {"items": [{"items": [gid]}]},
            },
        },
        "requirements": [["has_the_recipe", "has_gate"]],
        "rewards": {"recipes": ["%s:%s" % (NS, recipe)]},
    }


def ores():
    for block, raw in ORES:
        write(os.path.join(DATA, "loot_tables/blocks", block + ".json"), loot_ore(block, raw))
    for machine in MACHINES + DECOR:
        write(os.path.join(DATA, "loot_tables/blocks", machine + ".json"), loot_self(machine))


def recipes():
    write(os.path.join(DATA, "recipes/tungsten_ingot_from_blasting_raw_tungsten.json"),
          blasting("raw_tungsten", "tungsten_ingot"))
    write(os.path.join(DATA, "recipes/tungsten_ingot_from_smelting_raw_tungsten.json"),
          smelting("raw_tungsten", "tungsten_ingot"))
    write(os.path.join(DATA, "recipes/titanium_alloy_from_blasting_raw_titanium.json"),
          blasting("raw_titanium", "titanium_alloy"))
    write(os.path.join(DATA, "recipes/titanium_alloy_from_smelting_raw_titanium.json"),
          smelting("raw_titanium", "titanium_alloy"))
    write(os.path.join(DATA, "recipes/titanium_mix_from_raw_titanium.json"),
          shapeless(["raw_titanium", "steel_ingot", "minecraft:quartz"], "titanium_mix"))

    write(os.path.join(DATA, "recipes/aviation_fuel_pump.json"), shaped(
        ["FFF", "PSP", "CWT"],
        {"F": "steel_frame", "P": "steel_plate", "S": "servo_motor",
         "C": "circuit_board", "W": "tungsten_ingot", "T": "minecraft:copper_block"},
        "aviation_fuel_pump"))
    write(os.path.join(DATA, "recipes/power_supply.json"), shaped(
        ["FTF", "TCT", "FRW"],
        {"F": "steel_frame", "T": "tungsten_ingot", "C": "circuit_board",
         "R": "minecraft:redstone_block", "W": "minecraft:copper_block"},
        "power_supply"))
    write(os.path.join(DATA, "recipes/aviation_fuel_canister.json"), shaped(
        ["PSP", "GCG", " L "],
        {"P": "steel_plate", "S": "servo_motor", "G": "minecraft:glass",
         "C": "minecraft:copper_ingot", "L": "minecraft:leather"},
        "aviation_fuel_canister"))
    write(os.path.join(DATA, "recipes/service_pipe.json"),
          shapeless(["steel_plate", "steel_plate", "minecraft:copper_ingot"],
                    "service_pipe", 4))
    write(os.path.join(DATA, "recipes/refinery.json"), shaped(
        ["FFF", "PSP", "CGS"],
        {"F": "steel_frame", "P": "steel_plate", "S": "servo_motor",
         "C": "circuit_board", "G": "minecraft:glass"},
        "refinery"))
    write(os.path.join(DATA, "recipes/power_cell.json"), shaped(
        ["TWT", "RCR", "TWT"],
        {"T": "tungsten_ingot", "W": "minecraft:redstone",
         "R": "minecraft:redstone_block", "C": "circuit_board"},
        "power_cell"))

    gates = {
        "tungsten_ingot_from_blasting_raw_tungsten": "raw_tungsten",
        "tungsten_ingot_from_smelting_raw_tungsten": "raw_tungsten",
        "titanium_alloy_from_blasting_raw_titanium": "raw_titanium",
        "titanium_alloy_from_smelting_raw_titanium": "raw_titanium",
        "titanium_mix_from_raw_titanium": "raw_titanium",
        "aviation_fuel_pump": "steel_frame",
        "power_supply": "tungsten_ingot",
        "aviation_fuel_canister": "steel_plate",
        "power_cell": "tungsten_ingot",
        "refinery": "steel_frame",
        "service_pipe": "steel_plate",
    }
    for recipe, gate in gates.items():
        write(os.path.join(DATA, "advancements/recipes", recipe + ".json"),
              advancement(recipe, gate))


def tags():
    write(os.path.join(MC_TAGS, "mineable/pickaxe.json"), {
        "replace": False,
        "values": [{"id": "%s:%s" % (NS, b)} for b, _ in ORES]
                  + [{"id": "%s:%s" % (NS, m)} for m in MACHINES + DECOR],
    })
    write(os.path.join(MC_TAGS, "needs_iron_tool.json"), {
        "replace": False,
        "values": [{"id": "%s:%s" % (NS, b)} for b, _ in ORES]
                  + [{"id": "%s:%s" % (NS, m)} for m in MACHINES + DECOR],
    })


def worldgen():
    ores_cfg = [
        ("titanium_ore", "minecraft:stone_ore_replaceables", "titanium_ore", 4),
        ("deepslate_titanium_ore", "minecraft:deepslate_ore_replaceables",
         "deepslate_titanium_ore", 5),
        ("tungsten_ore", "minecraft:stone_ore_replaceables", "tungsten_ore", 3),
        ("deepslate_tungsten_ore", "minecraft:deepslate_ore_replaceables",
         "deepslate_tungsten_ore", 4),
    ]
    for name, target_tag, block, size in ores_cfg:
        write(os.path.join(DATA, "worldgen/configured_feature", name + ".json"), {
            "type": "minecraft:ore",
            "config": {
                "size": size,
                "discard_chance_on_air_exposure": 0.0,
                "targets": [{
                    "target": {"predicate_type": "minecraft:tag_match", "tag": target_tag},
                    "state": {"Name": "%s:%s" % (NS, block)},
                }],
            },
        })

    placed = {
        "titanium_ore": (3, -24, 48),
        "deepslate_titanium_ore": (3, -64, -1),
        "tungsten_ore": (2, -48, 0),
        "deepslate_tungsten_ore": (2, -64, -16),
    }
    for name, (count, y0, y1) in placed.items():
        write(os.path.join(DATA, "worldgen/placed_feature", name + ".json"), {
            "feature": "%s:%s" % (NS, name),
            "placement": [
                {"type": "minecraft:count", "count": count},
                {"type": "minecraft:in_square"},
                {"type": "minecraft:height_range", "height": {
                    "type": "minecraft:trapezoid",
                    "min_inclusive": {"absolute": y0},
                    "max_inclusive": {"absolute": y1},
                }},
                {"type": "minecraft:biome"},
            ],
        })
        write(os.path.join(DATA, "worldgen/biome_modifier", name + ".json"), {
            "type": "fabric:add_features",
            "biomes": "#minecraft:is_overworld",
            "features": "%s:%s" % (NS, name),
            "step": "underground_ores",
        })


ZH = {
    "block.%s.titanium_ore": "钛铁矿",
    "block.%s.deepslate_titanium_ore": "深层钛铁矿",
    "block.%s.tungsten_ore": "钨矿",
    "block.%s.deepslate_tungsten_ore": "深层钨矿",
    "block.%s.aviation_fuel_pump": "航空燃油泵",
    "block.%s.power_supply": "电力供应方块",
    "block.%s.refinery": "航空燃油提炼机",
    "block.%s.service_pipe": "服务管道",
    "container.%s.fuel_pump": "航空燃油补给",
    "container.%s.power_supply": "电力补给",
    "container.%s.refinery": "航空燃油提炼",
    "entity.%s.service_lock": "飞机正在地面保障，暂不可登机",
    "gui.%s.state.running": "运行中",
    "gui.%s.state.idle": "待机",
    "gui.%s.state.refining": "提炼中",
    "gui.%s.state.no_coal": "缺少煤炭",
    "gui.%s.state.no_lava": "缺少岩浆桶",
    "gui.%s.state.output_full": "输出槽已满",
    "gui.%s.unit.mb": "mB",
    "gui.%s.unit.fe": "FE",
    "gui.%s.stored": "储量 %s / %s %s",
    "gui.%s.aircraft": "飞机 %s · %s/%s · %s 格 · %s",
    "gui.%s.no_aircraft": "6 格内没有飞机",
    "gui.%s.locked": "保障锁定",
    "gui.%s.unlocked": "可驾驶",
    "gui.%s.progress": "进度 %s%%",
    "gui.%s.refinery_hint": "煤炭 + 岩浆桶 → 航空燃油罐",
    "item.%s.raw_titanium": "粗钛",
    "item.%s.raw_tungsten": "粗钨",
    "item.%s.tungsten_ingot": "钨锭",
    "item.%s.aviation_fuel_canister": "航空燃油罐",
    "item.%s.power_cell": "储能电池",
    "item.%s.aviation_fuel_canister.desc": "航空燃油 %s / %s mB",
    "item.%s.aviation_fuel_canister.hint": "右键燃油泵加注 · 潜行右键回抽",
    "item.%s.power_cell.desc": "电量 %s / %s FE",
    "item.%s.power_cell.hint": "右键供电方块充电 · 潜行右键放电",
    "block.%s.aviation_fuel_pump.status": "燃油 %s / %s mB",
    "block.%s.aviation_fuel_pump.filled": "已加注 %s mB",
    "block.%s.aviation_fuel_pump.drained": "已回抽 %s mB",
    "block.%s.aviation_fuel_pump.empty": "燃油泵已空",
    "block.%s.aviation_fuel_pump.no_space": "燃油泵已满",
    "block.%s.aviation_fuel_pump.canister_full": "燃油罐已满",
    "block.%s.aviation_fuel_pump.canister_empty": "燃油罐已空",
    "block.%s.aviation_fuel_pump.feed": "投入燃料：+%s mB",
    "block.%s.power_supply.status": "电量 %s / %s FE",
    "block.%s.power_supply.charged": "已充电 %s FE",
    "block.%s.power_supply.discharged": "已放电 %s FE",
    "block.%s.power_supply.full": "供电方块已满",
    "block.%s.power_supply.empty": "供电方块已空",
    "block.%s.power_supply.cell_full": "电池已充满",
    "block.%s.power_supply.cell_empty": "电池已耗尽",
    "block.%s.power_supply.feed": "投入红石：+%s FE",
}

EN = {
    "block.%s.titanium_ore": "Titanium Ore",
    "block.%s.deepslate_titanium_ore": "Deepslate Titanium Ore",
    "block.%s.tungsten_ore": "Tungsten Ore",
    "block.%s.deepslate_tungsten_ore": "Deepslate Tungsten Ore",
    "block.%s.aviation_fuel_pump": "Aviation Fuel Pump",
    "block.%s.power_supply": "Power Supply",
    "block.%s.refinery": "Aviation Fuel Refinery",
    "block.%s.service_pipe": "Service Pipe",
    "container.%s.fuel_pump": "Aviation Fuel Service",
    "container.%s.power_supply": "Power Service",
    "container.%s.refinery": "Aviation Fuel Refining",
    "entity.%s.service_lock": "Aircraft is being serviced and cannot be boarded",
    "gui.%s.state.running": "Running",
    "gui.%s.state.idle": "Idle",
    "gui.%s.state.refining": "Refining",
    "gui.%s.state.no_coal": "No coal",
    "gui.%s.state.no_lava": "No lava bucket",
    "gui.%s.state.output_full": "Output full",
    "gui.%s.unit.mb": "mB",
    "gui.%s.unit.fe": "FE",
    "gui.%s.stored": "Stored %s / %s %s",
    "gui.%s.aircraft": "%s · %s/%s · %sm · %s",
    "gui.%s.no_aircraft": "No aircraft in 6m",
    "gui.%s.locked": "Service lock",
    "gui.%s.unlocked": "Unlocked",
    "gui.%s.progress": "Progress %s%%",
    "gui.%s.refinery_hint": "Coal + lava bucket → fuel canister",
    "item.%s.raw_titanium": "Raw Titanium",
    "item.%s.raw_tungsten": "Raw Tungsten",
    "item.%s.tungsten_ingot": "Tungsten Ingot",
    "item.%s.aviation_fuel_canister": "Aviation Fuel Canister",
    "item.%s.power_cell": "Power Cell",
    "item.%s.aviation_fuel_canister.desc": "Aviation fuel %s / %s mB",
    "item.%s.aviation_fuel_canister.hint": "Right-click a fuel pump to fill · sneak-right-click to drain",
    "item.%s.power_cell.desc": "Charge %s / %s FE",
    "item.%s.power_cell.hint": "Right-click a power supply to charge · sneak-right-click to discharge",
    "block.%s.aviation_fuel_pump.status": "Fuel %s / %s mB",
    "block.%s.aviation_fuel_pump.filled": "Filled %s mB",
    "block.%s.aviation_fuel_pump.drained": "Drained %s mB",
    "block.%s.aviation_fuel_pump.empty": "Fuel pump is empty",
    "block.%s.aviation_fuel_pump.no_space": "Fuel pump is full",
    "block.%s.aviation_fuel_pump.canister_full": "Canister is full",
    "block.%s.aviation_fuel_pump.canister_empty": "Canister is empty",
    "block.%s.aviation_fuel_pump.feed": "Fuel accepted: +%s mB",
    "block.%s.power_supply.status": "Charge %s / %s FE",
    "block.%s.power_supply.charged": "Charged %s FE",
    "block.%s.power_supply.discharged": "Discharged %s FE",
    "block.%s.power_supply.full": "Power supply is full",
    "block.%s.power_supply.empty": "Power supply is empty",
    "block.%s.power_supply.cell_full": "Cell is full",
    "block.%s.power_supply.cell_empty": "Cell is empty",
    "block.%s.power_supply.feed": "Redstone accepted: +%s FE",
}


def lang():
    for filename, table in (("zh_cn.json", ZH), ("en_us.json", EN)):
        path = os.path.join(LANG, filename)
        data = json.load(open(path, encoding="utf-8"))
        for key, value in table.items():
            data[key % NS] = value
        with open(path, "w", encoding="utf-8") as f:
            json.dump(data, f, indent=2, ensure_ascii=False)
            f.write("\n")
        print(filename, len(data), "entries")


def main():
    ores()
    recipes()
    tags()
    worldgen()
    lang()
    print("data generated")


if __name__ == "__main__":
    main()
