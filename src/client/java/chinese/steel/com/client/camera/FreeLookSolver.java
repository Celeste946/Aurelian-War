package chinese.steel.com.client.camera;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * <b>第一人称「稳定座舱」自由视角解算器</b>——把鼠标输入变成「相对机头的偏移量」，
 * 经灵敏度缩放之外的一阶平滑、松手回中，最后只输出<b>视角增量</b>。
 *
 * <p>零 Minecraft 依赖（只 import JOML），dt 由调用方注入，
 * 因此可用 {@code tools/run-camera-tests.sh} 直接验证。设计对齐 SuperbWarfare 的
 * {@code ClientMouseHandler.freeCameraYaw/Pitch}：
 * <ul>
 *   <li><b>灵敏度</b>：由调用方在 {@link #addMouse} 之前乘好（SBW 默认 0.4×），
 *       可选偏移角响应曲线（近机头 {@code centerGain}、随偏移升到 1.0，优化②）；</li>
 *   <li><b>平滑</b>：目标偏移 → 当前偏移走一阶惯性。2026-11-29 对齐永无止境
 *       鼠标瞄准后，两档时间常数都降到 4~8 ms（视觉上等同直通），
 *       只过滤高回报率鼠标的帧间抖动，不再产生可感知滞后；</li>
 *   <li><b>回中</b>：开启时目标偏移按 {@link #CENTER_TAU} 衰减（SBW 的
 *       {@code Mth.lerp(0.6·dt, freeCameraYaw, 0)}，60fps 下 τ≈1.7 s）。</li>
 * </ul>
 *
 * <h2>⭐ 优化⑦：机体轴自由视角（{@link #step(Quaternionf, float, boolean)}）</h2>
 * 旧路径（{@link #step(float, float, boolean)}，保留作对照退路）的偏移量挂在
 * <b>世界 yaw/pitch</b> 上。但第一人称的世界已被 {@link JetCockpitView} 做了横滚
 * 补偿（机体上方 ≈ 屏幕上方），压坡 60° 时鼠标却仍沿<b>世界地平线</b>扫视线——
 * 视线走向与座舱框架不搭。真实飞行员的头绕<b>颈部轴</b>转，颈部轴随机体滚转：
 * 看「右」永远沿翼展方向，与坡度无关。
 *
 * <p>新路径把偏移量定义在<b>机体轴</b>（偏航绕机体上轴、俯仰绕机体右轴），每帧用
 * 姿态四元数 q 把「上一偏移 → 新偏移」合成为<b>世界视角增量</b>：
 * <pre>
 *   d(p)   = q · dir(pitchOff, yawOff+180°)   // dir = MC 方向公式（度），机体坐标；
 *                                             // 机体前向 −Z 与 MC 偏航零方向 +Z 恒差 180°
 *   Δyaw   = wrap( rotYaw(d_new) − rotYaw(d_prev) )
 *   Δpitch = rotPitch(d_new) − rotPitch(d_prev)
 * </pre>
 * <b>逐层精确</b>：跟随层（{@link CameraFollowSolver}）已把视线严格旋转到
 * {@code q·dir(applied)}；本层再补上偏移差 ⇒ 视角恒等于 {@code q·dir(当前偏移)}
 * （角度加法对 MC 的 yaw/pitch 参数化封闭，wrap 保持等价角），<b>无包线记账、
 * 无累积漂移</b>——两层的合成在 {@code bodyFrameExactnessInvariant()} 用例里
 * 连同滚转机动一起数值验证。
 *
 * <h3>包线从「世界系」退化为「头颈生理极限」</h3>
 * 旧世界系路径需要「机头俯仰 ±89°」包线，是因为世界 pitch 偏移叠加机头俯仰后会撞
 * MC 相机 ±90° 钳位、造成偏移记账与实际视角不一致。机体轴路径下<b>任何</b>偏移都
 * 对应一个可表示的世界方向，唯一要防的是「视线掠过机体上/下轴」（地平线横滚无定义区，
 * {@link CockpitRollSolver} 返回 NaN）——把俯仰偏移钳在
 * {@link #BODY_PITCH_LIMIT}（87°，离轴 3° &gt; 2° 退化阈值）即可；这恰好也是
 * 「头转不过自己天顶」的生理极限，语义自洽。
 *
 * <h2>为什么偏航要用最短弧</h2>
 * 偏移量在 ±180° 处会跳变；若直接对原始值做 {@code lerp(target-yaw)}，
 * 从 +179° 到 −179° 会被当成 358° 的反向旋转，画面会甩一整圈。因此所有
 * 差值都经 {@link #wrapDegrees} 取最短弧。
 */
public final class FreeLookSolver {

    /**
     * 输入平滑时间常数——「跟手」档。
     *
     * <p>2026-11-29：为对齐永无止境的鼠标瞄准，从 0.040s 降到 0.004s。
     * 60fps 下每帧已收敛 99.9%，视觉上等同直通；保留一个极小值只为
     * 过滤 1000Hz 鼠标的帧间抖动，不再产生可感知滞后。
     */
    public static final float LOOK_TAU_APPLY = 0.004F;

    /** 输入平滑时间常数——「收敛」档（2026-11-29：0.090 → 0.008）。 */
    public static final float LOOK_TAU_SETTLE = 0.008F;

    /**
     * 旧对称时间常数（兼容保留，仅供打印/对照）。
     * 想退回旧行为：把 {@link #LOOK_TAU_SETTLE} 调回本值即可。
     */
    @Deprecated
    public static final float LOOK_TAU = 0.055F;

    /** 自动回中时间常数（秒）。 */
    public static final float CENTER_TAU = 1.50F;

    /**
     * 快速回中时间常数（秒）：松开「自由视角」键后视线归位。
     *
     * <p>0.12 s ≈ 60fps 下每帧衰减 13% —— 0.8 s 的回中窗口内偏移收敛到
     * 1° 以内（实测 150° 起步剩 &lt;0.5°），手感是「松手即归位」而不是
     * {@link #CENTER_TAU} 那种缓慢漂回。与按住期间「不回中」配对：
     * 按住 = 360° 环视，松开 = 立即回到机头。
     *
     * <p>⛔ 不要用 0.18 s：目标衰减还要经过 0.09 s 的跟随平滑，串联后等效
     * τ≈0.195 s，0.8 s 窗口只剩 2.5°（{@code fastRecenterConvergesWithinWindow}
     * 用例的回归值）。
     */
    public static final float CENTER_TAU_FAST = 0.12F;

    /**
     * 世界系旧路径的俯仰包线（度）：视线相对机体上/下不超过该角度
     * （留 1° 余量给 MC 的 90° 钳位）。仅 {@link #step(float, float, boolean)} 使用。
     */
    public static final float PITCH_LIMIT = 89.0F;

    /**
     * 机体轴路径的俯仰钳制（度，优化⑦）：俯仰偏移相对机头不超过该角度。
     * 取 87°：离机体上/下轴 3°，大于 {@link CockpitRollSolver} 的 2° 退化阈值，
     * 保证地平线横滚解算永处于定义域；亦即「头转不过自己天顶」的生理极限。
     */
    public static final float BODY_PITCH_LIMIT = 87.0F;

    /** 进入第一人称时允许的初始俯仰偏移。 */
    public static final float INIT_PITCH_LIMIT = 85.0F;
    /** dt 不可用时的兜底步长。 */
    public static final float FALLBACK_DT = 1.0F / 60.0F;

    /** 单帧输出增量（复用实例，仅本帧有效）。 */
    public static final class Result {
        /** 应叠加到视角的偏航增量（度，最短弧）。 */
        public float dYaw;
        /** 应叠加到视角的俯仰增量（度）。 */
        public float dPitch;
    }

    private final Result result = new Result();

    /** 目标偏移（鼠标累积）。 */
    private float targetYaw;
    private float targetPitch;
    /** 平滑后的当前偏移。 */
    private float yaw;
    private float pitch;
    /** 上一次已施加的偏移。 */
    private float appliedYaw;
    private float appliedPitch;
    /** 上一次的误差幅度（优化③非对称判据；MAX = 首帧按「收敛」档处理）。 */
    private float prevErrYaw = Float.MAX_VALUE;
    private float prevErrPitch = Float.MAX_VALUE;
    private boolean active;

    // ---- 机体轴路径的 scratch（零分配；渲染线程独占）----
    private final Quaternionf conj = new Quaternionf();
    private final Vector3f dirNew = new Vector3f();
    private final Vector3f dirPrev = new Vector3f();

    /**
     * 鼠标输入（已换算成角度增量，度；pitch 正 = 低头）。
     * 等价于 {@code addMouse(dYaw, dPitch, 1.0F, 0.0F)}（无响应曲线）。
     */
    public void addMouse(float dYawDeg, float dPitchDeg) {
        addMouse(dYawDeg, dPitchDeg, 1.0F, 0.0F);
    }

    /**
     * 鼠标输入 + 偏移角响应曲线（优化②）。
     *
     * <p>增益随<b>当前偏移角</b>变化：视线贴近机头时用 {@code centerGain}
     * （默认 0.5，精瞄雷达要点/HUD 符号不飘），偏移在 {@code rampDeg} 内按
     * smoothstep 升到 1.0（快速回头看六点不吃力）。判据用「当前偏移」而不是
     * 「事件幅度」——与鼠标回报率、累积窗口长度完全无关，行为稳定。
     * {@code centerGain >= 1} 或 {@code rampDeg <= 0.5} 时曲线关闭。
     */
    public void addMouse(float dYawDeg, float dPitchDeg, float centerGain, float rampDeg) {
        float gain = 1.0F;
        if (centerGain < 0.999F && rampDeg > 0.5F) {
            float off = Math.max(Math.abs(this.yaw), Math.abs(this.pitch));
            float t = Math.min(off / rampDeg, 1.0F);
            gain = centerGain + (1.0F - centerGain) * (t * t * (3.0F - 2.0F * t));
        }
        targetYaw = wrapDegrees(targetYaw + dYawDeg * gain);
        targetPitch = clamp(targetPitch + dPitchDeg * gain, -180.0F, 180.0F);
    }

    // ---------------------------------------------------------------- 世界系旧路径（对照退路）

    /**
     * 【旧路径】进入第一人称：直接给定世界系偏移量
     * （{@code 当前视线 − 机头} 的 yaw/pitch 差），避免切换视角瞬移。
     * 仅在 {@code bodyFrameFreeLook} 关闭时由调用方使用。
     */
    public void begin(float yawOffsetDeg, float pitchOffsetDeg) {
        targetYaw = yaw = appliedYaw = wrapDegrees(yawOffsetDeg);
        targetPitch = pitch = appliedPitch =
                clamp(pitchOffsetDeg, -INIT_PITCH_LIMIT, INIT_PITCH_LIMIT);
        prevErrYaw = 0.0F;
        prevErrPitch = 0.0F;
        active = true;
    }

    /**
     * 【旧路径】推进一帧（世界系偏移 + 机头俯仰包线）。
     *
     * @param bodyPitchDeg 机头俯仰（MC 约定：正 = 低头）
     * @param dtSeconds    距上一帧的秒数
     * @param autoCenter   是否松手回中
     */
    public Result step(float bodyPitchDeg, float dtSeconds, boolean autoCenter) {
        return step(bodyPitchDeg, dtSeconds, autoCenter, CENTER_TAU);
    }

    /** 【旧路径 / 自由视角键】同 {@link #step(Quaternionf, float, boolean, float)}。 */
    public Result step(float bodyPitchDeg, float dtSeconds, boolean autoCenter,
                       float centerTau) {
        result.dYaw = 0.0F;
        result.dPitch = 0.0F;
        if (!active) {
            return result;
        }
        advanceOffsets(dtSeconds, autoCenter, centerTau,
                -PITCH_LIMIT - bodyPitchDeg, PITCH_LIMIT - bodyPitchDeg);

        result.dYaw = wrapDegrees(yaw - appliedYaw);
        result.dPitch = pitch - appliedPitch;
        appliedYaw = yaw;
        appliedPitch = pitch;
        return result;
    }

    // ---------------------------------------------------------------- 机体轴路径（优化⑦）

    /**
     * 【优化⑦】进入第一人称：把「当前视线方向」反解到<b>机体系</b>初始化偏移量，
     * 避免切换视角瞬移。任何世界视线都可精确表示为机体轴偏移（方向参数化），
     * 仅俯仰做 {@link #INIT_PITCH_LIMIT} 钳制（视角极端贴机体天顶时最多挪 5°）。
     *
     * <p>⚠ 机体前向是 −Z，而 {@link #dirFromRot} 的 MC 偏航零方向是 +Z——
     * 机体轴偏移与 MC 角度空间恒差 180°，此处换算（见类注释的参数化说明）。
     *
     * @param bodyOrientation 机体姿态（机体→世界，须与跟随层本帧同源）
     * @param viewYawDeg      当前视角偏航（MC 约定，度）
     * @param viewPitchDeg    当前视角俯仰（正 = 低头，度）
     */
    public void begin(Quaternionf bodyOrientation, float viewYawDeg, float viewPitchDeg) {
        dirFromRot(viewPitchDeg, viewYawDeg, dirNew);
        conj.set(bodyOrientation);
        conj.conjugate();
        conj.transform(dirNew.x, dirNew.y, dirNew.z, dirNew);

        targetYaw = yaw = appliedYaw = wrapDegrees(yawOf(dirNew) - 180.0F);
        targetPitch = pitch = appliedPitch =
                clamp(pitchOf(dirNew), -INIT_PITCH_LIMIT, INIT_PITCH_LIMIT);
        prevErrYaw = 0.0F;
        prevErrPitch = 0.0F;
        active = true;
    }

    /**
     * 【优化⑦】推进一帧（机体轴偏移 + 方向精确合成）。
     *
     * <p>偏移量绕<b>机体上/右轴</b>定义：压坡/倒飞时鼠标「右」仍沿翼展方向扫动。
     * 输出增量由 {@code q·dir(新偏移) − q·dir(上一偏移)} 的世界 yaw/pitch 差给出
     * ——与跟随层（已把视线旋转到 {@code q·dir(applied)}）逐层精确合成，
     * 视角恒等于 {@code q·dir(当前偏移)}。
     *
     * @param bodyOrientation 机体姿态（机体→世界；须与跟随层本帧用的同一姿态）
     * @param dtSeconds       距上一帧的秒数
     * @param autoCenter      是否松手回中
     */
    public Result step(Quaternionf bodyOrientation, float dtSeconds, boolean autoCenter) {
        return step(bodyOrientation, dtSeconds, autoCenter, CENTER_TAU);
    }

    /**
     * 【优化⑦ / 自由视角键】推进一帧，回中时间常数由调用方指定。
     *
     * <p>按住自由视角键时传 {@code autoCenter=false}（完全不回中，可 360° 环视）；
     * 松开后由调用方在回座舱窗口内传 {@link #CENTER_TAU_FAST}；
     * 窗口结束后传 {@code false}，视线保持不动（第一人称无自动回正）。
     */
    public Result step(Quaternionf bodyOrientation, float dtSeconds, boolean autoCenter,
                       float centerTau) {
        result.dYaw = 0.0F;
        result.dPitch = 0.0F;
        if (!active) {
            return result;
        }
        advanceOffsets(dtSeconds, autoCenter, centerTau, -BODY_PITCH_LIMIT, BODY_PITCH_LIMIT);

        // 机体轴偏移 → 机体坐标方向：MC 偏航零方向是 +Z、机体前向是 −Z，
        // 恒差 180°（见类注释）；世界视角增量本身仍在 MC 角度空间直接作差。
        dirFromRot(pitch, yaw + 180.0F, dirNew);
        dirFromRot(appliedPitch, appliedYaw + 180.0F, dirPrev);
        bodyOrientation.transform(dirNew.x, dirNew.y, dirNew.z, dirNew);
        bodyOrientation.transform(dirPrev.x, dirPrev.y, dirPrev.z, dirPrev);

        // 极点保护：视线接近世界竖直时 yaw 反解病态（与 CameraFollowSolver 同一阈值）。
        // 头部偏移的微小动画会把水平分量绕竖直轴转，直接作差会得到几十度的假增量；
        // 此时保持 yaw 不动，只输出俯仰差。
        final float horizNew = (float) Math.sqrt(dirNew.x * dirNew.x + dirNew.z * dirNew.z);
        final float horizPrev = (float) Math.sqrt(dirPrev.x * dirPrev.x + dirPrev.z * dirPrev.z);
        if (horizNew >= CameraFollowSolver.POLE_HORIZONTAL_EPS
                && horizPrev >= CameraFollowSolver.POLE_HORIZONTAL_EPS) {
            result.dYaw = wrapDegrees(yawOf(dirNew) - yawOf(dirPrev));
        } else {
            result.dYaw = 0.0F;
        }
        result.dPitch = pitchOf(dirNew) - pitchOf(dirPrev);
        appliedYaw = yaw;
        appliedPitch = pitch;
        return result;
    }

    /**
     * 两条路径共享的「回中 + 包线 + 非对称平滑」推进（优化⑦抽公共段，行为不变）。
     *
     * <p>包线（{@code [minPitch, maxPitch]}）对目标与平滑值各钳一次——与旧实现的
     * 钳位顺序逐项一致，避免引入行为差异。
     */
    private void advanceOffsets(float dtSeconds, boolean autoCenter, float centerTau,
                                float minPitch, float maxPitch) {
        final float dt = (dtSeconds > 0.0F && Float.isFinite(dtSeconds))
                ? dtSeconds : FALLBACK_DT;

        if (autoCenter) {
            final float tau = Math.max(0.01F, centerTau);
            float kc = (float) (1.0D - Math.exp(-dt / tau));
            // wrap 后再衰减：±180° 边界上不会把 -179 当成 358° 回中
            targetYaw = wrapDegrees(targetYaw * (1.0F - kc));
            targetPitch -= targetPitch * kc;
        }
        targetPitch = clamp(targetPitch, minPitch, maxPitch);

        // 优化③：非对称时间常数。误差幅度在增大（持续输入/反向甩动）→ 跟手档；
        // 在收敛（松手滑向目标/自动回中）→ 柔停档。逐轴独立判定；
        // 误差趋零时两档都极小，档位抖动不可感知。
        final float errYaw = Math.abs(wrapDegrees(targetYaw - yaw));
        final float errPitch = Math.abs(targetPitch - pitch);
        final float tauYaw = errYaw > prevErrYaw ? LOOK_TAU_APPLY : LOOK_TAU_SETTLE;
        final float tauPitch = errPitch > prevErrPitch ? LOOK_TAU_APPLY : LOOK_TAU_SETTLE;
        prevErrYaw = errYaw;
        prevErrPitch = errPitch;

        float ksY = (float) (1.0D - Math.exp(-dt / tauYaw));
        float ksP = (float) (1.0D - Math.exp(-dt / tauPitch));
        yaw = wrapDegrees(yaw + wrapDegrees(targetYaw - yaw) * ksY);
        pitch += (targetPitch - pitch) * ksP;
        pitch = clamp(pitch, minPitch, maxPitch);
    }

    public boolean isActive() {
        return active;
    }

    /** 当前偏移（度），供诊断/测试。 */
    public float yawOffset() {
        return yaw;
    }

    public float pitchOffset() {
        return pitch;
    }

    public void reset() {
        active = false;
        targetYaw = 0.0F;
        targetPitch = 0.0F;
        yaw = 0.0F;
        pitch = 0.0F;
        appliedYaw = 0.0F;
        appliedPitch = 0.0F;
        prevErrYaw = Float.MAX_VALUE;
        prevErrPitch = Float.MAX_VALUE;
    }

    /**
     * 角度 wrap 到 {@code [-180, 180)}，与原版 {@code Mth.wrapDegrees} 语义一致。
     */
    public static float wrapDegrees(float degrees) {
        float f = degrees % 360.0F;
        if (f >= 180.0F) {
            f -= 360.0F;
        }
        if (f < -180.0F) {
            f += 360.0F;
        }
        return f;
    }

    // ---------------------------------------------------------------- 方向参数化（MC 约定）

    /**
     * MC 视线方向公式（度）：{@code (−cosP·sinY, −sinP, cosP·cosY)}，
     * pitch 正 = 低头、yaw 0 = +Z。与 {@code Vec3.directionFromRotation} 一致
     * （本类零 MC 依赖，故自带实现；约定由 {@code bodyFrameForwardMatchesMc} 用例自检）。
     */
    private static void dirFromRot(float pitchDeg, float yawDeg, Vector3f dest) {
        final float p = (float) Math.toRadians(pitchDeg);
        final float y = (float) Math.toRadians(yawDeg);
        final float cp = (float) Math.cos(p);
        dest.set(-cp * (float) Math.sin(y), -(float) Math.sin(p), cp * (float) Math.cos(y));
    }

    /** 由方向反解 MC 偏航角（度）。 */
    private static float yawOf(Vector3f dir) {
        return (float) Math.toDegrees(Math.atan2(-dir.x, dir.z));
    }

    /** 由方向反解 MC 俯仰角（度，正 = 低头）。 */
    private static float pitchOf(Vector3f dir) {
        return (float) -Math.toDegrees(Math.asin(clamp(dir.y, -1.0F, 1.0F)));
    }

    private static float clamp(float value, float min, float max) {
        return value < min ? min : (value > max ? max : value);
    }
}
