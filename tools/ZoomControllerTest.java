import chinese.steel.com.client.weapon.ZoomController;

/**
 * {@link ZoomController} 的零依赖验证 harness（无 JUnit、不需要 Minecraft）。
 *
 * <p>缩放是「手感」参数：按下去必须 1~2 帧内到位（用户要求「响应快」），
 * 松开略缓，且换帧率不改变曲线。这些都能在没有客户端时复算。
 *
 * <h2>覆盖的行为</h2>
 * <ol>
 *   <li>初始倍率 1.0（未缩放）；</li>
 *   <li>按住后 0.2 s 内收敛到 {@link ZoomController#ZOOM_FACTOR}（±2%）；</li>
 *   <li>松开后 0.3 s 内回到 1.0（±2%）；</li>
 *   <li>帧率无关：30 fps 与 144 fps 在相同时间后倍率一致（±1%）；</li>
 *   <li>非对称：同一时刻「按下」的进度 &gt; 「松开」的进度（TAU_IN &lt; TAU_OUT）；</li>
 *   <li>收敛吸附：稳态精确等于目标值（无浮点尾数）；</li>
 *   <li>reset 清空状态。</li>
 * </ol>
 */
public class ZoomControllerTest {

    private static int passed;
    private static int failed;

    private static final float FRAME_60 = 1.0F / 60.0F;

    public static void main(String[] args) {
        System.out.println("ZoomController harness; zoomFactor=" + ZoomController.ZOOM_FACTOR
                + " tauIn=" + ZoomController.TAU_IN + " tauOut=" + ZoomController.TAU_OUT);

        startsUnzoomed();
        zoomsInFast();
        returnsSmoothly();
        frameRateIndependent();
        asymmetricResponse();
        snapsToTarget();
        resetClears();

        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void startsUnzoomed() {
        section("initial state is unzoomed");
        ZoomController.reset();
        check("factor is 1.0", near(ZoomController.factor(), 1.0F, 1.0E-6F));
        check("not zooming", !ZoomController.isZooming());
    }

    private static void zoomsInFast() {
        section("press converges to ZOOM_FACTOR within 0.2 s");
        ZoomController.reset();
        ZoomController.setZooming(true);
        int frames = Math.round(0.2F / FRAME_60);
        boolean overshoot = false;
        for (int i = 0; i < frames; i++) {
            ZoomController.update(FRAME_60);
            // 一阶指数平滑不应穿过目标（过冲会让画面「拉过头再弹回来」）
            if (ZoomController.factor() < ZoomController.ZOOM_FACTOR - 1.0E-4F) {
                overshoot = true;
            }
        }
        check("converged to " + ZoomController.ZOOM_FACTOR + " (got "
                        + ZoomController.factor() + ")",
                Math.abs(ZoomController.factor() - ZoomController.ZOOM_FACTOR)
                        < ZoomController.ZOOM_FACTOR * 0.02F);
        check("never overshoots past target", !overshoot);
    }

    private static void returnsSmoothly() {
        section("release returns to 1.0 within 0.3 s");
        ZoomController.reset();
        ZoomController.setZooming(true);
        for (int i = 0; i < 30; i++) {
            ZoomController.update(FRAME_60);
        }
        check("fully zoomed before release", near(ZoomController.factor(), ZoomController.ZOOM_FACTOR, 1.0E-3F));
        ZoomController.setZooming(false);
        int frames = Math.round(0.3F / FRAME_60);
        for (int i = 0; i < frames; i++) {
            ZoomController.update(FRAME_60);
        }
        check("back to 1.0 (got " + ZoomController.factor() + ")",
                Math.abs(ZoomController.factor() - 1.0F) < 0.02F);
    }

    private static void frameRateIndependent() {
        section("30 fps vs 144 fps match after same wall time");
        ZoomController.reset();
        ZoomController.setZooming(true);
        int f30 = Math.round(0.1F / (1.0F / 30.0F));
        for (int i = 0; i < f30; i++) {
            ZoomController.update(1.0F / 30.0F);
        }
        float at30 = ZoomController.factor();

        ZoomController.reset();
        ZoomController.setZooming(true);
        int f144 = Math.round(0.1F / (1.0F / 144.0F));
        for (int i = 0; i < f144; i++) {
            ZoomController.update(1.0F / 144.0F);
        }
        float at144 = ZoomController.factor();

        check("30fps " + at30 + " vs 144fps " + at144 + " within 1%",
                Math.abs(at30 - at144) < 0.01F);
    }

    private static void asymmetricResponse() {
        section("asymmetric: zoom-in is faster than zoom-out");
        // 从 1.0 出发按下 0.05 s
        ZoomController.reset();
        ZoomController.setZooming(true);
        int frames = Math.round(0.05F / FRAME_60);
        for (int i = 0; i < frames; i++) {
            ZoomController.update(FRAME_60);
        }
        float inProgress = 1.0F - ZoomController.factor();   // 0..0.55

        // 从全缩放出发松开 0.05 s
        ZoomController.reset();
        ZoomController.setZooming(true);
        for (int i = 0; i < 40; i++) {
            ZoomController.update(FRAME_60);
        }
        ZoomController.setZooming(false);
        for (int i = 0; i < frames; i++) {
            ZoomController.update(FRAME_60);
        }
        float outProgress = ZoomController.factor() - ZoomController.ZOOM_FACTOR;

        check("in-progress (" + inProgress + ") > out-progress (" + outProgress + ")",
                inProgress > outProgress);
    }

    private static void snapsToTarget() {
        section("steady state snaps exactly to target");
        ZoomController.reset();
        ZoomController.setZooming(true);
        for (int i = 0; i < 200; i++) {
            ZoomController.update(FRAME_60);
        }
        check("exactly ZOOM_FACTOR", ZoomController.factor() == ZoomController.ZOOM_FACTOR);

        ZoomController.setZooming(false);
        for (int i = 0; i < 200; i++) {
            ZoomController.update(FRAME_60);
        }
        check("exactly 1.0", ZoomController.factor() == 1.0F);
    }

    private static void resetClears() {
        section("reset clears zoom state");
        ZoomController.setZooming(true);
        for (int i = 0; i < 10; i++) {
            ZoomController.update(FRAME_60);
        }
        ZoomController.reset();
        check("factor back to 1.0", ZoomController.factor() == 1.0F);
        check("not zooming", !ZoomController.isZooming());
    }

    // ------------------------------------------------------------------ 断言

    private static boolean near(float a, float b, float eps) {
        return Math.abs(a - b) <= eps;
    }

    private static void section(String name) {
        System.out.println();
        System.out.println("-- " + name);
    }

    private static void check(String name, boolean ok) {
        System.out.println("  [" + (ok ? "PASS" : "FAIL") + "] " + name);
        if (ok) {
            passed++;
        } else {
            failed++;
        }
    }
}
