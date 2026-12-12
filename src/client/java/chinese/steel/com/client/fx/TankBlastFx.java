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
 * <b>坦克主炮命中的写实爆炸</b>（纯客户端；服务端只发一条 {@code TankBlastFxPayload}）。
 *
 * <h2>为什么会「贴合命中表面与命中角度」</h2>
 * 整套几何都建在命中点的一个<b>局部基</b>上，而不是世界轴：
 * <ul>
 *   <li>{@code n} = 命中面法线 —— 冲击波环<b>躺在命中面里</b>（面内扩张），
 *       火光与烟沿 +n 甩出去，不会像球形爆炸那样一半扎进墙里；</li>
 *   <li>{@code r} = 来袭方向关于命中面的镜像 —— 碎屑/火球的抛出主轴，
 *       所以打在地面上是向上炸，打在装甲侧面上是横向喷；</li>
 *   <li>{@code skew} = 来袭方向的面内分量 —— 掠射命中时火花与火球沿下游拖尾，
 *       垂直入射时为 0，两者观感明显不同。</li>
 * </ul>
 *
 * <h2>分层（tick）</h2>
 * <table border="1">
 *   <tr><th>层</th><th>tick</th><th>内容</th></tr>
 *   <tr><td>白热闪光</td><td>0~3</td><td>3 枚叠置加色光盘，0.15 s 内熄灭</td></tr>
 *   <tr><td>火球</td><td>0~12</td><td>沿 r 半球喷发，白黄 → 橙红 → 暗红</td></tr>
 *   <tr><td>冲击波环</td><td>0~9</td><td>面内高速扩张的亮环（逐 tick 换半径 = 波前推进）</td></tr>
 *   <tr><td>冲击尘环</td><td>0~14</td><td>跟着波前贴面翻滚的尘土（金属/玻璃不出）</td></tr>
 *   <tr><td>碎片飞溅</td><td>0~4</td><td>拉伸光点火花 + 真实方块碎屑（仅方块命中、仅近处）</td></tr>
 *   <tr><td>浓烟柱</td><td>2~34</td><td>深灰烟团沿 n 涌出后上浮，寿命 40~72 tick</td></tr>
 *   <tr><td>焦痕</td><td>t=0 一次</td><td>{@link ScorchDecalFx} 贴面软斑（仅方块命中）</td></tr>
 * </table>
 *
 * <h2>性能</h2>
 * 单场约 110~170 个自绘粒子，峰值在命中后前 0.5 s。三重上限：
 * 同屏最多 {@value #MAX_BLASTS} 场（超出丢最旧，旧场的烟已基本散开）；
 * 距离 &gt;{@value #LOD_FAR} 格降到 1/3 密度并停掉方块碎屑，&gt;{@value #LOD_SKIP} 格整场丢弃；
 * 共用池超过 {@value #BUDGET_HIGH} 粒时再降到 1/4。
 * 生命周期由 {@link #emit(float)} 的 {@code age > LIFE} 自动摘除，不需要外部清理。
 *
 * <h2>重复命中</h2>
 * 每次命中 new 一个 {@link Blast}，互不影响 —— 同一面墙连打 10 发就是 10 场演出
 * （超出 8 场时最早那场立即让位）。
 */
public final class TankBlastFx {

    /** 单场演出总时长（tick）。 */
    private static final int LIFE = 70;
    /** 同屏最多同时存在的爆炸。 */
    private static final int MAX_BLASTS = 6;
    /** 超过该距离降到 1/3 密度。 */
    private static final double LOD_FAR = 128.0D;
    /** 超过该距离整场跳过。 */
    private static final double LOD_SKIP = 256.0D;
    /** 共用粒子池高于此值时再降一档（多车同时开火时的保险丝）。 */
    private static final int BUDGET_HIGH = 2600;
    /** 碎片/烟沿法线外推的起点（格）：避免首帧粒子埋进表面里。 */
    private static final double LIFT = 0.10D;

    private static final List<Blast> BLASTS = new ArrayList<>();

    /**
     * 一次主炮命中。
     *
     * @param nx,ny,nz 命中面法线（单位向量，指向表面外侧）
     * @param dx,dy,dz 来袭方向（单位向量，指向表面）
     * @param surface  {@code ImpactSurface} 的 byte 值
     * @param power    威力系数（2.2 = 穿甲弹，3.0 = 破甲弹）
     */
    public static void spawn(double x, double y, double z,
                             double nx, double ny, double nz,
                             double dx, double dy, double dz,
                             byte surface, float power) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            return;
        }
        if (mc.player != null && mc.player.distanceToSqr(x, y, z) > LOD_SKIP * LOD_SKIP) {
            return;
        }
        if (BLASTS.size() >= MAX_BLASTS) {
            // 丢最旧的：旧场的火球（前 12 tick）早就结束了，剩下的是可以牺牲的余烟
            BLASTS.remove(0);
        }
        BLASTS.add(new Blast(x, y, z, nx, ny, nz, dx, dy, dz, surface, power));
    }

    /** 每渲染帧推进：按跨过的整数 tick 发射对应层（节奏与帧率无关）。 */
    public static void emit(float dt) {
        if (BLASTS.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            BLASTS.clear();
            return;
        }
        for (int i = BLASTS.size() - 1; i >= 0; i--) {
            Blast b = BLASTS.get(i);
            b.age += dt;
            while (b.emitted <= b.age && b.emitted <= LIFE) {
                emitTick(level, mc, b, b.emitted);
                b.emitted++;
            }
            if (b.age > LIFE) {
                BLASTS.remove(i);
            }
        }
    }

    /** 当前演出场数（诊断用）。 */
    public static int active() {
        return BLASTS.size();
    }

    private static void emitTick(ClientLevel level, Minecraft mc, Blast b, int t) {
        RandomSource rnd = level.random;
        boolean far = mc.player == null
                || mc.player.distanceToSqr(b.x, b.y, b.z) > LOD_FAR * LOD_FAR;
        int div = far ? 3 : 1;
        if (FxParticles.size() > BUDGET_HIGH) {
            div = Math.max(div, 4);
        }
        float s = Mth.clamp(b.power, 0.7F, 2.6F);
        // 波前/尘环的尺度与「火球尺寸」解耦：火球按 s 线性放大是对的，但冲击波半径
        // 若也乘 2.2，9 tick 内就会扩到 9 格开外 —— 120mm 的战斗部直径没有那么夸张。
        // 0.6 + 0.4·s ⇒ s=2.2 时只有 1.48 倍，最终半径约 5 格。
        double wave = 0.6D + 0.4D * s;
        // 所有层的共同起点：命中点沿法线抬起 LIFT，粒子不埋进表面
        final double ox = b.x + b.nx * LIFT;
        final double oy = b.y + b.ny * LIFT;
        final double oz = b.z + b.nz * LIFT;

        // ---------------- t=0：白热闪光 + 焦痕 + 方块碎屑 ----------------
        if (t == 0) {
            // 三枚叠置光盘：中心最亮、外围两层带色，加起来才有「爆闪」的体积感。
            // ⚠️ 尺寸按 flare_glow 的实际衰减放大（alpha 均值 33/255，约 24% 半径处才半亮），
            //    否则「贴图半径 = 可见半径」的实际可见范围只有 1/4。
            FxParticles.add(FxParticles.glow(ox, oy, oz, 0.0D, 0.0D, 0.0D,
                    3.0F, 2.0F * s, 2.8F * s, 0xFFFFFF, 0xFFE6B0, 0.95F));
            FxParticles.add(FxParticles.glow(ox, oy, oz, 0.0D, 0.0D, 0.0D,
                    5.0F, 1.4F * s, 2.2F * s, 0xFFF6D0, 0xFFA53A, 0.80F));
            FxParticles.add(FxParticles.glow(
                    ox + b.nx * 0.25D, oy + b.ny * 0.25D, oz + b.nz * 0.25D,
                    0.0D, 0.0D, 0.0D, 7.0F, 1.8F * s, 3.4F * s,
                    0xFFB659, 0xC63A0E, 0.55F));

            // 焦痕：只有方块命中才留（贴到实体上会浮在半空）
            if (b.blockHit) {
                ScorchDecalFx.spawn(b.x, b.y, b.z, b.nx, b.ny, b.nz,
                        0.80F * s, 0.70F);
            }
        }

        // ---------------- 碎片飞溅：火花 + 高温碎块（0~4）----------------
        if (t <= 4) {
            int sparks = 12 / div + 2;
            for (int i = 0; i < sparks; i++) {
                double[] dir = hemisphere(rnd, b.rx, b.ry, b.rz);
                double sp = (0.42D + rnd.nextDouble() * 0.95D) * s;
                // 掠射：沿面内下游分量再推一把，火花贴着表面"擦出去"
                double sk = 0.55D * b.skew;
                FxParticles.P p = FxParticles.add(FxParticles.glow(
                        ox, oy, oz,
                        dir[0] * sp + b.sx * sk + b.nx * 0.15D,
                        dir[1] * sp + b.sy * sk + b.ny * 0.15D,
                        dir[2] * sp + b.sz * sk + b.nz * 0.15D,
                        6.0F + rnd.nextFloat() * 11.0F, 0.26F * s, 0.06F,
                        0xFFF3C4, 0xFF5E18, 1.0F));
                p.gravity = 0.045F;
                p.drag = 0.94F;
                p.stretch = true;
                p.stretchLen = 2.2F;
            }

            // 高温碎块：速度慢、体积大、亮度低，补足「炸开的装甲屑」的重量感
            int chunks = 5 / div + 1;
            for (int i = 0; i < chunks; i++) {
                double[] dir = hemisphere(rnd, b.rx, b.ry, b.rz);
                double sp = (0.12D + rnd.nextDouble() * 0.26D) * s;
                FxParticles.P p = FxParticles.add(FxParticles.glow(
                        ox, oy, oz,
                        dir[0] * sp, dir[1] * sp + 0.10D, dir[2] * sp,
                        14.0F + rnd.nextFloat() * 10.0F, 0.18F * s, 0.05F,
                        0xFF9A38, 0x8A1E05, 0.85F));
                p.gravity = 0.055F;
                p.drag = 0.97F;
                p.stretch = true;
                p.stretchLen = 1.4F;
            }
        }

        // ---------------- 火球（0~12）----------------
        if (t <= 12) {
            int n = 3 / div + 1;
            // 越靠后越暗越散：白黄（0~4）→ 橙红（5~8）→ 暗红余焰（9~12）
            int c0 = t <= 4 ? 0xFFF4C8 : (t <= 8 ? 0xFFC46B : 0xE0661A);
            int c1 = t <= 4 ? 0xFF8A2A : (t <= 8 ? 0xD94E1A : 0x7A1A05);
            float a = t <= 4 ? 0.90F : (t <= 8 ? 0.72F : 0.50F);
            for (int i = 0; i < n; i++) {
                double[] dir = hemisphere(rnd, b.rx, b.ry, b.rz);
                double rad = rnd.nextDouble() * 0.75D * s;
                FxParticles.P p = FxParticles.add(FxParticles.glow(
                        ox + dir[0] * rad, oy + dir[1] * rad, oz + dir[2] * rad,
                        dir[0] * 0.22D + b.nx * 0.12D + b.sx * 0.18D * b.skew,
                        dir[1] * 0.22D + b.ny * 0.12D + b.sy * 0.18D * b.skew,
                        dir[2] * 0.22D + b.nz * 0.12D + b.sz * 0.18D * b.skew,
                        7.0F + rnd.nextFloat() * 5.0F,
                        1.15F * s, 3.1F * s, c0, c1, a));
                p.drag = 0.90F;
            }
        }

        // ---------------- 冲击波环：面内高速扩张（0~9）----------------
        // 逐 tick 在新的半径上重画一圈：读作「一道波前从命中点贴着表面扫过去」。
        // 速度给面内方向，是为了让粒子自己继续往外飘，环不会停在原地。
        if (t <= 9) {
            double rr = (0.35D + t * 0.36D) * wave;
            int n = Math.max(5, 9 / div);
            double speed = (0.42D + 0.18D * (9 - t) / 9.0D) * wave;
            for (int i = 0; i < n; i++) {
                double ang = (i + rnd.nextDouble() * 0.7D) / n * Math.PI * 2.0D;
                double ca = Math.cos(ang);
                double sa = Math.sin(ang);
                double ux = b.t1x * ca + b.t2x * sa;
                double uy = b.t1y * ca + b.t2y * sa;
                double uz = b.t1z * ca + b.t2z * sa;
                FxParticles.P p = FxParticles.add(FxParticles.glow(
                        ox + ux * rr, oy + uy * rr, oz + uz * rr,
                        ux * speed, uy * speed, uz * speed,
                        6.0F + rnd.nextFloat() * 4.0F, 0.34F * s, 0.04F,
                        0xFFF0D0, 0xFF6A18, 0.55F));
                p.drag = 0.88F;
            }
        }

        // ---------------- 冲击尘环（0~14，金属/玻璃/实体不出）----------------
        if (t <= 14 && b.dustRing) {
            double rr = (0.40D + t * 0.24D) * wave;
            int n = 3 / div + 1;
            int dust = b.dustRgb;
            int dustDark = darken(dust, 0.62F);
            for (int i = 0; i < n; i++) {
                double ang = rnd.nextDouble() * Math.PI * 2.0D;
                double ca = Math.cos(ang);
                double sa = Math.sin(ang);
                double ux = b.t1x * ca + b.t2x * sa;
                double uy = b.t1y * ca + b.t2y * sa;
                double uz = b.t1z * ca + b.t2z * sa;
                FxParticles.P p = FxParticles.add(FxParticles.smoke(
                        ox + ux * rr, oy + uy * rr, oz + uz * rr,
                        ux * 0.22D, uy * 0.22D + 0.02D, uz * 0.22D,
                        16.0F + rnd.nextFloat() * 9.0F, 0.36F * s, 1.4F * s,
                        dust, dustDark, 0.50F));
                p.drag = 0.90F;
                p.fadeIn = 0.10F;
                p.fadePow = 1.2F;
            }
        }

        // ---------------- 浓烟柱（2~34）----------------
        if (t >= 2 && t <= 34) {
            int n = 1 + (t <= 12 ? 1 : 0) / div;
            for (int i = 0; i < n; i++) {
                double spread = 0.45D * s;
                double dxo = (rnd.nextDouble() - 0.5D) * spread;
                double dzo = (rnd.nextDouble() - 0.5D) * spread;
                FxParticles.P p = FxParticles.add(FxParticles.smoke(
                        ox + dxo + b.nx * 0.2D, oy + dzo * 0.4D + b.ny * 0.2D,
                        oz + dzo + b.nz * 0.2D,
                        b.nx * 0.09D + (rnd.nextDouble() - 0.5D) * 0.05D + b.sx * 0.10D * b.skew,
                        0.11D + rnd.nextDouble() * 0.08D + b.ny * 0.09D,
                        b.nz * 0.09D + (rnd.nextDouble() - 0.5D) * 0.05D + b.sz * 0.10D * b.skew,
                        40.0F + rnd.nextFloat() * 32.0F, 0.55F * s, 2.3F * s,
                        0x4A443E, 0x1B1917, 0.62F));
                p.drag = 0.986F;
                // 烟整体仍要随浮力上升：-vy 的负重力 = 向上加速
                p.gravity = -0.0025F;
                p.fadeIn = 0.14F;
            }
        }

        // ---------------- 方块碎屑（仅方块命中、仅近处、0~2）----------------
        if (b.blockHit && t <= 2 && !far) {
            for (int i = 0; i < 9; i++) {
                double[] dir = hemisphere(rnd, b.rx, b.ry, b.rz);
                double sp = 0.20D + rnd.nextDouble() * 0.42D;
                level.addParticle(new BlockParticleOption(ParticleTypes.BLOCK, b.debris),
                        ox, oy, oz,
                        dir[0] * sp + b.sx * 0.20D * b.skew,
                        dir[1] * sp + b.ny * 0.12D + 0.28D,
                        dir[2] * sp + b.sz * 0.20D * b.skew);
            }
        }
    }

    /** 半球均匀随机方向（落在 axis 正侧）。 */
    private static double[] hemisphere(RandomSource rnd, double ax, double ay, double az) {
        double u = rnd.nextDouble() * 2.0D - 1.0D;
        double ang = rnd.nextDouble() * Math.PI * 2.0D;
        double s = Math.sqrt(Math.max(0.0D, 1.0D - u * u));
        double x = s * Math.cos(ang);
        double y = u;
        double z = s * Math.sin(ang);
        double dot = x * ax + y * ay + z * az;
        if (dot < 0.0D) {
            x -= 2.0D * dot * ax;
            y -= 2.0D * dot * ay;
            z -= 2.0D * dot * az;
        }
        return new double[]{x, y, z};
    }

    private static int darken(int rgb, float k) {
        int r = Mth.clamp(Math.round(((rgb >> 16) & 0xFF) * k), 0, 255);
        int g = Mth.clamp(Math.round(((rgb >> 8) & 0xFF) * k), 0, 255);
        int b = Mth.clamp(Math.round((rgb & 0xFF) * k), 0, 255);
        return (r << 16) | (g << 8) | b;
    }

    /** 命中点的局部基（构造时一次算好，之后每 tick 只读）。 */
    private static final class Blast {
        final double x;
        final double y;
        final double z;
        /** 命中面法线（单位）。 */
        final double nx;
        final double ny;
        final double nz;
        /** 碎屑/火球主轴 = 来袭方向关于命中面的镜像（单位，指向表面外侧）。 */
        final double rx;
        final double ry;
        final double rz;
        /** 面内两条正交切向（单位）。 */
        final double t1x;
        final double t1y;
        final double t1z;
        final double t2x;
        final double t2y;
        final double t2z;
        /** 面内下游方向（单位；垂直入射时为 0）与掠射程度 0..1。 */
        final double sx;
        final double sy;
        final double sz;
        final double skew;
        final byte surface;
        final float power;
        /** 尘土颜色、命中方块状态（碎屑用）；实体命中时 blockHit = false。 */
        final int dustRgb;
        final BlockState debris;
        /** 是否方块命中（决定碎屑 + 焦痕）与是否出尘土环（金属/玻璃/实体不出）。 */
        final boolean blockHit;
        final boolean dustRing;
        float age;
        int emitted;

        Blast(double x, double y, double z,
              double nx, double ny, double nz,
              double dx, double dy, double dz,
              byte surface, float power) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.surface = surface;
            this.power = power;

            // ---- 法线兜底 ----
            double nl = Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (nl < 1.0E-4D) {
                nx = 0.0D;
                ny = 1.0D;
                nz = 0.0D;
                nl = 1.0D;
            }
            nx /= nl;
            ny /= nl;
            nz /= nl;
            this.nx = nx;
            this.ny = ny;
            this.nz = nz;

            // ---- 切向基：n × 参考轴。参考轴不能与 n 平行，否则叉积退化 ----
            double rx = 0.0D;
            double ry = 1.0D;
            double rz = 0.0D;
            if (Math.abs(ny) > 0.9D) {
                rx = 1.0D;
                ry = 0.0D;
            }
            double ux = ny * rz - nz * ry;
            double uy = nz * rx - nx * rz;
            double uz = nx * ry - ny * rx;
            double ul = Math.sqrt(ux * ux + uy * uy + uz * uz);
            if (ul < 1.0E-6D) {
                ux = 1.0D;
                uy = 0.0D;
                uz = 0.0D;
                ul = 1.0D;
            }
            ux /= ul;
            uy /= ul;
            uz /= ul;
            this.t1x = ux;
            this.t1y = uy;
            this.t1z = uz;
            // t2 = n × t1（两者都是单位且正交，无需再归一化）
            this.t2x = ny * uz - nz * uy;
            this.t2y = nz * ux - nx * uz;
            this.t2z = nx * uy - ny * ux;

            // ---- 来袭方向 → 反射主轴 + 面内下游分量 ----
            double dl = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dl < 1.0E-4D) {
                dx = -nx;
                dy = -ny;
                dz = -nz;
                dl = 1.0D;
            }
            dx /= dl;
            dy /= dl;
            dz /= dl;
            double dot = dx * nx + dy * ny + dz * nz;
            double mrx = dx - 2.0D * dot * nx;
            double mry = dy - 2.0D * dot * ny;
            double mrz = dz - 2.0D * dot * nz;
            double ml = Math.sqrt(mrx * mrx + mry * mry + mrz * mrz);
            if (ml < 1.0E-4D) {
                // 退化：直接沿法线抛出
                mrx = nx;
                mry = ny;
                mrz = nz;
            } else {
                mrx /= ml;
                mry /= ml;
                mrz /= ml;
            }
            // 反射主轴必须朝表面外，入射方向写反时（客户端/服务端约定不一致）兜回来
            if (mrx * nx + mry * ny + mrz * nz < 0.0D) {
                mrx = nx;
                mry = ny;
                mrz = nz;
            }
            this.rx = mrx;
            this.ry = mry;
            this.rz = mrz;

            double px = dx - dot * nx;
            double py = dy - dot * ny;
            double pz = dz - dot * nz;
            double pl = Math.sqrt(px * px + py * py + pz * pz);
            if (pl < 1.0E-4D) {
                this.sx = 0.0D;
                this.sy = 0.0D;
                this.sz = 0.0D;
                this.skew = 0.0D;
            } else {
                this.sx = px / pl;
                this.sy = py / pl;
                this.sz = pz / pl;
                this.skew = Math.min(1.0D, pl);
            }

            // ---- 表面相关 ----
            this.dustRgb = ImpactSurface.dustRgb(surface);
            // 实体命中（VEHICLE / FLESH / UNKNOWN）没有真实方块：碎屑层与焦痕都不出
            boolean block = ImpactSurface.hasDebris(surface);
            this.blockHit = block;
            this.debris = block ? sampleBlock(x, y, z, nx, ny, nz) : Blocks.DIRT.defaultBlockState();
            // 尘土环只属于「会扬尘的地表」：金属/玻璃/载具/生物都不扬尘
            this.dustRing = block
                    && surface != ImpactSurface.METAL
                    && surface != ImpactSurface.GLASS
                    && surface != ImpactSurface.SOFT;
        }

        /** 取命中面后方的方块状态（碎屑用）；区块未加载时退泥土。 */
        private static BlockState sampleBlock(double x, double y, double z,
                                              double nx, double ny, double nz) {
            Minecraft mc = Minecraft.getInstance();
            ClientLevel level = mc.level;
            if (level == null) {
                return Blocks.DIRT.defaultBlockState();
            }
            BlockPos pos = BlockPos.containing(x - nx * 0.25D, y - ny * 0.25D, z - nz * 0.25D);
            if (!level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
                return Blocks.DIRT.defaultBlockState();
            }
            BlockState state = level.getBlockState(pos);
            return state.isAir() ? Blocks.DIRT.defaultBlockState() : state;
        }
    }

    private TankBlastFx() {
    }
}
