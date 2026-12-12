package chinese.steel.com.ballistics;

/**
 * <b>弹道物理参数</b>（纯数据，单位统一为「格 / tick」，与 Minecraft 世界同量纲）。
 *
 * <h2>为什么不用真实数值</h2>
 * 真实 30mm 高爆弹初速约 1100 m/s，换算成 Minecraft 单位是 <b>55 格/tick</b>：
 * 近防炮 48 格的交战半径只够飞 0.87 tick —— 不到一帧就走完，重力与阻力在任何
 * 帧率下都退化成一条直线。所以这里按「看得见」优先做整体缩放，但保持三个物理量
 * 之间的<b>相对关系</b>与真实外弹道一致：
 *
 * <ul>
 *   <li><b>初速</b> {@code 4.4 格/tick}（88 格/s）：48 格飞行约 12 tick、180 格
 *       约 59 tick，配合客户端慢放（见 {@code TracerStrip#TIME_SCALE}）能读出完整
 *       抛物线；</li>
 *   <li><b>阻力用二次型</b> {@code a = -k·|v|·v}：30mm 弹在跨音速段的主导项就是
 *       速度平方阻力。写成线性阻尼（{@code -k·v}）会让「快弹减速快、慢弹减速慢」
 *       反过来，长距离弹道会被压平，是常见的错误建模；</li>
 *   <li><b>k 由「48 格处保留约 80% 初速」反解</b>（{@code 3.0e-3 /格}），
 *       对应真实 30mm 弹的弹道系数（≈ {@code 3e-4 /m}）缩放后的量级；</li>
 *   <li><b>重力</b> {@code 0.05 格/tick²}：与原版箭矢（0.05 + 0.99 线性阻尼）
 *       同量级，玩家对这个下落速度已有直觉。</li>
 * </ul>
 *
 * <p>参数变化必须同步跑 {@code tools/ciws_ballistic_sim.py}：那个脚本会从本文件的
 * 常量声明里解析数值作为唯一真源，重新验证「落点误差 / 解算收敛 / 视觉时长」，
 * 不要手改数值后跳过验证。
 *
 * @param muzzleSpeed 初速（格/tick）
 * @param drag        二次阻力系数 k（1/格）—— 加速度为 {@code -k·|v|·v}
 * @param gravity     重力加速度（格/tick²）
 */
public record BallisticParams(double muzzleSpeed, double drag, double gravity) {

    /**
     * 1130 近防炮的 30mm 高爆弹（11 管 4200 发/分那一档的口径）。
     *
     * <p>3.6 / 0.0046 → <b>4.4 / 0.0030</b>：交战半径扩到 180 格后，旧参数的最大射程
     * 只有 143.5 格（41° 峰值角），180 格目标<b>物理上打不到</b>，解算器会一直顶在
     * 最大仰角。提高初速同时降低阻力后，最大射程 216.7 格（42°），180 格只需 22.3°
     * / 59.4 tick；代价是 48 格处的落弹量从 4.8 格降到 3.5 格，近距离弹道略微变平。
     * 参数组合由 {@code tools/ciws_ballistic_sim.py} 扫表选定，改动前先重跑那个脚本。
     */
    public static final BallisticParams CIWS_30MM = new BallisticParams(4.4D, 0.0030D, 0.05D);

    public BallisticParams {
        if (muzzleSpeed <= 0.0D) {
            throw new IllegalArgumentException("muzzleSpeed must be positive: " + muzzleSpeed);
        }
        if (drag < 0.0D || gravity < 0.0D) {
            throw new IllegalArgumentException("drag/gravity must be >= 0");
        }
    }
}
