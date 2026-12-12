#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""emit_recipes.py —— 从 recipe_cost.py 的配方图生成 1.20.1 配方与解锁成就。

用法：
    python tools/emit_recipes.py            # 写入 data/<modid>/recipes 与 advancements/recipes
    python tools/emit_recipes.py --dry-run  # 只校验，不落盘

校验内容：
  * 每个有序配方的 pattern 字母数量必须与配方图完全一致；
  * 所有 shaped / shapeless / blasting 覆盖全部 38 个物品，无遗漏；
  * 原料 id 必须已在本模组注册（R 的键）或为 minecraft: 命名空间。
"""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import recipe_cost as rc  # noqa: E402

NS = "chinas-heavy-duty-steel-vehicles"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RECIPE_DIR = os.path.join(ROOT, "src/main/resources/data", NS, "recipes")
ADV_DIR = os.path.join(ROOT, "src/main/resources/data", NS, "advancements/recipes")


def I(iid):
    """原料引用：本模组 id 自动补命名空间。"""
    if iid.startswith("minecraft:"):
        return {"item": iid}
    return {"item": "%s:%s" % (NS, iid)}


# id -> (pattern, {字母: 物品})
SHAPED = {
    "steel_frame": ([".P.", "PIP", ".P."],
                    {"P": "steel_plate", "I": "steel_ingot"}),
    "circuit_board": (["CGC", "RQR"],
                      {"C": "minecraft:copper_ingot", "G": "minecraft:gold_ingot",
                       "R": "minecraft:redstone", "Q": "minecraft:quartz"}),
    "radar_module": (["AGA", "CEC", "AGA"],
                     {"A": "minecraft:amethyst_shard", "G": "minecraft:gold_ingot",
                      "C": "circuit_board", "E": "minecraft:ender_pearl"}),
    "composite_panel": (["TST", "SHS", "TST"],
                        {"T": "titanium_alloy", "S": "steel_plate",
                         "H": "minecraft:honeycomb"}),
    "jet_engine": (["PTP", "TBT", "SCS"],
                   {"P": "steel_plate", "T": "titanium_alloy",
                    "B": "minecraft:blaze_rod", "S": "servo_motor",
                    "C": "circuit_board"}),
    "warhead_conventional": (["PTP", " W ", "P P"],
                             {"P": "steel_plate", "T": "titanium_alloy",
                              "W": "minecraft:tnt"}),
    "warhead_nuclear": (["TNT", "CWC", "TST"],
                        {"T": "titanium_alloy", "N": "minecraft:nether_star",
                         "C": "circuit_board", "W": "warhead_conventional",
                         "S": "minecraft:netherite_scrap"}),
    "airframe_kit_light": (["FCF", "CTC", "FCF"],
                           {"F": "steel_frame", "C": "composite_panel",
                            "T": "titanium_alloy"}),
    "launch_chassis": (["FFF", "PSP", "ICI"],
                       {"F": "steel_frame", "P": "steel_plate",
                        "S": "servo_motor", "I": "minecraft:iron_block",
                        "C": "composite_panel"}),
    "rotor_assembly": (["CCC", "PSP", "TCT"],
                       {"C": "composite_panel", "P": "steel_plate",
                        "S": "servo_motor", "T": "titanium_alloy"}),
    "swing_wing_assembly": (["CTC", "SFS", "CTC"],
                            {"C": "composite_panel", "T": "titanium_alloy",
                             "S": "servo_motor", "F": "steel_frame"}),
    "gatling_assembly": (["PPP", "PBP", "SCS"],
                         {"P": "steel_plate", "B": "steel_frame",
                          "S": "servo_motor", "C": "circuit_board"}),
    "parachute": (["WWW", "SLS", " P "],
                  {"W": "minecraft:white_wool", "S": "minecraft:string",
                   "L": "minecraft:leather", "P": "steel_plate"}),
    "ah64": (["REJ", "DAC", "FMS"],
             {"R": "rotor_assembly", "E": "jet_engine", "J": "radar_module",
              "D": "airframe_kit_light", "A": "cannon_ammo",
              "C": "circuit_board", "F": "steel_frame",
              "M": "composite_panel", "S": "servo_motor"}),
    "f14": (["WEJ", "DAC", "FMS"],
            {"W": "swing_wing_assembly", "E": "jet_engine", "J": "radar_module",
             "D": "airframe_kit_light", "A": "aim9_missile",
             "C": "circuit_board", "F": "steel_frame",
             "M": "composite_panel", "S": "servo_motor"}),
    "j20": (["HEJ", "RPC", "FMS"],
            {"H": "airframe_kit_heavy", "E": "jet_engine", "J": "radar_module",
             "R": "ram_coating", "P": "pl15_missile",
             "C": "circuit_board", "F": "steel_frame",
             "M": "composite_panel", "S": "servo_motor"}),
    "b2": (["HEJ", "LRC", "GMS"],
           {"H": "airframe_kit_heavy", "E": "jet_engine", "J": "radar_module",
            "L": "airframe_kit_light", "R": "ram_coating",
            "C": "circuit_board", "G": "gbu57",
            "M": "composite_panel", "S": "servo_motor"}),
    "icbm_tel": (["DEJ", "PSC", "FMT"],
                 {"D": "launch_chassis", "E": "jet_engine", "J": "radar_module",
                  "P": "minecraft:piston", "S": "servo_motor",
                  "C": "circuit_board", "F": "steel_frame",
                  "M": "composite_panel", "T": "titanium_alloy"}),
    "type_1130": (["DGJ", "ASC", "FMT"],
                  {"D": "launch_chassis", "G": "gatling_assembly",
                   "J": "radar_module", "A": "cannon_ammo",
                   "S": "servo_motor", "C": "circuit_board",
                   "F": "steel_frame", "M": "composite_panel",
                   "T": "titanium_alloy"}),
    "gbu57": (["PPP", " W ", "TCP"],
              {"P": "steel_plate", "W": "warhead_conventional",
               "T": "titanium_alloy", "C": "circuit_board"}),
    "icbm_missile": (["BNJ", "TRC", "FMS"],
                     {"B": "missile_bus", "N": "warhead_nuclear",
                      "J": "radar_module", "T": "titanium_alloy",
                      "R": "rocket_motor", "C": "circuit_board",
                      "F": "steel_frame", "M": "composite_panel",
                      "S": "servo_motor"}),
    "fattah_missile": (["BWR", "TJC", "FMS"],
                       {"B": "missile_bus", "W": "warhead_conventional",
                        "R": "ram_coating", "T": "titanium_alloy",
                        "J": "radar_module", "C": "circuit_board",
                        "F": "steel_frame", "M": "composite_panel",
                        "S": "servo_motor"}),
    "m1a2": (["TEJ", "DSC", "FMP"],
             {"T": "titanium_alloy", "E": "jet_engine", "J": "radar_module",
              "D": "launch_chassis", "S": "servo_motor", "C": "circuit_board",
              "F": "steel_frame", "M": "composite_panel", "P": "tank_shell"}),
    "ram_mk49": (["PJP", "FSF", "CTC"],
                 {"P": "steel_plate", "J": "radar_module", "F": "steel_frame",
                  "S": "servo_motor", "C": "circuit_board", "T": "titanium_alloy"}),
    "f22": (["HEJ", "RAC", "FMS"],
            {"H": "airframe_kit_heavy", "E": "jet_engine", "J": "radar_module",
             "R": "ram_coating", "A": "aim120_missile",
             "C": "circuit_board", "F": "steel_frame",
             "M": "composite_panel", "S": "servo_motor"}),
}

# 解锁闸门：获得该物品即点亮配方
GATE = {
    "steel_ingot": "minecraft:iron_ingot",
    "steel_plate": "steel_ingot",
    "steel_frame": "steel_plate",
    "circuit_board": "steel_plate",
    "servo_motor": "circuit_board",
    "cannon_ammo": "steel_plate",
    "parachute": "steel_plate",
    "titanium_mix": "minecraft:netherite_scrap",
    "titanium_alloy": "titanium_mix",
    "composite_panel": "titanium_alloy",
    "ram_coating": "minecraft:phantom_membrane",
    "jet_engine": "titanium_alloy",
    "rocket_motor": "titanium_alloy",
    "radar_module": "circuit_board",
    "warhead_conventional": "minecraft:tnt",
    "warhead_nuclear": "minecraft:nether_star",
    "airframe_kit_light": "steel_frame",
    "airframe_kit_heavy": "airframe_kit_light",
    "launch_chassis": "steel_frame",
    "rotor_assembly": "composite_panel",
    "swing_wing_assembly": "composite_panel",
    "gatling_assembly": "steel_plate",
    "missile_bus": "steel_frame",
    "ah64": "rotor_assembly",
    "f14": "swing_wing_assembly",
    "icbm_tel": "launch_chassis",
    "type_1130": "gatling_assembly",
    "aim9_missile": "rocket_motor",
    "pl10_missile": "rocket_motor",
    "pl11_missile": "radar_module",
    "pl12_missile": "radar_module",
    "pl15_missile": "radar_module",
    "aim120_missile": "radar_module",
    "gbu57": "warhead_conventional",
    "nuclearbomb": "warhead_nuclear",
    "j20": "airframe_kit_heavy",
    "b2": "airframe_kit_heavy",
    "icbm_missile": "warhead_nuclear",
    "fattah_missile": "missile_bus",
    # 2026-12-06 补全
    "tank_shell": "tungsten_ingot",
    "tank_mg_belt": "steel_plate",
    "ram_missile": "rocket_motor",
    "ram_mk49": "radar_module",
    "m1a2": "launch_chassis",
    "f22": "airframe_kit_heavy",
}


def validate():
    errs = []
    known = set(rc.R) | set(rc.VANILLA) | set(rc.EXTERNAL)
    shaped_ids = set(SHAPED)
    blast_ids = {i for i, r in rc.R.items() if r["station"] == "blast"}
    shapeless_ids = set(rc.R) - shaped_ids - blast_ids
    if shaped_ids | blast_ids | shapeless_ids != set(rc.R):
        errs.append("配方覆盖不全")
    if len(SHAPED) + len(blast_ids) + len(shapeless_ids) != len(rc.R):
        errs.append("配方类型重叠")
    if set(GATE) != set(rc.R):
        errs.append("GATE 未覆盖: %s" % (set(rc.R) - set(GATE)))

    for iid, (pattern, key) in SHAPED.items():
        if iid not in rc.R:
            errs.append("SHAPED 多出 %s" % iid)
            continue
        counts = {}
        for row in pattern:
            if len(row) != 3:
                errs.append("%s pattern 行宽不为 3: %r" % (iid, row))
            for ch in row:
                if ch in (" ", "."):
                    continue
                counts[ch] = counts.get(ch, 0) + 1
        for ch in counts:
            if ch not in key:
                errs.append("%s 缺少字母映射 %s" % (iid, ch))
        for ch in key:
            if ch not in counts:
                errs.append("%s 字母 %s 未出现在 pattern" % (iid, ch))
        got = {}
        for ch, n in counts.items():
            if ch in key:
                got[key[ch]] = got.get(key[ch], 0) + n
        exp = dict(rc.R[iid]["ing"])
        if got != exp:
            errs.append("%s 图案与材料不一致: pattern=%s code=%s" % (iid, got, exp))

    for iid, r in rc.R.items():
        if iid in SHAPED:
            continue
        for ing in r["ing"]:
            if ing not in known and not ing.startswith("minecraft:"):
                errs.append("%s 原料未注册: %s" % (iid, ing))
    return errs, shapeless_ids


def recipe_json(iid):
    r = rc.R[iid]
    if r["station"] == "blast":
        ing = next(iter(r["ing"]))
        return {
            "type": "minecraft:blasting",
            "ingredient": I(ing),
            "result": "%s:%s" % (NS, iid),
            "experience": 0.35 if iid == "steel_ingot" else 0.7,
            "cookingtime": r["time"],
        }
    if iid in SHAPED:
        pattern, key = SHAPED[iid]
        return {
            "type": "minecraft:crafting_shaped",
            "pattern": [row.replace(".", " ") for row in pattern],
            "key": {ch: I(v) for ch, v in key.items()},
            "result": {"item": "%s:%s" % (NS, iid), "count": r["out"]},
        }
    ingredients = []
    for ing, n in r["ing"].items():
        ingredients.extend([I(ing)] * n)
    return {
        "type": "minecraft:crafting_shapeless",
        "ingredients": ingredients,
        "result": {"item": "%s:%s" % (NS, iid), "count": r["out"]},
    }


def advancement_json(iid):
    gate = GATE[iid]
    gid = gate if gate.startswith("minecraft:") else "%s:%s" % (NS, gate)
    return {
        "parent": "minecraft:recipes/root",
        "criteria": {
            "has_the_recipe": {
                "trigger": "minecraft:recipe_unlocked",
                "conditions": {"recipe": "%s:%s" % (NS, iid)},
            },
            "has_gate": {
                "trigger": "minecraft:inventory_changed",
                "conditions": {"items": [{"items": [gid]}]},
            },
        },
        "requirements": [["has_the_recipe", "has_gate"]],
        "rewards": {"recipes": ["%s:%s" % (NS, iid)]},
    }


def main():
    errs, shapeless_ids = validate()
    print("配方覆盖：shaped=%d shapeless=%d blasting=%d，共 %d" % (
        len(SHAPED), len(shapeless_ids),
        sum(1 for r in rc.R.values() if r["station"] == "blast"), len(rc.R)))
    print("校验：", "OK" if not errs else "%d 处错误" % len(errs))
    for e in errs:
        print("  -", e)
    if errs:
        return 1
    if "--dry-run" in sys.argv:
        return 0

    os.makedirs(RECIPE_DIR, exist_ok=True)
    os.makedirs(ADV_DIR, exist_ok=True)
    for iid in rc.R:
        with open(os.path.join(RECIPE_DIR, iid + ".json"), "w", encoding="utf-8") as f:
            json.dump(recipe_json(iid), f, indent=2, ensure_ascii=False)
            f.write("\n")
        with open(os.path.join(ADV_DIR, iid + ".json"), "w", encoding="utf-8") as f:
            json.dump(advancement_json(iid), f, indent=2, ensure_ascii=False)
            f.write("\n")
    print("写出 %d 个配方 + %d 个解锁成就" % (len(rc.R), len(rc.R)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
