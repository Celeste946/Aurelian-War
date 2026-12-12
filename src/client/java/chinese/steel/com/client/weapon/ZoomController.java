package chinese.steel.com.client.weapon;

/**
 * <b>机炮模式右键缩放</b>的 FOV 倍率解算器（零 Minecraft 依赖，dt 外部注入）。
 *
 * <h2>为什么独立成类</h2>
 * 与 {@code FreeLookSolver} 同一动机：缩放曲线是「手感」问题，必须能在
 * 不启动客户端的情况下逐帧复算（{@code tools/ZoomControllerTest}），
 * 否则只能在实机里反复试「按下去是不是够快」。
 *
 * <h2>曲线</h2>
 * <ul>
 *   <li><b>倍率</b>：{@link #ZOOM_FACTOR}=0.45 —— FOV 缩到 45%，等效 2.2× 放大。
 *       机炮打 200-400 格目标时这个倍率能看清弹着点，又不至于完全丢失周边视野；</li>
 *   <li><b>非对称时间常数</b>：按下 {@link #TAU_IN}=0.045 s（1~2 帧内到位，
 *       对准按键即刻生效）、松开 {@link #TAU_OUT}=0.075 s（略缓，避免松手瞬间
 *       视野猛地弹开）。两者都远快于座舱视角平滑（0.04~0.09 s），
 *       符合用户要求的「响应快」；</li>
 *   <li><b>帧率无关</b>：{@code k = 1 - e^(-dt/τ)}，30/144 fps 同一时间后倍率一致。</li>
 * </ul>
 *
 * <p>消费方：{@code GameRendererMixin.getFov}（乘到原版 FOV 上）与
 * {@code HudGfx.project}（HUD 符号投影必须用同一个有效 FOV，否则缩放时准星错位）。
 */
public final class ZoomController {

    /** 缩放后的 FOV 倍率（0.45 = 2.2× 放大）。 */
    public static final float ZOOM_FACTOR = 0.45F;
    /** 按下时间常数（秒）：快。 */
    public static final float TAU_IN = 0.045F;
    /** 松开时间常数（秒）：略缓。 */
    public static final float TAU_OUT = 0.075F;
    /** dt 不可用时的兜底步长。 */
    public static final float FALLBACK_DT = 1.0F / 60.0F;

    /** 当前倍率（1.0 = 不缩放；{@link #ZOOM_FACTOR} = 全缩放）。 */
    private static float factor = 1.0F;
    /** 目标：是否处于缩放态。 */
    private static boolean zooming;

    private ZoomController() {
    }

    /** 右键状态（按住 = true）。每帧可重复调用。 */
    public static void setZooming(boolean value) {
        zooming = value;
    }

    public static boolean isZooming() {
        return zooming;
    }

    /** 当前 FOV 倍率（1.0 = 无缩放）。 */
    public static float factor() {
        return factor;
    }

    /** 推进一帧。{@code dtSeconds} 由调用方按渲染帧提供。 */
    public static void update(float dtSeconds) {
        final float dt = (dtSeconds > 0.0F && Float.isFinite(dtSeconds))
                ? dtSeconds : FALLBACK_DT;
        final float target = zooming ? ZOOM_FACTOR : 1.0F;
        final float tau = zooming ? TAU_IN : TAU_OUT;
        final float k = (float) (1.0D - Math.exp(-dt / tau));
        factor += (target - factor) * k;
        // 收敛后吸附，避免无限逼近带来的浮点尾数（panel/测试都看这个值）
        if (Math.abs(target - factor) < 1.0E-4F) {
            factor = target;
        }
    }

    /** 下机 / 退出第一人称时复位。 */
    public static void reset() {
        zooming = false;
        factor = 1.0F;
    }
}
