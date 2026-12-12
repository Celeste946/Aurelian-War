---
name: artifact-output-layout
description: 在 chinas-heavy-duty-steel-vehicles 仓库里新建任何非源码文件时，强制落进仓库根 artifacts/ 并归入对应分类子目录。适用于生成模型离线预览图、HUD 版式图、探针/等价性报告、烘焙中间件与 mesh dump、资产备份、一次性试验脚本，以及向用户交付分析报告、清单、架构图。也适用于改造 tools/ 下脚本的硬编码输出路径，或在交付前审计仓库里是否又出现了散落的 png/txt/json。
agent_created: true
---

# 产物归档守则

## 目的

本仓库所有**非源码文件**——预览图、截图、报告、中间件、备份、草稿、交付文档——必须落进仓库根 `artifacts/`，并按用途归入固定子目录。

起因是实测：改造前产物分散在 **5 套互不相容的约定**里（`tools/` 自身、`tools/preview/`、`build/`、`build/reports/`、`_tmp_*`），共 347 个文件。后果是：

- `./gradlew clean` 一执行，写进 `build/` 的报告和预览图全部消失，且无法从产物反推当时验了什么；
- 同一个脚本前后两次跑，输出落在不同目录，无法做「改前/改后」比对；
- 根目录出现 `_tmp_icons/`、`_tmp_model_preview/` 这类一次性目录，与 `src/`、`docs/` 平级，无法判断哪些可删。

本守则只解决一件事：**每个文件都有唯一正确的家，且这个家不由脚本作者临时决定。**

## 何时启用

- 即将创建 png / jpg / txt / json / log / ogg / 一次性 py 脚本 / 分析报告 md，且它**不是**编译产物、不是 `src/` 里的游戏资源;
- 给 `tools/` 下脚本添加新的输出，或发现某脚本把结果写到了 `build/`、`tools/`、仓库根;
- 覆盖 `src/` 里的既有资产（贴图、mesh json）前需要留底;
- 交付前自检：仓库里是否又长出散落文件。

不适用：改 Java 源码、改游戏资源贴图、改 `build.gradle`、写 `docs/` 下的长期设计文档（见「与 docs 的分工」）。

## 目录契约

```
artifacts/
├── previews/        离线渲染预览：模型/贴图/HUD/特效的 png
│   ├── f14/ j20/ ah64/ b2/ type1130/ icbm-tel/ weapons/
│   ├── textures/ hud/ fx/ camera/ icons/
│   └── legacy/      被新版替代的旧图、来源不明的历史图
├── screenshots/     实机截图：游戏内运行抓图
├── reports/         探针与审计输出：txt / json
│   ├── physics/ sync/ render/ rwr/ sfx/
├── intermediate/    中间件：烘焙 mesh dump、javac class、临时数据表
│   ├── mesh/ classes/
├── audio/           音效合成产物与试听件
├── backups/         覆盖前的原资产
│   └── assets/
├── scratch/         一次性脚本、抓取的上游参考源码、试验数据
│   ├── fetched/ upstream-ref/
└── deliverables/    交付物：分析报告、清单、架构图
```

`previews/` 与 `reports/` 的二级目录按**机型或子系统**分，不按日期分。日期进文件名，不进目录名——否则同一主题的迭代版本会被时间切碎，无法比对。

## 归档决策

按文件**用途**判定，不按扩展名判定。四步走，命中即停：

| 步骤 | 判据 | 落点 |
|---|---|---|
| 1 | 这是给用户看的结论件？（分析报告、对比清单、架构图） | `deliverables/` |
| 2 | 这是**可重生成**的观测结果？（渲染预览、截图、探针数值） | `previews/<域>/` 或 `screenshots/` 或 `reports/<域>/` |
| 3 | 这是下一步要消费的**中间产物**？（mesh dump、class、中间数据） | `intermediate/<类>/` |
| 4 | 这是**一次性的**、做完就废的？（试验脚本、抓来的源码、草稿） | `scratch/<类>/` |

**覆盖 `src/` 资产前，先存 `backups/assets/<原名>.<YYYYMMDD>.bak`。** 这是唯一允许主动复制游戏资源的地方。

判不准时的兜底：`previews/legacy/`。宁可进 legacy 也不要留在根目录——legacy 至少是可检索的。

## 三条硬规则

### 1. 源码与真源不搬家

`src/`、`build.gradle`、`tools/*.py`、`tools/*.java`、`docs/*.md` 的**位置永不因为归档而改变**。`artifacts/` 只接收从这些真源派生出来的东西。

判定问句：**删掉这个文件，仓库还能构建吗？** 能删 → 可以进 `artifacts/`；不能删 → 它必须留在原位。

### 2. 写入必须经 `artifact_paths.py`

`tools/artifact_paths.py` 是产物路径的唯一真源。禁止在任何脚本里写：

```python
OUT = os.path.join(HERE, "preview.png")          # ⛔ 落进 tools/
OUT = os.path.join(ROOT, "build", "report.json")  # ⛔ clean 即丢
OUT = os.path.join(ROOT, "tools", "preview", "x.png")  # ⛔ 已废弃的旧约定
```

必须写：

```python
import sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from artifact_paths import artifact_path, artifact_dir

OUT = artifact_path("previews", "f14_cockpit.png", subdir="f14")
REPORT_DIR = artifact_dir("reports", "physics")
```

`artifact_path()` 会校验类别名与子目录名，写错立刻抛 `ValueError`，不会静默建出野目录。新增类别或子目录时，同步改 `artifact_paths.py` 的 `CATEGORIES` / `SUBDIRS`。

### 3. 机器生成件不进版本库

`artifacts/` 整个目录加进 `.gitignore`。例外：`deliverables/` 若需要随仓库分发，单独 `git add -f`。

## 命名规范

`<对象>_<主题>[_<变体>].<ext>`，全小写下划线，不用空格、不用中文、不带日期前缀。

| 类型 | 正确 | 错误 |
|---|---|---|
| 机型预览 | `f14_canopy_glass_fresnel.png` | `F14 舱盖-菲涅尔.png` |
| 机型预览 | `j20_gearL.png` | `j20 起落架.png` |
| 探针报告 | `f14_possync.txt` | `位置同步结果.txt` |
| 音效报告 | `sfx_report.json` | `report2.json` |
| 备份 | `j20_mesh.json.20261120.bak` | `j20_mesh_backup.json` |

变体后缀表示**同一主题的不同参数/版本**：`_v2`、`_before`、`_after`、`_20deg`、`_zoom`。旧变体被新版取代后移入 `previews/legacy/`，不要就地覆盖——就地覆盖等于销毁比对基线。

## 与 docs 的分工

| 内容 | 归处 | 判据 |
|---|---|---|
| 一次性分析、专项诊断、交付清单 | `artifacts/deliverables/` | 交付后基本不再维护 |
| 设计定稿、架构说明、守则、接入指南 | `docs/<专题>/` | 会被反复引用、需要随代码演进更新 |
| 机型接入案例、子系统深度说明 | `docs/*.md` | 长期事实来源 |

拿不准：先落 `deliverables/`，等它被第二次引用再升级进 `docs/`。

## 生命周期

| 目录 | 保留策略 | 清理方式 |
|---|---|---|
| `scratch/` | 当轮任务结束即可弃 | 列出清单 → 用户确认 → 删 |
| `intermediate/` | 可随时重建，不备份 | 直接清空子目录 |
| `previews/` | 每主题留最新 3 个变体 | 旧的移 `legacy/`，不删 |
| `reports/` | 同主题覆盖，保留最近一次 | 覆盖前若结论重要，先转 `deliverables/` |
| `backups/` | 保留到该次改动验收通过 | 验收后按用户指示清 |
| `deliverables/` | 冻结，不覆盖 | 只增不改 |

清理一律先出清单、经用户确认再动手。**扫描阶段只读**，不在扫描时顺带删除任何东西。

## 审计

交付前跑一次：

```bash
python docs/产物归档守则/scripts/audit_artifacts.py          # 违规清单
python docs/产物归档守则/scripts/audit_artifacts.py --stats   # 各类别体积与文件数
```

审计项：

1. `tools/` 根层出现 png/txt/json/log → 脚本又硬编码了输出路径；
2. 仓库根出现 `_tmp*` / `_preview*` 一类目录 → 有人在根目录临时堆放；
3. `tools/*.py` 里出现 `join(HERE/ROOT, "build"|"tools")` 且赋给输出变量 → 待改造；
4. `artifacts/` 之外的散落图片超过阈值 → 需要收编。

## 红线

1. ⛔ 禁止把 `artifact_path()` 的结果再拼一层 `build/` 或 `tools/`——路径由模块决定，不由调用方补偿。
2. ⛔ 禁止在 `artifacts/` 里放 `src/` 构建时读取的文件。产物只出不进。
3. ⛔ 禁止就地覆盖既有预览图。要覆盖先改名留底，旧版进 `legacy/`。
4. ⛔ 禁止用日期命名二级目录（`previews/2026-11-20/`）。日期进文件名。
5. ⛔ 禁止未经用户确认就删除 `artifacts/` 下任何内容，包括 `scratch/`。
6. ⛔ 禁止为图省事在仓库根新建 `output/`、`tmp/`、`test_img/` 之类目录。类别不够就去扩 `CATEGORIES`。

## 参考

| 文件 | 内容 | 何时读 |
|---|---|---|
| `references/01-分类总表.md` | 8 个类别的判定细则、边界情形、各子目录收录范围 | 判不准该放哪时 |
| `references/02-脚本接入指南.md` | 5 种旧写法的改造范式、24 个已改造脚本清单、`artifact_paths.py` API | 改脚本输出路径时 |
| `references/03-存量治理记录.md` | 2026-11-20 收编 347 个文件的去向、两处同名覆盖、遗留问题 | 找不到某个历史文件时 |
| `scripts/audit_artifacts.py` | 违规扫描 + 类别统计 | 交付前 |
| `scripts/migrate_legacy.py` | 存量收编脚本（幂等，默认 dry-run） | 换分支后需要重新收编时 |
| `tools/artifact_paths.py` | 路径唯一真源，含 `--check` 自检 | 所有脚本 |
