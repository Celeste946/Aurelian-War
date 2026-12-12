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

import java.util.ArrayList;
import java.util.List;

/**
 * <b>常规弹爆炸演出</b>（纯客户端，服务端只发一条 {@code WeaponFxPayload} 记录）。
 *
 * <h2>为什么以前「什么都没有」</h2>
 * 旧实现是 {@code sl.explode(...)} + 2 个 {@code EXPLOSION} 粒子：粒子只发给 32 格内的玩家，
 * 爆炸包只发给 64 格内的玩家 —— 空空弹/火箭/RAM 在几百格外触地时画面上<b>只有导弹消失</b>。
 *
 * <h2>分层</h2>
 * <table border="1">
 *   <tr><th>层</th><th>tick</th><th>内容</th></tr>
 *   <tr><td>白热闪光</td><td>0~3</td><td>一枚大号加色光盘，3 tick 内熄灭</td></tr>
 *   <tr><td>火球核心</td><td>0~10</td><td>加色火团持续喷发，白黄 → 橙红</td></tr>
 *   <tr><td>火花</td><td>0</td><td>带重力的拉伸光点（沿速度方向拉长）</td></tr>
 *   <tr><td>冲击尘环</td><td>0~26</td><td>贴地向外翻滚的尘土（地爆）/ 球壳尘环（空爆）</td></tr>
 *   <tr><td>上升烟团</td><td>2~40</td><td>深灰烟团上浮扩散，寿命 45~75 tick</td></tr>
 *   <tr><td>土柱碎块</td><td>0~5</td><td>地爆专属：真实方块状态的碎块抛物线（客户端本地粒子，无 32 格限制）</td></tr>
 * </table>
 *
 * <h2>地爆 vs 空爆</h2>
 * 服务端在 {@code detonate} 里就知道撞的是方块还是实体：地爆有贴地尘环 + 土柱 + 焦痕，
 * 空爆只有火球 + 球壳 + 烟。两者共用同一套火球/烟参数，力度按爆炸 power 缩放。
 *
 * <h2>性能</h2>
 * 单场约 90~140 个自绘粒子 + ≤60 个原版碎块粒子；同屏最多 6 场；
 * 距玩家 &gt;192 格降到 1/3 密度，&gt;420 格整场跳过（那里只看得到一个亮点）。
 */
public final class DetonationFx {

    /** 单场演出总时长（tick）。 */
    private static final int LIFE = 90;
    /** 同屏最多同时存在的爆炸。 */
    private static final int MAX_BOOMS = 6;
    /** 超过该距离降到 1/3 密度。 */
    private static final double LOD_FAR = 192.0D;
    /** 超过该距离整场跳过（只留事件，不留演出）。 */
    private static final double LOD_SKIP = 420.0D;

    private static final List<Boom> BOOMS = new ArrayList<>();

    /**
     * 一次爆炸。
     *
     * @param ground true = 地爆（撞方块），false = 空爆（命中实体 / 近炸）
     * @param power  爆炸威力（与 {@code sl.explode} 同值），决定整体缩放
     * @param dx,dy,dz 弹道来向（单位向量），用于让碎块/火花带一点前冲
     */
    public static void spawn(double x, double y, double z, boolean ground, float power,
                             double dx, double dy, double dz) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            return;
        }
        if (mc.player != null
                && mc.player.distanceToSqr(x, y, z) > LOD_SKIP * LOD_SKIP) {
            return;
        }
        if (BOOMS.size() >= MAX_BOOMS) {
            BOOMS.remove(0);
        }
        Boom b = new Boom(x, y, z, ground, power, dx, dy, dz);
        sampleSurface(level, b);
        BOOMS.add(b);
    }

    /** 每渲染帧推进：按跨过的整数 tick 发射对应层（发射节奏与帧率无关）。 */
    public static void emit(float dt) {
        if (BOOMS.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            BOOMS.clear();
            return;
        }
        for (int i = BOOMS.size() - 1; i >= 0; i--) {
            Boom b = BOOMS.get(i);
            b.age += dt;
            while (b.emitted <= b.age && b.emitted <= LIFE) {
                emitTick(level, mc, b, b.emitted);
                b.emitted++;
            }
            if (b.age > LIFE) {
                BOOMS.remove(i);
            }
        }
    }

    /** 当前演出场数（诊断用）。 */
    public static int active() {
        return BOOMS.size();
    }

    private static void emitTick(ClientLevel level, Minecraft mc, Boom b, int t) {
        RandomSource rnd = level.random;
        boolean far = mc.player == null
                || mc.player.distanceToSqr(b.x, b.y, b.z) > LOD_FAR * LOD_FAR;
        int div = far ? 3 : 1;
        float s = Mth.clamp(b.power / 3.5F, 0.6F, 2.2F);
        // 地爆的火球贴着地面起（爆心就在地表），空爆在爆点原高度。
        double cy = b.y + (b.ground ? 0.35D : 0.0D);

        // ---------------- t=0：白热闪光 + 火球核心 + 火花 ----------------
        // ⚠️ 加色层的尺寸按 flare_glow 的实际衰减放大：该贴图 alpha 均值只有 33/255，
        //    约 24% 半径处才到半亮 —— 贴图半径当可见半径用，实际只有 1/4 大。
        if (t == 0) {
            FxParticles.add(FxParticles.glow(b.x, cy, b.z, 0.0D, 0.0D, 0.0D,
                    3.0F, 3.4F * s, 6.0F * s, 0xFFFFFF, 0xFFD9A0, 0.85F));

            int core = 6 / div + 1;
            for (int i = 0; i < core; i++) {
                double[] d = randomUnit(rnd);
                double r = rnd.nextDouble() * 0.6D * s;
                FxParticles.P p = FxParticles.add(FxParticles.glow(
                        b.x + d[0] * r, cy + d[1] * r * 0.7D, b.z + d[2] * r,
                        d[0] * 0.08D, 0.05D + rnd.nextDouble() * 0.06D, d[2] * 0.08D,
                        7.0F + rnd.nextFloat() * 4.0F, 1.6F * s, 3.4F * s,
                        0xFFF4C8, 0xFF7A22, 0.9F));
                p.drag = 0.92F;
            }

            int sparks = 14 / div + 2;
            for (int i = 0; i < sparks; i++) {
                double[] d = randomUnit(rnd);
                if (b.ground && d[1] < 0.0D) {
                    d[1] = -d[1];
                }
                double sp = 0.25D + rnd.nextDouble() * 0.55D;
                FxParticles.P p = FxParticles.add(FxParticles.glow(
                        b.x, cy, b.z,
                        d[0] * sp + b.dx * 0.10D, d[1] * sp + 0.12D, d[2] * sp + b.dz * 0.10D,
                        8.0F + rnd.nextFloat() * 10.0F, 0.28F, 0.10F,
                        0xFFE9A8, 0xFF5A1E, 1.0F));
                p.gravity = 0.035F;
                p.drag = 0.96F;
                p.stretch = true;
                p.stretchLen = 1.8F;
            }
        }

        // ---------------- 火球持续喷发（0~10）----------------
        if (t <= 10) {
            int n = 2 / div + 1;
            for (int i = 0; i < n; i++) {
                double[] d = randomUnit(rnd);
                double r = rnd.nextDouble() * 0.8D * s;
                FxParticles.P p = FxParticles.add(FxParticles.glow(
                        b.x + d[0] * r, cy + d[1] * r * 0.6D, b.z + d[2] * r,
                        d[0] * 0.05D, 0.04D + rnd.nextDouble() * 0.06D, d[2] * 0.05D,
                        6.0F + rnd.nextFloat() * 3.0F, 1.6F * s, 3.8F * s,
                        0xFFC46B, 0xD94E1A, 0.65F));
                p.drag = 0.90F;
            }
        }

        // ---------------- 冲击尘环（0~26）----------------
        if (t <= 26) {
            double decay = 1.0D - t / 30.0D;
            double rr = (1.2D + t * 0.32D) * s;
            int n = (b.ground ? 4 : 3) / div + 1;
            int dust = b.dustRgb;
            int dustDark = darken(dust, 0.6F);
            for (int i = 0; i < n; i++) {
                double a = rnd.nextDouble() * Math.PI * 2.0D;
                double ca = Math.cos(a);
                double sa = Math.sin(a);
                double py = b.ground ? b.y + 0.25D : cy;
                FxParticles.P p = FxParticles.add(FxParticles.smoke(
                        b.x + ca * rr, py, b.z + sa * rr,
                        ca * 0.28D * decay, 0.03D, sa * 0.28D * decay,
                        16.0F + rnd.nextFloat() * 8.0F, 0.45F * s, 1.5F * s,
                        dust, dustDark, b.ground ? 0.55F : 0.38F));
                p.drag = 0.90F;
                p.fadePow = 1.2F;
                p.fadeIn = 0.08F;
            }
        }

        // ---------------- 上升烟团（2~40）----------------
        if (t >= 2 && t <= 40) {
            int n = 2 / div + 1;
            for (int i = 0; i < n; i++) {
                double ox = (rnd.nextDouble() - 0.5D) * s;
                double oz = (rnd.nextDouble() - 0.5D) * s;
                FxParticles.P p = FxParticles.add(FxParticles.smoke(
                        b.x + ox, cy + 0.2D, b.z + oz,
                        (rnd.nextDouble() - 0.5D) * 0.06D,
                        0.10D + rnd.nextDouble() * 0.08D,
                        (rnd.nextDouble() - 0.5D) * 0.06D,
                        45.0F + rnd.nextFloat() * 30.0F, 0.7F * s, 2.4F * s,
                        0x4A443E, 0x1E1C1A, 0.60F));
                p.drag = 0.985F;
                p.gravity = -0.002F;
                p.fadeIn = 0.12F;
            }
        }

        // ---------------- 土柱碎块（地爆专属，0~5）----------------
        // 客户端本地生成原版 BLOCK 粒子：不受服务端 32 格广播限制，且带真实方块贴图与落地碰撞。
        if (b.ground && t <= 5 && !far) {
            for (int i = 0; i < 10; i++) {
                double a = rnd.nextDouble() * Math.PI * 2.0D;
                double r = (0.3D + rnd.nextDouble() * 1.3D) * s;
                double out = 0.15D + rnd.nextDouble() * 0.30D;
                level.addParticle(new BlockParticleOption(ParticleTypes.BLOCK, b.debris),
                        b.x + Math.cos(a) * r, b.y + 0.2D, b.z + Math.sin(a) * r,
                        Math.cos(a) * out + b.dx * 0.08D,
                        0.35D + rnd.nextDouble() * 0.45D,
                        Math.sin(a) * out + b.dz * 0.08D);
            }
        }
    }

    /** 取爆心地表的方块状态与尘土颜色；区块未加载时退泥土。 */
    private static void sampleSurface(ClientLevel level, Boom b) {
        BlockPos pos = BlockPos.containing(b.x, b.y - 0.4D, b.z);
        BlockState state = Blocks.DIRT.defaultBlockState();
        if (level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            BlockState at = level.getBlockState(pos);
            if (!at.isAir()) {
                state = at;
            }
        }
        b.debris = state;
        b.surface = ImpactSurface.of(state);
        b.dustRgb = ImpactSurface.dustRgb(b.surface);
    }

    private static int darken(int rgb, float k) {
        int r = Mth.clamp(Math.round(((rgb >> 16) & 0xFF) * k), 0, 255);
        int g = Mth.clamp(Math.round(((rgb >> 8) & 0xFF) * k), 0, 255);
        int b = Mth.clamp(Math.round((rgb & 0xFF) * k), 0, 255);
        return (r << 16) | (g << 8) | b;
    }

    /** 球面均匀随机单位向量。 */
    private static double[] randomUnit(RandomSource rnd) {
        double u = rnd.nextDouble() * 2.0D - 1.0D;
        double a = rnd.nextDouble() * Math.PI * 2.0D;
        double s = Math.sqrt(Math.max(0.0D, 1.0D - u * u));
        return new double[]{s * Math.cos(a), u, s * Math.sin(a)};
    }

    private static final class Boom {
        final double x;
        final double y;
        final double z;
        final boolean ground;
        final float power;
        final double dx;
        final double dy;
        final double dz;
        float age;
        int emitted;
        BlockState debris = Blocks.DIRT.defaultBlockState();
        byte surface = ImpactSurface.DIRT;
        int dustRgb = 0x7B6B56;

        Boom(double x, double y, double z, boolean ground, float power,
             double dx, double dy, double dz) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.ground = ground;
            this.power = power;
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
        }
    }

    private DetonationFx() {
    }
}
