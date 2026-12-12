#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""artifact_paths.py —— 产物落盘位置的唯一真源。

所有离线脚本（tools/*.py）在写图、写报告、写中间件时**必须**经过本模块，
禁止再出现 `os.path.join(HERE, "xxx.png")` / `join(ROOT, "build", ...)` 之类的硬编码。

设计约束：
  * 零第三方依赖，可在任何 Python 3.8+ 下 import。
  * 类别白名单校验：写错类别名立刻抛 ValueError，而不是静默建出野目录。
  * 拒绝绝对路径与 `..`，防止产物逃出 artifacts/。
  * 只在 artifacts/ 下建目录，绝不触碰 src/ 与 resources/。

用法：
    import sys, os
    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    from artifact_paths import artifact_path

    out = artifact_path("previews", "f14_cockpit.png", subdir="f14")
    sheet.save(out)

命令行自检：
    python tools/artifact_paths.py            # 打印目录表
    python tools/artifact_paths.py --check    # 校验目录存在且可写
"""
from __future__ import annotations

import argparse
import os
import sys

TOOLS = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(TOOLS)
ARTIFACTS = os.path.join(ROOT, "artifacts")

# 类别 -> 说明。新增类别必须同时登记到这里，否则 artifact_path() 会拒绝。
CATEGORIES = {
    "previews": "离线渲染预览：模型/贴图/HUD/特效的 png，按机型或子系统再分二级目录",
    "screenshots": "实机截图：游戏内运行抓图，证明「真的跑起来了」",
    "reports": "探针与审计输出：txt/json，物理等价性、位置同步、RWR、音效等",
    "intermediate": "中间件：烘焙 mesh dump、javac class、临时数据表",
    "audio": "音频：合成的 ogg/wav 及其试听件",
    "backups": "备份：覆盖前的原资产，命名带日期",
    "scratch": "草稿：一次性脚本、抓取的参考源码、试验数据",
    "deliverables": "交付物：给用户的分析报告、清单、架构图",
}

# 允许的二级目录（留空表示该类别平铺）
SUBDIRS = {
    "previews": {"f14", "j20", "ah64", "b2", "type1130", "icbm-tel", "weapons",
                 "textures", "hud", "fx", "camera", "icons", "legacy", "m1a2"},
    "reports": {"physics", "sync", "render", "rwr", "sfx"},
    "intermediate": {"mesh", "classes"},
    "backups": {"assets"},
    "scratch": {"fetched", "upstream-ref"},
}


def artifact_dir(category: str, subdir: str | None = None) -> str:
    """返回（并创建）某类别的产物目录绝对路径。"""
    if category not in CATEGORIES:
        raise ValueError(
            "未知产物类别 %r。合法值：%s" % (category, ", ".join(sorted(CATEGORIES))))
    path = os.path.join(ARTIFACTS, category)
    if subdir:
        if subdir in ("", ".", "..") or os.path.isabs(subdir) or ".." in subdir.split("/"):
            raise ValueError("非法子目录 %r" % subdir)
        allowed = SUBDIRS.get(category)
        if allowed is not None and subdir.split("/")[0] not in allowed:
            raise ValueError(
                "类别 %r 不接受子目录 %r。合法值：%s"
                % (category, subdir, ", ".join(sorted(allowed))))
        path = os.path.join(path, subdir)
    os.makedirs(path, exist_ok=True)
    return path


def artifact_path(category: str, name: str, subdir: str | None = None) -> str:
    """返回某产物文件的绝对路径，并保证其父目录存在。

    category 必须是 CATEGORIES 的键；name 只能是文件名，不能带路径分隔符。
    """
    if not name or os.path.basename(name) != name:
        raise ValueError("name 必须是纯文件名，收到 %r" % name)
    return os.path.join(artifact_dir(category, subdir), name)


def _selftest(check: bool) -> int:
    print("artifacts 根：%s" % ARTIFACTS)
    bad = 0
    for cat, desc in sorted(CATEGORIES.items()):
        d = os.path.join(ARTIFACTS, cat)
        exists = os.path.isdir(d)
        writable = os.access(d, os.W_OK) if exists else False
        flag = "OK " if (exists and writable) or not check else "BAD"
        if flag == "BAD":
            bad += 1
        print("  [%s] %-14s %s  %s" % (flag, cat, d, desc))
        for sub in sorted(SUBDIRS.get(cat, ())):
            sd = os.path.join(d, sub)
            ok = os.path.isdir(sd)
            if check and not ok:
                bad += 1
            print("        └─ %-12s %s" % (sub, "OK" if ok else "缺失"))
    if check:
        print("\n%s" % ("全部就绪" if bad == 0 else "有 %d 项缺失" % bad))
    return 1 if bad else 0


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true", help="校验目录存在且可写")
    args = ap.parse_args()
    return _selftest(args.check)


if __name__ == "__main__":
    sys.exit(main())
