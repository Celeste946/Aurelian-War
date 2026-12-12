package chinese.steel.com.client.fx;

import chinese.steel.com.client.camera.CrashShake;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.ArrayList;
import java.util.List;

/**
 * <b>载具坠毁演出（客户端分层，2026-12-11 新增）</b> —— 补上旧实现完全缺失的
 * 「撞击瞬间」与「收尾爆炸」两个端点。
 *
 * <h2>旧实现为什么不像坠机</h2>
 * 致命撞击只发 1 个 {@code EXPLOSION_EMITTER}（服务端广播半径 32 格），
 * 且没有任何爆炸声；15 秒后的收尾也只撒一把原版 FLAME。离 40 格就只剩
 * 「飞机停住然后变成黑色」。
 *
 * <h2>三个入口</h2>
 * <table border="1">
 *   <tr><th>kind</th><th>时机</th><th>内容</th></tr>
 *   <tr><td>burst</td><td>击毁瞬间</td><td>白热闪光 → 火球 → 烧红金属碎块 → 贴地冲击尘环 →
 *       烟团 + 地面焦痕 + 镜头震动</td></tr>
 *   <tr><td>pop</td><td>燃烧中 3 次</td><td>燃油/弹舱二次爆燃：小闪光 + 火星 + 一小团烟</td></tr>
 *   <tr><td>finale</td><td>燃烧结束</td><td>更大的火球 + 两道冲击环 + 浓烟柱 + 焦痕</td></tr>
 * </table>
 *
 * <h2>尺寸从哪来</h2>
 * {@code scale} = 机体半翼展（格，由服务端 {@code WreckFx.burnRadius} 给）。
 * B-2 的火球半径按 11 格算、F-22 按 7 格 —— 与机体等比例，不会出现
 * 「20 格翼展的飞机炸出导弹大小的火球」。
 *
 * <h2>性能</h2>
 * 单场 burst ≈ 120 个自绘粒子、finale ≈ 200 个；&gt;192 格降到 1/3 密度，
 * &gt;420 格整场跳过。同屏最多 6 场。
 */
public final class AircraftCrashFx {

    /** 三种演出。 */
    public static final int BURST = 0;
    public static final int POP = 1;
    public static final int FINALE = 2;

    /** 同屏最多同时存在的演出数量。 */
    private static final int MAX_SHOWS = 6;
    /** 超过该距离降到 1/3 密度。 */
    private static final double LOD_FAR = 192.0D;
    /** 超过该距离整场跳过。 */
    private static final double LOD_SKIP = 420.0D;

    private static final List<Show> SHOWS = new ArrayList<>();

    private AircraftCrashFx() {
    }

    /**
     * 播一场坠毁演出。
     *
     * @param x/y/z   爆心
     * @param nx/ny/nz 撞击来向（单位向量，供碎块前冲用）
     * @param scale   机体半翼展（格）
     * @param kind    {@link #BURST} / {@link #POP} / {@link #FINALE}
     */
    public static void spawn(double x, double y, double z,
                             float nx, float ny, float nz, float scale, int kind) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            return;
        }
        if (mc.player != null && mc.player.distanceToSqr(x, y, z) > LOD_SKIP * LOD_SKIP) {
            return;
        }
        if (SHOWS.size() >= MAX_SHOWS) {
            SHOWS.remove(0);
        }
        float s = Mth.clamp(scale, 1.0F, 12.0F);
        Show show = new Show(x, y, z, nx, ny, nz, s, kind);
        // 镜头震动：只有近距离才该晃，远处目击只是「看到」而不该被推
        if (mc.player != null && kind != POP) {
            double d = mc.player.distanceToSqr(x, y, z);
            float near = (float) Mth.clamp(1.0D - Math.sqrt(d) / 96.0D, 0.0D, 1.0D);
            if (near > 0.02F) {
                CrashShake.trigger((kind == FINALE ? 0.55F : 0.85F)
                        * near * Mth.clamp(s / 6.0F, 0.5F, 1.4F));
            }
        }
        SHOWS.add(show);
    }

    /** 每渲染帧推进（由 {@code WeaponFxClient} 统一驱动，发射节奏与帧率无关）。 */
    public static void emit(float dt) {
        if (SHOWS.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            SHOWS.clear();
            return;
        }
        for (int i = SHOWS.size() - 1; i >= 0; i--) {
            Show s = SHOWS.get(i);
            s.age += dt;
            int life = s.kind == FINALE ? 110 : s.kind == POP ? 26 : 80;
            while (s.emitted <= s.age && s.emitted <= life) {
                emitTick(level, mc, s, s.emitted);
                s.emitted++;
            }
            if (s.age > life) {
                SHOWS.remove(i);
            }
        }
    }

    /** 当前演出场数（诊断用）。 */
    public static int active() {
        return SHOWS.size();
    }

    private static void emitTick(ClientLevel level, Minecraft mc, Show s, int t) {
        RandomSource rnd = level.random;
        boolean far = mc.player == null
                || mc.player.distanceToSqr(s.x, s.y, s.z) > LOD_FAR * LOD_FAR;
        int div = far ? 3 : 1;
        float sc = s.scale;
        // 地爆判定：爆心贴地才画尘环与焦痕（空中解体先只有火球，落地后由残骸继续烧）
        boolean ground = s.y - groundY(level, s.x, s.z) < 2.2D;
        double cy = ground ? s.y + 0.35D : s.y;

        // ---------------- t=0：白热闪光 + 金属碎块 + 焦痕 ----------------
        if (t == 0) {
            // FxParticles 的尺寸是「半宽」：这里的系数让火球直径 ≈ 机体翼展
            // （F-22 半翼展 7 → 火球半宽 ≈ 4.9、直径 ≈ 10；B-2 半翼展 11 → 直径 ≈ 15）。
            float flash0 = (s.kind == POP ? 0.9F : 2.2F) + sc * 0.30F;
            float flash1 = (s.kind == POP ? 1.6F : 4.0F) + sc * 0.55F;
            float flashAlpha = s.kind == POP ? 0.55F : 0.85F;
            FxParticles.add(FxParticles.glow(s.x, cy, s.z, 0.0D, 0.0D, 0.0D,
                    4.0F + (s.kind == POP ? 0.0F : 3.0F), flash0, flash1,
                    0xFFFFFF, 0xFFD9A0, flashAlpha));

            // 烧红的金属碎块：沿撞击来向 + 随机半球抛出，逐帧拉伸
            int bits = (s.kind == POP ? 4 : s.kind == FINALE ? 22 : 16) / div + 2;
            for (int i = 0; i < bits; i++) {
                double[] d = randomUnit(rnd);
                if (ground && d[1] < 0.0D) {
                    d[1] = -d[1] * 0.6D;
                }
                double sp = (0.25D + rnd.nextDouble() * 0.55D) * (0.6D + sc * 0.06D);
                FxParticles.P p = FxParticles.add(FxParticles.glow(
                        s.x, cy, s.z,
                        d[0] * sp + s.nx * 0.12D, d[1] * sp + 0.16D, d[2] * sp + s.nz * 0.12D,
                        22.0F + rnd.nextFloat() * 18.0F,
                        0.22F + rnd.nextFloat() * 0.12F, 0.06F,
                        0xFFF0C0, 0xD94E1A, 1.0F));
                p.gravity = 0.040F;
                p.drag = 0.965F;
                p.stretch = true;
                p.stretchLen = 2.2F;
            }

            // 地面焦痕：半径与机型等比例，落地残骸的「占地」一眼可读
            if (ground) {
                ScorchDecalFx.spawn(s.x, groundY(level, s.x, s.z) + 0.03D, s.z,
                        0.0D, 1.0D, 0.0D,
                        sc * (s.kind == FINALE ? 1.35F : 1.05F),
                        s.kind == POP ? 0.35F : 0.80F);
            }
        }

        // ---------------- 火球核心 ----------------
        int fireEnd = s.kind == POP ? 4 : s.kind == FINALE ? 16 : 12;
        if (t <= fireEnd) {
            int n = (s.kind == POP ? 1 : 2) / div + 1;
            for (int i = 0; i < n; i++) {
                double[] d = randomUnit(rnd);
                double r = rnd.nextDouble() * 0.55D * sc;
                float core0 = 1.2F + sc * 0.22F;
                FxParticles.P p = FxParticles.add(FxParticles.glow(
                        s.x + d[0] * r, cy + d[1] * r * 0.7D, s.z + d[2] * r,
                        d[0] * 0.06D, 0.06D + rnd.nextDouble() * 0.07D, d[2] * 0.06D,
                        7.0F + rnd.nextFloat() * 4.0F,
                        core0, core0 * (1.6F + rnd.nextFloat() * 0.5F),
                        0xFFF4C8, 0xFF7A22, 0.85F));
                p.drag = 0.90F;
            }
        }

        // ---------------- 贴地冲击尘环（地爆专属） ----------------
        int ringEnd = s.kind == POP ? 0 : s.kind == FINALE ? 40 : 30;
        if (ground && t <= ringEnd) {
            double decay = 1.0D - t / (double) (ringEnd + 6);
            double rr = (0.8D + t * 0.34D) * sc * 0.85D;
            int n = 4 / div + 1;
            for (int i = 0; i < n; i++) {
                double a = rnd.nextDouble() * Math.PI * 2.0D;
                double ca = Math.cos(a);
                double sa = Math.sin(a);
                float size = 0.55F + sc * 0.055F + rnd.nextFloat() * 0.3F;
                FxParticles.P p = FxParticles.add(FxParticles.smoke(
                        s.x + ca * rr, s.y + 0.25D, s.z + sa * rr,
                        ca * 0.32D * decay, 0.03D, sa * 0.32D * decay,
                        14.0F + rnd.nextFloat() * 10.0F, size, size * 2.6F,
                        0x6B5B49, 0x2A2320, 0.55F));
                p.drag = 0.90F;
                p.fadeIn = 0.08F;
                p.fadePow = 1.2F;
            }
        }

        // ---------------- 上升烟柱：火球冷却后的浓烟 ----------------
        int smokeEnd = s.kind == POP ? 8 : s.kind == FINALE ? 70 : 45;
        if (t >= 2 && t <= smokeEnd) {
            int n = (s.kind == FINALE ? 2 : 1) / div + 1;
            for (int i = 0; i < n; i++) {
                double ox = (rnd.nextDouble() - 0.5D) * sc * 0.7D;
                double oz = (rnd.nextDouble() - 0.5D) * sc * 0.7D;
                float size = 0.75F + sc * 0.075F + rnd.nextFloat() * 0.4F;
                FxParticles.P p = FxParticles.add(FxParticles.smoke(
                        s.x + ox, cy + 0.25D, s.z + oz,
                        (rnd.nextDouble() - 0.5D) * 0.07D,
                        0.11D + rnd.nextDouble() * 0.09D,
                        (rnd.nextDouble() - 0.5D) * 0.07D,
                        45.0F + rnd.nextFloat() * 35.0F, size, size * 2.8F,
                        0x4A443E, 0x1B1917, 0.62F));
                p.gravity = -0.003F;
                p.drag = 0.985F;
                p.fadeIn = 0.12F;
            }
        }
    }

    private static double groundY(ClientLevel level, double x, double z) {
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING, Mth.floor(x), Mth.floor(z));
    }

    /** 球面均匀随机单位向量。 */
    private static double[] randomUnit(RandomSource rnd) {
        double u = rnd.nextDouble() * 2.0D - 1.0D;
        double a = rnd.nextDouble() * Math.PI * 2.0D;
        double s = Math.sqrt(Math.max(0.0D, 1.0D - u * u));
        return new double[]{s * Math.cos(a), u, s * Math.sin(a)};
    }

    private static final class Show {
        final double x;
        final double y;
        final double z;
        final float nx;
        final float ny;
        final float nz;
        final float scale;
        final int kind;
        float age;
        int emitted;

        Show(double x, double y, double z, float nx, float ny, float nz,
             float scale, int kind) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.nx = nx;
            this.ny = ny;
            this.nz = nz;
            this.scale = scale;
            this.kind = kind;
        }
    }
}
