---
name: core-architecture-guard
description: 在改动 chinas-heavy-duty-steel-vehicles 的核心代码之前，强制完成影响面分析并产出「影响分析结论卡」，确认不会静默破坏其它功能后才允许编辑。适用于飞控积分体（FlightModel）、机型参数表（FlightSpec）、网络协议与 Payload 字段序、注册表 id、实体同步槽、mixin 注入点、网格顶点契约、位置权威链、离机/驻机协议等核心区域的任何修改，也适用于新增可驾驶机型、新增武器槽、调整物理参数、改渲染管线。
agent_created: true
---

# 核心架构改动守则

## 目的

本项目的核心代码承载**跨端确定性、协议兼容、跨子系统的隐式契约**。这类代码的特征是：编译期全绿、改动者本地自测正常，但会让另一条链路**静默失效**（不报错、不崩溃，只是"效果没了"）。

本技能的唯一目标：**在编辑核心代码之前，先产出一份可核对的影响分析，再动手。** 不允许"先改，跑起来看看"。

## 何时必须启用

满足以下任一条即启用。

**A. 目标文件属于核心清单**（见 `references/02-核心代码分级清单.md`）：
- `entity/FlightModel.java`、`entity/FlightSpec.java`、`entity/FlightInput.java`、`entity/FlightBody.java`
- `entity/flight/` 全部（`PositionAuthority` / `AircraftAttitudeCodec` / `AircraftInputCodec` / `AttitudeIntegrator` / `OrientationInterp` / `AircraftDismount`）
- `net/IcbmNetwork.java` 与任意 `net/*Payload.java`
- `registry/IcbmRegistry.java`、`IcbmMod.java`
- `entity/JetCockpit.java`、`entity/AbstractAircraftEntity.java`、`entity/F14Stations.java`
- `client/IcbmClient.java`、`client/model/IcbmMesh.java`、`client/input/VehicleInputMode.java`
- 任意 `client/mixin/*.java` 与 `src/main/java/.../mixin/*.java`

**B. 改动类型属于高危操作**：
- 新增/删除/重排 `SynchedEntityData` 槽，或改 `pushSync()` 的写入集合
- 新增/修改网络包字段、通道 id、字段顺序、量化位宽
- 新增/修改 `FlightSpec` 字段或某个机型的参数
- 新增可驾驶机型、新增武器/挂点槽位、新增动作位
- 改 mixin 目标方法、注入点、`@Accessor` 字段名
- 改网格顶点布局、UV 约定、纹理路径、`clientTrackingRange` 与 `RENDER_DIST_SQR` 配对
- 改 NBT 存档键名、`SavedData` 文件名、`KeyMapping` 配置结构与枚举名

**C. 改动者无法一句话说清"谁还会读这个值"** —— 这本身就是启用信号。

## 不适用

纯增量且不触碰上述契约时，走常规验证即可：新增 HUD 面板、新增世界特效、新增命令子命令、新增音效资源、新增纹理/涂装、纯数值调参（不改字段名）、新增 RWR 音等级、新增弹道参数常量。

## 门禁流程（六步，不可跳步）

### G0 判定核心等级

打开 `references/02-核心代码分级清单.md`，确认目标文件落在 T0 / T1 / T2 / T3 哪一档。

- **T0**：必须走完 G1–G4，且结论卡要经用户确认。
- **T1**：必须走完 G1–G4，结论卡可自行判定后执行，但必须保留。
- **T2**：走 G1、G2、G4（简版）。
- **T3**：只需 G2 的一句结论 + 验证计划。

### G1 定位契约

拿 `references/03-共享契约清单.md` 逐条对照：本次改动是否触碰 C1–C8 任一条约？把命中的编号写进结论卡。

### G2 反向依赖枚举（不接受"我记得"）

必须给出**实际引用清单**，不能凭记忆。两种方式任选：

```bash
# 方式一：脚本（推荐，自动标注每处引用文件的等级）
python docs/核心架构改动守则/scripts/core_guard.py impact FlightModel

# 方式二：手工
grep -rn "\bFlightModel\b" src/ --include=*.java
```

判定要求：
- 引用数 ≥ 2 时，默认视为"共享契约"，按 T0 对待。
- 每个引用点都要判断：**它是读方还是写方**。写方（能改这个状态的人）比读方危险一个量级。
- 跨源集引用（main ↔ client）单独标出：这类引用一旦签名变化，编译报错反而最安全；危险的是**语义变化但签名不变**。

### G3 失效模式推演（六类，逐类判定"会发生/不会发生"）

| # | 失效模式 | 典型表现 | 判定问句 |
|---|---|---|---|
| F1 | 编译期失败 | 红字 | 改签名/改 record 字段了吗？（这种最安全） |
| F2 | 运行期异常 | 崩客户端/服务端、`Not filled all elements`、`AbstractMethodError`、NPE | 是否动到顶点写入顺序、接口方法名、资源重载中间态、渲染器注册？ |
| F3 | **静默失效** | 功能"没了"但不报错：视角不跟机头、离机下不去、雷达无接触、HUD 不显示、锁定锁不上 | 是否有 `instanceof` 白名单、`of()` 端口查找、注册表漏项要补？ |
| F4 | 协议不兼容 | 进服即断线、字段错位读到脏数据 | 是否改 Payload 字段/顺序/位宽，或新增通道未双端同版本？ |
| F5 | 存档/配置不兼容 | 旧世界读档后状态回默认、键位丢失、坐标漂移 | 是否改 NBT 键名、`SavedData` 名、`KeyMapping` 键？ |
| F6 | 双端分叉 | 单人正常、多人抖动/瞬移/轨迹不一致 | 是否只改了一端，或让 `FlightModel.step()` 出现机型分支？ |

F3 与 F6 是本项目的主要事故类型，必须给出**具体的验证动作**（不是"应该没问题"）。

### G4 产出「影响分析结论卡」

复制 `references/04-影响分析工作表.md` 的模板，填写后放在回复中（不需要单独建文件）。结论卡必须包含：

1. 改动摘要（一句话）
2. 核心等级 + 命中契约编号
3. 反向依赖清单（文件:行号，标注读/写）
4. F1–F6 判定结果
5. **必须同步修改的文件**（漏一个就是静默 bug）
6. 验证计划（编译 + 运行时 + 回归，写具体动作）
7. 回滚方案
8. 不确定项（明确写"待确认"，不要猜）

### G5 执行

- 一次只动一项，不要"顺手重构"。
- 核心文件与它的消费方在**同一次编辑批次**内改完，避免中间态被误判为"已修复"。
- 改完立即编译，不等下一项。

### G6 验证并出示证据

| 改动类型 | 最低验证 |
|---|---|
| 任意核心文件 | `./gradlew build --offline` BUILD SUCCESSFUL + 产物 jar 时间戳 |
| 飞控/物理 | 离线等价性探针（`tools/F14StepEquivalence`）或仿真脚本，TRACE HASH 不变或差异有解释 |
| 网络协议 | 双端同版本进服，连接不中断；目标包路径一次往返 |
| 同步槽/渲染 | 实机截图或离线预览（`tools/render_model_preview.py`） |
| 新增机型 | `references/04` 的 14 项白名单逐项打勾 + 实机驾驶 |
| 存档 | 存档 → 退出 → 重进，状态不回落 |

**没有证据等于没验证。** 不允许用"代码看起来对"替代。

## 红线（Hard Rules）

违反任一条即视为改动失败，回滚重来。

1. ⛔ 禁止为单个机型复制 `FlightModel.step()`。机型差异只能进 `FlightSpec`。
2. ⛔ 禁止在 `step()` 内写机型魔数或 `instanceof` 分支。
3. ⛔ 禁止用 `instanceof LivingEntity` 作为机型判据。F-14 是纯 `Entity`，会被静默排除。机型判定只走 `JetCockpit.of()` / `pilotedBy()` / `FlightBody` / `ParkableVehicle` 等端口。
4. ⛔ 禁止无条件响应 `ClientboundMoveVehiclePacket`（`absMoveTo`）。必须过 `PositionAuthority`。
5. ⛔ 禁止在 `pushSync()` 之外零散写 `EntityDataAccessor`（会让"每 tick 全量写"的假设失效）。
6. ⛔ 禁止改 Payload 字段顺序/宽度而不升协议约定。本模组协议无版本协商，字段序即协议。
7. ⛔ 禁止把顶点属性写入顺序改成"看起来更顺"的顺序。必须是 `Position → Color → UV0 → UV1 → UV2 → Normal`。
8. ⛔ 禁止只在客户端改姿态/后掠角/动画时间轴。要么双端各推进一份，要么走同步槽。
9. ⛔ 禁止新增 `clientTrackingRange` 与 `RENDER_DIST_SQR` 不匹配的实体（曳光会在半空集体消失）。
10. ⛔ 禁止在 `PlayerRendererMixin` 里 `pushPose()` 后忘记在 RETURN 侧 `popPose()`。
11. ⛔ 禁止在未确认"是否有第二消费方"前删除任何 `public` 字段/方法/常量。
12. ⛔ 禁止用"编译通过"作为核心改动的完成标准。

## 参考文档

| 文件 | 内容 | 何时读 |
|---|---|---|
| `references/01-架构总览.md` | 分层、包地图、启动链、四种同步架构、循环依赖 | 每次进入不熟悉的子系统前 |
| `references/02-核心代码分级清单.md` | T0–T3 分级与判定标准 | G0 |
| `references/03-共享契约清单.md` | C1–C8 契约表（id/协议/参数/同步/mixin/顶点/存档/资源） | G1 |
| `references/04-影响分析工作表.md` | 结论卡模板 + 六类失效模式细则 + 4 个场景样例 + 新增机型白名单 | G3、G4 |
| `references/05-风险登记册.md` | 22 条历史雷区（文件:行号 + 症状 + 检测法） | 改任何 T0/T1 文件前扫一遍 |
| `scripts/core_guard.py` | 反向依赖 / 契约一致性 / 核心清单漂移的自动检查 | G2、G6 |

## 输出风格要求

- 结论卡用表格，不用散文。
- 每个"不影响"的判断后面必须跟**依据**（引用清单为空 / 单消费方 / 纯函数无状态），不写"应该没问题"。
- 不确定项显式列在末尾，标注 `待确认`，并说明验证方式。
