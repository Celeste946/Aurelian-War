package chinese.steel.com.client.fx;

import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.J20Entity;
import com.mojang.blaze3d.vertex.BufferBuilder;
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
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * <b>J-20 / F-14 尾部尾烟</b> —— 1:1 复刻「永无止境」(ywzj_vehicle) 的
 * {@code SmokeCloudParticle} 云团粒子（纯客户端，逐渲染帧模拟）。
 *
 * <h2>复刻来源与参数</h2>
 * 对照 {@code FixedWingVehicle#tickParticle} + {@code ParticleUtil#spawnEngineSmoke}
 * + {@code SmokeCloudParticle} + {@code SmokeCloudOption}：
 * <ul>
 *   <li><b>形态</b>：面向相机的云团 billboard，18 帧烟雾图集
 *       （{@link ExhaustRenderTypes#SMOKE_TEXTURE}，6×3×16px，2px 留白），
 *       帧号随年龄推进 —— 图片从紧凑小球翻涌成蓬松云团再消散；</li>
 *   <li><b>生命周期</b>：{@value #LIFE_TICKS} tick；尺寸
 *       {@value #START_SIZE} → {@value #END_SIZE} 格（半宽，进度曲线
 *       {@code 1-(1-p)^8}，前段膨胀快、后段定型）；</li>
 *   <li><b>颜色</b>：起始灰 {@value #START_RGB} / alpha {@value #START_ALPHA}，
 *       随进度线性趋向黑色 / 0 —— 与 ywzj 两色构造器一致；</li>
 *   <li><b>物理</b>：出生速度沿机尾 0.3 格/tick + 每轴 ±0.025 随机；
 *       每 tick 先重力（{@code yd -= 0.04×0.005}）再位移，随后
 *       vanilla friction 0.98 + 水平额外阻尼 0.88；</li>
 *   <li><b>发射节奏</b>：每台发动机每
 *       {@code clamp(10 - 油门×100/10, 3, 10) + 1} tick 喷一团
 *       （满油门约 4 tick、怠速约 11 tick），与 ywzj 的
 *       {@code engineParticleTick > threshold} 同式。</li>
 * </ul>
 * 旧的「双面交叉 ribbon 烟带 + 喷口烟团 + 凝结尾迹」整体停用：ywzj 的飞机尾烟
 * 只有这一种云团，形状/效果要一致就不再叠加其它几何。
 *
 * <h2>光照</h2>
 * ywzj 的 {@code SmokeCloudParticle#getLightColor()} 恒返回 15728880（全亮），
 * 因此这里不再按世界光衰减烟体颜色 —— 昼夜/穿云时颜色不变。
 *
 * <h2>门控与清理</h2>
 * 有控制者（{@link Entity#getControllingPassenger()}）才继续喷射；下机后停止
 * 喷射，已有云团按 20 tick 自然消散（ywzj 同款，无额外淡出）。距离超过
 * {@value #MAX_DIST} 格清空该机状态。
 *
 * <h2>光影兼容（管线后直绘 —— 任何光影包 100% 不改色）</h2>
 * 与旧烟带相同的两段式管线：无光影走 {@code AFTER_TRANSLUCENT} + vanilla
 * emissive（{@link ExhaustRenderTypes#PUFF}）；有光影走 {@code WorldRenderEvents.END}
 * + 自研 {@code chbs_exhaust} 程序（{@link ExhaustRenderTypes#POST_PUFF}），
 * Iris 的 composite→final 全链已在 {@code @At("RETURN")} 注入前跑完，
 * 几何直接进主 framebuffer ⇒ 不进 G-Buffer、不吃 tonemap/bloom/颜色分级。
 * 阶段判定与渲染类型判定共用 {@link ExhaustRenderTypes#postPathActive()}。
 */
public final class J20ExhaustFx {

    // ---------------------------------------------------------------- ywzj 参数

    /** 云团寿命（tick）：{@code SmokeCloudOption.life}。 */
    private static final int LIFE_TICKS = 20;
    /** 初始/最终尺寸（格，半宽）：{@code size / endSize}。 */
    private static final float START_SIZE = 0.3F;
    private static final float END_SIZE = 0.4F;
    /** 初始 alpha：{@code SmokeCloudOption.alpha}。 */
    private static final float START_ALPHA = 0.7F;
    /** 起始灰度（结束色为黑）：{@code 0.3, 0.3, 0.3 → 0, 0, 0}。 */
    private static final float START_RGB = 0.3F;
    /** 重力系数：每 tick {@code yd -= 0.04 × gravity}。 */
    private static final float GRAVITY = 0.005F;
    /** 出生速度：{@code getLookAngle().normalize().scale(-0.3)}。 */
    private static final double BACKWARD_SPEED = 0.3D;
    /** vanilla {@code Particle.friction}。 */
    private static final float FRICTION = 0.98F;
    /** {@code SmokeCloudParticle} 额外的水平阻尼。 */
    private static final float HORIZONTAL_DAMP = 0.88F;

    // ---------------------------------------------------------------- 图集

    /** 图集帧数（changing_cloud 的 18 帧序列）。 */
    private static final int FRAMES = 18;
    private static final int ATLAS_COLS = 6;
    /** 单帧像素与图集留白（与生成脚本一致）。 */
    private static final int FRAME_PX = 16;
    private static final int PADDING_PX = 2;
    private static final int CELL_PX = FRAME_PX + PADDING_PX * 2;
    private static final int ATLAS_W = ATLAS_COLS * CELL_PX;
    private static final int ATLAS_H = 3 * CELL_PX;

    // ---------------------------------------------------------------- 运行参数

    /** 最大绘制距离（格）：与尾焰一致。 */
    private static final double MAX_DIST = 288.0D;
    /** 帧步长上限（秒）：切维度/卡顿后不让云团瞬移。 */
    private static final float MAX_DT = 0.10F;
    /** 每秒 tick 数。 */
    private static final float TICKS_PER_SECOND = 20.0F;

    private static final Map<Integer, AircraftState> STATES = new HashMap<>();
    private static final List<Entity> AIRCRAFT = new ArrayList<>();
    private static final Set<Integer> SEEN = new HashSet<>();

    private static final Quaternionf Q = new Quaternionf();
    private static final Vector3f NOSE = new Vector3f();
    private static final Vector3f UP = new Vector3f();
    private static final Vector3f RIGHT = new Vector3f();

    /**
     * 顶点法线固定为 vanilla 双方向光的主方向（0.2, 1, −0.7 归一化）。
     *
     * <p>ywzj 的 {@code SmokeCloudParticle} 恒全亮（{@code getLightColor}=15728880），
     * 而 vanilla emissive / 自研 {@code chbs_exhaust} 程序仍会做
     * {@code minecraft_mix_light}：法线对齐光照方向时 lightAccum 恒 1.0，
     * 与全亮一致；若像旧烟团那样用 billboard 法线，镜头转动会让亮度在
     * 0.4~1.0 之间摆动，云团忽明忽暗。
     */
    private static final float LIGHT_NX = 0.1617F;
    private static final float LIGHT_NY = 0.8085F;
    private static final float LIGHT_NZ = -0.5659F;

    private static boolean initialized;

    /** 注册世界渲染钩子（在 {@link J20FlameFx#init()} 之后调用）。 */
    public static void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        // 无光影：AFTER_TRANSLUCENT + vanilla emissive。
        // 光影：END + 自研 chbs_exhaust 程序（直绘主 framebuffer，理由见类注释）。
        WorldRenderEvents.END.register(ctx -> render(ctx, true));
        WorldRenderEvents.AFTER_TRANSLUCENT.register(ctx -> render(ctx, false));
        chinese.steel.com.IcbmMod.LOGGER.info("[J20Exhaust] ywzj-style smoke cloud ready");
    }

    private J20ExhaustFx() {
    }

    /**
     * 双路径入口：postShader = true 对应 END 事件（光影直绘），
     * false 对应 AFTER_TRANSLUCENT（无光影基线）。
     * 阶段判定直接复用 {@link ExhaustRenderTypes#postPathActive()}——
     * 与渲染类型的判定必须同一个谓词，否则会出现「阶段是直绘、shader 未加载」
     * （null 程序崩渲染线程）或「类型是直绘、阶段却进了 Iris 管线」的错位。
     */
    private static void render(WorldRenderContext ctx, boolean postShader) {
        if (ExhaustRenderTypes.postPathActive() != postShader) {
            return;
        }
        MultiBufferSource buffers = postShader ? POST_BUFFERS : ctx.consumers();
        render(ctx, buffers);
        if (postShader) {
            // END 阶段 vanilla 已没有统一 endBatch 点，必须手动提交；
            // 自建 immediate source（独立 BufferBuilder）也不受 Iris 的
            // FullyBufferedMultiBufferSource LRU 桶约束。
            POST_BUFFERS.endBatch();
        }
    }

    /** 光影直绘路径的提交缓冲：独立 BufferBuilder，渲染线程专用，endBatch 后无残留。 */
    private static final MultiBufferSource.BufferSource POST_BUFFERS =
            MultiBufferSource.immediate(new BufferBuilder(8192));

    // ---------------------------------------------------------------- 渲染

    private static void render(WorldRenderContext ctx, MultiBufferSource buffers) {
        if (IcbmShaderCompat.isRenderingShadowPass()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        PoseStack pose = ctx.matrixStack();
        Camera camera = ctx.camera();
        if (level == null || buffers == null || pose == null || camera == null) {
            STATES.clear();
            return;
        }

        Vec3 cam = camera.getPosition();
        Vec3 left = new Vec3(camera.getLeftVector());
        Vec3 up = new Vec3(camera.getUpVector());
        float partial = ctx.tickDelta();
        long now = System.nanoTime();

        AIRCRAFT.clear();
        SEEN.clear();
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (e.isRemoved()) {
                continue;
            }
            if (!(e instanceof J20Entity) && !(e instanceof F14Entity)
                    && !(e instanceof chinese.steel.com.entity.F22Entity)) {
                continue;
            }
            AIRCRAFT.add(e);
            SEEN.add(e.getId());
        }
        Iterator<Map.Entry<Integer, AircraftState>> it = STATES.entrySet().iterator();
        while (it.hasNext()) {
            if (!SEEN.contains(it.next().getKey())) {
                it.remove();
            }
        }
        if (AIRCRAFT.isEmpty()) {
            return;
        }

        pose.pushPose();
        pose.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f mat = pose.last().pose();

        // 每帧只取一次消费者（只使用一个 RenderType，不会与其它桶交叉）。
        VertexConsumer vc = buffers.getBuffer(ExhaustRenderTypes.puff());
        for (Entity e : AIRCRAFT) {
            renderAircraft(e, cam, left, up, partial, now, mat, vc);
        }
        pose.popPose();
    }

    private static void renderAircraft(Entity e, Vec3 cam, Vec3 left, Vec3 up,
                                       float partial, long now, Matrix4f mat, VertexConsumer vc) {
        AircraftState st = STATES.computeIfAbsent(e.getId(), id -> new AircraftState());

        float dt = st.lastNanos == 0L ? (1.0F / 60.0F) : (now - st.lastNanos) / 1.0E9F;
        boolean stale = !(dt > 0.0F) || !Float.isFinite(dt) || dt > 0.5F;
        st.lastNanos = now;
        if (stale) {
            for (EngineState es : st.engines) {
                es.puffs.clear();
                es.sinceSpawn = 0.0F;
            }
        }
        dt = Math.min(dt, MAX_DT);
        float dtTicks = dt * TICKS_PER_SECOND;

        if (e.distanceToSqr(cam.x, cam.y, cam.z) > MAX_DIST * MAX_DIST) {
            for (EngineState es : st.engines) {
                es.puffs.clear();
                es.sinceSpawn = 0.0F;
            }
            return;
        }

        boolean aboard = e.getControllingPassenger() != null;
        float throttle;
        if (e instanceof F14Entity tomcat) {
            tomcat.orientationAt(partial, Q);
            throttle = tomcat.getThrottle();
        } else if (e instanceof chinese.steel.com.entity.F22Entity raptor) {
            raptor.orientationAt(partial, Q);
            throttle = raptor.getThrottle();
        } else {
            J20Entity jet = (J20Entity) e;
            jet.orientationAt(partial, Q);
            throttle = jet.getThrottle();
        }
        NOSE.set(0.0F, 0.0F, -1.0F);
        Q.transform(NOSE);
        UP.set(0.0F, 1.0F, 0.0F);
        Q.transform(UP);
        RIGHT.set(1.0F, 0.0F, 0.0F);
        Q.transform(RIGHT);
        // 机尾方向 = -机头方向（ywzj 的 getLookAngle().scale(-0.3)）。
        Vec3 backward = new Vec3(-NOSE.x, -NOSE.y, -NOSE.z);

        double ex = Mth.lerp(partial, e.xo, e.getX());
        double ey = Mth.lerp(partial, e.yo, e.getY());
        double ez = Mth.lerp(partial, e.zo, e.getZ());

        float nozzleX = e instanceof F14Entity ? J20FlameFx.F14_NOZZLE_X
                : e instanceof chinese.steel.com.entity.F22Entity ? J20FlameFx.F22_NOZZLE_X
                : J20FlameFx.J20_NOZZLE_X;
        float nozzleY = e instanceof F14Entity ? J20FlameFx.F14_NOZZLE_Y
                : e instanceof chinese.steel.com.entity.F22Entity ? J20FlameFx.F22_NOZZLE_Y
                : J20FlameFx.J20_NOZZLE_Y;
        float nozzleZ = e instanceof F14Entity ? J20FlameFx.F14_NOZZLE_Z
                : e instanceof chinese.steel.com.entity.F22Entity ? J20FlameFx.F22_NOZZLE_Z
                : J20FlameFx.J20_NOZZLE_Z;

        // ywzj：engineParticleTick > clamp(10 - throttleLevel / 10, 3, 10) 时喷一团。
        // 本模组油门是 0..1，换算成 ywzj 的 0..100 后同式。
        float interval = Mth.clamp(10.0F - throttle * 100.0F / 10.0F, 3.0F, 10.0F);

        for (int side = 0; side < 2; side++) {
            double mx = side == 0 ? -nozzleX : nozzleX;
            Vec3 nozzle = new Vec3(
                    ex + UP.x * nozzleY + RIGHT.x * mx - NOSE.x * nozzleZ,
                    ey + UP.y * nozzleY + RIGHT.y * mx - NOSE.y * nozzleZ,
                    ez + UP.z * nozzleY + RIGHT.z * mx - NOSE.z * nozzleZ);
            EngineState es = st.engines[side];

            advance(es, dtTicks);
            if (aboard) {
                es.sinceSpawn += dtTicks;
                // ywzj 是整数 tick 计数：> interval 才喷（period = interval + 1 tick）。
                if (es.sinceSpawn >= interval + 1.0F) {
                    es.sinceSpawn = 0.0F;
                    spawnPuff(es, nozzle, backward);
                }
            }
            drawPuffs(vc, mat, left, up, es);
        }
    }

    // ---------------------------------------------------------------- 模拟

    /** 云团出生：位置 = 喷口，速度 = 机尾 0.3 格/tick + 每轴 ±0.025 随机。 */
    private static void spawnPuff(EngineState es, Vec3 nozzle, Vec3 backward) {
        Puff p = new Puff();
        p.x = nozzle.x;
        p.y = nozzle.y;
        p.z = nozzle.z;
        RandomSource random = es.random;
        p.vx = backward.x * BACKWARD_SPEED + (random.nextDouble() - 0.5D) * 0.05D;
        p.vy = backward.y * BACKWARD_SPEED + (random.nextDouble() - 0.5D) * 0.05D;
        p.vz = backward.z * BACKWARD_SPEED + (random.nextDouble() - 0.5D) * 0.05D;
        es.puffs.add(p);
    }

    /**
     * 逐帧推进：按 tick 速率连续化 vanilla 粒子积分
     * （重力 → 位移 → friction 0.98 → 水平额外 0.88）。
     */
    private static void advance(EngineState es, float dtTicks) {
        if (!(dtTicks > 0.0F)) {
            return;
        }
        float friction = (float) Math.pow(FRICTION, dtTicks);
        float horizontal = (float) Math.pow(HORIZONTAL_DAMP, dtTicks);
        for (int i = es.puffs.size() - 1; i >= 0; i--) {
            Puff p = es.puffs.get(i);
            p.age += dtTicks;
            if (p.age >= LIFE_TICKS) {
                es.puffs.remove(i);
                continue;
            }
            p.vy -= 0.04F * GRAVITY * dtTicks;
            p.x += p.vx * dtTicks;
            p.y += p.vy * dtTicks;
            p.z += p.vz * dtTicks;
            p.vx *= friction * horizontal;
            p.vy *= friction;
            p.vz *= friction * horizontal;
        }
    }

    // ---------------------------------------------------------------- 云团

    /** 按年龄取图集帧、尺寸、颜色与 alpha，绘制面向相机的 billboard。 */
    private static void drawPuffs(VertexConsumer vc, Matrix4f mat, Vec3 left, Vec3 up, EngineState es) {
        for (int i = 0; i < es.puffs.size(); i++) {
            Puff p = es.puffs.get(i);
            float progress = Mth.clamp(p.age / LIFE_TICKS, 0.0F, 1.0F);
            float alpha = START_ALPHA * (1.0F - progress);
            if (alpha <= 0.003F) {
                continue;
            }
            // quadSize 是半宽：0.3 → 0.4 格（ywzj 的 size/endSize）。
            float grow = 1.0F - (float) Math.pow(1.0F - progress, 8.0D);
            float size = Mth.lerp(grow, START_SIZE, END_SIZE);
            // 起始灰 → 黑色，与 alpha 同步衰减。
            float rgb = START_RGB * (1.0F - progress);
            // vanilla SpriteSet.get(age, lifetime)：frame = age / lifetime × 18。
            int frame = Mth.clamp((int) (progress * FRAMES), 0, FRAMES - 1);
            int col = frame % ATLAS_COLS;
            int row = frame / ATLAS_COLS;
            float u0 = (col * CELL_PX + PADDING_PX) / (float) ATLAS_W;
            float v0 = (row * CELL_PX + PADDING_PX) / (float) ATLAS_H;
            float u1 = u0 + FRAME_PX / (float) ATLAS_W;
            float v1 = v0 + FRAME_PX / (float) ATLAS_H;
            puff(vc, mat, left, up, p.x, p.y, p.z, size, rgb, rgb, rgb, alpha, u0, v0, u1, v1);
        }
    }

    private static void puff(VertexConsumer vc, Matrix4f mat, Vec3 left, Vec3 up,
                             double x, double y, double z, float size,
                             float r, float g, float b, float a,
                             float u0, float v0, float u1, float v1) {
        if (a <= 0.003F) {
            return;
        }
        float lx = (float) (left.x * size);
        float ly = (float) (left.y * size);
        float lz = (float) (left.z * size);
        float ux = (float) (up.x * size);
        float uy = (float) (up.y * size);
        float uz = (float) (up.z * size);
        float px = (float) x;
        float py = (float) y;
        float pz = (float) z;
        vc.vertex(mat, px - lx - ux, py - ly - uy, pz - lz - uz)
                .color(r, g, b, a).uv(u0, v1).overlayCoords(0, 0).uv2(240, 240)
                .normal(LIGHT_NX, LIGHT_NY, LIGHT_NZ).endVertex();
        vc.vertex(mat, px + lx - ux, py + ly - uy, pz + lz - uz)
                .color(r, g, b, a).uv(u1, v1).overlayCoords(0, 0).uv2(240, 240)
                .normal(LIGHT_NX, LIGHT_NY, LIGHT_NZ).endVertex();
        vc.vertex(mat, px + lx + ux, py + ly + uy, pz + lz + uz)
                .color(r, g, b, a).uv(u1, v0).overlayCoords(0, 0).uv2(240, 240)
                .normal(LIGHT_NX, LIGHT_NY, LIGHT_NZ).endVertex();
        vc.vertex(mat, px - lx + ux, py - ly + uy, pz - lz + uz)
                .color(r, g, b, a).uv(u0, v0).overlayCoords(0, 0).uv2(240, 240)
                .normal(LIGHT_NX, LIGHT_NY, LIGHT_NZ).endVertex();
    }

    // ---------------------------------------------------------------- 状态

    private static final class AircraftState {
        final EngineState[] engines = {new EngineState(), new EngineState()};
        long lastNanos;
    }

    private static final class EngineState {
        final List<Puff> puffs = new ArrayList<>();
        final RandomSource random = RandomSource.create();
        /** 距上次喷射的 tick 数（ywzj 的 engineParticleTick）。 */
        float sinceSpawn;
    }

    /** 单个云团（世界空间）。 */
    private static final class Puff {
        double x;
        double y;
        double z;
        double vx;
        double vy;
        double vz;
        /** 年龄（tick）。 */
        float age;
    }
}
