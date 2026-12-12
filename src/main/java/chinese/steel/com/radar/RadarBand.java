package chinese.steel.com.radar;

import net.minecraft.util.Mth;

/**
 * <b>雷达频段</b>——决定同一部雷达对「低可探测目标」的探测增益。
 *
 * <h2>为什么低 RCS 目标对频段敏感</h2>
 * 隐身设计的手段（外形把能量偏转到少数窄瓣、吸波涂层把入射能量转成热）都建立在
 * 「散射体尺寸远大于波长」这一前提上。波长接近或大于机体特征尺寸时，散射进入
 * 瑞利/谐振区，外形整形失效、涂层厚度也不再是有效吸收体，RCS 会回升 1~2 个量级。
 * 米波（VHF，λ ≈ 1~3 m）对飞翼正是这个量级，所以它是公认的「反隐身」频段。
 *
 * <h2>代价（为什么不做成「平白 ×3」）</h2>
 * 米波天线在主瓣增益、角分辨率上都远不如厘米波：同一部设备切到米波，波束变宽、
 * 测角精度变差、对常规尺寸目标的探测距离反而缩短。若把 {@code antiStealth} 直接
 * 乘进所有目标的有效距离，米波会变成纯增益，厘米波再没有存在理由。
 *
 * <p>本实现拆成两项：
 * <pre>
 *   rangeScale      基础距离缩放（米波 0.6：常规目标吃亏）
 *   antiStealthGain 低 RCS 目标的额外增益（米波最高 3.0：只对隐身目标回本）
 *
 *   gain(rcs) = 1 + (antiStealth − 1) × clamp01((RCS_REF − rcs) / RCS_REF)
 * </pre>
 * 也就是 RCS ≥ 基准值的常规目标完全拿不到增益，RCS 越低压得越狠、增益越大 ——
 * 与「米波只对隐身目标有用」的物理事实一致，同时让两个频段互有胜负：
 * 厘米波压制常规目标，米波撕隐身，开弹舱的 B-2（RCS 回到 2.0）在米波下反而更显眼。
 */
public enum RadarBand {

    /** 厘米波：常规火控雷达，增益高、分辨率好，对隐身目标几乎无效。 */
    CENTIMETER("厘米波", 1.0F, 1.0F),

    /** 米波（VHF）：反隐身频段，探测距离对常规目标缩水，对低 RCS 目标大幅回升。 */
    METER("米波", 0.6F, 3.0F);

    private final String label;
    private final float rangeScale;
    private final float antiStealth;

    RadarBand(String label, float rangeScale, float antiStealth) {
        this.label = label;
        this.rangeScale = rangeScale;
        this.antiStealth = antiStealth;
    }

    /** 中文显示名（HUD / 提示用）。 */
    public String label() {
        return this.label;
    }

    /** 基础探测距离缩放（与目标无关的硬件差异）。 */
    public float rangeScale() {
        return this.rangeScale;
    }

    /** 理论最大反隐身增益（RCS → 0 时的上界）。 */
    public float antiStealth() {
        return this.antiStealth;
    }

    /**
     * 针对给定 RCS 的反隐身增益（1.0 = 无增益）。
     *
     * @param rcs 目标当前 RCS（相对 {@link RadarModel#RCS_REF}）
     */
    public float antiStealthGain(float rcs) {
        if (this.antiStealth <= 1.0F) {
            return 1.0F;
        }
        float lowObservable = Mth.clamp((RadarModel.RCS_REF - rcs) / RadarModel.RCS_REF, 0.0F, 1.0F);
        return 1.0F + (this.antiStealth - 1.0F) * lowObservable;
    }

    /** 网络同步用序号（保持顺序稳定，不要重排枚举）。 */
    public byte id() {
        return (byte) this.ordinal();
    }

    public static RadarBand byId(int id) {
        RadarBand[] values = values();
        return id >= 0 && id < values.length ? values[id] : CENTIMETER;
    }
}
