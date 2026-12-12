package chinese.steel.com.client.fx;

import chinese.steel.com.entity.ImpactSurface;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * <b>弹着特效</b>（子弹命中方块 / 实体表面）。
 *
 * <h2>为什么以前「打在地上没反应」</h2>
 * 旧实现全部是服务端 {@code sendParticles}：{@code ServerLevel.sendParticles} 内部是
 * {@code closerToCenterThan(pos, 32.0)} —— <b>32 格外的玩家一个粒子都收不到</b>，
 * 而机炮交战 100~960 格、近防炮 180 格。现在服务端只发一条 {@code WeaponFxPayload}
 * 记录（命中点 / 法线 / 表面类 / 口径），演出全部在客户端按距离做 LOD。
 *
 * <h2>按表面分档</h2>
 * <table border="1">
 *   <tr><th>表面</th><th>尘土</th><th>碎块</th><th>火花</th></tr>
 *   <tr><td>泥土 / 沙</td><td>3 团沿法线</td><td>4</td><td>—</td></tr>
 *   <tr><td>石头</td><td>2</td><td>5</td><td>3</td></tr>
 *   <tr><td>金属</td><td>1</td><td>2</td><td>10（沿法线半球反弹）</td></tr>
 *   <tr><td>木头</td><td>2</td><td>4</td><td>—</td></tr>
 *   <tr><td>玻璃 / 雪</td><td>1 / 3</td><td>5 / 2</td><td>—</td></tr>
 *   <tr><td>软质</td><td>—</td><td>2</td><td>—</td></tr>
 *   <tr><td>水</td><td>水雾上冲</td><td>—</td><td>—</td></tr>
 * </table>
 * 通用：命中点 2 tick 白热闪 + 焦痕贴花（{@link ScorchDecalFx}）。
 *
 * <h2>性能</h2>
 * 机炮 20 发/秒：稳态约 30~150 个自绘粒子 + 原版碎块粒子（客户端本地生成，不受 32 格限制）。
 * 距离 &gt;96 格只留 1 团尘与半数碎块，&gt;192 格只留闪光；粒子池高于 2400 时只出闪光。
 */
public final class ImpactFx {

    /** 超过该距离降级：1 团尘 + 半数碎块/火花。 */
    private static final double LOD_MID = 96.0D;
    /** 超过该距离只留闪光。 */
    private static final double LOD_FAR = 192.0D;
    /** 超过该距离整条事件丢弃（只留一个亮点都看不清）。 */
    private static final double LOD_SKIP = 288.0D;
    /** 粒子池高于此值时只出闪光（多机同时开火时的保险丝）。 */
    private static final int BUDGET_HIGH = 2400;

    // ---- 本地预测弹着去重 ----
    // 驾驶员（以及收到开火事件的附近玩家）的客户端曳光撞方块时会**本地立刻**出一份弹着，
    // 服务端随后还会把同一发子弹的弹着事件发过来 —— 两份叠在一起就是双倍特效。
    // 这里记最近若干个本地预测点，服务端事件若在 1.2 格 / 8 tick 内命中同一点就丢弃。
    private static final int RECENT = 16;
    private static final double DEDUP_DIST_SQR = 1.2D * 1.2D;
    private static final float DEDUP_TICKS = 8.0F;
    private static final float[] RECENT_X = new float[RECENT];
    private static final float[] RECENT_Y = new float[RECENT];
    private static final float[] RECENT_Z = new float[RECENT];
    private static final float[] RECENT_T = new float[RECENT];
    private static int recentCursor;
    /** 本地单调时钟（tick）：只用于去重的相对年龄，跨世界不重置也无妨。 */
    private static float clock;

    /** 每渲染帧推进本地时钟（由 {@code WeaponFxClient} 统一驱动）。 */
    public static void advance(float dt) {
        clock += dt;
    }

    /**
     * 本地预测弹着（客户端曳光撞方块时调用）：零延迟，且记入去重表。
     *
     * @see #spawn 服务端事件入口
     */
    public static void spawnLocal(double x, double y, double z,
                                  double nx, double ny, double nz,
                                  byte surface, float caliber) {
        RECENT_X[recentCursor] = (float) x;
        RECENT_Y[recentCursor] = (float) y;
        RECENT_Z[recentCursor] = (float) z;
        RECENT_T[recentCursor] = clock;
        recentCursor = (recentCursor + 1) % RECENT;
        emit(x, y, z, nx, ny, nz, surface, caliber);
    }

    private static boolean recentlyPredicted(double x, double y, double z) {
        for (int i = 0; i < RECENT; i++) {
            if (clock - RECENT_T[i] > DEDUP_TICKS) {
                continue;
            }
            double dx = RECENT_X[i] - x;
            double dy = RECENT_Y[i] - y;
            double dz = RECENT_Z[i] - z;
            if (dx * dx + dy * dy + dz * dz <= DEDUP_DIST_SQR) {
                return true;
            }
        }
        return false;
    }

    /**
     * 一次弹着（服务端事件入口）。
     *
     * @param nx,ny,nz 命中面法线（单位向量）；命中实体时传反弹方向
     * @param surface  {@link ImpactSurface} 的 byte 值
     * @param caliber  口径系数（1.0 = 20mm，1.5 = 30mm）
     */
    public static void spawn(double x, double y, double z,
                             double nx, double ny, double nz,
                             byte surface, float caliber) {
        if (recentlyPredicted(x, y, z)) {
            return;
        }
        emit(x, y, z, nx, ny, nz, surface, caliber);
    }

    private static void emit(double x, double y, double z,
                             double nx, double ny, double nz,
                             byte surface, float caliber) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            return;
        }
        double dist = mc.player == null ? 0.0D
                : Math.sqrt(mc.player.distanceToSqr(x, y, z));
        if (dist > LOD_SKIP) {
            return;
        }
        RandomSource rnd = level.random;
        float c = Mth.clamp(caliber, 0.6F, 2.0F);

        // ---- 命中点白热闪：所有档位都画（远处也能读出「打到了」）----
        // ⚠️ 尺寸按 flare_glow 的实际衰减放大（alpha 均值 33/255，约 24% 半径处才半亮），
        //    否则「贴图半径 = 可见半径」的实际可见范围只有 1/4。
        FxParticles.add(FxParticles.glow(x + nx * 0.05D, y + ny * 0.05D, z + nz * 0.05D,
                0.0D, 0.0D, 0.0D, 2.0F, 0.50F * c, 0.95F * c,
                0xFFFFFF, 0xFFD9A0, 0.9F));
        if (dist > LOD_FAR || FxParticles.size() > BUDGET_HIGH) {
            return;
        }

        // ---- 水：入水即熄，只有水雾与水花 ----
        if (surface == ImpactSurface.WATER) {
            for (int i = 0; i < 3; i++) {
                FxParticles.P p = FxParticles.add(FxParticles.smoke(
                        x + (rnd.nextDouble() - 0.5D) * 0.2D, y + 0.1D,
                        z + (rnd.nextDouble() - 0.5D) * 0.2D,
                        (rnd.nextDouble() - 0.5D) * 0.06D,
                        0.18D + rnd.nextDouble() * 0.14D,
                        (rnd.nextDouble() - 0.5D) * 0.06D,
                        10.0F + rnd.nextFloat() * 6.0F, 0.10F * c, 0.42F * c,
                        0xD8ECF8, 0xBFD8E6, 0.55F));
                p.gravity = 0.05F;
                p.drag = 0.92F;
            }
            level.addParticle(ParticleTypes.SPLASH, x, y + 0.1D, z, 0.0D, 0.05D, 0.0D);
            return;
        }

        boolean mid = dist > LOD_MID;
        int smokeN;
        int debrisN;
        int sparkN;
        switch (surface) {
            case ImpactSurface.DIRT, ImpactSurface.SAND -> {
                smokeN = 3;
                debrisN = 4;
                sparkN = 0;
            }
            case ImpactSurface.STONE -> {
                smokeN = 2;
                debrisN = 5;
                sparkN = 3;
            }
            case ImpactSurface.METAL -> {
                smokeN = 1;
                debrisN = 2;
                sparkN = 10;
            }
            case ImpactSurface.WOOD -> {
                smokeN = 2;
                debrisN = 4;
                sparkN = 0;
            }
            case ImpactSurface.GLASS -> {
                smokeN = 1;
                debrisN = 5;
                sparkN = 0;
            }
            case ImpactSurface.SNOW -> {
                smokeN = 3;
                debrisN = 2;
                sparkN = 0;
            }
            case ImpactSurface.SOFT -> {
                smokeN = 0;
                debrisN = 2;
                sparkN = 0;
            }
            default -> {
                // UNKNOWN：命中实体（生物 / 载具），少量尘 + 火花
                smokeN = 1;
                debrisN = 0;
                sparkN = 4;
            }
        }
        if (mid) {
            smokeN = Math.min(1, smokeN);
            debrisN /= 2;
            sparkN /= 2;
        }

        int dust = ImpactSurface.dustRgb(surface);
        int dustDark = darken(dust, 0.65F);

        // ---- 尘土：沿法线逐团排开（一次喷一团看起来是一坨，排开才有「撞击抛射」）----
        for (int i = 0; i < smokeN; i++) {
            double off = 0.08D + 0.14D * i;
            double sp = 0.10D + rnd.nextDouble() * 0.10D;
            FxParticles.P p = FxParticles.add(FxParticles.smoke(
                    x + nx * off, y + ny * off, z + nz * off,
                    nx * sp + (rnd.nextDouble() - 0.5D) * 0.05D,
                    ny * sp + 0.03D + (rnd.nextDouble() - 0.5D) * 0.05D,
                    nz * sp + (rnd.nextDouble() - 0.5D) * 0.05D,
                    12.0F + rnd.nextFloat() * 10.0F, 0.30F * c, 1.00F * c,
                    dust, dustDark, 0.60F));
            p.drag = 0.88F;
            p.gravity = 0.004F;
            p.fadeIn = 0.10F;
        }

        // ---- 碎块：真实方块状态（客户端本地生成，不受 32 格广播限制）----
        if (debrisN > 0) {
            BlockState state = blockAt(level, x - nx * 0.2D, y - ny * 0.2D, z - nz * 0.2D);
            for (int i = 0; i < debrisN; i++) {
                double sp = 0.12D + rnd.nextDouble() * 0.18D;
                level.addParticle(new BlockParticleOption(ParticleTypes.BLOCK, state),
                        x + nx * 0.05D, y + ny * 0.05D, z + nz * 0.05D,
                        nx * sp + (rnd.nextDouble() - 0.5D) * 0.12D,
                        ny * sp + 0.06D + (rnd.nextDouble() - 0.5D) * 0.12D,
                        nz * sp + (rnd.nextDouble() - 0.5D) * 0.12D);
            }
        }

        // ---- 火花：沿法线半球反弹，带重力与速度拉伸 ----
        for (int i = 0; i < sparkN; i++) {
            double[] d = randomUnit(rnd);
            double dot = d[0] * nx + d[1] * ny + d[2] * nz;
            if (dot < 0.0D) {
                d[0] -= 2.0D * dot * nx;
                d[1] -= 2.0D * dot * ny;
                d[2] -= 2.0D * dot * nz;
            }
            double sp = 0.18D + rnd.nextDouble() * 0.35D;
            FxParticles.P p = FxParticles.add(FxParticles.glow(
                    x + nx * 0.05D, y + ny * 0.05D, z + nz * 0.05D,
                    d[0] * sp, d[1] * sp, d[2] * sp,
                    6.0F + rnd.nextFloat() * 8.0F, 0.30F * c, 0.12F,
                    0xFFF0B8, 0xFF6A20, 1.0F));
            p.gravity = 0.04F;
            p.drag = 0.95F;
            p.stretch = true;
            p.stretchLen = 1.5F;
        }

        // ---- 焦痕贴花（水/软质表面不留痕）----
        if (surface != ImpactSurface.SOFT && surface != ImpactSurface.UNKNOWN) {
            ScorchDecalFx.spawn(x, y, z, nx, ny, nz, 0.30F * c, 0.55F);
        }
    }

    /** 取命中面后方的方块状态（碎块用）；区块未加载时退泥土。 */
    private static BlockState blockAt(ClientLevel level, double x, double y, double z) {
        BlockPos pos = BlockPos.containing(x, y, z);
        if (!level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return Blocks.DIRT.defaultBlockState();
        }
        BlockState state = level.getBlockState(pos);
        return state.isAir() ? Blocks.DIRT.defaultBlockState() : state;
    }

    private static int darken(int rgb, float k) {
        int r = Mth.clamp(Math.round(((rgb >> 16) & 0xFF) * k), 0, 255);
        int g = Mth.clamp(Math.round(((rgb >> 8) & 0xFF) * k), 0, 255);
        int b = Mth.clamp(Math.round((rgb & 0xFF) * k), 0, 255);
        return (r << 16) | (g << 8) | b;
    }

    private static double[] randomUnit(RandomSource rnd) {
        double u = rnd.nextDouble() * 2.0D - 1.0D;
        double a = rnd.nextDouble() * Math.PI * 2.0D;
        double s = Math.sqrt(Math.max(0.0D, 1.0D - u * u));
        return new double[]{s * Math.cos(a), u, s * Math.sin(a)};
    }

    private ImpactFx() {
    }
}
