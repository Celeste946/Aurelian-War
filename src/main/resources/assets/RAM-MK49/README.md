# RAM Mk 49 发射装置 — Minecraft 资产包

源模型是 7812 三角面的网格体（Blockbench free 格式）。**Minecraft 原生 JSON 模型只支持轴对齐立方体，且不支持骨骼动画**，因此本目录是同一设计的「方盒化」MC 版本：208 个 cube，保持 21 管布局、俯仰 18°、尺寸比例一致，细节（管口、格栅、面板线）由 1024 贴图承担。

## 文件

| 文件 | 用途 |
|---|---|
| `ram_mk49.geo.json` | Bedrock 几何体（24 骨骼 / 208 cube），GeckoLib / 基岩版可直接加载 |
| `ram_mk49.animation.json` | 两段动画：`animation.ram_mk49.traverse`、`animation.ram_mk49.fire` |
| `ram_mk49_block.json` | **Java 版**方块/物品模型（82 元素，无骨骼无动画，俯仰已烘焙） |
| `ram_mk49.png` | 1024×1024 贴图（全部 UV 共用这一张） |
| `RAM_Mk49_Launcher.bbmodel` | 原始 Blockbench 工程（网格版，含 PBR 贴图与大动画） |

## 比例

1 单位 = 1 MC 像素 = 1/16 方块。

- 底座 26×26 px ≈ 1.6×1.6 方块
- 箱体 10×10.5×30 px，最高点 y≈18 px
- 整机高约 1.1 方块（不含抬起的前端）

如需放大，整体缩放 `geo.json` 的 `origin/size/pivot` 与 `animation.json` 的 `position` 即可（两者必须同倍率）。

## GeckoLib / 基岩版用法

1. `ram_mk49.geo.json` 放到 `assets/<modid>/geo/`，贴图放 `textures/`。
2. `ram_mk49.animation.json` 放到 `assets/<modid>/animations/`。
3. 骨骼名：`base` → `Traverse` → `Elevation` → `Bay_00 … Bay_20`。
4. 动画名：`animation.ram_mk49.traverse`（6 s 循环，Y 轴 −55°↔+55°）、`animation.ram_mk49.fire`（7.6 s 单次，21 管按行列顺序间隔 0.30 s 依次出管，弹体 Z 位移 0→1→4→13→30→48）。

## Java 版方块模型用法

- `ram_mk49_block.json` → `assets/<modid>/models/block/ram_mk49.json`
- `ram_mk49.png` → `assets/<modid>/textures/block/ram_mk49.png`
- 模型原点在方块角上（0,0,0），整机以 x=0 居中、向两侧各 13 px（会超出 1 个方块，属正常）。
- Java 模型**不能**带骨骼动画；要动画必须走 GeckoLib 那条路。

## 已知差异

- 管口是方形暗格（原版为圆管）：MC 的 cube 无法表达圆孔。
- 尾焰是 1 个橙色 cube，静止时会从箱体尾部露出约 0.85 px（箱体 30 深、弹长 27.9）。若不可接受，把 `ram_mk49.geo.json` 里 `Bay_*` 的第 6 个 cube（origin z ≈ −15.85）删掉即可。
- 网格版（.bbmodel）的 MER/法线 PBR 通道在本包中不参与渲染，MC 只吃 Albedo。
