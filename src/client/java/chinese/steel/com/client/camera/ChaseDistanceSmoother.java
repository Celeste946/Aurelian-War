package chinese.steel.com.client.camera;

/**
 * 第三人称机位「防穿墙允许距离」的帧率无关平滑器。
 * （1:1 复刻自主包 chinese-steel 的 {@code ChaseDistanceSmoother}。）
 *
 * <p><b>零 Minecraft 依赖</b>（不 import {@code net.minecraft.*}），时间步长由调用方注入，
 * 因此行为可用 {@code tools/run-camera-tests.sh} 直接验证。
 *
 * <h2>⭐ 修复的缺陷：命中/未命中两条路径不对称</h2>
 * 只在射线<b>命中</b>时做平滑、<b>未命中</b>时直接返回「完整距离」且不更新平滑状态，会出现：
 * <pre>
 *   命中 3 格  → 相机在 3 格
 *   未命中     → 相机**瞬间**跳到 12 格（未平滑）
 *   又命中 3 格 → 相机**瞬间**跳回 3 格
 * </pre>
 * 即整机位在 3 ↔ 12 格之间逐帧弹跳 —— 这正是第三人称「有时转向时抖动」的成因。
 * 现在无论命中与否都统一走同一条平滑路径。
 *
 * <h2>非对称时间常数</h2>
 * <ul>
 *   <li><b>收紧</b>（墙面变近）：{@value #TIGHTEN_TAU} s —— 快，减少相机停在墙内的帧数；</li>
 *   <li><b>放开</b>（墙面变远，含射线未命中）：{@value #EXPAND_TAU} s —— 慢，
 *       避免"掠过墙角"时机位来回伸缩。</li>
 * </ul>
 *
 * <p>⛔ <b>为什么不要「残差超阈值就立即拉回」</b>：那是一个<b>无滞回的硬阈值</b>。
 * 贴地做持续大坡度转向时，机位随横滚横扫过地形，射线允许距离会在数格之间来回摆，
 * 一旦单帧残差越过阈值就<b>瞬跳一次</b>——反复跨越阈值就成了"转向到某个角度后屏幕
 * 频繁抖动"。故全部改为指数收敛，不做任何瞬时跳变。
 *
 * <p>取舍：收紧方向因此保留约 2~3 帧的浅穿透可能。<b>平滑优先于几帧浅穿透</b> ——
 * 持续抖动比一两帧看到方块内部更影响体验（这是有意的取舍，勿再改回硬阈值）。
 */
public final class ChaseDistanceSmoother {

    /** 收紧时间常数（秒）：墙面变近时快速跟进。 */
    public static final double TIGHTEN_TAU = 0.05D;
    /** 放开时间常数（秒）：墙面变远时缓慢推远，防抖。 */
    public static final double EXPAND_TAU = 0.18D;
    /** 时间步长不可用时的兜底值（秒）。 */
    public static final double FALLBACK_DT = 1.0D / 60.0D;
    /** 大于该间隔视为卡顿/暂停，退回兜底步长。 */
    public static final double MAX_PLAUSIBLE_DT = 0.5D;

    /** 平滑后的距离；&lt;0 表示尚未初始化。 */
    private double value = -1.0D;
    /** 平滑值所属的载具 id，换机时重置。 */
    private int ownerId = Integer.MIN_VALUE;

    /**
     * 推进一帧。
     *
     * @param target    本帧射线给出的允许距离（未命中时应传入「完整距离」）
     * @param ownerId   载具实体 id（换机时自动重置，避免继承上一架的机位距离）
     * @param dtSeconds 距上一帧的秒数
     * @return 平滑后的允许距离
     */
    public double update(double target, int ownerId, double dtSeconds) {
        final double dt = (Double.isFinite(dtSeconds) && dtSeconds > 0.0D
                && dtSeconds <= MAX_PLAUSIBLE_DT) ? dtSeconds : FALLBACK_DT;

        if (value < 0.0D || this.ownerId != ownerId) {
            value = target;
            this.ownerId = ownerId;
            return value;
        }

        final double residual = value - target;
        final double tau = residual > 0.0D ? TIGHTEN_TAU : EXPAND_TAU;
        final double k = 1.0D - Math.exp(-dt / tau);
        value += (target - value) * k;
        return value;
    }

    /** 当前平滑值（未初始化时为负）。 */
    public double value() {
        return value;
    }

    public boolean isInitialized() {
        return value >= 0.0D;
    }

    /** 复位（换世界 / 退出载具时调用）。 */
    public void reset() {
        value = -1.0D;
        ownerId = Integer.MIN_VALUE;
    }
}
