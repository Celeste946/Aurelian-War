package chinese.steel.com.client.fx;

import chinese.steel.com.entity.AircraftMissileEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 空空导弹尾烟（J-20 / F-14 共用，纯客户端，逐渲染帧模拟）。
 *
 * 做法参考 SuperbWarfare 卓越前线 {@code mediumTrail()} + {@code CustomFlareParticle}（其空防导弹 Ru-9M336 / Igla / Javelin 共用的尾烟），模拟管线沿用本项目
 * {@link FlareDecoyFx} 的约定（世界空间烟团 + 自定义渲染类型，取代寿命短、不膨胀的 2D 原版粒子）。移植的 SW 视觉基因：
 * - 按距离连续布烟：沿「上一帧尾喷口 → 本帧尾喷口」的线段每 {@value #SPACING} 格一枚（SW 同款 {@code while (i < deltaMovement.length())} 线段回填），任何速度下烟带都是连续的，
 * 不随弹速变稀/变密；
 * - 白热出生 → 暖灰冷却：烟团出生近白（焰心余温），约 0.9 s 内冷却到 SW 的目标色 (0.5, 0.43, 0.36) 暖灰，火箭羽流的经典色彩过程；
 * - 缓慢膨胀 + 长寿命消散：寿命 2.2~3.4 s（SW 名义寿命 160 tick，但 alpha ×0.93/tick 实际可见约 2~3 s，这里直接把寿命写成可见值），半径线性膨胀 + alpha 幂次衰减，烟带在空中悬挂
 * 渐散；
 * - 热浮力：烟团几乎不继承弹速（SW 出生速度为 0，纯靠浮力上飘），只带微量反向漂移和上浮，烟带「留在身后」而不是跟着弹跑；
 * - 发动机光晕：尾喷口每帧绘制两层加色光晕（白热核心 + 橙晕，抖闪），对应 SW 弹尾的持续辉光。
 *
 * RAM-RIM116A 专属轨迹：烟柱更细（布点间距 {@value #RAM_SPACING} 格、半径约 AIM 系的 60%）、寿命更短（{@value #RAM_PUFF_LIFE_MIN}~ {@value #RAM_PUFF_LIFE_MAX} s）、配色偏冷
 * 白（白热出生 → 浅灰白消散），并叠加小尺寸的喷口光晕与离筒瞬间的短促白闪，一眼可辨「近防小弹」，21 发齐射也不会糊成烟墙。不使用锥壳/带状几何，尾焰表现只用已验证的径向软边 billboard
 * （几何上不可能出方形）。
 *
 * 导弹命中/消失后其烟团转入孤儿池继续模拟到自然消散（爆点烟云残留）；状态按实体 id 缓存，逐帧清理已消失的弹。烟团按距离布点意味着与 tick 率/帧率无关，多人模式下任何被追踪的导弹（含对
 * 手的）都会正确拉烟。
 */
public final class AamTrailFx {

    /** 烟团布点间距（格，SW mediumTrail 的 1.5 同级）。 */
    private static final double SPACING = 1.4D;
    /** RAM 烟带布点间距（格）：更细的烟柱需要更密的采样才连续。 */
    private static final double RAM_SPACING = 1.0D;
    /** 尾喷口离弹心距离（格）：弹体网格半长 1.0 + 0.4 余量（与弹体网格一致）。 */
    private static final double TAIL_OFFSET = 1.4D;
    /** RAM 导弹尾喷口离弹心距离（格）：弹尾在 +0.89 格，留 0.01 余量。 */
    private static final double RAM_TAIL_OFFSET = 0.90D;
    /** 烟团寿命范围（秒）：SW alpha×0.93/tick 的实际可见时长。 */
    private static final float PUFF_LIFE_MIN = 2.2F;
    private static final float PUFF_LIFE_MAX = 3.4F;
    /** RAM 烟团寿命范围（秒）：短寿命细烟，弹过后很快散尽。 */
    private static final float RAM_PUFF_LIFE_MIN = 1.2F;
    private static final float RAM_PUFF_LIFE_MAX = 1.8F;
    /** RAM 离筒短闪时长（tick）：发射瞬间的白色喷焰，5 tick ≈ 0.25 s。 */
    private static final float RAM_FLASH_TICKS = 5.0F;
    /** 烟团位置抖动半径（格，SW ±0.125 同级）。 */
    private static final double JITTER = 0.15D;
    /** 单枚导弹的烟团上限（兜底防炸：3.4 s × 64 格/s ÷ 1.4 ≈ 155，稍裁）。 */
    private static final int PUFF_MAX = 130;
    /** 孤儿烟团池上限（多枚导弹同帧命中时爆点烟云的总量预算）。 */
    private static final int ORPHAN_MAX = 480;
    /** 时间步长钳制（秒）：切维度/卡顿后不让烟团瞬移一大段。 */
    private static final float MAX_DT = 0.10F;

    private static final Map<Integer, Trail> TRAILS = new HashMap<>();
    private static final List<Puff> ORPHANS = new ArrayList<>();
    private static long orphanLastNanos;

    /** 注册世界渲染钩子（与 {@link FlareDecoyFx#init()} 同一时机调用）。 */
    public static void init() {
        // 无光影：AFTER_TRANSLUCENT；光影：提前到 BEFORE_ENTITIES（云层之前），
        // 避免高高度/云上场景被 Iris 的云层深度硬裁成截断。
        WorldRenderEvents.BEFORE_ENTITIES.register(ctx -> render(ctx, true));
        WorldRenderEvents.AFTER_TRANSLUCENT.register(ctx -> render(ctx, false));
    }

    private AamTrailFx() {
    }

    private static void render(WorldRenderContext ctx, boolean early) {
        // 烟特效的 compat 判定：只在当前光影状态对应的那个阶段绘制。
        if (IcbmShaderCompat.compat("smoke", true) != early) {
            return;
        }
        if (IcbmShaderCompat.isRenderingShadowPass()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        MultiBufferSource buffers = ctx.consumers();
        PoseStack pose = ctx.matrixStack();
        if (level == null || buffers == null || pose == null) {
            TRAILS.clear();
            ORPHANS.clear();
            return;
        }

        // 收集所有可见导弹，清掉已消失弹的状态（烟团转孤儿池，爆点烟云残留）。
        // RAM-RIM116A 不再跳过：走下方专属的细冷白烟柱 + 小光晕 + 离筒短闪。
        Set<Integer> active = new HashSet<>();
        List<AircraftMissileEntity> missiles = new ArrayList<>();
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (e instanceof AircraftMissileEntity m && !m.isRemoved()) {
                missiles.add(m);
                active.add(m.getId());
            }
        }
        Iterator<Map.Entry<Integer, Trail>> ti = TRAILS.entrySet().iterator();
        while (ti.hasNext()) {
            Map.Entry<Integer, Trail> entry = ti.next();
            if (!active.contains(entry.getKey())) {
                ORPHANS.addAll(entry.getValue().puffs);
                ti.remove();
            }
        }
        while (ORPHANS.size() > Mth.ceil(ORPHAN_MAX * FxQuality.puffCap())) {
            ORPHANS.remove(0);
        }

        Camera camera = ctx.camera();
        Vec3 camPos = camera.getPosition();
        Vec3 left = new Vec3(camera.getLeftVector());
        Vec3 up = new Vec3(camera.getUpVector());
        float partial = ctx.tickDelta();
        long now = System.nanoTime();

        pose.pushPose();
        pose.translate(-camPos.x, -camPos.y, -camPos.z);
        Matrix4f mat = pose.last().pose();
        VertexConsumer smokeVc = buffers.getBuffer(FlareRenderTypes.SMOKE);
        VertexConsumer glowVc = buffers.getBuffer(FlareRenderTypes.GLOW);

        float orphanDt = frameDt(now);
        stepAndDrawPuffs(ORPHANS, orphanDt, smokeVc, mat, left, up);

        for (AircraftMissileEntity missile : missiles) {
            Trail tr = TRAILS.computeIfAbsent(missile.getId(),
                    id -> new Trail(missile.model() == AircraftMissileEntity.MODEL_RAM));
            // 距离 LOD：远处布点间距放大（烟团密度线性下降）、光晕超距不画。
            // 距离平方只算一次，step / 光晕共用。
            double distSqr = camPos.distanceToSqr(missile.position());
            Vec3 tail = step(tr, missile, partial, now, distSqr);
            stepAndDrawPuffs(tr.puffs, tr.dt, smokeVc, mat, left, up);
            drawExhaustGlow(glowVc, mat, left, up, tail, tr,
                    missile, camPos, partial);
        }
        pose.popPose();
    }

    /** 导弹本帧的尾喷口位置（弹心插值后沿飞行方向反推尾长；方向同时缓存到 Trail）。 */
    private static Vec3 tailOf(AircraftMissileEntity m, float partial, Trail tr) {
        double x = Mth.lerp(partial, m.xo, m.getX());
        double y = Mth.lerp(partial, m.yo, m.getY());
        double z = Mth.lerp(partial, m.zo, m.getZ());
        Vec3 motion = m.getDeltaMovement();
        double len = motion.length();
        Vec3 dir = len > 1.0E-4D ? motion.scale(1.0D / len) : new Vec3(0, 0, 1);
        tr.dirX = dir.x;
        tr.dirY = dir.y;
        tr.dirZ = dir.z;
        double offset = tr.ram ? RAM_TAIL_OFFSET : TAIL_OFFSET;
        return new Vec3(x, y, z).subtract(dir.scale(offset));
    }

    // ---------------------------------------------------------------- 模拟

    /**
     * 推进一枚导弹的烟团状态，返回本帧尾喷口位置（供光晕绘制）。
     *
     * 布点用线段重采样：累计「上一帧尾喷口 → 本帧尾喷口」的长度，每满 {@link #SPACING}（RAM 用 {@link #RAM_SPACING}）格在该距离处落一枚烟团，与 SW 的按位移回填同构，高速 3.2
     * 格/tick 与低速 0.9 格/tick 拉出的烟带密度一致。距离 LOD：{@code distSqr} 超出 {@link FxQuality} 的起点后布点间距线性放大（最多 3 倍），远处烟团数按比例下降、烟带仍连续。
     */
    private static Vec3 step(Trail tr, AircraftMissileEntity m, float partial, long now,
                             double distSqr) {
        float dt = tr.lastNanos == 0L ? (1.0F / 60.0F) : (now - tr.lastNanos) / 1.0E9F;
        tr.lastNanos = now;
        if (!(dt > 0.0F) || !Float.isFinite(dt)) {
            dt = 1.0F / 60.0F;
        }
        dt = Math.min(dt, MAX_DT);
        tr.dt = dt;
        double spacing = (tr.ram ? RAM_SPACING : SPACING) * FxQuality.spacingScale(distSqr);

        Vec3 tail = tailOf(m, partial, tr);

        if (!tr.hasPos) {
            // 首帧：烟带从出膛位置开始
            tr.hasPos = true;
            tr.lastX = tail.x;
            tr.lastY = tail.y;
            tr.lastZ = tail.z;
            tr.puffs.add(newPuff(tr, tail));
            return tail;
        }

        double dx = tail.x - tr.lastX;
        double dy = tail.y - tr.lastY;
        double dz = tail.z - tr.lastZ;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len > 1.0E-6D) {
            double walked = 0.0D;
            while (tr.acc + (len - walked) >= spacing) {
                walked += spacing - tr.acc;
                tr.acc = 0.0D;
                double k = walked / len;
                tr.puffs.add(newPuff(tr, new Vec3(
                        tr.lastX + dx * k, tr.lastY + dy * k, tr.lastZ + dz * k)));
            }
            tr.acc += len - walked;
        }
        tr.lastX = tail.x;
        tr.lastY = tail.y;
        tr.lastZ = tail.z;

        while (tr.puffs.size() > Mth.ceil(PUFF_MAX * FxQuality.puffCap())) {
            tr.puffs.remove(0);
        }
        return tail;
    }

    /** 新烟团：位置抖动 + 微弱反向漂移 + 上浮初速（SW 烟团「留在原地慢慢飘」的语义）。 */
    private static Puff newPuff(Trail tr, Vec3 at) {
        RandomSource random = tr.random;
        Puff p = new Puff();
        p.ram = tr.ram;
        p.x = at.x + (random.nextDouble() - 0.5D) * 2.0D * JITTER;
        p.y = at.y + (random.nextDouble() - 0.5D) * 2.0D * JITTER;
        p.z = at.z + (random.nextDouble() - 0.5D) * 2.0D * JITTER;
        p.vx = (random.nextDouble() - 0.5D) * 0.25D;
        p.vy = 0.12D + random.nextDouble() * 0.20D;
        p.vz = (random.nextDouble() - 0.5D) * 0.25D;
        if (tr.ram) {
            // 细烟：半径约 AIM 系的 60%，寿命短，飘散快（小弹尾烟不该悬挂太久）
            p.life = RAM_PUFF_LIFE_MIN
                    + random.nextFloat() * (RAM_PUFF_LIFE_MAX - RAM_PUFF_LIFE_MIN);
            p.size0 = 0.10F + random.nextFloat() * 0.07F;
        } else {
            p.life = PUFF_LIFE_MIN + random.nextFloat() * (PUFF_LIFE_MAX - PUFF_LIFE_MIN);
            p.size0 = 0.16F + random.nextFloat() * 0.12F;
        }
        return p;
    }

    /** 烟团物理推进 + 绘制（白热 → 暖灰、膨胀、幂次消散；孤儿烟团复用同一路径）。 */
    private static void stepAndDrawPuffs(List<Puff> puffs, float dt, VertexConsumer vc,
                                         Matrix4f mat, Vec3 left, Vec3 up) {
        Iterator<Puff> pi = puffs.iterator();
        while (pi.hasNext()) {
            Puff p = pi.next();
            p.age += dt;
            if (p.age >= p.life) {
                pi.remove();
                continue;
            }
            p.vy += 0.15D * dt;                        // 热烟上浮
            p.vx *= (1.0D - 0.5D * dt);                // 空气阻力
            p.vz *= (1.0D - 0.5D * dt);
            p.x += p.vx * dt;
            p.y += p.vy * dt;
            p.z += p.vz * dt;

            float k = Mth.clamp(p.age / p.life, 0.0F, 1.0F);
            float a = (p.ram ? 0.42F : 0.50F) * (float) Math.pow(1.0F - k, p.ram ? 1.6D : 1.5D)
                    * Mth.clamp(p.age / 0.06F, 0.0F, 1.0F);
            if (a <= 0.004F) {
                continue;
            }
            float r;
            float g;
            float b;
            if (p.ram) {
                // RAM 冷白细烟：白热出生 → 浅灰白（偏冷），约 0.45 s 冷却完
                float cool = Mth.clamp(p.age / 0.45F, 0.0F, 1.0F);
                r = Mth.lerp(cool, 1.00F, 0.72F);
                g = Mth.lerp(cool, 0.99F, 0.74F);
                b = Mth.lerp(cool, 0.97F, 0.77F);
            } else {
                // 白热出生（焰心余温）→ SW 目标色 (0.5, 0.43, 0.36) 暖灰，~0.9 s 冷却完
                float cool = Mth.clamp(p.age / 0.9F, 0.0F, 1.0F);
                r = Mth.lerp(cool, 1.00F, 0.55F);
                g = Mth.lerp(cool, 0.96F, 0.47F);
                b = Mth.lerp(cool, 0.88F, 0.38F);
            }
            float size = p.size0 + p.age * (p.ram ? 0.55F : 0.75F);
            // 每帧世界光：夜景/穿云时烟体自然变暗。
            float ls = IcbmShaderCompat.smokeLightScale(
                    net.minecraft.client.Minecraft.getInstance().level, p.x, p.y, p.z);
            quad(vc, mat, left, up, p.x, p.y, p.z, size, r * ls, g * ls, b * ls, a);
        }
    }

    /**
     * 尾喷口发动机光晕：白热内核 + 橙色外晕两层加色方片，逐帧抖闪（羽流喘动感）。
     *
     * 距离 LOD：入口按 {@link FxQuality#glowVisible} 统一剔除——AIM 系此前无上限（远处亚像素光晕纯属闪烁噪点），RAM 系旧的 256 格判断并入同一入口。离筒短闪同受此剔除。
     */
    private static void drawExhaustGlow(VertexConsumer vc, Matrix4f mat, Vec3 left, Vec3 up,
                                        Vec3 tail, Trail tr, AircraftMissileEntity missile,
                                        Vec3 camPos, float partial) {
        if (!FxQuality.glowVisible(camPos.distanceToSqr(tail))) {
            return;
        }
        float flick = 0.80F + 0.20F * tr.random.nextFloat();
        // 光影 HDR/Bloom 下加法热核容易过曝，乘统一衰减系数。
        float gs = IcbmShaderCompat.glowScale();
        if (!tr.ram) {
            quad(vc, mat, left, up, tail.x, tail.y, tail.z, 0.60F,
                    1.0F * gs, 0.62F * gs, 0.30F * gs, 0.40F * flick);
            quad(vc, mat, left, up, tail.x, tail.y, tail.z, 0.26F,
                    1.0F * gs, 0.96F * gs, 0.86F * gs, 0.85F * flick);
            return;
        }
        // 常规小光晕：暖橙外晕 + 冷白内核（比 AIM 系小一档，不与弹体抢视觉）
        quad(vc, mat, left, up, tail.x, tail.y, tail.z, 0.30F,
                1.0F * gs, 0.62F * gs, 0.32F * gs, 0.30F * flick);
        quad(vc, mat, left, up, tail.x, tail.y, tail.z, 0.15F,
                1.0F * gs, 0.98F * gs, 0.94F * gs, 0.72F * flick);
        // 离筒短闪：前 5 tick 从 0.55 格扩散到 1.3 格，亮度二次方衰减。
        float launchAge = missile.tickCount + partial;
        if (launchAge < RAM_FLASH_TICKS) {
            float p = Mth.clamp(launchAge / RAM_FLASH_TICKS, 0.0F, 1.0F);
            float size = 0.55F + 0.75F * p;
            float a = (1.0F - p) * (1.0F - p) * (0.90F + 0.10F * tr.random.nextFloat());
            quad(vc, mat, left, up, tail.x, tail.y, tail.z, size,
                    1.0F * gs, 0.55F * gs, 0.24F * gs, a * 0.55F);
            quad(vc, mat, left, up, tail.x, tail.y, tail.z, size * 0.62F,
                    1.0F * gs, 0.99F * gs, 0.96F * gs, a);
        }
    }

    /** 全局帧步长（孤儿烟团没有所属 Trail，单独记时）。 */
    private static float frameDt(long now) {
        float dt = orphanLastNanos == 0L ? (1.0F / 60.0F) : (now - orphanLastNanos) / 1.0E9F;
        orphanLastNanos = now;
        if (!(dt > 0.0F) || !Float.isFinite(dt)) {
            dt = 1.0F / 60.0F;
        }
        return Math.min(dt, MAX_DT);
    }

    /** 相机朝向 quad（POSITION_COLOR_TEX，与 {@link FlareDecoyFx} 同构）。 */
    private static void quad(VertexConsumer vc, Matrix4f mat, Vec3 left, Vec3 up,
                             double x, double y, double z, float size,
                             float r, float g, float b, float a) {
        float lx = (float) (left.x * size);
        float ly = (float) (left.y * size);
        float lz = (float) (left.z * size);
        float ux = (float) (up.x * size);
        float uy = (float) (up.y * size);
        float uz = (float) (up.z * size);
        // 面法线 = left × up：billboard 正对相机，光影重算法线光照时不会忽明忽暗。
        float nx = ly * uz - lz * uy;
        float ny = lz * ux - lx * uz;
        float nz = lx * uy - ly * ux;
        float nl = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (nl > 1.0E-6F) {
            nx /= nl;
            ny /= nl;
            nz /= nl;
        } else {
            nx = 0.0F;
            ny = 1.0F;
            nz = 0.0F;
        }
        float px = (float) x;
        float py = (float) y;
        float pz = (float) z;

        vc.vertex(mat, px - lx - ux, py - ly - uy, pz - lz - uz)
                .color(r, g, b, a).uv(0.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(mat, px + lx - ux, py + ly - uy, pz + lz - uz)
                .color(r, g, b, a).uv(1.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(mat, px + lx + ux, py + ly + uy, pz + lz + uz)
                .color(r, g, b, a).uv(1.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(mat, px - lx + ux, py - ly + uy, pz - lz + uz)
                .color(r, g, b, a).uv(0.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
    }

    // ---------------------------------------------------------------- 状态

    /** 单枚导弹的尾烟状态（烟团列表 + 线段重采样游标）。 */
    private static final class Trail {
        final List<Puff> puffs = new ArrayList<>();
        final RandomSource random = RandomSource.create();
        /** RAM 专属参数：细冷白短烟 + 小光晕 + 离筒短闪（见类 javadoc）。 */
        final boolean ram;
        double lastX;
        double lastY;
        double lastZ;
        double acc;
        boolean hasPos;
        float dt = 1.0F / 60.0F;
        long lastNanos;
        /** 最近一次采样的飞行方向（尾焰轴 = 反方向）。 */
        double dirX;
        double dirY;
        double dirZ = 1.0D;

        Trail(boolean ram) {
            this.ram = ram;
        }
    }

    /** 一团烟：世界空间位置 + 微弱漂移速度 + 寿命。 */
    private static final class Puff {
        /** 是否 RAM 细冷白烟（颜色/尺寸/消散曲线与 AIM 系不同）。 */
        boolean ram;
        double x;
        double y;
        double z;
        double vx;
        double vy;
        double vz;
        float age;
        float life;
        float size0;
    }
}
