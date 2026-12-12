package chinese.steel.com.client.camera;

/**
 * 座舱横滚输出的「速率跟踪 + 参数化翻转免疫 + 毛刺限幅」解算器
 * （零 Minecraft 依赖，dt 注入）。
 *
 * <h2>为什么横滚可以做延迟跟随而 yaw/pitch 不行</h2>
 * 晕动症的最大诱因是<b>整幅画面绕视线轴旋转</b>（地平线翻滚）。把横滚分量对
 * 机体姿态做平滑，画面滚动会柔化；而 yaw/pitch 是瞄准基准（枪线/锁定/HUD
 * 符号），必须保持零滞后 —— 这是本相机链的铁律。横滚只绕视线轴旋转世界，
 * <b>不改视线方向本身</b>，因此平滑它不影响弹道与瞄准，是「延迟跟随」唯一
 * aim-safe 的分量。
 *
 * <h2>⭐ 2026-11-14 重构：一阶滞后 → 速率跟踪（修「乱晃」的两个根因）</h2>
 *
 * <h3>根因一：滚转滞后剪切（旧一阶滞后的缺陷）</h3>
 * yaw/pitch 跟随层零滞后，横滚层却是 τ=60ms 的一阶滞后——<b>稳态误差 = 滚转率 × τ</b>
 * （180°/s 滚转时地平线恒定落后 ~10.8°）。更糟的是滚转<b>进入/改出</b>瞬间：
 * 机身姿态（与随动的 yaw/pitch）立即变化、地平线却要在 ~3τ 内追上来，这段时间里
 * 「头」不是刚性固连在座舱上的——世界相对座舱发生<b>扭转剪切</b>，玩家感知为
 * 「压坡/横滚时画面乱晃」。
 *
 * <h3>修复：速率前馈跟踪（零稳态误差）</h3>
 * <pre>
 *   rateEst = wrap(target − prevTarget) / dt          // 目标角速度（翻转免疫后）
 *   rate   += (rateEst − rate) · (1 − e^(−dt/τv))      // τv = 2τ；目标静止时回落档 0.7τ
 *   pred    = applied + rate · dt                      // 前馈预测
 *   applied = pred + wrap(target − pred) · (1 − e^(−dt/τ))   // 残差收缩
 * </pre>
 * 匀速滚转时 rate 精确收敛到滚转率 ⇒ 前馈独立携带全部运动，<b>稳态滞后为 0</b>
 * （地平线与机体刚性固连，还原真实座舱）；τ 只作用于<b>滚转率变化</b>（进入/改出），
 * 把「急停」的角动量过冲压到 ω·τ·τv/(τ+τv) 量级并快速回落——读作一次自然的
 * 「惯性收势」而不是剪切。阶跃目标（合成测试用）依旧无过冲单调收敛。
 *
 * <h3>根因二：参数化翻转（筋斗过顶时地平线自旋 180°）</h3>
 * MC 相机是 yaw/pitch 参数化：视线穿过世界天顶/天底（筋斗/Immelmann/急跃升）的
 * 那一帧，yaw 反解结果瞬跳 180°，相机 up 基随之翻转——横滚解算目标在<b>单帧内
 * 跳约 180°</b>。旧实现把这个跳变当「真实滚转」送进滞后/限幅：以 600°/s 限速爬
 * 180° 要 0.3s，期间地平线<b>自旋近半圈</b>——这正是「筋斗过顶时画面乱晃」的根因。
 * （{@code CockpitRollSolver} 在视线掠过机体上/下轴时返回 NaN 跳帧、恢复瞬间的
 * 跳变同属此类。）
 *
 * <h3>修复：翻转免疫（状态平移）</h3>
 * 单帧目标变化超过 {@link #FLIP_STEP_DEG}（90°，物理滚转在 3fps 以上不可能达到：
 * 本机上限 ≈288°/s，60fps 单帧仅 ~4.8°）判定为<b>参数化翻转</b>而非物理运动：
 * 把内部状态（applied 与基准目标）整体平移同一角度，让<b>残差</b>保持连续，滤波器
 * 只看到翻转前后的小差值——地平线随翻转瞬时同步，零自旋。
 *
 * <h2>毛刺限幅（输出级安全网，保留）</h2>
 * 输出变化率钳到 {@code rateLimitDegPerSec}。这是<b>数值防护</b>而非平滑手段——
 * 阈值 600°/s 高于任何真实滚转（物理上限 ≈180°/s）与快速转头引起的横滚角扫掠，
 * 只拦截未被翻转免疫覆盖的残余异常（NaN 长缺口恢复等）。
 *
 * <h2>wrap 与去卡死</h2>
 * 横滚角在 ±180° 处环绕（桶滚时必然穿越），所有差值经 ±180° wrap。
 * dt 无效时退回 {@link #FALLBACK_DT}；dt &gt; {@link #MAX_PLAUSIBLE_DT}
 * （暂停/长卡顿/状态重启）直接对齐目标并清零速率状态，不做大步长滑行。
 */
public final class RollOutputFilter {

    /** 时间步长不可用时的兜底值（秒）。 */
    public static final float FALLBACK_DT = 1.0F / 60.0F;
    /** 大于该间隔视为卡顿/暂停，直接对齐目标。 */
    public static final float MAX_PLAUSIBLE_DT = 0.5F;

    /**
     * 参数化翻转的单帧目标跳变阈值（度）。
     *
     * <p>物理滚转不可能单帧跨过它：本机三轴合成角速度上限 ≈288°/s，60fps 单帧
     * 仅 ~4.8°，2fps 极端卡顿下也只有 ~144°（此时画面本就成帧跳变，平移处理无碍）。
     * 而 yaw/pitch 参数化翻转（过顶）与 NaN 恢复的跳变恒 ≈180°，被明确拦截。
     */
    public static final float FLIP_STEP_DEG = 90.0F;

    /**
     * 速率前馈估计的钳制上限（度/秒）。
     *
     * <p>高于本机任何真实滚转（≈288°/s）+ 余量；只拦截噪声尖峰与异常目标，
     * 保证前馈通道永远喂不进非物理角速度。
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
     *
     * @param targetDeg          本帧目标横滚角（度）
     * @param lagTau             瞬态柔化时间常数（秒）；&le;1e-4 时直通（关闭跟踪/平滑），
     *                           仅保留毛刺限幅与翻转免疫
     * @param rateLimitDegPerSec 输出级毛刺限幅（度/秒）
     * @param dtSeconds          距上一帧的秒数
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
            // 暂停 / 长卡顿：直接对齐目标，清零速率——不做大步长滑行。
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
