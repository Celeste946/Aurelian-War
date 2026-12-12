package chinese.steel.com.client.fx;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;

/**
 * 客户端核爆 / 点火演出入口（服务端只发一次事件包）。
 *
 * <p>职责拆分：
 * <ul>
 *   <li><b>本类</b>：全屏闪光（白闪 → 暖色余晖）与点火/分离的小特效；</li>
 *   <li>{@link IcbmBlastFx} + {@link NukeCloudFx}：B-2 核航弹的橙色地爆蘑菇云；</li>
 *   <li>{@link IcbmAirburstFx}：洲际导弹的灰褐浓烟粒子蘑菇云。</li>
 * </ul>
 *
 * <p>旧版本把「一把粒子 + 一根细烟柱」写在本类里，观感零碎；现已整体迁到
 * {@link IcbmBlastFx}，这里只留屏幕级表现。
 */
public final class IcbmFlash {

    /** 漂白持续 tick（旧单闪；现仅作 B-2 路径的时长）。 */
    private static final int FLASH_TICKS = 3;
    /** 橙红余晖持续 tick。 */
    private static final int AFTERGLOW_TICKS = 55;

    // ---- 洲际导弹核爆的「双闪」（double flash，2026-12-06）----
    //
    // 真实核爆的光输出是两条脉冲：10 ms 级的第一闪（爆心冲击波尚未遮断视线，
    // 极亮极短）→ 数十 ms 的暗谷（冲击波前沿变成不透明壳层，把光挡住）
    // → 数百 ms~数秒的第二闪（壳层被推开、火球表面持续辐射）。单闪看起来
    // 像「一个闪光弹」，双闪才是核爆的辨认特征。
    // 1 tick = 50 ms，因此按 tick 近似：t0 第一闪、t1~2 暗谷、t2~40 第二闪。
    private static final int ICBM_FLASH_PEAK = 1;
    private static final int ICBM_FLASH_TROUGH_END = 3;
    private static final int ICBM_SECOND_END = 42;

    /** 暖色地爆（B-2 核航弹）。 */
    private static final int KIND_NUKE = 0;
    /** 冷色空爆（洲际导弹）。 */
    private static final int KIND_ICBM = 1;

    private static int flashAge = -1;
    private static int flashKind = KIND_NUKE;

    /** 筒口点火。 */
    public static void onLaunch(double x, double y, double z) {
        Minecraft mc = Minecraft.getInstance();
        Level level = mc.level;
        if (level == null) {
            return;
        }
        level.addParticle(ParticleTypes.FLASH, x, y, z, 0.0D, 0.0D, 0.0D);
        for (int i = 0; i < 24; i++) {
            double a = level.random.nextDouble() * Math.PI * 2.0D;
            double r = 0.4D + level.random.nextDouble() * 1.2D;
            level.addParticle(ParticleTypes.CLOUD,
                    x + Math.cos(a) * r, y - 0.5D, z + Math.sin(a) * r,
                    Math.cos(a) * 0.45D, 0.18D, Math.sin(a) * 0.45D);
        }
        level.playLocalSound(x, y, z, SoundEvents.FIREWORK_ROCKET_LAUNCH,
                SoundSource.NEUTRAL, 4.0F, 0.55F, false);
    }

    /** 助推器分离。 */
    public static void onStage(double x, double y, double z) {
        Minecraft mc = Minecraft.getInstance();
        Level level = mc.level;
        if (level == null) {
            return;
        }
        for (int i = 0; i < 10; i++) {
            level.addParticle(ParticleTypes.CLOUD,
                    x + (level.random.nextDouble() - 0.5D) * 2.0D,
                    y + (level.random.nextDouble() - 0.5D) * 2.0D,
                    z + (level.random.nextDouble() - 0.5D) * 2.0D,
                    0.0D, 0.03D, 0.0D);
        }
    }

    /**
     * 核爆：触发全屏闪光 + 分层烟云演出。
     *
     * @param radius 核爆方块破坏半径（{@code IcbmEventPayload} 携带），用于碎块散布范围
     */
    public static void onDetonate(double x, double y, double z, float radius) {
        flashAge = 0;
        flashKind = KIND_NUKE;
        IcbmBlastFx.spawn(x, y, z, radius);
        NukeCloudFx.spawn(x, y, z, radius);
    }

    /**
     * 洲际导弹核爆：浓烟粒子蘑菇云（火球 → 浓烟柱 → 伞盖 → 落灰）。
     *
     * <p>与 B-2 核航弹故意分开：B-2 走自研体积云的 {@link #onDetonate}，
     * 这里改用大量原版烟雾粒子的 {@link IcbmAirburstFx}，更接近真实核爆的灰褐浓烟。
     */
    public static void onIcbmDetonate(double x, double y, double z, float radius) {
        flashAge = 0;
        flashKind = KIND_ICBM;
        IcbmAirburstFx.spawn(x, y, z, radius);
    }

    /** 每客户端 tick：推进闪光计时。 */
    public static void tick() {
        if (flashAge >= 0) {
            flashAge++;
            if (flashAge > AFTERGLOW_TICKS) {
                flashAge = -1;
            }
        }
    }

    /** 全屏闪光叠加层（最后绘制）。 */
    public static void renderOverlay(GuiGraphics gg, float tickDelta) {
        if (flashAge < 0) {
            return;
        }
        int w = gg.guiWidth();
        int h = gg.guiHeight();
        if (flashKind == KIND_ICBM) {
            renderIcbmFlash(gg, w, h, tickDelta);
            return;
        }
        if (flashAge <= FLASH_TICKS) {
            float k = 1.0F - flashAge / (float) FLASH_TICKS;
            int a = (int) (240.0F * Mth.clamp(k, 0.0F, 1.0F));
            gg.fill(0, 0, w, h, (a << 24) | 0x00FFFFFF);
        } else {
            float k = 1.0F - (flashAge - FLASH_TICKS) / (float) (AFTERGLOW_TICKS - FLASH_TICKS);
            int a = (int) (72.0F * Mth.clamp(k, 0.0F, 1.0F));
            gg.fill(0, 0, w, h, (a << 24) | 0x00FFB060);
        }
    }

    /**
     * 洲际导弹核爆的<b>双闪</b>曲线（含 tickDelta 的帧内插值，60fps 下不会只剩
     * 「一帧白、一帧暗」的台阶）。
     *
     * <p>三段：第一闪（白，极亮极短）→ 暗谷（冲击波壳层遮挡，亮度掉到 1/8）
     * → 第二闪（暖白，长尾衰减）→ 最后并入余晖。
     */
    private static void renderIcbmFlash(GuiGraphics gg, int w, int h, float tickDelta) {
        float t = flashAge + Mth.clamp(tickDelta, 0.0F, 1.0F);

        // 第一闪：0 → ICBM_FLASH_PEAK 线性冲到 255，然后 1 tick 内落到谷底
        if (t <= ICBM_FLASH_PEAK) {
            int a = (int) (255.0F * Mth.clamp(t / ICBM_FLASH_PEAK, 0.32F, 1.0F));
            gg.fill(0, 0, w, h, (a << 24) | 0x00FFFFFF);
            return;
        }
        if (t <= ICBM_FLASH_TROUGH_END) {
            // 暗谷：从 255 快速掉到 ~30（冲击波前沿的透明壳层遮断辐射）
            float k = (t - ICBM_FLASH_PEAK) / (ICBM_FLASH_TROUGH_END - ICBM_FLASH_PEAK);
            int a = (int) Mth.lerp(k, 255.0F, 30.0F);
            gg.fill(0, 0, w, h, (a << 24) | 0x00FFF4E6);
            return;
        }
        if (t <= ICBM_SECOND_END) {
            // 第二闪：3 tick 内冲到 190（低于第一闪，但持续更久），再指数式衰减
            float k = (t - ICBM_FLASH_TROUGH_END)
                    / (ICBM_SECOND_END - ICBM_FLASH_TROUGH_END);
            float rise = Mth.clamp(k / 0.10F, 0.0F, 1.0F);
            float a = (30.0F + 160.0F * rise) * (float) Math.exp(-k * 3.4D);
            gg.fill(0, 0, w, h, (((int) Mth.clamp(a, 0.0F, 255.0F)) << 24) | 0x00FFF0DC);
            return;
        }
        // 尾段：暖白余晖并入正常天空（比单闪的余晖暗，避免长时间糊屏）
        float k = Mth.clamp((t - ICBM_SECOND_END)
                / (float) (AFTERGLOW_TICKS - ICBM_SECOND_END), 0.0F, 1.0F);
        int a = (int) (52.0F * (1.0F - k) * (1.0F - k));
        if (a > 0) {
            gg.fill(0, 0, w, h, (a << 24) | 0x00FFD2A8);
        }
    }

    private IcbmFlash() {
    }
}
