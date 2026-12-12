# 03 · API 参考

## 1. `VehicleKey`（动作清单）

路径：`src/client/java/chinese/steel/com/client/input/VehicleKey.java`

构造器只有两种：

```java
// 跟随原版 KeyMapping（玩家在「选项 → 控制」改键会自动跟随）
VehicleKey(String labelKey, Function<Options, KeyMapping> vanillaSource)

// 载具专属默认键
VehicleKey(String labelKey, int glfwKey)
```

`labelKey` 会自动拼成 `key.chinas-heavy-duty-steel-vehicles.<labelKey>`。

### 1.1 现有动作

| 常量 | labelKey | 默认 / 来源 | 主要消费位置 |
| --- | --- | --- | --- |
| `FORWARD` | `vehicle_forward` | `options.keyUp` | TEL/航空器前进；J-20/F-14 低头 |
| `BACK` | `vehicle_back` | `options.keyDown` | 后退；J-20/F-14 抬头 |
| `LEFT` | `vehicle_left` | `options.keyLeft` | 左转 / 左坡度 |
| `RIGHT` | `vehicle_right` | `options.keyRight` | 右转 / 右坡度 |
| `ASCEND` | `vehicle_ascend` | `options.keyJump` | 航空器总距上；喷气机油门+加力 |
| `DESCEND` | `aircraft_descend` | `options.keySprint` | 航空器下降/减速；喷气机低头备用 |
| `PRIMARY` | `vehicle_primary` | `options.keyAttack` | TEL 发射；航空器主武器；J-20 PL-10；F-14 AIM-9 |
| `SECONDARY` | `vehicle_secondary` | `options.keyUse` | TEL 跟拍；航空器副武器；J-20 PL-15；F-14 AIM-54 |
| `TERTIARY` | `vehicle_tertiary` | `options.keyPickItem` | F-14 AIM-7 |
| `DISMOUNT` | `vehicle_dismount` | `options.keyShift` | 离机（见第 4 节） |
| `ERECT` | `icbm_erect` | `V` | TEL 起竖/回平 |
| `LOCK` | `icbm_lock` | `B` | TEL 打开打击地图 |
| `GEAR` | `aircraft_gear` | `G` | AH-64 / B-2 起落架 |
| `BAY` | `aircraft_bay` | `H` | B-2 弹舱 |
| `EM_SILENT` | `aircraft_em_silent` | `N` | B-2 电磁静默 |
| `YAW_LEFT` | `j20_yaw_left` | `Q` | J-20 / F-14 左方向舵 |
| `YAW_RIGHT` | `j20_yaw_right` | `E` | J-20 / F-14 右方向舵 |
| `JET_GEAR` | `j20_gear` | `R` | J-20 / F-14 起落架 |
| `BRAKE` | `j20_brake` | `X` | J-20 / F-14 减速板/刹车 |
| `FLARE` | `j20_flare` | `J` | J-20 / AH-64 热诱弹 |
| `SEEK` | `j20_seek` | `Z` | J-20 座舱锁定（按住） |
| `STEALTH` | `j20_stealth` | `C` | J-20 主动隐身 |
| `RADAR_BAND` | `j20_radar_band` | `M` | J-20 雷达频段 |
| `SWEEP_IN` | `f14_sweep_in` | `]` | F-14 收翼 |
| `SWEEP_OUT` | `f14_sweep_out` | `[` | F-14 展翼 |
| `GUN` | `aircraft_gun` | `F` | F-14 机炮（按住连射） |
| `FREE_LOOK` | `aircraft_free_look` | `左 Alt` | J-20 / F-14 自由视角：按住 360° 环视，松开快速回中（只影响视角，不改航向） |
| `SEAT_SWITCH` | `vehicle_seat_switch` | `Tab` | F-14 换座（驾驶位 ↔ RIO）。滚轮已让位给武器切换 |

### 1.2 公开方法

| 方法 | 说明 |
| --- | --- |
| `labelKey()` | 返回完整翻译键 |
| `vanillaSource(Options)` | 原版 KeyMapping 来源；专属动作为 `null` |
| `defaultKey()` | 硬编码默认键；跟随原版的动作返回 `null` |

`VehicleKey.COUNT` = 动作总数，本地键表按 `ordinal()` 建立定长数组。

## 2. `VehicleInputMode`（模态核心）

路径：`src/client/java/chinese/steel/com/client/input/VehicleInputMode.java`

### 2.1 生命周期 / 模态

| 方法 | 说明 |
| --- | --- |
| `init()` | 读取配置、注册「打开按键面板」的原版 KeyMapping（默认 F9）、建立索引。由 `IcbmClient.init()` 调用 |
| `consumeOpenRequest()` | 面板打开请求；`IcbmClient.startTick` 每 tick 消费 |
| `isActive()` | 当前是否处于载具模态（骑乘本模组载具 + `mc.screen == null`）；每次调用会推进状态机 |
| `syncVanillaShiftDismount(Minecraft)` | 为没有 `ACT_DISMOUNT` 通道的座位把 `DISMOUNT` 镜像到原版 `keyShift`；`IcbmClient.startTick` 每 tick 调用 |

### 2.2 查询

| 方法 | 说明 |
| --- | --- |
| `isDown(VehicleKey)` | 按住状态；模态关闭时恒为 `false` |
| `consumeClick(VehicleKey)` | 按下沿；模态关闭时恒为 `false`，且不会积压 |
| `binding(VehicleKey)` | 当前生效键（面板覆盖 > 原版绑定 > 默认键） |
| `isOverridden(VehicleKey)` | 玩家是否在面板里覆盖过这一项 |

### 2.3 改键 / 配置

| 方法 | 说明 |
| --- | --- |
| `setBinding(VehicleKey, InputConstants.Key)` | 写入覆盖并立即保存 |
| `clearBinding(VehicleKey)` | 清除单项覆盖 |
| `resetAll()` | 清空全部覆盖 |
| `onRawKey(int key, int scanCode, int action)` | **仅供 KeyboardHandlerMixin 调用**；返回 `true` 表示已消费 |
| `onRawMouse(int button, int action)` | **仅供 MouseHandlerMixin 调用**；模态内恒返回 `true` |

## 3. 独立按键面板

路径：`src/client/java/chinese/steel/com/client/gui/VehicleKeysScreen.java`

| 行为 | 实现 |
| --- | --- |
| 打开 | 原版 KeyMapping `key.chinas-heavy-duty-steel-vehicles.vehicle_keys`，默认 `F9` |
| 列表 | 自动遍历 `VehicleKey.values()`，新增动作无需改 UI |
| 布局 | 宽度 ≥ 420 用 3 列，否则 2 列；`ROW_HEIGHT = 20`；超出可视区滚动 |
| 绑定 | 点击条目后按任意键（键盘或鼠标） |
| 清除单项 | 右键条目，或监听时 Delete / Backspace |
| 取消监听 | ESC |
| 全部重置 | 底部按钮 `reset_all` |
| 覆盖提示 | 被覆盖的动作名显示为青色 |

## 4. 下机通道

`VehicleInputMode` 内部：

```java
private static boolean hasOwnDismount(Entity vehicle, LocalPlayer player)
```

- `TelLauncherEntity` / `AbstractAircraftEntity` 且 `getControllingPassenger() == player` → 有自己的 `ACT_DISMOUNT`，不转发 Shift；
- 其他座位（J-20 / F-14 / Type1130 / AH-64 武器官位）→ 把 `DISMOUNT` 镜像到原版 `options.keyShift`，由原版输入包完成下机。

## 5. 配置文件

路径：`<游戏目录>/config/chinas-heavy-duty-steel-vehicles-keys.json`

```json
{
  "version": 1,
  "bindings": {
    "ERECT": "key.keyboard.v",
    "FLARE": "key.mouse.middle",
    "RADAR_BAND": "key.keyboard.k"
  }
}
```

- key 是 `VehicleKey.name()`；
- value 是 `InputConstants.Key.getName()`；
- 只存覆盖项；文件删除即恢复全部默认；
- 写入失败只在日志里 `warn`，不影响游戏。

## 6. 钩子注册位置

`src/client/resources/chinas-heavy-duty-steel-vehicles.client.mixins.json`：

```json
"client": [
  "CameraMixin",
  "GameRendererMixin",
  "KeyboardHandlerMixin",
  "MouseHandlerMixin",
  "PlayerRendererMixin"
]
```

- `KeyboardHandlerMixin` → `KeyboardHandler.keyPress` HEAD
- `MouseHandlerMixin` → `MouseHandler.onPress` HEAD、`onScroll` HEAD（与 B-2 弹舱轮 / AH-64 换座合并）

## 7. 只读访问放宽

`src/main/resources/chinas-heavy-duty-steel-vehicles.accesswidener`：

```text
accessible field net/minecraft/client/KeyMapping key Lcom/mojang/blaze3d/platform/InputConstants$Key;
```

只用于读取原版当前绑定（1.20.1 的 `KeyMapping` 没有公开 getter）。**禁止用它 setKey 改原版或其他模组的绑定。**
