import chinese.steel.com.entity.flight.OrientationInterp;
import org.joml.Quaternionf;

/**
 * OrientationInterp（优化④：三样本因果 Hermite）的零依赖验证 harness。
 *
 * <h2>覆盖的行为</h2>
 * <ol>
 *   <li>端点精确：t=0 → q1、t=1 → q2；</li>
 *   <li>常速旋转零纹波：tick 边界前后逐帧斜率恒定（无后向切线方案的
 *       「段末骤降」缺陷——那是本实现特意规避的回归）；</li>
 *   <li>匀加速（斜率阶跃 2°/tick）时边界跳变约为 nlerp 的一半（~1°/tick）；</li>
 *   <li>三样本对齐（冻结/重同步）时输出恒等于 q2；</li>
 *   <li>半球不变性：输入四元数取反（同一旋转）结果不变；</li>
 *   <li>过冲钳制：急减速场景下输出偏离线性路径不超过 OVERSHOOT_LIMIT 倍。</li>
 * </ol>
 *
 * <p>运行方式见 {@code tools/run-camera-tests.sh}。
 */
public final class OrientationInterpTest {

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        System.out.println("OrientationInterp harness; overshootLimit="
                + OrientationInterp.OVERSHOOT_LIMIT);

        endpointExact();
        constantVelocityNoRipple();
        cornerHalved();
        freezeSafe();
        hemisphereInvariance();
        overshootClamped();

        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------ 用例

    private static void endpointExact() {
        section("endpoints are exact (t=0 -> q1, t=1 -> q2)");
        OrientationInterp interp = new OrientationInterp();
        Quaternionf q0 = rotZ(-6.0F);
        Quaternionf q1 = rotZ(0.0F);
        Quaternionf q2 = rotZ(6.0F);
        Quaternionf out = new Quaternionf();
        interp.squad3(q0, q1, q2, 0.0F, out);
        check("t=0 equals q1", angleDeg(q1, out) < 0.05D);
        interp.squad3(q0, q1, q2, 1.0F, out);
        check("t=1 equals q2", angleDeg(q2, out) < 0.05D);
    }

    private static void constantVelocityNoRipple() {
        section("constant velocity: no end-of-segment ripple");
        // 6°/tick 匀速绕 Z；60fps 每段 3 帧，每帧步长应为 2°，边界处不得塌陷。
        // 依次采样：seg[24→30] t=2/3 → t=1 → seg[30→36] t=1/3 → 2/3 → 1，
        // 覆盖两次 tick 边界。
        OrientationInterp interp = new OrientationInterp();
        Quaternionf out = new Quaternionf();
        boolean ok = true;
        double minStep = Double.MAX_VALUE;
        double maxStep = 0.0D;
        interp.squad3(rotZ(24.0F), rotZ(30.0F), rotZ(36.0F), 2.0F / 3.0F, out);
        float last = signedZ(out);
        float[] ts = {1.0F, 1.0F / 3.0F, 2.0F / 3.0F, 1.0F};
        float[] q1s = {30.0F, 36.0F, 36.0F, 36.0F};
        float[] q2s = {36.0F, 42.0F, 42.0F, 42.0F};
        float[] q0s = {24.0F, 30.0F, 30.0F, 30.0F};
        for (int i = 0; i < ts.length; i++) {
            interp.squad3(rotZ(q0s[i]), rotZ(q1s[i]), rotZ(q2s[i]), ts[i], out);
            float abs = signedZ(out);
            float step = Math.abs(abs - last);
            minStep = Math.min(minStep, step);
            maxStep = Math.max(maxStep, step);
            if (step < 1.5D || step > 2.5D) {
                ok = false;
            }
            last = abs;
        }
        check("per-frame step stays ~2 deg across boundaries (min "
                + minStep + " max " + maxStep + ")", ok);
    }

    private static void cornerHalved() {
        section("rate step (+2 deg/tick): boundary slope jump ~half of nlerp");
        // 匀加速：段角 12→14→16。nlerp 边界跳变 = 2°/tick，
        // Hermite 起点取中央差分 ⇒ 跳变 ≈ 1°/tick。
        OrientationInterp interp = new OrientationInterp();
        Quaternionf out = new Quaternionf();
        Quaternionf q1Before = rotZ(12.0F);
        float slopeBefore = slopeBeforeBoundary(interp, rotZ(0.0F), q1Before, rotZ(26.0F), out);
        Quaternionf q1After = rotZ(26.0F);
        float slopeAfter = slopeAfterBoundary(interp, rotZ(12.0F), q1After, rotZ(42.0F), out);
        float jump = slopeAfter - slopeBefore;
        check("boundary jump ~1 deg/tick (got " + jump + ")", jump > 0.4D && jump < 1.6D);
    }

    private static void freezeSafe() {
        section("aligned history (freeze) outputs q2");
        OrientationInterp interp = new OrientationInterp();
        Quaternionf q = rotZ(30.0F);
        Quaternionf out = new Quaternionf();
        boolean ok = true;
        for (int i = 0; i <= 10; i++) {
            interp.squad3(q, q, q, i / 10.0F, out);
            // 容差 0.05°：同一四元数自点积的 float 舍入（~0.99999994）
            // 会被 acos 反推出 ~0.04° 的假角度
            if (angleDeg(q, out) > 0.05D) {
                ok = false;
            }
        }
        check("all t return q2 when q0=q1=q2", ok);
    }

    private static void hemisphereInvariance() {
        section("hemisphere invariance (negated quaternion = same rotation)");
        OrientationInterp interp = new OrientationInterp();
        Quaternionf q0 = rotZ(-30.0F);
        Quaternionf q1 = rotZ(0.0F);
        Quaternionf q2 = rotZ(25.0F);
        Quaternionf outA = new Quaternionf();
        Quaternionf outB = new Quaternionf();
        interp.squad3(q0, q1, q2, 0.37F, outA);
        interp.squad3(negated(q0), negated(q1), negated(q2), 0.37F, outB);
        double d = Math.min(angleDeg(outA, outB), angleDeg(outA, negated(outB)));
        check("outputs match within 0.5 deg (got " + d + ")", d < 0.5D);
    }

    private static void overshootClamped() {
        section("overshoot clamp bounds deviation from the linear path");
        OrientationInterp interp = new OrientationInterp();
        Quaternionf out = new Quaternionf();
        boolean ok = true;
        double worst = 0.0D;
        // 急减速：上段 10°/tick，本段 1°/tick —— 切线指向后方，最容易越界
        Quaternionf q0 = rotZ(-10.0F);
        Quaternionf q1 = rotZ(0.0F);
        Quaternionf q2 = rotZ(1.0F);
        for (int i = 0; i <= 40; i++) {
            float t = i / 40.0F;
            interp.squad3(q0, q1, q2, t, out);
            float dev = Math.abs(signedZ(out));
            float lin = t * 1.0F * OrientationInterp.OVERSHOOT_LIMIT;
            worst = Math.max(worst, dev - lin);
            if (dev > lin + 0.05D) {
                ok = false;
            }
        }
        check("max excess over limit = " + String.format("%.4f", worst) + " deg", ok);
    }

    // ------------------------------------------------------------------ 工具

    private static Quaternionf rotZ(float deg) {
        return new Quaternionf().rotateZ((float) Math.toRadians(deg));
    }

    /** 四元数全分量取反（同一旋转的等价表示）。JOML 1.10.5 无 negate()。 */
    private static Quaternionf negated(Quaternionf q) {
        return new Quaternionf(-q.x, -q.y, -q.z, -q.w);
    }

    /**
     * 输出四元数绕 Z 的带符号绝对角（度）。测试序列角度均 &lt; 90°，
     * w 恒为正，符号由 z 分量判定。
     */
    private static float signedZ(Quaternionf out) {
        float deg = (float) Math.toDegrees(
                2.0F * (float) Math.acos(Math.min(1.0F, Math.abs(out.w))));
        boolean neg = (out.w < 0.0F) != (out.z < 0.0F);
        return neg ? -deg : deg;
    }

    /** 边界前斜率：段 [q1→q2] 末 1/3 的平均角速度（度/tick）。 */
    private static float slopeBeforeBoundary(OrientationInterp interp, Quaternionf q0,
                                             Quaternionf q1, Quaternionf q2,
                                             Quaternionf out) {
        interp.squad3(q0, q1, q2, 2.0F / 3.0F, out);
        float a = signedZ(out);
        interp.squad3(q0, q1, q2, 1.0F, out);
        float b = signedZ(out);
        return (b - a) * 3.0F;
    }

    /** 边界后斜率：下一段 [q1→q2] 首 1/3 的平均角速度（度/tick）。 */
    private static float slopeAfterBoundary(OrientationInterp interp, Quaternionf q0,
                                            Quaternionf q1, Quaternionf q2,
                                            Quaternionf out) {
        interp.squad3(q0, q1, q2, 1.0F / 3.0F, out);
        return (signedZ(out) - zDegreeOf(q1)) * 3.0F;
    }

    /** 从绕 Z 的旋转四元数反解绝对角（度，测试序列角度均 &lt; 90°）。 */
    private static float zDegreeOf(Quaternionf q) {
        float deg = (float) Math.toDegrees(
                2.0F * (float) Math.acos(Math.min(1.0F, Math.abs(q.w))));
        boolean neg = (q.w < 0.0F) != (q.z < 0.0F);
        return neg ? -deg : deg;
    }

    private static double angleDeg(Quaternionf a, Quaternionf b) {
        float dot = Math.min(1.0F, Math.abs(a.dot(b)));
        return Math.toDegrees(2.0F * (float) Math.acos(dot));
    }

    private static void section(String name) {
        System.out.println();
        System.out.println("-- " + name);
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  [PASS] " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] " + name);
        }
    }

    private OrientationInterpTest() {
    }
}
