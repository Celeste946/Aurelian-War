# 载具输入模态架构

本目录说明本模组「载具操作键」的输入架构，供后续维护者 / AI 在**新增快捷键**前先理解设计约束，避免退回全局 `KeyMapping` 轮询或改坏其他模组的绑定。

## 文档索引

| 文件 | 内容 | 什么时候读 |
| --- | --- | --- |
| [00-设计原文.md](00-设计原文.md) | 引入本架构时的原始需求描述 | 追溯设计意图 |
| [01-架构说明.md](01-架构说明.md) | 模态上下文、事件钩子、状态机、放行/屏蔽策略、绑定解析 | 先读这一篇，理解整体思路 |
| [02-新增快捷键指南.md](02-新增快捷键指南.md) | 从零添加一个载具键的完整步骤、代码模板、自检清单 | **要加键时直接照做** |
| [03-API参考.md](03-API参考.md) | `VehicleKey` / `VehicleInputMode` / 面板 / 配置文件速查 | 查方法名、默认键、配置格式 |
| [04-注意事项与排查.md](04-注意事项与排查.md) | 屏位、Shift 下机、重键、点击积压等坑 | 行为异常 / 改完不生效时 |

## 30 秒速览

- **普通模式**：只用原版 `KeyMapping`，不额外拦截。
- **载具模态**：坐在本模组载具上且没有打开界面时，`KeyboardHandler.keyPress` / `MouseHandler.onPress` 在 HEAD 处先于原版 `KeyMapping.set/click` 拦截。
  - 载具键表里的键 → 只喂给 `VehicleInputMode` 的本地表；
  - 不在表里的键 → 默认吞掉（保留聊天、指令、ESC、F1/F2/F3/F11、全屏/截图、第三人称等少数放行键）；
  - 其他模组的 KeyBinding 回调不再触发，但它们的绑定配置原样不动。
- **退出载具 / 打开界面**：模态关闭，原始输入不再拦截，所有按键恢复原样。
- **载具键不进全局 KeyMapping**：独立面板（默认 F9）里改键，允许与其他模组重键，只在模态内生效。

## 关键文件

| 角色 | 文件 |
| --- | --- |
| 动作清单 | `src/client/java/chinese/steel/com/client/input/VehicleKey.java` |
| 模态核心 / 本地键表 / 配置 | `src/client/java/chinese/steel/com/client/input/VehicleInputMode.java` |
| 独立按键面板 | `src/client/java/chinese/steel/com/client/gui/VehicleKeysScreen.java` |
| 键盘原始事件钩子 | `src/client/java/chinese/steel/com/client/mixin/KeyboardHandlerMixin.java` |
| 鼠标原始事件钩子 | `src/client/java/chinese/steel/com/client/mixin/MouseHandlerMixin.java` |
| 消费端（载具输入） | `IcbmClient.java` / `J20ControlHandler.java` / `F14ControlHandler.java` / `seek/MissileSeek.java` |
| 动作文案 | `src/main/resources/assets/chinas-heavy-duty-steel-vehicles/lang/zh_cn.json`、`en_us.json` |
| Mixin 注册 | `src/client/resources/chinas-heavy-duty-steel-vehicles.client.mixins.json` |
| 只读访问 `KeyMapping.key` | `src/main/resources/chinas-heavy-duty-steel-vehicles.accesswidener` |

## 一句话原则

> **载具键只存在于本地键表；模态内由原始事件驱动；模态外零影响；永不修改别人的 KeyMapping。**
