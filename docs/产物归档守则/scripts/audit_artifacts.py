#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""audit_artifacts.py —— 产物归档违规扫描 + 类别统计。

检查四类问题：
  A. 产物类文件出现在 artifacts/ 之外（仓库根、tools/ 根层）
  B. 仓库根出现 _tmp* / tmp / output / test_img 之类临时目录
  C. tools/*.py 里仍有硬编码输出路径（写 build/ 或 tools/）
  D. artifacts/ 下出现构建期依赖的文件（产物只出不进）

用法：
    python docs/产物归档守则/scripts/audit_artifacts.py
    python docs/产物归档守则/scripts/audit_artifacts.py --stats
    python docs/产物归档守则/scripts/audit_artifacts.py --json
退出码：0 = 无违规；1 = 有违规。
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(
    os.path.dirname(os.path.abspath(__file__)))))
ARTIFACTS = os.path.join(ROOT, "artifacts")

# 产物类扩展名：出现在真源目录即为违规
PRODUCT_EXT = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp",
               ".txt", ".log", ".ogg", ".wav", ".csv"}

# 允许存在产物类文件的顶层目录（真源与外部依赖）
ALLOWED_TOP = {"artifacts", "src", "build", "run", ".gradle", ".idea",
               "docs", "skills", "gradle"}

# 仓库根允许出现的非源码文件
ROOT_ALLOW = {"README.md", "LICENSE", "gradlew", "gradlew.bat",
              "build.gradle", "settings.gradle", "gradle.properties",
              ".gitignore", ".gitattributes"}

SKIP_DIRS = {"__pycache__", "node_modules", ".git", "loom-cache"}

# 硬编码输出路径的判据
HARDCODE_RE = re.compile(r'os\.path\.join\(\s*(HERE|ROOT)\s*,\s*["\'](build|tools)["\']')
OUTPUT_HINT_RE = re.compile(r'\bOUT\b|OUT_|PREVIEW|DST|REPORT|\bsave\b|open\(|'
                            r'render_preview|json\.dump|makedirs|imwrite')
READ_ONLY_HINT_RE = re.compile(r'libs|spec_from_file_location|__file__|\.jar')

TMP_DIR_RE = re.compile(r'^_?tmp|^_preview|^output$|^out$|^test_img|^test_images', re.I)


def scan_layout() -> list[str]:
    bad: list[str] = []
    for name in sorted(os.listdir(ROOT)):
        full = os.path.join(ROOT, name)
        if os.path.isdir(full):
            if name in SKIP_DIRS or name.startswith("."):
                continue
            if TMP_DIR_RE.match(name):
                bad.append("[B] 根目录残留临时目录：%s/" % name)
            continue
        if name in ROOT_ALLOW:
            continue
        ext = os.path.splitext(name)[1].lower()
        if ext in PRODUCT_EXT or ext == ".md":
            bad.append("[A] 仓库根散落文件：%s" % name)

    # tools/ 根层只允许脚本与文档
    tools = os.path.join(ROOT, "tools")
    if os.path.isdir(tools):
        for name in sorted(os.listdir(tools)):
            full = os.path.join(tools, name)
            if os.path.isdir(full):
                if name in SKIP_DIRS:
                    continue
                bad.append("[B] tools/ 下出现产物目录：tools/%s/" % name)
                continue
            ext = os.path.splitext(name)[1].lower()
            if ext in PRODUCT_EXT:
                bad.append("[A] tools/ 根层产物：tools/%s（应走 artifact_path）" % name)
    return bad


def scan_scripts() -> list[str]:
    bad: list[str] = []
    tools = os.path.join(ROOT, "tools")
    if not os.path.isdir(tools):
        return bad
    for name in sorted(os.listdir(tools)):
        if not name.endswith(".py") or name == "artifact_paths.py":
            continue
        path = os.path.join(tools, name)
        try:
            lines = open(path, encoding="utf-8").read().splitlines()
        except Exception:
            continue
        for i, line in enumerate(lines, 1):
            if not HARDCODE_RE.search(line):
                continue
            if READ_ONLY_HINT_RE.search(line) or not OUTPUT_HINT_RE.search(line):
                continue
            bad.append("[C] tools/%s:%d 硬编码输出路径 → %s" % (name, i, line.strip()[:70]))
    return bad


def scan_artifacts() -> list[str]:
    """产物目录里不应出现构建期依赖。

    例外：scratch/ 专门收纳上游参考源码与恢复出来的片段，允许 .java。
    intermediate/classes 允许 .class。
    """
    bad: list[str] = []
    if not os.path.isdir(ARTIFACTS):
        return ["[D] artifacts/ 不存在，先跑 python tools/artifact_paths.py --check"]
    for dirpath, dirnames, filenames in os.walk(ARTIFACTS):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
        rel_dir = os.path.relpath(dirpath, ARTIFACTS).replace("\\", "/")
        if rel_dir.split("/")[0] == "scratch":
            continue
        for fn in filenames:
            ext = os.path.splitext(fn)[1].lower()
            if ext in (".java", ".glsl", ".fsh", ".vsh", ".json5", ".gradle"):
                rel = os.path.relpath(os.path.join(dirpath, fn), ROOT)
                bad.append("[D] 产物目录出现真源文件：%s" % rel)
    return bad


def stats() -> list[tuple[str, int, float]]:
    rows: list[tuple[str, int, float]] = []
    if not os.path.isdir(ARTIFACTS):
        return rows
    for name in sorted(os.listdir(ARTIFACTS)):
        d = os.path.join(ARTIFACTS, name)
        if not os.path.isdir(d):
            continue
        count, size = 0, 0
        for dirpath, dirnames, filenames in os.walk(d):
            dirnames[:] = [x for x in dirnames if x not in SKIP_DIRS]
            for fn in filenames:
                count += 1
                try:
                    size += os.path.getsize(os.path.join(dirpath, fn))
                except OSError:
                    pass
        rows.append((name, count, size / 1048576.0))
    return rows


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--stats", action="store_true", help="打印各类别体积与文件数")
    ap.add_argument("--json", action="store_true", help="以 JSON 输出违规项")
    args = ap.parse_args()

    if args.stats:
        rows = stats()
        total_n = sum(r[1] for r in rows)
        total_s = sum(r[2] for r in rows)
        print("artifacts/ 类别分布")
        print("-" * 46)
        for name, count, mb in rows:
            print("  %-14s %5d 个文件  %7.1f MB" % (name, count, mb))
        print("-" * 46)
        print("  %-14s %5d 个文件  %7.1f MB" % ("合计", total_n, total_s))
        return 0

    violations = scan_layout() + scan_scripts() + scan_artifacts()

    if args.json:
        print(json.dumps({"violations": violations, "count": len(violations)},
                         ensure_ascii=False, indent=2))
        return 1 if violations else 0

    if not violations:
        print("产物归档审计通过：无违规项。")
        return 0

    print("产物归档审计：%d 项违规" % len(violations))
    print("-" * 66)
    for v in violations:
        print("  " + v)
    print("-" * 66)
    print("修复方式见 docs/产物归档守则/references/02-脚本接入指南.md")
    return 1


if __name__ == "__main__":
    sys.exit(main())
