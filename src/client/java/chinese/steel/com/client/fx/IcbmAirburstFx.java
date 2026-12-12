package chinese.steel.com.client.fx;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * <b>洲际导弹专用：浓烟粒子蘑菇云</b>（纯客户端，服务端只发一次
 * {@link chinese.steel.com.net.IcbmEventPayload#EV_DETONATE_ICBM}）。
 *
 * <p>和 B-2 核航弹的 {@link NukeCloudFx} 刻意分开：
 * <ul>
 *   <li><b>B-2</b>：自研着色器体积云，橙白、平滑、偏“电影感”；</li>
 *   <li><b>洲际导弹（本类）</b>：大量原版烟雾粒子堆出的<b>灰褐浓烟</b>，
 *       有可见的翻滚团块、双伞盖/裙摆、柱身与落灰，更接近真实核爆的烟柱。</li>
 * </ul>
 *
 * <h2>分层</h2>
 * <table border="1">
 *   <tr><th>层</th><th>tick</th><th>内容</th></tr>
 *   <tr><td>火球</td><td>0~30</td><td>橙白火球，半径 3→13，10 tick 后转浓烟</td></tr>
 *   <tr><td>凝结环</td><td>4~50</td><td>Wilson 白环，半径 8→60，随高度上升</td></tr>
 *   <tr><td>柱身</td><td>6~170</td><td>底部宽、腰部收窄的浓烟柱，带缓慢螺旋</td></tr>
 *   <tr><td>伞盖</td><td>26~260</td><td>外环 + 中央穹顶 + 暗色下沿 + 裙摆，半径 8→62</td></tr>
 *   <tr><td>基浪</td><td>0~110</td><td>贴地尘埃环，半径 10→80</td></tr>
 *   <tr><td>云内闪电</td><td>50~160</td><td>伞盖内部短促白闪 + 电弧</td></tr>
 *   <tr><td>落灰/余火</td><td>70~340</td><td>灰烬飘落 + 弹坑余火，收尾不“空”</td></tr>
 * </table>
 *
 * <p>性能：单场约 8k~10k 粒子 / 18 秒，峰值同屏约 60 个/tick；
 * 距离 &gt;260 格时发射量降到 1/3；同时最多 2 场（浓烟比体积云更吃填充率）。
 */
public final class IcbmAirburstFx {

    /** 单场演出总时长（tick）。 */
    private static final int LIFE = 360;
    /** 同屏最多同时存在的浓烟云。 */
    private static final int MAX_BURSTS = 2;
    /** 超过该距离降低粒子密度。 */
    private static final double FAR_DIST = 260.0D;
    /** 粒子密度系数：浓烟需要足够多的团块，但不宜把原版 16k 粒子池打满。 */
    private static final double DENSITY = 1.15D;

    private static final List<Burst> BURSTS = new ArrayList<>();

    /** 引爆时调用（客户端）。 */
    public static void spawn(double x, double y, double z, float radius) {
        // 命中事件改为全局广播：几千格外的爆点不在视距内，生成 8k 粒子纯属浪费
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null
                && mc.player.distanceToSqr(x, y, z) > 512.0D * 512.0D) {
            return;
        }
        if (BURSTS.size() >= MAX_BURSTS) {
            BURSTS.remove(0);
        }
        BURSTS.add(new Burst(x, y, z, radius));
    }

    /** 每客户端 tick 推进所有浓烟云。 */
    public static void tick() {
        if (BURSTS.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            BURSTS.clear();
            return;
        }
        Iterator<Burst> it = BURSTS.iterator();
        while (it.hasNext()) {
            Burst b = it.next();
            if (b.age >= LIFE) {
                it.remove();
                continue;
            }
            emit(level, b);
            b.age++;
        }
    }

    private static void emit(ClientLevel level, Burst b) {
        int t = b.age;
        RandomSource rnd = level.random;
        Minecraft mc = Minecraft.getInstance();
        boolean far = mc.player == null
                || mc.player.distanceToSqr(b.x, b.y, b.z) > FAR_DIST * FAR_DIST;
        int scale = far ? 3 : 1;

        // 火球中心略高于地面；柱身仍从地面起，所以不会像“悬空爆炸”。
        double fireY = b.y + 2.5D;
        // 伞盖高度/半径：先快速抬升，后期缓慢上浮。
        double capAge = Math.max(0, t - 26);
        // 伞盖从柱顶附近长起（24 格），再缓慢抬升到 52 格；起点太高会看起来“悬空”。
        double capY = b.y + 24.0D + Math.min(28.0D, capAge * 0.12D);
        double capR = 8.0D + Math.min(54.0D, capAge * 0.29D);

        // ---------------- t=0：初始闪光 / 音效 ----------------
        if (t == 0) {
            for (int i = 0; i < 3; i++) {
                level.addParticle(ParticleTypes.EXPLOSION_EMITTER,
                        b.x + (rnd.nextDouble() - 0.5D) * 3.0D,
                        fireY + (rnd.nextDouble() - 0.5D) * 3.0D,
                        b.z + (rnd.nextDouble() - 0.5D) * 3.0D,
                        0.0D, 0.0D, 0.0D);
            }
            level.addParticle(ParticleTypes.FLASH, b.x, fireY + 2.0D, b.z,
                    0.0D, 0.0D, 0.0D);
            playBoom(level, b, fireY);
        }

        // ---------------- 火球（0~30）：橙白，10 tick 后逐渐被浓烟包住 ----------------
        //
        // ⭐ 2026-12-06 写实化（用户反馈「爆炸后要写实」）：
        //   ① 火球表面不再是均匀球：按方位角做 3 阶瓣（菜花状翻卷），
        //      半径与高度都被同一相位调制 —— 真实火球是「一团团翻出来的」；
        //   ② 亮度按时间衰减：前 6 tick 白热（LAVA+FLAME），6~16 tick 转橙
        //      （FLAME+烟），之后只剩暗红余火 —— 旧实现 30 tick 内都掺 FLAME，
        //      火球「亮得太久、太均匀」；
        //   ③ 火球整体随烟上升而收缩，避免「一个大球一直挂在那儿」。
        if (t <= 30) {
            double rr = 3.0D + t * 0.34D;
            double cool = Mth.clamp((t - 6.0D) / 24.0D, 0.0D, 1.0D);
            rr *= 1.0D - 0.22D * cool;
            int n = count(14, scale);
            for (int i = 0; i < n; i++) {
                double[] d = randomUnit(rnd);
                // 菜花瓣：三个瓣沿方位相位错开，且随 t 缓慢翻滚
                double az = Math.atan2(d[2], d[0]);
                double lobe = 1.0D + 0.24D * Math.sin(az * 3.0D + t * 0.55D)
                        + 0.12D * Math.sin(az * 7.0D - t * 0.31D + 1.7D);
                double r = rr * (0.35D + rnd.nextDouble() * 0.65D) * lobe;
                double px = b.x + d[0] * r;
                double py = fireY + 1.0D + d[1] * r * 0.75D * lobe + t * 0.06D;
                double pz = b.z + d[2] * r;
                ParticleOptions p;
                if (t < 6) {
                    p = rnd.nextFloat() < 0.50F ? ParticleTypes.LAVA
                            : (rnd.nextFloat() < 0.72F ? ParticleTypes.FLAME
                            : ParticleTypes.LARGE_SMOKE);
                } else if (t < 16) {
                    p = rnd.nextFloat() < 0.42F ? ParticleTypes.FLAME
                            : (rnd.nextFloat() < 0.62F ? ParticleTypes.LARGE_SMOKE
                            : ParticleTypes.CAMPFIRE_COSY_SMOKE);
                } else {
                    p = rnd.nextFloat() < 0.30F ? ParticleTypes.FLAME
                            : (rnd.nextFloat() < 0.55F ? ParticleTypes.LARGE_SMOKE
                            : ParticleTypes.CAMPFIRE_COSY_SMOKE);
                }
                level.addParticle(p, px, py, pz,
                        d[0] * 0.12D, 0.10D + rnd.nextDouble() * 0.10D, d[2] * 0.12D);
            }
            if (t < 12 && (t & 1) == 0) {
                level.addParticle(ParticleTypes.FLASH, b.x, fireY + 2.0D, b.z,
                        0.0D, 0.0D, 0.0D);
            }
            // 爆心焦痕：只在 t=0 打一次，贴到爆点正下方的地表（空爆时下方可能很远）
            if (t == 0) {
                int surf = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                        Mth.floor(b.x), Mth.floor(b.z));
                double gy = surf + 0.02D;
                if (gy <= b.y + 4.0D && b.y - gy <= 60.0D) {
                    float scorch = Mth.clamp(b.radius * 0.42F, 4.0F, 22.0F);
                    ScorchDecalFx.spawn(b.x, gy, b.z, 0.0D, 1.0D, 0.0D,
                            scorch, 0.72F);
                }
            }
        }

        // ---------------- 凝结环（4~50）：Wilson 云，真实核爆初期的白色薄环 ----------------
        if (t >= 4 && t <= 50) {
            double rr = 8.0D + (t - 4) * 1.15D;
            double ry = b.y + 8.0D + (t - 4) * 0.55D;
            int n = count(5, scale);
            for (int i = 0; i < n; i++) {
                double a = (Math.PI * 2.0D * i) / n + rnd.nextDouble() * 0.18D;
                double px = b.x + Math.cos(a) * rr;
                double pz = b.z + Math.sin(a) * rr;
                level.addParticle(rnd.nextFloat() < 0.65F
                                ? ParticleTypes.CLOUD : ParticleTypes.WHITE_ASH,
                        px, ry + (rnd.nextDouble() - 0.5D) * 1.2D, pz,
                        Math.cos(a) * 0.32D, 0.02D, Math.sin(a) * 0.32D);
            }
        }

        // ---------------- 柱身（6~170）：底部宽、腰部收窄、顶部重新外扩 ----------------
        if (t >= 6 && t <= 170) {
            double top = Math.min(capY - 4.0D, b.y + 8.0D + (t - 6) * 0.62D);
            int n = count(9, scale);
            for (int i = 0; i < n; i++) {
                double h = rnd.nextDouble() * Math.max(1.0D, top - b.y);
                double frac = h / Math.max(1.0D, top - b.y);
                // 底部 4.5 格，腰部 2.6 格，靠近伞盖时再外扩
                double radius = 4.5D - 1.9D * Mth.clamp(frac * 1.6D, 0.0D, 1.0D)
                        + 2.4D * Mth.clamp((frac - 0.72D) / 0.28D, 0.0D, 1.0D);
                double a = rnd.nextDouble() * Math.PI * 2.0D
                        + h * 0.045D + t * 0.018D;
                double px = b.x + Math.cos(a) * radius * (0.65D + rnd.nextDouble() * 0.55D);
                double pz = b.z + Math.sin(a) * radius * (0.65D + rnd.nextDouble() * 0.55D);
                ParticleOptions p = rnd.nextFloat() < 0.48F
                        ? ParticleTypes.CAMPFIRE_COSY_SMOKE
                        : (rnd.nextFloat() < 0.55F
                        ? ParticleTypes.LARGE_SMOKE
                        : (rnd.nextFloat() < 0.55F ? ParticleTypes.SMOKE
                        : ParticleTypes.WHITE_ASH));
                level.addParticle(p, px, b.y + h, pz,
                        Math.cos(a) * 0.025D,
                        0.17D + rnd.nextDouble() * 0.16D,
                        Math.sin(a) * 0.025D);
            }
        }

        // ---------------- 伞盖（26~260）：外环 + 中央穹顶 + 暗色下沿 + 裙摆 ----------------
        if (t >= 26 && t <= 260) {
            // 外环：蘑菇伞的外缘，最厚的一圈浓烟
            int outer = count(12, scale);
            for (int i = 0; i < outer; i++) {
                double a = rnd.nextDouble() * Math.PI * 2.0D;
                double r = capR * (0.78D + rnd.nextDouble() * 0.34D);
                double px = b.x + Math.cos(a) * r;
                double pz = b.z + Math.sin(a) * r;
                double py = capY + (rnd.nextDouble() - 0.5D) * 7.0D;
                ParticleOptions p = rnd.nextFloat() < 0.42F
                        ? ParticleTypes.LARGE_SMOKE
                        : (rnd.nextFloat() < 0.50F
                        ? ParticleTypes.CAMPFIRE_COSY_SMOKE
                        : (rnd.nextFloat() < 0.55F ? ParticleTypes.CLOUD
                        : ParticleTypes.WHITE_ASH));
                level.addParticle(p, px, py, pz,
                        Math.cos(a) * 0.14D,
                        0.015D + rnd.nextDouble() * 0.02D,
                        Math.sin(a) * 0.14D);
            }
            // 中央穹顶：把伞盖中心堆高，避免只看到一圈“甜甜圈”
            int dome = count(6, scale);
            for (int i = 0; i < dome; i++) {
                double a = rnd.nextDouble() * Math.PI * 2.0D;
                double r = capR * 0.55D * (0.2D + rnd.nextDouble() * 0.8D);
                double px = b.x + Math.cos(a) * r;
                double pz = b.z + Math.sin(a) * r;
                double py = capY + 4.0D + rnd.nextDouble() * 9.0D;
                level.addParticle(rnd.nextFloat() < 0.55F
                                ? ParticleTypes.CAMPFIRE_COSY_SMOKE
                                : ParticleTypes.CLOUD,
                        px, py, pz,
                        Math.cos(a) * 0.05D, 0.03D, Math.sin(a) * 0.05D);
            }
            // 暗色下沿：伞盖底部，真实蘑菇云下面通常更暗、更脏
            int under = count(4, scale);
            for (int i = 0; i < under; i++) {
                double a = rnd.nextDouble() * Math.PI * 2.0D;
                double r = capR * (0.55D + rnd.nextDouble() * 0.40D);
                double px = b.x + Math.cos(a) * r;
                double pz = b.z + Math.sin(a) * r;
                double py = capY - 3.0D - rnd.nextDouble() * 4.0D;
                level.addParticle(rnd.nextFloat() < 0.55F
                                ? ParticleTypes.SMOKE : ParticleTypes.ASH,
                        px, py, pz,
                        Math.cos(a) * 0.06D, -0.005D, Math.sin(a) * 0.06D);
            }
            // 裙摆：高当量核爆在伞盖下方常见的薄环/裙状云
            if (t >= 70 && t <= 190) {
                int skirt = count(3, scale);
                for (int i = 0; i < skirt; i++) {
                    double a = rnd.nextDouble() * Math.PI * 2.0D;
                    double r = capR * 0.72D * (0.85D + rnd.nextDouble() * 0.25D);
                    level.addParticle(rnd.nextFloat() < 0.5F
                                    ? ParticleTypes.CLOUD : ParticleTypes.WHITE_ASH,
                            b.x + Math.cos(a) * r,
                            capY - 14.0D - rnd.nextDouble() * 5.0D,
                            b.z + Math.sin(a) * r,
                            Math.cos(a) * 0.09D, 0.006D, Math.sin(a) * 0.09D);
                }
            }
        }

        // ---------------- 基浪（0~110）：贴地向外翻滚的尘埃环 ----------------
        if (t <= 110) {
            double rr = 10.0D + t * 0.64D;
            double decay = 1.0D - t / 135.0D;
            int n = count(8, scale);
            for (int i = 0; i < n; i++) {
                double a = (Math.PI * 2.0D * i) / n + rnd.nextDouble() * 0.15D;
                double px = b.x + Math.cos(a) * rr;
                double pz = b.z + Math.sin(a) * rr;
                double gy = surface(level, px, pz, b.y);
                ParticleOptions p = rnd.nextFloat() < 0.48F
                        ? ParticleTypes.CLOUD
                        : (rnd.nextFloat() < 0.55F
                        ? ParticleTypes.WHITE_ASH : ParticleTypes.LARGE_SMOKE);
                level.addParticle(p, px, gy + 0.45D, pz,
                        Math.cos(a) * 0.36D * decay, 0.03D,
                        Math.sin(a) * 0.36D * decay);
            }
        }

        // ---------------- 云内闪电（50~160）----------------
        if (t >= 50 && t <= 160 && t % 9 == 0) {
            for (int i = 0; i < 3; i++) {
                double a = rnd.nextDouble() * Math.PI * 2.0D;
                double r = capR * (0.45D + rnd.nextDouble() * 0.75D);
                double px = b.x + Math.cos(a) * r;
                double pz = b.z + Math.sin(a) * r;
                double py = capY + (rnd.nextDouble() - 0.3D) * 8.0D;
                level.addParticle(ParticleTypes.FLASH, px, py, pz, 0.0D, 0.0D, 0.0D);
                for (int j = 0; j < 4; j++) {
                    level.addParticle(ParticleTypes.ELECTRIC_SPARK, px, py, pz,
                            (rnd.nextDouble() - 0.5D) * 2.2D,
                            (rnd.nextDouble() - 0.3D) * 2.2D,
                            (rnd.nextDouble() - 0.5D) * 2.2D);
                }
            }
        }

        // ---------------- 弹坑余火（20~220）----------------
        if (t >= 20 && t <= 220 && (t & 1) == 0) {
            double a = rnd.nextDouble() * Math.PI * 2.0D;
            double r = b.radius * (0.2D + rnd.nextDouble() * 1.05D);
            double px = b.x + Math.cos(a) * r;
            double pz = b.z + Math.sin(a) * r;
            double gy = surface(level, px, pz, b.y);
            level.addParticle(rnd.nextFloat() < 0.55F
                            ? ParticleTypes.FLAME : ParticleTypes.SMALL_FLAME,
                    px, gy + 0.25D, pz,
                    0.0D, 0.06D + rnd.nextDouble() * 0.08D, 0.0D);
        }

        // ---------------- 落灰 / 余烟（70~340）----------------
        if (t >= 70 && t <= 340) {
            double a = rnd.nextDouble() * Math.PI * 2.0D;
            double r = rnd.nextDouble() * b.radius * 2.6D;
            double px = b.x + Math.cos(a) * r;
            double pz = b.z + Math.sin(a) * r;
            level.addParticle(rnd.nextBoolean()
                            ? ParticleTypes.ASH : ParticleTypes.WHITE_ASH,
                    px, capY + 4.0D + rnd.nextDouble() * 26.0D, pz,
                    0.0D, -0.018D, 0.0D);
            if (rnd.nextFloat() < 0.30F) {
                level.addParticle(ParticleTypes.SMOKE,
                        px, capY - 10.0D - rnd.nextDouble() * 18.0D, pz,
                        0.0D, 0.01D, 0.0D);
            }
        }
    }

    /** 核爆音：低频巨爆 + 滚动雷声；不叠加过于科幻的音效。 */
    private static void playBoom(ClientLevel level, Burst b, double y) {
        level.playLocalSound(b.x, y, b.z, SoundEvents.GENERIC_EXPLODE,
                SoundSource.BLOCKS, 18.0F, 0.22F, false);
        level.playLocalSound(b.x, y, b.z, SoundEvents.GENERIC_EXPLODE,
                SoundSource.BLOCKS, 10.0F, 0.40F, false);
        level.playLocalSound(b.x, y, b.z, SoundEvents.LIGHTNING_BOLT_THUNDER,
                SoundSource.WEATHER, 7.0F, 0.50F, false);
    }

    /** 地表高度（客户端区块未加载时退回爆心高度）。 */
    private static double surface(ClientLevel level, double x, double z, double fallbackY) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        if (!level.hasChunk(bx >> 4, bz >> 4)) {
            return fallbackY;
        }
        int h = level.getHeight(Heightmap.Types.WORLD_SURFACE, bx, bz);
        return h < level.getMinBuildHeight() + 2 ? fallbackY : h;
    }

    /** 每 tick 发射数量：密度 × 基础量，远距离降级。 */
    private static int count(int base, int scale) {
        return Math.max(1, (int) Math.round(base * DENSITY / scale));
    }

    /** 球面均匀随机单位向量。 */
    private static double[] randomUnit(RandomSource rnd) {
        double u = rnd.nextDouble() * 2.0D - 1.0D;
        double a = rnd.nextDouble() * Math.PI * 2.0D;
        double s = Math.sqrt(Math.max(0.0D, 1.0D - u * u));
        return new double[]{s * Math.cos(a), u, s * Math.sin(a)};
    }

    private static final class Burst {
        final double x;
        final double y;
        final double z;
        final float radius;
        int age;

        Burst(double x, double y, double z, float radius) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.radius = radius;
        }
    }

    private IcbmAirburstFx() {
    }
}
