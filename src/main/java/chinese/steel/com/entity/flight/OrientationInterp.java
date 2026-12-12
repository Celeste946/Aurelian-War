package chinese.steel.com.entity.flight;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 姿态三样本因果 Hermite 插值（优化④）。
 *
 * <h2>解决什么问题</h2>
 * 物理以 20Hz 推进，{@code orientationAt} 原本在 {@code prevOrient→orient}
 * 之间做 nlerp——段内角速度恒定、tick 边界角速度突变（「折角」）。键盘
 * bang-bang 输入经 FlightModel 惯性滤波后，残余的每 tick 斜率跳变在 60fps 下
 * 表现为快速机动时的细微顿挫。
 *
 * <h2>数学：因果最优的混合方案</h2>
 * 对段 {@code [q1→q2]}（q0 = 上一 tick 姿态，t ∈ [0,1]）：
 * <pre>
 *   r0 = q1⁻¹·q0,  r2 = q1⁻¹·q2                    // 相对旋转，半球规范到最短弧
 *   s1 = q1 ⊗ exp( −¼( log r2 + log r0 ) )          // 段起点切线：中央差分
 *   S(t) = slerp( slerp(q1,q2,t), slerp(s1,q2,t), 2t(1−t) )   // 右端保持线性
 * </pre>
 * <h3>为什么右端不用 Hermite 切线（⚠️ 实测过的坑，勿改回）</h3>
 * 真正的段间 C1 需要右端切线，而右端切线需要<b>未来样本 q3</b>。因果可用的
 * 替代只有后向差分（{@code s2 = q2·exp(−½·log(q2⁻¹q1))} 之类）——代入常速
 * 旋转可解出<b>段末斜率只有 0.5θ~0.75θ</b>：每个 tick 边界速度骤降后又跳回，
 * 形成 20Hz 脉冲，比原始折角更糟。若接受 +1 tick（50ms）姿态延迟，四样本
 * 窗口（N−2..N+1）可以做真 C1，但违背本相机链「跟随当帧生效零滞后」的
 * 铁律（HUD 姿态符号 / 枪线 / 舱框会与世界错开 1 tick）。因此本实现取
 * <b>因果最优</b>：起点吃中央差分（拐角变软），终点保持线性（不产生脉冲）。
 *
 * <h3>性质（可由常速/匀加速旋转解析验证）</h3>
 * <ul>
 *   <li><b>常速旋转精确退化为 nlerp</b>（log r2 + log r0 = 0 ⇒ s1 = q1）——
 *       不引入任何周期性速度纹波；</li>
 *   <li><b>边界斜率突变量减半</b>：匀加速（斜率步进 a）时段末斜率 = θ_k、
 *       下一段起点斜率 = θ_k + a/2（中央差分），跳变从 a 降到 a/2；</li>
 *   <li><b>端点精确</b>：S(0)=q1、S(1)=q2（混合权重 2t(1−t) 两端为零），
 *       {@code orientationAt(1.0F)}（弹射方向、HUD）行为与 nlerp 一致；</li>
 *   <li><b>冻结安全</b>：三样本对齐（服务器重同步/读档）后 q0=q1=q2，
 *       全部相对角为零，输出恒等于 q2，无甩尾。</li>
 * </ul>
 *
 * <h2>过冲钳制</h2>
 * 输出相对 q1 的夹角超过线性路径的 {@link #OVERSHOOT_LIMIT} 倍时，按比例
 * slerp 拉回——spawn 后首段、姿态重同步等异常切线被限制在线性包线内。
 *
 * <h2>为什么是实例而不是静态</h2>
 * scratch 缓冲属于实例：同一实体只被一个线程触碰（客户端渲染线程 /
 * 服务端 tick 线程各持各的实体对象），实例隔离即线程安全，且热路径零分配。
 * 开关 {@link #SMOOTH_ENABLED} 是唯一的跨线程静态（volatile 读，
 * 由客户端配置单向写入——主源码集不引用 client 源集）。
 */
public final class OrientationInterp {

    /**
     * 输出与线性插值路径的最大偏离比（过冲钳制）。
     * 1.15 = 允许 Hermite 修正的正常段内鼓包，拦截异常切线（spawn/重同步）。
     */
    public static final float OVERSHOOT_LIMIT = 1.15F;

    /**
     * 全局开关（客户端 {@code AircraftCameraConfig.setSmoothAttitudeInterp} 写入）。
     * volatile：渲染线程逐帧读，配置线程写；关闭立即回退 nlerp（A/B 对照用）。
     */
    public static volatile boolean SMOOTH_ENABLED = true;

    private static final float COS_EPS = 1.0F - 1.0E-6F;
    private static final float LOG_EPS = 1.0E-7F;
    /**
     * 段夹角早退阈值（弧度）。低于此视为静止（float 噪声量级，0.057°/tick
     * 以下本就不可感知）——直接取终点，跳过切线运算并规避 float 残差。
     */
    private static final float STILL_EPS = 1.0E-3F;

    // ---- 实例 scratch（零分配；线程安全见类注释） ----
    private final Quaternionf conj = new Quaternionf();
    private final Quaternionf r0 = new Quaternionf();
    private final Quaternionf r2 = new Quaternionf();
    private final Quaternionf s1 = new Quaternionf();
    private final Quaternionf inner = new Quaternionf();
    private final Quaternionf outer = new Quaternionf();
    private final Vector3f log0 = new Vector3f();
    private final Vector3f log2 = new Vector3f();

    /**
     * 三样本因果 Hermite 插值。t=0 精确返回 q1，t=1 精确返回 q2。
     *
     * @param q0   上上 tick 姿态（起点切线用，只读）
     * @param q1   上一 tick 姿态（段起点，只读）
     * @param q2   当前 tick 姿态（段终点，只读）
     * @param t    段内参数（自动钳到 [0,1]）
     * @param dest 输出
     */
    public Quaternionf squad3(Quaternionf q0, Quaternionf q1, Quaternionf q2,
                              float t, Quaternionf dest) {
        final float tc = t < 0.0F ? 0.0F : (t > 1.0F ? 1.0F : t);

        // 本段夹角（半球校正后的最短弧）
        float dot12 = q1.dot(q2);
        if (dot12 < 0.0F) {
            dot12 = -dot12;
        }
        final float theta12 = 2.0F * (float) Math.acos(Math.min(1.0F, dot12));
        if (theta12 < STILL_EPS) {
            // 段内几乎无旋转（冻结/静止）：直接取终点，跳过全部切线运算
            return dest.set(q2);
        }

        // ---- 相对旋转（q1 系）+ 半球规范 ----
        this.conj.set(q1).conjugate();
        this.r0.set(this.conj).mul(q0);
        this.r2.set(this.conj).mul(q2);
        shortestArc(this.r0);
        shortestArc(this.r2);
        logUnit(this.r2, this.log2);
        logUnit(this.r0, this.log0);

        // ---- 起点切线 s1 = q1 ⊗ exp(−¼(log r2 + log r0))（中央差分）----
        // 常速时 log r2 = −log r0 ⇒ s1 = q1，整体精确退化为 nlerp。
        this.s1.set(q1).mul(expHalf(
                (this.log2.x + this.log0.x) * -0.25F,
                (this.log2.y + this.log0.y) * -0.25F,
                (this.log2.z + this.log0.z) * -0.25F,
                this.inner));

        // ---- squad 组合：内层线性、外层「s1→q2」线性，按 2t(1−t) 混合 ----
        this.inner.set(q1).slerp(q2, tc);
        this.outer.set(this.s1).slerp(q2, tc);
        dest.set(this.inner).slerp(this.outer, 2.0F * tc * (1.0F - tc));

        // ---- 过冲钳制：θ(dest/q1) ≤ OVERSHOOT_LIMIT × 线性路径角 ----
        float dotH = q1.dot(dest);
        if (dotH < 0.0F) {
            dotH = -dotH;
        }
        final float thetaH = 2.0F * (float) Math.acos(Math.min(1.0F, dotH));
        final float limit = tc * theta12 * OVERSHOOT_LIMIT;
        if (thetaH > limit && thetaH > 1.0E-6F) {
            this.outer.set(q1).slerp(dest, limit / thetaH);
            dest.set(this.outer);
        }
        return dest;
    }

    /** 把单位四元数规范到 w≥0 半球（log 定义域），并归一化防御漂移。 */
    private static void shortestArc(Quaternionf q) {
        q.normalize();
        if (q.w < 0.0F) {
            q.x = -q.x;
            q.y = -q.y;
            q.z = -q.z;
            q.w = -q.w;
        }
    }

    /**
     * 单位四元数的 log：{@code (axis·θ/2)}，要求已规范到 w≥0 半球。
     * {@code |w| ≈ 1} 时返回零向量（旋转角趋零）。
     */
    private static void logUnit(Quaternionf q, Vector3f dest) {
        float w = q.w;
        if (w > COS_EPS) {
            dest.set(0.0F, 0.0F, 0.0F);
            return;
        }
        if (w < -1.0F) {
            w = -1.0F;
        }
        final float halfAngle = (float) Math.acos(w);
        final float sin = (float) Math.sin(halfAngle);
        if (sin < LOG_EPS) {
            dest.set(0.0F, 0.0F, 0.0F);
            return;
        }
        final float s = halfAngle / sin;
        dest.set(q.x * s, q.y * s, q.z * s);
    }

    /**
     * 四元数 exp（log 向量的逆）：{@code exp(v) = (sin|v|·v̂, cos|v|)}，
     * 其中 |v| 是半角。零向量 → 单位四元数。结果写入 {@code dest} 并返回。
     */
    private static Quaternionf expHalf(float vx, float vy, float vz, Quaternionf dest) {
        final float norm2 = vx * vx + vy * vy + vz * vz;
        if (norm2 < LOG_EPS * LOG_EPS) {
            return dest.set(0.0F, 0.0F, 0.0F, 1.0F);
        }
        final float norm = (float) Math.sqrt(norm2);
        final float s = (float) Math.sin(norm) / norm;
        return dest.set(vx * s, vy * s, vz * s, (float) Math.cos(norm));
    }
}
