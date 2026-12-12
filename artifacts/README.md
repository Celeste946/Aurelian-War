# artifacts/ —— 产物区

本目录存放**所有非源码文件**：预览图、截图、探针报告、中间件、备份、草稿、交付文档。

规则见 `docs/产物归档守则/SKILL.md`。一句话：**删掉这里的任何文件，仓库仍能正常构建。**

## 快速索引

| 目录 | 放什么 | 怎么产生的 |
|---|---|---|
| `previews/` | 离线渲染图（模型/贴图/HUD/特效/相机/图标） | `tools/*_preview.py`、`bake_*.py`、`render_model_preview.py` |
| `screenshots/` | 游戏内实机截图 | 手动抓图 |
| `reports/` | 探针 txt / json | `tools/verify_*`、`F14StepEquivalence`、`gen_*_sfx.py` |
| `intermediate/` | mesh dump、编译沙箱 class | 烘焙脚本、`run-camera-tests.sh` |
| `audio/` | 合成 ogg/wav | `split_rwr.py` |
| `backups/` | 覆盖前的原资产（命名带 `.YYYYMMDD.bak`） | 手工 |
| `scratch/` | 一次性脚本、上游参考源码、草稿 | 手工 / 抓取 |
| `deliverables/` | 交付给用户的报告、清单、架构图 | 分析任务产出 |

## 命令

```bash
python tools/artifact_paths.py --check                        # 目录自检
python docs/产物归档守则/scripts/audit_artifacts.py           # 违规扫描
python docs/产物归档守则/scripts/audit_artifacts.py --stats   # 体积统计
```

## 注意

- 本目录整体已被 `.gitignore` 排除。需要随仓库分发的交付件用 `git add -f`。
- **不要**把 `src/` 构建时读取的文件放进来。产物只出不进。
- 清理一律先出清单、经确认再动手。
