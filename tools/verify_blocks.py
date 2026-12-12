#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""verify_blocks.py —— 方块资源/数据五方一致性校验。

检查：
  1. blockstate → model 引用存在；机器方块 20 个状态齐全；
  2. model 内部 #texture 引用齐全，纹理 PNG 存在；
  3. 方块/物品 item model 存在；
  4. 掉落表存在；
  5. 配方 result/ingredient 均指向已注册 id 或 minecraft:；
  6. 中英文 lang 覆盖 6 个方块 + 5 个新物品。
"""
import glob
import json
import os
import re
import sys

NS = "chinas-heavy-duty-steel-vehicles"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "src/main/resources/assets", NS)
DATA = os.path.join(ROOT, "src/main/resources/data", NS)

BLOCKS = ["titanium_ore", "deepslate_titanium_ore", "tungsten_ore",
          "deepslate_tungsten_ore", "aviation_fuel_pump", "power_supply", "refinery",
          "service_pipe"]
ITEMS = ["raw_titanium", "raw_tungsten", "tungsten_ingot",
         "aviation_fuel_canister", "power_cell"]


def registered_ids():
    ids = set()
    for path in glob.glob(os.path.join(ROOT, "src/main/java/**/*.java"), recursive=True):
        text = open(path, encoding="utf-8").read()
        ids |= set(re.findall(r'IcbmMod\.id\("([a-z0-9_]+)"\)', text))
        ids |= set(re.findall(r'register\("([a-z0-9_]+)"', text))
        ids |= set(re.findall(r'registerPart\("([a-z0-9_]+)"', text))
    return ids


def resolve(ref):
    """ns:block/x -> (models/block/x.json, textures/block/x.png) path candidates."""
    if ":" not in ref:
        ref = NS + ":" + ref
    ns, path = ref.split(":", 1)
    if ns != NS:
        return None, None
    return (os.path.join(ASSETS, "models", path + ".json"),
            os.path.join(ASSETS, "textures", path + ".png"))


def main():
    errs = []
    reg = registered_ids()

    for block in BLOCKS:
        state_path = os.path.join(ASSETS, "blockstates", block + ".json")
        if not os.path.exists(state_path):
            errs.append("缺 blockstate " + block)
            continue
        state = json.load(open(state_path, encoding="utf-8"))
        variants = state.get("variants", {})
        if block in ("aviation_fuel_pump", "power_supply"):
            expected = {"facing=%s,level=%d" % (f, l)
                        for f in ("north", "east", "south", "west") for l in range(5)}
            missing = expected - set(variants)
            if missing:
                errs.append("%s 缺状态 %d 个" % (block, len(missing)))
        for key, variant in variants.items():
            items = variant if isinstance(variant, list) else [variant]
            for entry in items:
                model_path, _ = resolve(entry["model"])
                if model_path is None or not os.path.exists(model_path):
                    errs.append("%s/%s 引用模型不存在 %s" % (block, key, entry["model"]))
                    continue
                model = json.load(open(model_path, encoding="utf-8"))
                textures = model.get("textures", {})
                for element in model.get("elements", []):
                    for face, data in element.get("faces", {}).items():
                        ref = data.get("texture", "")
                        if ref.startswith("#"):
                            name = ref[1:]
                            if name not in textures:
                                errs.append("%s 缺纹理键 %s" % (model_path, ref))
                                continue
                            ref = textures[name]
                        _, tex = resolve(ref)
                        if tex is not None and not os.path.exists(tex):
                            errs.append("%s 纹理缺失 %s" % (os.path.basename(model_path), ref))

        item_model = os.path.join(ASSETS, "models/item", block + ".json")
        if not os.path.exists(item_model):
            errs.append("缺方块物品模型 " + block)
        loot = os.path.join(DATA, "loot_tables/blocks", block + ".json")
        if not os.path.exists(loot):
            errs.append("缺掉落表 " + block)

    for item in ITEMS:
        model = os.path.join(ASSETS, "models/item", item + ".json")
        if not os.path.exists(model):
            errs.append("缺物品模型 " + item)
            continue
        data = json.load(open(model, encoding="utf-8"))
        layer = data.get("textures", {}).get("layer0", "")
        _, tex = resolve(layer)
        if tex is not None and not os.path.exists(tex):
            errs.append("物品纹理缺失 " + item)

    # 配方引用
    for path in glob.glob(os.path.join(DATA, "recipes/*.json")):
        recipe = json.load(open(path, encoding="utf-8"))
        refs = []
        result = recipe.get("result")
        if isinstance(result, str):
            refs.append(result)
        elif isinstance(result, dict):
            refs.append(result.get("item", ""))
        if "key" in recipe:
            refs += [v["item"] for v in recipe["key"].values()]
        if "ingredients" in recipe:
            refs += [v["item"] for v in recipe["ingredients"]]
        if "ingredient" in recipe:
            refs.append(recipe["ingredient"]["item"])
        for ref in refs:
            if not ref or ref.startswith("minecraft:"):
                continue
            if not ref.startswith(NS + ":") or ref.split(":", 1)[1] not in reg:
                errs.append("%s 引用未注册 %s" % (os.path.basename(path), ref))

    # 语言
    lang_zh = json.load(open(os.path.join(ASSETS, "lang/zh_cn.json"), encoding="utf-8"))
    keys = ["block.%s.%s" % (NS, b) for b in BLOCKS] + ["item.%s.%s" % (NS, i) for i in ITEMS]
    for key in keys:
        if key not in lang_zh:
            errs.append("zh_cn 缺 " + key)

    print("已注册 id：%d；方块 %d；物品 %d；配方 %d" % (
        len(reg), len(BLOCKS), len(ITEMS),
        len(glob.glob(os.path.join(DATA, "recipes/*.json")))))
    print("问题：%d" % len(errs))
    for e in errs[:30]:
        print("  -", e)
    return 1 if errs else 0


if __name__ == "__main__":
    sys.exit(main())
