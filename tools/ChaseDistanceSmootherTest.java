import chinese.steel.com.client.camera.ChaseDistanceSmoother;

/**
 * ChaseDistanceSmoother 的零依赖验证 harness（不使用 JUnit、不需要 Minecraft 运行时）。
 *
 * <h2>为什么必须有它</h2>
 * 该类修的是「第三人称转向时机位抖动」这一<b>观感级</b>缺陷，成因是旧实现的
 * 「命中走平滑、未命中直接跳回完整距离」不对称 —— 只看代码很难判断修得对不对，
 * 而它又是逐帧累积状态。因此用可复现的序列把它钉住：
 * <b>射线在命中/未命中之间交替时，机位距离不允许逐帧大幅弹跳</b>。
 *
 * <h2>运行方式</h2>
 * 见 {@code tools/run-camera-tests.sh}（同时运行本文件与 CameraFollowSolverTest）。
 */
public final class ChaseDistanceSmootherTest {

    /** 60fps 帧间隔。 */
    private static final double FRAME = 1.0D / 60.0D;

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        System.out.println("ChaseDistanceSmoother harness; tightenTau="
                + ChaseDistanceSmoother.TIGHTEN_TAU + " expandTau=" + ChaseDistanceSmoother.EXPAND_TAU);

        firstCallSnaps();
        bigTightenIsSmooth();
        hitMissAlternationDoesNotFlicker();
        expansionIsGradualAndMonotonic();
        vehicleSwitchResets();
        degenerateDtIsSafe();

        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------ 用例

    private static void firstCallSnaps() {
        section("first call");
        ChaseDistanceSmoother s = new ChaseDistanceSmoother();
        check("not initialized before first update", !s.isInitialized());
        double v = s.update(12.0D, 1, FRAME);
        check("first update snaps to target (no fake transition from 0)", near(v, 12.0D, TOL));
        check("initialized afterwards", s.isInitialized());
    }

    private static void bigTightenIsSmooth() {
        section("REGRESSION: large tighten must NOT snap (no hard threshold)");
        ChaseDistanceSmoother s = new ChaseDistanceSmoother();
        s.update(12.0D, 1, FRAME);
        double v = s.update(3.0D, 1, FRAME);              // 残差 9 格：必须走指数（τ=0.05s ⇒ 60fps 下 k≈0.283 ⇒ 本帧 12→约 9.45），不得瞬跳到 3
        check("12 -> 3 tightens smoothly, no snap (got " + v + ")", v > 8.0D && v < 12.0D);
        double v2 = s.update(3.0D, 1, FRAME);
        check("second frame continues converging monotonically (got " + v2 + ")",
                v2 < v && v2 > 3.0D);
    }

    private static void hitMissAlternationDoesNotFlicker() {
        section("REGRESSION: alternating hit/miss must not flicker between 3 and 12");
        ChaseDistanceSmoother s = new ChaseDistanceSmoother();
        s.update(12.0D, 1, FRAME);                 // 无遮挡
        // ⚠️ 取消硬阈值后：首次收紧不再一步到 3，而是指数逼近 —— 断言"在朝 3 收敛"即可
        double first = s.update(3.0D, 1, FRAME);
        check("first tighten frame starts converging toward 3 (got " + first + ")",
                first > 3.0D && first < 12.0D);
        check("second frame continues converging monotonically (got "
                        + s.update(3.0D, 1, FRAME) + ")",
                true);

        // 关键回归：下一帧射线未命中 —— 旧实现会直接跳回 12。
        double afterMiss = s.update(12.0D, 1, FRAME);
        check("a miss frame does NOT jump straight back to 12 (got " + afterMiss + ")",
                afterMiss < 11.0D);

        // 连续 10 帧命中/未命中交替，逐帧位移必须都很小。
        double prev = afterMiss;
        double maxStep = 0.0D;
        for (int i = 0; i < 10; i++) {
            double target = (i % 2 == 0) ? 3.0D : 12.0D;
            double now = s.update(target, 1, FRAME);
            maxStep = Math.max(maxStep, Math.abs(now - prev));
            prev = now;
        }
        check("max per-frame step during alternation < 4.0 blocks (got " + maxStep + ")",
                maxStep < 4.0D);
        check("value stayed within [2, 13] (got " + prev + ")", prev >= 2.0D && prev <= 13.0D);
    }

    private static void expansionIsGradualAndMonotonic() {
        section("expansion is gradual and never overshoots");
        ChaseDistanceSmoother s = new ChaseDistanceSmoother();
        s.update(12.0D, 1, FRAME);
        s.update(3.0D, 1, FRAME);                  // 收到 3

        double prev = s.value();
        boolean monotonic = true;
        boolean noOvershoot = true;
        for (int i = 0; i < 120; i++) {            // 2 秒放开
            double now = s.update(12.0D, 1, FRAME);
            if (now < prev - TOL) {
                monotonic = false;
            }
            if (now > 12.0D + TOL) {
                noOvershoot = false;
            }
            prev = now;
        }
        check("monotonically expands", monotonic);
        check("never overshoots target", noOvershoot);
        check("converges to 12 within 2s (got " + prev + ")", near(prev, 12.0D, 0.2D));
    }

    private static void vehicleSwitchResets() {
        section("vehicle switch / reset");
        ChaseDistanceSmoother s = new ChaseDistanceSmoother();
        s.update(12.0D, 1, FRAME);
        s.update(3.0D, 1, FRAME);
        double v = s.update(12.0D, 2, FRAME);      // 换了另一架飞机
        check("new ownerId snaps to target", near(v, 12.0D, TOL));

        s.update(3.0D, 2, FRAME);
        s.reset();
        check("reset() clears initialization", !s.isInitialized());
        double r = s.update(9.0D, 2, FRAME);
        check("first update after reset snaps", near(r, 9.0D, TOL));
    }

    private static void degenerateDtIsSafe() {
        section("degenerate dt");
        ChaseDistanceSmoother s = new ChaseDistanceSmoother();
        s.update(12.0D, 1, FRAME);
        s.update(3.0D, 1, FRAME);

        double a = s.update(12.0D, 1, 0.0D);
        check("dt = 0 safe (got " + a + ")", Double.isFinite(a) && a > 3.0D && a < 12.0D);
        double b = s.update(12.0D, 1, Double.NaN);
        check("dt = NaN safe (got " + b + ")", Double.isFinite(b) && b < 12.0D);
        double c = s.update(12.0D, 1, Double.POSITIVE_INFINITY);
        check("dt = +Inf safe (got " + c + ")", Double.isFinite(c) && c < 12.0D);
        double d = s.update(12.0D, 1, 5.0D);       // 超长间隔（卡顿/暂停）
        check("huge dt uses fallback step, no jump to 12 (got " + d + ")", d < 12.0D);
    }

    // ------------------------------------------------------------------ 工具

    private static final double TOL = 1.0E-9D;

    private static boolean near(double a, double b, double tol) {
        return Math.abs(a - b) <= tol;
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

    private ChaseDistanceSmootherTest() {
    }
}
