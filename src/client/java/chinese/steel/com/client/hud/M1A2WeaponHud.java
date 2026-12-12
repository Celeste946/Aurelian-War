package chinese.steel.com.client.hud;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.entity.tank.M1A2Entity;
import chinese.steel.com.entity.tank.TankShellEntity;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * <b>M1A2 武器系统面板</b> —— 版式与《卓越前线 / SuperbWarfare》一致，
 * 也就是本项目 F-14 / J-20 / F-22 右下角武器面板的同一套（{@code F14WeaponPanel}）：
 * 两枚透明底 + 白框的小方块（主炮 / 并列机枪），滚轮切换、选中态滑动高亮。
 *
 * <h2>版式</h2>
 * <pre>
 *   APFSDS            Range 1234 m      ← 弹种 / 测距
 *   Ready             Azimuth +12°      ← 状态 / 炮塔方位
 *   ▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔▔      ← 2 px 进度条（装填 / 热量）
 *              ┌──────┐┌──────┐
 *              │ 120MM││12.7MM│      ← 38×38，间距 5，右下 margin 12
 *              └──────┘└──────┘
 *               ▔▔▔▔▔▔                 ← 2 px 指示条，随模式滑动
 * </pre>
 *
 * <h2>为什么是「重绘」而不是搬贴图</h2>
 * 参考实现的图标与面板贴图版权归其制作组所有，不能直接搬用；这里用
 * {@link GuiGraphics#fill} 重绘同构的框线与指示条，图标是本项目自己用
 * {@code tools/gen_weapon_icons.py} 程序化画出来的 26×26 白色剪影
 * （主炮 = 粗炮管 + 抽烟装置鼓包；机枪 = 细枪管 + 弹箱）。
 *
 * <h2>数据来源</h2>
 * 武器模式 / 弹种 / 备弹 / 热量全部读<b>服务端同步槽</b>，客户端不做权威判断；
 * 测距是沿炮口指向的本地方块射线（与 {@link TankAimHud} 同一条），只用于读数。
 */
public final class M1A2WeaponHud {

    private static final ResourceLocation CANNON_ICON =
            IcbmMod.id("textures/gui/weapon/tank_cannon.png");
    private static final ResourceLocation MG_ICON =
            IcbmMod.id("textures/gui/weapon/coax_mg.png");

    /**
     * 单个面板边长（GUI 像素）。
     *
     * <p>38 = 26（图标，1:1 原生）+ 8（弹药数字字高）+ 4 内边距 —— 与
     * {@code F14WeaponPanel} 逐位相同。
     */
    private static final int TILE = 38;
    /** 面板间距。 */
    private static final int GAP = 5;
    /** 距屏幕右下角的边距。 */
    private static final int MARGIN = 12;
    /** 图标绘制尺寸 = 贴图原生尺寸（1:1，不缩放：NEAREST 采样会丢 1 px 细线）。 */
    private static final int ICON = 26;
    /**
     * 读数块宽度（GUI 像素）。
     *
     * <p>两格只有 {@code 38*2+5 = 81} px，而「Reloading + Range 187 m」在原版字体下
     * 就要约 120 px —— 按格宽排会把状态字与测距挤成一团。读数块因此比格子宽，
     * 右边缘仍与格子对齐。
     */
    private static final int INFO_W = 132;

    /** 过渡时间常数（秒）：约 5 帧完成，肉眼是「滑过去」而不是「跳过去」。 */
    private static final float BLEND_TAU = 0.09F;
    /** 切换脉冲衰减时间常数（秒）。 */
    private static final float PULSE_TAU = 0.20F;

    /** 文本主色（参考版式的浅绿白）。 */
    private static final int TEXT = 0xFFDDFFDD;
    /** 次级文本。 */
    private static final int TEXT_DIM = 0xB0DDEEDD;
    /** 告警（琥珀）：装填中 / 热量偏高。 */
    private static final int WARN = 0xFFFFE8B0;
    /** 危险（红）：弹尽 / 过热 / 断电。 */
    private static final int DANGER = 0xFFFF5A4A;
    /** 进度条底色。 */
    private static final int BAR_BG = 0x40FFFFFF;
    /** 测距射线长度（格）。 */
    private static final double AIM_RANGE = 260.0D;

    /** 0 = 主炮选中，1 = 机枪选中（按帧向目标收敛）。 */
    private static float blend;
    private static long lastNanos;
    private static long lastSwitchNanos;
    /** 上一帧的武器模式（用于检测切换 → 触发脉冲）。 */
    private static byte lastMode = -1;
    private static int lastEntityId = -1;

    private M1A2WeaponHud() {
    }

    public static void register() {
        HudRenderCallback.EVENT.register(M1A2WeaponHud::render);
    }

    private static void render(GuiGraphics gg, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.options == null || mc.options.hideGui || mc.screen != null) {
            return;
        }
        if (!(player.getVehicle() instanceof M1A2Entity tank) || tank.isRemoved()) {
            return;
        }
        if (tank.getControllingPassenger() != player) {
            return;
        }

        final long now = System.nanoTime();
        final float dt = lastNanos == 0L
                ? 1.0F / 60.0F
                : Math.min(0.1F, (now - lastNanos) / 1.0E9F);
        lastNanos = now;

        // 换车 / 重新上车：动画基准清零，避免第一帧 dt 巨大
        if (tank.getId() != lastEntityId) {
            lastEntityId = tank.getId();
            blend = 0.0F;
            lastSwitchNanos = 0L;
            lastMode = -1;
        }

        byte mode = tank.weaponMode();
        boolean mg = mode == M1A2Entity.WEAPON_COAX_MG;
        if (lastMode != -1 && lastMode != mode) {
            lastSwitchNanos = now;   // 切换脉冲：给滚轮一个「已生效」的即时反馈
        }
        lastMode = mode;

        final float target = mg ? 1.0F : 0.0F;
        blend += (target - blend) * (float) (1.0D - Math.exp(-dt / BLEND_TAU));
        if (Math.abs(target - blend) < 1.0E-3F) {
            blend = target;
        }
        float pulse = 0.0F;
        long sinceSwitch = now - lastSwitchNanos;
        if (lastSwitchNanos > 0L && sinceSwitch < (long) (PULSE_TAU * 1.0E9F * 3.0F)) {
            pulse = (float) Math.exp(-sinceSwitch / (PULSE_TAU * 1.0E9F));
        }

        final int x0 = gg.guiWidth() - MARGIN - TILE * 2 - GAP;
        final int y0 = gg.guiHeight() - MARGIN - TILE;
        final int rowW = TILE * 2 + GAP;

        // ---- 两枚武器格：选中态此消彼长 ----
        tile(gg, mc, x0, y0, CANNON_ICON, "120MM", tank.shellAmmo(), 1.0F - blend, pulse);
        tile(gg, mc, x0 + TILE + GAP, y0, MG_ICON, "12.7MM", tank.mgAmmo(), blend, pulse);

        // ---- 指示条：随 blend 在两格之间滑动（切换的主要视觉线索）----
        int barX = Math.round(x0 + blend * (TILE + GAP));
        gg.fill(barX, y0 + TILE + 3, barX + TILE, y0 + TILE + 5, 0xFFFFFFFF);

        // ---- 进度条：主炮 = 装填进度；机枪 = 热量 ----
        // ⚠️ 必须让开格子顶部的型号标签（标签画在 y0-9），否则两者重叠。
        // 开火不再受燃油 / 电力门控，因此这里也不再读 hasEnergy。
        float frac = mg ? tank.mgHeatFraction() : tank.reloadProgress(partialTick);
        int barColor;
        if (mg) {
            barColor = tank.mgOverheated() ? DANGER : (frac > 0.6F ? WARN : 0xFFFFFFFF);
        } else {
            barColor = frac >= 1.0F ? 0xFFFFFFFF : WARN;
        }
        final int infoX = x0 + rowW - INFO_W;
        int pbY = y0 - 13;
        gg.fill(infoX, pbY, infoX + INFO_W, pbY + 2, BAR_BG);
        int fillW = Math.round(INFO_W * Mth.clamp(frac, 0.0F, 1.0F));
        if (fillW > 0) {
            gg.fill(infoX, pbY, infoX + fillW, pbY + 2, barColor);
        }

        // ---- 状态字（左）+ 测距（右）----
        String status;
        int statusColor;
        if (mg) {
            if (tank.mgOverheated()) {
                status = "Overheat";
                statusColor = DANGER;
            } else if (tank.mgAmmo() <= 0) {
                status = "No ammo";
                statusColor = DANGER;
            } else {
                status = "Ready";
                statusColor = TEXT;
            }
        } else {
            if (tank.shellAmmo() <= 0) {
                status = "No ammo";
                statusColor = DANGER;
            } else if (tank.reloadProgress(partialTick) < 1.0F) {
                status = "Reloading";
                statusColor = WARN;
            } else {
                status = "Ready";
                statusColor = TEXT;
            }
        }
        gg.drawString(mc.font, status, infoX, y0 - 25, statusColor, true);
        String range = "Range " + HudGfx.fmt0(laserRange(mc, tank, partialTick)) + " m";
        gg.drawString(mc.font, range, x0 + rowW - mc.font.width(range), y0 - 25,
                TEXT_DIM, true);

        // ---- 弹种 / 弹链（左）+ 炮塔方位（右）----
        String left = mg ? "Belt"
                : (tank.shellKind() == TankShellEntity.KIND_HEAT ? "HEAT" : "APFSDS");
        gg.drawString(mc.font, left, infoX, y0 - 36, TEXT_DIM, true);
        String az = "Azimuth " + HudGfx.fmtP0(tank.turretYaw(partialTick)) + "°";
        gg.drawString(mc.font, az, x0 + rowW - mc.font.width(az), y0 - 36, TEXT_DIM, true);
    }

    /**
     * 单个武器格（与 {@code F14WeaponPanel.panel} 同构）。
     *
     * @param sel   0 = 未选中、1 = 选中（由 blend 插值，切换时两格此消彼长）
     * @param pulse 切换脉冲 0~1
     */
    private static void tile(GuiGraphics gg, Minecraft mc, int x, int y,
                             ResourceLocation icon, String tag, int ammo,
                             float sel, float pulse) {
        // 透明底（黑 16%）：压住背景，同时保留「透明面板」的观感
        gg.fill(x, y, x + TILE, y + TILE, 0x28000000);

        // 边框：未选中 27% 白、选中 100% 白；切换瞬间再叠脉冲光晕
        int borderAlpha = (int) (0x44 + (0xFF - 0x44) * sel);
        int glow = (int) (90.0F * (sel * 0.5F + pulse));
        if (glow > 0) {
            frame(gg, x - 1, y - 1, TILE + 2, TILE + 2, (glow << 24) | 0x00FFFFFF);
        }
        frame(gg, x, y, TILE, TILE, (borderAlpha << 24) | 0x00FFFFFF);

        // 图标：亮度随选中度 62% → 100%（0.5 在深色面板上轮廓会糊掉）
        float lum = 0.62F + 0.38F * sel;
        int ix = x + (TILE - ICON) / 2;
        int iy = y + 2;
        gg.setColor(lum, lum, lum, 1.0F);
        // uWidth/vHeight/textureWidth/textureHeight 必须都是 ICON：
        // 写死别的值会去采样贴图之外的区域（表现为整块白 / 黑）
        gg.blit(icon, ix, iy, ICON, ICON, 0.0F, 0.0F, ICON, ICON, ICON, ICON);
        gg.setColor(1.0F, 1.0F, 1.0F, 1.0F);

        // 顶部小标签（120MM / 12.7MM）：选中时更亮
        int labelAlpha = (int) (0x70 + 0x8F * sel);
        gg.drawString(mc.font, tag, x + (TILE - mc.font.width(tag)) / 2, y - 9,
                (labelAlpha << 24) | 0x00DDEEDD, true);

        // 弹药数：格子右下角，弹尽转红
        String count = Integer.toString(ammo);
        int color = ammo > 0
                ? ((int) (0x90 + 0x6F * sel) << 24) | 0x00DDFFDD
                : DANGER;
        gg.drawString(mc.font, count,
                x + TILE - 2 - mc.font.width(count), y + TILE - 9, color, true);
    }

    private static void frame(GuiGraphics gg, int x, int y, int w, int h, int color) {
        gg.fill(x, y, x + w, y + 1, color);
        gg.fill(x, y + h - 1, x + w, y + h, color);
        gg.fill(x, y, x + 1, y + h, color);
        gg.fill(x + w - 1, y, x + w, y + h, color);
    }

    /**
     * 激光测距：沿炮口指向打一条方块射线，返回到命中点的距离（格 = 米）。
     *
     * <p>与 {@link TankAimHud} 用同一条射线（起点 / 方向 / 长度都一致），
     * 读数与准星落点严格对应。
     */
    private static double laserRange(Minecraft mc, M1A2Entity tank, float partialTick) {
        Vec3 origin = tank.muzzlePosition(partialTick);
        Vec3 dir = tank.aimDirection(partialTick);
        Vec3 far = origin.add(dir.scale(AIM_RANGE));
        if (mc.level == null) {
            return AIM_RANGE;
        }
        BlockHitResult hit = mc.level.clip(new ClipContext(origin, far,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, tank));
        if (hit.getType() == HitResult.Type.MISS) {
            return AIM_RANGE;
        }
        return origin.distanceTo(hit.getLocation());
    }
}
