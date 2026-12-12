# 产物归档守则

> 一句话：**所有非源码文件只有一个家——仓库根 `artifacts/`，且这个家由模块决定，不由脚本作者临时拍脑袋。**

本目录是一份 md 格式的技能包，针对 `chinas-heavy-duty-steel-vehicles`（Fabric 1.20.1，192 个 Java 文件 / 46,523 行 / 158 个资源文件）。

解决的问题：改造前产物散落在 5 套互不相容的约定里，共 347 个文件。`gradlew clean` 会连带删掉写进 `build/` 的验收报告，同一脚本两次运行的输出落在不同目录，根目录长出 `_tmp_icons/` 这类无法判断去留的目录。

## 30 秒上手

```bash
# 1. 写产物之前，先问「它属于哪一类」
python tools/artifact_paths.py --check

# 2. 代码里只写这一行
#    OUT = artifact_path("previews", "f14_cockpit.png", subdir="f14")

# 3. 交付前审计
python docs/产物归档守则/scripts/audit_artifacts.py
```

## 目录结构

| 文件 | 内容 | 何时读 |
|---|---|---|
| `SKILL.md` | 技能主体：目录契约、归档决策四步、三条硬规则、命名、生命周期、审计、6 条红线 | **入口**，先读这个 |
| `references/01-分类总表.md` | 8 类别的收录范围、previews/reports 二级目录表、6 个边界情形判定 | 判不准该放哪时 |
| `references/02-脚本接入指南.md` | `artifact_paths` API、5 种旧写法改造范式、25 个已改造脚本清单、反模式 | 改脚本输出路径时 |
| `references/03-存量治理记录.md` | 2026-11-20 收编 347 个文件的去向、两处同名覆盖、遗留项 | 找不到某个历史文件时 |
| `scripts/audit_artifacts.py` | 四类违规扫描 + 类别体积统计 | 交付前 |
| `scripts/migrate_legacy.py` | 存量收编（幂等、默认 dry-run、同批冲突自动加后缀） | 换分支后重新收编 |
| `tools/artifact_paths.py` | **路径唯一真源**，类别白名单 + 自动建目录 + `--check` | 所有脚本 |

## 一句话记住的规则

**删掉这个文件，仓库还能构建吗？** 能删 → 进 `artifacts/`；不能删 → 留在原位。

## 三类最常踩的坑

1. **写进 `build/`**。`gradlew clean` 一执行，验收证据全部消失，且事后无法重建当时的判据。
2. **就地覆盖同名预览图**。覆盖等于销毁比对基线，「改前/改后」再也复现不出来。
3. **在仓库根开 `tmp/`、`output/`、`test_img/`**。每次图省事一次，仓库就多一个无人认领的目录，最终没人敢删。

## 如何启用为技能

本目录按 skill 规范组织（`SKILL.md` + `references/` + `scripts/`，frontmatter 含 `agent_created: true`）。两种用法：

- **按需引用**（推荐，不改动磁盘）：在对话中 `@docs/产物归档守则/SKILL.md`，或直接说「按产物归档守则来」。
- **常驻启用**：把整个目录复制到 `~/.workbuddy/skills/` 并**重命名为 `artifact-output-layout`**（目录名需与 frontmatter 的 `name` 一致），之后相关任务会自动触发。

常驻后仍需保留 `tools/artifact_paths.py`——技能包只管规则，路径真源在 `tools/`。

## 维护

- 新增产物类别或二级目录：同改 `tools/artifact_paths.py` 的 `CATEGORIES` / `SUBDIRS` 与 `references/01-分类总表.md`。
- 新增机型：在 `bake_aircraft.py` 的 `PREVIEW_SUBDIRS` 加一行，并在 `SUBDIRS["previews"]` 加目录名。
- 每次收编新一批历史文件：追加一节到 `references/03-存量治理记录.md`。

## 与其它文档的关系

| 文档 | 关系 |
|---|---|
| `docs/核心架构改动守则/` | 管**改代码前**的影响分析；本守则管**产出文件放哪**。两者正交，可同时生效 |
| `docs/核心子系统说明-飞机碰撞-区块加载-渲染.md` | 子系统深度细节，其中引用的预览图路径以本守则为准 |
| `tools/artifact_paths.py` | 本守则的执行层，规则与代码不一致时以代码为准 |
