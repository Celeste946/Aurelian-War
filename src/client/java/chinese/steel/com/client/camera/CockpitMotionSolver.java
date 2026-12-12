package chinese.steel.com.client.camera;

/**
 * <b>第一人称座舱动态求解器</b>（零 Minecraft 依赖，dt 由调用方注入）。
 *
 * <p>输出两组<b>平滑、无振荡</b>的低频提示，全部由稳定气动量直接解释、走一阶
 * 指数平滑（帧率无关）：
 *
 * <h3>① 眼位静态偏移 {@link Offset}（机体局部坐标：x=右翼、y=上、z=机尾）</h3>
 * <ul>
 *   <li>压坡倾斜：头部向转弯内侧偏 {@code sin(bank)}；</li>
 *   <li>侧滑摆头：侧滑角让头部向气流来向偏；</li>
 *   <li>推力/阻力惯性：加速时被压向座椅（+Z），减速时前倾（−Z）；</li>
 *   <li>过载下沉：正/负过载带来的轻微垂直位移（与 {@code JetFovController}
 *       的镜头下沉叠加）。</li>
 * </ul>
 *
 * <h3>② 相机朝向提示 {@link Cue}（相机系头部运动，度；由 JetCockpitView 纯渲染叠加）</h3>
 * <ul>
 *   <li>压坡/滚转摆头（roll）：滚转率 + 坡度让头向转弯内侧微倾，<b>绕视线轴</b>，
 *       与地平线横滚同向叠加 —— 完全 aim-safe（不改视线指向）；</li>
 *   <li>俯仰点头（pitch）：加速头后仰（视线上抬）、大过载头被压下（视线下沉）、
 *       拉杆瞬间头滞后（视线微沉）；</li>
 *   <li>侧滑偏航（yaw）：侧滑角让视线向气流来向微转。</li>
 * </ul>
 * <p>⚠️ pitch/yaw 提示会让<b>画面</b>相对准星产生 ≤{@value #PITCH_MAX}° /
 * ≤{@value #YAW_MAX}° 的有界视差（武器仍严格沿 {@code Camera.getLookVector()}
 * 出膛，不改弹道）；roll 提示绕视线轴、零视差。需要绝对「弹道沿准星」时把
 * {@code AircraftCameraConfig.cockpitMotionCueScale()} 设为 0 即恢复纯瞄准。
 *
 * <h2>⛔ 这里不再有任何抖振 / 噪声</h2>
 * 失速抖振、接地抖动、高速气流抖动、过载高频抖动已整体移除。第一人称视角
 * 的首要目标是<b>与姿态跟随严格同步</b>：相机朝向已经由
 * {@code JetCameraFollower} 逐帧跟随姿态，再叠一层时间相关噪声只会让
 * 「姿态反馈」和「抖动」互相遮挡，观感是更不平滑。座舱反馈只保留能由
 * 稳定气动量直接解释的低频位移，并且全部走一阶指数平滑。
 *
 * <p>偏移只动相机<b>位置</b>；朝向提示只由 {@code JetCockpitView} 叠加到世界渲染
 * 矩阵（纯渲染），<b>不写回 {@code Camera#setRotation} / 玩家 yaw/pitch</b>：
 * 导弹出膛方向、机炮弹道、锁定基准（{@code getLookVector()}）与自由视角记账全部不变。
 */
public final class CockpitMotionSolver {

    /** 压坡 90° 时的横向偏移（方块）。 */
    private static final float LEAN_K = 0.070F;
    /** 侧滑 20° 时的摆头偏移（方块）。 */
    private static final float SLIP_K = 0.050F;
    /** 推力−阻力 = 满推力时的纵向压背偏移（方块）。 */
    private static final float INERTIA_K = 0.050F;
    /** 过载下沉（在 JetFovController 的镜头下沉之外再补一点，方块）。 */
    private static final float G_SINK_K = 0.035F;
    /** 静态偏移总模长上限（方块）。 */
    private static final float MAX_STATIC = 0.120F;
    /** 一阶平滑时间常数（秒）。 */
    private static final float TAU_CUE = 0.16F;
    /** dt 不可用时的兜底步长（秒）。 */
    private static final float FALLBACK_DT = 1.0F / 60.0F;

    // ---- ② 相机朝向提示（Cue）常量：低频、有界、一阶平滑，绝无抖振 ----

    /** 满滚转率（≈180°/s）时的摆头横滚提示（度）。 */
    private static final float ROLL_RATE_K = 1.6F;
    /** 90° 坡度时的稳态摆头横滚提示（度）。 */
    private static final float ROLL_BANK_K = 0.8F;
    /** 横滚提示单项上限（度，绕视线轴，aim-safe）。 */
    private static final float ROLL_MAX = 2.0F;
    /** 满推力−阻力时的后仰点头提示（度，视线上抬为正）。 */
    private static final float ACCEL_PITCH_K = 0.7F;
    /** 4G 超额过载时的低头提示（度，视线下沉为负）。 */
    private static final float G_PITCH_K = 0.9F;
    /** 满俯仰率（≈60°/s）拉杆时的头部滞后提示（度）。 */
    private static final float PITCH_RATE_K = 0.3F;
    /** 俯仰提示单项上限（度）。 */
    private static final float PITCH_MAX = 1.0F;
    /** 20° 侧滑时的偏航提示（度）。 */
    private static final float SLIP_YAW_K = 0.6F;
    /** 偏航提示单项上限（度）。 */
    private static final float YAW_MAX = 0.7F;
    /** 朝向提示平滑时间常数（秒，与眼位偏移同档）。 */
    private static final float TAU_CUE_ROT = 0.16F;
    /** 三轴朝向提示合成模长上限（度）。 */
    private static final float CUE_TOTAL_MAX = 2.5F;
    /** 滚转率归一化基准（度/秒，≈ RATE_ROLL_MAX 9°/tick × 20）。 */
    private static final float ROLL_RATE_REF = 180.0F;
    /** 俯仰率归一化基准（度/秒，≈ RATE_PITCH_MAX 2.8°/tick × 20）。 */
    private static final float PITCH_RATE_REF = 60.0F;

    /** 每帧输入（由 {@link CockpitDynamics} 从飞行模型填充）。 */
    public static final class Input {
        /** 纵向过载（|升力|/重力）。 */
        public float loadFactor = 1.0F;
        /** 有符号侧滑角（度）。 */
        public float sideslipDeg;
        /** 本 tick 推力（方块/tick²）。 */
        public float thrust;
        /** 本 tick 阻力（方块/tick²）。 */
        public float drag;
        /** 最大推力（方块/tick²），用于归一化。 */
        public float maxThrust;
        /** 坡度（弧度，右压坡为正）。 */
        public float bankRad;
        /** 机体滚转角速度（度/秒，右滚为正；由 FlightModel.rateRollDeg()×20 换算）。 */
        public float rollRateDegPerSec;
        /** 机体俯仰角速度（度/秒，抬头为正；由 FlightModel.ratePitchDeg()×20 换算）。 */
        public float pitchRateDegPerSec;

        public void reset() {
            loadFactor = 1.0F;
            sideslipDeg = 0.0F;
            thrust = 0.0F;
            drag = 0.0F;
            maxThrust = 0.0F;
            bankRad = 0.0F;
            rollRateDegPerSec = 0.0F;
            pitchRateDegPerSec = 0.0F;
        }
    }

    /** 机体局部眼位偏移（方块；x=右翼、y=上、z=机尾）。 */
    public static final class Offset {
        public float x;
        public float y;
        public float z;
    }

    /**
     * 相机系头部运动朝向提示（度；仅渲染叠加，不写回相机/玩家朝向）。
     * <ul>
     *   <li>{@code pitchDeg}：视线上抬为正（点头）；</li>
     *   <li>{@code yawDeg}：视线右转为正（摆头）；</li>
     *   <li>{@code rollDeg}：与地平线横滚同向为正（绕视线轴，aim-safe）。</li>
     * </ul>
     */
    public static final class Cue {
        public float pitchDeg;
        public float yawDeg;
        public float rollDeg;
    }

    private float lean;
    private float slip;
    private float inertia;
    private float gSink;

    // 朝向提示的平滑状态（一阶指数，无振荡）。
    private float cuePitch;
    private float cueYaw;
    private float cueRoll;
    /** 3 参 {@link #step(Input, float, Offset)} 重载复用的朝向输出缓冲。 */
    private final Cue scratchCue = new Cue();

    /**
     * 推进一帧并写出机体局部偏移（兼容旧调用方；朝向提示写入内部复用缓冲）。
     *
     * @param in   本帧输入（只读）
     * @param dt   距上一帧的秒数；&le;0 或非有限时退回 1/60
     * @param dest 输出（复用实例，仅本帧有效）
     */
    public Offset step(Input in, float dt, Offset dest) {
        return step(in, dt, dest, scratchCue);
    }

    /**
     * 推进一帧，写出机体局部眼位偏移与相机系朝向提示。
     *
     * @param in      本帧输入（只读）
     * @param dt      距上一帧的秒数；&le;0 或非有限时退回 1/60
     * @param dest    眼位偏移输出（复用实例，仅本帧有效）
     * @param cueDest 朝向提示输出（复用实例，仅本帧有效）
     */
    public Offset step(Input in, float dt, Offset dest, Cue cueDest) {
        final float step = (dt > 0.0F && Float.isFinite(dt)) ? Math.min(dt, 0.10F) : FALLBACK_DT;

        final float bankSin = (float) Math.sin(in.bankRad);
        final float slipNorm = clamp(in.sideslipDeg / 20.0F, -1.0F, 1.0F);
        final float thrustNorm = in.maxThrust > 1.0E-5F
                ? clamp((in.thrust - in.drag) / in.maxThrust, -1.0F, 1.0F) : 0.0F;
        final float gExcess = clamp((Math.abs(in.loadFactor) - 1.0F) / 4.0F, 0.0F, 1.0F);

        final float k = expSmooth(step, TAU_CUE);
        lean += (-bankSin * LEAN_K - lean) * k;
        slip += (slipNorm * SLIP_K - slip) * k;
        inertia += (thrustNorm * INERTIA_K - inertia) * k;
        gSink += (gExcess * G_SINK_K - gSink) * k;

        float x = lean + slip;
        float y = -gSink;
        float z = inertia;
        final float len = (float) Math.sqrt(x * x + y * y + z * z);
        if (len > MAX_STATIC) {
            float scale = MAX_STATIC / len;
            x *= scale;
            y *= scale;
            z *= scale;
        }

        dest.x = x;
        dest.y = y;
        dest.z = z;

        // ---- ② 相机系朝向提示：与眼位偏移同源、同档一阶平滑，无振荡 ----
        final float rollRateNorm = clamp(in.rollRateDegPerSec / ROLL_RATE_REF, -1.0F, 1.0F);
        final float pitchRateNorm = clamp(in.pitchRateDegPerSec / PITCH_RATE_REF, -1.0F, 1.0F);

        // 横滚：滚转率 + 坡度让头向转弯内侧微倾（与地平线横滚同向，绕视线轴 aim-safe）。
        final float rollTarget = clamp(rollRateNorm * ROLL_RATE_K + bankSin * ROLL_BANK_K,
                -ROLL_MAX, ROLL_MAX);
        // 俯仰：加速后仰（+）、大过载低头（−）、拉杆头部滞后（−）。
        final float pitchTarget = clamp(
                thrustNorm * ACCEL_PITCH_K - gExcess * G_PITCH_K - pitchRateNorm * PITCH_RATE_K,
                -PITCH_MAX, PITCH_MAX);
        // 偏航：侧滑让视线向气流来向微转。
        final float yawTarget = clamp(slipNorm * SLIP_YAW_K, -YAW_MAX, YAW_MAX);

        cueRoll += (rollTarget - cueRoll) * k;
        cuePitch += (pitchTarget - cuePitch) * k;
        cueYaw += (yawTarget - cueYaw) * k;

        // 合成模长封顶：极端机动下三轴叠加也不超过 CUE_TOTAL_MAX。
        final float cueMag = (float) Math.sqrt(
                cuePitch * cuePitch + cueYaw * cueYaw + cueRoll * cueRoll);
        if (cueMag > CUE_TOTAL_MAX) {
            final float s = CUE_TOTAL_MAX / cueMag;
            cuePitch *= s;
            cueYaw *= s;
            cueRoll *= s;
        }

        cueDest.pitchDeg = cuePitch;
        cueDest.yawDeg = cueYaw;
        cueDest.rollDeg = cueRoll;
        return dest;
    }

    /** 清空平滑状态（下机/换机）。 */
    public void reset() {
        lean = 0.0F;
        slip = 0.0F;
        inertia = 0.0F;
        gSink = 0.0F;
        cuePitch = 0.0F;
        cueYaw = 0.0F;
        cueRoll = 0.0F;
    }

    private static float expSmooth(float dt, float tau) {
        return (float) (1.0D - Math.exp(-dt / Math.max(1.0E-4F, tau)));
    }

    private static float clamp(float v, float min, float max) {
        return v < min ? min : (v > max ? max : v);
    }
}
