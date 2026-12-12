package chinese.steel.com.client.fx;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * <b>B-2 核航弹地爆分层演出</b>（纯客户端，服务端只发一次 {@code EV_DETONATE}）。
 *
 * <p>洲际导弹不再走这里：它使用 {@link IcbmAirburstFx} 的冷色空爆
 * （{@code EV_DETONATE_ICBM}），避免和核航弹的橙色蘑菇云完全一样。
 *
 * <p>旧实现的问题是「一次性撒一把粒子」：t=0 生成 40 个粒子就结束，之后只有一根
 * 细烟柱往上飘，所以看起来零碎。这里改成<b>分层 + 时序</b>：
 * <table border="1">
 *   <tr><th>层</th><th>tick</th><th>内容</th></tr>
 *   <tr><td>闪光</td><td>0~4</td><td>全屏漂白（{@link IcbmFlash}）</td></tr>
 *   <tr><td>火球</td><td>0~26</td><td>球壳内持续喷发 FLAME/LAVA/SMOKE，半径 2.5→8</td></tr>
 *   <tr><td>冲击波</td><td>0~70</td><td>贴地白尘环，半径 6→56 格，速度随距离衰减</td></tr>
 *   <tr><td>柱身</td><td>4~150</td><td>沿高度均匀喷 CAMPFIRE_COSY_SMOKE，形成连续烟柱</td></tr>
 *   <tr><td>云顶</td><td>55~205</td><td>圆环扩张到 50 格，形成伞状云</td></tr>
 *   <tr><td>碎块</td><td>8~110</td><td>取爆心附近真实方块状态的 BLOCK 粒子抛物线抛射</td></tr>
 *   <tr><td>余烬</td><td>30~250</td><td>ASH 飘落 + 地面零星火苗</td></tr>
 * </table>
 *
 * <p>性能：单次演出约 2.2k 粒子 / 13 秒（峰值同屏 ~700）；玩家距爆心 &gt;220 格时
 * 发射量降到 1/3；同时最多保留 4 场演出。
 */
public final class IcbmBlastFx {

    /** 单场演出总时长（tick）。 */
    private static final int LIFE = 260;
    /** 同屏最多同时存在的演出数量（连发时防止爆粒子）。 */
    private static final int MAX_BLASTS = 4;
    /** 超过该距离只发 1/3 粒子（远处本来就看不清细节）。 */
    private static final double FAR_DIST = 220.0D;
    /** 粒子密度系数：1.8 → 单场约 4.8k 粒子（峰值同屏 ~1.4k）。 */
    private static final double DENSITY = 1.8D;

    private static final List<Blast> BLASTS = new ArrayList<>();

    /** 引爆时调用（客户端）。 */
    public static void spawn(double x, double y, double z, float radius) {
        if (BLASTS.size() >= MAX_BLASTS) {
            BLASTS.remove(0);
        }
        BLASTS.add(new Blast(x, y, z, radius));
    }

    /** 每客户端 tick 推进所有演出。 */
    public static void tick() {
        if (BLASTS.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            BLASTS.clear();
            return;
        }
        Iterator<Blast> it = BLASTS.iterator();
        while (it.hasNext()) {
            Blast b = it.next();
            if (b.age >= LIFE) {
                it.remove();
                continue;
            }
            emit(level, b);
            b.age++;
        }
    }

    private static void emit(ClientLevel level, Blast b) {
        int t = b.age;
        RandomSource rnd = level.random;
        Minecraft mc = Minecraft.getInstance();
        boolean far = mc.player == null
                || mc.player.distanceToSqr(b.x, b.y, b.z) > FAR_DIST * FAR_DIST;
        int scale = far ? 3 : 1;

        // ---------------- 火球（0~26）----------------
        if (t <= 26) {
            if (t == 0) {
                for (int i = 0; i < 5; i++) {
                    double ox = (rnd.nextDouble() - 0.5D) * 4.0D;
                    double oz = (rnd.nextDouble() - 0.5D) * 4.0D;
                    level.addParticle(ParticleTypes.EXPLOSION_EMITTER,
                            b.x + ox, b.y + 1.0D + rnd.nextDouble() * 2.0D, b.z + oz,
                            0.0D, 0.0D, 0.0D);
                }
                level.addParticle(ParticleTypes.FLASH, b.x, b.y + 3.0D, b.z, 0.0D, 0.0D, 0.0D);
                playBoom(level, b);
            }
            int n = count(t < 6 ? 16 : Math.max(4, 16 - t / 2), scale);
            double rr = 2.5D + t * 0.24D;
            for (int i = 0; i < n; i++) {
                double[] d = randomUnit(rnd);
                double r = rr * (0.35D + rnd.nextDouble() * 0.65D);
                double px = b.x + d[0] * r;
                double py = b.y + 1.2D + d[1] * r * 0.8D;
                double pz = b.z + d[2] * r;
                ParticleOptions p = t < 14
                        ? (rnd.nextFloat() < 0.55F ? ParticleTypes.FLAME
                        : (rnd.nextFloat() < 0.6F ? ParticleTypes.LAVA : ParticleTypes.LARGE_SMOKE))
                        : ParticleTypes.LARGE_SMOKE;
                level.addParticle(p, px, py, pz,
                        d[0] * 0.14D, 0.12D + rnd.nextDouble() * 0.10D, d[2] * 0.14D);
            }
        }

        // ---------------- 凝结环（0~42）：Wilson 云，现实中核爆初期的白色薄环 ----------------
        if (t <= 42) {
            double rr = (8.0D + t * 2.4D);
            int n = count(10, scale);
            for (int i = 0; i < n; i++) {
                double a = (Math.PI * 2.0D * i) / n + rnd.nextDouble() * 0.22D;
                double px = b.x + Math.cos(a) * rr;
                double pz = b.z + Math.sin(a) * rr;
                double gy = surface(level, px, pz, b.y);
                level.addParticle(ParticleTypes.CLOUD,
                        px, gy + 1.2D + rnd.nextDouble() * 1.2D, pz,
                        Math.cos(a) * 0.55D, 0.04D, Math.sin(a) * 0.55D);
            }
        }

        // ---------------- 基浪（0~120）：贴地向外翻滚的尘土环 ----------------
        if (t <= 120) {
            double rr = 18.0D + t * 0.85D;
            double decay = 1.0D - t / 145.0D;
            int n = count(8, scale);
            for (int i = 0; i < n; i++) {
                double a = rnd.nextDouble() * Math.PI * 2.0D;
                double px = b.x + Math.cos(a) * rr;
                double pz = b.z + Math.sin(a) * rr;
                double gy = surface(level, px, pz, b.y);
                level.addParticle(rnd.nextFloat() < 0.5F ? ParticleTypes.WHITE_ASH : ParticleTypes.CLOUD,
                        px, gy + 0.45D, pz,
                        Math.cos(a) * 0.30D * decay, 0.04D, Math.sin(a) * 0.30D * decay);
            }
        }

        // ---------------- 云内闪电（26~150）：蘑菇云内部的短促放电 ----------------
        if (t >= 26 && t <= 150 && t % 9 == 0) {
            for (int i = 0; i < 3; i++) {
                double a = rnd.nextDouble() * Math.PI * 2.0D;
                double r = b.radius * (0.8D + rnd.nextDouble() * 2.2D);
                double px = b.x + Math.cos(a) * r;
                double pz = b.z + Math.sin(a) * r;
                double py = b.y + 34.0D + rnd.nextDouble() * 30.0D;
                level.addParticle(ParticleTypes.FLASH, px, py, pz, 0.0D, 0.0D, 0.0D);
                for (int j = 0; j < 4; j++) {
                    level.addParticle(ParticleTypes.ELECTRIC_SPARK, px, py, pz,
                            (rnd.nextDouble() - 0.5D) * 2.2D,
                            (rnd.nextDouble() - 0.3D) * 2.2D,
                            (rnd.nextDouble() - 0.5D) * 2.2D);
                }
            }
        }

        // ---------------- 贴地冲击波（0~85，密度最大的一层）----------------
        if (t <= 85) {
            double rr = 6.0D + t * 0.72D;
            double decay = 1.0D - t / 105.0D;
            int n = count(14, scale);
            for (int i = 0; i < n; i++) {
                double a = (Math.PI * 2.0D * i) / n + rnd.nextDouble() * 0.12D;
                double px = b.x + Math.cos(a) * rr;
                double pz = b.z + Math.sin(a) * rr;
                double gy = surface(level, px, pz, b.y);
                level.addParticle(rnd.nextFloat() < 0.35F ? ParticleTypes.POOF : ParticleTypes.CLOUD,
                        px, gy + 0.35D, pz,
                        Math.cos(a) * 0.42D * decay, 0.05D, Math.sin(a) * 0.42D * decay);
            }
        }

        // ---------------- 柱身（4~150）----------------
        if (t >= 4 && t <= 150) {
            // 柱身升到 60 格封顶，正好落进云底（44~60），否则柱顶会从蘑菇头里穿出去
            double top = Math.min(60.0D, 4.0D + (t - 4) * 0.55D);
            int n = count(4, scale);
            for (int i = 0; i < n; i++) {
                double a = rnd.nextDouble() * Math.PI * 2.0D;
                double r = 2.2D + rnd.nextDouble() * 3.0D;
                level.addParticle(ParticleTypes.CAMPFIRE_COSY_SMOKE,
                        b.x + Math.cos(a) * r,
                        b.y + 1.5D + rnd.nextDouble() * top,
                        b.z + Math.sin(a) * r,
                        Math.cos(a) * 0.035D, 0.20D + rnd.nextDouble() * 0.12D,
                        Math.sin(a) * 0.035D);
            }
        }

        // ---------------- 伞状云顶（75~205，接在柱顶）----------------
        if (t >= 75 && t <= 205) {
            double capY = b.y + 44.0D + (t - 75) * 0.12D;
            double rr = 6.0D + (t - 75) * 0.34D;
            int n = count(5, scale);
            for (int i = 0; i < n; i++) {
                double a = rnd.nextDouble() * Math.PI * 2.0D;
                double r = rr * (0.78D + rnd.nextDouble() * 0.30D);
                level.addParticle(rnd.nextFloat() < 0.25F ? ParticleTypes.CLOUD : ParticleTypes.LARGE_SMOKE,
                        b.x + Math.cos(a) * r,
                        capY + (rnd.nextDouble() - 0.5D) * 5.0D,
                        b.z + Math.sin(a) * r,
                        Math.cos(a) * 0.16D, 0.02D, Math.sin(a) * 0.16D);
            }
        }

        // ---------------- 二次爆燃（32~44，局部小火球）----------------
        if (t >= 32 && t <= 44 && t % 4 == 0) {
            double a = rnd.nextDouble() * Math.PI * 2.0D;
            double r = rnd.nextDouble() * b.radius * 0.55D;
            double px = b.x + Math.cos(a) * r;
            double pz = b.z + Math.sin(a) * r;
            double py = surface(level, px, pz, b.y) + 0.6D;
            level.addParticle(ParticleTypes.EXPLOSION, px, py, pz, 0.0D, 0.0D, 0.0D);
            for (int i = 0; i < 6; i++) {
                level.addParticle(ParticleTypes.LAVA, px, py, pz,
                        (rnd.nextDouble() - 0.5D) * 0.5D, 0.25D, (rnd.nextDouble() - 0.5D) * 0.5D);
            }
        }

        // ---------------- 抛射碎块（8~110）----------------
        if (t >= 8 && t <= 110 && !far) {
            BlockState debris = debrisState(level, b, rnd);
            for (int i = 0; i < 5; i++) {
                double a = rnd.nextDouble() * Math.PI * 2.0D;
                double r = 7.0D + rnd.nextDouble() * 7.0D;
                double px = b.x + Math.cos(a) * r;
                double pz = b.z + Math.sin(a) * r;
                level.addParticle(new BlockParticleOption(ParticleTypes.BLOCK, debris),
                        px, surface(level, px, pz, b.y) + 1.0D, pz,
                        Math.cos(a) * (0.25D + rnd.nextDouble() * 0.25D),
                        0.55D + rnd.nextDouble() * 0.35D,
                        Math.sin(a) * (0.25D + rnd.nextDouble() * 0.25D));
            }
        }

        // ---------------- 余烬 / 灰烬（30~250）----------------
        if (t >= 30 && t <= 250) {
            double a = rnd.nextDouble() * Math.PI * 2.0D;
            double r = rnd.nextDouble() * b.radius * 1.6D;
            double px = b.x + Math.cos(a) * r;
            double pz = b.z + Math.sin(a) * r;
            level.addParticle(rnd.nextBoolean() ? ParticleTypes.ASH : ParticleTypes.WHITE_ASH,
                    px, surface(level, px, pz, b.y) + 2.0D + rnd.nextDouble() * 12.0D, pz,
                    0.0D, -0.015D, 0.0D);
        }
        if (t >= 60 && t <= 220 && t % 3 == 0) {
            double a = rnd.nextDouble() * Math.PI * 2.0D;
            double r = rnd.nextDouble() * b.radius * 0.8D;
            double px = b.x + Math.cos(a) * r;
            double pz = b.z + Math.sin(a) * r;
            level.addParticle(ParticleTypes.SMALL_FLAME, px,
                    surface(level, px, pz, b.y) + 0.2D, pz, 0.0D, 0.02D, 0.0D);
        }

        // ---------------- 弹坑余火（20~240）：让爆心持续发亮，避免"炸完就空" ----------------
        if (t >= 20 && t <= 240 && (t & 1) == 0) {
            double a = rnd.nextDouble() * Math.PI * 2.0D;
            double r = b.radius * (0.25D + rnd.nextDouble() * 0.85D);
            double px = b.x + Math.cos(a) * r;
            double pz = b.z + Math.sin(a) * r;
            double gy = surface(level, px, pz, b.y);
            level.addParticle(rnd.nextFloat() < 0.55F ? ParticleTypes.FLAME : ParticleTypes.LAVA,
                    px, gy + 0.3D, pz,
                    0.0D, 0.10D + rnd.nextDouble() * 0.10D, 0.0D);
        }
    }

    /** 分层爆炸音：低频巨响 + 延迟 0.3s 的滚动雷声 + 后期燃烧爆裂。 */
    private static void playBoom(ClientLevel level, Blast b) {
        level.playLocalSound(b.x, b.y, b.z, SoundEvents.GENERIC_EXPLODE,
                SoundSource.BLOCKS, 14.0F, 0.28F, false);
        level.playLocalSound(b.x, b.y, b.z, SoundEvents.GENERIC_EXPLODE,
                SoundSource.BLOCKS, 9.0F, 0.45F, false);
        level.playLocalSound(b.x, b.y, b.z, SoundEvents.LIGHTNING_BOLT_THUNDER,
                SoundSource.WEATHER, 6.0F, 0.42F, false);
        level.playLocalSound(b.x, b.y, b.z, SoundEvents.CAMPFIRE_CRACKLE,
                SoundSource.BLOCKS, 4.0F, 0.55F, false);
    }

    /** 地表高度（客户端区块未加载时退回爆心高度，避免粒子沉到虚空）。 */
    private static double surface(ClientLevel level, double x, double z, double fallbackY) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        if (!level.hasChunk(bx >> 4, bz >> 4)) {
            return fallbackY;
        }
        int h = level.getHeight(Heightmap.Types.WORLD_SURFACE, bx, bz);
        return h < level.getMinBuildHeight() + 2 ? fallbackY : h;
    }

    /**
     * 碎块取真实方块：优先取爆心边缘仍在的方块，
     * 都被炸没了就用泥土兜底（避免 BLOCK 粒子因空气方块而不显示）。
     */
    private static BlockState debrisState(ClientLevel level, Blast b, RandomSource rnd) {
        for (int i = 0; i < 6; i++) {
            double a = rnd.nextDouble() * Math.PI * 2.0D;
            double r = b.radius * (0.9D + rnd.nextDouble() * 0.5D);
            int bx = Mth.floor(b.x + Math.cos(a) * r);
            int bz = Mth.floor(b.z + Math.sin(a) * r);
            if (!level.hasChunk(bx >> 4, bz >> 4)) {
                continue;
            }
            int by = level.getHeight(Heightmap.Types.WORLD_SURFACE, bx, bz) - 1;
            BlockState st = level.getBlockState(new BlockPos(bx, by, bz));
            if (!st.isAir() && !st.getCollisionShape(level, new BlockPos(bx, by, bz)).isEmpty()) {
                return st;
            }
        }
        return Blocks.DIRT.defaultBlockState();
    }

    /** 每 tick 发射数量：密度系数 × 基础量，远距时按 scale 降级（至少 1 个）。 */
    private static int count(int base, int scale) {
        return Math.max(1, (int) Math.round(base * DENSITY / scale));
    }

    /** 球面均匀随机单位向量。 */
    private static double[] randomUnit(RandomSource rnd) {        double u = rnd.nextDouble() * 2.0D - 1.0D;
        double a = rnd.nextDouble() * Math.PI * 2.0D;
        double s = Math.sqrt(Math.max(0.0D, 1.0D - u * u));
        return new double[]{s * Math.cos(a), u, s * Math.sin(a)};
    }

    private static final class Blast {
        final double x;
        final double y;
        final double z;
        final float radius;
        int age;

        Blast(double x, double y, double z, float radius) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.radius = radius;
        }
    }

    private IcbmBlastFx() {
    }
}
