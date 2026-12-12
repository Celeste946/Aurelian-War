package chinese.steel.com.entity;

import net.minecraft.util.Mth;

/**
 * <b>方向性雷达散射截面（RCS）</b>—— 一个机型在「完好状态」下的全向反射特征。
 *
 * <h2>为什么必须是「三向数值」而不是「标量 × 全局姿态曲线」</h2>
 * 旧实现用一条所有机型共用的姿态曲线（正面 ×0.5 / 侧面 ×2.0 / 尾部 ×1.5）乘标量基础值，
 * 隐含假设「侧向永远是最强反射」。这条假设对战斗机成立，对 B-2 是错的：
 * 飞翼没有垂尾，平行边缘设计把能量导向少数几个窄瓣，实测后向（≈1.0）反而比侧向
 * （≈0.45）更亮 2 倍以上；而且前向与侧向的比值达到 9:1，远大于战斗机的 4:1。
 * 用同一条曲线表达这两种机体，只能靠调标量凑数，侧向和后向必然有一个是错的。
 *
 * <p>所以把方向性上移到<b>机型数据</b>：每个机型直接声明前 / 侧 / 后三个绝对 RCS
 * （相对 {@link chinese.steel.com.radar.RadarModel#RCS_REF} 的倍数），
 * 姿态依赖由 {@link #atAngle(float)} 做分段插值。雷达扫描时只问一句
 * 「从我这个方位看，这架飞机多大」。
 *
 * <h2>角度约定</h2>
 * <pre>
 *   0°   雷达在目标正前方（迎头照射）
 *   30°  前向扇区边界 —— 维持前向值不衰减（飞翼的前向窄瓣 + 进气口遮蔽）
 *   90°  正侧向
 *   180° 正后方（尾追照射）
 * </pre>
 * 分段线性而不是余弦插值：现实中 RCS 随方位是非单调的尖峰结构，平滑曲线会伪造出
 * 「侧后方比正侧方更亮」之类的中间态；线性段至少保证单调、可预测、可解释。
 *
 * @param front 前向 RCS（相对基准值 1.0 的倍数）
 * @param side  侧向 RCS
 * @param rear  后向 RCS
 */
public record RcsProfile(float front, float side, float rear) {

    /** 前向扇区半角（度）：此范围内不衰减。 */
    public static final float FRONT_ZONE_DEG = 30.0F;
    /** 侧向峰值方位（度）。 */
    public static final float SIDE_ZONE_DEG = 90.0F;

    /** 常规目标：全向等强（非隐身机体、直升机旋翼正面）。 */
    public static final RcsProfile CONVENTIONAL = new RcsProfile(1.0F, 1.0F, 1.0F);

    /**
     * 均匀反射体：给定单一 RCS，三向相同。
     *
     * <p>留给「没有方向性数据的机型」（AH-64 的旋翼、临时目标）用，避免它们被迫编造
     * 三个数。有实测/设定数据时应当直接用构造器写三向值。
     */
    public static RcsProfile uniform(float rcs) {
        float v = Math.max(rcs, 1.0E-5F);
        return new RcsProfile(v, v, v);
    }

    /**
     * 给定照射方位角（度，0 = 迎头、180 = 尾追）返回 RCS。
     *
     * @param aspectDeg 已取绝对值的方位角，超出 [0,180] 会被钳制
     */
    public float atAngle(float aspectDeg) {
        float a = Mth.clamp(Math.abs(aspectDeg), 0.0F, 180.0F);
        if (a <= FRONT_ZONE_DEG) {
            return this.front;
        }
        if (a <= SIDE_ZONE_DEG) {
            return Mth.lerp((a - FRONT_ZONE_DEG) / (SIDE_ZONE_DEG - FRONT_ZONE_DEG),
                    this.front, this.side);
        }
        return Mth.lerp((a - SIDE_ZONE_DEG) / (180.0F - SIDE_ZONE_DEG),
                this.side, this.rear);
    }

    /** 三向中的最大值：雷达宽相位包围盒按它取上界。 */
    public float worst() {
        return Math.max(this.front, Math.max(this.side, this.rear));
    }

    /** 整体缩放（涂层损耗、弹舱暴露等倍率）。 */
    public RcsProfile scaled(float factor) {
        return new RcsProfile(this.front * factor, this.side * factor, this.rear * factor);
    }
}
