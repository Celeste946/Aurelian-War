package chinese.steel.com.client.rwr;

/**
 * 一次 RWR 采样：某个辐射源在某一 tick 的可观测状态。
 *
 * <p>本类是<b>纯数据</b>（不引用任何 Minecraft 类），因此可以被离线 harness 直接
 * 构造与断言（见 {@code tools/RwrTrackerHarness.java}）。
 *
 * <h2>信号强度为什么是 1/R²</h2>
 * RWR 是<b>被动接收机</b>：它只接收对方雷达主瓣照过来的那一次功率，
 * 不需要回波。单向传播的功率密度 ∝ 1/R²，所以接收功率也 ∝ 1/R²。
 *
 * <p>这与雷达自己探测目标的 <b>1/R⁴</b>（{@code RadarModel} 里的 ⁴√σ 律）是两回事：
 * 后者是"发射→目标→回波"双程衰减。把两者混用会让 RWR 的有效距离被严重低估 ——
 * 真实 RWR 的截获距离通常<b>大于</b>对方雷达对本机的探测距离，正是这个原因。
 *
 * <h2>signature 是什么</h2>
 * 辐射源自身的发射功率归一化（不是目标的 RCS）。同一距离下，地面火控雷达照过来
 * 比空空导弹的导引头强得多，所以 {@code signature} 表达的是"这个源有多响"：
 * 搜索结果约 0.85、近防炮火控 1.0、导弹导引头 0.55。
 */
public record RwrContact(int id, Kind kind, float bearingDeg, double distance, float signature) {

    /**
     * 参考距离：在该距离上、signature = 1 的源强度恰为 1.0。
     *
     * <p>取 120 格的理由：本机 RWR 口径半径是 240 格（{@code RwrHud.RANGE}），
     * 120 恰好是它的中点 —— 远处目标自然落到 0.25 以下，近处接管到满格，
     * 强度轴在整个可用距离上都有分辨率，不会一半范围都贴着 1.0。
     */
    public static final double REF_DISTANCE = 120.0D;

    public enum Kind {
        /** 搜索雷达（机载雷达扫描）。 */
        SEARCH,
        /** 火控跟踪 / 地面炮塔雷达。 */
        TRACK,
        /** 导弹导引头或制导照射。 */
        MISSILE
    }

    /**
     * 归一化接收强度 0..1（1/R² 律，再乘源的发射功率）。
     *
     * <p>这不是"音量"：音量由调用方决定。强度用来决定<b>能否判定等级</b>
     * （弱到噪声门限以下就不该报）以及 HUD 符号的实心程度。
     */
    public float strength() {
        double d = Math.max(this.distance, 1.0D);
        double s = (REF_DISTANCE * REF_DISTANCE) / (d * d) * Math.max(this.signature, 0.0F);
        return (float) Math.max(0.0D, Math.min(1.0D, s));
    }

    public RwrContact withBearing(float deg) {
        return new RwrContact(this.id, this.kind, deg, this.distance, this.signature);
    }
}
