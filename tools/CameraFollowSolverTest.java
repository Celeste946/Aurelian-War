import chinese.steel.com.client.camera.CameraFollowSolver;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * CameraFollowSolver 的零依赖验证 harness（不使用 JUnit、不需要 Minecraft 运行时）。
 *
 * <p>为什么要单独写它：项目的 Gradle 配置里没有任何测试源集，缓存中也没有 JUnit；
 * 而 CameraFollowSolver 被刻意设计成<b>零 net.minecraft 依赖 + 时间步长外部注入</b>，
 * 因此可以直接用 JDK 的 javac/java 编译运行，唯一的外部 classpath 是 JOML。
 *
 * <h2>运行方式</h2>
 * 直接从项目根目录执行：
 * <pre>
 *   tools/run-camera-tests.sh
 * </pre>
 * 该脚本会一并编译并运行本文件与 {@code ChaseDistanceSmootherTest}（唯一外部依赖是 JOML）。
 * 退出码非 0 表示有用例失败。
 *
 * <h2>覆盖的行为</h2>
 * <ol>
 *   <li>{@code wrapDegrees} 与原版 {@code Mth.wrapDegrees} 语义一致；</li>
 *   <li>上机 / 换机走一次性对齐；</li>
 *   <li><b>M1 回归</b>：低帧率下的大幅正常机动仍然被施加（旧实现会误判为瞬移）；</li>
 *   <li>相同角速度在不同帧率下判定一致；</li>
 *   <li>真实瞬移（小 dt + 大角度）被拦下且视角不动；</li>
 *   <li><b>wrap 正确性</b>：机头朝正后方时小角度变化不会造成整圈瞬移；</li>
 *   <li><b>常规机动不变式</b>：低于限速的连续转动中，相机前向始终精确等于机头；</li>
 *   <li><b>过顶稳定性</b>：垂直爬升 + 滚转抖动时，yaw 不出现单帧几十度的乱甩；</li>
 *   <li><b>过顶收敛</b>：穿越垂直时限速修正，机体停转后 1~2 帧内重新对准机头；</li>
 *   <li>阈值可配置、非法值被忽略；</li>
 *   <li>dt = 0 / NaN 等退化输入安全。</li>
 * </ol>
 */
public final class CameraFollowSolverTest {

    private static final float D2R = (float) (Math.PI / 180.0D);
    private static final float FRAME_60 = 1.0F / 60.0F;
    /** 4 fps 的帧间隔（M1 的关键场景：一帧跨 5 个 tick）。 */
    private static final float FRAME_4FPS = 0.25F;

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        System.out.println("CameraFollowSolver harness; default maxRate="
                + new CameraFollowSolver().maxRateDegPerSec() + " deg/s");

        wrapDegreesCases();
        freshAlignment();
        m1LowFpsManeuverStillApplied();
        sameRateDifferentFrameRate();
        teleportRejected();
        noFullTurnJumpNearYaw180();
        followStaysExactBelowRateLimit();
        poleStabilityDuringVerticalClimb();
        followThroughVerticalIsRateLimitedAndConverges();
        vehicleSwitchRefreshes();
        resetForcesRealign();
        thresholdIsConfigurable();
        degenerateDtIsSafe();

        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------ 用例

    private static void wrapDegreesCases() {
        section("wrapDegrees semantics");
        check("wrap(190)  == -170", near(CameraFollowSolver.wrapDegrees(190.0F), -170.0, TOL));
        check("wrap(-190) ==  170", near(CameraFollowSolver.wrapDegrees(-190.0F), 170.0, TOL));
        check("wrap(180)  == -180", near(CameraFollowSolver.wrapDegrees(180.0F), -180.0, TOL));
        check("wrap(540)  == -180", near(CameraFollowSolver.wrapDegrees(540.0F), -180.0, TOL));
        check("wrap(0)    ==    0", near(CameraFollowSolver.wrapDegrees(0.0F), 0.0, TOL));
        check("wrap(359)  ==   -1", near(CameraFollowSolver.wrapDegrees(359.0F), -1.0, TOL));
    }

    private static void freshAlignment() {
        section("fresh alignment (mount / first frame)");
        CameraFollowSolver s = new CameraFollowSolver();
        // Ry(180) 的机体：机头 −Z 被转到世界 +Z，对应 MC yaw = 0。
        Quaternionf plane = yawed(180.0F);
        CameraFollowSolver.Result r = s.step(plane, 1, 0.0F, 0.0F, FRAME_60);
        check("aligned flag set", r.aligned);
        check("nothing applied on the aligning frame", !r.applied);
        check("yaw snapped to nose (0)", near(CameraFollowSolver.wrapDegrees(r.yaw), 0.0, 0.01));
        check("pitch snapped to nose (0)", near(r.pitch, 0.0, 0.01));
        check("solver reports active", s.isActive());
    }

    private static void m1LowFpsManeuverStillApplied() {
        section("M1 regression: low fps must not be mistaken for a teleport");
        CameraFollowSolver s = new CameraFollowSolver();
        Quaternionf plane = yawed(180.0F);
        CameraFollowSolver.Result r = s.step(plane, 1, 0.0F, 0.0F, FRAME_60);
        float yaw = r.yaw;
        float pitch = r.pitch;

        // 一帧内机体真实转过 55°（= 4fps 下 5 个 tick 的极限机动）。
        plane.premul(new Quaternionf().rotationY(55.0F * D2R));
        r = s.step(plane, 1, yaw, pitch, FRAME_4FPS);

        check("55 deg in one 4fps frame IS applied (old rule skipped it)", r.applied);
        check("yaw actually moved by ~55 deg", near(Math.abs(wrap(r.yaw - yaw)), 55.0, 1.0));
        check("pitch untouched", near(r.pitch, pitch, 0.01));
    }

    private static void sameRateDifferentFrameRate() {
        section("same angular rate, different frame rate");
        CameraFollowSolver s = new CameraFollowSolver();
        Quaternionf plane = yawed(180.0F);
        CameraFollowSolver.Result r = s.step(plane, 1, 0.0F, 0.0F, FRAME_60);
        float yaw = r.yaw;

        // 220 deg/s 在 60fps 下 => 11 deg/frame。
        plane.premul(new Quaternionf().rotationY(11.0F * D2R));
        r = s.step(plane, 1, yaw, r.pitch, 0.05F);
        check("220 deg/s at 60fps applied", r.applied);
        check("11 deg per frame applied", near(Math.abs(wrap(r.yaw - yaw)), 11.0, 0.5));
    }

    private static void teleportRejected() {
        section("teleport rejection");
        CameraFollowSolver s = new CameraFollowSolver();
        Quaternionf plane = yawed(180.0F);
        CameraFollowSolver.Result r = s.step(plane, 1, 0.0F, 0.0F, FRAME_60);
        float yaw = r.yaw;
        float pitch = r.pitch;

        // 1/60 s 内转 90° => 5400 deg/s，远超真实机动。
        plane.premul(new Quaternionf().rotationY(90.0F * D2R));
        r = s.step(plane, 1, yaw, pitch, FRAME_60);

        check("90 deg within one 60fps frame is rejected", !r.applied);
        check("yaw left untouched on rejection", near(r.yaw, yaw, 1.0E-4));
        check("pitch left untouched on rejection", near(r.pitch, pitch, 1.0E-4));

        // 下一帧起基准已同步 => 恢复正常跟随（"漏一帧"而非"永久偏离"）。
        r = s.step(plane, 1, yaw, pitch, FRAME_60);
        check("next frame resumes following", r.applied);
    }

    private static void noFullTurnJumpNearYaw180() {
        section("wrap correctness near yaw = +/-180 (no full-turn jump)");
        CameraFollowSolver s = new CameraFollowSolver();
        // 单位四元数：机头 −Z 指向世界 −Z => MC yaw = 180（最近等价角取 -180）。
        Quaternionf plane = new Quaternionf();
        CameraFollowSolver.Result r = s.step(plane, 1, 0.0F, 0.0F, FRAME_60);
        float yaw = r.yaw;
        check("identity plane aligns at |yaw| = 180", near(Math.abs(yaw), 180.0, 0.01));

        plane.premul(new Quaternionf().rotationY(2.0F * D2R));
        r = s.step(plane, 1, yaw, 0.0F, FRAME_4FPS);

        float delta = Math.abs(wrap(r.yaw - yaw));
        check("2 deg rotation yields ~2 deg yaw change, not ~358 (delta=" + delta + ")", near(delta, 2.0, 0.5));
        check("yaw stayed a nearest-equivalent angle (|yaw| < 400)", Math.abs(r.yaw) < 400.0F);
    }

    private static void followStaysExactBelowRateLimit() {
        section("normal maneuvers: exact nose follow below the rate limit");
        CameraFollowSolver s = new CameraFollowSolver();
        Quaternionf plane = yawed(180.0F);
        CameraFollowSolver.Result r = s.step(plane, 9, 0.0F, 0.0F, FRAME_60);
        float yaw = r.yaw;
        float pitch = r.pitch;
        float worstDot = 1.0F;
        for (int i = 0; i < 120; i++) {
            // 每帧 2° 俯仰 + 3° 偏航 ≈ 216°/s，远低于 360°/s 的修正限速。
            plane.premul(new Quaternionf().rotationX(2.0F * D2R));
            plane.premul(new Quaternionf().rotationY(3.0F * D2R));
            r = s.step(plane, 9, yaw, pitch, FRAME_60);
            yaw = r.yaw;
            pitch = r.pitch;
            Vector3f camForward = forwardOf(yaw, pitch);
            Vector3f nose = plane.transform(0.0F, 0.0F, -1.0F, new Vector3f());
            worstDot = Math.min(worstDot, camForward.dot(nose));
        }
        check("camera stays exactly on the nose (worst dot=" + worstDot + ")", worstDot > 0.9999F);
    }

    private static void poleStabilityDuringVerticalClimb() {
        section("pole stability: vertical climb with roll wobble must not swing");
        CameraFollowSolver s = new CameraFollowSolver();
        Quaternionf plane = yawed(180.0F);
        CameraFollowSolver.Result r = s.step(plane, 7, 0.0F, 0.0F, FRAME_60);
        float yaw = r.yaw;
        float pitch = r.pitch;

        // 复现用户场景：逐帧抬头 1.5° 穿过 90°，叠一个 ±0.8° 的滚转抖动。
        // 修复前该轨迹在 pitch≈89~90° 处出现 -121°/帧 的 yaw 甩动。
        float maxStepAllowed = CameraFollowSolver.MAX_YAW_FOLLOW_RATE_DEG_PER_SEC * FRAME_60 + 1.0E-3F;
        float worstYawStep = 0.0F;
        float maxAbsPitch = 0.0F;
        boolean finite = true;
        for (int i = 1; i <= 80; i++) {
            float roll = (float) (0.8D * Math.sin(i * 0.7D));
            plane.premul(new Quaternionf().rotationX(1.5F * D2R));
            plane.premul(new Quaternionf().rotationZ(roll * D2R));
            r = s.step(plane, 7, yaw, pitch, FRAME_60);
            float dy = Math.abs(wrap(r.yaw - yaw));
            worstYawStep = Math.max(worstYawStep, dy);
            maxAbsPitch = Math.max(maxAbsPitch, Math.abs(r.pitch));
            finite &= Float.isFinite(r.yaw) && Float.isFinite(r.pitch);
            yaw = r.yaw;
            pitch = r.pitch;
        }
        check("all outputs finite", finite);
        check("view actually reached vertical (max |pitch|=" + maxAbsPitch + ")", maxAbsPitch > 88.0F);
        check("no wild yaw swing at the pole (worst step=" + worstYawStep
                + " <= " + maxStepAllowed + ")", worstYawStep <= maxStepAllowed);
    }

    private static void followThroughVerticalIsRateLimitedAndConverges() {
        section("vertical crossing: rate-limited, then converges (no permanent offset)");
        CameraFollowSolver s = new CameraFollowSolver();
        Quaternionf plane = yawed(180.0F);
        CameraFollowSolver.Result r = s.step(plane, 42, 0.0F, 0.0F, FRAME_60);
        float yaw = r.yaw;
        float pitch = r.pitch;

        // 累积俯仰 30 -> 70 -> 110 -> 150 -> 30 度：中间穿越垂直(90)并进入倒飞。
        float[] steps = {30.0F, 40.0F, 40.0F, 40.0F, -120.0F};
        final float maxStep = CameraFollowSolver.MAX_YAW_FOLLOW_RATE_DEG_PER_SEC * FRAME_4FPS + 0.01F;
        float worstYawStep = 0.0F;
        boolean allApplied = true;
        boolean allFinite = true;
        boolean rateBounded = true;

        for (float step : steps) {
            plane.premul(new Quaternionf().rotationX(step * D2R));
            r = s.step(plane, 42, yaw, pitch, FRAME_4FPS);
            float dy = Math.abs(wrap(r.yaw - yaw));
            worstYawStep = Math.max(worstYawStep, dy);
            allApplied &= r.applied;
            allFinite &= Float.isFinite(r.yaw) && Float.isFinite(r.pitch);
            rateBounded &= dy <= maxStep;
            yaw = r.yaw;
            pitch = r.pitch;
        }
        check("every step applied", allApplied);
        check("all outputs finite", allFinite);
        check("yaw step bounded by " + maxStep + " deg/frame (worst=" + worstYawStep + ")", rateBounded);

        // 机体停转后，输出端 2 帧内追上 aim —— 限速不能留下永久偏头。
        float lastDot = 0.0F;
        for (int i = 0; i < 2; i++) {
            r = s.step(plane, 42, yaw, pitch, FRAME_4FPS);
            yaw = r.yaw;
            pitch = r.pitch;
            Vector3f camForward = forwardOf(yaw, pitch);
            Vector3f nose = plane.transform(0.0F, 0.0F, -1.0F, new Vector3f());
            lastDot = camForward.dot(nose);
        }
        check("camera converges back to nose after the crossing (dot=" + lastDot + ")",
                lastDot > 0.9999F);
    }

    private static void vehicleSwitchRefreshes() {
        section("vehicle switch forces realignment");
        CameraFollowSolver s = new CameraFollowSolver();
        Quaternionf plane = yawed(180.0F);
        s.step(plane, 1, 0.0F, 0.0F, FRAME_60);

        CameraFollowSolver.Result r = s.step(plane, 2, 33.0F, 11.0F, FRAME_60);
        check("new vehicle id -> aligned", r.aligned);
        check("new vehicle id -> nothing applied", !r.applied);
        check("realigned to nose (yaw -> 0)", near(wrap(r.yaw), 0.0, 0.01));
        check("realigned pitch -> 0", near(r.pitch, 0.0, 0.01));
    }

    private static void resetForcesRealign() {
        section("reset() forces realignment");
        CameraFollowSolver s = new CameraFollowSolver();
        Quaternionf plane = yawed(180.0F);
        s.step(plane, 1, 0.0F, 0.0F, FRAME_60);
        s.reset();
        check("reset clears active flag", !s.isActive());
        CameraFollowSolver.Result r = s.step(plane, 1, 77.0F, 0.0F, FRAME_60);
        check("first step after reset is an alignment", r.aligned);
        check("alignment snaps to nose regardless of prior yaw", near(wrap(r.yaw), 0.0, 0.01));
    }

    private static void thresholdIsConfigurable() {
        section("threshold configurability");
        CameraFollowSolver s = new CameraFollowSolver();
        s.setMaxRateDegPerSec(100.0F);
        Quaternionf plane = yawed(180.0F);
        CameraFollowSolver.Result r = s.step(plane, 1, 0.0F, 0.0F, FRAME_60);
        float yaw = r.yaw;

        plane.premul(new Quaternionf().rotationY(55.0F * D2R));
        r = s.step(plane, 1, yaw, r.pitch, FRAME_4FPS);
        check("220 deg/s exceeds lowered threshold 100 -> rejected", !r.applied);

        s.setMaxRateDegPerSec(-5.0F);
        check("non-positive threshold ignored", near(s.maxRateDegPerSec(), 100.0, 1.0E-3));
        s.setMaxRateDegPerSec(Float.NaN);
        check("NaN threshold ignored", near(s.maxRateDegPerSec(), 100.0, 1.0E-3));
    }

    private static void degenerateDtIsSafe() {
        section("degenerate dt");
        CameraFollowSolver s = new CameraFollowSolver();
        Quaternionf plane = yawed(180.0F);
        s.step(plane, 1, 0.0F, 0.0F, FRAME_60);

        plane.premul(new Quaternionf().rotationY(5.0F * D2R));
        CameraFollowSolver.Result r = s.step(plane, 1, 0.0F, 0.0F, 0.0F);
        check("dt = 0 falls back to 1/60 and stays finite",
                r.applied && Float.isFinite(r.yaw) && Float.isFinite(r.pitch));

        r = s.step(plane, 1, r.yaw, r.pitch, Float.NaN);
        check("dt = NaN stays finite", Float.isFinite(r.yaw) && Float.isFinite(r.pitch));

        r = s.step(plane, 1, r.yaw, r.pitch, Float.POSITIVE_INFINITY);
        check("dt = +Inf stays finite", Float.isFinite(r.yaw) && Float.isFinite(r.pitch));
    }

    // ------------------------------------------------------------------ 工具

    private static final double TOL = 1.0E-4;

    private static Quaternionf yawed(float degrees) {
        return new Quaternionf().rotationY(degrees * D2R);
    }

    /** MC 视线方向：f = (−cos p·sin y, −sin p, cos p·cos y)。 */
    private static Vector3f forwardOf(float yawDeg, float pitchDeg) {
        double y = Math.toRadians(yawDeg);
        double p = Math.toRadians(pitchDeg);
        return new Vector3f(
                (float) (-Math.cos(p) * Math.sin(y)),
                (float) (-Math.sin(p)),
                (float) (Math.cos(p) * Math.cos(y)));
    }

    private static float wrap(float degrees) {
        return CameraFollowSolver.wrapDegrees(degrees);
    }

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

    private CameraFollowSolverTest() {
    }
}
