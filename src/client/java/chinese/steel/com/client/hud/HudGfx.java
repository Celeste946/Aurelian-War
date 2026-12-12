package chinese.steel.com.client.hud;

import com.mojang.math.Axis;
import chinese.steel.com.client.camera.AircraftCameraConfig;
import chinese.steel.com.client.camera.JetFovController;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * 航空器 HUD 的线稿绘制原语（罗盘带 / 俯仰梯 / 滚转弧 / 标尺 / 投影）。
 *
 * <h2>为什么自己画线而不是贴图</h2>
 * 参考对象（卓越前线 SuperbWarfare 的 {@code HelicopterHud} / {@code AircraftHud}）用一整张
 * 透明 HUD 贴图叠在屏幕中央：罗盘带、俯仰梯、滚转弧都是美术资源。那批贴图版权归其制作组
 * 所有，不能直接搬用；这里改用 {@link GuiGraphics#fill} 画同构的线稿 —— 版式、元素、
 * 动效一致，像素由本模组自己生成。
 *
 * <p>坐标系：GUI 像素，原点左上、y 向下。所有角度沿用 MC 约定：
 * yaw 0 = 南（+Z）、90 = 西（−X）；俯仰正 = 抬头；滚转正 = 右翼抬起（左压坡度）。
 */
final class HudGfx {

    /** 主色（HUD 绿）。 */
    static final int GREEN = 0xFF8FE08A;
    /** 次级线（更暗、带透明度）。 */
    static final int GREEN_SOFT = 0xC070C070;
    /** 更暗的框线。 */
    static final int GREEN_DIM = 0x804A7A4A;
    /** 文本主色。 */
    static final int TEXT = 0xFFCDF5C4;
    /**
     * 中性高亮色（纯白）。
     *
     * <p>用于「候选/待确认」这类不该抢注意力的元素：绿系留给已确认的 HUD 主体，
     * 琥珀=索敌中、红=已锁定，白=看见了但还没开始锁。
     */
    static final int WHITE = 0xFFFFFFFF;
    static final int WARN = 0xFFFFC24A;
    static final int DANGER = 0xFFFF6B4A;

    // ---------------------------------------------------------------- 基本图元

    static void hline(GuiGraphics gg, int x, int y, int len, int color) {
        if (len == 0) {
            return;
        }
        int x2 = x + len;
        gg.fill(Math.min(x, x2), y, Math.max(x, x2), y + 1, color);
    }

    static void vline(GuiGraphics gg, int x, int y, int len, int color) {
        if (len == 0) {
            return;
        }
        int y2 = y + len;
        gg.fill(x, Math.min(y, y2), x + 1, Math.max(y, y2), color);
    }

    /**
     * 任意斜率线段（DDA，逐像素 1×1）。
     *
     * <p>优化：把同一行的连续像素合并成一次 {@code fill}（陡线按同列合并）。
     * 罗盘/俯仰梯/滚转弧里绝大多数是近水平/近竖直线，合并后 fill 次数约为
     * 原来的 1/4 ~ 1/10；视觉像素集与逐像素 DDA 一致。
     */
    static void line(GuiGraphics gg, double x0, double y0, double x1, double y1, int color) {
        double dx = x1 - x0;
        double dy = y1 - y0;
        int steps = (int) Math.max(Math.abs(dx), Math.abs(dy));
        if (steps <= 0) {
            gg.fill((int) x0, (int) y0, (int) x0 + 1, (int) y0 + 1, color);
            return;
        }
        if (Math.abs(dx) >= Math.abs(dy)) {
            int runStart = (int) Math.round(x0);
            int runY = (int) Math.round(y0);
            for (int i = 1; i <= steps; i++) {
                int x = (int) Math.round(x0 + dx * i / steps);
                int y = (int) Math.round(y0 + dy * i / steps);
                if (y != runY) {
                    int end = Math.max(runStart, x - 1);
                    gg.fill(Math.min(runStart, end), runY,
                            Math.max(runStart, end) + 1, runY + 1, color);
                    runStart = x;
                    runY = y;
                }
            }
            int endX = (int) Math.round(x1);
            gg.fill(Math.min(runStart, endX), runY,
                    Math.max(runStart, endX) + 1, runY + 1, color);
        } else {
            int runStart = (int) Math.round(y0);
            int runX = (int) Math.round(x0);
            for (int i = 1; i <= steps; i++) {
                int x = (int) Math.round(x0 + dx * i / steps);
                int y = (int) Math.round(y0 + dy * i / steps);
                if (x != runX) {
                    int end = Math.max(runStart, y - 1);
                    gg.fill(runX, Math.min(runStart, end),
                            runX + 1, Math.max(runStart, end) + 1, color);
                    runStart = y;
                    runX = x;
                }
            }
            int endY = (int) Math.round(y1);
            gg.fill(runX, Math.min(runStart, endY),
                    runX + 1, Math.max(runStart, endY) + 1, color);
        }
    }

    /** 虚线段（每 4px 画 2px）。 */
    static void dashLine(GuiGraphics gg, int x0, int y0, int x1, int y1, int color) {
        if (y0 == y1) {
            int step = x0 <= x1 ? 4 : -4;
            for (int x = x0; step > 0 ? x < x1 : x > x1; x += step) {
                int end = step > 0 ? Math.min(x + 2, x1) : Math.max(x - 2, x1);
                gg.fill(Math.min(x, end), y0, Math.max(x, end), y0 + 1, color);
            }
        } else {
            line(gg, x0, y0, x1, y1, color);
        }
    }

    /**
     * 圆环（DDA，按周长自适应分段）。
     *
     * <p>HUD 里的圆只有小地图外圈这一处，量很小；用线段而不是贴图，
     * 任意半径都清晰，也不占资源。
     */
    static void circle(GuiGraphics gg, double cx, double cy, double r, int color) {
        int segments = Math.max(24, (int) (r * 2.2D));
        double prevX = cx + r;
        double prevY = cy;
        for (int i = 1; i <= segments; i++) {
            double a = Math.PI * 2.0D * i / segments;
            double x = cx + r * Math.cos(a);
            double y = cy + r * Math.sin(a);
            line(gg, prevX, prevY, x, y, color);
            prevX = x;
            prevY = y;
        }
    }

    /**
     * 指定段数的圆环（雷达 / RWR 的脉冲环）。
     *
     * <p>与 {@link #circle} 的区别是段数可控：{@link #circle} 按周长自适应（r×2.2），
     * 96 px 表盘的外圈会生成一百多段、每段一次 {@code fill}；HUD 里这条环是<b>每帧</b>
     * 画的，固定 24 段（源项目 {@code F16bRwr.circleOutline} 的取值）已看不出棱角。
     *
     * <p>⚠️ 厚度必须按<b>半径</b>叠加（半径 r、r±1… 各画一圈），不能靠法向偏移 1 px 线：
     * 24 段折线的弦只有 12 px，法向偏移 ±0.5 px 后经像素取整仍会落回同一条 8 邻接
     * 像素串 —— 看上去是「虚线圆环」而不是脉冲光晕。同心圆是几何正确的加粗方式，
     * 也与源项目 SDF 圆头描边的观感一致。
     */
    static void circleSeg(GuiGraphics gg, double cx, double cy, double r, int segments,
                          double thickness, int color) {
        int rings = Math.max(1, (int) Math.round(thickness));
        double half = (rings - 1) * 0.5D;
        for (int k = 0; k < rings; k++) {
            double rr = r - half + k;
            if (rr <= 0.0D) {
                continue;
            }
            double prevX = cx;
            double prevY = cy - rr;
            for (int i = 1; i <= segments; i++) {
                double a = Math.PI * 2.0D * i / segments - Math.PI / 2.0D;
                double x = cx + Math.cos(a) * rr;
                double y = cy + Math.sin(a) * rr;
                line(gg, prevX, prevY, x, y, color);
                prevX = x;
                prevY = y;
            }
        }
    }

    /**
     * 有宽度的直线：以 1 px DDA 线为笔，沿法向平移堆叠 {@code round(thickness)} 条。
     *
     * <p>为什么不做真正的多边形填充：HUD 上的粗线只有雷达扫描线（1.5 px）与
     * LOCK 脉冲环（1.6 px）两类，用量恒定且很细；堆叠两三条 1 px 线在视觉上与
     * 源项目的 SDF 圆头矩形几乎无法区分，却不需要引入第二个绘制管线。
     */
    static void lineThick(GuiGraphics gg, double x0, double y0, double x1, double y1,
                          double thickness, int color) {
        int n = Math.max(1, (int) Math.round(thickness));
        if (n == 1) {
            line(gg, x0, y0, x1, y1, color);
            return;
        }
        double dx = x1 - x0;
        double dy = y1 - y0;
        double len = Math.hypot(dx, dy);
        if (len < 1.0E-4D) {
            return;
        }
        double nx = -dy / len;
        double ny = dx / len;
        double half = (n - 1) * 0.5D;
        for (int i = 0; i < n; i++) {
            double off = i - half;
            line(gg, x0 + nx * off, y0 + ny * off, x1 + nx * off, y1 + ny * off, color);
        }
    }

    /**
     * 实心菱形（RWR 的导弹制导符号）：逐行扫描填充，{@code r} 为半对角线。
     *
     * <p>等价于源项目的 {@code rotRect(w, h, π/4)} —— 边长 s 的正方形转 45° 后
     * 半对角线 = s/√2，源调用 s=6 → r≈4.24。
     */
    static void filledDiamond(GuiGraphics gg, double cx, double cy, double r, int color) {
        int ri = Math.max(1, (int) Math.round(r));
        int ix = (int) Math.round(cx);
        int iy = (int) Math.round(cy);
        for (int i = 0; i <= ri; i++) {
            int w = ri - i;
            gg.fill(ix - w, iy - i, ix + w + 1, iy - i + 1, color);
            gg.fill(ix - w, iy + i, ix + w + 1, iy + i + 1, color);
        }
    }

    static void frame(GuiGraphics gg, int x, int y, int w, int h, int color) {
        hline(gg, x, y, w, color);
        hline(gg, x, y + h - 1, w, color);
        vline(gg, x, y, h, color);
        vline(gg, x + w - 1, y, h, color);
    }

    static void text(GuiGraphics gg, Minecraft mc, String s, int x, int y, int color) {
        gg.drawString(mc.font, s, x, y, color, true);
    }

    static void textRight(GuiGraphics gg, Minecraft mc, String s, int xRight, int y, int color) {
        gg.drawString(mc.font, s, xRight - mc.font.width(s), y, color, true);
    }

    static void textCentered(GuiGraphics gg, Minecraft mc, String s, int cx, int y, int color) {
        gg.drawString(mc.font, s, cx - mc.font.width(s) / 2, y, color, true);
    }

    // ---------------------------------------------------------------- 轻量数字格式化
    // HUD 每帧有几十处数字要显示；String.format 每次都要解析格式串 + 分配数组。
    // 这几个 helper 覆盖 80% 的调用，输出与 %.0f / %.1f / %+.0f / %+.1f 一致。

    /** 等价 {@code String.format("%.0f", v)}。 */
    static String fmt0(double v) {
        return Long.toString(Math.round(v));
    }

    /** 等价 {@code String.format("%.1f", v)}（保留一位小数，四舍五入）。 */
    static String fmt1(double v) {
        long scaled = Math.round(v * 10.0D);
        return (scaled / 10L) + "." + Math.abs(scaled % 10L);
    }

    /** 等价 {@code String.format("%+.0f", v)}。 */
    static String fmtP0(double v) {
        return (v >= 0.0D ? "+" : "-") + Math.abs(Math.round(v));
    }

    /** 等价 {@code String.format("%+.1f", v)}。 */
    static String fmtP1(double v) {
        return (v >= 0.0D ? "+" : "-") + fmt1(Math.abs(v));
    }

    // ---------------------------------------------------------------- 罗盘带

    /**
     * 顶部罗盘带：以当前 yaw 为中心，左右各 {@code spanDeg} 度。
     *
     * <p>MC 的 yaw 0 是南、90 是西，所以 N/E/S/W 的映射与直觉相反（180 = 北）。
     * 刻度每 15°，标签每 30°（整 90° 显示方位字母，其余显示两位数航向）。
     */
    static void compass(GuiGraphics gg, Minecraft mc, int cx, int y, float yaw, int halfWidth) {
        double pxPerDeg = halfWidth / 60.0D;
        gg.fill(cx - halfWidth, y, cx + halfWidth, y + 1, GREEN_DIM);
        for (int deg = -60; deg <= 60; deg += 15) {
            int x = (int) Math.round(cx + deg * pxPerDeg);
            boolean major = deg % 30 == 0;
            vline(gg, x, y - (major ? 5 : 3), major ? 5 : 3, major ? GREEN : GREEN_SOFT);
            if (major) {
                int heading = Math.floorMod(Math.round(yaw) + deg, 360);
                String label = heading % 90 == 0 ? cardinal(heading) : String.format("%02d", heading / 10);
                textCentered(gg, mc, label, x, y + 4, TEXT);
            }
        }
        // 中心指示（当前航向）
        gg.fill(cx - 2, y - 8, cx + 3, y - 6, TEXT);
        vline(gg, cx, y - 6, 5, TEXT);
    }

    /** 包内可见：F-14 机炮罗盘带（{@code AircraftHud.f14Compass}）复用同一映射。 */
    static String cardinal(int heading) {
        return switch (heading) {
            case 0 -> "S";
            case 90 -> "W";
            case 180 -> "N";
            default -> "E";
        };
    }

    // ---------------------------------------------------------------- 俯仰梯

    /**
     * 俯仰梯：每 10° 一条横线，整体绕准星旋转 {@code -roll} 度并按俯仰上下滑动。
     *
     * <p>正俯仰（抬头）时地平线相对视野下移，所以 y = cy + (pitch − 刻度) × 每度像素。
     * 负角度画虚线、正角度实线，端点小竖线朝地平线一侧 —— 与真机的姿态指示仪一致。
     */
    static void ladder(GuiGraphics gg, Minecraft mc, int cx, int cy, float pitch, float roll,
                       float scale, boolean labels) {
        gg.pose().pushPose();
        gg.pose().rotateAround(Axis.ZP.rotationDegrees(-roll), cx, cy, 0.0F);
        float pxPerDeg = 3.0F * scale;
        int half = Math.round(34 * scale);
        for (int deg = -40; deg <= 40; deg += 10) {
            int y = Math.round(cy + (pitch - deg) * pxPerDeg);
            if (y < cy - 112 * scale || y > cy + 112 * scale) {
                continue;
            }
            if (deg == 0) {
                // 地平线：中间留缺口给准星
                int wide = Math.round(62 * scale);
                hline(gg, cx - wide, y, wide - 12, GREEN);
                hline(gg, cx + 12, y, wide - 12, GREEN);
            } else {
                int len = deg % 20 == 0 ? half : Math.round(half * 0.62F);
                if (deg > 0) {
                    hline(gg, cx - len, y, len - 12, GREEN_SOFT);
                    hline(gg, cx + 12, y, len - 12, GREEN_SOFT);
                } else {
                    dashLine(gg, cx - len, y, cx - 12, y, GREEN_SOFT);
                    dashLine(gg, cx + 12, y, cx + len, y, GREEN_SOFT);
                }
                // 端点竖刺：正角朝上、负角朝下
                int ty = deg > 0 ? y - 4 : y;
                vline(gg, cx - len, ty, 4, GREEN_SOFT);
                vline(gg, cx + len, ty, 4, GREEN_SOFT);
            }
            if (labels) {
                textRight(gg, mc, Integer.toString(deg), cx - half - 6, y - 3, GREEN_SOFT);
            }
        }
        gg.pose().popPose();
    }

    // ---------------------------------------------------------------- 滚转弧

    /**
     * 滚转弧 + 指针：弧心在准星下方 {@code 40×scale}，半径 {@code 104×scale}，
     * 只画 ±70° 的上半段（大于 FBW 最大坡度 60°，指针不会被顶死在弧端）；
     * 刻度 0/±10/±20/±30/±45/±60/±70，指针随 -roll 移动。
     */
    static void rollArc(GuiGraphics gg, int cx, int cy, float roll, float scale) {
        int arcCy = cy + Math.round(40 * scale);
        int r = Math.round(104 * scale);
        int prevX = 0;
        int prevY = 0;
        for (int a = -70; a <= 70; a += 5) {
            double th = Math.toRadians(a);
            int x = (int) Math.round(cx + r * Math.sin(th));
            int y = (int) Math.round(arcCy - r * Math.cos(th));
            if (a > -70) {
                line(gg, prevX, prevY, x, y, GREEN_DIM);
            }
            prevX = x;
            prevY = y;
        }
        for (int a : new int[]{-60, -45, -30, -20, -10, 0, 10, 20, 30, 45, 60}) {
            double th = Math.toRadians(a);
            double sin = Math.sin(th);
            double cos = Math.cos(th);
            int len = a == 0 ? 7 : (Math.abs(a) >= 60 ? 6 : 4);
            line(gg, cx + (r - len) * sin, arcCy - (r - len) * cos,
                    cx + r * sin, arcCy - r * cos, GREEN);
        }
        // 指针：三角 + 一根指向弧心的短线
        double th = Math.toRadians(Mth.clamp(-roll, -70.0F, 70.0F));
        double sin = Math.sin(th);
        double cos = Math.cos(th);
        int px = (int) Math.round(cx + r * sin);
        int py = (int) Math.round(arcCy - r * cos);
        int inX = (int) Math.round(cx + (r - 9) * sin);
        int inY = (int) Math.round(arcCy - (r - 9) * cos);
        line(gg, px, py, inX, inY, TEXT);
        gg.fill(px - 2, py - 2, px + 3, py + 3, TEXT);
    }

    // ---------------------------------------------------------------- 标尺

    /** 垂直速度标尺（右侧）：刻度 ±10 m/s，标记随速度上下移动。 */
    static void vsi(GuiGraphics gg, Minecraft mc, int x, int cy, double vyBlocksPerTick, float scale) {
        int half = Math.round(44 * scale);
        vline(gg, x, cy - half, half * 2, GREEN_DIM);
        for (int i = -4; i <= 4; i++) {
            hline(gg, x - 3, cy + i * half / 4, 6, GREEN_DIM);
        }
        double mps = vyBlocksPerTick * 20.0D;
        int my = cy - (int) Math.round(Mth.clamp(mps / 20.0D, -1.0D, 1.0D) * half);
        gg.fill(x - 7, my - 1, x, my + 2, GREEN);
        text(gg, mc, String.format("%+.1f", mps), x + 6, my - 3,
                mps < -8.0D ? DANGER : TEXT);
    }

    /** 竖直功率条（左/右侧）：0..1 填充，带 4 等分刻度与标题。 */
    static void powerBar(GuiGraphics gg, Minecraft mc, int x, int top, int width, int height,
                         float frac, int color, String title) {
        frame(gg, x - 1, top - 1, width + 2, height + 2, GREEN_DIM);
        int fill = Math.round(height * Mth.clamp(frac, 0.0F, 1.0F));
        gg.fill(x, top + height - fill, x + width, top + height, color);
        for (int i = 0; i <= 4; i++) {
            hline(gg, x - 3, top + i * height / 4, 4, GREEN_DIM);
        }
        textCentered(gg, mc, title, x + width / 2, top - 11, GREEN);
        textCentered(gg, mc, String.format("%d%%", Math.round(frac * 100.0F)),
                x + width / 2, top + height + 4, TEXT);
    }

    /** 带框数值（速度/高度）：{@code alignRight} = 数字贴右边、单位在左（右侧高度框）。 */
    static void readout(GuiGraphics gg, Minecraft mc, String value, String unit,
                        int x, int y, int width, boolean alignRight, int color) {
        frame(gg, x, y, width, 18, GREEN_DIM);
        int tw = mc.font.width(value);
        int tx = alignRight ? x + width - 5 - tw : x + 5;
        gg.drawString(mc.font, value, tx, y + 5, color, true);
        int ux = alignRight ? tx - 3 - mc.font.width(unit) : tx + tw + 3;
        gg.drawString(mc.font, unit, ux, y + 5, GREEN_SOFT, true);
    }

    // ---------------------------------------------------------------- 投影

    /**
     * 世界坐标 → GUI 坐标。点在相机后方或过远时返回 null。
     *
     * <p>与卓越前线 {@code worldToScreen} 同一套算法：点乘相机基向量得到视空间坐标，
     * 再用垂直 FOV 换算出像素偏移。第三人称下准星要靠它落在真实弹着方向上，
     * 不能简单画在屏幕中心。
     */
    static int[] project(Minecraft mc, Vec3 world) {
        if (world == null) {
            return null;
        }
        Camera cam = mc.gameRenderer.getMainCamera();
        Vec3 camPos = cam.getPosition();
        // 直接算点积，避免每次调用产生 3 个 Vec3（HUD 每帧几十次投影）
        double rx = world.x - camPos.x;
        double ry = world.y - camPos.y;
        double rz = world.z - camPos.z;
        // 1.20.1 的 Camera 基向量是 JOML Vector3f（不是 Vec3）；直接读分量
        org.joml.Vector3f look = cam.getLookVector();
        org.joml.Vector3f left = cam.getLeftVector();
        org.joml.Vector3f up = cam.getUpVector();
        double z = rx * look.x() + ry * look.y() + rz * look.z();
        if (z < 0.25D) {
            return null;
        }
        double sx = rx * left.x() + ry * left.y() + rz * left.z();
        double sy = rx * up.x() + ry * up.y() + rz * up.z();
        // ⚠️ 必须用「实际渲染 FOV」：驾驶 J-20 时 GameRenderer.getFov 被速度感应
        // 偏移改写（巡航 70 / 加力 86 / 低速 65），若这里仍读原版设置值，
        // 世界点投影在高速时会左右/上下偏出最多十几度。
        double baseFov = mc.options.fov().get();
        double fov = AircraftCameraConfig.speedFov()
                ? JetFovController.SHARED.apply(baseFov) : baseFov;
        // ⚠️ 必须乘机炮缩放倍率：右键缩放改变的是 GameRenderer.getFov 的返回值，
        // 这里的投影若不同步，缩放时所有世界锚定的 HUD 符号（锁定框/目标指示）
        // 会随倍率整体偏移。
        fov *= chinese.steel.com.client.weapon.ZoomController.factor();
        double halfH = mc.getWindow().getGuiScaledHeight() * 0.5D;
        double k = halfH / Math.tan(Math.toRadians(fov * 0.5D));
        int x = (int) Math.round(mc.getWindow().getGuiScaledWidth() * 0.5D - sx * k / z);
        int y = (int) Math.round(halfH - sy * k / z);
        return new int[]{x, y};
    }

    /** 屏幕外的点做一个边缘钳制（HUD 元素不要整块消失）。 */
    static int[] projectClamped(Minecraft mc, Vec3 world, int margin) {
        int[] p = project(mc, world);
        if (p == null) {
            return null;
        }
        int w = mc.getWindow().getGuiScaledWidth();
        int h = mc.getWindow().getGuiScaledHeight();
        p[0] = Mth.clamp(p[0], margin, w - margin);
        p[1] = Mth.clamp(p[1], margin, h - margin);
        return p;
    }

    private HudGfx() {
    }
}
