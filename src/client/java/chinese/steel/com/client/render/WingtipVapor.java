package chinese.steel.com.client.render;

import chinese.steel.com.client.fx.IcbmShaderCompat;
import chinese.steel.com.client.fx.J20TrailRenderTypes;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.JetCockpit;
import chinese.steel.com.entity.WreckFx;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.biome.Biome;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * <b>机翼翼尖凝结水汽（翼尖涡迹）</b> —— 基于涡动力学的历史物质线，而非静态几何带。
 *
 * <h2>物理模型</h2>
 * 机翼上下表面压差在翼尖卷起一对<b>集中涡</b>；涡核内静压与静温骤降，
 * 水汽超过露点后凝结成可见白雾。因此可见的不是「一条从翼尖画到后面的线」，
 * 而是一串<b>被来流输运的涡核物质点</b>，每个点携带自己生成时刻的状态：
 * <pre>
 *   对流    x(t) = x0 + ∫ 0.82·U∞(t0)·ê_back(t0) dt   （涡核随生成时空速，略慢于自由流）
 *   耗散    Γ(t) = Γ0 · e^(−t/τΓ)                     （粘性耗散）
 *   扩散    r_c(t) = r0 + k·√t                        （湍流扩散，涡核逐渐变粗变淡）
 *   下沉    y(t) → −SINK·t                            （涡核随尾流下沉）
 *   内收    span(t) → −INWARD·t                       （左右涡向机身中线靠拢）
 *   摆动    Crow 长波 + 湍流：横向偏移 ∝ t·(sin ωt + 0.5 sin 2ωt)，左右反相
 *   扭转    截面绕涡轴缓慢旋转（TWIST_RATE·t），三条 60° 截面带跟着扭
 *   寿命    6 s：前 4.6 s 保持，末段 1.4 s 自然淡出
 * </pre>
 * 每个点保存生成时刻的世界坐标、机体轴向、空速与随机相位；渲染时变换回
 * <b>当前</b>机体局部空间（{@code qCur⁻¹ · (xWorld − xCur)}）。于是飞机转弯时，
 * 不同时刻生成的点沿各自当时的机尾方向输运，自动形成弯曲的涡迹。
 *
 * <h2>为什么比静态带更真实</h2>
 * <ul>
 *   <li>截面由<b>三条 60° 均布、随年龄缓慢扭转的软带</b>组成，任何视角下都是
 *       有厚度的涡管，不再是两条正交平板；</li>
 *   <li>宽度由涡核扩散律决定，并从 {@code r0=0.05} 格开始（旧版 0.16 格硬切）；</li>
 *   <li>纵向透明度由涡量衰减 + 寿命包络 + 逐节点密度抖动共同决定，层次连续；</li>
 *   <li>生成与渲染帧率解耦（固定 30 Hz），高速时自然拉长；</li>
 *   <li>摆动是低频 Crow 不稳定性 + 高频湍流的叠加，不是静态噪声贴图；</li>
 *   <li>涡核会随尾流下沉、向机身中线内收 —— 从侧后方看像两条真正的尾涡。</li>
 * </ul>
 *
 * <h2>出现时机（气动载荷，而非按键）</h2>
 * 强度取「实际过载 / 迎角 / 侧滑」与「同步控制输入」的较大值：
 * 本机用本地 {@link FlightModel} 的真实气动数据（高 G 拉杆、大迎角、侧滑），
 * 其他玩家的飞机没有本地飞行模型，退回同步输入 + 空速 —— 多人下同样可见。
 *
 * <h2>机型支持</h2>
 * J-20：固定翼，翼尖坐标来自 {@code j20_mesh.json} 实测；
 * F-14：<b>可变后掠翼</b>，发射点在 {@code F14Renderer} 里按当前后掠角绕翼根
 * 实时解算（翼尖随 20°→68° 内收后移），因此不会出现「烟从空中的旧翼尖冒出」。
 *
 * <h2>坐标空间</h2>
 * 顶点在调用方 pose 的<b>机体方块空间</b>发射（J-20 网格不乘 1/16），
 * 与实体渲染器的 {@code mulPose(orientationAt)} 一致。
 */
public final class WingtipVapor {

    // ---------------------------------------------------------------- 凝结物理模型
    // 2026-11-28 重构：不再用「过载/AoA/按键输入各自过阈值的 OR」，改为
    // 「翼尖涡环量 Γ → 涡核压降温降 → 超过当地饱和裕度才凝结」的一条物理链。
    //
    //   Cl ∝ n / q（为维持过载 n 所需的升力系数，q 为归一化动压）
    //   Γ  ∝ Cl·V = n / √q            （环量代理，无量纲）
    //   Γ² ∝ 涡核压降/温降            （凝结判据的驱动量）
    //
    // 阈值由环境饱和裕度（湿度/海拔/降雨）决定：干燥低空要 1.85 以上才见到，
    // 潮湿高空 1.25 起雾。1g 巡航的 Γ≈1.0 永远达不到阈值 —— 这就是旧版
    // 「随便压个杆就冒白雾」的根因修复。

    /** 归一化动压的参考速度（格/tick）：巡航 ~2.4 时 q=1。 */
    private static final float REF_SPEED = 2.4F;
    /** 凝结启动阈值（环量代理）：干燥低空 / 潮湿高空。 */
    private static final float CONDENSE_ONSET_DRY = 1.85F;
    private static final float CONDENSE_ONSET_WET = 1.25F;
    /** 从初见到满强度的带宽（环量代理）。 */
    private static final float CONDENSE_BAND = 0.95F;
    /** 迎角→环量的换算（度）：22° 约对应 1.57，只在高湿 + 足够动压时才可见。 */
    private static final float AOA_GAMMA_SCALE = 14.0F;
    /** 动压门控（格/tick）：低于 0.70 完全不出现；1.30 以上不再额外衰减。 */
    private static final float Q_GATE_ON = 0.70F;
    private static final float Q_GATE_FULL = 1.30F;
    /** 远端飞机（无本地飞行模型数据）的输入兜底：必须满舵且高速，且只给一半强度。 */
    private static final float REMOTE_INPUT_GAIN = 0.45F;
    private static final float REMOTE_INPUT_ON = 0.80F;
    private static final float REMOTE_SPEED_ON = 1.20F;
    private static final float REMOTE_SPEED_FULL = 2.00F;
    /** 实时强度平滑时间常数（秒）：起雾较快、消散较慢（凝结/蒸发不对称）。 */
    private static final float RISE_TAU = 0.12F;
    private static final float FALL_TAU = 0.60F;
    private static final int ALPHA_MAX = 150;
    private static final int COLOR_R = 232;
    private static final int COLOR_G = 240;
    private static final int COLOR_B = 255;

    // ---------------------------------------------------------------- 涡动力学常数
    /** 涡核对流速度 / 自由流（真实翼尖涡约 0.8~0.9 U∞）。 */
    private static final float ADVECT = 0.82F;
    /** 涡量粘性耗散时间常数（秒）。 */
    private static final float GAMMA_TAU = 8.0F;
    /** 凝结起点滞后 / 完全显形时间（秒）：离翼尖一小段才出白雾。 */
    private static final float CONDENSE_ON = 0.010F;
    private static final float CONDENSE_FULL = 0.060F;
    /**
     * 涡迹寿命（秒）：6 秒。前 4.6 秒保持可见，末段 1.4 秒淡出。
     *
     * <p>8 秒的旧值在高速下会拉出上百格、几乎不弯的白线；缩短并叠加
     * 下沉/内收/扭转后，尾迹更像真实的翼尖涡而不是「天空涂鸦」。
     */
    private static final float MAX_AGE = 6.0F;
    private static final float FADE_START = 4.6F;
    /** Crow 长波摆动幅度（格/秒），随年龄线性增长。 */
    private static final float CROW_AMP = 0.045F;
    /** 高频湍流摆动幅度（格/秒）。 */
    private static final float TURB_AMP = 0.030F;
    /** 涡核下沉速度（格/秒）。 */
    private static final float SINK = 0.20F;
    /** 涡核向机身中线的内收速度（格/秒）。 */
    private static final float INWARD = 0.06F;
    /** 截面绕涡轴的扭转角速度（弧度/秒）。 */
    private static final float TWIST_RATE = 0.80F;
    /** 三条截面带的透明度系数（60° 均布，任何视角都有厚度）。 */
    private static final float[] BAND_ALPHA = {0.78F, 0.70F, 0.70F};

    /**
     * 生成间隔（秒）：固定 30 Hz，与渲染帧率无关。
     *
     * <p>6 s 寿命 × 30 Hz = 每侧最多 180 个节点，各机型共 4 条涡迹。
     */
    private static final float SPAWN_INTERVAL = 1.0F / 30.0F;
    /** 单侧节点上限（6 s × 30 Hz，留高速余量）。 */
    private static final int MAX_NODES = 220;
    /**
     * 相邻截面最大连接距离（方块）：超过视为断带（传送/卡顿/重新进入机动），
     * 不画跨屏直线。
     */
    private static final double MAX_SEGMENT = 6.0D;
    /** 卡顿/离开视野后的历史作废阈值（秒）。 */
    private static final float STALE_DT = 0.12F;

    /** 机型几何（方块）与涡核参数。 */
    public record Spec(float wingX, float wingY, float trailingZ,
                       float coreRadius0, float diffusionK) {
    }

    /** 一个涡核物质点：世界坐标 + 生成时刻输运方向/扰动轴 + 涡强/寿命。 */
    private static final class Node {
        double x, y, z;
        float dx, dy, dz;   // 对流方向（生成时机尾方向，世界）
        float vx, vy, vz;   // 下沉/内收漂移（世界，格/秒）
        float rx, ry, rz;   // 生成时机体右轴（摆动方向一）
        float ux, uy, uz;   // 生成时机体上轴（摆动方向二）
        float speed;        // 生成时空速（格/tick）
        float seed;         // 随机相位，打断整齐的波纹
        float density;      // 逐节点密度抖动
        float gamma;        // 当前涡强
        float age;          // 年龄（秒）
    }

    /** ribbon 的一个截面（已转回当前机体局部空间）。 */
    private static final class Sample {
        float x, y, z;
        float ax, ay, az;   // 生成时机体右轴（截面基准，已转到当前模型空间）
        float dx, dy, dz;   // 涡轴方向（生成时机尾，已转到当前模型空间）
        float radius;
        float age;
        /** 截面扭转角（弧度）：左右涡反向旋转。 */
        float twist;
        int alpha;
    }

    private static final class Trail {
        final ArrayList<Node> left = new ArrayList<>();
        final ArrayList<Node> right = new ArrayList<>();
        float smooth;
        long lastNanos;
        /** 生成节拍累积（秒）：固定 30 Hz 生成，与渲染帧率解耦。 */
        float spawnAccum;
    }

    private static final Map<Entity, Trail> TRAILS = new WeakHashMap<>();

    /** 截面复用池：长尾迹每侧可达数百个节点，避免逐帧分配大量临时对象。 */
    private static final ArrayList<Sample> SAMPLES = new ArrayList<>();
    private static int sampleCount;
    /** 渲染线程独占的复用向量。 */
    private static final Vector3f P = new Vector3f();
    private static final Vector3f A = new Vector3f();
    private static final Vector3f D = new Vector3f();

    private static Sample sampleAt(int i) {
        while (SAMPLES.size() <= i) {
            SAMPLES.add(new Sample());
        }
        return SAMPLES.get(i);
    }

    private WingtipVapor() {
    }

    /**
     * 推进涡迹并绘制。
     *
     * @param pose          必须与机体网格同一 pose（含姿态四元数，机体方块空间）
     * @param partialTicks  帧内插值，用于把世界坐标对齐到渲染插值后的实体位置
     */
    public static void render(Entity plane, PoseStack pose, MultiBufferSource buffers,
                              Spec spec, float partialTicks) {
        if (IcbmShaderCompat.isRenderingShadowPass()) {
            return;
        }
        JetCockpit cockpit = JetCockpit.of(plane);
        if (cockpit == null) {
            return;
        }
        Trail tr = TRAILS.computeIfAbsent(plane, p -> new Trail());

        final long now = System.nanoTime();
        float dt = tr.lastNanos == 0L ? (1.0F / 60.0F) : (now - tr.lastNanos) / 1.0E9F;
        tr.lastNanos = now;
        if (dt > STALE_DT) {
            // 长时间未渲染（离开视野 / 卡顿）：旧涡迹已在真实时间里耗散完，直接作废
            tr.left.clear();
            tr.right.clear();
            dt = 1.0F / 60.0F;
        }
        dt = Mth.clamp(dt, 0.001F, 0.05F);

        float speed = (float) plane.getDeltaMovement().length();   // 方块/tick
        // 残骸不再产生新的涡迹；已有节点继续按寿命淡出（不瞬间消失）
        float intensity = WreckFx.isWrecked(plane)
                ? 0.0F : intensityOf(plane, cockpit, tr, speed, dt);

        advance(tr.left, dt);
        advance(tr.right, dt);

        // 固定 30 Hz 生成：6 s 寿命下每侧约 180 个节点，且与 30/60/144 fps 无关。
        final boolean emitting = intensity > 0.02F && speed > 0.20F;
        if (emitting) {
            tr.spawnAccum += dt;
            int emits = 0;
            while (tr.spawnAccum >= SPAWN_INTERVAL && emits < 2) {
                tr.spawnAccum -= SPAWN_INTERVAL;
                spawn(plane, cockpit, spec, tr, intensity, speed, partialTicks);
                emits++;
            }
            if (emits >= 2) {
                // 卡顿帧不补发一大串节点，避免一次生成导致长尾迹局部过密
                tr.spawnAccum = 0.0F;
            }
        } else {
            // 停止机动：清空节拍累积，下一次出现从新的一拍开始
            tr.spawnAccum = 0.0F;
        }
        if (tr.left.size() < 2 && tr.right.size() < 2) {
            return;
        }

        VertexConsumer vc = buffers.getBuffer(J20TrailRenderTypes.active());
        Matrix4f mat = pose.last().pose();
        Quaternionf qInv = new Quaternionf(cockpit.orientationAt(partialTicks, new Quaternionf())).invert();
        double cx = Mth.lerp(partialTicks, plane.xo, plane.getX());
        double cy = Mth.lerp(partialTicks, plane.yo, plane.getY());
        double cz = Mth.lerp(partialTicks, plane.zo, plane.getZ());

        // 30 Hz 生成会让最新节点落后翼尖最多 1/30 s；每帧补一个翼尖锚点，
        // 保证烟迹始终从翼尖连续拉出（高速时这段锚点长 1~2 格）。
        // left 列表对应机体 −X 翼尖（side=−1），right 对应 +X；锚点符号必须与之一致。
        ribbon(vc, mat, tr.left, spec, qInv, cx, cy, cz, -1.0F, emitting);
        ribbon(vc, mat, tr.right, spec, qInv, cx, cy, cz, 1.0F, emitting);
    }

    /**
     * <b>凝结强度（实时物理模型）</b>：环量代理 Γ* = n/√q 与迎角、侧滑合成，
     * 再与当地饱和裕度比较得出可见度，最后做帧率无关的起雾/消散平滑。
     *
     * <p>本机走 {@link FlightModel} 的真实过载/迎角/侧滑；远端玩家的飞机没有
     * 本地飞行模型（n≈0、AoA≈0），退回「满舵输入 + 高速」的保守兜底，
     * 且强度只有一半 —— 不再出现「按一下方向键就冒烟」。
     */
    private static float intensityOf(Entity plane, JetCockpit cockpit, Trail tr,
                                     float speed, float dt) {
        float v = Math.max(speed, 0.05F);
        float q = (v / REF_SPEED) * (v / REF_SPEED);
        float n = Math.abs(cockpit.loadFactor());
        float aoa = Math.abs(cockpit.flightModel().angleOfAttackDeg());
        float beta = Math.abs(cockpit.flightModel().sideslipDeg());
        // 环量代理：Cl ∝ n/q，Γ ∝ Cl·V = n/√q；大迎角通道取较大值，侧滑弱贡献
        float gamma = n / (float) Math.sqrt(Math.max(q, 0.25F));
        gamma = Math.max(gamma, aoa / AOA_GAMMA_SCALE);
        gamma += 0.16F * beta / 10.0F;

        // 环境饱和裕度：湿热/高海拔/降雨更容易凝结
        float saturation = ambientSaturation(plane);
        float onset = Mth.lerp(saturation, CONDENSE_ONSET_DRY, CONDENSE_ONSET_WET);
        float aero = smoothstep(onset, onset + CONDENSE_BAND, gamma);
        // 动压门控：低速段即使环量高也只留极淡的一层
        aero *= smoothstep(Q_GATE_ON, Q_GATE_FULL, v);

        // 远端飞机兜底：必须满舵 + 高速，强度减半
        float remote = 0.0F;
        if (n <= 1.0E-3F && aoa <= 1.0E-3F) {
            float input = inputMagnitude(plane);
            remote = REMOTE_INPUT_GAIN
                    * smoothstep(REMOTE_INPUT_ON, 1.0F, input)
                    * smoothstep(REMOTE_SPEED_ON, REMOTE_SPEED_FULL, v);
        }
        float target = Math.max(aero, remote);

        // 实时（帧率无关）平滑：起雾快、消散慢
        float tau = target > tr.smooth ? RISE_TAU : FALL_TAU;
        float k = 1.0F - (float) Math.exp(-Math.max(dt, 1.0E-4F) / tau);
        tr.smooth += (target - tr.smooth) * k;
        return Mth.clamp(tr.smooth, 0.0F, 1.0F);
    }

    /** 同步控制输入幅值（远端飞机的气动数据兜底）。 */
    private static float inputMagnitude(Entity plane) {
        if (plane instanceof J20Entity jet) {
            return Math.max(Math.abs(jet.getInputPitch()),
                    Math.max(Math.abs(jet.getInputTurn()), Math.abs(jet.getInputYaw())));
        }
        if (plane instanceof F14Entity tomcat) {
            return Math.max(Math.abs(tomcat.getInputPitch()),
                    Math.max(Math.abs(tomcat.getInputTurn()), Math.abs(tomcat.getInputYaw())));
        }
        return 0.0F;
    }

    /**
     * 当地空气的饱和裕度（0 = 干燥/炎热，1 = 高湿/寒冷）：
     * 生物群系基础温度 + 是否降水群系 + 海拔（气温随高度递减）+ 当前降水。
     * 1.20.1 的 {@link Biome} 没有湿度字段，用「是否降水群系」作为潮湿代理。
     */
    private static float ambientSaturation(Entity plane) {
        var pos = plane.blockPosition();
        var biome = plane.level().getBiome(pos).value();
        float temp = biome.getBaseTemperature();
        float humid = biome.hasPrecipitation() ? 0.75F : 0.30F;
        boolean precipitating = biome.getPrecipitationAt(pos) != Biome.Precipitation.NONE;
        float alt = Mth.clamp((float) (plane.getY() - 64.0D) / 200.0F, 0.0F, 1.0F);
        float s = 0.20F + 0.35F * humid + 0.30F * alt
                + (precipitating ? 0.25F : 0.0F)
                - 0.15F * Math.max(0.0F, temp - 0.8F);
        return Mth.clamp(s, 0.0F, 1.0F);
    }

    /** 对流 + 下沉 + 内收 + 涡量耗散 + 超龄淘汰。 */
    private static void advance(ArrayList<Node> nodes, float dt) {
        float decay = (float) Math.exp(-dt / GAMMA_TAU);
        for (int i = nodes.size() - 1; i >= 0; i--) {
            Node n = nodes.get(i);
            n.age += dt;
            // 使用生成时空速：飞机减速后旧涡迹仍按当时的尾流速度继续被输运
            float step = n.speed * 20.0F * ADVECT * dt;
            n.x += n.dx * step + n.vx * dt;
            n.y += n.dy * step + n.vy * dt;
            n.z += n.dz * step + n.vz * dt;
            n.gamma *= decay;
            if (n.age > MAX_AGE) {
                nodes.remove(i);
            }
        }
    }

    /** 在两侧翼尖各生成一个新涡核，记录生成时刻的世界位置、轴向、空速与漂移。 */
    private static void spawn(Entity plane, JetCockpit cockpit, Spec spec, Trail tr,
                              float intensity, float speed, float partialTicks) {
        Quaternionf q = cockpit.orientationAt(partialTicks, new Quaternionf());
        Vector3f back = q.transform(new Vector3f(0.0F, 0.0F, 1.0F)).normalize();
        Vector3f right = q.transform(new Vector3f(1.0F, 0.0F, 0.0F)).normalize();
        Vector3f up = q.transform(new Vector3f(0.0F, 1.0F, 0.0F)).normalize();
        double cx = Mth.lerp(partialTicks, plane.xo, plane.getX());
        double cy = Mth.lerp(partialTicks, plane.yo, plane.getY());
        double cz = Mth.lerp(partialTicks, plane.zo, plane.getZ());

        for (int side = -1; side <= 1; side += 2) {
            Vector3f local = q.transform(new Vector3f(
                    side * spec.wingX(), spec.wingY(), spec.trailingZ()));
            Node n = new Node();
            n.x = cx + local.x;
            n.y = cy + local.y;
            n.z = cz + local.z;
            n.dx = back.x; n.dy = back.y; n.dz = back.z;
            // 下沉 + 向机身中线内收（左翼向 +right，右翼向 −right）
            n.vx = -side * right.x * INWARD;
            n.vy = -SINK;
            n.vz = -side * right.z * INWARD;
            n.rx = right.x; n.ry = right.y; n.rz = right.z;
            n.ux = up.x; n.uy = up.y; n.uz = up.z;
            n.speed = speed;
            n.seed = (float) (Math.random() * Math.PI * 2.0);
            n.density = 0.75F + (float) Math.random() * 0.25F;
            n.gamma = intensity;
            n.age = 0.0F;
            ArrayList<Node> list = side < 0 ? tr.left : tr.right;
            list.add(n);
            if (list.size() > MAX_NODES) {
                list.remove(0);
            }
        }
    }

    /**
     * 历史点 → 当前机体局部截面；直接按 30 Hz 节点连线。
     *
     * <p>每条涡迹画三条 60° 均布的截面带。截面轴 = 生成时机体右轴，绕涡轴
     * 随年龄扭转 —— 三块「板」沿尾迹缓慢旋转，任何视角都能读到体积感，
     * 也不会像旧版两条正交带那样出现十字硬边。
     */
    private static void ribbon(VertexConsumer vc, Matrix4f mat, ArrayList<Node> nodes,
                               Spec spec, Quaternionf qInv,
                               double cx, double cy, double cz,
                               float sideSign, boolean emitHead) {
        sampleCount = 0;
        // 当前翼尖锚点：alpha=0（凝结滞后），与最新节点连线时自然渐显
        if (emitHead) {
            Sample head = sampleAt(sampleCount++);
            head.x = sideSign * spec.wingX();
            head.y = spec.wingY();
            head.z = spec.trailingZ();
            head.ax = 1.0F; head.ay = 0.0F; head.az = 0.0F;
            head.dx = 0.0F; head.dy = 0.0F; head.dz = 1.0F;
            head.radius = spec.coreRadius0();
            head.age = 0.0F;
            head.twist = 0.0F;
            head.alpha = 0;
        }
        // 从最新（列表末尾）向最旧（列表开头）遍历：翼尖 → 下游
        for (int i = nodes.size() - 1; i >= 0; i--) {
            Sample s = sampleAt(sampleCount++);
            fillSample(nodes.get(i), spec, qInv, cx, cy, cz, sideSign, s);
        }
        if (sampleCount < 2) {
            return;
        }
        for (int i = 0; i < sampleCount - 1; i++) {
            Sample a = SAMPLES.get(i);
            Sample b = SAMPLES.get(i + 1);
            double dx = b.x - a.x;
            double dy = b.y - a.y;
            double dz = b.z - a.z;
            if (dx * dx + dy * dy + dz * dz > MAX_SEGMENT * MAX_SEGMENT) {
                // 断带：传送、长时间未生成或重新进入机动造成的远距离节点不连桥
                continue;
            }
            for (int band = 0; band < 3; band++) {
                band(vc, mat, a, b, band);
            }
        }
    }

    private static void fillSample(Node n, Spec spec, Quaternionf qInv,
                                   double cx, double cy, double cz,
                                   float sideSign, Sample s) {
        float t = n.age;
        // Crow 长波（左右反相）+ 高频湍流：横向偏移随年龄增长
        float sway1 = sideSign * CROW_AMP * t
                * (float) (Math.sin(t * 2.1F + n.seed) + 0.5D * Math.sin(t * 4.7F + n.seed * 1.9F));
        float sway2 = sideSign * TURB_AMP * t
                * (float) Math.cos(t * 1.7F + n.seed * 0.6F);
        double wx = n.x + n.rx * sway1 + n.ux * sway2;
        double wy = n.y + n.ry * sway1 + n.uy * sway2;
        double wz = n.z + n.rz * sway1 + n.uz * sway2;

        P.set((float) (wx - cx), (float) (wy - cy), (float) (wz - cz));
        qInv.transform(P);
        A.set(n.rx, n.ry, n.rz);
        qInv.transform(A);
        D.set(n.dx, n.dy, n.dz);
        qInv.transform(D);

        s.x = P.x; s.y = P.y; s.z = P.z;
        s.ax = A.x; s.ay = A.y; s.az = A.z;
        s.dx = D.x; s.dy = D.y; s.dz = D.z;
        // 涡核湍流扩散：r = r0 + k·√t，另加极轻微的呼吸脉动
        s.radius = spec.coreRadius0() + spec.diffusionK() * (float) Math.sqrt(Math.max(0.0F, t));
        s.radius *= 1.0F + 0.06F * (float) Math.sin(t * 3.7F + n.seed);
        s.age = t;
        // 左右涡反向旋转：左涡（−X）与右涡的截面扭向相反，视觉上更接近一对涡管
        s.twist = sideSign * TWIST_RATE * t;
        // 凝结门槛（起点滞后）+ 涡量耗散 + 寿命包络 + 逐节点密度抖动
        float appear = smoothstep(CONDENSE_ON, CONDENSE_FULL, t);
        float fade = 1.0F - smoothstep(FADE_START, MAX_AGE, t);
        s.alpha = (int) (ALPHA_MAX * n.gamma * appear * fade * n.density);
    }

    /**
     * 一条截面带：把生成时的右轴绕涡轴（D）旋转 {@code TWIST_RATE·age + band·60°}，
     * 再用它作为宽度方向连成 quad。
     */
    private static void band(VertexConsumer vc, Matrix4f mat, Sample p, Sample q, int band) {
        float angle = p.twist + band * (float) (Math.PI / 3.0);
        float cos = (float) Math.cos(angle);
        float sin = (float) Math.sin(angle);
        // Rodrigues（右轴 ⟂ 涡轴，退化项为 0）：axis = A·cos + (D×A)·sin
        float cx = p.dy * p.az - p.dz * p.ay;
        float cy = p.dz * p.ax - p.dx * p.az;
        float cz = p.dx * p.ay - p.dy * p.ax;
        float ax = p.ax * cos + cx * sin;
        float ay = p.ay * cos + cy * sin;
        float az = p.az * cos + cz * sin;
        float al = (float) Math.sqrt(ax * ax + ay * ay + az * az);
        if (al < 1.0E-5F) {
            return;
        }
        ax /= al; ay /= al; az /= al;

        // 面法线 = 宽度轴 × 段方向，供光影重算光照
        float sx = q.x - p.x;
        float sy = q.y - p.y;
        float sz = q.z - p.z;
        float nx = ay * sz - az * sy;
        float ny = az * sx - ax * sz;
        float nz = ax * sy - ay * sx;
        float nl = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (nl > 1.0E-6F) {
            nx /= nl; ny /= nl; nz /= nl;
        } else {
            nx = 0.0F; ny = 1.0F; nz = 0.0F;
        }

        int a0 = Math.round(p.alpha * BAND_ALPHA[band]);
        int a1 = Math.round(q.alpha * BAND_ALPHA[band]);
        if (a0 <= 0 && a1 <= 0) {
            return;
        }
        float pr = p.radius;
        float qr = q.radius;
        vc.vertex(mat, p.x + ax * pr, p.y + ay * pr, p.z + az * pr)
                .color(COLOR_R, COLOR_G, COLOR_B, a0).uv(0.0F, p.age)
                .overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(mat, p.x - ax * pr, p.y - ay * pr, p.z - az * pr)
                .color(COLOR_R, COLOR_G, COLOR_B, a0).uv(1.0F, p.age)
                .overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(mat, q.x - ax * qr, q.y - ay * qr, q.z - az * qr)
                .color(COLOR_R, COLOR_G, COLOR_B, a1).uv(1.0F, q.age)
                .overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(mat, q.x + ax * qr, q.y + ay * qr, q.z + az * qr)
                .color(COLOR_R, COLOR_G, COLOR_B, a1).uv(0.0F, q.age)
                .overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
    }

    private static float smoothstep(float a, float b, float x) {
        float t = Mth.clamp((x - a) / (b - a), 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }
}
