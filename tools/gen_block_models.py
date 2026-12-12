#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""gen_block_models.py —— 生成方块模型 / blockstate / 物品模型。

- 矿物：cube_all；
- 功能方块：手写 elements（16³ 体素机器），5 档仪表各一份模型；
- 朝向：模型正面为 +Z（南），blockstate 用 y=0/90/180/270 对应南/西/北/东。
"""
import json
import os

NS = "chinas-heavy-duty-steel-vehicles"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "src/main/resources/assets", NS)
MODEL = os.path.join(ASSETS, "models/block")
ITEM_MODEL = os.path.join(ASSETS, "models/item")
STATE = os.path.join(ASSETS, "blockstates")


def write_json(path, obj):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(obj, f, indent=2, ensure_ascii=False)
        f.write("\n")


def elem(frm, to, side="#side", top="#top", front="#front", down="#side"):
    faces = {}
    for face in ("north", "south", "east", "west", "up", "down"):
        tex = side
        if face == "up":
            tex = top
        elif face == "down":
            tex = down
        elif face == "south":
            tex = front
        faces[face] = {"texture": tex, "uv": [0, 0, 16, 16]}
    return {"from": frm, "to": to, "faces": faces}


def machine_model(kind, level):
    side = "#%s_side" % kind
    top = "#%s_top" % kind
    front = "#%s_front" % kind
    gauge = "#gauge"
    if kind == "fuel_pump":
        elements = [
            elem([1, 0, 1], [15, 3, 15]),
            elem([2, 3, 2], [14, 13, 14]),
            elem([3, 4, 14.02], [13, 12, 14.4]),
            elem([5, 7, 14.4], [11, 11, 14.72], front=gauge),
            elem([3.1, 4.2, 14.4], [4.4, 11.8, 14.56]),
            elem([12, 13, 12], [14, 15, 14]),
            elem([5, 13.2, 12.2], [14, 14.8, 13.8]),
            elem([5, 9, 12], [7, 13.2, 14]),
            elem([4.6, 8.2, 11.6], [7.4, 9.4, 14.4]),
        ]
    else:
        elements = [
            elem([1, 0, 1], [15, 2, 15]),
            elem([2, 2, 2], [14, 12, 14]),
            elem([3, 3, 14.02], [13, 11, 14.4]),
            elem([5, 6, 14.4], [11, 10, 14.72], front=gauge),
            elem([7, 12, 7], [9, 15, 9], top="#copper"),
            elem([6.5, 14.6, 6.5], [9.5, 16, 9.5], top="#copper"),
            elem([3, 12, 3], [5.5, 15, 5.5]),
            elem([10.5, 12, 3], [13, 15, 5.5]),
            elem([1.8, 4, 4], [2.2, 10, 6]),
            elem([13.8, 4, 4], [14.2, 10, 6]),
        ]
    textures = {
        "particle": "%s:block/%s_side" % (NS, kind),
        "side": "%s:block/%s_side" % (NS, kind),
        "top": "%s:block/%s_top" % (NS, kind),
        "front": "%s:block/%s_front" % (NS, kind),
        "gauge": "%s:block/%s_gauge_%d" % (NS, kind, level),
    }
    if kind == "power_supply":
        textures["copper"] = "%s:block/copper_coil" % NS
    return {
        "parent": "minecraft:block/block",
        "textures": textures,
        "elements": elements,
    }


def refinery_model():
    elements = [
        elem([1, 0, 1], [15, 3, 15]),
        elem([2, 3, 2], [14, 12, 14]),
        elem([4, 4, 13.55], [12, 10, 14.05], front="#glass"),
        elem([11, 12, 11], [14, 16, 14]),
        elem([2, 8.5, 13.4], [4.2, 10.5, 14.4]),
        elem([3.2, 11.2, 14.0], [12.8, 12.0, 14.3]),
    ]
    return {
        "parent": "minecraft:block/block",
        "textures": {
            "particle": "%s:block/refinery_side" % NS,
            "side": "%s:block/refinery_side" % NS,
            "top": "%s:block/refinery_top" % NS,
            "front": "%s:block/refinery_front" % NS,
            "glass": "%s:block/refinery_glass" % NS,
        },
        "elements": elements,
    }


def main():
    # 矿物
    for ore in ("titanium_ore", "deepslate_titanium_ore", "tungsten_ore",
                "deepslate_tungsten_ore"):
        write_json(os.path.join(MODEL, ore + ".json"), {
            "parent": "minecraft:block/cube_all",
            "textures": {"all": "%s:block/%s" % (NS, ore)},
        })
        write_json(os.path.join(STATE, ore + ".json"), {
            "variants": {"": {"model": "%s:block/%s" % (NS, ore)}}
        })
        write_json(os.path.join(ITEM_MODEL, ore + ".json"), {
            "parent": "%s:block/%s" % (NS, ore)
        })

    # 功能方块：5 档模型 + 4 朝向 blockstate
    for kind, block_id in (("fuel_pump", "aviation_fuel_pump"),
                           ("power_supply", "power_supply")):
        for level in range(5):
            write_json(os.path.join(MODEL, "%s_%d.json" % (kind, level)),
                       machine_model(kind, level))
        variants = {}
        for facing, y in (("south", 0), ("west", 90), ("north", 180), ("east", 270)):
            for level in range(5):
                variants["facing=%s,level=%d" % (facing, level)] = {
                    "model": "%s:block/%s_%d" % (NS, kind, level),
                    "y": y,
                }
        write_json(os.path.join(STATE, block_id + ".json"), {"variants": variants})
        write_json(os.path.join(ITEM_MODEL, block_id + ".json"), {
            "parent": "%s:block/%s_4" % (NS, kind)
        })

    # 提炼机
    write_json(os.path.join(MODEL, "refinery.json"), refinery_model())
    variants = {}
    for facing, y in (("south", 0), ("west", 90), ("north", 180), ("east", 270)):
        variants["facing=%s" % facing] = {"model": "%s:block/refinery" % NS, "y": y}
    write_json(os.path.join(STATE, "refinery.json"), {"variants": variants})
    write_json(os.path.join(ITEM_MODEL, "refinery.json"), {
        "parent": "%s:block/refinery" % NS
    })

    # 新物品
    for item in ("raw_titanium", "raw_tungsten", "tungsten_ingot",
                 "aviation_fuel_canister", "power_cell"):
        write_json(os.path.join(ITEM_MODEL, item + ".json"), {
            "parent": "item/generated",
            "textures": {"layer0": "%s:item/%s" % (NS, item)},
        })

    print("block models:", len(os.listdir(MODEL)))
    print("blockstates:", len(os.listdir(STATE)))
    print("item models:", len(os.listdir(ITEM_MODEL)))


if __name__ == "__main__":
    main()
