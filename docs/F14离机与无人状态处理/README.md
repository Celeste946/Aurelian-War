# F-14 离机与无人驾驶状态处理（2026-11-14 修复记录）

> 本文档记录「F-14 玩家离机后，无人驾驶状态下飞机经常出现来回拉回现象」的完整
> 排查过程、根因、修复方案与验证方法，供后续 AI / 开发者快速定位同类问题。
>
> - 修复日期：2026-11-14
> - 涉及文件：`F14Entity.java` / `J20Entity.java` / `AircraftDismount.java`
> - 验证状态：离线模拟 + `compileClientJava` + 完整 `build` 全部通过，待实机复测

---

## 1. 问题现象

玩家从 F-14 离机后，飞机进入无人驾驶状态，机体位置**经常出现"来回拉回"**
（橡皮筋式的回弹/抖动），空中滑翔与地面滑跑阶段均可能出现。

## 2. 必须先理解的位置权威模型

整个修复建立在项目已有的双模态位置权威架构上（详见 `F14Entity` 类注释与
`PositionAuthority`）。**改任何离机/无人逻辑前先读懂这一节，否则必然引入回归。**

| 状态 | 位置权威 | 服务端行为 | 客户端行为 |
|------|----------|------------|------------|
| 有人驾驶（`piloted=true`，客户端 `predicting=true`） | **客户端** | 镜像：`absMoveTo` 采纳驾驶员上报，`tickServer` 撤销 step 位移落位（`mirror` 分支） | 本地 `flight.step` 积分，丢弃服务端位置包（偏差 <12 格） |
| 无人（`piloted=false`，客户端 `predicting=false`） | **服务端** | `tickServer` 跑无人物理：`step(零输入)` + `applySpeedFade`（40 tick smoothstep 水平衰减）+ `tickGroundPark` 驻机锁定 | 远端观察者：不跑 step，位置只由服务端位置包驱动（`lerpTo` = `setPos`） |

三条服务端→客户端位置写入路径（均在 `F14Entity` / `J20Entity` 覆写）：

```text
ClientboundMoveEntityPacket       → lerpTo()     predicting 时丢弃
ClientboundSetEntityMotionPacket  → lerpMotion() predicting 时丢弃
ClientboundMoveVehiclePacket      → absMoveTo()  predicting 时丢弃（非强制传送）
```

关键门控（原版字节码已验证）：`ServerGamePacketListenerImpl.handleMoveVehicle`
**只采纳 `entity.getControllingPassenger() == sender` 的上报**——RIO（副驾驶）、
已离机玩家的滞后 `ServerboundMoveVehiclePacket` 一律被原版忽略。

## 3. 根因（竞态链）

离机瞬间存在一条「两端物理不一致」的竞态链：

1. 客户端发出 `DismountIntentPayload` 后进入 `dismountPending` 冻结（最长 20 tick），
   等"乘客包"到达才停止本地预测；
2. 服务端收到意图后**立即**执行无人接管，开始跑无人物理
   （`step(零输入)` + `applySpeedFade` 水平速度衰减）；
3. **竞态窗口**：客户端卡顿/弱网时 `dismountPending` 超时恢复预测，但客户端跑的
   物理**没有 `applySpeedFade`**（该项只在服务端无人管线里执行）；
4. 两端沿不同轨迹积分分叉，偏差一旦超过 12 格
   （`PositionAuthority.FORCED_TELEPORT_MIN`）就触发 `lerpTo` 的"强制传送"分支，
   机体被反复拽回服务端位置 → **来回拉回**。

离机冻结/超时的语义梳理（`F14Entity.markDismountPending` / `tick` 客户端分支）：

- `dismountPending=true`：本地预测停在报告点（step 不跑），防止客户端比服务端多飞
  1~3 tick 造成"切回服务端坐标瞬间向后拉回"；
- 超时（20 tick）兜底本意是"服务端可能拒绝了意图（距离校验失败），恢复有人驾驶"；
  但在"服务端已执行离机、同步包晚到"时，超时恢复预测就是分叉的起点。

## 4. 修复内容（三处，全部已实施）

### 修复 1：提前停预测（核心）

`F14Entity.tick()` 客户端分支（`dismountPending` 处理段）：

```java
// 离机冻结窗内若驾驶位归属已被服务端清零（dismount 落地，DATA_PILOT
// 的同步包先/独立于乘客包到达），立即停止预测 —— 不能等 20 tick 超时。
if (this.dismountPending && this.predicting && this.pilotId() == 0) {
    this.dismountPending = false;
    this.setPredicting(false);
}
```

要点：
- `DATA_PILOT`（驾驶位归属同步槽）是比乘客包更可靠、可达的"服务端已离机"信号；
- 停预测后位置完全由服务端位置包驱动，两端只差网络固有延迟，不存在分叉累积；
- 客户端正常时包每 tick 清空，`DATA_PILOT` 到达后 1 tick 内即触发，窗口趋近于零。

### 修复 2：服务端 `absMoveTo` 无人防御

`F14Entity.absMoveTo` / `J20Entity.absMoveTo` 服务端分支新增：

```java
if (!this.level().isClientSide) {
    if (this.getControllingPassenger() == null) {
        // 无人：位置权威在服务端无人物理，拒绝一切位置写回
        return;
    }
    this.reports.sample(new Vec3(x, y, z), this.tickCount);
    this.ticksSinceReport = 0;
    this.reportGapLogged = false;
}
super.absMoveTo(x, y, z, yRot, xRot);
```

要点：
- 原版 `handleMoveVehicle` 的 controllingPassenger 门控之上再加一层直调防御
  （mixin / 其他 mod），杜绝任何来源把无人机体拽回滞后的客户端位置快照；
- 有副驾驶在机上时也不会误伤：换座/副驾驶的上报本就被原版门控拦截，
  有人驾驶（`getControllingPassenger() != null`）路径完全不受影响。

### 修复 3：服务端接管即强同步

`AircraftDismount.dismount()` 的 `pilot` 分支末尾（`beginSpeedFade` 之后）新增：

```java
beginSpeedFade(aircraft, baseVel);
// 采纳末态后立刻强同步一次：客户端在「离机冻结 → 停预测 → 服务端
// 位置包接管」的切换窗口里丢弃了期间的位置包……teleport 包让
// 已停预测的客户端（含旁观者）在第一帧就精确对齐到无人物理的起点。
forceClientSync(aircraft);
```

要点：消除「冻结丢弃窗口累积位移」导致的一次性跳变，旁观者视角同样受益。

## 5. 排查过程中被排除的方向（防止后续 AI 重复走弯路）

以下方向均已被**实证排除**，再次遇到"拉回/瞬移"问题时不要先怀疑它们：

1. **服务端无人物理本身回拉** —— 离线模拟
   `tools/F14UnmannedFadeTest.java`（平飞/带坡 30°/低速/爬升四种离机初态，
   120 tick）验证：0 次水平位置回拉。`applySpeedFade`"只减速不加速"、风标、
   失速安全网 `forceLevel` 均不产生往复。
2. **副驾驶/RIO 的 `ServerboundMoveVehiclePacket` 干扰** —— 原版
   `handleMoveVehicle` 门控（javap 反编译 1.20.1 字节码验证）只采纳
   controlling passenger 的上报；无人时 `getControllingPassenger()=null`，
   一切上报被忽略。
3. **`ParkableVehicle`/`VehicleParkPayload` 驻机上报链** —— 只适用
   AH-64/B-2/TEL，F-14 不实现该接口。
4. **姿态量化抖动** —— `AircraftAttitudeCodec`（smallest-three · 20 bit）
   最大角误差 0.0007°，远低于可见阈值。
5. **同步间隔卡顿** —— `EntityType.Builder.updateInterval(1)`，每 tick 一包。
6. **渲染插值层** —— `F14Renderer` 用标准 `lerp(partialTicks, xo, x)`，
   且已有 `diagRenderX/Y/Z` 跳变探针（见 `F14Entity` 字段注释）。
7. **1.20.1 `Entity.lerpTo` 语义** —— 反编译确认 = `setPos + setRot`，
   远端观察者跟随路径正常。

## 6. 验证方法与工具

### 离线模拟器（无需启动游戏）

| 工具 | 验证目标 | 运行方式 |
|------|----------|----------|
| `tools/F14UnmannedFadeTest.java` | 服务端无人物理（step + fade）无回拉 | `javac @tools/javac.args -d tools/harness tools/F14UnmannedFadeTest.java` 然后 `java -cp @tools/javac.args F14UnmannedFadeTest` |
| `tools/F14DismountRaceTest.java` | 离机两端时序竞态（客户端预测/冻结/上报 + 服务端镜像/无人接管 + 网络延迟扫描） | 同上，类名替换为 `F14DismountRaceTest` |

注意：`AircraftDismount` 依赖 Minecraft 运行时类，模拟器中 `applySpeedFade`
以内联等价数学实现（40 tick、下限 0.15，与真实实现保持一致——改动真实现时
必须同步更新模拟器）。

### 修复前后对比（F14DismountRaceTest 实测）

| 场景 | 修复前 | 修复后 |
|------|--------|--------|
| 单程延迟 1~3 tick ± 抖动（正常网络） | 0 回拉 | 0 回拉 |
| 乘客包延迟 +25 tick（弱网） | 1 次回拉 1.3 格 | 0 回拉 |
| 乘客包延迟 +40 tick（极端弱网） | 2 次回拉（最大 10.2 格，有循环风险） | 0 回拉（修正包时序模型后） |

> 模拟时序注意：`SetEntityDataPacket(DATA_PILOT=0)` 与乘客包同批（服务端
> dismount tick 末由 ServerEntity 广播），到达时间 = intent 到达 + 2×单程延迟。
> 最初模拟把 DATA_PILOT 写成单程延迟，导致 lag=3 出现 1.5~3 格的假回拉，
> 修正后消失——**做时序模拟时先画对包的发送/到达 tick 表**。

### 编译验证

```powershell
.\gradlew compileClientJava --console=plain
.\gradlew build --console=plain
```

## 7. 后续改动的硬性规则（供 AI / 开发者遵守）

1. **无人状态下服务端位置唯一权威**：任何新代码不得在 `getControllingPassenger()==null`
   时对 F-14/J-20 执行 `setPos`/`absMoveTo` 写入客户端上报位置。
2. **客户端预测物理与服务端无人物理必须逐项对齐**：若给服务端无人管线新增
   修正式（如 `applySpeedFade` 之外的衰减/钳制），必须同步处理"预测超时恢复"
   路径，或让修复 1 的提前停预测彻底封死恢复路径。
3. **新增双座机**（参照 F-14）：必须维护独立的驾驶位归属同步槽（`DATA_PILOT`
   同款），驾驶员离机判定、无人接管信号、客户端预测复位都要以它为准，
   不得用"乘客表首位"。
4. **离机必须走 `AircraftDismount.dismount()` 服务端权威管线**：客户端只发
   `DismountIntentPayload`（末态位置/速度/四元数），不得自行计算落点或
   直接 `stopRiding`。
5. **服务端采纳末态后必须 `forceClientSync`**：任何新的"服务端位置权威转移"
   点（离机、驻机锁定、强制传送后）都应立即广播一次 teleport 对齐。
6. **修 `applySpeedFade` 数学时同步更新 `tools/F14UnmannedFadeTest`、
   `tools/F14DismountRaceTest` 的内联版本**，保持模拟与真实实现一致。

## 8. 快速定位索引

| 关注点 | 位置 |
|--------|------|
| 离机服务端权威管线 | `src/main/java/chinese/steel/com/entity/flight/AircraftDismount.java`（`dismount` / `applySpeedFade` / `forceClientSync` / `beginSpeedFadeIfAbsent`） |
| 位置权威裁决 | `src/main/java/chinese/steel/com/entity/flight/PositionAuthority.java` |
| 姿态量化编解码 | `src/main/java/chinese/steel/com/entity/flight/AircraftAttitudeCodec.java` |
| F-14 无人接管/镜像/驻机 | `src/main/java/chinese/steel/com/entity/F14Entity.java`（`tickServer` / `tickGroundPark` / `absMoveTo` / `lerpTo` / `lerpMotion`） |
| 客户端预测管理 | `src/client/java/chinese/steel/com/client/F14ControlHandler.java`（`predictedPlane` 生命周期） |
| 离机按键与意图发送 | `src/client/java/chinese/steel/com/client/AircraftDismountInput.java` |
| 意图接收与校验 | `src/main/java/chinese/steel/com/net/IcbmNetwork.java`（`DismountIntentPayload` receiver） |
| 服务端飞行模型 | `src/main/java/chinese/steel/com/entity/FlightModel.java`（`step` 的 `piloted` 分支、失速安全网、风标） |

## 9. 实机复测清单

- [ ] 地面低速按 Shift 离机：飞机滑跑减速→停稳驻机（`parked` 锁定），无来回抖动
- [ ] 空中平飞离机（两次 Shift 确认）：沿原姿态自然滑翔减速→坠落，无瞬移/橡皮筋
- [ ] 空中带坡度/俯仰姿态离机：姿态收敛平滑（风标接管），机翼无反复拉平
- [ ] 空中双击 Shift 弹射：乘客抛出方向正确，机体无人滑翔正常
- [ ] 副驾驶位离机：机体完全不受影响（位置/姿态/速度不变）
- [ ] 换座到副驾驶位后再离机：飞机进入无人滑跑，无拉回
- [ ] 双人测试：驾驶员离机后 RIO 视角与旁观者视角机体平滑跟随
- [ ] 弱网/客户端卡顿下重复上述场景：日志无 `[F14] 客户端与服务端位置分叉` 刷屏
- [ ] J-20 同场景回归（修复 2/3 同样覆盖 J-20）
