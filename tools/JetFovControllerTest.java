import chinese.steel.com.client.camera.JetFovController;

/**
 * JetFovController 的零依赖验证 harness（不使用 JUnit、不需要 Minecraft 运行时）。
 *
 * <p>覆盖：低速/巡航/军推/加力的 FOV 曲线、过载压缩、平滑不过冲、帧率无关、
 * 非 70 基础 FOV 的等比缩放、过载强度映射。
 */
public final class JetFovControllerTest {

    private static final float FRAME_60 = 1.0F / 60.0F;
    private static final float FRAME_30 = 1.0F / 30.0F;
    private static final float FRAME_144 = 1.0F / 144.0F;
    private static final double BASE = 70.0D;

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        System.out.println("JetFovController harness; fovTau=" + JetFovController.FOV_TAU
                + " gTau=" + JetFovController.G_TAU);

        lowSpeed();
        cruise();
        militaryMax();
        afterburnerMax();
        gCompression();
        smoothingDoesNotJump();
        frameRateIndependent();
        scalesWithBaseFov();
        clampAndReset();
        gExcessMapping();
        maneuverPump();
        maneuverDecay();

        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------ 用例

    private static void lowSpeed() {
        section("low speed -> 65 deg at base 70");
        JetFovController c = new JetFovController();
        settle(c, 0.30F, false, 1.0F, 3.0F);
        check("fov ~ 65 (got " + c.apply(BASE) + ")", near(c.apply(BASE), 65.0, 0.2));
    }

    private static void cruise() {
        section("cruise -> base 70 (no offset)");
        JetFovController c = new JetFovController();
        settle(c, 1.55F, false, 1.0F, 3.0F);
        check("offset ~ 0 (got " + c.fovOffset() + ")", near(c.fovOffset(), 0.0, 0.2));
    }

    private static void militaryMax() {
        section("max speed without afterburner -> +8");
        JetFovController c = new JetFovController();
        settle(c, 3.0F, false, 1.0F, 3.0F);
        check("fov ~ 78 (got " + c.apply(BASE) + ")", near(c.apply(BASE), 78.0, 0.25));
    }

    private static void afterburnerMax() {
        section("max speed with afterburner -> +16");
        JetFovController c = new JetFovController();
        settle(c, 3.0F, true, 1.0F, 3.0F);
        check("fov ~ 86 (got " + c.apply(BASE) + ")", near(c.apply(BASE), 86.0, 0.3));
        check("inside requested 85..90 band", c.apply(BASE) >= 85.0 && c.apply(BASE) <= 90.0);
    }

    private static void gCompression() {
        section("high-G compresses FOV by ~4 deg");
        JetFovController c = new JetFovController();
        settle(c, 1.55F, false, 7.0F, 3.0F);
        check("fov ~ 66 at cruise + 7G (got " + c.apply(BASE) + ")",
                near(c.apply(BASE), 66.0, 0.3));
    }

    private static void smoothingDoesNotJump() {
        section("FOV change is smoothed across frames");
        JetFovController c = new JetFovController();
        settle(c, 1.55F, false, 1.0F, 2.0F);       // offset ~0
        float first = updateAndGet(c, FRAME_60, 3.0F, true, 1.0F);
        check("first frame after AB applies only a fraction (got " + first + ")",
                first > 0.0F && first < 3.0F);
    }

    private static void frameRateIndependent() {
        section("same input, different frame rates");
        JetFovController a = new JetFovController();
        JetFovController b = new JetFovController();
        stepFor(a, 2.0F, FRAME_30, 3.0F, true, 1.0F);
        stepFor(b, 2.0F, FRAME_144, 3.0F, true, 1.0F);
        check("30fps vs 144fps offsets match within 0.3 deg ("
                        + a.fovOffset() + " vs " + b.fovOffset() + ")",
                Math.abs(a.fovOffset() - b.fovOffset()) < 0.3F);
    }

    private static void scalesWithBaseFov() {
        section("offset scales with a non-70 base FOV");
        JetFovController c = new JetFovController();
        settle(c, 3.0F, true, 1.0F, 3.0F);
        double fov90 = c.apply(90.0D);
        check("base 90 + 16*90/70 ~ 110.6 (got " + fov90 + ")",
                near(fov90, 110.57, 0.5));
        double fov60 = c.apply(60.0D);
        check("base 60 + 16*60/70 ~ 73.7 (got " + fov60 + ")",
                near(fov60, 73.71, 0.5));
    }

    private static void clampAndReset() {
        section("clamp and reset");
        JetFovController c = new JetFovController();
        settle(c, 3.0F, true, 1.0F, 3.0F);
        check("apply never exceeds 120 (got " + c.apply(120.0D) + ")",
                c.apply(120.0D) <= JetFovController.MAX_FOV);
        c.reset();
        check("reset clears offset", near(c.fovOffset(), 0.0, 1.0E-6));
        check("reset restores 1G", near(c.gLoad(), 1.0, 1.0E-6));
        check("reset yields base FOV", near(c.apply(BASE), 70.0, 1.0E-6));
    }

    private static void gExcessMapping() {
        section("gExcess mapping");
        JetFovController c = new JetFovController();
        check("1G -> 0", near(JetFovController.smoothstep(2.5F, 6.5F, 1.0F), 0.0, 1.0E-6));
        float mid = JetFovController.smoothstep(2.5F, 6.5F, 4.5F);
        check("4.5G -> ~0.5 (got " + mid + ")", near(mid, 0.5, 0.05));
        check("7G -> 1", near(JetFovController.smoothstep(2.5F, 6.5F, 7.0F), 1.0, 1.0E-6));
    }

    /** 视野微动：机动角速度驱动 FOV 泵（cruise、1G 下幅度 0..2.5°）。 */
    private static void maneuverPump() {
        section("maneuver FOV pump rises with turn rate");
        JetFovController c = new JetFovController();
        float t = 0.0F;
        while (t < 1.0F) {
            c.update(FRAME_60, 1.55F, false, 1.0F, 200.0F);
            t += FRAME_60;
        }
        check("pump offset within (0, 2.5] (got " + c.maneuverOffset() + ")",
                c.maneuverOffset() > 1.5F
                        && c.maneuverOffset() <= JetFovController.MANEUVER_FOV_OFFSET + 1.0E-3F);
        check("total fov offset includes pump (got " + c.fovOffset() + ")",
                c.fovOffset() > 1.0F);
    }

    private static void maneuverDecay() {
        section("maneuver pump decays when rate returns to zero");
        JetFovController c = new JetFovController();
        float t = 0.0F;
        while (t < 1.0F) {
            c.update(FRAME_60, 1.55F, false, 1.0F, 200.0F);
            t += FRAME_60;
        }
        t = 0.0F;
        while (t < 1.0F) {
            c.update(FRAME_60, 1.55F, false, 1.0F, 0.0F);
            t += FRAME_60;
        }
        check("pump decayed below 0.3 deg (got " + c.maneuverOffset() + ")",
                c.maneuverOffset() < 0.3F);
    }

    // ------------------------------------------------------------------ 工具

    /** 以固定 60fps 推进 seconds 秒，返回最终 FOV 偏移。 */
    private static void settle(JetFovController c, float speed, boolean ab, float g, float seconds) {
        stepFor(c, seconds, FRAME_60, speed, ab, g);
    }

    private static void stepFor(JetFovController c, float seconds, float frame,
                                float speed, boolean ab, float g) {
        float t = 0.0F;
        while (t < seconds) {
            c.update(frame, speed, ab, g);
            t += frame;
        }
    }

    /** 推进一帧并返回新的 FOV 偏移（用于观察首帧增量）。 */
    private static float updateAndGet(JetFovController c, float dt,
                                      float speed, boolean ab, float g) {
        float before = c.fovOffset();
        c.update(dt, speed, ab, g);
        return c.fovOffset() - before;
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

    private JetFovControllerTest() {
    }
}
