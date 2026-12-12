#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""bake_aircraft.py —— AH-64 武装直升机 / B-2 隐身轰炸机 glTF → 运行时网格。

与 `bake_gltf_assets.py` 完全同一套运行时约定（客户端 IcbmMesh 直接消费）：

    空间   Y 向上 / 机头 −Z / 单位 = 方块
    格式   {"texW","texH","parts":[{"name","pivot":[x,y,z],"tris":n,"data":[...]}]}
    顶点   每顶点 8 float：x y z u v nx ny nz；每三角形 3 顶点（绘制时补成 quad）

与 sapsan 的差别只有两点，都是为了「可动部件」：

1. **按 Blockbench 命名节点拆部件**：AH-64 的 `propeller`（主旋翼）、`bone8`（尾桨）、
   `bone2`（机鼻 30mm 机炮），B-2 的 `octagon`（16 个轮组 = 起落架）。其余三角形
   一律归 `body`。
2. **枢轴取节点世界平移**，不是手写常量。Blockbench 导出的节点原点就是美术摆的
   旋转轴；用包围盒中心反推会偏（尾桨在垂直安定面侧、机炮在机鼻下方），
   偏一点点在游戏里就是「部件边转边位移」。
   `gear` 这种同名节点有 16 个、无法用单一节点定位的部件退回包围盒中心（只做平移）。

定标：整机按 `span`（AH-64 = 旋翼直径 / B-2 = 翼展）缩放到目标方块数，
原点取 `frame_parts` 的水平包围盒中心 + 全模型最低点 y=0（轮子/起落架贴地）。

用法：
    python tools/bake_aircraft.py            # 烘焙并在控制台打印实测尺寸
    python tools/bake_aircraft.py --preview  # 额外输出 tools/preview/*.png
"""

import argparse
import importlib.util
import json
import math
import os
import struct
import sys
import zlib

from artifact_paths import artifact_dir, artifact_path  # noqa: E402  (同目录)

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)

_spec = importlib.util.spec_from_file_location(
    "bake_gltf_assets", os.path.join(HERE, "bake_gltf_assets.py"))
base = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(base)

ASSETS = os.path.join(ROOT, "src/main/resources/assets")
MOD = os.path.join(ASSETS, "chinas-heavy-duty-steel-vehicles")
ENTITY = os.path.join(MOD, "entity")
TEX = os.path.join(MOD, "textures/entity")
ITEM_TEX = os.path.join(MOD, "textures/item")
# 预览图落 artifacts/previews/<域>/，域由机型 id 决定；未登记的 id 归 legacy
PREVIEW_SUBDIRS = {"ah64": "ah64", "b2": "b2", "f14": "f14", "j20": "j20",
                   "gbu57": "weapons", "nukebomb": "weapons", "aim9": "weapons",
                   "aim120": "weapons"}


def preview_path(model_id, filename):
    return artifact_path("previews", filename,
                         subdir=PREVIEW_SUBDIRS.get(model_id, "legacy"))

# ---------------------------------------------------------------- 机型定义

SPECS = [
    {
        "id": "ah64",
        "name": "AH-64 Apache",
        "src": "AH-64/AH-64.gltf",
        # 目标旋翼直径（方块）：TEL 车长 10.4，直升机 11 格旋翼在同类载具里比例合适
        "span": 11.0,
        "span_part": "rotor",
        # 原点用机身包围盒定（旋翼有一段桨叶前伸到 z=-10.95，会带偏中心）
        "frame_parts": ("body",),
        # 部件名 -> glTF 节点名（出现在根到叶子的路径里即命中）
        "parts": {
            "rotor": ("propeller",),
            "tailRotor": ("bone8",),
            "gun": ("bone2",),
        },
        # 各自转部件的局部自转轴：主旋翼绕桨毂竖轴（局部 +Y），
        # 尾桨盘面在 YZ 平面、轴是横向（局部 +X），机炮绕竖轴偏航。
        # 注意整机在源模型里被烘焙了约 5° 抬头，主旋翼轴因此不是网格 Y 轴。
        "spin_axis": {"rotor": (0.0, 1.0, 0.0), "tailRotor": (1.0, 0.0, 0.0),
                      "gun": (0.0, 1.0, 0.0)},
    },
    {
        "id": "b2",
        "name": "B-2 Spirit",
        "src": "b-2/b-2.gltf",
        # 目标翼展（方块）：22 格 —— 明显比 TEL/直升机大一号，又不会宽到无法起降
        "span": 22.0,
        "span_part": "body",
        "frame_parts": ("body",),
        "parts": {
            "gear": ("octagon",),
        },
        # octagon 有 16 个同名节点（四个轮组），取首个节点会偏到某个轮子上，
        # 起落架只做整体上下平移，用包围盒中心即可。
        "bbox_pivot": ("gear",),
    },
    {
        "id": "f14",
        "name": "F-14 Tomcat",
        "src": "f-14/f-14.gltf",
        # 目标翼展（方块）= 展开位（模型静态 20° 后掠）。
        # 定标取 14.0：整机长度随比例 20.7×(14.0/21.0) = 13.8 格，与 J-20 的
        # 13.67 格几乎相同 —— 两者同为重型制空战斗机，真实长度 19.1 vs 20.4 m
        # 本就同量级；翼展反而大 47%（19.55 vs 13.0 m），因为 F-14 是可变后掠，
        # 展开位必须容纳 20° 的宽翼。
        "span": 14.0,
        # ⚠️ 不能用 "body"：可变后掠翼被拆成独立部件后，body 的 x 只剩 ±3.47
        # （翼套），拿它定标会把整机放大 3 倍。翼展必须取左右机翼的并集。
        "span_part": ("wingL", "wingR"),
        # 原点用机身包围盒定（机翼后掠时会向后扫出 z 范围，会带偏中心）
        "frame_parts": ("body",),
        # 部件名 -> glTF 节点名。**顺序即优先级**：LFlap 的节点路径是
        # root/Lwing/LFlap4/LFlap，同时含 "Lwing" —— flap 必须先于 wing 匹配，
        # 否则整片襟翼会被吞进机翼组（后掠时襟翼跟着转但不再单独偏转）。
        "parts": {
            # 可变后掠外翼段（绕翼根竖直铰链 20°→68°）
            "flapL": ("LFlap",),
            "flapR": ("RFlap",),
            "wingL": ("Lwing",),
            "wingR": ("Rwing",),
            # 双垂尾方向舵（外倾，绕根部竖直铰链左右摆动）
            "rudderL": ("VBLFlap",),
            "rudderR": ("VBRFlap",),
            # 全动平尾（stabilator，整片绕展向轴俯仰）
            "stabL": ("BLFlap",),
            "stabR": ("BRFlap",),
            # 起落架：前起（向前收）+ 左右主起（向内收）
            "gearF": ("FGear",),
            "gearL": ("LGear",),
            "gearR": ("Rgear",),
            # 舱门：前起双开板 + 主起四块（外板 3/4，内板 2 归 body）
            "doorF": ("FLGearHatch", "FRGearHatch"),
            "doorL": ("LGearHatch3", "LGearHatch4"),
            "doorR": ("RGearHatch3", "RGearHatch4"),
            # 座舱盖 / 风挡：bone13 是**唯一**带玻璃的节点（浅青 #c0e0e0 + 蓝灰 #608080
            # 玻璃面，中性灰 #404040 框架）。
            # ⛔ 不能拆 cokpit：那是**座椅**（棕色 #604040，96 tris），2026-11-07 初版
            #    拆错节点 —— 座椅被当成玻璃做单 texel 半透明，真正的座舱盖留在 body
            #    走 cutout，其 79% 的 UV 落在透明 padding 上被 alpha test 抠成碎片。
            "canopy": ("bone13",),
            # 座椅（cokpit 节点，棕色 #604040，96 tris）必须单独成部件：
            # 它和座舱内衬同属 body 时，region_grade 的“座舱盒内三角形压暗”
            # 会把头枕/靠背的棕色贴图一起刷成深灰，出现“棕色只填一半”的阶梯边界。
            # 放在 canopy 之后：bone13 路径同时含 cokpit，必须先匹配 canopy。
            "seat": ("cokpit",),
        },
        # 座舱盖玻璃：**拆成两个部件**，玻璃单独开一块 512² 的专用 UV 区。
        # 判据 b−r ≥ 16：#608080 / #c0e0e0 的 b−r = 32，框架 #404040 / #a0a0a0 = 0。
        # ⛔ 不要再退回 `glass_uv_alpha`（保留原 UV、只降 alpha）—— 见
        #    `_split_canopy_glass` 的类注释：整块舱盖只有 540 texel、玻璃岛被不透明
        #    texel 包围（mipmap 混色成脏灰罩子）、且玻璃与框架同一趟半透明绘制。
        "glass_split": {
            "part": "canopy",
            "glass_part": "canopyGlass",
            "blue_bias": 16,
            # 贴图内为玻璃专辟的正方形（x, y, 边长）：实测 (1088,0)+512² 全空。
            "region": (1088, 0, 512),
            "inset": 0.035,
            # 结构判据（2026-11-13）：bone13 的 48 个 cube 子节点里，**零厚度平面片**
            # 是玻璃窗；带厚度的是框架梁。源贴图里这些玻璃片的 UV 落在透明区
            # （作者没给它们画纹理），只靠 b−r 颜色判据会把它们全划进框架 →
            # 实机表现是「舱盖侧面/风挡出现几块不透明纯灰板」。
            "planar_node": "bone13",
            # 源模型实测：9 片玻璃的 PCA 厚度 0.00003~0.0037，最薄的框架梁 0.031，
            # 取 0.01 留足两侧余量。
            "planar_eps": 0.01,
            # 前风挡 22~27 号面板带厚度（0.06~0.14），但 UV 同样落在透明区：
            # 它们是风挡玻璃而不是框架梁。按源坐标 z 阈值整体归入玻璃
            # （机头 −Z；同区域的框架梁只存在于后方 z > −3.3）。
            "front_glass_z": -4.4,
            # 冠部/侧上方的 9 片厚板（2/3/5/6/15/16/17/19/20）在参考图里属于
            # 透明舱盖面，不是框架；它们同样没有绘制 UV。归入玻璃后座舱侧上方
            # 不再出现一条不透明灰带，只剩细导轨与尾部整流罩。
            #
            # ⛔ 后舱盖拱（z −2.44..−1.64）必须一并列出（28/29/30/32/33；31/34 是
            #    零厚度平面片，已被 planar 判据收走）：它与中段拱（1~6/14）是同一
            #    套「带厚度的玻璃板」，源贴图同样没给它们画 UV。只靠 b−r 颜色判据
            #    会把这些三角划进框架 —— 实机表现是**机舱玻璃后半部分出现不透明
            #    机体灰补丁与细碎灰条**，而且左右不对称（29 号整片 10 个三角全是
            #    框架，镜像的 33 号只有 1 个）。
            "extra_glass_panels": [2, 3, 5, 6, 15, 16, 17, 19, 20, 28, 29, 30, 32, 33],
            # 拆分后剩下的少量框架三角（风挡边框等）没有绘制 UV，回填会得到深灰噪点。
            # 统一映射到玻璃图区边距里的一小块机体灰，观感与机身一致。
            "frame_flat": {"rect": (1090, 2, 12), "rgba": (158, 164, 164, 255)},
            # 贴图只提供「中性玻璃底色」：**透过率与反光由渲染端的逐顶点菲涅尔决定**
            # （F14Renderer.drawCanopyGlass），所以这里给的是接近白的高 alpha ——
            # 顶点 alpha 只能把贴图 alpha 往下压，不能往上加，必须留足上限。
            "rgba": (236, 244, 251, 240),
            "sheen_rgba": (248, 251, 255, 248),   # 烘死的反光只留很淡一层
            "sheen_strength": 0.25,
            "rim_rgba": (255, 255, 255, 255),     # 铆边（框架边缘那条亮线）
        },
        # 座舱内衬压暗（2026-11-08 第十一轮）：玻璃改成真玻璃后，内衬的低模 + 回填 padding
        # 噪点会直接暴露在视线里。盒只圈座舱开口内部（|x| ≤ 0.36 ≈ 舱盖宽度），不含蒙皮。
        "region_grade": [
            {"box": (-0.36, 1.15, -5.05, 0.36, 2.35, -1.25), "gamma": 1.35, "mul": 0.55,
             # ⛔ 必须给 flat：内衬 UV 落在 fill_transparent 的回填 padding 上，回填是
             #    多源最近邻 ⇒ 贴图本身是随机拼色，透过玻璃看就是**灰色马赛克**。
             #    压暗只降对比度，刷纯色才能真正抹掉花纹（2026-11-08 实机反馈）。
             "flat": (44, 46, 48)},
        ],
    # 轮胎颜色：**不做 part_grade 提亮**。
    # 源模型轮胎就是 #2b2c2c（近黑），2026-11-07 为解决暗处「纯黑看不清结构」
    # 加过 gamma 0.58，结果白天整个轮子被提成 #5b 灰 —— 2026-11-14 用户反馈
    # 「轮子烘培出来不是黑色」。恢复源色：白天是轮胎黑、轮毂仍是 #5f/#a1 金属灰，
    # 两者有对比；暗处结构靠轮毂高光区分，不再整轮提亮。
    # part_dilate 仍保留：把轮胎色向 UV 岛外扩 3px，避免 mipmap 混入 padding 的机体灰。
    "part_dilate": {"gearF": 3, "gearL": 3, "gearR": 3},
        # 机翼/方向舵绕竖直 Y；襟翼与全动平尾绕展向 X；主起落架绕纵向 Z 内收。
        "spin_axis": {
            "wingL": (0.0, 1.0, 0.0), "wingR": (0.0, 1.0, 0.0),
            "flapL": (1.0, 0.0, 0.0), "flapR": (1.0, 0.0, 0.0),
            "rudderL": (0.0, 1.0, 0.0), "rudderR": (0.0, 1.0, 0.0),
            "stabL": (1.0, 0.0, 0.0), "stabR": (1.0, 0.0, 0.0),
            "gearF": (1.0, 0.0, 0.0),
            "gearL": (0.0, 0.0, 1.0), "gearR": (0.0, 0.0, 1.0),
            "doorF": (0.0, 0.0, 1.0),
            # 主起舱门：绕机身纵向 Z 轴上下开合（与 doorF 同一套语义）
            "doorL": (0.0, 0.0, 1.0), "doorR": (0.0, 0.0, 1.0),
        },
        "pivot_mode": {
            "wingL": "hinge_y_root", "wingR": "hinge_y_root",
            "flapL": "hinge_x", "flapR": "hinge_x",
            "rudderL": "hinge_y", "rudderR": "hinge_y",
            "stabL": "hinge_x", "stabR": "hinge_x",
            "gearF": "top", "gearL": "top", "gearR": "top",
            "doorF": "top_z", "doorL": "top_z", "doorR": "top_z",
        },
        # 铰链弦向位置（占翼根局部弦长的比例，从前缘算）：
        #   机翼 30% —— 真实 F-14 转轴在翼根约 30% 弦长；取 20% 会让后掠 68°
        #   时翼展收缩到 0.505 倍（真实 0.596），机翼会「缩得太狠」；
        #   方向舵 5% —— 铰链在舵面前缘，取 20% 会让舵面绕自身内部转、边缘外露。
        "hinge_y_frac": {"wingL": 0.30, "wingR": 0.30,
                         "rudderL": 0.05, "rudderR": 0.05},
        # 贴图 92.9% 是全透明 padding（2048²，有效像素仅 7%），
        # 不开回填则 cutout 会把大量三角形抠成洞（J-20 白模复盘同一根因）。
        # ⚠️ 座舱盖不再走 glass_part（UV 塌缩成单 texel）—— 那会把整块舱盖
        #    变成均匀色板。改用上面的 glass_uv_alpha：保留原 UV，只降玻璃 texel 的 alpha。
        "fill_transparent": True,
    },
    {
        "id": "j20",
        "name": "J-20 Mighty Dragon",
        "src": "j-20/j-20.gltf",
        # 目标翼展（方块）：9.5 格 —— 机身长度随比例 ~13.7 格，
        # 介于 AH-64（11 旋翼）与 B-2（22 翼展）之间，符合战斗机体量。
        "span": 9.5,
        "span_part": "body",
        "frame_parts": ("body",),
        # 部件名 -> glTF 节点名（Blockbench 导出，每个 cube 一个节点）：
        #   flapLB / flapRB   鸭翼（座舱后 x±1.6..3.6, z−5.2..−2.7）
        #   flapLV / flapRV   垂尾方向舵（外倾双垂尾，y 高达 4.67）
        #   gearF / gearL / gearR  前起落架 + 左右主起落架（轮组触地 y=0）
        #   undercarriage*    起落架舱/支柱细节（不触地，保持随机身）
        #   nozulL / nozulR   外翼后缘动静部件（几何上不在机尾，按静件处理）
        #   flapL / flapR     内侧襟副翼（本轮不做动画，归 body）
        "parts": {
            "canardL": ("flapLB",),
            "canardR": ("flapRB",),
            "rudderL": ("flapLV",),
            "rudderR": ("flapRV",),
            "gearF": ("gearF",),
            "gearL": ("gearL",),
            "gearR": ("gearR",),
            # 起落架舱门：undercarriageF = 前起舱门（悬挂板，收起时绕顶部铰链
            # 关闭贴合腹下）；1L/2L/1R/2R = 主起舱结构（收起 >85% 跳绘，
            # 竖直空间不足不能上提——局部顶皮肤仅 1.57~1.72）
            "doorF": ("undercarriageF",),
            "doorL": ("undercarriage1L", "undercarriage2L"),
            "doorR": ("undercarriage1R", "undercarriage2R"),
            # 座舱盖（bone21）：源贴图该区是半透明玻璃（平均 alpha≈178），
            # 单独拆件用 entityTranslucentCull 渲染（见 fill_transparent 玻璃遮罩）
            # bone9（34 tris, y2.39-3.00 与主舱盖同层, x 偏右, 源 alpha 均值 80）：
            #   右侧玻璃面板——曾误归 body 导致右舱盖不透明（截图实锤）
            "canopy": ("bone21", "bone9"),
            # 舱盖侧框架（body4=左 / bone7=右，y1.74-2.96 纯座舱区）：
            # 源贴图自带半透明玻璃面（alpha≈178）+ 不透明金属框架（alpha=255），
            # 保留原始 UV 走半透明路径——玻璃混合、框架仍不透明
            "canopyFrame": ("body4", "bone7"),
        },
        # 鸭翼/起落架绕 X 轴（展向）偏转/折叠，垂尾绕 Y 轴（竖直）偏转，
        # 前舱门绕 Z 轴（纵向）摆动关闭。
        # 轴经首个同名节点的世界矩阵映射（Blockbench 导出通常为恒等旋转）。
        "spin_axis": {"canardL": (1.0, 0.0, 0.0), "canardR": (1.0, 0.0, 0.0),
                      "rudderL": (0.0, 1.0, 0.0), "rudderR": (0.0, 1.0, 0.0),
                      "gearF": (1.0, 0.0, 0.0), "gearL": (1.0, 0.0, 0.0),
                      "gearR": (1.0, 0.0, 0.0),
                      "doorF": (0.0, 0.0, 1.0)},
        # 枢轴不能用节点平移（Blockbench 的节点原点是 cube 角点，不是铰链）：
        #   top      起落架：支柱顶部中心 —— 绕 X 轴向前(−Z)折叠 90° 收进机身
        #   hinge_x  鸭翼：翼根 35% 弦长 —— 绕 X 轴偏转（前后缘反向摆动）
        #   hinge_y  垂尾：前缘根部 —— 绕 Y 轴左右摆动
        "pivot_mode": {
            "gearF": "top", "gearL": "top", "gearR": "top",
            "canardL": "hinge_x", "canardR": "hinge_x",
            "rudderL": "hinge_y", "rudderR": "hinge_y",
            "doorF": "top_z",
        },
        # Blockbench 贴图有 40% 全透明 padding，UV 光栅化证实 56 个三角形会
        # 采样到透明区（cutout 渲染会抠洞）—— 烘焙后回填为机体平均色。
        "fill_transparent": True,
        # J-20 源贴图是浅灰/白迷彩，直接铺到实体上在阳光/云层环境里会过曝成
        # “白模”。做一次 gamma+亮度压制，保留高光但把大面积浅灰压到中灰。
        "texture_grade": (1.15, 0.72),
        # 座舱盖不再改 UV / 不再往机体贴图里画玻璃 texel：
        # 源模型 canopy 的 UV 本来就是塌缩的，改 UV 会污染模型/图标等其他
        # 使用 j20.png 的绘制路径。运行时改用 1×1 白色贴图 + 顶点色 tint
        # 单独画一层半透明玻璃（见 J20Renderer），机体贴图保持原样。
        # （2026-10-25 白模复盘：entitySolid 整机纯白，回退 cutout；座舱恢复
        #   单 texel 玻璃方案——glass_part 重新生效，走 elif 单 texel 分支。）
        "glass_part": "canopy",
        "glass_texel": (1014, 6),
        "glass_rgba": (70, 82, 96, 112),
    },
]


# ---------------------------------------------------------------- glTF 遍历

def identity():
    return [[1.0 if i == j else 0.0 for j in range(4)] for i in range(4)]


def node_frames(g):
    """命名节点的世界矩阵（重名取首个），枢轴与自转轴都从它推出来。"""
    out = {}

    def walk(idx, parent):
        n = g["nodes"][idx]
        w = base.mat_mul(parent, base.node_matrix(n))
        name = n.get("name")
        if name and name not in out:
            out[name] = w
        for c in n.get("children", []) or []:
            walk(c, w)

    for r in g["scenes"][g.get("scene", 0)]["nodes"]:
        walk(r, identity())
    return out


def node_positions(g):
    """所有命名节点的世界平移（重名取首个）。"""
    return {k: (m[0][3], m[1][3], m[2][3]) for k, m in node_frames(g).items()}


def group_fn(spec):
    mapping = spec["parts"]
    exclude = spec.get("exclude", {})

    def fn(path):
        for part, names in mapping.items():
            for n in names:
                if n in path:
                    # 排除规则：同一部件名会连带匹配到它的子节点（F-14 的
                    # cokpit → bone13 是机身背部 576 tris，包含进来会把半个
                    # 机背刷成半透明玻璃）。命中排除名即退回 body。
                    for bad in exclude.get(part, ()):
                        if bad in path:
                            return "body"
                    return part
        return "body"

    return fn


def bbox_of(tris):
    xs = [p[0] for tri in tris for p, _, _ in tri]
    ys = [p[1] for tri in tris for p, _, _ in tri]
    zs = [p[2] for tri in tris for p, _, _ in tri]
    if not xs:
        return (0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
    return (min(xs), max(xs), min(ys), max(ys), min(zs), max(zs))


def fmt_bbox(b):
    return (f"x[{b[0]:7.2f},{b[1]:7.2f}] y[{b[2]:6.2f},{b[3]:6.2f}] "
            f"z[{b[4]:7.2f},{b[5]:7.2f}]  {b[1]-b[0]:.2f}×{b[3]-b[2]:.2f}×{b[5]-b[4]:.2f}")


# ---------------------------------------------------------------- 烘焙

def bake(spec, preview=False):
    g, bins = base.load_gltf(os.path.join(ASSETS, spec["src"]))
    g["_bins"] = bins
    groups = base.walk_meshes(g, group_fn(spec))
    if not groups.get("body"):
        raise RuntimeError(f"{spec['id']}: 没有 body 部件，分组失败 {list(groups)}")

    frames = node_frames(g)
    pos = {k: (m[0][3], m[1][3], m[2][3]) for k, m in frames.items()}

    def spin_axis(part):
        """部件自转轴（网格空间，已归一化）。默认 (0,1,0)。"""
        local = spec.get("spin_axis", {}).get(part)
        if local is None:
            return [0.0, 1.0, 0.0]
        for node in spec["parts"].get(part, ()):
            m = frames.get(node)
            if m is None:
                continue
            v = (m[0][0] * local[0] + m[0][1] * local[1] + m[0][2] * local[2],
                 m[1][0] * local[0] + m[1][1] * local[1] + m[1][2] * local[2],
                 m[2][0] * local[0] + m[2][1] * local[1] + m[2][2] * local[2])
            ln = math.sqrt(v[0] ** 2 + v[1] ** 2 + v[2] ** 2) or 1.0
            return [round(v[0] / ln, 5), round(v[1] / ln, 5), round(v[2] / ln, 5)]
        return [0.0, 1.0, 0.0]

    # ---- 定标：包围盒中心 X/Z，最低点 Y=0 ----
    frame = [t for part in spec["frame_parts"] for t in groups.get(part, [])]
    fb = bbox_of(frame)
    cx = (fb[0] + fb[1]) * 0.5
    cz = (fb[4] + fb[5]) * 0.5
    ymin = min(bbox_of(v)[2] for v in groups.values() if v)
    # span_part 支持「多个部件取并集」：F-14 的翼展横跨 wingL+wingR，
    # 单独任一侧都只有半翼展；用 body 定标则只剩翼套（放大 3 倍）。
    span_parts = spec["span_part"]
    if isinstance(span_parts, (tuple, list)):
        span_tris = [t for p in span_parts for t in groups.get(p, [])]
    else:
        span_tris = groups[span_parts]
    sb = bbox_of(span_tris)
    scale = spec["span"] / max(sb[1] - sb[0], 1e-6)

    def tf(p):
        return ((p[0] - cx) * scale, (p[1] - ymin) * scale, (p[2] - cz) * scale)

    # ---- 部件枢轴 ----
    def pivot_for(part, tris):
        if part == "body":
            return [0.0, 0.0, 0.0]
        if part in spec.get("bbox_pivot", ()):
            b = bbox_of(tris)
            return [round((b[0] + b[1]) * 0.5, 4),
                    round((b[2] + b[3]) * 0.5, 4),
                    round((b[4] + b[5]) * 0.5, 4)]
        # 几何铰链模式：从烘焙后顶点包围盒推轴位置（比手写常量可靠，
        # 比节点平移正确 —— Blockbench 节点原点是 cube 角点，不是铰链线）。
        mode = spec.get("pivot_mode", {}).get(part)
        if mode:
            b = bbox_of(tris)
            if mode == "top":
                # 起落架：支柱顶部中心。绕 X 轴折叠时轮组从悬挂位向前收平。
                return [round((b[0] + b[1]) * 0.5, 4),
                        round(b[3], 4),
                        round((b[4] + b[5]) * 0.5, 4)]
            if mode == "hinge_x":
                # 鸭翼：铰链在翼根 35% 弦长处（前缘 = −Z 侧）。
                # 绕 X 轴旋转只取决于 (y, z)，x 取包围盒中心即可。
                return [round((b[0] + b[1]) * 0.5, 4),
                        round((b[2] + b[3]) * 0.5, 4),
                        round(b[4] + 0.35 * (b[5] - b[4]), 4)]
            if mode == "hinge_y_root":
                # 可变后掠翼：铰链在<b>翼根截面</b>的指定弦向比例处。
                #
                # ⛔ 不能用整翼 bbox 的 z 范围：机翼本身是后掠的，整翼 z 范围
                # 含翼尖（F-14 翼根弦 1.64 格、整翼 z 跨度 2.82 格），取 30%
                # 会落到翼根 51% 弦长 —— 后掠时翼根前缘向前扫出过多、露出翼套。
                # 正确做法：先按展向截出翼根 8% 展长的顶点带，用它算局部弦。
                xr = min((b[0], b[1]), key=abs)
                band = 0.08 * (b[1] - b[0])
                root_pts = [p for tri in tris for p, _, _ in tri
                            if abs(abs(p[0]) - abs(xr)) <= band]
                if not root_pts:
                    root_pts = [p for tri in tris for p, _, _ in tri]
                zs = [p[2] for p in root_pts]
                ys = [p[1] for p in root_pts]
                frac = spec.get("hinge_y_frac", {}).get(part, 0.30)
                return [round(xr, 4),
                        round((min(ys) + max(ys)) * 0.5, 4),
                        round(min(zs) + frac * (max(zs) - min(zs)), 4)]
            if mode == "hinge_y":
                # 垂尾方向舵 / 可变后掠翼：根部前缘（靠机身侧 x + 靠机头 z 处）。
                # 绕 Y 轴旋转只取决于 (x, z)，y 取包围盒中心。
                # 弦向比例按部件可调（hinge_y_frac）：机翼转轴在 30% 弦长，
                # 舵面铰链在 5%（前缘）—— 用同一个 20% 会让舵面绕自身内部转。
                frac = spec.get("hinge_y_frac", {}).get(part, 0.20)
                xr = min((b[0], b[1]), key=abs)
                return [round(xr, 4),
                        round((b[2] + b[3]) * 0.5, 4),
                        round(b[4] + frac * (b[5] - b[4]), 4)]
            if mode == "top_z":
                # 前起落架舱门：顶部中心（悬挂板绕纵向 Z 轴铰链摆动，
                # 关闭位贴合腹部蒙皮下沿）。
                return [round((b[0] + b[1]) * 0.5, 4),
                        round(b[3], 4),
                        round((b[4] + b[5]) * 0.5, 4)]
        for node in spec["parts"].get(part, ()):
            if node in pos:
                return [round(v, 4) for v in tf(pos[node])]
        # 无单节点可定位：退回包围盒中心。
        # 注意 tris 已经是最终坐标，不能再套一次 tf()。
        b = bbox_of(tris)
        return [round((b[0] + b[1]) * 0.5, 4),
                round((b[2] + b[3]) * 0.5, 4),
                round((b[4] + b[5]) * 0.5, 4)]

    # ---- 顶点变换 + 退化面剔除（量化后面积） ----
    out_parts = []
    canopy_split_flags = None
    split_part = (spec.get("glass_split") or {}).get("part")
    order = ["body"] + [p for p in spec["parts"] if p != "body"]
    print(f"\n=== {spec['id']} ({spec['name']})  scale={scale:.4f}  "
          f"中心 cx={cx:.3f} cz={cz:.3f} ymin={ymin:.3f}")
    for name in order:
        tris = groups.get(name, [])
        if not tris:
            continue
        flags = planar_panel_flags(g, groups, name, spec) if name == split_part else None
        if flags is not None and len(flags) != len(tris):
            print(f"[texture] {spec['id']}: 平面板判据数量不匹配 "
                  f"{len(flags)} != {len(tris)}，忽略结构判据")
            flags = None
        moved = []
        moved_flags = []
        for i, tri in enumerate(tris):
            t = tuple((tf(p), u, n) for p, u, n in tri)
            # 退化面与标记必须同步过滤，否则玻璃标记会整体错位
            if base._tri_area_q(t) > 1e-9:
                moved.append(t)
                if flags is not None:
                    moved_flags.append(flags[i])
        if flags is not None:
            canopy_split_flags = moved_flags
        b = bbox_of(moved)
        piv = pivot_for(name, moved)
        axis = spin_axis(name)
        out_parts.append({
            "name": name,
            "pivot": piv,
            "axis": axis,
            "tris": len(moved),
            "data": base.flatten(moved),
        })
        print(f"  {name:10s} tris={len(moved):5d} pivot={piv} axis={axis}  {fmt_bbox(b)}")
        if preview:
            base.render_preview(moved, preview_path(spec["id"], f"{spec['id']}_{name}.png"))

    allb = bbox_of([t for v in groups.values() for t in v])
    total_bb = ((allb[0] - cx) * scale, (allb[1] - cx) * scale,
                (allb[2] - ymin) * scale, (allb[3] - ymin) * scale,
                (allb[4] - cz) * scale, (allb[5] - cz) * scale)
    print(f"  {'TOTAL':10s} tris={sum(p['tris'] for p in out_parts):5d}  {fmt_bbox(total_bb)}")

    tw, th = base.copy_texture(g, bins, os.path.join(TEX, f"{spec['id']}.png"))
    tex_path = os.path.join(TEX, f"{spec['id']}.png")
    if spec.get("fill_transparent"):
        fill_transparent(tex_path, spec["id"])
    if spec.get("texture_grade"):
        grade_texture(tex_path, spec["id"], *spec["texture_grade"])
    # ---- 部件级贴图处理（必须在 fill_transparent 之后：padding 已回填成不透明）----
    # 顺序固定：先部件 gamma（改颜色），再玻璃 alpha（改透明度）。
    # 反过来的话 gamma 会连半透明 texel 一起提亮，玻璃边缘出现一圈亮带。
    for part_name, gamma in spec.get("part_grade", {}).items():
        src = groups.get(part_name)
        if src:
            apply_part_grade(tex_path, part_name, src, tw, th, gamma)
        else:
            print(f"[texture] {spec['id']}: part_grade 找不到部件 {part_name}")
    # 部件 UV 膨胀：抑制 mipmap 把岛外围的回填色混进来（必须在 part_grade 之后，
    # 这样扩出去的是提亮后的轮胎色，而不是原始暗色）
    if spec.get("part_dilate"):
        mask = used_texel_mask(groups, tw, th)
        for part_name, radius in spec["part_dilate"].items():
            src = groups.get(part_name)
            if src:
                dilate_part_uv(tex_path, part_name, src, tw, th, mask, int(radius))
            else:
                print(f"[texture] {spec['id']}: part_dilate 找不到部件 {part_name}")
    # 区域压暗（座舱内衬）：必须在 fill_transparent 之后 —— padding 此时才被回填成
    # 机体灰，压暗要连回填区一起压，否则内衬在 padding 上仍是一片亮噪点。
    for rg in spec.get("region_grade", []):
        body_part = next((p for p in out_parts if p["name"] == "body"), None)
        if body_part is None:
            continue
        apply_region_grade(tex_path, body_part["data"], body_part["tris"],
                           tuple(rg["box"]), tw, th,
                           float(rg.get("gamma", 1.0)), float(rg.get("mul", 1.0)),
                           rg.get("flat"))
    guva = spec.get("glass_uv_alpha")
    if guva:
        src = groups.get(guva["part"])
        if src:
            apply_glass_alpha(tex_path, guva["part"], src, tw, th,
                              int(guva.get("alpha", 118)), float(guva.get("blue_bias", 16)))
        else:
            print(f"[texture] {spec['id']}: glass_uv_alpha 找不到部件 {guva['part']}")
    # 座舱盖拆分为「框架 + 玻璃」，玻璃换到独占的高分辨率 UV 区（必须在
    # fill_transparent / part_dilate 之后：那块区域之前会被回填成机体灰）。
    split_canopy_glass(out_parts, tex_path, tw, th, spec, canopy_split_flags)
    # 玻璃部件（J-20 座舱）：源文件里它的 UV 塌缩成一点（424/438 三角形 UV
    # 面积≈0，全部聚在 (0.988, 0.003)），源模型里本来就显示为单色平板。
    # 这里把全部 UV 统一映射到一个专用玻璃 texel 并涂半透明深色 ——
    # 渲染端 entityTranslucentCull 混合后得到均匀的半透明玻璃座舱盖
    # （NO_CULL 让玻璃内壁也参与绘制，透过座舱能看到暗色机身内衬）。
    glass = spec.get("glass_part")
    if glass:
        gp = next((p for p in out_parts if p["name"] == glass), None)
        if gp is not None and spec.get("glass_texture"):
            # 独立玻璃贴图：按机体局部 x / z 做平面展开，整块 canopy 采样
            # 0.06..0.94 的 UV，四周留边避免 mipmap 采到边界。
            data = gp["data"]
            xs = [data[i] for i in range(0, len(data), 8)]
            ys = [data[i + 1] for i in range(0, len(data), 8)]
            zs = [data[i + 2] for i in range(0, len(data), 8)]
            minx, maxx = min(xs), max(xs)
            miny, maxy = min(ys), max(ys)
            minz, maxz = min(zs), max(zs)
            spanx = max(1.0E-6, maxx - minx)
            spany = max(1.0E-6, maxy - miny)
            spanz = max(1.0E-6, maxz - minz)
            inset = float(spec.get("glass_uv_inset", 0.06))
            scale_uv = 1.0 - 2.0 * inset
            for t in range(gp["tris"]):
                for v in range(3):
                    o = t * 24 + v * 8
                    nx = (data[o] - minx) / spanx
                    ny = (data[o + 1] - miny) / spany
                    nz = (data[o + 2] - minz) / spanz
                    # u 沿翼展，v 混合航向与高度：玻璃贴图的渐变/反光在舱盖上
                    # 有横向和纵向两个方向，不会只像一块纯色板。
                    data[o + 3] = inset + scale_uv * nx
                    data[o + 4] = inset + scale_uv * (0.62 * nz + 0.38 * ny)
        elif gp is not None:
            # 兼容旧行为：单 texel 玻璃（其他机型不再使用）
            gx, gy = spec.get("glass_texel", (tw - 10, 6))
            gu, gv = (gx + 0.5) / tw, (gy + 0.5) / th
            data = gp["data"]
            for t in range(gp["tris"]):
                for v in range(3):
                    data[t * 24 + v * 8 + 3] = gu
                    data[t * 24 + v * 8 + 4] = gv
        if spec.get("fill_transparent"):
            paint_texel(os.path.join(TEX, f"{spec['id']}.png"), gx, gy,
                        spec.get("glass_rgba", (70, 82, 96, 112)))
    if spec.get("fill_transparent"):
        # 写后校验：IDAT 截断的贴图进游戏就是白模，必须在烘焙阶段拦下
        validate_png(os.path.join(TEX, f"{spec['id']}.png"), spec["id"])
    doc = {
        "comment": f"{spec['name']}; Y-up / nose -Z / unit=block; baked by tools/bake_aircraft.py",
        "texW": tw,
        "texH": th,
        "scale": round(scale, 6),
        "bbox": [round(v, 4) for v in total_bb],
        "parts": out_parts,
    }
    out = os.path.join(ENTITY, f"{spec['id']}_mesh.json")
    with open(out, "w", encoding="utf-8") as f:
        json.dump(doc, f, separators=(",", ":"))
    print(f"  texture {tw}×{th} -> textures/entity/{spec['id']}.png")
    print(f"  -> {os.path.relpath(out, ROOT)} ({os.path.getsize(out) // 1024} KB)")
    return doc, groups


# ---------------------------------------------------------------- 外部 glTF 弹药

ORDNANCE_GLTF = [
    {
        "id": "gbu57",
        "name": "GBU-57 MOP",
        "src": "gbu57/gbu57.gltf",
        # 重型钻地弹：比常规弹(1.6)与核弹(2.4)都长，塞进 B-2 弹舱刚好
        "target_len": 3.0,
    },
    {
        "id": "nukebomb",
        "name": "Nuclear bomb",
        "src": "nuclearbomb/nuclearbomb.gltf",
        # 目标长度（格，沿 Z）：比程序化常规弹（1.6）大一圈，从高处看得见
        "target_len": 2.4,
    },
    {
        "id": "aim9",
        "name": "AIM-9 Sidewinder",
        "src": "aim9/aim9.gltf",
        # 空空格斗弹：与程序化 rocket 同量级，短于全部航弹；J-20 格斗弹槽可选
        "target_len": 1.8,
    },
    {
        "id": "aim120",
        "name": "AIM-120 AMRAAM",
        "src": "aim120/aim120.gltf",
        # 中距弹：真实弹长 3.66 m vs AIM-9 的 2.85 m（比例 1.28），
        # 1.8 × 1.28 ≈ 2.3 格；J-20 中距挂架（z=3.65 ±0.8）正好落在翼弦内
        "target_len": 2.3,
    },
]


def bake_ordnance_gltf(spec, preview=False):
    """外部 glTF 弹药（整颗一个部件）：按长度定标、几何居中到实体原点。"""
    g, bins = base.load_gltf(os.path.join(ASSETS, spec["src"]))
    g["_bins"] = bins
    groups = base.walk_meshes(g, lambda path: "body")
    tris = groups.get("body", [])
    if not tris:
        raise RuntimeError(f"{spec['id']}: 没有三角形")
    b = bbox_of(tris)
    scale = spec["target_len"] / max(b[5] - b[4], 1e-6)
    cx = (b[0] + b[1]) * 0.5
    cy = (b[2] + b[3]) * 0.5
    cz = (b[4] + b[5]) * 0.5
    # 注意 tris 是「三角形列表」，每个三角形含 3 个 (pos, uv, nrm) 顶点
    moved = []
    for tri in tris:
        moved.append(tuple((((p[0] - cx) * scale, (p[1] - cy) * scale, (p[2] - cz) * scale), u, n)
                           for p, u, n in tri))
    # 只剔除量化后真正退化的面；uniform scale 不改变法线方向
    moved = [t for t in moved if base._tri_area_q(t) > 1e-9]
    tex_path = os.path.join(TEX, f"{spec['id']}.png")
    tw, th = base.copy_texture(g, bins, tex_path)
    # ---- 透明 texel 回填（必须做，否则游戏内模型破洞）----
    # 源贴图约 75% 是 alpha=0 的空白（64×64 里只有 ~950 个不透明 texel）。
    # glTF 的 UV 岛紧贴彼此，三角形的角点会落到岛外 1 texel 的空白上；
    # 渲染用 entityCutoutNoCull（alpha test 阈值 0.5），采样到 alpha=0 的片元
    # 被直接丢弃 —— 实测 aim9 的 264 个三角形里有 92 个角点落在透明 texel 上，
    # 游戏内表现为「弹体缺面/破洞」，而离线预览（忽略 alpha）看不出问题。
    # 多源 BFS 把最近的岛色向外扩散并写 alpha=255，几何与 UV 不动。
    fill_transparent(tex_path, spec["id"])
    validate_png(tex_path, spec["id"])
    doc = {
        "comment": f"{spec['name']}; Y-up / nose -Z / unit=block",
        "texW": tw,
        "texH": th,
        "scale": round(scale, 6),
        "bbox": [round(v, 4) for v in bbox_of(moved)],
        "parts": [{"name": "body", "pivot": [0.0, 0.0, 0.0], "axis": [0.0, 1.0, 0.0],
                   "tris": len(moved), "data": base.flatten(moved)}],
    }
    out = os.path.join(ENTITY, f"{spec['id']}_mesh.json")
    with open(out, "w", encoding="utf-8") as f:
        json.dump(doc, f, separators=(",", ":"))
    bb = bbox_of(moved)
    print(f"[ordnance] {spec['id']}: {len(moved)} tris  {fmt_bbox(bb)}  tex {tw}×{th}"
          f" -> {os.path.relpath(out, ROOT)} ({os.path.getsize(out) // 1024} KB)")
    if preview:
        base.render_preview(moved, preview_path(spec["id"], f"{spec['id']}.png"))


# ---------------------------------------------------------------- 弹药（程序化）

def _ring(z, r, seg):
    return [(math.cos(2 * math.pi * i / seg) * r, math.sin(2 * math.pi * i / seg) * r, z)
            for i in range(seg)]


def _quad(tris, a, b, c, d, n, uva, uvb, uvc, uvd):
    """a-b-c-d 顺序的四边形 → 两个三角形，法线统一为 n。"""
    tris.append(((a, uva, n), (b, uvb, n), (c, uvc, n)))
    tris.append(((a, uva, n), (c, uvc, n), (d, uvd, n)))


def make_body(seg, z_tail, z_nose, radius, nose_len, fin_len, fin_span, fin_count=4):
    """沿 −Z 朝前的弹体：圆柱 + 锥形头 + 尾翼。"""
    tris = []
    z_cone = z_nose + nose_len
    total = z_tail - z_nose

    def v(z):
        return (z_tail - z) / total

    # 圆柱段
    r0 = _ring(z_tail, radius, seg)
    r1 = _ring(z_cone, radius, seg)
    for i in range(seg):
        j = (i + 1) % seg
        ang = 2 * math.pi * (i + 0.5) / seg
        n = (math.cos(ang), math.sin(ang), 0.0)
        _quad(tris, r0[i], r0[j], r1[j], r1[i], n,
              (i / seg, v(z_tail)), ((i + 1) / seg, v(z_tail)),
              ((i + 1) / seg, v(z_cone)), (i / seg, v(z_cone)))
    # 锥形头
    tip = (0.0, 0.0, z_nose)
    for i in range(seg):
        j = (i + 1) % seg
        ang = 2 * math.pi * (i + 0.5) / seg
        nx = math.cos(ang) * nose_len
        ny = math.sin(ang) * nose_len
        nz = -radius
        ln = math.sqrt(nx * nx + ny * ny + nz * nz) or 1.0
        n = (nx / ln, ny / ln, nz / ln)
        tris.append(((tip, (0.5, v(z_nose)), n),
                     (r1[i], (i / seg, v(z_cone)), n),
                     (r1[j], ((i + 1) / seg, v(z_cone)), n)))
    # 尾翼：沿 4 个方向的薄板（双面渲染，单法线即可）
    for k in range(fin_count):
        ang = 2 * math.pi * k / fin_count
        dx, dy = math.cos(ang), math.sin(ang)
        px, py = -dy, dx
        zf = z_tail - fin_len
        a = (px * 0.012 + dx * radius, py * 0.012 + dy * radius, zf)
        b = (px * 0.012 + dx * fin_span, py * 0.012 + dy * fin_span, zf)
        c = (px * 0.012 + dx * fin_span, py * 0.012 + dy * fin_span, z_tail)
        d = (px * 0.012 + dx * radius, py * 0.012 + dy * radius, z_tail)
        n = (px, py, 0.0)
        _quad(tris, a, b, c, d, n, (0.0, 0.0), (1.0, 0.0), (1.0, 1.0), (0.0, 1.0))
    return tris


def make_metal_texture(path, w=32, h=32):
    px = []
    for y in range(h):
        for x in range(w):
            n = ((x * 73856093) ^ (y * 19349663)) & 255
            v = 110 + int((n / 255.0) * 26)
            if y % 8 == 0:
                v -= 26
            if x % 16 == 5:
                v -= 14
            px.append((v, v, min(255, v + 8)))
    base.write_png(path, w, h, px)


def bake_ordnance():
    """火箭弹 / 航弹：程序化网格 + 共用金属贴图。

    约定与机体一致：弹头朝 −Z、原点在几何中心（实体原点 = 旋转中心）。
    """
    tex = os.path.join(TEX, "ordnance.png")
    make_metal_texture(tex)
    specs = [
        ("rocket", dict(seg=12, z_tail=0.50, z_nose=-0.50, radius=0.085,
                        nose_len=0.18, fin_len=0.12, fin_span=0.20)),
        ("bomb", dict(seg=14, z_tail=0.80, z_nose=-0.80, radius=0.20,
                      nose_len=0.34, fin_len=0.24, fin_span=0.42)),
    ]
    for name, kw in specs:
        tris = make_body(**kw)
        doc = {
            "comment": f"{name}; Y-up / nose -Z / unit=block; procedural",
            "texW": 32,
            "texH": 32,
            "scale": 1.0,
            "bbox": [],
            "parts": [{"name": "body", "pivot": [0.0, 0.0, 0.0],
                       "tris": len(tris), "data": base.flatten(tris)}],
        }
        out = os.path.join(ENTITY, f"{name}_mesh.json")
        with open(out, "w", encoding="utf-8") as f:
            json.dump(doc, f, separators=(",", ":"))
        print(f"[ordnance] {name}: {len(tris)} tris -> "
              f"{os.path.relpath(out, ROOT)} ({os.path.getsize(out) // 1024} KB)")


# ---------------------------------------------------------------- 透明 texel 回填

def _png_read_rgba(path):
    """极简 PNG 解码（8bit RGB/RGBA，全部滤波类型），返回 (w, h, [r,g,b,a]×N)。"""
    with open(path, "rb") as f:
        data = f.read()
    pos, idat, w, h, ct = 8, b"", 0, 0, 6
    while pos < len(data):
        ln, tag = struct.unpack(">I4s", data[pos:pos + 8])
        pos += 8
        chunk = data[pos:pos + ln]
        pos += ln + 4
        if tag == b"IHDR":
            w, h, _depth, ct = struct.unpack(">IIBB", chunk[:10])
        elif tag == b"IDAT":
            idat += chunk
        elif tag == b"IEND":
            break
    raw = zlib.decompress(idat)
    bpp = {0: 1, 2: 3, 4: 2, 6: 4}[ct]
    stride = w * bpp
    prev = bytearray(stride)
    off = 0
    out = [0] * (w * h * 4)

    def paeth(a, b, c):
        p = a + b - c
        pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
        return a if pa <= pb and pa <= pc else (b if pb <= pc else c)

    for y in range(h):
        f = raw[off]
        off += 1
        line = bytearray(raw[off:off + stride])
        off += stride
        for x in range(stride):
            a = line[x - bpp] if x >= bpp else 0
            b = prev[x]
            c = prev[x - bpp] if x >= bpp else 0
            if f == 1:
                line[x] = (line[x] + a) & 255
            elif f == 2:
                line[x] = (line[x] + b) & 255
            elif f == 3:
                line[x] = (line[x] + (a + b) // 2) & 255
            elif f == 4:
                line[x] = (line[x] + paeth(a, b, c)) & 255
        prev = line
        for x in range(w):
            o, q = x * bpp, (y * w + x) * 4
            if ct == 6:
                out[q:q + 4] = [line[o], line[o + 1], line[o + 2], line[o + 3]]
            elif ct == 2:
                out[q:q + 4] = [line[o], line[o + 1], line[o + 2], 255]
            elif ct == 0:
                out[q:q + 4] = [line[o], line[o], line[o], 255]
    return w, h, out


def rasterize_uv(tris, tw, th):
    """把一组三角形的 UV 光栅化，返回被覆盖的 texel 索引集合（y*tw+x）。

    与「按包围盒处理」的区别：包围盒会把同一区域里**别的部件**的 UV 岛一起圈进来。
    F-14 的座舱盖与机身共用 u[0.05,0.51]×v[0.02,0.50] 这一大块，按包围盒改 alpha
    会把半个机身刷成半透明。逐个三角形做重心坐标判定才是精确的。

    1 texel 采样一次（像素中心），不处理跨 texel 的边界 —— 对「改 alpha / 调亮度」
    这类逐 texel 操作足够，且不会因为半覆盖把边界 texel 漏掉（采样点在三角形内即算）。
    """
    cov = set()
    for tri in tris:
        uvs = [(v[1][0] * tw, v[1][1] * th) for v in tri]
        x0 = max(0, int(min(u[0] for u in uvs)))
        x1 = min(tw - 1, int(max(u[0] for u in uvs)) + 1)
        y0 = max(0, int(min(u[1] for u in uvs)))
        y1 = min(th - 1, int(max(u[1] for u in uvs)) + 1)
        ax, ay = uvs[0]
        bx, by = uvs[1]
        cx, cy = uvs[2]
        den = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy)
        if abs(den) < 1.0E-9:
            continue
        for yy in range(y0, y1 + 1):
            for xx in range(x0, x1 + 1):
                qx, qy = xx + 0.5, yy + 0.5
                w1 = ((by - cy) * (qx - cx) + (cx - bx) * (qy - cy)) / den
                w2 = ((cy - ay) * (qx - cx) + (ax - cx) * (qy - cy)) / den
                w3 = 1.0 - w1 - w2
                # 容差 0.02：让恰好压在边线上的 texel 也算覆盖，避免缝隙
                if w1 >= -0.02 and w2 >= -0.02 and w3 >= -0.02:
                    cov.add(yy * tw + xx)
    return cov


def apply_glass_alpha(path, name, part_tris, tw, th, alpha, blue_bias):
    """把「玻璃 texel」的 alpha 降下来，框架保持不透明 —— 保留源贴图的完整外观。

    <h2>为什么按颜色而不是按部件</h2>
    座舱盖是<b>一整块</b>：玻璃面与金属框架共用同一组 UV 岛，按部件整体降 alpha
    会把框架也变成半透明（座舱看起来「没有骨架」）。F-14 源贴图里两者的色差是
    结构性的 —— 玻璃是青色系（{@code #608080} / {@code #c0e0e0}，b−r = 32），
    框架是中性灰（{@code #404040} / {@code #a0a0a0}，b−r = 0）。用 {@code b−r}
    做判据可以零误伤地分开。

    <h2>为什么不能把 UV 塌缩成一个 texel</h2>
    那是 J-20 的兼容方案（源模型 UV 本来就塌缩了）。F-14 的 UV 是<b>正常展开</b>的，
    塌缩后整块座舱盖会变成一块均匀色板，玻璃分区、框架、座舱盖的曲面明暗全部丢失
    —— 这正是 2026-11-07 截图里「座舱盖没有还原」的直接原因。
    """
    w, h, px = _png_read_rgba(path)
    if (w, h) != (tw, th):
        raise RuntimeError(f"{name}: 贴图尺寸 {w}x{h} 与 mesh 声明的 {tw}x{th} 不一致")
    cov = rasterize_uv(part_tris, tw, th)
    glass = 0
    for idx in cov:
        i = idx * 4
        if px[i + 3] < 128:
            continue
        if px[i + 2] - px[i] >= blue_bias:
            px[i + 3] = alpha
            glass += 1
    write_png_rgba(path, w, h, [(px[i * 4], px[i * 4 + 1], px[i * 4 + 2], px[i * 4 + 3])
                                for i in range(w * h)])
    print(f"[texture] {name}: 玻璃 {glass}/{len(cov)} texel → alpha {alpha}"
          f"（b−r ≥ {blue_bias} 判据，其余保持不透明）")


def used_texel_mask(groups, tw, th):
    """所有部件 UV 覆盖的 texel 掩码（bytearray，1 = 被某个部件的 UV 用到）。

    用于「膨胀」时避开别人的 UV 岛：把起落架的轮胎色向 padding 外扩可以抑制
    mipmap 渗色，但要是扩进机翼/机身的 UV 岛就是污染。
    """
    mask = bytearray(tw * th)
    for tris in groups.values():
        for idx in rasterize_uv(tris, tw, th):
            mask[idx] = 1
    return mask


def _clamp01(v):
    return 0.0 if v < 0.0 else (1.0 if v > 1.0 else v)


def _lerp(a, b, t):
    return a + (b - a) * t


# ---------------------------------------------------------------- 座舱盖玻璃拆分


def planar_panel_flags(g, groups, part_name, spec):
    """按源节点几何给出每个三角形的拆分倾向：1=强制玻璃，-1=强制框架，0=交给贴图判据。

    <h2>为什么不能只靠贴图颜色</h2>
    F-14 的座舱盖（bone13）由 48 个名为 {@code cube} 的子节点拼成：玻璃是
    <b>零厚度平面片</b>，框架是带厚度的细梁。源贴图只给部分玻璃画了浅青色，
    侧窗 / 风挡那几片玻璃的 UV 落在<b>全透明区</b>（作者没给它们分配纹理），
    于是拆分判据 {@code b−r ≥ 16} 把它们和框架一起归进不透明 pass；
    经过 {@code recolor_frame_glass_texels} 后会变成一整块纯灰板 ——
    实机表现就是玩家反馈的「机舱玻璃有些地方是纯色灰色」。

    <h2>三类几何覆盖（spec.glass_split）</h2>
    <ul>
      <li>{@code planar_node/planar_eps}：零厚度平面片 → 强制玻璃；</li>
      <li>{@code front_glass_z}：风挡区域（源坐标 z 阈值）→ 强制玻璃；</li>
      <li>{@code extra_glass_panels}：贴图未绘制但属于舱盖面的冠部厚板 → 强制玻璃；</li>
      <li>{@code force_frame_panels}：尾部整流罩等不透明结构 → 强制框架，
          防止被贴图里的玻璃色误判成透明、露出后隔板。</li>
    </ul>

    <h2>为什么用世界空间 PCA</h2>
    子节点的 mesh 本身都是<b>扁平单位片</b>，厚度来自节点矩阵的缩放：
    直接读 accessor 的 min/max 会把 48 个面板全部判成零厚度。这里改用
    {@code walk_meshes} 变换后的世界空间顶点，取协方差最小特征值的平方根
    作为「厚度」——平面片恒为 0，带厚度的梁 ≥ 0.017，区分度足够。
    """
    gs = spec.get("glass_split") or {}
    node_name = gs.get("planar_node")
    if not node_name:
        return None
    eps = float(gs.get("planar_eps", 1.0E-3))
    front_z = gs.get("front_glass_z")
    front_z = float(front_z) if front_z is not None else None
    extra = {int(v) for v in gs.get("extra_glass_panels", ())}
    force_frame = {int(v) for v in gs.get("force_frame_panels", ())}
    nodes = g["nodes"]
    root = next((i for i, n in enumerate(nodes) if n.get("name") == node_name), None)
    if root is None:
        return None
    tris = groups.get(part_name, [])
    flags = []
    at = 0
    for ci, child in enumerate(nodes[root].get("children", [])):
        n = nodes[child]
        if "mesh" not in n:
            continue
        for prim in g["meshes"][n["mesh"]]["primitives"]:
            if "indices" in prim:
                tri = g["accessors"][prim["indices"]]["count"] // 3
            else:
                tri = g["accessors"][prim["attributes"]["POSITION"]]["count"] // 3
            chunk = tris[at:at + tri]
            at += tri
            if not chunk:
                continue
            pts = [p for t in chunk for p, _, _ in t]
            cz = sum(p[2] for p in pts) / len(pts)
            planar = _point_cloud_thickness(pts) <= eps
            windshield = front_z is not None and cz <= front_z
            glass_flag = planar or windshield or ci in extra
            # 1 = 强制玻璃，-1 = 强制框架，0 = 交给贴图颜色判据
            tri_state = -1 if ci in force_frame else (1 if glass_flag else 0)
            flags.extend([tri_state] * len(chunk))
    if at != len(tris):
        print(f"[texture] {spec['id']}: 平面板遍历三角形数 {at} != {len(tris)}")
        return None
    return flags


def _point_cloud_thickness(points):
    """点云最小主轴方向的厚度（协方差最小特征值的平方根）。"""
    n = len(points)
    if n < 3:
        return float("inf")
    cx = sum(p[0] for p in points) / n
    cy = sum(p[1] for p in points) / n
    cz = sum(p[2] for p in points) / n
    a = [[0.0] * 3 for _ in range(3)]
    for p in points:
        v = (p[0] - cx, p[1] - cy, p[2] - cz)
        for i in range(3):
            for j in range(3):
                a[i][j] += v[i] * v[j]
    for i in range(3):
        for j in range(3):
            a[i][j] /= n
    # Jacobi 迭代求 3×3 对称矩阵的特征值
    for _ in range(16):
        off = [(abs(a[i][j]), i, j) for i in range(3) for j in range(i + 1, 3)]
        m, p, q = max(off)
        if m < 1.0E-15:
            break
        app, aqq, apq = a[p][p], a[q][q], a[p][q]
        theta = 0.5 * math.atan2(2.0 * apq, app - aqq)
        c, s = math.cos(theta), math.sin(theta)
        rot = [[1.0 if i == j else 0.0 for j in range(3)] for i in range(3)]
        rot[p][p] = c
        rot[q][q] = c
        rot[p][q] = s
        rot[q][p] = -s
        tmp = [[sum(a[i][k] * rot[k][j] for k in range(3)) for j in range(3)]
               for i in range(3)]
        a = [[sum(rot[k][i] * tmp[k][j] for k in range(3)) for j in range(3)]
             for i in range(3)]
    lam = min(a[0][0], a[1][1], a[2][2])
    return math.sqrt(max(0.0, lam))


def split_canopy_glass(out_parts, tex_path, tw, th, spec, forced_split=None):
    """把座舱盖拆成「框架」+「玻璃」，并给玻璃单独开一块高分辨率 UV 区。

    <h2>为什么必须拆（2026-11-08 实机对比）</h2>
    源模型里玻璃面与金属框架在**同一个节点（bone13）、同一组 UV 岛**上，只能靠贴图
    颜色区分（玻璃 b−r ≥ 16）。旧方案 `glass_uv_alpha` 保留原 UV、只把玻璃 texel 的
    alpha 降到 118，有三个绕不过去的缺陷：

    1. **分辨率**：整块舱盖只分到 540 texel（2048² 的 0.013%），近看是一团团色块，
       画不出参考图那种连续的曲面反光；
    2. **mipmap 渗色**：玻璃岛被不透明 texel 包围，中远距的 mip 层把框架色混进来，
       座舱盖变成「脏灰罩子」——这正是玩家反馈的「玻璃罩纹理质量差」；
    3. **绘制顺序**：玻璃与框架同属一趟半透明绘制（同一 part），玻璃会盖在框架上，
       框架发灰发雾。

    拆开后：框架留在原 UV（细杆，低分辨率够用）走**不透明 pass**；玻璃用独占的
    512² 区域 + 柱面展开，既能画连续渐变/反光，也不会被邻域混色。

    <h2>柱面展开</h2>
    座舱盖是沿 −z 的长穹顶（宽 0.64 / 高 1.94 / 长 2.74 格）。取

        u = (z − zmin) / (zmax − zmin)                     沿机身
        v = 方位角 atan2(x, y − yc)，归一到 0..1（顶部在中间）

    于是「框架所在的位置」正好落在 UV 图的四条边上 —— **边框即铆边**，反光/边缘高光
    可以按「到边框的距离」画，不需要知道几何拓扑。
    """
    gs = spec.get("glass_split")
    if not gs:
        return
    name = gs["part"]
    part = next((p for p in out_parts if p["name"] == name), None)
    if part is None:
        print(f"[texture] {spec['id']}: glass_split 找不到部件 {name}")
        return

    w, h, px = _png_read_rgba(tex_path)
    if (w, h) != (tw, th):
        raise RuntimeError(f"{spec['id']}: 贴图尺寸 {w}x{h} 与 mesh 声明的 {tw}x{th} 不一致")
    bias = int(gs.get("blue_bias", 16))

    def glass_texel(o):
        u = _clamp01(part["data"][o + 3])
        v = _clamp01(part["data"][o + 4])
        i = (min(th - 1, int(v * th)) * tw + min(tw - 1, int(u * tw))) * 4
        return (px[i + 2] - px[i] >= bias) and px[i + 3] >= 128

    data = part["data"]
    n = part["tris"]
    if forced_split is not None and len(forced_split) != n:
        print(f"[texture] {spec['id']}: 结构判据长度 {len(forced_split)} != 三角数 {n}，忽略")
        forced_split = None
    glass_tris, frame_tris = [], []
    for t in range(n):
        base_o = t * 24
        by_texture = all(glass_texel(base_o + v * 8) for v in range(3))
        forced = forced_split[t] if forced_split is not None else 0
        if forced > 0 or (forced == 0 and by_texture):
            glass_tris.append(t)
        else:
            frame_tris.append(t)
    if not glass_tris:
        print(f"[texture] {spec['id']}: glass_split found no glass triangles (b-r >= {bias})")
        return

    def pack(indices):
        out = []
        for t in indices:
            out.extend(data[t * 24:(t + 1) * 24])
        return out

    frame_data = pack(frame_tris)
    glass_data = pack(glass_tris)

    # ---- 柱面展开：玻璃 UV → 专用区域 ----
    rx, ry, size = (int(v) for v in gs["region"])
    if rx < 0 or ry < 0 or rx + size > tw or ry + size > th:
        raise RuntimeError(f"{spec['id']}: glass_split.region 越界 {gs['region']}")
    # 区域必须没有被别的部件使用（否则会把别人的贴图刷掉）
    for other in out_parts:
        if other["name"] == name:
            continue
        d = other["data"]
        for o in range(0, len(d), 8):
            tx = int(_clamp01(d[o + 3]) * tw)
            ty = int(_clamp01(d[o + 4]) * th)
            if rx <= tx < rx + size and ry <= ty < ry + size:
                raise RuntimeError(
                    f"{spec['id']}: glass_split.region 与部件 {other['name']} 的 UV 重叠")
    inset = float(gs.get("inset", 0.035))
    span = 1.0 - 2.0 * inset

    gx = [glass_data[i] for i in range(0, len(glass_data), 8)]
    gy = [glass_data[i + 1] for i in range(0, len(glass_data), 8)]
    gz = [glass_data[i + 2] for i in range(0, len(glass_data), 8)]
    minx, maxx = min(gx), max(gx)
    miny, maxy = min(gy), max(gy)
    minz, maxz = min(gz), max(gz)
    spanx = max(1.0E-6, maxx - minx)
    spanz = max(1.0E-6, maxz - minz)
    yc = (miny + maxy) * 0.5
    ang = []
    for i in range(len(gx)):
        ang.append(math.atan2(gx[i], gy[i] - yc))
    amin, amax = min(ang), max(ang)
    aspan = max(1.0E-6, amax - amin)
    for i in range(len(gx)):
        # ⛔ 必须把「区域内局部 UV」换算到**整张贴图**的 UV：漏掉 rx/ry 偏移会让玻璃
        #    采样到全图随机位置（表现是整个舱盖布满麻点、看不到玻璃）。
        lu = inset + span * ((gz[i] - minz) / spanz)
        lv = inset + span * ((ang[i] - amin) / aspan)
        glass_data[i * 8 + 3] = round((rx + lu * size) / tw, 6)
        glass_data[i * 8 + 4] = round((ry + lv * size) / th, 6)

    # ---- 写回 mesh：框架沿用原名与原枢轴，玻璃另起一个部件 ----
    glass_part = {
        "name": gs.get("glass_part", name + "Glass"),
        "pivot": part["pivot"],
        "axis": part["axis"],
        "tris": len(glass_tris),
        "data": glass_data,
    }
    part["tris"] = len(frame_tris)
    part["data"] = frame_data
    idx = out_parts.index(part)
    out_parts.insert(idx + 1, glass_part)
    print(f"[texture] {spec['id']}: 座舱盖拆分 → 框架 {len(frame_tris)} tris / "
          f"玻璃 {len(glass_tris)} tris（UV {rx},{ry}+{size}²，柱面展开 "
          f"z={minz:.2f}..{maxz:.2f} 角={math.degrees(amin):.0f}..{math.degrees(amax):.0f}°）")

    # ---- 画玻璃贴图 ----
    recolor_frame_glass_texels(tex_path, frame_data, len(frame_tris), tw, th, bias)
    paint_glass_chart(tex_path, rx, ry, size, inset,
                      tuple(gs.get("rgba", (236, 244, 251, 240))),
                      tuple(gs.get("sheen_rgba", (248, 251, 255, 248))),
                      tuple(gs.get("rim_rgba", (255, 255, 255, 255))),
                      float(gs.get("sheen_strength", 0.25)))
    # 框架统一贴到「机体灰」小块：必须在 paint_glass_chart 之后写，
    # 否则会被整块玻璃图区的底色覆盖。
    flat = gs.get("frame_flat")
    if flat and len(frame_tris) > 0:
        frx, fry, fsize = (int(v) for v in flat["rect"])
        frgba = tuple(int(v) for v in flat["rgba"])
        cu = round((frx + fsize * 0.5) / tw, 6)
        cv = round((fry + fsize * 0.5) / th, 6)
        for o in range(0, len(frame_data), 8):
            frame_data[o + 3] = cu
            frame_data[o + 4] = cv
        _paint_block(tex_path, frx, fry, fsize, frgba)
        print(f"[texture] 框架统一色：{len(frame_tris)} tris -> "
              f"({frx},{fry})+{fsize}² rgba={frgba}")


def _paint_block(path, rx, ry, size, rgba):
    """把一块正方形 texel 刷成纯色（用于框架的统一机体灰）。"""
    w, h, px = _png_read_rgba(path)
    for j in range(size):
        for i in range(size):
            o = ((ry + j) * w + (rx + i)) * 4
            px[o:o + 4] = list(rgba)
    write_png_rgba(path, w, h, [(px[k * 4], px[k * 4 + 1], px[k * 4 + 2], px[k * 4 + 3])
                                for k in range(w * h)])


def paint_glass_chart(path, rx, ry, size, inset, base_rgba, sheen_rgba, rim_rgba,
                      sheen_strength=0.25):
    """在一块专用 texel 区里画「中性玻璃底色 + 淡反光 + 铆边」。

    <h2>为什么贴图只给「中性白」</h2>
    真正的透过率与反光<b>由渲染端的逐顶点菲涅尔决定</b>（{@code F14Renderer.drawCanopyGlass}）。
    顶点色只能把贴图 alpha <b>往下压</b>，所以贴图必须留足上限：底色接近白、alpha 240，
    正视时顶点色把它压到 ~24（几乎全透），掠射时压到 ~210（强反射）。把反光烘死在贴图里
    做不到这一点 —— 那只会变成「转到某个角度才亮」的死反光。

    <h2>三层结构</h2>
    1. **基底**：中性冷白，alpha 240（顶点色的上限）；
    2. **淡反光**：`v − 0.28·u` 的斜带，强度由 {@code sheen_strength} 压到很淡
       （动态菲涅尔才是主戏，这层只增加一点「不随视角变化」的质感）；
    3. **铆边**：贴着 UV 四条边（= 与框架相接那一圈）的窄白线 —— 这是**几何**边缘的
       高光，菲涅尔给不了（那不是掠射），参考图里它也是玻璃「有形状」的关键。

    <h2>为什么整块矩形都要填</h2>
    只填 UV 覆盖区的话，mipmap 下一层会把区域外的颜色（机体灰、alpha 255）混进来，
    座舱盖在中远距会重新变成灰罩子。所以**边距（margin）也涂基底色**，
    铆边只出现在 inset 内侧。
    """
    w, h, px = _png_read_rgba(path)
    br, bg_, bb, ba = base_rgba
    sr, sg, sb, sa = sheen_rgba
    rr, rg, rb_, ra = rim_rgba
    rim_w = 0.014
    for j in range(size):
        v = (j + 0.5) / size
        for i in range(size):
            u = (i + 0.5) / size
            border = min(u, 1.0 - u, v, 1.0 - v) - inset
            if border < 0.0:
                # 边距：整块基底色（mipmap 安全区）
                col = (br, bg_, bb, ba)
            else:
                band = math.exp(-(((v - 0.28 * u) - 0.52) / 0.17) ** 2)
                top = math.exp(-((v - 0.62) / 0.30) ** 2) * 0.35
                ts = _clamp01((band * 0.85 + top) * sheen_strength)
                tr = _clamp01(1.0 - border / rim_w) ** 2
                a = _lerp(_lerp(ba, sa, ts), ra, tr)
                r = _lerp(_lerp(br, sr, ts), rr, tr)
                g = _lerp(_lerp(bg_, sg, ts), rg, tr)
                b = _lerp(_lerp(bb, sb, ts), rb_, tr)
                col = (int(round(r)), int(round(g)), int(round(b)), int(round(a)))
            o = ((ry + j) * w + (rx + i)) * 4
            px[o:o + 4] = list(col)
    write_png_rgba(path, w, h, [(px[k * 4], px[k * 4 + 1], px[k * 4 + 2], px[k * 4 + 3])
                                for k in range(w * h)])
    print(f"[texture] 玻璃贴图：{size}² @ ({rx},{ry}) 底色 alpha {ba} "
          f"/ 反光强度 {sheen_strength} / 铆边 alpha {ra}（透过率由渲染端菲涅尔控制）")



def recolor_frame_glass_texels(path, frame_data, tris, tw, th, bias):
    """把**留在框架部件里**、却采样到「玻璃色」texel 的贴图改成金属灰。

    <h2>为什么必须做（2026-11-08 实机截图）</h2>
    拆分判据是「3 个角全是玻璃色 → 玻璃」；剩下 72 个框架三角里有相当一部分
    （风挡边框、舱盖前后弓）UV 仍落在**玻璃色** texel 上（源模型两者共用 UV 岛）。
    这些三角现在走**不透明** pass ⇒ 玻璃色被画成一块块**深灰板**，实机看就是
    「舱盖变成几片不透明灰壳」，而预览里那几片是半透明的（旧版 alpha 118）看不出来。

    做法：取框架覆盖区里**非玻璃色** texel 的均值当金属灰，把覆盖区内的玻璃色 texel
    替换成它 ⇒ 框架三角一律呈现为金属骨架，玻璃只存在于 `canopyGlass`。
    """
    if tris <= 0:
        return
    w, h, px = _png_read_rgba(path)
    tl = []
    for t in range(tris):
        vs = []
        for v in range(3):
            o = t * 24 + v * 8
            vs.append(((frame_data[o], frame_data[o + 1], frame_data[o + 2]),
                       (frame_data[o + 3], frame_data[o + 4]),
                       (frame_data[o + 5], frame_data[o + 6], frame_data[o + 7])))
        tl.append(tuple(vs))
    cov = rasterize_uv(tl, tw, th)
    metal = []
    for idx in cov:
        i = idx * 4
        if px[i + 3] >= 128 and px[i + 2] - px[i] < bias:
            metal.append((px[i], px[i + 1], px[i + 2]))
    if not metal:
        print("[texture] 框架重上色：覆盖区没有金属色参考，跳过")
        return
    mr = sum(c[0] for c in metal) // len(metal)
    mg = sum(c[1] for c in metal) // len(metal)
    mb = sum(c[2] for c in metal) // len(metal)
    n = 0
    for idx in cov:
        i = idx * 4
        if px[i + 3] >= 128 and px[i + 2] - px[i] >= bias:
            px[i], px[i + 1], px[i + 2] = mr, mg, mb
            n += 1
    write_png_rgba(path, w, h, [(px[k * 4], px[k * 4 + 1], px[k * 4 + 2], px[k * 4 + 3])
                                for k in range(w * h)])
    print(f"[texture] 框架重上色：{n} 个玻璃色 texel → 金属灰 ({mr},{mg},{mb})")


def apply_region_grade(path, part_data, tris, box, tw, th, gamma, mul, flat=None):
    """把**落在模型空间盒内**的三角形所覆盖的 texel 做 gamma/亮度调整。

    <h2>用途：座舱内衬压暗（2026-11-08 第十一轮）</h2>
    座舱盖玻璃改成真玻璃（逐顶点菲涅尔）之后，透过玻璃能清楚看到座舱内衬 —— 而内衬是
    `body` 里的一堆低模三角，UV 落在贴图的大片 padding 上（`fill_transparent` 用最近邻
    回填的机体灰），近看就是一层「噪点麻布」。给内衬单独压暗到深灰有两个作用：
    1. 座舱看起来像真座舱（参考渲染里内衬是暗色的）；
    2. 噪点是低对比度的灰点，压暗后对比度一起塌掉，几乎不可见。

    <h2>为什么按包围盒选三角形，而不是按节点名</h2>
    `cokpit` 这个节点名在这套模型里是**座椅**（#604040），内衬分散在多个节点/直接并进
    `body`，节点名不可靠（见 memory：节点名不可信，必须 UV 采样 + 颜色确认内容）。
    包围盒只圈「座舱开口内部」，**不含蒙皮**（|x| ≤ 0.36 ≈ 舱盖宽度），所以是安全的。

    @param box (x0, y0, z0, x1, y1, z1)，**最终模型空间**（Y 上 / 机头 −Z）
    """
    x0, y0, z0, x1, y1, z1 = box
    sel = []
    for t in range(tris):
        o = t * 24
        cx = (part_data[o] + part_data[o + 8] + part_data[o + 16]) / 3.0
        cy = (part_data[o + 1] + part_data[o + 9] + part_data[o + 17]) / 3.0
        cz = (part_data[o + 2] + part_data[o + 10] + part_data[o + 18]) / 3.0
        if not (x0 <= cx <= x1 and y0 <= cy <= y1 and z0 <= cz <= z1):
            continue
        vs = []
        for v in range(3):
            p = t * 24 + v * 8
            vs.append(((part_data[p], part_data[p + 1], part_data[p + 2]),
                       (part_data[p + 3], part_data[p + 4]),
                       (part_data[p + 5], part_data[p + 6], part_data[p + 7])))
        sel.append(tuple(vs))
    if not sel:
        print("[texture] 区域压暗：盒内没有三角形，跳过")
        return
    cov = rasterize_uv(sel, tw, th)
    w, h, px = _png_read_rgba(path)
    painted = 0
    if flat is not None:
        # 纯色模式：直接把覆盖区刷成一个颜色。座舱内衬用这个 ——
        # 内衬 UV 落在 fill_transparent 的回填 padding 上，回填是「最近邻多源」，
        # 于是内衬贴图本来就是一块随机拼色（游戏里看就是**灰色马赛克**）。
        # 压暗只能降低对比度，刷纯色才能真正抹掉花纹。
        fr, fg, fb = int(flat[0]), int(flat[1]), int(flat[2])
        for idx in cov:
            i = idx * 4
            if px[i + 3] < 128:
                continue
            px[i], px[i + 1], px[i + 2] = fr, fg, fb
            painted += 1
        write_png_rgba(path, w, h, [(px[k * 4], px[k * 4 + 1], px[k * 4 + 2], px[k * 4 + 3])
                                    for k in range(w * h)])
        print(f"[texture] 区域刷纯色：{len(sel)} tris → {painted} texel "
              f"({fr},{fg},{fb}) box={box}")
        return
    lut = [min(255, max(0, int(round(255.0 * ((i / 255.0) ** gamma) * mul))))
           for i in range(256)]
    painted = 0
    for idx in cov:
        i = idx * 4
        if px[i + 3] < 128:
            continue
        px[i], px[i + 1], px[i + 2] = lut[px[i]], lut[px[i + 1]], lut[px[i + 2]]
        painted += 1
    write_png_rgba(path, w, h, [(px[k * 4], px[k * 4 + 1], px[k * 4 + 2], px[k * 4 + 3])
                                for k in range(w * h)])
    print(f"[texture] 区域压暗：{len(sel)} tris → {painted} texel "
          f"(gamma {gamma} × {mul}) box={box}")


def dilate_part_uv(path, name, part_tris, tw, th, mask, radius):
    """把某部件覆盖的 texel 颜色向四周未使用区膨胀 {@code radius} 像素。

    <h2>为什么需要</h2>
    MC 的实体贴图带 mipmap（默认 4 级）。轮子的 UV 岛只有 624 texel，远处缩到
    几个像素时 GPU 会取到 2~4 级 —— 每一级都是 2×2/4×4 平均，把岛<b>外围</b>
    的 texel 也混进来。F-14 的 padding 是最近邻回填的机体灰，于是轮子在游戏里
    会「发灰、胎纹糊成一片」，与离线预览（nearest、无 mipmap）差异很大。

    膨胀 3 px 后，岛外围也是轮胎色，mipmap 混合的仍是同一材质（6 px 会外溢
    到相邻部件的岛边缘，反而把轮胎色带进机身）。
    """
    w, h, px = _png_read_rgba(path)
    cov = rasterize_uv(part_tris, tw, th)
    src = {idx: (px[idx * 4], px[idx * 4 + 1], px[idx * 4 + 2], px[idx * 4 + 3])
           for idx in cov}
    painted = 0
    for idx, col in src.items():
        x, y = idx % tw, idx // tw
        for dy in range(-radius, radius + 1):
            ny = y + dy
            if ny < 0 or ny >= h:
                continue
            for dx in range(-radius, radius + 1):
                nx = x + dx
                if nx < 0 or nx >= w:
                    continue
                ni = ny * tw + nx
                if mask[ni]:
                    continue        # 别的部件的 UV 岛，不动
                b = ni * 4
                px[b], px[b + 1], px[b + 2], px[b + 3] = col
                painted += 1
    write_png_rgba(path, w, h, [(px[i * 4], px[i * 4 + 1], px[i * 4 + 2], px[i * 4 + 3])
                                for i in range(w * h)])
    print(f"[texture] {name}: 轮胎色膨胀 {radius}px（{painted} texel）")


def apply_part_grade(path, name, part_tris, tw, th, gamma):
    """只对某个部件覆盖的 texel 做 gamma 提亮（暗部提亮，亮部基本不变）。

    <h2>为什么需要「按部件」而不是全图 grade</h2>
    全图 gamma 会连带改变机体迷彩的整体亮度。F-14 的起落架轮胎是 {@code #202020}
    —— 在 1.20.1 实体光照下限（贴图基色 × 0.4）下变成 {@code #0d0d0d}，屏幕上就是
    一坨纯黑，轮胎/轮毂的结构完全不可辨（2026-11-07 用户反馈「轮子纹理不对」）。
    只提亮 {@code gearF/gearL/gearR} 的 UV 覆盖区，机体涂装不受影响。

    gamma < 1 提亮暗部：{@code #20 → #35}（×1.66），{@code #a0 → #b4}（×1.12）。
    """
    w, h, px = _png_read_rgba(path)
    lut = [min(255, max(0, int(round(255.0 * ((i / 255.0) ** gamma)))))
           for i in range(256)]
    cov = rasterize_uv(part_tris, tw, th)
    for idx in cov:
        i = idx * 4
        px[i] = lut[px[i]]
        px[i + 1] = lut[px[i + 1]]
        px[i + 2] = lut[px[i + 2]]
    write_png_rgba(path, w, h, [(px[i * 4], px[i * 4 + 1], px[i * 4 + 2], px[i * 4 + 3])
                                for i in range(w * h)])
    print(f"[texture] {name}: 起落架 {len(cov)} texel gamma={gamma}")


def fill_transparent(path, name=""):
    """把透明 texel 回填为「最近的机体颜色 + alpha=255」。

    旧实现把所有透明 texel 填成同一个平均色。J-20 贴图约 40% 是 transparent
    padding，而大量 body UV 正好落在这些区域；统一平均色会把机身大面积刷成
    一块平板灰（游戏里看就是「白模」）。

    改为多源 BFS：从所有不透明 texel 同时向外扩散，每个透明 texel 取最近的
    机体像素颜色。这样 padding 会延续相邻的迷彩/蒙皮色，body UV 落在 padding
    上也不会变成一块纯色。对已正确映射的 opaque texel 零影响。
    """
    from collections import deque

    w, h, px = _png_read_rgba(path)
    total = w * h
    filled = bytearray(total)
    q = deque()
    for i in range(total):
        if px[i * 4 + 3] >= 128:
            filled[i] = 1
            q.append(i)

    # 多源 BFS：先到先得 = 曼哈顿距离最近的 opaque 像素
    while q:
        i = q.popleft()
        x, y = i % w, i // w
        r, g, b = px[i * 4], px[i * 4 + 1], px[i * 4 + 2]
        if x > 0:
            j = i - 1
            if not filled[j]:
                filled[j] = 1
                px[j * 4:j * 4 + 4] = [r, g, b, 255]
                q.append(j)
        if x + 1 < w:
            j = i + 1
            if not filled[j]:
                filled[j] = 1
                px[j * 4:j * 4 + 4] = [r, g, b, 255]
                q.append(j)
        if y > 0:
            j = i - w
            if not filled[j]:
                filled[j] = 1
                px[j * 4:j * 4 + 4] = [r, g, b, 255]
                q.append(j)
        if y + 1 < h:
            j = i + w
            if not filled[j]:
                filled[j] = 1
                px[j * 4:j * 4 + 4] = [r, g, b, 255]
                q.append(j)

    write_png_rgba(path, w, h, [(px[i * 4], px[i * 4 + 1], px[i * 4 + 2], px[i * 4 + 3])
                                for i in range(total)])
    print(f"[texture] {name}: 最近邻回填 {sum(1 for v in filled if v)} texel")


def grade_texture(path, name, gamma, mul):
    """统一给机体贴图做 gamma + 亮度压制（保留 alpha）。"""
    w, h, px = _png_read_rgba(path)
    lut = [min(255, max(0, int(round(255.0 * ((i / 255.0) ** gamma) * mul))))
           for i in range(256)]
    for i in range(w * h):
        px[i * 4] = lut[px[i * 4]]
        px[i * 4 + 1] = lut[px[i * 4 + 1]]
        px[i * 4 + 2] = lut[px[i * 4 + 2]]
    write_png_rgba(path, w, h, [(px[i * 4], px[i * 4 + 1], px[i * 4 + 2], px[i * 4 + 3])
                                for i in range(w * h)])
    print(f"[texture] {name}: gamma={gamma} brightness={mul}")


def paint_texel(path, tx, ty, rgba):
    """把单个 texel 涂成指定 RGBA（座舱玻璃用）。"""
    w, h, px = _png_read_rgba(path)
    px[(ty * w + tx) * 4: (ty * w + tx) * 4 + 4] = list(rgba)
    write_png_rgba(path, w, h, [(px[i * 4], px[i * 4 + 1], px[i * 4 + 2], px[i * 4 + 3])
                                for i in range(w * h)])
    print(f"[texture] glass texel ({tx},{ty}) <- RGBA{rgba}")


def validate_png(path, name=""):
    """写后校验：IDAT 必须能完整解压到 IHDR 声明的尺寸。

    背景：J-20 贴图曾出现 IDAT 截断（zlib incomplete stream），游戏端表现为
    白模/纹理缺失；写后立即全量解码可以把这种静默损坏挡在烘焙阶段。
    """
    with open(path, "rb") as f:
        data = f.read()
    pos, idat, w, h = 8, b"", 0, 0
    while pos < len(data):
        ln, tag = struct.unpack(">I4s", data[pos:pos + 8])
        pos += 8
        chunk = data[pos:pos + ln]
        pos += ln + 4
        if tag == b"IHDR":
            w, h = struct.unpack(">II", chunk[:8])
        elif tag == b"IDAT":
            idat += chunk
        elif tag == b"IEND":
            break
    raw = zlib.decompress(idat)
    need = (w * 4 + 1) * h
    if len(raw) != need:
        raise RuntimeError(
            f"[texture] {name or path}: PNG 校验失败——解压 {len(raw)} 字节 ≠ 需要 {need}"
            f"（IDAT 截断，文件已损坏，禁止交付）")
    print(f"[texture] {name or path}: PNG 校验 OK ({w}×{h}, {len(data) // 1024} KB)")


# ---------------------------------------------------------------- 物品图标（RGBA）

def write_png_rgba(path, w, h, pixels):
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        for x in range(w):
            r, gg, b, a = pixels[y * w + x]
            raw += bytes((r & 255, gg & 255, b & 255, a & 255))

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(bytes(raw), 9))
           + chunk(b"IEND", b""))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(png)


class Canvas:
    def __init__(self, w, h):
        self.w = w
        self.h = h
        self.px = [(0, 0, 0, 0)] * (w * h)

    def blend(self, x, y, col):
        if not (0 <= x < self.w and 0 <= y < self.h):
            return
        r, g, b, a = col
        if a <= 0:
            return
        o = y * self.w + x
        br, bg, bb, ba = self.px[o]
        na = a + ba * (255 - a) // 255
        if na == 0:
            self.px[o] = (0, 0, 0, 0)
            return
        nr = (r * a + br * ba * (255 - a) // 255) // na
        ng = (g * a + bg * ba * (255 - a) // 255) // na
        nb = (b * a + bb * ba * (255 - a) // 255) // na
        self.px[o] = (nr, ng, nb, na)

    def poly(self, pts, col):
        """奇偶规则扫描线填充（坐标可为浮点，逐像素中心采样）。"""
        ys = [p[1] for p in pts]
        y0, y1 = int(math.floor(min(ys))), int(math.ceil(max(ys)))
        n = len(pts)
        for y in range(max(0, y0), min(self.h - 1, y1) + 1):
            yc = y + 0.5
            xs = []
            for i in range(n):
                ax, ay = pts[i]
                bx, by = pts[(i + 1) % n]
                if ay == by:
                    continue
                if (ay <= yc < by) or (by <= yc < ay):
                    xs.append(ax + (yc - ay) * (bx - ax) / (by - ay))
            xs.sort()
            for i in range(0, len(xs) - 1, 2):
                xa = int(math.floor(xs[i] + 0.5))
                xb = int(math.floor(xs[i + 1] - 0.5))
                for x in range(max(0, xa), min(self.w - 1, xb) + 1):
                    self.blend(x, y, col)

    def line(self, x0, y0, x1, y1, col, width=1.0):
        steps = int(max(abs(x1 - x0), abs(y1 - y0)) * 2) + 1
        r = width * 0.5
        for i in range(steps + 1):
            t = i / steps
            cx = x0 + (x1 - x0) * t
            cy = y0 + (y1 - y0) * t
            for oy in range(-int(r), int(r) + 1):
                for ox in range(-int(r), int(r) + 1):
                    if ox * ox + oy * oy <= max(0.5, r * r):
                        self.blend(int(cx) + ox, int(cy) + oy, col)


OLIVE = (86, 98, 62, 255)
OLIVE_D = (56, 66, 42, 255)
DARK = (32, 36, 32, 255)
GLASS = (92, 126, 138, 255)
STEEL = (120, 124, 118, 255)


def icon_ah64():
    """俯视剪影：细长机身 + 短翼挂架 + 四叶旋翼 + 尾梁/尾桨。"""
    c = Canvas(32, 32)
    # 旋翼（半透明，先画在底层）
    for ang in (45, 135, 225, 315):
        rad = math.radians(ang)
        c.line(16, 15, 16 + math.cos(rad) * 14, 15 + math.sin(rad) * 14,
               (140, 150, 120, 150), 1.6)
    c.poly([(14, 3), (18, 3), (18, 25), (14, 25)], OLIVE)      # 机身
    c.poly([(15.5, 2), (16.5, 2), (17, 6), (15, 6)], GLASS)    # 座舱
    c.poly([(9, 14), (23, 14), (23, 18), (9, 18)], OLIVE_D)    # 短翼
    c.poly([(9, 13), (11, 13), (11, 19), (9, 19)], DARK)       # 挂架
    c.poly([(23, 13), (25, 13), (25, 19), (23, 19)], DARK)
    c.poly([(15, 25), (17, 25), (17, 31), (15, 31)], OLIVE)    # 尾梁
    c.poly([(12, 29), (15, 29), (15, 32), (12, 32)], OLIVE_D)  # 垂尾
    c.poly([(11, 28), (13, 28), (13, 32), (11, 32)], STEEL)    # 尾桨
    c.poly([(15.5, 4), (16.5, 4), (16.5, 5), (15.5, 5)], DARK)  # 机鼻炮
    return c


def icon_b2():
    """俯视剪影：飞翼（前缘后掠 + 锯齿后缘）。"""
    c = Canvas(32, 32)
    c.poly([(16, 2), (30, 21), (26, 23), (23, 20), (19, 22), (16, 20),
            (13, 22), (9, 20), (6, 23), (2, 21)], (58, 62, 58, 255))
    c.poly([(16, 3), (24, 15), (18, 16), (16, 13), (14, 16), (8, 15)],
           (44, 48, 44, 255))
    c.poly([(15, 6), (17, 6), (17, 9), (15, 9)], GLASS)         # 座舱
    c.poly([(14.5, 14), (17.5, 14), (17.5, 16), (14.5, 16)], DARK)  # 弹舱
    c.poly([(10, 18), (12, 18), (12, 20), (10, 20)], (70, 70, 68, 255))  # 发动机
    c.poly([(20, 18), (22, 18), (22, 20), (20, 20)], (70, 70, 68, 255))
    return c


STEALTH = (52, 56, 54, 255)
STEALTH_D = (38, 42, 40, 255)


def icon_j20():
    """俯视剪影：鸭翼布局战斗机（尖机头 + 鸭翼 + 三角翼 + 外倾双垂尾投影）。"""
    c = Canvas(32, 32)
    # 三角翼（先画底层，翼尖后掠到 y=25）
    c.poly([(16, 12), (30, 25), (24, 27), (16, 24), (8, 27), (2, 25)], STEALTH)
    # 机身（尖头 → 尾部）
    c.poly([(16, 2), (17.6, 8), (17.6, 25), (14.4, 25), (14.4, 8)], STEALTH)
    # 座舱
    c.poly([(15.4, 5), (16.6, 5), (17.0, 9), (15.0, 9)], GLASS)
    # 鸭翼（y≈9，后掠小翼面）
    c.poly([(14.4, 9), (7.5, 12.5), (8.0, 14.0), (14.4, 12.0)], STEALTH_D)
    c.poly([(17.6, 9), (24.5, 12.5), (24.0, 14.0), (17.6, 12.0)], STEALTH_D)
    # 内侧襟副翼刻线
    c.poly([(12.2, 22.5), (14.4, 22.0), (14.4, 23.4), (11.6, 23.8)], STEALTH_D)
    c.poly([(19.8, 22.5), (17.6, 22.0), (17.6, 23.4), (20.4, 23.8)], STEALTH_D)
    # 双垂尾俯视投影（外倾 → 斜向短线）
    c.line(11.5, 24.0, 9.8, 28.5, STEALTH_D, 1.6)
    c.line(20.5, 24.0, 22.2, 28.5, STEALTH_D, 1.6)
    # 双发尾喷口
    c.poly([(14.4, 25.6), (15.8, 25.6), (15.8, 28.4), (14.4, 28.4)], DARK)
    c.poly([(16.2, 25.6), (17.6, 25.6), (17.6, 28.4), (16.2, 28.4)], DARK)
    return c


def make_icons(force=False):
    """生成三个飞行器的物品图标（32×32 矢量剪影）。

    ⛔ **默认不覆盖已有文件**：仓库里的 `textures/item/{ah64,b2,j20}.png` 是 64×64 的
    成品渲染图（3199 / 2324 / 3999 字节），**不是**本函数产出的东西。2026-11-08 第十轮
    跑 `--only f14` 时顺手把它们覆盖成了本函数的 200 字节剪影，玩家看到的就是
    「物品图标全变了」。要重新生成必须显式加 `--icons`。
    """
    for name, fn in (("ah64", icon_ah64), ("b2", icon_b2), ("j20", icon_j20)):
        path = os.path.join(ITEM_TEX, f"{name}.png")
        if os.path.exists(path) and not force:
            print(f"[icon] textures/item/{name}.png 已存在 → 跳过（要重建请加 --icons）")
            continue
        c = fn()
        write_png_rgba(path, c.w, c.h, c.px)
        print(f"[icon] textures/item/{name}.png 生成")


# ---------------------------------------------------------------- 入口

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--preview", action="store_true")
    ap.add_argument("--only", default=None,
                    help="只烘焙指定机型 id（如 j20），弹药与图标仍全量执行")
    ap.add_argument("--icons", action="store_true",
                    help="强制重建 textures/item/{ah64,b2,j20}.png（默认保留仓库里的成品图标）")
    ap.add_argument("--ordnance", action="store_true",
                    help="只烘焙弹药（程序化 + ORDNANCE_GLTF），跳过全部机体与图标")
    a = ap.parse_args()
    os.makedirs(ENTITY, exist_ok=True)
    os.makedirs(TEX, exist_ok=True)
    os.makedirs(ITEM_TEX, exist_ok=True)
    if a.preview:
        artifact_dir("previews")
    if a.ordnance:
        bake_ordnance()
        for spec in ORDNANCE_GLTF:
            bake_ordnance_gltf(spec, a.preview)
        return
    for spec in SPECS:
        if a.only and spec["id"] != a.only:
            continue
        bake(spec, a.preview)
    bake_ordnance()
    for spec in ORDNANCE_GLTF:
        bake_ordnance_gltf(spec, a.preview)
    make_icons(a.icons)


if __name__ == "__main__":
    main()
