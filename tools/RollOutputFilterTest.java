import chinese.steel.com.client.camera.RollOutputFilter;

/**
 * RollOutputFilter（速率跟踪 + 参数化翻转免疫 + 毛刺限幅）的零依赖验证 harness。
 *
 * <h2>2026-11-14 契约更新（对应「乱晃」两个根因的修复）</h2>
 * <ol>
 *   <li><b>速率跟踪</b>：匀速滚转目标下稳态滞后为 0（旧一阶滞后恒差 ω·τ）；
 *       阶跃目标仍单调收敛、无过冲；停滚后过冲有界并快速回落；</li>
 *   <li><b>参数化翻转免疫</b>：单帧目标跳变 &gt;90°（筋斗过顶的 yaw 翻转 /
 *       NaN 恢复）判定为参数化翻转，输出瞬时随动、零自旋；</li>
 *   <li><b>暂停对齐</b>：dt &gt; 0.5s 直接对齐目标并清零速率；</li>
 *   <li>保留：τ=0 直通、限幅兜底、±180° wrap 最短弧、帧率无关、reset 直通。</li>
 * </ol>
 *
 * <p>运行方式见 {@code tools/run-camera-tests.sh}。
 */
public final class RollOutputFilterTest {

    private static final float FRAME_60 = 1.0F / 60.0F;

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        stepConvergesWithoutOvershoot();
        tau0PassThrough();
        rateLimitGuardsSpike();
        wrapAcross180();
        rampTrackingZeroSteadyStateLag();
        rampStopOvershootBounded();
        parameterizationFlipIsInstant();
        pauseGapAligns();
        frameRateIndependent();
        resetRealigns();

        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void stepConvergesWithoutOvershoot() {
        section("step response: converges without overshoot (tau=0.06)");
        RollOutputFilter f = new RollOutputFilter();
        f.update(0.0F, 0.06F, 600.0F, FRAME_60);   // 初始化帧（直通对齐）
        float last = f.update(60.0F, 0.06F, 600.0F, FRAME_60);
        check("first frame moves only a fraction (got " + last + ")",
                last > 0.0F && last < 20.0F);
        float max = 0.0F;
        for (int i = 0; i < 240; i++) {
            float v = f.update(60.0F, 0.06F, 600.0F, FRAME_60);
            max = Math.max(max, v);
            last = v;
        }
        check("no overshoot beyond ~60.1 (max " + max + ")", max <= 60.1F);
        check("converged to ~60 (got " + last + ")", near(last, 60.0, 0.1));
    }

    private static void tau0PassThrough() {
        section("tau=0: pass-through for smooth targets");
        RollOutputFilter f = new RollOutputFilter();
        f.update(10.0F, 0.0F, 600.0F, FRAME_60);
        // 小步长（2°/帧 = 120°/s，低于限幅）→ 立即对齐目标
        float v = f.update(12.0F, 0.0F, 600.0F, FRAME_60);
        check("immediately equals target (got " + v + ")", near(v, 12.0, 1.0E-4));
    }

    private static void rateLimitGuardsSpike() {
        section("rate limit caps single-frame spikes (tau=0)");
        RollOutputFilter f = new RollOutputFilter();
        f.update(0.0F, 0.0F, 600.0F, FRAME_60);
        // 目标瞬移 90°，τ=0 → 候选 90°，被钳到 600°/s × (1/60) = 10°
        float v = f.update(90.0F, 0.0F, 600.0F, FRAME_60);
        check("spike capped to ~10 deg (got " + v + ")", near(v, 10.0, 0.5));
        float v2 = f.update(90.0F, 0.0F, 600.0F, FRAME_60);
        check("next frame continues slew (got " + v2 + ")", near(v2, 20.0, 0.5));
    }

    private static void wrapAcross180() {
        section("±180 wrap takes the short arc");
        RollOutputFilter f = new RollOutputFilter();
        f.update(179.0F, 0.0F, 600.0F, FRAME_60);
        // 目标跨 ±180：最短弧 +2°（−179 ≡ 181 是同一旋转）
        float v = f.update(-179.0F, 0.0F, 600.0F, FRAME_60);
        float shortArc = RollOutputFilter.wrapDegrees(v - 179.0F);
        check("short-arc step across 180 is ~+2 deg (got " + shortArc + ")",
                near(shortArc, 2.0, 0.5));
    }

    /**
     * ⭐ 核心回归用例：匀速滚转（180°/s）稳态滞后为 0。
     * 旧一阶滞后的稳态误差 = ω·τ = 10.8°；速率跟踪收敛后误差 → 0。
     */
    private static void rampTrackingZeroSteadyStateLag() {
        section("ramp tracking: zero steady-state lag at 180 deg/s (tau=0.06)");
        RollOutputFilter f = new RollOutputFilter();
        float target = 0.0F;
        f.update(target, 0.06F, 600.0F, FRAME_60);
        float worstTail = 0.0F;
        for (int i = 1; i <= 120; i++) {
            target = RollOutputFilter.wrapDegrees(target + 180.0F * FRAME_60);
            float v = f.update(target, 0.06F, 600.0F, FRAME_60);
            if (i > 60) {   // 后 1 秒：瞬态已衰减，只看稳态
                worstTail = Math.max(worstTail,
                        Math.abs(RollOutputFilter.wrapDegrees(v - target)));
            }
        }
        check("steady-state error < 1 deg over last second (worst " + worstTail + ")",
                worstTail < 1.0F);
    }

    /** 停滚后的角动量过冲必须有界（τ 柔化的代价上限），并快速回落。 */
    private static void rampStopOvershootBounded() {
        section("ramp stop: bounded overshoot, quick settle");
        RollOutputFilter f = new RollOutputFilter();
        float target = 0.0F;
        f.update(target, 0.06F, 600.0F, FRAME_60);
        for (int i = 0; i < 60; i++) {   // 1 秒 180°/s
            target = RollOutputFilter.wrapDegrees(target + 180.0F * FRAME_60);
            f.update(target, 0.06F, 600.0F, FRAME_60);
        }
        float maxOver = 0.0F;
        float last = 0.0F;
        for (int i = 0; i < 60; i++) {   // 目标冻结 1 秒
            last = f.update(target, 0.06F, 600.0F, FRAME_60);
            maxOver = Math.max(maxOver,
                    Math.abs(RollOutputFilter.wrapDegrees(last - target)));
        }
        check("stop overshoot bounded < 10 deg (max " + maxOver + ")", maxOver < 10.0F);
        check("settled back within 0.5 deg (got " + last + " vs " + target + ")",
                Math.abs(RollOutputFilter.wrapDegrees(last - target)) < 0.5F);
    }

    /**
     * ⭐ 核心回归用例：参数化翻转免疫（筋斗过顶不再自旋）。
     *
     * <p>筋斗过顶帧：yaw 反解翻转 180° → 横滚目标单帧跳 180°。旧实现按 600°/s
     * 限速爬坡 = 0.3s 地平线自旋；新契约：输出随翻转<b>瞬时同步</b>（残差连续）。
     */
    private static void parameterizationFlipIsInstant() {
        section("parameterization flip: output shifts instantly, no 0.3s spin");
        RollOutputFilter f = new RollOutputFilter();
        f.update(10.0F, 0.06F, 600.0F, FRAME_60);
        // 过顶：目标 10 → −170（= 10 − 180）
        float v = f.update(-170.0F, 0.06F, 600.0F, FRAME_60);
        float err = Math.abs(RollOutputFilter.wrapDegrees(v - (-170.0F)));
        check("flip lands on target same frame (err " + err + ")", err < 0.001F);
        // 翻转不污染速率状态：下一帧目标静止 → 输出保持
        float v2 = f.update(-170.0F, 0.06F, 600.0F, FRAME_60);
        check("no residual slew after flip (got " + v2 + ")",
                near(v2, -170.0F, 0.5F));
        // 再翻回去（连续桶滚多次过顶）
        float v3 = f.update(10.0F, 0.06F, 600.0F, FRAME_60);
        float err3 = Math.abs(RollOutputFilter.wrapDegrees(v3 - 10.0F));
        check("flip back also instant (err " + err3 + ")", err3 < 0.001F);
    }

    private static void pauseGapAligns() {
        section("pause gap (dt > 0.5s): direct align, rate cleared");
        RollOutputFilter f = new RollOutputFilter();
        f.update(0.0F, 0.06F, 600.0F, FRAME_60);
        f.update(5.0F, 0.06F, 600.0F, FRAME_60);
        float v = f.update(45.0F, 0.06F, 600.0F, 1.0F);
        check("aligned to target (got " + v + ")", near(v, 45.0, 1.0E-4));
        check("rate cleared (got " + f.rate() + ")", near(f.rate(), 0.0, 1.0E-4));
    }

    private static void frameRateIndependent() {
        section("same ramp duration, different frame rates");
        RollOutputFilter a = new RollOutputFilter();
        RollOutputFilter b = new RollOutputFilter();
        float dtA = 1.0F / 30.0F;
        float dtB = 1.0F / 144.0F;
        a.update(0.0F, 0.06F, 600.0F, dtA);
        b.update(0.0F, 0.06F, 600.0F, dtB);
        float tA = 0.0F;
        float tB = 0.0F;
        float targetA = 0.0F;
        float targetB = 0.0F;
        while (tA < 0.6F) {
            tA += dtA;
            targetA = 180.0F * tA;
            a.update(targetA, 0.06F, 600.0F, dtA);
        }
        while (tB < 0.6F) {
            tB += dtB;
            targetB = 180.0F * tB;
            b.update(targetB, 0.06F, 600.0F, dtB);
        }
        check("30fps vs 144fps within 1.5 deg (" + a.applied() + " vs " + b.applied() + ")",
                Math.abs(a.applied() - b.applied()) < 1.5D);
    }

    private static void resetRealigns() {
        section("reset: first frame after reset aligns directly");
        RollOutputFilter f = new RollOutputFilter();
        f.update(50.0F, 0.06F, 600.0F, FRAME_60);
        f.reset();
        float v = f.update(-40.0F, 0.06F, 600.0F, FRAME_60);
        check("directly aligned to new target (got " + v + ")", near(v, -40.0, 1.0E-4));
    }

    // ------------------------------------------------------------------ 工具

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

    private RollOutputFilterTest() {
    }
}
