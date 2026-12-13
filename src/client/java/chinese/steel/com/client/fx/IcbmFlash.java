package chinese.steel.com.client.fx;

import chinese.steel.com.entity.IcbmMissileEntity;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.joml.Vector3f;

import java.util.List;

/**
 * 客户端核爆 / 点火演出入口（服务端只发一次事件包）。
 *
 * 职责拆分：
 * - 本类：全屏闪光（白闪 → 暖色余晖）与点火/分离的小特效；
 * - {@link IcbmBlastFx} + {@link NukeCloudFx}：B-2 核航弹的橙色地爆蘑菇云；
 * - {@link IcbmAirburstFx}：洲际导弹的灰褐浓烟粒子蘑菇云；
 * - {@link IcbmBurstFx}：洲际导弹空爆的体积云 + 冲击波壳。
 *
 * 2026-12-13：全屏漂白按「玩家是否朝向爆点」缩放（{@link #flashFacing}），背对时只剩三成 ——
 * 旧实现无论朝哪都满屏白，「转头躲闪光」这个核爆最本能的反应在画面上完全无效。
 *
 * 旧版本把「一把粒子 + 一根细烟柱」写在本类里，观感零碎；现已整体迁到 {@link IcbmBlastFx}，这里只留屏幕级表现。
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
    /** 爆心（世界坐标）：全屏漂白按「玩家是否朝向爆点」缩放，需要方向。 */
    private static double blastX;
    private static double blastY;
    private static double blastZ;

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

    /**
     * 助推器分离：沿弹轴垂直方向炸开的环形烟/气团 + 残留推进剂燃尽的小火舌。
     *
     * 旧实现只撒 10 个 CLOUD 且各向同性，在竖直上升的弹体边上读成「一团棉花」。
     * 分离环必须垂直于飞行轴：先取最近那发导弹的同步朝向做轴（拿不到就退化为竖直上升），
     * 再在轴的垂面上均布，速度朝外并带一点向后的分量（分离后助推器继续惯性前冲）。
     */
    public static void onStage(double x, double y, double z) {
        Minecraft mc = Minecraft.getInstance();
        Level level = mc.level;
        if (level == null) {
            return;
        }
        Vec3 axis = new Vec3(0.0D, 1.0D, 0.0D);
        List<IcbmMissileEntity> near = level.getEntitiesOfClass(IcbmMissileEntity.class,
                new AABB(x - 12.0D, y - 12.0D, z - 12.0D, x + 12.0D, y + 12.0D, z + 12.0D));
        if (!near.isEmpty()) {
            IcbmMissileEntity m = near.get(0);
            Vec3 d = IcbmMissileEntity.dirFromRot(m.getYRot(), m.getXRot());
            if (d.lengthSqr() > 1.0E-6D) {
                axis = d.normalize();
            }
        }
        Vec3 hint = Math.abs(axis.y) > 0.95D ? new Vec3(1.0D, 0.0D, 0.0D) : new Vec3(0.0D, 1.0D, 0.0D);
        Vec3 u = axis.cross(hint).normalize();
        Vec3 v = axis.cross(u).normalize();
        RandomSource rnd = level.random;

        // 分离环：16 个烟团垂直于轴外扩，环径 3 格
        for (int i = 0; i < 16; i++) {
            double ang = Math.PI * 2.0D * (i / 16.0D) + rnd.nextDouble() * 0.18D;
            Vec3 radial = u.scale(Math.cos(ang)).add(v.scale(Math.sin(ang)));
            double r = 1.1D + rnd.nextDouble() * 0.8D;
            level.addParticle(ParticleTypes.CLOUD,
                    x + radial.x * r, y + radial.y * r, z + radial.z * r,
                    radial.x * 0.85D - axis.x * 0.20D,
                    radial.y * 0.85D - axis.y * 0.20D,
                    radial.z * 0.85D - axis.z * 0.20D);
        }
        // 冷气爆开的白雾：分离螺栓（Pyro）产生的快速膨胀气团
        for (int i = 0; i < 6; i++) {
            level.addParticle(ParticleTypes.POOF,
                    x + (rnd.nextDouble() - 0.5D) * 1.6D,
                    y + (rnd.nextDouble() - 0.5D) * 1.6D,
                    z + (rnd.nextDouble() - 0.5D) * 1.6D,
                    (rnd.nextDouble() - 0.5D) * 0.9D, 0.03D,
                    (rnd.nextDouble() - 0.5D) * 0.9D);
        }
        // 残留推进剂燃尽：向后（-axis）吐出几簇短火舌
        for (int i = 0; i < 7; i++) {
            double r = rnd.nextDouble() * 0.9D;
            double ang = rnd.nextDouble() * Math.PI * 2.0D;
            Vec3 radial = u.scale(Math.cos(ang) * r).add(v.scale(Math.sin(ang) * r));
            level.addParticle(ParticleTypes.FLAME,
                    x + radial.x - axis.x * 0.6D,
                    y + radial.y - axis.y * 0.6D,
                    z + radial.z - axis.z * 0.6D,
                    radial.x * 0.25D - axis.x * 0.35D,
                    radial.y * 0.25D - axis.y * 0.35D,
                    radial.z * 0.25D - axis.z * 0.35D);
        }
        level.playLocalSound(x, y, z, SoundEvents.FIREWORK_ROCKET_BLAST,
                SoundSource.NEUTRAL, 3.0F, 0.75F, false);
    }

    /**
     * 核爆：触发全屏闪光 + 分层烟云演出。
     * @param radius 核爆方块破坏半径（{@code IcbmEventPayload} 携带），用于碎块散布范围
     */
    public static void onDetonate(double x, double y, double z, float radius) {
        flashAge = 0;
        flashKind = KIND_NUKE;
        blastX = x;
        blastY = y;
        blastZ = z;
        IcbmBlastFx.spawn(x, y, z, radius);
        NukeCloudFx.spawn(x, y, z, radius);
    }

    /**
     * 洲际导弹核爆：浓烟粒子蘑菇云（火球 → 浓烟柱 → 伞盖 → 落灰）。
     *
     * 与 B-2 核航弹故意分开：B-2 走自研体积云的 {@link #onDetonate}，这里改用大量原版烟雾粒子的 {@link IcbmAirburstFx}，更接近真实核爆的灰褐浓烟。
     */
    public static void onIcbmDetonate(double x, double y, double z, float radius) {
        flashAge = 0;
        flashKind = KIND_ICBM;
        blastX = x;
        blastY = y;
        blastZ = z;
        // 粒子层（颗粒感/落灰/闪电）与体积层（轮廓/光影）同时起：粒子先画、
        // 体积烟后叠，近场才不会只剩一团糊掉的灰。
        IcbmAirburstFx.spawn(x, y, z, radius);
        IcbmBurstFx.spawn(x, y, z, radius);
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
     * 洲际导弹核爆的双闪曲线（含 tickDelta 的帧内插值，60fps 下不会只剩「一帧白、一帧暗」的台阶）。
     *
     * 三段：第一闪（白，极亮极短）→ 暗谷（冲击波壳层遮挡，亮度掉到 1/8） → 第二闪（暖白，长尾衰减）→ 最后并入余晖。
     */
    private static void renderIcbmFlash(GuiGraphics gg, int w, int h, float tickDelta) {
        float t = flashAge + Mth.clamp(tickDelta, 0.0F, 1.0F);
        // 朝向系数：背对爆点时整屏漂白只剩三成 —— 旧实现无论朝哪都是满屏白，
        // 「转头躲闪光」这个核爆最本能的反应在画面上完全无效。
        float face = flashFacing(tickDelta);

        // 第一闪：0 → ICBM_FLASH_PEAK 线性冲到 255，然后 1 tick 内落到谷底
        if (t <= ICBM_FLASH_PEAK) {
            int a = (int) (255.0F * Mth.clamp(t / ICBM_FLASH_PEAK, 0.32F, 1.0F) * face);
            gg.fill(0, 0, w, h, (a << 24) | 0x00FFFFFF);
            return;
        }
        if (t <= ICBM_FLASH_TROUGH_END) {
            // 暗谷：从 255 快速掉到 ~30（冲击波前沿的透明壳层遮断辐射）
            float k = (t - ICBM_FLASH_PEAK) / (ICBM_FLASH_TROUGH_END - ICBM_FLASH_PEAK);
            int a = (int) (Mth.lerp(k, 255.0F, 30.0F) * face);
            gg.fill(0, 0, w, h, (a << 24) | 0x00FFF4E6);
            return;
        }
        if (t <= ICBM_SECOND_END) {
            // 第二闪：3 tick 内冲到 190（低于第一闪，但持续更久），再指数式衰减
            float k = (t - ICBM_FLASH_TROUGH_END)
                    / (ICBM_SECOND_END - ICBM_FLASH_TROUGH_END);
            float rise = Mth.clamp(k / 0.10F, 0.0F, 1.0F);
            float a = (30.0F + 160.0F * rise) * (float) Math.exp(-k * 3.4D) * face;
            gg.fill(0, 0, w, h, (((int) Mth.clamp(a, 0.0F, 255.0F)) << 24) | 0x00FFF0DC);
            return;
        }
        // 尾段：暖白余晖并入正常天空（比单闪的余晖暗，避免长时间糊屏）
        float k = Mth.clamp((t - ICBM_SECOND_END)
                / (float) (AFTERGLOW_TICKS - ICBM_SECOND_END), 0.0F, 1.0F);
        int a = (int) (52.0F * (1.0F - k) * (1.0F - k) * face);
        if (a > 0) {
            gg.fill(0, 0, w, h, (a << 24) | 0x00FFD2A8);
        }
    }

    /**
     * 全屏漂白的方向系数：视线越对着爆点越亮，背对时压到 0.3。
     *
     * 用相机四元数把 (0,0,-1) 旋到世界空间得到视线方向（与 {@code Camera.rotation()} 同源，
     * 不依赖实体 yaw 插值），再与「相机→爆心」单位向量点乘。
     */
    private static float flashFacing(float tickDelta) {
        Minecraft mc = Minecraft.getInstance();
        Camera cam = mc.gameRenderer.getMainCamera();
        Vec3 eye = cam.getPosition();
        double dx = blastX - eye.x;
        double dy = blastY - eye.y;
        double dz = blastZ - eye.z;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1.0E-4D) {
            return 1.0F;
        }
        Vector3f look = cam.rotation().transform(new Vector3f(0.0F, 0.0F, -1.0F));
        double dot = (dx * look.x + dy * look.y + dz * look.z) / len;
        return (float) Mth.clamp(0.30D + 0.70D * Math.max(dot, 0.0D), 0.0D, 1.0D);
    }

    private IcbmFlash() {
    }
}
