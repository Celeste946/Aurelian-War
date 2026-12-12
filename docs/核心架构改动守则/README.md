# 核心架构改动守则

> 一句话：**改核心代码之前，先证明它不会静默弄坏别的东西。**

本目录是一份 md 格式的技能包，针对 `chinas-heavy-duty-steel-vehicles`（Fabric 1.20.1，184 个 Java 文件 / 45,217 行）。

解决的问题：本项目的核心代码承载跨端确定性、网络协议、跨子系统白名单等**没有类型系统保护**的隐式契约。这类改动编译全绿、单人自测正常，却会让另一条链路"效果消失"——不报错、不崩溃，事后很难定位。

## 30 秒上手

```bash
# 1. 我要改的类，有多少人在用？
python docs/核心架构改动守则/scripts/core_guard.py impact FlightModel

# 2. 它属于哪个核心等级？
python docs/核心架构改动守则/scripts/core_guard.py inventory

# 3. 改完，跨文件契约还自洽吗？
python docs/核心架构改动守则/scripts/core_guard.py audit
```

然后照 `references/04-影响分析工作表.md` 的模板填一张**影响分析结论卡**，填完才动代码。

## 文件结构

| 文件 | 内容 | 何时读 |
|---|---|---|
| `SKILL.md` | 技能主体：触发条件、六步门禁（G0–G6）、12 条红线 | **入口**，先读这个 |
| `references/01-架构总览.md` | 分层、包地图、启动链、四套并存状态机、四条数据流、6 个循环依赖 | 进入不熟悉的子系统前 |
| `references/02-核心代码分级清单.md` | T0–T3 分级 + 判定标准 + 边界情形（哪些"看着边缘其实核心"） | G0 |
| `references/03-共享契约清单.md` | C1–C9 契约表：注册 id / 协议 / `FlightSpec` 字段 / 同步槽 / mixin / 顶点 / NBT / 资源 / 机型白名单 | G1 |
| `references/04-影响分析工作表.md` | 六类失效模式、结论卡模板、4 个场景样例、新增机型 14 项白名单、反模式清单 | G3、G4 |
| `references/05-风险登记册.md` | R1–R22 风险（文件:行号 + 症状 + 检测法）+ 历史事故时间线 | 改任何 T0/T1 文件前 |
| `scripts/core_guard.py` | 反向依赖 / 清单分级 / 契约一致性审计 | G2、G6 |
| `scripts/README.md` | 脚本用法与扩展方式 | 首次使用脚本 |

## 核心结论速查

**T0（改动必须完整门禁 + 用户确认）**——共 49 个文件：

- 飞控内核：`FlightModel` / `FlightSpec` / `FlightBody` / `FlightInput`
- 编解码：`AircraftAttitudeCodec`（62bit 单槽）/ `AircraftInputCodec`（3×8bit）
- 位置权威：`PositionAuthority`（三条写入路径的唯一闸门）
- 协议：`IcbmNetwork` + 24 个 `Payload`（字段序即协议，无版本协商）
- 注册：`IcbmRegistry`（14 实体 / 10 物品 / 14 音效 / 尺寸 / 追踪范围真源）
- 白名单集中点：`JetCockpit`
- 装配点：`IcbmClient` / `VehicleInputMode`
- 顶点契约：`IcbmMesh` / `IcbmMeshLibrary`
- mixin 注入点 7 个

**T1（改完必须自证）**——33 个文件：

- `AbstractAircraftEntity`（**AH-64/B-2 专用**，J-20/F-14 不在其列）
- 四个机型实体 + TEL + Type-1130 + ICBM + AAM
- `AircraftDismount`（新增机型的必改点）
- `AircraftHud` / `JetCameraFollower` / `F14Renderer` / `J20Renderer` / `MissileSeek`

**最重要的是这一条**：本项目的 F3（静默失效）事故远多于 F1（编译失败）。因此**编译通过不构成任何证据**。

## 三条最常踩的坑

1. **`instanceof LivingEntity` 不是机型判据。** F-14 是纯 `Entity`，会被静默排除。机型判定只走 `JetCockpit.of()` / `pilotedBy()` / `FlightBody` / `ParkableVehicle`。
2. **`absMoveTo` 必须过 `PositionAuthority`。** 原版实现会连 `xo/yo/zo` 一起改，导致机体一帧平移。
3. **顶点属性必须按 `Position → Color → UV0 → UV1 → UV2 → Normal` 写。** 顺序错只在运行期抛 `Not filled all elements`，编译期完全看不出来。

## 如何启用为技能

本目录按 skill 规范组织（`SKILL.md` + `references/` + `scripts/`，frontmatter 含 `agent_created: true`）。两种用法：

- **按需引用**（推荐，不改动磁盘）：在对话中 `@docs/核心架构改动守则/SKILL.md`，或直接说"按核心架构改动守则来改"。
- **常驻启用**：把整个目录复制到 `~/.workbuddy/skills/` 并**重命名为 `core-architecture-guard`**（目录名需与 frontmatter 的 `name` 一致），之后相关任务会自动触发。

## 维护

- 本守则的**事实来源是代码**，不是本文。任何冲突以 `src/` 与实测审计输出为准。
- 新增/删除 Java 文件、新增机型、新增网络包后，必须同步 `references/02` 与脚本内的分级规则。
- 每次踩到新坑，追加到 `references/05-风险登记册.md`（含文件:行号与症状）。

## 与其它文档的关系

| 文档 | 关系 |
|---|---|
| `.workbuddy/项目架构与问题分析报告.md`（2026-10-25，85 文件 / 17.7k 行） | **已过时**。规模与结构均已变化，仅作历史参考 |
| `docs/核心子系统说明-飞机碰撞-区块加载-渲染.md` | 子系统深度细节，本守则只做边界与契约 |
| `docs/F-14-接入与方案适配.md` | 新机型接入的完整案例，与 `04` 的白名单互为印证 |
| `docs/载具输入模态架构/` | 输入模态的专项说明，改 `VehicleInputMode` 前必读 |
| `docs/F14离机与无人状态处理/` | 离机专项，改 `AircraftDismount` 前必读 |
| `docs/第一人称座舱相机-稳定与真实感优化.md` | 相机专项，改 `CameraMixin` / `JetCameraFollower` 前必读 |
