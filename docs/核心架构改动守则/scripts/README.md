# core_guard.py 使用说明

纯标准库，Python 3.8+。不依赖 gradle、不修改任何文件、只读。

在项目根目录运行（脚本会自动向上定位到含 `src/main/java` 的目录，因此从任意子目录运行也可以）。

## 1 `inventory` — 核心清单与漂移

```bash
python docs/核心架构改动守则/scripts/core_guard.py inventory
```

输出：T0/T1/T2/T3 的文件数与行数合计；T0 逐项明细（文件 / 行数 / 命中契约 / 为什么是核心）；"登记了但文件不存在"的告警。

用途：G0 判定等级；每次新增/删除 Java 文件后核对清单是否过期。

## 2 `impact` — 反向依赖与结论卡骨架

```bash
python docs/核心架构改动守则/scripts/core_guard.py impact FlightModel
python docs/核心架构改动守则/scripts/core_guard.py impact src/main/java/chinese/steel/com/entity/FlightSpec.java
```

输出：

- 目标的核心等级、命中契约、所在源集
- 引用它的**全部文件**，每个文件标注等级与出现次数，跨源集引用标 `⚠跨源集`
- 判定提示（引用数 ≥2 ⇒ 按共享契约处理；引用方含多少 T0/T1 文件）
- 可直接粘贴进回复的「影响分析结论卡」骨架，引用表已预填

用途：G2。**这是替代"我记得只有一处引用"的唯一手段。**

注意：本工具统计的是**标识符出现次数**，不区分读/写。判定读/写仍需人工看行号。

## 3 `audit` — 跨文件契约一致性

```bash
python docs/核心架构改动守则/scripts/core_guard.py audit
```

检查六组契约，输出 `PASS / WARN / FAIL`，存在 FAIL 时退出码为 1。

| 检查组 | 检查内容 |
|---|---|
| 音效 | `sounds.json` 键 ↔ `IcbmRegistry.registerSound("...")` 双向一致；`"sounds"` 数组必须全限定（裸名会被解析成 `minecraft:xxx`）；`.ogg` 文件存在 |
| 着色器 | `shaders/core/*.json` 的 `vertex/fragment` 必须为 `<modid>:<name>`；同名 `.vsh/.fsh` 必须存在 |
| 网格 | `IcbmMeshLibrary.loadOne(...)` 的 model/texture 必须存在；未被引用的孤儿网格告警 |
| 追踪范围 | `clientTrackingRange(N)` 与实体 `RENDER_DIST_SQR = R²` 必须满足 `R/16 == N` |
| 动作位 | `FlightInput.ACT_*` 的最高 bit 与剩余空位；≥16 直接 FAIL（short 装不下） |
| 协议 | 24 个通道 id 唯一；每个 Payload 至少在 `IcbmNetwork`（C2S）或 `IcbmClient`（S2C）被引用 |

用途：G6 验证证据。每次改完 T0 文件都应跑一次。

## 4 扩展方式

分类规则在脚本顶部的 `TIER0 / TIER1 / TIER3` 字典与 `classify()` 函数中：

- 新增 T0 文件：往 `TIER0` 加 `"相对路径": ("C编号", "为什么是核心")`
- 新增 T1 文件：往 `TIER1` 加同结构条目
- 只想改分级不改理由：调 `classify()` 的路径规则

新增一组审计检查：写一个 `audit_xxx(rep)` 函数，在 `cmd_audit()` 里调用即可。

## 5 已知边界

- 只做**文本级**分析：反射、资源命名约定、Gradle 脚本中的引用不会被统计。
- 不做 Java 语法解析：`impact` 对同名局部变量可能误计（本项目未出现同名类与变量冲突）。
- 协议字段顺序、NBT 键名、顶点语义**无法**自动校验，必须人工对照 `references/03-共享契约清单.md`。
