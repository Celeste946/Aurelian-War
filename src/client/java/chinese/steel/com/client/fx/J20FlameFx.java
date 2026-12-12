package chinese.steel.com.client.fx;

import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.J20Entity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.util.Mth;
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
 * <b>J-20 / F-14 加力尾焰</b> —— 1:1 复刻「永无止境」(ywzj_vehicle) 的
 * {@code afterburner_flame} 贴图模型（纯客户端，逐渲染帧模拟）。
 *
 * <h2>复刻来源</h2>
 * 对照 ywzj 的：
 * <ul>
 *   <li>{@code models/bedrock/effect/afterburner_flame.json} —— 「8 片纵向火焰叶
 *       + 喷口涡轮盘」几何；</li>
 *   <li>{@code animations/bedrock/effect/afterburner_flame.animation.json} ——
 *       {@code afterburner_on / afterburner_loop / afterburner_off} 三段动画；</li>
 *   <li>{@code AfterburnerUnit} —— 切换状态机（点火、循环、熄火及中途反向）。</li>
 * </ul>
 *
 * <h2>几何（模型像素 → 格，1 格 = 16 px）</h2>
 * <ul>
 *   <li><b>涡轮盘</b>：半径 {@value #CAP_RADIUS_PX} px 的正方形 quad，贴在喷口
 *       平面后方，UV 取贴图左上角的圆形涡轮盘；</li>
 *   <li><b>8 片火焰叶</b>：每片是沿排气轴的长方形 quad（宽
 *       {@code 5.52854} px、长 {@code 18.72371} px），绕轴 45° 均布，基/梢半径
 *       {@code 4.676 / 5.493} px（模型自带的 2.5° 外张角）；贴图取下方的橙色
 *       横向条纹，alpha 从基部的亮橙向梢部渐隐。</li>
 * </ul>
 * 整模型按喷口半径缩放：{@code unit = nozzleR / CAP_RADIUS_PX}，保证涡轮盘
 * 恰好填满本模组的喷口（ywzj 的盘半径 0.62 格 ≈ 真实涡扇喷口半径）。
 *
 * <h2>动画（与 ywzj 同一组关键帧）</h2>
 * <ul>
 *   <li><b>on</b>（1.7917 s）：火焰叶轴向缩放 0.001→1→6→6.5→6，整体位置
 *       18.75→22.925 px，涡轮盘前后抖动 0→0.6→0.9→0.6→0.9→0.6 px；</li>
 *   <li><b>loop</b>（1.625 s）：缩放 6↔6.5 多次抖动 + 涡轮盘 0.6↔0.9 px，
 *       模拟加力燃烧室压力脉动；</li>
 *   <li><b>off</b>（3 s）：位置 24→18.725 px、缩放 6→0.001，涡轮盘 0.6→0，
 *       火焰收束熄灭。</li>
 * </ul>
 * 切换途中反向（点火未完成就松开、熄火中途又点火）与 ywzj 的
 * {@code STARTING_REVERSING / CLOSING_REVERSING} 状态一致。
 *
 * <h2>与本模组旧实现的关系</h2>
 * 旧的「双层圆锥壳 + 马赫环 billboard + 火星 + 自研 {@code j20_flame} 着色器」
 * 整体停用：用户要求尾焰形状/效果与 ywzj 一致。喷口坐标
 * （{@link #J20_NOZZLE_X} 等）沿用，{@link #emitShadowProxy} 仍为光影 shadow
 * pass 提供简化投影锥。
 */
public final class J20FlameFx {

    // ---------------------------------------------------------------- 喷口档案
    // 模型空间：机尾 +Z，机头 −Z。
    // 注：包内可见 —— J20ExhaustFx 的尾烟云团共用同一份喷口坐标。

    /** J-20：双发喷口（J20Renderer 同一模型空间；Y 上移 0.3、Z 前移 0.2）。 */
    static final float J20_NOZZLE_X = 0.46F;
    static final float J20_NOZZLE_Y = 1.53F;
    static final float J20_NOZZLE_Z = 6.35F;
    static final double J20_NOZZLE_R = 0.30D;

    /**
     * F-14：双发喷口落在两侧尾撑内。
     *
     * <p>坐标由 {@code f14_mesh.json} 尾端截面实测：z=6.0 处两个喷口环的顶点
     * 范围为 x≈±0.60..±1.42、y≈0.93..1.70，环心约 (±1.0, 1.3)。
     */
    static final float F14_NOZZLE_X = 1.00F;
    static final float F14_NOZZLE_Y = 1.33F;
    static final float F14_NOZZLE_Z = 6.30F;
    static final double F14_NOZZLE_R = 0.27D;
    /**
     * F-22 双发喷口：由 {@code f22_mesh.json} 尾部顶点簇定标
     * （z 7.0~7.8 区间在 |x| = 0.7~0.9、y 1.6~2.6 处各有一簇环状顶点，中心 y≈2.10）。
     * 实机若偏位，优先微调这三个常量（与 F-14 同款调法）。
     */
    static final float F22_NOZZLE_X = 0.80F;
    static final float F22_NOZZLE_Y = 2.10F;
    static final float F22_NOZZLE_Z = 7.50F;
    static final double F22_NOZZLE_R = 0.32D;

    // ---------------------------------------------------------------- ywzj 模型（px）

    /** 涡轮盘半径（模型像素）。 */
    private static final float CAP_RADIUS_PX = 9.9214F;
    /** 火焰叶半宽 / 基半径 / 梢半径（模型像素，含 2.5° 外张）。 */
    private static final float FIN_HALF_WIDTH_PX = 5.52854F * 0.5F;
    private static final float FIN_BASE_RADIUS_PX = 4.676F;
    private static final float FIN_TIP_RADIUS_PX = 5.493F;
    /** 焰梢相对 bone29 枢轴的偏移（火焰叶长 18.72371 + 基点 0.101 ≈ 18.825 px）。 */
    private static final float FIN_TIP_OFFSET_PX = 18.82477F;

    // ---------------------------------------------------------------- 动画关键帧
    // 数值直接取自 afterburner_flame.animation.json（秒 / px / 缩放倍数）。

    private static final float ON_LEN = 1.7917F;
    private static final float LOOP_LEN = 1.625F;
    private static final float OFF_LEN = 3.0F;

    private static final float[] ON_POS_T = {0.0F, 0.8333F};
    private static final float[] ON_POS_V = {18.75F, 22.925F};
    private static final float[] ON_SCALE_T = {0.0F, 0.8333F, 1.5F, 1.7083F, 1.75F};
    private static final float[] ON_SCALE_V = {0.001F, 1.0F, 6.0F, 6.5F, 6.0F};
    private static final float[] ON_CAP_T = {0.0F, 1.0F, 1.3333F, 1.375F, 1.5417F, 1.5833F};
    private static final float[] ON_CAP_V = {0.0F, 0.6F, 0.9F, 0.6F, 0.9F, 0.6F};

    private static final float[] LOOP_SCALE_T =
            {0.0F, 0.2083F, 0.25F, 0.625F, 0.6667F, 0.875F, 0.9167F, 1.3333F, 1.375F, 1.5833F, 1.625F};
    private static final float[] LOOP_SCALE_V =
            {6.0F, 6.5F, 6.0F, 6.5F, 6.0F, 6.5F, 6.0F, 6.5F, 6.0F, 6.5F, 6.0F};
    private static final float[] LOOP_CAP_T =
            {0.0F, 0.1667F, 0.2083F, 0.6667F, 0.7083F, 0.875F, 0.9167F, 1.625F};
    private static final float[] LOOP_CAP_V =
            {0.6F, 0.9F, 0.6F, 0.9F, 0.6F, 0.9F, 0.6F, 0.6F};
    /** 循环动画里火焰叶位置恒为 22.925 px。 */
    private static final float LOOP_POS = 22.925F;

    private static final float[] OFF_POS_T = {0.0F, 2.2083F};
    private static final float[] OFF_POS_V = {24.0F, 18.725F};
    private static final float[] OFF_SCALE_T = {0.0F, 2.2083F};
    private static final float[] OFF_SCALE_V = {6.0F, 0.001F};
    private static final float[] OFF_CAP_T = {0.0F, 1.0F, 2.2917F};
    private static final float[] OFF_CAP_V = {0.6F, 0.6F, 0.0F};

    // ---------------------------------------------------------------- 贴图 UV
    // 模型 UV 空间 64×64，贴图实际 256×256（UV 归一化后一致）。
    // 火焰叶：u 0..5.5/64；基部 v=20/64（亮橙），梢部 v=38.75/64（渐隐）。
    private static final float FIN_U0 = 0.0F;
    private static final float FIN_U1 = 5.5F / 64.0F;
    private static final float FIN_V_BASE = 20.0F / 64.0F;
    private static final float FIN_V_TIP = 38.75F / 64.0F;
    /** 涡轮盘：左上 19.75×20（模型 UV）的正方形。 */
    private static final float CAP_U0 = 0.0F;
    private static final float CAP_U1 = 19.75F / 64.0F;
    private static final float CAP_V0 = 0.0F;
    private static final float CAP_V1 = 20.0F / 64.0F;

    // ---------------------------------------------------------------- 运行参数

    private static final double MAX_DIST = 288.0D;
    private static final float MAX_DT = 0.10F;

    private static final Map<Integer, FlameState> STATES = new HashMap<>();
    private static final List<Entity> AIRCRAFT = new ArrayList<>();
    private static final Set<Integer> SEEN = new HashSet<>();

    private static final Quaternionf Q = new Quaternionf();
    private static final Vector3f NOSE = new Vector3f();
    private static final Vector3f UP = new Vector3f();
    private static final Vector3f RIGHT = new Vector3f();
    private static final float[] ANIM = new float[3];

    private static boolean initialized;

    public static void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        // 无光影：AFTER_TRANSLUCENT 画（排序/混合最自然）。
        // 光影：Iris 的云层/高空天空在实体之后才写深度，AFTER_TRANSLUCENT 的尾焰
        // 会被深度测试硬裁成截断（高空/云上尤其明显）；提前到实体之前，
        // 天空已画、云层未画，飞机模型随后以不透明深度正确遮挡尾焰。
        WorldRenderEvents.BEFORE_ENTITIES.register(ctx -> render(ctx, true));
        WorldRenderEvents.AFTER_TRANSLUCENT.register(ctx -> render(ctx, false));
        chinese.steel.com.IcbmMod.LOGGER.info("[J20Flame] ywzj-style afterburner ready");
    }

    private J20FlameFx() {
    }

    private static void render(WorldRenderContext ctx, boolean early) {
        // 只在当前光影状态对应的那个阶段绘制，避免同一帧画两遍。
        if (J20FlameRenderTypes.earlyPhase() != early) {
            return;
        }
        // 世界渲染回调不会在光影 shadow pass 里执行（见 IcbmShaderCompat 的说明），
        // 这条判断只是防御；真正的投影由实体渲染路径上的 EffectShadowProxy 负责。
        if (IcbmShaderCompat.isRenderingShadowPass()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        MultiBufferSource buffers = ctx.consumers();
        PoseStack pose = ctx.matrixStack();
        Camera camera = ctx.camera();
        if (level == null || buffers == null || pose == null || camera == null) {
            return;
        }
        Vec3 cam = camera.getPosition();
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
        Iterator<Map.Entry<Integer, FlameState>> it = STATES.entrySet().iterator();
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
        VertexConsumer vc = buffers.getBuffer(J20FlameRenderTypes.active());
        for (Entity e : AIRCRAFT) {
            renderAircraft(e, cam, partial, now, mat, vc);
        }
        pose.popPose();
    }

    private static void renderAircraft(Entity e, Vec3 cam, float partial, long now,
                                       Matrix4f mat, VertexConsumer vc) {
        FlameState st = STATES.computeIfAbsent(e.getId(), id -> new FlameState());

        float dt = st.lastNanos == 0L ? (1.0F / 60.0F) : (now - st.lastNanos) / 1.0E9F;
        boolean stale = !(dt > 0.0F) || !Float.isFinite(dt) || dt > 0.5F;
        st.lastNanos = now;
        dt = Math.min(stale ? (1.0F / 60.0F) : dt, MAX_DT);

        boolean abOn;
        float nozzleX;
        float nozzleY;
        float nozzleZ;
        double nozzleR;
        if (e instanceof F14Entity tomcat) {
            // 残骸（同步血量 ≤ 0）不再点火：让尾焰状态机走熄火动画后彻底消失
            abOn = tomcat.getHealth() > 0.0F && tomcat.isAfterburnerOn();
            tomcat.orientationAt(partial, Q);
            nozzleX = F14_NOZZLE_X;
            nozzleY = F14_NOZZLE_Y;
            nozzleZ = F14_NOZZLE_Z;
            nozzleR = F14_NOZZLE_R;
        } else if (e instanceof J20Entity jet) {
            abOn = jet.getHealth() > 0.0F && jet.isAfterburnerOn();
            jet.orientationAt(partial, Q);
            nozzleX = J20_NOZZLE_X;
            nozzleY = J20_NOZZLE_Y;
            nozzleZ = J20_NOZZLE_Z;
            nozzleR = J20_NOZZLE_R;
        } else if (e instanceof chinese.steel.com.entity.F22Entity raptor) {
            abOn = raptor.getHealth() > 0.0F && raptor.isAfterburnerOn();
            raptor.orientationAt(partial, Q);
            nozzleX = F22_NOZZLE_X;
            nozzleY = F22_NOZZLE_Y;
            nozzleZ = F22_NOZZLE_Z;
            nozzleR = F22_NOZZLE_R;
        } else {
            return;
        }

        advanceState(st, abOn, dt);
        if (st.phase == Phase.IDLE) {
            return;
        }
        if (e.distanceToSqr(cam.x, cam.y, cam.z) > MAX_DIST * MAX_DIST) {
            return;
        }
        evaluate(st, ANIM);
        float posZ = ANIM[0];
        float scaleZ = ANIM[1];
        float capPos = ANIM[2];

        NOSE.set(0.0F, 0.0F, -1.0F);
        Q.transform(NOSE);
        UP.set(0.0F, 1.0F, 0.0F);
        Q.transform(UP);
        RIGHT.set(1.0F, 0.0F, 0.0F);
        Q.transform(RIGHT);
        Vec3 backward = new Vec3(-NOSE.x, -NOSE.y, -NOSE.z);

        double ex = Mth.lerp(partial, e.xo, e.getX());
        double ey = Mth.lerp(partial, e.yo, e.getY());
        double ez = Mth.lerp(partial, e.zo, e.getZ());

        // 模型像素 → 格：涡轮盘半径对齐本模组喷口半径（ywzj 的盘就是喷口尺寸）。
        float unit = (float) (nozzleR / CAP_RADIUS_PX);

        for (int side = 0; side < 2; side++) {
            double mx = side == 0 ? -nozzleX : nozzleX;
            Vec3 nozzle = new Vec3(
                    ex + UP.x * nozzleY + RIGHT.x * mx - NOSE.x * nozzleZ,
                    ey + UP.y * nozzleY + RIGHT.y * mx - NOSE.y * nozzleZ,
                    ez + UP.z * nozzleY + RIGHT.z * mx - NOSE.z * nozzleZ);
            emitModel(vc, mat, right(), up(), backward, nozzle, unit, posZ, scaleZ, capPos);
        }
    }

    /** 便捷取基向量（避免重复构造 Vec3）。 */
    private static Vec3 right() {
        return new Vec3(RIGHT.x, RIGHT.y, RIGHT.z);
    }

    private static Vec3 up() {
        return new Vec3(UP.x, UP.y, UP.z);
    }

    // ---------------------------------------------------------------- 状态机

    private enum Phase {
        IDLE,
        STARTING,
        STARTING_REVERSING,
        SUSTAINING,
        CLOSING,
        CLOSING_REVERSING
    }

    /** 与 ywzj {@code AfterburnerUnit} 同构的开关状态机。 */
    private static void advanceState(FlameState st, boolean abOn, float dt) {
        if (abOn != st.wasOn) {
            st.wasOn = abOn;
            if (abOn) {
                switch (st.phase) {
                    case CLOSING -> st.phase = Phase.CLOSING_REVERSING;
                    case STARTING_REVERSING -> st.phase = Phase.STARTING;
                    default -> {
                        st.phase = Phase.STARTING;
                        st.time = 0.0F;
                    }
                }
            } else {
                switch (st.phase) {
                    case STARTING -> st.phase = Phase.STARTING_REVERSING;
                    case CLOSING_REVERSING -> st.phase = Phase.CLOSING;
                    default -> {
                        st.phase = Phase.CLOSING;
                        st.time = 0.0F;
                    }
                }
            }
        }
        switch (st.phase) {
            case STARTING -> {
                st.time += dt;
                if (st.time >= ON_LEN) {
                    st.phase = Phase.SUSTAINING;
                    st.time = 0.0F;
                }
            }
            case STARTING_REVERSING -> {
                st.time -= dt;
                if (st.time <= 0.0F) {
                    st.phase = Phase.IDLE;
                    st.time = 0.0F;
                }
            }
            case SUSTAINING -> st.time = (st.time + dt) % LOOP_LEN;
            case CLOSING -> {
                st.time += dt;
                if (st.time >= OFF_LEN) {
                    st.phase = Phase.IDLE;
                    st.time = 0.0F;
                }
            }
            case CLOSING_REVERSING -> {
                st.time -= dt;
                if (st.time <= 0.0F) {
                    st.phase = Phase.SUSTAINING;
                    st.time = 0.0F;
                }
            }
            case IDLE -> {
            }
        }
    }

    /** 按当前阶段与时间求出 [火焰叶位置, 火焰叶缩放, 涡轮盘位置]。 */
    private static void evaluate(FlameState st, float[] out) {
        float t = st.time;
        switch (st.phase) {
            case STARTING, STARTING_REVERSING -> {
                out[0] = key(t, ON_POS_T, ON_POS_V);
                out[1] = key(t, ON_SCALE_T, ON_SCALE_V);
                out[2] = key(t, ON_CAP_T, ON_CAP_V);
            }
            case SUSTAINING -> {
                out[0] = LOOP_POS;
                out[1] = key(t, LOOP_SCALE_T, LOOP_SCALE_V);
                out[2] = key(t, LOOP_CAP_T, LOOP_CAP_V);
            }
            case CLOSING, CLOSING_REVERSING -> {
                out[0] = key(t, OFF_POS_T, OFF_POS_V);
                out[1] = key(t, OFF_SCALE_T, OFF_SCALE_V);
                out[2] = key(t, OFF_CAP_T, OFF_CAP_V);
            }
            case IDLE -> {
                out[0] = 0.0F;
                out[1] = 0.0F;
                out[2] = 0.0F;
            }
        }
    }

    /** 线性关键帧插值（ywzj 动画库对未标注曲线的轨道按线性处理）。 */
    private static float key(float t, float[] times, float[] values) {
        if (t <= times[0]) {
            return values[0];
        }
        for (int i = 1; i < times.length; i++) {
            if (t <= times[i]) {
                float k = (t - times[i - 1]) / (times[i] - times[i - 1]);
                return Mth.lerp(k, values[i - 1], values[i]);
            }
        }
        return values[values.length - 1];
    }

    // ---------------------------------------------------------------- 几何

    /**
     * 画一台发动机的完整尾焰模型：1 个涡轮盘 + 8 片火焰叶。
     *
     * <p>坐标换算全部保持 ywzj 的模型像素值，最后乘 {@code unit}（格/像素）。
     * 火焰叶的基/梢距离由 {@code scaleZ} 与整体位置 {@code posZ} 决定 ——
     * 与动画里 bone29 的 scale.z / position.z 同式。
     */
    private static void emitModel(VertexConsumer vc, Matrix4f mat, Vec3 right, Vec3 up,
                                  Vec3 backward, Vec3 nozzle, float unit,
                                  float posZ, float scaleZ, float capPos) {
        // 涡轮盘：模型静止 z'=0.165 px，动画把整盘向尾部推 0~0.9 px。
        float capR = CAP_RADIUS_PX * unit;
        float capDist = (capPos - 0.165F) * unit;
        Vec3 capCenter = nozzle.add(backward.scale(capDist));
        cap(vc, mat, right, up, backward, capCenter, capR);

        // 火焰叶：bone29 的 z 缩放围绕 z=226.394 px 的枢轴，镜像后：
        //   基/梢距喷口 = (rawZ + posZ − 245.644) / 16。
        float sBase = (0.101F * scaleZ - 19.25F + posZ) * unit;
        float sTip = (FIN_TIP_OFFSET_PX * scaleZ - 19.25F + posZ) * unit;
        float halfW = FIN_HALF_WIDTH_PX * unit;
        float rBase = FIN_BASE_RADIUS_PX * unit;
        float rTip = FIN_TIP_RADIUS_PX * unit;

        for (int i = 0; i < 8; i++) {
            double angle = Math.toRadians(45.0D * i);
            float cos = (float) Math.cos(angle);
            float sin = (float) Math.sin(angle);
            // 径向 = 绕排气轴 45° 均布；切向 = 叶片宽度方向。
            Vec3 radial = new Vec3(
                    right.x * cos + up.x * sin,
                    right.y * cos + up.y * sin,
                    right.z * cos + up.z * sin);
            Vec3 tangent = new Vec3(
                    -right.x * sin + up.x * cos,
                    -right.y * sin + up.y * cos,
                    -right.z * sin + up.z * cos);
            Vec3 baseCenter = nozzle.add(backward.scale(sBase)).add(radial.scale(rBase));
            Vec3 tipCenter = nozzle.add(backward.scale(sTip)).add(radial.scale(rTip));
            fin(vc, mat, tangent, radial, baseCenter, tipCenter, halfW);
        }
    }

    /** 喷口涡轮盘：正方形 quad，UV 取贴图左上的圆形盘面。 */
    private static void cap(VertexConsumer vc, Matrix4f mat, Vec3 right, Vec3 up,
                            Vec3 backward, Vec3 center, float radius) {
        Vec3 r = right.scale(radius);
        Vec3 u = up.scale(radius);
        vertex(vc, mat, center.subtract(r).subtract(u), CAP_U0, CAP_V1, backward);
        vertex(vc, mat, center.add(r).subtract(u), CAP_U1, CAP_V1, backward);
        vertex(vc, mat, center.add(r).add(u), CAP_U1, CAP_V0, backward);
        vertex(vc, mat, center.subtract(r).add(u), CAP_U0, CAP_V0, backward);
    }

    /** 单片火焰叶：沿轴的长方形，UV 从基部亮橙渐变到梢部透明。 */
    private static void fin(VertexConsumer vc, Matrix4f mat, Vec3 tangent, Vec3 radial,
                            Vec3 baseCenter, Vec3 tipCenter, float halfW) {
        Vec3 t = tangent.scale(halfW);
        vertex(vc, mat, baseCenter.subtract(t), FIN_U0, FIN_V_BASE, radial);
        vertex(vc, mat, baseCenter.add(t), FIN_U1, FIN_V_BASE, radial);
        vertex(vc, mat, tipCenter.add(t), FIN_U1, FIN_V_TIP, radial);
        vertex(vc, mat, tipCenter.subtract(t), FIN_U0, FIN_V_TIP, radial);
    }

    /** NEW_ENTITY 满写：Position → Color → UV0 → UV1 → UV2 → Normal。 */
    private static void vertex(VertexConsumer vc, Matrix4f mat, Vec3 p, float u, float v, Vec3 normal) {
        vc.vertex(mat, (float) p.x, (float) p.y, (float) p.z)
                .color(255, 255, 255, 255)
                .uv(u, v)
                .overlayCoords(0, 0)
                .uv2(240, 240)
                .normal((float) normal.x, (float) normal.y, (float) normal.z)
                .endVertex();
    }

    // ---------------------------------------------------------------- 阴影代理

    /**
     * 光影 shadow pass 的简化尾焰代理（每发一根锥壳）。
     *
     * <p>详见 {@link EffectShadowProxy}：世界渲染回调进不了 shadow pass，只有
     * 实体渲染器里提交的几何会被 Iris 的 {@code ShadowRenderer} 一起烘进深度图。
     * 轮廓按新尾焰的「盘半径 = 喷口半径、叶长约 7.3×unit」近似，取 0.75 长度
     * 避免稀薄的焰尖在深度图里拖出一条多余暗带。
     *
     * @param pose 必须仍是机体模型空间（已应用姿态四元数，未做局部缩放）
     */
    public static void emitShadowProxy(Entity e, PoseStack pose, MultiBufferSource buffers) {
        if (!IcbmShaderCompat.isRenderingShadowPass()) {
            return;
        }
        float nozzleX;
        float nozzleY;
        float nozzleZ;
        double nozzleR;
        if (e instanceof J20Entity jet) {
            if (!jet.isAfterburnerOn()) {
                return;
            }
            nozzleX = J20_NOZZLE_X;
            nozzleY = J20_NOZZLE_Y;
            nozzleZ = J20_NOZZLE_Z;
            nozzleR = J20_NOZZLE_R;
        } else if (e instanceof F14Entity tomcat) {
            if (!tomcat.isAfterburnerOn()) {
                return;
            }
            nozzleX = F14_NOZZLE_X;
            nozzleY = F14_NOZZLE_Y;
            nozzleZ = F14_NOZZLE_Z;
            nozzleR = F14_NOZZLE_R;
        } else if (e instanceof chinese.steel.com.entity.F22Entity raptor) {
            if (!raptor.isAfterburnerOn()) {
                return;
            }
            nozzleX = F22_NOZZLE_X;
            nozzleY = F22_NOZZLE_Y;
            nozzleZ = F22_NOZZLE_Z;
            nozzleR = F22_NOZZLE_R;
        } else {
            return;
        }
        float unit = (float) (nozzleR / CAP_RADIUS_PX);
        // 循环动画的满长：叶梢偏移 18.825 × 6 + 位置偏移，取 75%。
        float length = (FIN_TIP_OFFSET_PX * 6.0F - 19.25F + LOOP_POS) * unit * 0.75F;
        float radius = (float) (nozzleR * 0.80D);
        EffectShadowProxy.cone(pose, buffers, nozzleX, nozzleY, nozzleZ, radius, length);
        EffectShadowProxy.cone(pose, buffers, -nozzleX, nozzleY, nozzleZ, radius, length);
    }

    // ---------------------------------------------------------------- 状态

    private static final class FlameState {
        Phase phase = Phase.IDLE;
        float time;
        boolean wasOn;
        long lastNanos;
    }
}
