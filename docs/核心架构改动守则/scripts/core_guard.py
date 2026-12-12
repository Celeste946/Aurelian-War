#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""核心架构守则的机械检查器。

用途：为「改核心代码前必须先做影响分析」提供可核对的事实，而不是凭记忆。

子命令
------
inventory            列出全部 Java 文件的核心分级，报告未登记/已消失的项
impact <类名|路径>    反向依赖清单 + 命中契约 + 结论卡骨架
audit                跨文件契约一致性（音效/着色器/网格/追踪范围/动作位/协议通道）

用法（在项目根目录）
    python docs/核心架构改动守则/scripts/core_guard.py inventory
    python docs/核心架构改动守则/scripts/core_guard.py impact FlightModel
    python docs/核心架构改动守则/scripts/core_guard.py audit

退出码：0 全部通过；1 存在 FAIL。
"""

import json
import os
import re
import sys
from collections import defaultdict

# ---------------------------------------------------------------- 路径与常量

MOD_ID = "chinas-heavy-duty-steel-vehicles"
ASSETS = os.path.join("src", "main", "resources", "assets", MOD_ID)

# T0：内核契约。改这里必须走完整门禁。
TIER0 = {
    "src/main/java/chinese/steel/com/entity/FlightModel.java": ("C3", "唯一积分体；双端同字节码"),
    "src/main/java/chinese/steel/com/entity/FlightSpec.java": ("C3", "机型参数真源；liftK 由失速速度反解"),
    "src/main/java/chinese/steel/com/entity/FlightBody.java": ("C9", "积分体端口；方法名受 remap 约束"),
    "src/main/java/chinese/steel/com/entity/FlightInput.java": ("C2", "16 位动作掩码已占满"),
    "src/main/java/chinese/steel/com/entity/flight/AircraftAttitudeCodec.java": ("C2", "62bit 单槽，无版本协商"),
    "src/main/java/chinese/steel/com/entity/flight/AircraftInputCodec.java": ("C2", "3x8bit 打进 INT"),
    "src/main/java/chinese/steel/com/entity/flight/PositionAuthority.java": ("C4", "三条位置写入路径的唯一闸门"),
    "src/main/java/chinese/steel/com/entity/flight/AttitudeIntegrator.java": ("C3", "体轴/世界Y/航迹补差分离"),
    "src/main/java/chinese/steel/com/entity/flight/OrientationInterp.java": ("C3", "orientationAt 契约实现"),
    "src/main/java/chinese/steel/com/net/IcbmNetwork.java": ("C2", "唯一网络网关；13 段分派"),
    "src/main/java/chinese/steel/com/registry/IcbmRegistry.java": ("C1", "id/尺寸/追踪范围真源"),
    "src/main/java/chinese/steel/com/IcbmMod.java": ("C1", "mod id 与 id() 工厂"),
    "src/main/java/chinese/steel/com/entity/JetCockpit.java": ("C9", "视角端口 + 机型白名单集中点"),
    "src/main/java/chinese/steel/com/entity/F14Stations.java": ("C1", "挂点表，渲染/发射索引互补"),
    "src/client/java/chinese/steel/com/client/model/IcbmMesh.java": ("C6", "顶点布局；每三角形 4 顶点"),
    "src/client/java/chinese/steel/com/client/model/IcbmMeshLibrary.java": ("C6", "网格↔纹理硬配对"),
    "src/client/java/chinese/steel/com/client/IcbmClient.java": ("C9", "客户端唯一总装点"),
    "src/client/java/chinese/steel/com/client/input/VehicleInputMode.java": ("C9", "机型白名单 + 原版直通规则"),
    "src/main/java/chinese/steel/com/mixin/LivingEntityMixin.java": ("C5", "离机后禁攀爬"),
    "src/client/java/chinese/steel/com/client/mixin/CameraMixin.java": ("C5", "setup HEAD×2 + TAIL，顺序不保证"),
    "src/client/java/chinese/steel/com/client/mixin/GameRendererMixin.java": ("C5", "依赖 prepareCullFrustum 描述符"),
    "src/client/java/chinese/steel/com/client/mixin/KeyboardHandlerMixin.java": ("C5", "载具模态拦截 keyPress"),
    "src/client/java/chinese/steel/com/client/mixin/MouseHandlerMixin.java": ("C5", "三路注入合并"),
    "src/client/java/chinese/steel/com/client/mixin/MouseHandlerAccessor.java": ("C5", "依赖 accumulatedDX/DY 字段名"),
    "src/client/java/chinese/steel/com/client/mixin/PlayerRendererMixin.java": ("C5", "pushPose/popPose 必须成对"),
}

TIER1 = {
    "src/main/java/chinese/steel/com/entity/AbstractAircraftEntity.java": ("C4", "AH-64/B-2 专用基类；10 同步槽"),
    "src/main/java/chinese/steel/com/entity/F14Entity.java": ("C4/C7", "纯 Entity；位置镜像 + 后掠角"),
    "src/main/java/chinese/steel/com/entity/J20Entity.java": ("C4/C7", "纯 Entity；隐身/雷达/挂载"),
    "src/main/java/chinese/steel/com/entity/Ah64Entity.java": ("C4", "继承 AbstractAircraftEntity"),
    "src/main/java/chinese/steel/com/entity/B2BomberEntity.java": ("C4", "容量常量被 HUD 直接读"),
    "src/main/java/chinese/steel/com/entity/TelLauncherEntity.java": ("C7", "13 个 NBT 字段；驻机协议"),
    "src/main/java/chinese/steel/com/entity/Type1130Entity.java": ("C3", "炮塔回旋 + 弹道消费方"),
    "src/main/java/chinese/steel/com/entity/IcbmMissileEntity.java": ("C7", "31 个 NBT 字段；三阶段状态机"),
    "src/main/java/chinese/steel/com/entity/AircraftMissileEntity.java": ("C6", "追踪范围 ↔ 渲染距离配对"),
    "src/main/java/chinese/steel/com/entity/flight/AircraftDismount.java": ("C9", "三处 instanceof 分派 + 静态状态"),
    "src/main/java/chinese/steel/com/entity/StealthState.java": ("C7", "NBT 持久化"),
    "src/main/java/chinese/steel/com/entity/hitbox/OBB.java": ("C3", "弹道命中唯一几何真源"),
    "src/main/java/chinese/steel/com/entity/NuclearBlast.java": ("C3", "只处理 LivingEntity"),
    "src/main/java/chinese/steel/com/entity/MunitionRules.java": ("C8", "SavedData 名不可改"),
    "src/client/java/chinese/steel/com/client/camera/JetCameraFollower.java": ("C5", "yRot/yRotO 同步增量"),
    "src/client/java/chinese/steel/com/client/camera/JetCameraController.java": ("C5", "reset 与 pilotedBy 同源"),
    "src/client/java/chinese/steel/com/client/hud/AircraftHud.java": ("C9", "全机型 HUD 分派"),
    "src/client/java/chinese/steel/com/client/render/F14Renderer.java": ("C6", "玻璃逐顶点 alpha；挂点索引"),
    "src/client/java/chinese/steel/com/client/render/J20Renderer.java": ("C6", "内衬 + 玻璃双 pass"),
    "src/client/java/chinese/steel/com/client/seek/MissileSeek.java": ("C9", "候选过滤 instanceof 链"),
    "src/client/java/chinese/steel/com/client/input/VehicleKey.java": ("C8", "枚举名即配置键"),
    "src/client/java/chinese/steel/com/client/F14ControlHandler.java": ("C2", "上升沿检测在客户端"),
    "src/client/java/chinese/steel/com/client/J20ControlHandler.java": ("C2", "上升沿检测在客户端"),
}

TIER3 = {
    "src/main/java/chinese/steel/com/ballistics/BallisticSolver.java",
    "src/main/java/chinese/steel/com/ballistics/BallisticParams.java",
    "src/main/java/chinese/steel/com/radar/RadarModel.java",
    "src/main/java/chinese/steel/com/radar/RadarBand.java",
    "src/main/java/chinese/steel/com/command/IcbmCommand.java",
    "src/main/java/chinese/steel/com/command/J20ManeuverCommand.java",
    "src/main/java/chinese/steel/com/entity/ManeuverController.java",
    "src/main/java/chinese/steel/com/entity/RcsProfile.java",
    "src/main/java/chinese/steel/com/entity/RadarSignature.java",
    "src/main/java/chinese/steel/com/entity/hitbox/ObbEntity.java",
    "src/main/java/chinese/steel/com/entity/hitbox/ObbHitbox.java",
}


def find_root():
    here = os.path.dirname(os.path.abspath(__file__))
    cur = here
    for _ in range(6):
        if os.path.isdir(os.path.join(cur, "src", "main", "java")):
            return cur
        cur = os.path.dirname(cur)
    sys.exit("无法定位项目根目录（从 %s 向上未找到 src/main/java）" % here)


ROOT = find_root()


def rel(path):
    return os.path.relpath(path, ROOT).replace("\\", "/")


def all_java():
    out = []
    for base in ("src/main/java", "src/client/java"):
        for dirpath, _, files in os.walk(os.path.join(ROOT, base)):
            for f in files:
                if f.endswith(".java"):
                    out.append(rel(os.path.join(dirpath, f)))
    return sorted(out)


def classify(rp):
    if rp in TIER0:
        return "T0"
    if rp in TIER1:
        return "T1"
    if rp in TIER3:
        return "T3"
    if rp.startswith("src/client/java/chinese/steel/com/client/mixin/"):
        return "T0"
    if "/net/" in rp or rp.endswith("Payload.java"):
        return "T0"
    if "/entity/" in rp or "/flight/" in rp or "/hitbox/" in rp:
        return "T1"
    if rp.startswith("src/client/java/"):
        return "T2"
    if "/radar/" in rp:
        return "T2"
    return "T3"


def contracts_for(rp):
    """返回 (契约编号, 理由)。未登记的文件按目录给默认值。"""
    if rp in TIER0:
        return TIER0[rp]
    if rp in TIER1:
        return TIER1[rp]
    if rp.endswith("Payload.java"):
        return ("C2", "字段序即协议，无版本协商")
    if "/net/" in rp:
        return ("C2", "网络层")
    if "/client/mixin/" in rp or "/com/mixin/" in rp:
        return ("C5", "mixin 注入点")
    if "/client/model/" in rp:
        return ("C6", "顶点/网格契约")
    if "/entity/" in rp or "/flight/" in rp:
        return ("C4", "实体状态/同步")
    return ("—", "未登记")


def read(rp):
    with open(os.path.join(ROOT, rp), "r", encoding="utf-8", errors="replace") as fh:
        return fh.read()


def read_asset(*parts):
    path = os.path.join(ROOT, ASSETS, *parts)
    if not os.path.isfile(path):
        return None
    with open(path, "r", encoding="utf-8", errors="replace") as fh:
        return fh.read()


# ---------------------------------------------------------------- inventory

def cmd_inventory(_args):
    files = all_java()
    buckets = defaultdict(list)
    for rp in files:
        buckets[classify(rp)].append(rp)

    print("# 核心分级清单（实测）\n")
    print("| 等级 | 文件数 | 行数合计 |")
    print("|---|---:|---:|")
    for tier in ("T0", "T1", "T2", "T3"):
        lines = 0
        for rp in buckets[tier]:
            with open(os.path.join(ROOT, rp), "r", encoding="utf-8", errors="replace") as fh:
                lines += sum(1 for _ in fh)
        print("| %s | %d | %d |" % (tier, len(buckets[tier]), lines))
    print("\n合计 %d 个 Java 文件\n" % len(files))

    print("## T0 明细（改动需完整门禁）\n")
    print("| 文件 | 行 | 命中契约 | 理由 |")
    print("|---|---:|---|---|")
    for rp in buckets["T0"]:
        contracts, why = contracts_for(rp)
        with open(os.path.join(ROOT, rp), "r", encoding="utf-8", errors="replace") as fh:
            n = sum(1 for _ in fh)
        print("| `%s` | %d | %s | %s |" % (rp.split("/java/")[-1], n, contracts, why))

    missing = [p for p in list(TIER0) + list(TIER1) if not os.path.isfile(os.path.join(ROOT, p))]
    if missing:
        print("\n## WARN 已消失的登记项\n")
        for p in missing:
            print("- `%s`（清单里登记了，但文件不存在）" % p)
    return 0


# ---------------------------------------------------------------- impact

def resolve_target(target):
    if os.path.isfile(target) or os.path.isfile(os.path.join(ROOT, target)):
        rp = rel(os.path.abspath(os.path.join(ROOT, target)))
        return [rp]
    name = target.split(".")[-1]
    if not name.endswith(".java"):
        name += ".java"
    hits = [rp for rp in all_java() if os.path.basename(rp) == name]
    if not hits:
        hits = [rp for rp in all_java()
                if os.path.basename(rp)[:-5].lower() == name[:-5].lower()]
    return hits


def cmd_impact(args):
    if not args:
        sys.exit("用法：core_guard.py impact <类名|相对路径>")
    targets = resolve_target(args[0])
    if not targets:
        sys.exit("未找到目标：%s" % args[0])
    if len(targets) > 1:
        print("⚠ 同名类有 %d 个，分别分析：\n" % len(targets))

    for target in targets:
        stem = os.path.basename(target)[:-5]
        tier = classify(target)
        contracts, why = contracts_for(target)
        source_side = "client" if target.startswith("src/client") else "main"

        print("## %s（%s）\n" % (stem, tier))
        print("- 路径：`%s`" % target)
        print("- 命中契约：%s — %s" % (contracts, why))
        print("- 源集：%s" % source_side)

        pat = re.compile(r"\b%s\b" % re.escape(stem))
        rows = []
        for rp in all_java():
            if rp == target:
                continue
            text = read(rp)
            lines = []
            for i, line in enumerate(text.splitlines(), 1):
                if pat.search(line):
                    lines.append(i)
            if lines:
                rows.append((rp, len(lines), lines[:6]))

        rows.sort(key=lambda r: (-r[1], r[0]))
        print("- 反向依赖：**%d** 个文件\n" % len(rows))
        if not rows:
            print("> 无任何引用。仍要确认是否有反射 / 资源 / 命名约定依赖。\n")
            continue

        print("| 引用文件 | 等级 | 次数 | 首个行号 |")
        print("|---|---|---:|---|")
        for rp, count, lines in rows:
            cross = " ⚠跨源集" if (rp.startswith("src/client") != (source_side == "client")) else ""
            print("| `%s`%s | %s | %d | %s |"
                  % (rp.split("/java/")[-1], cross, classify(rp), count,
                     ", ".join(str(x) for x in lines)))

        t0 = [r for r in rows if classify(r[0]) == "T0"]
        t1 = [r for r in rows if classify(r[0]) == "T1"]
        if tier in ("T0", "T1") and len(rows) >= 2:
            print("\n### 判定提示\n")
            print("- 反向依赖 ≥ 2 ⇒ 按共享契约处理，禁止直接改签名/语义。")
            if t0:
                print("- 引用方含 **%d 个 T0 文件** ⇒ 改动必须同步这些文件的读法。" % len(t0))
            if t1:
                print("- 引用方含 **%d 个 T1 文件** ⇒ 至少影响对应机型/子系统。" % len(t1))
            print("- 逐个确认引用点是**读**还是**写**；写方优先级更高。")
            print("- 逐条判定 F1–F6（见 `references/04-影响分析工作表.md` §1）。")

        print("\n### 结论卡骨架\n")
        print("```markdown")
        print("**改动摘要**：<一句话>")
        print("**核心等级**：%s" % tier)
        print("**命中契约**：%s" % contracts)
        print("")
        print("| 文件:行 | 读/写 | 用途 |")
        print("|---|---|---|")
        for rp, _, lines in rows[:12]:
            print("| `%s:%d` | 待填 | 待填 |" % (rp.split("/java/")[-1], lines[0]))
        print("```\n")
    return 0


# ---------------------------------------------------------------- audit

class Report:
    def __init__(self):
        self.fails = 0
        self.warns = 0

    def ok(self, msg):
        print("PASS  %s" % msg)

    def warn(self, msg):
        self.warns += 1
        print("WARN  %s" % msg)

    def fail(self, msg):
        self.fails += 1
        print("FAIL  %s" % msg)


def audit_sounds(rep):
    raw = read_asset("sounds.json")
    if raw is None:
        rep.fail("缺失 sounds.json")
        return
    data = json.loads(raw)
    reg = read("src/main/java/chinese/steel/com/registry/IcbmRegistry.java")
    registered = set(re.findall(r'registerSound\("([^"]+)"\)', reg))

    for key in sorted(set(data) - registered):
        rep.fail("sounds.json 有键 `%s`，但 IcbmRegistry 未注册同名 SoundEvent" % key)
    for key in sorted(registered - set(data)):
        rep.fail("IcbmRegistry 注册了 `%s`，但 sounds.json 缺少同名键" % key)

    for key, entry in data.items():
        for snd in entry.get("sounds", []):
            name = snd if isinstance(snd, str) else snd.get("name", "")
            if ":" not in name:
                rep.fail("sounds.json[%s] 的 `%s` 未全限定，会被解析成 minecraft:%s"
                         % (key, name, name))
            elif not os.path.isfile(os.path.join(ROOT, ASSETS, "sounds", name.split(":", 1)[1] + ".ogg")):
                rep.warn("sounds.json[%s] 引用的 %s.ogg 不存在" % (key, name.split(":", 1)[1]))

    if rep.fails == 0:
        rep.ok("音效：%d 个 id 双端一致且全限定" % len(data))


def audit_shaders(rep):
    base = os.path.join(ROOT, ASSETS, "shaders", "core")
    if not os.path.isdir(base):
        rep.fail("缺失 shaders/core 目录")
        return
    jsons = sorted(f for f in os.listdir(base) if f.endswith(".json"))
    bad = 0
    for js in jsons:
        name = js[:-5]
        with open(os.path.join(base, js), "r", encoding="utf-8") as fh:
            try:
                cfg = json.load(fh)
            except json.JSONDecodeError as exc:
                rep.fail("%s 不是合法 JSON：%s" % (js, exc))
                bad += 1
                continue
        for slot in ("vertex", "fragment"):
            ref = cfg.get(slot, "")
            if ref != "%s:%s" % (MOD_ID, name):
                rep.fail("%s 的 %s 为 `%s`，应为 `%s:%s`" % (js, slot, ref, MOD_ID, name))
                bad += 1
        for ext in (".vsh", ".fsh"):
            if not os.path.isfile(os.path.join(base, name + ext)):
                rep.fail("%s 缺少同名 %s" % (js, ext))
                bad += 1
    if bad == 0:
        rep.ok("着色器：%d 组 json/vsh/fsh 自洽" % len(jsons))


def audit_meshes(rep):
    lib_path = "src/client/java/chinese/steel/com/client/model/IcbmMeshLibrary.java"
    lib = read(lib_path)
    pattern = re.compile(
        r'loadOne\(\s*rm,\s*loaded,\s*([A-Z0-9_]+),\s*"([^"]+)",\s*"([^"]+)"\s*\)', re.S)
    pairs = pattern.findall(lib)
    if not pairs:
        rep.fail("未能从 IcbmMeshLibrary 解析出任何 loadOne 配对")
        return

    bad = 0
    referenced_models = set()
    for const, model, texture in pairs:
        referenced_models.add(model)
        if not os.path.isfile(os.path.join(ROOT, ASSETS, model)):
            rep.fail("loadOne(%s) 的模型 %s 不存在" % (const, model))
            bad += 1
        if not os.path.isfile(os.path.join(ROOT, ASSETS, texture)):
            rep.fail("loadOne(%s) 的纹理 %s 不存在" % (const, texture))
            bad += 1

    entity_dir = os.path.join(ROOT, ASSETS, "entity")
    if os.path.isdir(entity_dir):
        for f in sorted(os.listdir(entity_dir)):
            if f.endswith("_mesh.json") and "entity/" + f not in referenced_models:
                rep.warn("网格 %s 存在但未被 loadOne 引用（孤儿资产）" % f)

    if bad == 0:
        rep.ok("网格：%d 组 model/texture 配对齐全" % len(pairs))


def audit_tracking(rep):
    reg = read("src/main/java/chinese/steel/com/registry/IcbmRegistry.java")
    blocks = reg.split("Registry.register(")[1:]
    checked = 0
    bad = 0
    for block in blocks:
        cls = re.search(r'EntityType\.Builder\.<(\w+)>', block)
        rng = re.search(r'clientTrackingRange\((\d+)\)', block)
        eid = re.search(r'IcbmMod\.id\("([^"]+)"\)', block)
        if not (cls and rng):
            continue
        class_name = cls.group(1)
        tracking = int(rng.group(1))
        target = None
        for rp in all_java():
            if os.path.basename(rp) == class_name + ".java":
                target = rp
                break
        if target is None:
            continue
        text = read(target)
        m = re.search(r'RENDER_DIST_SQR\s*=\s*(\d+)(?:\.0D?)?\s*\*\s*(\d+)', text)
        if not m:
            continue
        checked += 1
        radius = int(m.group(1))
        expected = radius // 16
        if expected != tracking:
            rep.fail("%s：clientTrackingRange(%d) 与 RENDER_DIST_SQR=%d² 不配对，应为 %d"
                     % (class_name, tracking, radius, expected))
            bad += 1
    if bad == 0:
        rep.ok("追踪范围：%d 对 clientTrackingRange ↔ RENDER_DIST_SQR 配对正确" % checked)


def audit_actions(rep):
    src = read("src/main/java/chinese/steel/com/entity/FlightInput.java")
    bits = [int(n) for n in re.findall(r'ACT_\w+\s*=\s*1\s*<<\s*(\d+)', src)]
    # `= 1` 等价于 bit 0，正则抓不到，单独补
    if re.search(r'ACT_\w+\s*=\s*1\s*;', src):
        bits.append(0)
    if not bits:
        rep.warn("FlightInput 未解析出动作位")
        return
    used = sorted(set(bits))
    free = [b for b in range(16) if b not in used]
    high = [b for b in used if b >= 16]
    if high:
        rep.fail("动作位 %s ≥16，short 掩码装不下（需升级 payload 为 int）" % high)
    else:
        rep.ok("动作位：最高 bit %d，剩余 short 空位 %s" % (max(used), free or "无"))
    if free and max(used) == 15:
        rep.warn("bit 15 已占用；剩余位 %s 若属主包保留位，占用会破坏同装兼容" % free)


def audit_channels(rep):
    """通道 id 唯一性 + 每个 Payload 都有人收（C2S 在网关，S2C 在客户端总装点）。"""
    net = read("src/main/java/chinese/steel/com/net/IcbmNetwork.java")
    client = read("src/client/java/chinese/steel/com/client/IcbmClient.java")

    ids = {}
    for rp in all_java():
        if not rp.endswith("Payload.java"):
            continue
        for cid in re.findall(r'PacketType\.create\(\s*IcbmMod\.id\("([^"]+)"\)', read(rp)):
            ids.setdefault(cid, []).append(os.path.basename(rp)[:-5])

    dup = {k: v for k, v in ids.items() if len(v) > 1}
    if dup:
        for cid, owners in dup.items():
            rep.fail("通道 id `%s` 被多个 Payload 共用：%s" % (cid, owners))
    else:
        rep.ok("协议：%d 个通道 id 唯一" % len(ids))

    orphans = []
    counts = {"C2S": 0, "S2C": 0}
    for rp in all_java():
        if not rp.endswith("Payload.java"):
            continue
        cls = os.path.basename(rp)[:-5]
        if cls in net:
            counts["C2S"] += 1
        elif cls in client:
            counts["S2C"] += 1
        else:
            orphans.append(cls)
    for cls in orphans:
        rep.fail("%s 既未在 IcbmNetwork（C2S）也未在 IcbmClient（S2C）被引用" % cls)
    if not orphans:
        rep.ok("协议：%d 个 Payload 均有人收（C2S %d / S2C %d）"
               % (counts["C2S"] + counts["S2C"], counts["C2S"], counts["S2C"]))


def cmd_audit(_args):
    rep = Report()
    print("# 契约一致性审计\n")
    audit_sounds(rep)
    audit_shaders(rep)
    audit_meshes(rep)
    audit_tracking(rep)
    audit_actions(rep)
    audit_channels(rep)
    print("\n---\nFAIL %d / WARN %d" % (rep.fails, rep.warns))
    return 1 if rep.fails else 0


# ---------------------------------------------------------------- main

def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 0
    cmd = sys.argv[1]
    args = sys.argv[2:]
    table = {"inventory": cmd_inventory, "impact": cmd_impact, "audit": cmd_audit}
    if cmd not in table:
        print(__doc__)
        return 2
    print("# 项目根：%s\n" % ROOT) if cmd != "audit" else None
    return table[cmd](args)


if __name__ == "__main__":
    sys.exit(main())
