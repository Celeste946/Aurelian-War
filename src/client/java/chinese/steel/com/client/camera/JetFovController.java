package chinese.steel.com.client.camera;

/**
 * <b>J-20 速度感应 FOV + 过载视觉</b>的解算器（零 Minecraft 依赖、dt 外部注入）。
 *
 * <h2>FOV 曲线（以原版 70° 为基准）</h2>
 * <pre>
 *   低速（≤0.55 格/t）          70 − 5  = 65°   降落/悬停更聚焦
 *   巡航（≈1.55 格/t）          70       = 70°
 *   军推极速（≈2.85 格/t）      70 + 8  = 78°
 *   加力极速                    70 + 16 = 86°   （用户要求 85~90）
 * </pre>
 * 用 {@code smoothstep} 在区间内平滑过渡，不做分段跳变；最终偏移再乘
 * {@code baseFov / 70}，玩家把基础 FOV 调到 90 时保持相同比例。
 *
 * <h2>过载（G）效果</h2>
 * <ul>
 *   <li><b>FOV 压缩</b>：{@code gLoad} 从 {@value #G_ON} 到 {@value #G_FULL} 时，
 *       FOV 额外收 {@value #G_COMPRESS}°（模拟视野收窄 / 灰视前兆）；</li>
 *   <li><b>镜头下沉</b>：{@link #gExcess()} 0→1，调用方乘 {@value #G_DROP} 格沿相机
 *       下方平移；</li>
 *   <li><b>暗角</b>：同一 {@code gExcess} 作为屏幕边缘暗角强度。</li>
 * </ul>
 *
 * <h2>平滑</h2>
 * FOV 与 G 各走一阶惯性（τ={@link #FOV_TAU} / {@link #G_TAU}），加力开关、拉杆瞬间
 * 都不会让画面跳变；帧率无关。
 */
public final class JetFovController {

    /**
     * 运行时共享实例（渲染线程独占）。
     *
     * <p>FOV、镜头下沉、暗角三处消费者（{@code GameRendererMixin.getFov}、
     * {@code CameraMixin} TAIL、{@code J20GForceFx}）必须读同一份平滑状态，
     * 否则会出现「FOV 已经压缩、镜头还没下沉」的割裂。测试用 {@code new} 独立实例。
     */
    public static final JetFovController SHARED = new JetFovController();

    /** 低速 FOV 偏移（度）。 */
    public static final float LOW_SPEED_OFFSET = -5.0F;
    /** 军推极速的 FOV 偏移（度）。 */
    public static final float MILITARY_OFFSET = 8.0F;
    /** 加力极速的 FOV 偏移（度）。 */
    public static final float AFTERBURNER_OFFSET = 16.0F;
    /** 大过载时的 FOV 压缩量（度，负值）。 */
    public static final float G_FOV_COMPRESS = 4.0F;

    /** FOV 平滑时间常数（秒）。 */
    public static final float FOV_TAU = 0.22F;
    /** 过载平滑时间常数（秒）。 */
    public static final float G_TAU = 0.30F;

    // ---- 机动 FOV 微动（视野微动）----

    /**
     * 机动 FOV 泵满值（度）：视角角速度达到参考值时 FOV 额外张开 2.5°。
     * 极低幅度 + 独立快速平滑，只提供「机动中视野轻微扩张」的速度暗示；
     * 幅度刻意压在可感知阈值附近，过大会反向加剧晕动。
     */
    public static final float MANEUVER_FOV_OFFSET = 2.5F;
    /** 视角角速度参考值（度/秒）：达到即满泵。盘旋 ~200°/s 远超此值。 */
    public static final float MANEUVER_REF_RATE = 90.0F;
    /** 微动平滑时间常数（秒）：比 FOV 主分量快，跟机动不跟稳态。 */
    public static final float MANEUVER_TAU = 0.15F;

    /** 过载开始产生视觉效果的阈值（≈平飞 1G 之上）。 */
    public static final float G_ON = 2.5F;
    /** 过载视觉效果满值（约 6.5G）。 */
    public static final float G_FULL = 6.5F;
    /** 满过载时的镜头下沉量（格）。 */
    public static final float G_DROP = 0.18F;
    /** 满过载时的暗角最大不透明度（0..1）。 */
    public static final float G_VIGNETTE = 0.38F;

    /** FOV 偏移的钳制范围（度）：防止异常速度把视野拉爆。 */
    public static final float MIN_OFFSET = -9.0F;
    public static final float MAX_OFFSET = 22.0F;
    /** 最终 FOV 的绝对钳制（度）。 */
    public static final float MIN_FOV = 30.0F;
    public static final float MAX_FOV = 120.0F;
    /** 偏移量按该基准 FOV 等比缩放。 */
    public static final float REFERENCE_FOV = 70.0F;
    /** dt 不可用时的兜底步长。 */
    public static final float FALLBACK_DT = 1.0F / 60.0F;

    private float fovOffset;
    private float gLoad = 1.0F;
    /** 机动微动分量（已平滑，度）。 */
    private float maneuverOffset;

    /**
     * 推进一帧（无机动微动的兼容入口）。
     *
     * @param dtSeconds    距上一帧的秒数
     * @param speed        合速度（格/tick）
     * @param afterburner  是否加力
     * @param rawLoadFactor 原始纵向过载（1 ≈ 平飞）
     */
    public void update(float dtSeconds, float speed, boolean afterburner, float rawLoadFactor) {
        update(dtSeconds, speed, afterburner, rawLoadFactor, 0.0F);
    }

    /**
     * 推进一帧（含机动 FOV 微动）。
     *
     * @param turnRateDegPerSec 视角角速度（度/秒，|Δyaw|+|Δpitch| 的帧率无关合成；
     *                          ≤0 表示本帧不可用，微动自然衰减）
     */
    public void update(float dtSeconds, float speed, boolean afterburner, float rawLoadFactor,
                       float turnRateDegPerSec) {
        final float dt = (dtSeconds > 0.0F && Float.isFinite(dtSeconds))
                ? dtSeconds : FALLBACK_DT;

        float gk = (float) (1.0D - Math.exp(-dt / G_TAU));
        float gTarget = clamp(rawLoadFactor, 0.0F, 12.0F);
        gLoad += (gTarget - gLoad) * gk;

        // 低速：0.55 以下 −5°，到 1.55 回到 0
        float low = lerp(LOW_SPEED_OFFSET, 0.0F, smoothstep(0.55F, 1.55F, speed));
        // 高速：1.60 起爬升，2.85 满值；加力时目标更高
        float high = smoothstep(1.60F, 2.85F, speed)
                * (afterburner ? AFTERBURNER_OFFSET : MILITARY_OFFSET);
        // 过载压缩
        float compress = -G_FOV_COMPRESS * gExcess();

        // ---- 机动微动：角速度 → 0..2.5°，独立 τ 快速跟随 ----
        float maneuverTarget = smoothstep(0.0F, MANEUVER_REF_RATE,
                Math.abs(turnRateDegPerSec)) * MANEUVER_FOV_OFFSET;
        float mk = (float) (1.0D - Math.exp(-dt / MANEUVER_TAU));
        maneuverOffset += (maneuverTarget - maneuverOffset) * mk;

        float target = clamp(low + high + compress + maneuverOffset, MIN_OFFSET, MAX_OFFSET);
        float fk = (float) (1.0D - Math.exp(-dt / FOV_TAU));
        fovOffset += (target - fovOffset) * fk;
    }

    /**
     * 把偏移应用到原版 FOV 上（等比缩放，保证非 70 基础 FOV 时比例一致）。
     *
     * @param baseFov 原版 {@code GameRenderer.getFov} 的返回值
     * @return 施加后的 FOV（钳制在 30~120）
     */
    public double apply(double baseFov) {
        double fov = baseFov + fovOffset * (baseFov / REFERENCE_FOV);
        return clamp(fov, MIN_FOV, MAX_FOV);
    }

    /** 当前 FOV 偏移（度），供诊断/测试。 */
    public float fovOffset() {
        return fovOffset;
    }

    /** 平滑后的过载值。 */
    public float gLoad() {
        return gLoad;
    }

    /** 机动 FOV 微动分量（度），供诊断/测试。 */
    public float maneuverOffset() {
        return maneuverOffset;
    }

    /** 过载效果强度 0..1（2.5G 开始、6.5G 满值）。 */
    public float gExcess() {
        return smoothstep(G_ON, G_FULL, gLoad);
    }

    public void reset() {
        fovOffset = 0.0F;
        gLoad = 1.0F;
        maneuverOffset = 0.0F;
    }

    /** 标准 smoothstep，区间外钳到 0/1。 */
    public static float smoothstep(float edge0, float edge1, float x) {
        if (edge1 <= edge0) {
            return x >= edge1 ? 1.0F : 0.0F;
        }
        float t = clamp((x - edge0) / (edge1 - edge0), 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float clamp(float value, float min, float max) {
        return value < min ? min : (value > max ? max : value);
    }

    private static double clamp(double value, double min, double max) {
        return value < min ? min : (value > max ? max : value);
    }
}
