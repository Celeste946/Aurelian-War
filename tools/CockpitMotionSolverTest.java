import chinese.steel.com.client.camera.CockpitMotionSolver;

/**
 * CockpitMotionSolver 的零依赖验证 harness（纯 JDK）。
 *
 * <h2>覆盖的行为</h2>
 * <ol>
 *   <li>静止平飞：无偏移；</li>
 *   <li>压坡：产生横向倾斜偏移且不超过静态上限；</li>
 *   <li>恒定输入：偏移收敛后<b>不再随时间振荡</b>（抖振已移除）；</li>
 *   <li>极端输入：总偏移有界；</li>
 *   <li>30fps 与 144fps 下静态偏移一致（帧率无关的指数平滑）；</li>
 *   <li>reset 清空；dt=0/NaN 安全。</li>
 * </ol>
 */
public final class CockpitMotionSolverTest {

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        System.out.println("CockpitMotionSolver harness");

        restIsQuiet();
        bankProducesLean();
        constantInputSettlesWithoutOscillation();
        extremeInputsStayBounded();
        frameRateIndependentSmoothing();
        resetClears();
        degenerateDtIsSafe();

        // ---- 相机系朝向提示（Cue）----
        restCuesAreQuiet();
        bankProducesRollCue();
        accelProducesNoseUpCue();
        highGProducesNoseDownCue();
        constantCuesSettleWithoutOscillation();
        extremeCuesStayBounded();
        frameRateIndependentCues();
        resetClearsCues();
        degenerateDtCuesSafe();

        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------ 用例

    private static void restIsQuiet() {
        section("rest: no offset");
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        for (int i = 0; i < 120; i++) {
            s.step(in, 1.0F / 60.0F, out);
        }
        check("offset stays near zero (|x|+|y|+|z|=" + mag(out) + ")",
                mag(out) < 1.0E-4F);
    }

    private static void bankProducesLean() {
        section("bank: lateral lean is generated and clamped");
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        in.bankRad = (float) Math.toRadians(60.0F);
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        for (int i = 0; i < 120; i++) {
            s.step(in, 1.0F / 60.0F, out);
        }
        check("lean is present (x=" + out.x + ")", Math.abs(out.x) > 0.02F);
        check("static offset within 0.12 (|x|=" + Math.abs(out.x) + ")",
                Math.abs(out.x) <= 0.1201F);
    }

    /** 恒定输入下，收敛后的偏移必须是一条直线，不允许任何周期性抖动。 */
    private static void constantInputSettlesWithoutOscillation() {
        section("constant input settles without oscillation");
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        in.loadFactor = 4.0F;
        in.sideslipDeg = 6.0F;
        in.thrust = 0.08F;
        in.drag = 0.04F;
        in.maxThrust = 0.1F;
        in.bankRad = (float) Math.toRadians(35.0F);
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        for (int i = 0; i < 120; i++) {
            s.step(in, 1.0F / 60.0F, out);
        }
        float x0 = out.x;
        float y0 = out.y;
        float z0 = out.z;
        float maxDelta = 0.0F;
        for (int i = 0; i < 60; i++) {
            s.step(in, 1.0F / 60.0F, out);
            maxDelta = Math.max(maxDelta,
                    Math.abs(out.x - x0) + Math.abs(out.y - y0) + Math.abs(out.z - z0));
        }
        check("offset has no time-varying component (max delta=" + maxDelta + ")",
                maxDelta < 1.0E-4F);
    }

    private static void extremeInputsStayBounded() {
        section("extreme inputs: total offset stays bounded");
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        in.loadFactor = 9.0F;
        in.sideslipDeg = 80.0F;
        in.thrust = 0.2F;
        in.drag = 0.05F;
        in.maxThrust = 0.1F;
        in.bankRad = (float) Math.toRadians(89.0F);
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        float peak = 0.0F;
        boolean finite = true;
        for (int i = 0; i < 240; i++) {
            s.step(in, 1.0F / 60.0F, out);
            peak = Math.max(peak, (float) Math.sqrt(out.x * out.x + out.y * out.y + out.z * out.z));
            finite &= Float.isFinite(out.x) && Float.isFinite(out.y) && Float.isFinite(out.z);
        }
        check("all outputs finite", finite);
        check("peak offset <= 0.1201 (got " + peak + ")", peak <= 0.1201F);
    }

    private static void frameRateIndependentSmoothing() {
        section("frame-rate independent smoothing (30 vs 144 fps)");
        float[] a = settledAtFps(30.0F);
        float[] b = settledAtFps(144.0F);
        float maxDiff = Math.max(Math.abs(a[0] - b[0]),
                Math.max(Math.abs(a[1] - b[1]), Math.abs(a[2] - b[2])));
        check("settled offset within 0.002 blocks (max diff=" + maxDiff + ")",
                maxDiff < 0.002F);
    }

    private static void resetClears() {
        section("reset clears smoothed state");
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        in.loadFactor = 4.0F;
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        for (int i = 0; i < 60; i++) {
            s.step(in, 1.0F / 60.0F, out);
        }
        s.reset();
        in.reset();
        s.step(in, 1.0F / 60.0F, out);
        check("offset is zero right after reset (|x|+|y|+|z|=" + mag(out) + ")",
                mag(out) < 1.0E-4F);
    }

    private static void degenerateDtIsSafe() {
        section("degenerate dt");
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        in.loadFactor = 3.0F;
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        s.step(in, 0.0F, out);
        check("dt=0 finite", finite(out));
        s.step(in, Float.NaN, out);
        check("dt=NaN finite", finite(out));
        s.step(in, Float.POSITIVE_INFINITY, out);
        check("dt=+Inf finite", finite(out));
    }

    // ------------------------------------------------------------------ 朝向提示用例

    private static void restCuesAreQuiet() {
        section("cue rest: no rotation");
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        CockpitMotionSolver.Cue cue = new CockpitMotionSolver.Cue();
        for (int i = 0; i < 120; i++) {
            s.step(in, 1.0F / 60.0F, out, cue);
        }
        check("cues stay near zero (mag=" + cueMag(cue) + ")", cueMag(cue) < 1.0E-4F);
    }

    private static void bankProducesRollCue() {
        section("cue bank: roll tilt generated and clamped");
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        in.bankRad = (float) Math.toRadians(60.0F);
        in.rollRateDegPerSec = 120.0F;
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        CockpitMotionSolver.Cue cue = new CockpitMotionSolver.Cue();
        for (int i = 0; i < 120; i++) {
            s.step(in, 1.0F / 60.0F, out, cue);
        }
        check("roll cue present (roll=" + cue.rollDeg + ")", cue.rollDeg > 0.3F);
        check("roll cue within 2.0 (roll=" + cue.rollDeg + ")", cue.rollDeg <= 2.0001F);
    }

    private static void accelProducesNoseUpCue() {
        section("cue accel: thrust>drag pitches gaze up");
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        in.thrust = 0.1F;
        in.drag = 0.0F;
        in.maxThrust = 0.1F;
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        CockpitMotionSolver.Cue cue = new CockpitMotionSolver.Cue();
        for (int i = 0; i < 120; i++) {
            s.step(in, 1.0F / 60.0F, out, cue);
        }
        check("pitch cue positive on accel (pitch=" + cue.pitchDeg + ")", cue.pitchDeg > 0.2F);
        check("pitch cue within 1.0 (pitch=" + cue.pitchDeg + ")", cue.pitchDeg <= 1.0001F);
    }

    private static void highGProducesNoseDownCue() {
        section("cue high-G: load factor pitches gaze down");
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        in.loadFactor = 5.0F;
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        CockpitMotionSolver.Cue cue = new CockpitMotionSolver.Cue();
        for (int i = 0; i < 120; i++) {
            s.step(in, 1.0F / 60.0F, out, cue);
        }
        check("pitch cue negative under G (pitch=" + cue.pitchDeg + ")", cue.pitchDeg < -0.2F);
    }

    private static void constantCuesSettleWithoutOscillation() {
        section("cue constant input settles without oscillation");
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        in.loadFactor = 4.0F;
        in.sideslipDeg = 6.0F;
        in.thrust = 0.08F;
        in.drag = 0.04F;
        in.maxThrust = 0.1F;
        in.bankRad = (float) Math.toRadians(35.0F);
        in.rollRateDegPerSec = 90.0F;
        in.pitchRateDegPerSec = 30.0F;
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        CockpitMotionSolver.Cue cue = new CockpitMotionSolver.Cue();
        for (int i = 0; i < 120; i++) {
            s.step(in, 1.0F / 60.0F, out, cue);
        }
        float p0 = cue.pitchDeg, y0 = cue.yawDeg, r0 = cue.rollDeg;
        float maxDelta = 0.0F;
        for (int i = 0; i < 60; i++) {
            s.step(in, 1.0F / 60.0F, out, cue);
            maxDelta = Math.max(maxDelta,
                    Math.abs(cue.pitchDeg - p0) + Math.abs(cue.yawDeg - y0) + Math.abs(cue.rollDeg - r0));
        }
        check("cues have no time-varying component (max delta=" + maxDelta + ")", maxDelta < 1.0E-4F);
    }

    private static void extremeCuesStayBounded() {
        section("cue extreme inputs: each axis and total stay bounded");
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        in.loadFactor = 9.0F;
        in.sideslipDeg = 80.0F;
        in.thrust = 0.2F;
        in.drag = 0.0F;
        in.maxThrust = 0.1F;
        in.bankRad = (float) Math.toRadians(89.0F);
        in.rollRateDegPerSec = 400.0F;
        in.pitchRateDegPerSec = 200.0F;
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        CockpitMotionSolver.Cue cue = new CockpitMotionSolver.Cue();
        float peakTotal = 0.0F;
        boolean finite = true;
        boolean axisBounded = true;
        for (int i = 0; i < 240; i++) {
            s.step(in, 1.0F / 60.0F, out, cue);
            peakTotal = Math.max(peakTotal, cueMag(cue));
            finite &= Float.isFinite(cue.pitchDeg) && Float.isFinite(cue.yawDeg) && Float.isFinite(cue.rollDeg);
            axisBounded &= Math.abs(cue.pitchDeg) <= 1.0001F
                    && Math.abs(cue.yawDeg) <= 0.7001F
                    && Math.abs(cue.rollDeg) <= 2.0001F;
        }
        check("all cue outputs finite", finite);
        check("each axis within its cap", axisBounded);
        check("total cue magnitude <= 2.5 (got " + peakTotal + ")", peakTotal <= 2.5001F);
    }

    private static void frameRateIndependentCues() {
        section("cue frame-rate independent smoothing (30 vs 144 fps)");
        float[] a = settledCuesAtFps(30.0F);
        float[] b = settledCuesAtFps(144.0F);
        float maxDiff = Math.max(Math.abs(a[0] - b[0]),
                Math.max(Math.abs(a[1] - b[1]), Math.abs(a[2] - b[2])));
        check("settled cues within 0.02 deg (max diff=" + maxDiff + ")", maxDiff < 0.02F);
    }

    private static void resetClearsCues() {
        section("cue reset clears smoothed state");
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        in.loadFactor = 4.0F;
        in.rollRateDegPerSec = 120.0F;
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        CockpitMotionSolver.Cue cue = new CockpitMotionSolver.Cue();
        for (int i = 0; i < 60; i++) {
            s.step(in, 1.0F / 60.0F, out, cue);
        }
        s.reset();
        in.reset();
        s.step(in, 1.0F / 60.0F, out, cue);
        check("cues zero right after reset (mag=" + cueMag(cue) + ")", cueMag(cue) < 1.0E-4F);
    }

    private static void degenerateDtCuesSafe() {
        section("cue degenerate dt");
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        in.loadFactor = 3.0F;
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        CockpitMotionSolver.Cue cue = new CockpitMotionSolver.Cue();
        s.step(in, 0.0F, out, cue);
        check("dt=0 finite", cueFinite(cue));
        s.step(in, Float.NaN, out, cue);
        check("dt=NaN finite", cueFinite(cue));
        s.step(in, Float.POSITIVE_INFINITY, out, cue);
        check("dt=+Inf finite", cueFinite(cue));
    }

    // ------------------------------------------------------------------ 工具

    private static CockpitMotionSolver.Input restInput() {
        CockpitMotionSolver.Input in = new CockpitMotionSolver.Input();
        in.loadFactor = 1.0F;
        in.maxThrust = 0.1F;
        return in;
    }

    /** 3.5G + 侧滑 + 压坡，跑 1 s 后的偏移。 */
    private static float[] settledAtFps(float fps) {
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        in.loadFactor = 4.5F;
        in.sideslipDeg = 5.0F;
        in.thrust = 0.09F;
        in.drag = 0.03F;
        in.bankRad = 0.5F;
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        int steps = (int) fps;
        float dt = 1.0F / fps;
        for (int i = 0; i < steps; i++) {
            s.step(in, dt, out);
        }
        return new float[]{out.x, out.y, out.z};
    }

    private static float mag(CockpitMotionSolver.Offset o) {
        return Math.abs(o.x) + Math.abs(o.y) + Math.abs(o.z);
    }

    private static boolean finite(CockpitMotionSolver.Offset o) {
        return Float.isFinite(o.x) && Float.isFinite(o.y) && Float.isFinite(o.z);
    }

    private static float cueMag(CockpitMotionSolver.Cue c) {
        return (float) Math.sqrt(c.pitchDeg * c.pitchDeg + c.yawDeg * c.yawDeg + c.rollDeg * c.rollDeg);
    }

    private static boolean cueFinite(CockpitMotionSolver.Cue c) {
        return Float.isFinite(c.pitchDeg) && Float.isFinite(c.yawDeg) && Float.isFinite(c.rollDeg);
    }

    /** 3.5G + 侧滑 + 压坡 + 滚转/俯仰率，跑 1 s 后的朝向提示。 */
    private static float[] settledCuesAtFps(float fps) {
        CockpitMotionSolver s = new CockpitMotionSolver();
        CockpitMotionSolver.Input in = restInput();
        in.loadFactor = 4.5F;
        in.sideslipDeg = 5.0F;
        in.thrust = 0.09F;
        in.drag = 0.03F;
        in.bankRad = 0.5F;
        in.rollRateDegPerSec = 100.0F;
        in.pitchRateDegPerSec = 25.0F;
        CockpitMotionSolver.Offset out = new CockpitMotionSolver.Offset();
        CockpitMotionSolver.Cue cue = new CockpitMotionSolver.Cue();
        int steps = (int) fps;
        float dt = 1.0F / fps;
        for (int i = 0; i < steps; i++) {
            s.step(in, dt, out, cue);
        }
        return new float[]{cue.pitchDeg, cue.yawDeg, cue.rollDeg};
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

    private CockpitMotionSolverTest() {
    }
}
