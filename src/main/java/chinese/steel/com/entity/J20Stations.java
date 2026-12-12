package chinese.steel.com.entity;

/**
 * J-20 翼下挂点表，唯一真源（模型空间，Y-up / 机头 −Z）。
 *
 * 与 {@link F14Stations} 同一教训：挂点若在渲染器与发射逻辑里各写一套，「看得见的弹」与「打出去的弹」必然漂移。J-20 的 AIM-9 / AIM-120 长度是程序化 rocket 的 1.8~2.3 倍，位置差半
 * 格就会明显读成「弹从机身里飞出来」。
 *
 * 坐标来源
 * 由 body 网格三角形级求交扫描（{@code tools/j20_pylon_probe2.py}）+ 弹体包围盒间隙验证（{@code tools/j20_pylon_verify.py}，8/8 挂点间隙 0.011~0.041、零穿模）。真实主翼下表面
 * 在 {@code z=3.4~4.5}、翼展 {@code ±1.5~4.5}，下缘 {@code y=1.45~1.62}。
 *
 * 初版凭 bbox 估算把弹挂在 {@code z≈−1} 的前机身，该段后掠翼展只有 {@code ±1.5}，外挂点全部悬在空气中且高蒙皮 0.4~1.0 格（「弹没贴合机翼」根因）。
 *
 * y = 弹体中心高度
 * 表里的 y 是弹体几何中心（网格原点）的高度，不是翼面高度：烘焙时弹体按包围盒居中，格斗弹半径 0.16、中距弹 0.14，挂点 {@code 1.27 / 1.33} 对应弹顶 {@code 1.43 / 1.47}，与翼下缘
 * {@code 1.45 / 1.50~1.53} 留 0.02~0.06 格间隙。
 *
 * 阵列 = 发射顺序（不要改顺序而不改注释）
 * 每张表按发射先后排列，且每一对都左右交替：横向力矩在一对之内自配平。渲染器画的是「还剩哪些」，{@code [容量−剩余, 容量)}，与发射点严格互补，因此「少了一枚」的视觉与逻辑永远同步（
 * {@code F14Renderer.drawPylons} 同款）。
 */
public final class J20Stations {

    /**
     * 格斗弹挂点 ×4（左内/右内/左外/右外）：y=1.27（翼尖段下缘 1.45~1.55）。
     *
     * 一枚弹一个挂点，显示剩余 {@code sramLeft} 枚。
     */
    public static final float[][] SRAM = {
            {-3.4F, 1.27F, 3.9F}, {3.4F, 1.27F, 3.9F},
            {-4.2F, 1.27F, 3.9F}, {4.2F, 1.27F, 3.9F},
    };

    /**
     * 中距弹挂点 ×4（每侧 2，双联挂架）：y=1.33（内翼段下缘 1.50~1.58）。
     *
     * 8 发弹对应 4 个双联挂架，一个挂点代表 2 发，显示 {@code ceil(aamLeft/2)} 个。
     */
    public static final float[][] AAM = {
            {-1.9F, 1.33F, 3.65F}, {1.9F, 1.33F, 3.65F},
            {-2.6F, 1.33F, 3.65F}, {2.6F, 1.33F, 3.65F},
    };

    /**
     * 格斗弹「弹顶」基准高度（模型空间，网格原点的 y 偏移）。
     *
     * AIM-9 网格的 maxY = 0.16，挂点 y=1.27 时弹顶 1.43，与翼下缘 1.45~1.55 留 0.02~0.06 格。PL-10 的弹翼更高（maxY = 0.265），渲染时按 {@code y − (maxY − 基准)} 下移，
     * 保持同一净空（零穿模）。
     */
    public static final float SRAM_TOP_REF = 0.16F;

    /** 中距弹「弹顶」基准高度（AIM-120 的 maxY = 0.143，挂点 y=1.33 → 弹顶 1.47）。 */
    public static final float AAM_TOP_REF = 0.143F;

    private J20Stations() {
    }

    /**
     * 第 {@code firedIndex} 个被发射的挂点（0 = 第一枚）。
     * @param table {@link #SRAM} / {@link #AAM}
     * @param firedIndex 已经打出几枚（0-based）
     */
    public static float[] station(float[][] table, int firedIndex) {
        int i = Math.max(0, Math.min(firedIndex, table.length - 1));
        return table[i];
    }

    /**
     * 一发弹都没打时，本轮发射对应哪个挂点。
     * @param table 挂点表
     * @param left 本次扣弹之后的剩余数
     */
    public static float[] afterFire(float[][] table, int left) {
        return station(table, table.length - 1 - Math.max(0, left));
    }

    /**
     * 双联挂架：本次扣弹之后剩余 {@code left} 发时，刚打完的是哪个挂点。
     *
     * 每站 2 发，发射顺序 = 站 0 的两发 → 站 1 的两发 → …，与渲染的 {@code shown = ceil(left/2)} 严格互补：
     *
     *   left  8  7  6  5  4  3  2  1  0
     *   站     -  0  0  1  1  2  2  3  3
     *   画几个 -  4  3  3  2  2  1  1  0
     *
     * 即「站 0 打完两发才从画面消失」，不会出现「弹打了一发、整站模型先少一半」。
     */
    public static float[] afterFirePaired(float[][] table, int left) {
        int rounds = table.length * 2;
        int fired = (rounds - Math.max(0, left) - 1) / 2;
        return station(table, fired);
    }

    /** 剩余 {@code left} 枚时应当画的挂点区间起点（与 {@link #afterFire} 互补）。 */
    public static int firstRemaining(float[][] table, int left) {
        return Math.max(0, Math.min(table.length - left, table.length));
    }

    // ---------------------------------------------------------------- 每槽挂点表

    /**
     * 每导弹槽一个挂点（索引 = 弹药舱导弹槽序号 = 槽号，本机 0..11 全是导弹格）。
     *
     * 列：{@code {x, y, z, refTop, budget, maxScale}}。渲染公式：
     *
     *   s     = min(maxScale, budget / 弹体半宽)   // 放不下时等比缩小（仅外观）
     *   drawY = y - (弹顶 * s - refTop)            // 弹顶永远落在 y + refTop
     *
     * 发射点取同一行的 {@code (x, y, z)}，因此「看得见的弹」与「打出去的弹」同源。
     *
     * 混装后一个挂架上的两发可能型号不同，必须各画各的；旧表一个挂点代表两发，画不出「一发 AIM-120 一发 PL-15」。新表把 8 个中距弹槽摊成每侧 4 个独立挂点（相邻两两成对，读作「每
     * 挂架并排 2 枚」），格斗弹 4 槽在翼尖段。
     *
     * 几何来源
     * 翼下横向可用区间 x∈[1.90, 4.35]（翼尖 4.75），间距 0.49 = 2×budget，6 种弹种 × 12 挂点全组合实测：0 穿模、0 弹体重叠 （tools/bayfit_verify.py，口径与
     * pl_pylon_verify.py 一致）。
     */
    public static final float[][] SLOT_STATIONS = {
            // ---- 格斗弹通道（槽 0..3）：翼尖段 ----
            {-4.35F, 1.32F, 3.65F, AAM_TOP_REF, 0.245F, 1.0F},
            {4.35F, 1.32F, 3.65F, AAM_TOP_REF, 0.245F, 1.0F},
            {-3.86F, 1.31F, 3.65F, AAM_TOP_REF, 0.245F, 1.0F},
            {3.86F, 1.31F, 3.65F, AAM_TOP_REF, 0.245F, 1.0F},
            // ---- 中距弹通道（槽 4..11）：内翼段，每侧 4 个 ----
            {-1.90F, 1.40F, 3.65F, AAM_TOP_REF, 0.245F, 1.0F},
            {1.90F, 1.40F, 3.65F, AAM_TOP_REF, 0.245F, 1.0F},
            {-2.39F, 1.38F, 3.65F, AAM_TOP_REF, 0.245F, 1.0F},
            {2.39F, 1.38F, 3.65F, AAM_TOP_REF, 0.245F, 1.0F},
            {-2.88F, 1.36F, 3.65F, AAM_TOP_REF, 0.245F, 1.0F},
            {2.88F, 1.36F, 3.65F, AAM_TOP_REF, 0.245F, 1.0F},
            {-3.37F, 1.34F, 3.65F, AAM_TOP_REF, 0.245F, 1.0F},
            {3.37F, 1.34F, 3.65F, AAM_TOP_REF, 0.245F, 1.0F},
            // ---- 机腹弹舱（槽 12..25）：4 列 × 4 行，最前排机头收窄只有中间两列 ----
            // y 由 tools/_belly_probe.py 按真实网格搜索（6 种弹全 0 穿模、挂点两两 0 重叠）；
            // 最前排左右统一取较低值 0.464 以保证对称（更低 = 离机腹更远，同样不穿模）。
            {-0.37F, 0.464F, -3.40F, AAM_TOP_REF, 0.245F, 1.0F},
            {0.37F, 0.464F, -3.40F, AAM_TOP_REF, 0.245F, 1.0F},
            {-0.86F, 0.659F, -1.00F, AAM_TOP_REF, 0.245F, 1.0F},
            {0.86F, 0.659F, -1.00F, AAM_TOP_REF, 0.245F, 1.0F},
            {-0.37F, 0.665F, -1.00F, AAM_TOP_REF, 0.245F, 1.0F},
            {0.37F, 0.665F, -1.00F, AAM_TOP_REF, 0.245F, 1.0F},
            {-0.86F, 0.690F, 1.40F, AAM_TOP_REF, 0.245F, 1.0F},
            {0.86F, 0.689F, 1.40F, AAM_TOP_REF, 0.245F, 1.0F},
            {-0.37F, 0.696F, 1.40F, AAM_TOP_REF, 0.245F, 1.0F},
            {0.37F, 0.696F, 1.40F, AAM_TOP_REF, 0.245F, 1.0F},
            {-0.86F, 0.735F, 3.80F, AAM_TOP_REF, 0.245F, 1.0F},
            {0.86F, 0.735F, 3.80F, AAM_TOP_REF, 0.245F, 1.0F},
            {-0.37F, 0.730F, 3.80F, AAM_TOP_REF, 0.245F, 1.0F},
            {0.37F, 0.730F, 3.80F, AAM_TOP_REF, 0.245F, 1.0F},
    };
}
