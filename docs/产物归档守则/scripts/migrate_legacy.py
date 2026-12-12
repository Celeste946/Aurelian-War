#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""migrate_legacy.py —— 把历史散落产物一次性收编进 artifacts/。

设计原则：
  * 只移动，不删除。目标已存在则跳过并计入冲突，绝不覆盖。
  * 默认 dry-run，必须显式 --apply 才落盘。
  * 规则是「有序前缀匹配 + 兜底 legacy/」，没有模糊猜测。
  * 幂等：源不存在即跳过，可反复执行。

用法：
    python docs/产物归档守则/scripts/migrate_legacy.py            # 预演
    python docs/产物归档守则/scripts/migrate_legacy.py --apply    # 执行
"""
from __future__ import annotations

import argparse
import os
import shutil
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(
    os.path.dirname(os.path.abspath(__file__)))))

# 待收编的源根（相对仓库根）与是否递归
SOURCES = [
    ("tools", False),
    ("tools/preview", True),
    ("tools/_synth_rwr", True),
    ("tools/mesh_backup", True),
    ("tools/harness", True),
    ("_tmp_icons", True),
    ("_tmp_model_preview", True),
    (".workbuddy/tmp", True),
    (".workbuddy/backups", True),
]

# 源目录里不搬的东西（脚本、编译器产物缓存、源码）
SKIP_EXT = {".py", ".java", ".pyc", ".sh", ".args"}
SKIP_DIRS = {"__pycache__", ".tmp"}

# 有序规则：(路径前缀, 目标目录)。首个命中生效。
DIR_RULES = [
    ("tools/preview/j20_gear", "previews/j20/gear"),
    ("_tmp_icons/ah64", "previews/icons/ah64"),
    ("_tmp_icons/b2", "previews/icons/b2"),
    ("_tmp_icons/gbu57", "previews/icons/gbu57"),
    ("_tmp_icons/j20b", "previews/icons/j20b"),
    ("_tmp_icons/j20", "previews/icons/j20"),
    ("_tmp_icons/nuke", "previews/icons/nuke"),
    ("_tmp_icons/tel", "previews/icons/tel"),
    ("_tmp_icons/type1130", "previews/icons/type1130"),
    ("_tmp_icons/out", "previews/icons/final"),
    ("_tmp_icons/preview", "previews/icons/sheets"),
    (".workbuddy/tmp/sw_", "scratch/upstream-ref"),
    (".workbuddy/tmp", "scratch"),
    (".workbuddy/backups", "backups/assets"),
    ("tools/mesh_backup", "backups/assets"),
    ("tools/harness", "intermediate/classes"),
    ("tools/_synth_rwr", "audio"),
]

# 非图片文件（报告/数据）优先按这组规则路由，避免被机型前缀误吞
NONIMAGE_RULES = [
    ("f14_possync", "reports/sync"),
    ("f14_serverpos", "reports/sync"),
    ("f14_spec_probe", "reports/physics"),
    ("f14_rollextend", "reports/physics"),
    ("camera_solver_result", "reports/render"),
    ("rwr_split_report", "reports/rwr"),
    ("sfx_report", "reports/sfx"),
    ("warn_report", "reports/sfx"),
    ("architecture.html", "deliverables"),
    ("SuperbWarfare", "deliverables"),
    ("harness_report", "reports"),
]

IMAGE_EXT = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp"}

# 按文件名的前缀规则（在 DIR_RULES 未命中时使用）
NAME_RULES = [
    ("f14_", "previews/f14"),
    ("j20_", "previews/j20"),
    ("ah64", "previews/ah64"),
    ("b2", "previews/b2"),
    ("type1130_", "previews/type1130"),
    ("ciws_", "previews/type1130"),
    ("tel_", "previews/icbm-tel"),
    ("sapsan", "previews/icbm-tel"),
    ("_s2_", "previews/icbm-tel"),
    ("_s3_", "previews/icbm-tel"),
    ("_spin", "previews/icbm-tel"),
    ("_spokeout", "previews/icbm-tel"),
    ("wheel", "previews/icbm-tel"),
    ("fattah", "previews/icbm-tel"),
    ("ang_", "previews/icbm-tel"),
    ("icbm", "previews/icbm-tel"),
    ("nuke", "previews/icbm-tel"),
    ("game_v", "previews/icbm-tel"),
    ("game_jitter", "previews/icbm-tel"),
    ("i64_", "previews/icons"),
    ("r64_", "previews/icons"),
    ("ref64_", "previews/icons"),
    ("icon_", "previews/icons"),
    ("ii_", "previews/icons"),
    ("tex_", "previews/textures"),
    ("ref_", "previews/legacy/reference"),
    ("flare_fx", "previews/fx"),
    ("wingtip_vapor", "previews/fx"),
    ("health_bar_hud", "previews/hud"),
    ("radar_terrain", "previews/hud"),
    ("ownship_icon", "previews/hud"),
    ("hud_", "previews/hud"),
    ("sfx_", "previews/hud"),
    ("warn_", "previews/hud"),
    ("preview_aim9", "previews/icbm-tel"),
    ("gbu57", "previews/icbm-tel"),
    ("nukebomb", "previews/icbm-tel"),
]


def classify(rel: str) -> str | None:
    """返回目标目录（相对仓库根）；None 表示不搬。"""
    p = rel.replace("\\", "/")
    name = p.rsplit("/", 1)[-1]
    ext = os.path.splitext(name)[1].lower()

    # 1) 显式目录规则最高优先：这些目录整体属于某个归档域
    for prefix, dest in DIR_RULES:
        if p.startswith(prefix):
            return dest

    # 2) 生产脚本与编译器产物不动（仅 tools/ 根层级生效）
    if ext in SKIP_EXT:
        return None
    if any(part in SKIP_DIRS for part in p.split("/")):
        return None

    # 3) 非图片文件先走报告规则，避免 f14_possync.txt / sfx_report.json 被误吞
    if ext not in IMAGE_EXT:
        for prefix, dest in NONIMAGE_RULES:
            if name.startswith(prefix):
                return dest
        if ext == ".json":
            return "intermediate/mesh"

    # 4) 图片按机型/子系统前缀归档
    for prefix, dest in NAME_RULES:
        if name.startswith(prefix):
            return dest

    if ext in (".png", ".jpg", ".jpeg", ".webp", ".gif"):
        return "previews/legacy"
    if ext in (".txt", ".log", ".md"):
        return "reports"
    if ext == ".ogg":
        return "audio"
    return "scratch"


def plan() -> list[tuple[str, str]]:
    items: list[tuple[str, str]] = []
    seen: set[str] = set()

    # 根目录的游离文档单独收编
    for name in os.listdir(ROOT):
        full = os.path.join(ROOT, name)
        if os.path.isfile(full) and name.lower().endswith(".md") and name != "README.md":
            dest = classify(name)
            if dest:
                items.append((name, dest))
                seen.add(name)

    for rel_dir, recursive in SOURCES:
        base = os.path.join(ROOT, rel_dir)
        if not os.path.isdir(base):
            continue
        if recursive:
            walker = os.walk(base)
        else:
            # 非递归：只取本层文件，子目录由各自的 SOURCES 条目处理
            walker = [(base, [], [n for n in os.listdir(base)
                                  if os.path.isfile(os.path.join(base, n))])]
        for dirpath, _dirnames, filenames in walker:
            for fn in filenames:
                full = os.path.join(dirpath, fn)
                rel = os.path.relpath(full, ROOT).replace("\\", "/")
                if rel in seen:
                    continue
                dest = classify(rel)
                if dest is None:
                    continue
                items.append((rel, dest))
                seen.add(rel)
    return items


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--apply", action="store_true", help="真正移动文件")
    args = ap.parse_args()

    items = plan()
    buckets: dict[str, int] = {}
    conflicts: list[tuple[str, str]] = []
    moves: list[tuple[str, str, str]] = []
    reserved: set[str] = set()

    def uniquify(dst: str) -> str:
        """同一批次内的同名冲突加 __2/__3 后缀，绝不覆盖已有文件。"""
        if dst not in reserved and not os.path.exists(dst):
            return dst
        stem, ext = os.path.splitext(dst)
        i = 2
        while True:
            cand = "%s__%d%s" % (stem, i, ext)
            if cand not in reserved and not os.path.exists(cand):
                return cand
            i += 1

    for rel, dest_dir in items:
        src = os.path.join(ROOT, rel)
        plain = os.path.join(ROOT, "artifacts", dest_dir, os.path.basename(rel))
        dst = uniquify(plain)
        if dst != plain:
            conflicts.append((rel, os.path.relpath(dst, ROOT)))
        reserved.add(dst)
        moves.append((rel, dest_dir, dst))
        buckets[dest_dir] = buckets.get(dest_dir, 0) + 1

    mode = "APPLY" if args.apply else "DRY-RUN"
    print("=" * 66)
    print("  产物收编 [%s]  共 %d 项待移动，%d 项同名冲突（自动加后缀）"
          % (mode, len(moves), len(conflicts)))
    print("=" * 66)
    for dest_dir in sorted(buckets):
        print("  %-32s %4d" % (dest_dir + "/", buckets[dest_dir]))

    if conflicts:
        print("\n-- 同名冲突（已加 __2 后缀，不覆盖）--")
        for src, dst in conflicts[:20]:
            print("  %s  ->  %s" % (src, dst))
        if len(conflicts) > 20:
            print("  ... 另有 %d 项" % (len(conflicts) - 20))

    if not args.apply:
        print("\n预演结束。确认无误后加 --apply 执行。")
        return 0

    failed = 0
    for rel, dest_dir, dst in moves:
        src = os.path.join(ROOT, rel)
        try:
            os.makedirs(os.path.dirname(dst), exist_ok=True)
            shutil.move(src, dst)
        except Exception as exc:  # noqa: BLE001
            failed += 1
            print("  [FAIL] %s: %s" % (rel, exc))
    print("\n完成：移动 %d 项，失败 %d 项。" % (len(moves) - failed, failed))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
