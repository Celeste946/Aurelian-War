package chinese.steel.com.entity;

/**
 * F-14 挂点表，唯一真源（模型空间，Y-up / 机头 −Z）。
 *
 * 2026-11-08 之前，挂点在两处各写一套：
 * - {@code F14Renderer} 的挂点表，负责画；
 * - {@code F14Entity.fireAimXxx()} 里的 {@code modelToWorld(...)}，负责打。
 *
 * 两边数值互不相干，结果就是「看得见的弹」和「打出去的弹」从不同位置出发。现在渲染与发射都读本类。
 *
 * 当前挂载
 * 4 个导弹槽，模型显示在机身中间底部（2×2 机腹挂架），见 {@link #SLOT_STATIONS}。旧的 {@link #AIM9}（翼根侧轨）已不再被渲染与发射使用，仅保留给离线核算工具
 * {@code tools/F14StationBalance.java}。
 *
 * 阵列 = 发射顺序（不要改顺序而不改注释）
 * {@link #SLOT_STATIONS} 按弹药舱导弹槽序号排列，每一对都左右对称（横向力矩恒为 0）。渲染与发射读同一行，因此「少了一枚」的视觉与逻辑永远同步。
 */
public final class F14Stations {

    /** 翼根侧轨挂点高度：翼面 y≈1.70 下方 0.22。 */
    public static final float GLOVE_RAIL_Y = 1.48F;

    /** 翼根侧轨横向位置（模型无翼尖挂架，见类注释）。 */
    public static final float GLOVE_RAIL_X = 2.02F;

    /**
     * AIM-9 Sidewinder ×4，翼根侧轨两对。
     *
     * 不要改成翼尖：{@code f14_mesh.json} 没有翼尖导轨部件，把弹画在 ±7.0 会让它悬在翼尖外侧的空气中；而且翼尖随 20°→68° 后掠要平移 3.3 格，渲染与发射只要有一侧没跟随后掠就
     * 会错位。翼根侧轨是静态的、有蒙皮依托。
     */
    public static final float[][] AIM9 = {
            {-GLOVE_RAIL_X, GLOVE_RAIL_Y, 0.55F}, {GLOVE_RAIL_X, GLOVE_RAIL_Y, 0.55F},
            {-GLOVE_RAIL_X, GLOVE_RAIL_Y, 1.55F}, {GLOVE_RAIL_X, GLOVE_RAIL_Y, 1.55F},
    };

    private F14Stations() {
    }

    /**
     * 第 {@code firedIndex} 个被发射的挂点（0 = 第一枚）。
     * @param table {@link #AIM9}
     * @param firedIndex 已经打出几枚（1-based：调用方在 {@code left--} 之后传 {@code 容量 − left − 1}）
     */
    public static float[] station(float[][] table, int firedIndex) {
        int i = Math.max(0, Math.min(firedIndex, table.length - 1));
        return table[i];
    }

    /**
     * 剩余 {@code left} 枚时应当画的挂点区间起点。
     *
     * 与 {@link #station} 严格互补：打出去的是 {@code [0, 容量−left)}，画出来的是 {@code [容量−left, 容量)}。
     */
    public static int firstRemaining(float[][] table, int left) {
        return Math.max(0, Math.min(table.length - left, table.length));
    }

    // ---------------------------------------------------------------- 每槽挂点表

    /**
     * 每导弹槽一个挂点（索引 = 弹药舱导弹槽序号：槽 6..25 依次为 0..19）。
     *
     * 列：{@code {x, y, z, refTop, budget, maxScale}}。渲染公式：
     *
     *   s     = min(maxScale, budget / 弹体半宽)
     *   drawY = y - (弹顶 * s - refTop)
     *
     * 本表 {@code refTop = 0}，即 {@code y} 直接就是弹顶高度。
     *
     * 位置：机身中间底部（4 列 × 5 排机腹挂架）
     * 用户要求把挂载显示从翼根侧轨挪到机身中间底部，并让格斗弹通道铺满弹药舱剩余的全部灰色槽位（20 格）。布局：
     * - 横向 4 列 x = ±0.2011 / ±0.6033（中心距 0.4022 = 2×budget）；
     * - 纵向 5 排 z = −1.50 / 0.18 / 1.86 / 3.54 / 5.22（间距 1.68 = 2×半长×0.70）；
     * - 每排统一弹顶高度（0.94 / 0.77 / 0.82 / 0.80 / 0.85），取该排 5 列里最高可行高度的最小值，保证整排平整且不蹭机腹。
     *
     * 首排足迹 z∈[−2.34, −0.66] 避开了前起落架（z∈[−3.0, −2.6]），横向最外缘 ±0.804 也够不到主起落架（x∈±[1.35, 1.78]）。
     *
     * 旧表 {@link #AIM9} 同侧两枚 x 相同、z 只差 1.0，而弹长 1.8~2.4，现役 AIM-9 就已经互相咬进去 0.8 格（旧表是「翼根侧轨两对」的几何假设，与实际弹长不匹配）。
     *
     * 6 种弹种 × 20 挂点全组合实测：0 穿模、0 弹体重叠（tools/bayfit_verify.py）。
     */
    public static final float[][] SLOT_STATIONS = {
            // ---- 第 1 排（z=-1.50）----
            {-0.6033F, 0.940F, -1.500F, 0.0F, 0.2011F, 0.70F},
            {-0.2011F, 0.940F, -1.500F, 0.0F, 0.2011F, 0.70F},
            {0.2011F, 0.940F, -1.500F, 0.0F, 0.2011F, 0.70F},
            {0.6033F, 0.940F, -1.500F, 0.0F, 0.2011F, 0.70F},
            // ---- 第 2 排（z=+0.18）----
            {-0.6033F, 0.770F, 0.180F, 0.0F, 0.2011F, 0.70F},
            {-0.2011F, 0.770F, 0.180F, 0.0F, 0.2011F, 0.70F},
            {0.2011F, 0.770F, 0.180F, 0.0F, 0.2011F, 0.70F},
            {0.6033F, 0.770F, 0.180F, 0.0F, 0.2011F, 0.70F},
            // ---- 第 3 排（z=+1.86）----
            {-0.6033F, 0.820F, 1.860F, 0.0F, 0.2011F, 0.70F},
            {-0.2011F, 0.820F, 1.860F, 0.0F, 0.2011F, 0.70F},
            {0.2011F, 0.820F, 1.860F, 0.0F, 0.2011F, 0.70F},
            {0.6033F, 0.820F, 1.860F, 0.0F, 0.2011F, 0.70F},
            // ---- 第 4 排（z=+3.54）----
            {-0.6033F, 0.800F, 3.540F, 0.0F, 0.2011F, 0.70F},
            {-0.2011F, 0.800F, 3.540F, 0.0F, 0.2011F, 0.70F},
            {0.2011F, 0.800F, 3.540F, 0.0F, 0.2011F, 0.70F},
            {0.6033F, 0.800F, 3.540F, 0.0F, 0.2011F, 0.70F},
            // ---- 第 5 排（z=+5.22）----
            {-0.6033F, 0.850F, 5.220F, 0.0F, 0.2011F, 0.70F},
            {-0.2011F, 0.850F, 5.220F, 0.0F, 0.2011F, 0.70F},
            {0.2011F, 0.850F, 5.220F, 0.0F, 0.2011F, 0.70F},
            {0.6033F, 0.850F, 5.220F, 0.0F, 0.2011F, 0.70F},
    };
}
