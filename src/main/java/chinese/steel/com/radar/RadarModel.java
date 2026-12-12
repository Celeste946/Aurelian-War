package chinese.steel.com.radar;

import chinese.steel.com.entity.RadarSignature;
import chinese.steel.com.entity.RcsProfile;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * <b>探测物理</b>——雷达方程在游戏里的最小闭环。
 *
 * <p>整个模组只有这一处把「机体数据」换算成「能不能被发现」。扫描循环
 * （{@link RadarService}）只负责遍历与发包，机型实体只负责提供数据，
 * 任何数值调参、平衡验算都发生在这个类里，改一处即可全局生效。
 *
 * <h2>距离律：为什么是四次方根</h2>
 * 雷达方程
 * <pre>
 *   R_max = [ P·G²·λ²·σ / ((4π)³·S_min) ] ^ (1/4)   ∝  σ^(1/4)
 * </pre>
 * 探测距离与 RCS 是<b>四次方根</b>关系，不是平方根。旧实现用 √(σ)，等价于把
 * 隐身收益夸张了一倍：RCS 压到 1% 时，√ 给出「距离压缩到 10%」，四次方根给出
 * 「压缩到 31.6%」。前者让隐身机近乎凭空消失，后者才是「雷达仍然看得见，只是要
 * 飞到更近」——也正是 {@link chinese.steel.com.entity.StealthState} 文档里写的
 * 「缩短探测距离而不是消失」。
 *
 * <p>归一化点刻意放在 {@code σ = RCS_REF = 1.0}：两种指数在该点都等于 1，
 * 因此换律不会改变「常规目标」的探测距离，只改变隐身目标这一侧的斜率。
 * 这也是能无痛替换旧公式的原因。
 *
 * <h2>合成顺序</h2>
 * <pre>
 *   有效 RCS = 方向基础值(方位插值) × 主动隐身 × 弹舱暴露 × 速度
 *   有效距离 = 雷达基础距离 × 频段缩放 × 频段反隐身增益 × (有效RCS/RCS_REF)^(1/4) × 电磁静默
 * </pre>
 * 方位项在<b>机体数据</b>里（{@link RcsProfile}），因为它依赖观察者方位；
 * 其余三项是机体自身状态，与观察者无关，所以放在实例侧。
 */
public final class RadarModel {

    /** 标准 RCS（相对值 1.0）：常规轰炸机量级，也是距离律的归一化点。 */
    public static final float RCS_REF = 1.0F;

    /** 距离律指数：1/4（雷达方程）。 */
    public static final double RCS_EXPONENT = 0.25D;

    /**
     * RCS 下限：防止开方出现 0，也代表「不可能绝对无反射」。
     *
     * <p>取 1e-7 而不是 1e-5：VLO 目标（主动隐身开启的 J-20 迎头 σ ≈ 1.25e-5）
     * 与下限只差一个量级，若下限设得太高会把隐身效果直接截断 —— 这类截断在数值上
     * 不报错，在游戏里表现为「不管怎么调系数，探测距离都不再缩短」。
     */
    public static final float MIN_RCS = 1.0E-7F;

    /** 稳定度过渡带：距离/有效距离 > (1 − 此值) 即进入闪烁区。 */
    public static final double STABILITY_BAND = 0.30D;

    // ---------------------------------------------------------------- RCS 合成

    /**
     * 目标在给定照射方位下的有效 RCS。
     *
     * @param target    被照射目标
     * @param aspectDeg 照射方位角（度，0 = 迎头、180 = 尾追），见 {@link #aspectDeg}
     */
    public static float rcs(RadarSignature target, float aspectDeg) {
        float stateFactor = target.stealthRcsFactor() * target.bayRcsFactor();
        float directional = target.rcsProfile().scaled(stateFactor).atAngle(aspectDeg);
        return Math.max(directional * target.speedRcsFactor(), MIN_RCS);
    }

    /**
     * 有效探测距离（格）。
     *
     * @param baseRange     雷达基础距离（格，σ = 1.0 的目标在迎头方向的标称值）
     * @param band          雷达频段
     * @param rcs           目标有效 RCS（{@link #rcs} 的结果）
     * @param emSilence     目标电磁静默对本频段的系数（1.0 = 无影响）
     */
    public static double effectiveRange(double baseRange, RadarBand band, float rcs, float emSilence) {
        double sigma = Math.max(rcs, MIN_RCS);
        double hardware = band.rangeScale() * band.antiStealthGain((float) sigma);
        return baseRange * hardware * Math.pow(sigma / RCS_REF, RCS_EXPONENT) * emSilence;
    }

    /** 目标 → 雷达 的单位向量与机头方向的夹角（度，0 = 迎头照射）。 */
    public static float aspectDeg(Vec3 nose, Vec3 toRadar) {
        double len = toRadar.length();
        if (len < 1.0E-6D) {
            return 0.0F;
        }
        double dot = nose.normalize().dot(toRadar.scale(1.0D / len));
        return (float) Math.toDegrees(Math.acos(Mth.clamp(dot, -1.0D, 1.0D)));
    }

    /**
     * 稳定度 0..100：距离越接近有效探测距离，回波越断续。
     *
     * <p>HUD 用它决定闪烁频率；100 = 稳定跟踪，0 = 已经掉出探测范围。
     */
    public static int stability(double dist, double effective) {
        if (effective <= 0.0D) {
            return 0;
        }
        double ratio = dist / effective;
        double v = (1.0D - ratio) / STABILITY_BAND;
        return (int) Math.round(Mth.clamp(v, 0.0D, 1.0D) * 100.0D);
    }

    // ---------------------------------------------------------------- 红外

    /**
     * 红外截获系数：把目标红外特征换算成「红外导引头还能在多远处锁上」。
     *
     * <p>两项相乘：
     * <ul>
     *   <li><b>强度项 √(irSignature)</b>：红外辐射按平方反比衰减，探测器灵敏度不变时
     *       可截获距离 ∝ √(辐射强度)。B-2 的 0.15 对应约 39% 的锁定距离。</li>
     *   <li><b>几何项</b>：尾喷口上置 + S 型进气道埋设，从下方几乎看不到热源；
     *       从上方看则与常规机无异。见 {@link #irAltitudeFactor}。</li>
     * </ul>
     *
     * <p>几何项<b>只对低红外目标生效</b>：用 {@code lowObservable} 做权重插值，
     * 常规目标（ir ≥ 1.0）几何系数恒为 1，不会被这次改动连带削弱。这条约束是必须的——
     * 否则所有对下方目标的锁定距离都会莫名缩水，属于回归。
     *
     * @param irSignature 目标红外特征（1.0 = 常规战斗机油门状态）
     * @param seekerY     导引头 / 传感器高度
     * @param targetY     目标高度
     */
    public static float irAcquisitionFactor(float irSignature, double seekerY, double targetY) {
        float ir = Mth.clamp(irSignature, 0.0F, 4.0F);
        float intensity = (float) Math.sqrt(ir);
        float lowObservable = Mth.clamp((1.0F - ir) / 0.85F, 0.0F, 1.0F);
        float geometry = Mth.lerp(lowObservable, 1.0F, irAltitudeFactor(seekerY - targetY));
        return intensity * geometry;
    }

    /**
     * 高度修正系数：传感器在目标上方 1.0 / 同高 0.6 / 下方 0.2。
     *
     * @param dy 传感器高度 − 目标高度（格，正 = 传感器在上方）
     */
    public static float irAltitudeFactor(double dy) {
        double band = 32.0D;
        double d = Mth.clamp(dy, -band, band);
        if (d >= 0.0D) {
            return Mth.lerp((float) (d / band), 0.6F, 1.0F);
        }
        return Mth.lerp((float) ((band + d) / band), 0.2F, 0.6F);
    }

    private RadarModel() {
    }
}
