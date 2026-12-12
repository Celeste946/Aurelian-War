#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""verify_content.py —— 物品 / 配方 / 模型 / 贴图 / 语言 五方一致性校验。

检查：
  1. IcbmRegistry.java 里注册的 id 集合；
  2. 38 条配方：文件存在、result 与文件名一致、原料均为已注册 id 或 minecraft:；
  3. 38 个 item model 与 16×16 贴图存在；
  4. 38 个解锁成就存在且 rewards.recipes 指向同一条配方；
  5. lang 的 zh_cn / en_us 均有 item.<ns>.<id>。
"""
import json
import os
import re
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import recipe_cost as rc  # noqa: E402

NS = "chinas-heavy-duty-steel-vehicles"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "src/main/resources/assets", NS)
DATA = os.path.join(ROOT, "src/main/resources/data", NS)
REG_JAVA = os.path.join(ROOT, "src/main/java/chinese/steel/com/registry/IcbmRegistry.java")
# 物品/方块常量分散在三个注册类里；只扫 IcbmRegistry 会把 tungsten_ingot /
# aviation_fuel_pump 这类原料误报成「未注册」。
REG_SRCS = [REG_JAVA,
            os.path.join(ROOT, "src/main/java/chinese/steel/com/registry/ModItems.java"),
            os.path.join(ROOT, "src/main/java/chinese/steel/com/registry/ModBlocks.java")]


EXISTING = {
    "icbm_tel", "type_1130", "ah64", "b2", "j20", "f14", "parachute",
    "cannon_ammo", "aim9_missile",
    "aim120_missile", "pl10_missile", "pl15_missile", "icbm_missile", "fattah_missile",
    "gbu57", "nuclearbomb",
    # 2026-12-06：载具/导弹图标是大图（64×64 / 256×256），不是新增的 16×16 中间件图标
    "m1a2", "f22", "ram_missile",
}


def png_size(path):
    d = open(path, "rb").read()
    return struct.unpack(">II", d[16:24])


def resolve_item_texture(model_rel):
    """沿 parent 链找出 item 模型实际引用的贴图路径（相对 assets/<ns>/）。

    方块物品的 item 模型只有 `parent: <ns>:block/xxx`，没有 `textures.layer0`；
    旧的只查 layer0 的写法会把这类物品报成「缺贴图」（ram_mk49 / refinery 这类）。
    优先级：layer0 → particle → all → 任一贴图值。
    """
    seen = set()
    cur = model_rel
    for _ in range(6):
        if not cur or cur in seen:
            return None
        seen.add(cur)
        ns, _, rel = cur.partition(":") if ":" in cur else ("minecraft", "", cur)
        base = os.path.join(ROOT, "src/main/resources/assets", ns, "models")
        path = os.path.join(base, rel + ".json")
        if not os.path.exists(path):
            return None
        model = json.load(open(path, encoding="utf-8"))
        tex = model.get("textures", {})
        for k in ("layer0", "particle", "all"):
            if k in tex:
                return tex[k]
        if tex:
            return next(iter(tex.values()))
        cur = model.get("parent")
    return None



def registered_ids():
    ids = set()
    for path in REG_SRCS:
        src = open(path, encoding="utf-8").read()
        ids |= set(re.findall(r'IcbmMod\.id\("([a-z0-9_]+)"\)', src))
        ids |= set(re.findall(r'registerPart\("([a-z0-9_]+)"', src))
        ids |= set(re.findall(r'register\("([a-z0-9_]+)"', src))
    return ids


def main():
    errs = []
    reg = registered_ids()
    lang_zh = json.load(open(os.path.join(ASSETS, "lang/zh_cn.json"), encoding="utf-8"))
    lang_en = json.load(open(os.path.join(ASSETS, "lang/en_us.json"), encoding="utf-8"))

    for iid in rc.R:
        # 配方
        rp = os.path.join(DATA, "recipes", iid + ".json")
        if not os.path.exists(rp):
            errs.append("缺配方 " + iid)
            continue
        r = json.load(open(rp, encoding="utf-8"))
        result = r["result"]
        rid = result if isinstance(result, str) else result["item"]
        if rid != "%s:%s" % (NS, iid):
            errs.append("配方 result 不符 %s -> %s" % (iid, rid))
        ings = []
        if r["type"] == "minecraft:crafting_shaped":
            ings = [v["item"] for v in r["key"].values()]
        elif r["type"] == "minecraft:crafting_shapeless":
            ings = [v["item"] for v in r["ingredients"]]
        elif r["type"] == "minecraft:blasting":
            ings = [r["ingredient"]["item"]]
        for ing in ings:
            if ing.startswith("minecraft:"):
                continue
            if ing.split(":", 1)[1] not in reg or not ing.startswith(NS + ":"):
                errs.append("%s 引用了未注册原料 %s" % (iid, ing))

        # 模型 / 贴图（沿 parent 链解析，兼容 type_1130 -> item/type1130、方块物品 -> block/xxx）
        mp = os.path.join(ASSETS, "models/item", iid + ".json")
        if not os.path.exists(mp):
            errs.append("缺模型 " + iid)
            tp = None
        else:
            layer = resolve_item_texture("%s:item/%s" % (NS, iid))
            if not layer:
                errs.append("模型无可解析贴图 " + iid)
                tp = None
            else:
                rel = layer.split(":", 1)[1] if ":" in layer else layer
                tp = os.path.join(ASSETS, "textures", rel + ".png")
                if not os.path.exists(tp):
                    errs.append("缺贴图 " + iid + " -> " + layer)
                    tp = None
        # 方块物品（有 blockstate）用 3D 方块模型 + 1024 贴图，不吃「图标必须 16×16」这条；
        # 它的显示名也走 block.<ns>.<id>，不是 item.<ns>.<id>。
        is_block_item = os.path.exists(
            os.path.join(ASSETS, "blockstates", iid + ".json"))
        if tp and not is_block_item:
            w, h = png_size(tp)
            if iid not in EXISTING:
                if (w, h) != (16, 16):
                    errs.append("%s 新图标应为 16x16，实为 %dx%d" % (iid, w, h))
            elif w not in (16, 32, 64, 128, 256) or w != h:
                errs.append("%s 贴图尺寸异常 %dx%d（应为 16/32/64/128/256 的正方形）" % (iid, w, h))

        # 成就
        ap = os.path.join(DATA, "advancements/recipes", iid + ".json")
        if not os.path.exists(ap):
            errs.append("缺成就 " + iid)
        else:
            a = json.load(open(ap, encoding="utf-8"))
            if a["rewards"]["recipes"] != ["%s:%s" % (NS, iid)]:
                errs.append("成就 rewards 不符 " + iid)

        # 语言
        key = "item.%s.%s" % (NS, iid)
        bkey = "block.%s.%s" % (NS, iid)
        for lang, name in ((lang_zh, "zh_cn"), (lang_en, "en_us")):
            if key in lang:
                continue
            if is_block_item and bkey in lang:
                continue    # BlockItem 的 getDescriptionId() 返回 block.<ns>.<id>
            errs.append("%s 缺 %s（方块物品可用 %s）" % (name, key, bkey))

    # ---- 覆盖度：语言文件反推物品/方块全集，检查「是否每个都有合成来源」----
    # 只把「矿石 / 原矿」列为豁免（世界生成或掉落，按设计不做配方）。
    NO_RECIPE_BY_DESIGN = {
        "titanium_ore", "deepslate_titanium_ore",
        "tungsten_ore", "deepslate_tungsten_ore",
        "raw_titanium", "raw_tungsten",
    }
    # 只认「item/block.<ns>.<id>」这三段式键：带后续点的键是 tooltip 子键
    # （item.<ns>.xxx.hint 之类），不是独立物品。
    pat = re.compile(r"^(?:item|block)\.%s\.([a-z0-9_]+)$" % re.escape(NS))
    all_items = {m.group(1) for m in (pat.match(k) for k in lang_zh) if m}
    crafted = set()
    for f in os.listdir(os.path.join(DATA, "recipes")):
        d = json.load(open(os.path.join(DATA, "recipes", f), encoding="utf-8"))
        r = d.get("result")
        rid = r if isinstance(r, str) else (r or {}).get("item")
        if rid and rid.startswith(NS + ":"):
            crafted.add(rid.split(":", 1)[1])
    uncovered = sorted(all_items - crafted - NO_RECIPE_BY_DESIGN)
    if uncovered:
        errs.append("无合成来源的物品：%s" % ", ".join(uncovered))
    print("物品/方块全集：%d（生成配方 %d 条 + 手写 %d 条，豁免 %d 项世界生成/掉落）" % (
        len(all_items), len(rc.R),
        len({c for c in crafted if c not in rc.R}), len(NO_RECIPE_BY_DESIGN)))

    print("注册 id：%d" % len(reg))
    print("配方 / 模型 / 贴图 / 成就 / 语言：%d 项" % len(rc.R))
    print("问题：%d" % len(errs))
    for e in errs[:30]:
        print("  -", e)
    return 1 if errs else 0


if __name__ == "__main__":
    sys.exit(main())
