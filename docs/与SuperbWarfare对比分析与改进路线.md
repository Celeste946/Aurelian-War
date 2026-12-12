# 与 SuperbWarfare 的对比分析与改进路线

> 对比基准：`https://gitee.com/atsuishio/SuperbWarfare` 分支 `0.8.9.2-1.20`，commit `65d985a`（2026-09-30），Forge 1.20.1。
> 本项目基线：`chinas-heavy-duty-steel-vehicles` 1.0.0，159 个 `.java` / 40,028 行，产物 5.8 MB（2026-11-14 构建）。

---

## 一、结论摘要

1. **规模差 3.7 倍，但差距不在"功能多少"，而在"功能怎么落地"**：SuperbWarfare（下称 SW）≈ 149,800 行（Kotlin 964 文件 + Java 199 文件），本项目 ≈ 40,000 行。SW 用 44 份载具 JSON 承载机型差异，其 A-10 实体类只有 **71 行**；本项目同等信息用 2,141 行（F-14）+ 2,004 行（J-20）硬编码。
2. **最严重的问题是继承树错位，而非"类太大"**：`F14Entity` / `J20Entity` 直接 `extends Entity`，绕过了专为共享逻辑而存在的 `AbstractAircraftEntity`（1,714 行，已被 AH-64/B-2 继承）。两者之间 **77 个同名方法、45 个方法体逐字相同**，新增机型（F-18/F-35/Mig-29）每型要再写约 2,000 行。
3. **功能完整性的最大缺口是"可被正常获取与传播"的基础设施**：`src/main/resources` 下**没有 `data/` 目录** —— 零配方、零战利品表、零进度、零物品标签；音效事件仅 2 个（SW 533 个）；语言键 54 个（SW 1,429 键 × 12 语言）。这不是玩法深度问题，而是"能不能进整合包"的问题。
4. **本项目在三处明显强于 SW，不应回退**：飞行物理保真度（`FlightSpec` 由失速速度反解 `liftK`、Cl 软饱和、协调转弯、FBW）、雷达/隐身模型（`RcsProfile` 三向 + `⁴√σ` + 米波反隐身）、离线验证工具链（TRACE HASH 等价性、位置同步探针）—— SW 三者皆无，连 `src/test` 都不存在。
5. **不建议照搬 SW 的 `VehicleEntity.kt`（5,441 行 God class，自带 47 个 TODO）**：可迁移的是它的**数据驱动管线与伤害/音效/配置分层**，不可迁移的是 Kotlin+GeckoLib+Forge Capability 这套技术选型。

---

## 二、量化对照

| 维度 | SuperbWarfare 0.8.9.2-1.20 | 本项目 | 判读 |
|---|---|---|---|
| 代码量 | 132,730（.kt）+ 17,105（.java） | 40,028（.java） | SW 3.7× |
| 源文件 | 1,163 | 159 | — |
| 资源文件 | 5,443（PNG 1,100 / JSON 785 / OGG 627） | 约 150 | SW 内容量级完全不同 |
| 载具数据 | 44 份 `sbw/vehicles/*.json` | 0（全部硬编码） | **核心差距** |
| 单机型实体类 | A-10 **71 行** / Ju-87 33 / PLZ-05 39 | F-14 **2,141** / J-20 **2,004** | 约 30× |
| 音效事件 | 533 | 2 | **核心差距** |
| 语言键 | 1,429（12 语言） | 54（2 语言） | **核心差距** |
| 配方/战利品/进度 | datagen 生成（`src/generated/resources`） | 无 `data/` 目录 | **核心差距** |
| 配置 | `ClientConfig`/`CommonConfig`/`ServerConfig` + Cloth Config GUI + GameRules | 1 个 SavedData 开关 | 差距明显 |
| Mixin | 44 | 6 | 双方都克制 |
| 单元测试 / CI | 无 | 无（但有 21 个手工 harness） | 本项目验证更强 |

---

## 三、逐维度对比

### 3.1 代码结构：继承树错位 + 同级重复

**事实（可复现）**

```
Entity
├─ AbstractAircraftEntity (1,714 行)  ← 注释明写"航空器公共基类：载员/血量/同步/撞击结算/下机末态"
│   ├─ Ah64Entity (1,022)
│   └─ B2BomberEntity (835)
├─ F14Entity (2,141)  ← 直接 extends Entity
└─ J20Entity (2,004)  ← 直接 extends Entity
```

- `F14Entity` 与 `J20Entity`：同名方法 **77 个**（各 107 / 106 个），其中 **45 个方法体在"去空白、去注释"归一化后逐字相同**（合计约 6.0 KB）；另外 32 个的差异**几乎只有格式与注释**：
  - `crash`：F-14 861 字符 / J-20 862 字符，差异是换行 + 多一行注释 `// 速度变更广播到客户端`；
  - `acquireTarget`：差异仅为换行位置；
  - `orientationAt`：差异为局部变量 `w` 改名为 `wq`。
- `F14Entity` 与 `AbstractAircraftEntity`：同名 35 个，但基类已有 `hurt` / `positionRider` / `interact` / `isPushable` / `canBeCollidedWith` 的通用实现，F-14 各自重写并叠加机型分支（`hurt` 591 → 675 字符，`positionRider` 180 → 322 字符）。同一语义存在两份实现。

**后果**

1. 基类修一个 bug（如碰撞解算、下机末态），要同步改 3 处，且靠人记；HUD/网络/相机任一侧改动都需三处核对。
2. 新增机型成本 = 约 2,000 行复制 + 三处对齐，而不是"加一份数据 + 70 行特化"。既定队列 F-18/F-35/Mig-29 意味着再复制 6,000 行。
3. 与既有铁律冲突：`docs/` 与记忆中都写明"禁止为机型复制 `step()`"，但**实体层整体被复制**，物理层守住纪律、上层没有守住。

**SW 的做法**：`A10Entity.kt` 仅覆写 `onEngine1Damaged` / `onEngine2Damaged`（粒子）与 `baseTick`（起落架动画触发），其余全部来自 `VehicleEntity` + `a_10a.json`。

### 3.2 实现方式：数据驱动 vs 编译期常量

SW 的 `a_10a.json` 一个文件里承载：`MaxHealth`、`MaxEnergy`、`OBB`（分部件碰撞盒，含 `MainEngine`/`SubEngine`）、`Seats`（座位/相机/卸机/弹射/热成像/可用武器）、`Weapons`（图标/RPM/伤害/散布/挂点数与方向/弹种/音效/准星/锁定参数）、`DamageModifiers`（字符串表达式，如 `"All - 7"`、`"#superbwarfare:projectile * 0.16"`）、`EngineInfo`（能量消耗/俯仰偏航滚转倍率/起落架角度/引擎音）、`TerrainCompat`（地面接触三点）。

本项目同等信息分布在至少五处：`F14Entity` 的 40+ `static final` 常量、`F14Stations`、`FlightSpec`、`IcbmRegistry`、`AircraftHud`。**改一个 RPM 需要改代码 + 重新编译 + 重新分发**。

需要说明的边界：SW 的 `VehicleEntity.kt` 本身 5,441 行，是典型的 God class —— 数据驱动并没有消灭上帝类，只是把它从"每机型一份"收敛成"全局一份"。对本项目（4 个机型）而言，正确目标不是写一个 5,000 行基类，而是**基类 + Profile 数据 + 少量特化**。

### 3.3 功能完整性：9 项缺口

| # | 缺口 | 证据 | 影响 |
|---|---|---|---|
| 1 | 无配方/战利品/进度/标签 | 无 `data/` 目录；全仓无 `RecipeSerializer`/`LootTable`/`Advancement` 引用 | 只能创造模式获取，整合包无法编排获取路径 |
| 2 | 音效体系几乎空白 | 2 个 SoundEvent，其余全用原版 `SoundEvents`；SW 533 个 | 载具"手感"的一半来自声音，目前座舱静默 |
| 3 | 无引擎/告警/锁定音 | 无 `TickableSoundInstance` | 无法从声音判断油门/失速/被锁定 |
| 4 | i18n 未收口 | 54 键；客户端 15 处 `Component.literal`；HUD 内嵌中文字面量 | 英文玩家看到中文 HUD |
| 5 | 无配置面 | 无 gamerule，无配置文件；相机/FOV 为编译期常量 | 服务器管理员与晕动症用户无法调整 |
| 6 | 单血量池，无分部件损伤 | 仅 `health` 字段；`hurt()` 每机型各写一份 | 打发动机与打机翼无差别，战术深度缺失 |
| 7 | 无热成像/夜视 | 全仓无 `thermal` 实现 | SW 的 `HasThermalImaging` 为数据开关 |
| 8 | 无载具容器/补给/涂装/残骸 | 无 `Container`、无 skin 数据、`crash()` 直接爆炸 | 长航时与后勤玩法缺失 |
| 9 | 无兼容层 | 无 Jade/REI/ModMenu provider，`fabric.mod.json` 无 `suggests` | 整合包体验与可发现性差 |

### 3.4 可维护性：强项与弱项

**强项（保留）**

- 纯数学层抽离干净：`CameraFollowSolver` / `CockpitRollSolver` / `ChaseDistanceSmoother` / `AttitudeIntegrator` / `AircraftAttitudeCodec` / `BallisticSolver` 零 MC 依赖，天然可测。
- 21 个离线 harness（`F14StepEquivalence` 的 TRACE HASH、`F14PositionSyncTest`、`F14SpecProbe`、`VertexOrderProbe`）—— 这套纪律在同类模组里罕见。
- 文档 2,401 行中文根因记录（`docs/`），解释了"为什么这样写"，比 SW 的 `AGENT.md`（结构表）更深。
- 构建侧两个正确决策：`splitEnvironmentSourceSets` + 裁剪 Fabric API 子模块（带 32,766 字符命令行上限的根因注释）。

**弱项**

- **耦合**：`J20Entity` 在 **38 个文件**中被引用、**46 处 `instanceof`**；`IcbmNetwork` 单文件 **18 处 `instanceof`** 并直接 import 4 个具体载具类。新增机型必须改动网络中枢。
- **验证靠纪律而非流水线**：`tools/*.java` 全手工 `java -cp` 运行，无 `src/test`、无 `./gradlew test`、无 CI。TRACE HASH 闸门存在，但没人跑就等于不存在。
- **发布元数据仍是模板值**：`license: "CC0-1.0"`、`homepage: "https://fabricmc.net/"`、`authors: ["chinese-steel expansion"]`。
- **资产不变量靠记忆**：顶点序错位（`Not filled all elements`）、`sounds.json` 全限定 id、图标 32×32 覆盖 64×64 —— 三个历史缺陷都属"可脚本化拦截"的类型。

### 3.5 法律边界

SW 仓库同时含 `COPYING`（GPL-3.0）与 `COPYING.LESSER`（LGPL-3.0 附加许可），`gradle.properties` 写 `mod_license=GNU General Public License v3.0`。**只能参考架构与数据结构，不得复制代码片段**；任何直接复用都会使本模组传染为 GPL/LGPL。本项目当前声明 CC0-1.0 属模板残留，需先修正，否则一旦有相似实现会同时面临许可与原创性质疑。

---

## 四、优先级改进清单

优先级依据：**发布阻断 > 结构性地基 > 玩家可感知的功能 > 工程卫生**。

### P0 — 发布阻断（必须先做）

#### P0-1 修正元数据与许可声明
- **问题**：`fabric.mod.json` 中 `license`、`authors`、`contact.homepage` 为模板默认值；无源码仓库链接；无 `suggests`。
- **做法**：确认真实许可（自有代码建议 MIT 或 All-Rights-Reserved，避免 CC0 与"参考了 GPL 项目"的表述冲突）；补 `contact.sources` / `issues`；补 `suggests: { cloth-config: "*", modmenu: "*" }`。
- **验收**：`fabric.mod.json` 四项均为真实值；JAR 内 `LICENSE` 与声明一致。
- **规模**：S。

#### P0-2 补齐 `data/` 基础设施
- **问题**：无配方、无战利品表、无物品标签、无进度 —— 10 个物品只能创造模式获取。
- **做法**：新建 `data/chinas-heavy-duty-steel-vehicles/{recipes,tags/items,advancements,loot_tables}`；配方用原版 `crafting_shaped`（避免依赖其他模组）；`tags/items/vehicle_spawn.json` 归档全部载具生成物；一条 `root` 进度串起"首次获得载具 → 首次起飞 → 首次投弹"。
- **验收**：`jar tf` 可见 `data/` 条目；游戏内配方书可查到全部 10 个物品；`/advancement` 可见 3 条进度。
- **理由**：这是"能进整合包"的门槛，成本纯 JSON，收益高于任何玩法深度改动。
- **规模**：M。

#### P0-3 i18n 收口
- **问题**：54 键；HUD 与 GUI 存在硬编码中文（如 `AircraftHud` 第 370 行 `"失速 " + ...`、`B2LoadoutScreen` 标题）。
- **做法**：全部 UI 文本改 `Component.translatable`；HUD 用 `mc.font.width()` 测量而非硬编码像素偏移；键统一前缀 `hud.chinas-heavy-duty-steel-vehicles.*` / `gui.*` / `item.*`。
- **验收**：`grep -rn '"[一-龥]' src/client --include=*.java` 仅命中注释；`zh_cn` 与 `en_us` 键集合差为空（脚本校验）。
- **规模**：M。

### P1 — 结构性地基（收益最大，风险最高，需回归闸门）

#### P1-1 机型基类归位 ★最高优先
- **问题**：`F14Entity` / `J20Entity` 绕过 `AbstractAircraftEntity`，两型之间 45 个方法体逐字重复，与基类另有 26 个同名重写。
- **做法（三阶段，每阶段独立可回滚）**：
  1. **去重**：把与 `AbstractAircraftEntity` 语义相同的方法（`hurt` / `positionRider` / `interact` / `isPushable` / `canBeCollidedWith`）收回基类，机型差异用 `protected` 钩子表达（如 `onHurtFiltered`）。
  2. **接入**：`F14Entity` / `J20Entity` 改 `extends AbstractAircraftEntity`，先只搬 45 个逐字相同的方法，保留其余重写。
  3. **抽 `JetAirframe`**：把两型共有的姿态同步、客户端预测权威、下机末态、起落架/襟翼、锁定目标下沉到 `JetAirframe extends AbstractAircraftEntity`；机型类只留 HUD 差异、挂架表、特化特效。
- **闸门（强制）**：`tools/F14StepEquivalence` 的 TRACE HASH 必须仍为 `29AE8DCB5D6F7C5E`；`F14PositionSyncTest` / `F14ServerPositionTest` / `F14DismountRaceTest` 全部通过。**每阶段提交前跑一次，不通过不回退代码而是先查工具**。
- **验收**：`F14Entity + J20Entity` 合计 < 2,600 行（当前 4,145）；逐字重复方法归零；新增一个"空机型"只需 ~100 行。
- **理由**：这是所有后续机型移植的成本基数。F-18/F-35/Mig-29 每型省 1,900 行 ≈ 省 5,700 行，且消除"改一处漏两处"的整类缺陷。
- **风险**：位置权威与下机时序是历史 bug 高发区（记忆中有 0.097 格偏差、1.17 格位移等实测），**必须逐阶段验证，不可一次合并**。
- **规模**：L。

#### P1-2 载具/武器数据外置
- **问题**：机型参数散落五处（`F14Entity` 常量、`F14Stations`、`FlightSpec`、`IcbmRegistry`、`AircraftHud`），调参需重编译。
- **做法**：`data/chinas-heavy-duty-steel-vehicles/aircraft/{f14,j20,ah64,b2}.json` + `AircraftProfile` record + Fabric `SimpleSynchronousResourceReloadListener`（`/reload` 生效，清 `FlightSpec` 缓存）。字段按 SW 的分组落地，但**只搬本项目真实存在的量**：`health`、`seats`、`stations`、`weapons`（RPM/冷却/锥角/射程/弹种）、`flight`（注入 `FlightSpec`）、`sounds`、`crosshair`。
- **注意**：Fabric 无 `ForgeConfigSpec`；数据随 JAR 分发、服务端权威即可，不需要网络同步；缺省值必须能回退（字段缺失不应 NPE）。
- **验收**：改一个 RPM 或锁定锥角无需重编译；`AircraftProfile` 有缺省回退单测；`/reload` 后新参数立即生效且不重启。
- **理由**：SW 的 A-10 只有 71 行代码，差异全在 JSON。这是"减少代码量"与"可调参"的双重收益，且与 P1-1 阶段三天然衔接。
- **规模**：L。

#### P1-3 网络层去具体类型化
- **问题**：`IcbmNetwork` 18 处 `instanceof` 且 import 4 个具体载具类；`J20Entity` 被 38 个文件引用。
- **做法**：定义能力接口 `ControlSink`（`applyControl`）、`StealthCapable`、`RadarCapable`、`MunitionVehicle`；接收端只做接口判定，与既有 `ParkableVehicle` 同一风格；`getControllingPassenger() == player` 的鉴权逻辑抽成一个 `authorize(player, entity)` 工具。
- **验收**：`IcbmNetwork` 中 `instanceof` 计数为 0；新增机型不改动 `net` 包任何文件。
- **理由**：当前"加机型要改中枢"是 P1-1 之外的第二大耦合源；接口化后 client/server 两侧可并行开发。
- **规模**：M。

### P2 — 功能完整性（按玩家可感知度排序）

#### P2-1 音效体系（投入产出比最高）
- **现状**：2 个事件（`fire_1`/`fire_2`），其余用原版音效。
- **最小可用集（8 个）**：引擎循环（音量/音高随 `throttle`/`afterburner`）、进气道啸叫、锁定音、被锁定告警、导弹逼近、投弹/挂架动作、爆炸尾音、座舱风噪。
- **做法**：`SoundEvent.createVariableRangeEvent` + `TickableSoundInstance`（引擎循环按油门改 pitch，1.0→1.6）；每型一个 `EngineSoundInstance`，下机/卸载时 `stop()`；`sounds.json` 每条必须写全限定 id（历史缺陷）。
- **验收**：座舱内引擎声随油门连续变化；离开载具 2 秒内淡出；`sounds.json` 全限定校验通过。
- **理由**：SW 533 个音效事件不是堆量，而是"每种交互都有反馈"。这一步的感知提升远大于再加一个机型。
- **规模**：M。

#### P2-2 分部件损伤 + 数据驱动伤害修正
- **现状**：单 `health` 池；`hurt()` 每机型各写一份（F-14 与 J-20 逐字相同）。
- **做法**：`AircraftParts`（引擎×2 / 机翼 / 尾翼 / 起落架）在基类统一；命中点投影到最近部件；修正表进 JSON（对齐 SW 的 `"All - 7"`、`"#tag * 0.16"` 表达式风格，但用简单的 `type → multiplier` 映射即可，不必做表达式解析器）。
- **玩法收益**：打掉单发 → 推力下降 + 偏航 + 冒烟；打坏机翼 → 滚转不对称。与既有 `crash()` / 硬着陆伤害天然衔接。
- **验收**：单发失效时 HUD 有部件状态、推力与滚转有可测差异。
- **规模**：M。

#### P2-3 配置面
- **做法**：客户端 JSON（`config/chinas-heavy-duty-steel-vehicles-client.json`）承载 FOV/相机距离/滚转耦合/HUD 缩放，Cloth Config 可选 GUI；服务端用 GameRules（`icbmTerrainDestruction`、`icbmDamageMultiplier`、`icbmRadarRangeScale`），把现有 `MunitionRules` 迁移为 gamerule 或保持双轨但默认一致。
- **验收**：不改代码可调相机与 FOV；服务端 gamerule 生效且持久化。
- **规模**：S–M。

#### P2-4 载具资源与容器（设计取舍项，可后置）
- SW 有 `MaxEnergy` + `EnergyCostRate`（飞行耗能）、载具容器、涂装、残骸实体。本项目为无限能量、无容器。
- **建议顺序**：先做"弹药/挂载补给容器"（与既有 B-2/J-20 挂载 UI 天然衔接）→ 残骸（复用 `crash()` 产静态实体）→ 能量（若要做，必须同时给 HUD 加油量条与"耗尽即失去加力"的规则，否则只是数字装饰）→ 涂装（最后，纯美术收益）。
- **规模**：M（容器）/ S（残骸）/ L（能量）/ M（涂装）。

#### P2-5 兼容层
- **做法**：Jade provider（血量/驾驶员/挂载数）、ModMenu 配置入口、`fabric.mod.json` 的 `suggests`；REI/EMI 仅在补齐配方后才有意义（依赖 P0-2）。
- **理由**：整合包友好度是留存的关键，成本远低于做一个新机型。
- **规模**：S。

### P3 — 工程卫生

#### P3-1 把手工 harness 变成 `./gradlew test`
- **现状**：21 个 Java harness、58 个 Python 脚本，全靠手工执行。
- **做法**：JUnit5 + `testImplementation`；优先把**零 MC 依赖**的纯数学类搬进 `src/test`（`CameraFollowSolver`、`CockpitRollSolver`、`ChaseDistanceSmoother`、`AttitudeIntegrator`、`AircraftAttitudeCodec`、`BallisticSolver`、`PositionAuthority`）；TRACE HASH 与姿态量化误差作为断言；在 `build` 后置挂 `test`。
- **理由**：现有验证强度是项目最大资产，但它依赖"人记得跑"。并行会话与换人是它的最大敌人。
- **规模**：M。

#### P3-2 资产不变量校验脚本
- **依据**：三个真实历史缺陷都可脚本化拦截 —— 顶点序错位（运行期才报 `Not filled all elements`）、`sounds.json` 相对 id 被解析成 `minecraft:`、图标 32×32 覆盖 64×64。
- **做法**：`tools/check_assets.py`：mesh JSON 顶点序/UV 越界/枢轴断言；`sounds.json` 键与代码注册一一对应且全限定；item model 引用的贴图尺寸与 `icon` 匹配；`zh_cn`/`en_us` 键集合相等。接成 `build` 的后置 task。
- **规模**：S。

#### P3-3 单一入口架构文档
- **现状**：`docs/` 2,401 行，但缺一页"分层图 + 铁律清单 + 加新机型 checklist"。
- **做法**：参照 SW 的 `AGENT.md`（目录表 / 实体层级图 / 数据流转图 / 常见任务指引），写一页 `docs/架构总览.md`，把"唯一真源""禁止复制 step()""顶点序""音效全限定"这些散落在类注释里的铁律集中成清单。
- **理由**：P1-1 重构后文档必须同步；否则下一次会话仍会按旧结构动手。
- **规模**：S。

---

## 五、建议实施顺序

| 里程碑 | 内容 | 交付判据 |
|---|---|---|
| M1（1 轮） | P0-1、P0-2、P0-3、P3-2 | 可发布：有配方、有语言、元数据合规、资产校验进构建 |
| M2（2–3 轮） | P1-3 → P1-1 阶段 1 → 阶段 2 | 网络层零具体类型；两机型接入基类且 TRACE HASH 不变 |
| M3（2–3 轮） | P1-1 阶段 3（`JetAirframe`）+ P1-2 | F-14+J-20 < 2,600 行；改参数不重编译 |
| M4（2 轮） | P2-1、P2-2、P2-3 | 有引擎声、有分部件损伤、有配置面 |
| M5（持续） | P2-4、P2-5、P3-1、P3-3 | 按需推进 |

**顺序理由**：P1-3（接口化）先于 P1-1，因为它改动面小、不与位置同步逻辑纠缠，却能先降低"加机型要改中枢"的摩擦；P1-2 放在 P1-1 阶段 3 之后，因为只有当 `JetAirframe` 存在时，才知道"哪些字段该进数据、哪些属于机型特化"。

---

## 六、不应照搬的部分

1. **`VehicleEntity.kt`（5,441 行）**：SW 自己的 God class，47 个 TODO 集中在数据层与实体层。4 个机型不需要它，需要的是组合（Profile + 组件）。
2. **GeckoLib / Simple Bedrock Model 管线**：本项目 glTF 烘焙 + VBO 静态网格在精度与性能上更优（F-22 39k 三角面、F-14 玻璃分拆），换回 Bedrock 模型是退化。
3. **Forge 专有设施**：`ForgeConfigSpec`、`Capability`、`DataSlot`、`jarJar`。Fabric 对应实现成本高且无玩法收益。
4. **Rhino / KubeJS 脚本层**：与 Fabric 生态与目标用户不匹配。
5. **任何 GPL/LGPL 代码片段**：只能学习结构与数据分组方式。

---

## 七、一句话总结

本项目在**物理、雷达、离线验证**三条线上已超出参考实现，真正的差距集中在**"把机型差异从代码里搬到数据里"**与**"把内容接进生存与生态"**这两件事上：先做 P0（进得去整合包），再做 P1-1/P1-2（加得起机型），其余皆为增量。
