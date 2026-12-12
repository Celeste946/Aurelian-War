package chinese.steel.com.client.camera;

/**
 * 座舱横滚输出解算器：速率跟踪、参数化翻转免疫、毛刺限幅。零 Minecraft 依赖，dt 由调用方注入。
 *
 * 整幅画面绕视线轴旋转是晕动症的主要诱因。横滚只绕视线轴转世界，不改视线方向，所以可以平滑；
 * yaw/pitch 是瞄准基准（枪线、锁定、HUD 符号），必须零滞后。
 *
 * 速率前馈
 * 一阶滞后在 180°/s 滚转时让地平线恒定落后约 10.8°，进入与改出瞬间还会让世界相对座舱扭转，
 * 读作画面乱晃。改为速率前馈后稳态误差为零：
 *
 *   rateEst = wrap(target − prevTarget) / dt                 // 目标角速度，翻转免疫后
 *   rate   += (rateEst − rate) · (1 − e^(−dt/τv))            // τv = 2τ；目标静止时回落 0.7τ
 *   pred    = applied + rate · dt                            // 前馈预测
 *   applied = pred + wrap(target − pred) · (1 − e^(−dt/τ))   // 残差收缩
 *
 * 匀速滚转时 rate 收敛到滚转率，前馈独立携带全部运动，τ 只作用于滚转率的变化；急停时的角动量
 * 过冲被压到 ω·τ·τv/(τ+τv) 量级并快速回落，读作一次自然的惯性收势。
 *
 * 毛刺限幅
 * 输出变化率钳到 {@code rateLimitDegPerSec}。这是数值防护而非平滑手段：阈值 600°/s 高于任何
 * 真实滚转（物理上限约 180°/s）与快速转头带来的横滚扫掠，只拦未被翻转免疫覆盖的残余异常。
 *
 * wrap
 * 横滚角在 ±180° 环绕（桶滚必然穿越），所有差值经 ±180° wrap。dt 无效时退回
 * {@link #FALLBACK_DT}；dt 超过 {@link #MAX_PLAUSIBLE_DT} 时直接对齐目标并清零速率状态，
 * 不做大步长滑行。
 */
public final class RollOutputFilter {

    /** 时间步长不可用时的兜底值（秒）。 */
    public static final float FALLBACK_DT = 1.0F / 60.0F;
    /** 大于该间隔视为卡顿/暂停，直接对齐目标。 */
    public static final float MAX_PLAUSIBLE_DT = 0.5F;

    /**
     * 参数化翻转的单帧目标跳变阈值（度）。
     *
     * 物理滚转不可能单帧跨过它：本机三轴合成角速度上限 ≈288°/s，60fps 单帧仅 ~4.8°，2fps 极端卡顿下也只有 ~144°（此时画面本就成帧跳变，平移处理无碍）。而 yaw/pitch 参数化翻
     * 转（过顶）与 NaN 恢复的跳变恒 ≈180°，被明确拦截。
     */
    public static final float FLIP_STEP_DEG = 90.0F;

    /**
     * 速率前馈估计的钳制上限（度/秒）。
     *
     * 高于本机任何真实滚转（≈288°/s）+ 余量；只拦截噪声尖峰与异常目标，保证前馈通道永远喂不进非物理角速度。
     */
    public static final float RATE_EST_MAX_DEG_PER_SEC = 480.0F;

    /** 目标角速度低于该值（度/秒）视为「目标静止」，速率回落用快档（压停滚过冲）。 */
    private static final float RATE_STATIC_EPS = 1.0F;

    private float applied;
    /** 平滑后的目标角速度（度/秒），前馈通道的状态量。 */
    private float rate;
    /** 上一帧的原始目标（度），用于估计角速度与检测参数化翻转。 */
    private float prevTarget;
    private boolean timed;

    /**
     * 推进一帧，返回本帧应施加的横滚角（度，wrap 到 ±180）。
     * @param targetDeg 本帧目标横滚角（度）
     * @param lagTau 瞬态柔化时间常数（秒）；&le;1e-4 时直通（关闭跟踪/平滑）， 仅保留毛刺限幅与翻转免疫
     * @param rateLimitDegPerSec 输出级毛刺限幅（度/秒）
     * @param dtSeconds 距上一帧的秒数
     */
    public float update(float targetDeg, float lagTau, float rateLimitDegPerSec, float dtSeconds) {
        final float dt = (dtSeconds > 1.0E-6F && Float.isFinite(dtSeconds))
                ? dtSeconds : FALLBACK_DT;

        if (!timed) {
            // 首帧（或 reset 后）：直通对齐，速率状态从零开始。
            timed = true;
            applied = targetDeg;
            prevTarget = targetDeg;
            rate = 0.0F;
            return applied;
        }
        if (dt > MAX_PLAUSIBLE_DT) {
            // 暂停 / 长卡顿：直接对齐目标，清零速率，不做大步长滑行。
            applied = targetDeg;
            prevTarget = targetDeg;
            rate = 0.0F;
            return applied;
        }

        // ---- 参数化翻转免疫：单帧跳变 > FLIP_STEP_DEG 判为参数化翻转 ----
        // 状态整体平移同一角度，残差保持连续；地平线随翻转瞬时同步（零自旋）。
        // 速率状态不动：物理滚转（若有）在翻转处是连续的。
        final float flip = wrapDegrees(targetDeg - prevTarget);
        float prevRef = prevTarget;
        if (Math.abs(flip) > FLIP_STEP_DEG) {
            applied = wrapDegrees(applied + flip);
            prevRef = wrapDegrees(prevTarget + flip);
        }

        float candidate;
        if (lagTau > 1.0E-4F) {
            // ---- 速率前馈跟踪（零稳态滞后）----
            // 角速度估计基于「翻转免疫后的基准」，参数化翻转不贡献角速度。
            float rateEst = clamp(wrapDegrees(targetDeg - prevRef) / dt,
                    -RATE_EST_MAX_DEG_PER_SEC, RATE_EST_MAX_DEG_PER_SEC);
            // 目标静止时用更快的回落档（0.7·τv），把停滚后的角动量过冲压半。
            float tauRate = Math.abs(rateEst) < RATE_STATIC_EPS
                    ? lagTau * 0.7F : lagTau * 2.0F;
            float kr = (float) (1.0D - Math.exp(-dt / (double) tauRate));
            rate += (rateEst - rate) * kr;

            // 前馈预测 + 残差收缩（收缩是指数稳定的一阶环，无反馈振荡）。
            float predicted = wrapDegrees(applied + rate * dt);
            float kc = (float) (1.0D - Math.exp(-dt / (double) lagTau));
            candidate = wrapDegrees(predicted + wrapDegrees(targetDeg - predicted) * kc);
        } else {
            rate = 0.0F;
            candidate = targetDeg;
        }

        // ---- 毛刺限幅（输出级安全网）：单帧输出变化量封顶 ----
        float delta = wrapDegrees(candidate - applied);
        float maxStep = rateLimitDegPerSec * dt;
        if (Math.abs(delta) > maxStep) {
            candidate = wrapDegrees(applied + Math.signum(delta) * maxStep);
        }
        applied = candidate;
        prevTarget = targetDeg;
        return applied;
    }

    /** 是否已初始化（首帧直通对齐）。 */
    public boolean isInitialized() {
        return timed;
    }

    /** 当前施加值（度），供诊断/测试。 */
    public float applied() {
        return applied;
    }

    /** 当前速率前馈状态（度/秒），供诊断/测试。 */
    public float rate() {
        return rate;
    }

    /** 离开载具 / 切换视角模式时清空（下一帧直通对齐）。 */
    public void reset() {
        timed = false;
        applied = 0.0F;
        rate = 0.0F;
        prevTarget = 0.0F;
    }

    /** 角度 wrap 到 {@code [-180, 180)}，与原版 {@code Mth.wrapDegrees} 语义一致。 */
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

    private static float clamp(float value, float min, float max) {
        return value < min ? min : (value > max ? max : value);
    }
}
