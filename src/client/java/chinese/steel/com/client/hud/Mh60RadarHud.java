package chinese.steel.com.client.hud;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.client.ClientEntityIndex;
import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.Mh60Entity;
import chinese.steel.com.entity.TelLauncherEntity;
import chinese.steel.com.entity.Type1130Entity;
import chinese.steel.com.entity.WreckFx;
import chinese.steel.com.entity.tank.M1A2Entity;
import com.mojang.math.Axis;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;

/**
 * MH-60M 专属 360° 雷达盘（右下角，量程 {@value #RANGE} 格）。
 *
 * 为什么全部走贴图（不画线稿）
 * 1.20.1 的 {@code GuiGraphics.fill} 只能填整数像素的实心矩形，圆环与斜刻度靠手工排像素，
 * 放大到 150 px 后就是「一圈毛刺 + 台阶」。本盘按项目既有做法（{@code HudTexture} 的大图
 * {@code GL_LINEAR} 缩小）把盘面画成 1024² 的解析抗锯齿贴图，运行时一次 blit 缩到 150 px：
 * 圆环、刻度、十字都是平滑的；目标符号用 64 px 精灵缩小到 6~8 px；扫描束是一张软边贴图，
 * 按 pose 绕盘心旋转。资源由 {@code tools/gen_mh60_radar_hud.py} 生成。
 *
 * 与喷气机的 {@link RadarHud} 的分工
 * - {@code RadarHud} 是 120° 前向扇形、量程 160 格，入口挂在 {@code JetCockpit.pilotedBy()} 上，只有 J-20 / F-14 / F-22 看得到；
 * - 本盘是**全向**战术盘（机头朝上、机体居中），运输机在着陆区盘旋接人时要看的是「四周有没有载具」。
 *
 * 目标口径
 * 只显示本模组的载具：喷气机（J-20 / F-14 / F-22）、轰炸机（B-2）、直升机（AH-64 / MH-60M）与
 * 地面载具（TEL / 1130 / M1A2）；玩家、生物、来袭弹药、诱饵一律不占盘面。
 */
public final class Mh60RadarHud {

    /** 探测半径（格）：以本机为原点，运输机的态势尺度。 */
    public static final float RANGE = 500.0F;
    /** 盘的基准半径（逻辑像素）：直径 150。 */
    private static final float BASE_RADIUS = 75.0F;
    /** 盘面贴图里可绘制圆的半径占整图半径的比例（生成脚本留了 14 px 边距）。 */
    private static final float PLOT_RATIO = 498.0F / 512.0F;
    /** 与屏幕右/下边缘的间距（逻辑像素）。 */
    private static final int MARGIN = 10;
    /** 扫描线转一圈的秒数。 */
    private static final float SWEEP_PERIOD = 3.0F;
    /** 目标离本机的高度差超过该值才画上/下三角（格）。 */
    private static final double ALT_MARK_DELTA = 5.0D;
    /** 最多标几个距离数字（只标最近的）。 */
    private static final int MAX_LABELS = 3;

    private static final int TEX_DISC_SIZE = 1024;
    private static final int TEX_BEAM_W = 32;
    private static final int TEX_BEAM_H = 256;
    private static final int TEX_ATLAS_W = 256;
    private static final int TEX_ATLAS_H = 128;
    private static final int SPRITE = 64;

    private static final ResourceLocation TEX_DISC = IcbmMod.id("textures/hud/mh60_radar_disc.png");
    private static final ResourceLocation TEX_BEAM = IcbmMod.id("textures/hud/mh60_radar_beam.png");
    private static final ResourceLocation TEX_ATLAS = IcbmMod.id("textures/hud/mh60_radar_sprites.png");

    /** 图集里每个精灵的位置（列, 行）：0 方块 / 1 方块(超量程) / 2 ▲ / 3 ▼ / 4 ▲(超量程) / 5 ▼(超量程) / 6 本机。 */
    private static final int[] SPR_SQUARE = {0, 0};
    private static final int[] SPR_SQUARE_DIM = {1, 0};
    private static final int[] SPR_UP = {2, 0};
    private static final int[] SPR_DOWN = {3, 0};
    private static final int[] SPR_UP_DIM = {0, 1};
    private static final int[] SPR_DOWN_DIM = {1, 1};
    private static final int[] SPR_SELF = {2, 1};

    /** 方位字 / 量程标签颜色。 */
    private static final int COLOR_TICK = 0x9A5FD08A;
    /** 距离标签颜色（比红色淡一档，避免和方点抢注意力）。 */
    private static final int COLOR_LABEL = 0xD9FFA39B;

    private static final long START_NANOS = System.nanoTime();

    // 距离标签缓冲：每帧复用，按由近到远插入（最多 3 个）
    private static final double[] LBL_DIST = new double[MAX_LABELS];
    private static final float[] LBL_X = new float[MAX_LABELS];
    private static final float[] LBL_Y = new float[MAX_LABELS];
    private static final String[] LBL_TEXT = new String[MAX_LABELS];

    private Mh60RadarHud() {
    }

    public static void register() {
        HudRenderCallback.EVENT.register(Mh60RadarHud::render);
    }

    private static void render(GuiGraphics gg, float pt) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.options.hideGui || mc.screen != null || mc.level == null) {
            return;
        }
        // 只给驾驶位看：副驾驶与舱内乘员不参与飞行，盘对他们只是挡视野。
        if (!(player.getVehicle() instanceof Mh60Entity heli) || heli.isRemoved()) {
            return;
        }
        if (heli.getControllingPassenger() != player) {
            return;
        }
        if (!HudTexture.ready(TEX_DISC, TEX_DISC_SIZE, TEX_DISC_SIZE)
                || !HudTexture.ready(TEX_BEAM, TEX_BEAM_W, TEX_BEAM_H)
                || !HudTexture.ready(TEX_ATLAS, TEX_ATLAS_W, TEX_ATLAS_H)) {
            return;
        }

        final int guiW = gg.guiWidth();
        final int guiH = gg.guiHeight();
        // 占屏比例随 GUI 宽度轻微缩放：小窗口不糊满右下角、大窗口也小不到看不清
        final float k = Mth.clamp(guiW / 1280.0F, 0.80F, 1.20F);
        final float radius = BASE_RADIUS * k;
        final float cx = guiW - MARGIN - radius;
        final float cy = guiH - MARGIN - radius - 10.0F;   // 底部留出 "RDR 500" 一行
        final float plotR = radius * PLOT_RATIO;

        HudTexture.beginBlit();

        // ---- 盘面 ----
        int disc = Math.round(radius * 2.0F);
        gg.blit(TEX_DISC, Math.round(cx - radius), Math.round(cy - radius), disc, disc,
                0.0F, 0.0F, TEX_DISC_SIZE, TEX_DISC_SIZE, TEX_DISC_SIZE, TEX_DISC_SIZE);

        // ---- 扫描束：绕盘心顺时针旋转 ----
        float t = (float) ((System.nanoTime() - START_NANOS) / 1.0E9);
        float sweepDeg = (t / SWEEP_PERIOD % 1.0F) * 360.0F;
        gg.pose().pushPose();
        gg.pose().translate(cx, cy, 0.0D);
        gg.pose().mulPose(Axis.ZP.rotationDegrees(sweepDeg));
        int beamH = Math.round(plotR);
        gg.blit(TEX_BEAM, -TEX_BEAM_W / 2, -beamH, TEX_BEAM_W, beamH,
                0.0F, 0.0F, TEX_BEAM_W, TEX_BEAM_H, TEX_BEAM_W, TEX_BEAM_H);
        gg.pose().popPose();

        // ---- 本机符号（朝上的小三角）----
        blitSprite(gg, SPR_SELF, cx - 4.5F, cy - 5.5F, 9);

        // ---- 目标：方位以机头为 0°、顺时针为正（盘面即机头朝上）----
        final float yawRad = (float) Math.toRadians(RadarHud.noseYaw(heli));
        final float fx = -Mth.sin(yawRad);
        final float fz = Mth.cos(yawRad);      // 前
        final float rx = -Mth.cos(yawRad);
        final float rz = -Mth.sin(yawRad);     // 右

        final double shipX = heli.getX();
        final double shipY = heli.getY();
        final double shipZ = heli.getZ();
        int labelCount = 0;

        for (Entity e : ClientEntityIndex.all()) {
            if (e == heli || e.isRemoved() || !isTarget(e) || WreckFx.isWrecked(e)) {
                continue;
            }
            double dx = e.getX() - shipX;
            double dz = e.getZ() - shipZ;
            double dist = Math.sqrt(dx * dx + dz * dz);
            if (dist < 0.5D) {
                continue;
            }
            double fwd = dx * fx + dz * fz;
            double right = dx * rx + dz * rz;
            double bearing = Math.toDegrees(Math.atan2(right, fwd));

            boolean clamped = false;
            if (dist > RANGE) {
                dist = RANGE;
                clamped = true;
            }
            double rr = dist / RANGE * plotR;
            double br = Math.toRadians(bearing);
            float bx = cx + (float) (Math.sin(br) * rr);
            float by = cy - (float) (Math.cos(br) * rr);

            blitSprite(gg, clamped ? SPR_SQUARE_DIM : SPR_SQUARE, bx - 3.0F, by - 3.0F, 6);

            // 高度差三角：▲ 目标更高、▼ 目标更低（±5 格以上才画）
            double dy = e.getY() - shipY;
            if (dy > ALT_MARK_DELTA) {
                blitSprite(gg, clamped ? SPR_UP_DIM : SPR_UP, bx - 4.0F, by - 12.0F, 8);
            } else if (dy < -ALT_MARK_DELTA) {
                blitSprite(gg, clamped ? SPR_DOWN_DIM : SPR_DOWN, bx - 4.0F, by + 4.0F, 8);
            }

            if (!clamped && labelCount < MAX_LABELS) {
                labelCount = insertLabel(labelCount, dist, bx, by, Math.round(dist) + "m");
            }
        }

        for (int i = 0; i < labelCount; i++) {
            HudGfx.text(gg, mc, LBL_TEXT[i], Math.round(LBL_X[i]), Math.round(LBL_Y[i]), COLOR_LABEL);
        }

        // ---- 方位字 + 量程 ----
        float lr = plotR - 15.0F;
        HudGfx.textCentered(gg, mc, "前", Math.round(cx), Math.round(cy - lr - 4.0F), COLOR_TICK);
        HudGfx.textCentered(gg, mc, "后", Math.round(cx), Math.round(cy + lr - 4.0F), COLOR_TICK);
        HudGfx.textRight(gg, mc, "左", Math.round(cx - lr) - 2, Math.round(cy - 4.0F), COLOR_TICK);
        HudGfx.text(gg, mc, "右", Math.round(cx + lr) + 2, Math.round(cy - 4.0F), COLOR_TICK);
        HudGfx.textCentered(gg, mc, "RDR " + (int) RANGE, Math.round(cx),
                Math.round(cy + radius + 3.0F), COLOR_TICK);
    }

    /** 本模组的载具：喷气机 / 轰炸机 / 直升机 / 地面载具（MH-60M 继承 AH-64，自动命中）。 */
    private static boolean isTarget(Entity e) {
        return e instanceof J20Entity || e instanceof F14Entity || e instanceof F22Entity
                || e instanceof B2BomberEntity || e instanceof Ah64Entity
                || e instanceof TelLauncherEntity || e instanceof Type1130Entity
                || e instanceof M1A2Entity;
    }

    /** 从 4×2 精灵图集里取一格，按 {@code size} 逻辑像素绘制（64 px 原图缩小 → 边缘平滑）。 */
    private static void blitSprite(GuiGraphics gg, int[] tile, float x, float y, int size) {
        int u = tile[0] * SPRITE;
        int v = tile[1] * SPRITE;
        gg.blit(TEX_ATLAS, Math.round(x), Math.round(y), size, size,
                u, v, SPRITE, SPRITE, TEX_ATLAS_W, TEX_ATLAS_H);
    }

    /**
     * 把一个距离标签插入「由近到远」的有序缓冲，超过 {@value #MAX_LABELS} 的丢弃。
     *
     * 只标最近 3 个：500 格盘上目标一多，数字会糊成一片，近处的信息价值最高。
     */
    private static int insertLabel(int count, double dist, float bx, float by, String text) {
        if (count >= MAX_LABELS && dist >= LBL_DIST[count - 1]) {
            return count;
        }
        int at = Math.min(count, MAX_LABELS - 1);
        while (at > 0 && LBL_DIST[at - 1] > dist) {
            LBL_DIST[at] = LBL_DIST[at - 1];
            LBL_X[at] = LBL_X[at - 1];
            LBL_Y[at] = LBL_Y[at - 1];
            LBL_TEXT[at] = LBL_TEXT[at - 1];
            at--;
        }
        LBL_DIST[at] = dist;
        LBL_X[at] = bx + 5.0F;
        LBL_Y[at] = by - 4.0F;
        LBL_TEXT[at] = text;
        return Math.min(count + 1, MAX_LABELS);
    }
}
