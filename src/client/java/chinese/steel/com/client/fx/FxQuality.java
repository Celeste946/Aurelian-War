package chinese.steel.com.client.fx;

import net.minecraft.util.Mth;

/**
 * 特效质量档 + 距离 LOD 中枢（对齐卓越前线 SuperbWarfare 的「粒子限流 + 特效可配置」做法）。
 *
 * 两条正交的省开销手段
 * - <b>距离 LOD（自动，默认生效）</b>：按「相机到特效源」的距离分级降载——布点间距放大（远处烟团密度线性下降）、
 *   光晕/尾焰超过阈值直接不画（远处的 0.6 格光晕在屏幕上已小于 1 像素，画出来只是闪烁噪点）。
 *   <b>近处一帧不动</b>：{@code LOD_START} 以内的间距倍率恒为 1.0，近战画质与全量档完全一致；
 * - <b>质量档（手动兜底）</b>：{@link Quality} 三档把 LOD 曲线整体拉近、预算上限整体调低，
 *   低端机的退路。与 {@code AircraftCameraConfig} 同款「纯内存常量持有者」模式：不引配置系统，
 *   {@link #setQuality} 留给未来 GUI / 配置文件零改动接入。
 *
 * 消费方（改动时保持口径一致）
 * - {@link AamTrailFx}：空空导弹尾烟（布点间距 / 每弹烟团上限 / 孤儿池上限 / 喷口光晕剔除）；
 * - {@link J20FlameFx}：加力尾焰的整体剔除距离（HIGH 档 = 旧 {@code MAX_DIST 288}，行为不变）。
 *
 * ⛔ 不做的事：不按档砍烟团寿命（寿命决定「弹过后烟带悬挂多久」的观感，降密度已足够省；
 * 不动着色器参数（光影兼容路径见 {@code IcbmShaderCompat}，改色会与光影分档互相纠缠）。
 */
public final class FxQuality {

    /** 质量档。 */
    public enum Quality {
        /** 全量：LOD 曲线最宽松，近处与降载前一帧不差。 */
        HIGH,
        /** 中档：LOD 起点拉近一半，光晕/尾焰预算减半。 */
        MEDIUM,
        /** 低档：近 LOD + 小预算，低端机兜底。 */
        LOW
    }

    // 各表按 Quality.ordinal() 索引。
    /** 布点间距开始放大的距离（格）；以内间距倍率恒为 1（近战画质不动）。 */
    private static final double[] LOD_START = {128.0D, 96.0D, 64.0D};
    /** 布点间距放大到上限的距离（格）。 */
    private static final double[] LOD_END = {256.0D, 192.0D, 128.0D};
    /** 间距放大上限（倍）：3 倍间距 = 远处烟团密度降到 1/3，烟带仍连续（间距远小于烟团直径）。 */
    private static final double SPACING_MAX = 3.0D;
    /** 喷口光晕最大可见距离（格）。 */
    private static final double[] GLOW_DIST = {256.0D, 128.0D, 64.0D};
    /** 加力尾焰整体剔除距离（格）。HIGH = 288，即旧 J20FlameFx.MAX_DIST，行为不变。 */
    private static final double[] FLAME_DIST = {288.0D, 192.0D, 128.0D};
    /** 每弹烟团上限 / 孤儿烟团池上限的比例。 */
    private static final float[] PUFF_CAP = {1.0F, 0.60F, 0.35F};

    private static Quality quality = Quality.HIGH;

    private FxQuality() {
    }

    /** 当前质量档。 */
    public static Quality quality() {
        return quality;
    }

    /** 切换质量档（未来 GUI / 配置文件的写入口，立即生效）。 */
    public static void setQuality(Quality value) {
        quality = value == null ? Quality.HIGH : value;
    }

    /**
     * 布点间距的放大倍率（1.0 ~ {@value #SPACING_MAX}）。
     * @param distSqr 相机到特效源的距离平方（消费方都已有这个量，避免重复开方）
     */
    public static double spacingScale(double distSqr) {
        int q = quality.ordinal();
        double start = LOD_START[q];
        if (distSqr <= start * start) {
            return 1.0D;
        }
        double end = LOD_END[q];
        double k = Mth.clamp((Math.sqrt(distSqr) - start) / (end - start), 0.0D, 1.0D);
        return 1.0D + (SPACING_MAX - 1.0D) * k;
    }

    /** 光晕是否还画（距离平方比较）。 */
    public static boolean glowVisible(double distSqr) {
        double d = GLOW_DIST[quality.ordinal()];
        return distSqr <= d * d;
    }

    /** 加力尾焰剔除距离的平方（距离平方比较用）。 */
    public static double flameDistSqr() {
        double d = FLAME_DIST[quality.ordinal()];
        return d * d;
    }

    /** 每弹烟团 / 孤儿烟团池上限的比例。 */
    public static float puffCap() {
        return PUFF_CAP[quality.ordinal()];
    }
}
