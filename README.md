# Aurelian War

> Minecraft **1.20.1 / Fabric** 现代战争载具模组 —— 可驾驶战斗机、武直、隐身轰炸机，以及洲际导弹与近防炮系统。

[![Minecraft](https://img.shields.io/badge/Minecraft-1.20.1-informational)](https://www.minecraft.net/)
[![Loader](https://img.shields.io/badge/Loader-Fabric-blue)](https://fabricmc.net/)
[![Status](https://img.shields.io/badge/Status-Alpha%20%2F%20WIP-orange)](#-开发与测试阶段说明)
[![License](https://img.shields.io/badge/License-GPL--3.0%20%2B%20LGPL--3.0-green)](#-协议)

---

## ⚠️ 开发与测试阶段说明

**本模组目前处于 Alpha（开发与测试）阶段，请勿用于正式存档或公开服务器长期运营。**

- 版本号会随开发推进变化，**不保证存档兼容**（实体、NBT、同步槽可能调整）
- 部分功能仍在迭代：飞行手感、AI 人机、武器平衡、HUD 与特效都可能大幅变动
- 已知存在未完成项与偶发问题，欢迎在 [Issues](https://github.com/Celeste946/Aurelian-War/issues) 反馈
- 更新前请自行备份世界存档

---

## ✨ 内容概览

| 分类 | 内容 |
|---|---|
| **战斗机** | J-20、F-14（可变后掠翼）、F-22 —— 完整气动模型、隐身、雷达、弹舱挂载、热诱弹 |
| **旋翼 / 轰炸** | AH-64 武装直升机（机炮 + 制导火箭）、B-2 隐身轰炸机（常规航弹 / 核航弹） |
| **地面载具** | M1A2 主战坦克（悬挂多体物理）、TEL 8×8 机动发射车、Type-1130 近防炮 |
| **战略武器** | 三级洲际弹道导弹（ICBM）、核爆与冲击波特效、地形破坏开关 |
| **人机系统** | `/icbm bot <机型>` 生成 AI 驾驶战机；PVP 主动索敌、BVR→近距交战、热诱弹规避、自动补弹 |
| **驾驶体验** | 第一/第三人称座舱、机动动作（横滚/筋斗/殷麦曼/盘旋）、加力尾焰、翼尖涡流、HUD（雷达/ RWR / 弹道准星） |

### 常用命令

```mcfunction
/icbm bot <j20|f14|f22|b2|ah64>      # 生成一架 AI 驾驶的飞机
/icbm pvp on|off                     # 人机 PVP 总开关（默认关）
/icbm terrain on|off                 # 导弹/炸弹地形破坏开关
/icbm radar                          # 打印雷达探测标定表
/j20 maneuver <动作>                 # 机动动作（未驾驶战机时对全部人机下发）
```

---

## 📦 环境要求

| 依赖 | 版本 |
|---|---|
| Minecraft | 1.20.1 |
| Fabric Loader | ≥ 0.16.1 |
| Fabric API | 0.92.x+1.20.1 |
| GeckoLib | ≥ 4.4.9 |
| Java | ≥ 17 |

## 🚀 安装

1. 安装 Fabric Loader 与 Fabric API
2. 将 `Aurelian War2.1.jar` 与 **GeckoLib** 放入 `mods/` 目录
3. 启动游戏（客户端与服务端都需安装）

## 🔧 从源码构建

```bash
# 需要 JDK 25（Gradle 构建期）与 JDK 17+（运行时）
./gradlew build --offline
# 产物：build/libs/Aurelian War2.1.jar
```

> `libs/` 内是离线构建所需的本地 Maven 仓库（含 GeckoLib），**请勿删除**。

## 🧪 开发者工具

`tools/` 下为数值验证与素材烘焙脚本：飞行包线仿真、导弹弹道、人机控制栈离线门禁（`BotFlightStackHarness`）、模型/贴图/音效生成等。改动物理或 AI 前建议先跑对应离线验证。

---

## 📄 协议

本项目采用 **GPL-3.0 与 LGPL-3.0 双重授权**：

| 范围 | 协议 | 文件 |
|---|---|---|
| 模组整体（全部源码、资源、工具脚本） | **GPL-3.0** | [`LICENSE`](LICENSE) |
| 可被其他模组复用的纯逻辑组件 | **LGPL-3.0**（附加授权） | [`LICENSE-LGPL`](LICENSE-LGPL) |

**LGPL-3.0 附加授权范围**（下列文件除 GPL-3.0 外，也可单独按 LGPL-3.0 使用）：

```
src/main/java/chinese/steel/com/entity/ai/flight/**      # 人机飞行控制栈（纯逻辑，无世界依赖）
src/main/java/chinese/steel/com/entity/FlightBody.java
src/main/java/chinese/steel/com/entity/FlightInput.java
```

> 简言之：**整体遵循 GPL-3.0（分发衍生作品需开源）**；希望链接复用上述控制/接口层到自己项目的，可按 **LGPL-3.0** 使用，无需开源整个项目。

---

## ⚖️ 声明

- 本项目为**非商业同人作品**，与任何政府、军队、防务企业或游戏厂商**无关联**，未获其授权或背书
- 模型、涂装、名称仅用于游戏娱乐表现，不代表真实装备性能
- 请遵守所在地区法律法规与 Minecraft EULA

## 🙏 致谢

- [Fabric](https://fabricmc.net/) / [GeckoLib](https://github.com/bernie-g/geckolib)
- 飞行模型与控制手感参考了 *Superb Warfare*、*永无止境* 等社区模组的公开设计思路（代码为独立实现）
