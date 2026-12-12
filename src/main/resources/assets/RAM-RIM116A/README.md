# RIM-116A RAM 导弹 — Minecraft 资产包

源模型是 Blockbench 里的网格体（lathe 弹体 + 翼型翼面，684 三角面）。**Minecraft 原生 JSON 只支持轴对齐 cube，也不支持骨骼动画**，所以这里是同一设计的方盒化版本：12 个 cube。

弹体被拆成 **尾段 / 黄色色环 / 前段** 三个 cube —— 方块模型无法在单个 cube 上画出环形色带，拆段是唯一做法。

## 文件

| 文件 | 用途 |
|---|---|
| `ram_missile.geo.json` | Bedrock 几何体（`root` → `Spin` 两骨，12 cube） |
| `ram_missile.animation.json` | `animation.ram_missile.roll`：1.6 s 循环，`Spin` 绕 Z 自旋 360°（滚动弹体特性） |
| `ram_missile.json` | **Java 版**物品模型（12 元素，无骨骼无动画） |
| `ram_missile.png` | 256×256 贴图 |

## 比例

1 单位 = 1 MC 像素 = 1/16 方块。

- 全长 27.9 px ≈ **1.74 方块**
- 弹径 1.4 px，尾翼翼展约 4.4 px
- 与 `../RAM-MK49` 的发射装置**同一比例**（其管口内径 1.56 px），可直接塞进管里使用

## 用法

**GeckoLib / 基岩版**
- `ram_missile.geo.json` → `assets/<modid>/geo/`
- `ram_missile.animation.json` → `assets/<modid>/animations/`
- 骨骼：`root` → `Spin`；播放 `animation.ram_missile.roll` 即得滚动弹体自旋

**Java 物品模型**
- `ram_missile.json` → `assets/<modid>/models/item/ram_missile.json`
- `ram_missile.png` → `assets/<modid>/textures/item/ram_missile.png`
- 模型轴向：弹头朝 +Z（南），与 vanilla 物品模型一致

## 已知差异

- 圆形弹体→方形截面，圆形色环→三段拼接的方环：cube 模型的必然结果。
- 翼面按实物比例只有约 1.5 px 长，太小，已夸张到 2.6 px 才看得出。
- 原网格版的 2K PBR（MER / 法线）不参与本包，MC 只采样 Albedo。
