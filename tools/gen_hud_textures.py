#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""程序化生成 HUD 纹理（纯 Python，无第三方依赖）。

产物（本模组命名空间 chinas-heavy-duty-steel-vehicles）
------------------------------------------------------
assets/.../textures/hud/radar_sector.png  扇形雷达底盘（1024x576）
assets/.../textures/hud/rwr_dial.png      RWR 圆形表盘（512x512）

来源：移植自 chinese-steel 扩展包的 tools/gen_hud_textures.py（同一套几何与配色）。
纹理本身由本脚本自行绘制，不含任何第三方美术资源。

为什么离线烘焙
--------------
运行时的自研 HUD 管线（F16bUiRenderer）每个图元都是「保存 GL 状态 → 单次
draw → 恢复」，逐行填充 / 逐段画弧会产生上百次状态往返。把底盘（扇形填充、
距离环、方位刻度、外弧描边）烘成一张带 alpha 的纹理后，每帧只需 1 次纹理
quad，目标点与扫描线再叠少量图元即可。

几何约定（与 Java 侧严格一致，改这里必须同步 F16bRadar / F16bRwr 的常量）
-------------------------------------------------------------------------
扇形：顶点位于底边中点，向正上方张开 ±SECTOR_HALF_DEG，半径 R_TEX。
      纹理宽高比 = 1024:576，显示尺寸必须同比例缩放，否则扇形会被拉伸。

坐标系：x 向右、y 向下；相对顶点的极角 ang 以「正上方 = 0°、右侧为正」。
"""

import math
import os
import struct
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT_DIR = os.path.join(ROOT, "src", "client", "resources", "assets",
                       "chinas-heavy-duty-steel-vehicles", "textures", "hud")

# ---- 扇形参数（Java: F16bRadar.SECTOR_HALF_DEG / TEX_* 必须一致）----
SEC_W, SEC_H = 1024, 576
SEC_VX, SEC_VY = 512.0, 560.0     # 顶点（纹理像素）
SEC_R = 500.0                     # 扇形半径（纹理像素）
SEC_HALF = 60.0                   # 半张角（度）

# ---- 扇形雷达配色 / 线宽（2026-12-06 按「永无止境」思路重绘）----
#
# 参考对象：ywzj_vehicle 的 VehicleRadarOverlay —— 运行时 TRIANGLE_FAN 画
# 0x4433FF33 低透明纯色扇形 + 极细低透明环线，扇形外不画任何东西。
# 本模组仍保留离线烘焙（每帧 1 次纹理 quad），但视觉约定整体对齐：
#   · 盘面 = 低透明纯色绿，不再是不透明深绿底板 → 场景可透出，HUD 不压视野；
#   · 线稿 = 细线 + 低透明，取消 4.4 texel 亮带与外发光；
#   · 扇形外侧的两道延伸弧（旧实机 bug：被纹理边界裁成左右上角与底部的断弧残影）
#     整体删除 —— 纹理边界内不允许出现扇形以外的像素。
#
# 线宽取值：纹理 1024 → 面板 208 逻辑像素（k≈0.20，GUI Scale 2 下设备像素 k≈0.41）。
# 线性过滤无 mipmap，线宽低于 4 texel 会在缩小后闪烁/断续，故主线 6 texel、
# 次级线 4 texel。
SEC_FILL_RGB = 0x2BFF4A           # 扇形填充色（略偏冷，对齐本模组 HUD 绿）
SEC_FILL_ALPHA = 0.22             # 填充不透明度（永无止境 0x44 → 0.267）
SEC_BACKING_ALPHA = 0.10          # 极淡黑底：亮背景（云/雪）上保住目标点对比度
SEC_LINE_RGB = 0x5CFF8A           # 线稿主色（与 RadarHud.COLOR_SWEEP 同色）
SEC_EDGE_ALPHA = 0.95             # 外弧 + 两条 ±60° 边线
SEC_EDGE_HALF_W = 3.0
SEC_RING_ALPHA = 0.42             # 距离环
SEC_RING_HALF_W = 2.0
SEC_AXIS_ALPHA = 0.45             # 0° 航向线
SEC_AXIS_HALF_W = 2.0
SEC_TICK_ALPHA = 0.70             # 外弧方位刻度
SEC_TICK_MAJOR_HALF_W = 2.4       # 每 30° 长刻度
SEC_TICK_MINOR_HALF_W = 1.8       # 每 10° 短刻度
SEC_TICK_RGB = 0xBFFFD0           # 航向线上的量程刻点
SEC_RINGS = (0.34, 0.67)          # 距离环半径（相对 R）；最外环由外弧描边负责
SEC_TICK_STEP = 10.0              # 短刻度间隔（度）
SEC_TICK_MAJOR_STEP = 30.0        # 长刻度间隔（度）
SEC_TICK_MAJOR_IN = 0.92          # 长刻度内端（相对 R）
SEC_TICK_MINOR_IN = 0.955         # 短刻度内端（相对 R）

# ---- RWR 参数（Java: F16bRwr 必须一致）----
RWR_SIZE = 512
RWR_C = 256.0
RWR_R = 232.0                     # 表盘外半径

AA = 1.15                         # 抗锯齿过渡带（纹理像素）


# ---------------------------------------------------------------- PNG 输出

def write_png(path, w, h, buf):
    raw = bytearray()
    stride = w * 4
    for y in range(h):
        raw.append(0)                      # filter: none
        raw += buf[y * stride:(y + 1) * stride]

    def chunk(tag, data):
        return (struct.pack(">I", len(data)) + tag + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF))

    out = b"\x89PNG\r\n\x1a\n"
    out += chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
    out += chunk(b"IDAT", zlib.compress(bytes(raw), 9))
    out += chunk(b"IEND", b"")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(out)
    print("  -> %s  (%dx%d, %.1f KB)" % (path, w, h, len(out) / 1024.0))


# ---------------------------------------------------------------- 合成工具

def _over(dst, src):
    """src over dst，两者均为 (r,g,b,a)，a 为 0..1 浮点。"""
    sa = src[3]
    if sa <= 0.0:
        return dst
    da = dst[3]
    oa = sa + da * (1.0 - sa)
    if oa <= 1e-6:
        return (0.0, 0.0, 0.0, 0.0)
    mixed = tuple((s * sa + d * da * (1.0 - sa)) / oa for s, d in zip(src[:3], dst[:3]))
    return mixed + (oa,)


def _rgb(hex_rgb, a):
    return ((hex_rgb >> 16 & 0xFF) / 255.0,
            (hex_rgb >> 8 & 0xFF) / 255.0,
            (hex_rgb & 0xFF) / 255.0,
            a)


def _edge(d):
    """有符号距离 → 覆盖率（d>0 在内部）。"""
    return min(1.0, max(0.0, d / AA + 0.5))


def _line_cov(d, half_w):
    """到线中心的距离 d → 线覆盖率（线宽 2*half_w）。"""
    return min(1.0, max(0.0, (half_w - abs(d)) / AA + 0.5))


# ---------------------------------------------------------------- 扇形雷达

def gen_radar_sector(path):
    """扇形雷达底盘 —— 低透明纯色填充 + 细线稿（永无止境思路）。

    像素只在扇形（r ≤ R 且 |方位| ≤ SEC_HALF）之内落笔，扇形外保持全透明：
    旧实现把量程外环画到 R*1.145，被 1024×576 的纹理边界裁断，实机表现为
    屏幕左上角与底部的两段「断弧残影」。
    """
    w, h = SEC_W, SEC_H
    cx, cy, R, half = SEC_VX, SEC_VY, SEC_R, SEC_HALF
    buf = bytearray(w * h * 4)
    deg2rad = 0.01745
    # 方位刻度的角度表（预先算好，避免逐像素取模）
    ticks = []
    n_tick = int(round(half / SEC_TICK_STEP))
    for i in range(-n_tick, n_tick + 1):
        az = i * SEC_TICK_STEP
        major = abs(az / SEC_TICK_MAJOR_STEP - round(az / SEC_TICK_MAJOR_STEP)) < 1e-6
        ticks.append((az, major))

    for y in range(h):
        dy = cy - y                       # 向上为正
        for x in range(w):
            dx = x - cx
            r = math.hypot(dx, dy)
            if r > R + 6.0:               # 扇形外：全透明
                continue
            ang = math.degrees(math.atan2(dx, dy)) if r > 1e-6 else 0.0
            aabs = abs(ang)
            if aabs > half + 1.5:         # 扇形外：全透明
                continue

            dst = (0.0, 0.0, 0.0, 0.0)

            ang_cov = _edge((half - aabs) * r * deg2rad)     # 角度方向的覆盖率
            rad_cov = _edge(R - r)                           # 半径方向的覆盖率
            inside = ang_cov * rad_cov

            # ---- 1. 盘面：极淡黑底 + 低透明纯色绿（无渐变）----
            if inside > 0.0:
                dst = _over(dst, (0.0, 0.0, 0.0, SEC_BACKING_ALPHA * inside))
                dst = _over(dst, _rgb(SEC_FILL_RGB, SEC_FILL_ALPHA * inside))

            # ---- 2. 距离环（细、低透明）----
            if r <= R + 2.0:
                for rr in SEC_RINGS:
                    cov = _line_cov(r - R * rr, SEC_RING_HALF_W) * ang_cov
                    if cov > 0.0:
                        dst = _over(dst, _rgb(SEC_LINE_RGB, SEC_RING_ALPHA * cov))

            # ---- 3. 0° 航向线 ----
            if r >= R * 0.06:
                cov = _line_cov(dx, SEC_AXIS_HALF_W) * _edge(R - r) * _edge(r - R * 0.06)
                if cov > 0.0:
                    dst = _over(dst, _rgb(SEC_LINE_RGB, SEC_AXIS_ALPHA * cov))

            # ---- 4. 外弧描边 ----
            arc_cov = _edge((half + 1.0 - aabs) * r * deg2rad)
            cov = _line_cov(r - (R - SEC_EDGE_HALF_W), SEC_EDGE_HALF_W) * arc_cov
            if cov > 0.0:
                dst = _over(dst, _rgb(SEC_LINE_RGB, SEC_EDGE_ALPHA * cov))

            # ---- 5. 两条 ±60° 边线（扇形轮廓）----
            for az in (-half, half):
                along = math.cos(math.radians(ang - az))
                if along <= 0.0:
                    continue
                dperp = r * math.sin(math.radians(ang - az))
                cov = _line_cov(dperp, SEC_EDGE_HALF_W) * _edge(R + 1.0 - r) * _edge(r - 1.0)
                if cov > 0.0:
                    dst = _over(dst, _rgb(SEC_LINE_RGB, SEC_EDGE_ALPHA * cov))

            # ---- 6. 外弧方位刻度：每 10° 短线，每 30° 长线 ----
            if r >= R * SEC_TICK_MINOR_IN - 2.0:
                for az, major in ticks:
                    dperp = abs(r * math.sin(math.radians(ang - az)))
                    inner = R * (SEC_TICK_MAJOR_IN if major else SEC_TICK_MINOR_IN)
                    if dperp > 6.0:
                        continue
                    seg = _edge(r - inner) * _edge(R - r)
                    cov = _line_cov(dperp, SEC_TICK_MAJOR_HALF_W if major else SEC_TICK_MINOR_HALF_W) * seg
                    if cov > 0.0:
                        dst = _over(dst, _rgb(SEC_LINE_RGB, SEC_TICK_ALPHA * cov))

            # ---- 7. 航向线上的量程刻点（环与 0° 线的交点）----
            if abs(dx) <= 9.0:
                for rr in SEC_RINGS:
                    cov = _line_cov(r - R * rr, 1.8) * _edge(8.0 - abs(dx))
                    if cov > 0.0:
                        dst = _over(dst, _rgb(SEC_TICK_RGB, 0.75 * cov))

            i = (y * w + x) * 4
            buf[i] = int(max(0.0, min(1.0, dst[0])) * 255)
            buf[i + 1] = int(max(0.0, min(1.0, dst[1])) * 255)
            buf[i + 2] = int(max(0.0, min(1.0, dst[2])) * 255)
            buf[i + 3] = int(max(0.0, min(1.0, dst[3])) * 255)

    write_png(path, w, h, buf)


# ---------------------------------------------------------------- RWR 表盘

def gen_rwr_dial(path):
    size = RWR_SIZE
    cx = cy = RWR_C
    R = RWR_R
    buf = bytearray(size * size * 4)

    for y in range(size):
        dy = cy - y
        for x in range(size):
            dx = x - cx
            r = math.hypot(dx, dy)
            ang = math.degrees(math.atan2(dx, dy))    # 0 = 上，右为正
            aabs = abs(ang)

            dst = (0.0, 0.0, 0.0, 0.0)

            # 盘体：径向渐变（中心稍暗，边缘略亮）
            cov = _edge(R - r)
            if cov > 0.0:
                t = min(1.0, r / R)
                alpha = (0.82 - 0.18 * t) * cov
                dst = _over(dst, (0.028 + 0.018 * t, 0.115 + 0.055 * t,
                                  0.062 + 0.030 * t, alpha))

            # 外圈描边 + 极短光晕
            #
            # ⛔ 2026-11-14 实机「厚厚一层绿」修复：原本是 8 texel 描边 +
            #    exp(-d/10)*0.45 的 30 texel 发光；表盘在 GUI 缩放 2 的小视口上只有
            #    67 逻辑像素（≈132 设备像素），512 纹理要缩小 3.9 倍 —— 发光带被压成
            #    一圈 8~10 设备像素的饱和绿环。改为 4.4 texel 描边 + 3.5 texel 短光晕。
            cov = _line_cov(r - (R - 2.2), 2.2)
            if cov > 0.0:
                dst = _over(dst, _rgb(0x47FF74, 0.95 * cov))
            if r > R:
                g = math.exp(-(r - R) / 3.5) * 0.18
                if g > 0.003:
                    dst = _over(dst, _rgb(0x2BFF66, g))

            # 内环（距离刻度）
            for rr in (0.34, 0.67):
                cov = _line_cov(r - R * rr, 1.8)
                if cov > 0.0:
                    dst = _over(dst, _rgb(0x2E8A52, 0.42 * cov))

            # 方位刻度：每 30° 一段短线（0.84R→0.98R）
            if r >= R * 0.82:
                near = round(ang / 30.0) * 30.0
                dperp = abs(r * math.sin(math.radians(ang - near)))
                seg = _edge(r - R * 0.82) * _edge(R * 0.98 - r)
                cov = _line_cov(dperp, 2.4) * seg
                if cov > 0.0:
                    dst = _over(dst, _rgb(0x3BFF6C, 0.55 * cov))

            # 中心自机符号：短竖线 + 中线
            if r < R * 0.20:
                cov = _line_cov(dx, 2.2) * _edge(R * 0.20 - r)
                if cov > 0.0:
                    dst = _over(dst, _rgb(0xBFFFD0, 0.85 * cov))
                cov = _line_cov(dy, 1.6) * _edge(R * 0.13 - r)
                if cov > 0.0:
                    dst = _over(dst, _rgb(0x9FFFC0, 0.70 * cov))

            i = (y * size + x) * 4
            buf[i] = int(max(0.0, min(1.0, dst[0])) * 255)
            buf[i + 1] = int(max(0.0, min(1.0, dst[1])) * 255)
            buf[i + 2] = int(max(0.0, min(1.0, dst[2])) * 255)
            buf[i + 3] = int(max(0.0, min(1.0, dst[3])) * 255)

    write_png(path, size, size, buf)


def main():
    print("[gen_hud_textures] 生成 HUD 纹理 → %s" % OUT_DIR)
    gen_radar_sector(os.path.join(OUT_DIR, "radar_sector.png"))
    gen_rwr_dial(os.path.join(OUT_DIR, "rwr_dial.png"))
    print("[gen_hud_textures] 完成")


if __name__ == "__main__":
    main()
