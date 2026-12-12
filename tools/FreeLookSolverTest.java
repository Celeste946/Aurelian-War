import chinese.steel.com.client.camera.FreeLookSolver;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * FreeLookSolver 的零依赖验证 harness（不使用 JUnit、不需要 Minecraft 运行时）。
 *
 * <p>该类被刻意设计成「零 MC 依赖 + dt 外部注入」，因此可以直接用 JDK 编译运行。
 *
 * <h2>覆盖的行为</h2>
 * <ol>
 *   <li>进入第一人称时用当前偏移初始化，首帧不产生增量；</li>
 *   <li>鼠标输入**不会**瞬间跳到目标：每帧增量受 τ 限制（20Hz → 60fps 无台阶）；</li>
 *   <li>关闭回中时偏移收敛到输入值且不过冲；</li>
 *   <li>开启回中时偏移在数秒内衰减到 0；</li>
 *   <li>±180° 边界走最短弧，不会甩一整圈；</li>
 *   <li>俯仰偏移被机体俯仰钳制（bodyPitch + offset ≤ 89°）；</li>
 *   <li>帧率无关：30fps 与 144fps 在相同时间后偏移一致；</li>
 *   <li>reset 清空状态。</li>
 * </ol>
 *
 * <h2>优化⑦：机体轴路径的用例（{@code begin(Quaternionf,...)} /
 * {@code step(Quaternionf,...)}）</h2>
 * <ol>
 *   <li>约定自检：qLevel 构造的机体前向 = MC 方向公式；</li>
 *   <li>begin 把当前视线反解为机体轴偏移（平飞时与旧世界系语义一致）；</li>
 *   <li>压坡 90° 时纯偏航输入沿翼展扫动（世界俯仰扫动 ≠ 0、机体俯仰偏移恒 0）；</li>
 *   <li>两层合成精确不变式：跟随层 + 自由层 ⇒ 视角恒等于 q·dir(当前偏移)
 *       （连续滚转机动 + 鼠标输入 + 自动回中全程数值验证）；</li>
 *   <li>机体轴俯仰钳制 ±87°。</li>
 * </ol>
 *
 * <h2>运行方式</h2>
 * 见 {@code tools/run-camera-tests.sh}。
 */
public final class FreeLookSolverTest {

    private static final float FRAME_60 = 1.0F / 60.0F;
    private static final float FRAME_30 = 1.0F / 30.0F;
    private static final float FRAME_144 = 1.0F / 144.0F;

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        System.out.println("FreeLookSolver harness; tauApply=" + FreeLookSolver.LOOK_TAU_APPLY
                + " tauSettle=" + FreeLookSolver.LOOK_TAU_SETTLE
                + " centerTau=" + FreeLookSolver.CENTER_TAU
                + " bodyPitchLimit=" + FreeLookSolver.BODY_PITCH_LIMIT);

        beginDoesNotJump();
        convergesWithoutOvershoot();
        autoCenterDecays();
        shortestArcAcross180();
        pitchClampedByBodyPitch();
        frameRateIndependent();
        resetClears();
        asymmetricTauStillConverges();
        gainCurveDampensNearCenter();
        gainCurveFullAtLargeOffset();

        bodyFrameForwardMatchesMc();
        bodyFrameBeginDerivesOffsets();
        bodyFrameYawSweepsAlongWingWhenRolled();
        bodyFrameExactnessInvariant();
        bodyFramePitchClamp();
        poleGuardStopsYawBleed();
        freeLookHoldKeepsOffset();
        fastRecenterConvergesWithinWindow();
        fastRecenterFasterThanDefault();

        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------ 用例

    private static void beginDoesNotJump() {
        section("begin initialises without delta");
        FreeLookSolver s = new FreeLookSolver();
        s.begin(23.0F, -7.0F);
        check("active after begin", s.isActive());
        FreeLookSolver.Result r = s.step(0.0F, FRAME_60, false);
        check("first step applies no yaw delta", near(r.dYaw, 0.0, 1.0E-4));
        check("first step applies no pitch delta", near(r.dPitch, 0.0, 1.0E-4));
    }

    private static void convergesWithoutOvershoot() {
        section("input is smoothed, converges without overshoot (autoCenter off)");
        FreeLookSolver s = new FreeLookSolver();
        s.begin(0.0F, 0.0F);
        s.addMouse(10.0F, 0.0F);
        float first = s.step(0.0F, FRAME_60, false).dYaw;
        // 优化③：begin 后误差基准归零，首帧输入走 APPLY 快档（τ=0.04s，
        // ks≈0.34 → ~3.4°）——比旧对称 τ（0.055s，~2.6°）更跟手，是有意行为
        check("first frame applies only a fraction of 10 deg (got " + first + ")",
                first > 0.0F && first < 5.0F);

        float max = 0.0F;
        for (int i = 0; i < 180; i++) {
            float d = s.step(0.0F, FRAME_60, false).dYaw;
            max = Math.max(max, Math.abs(s.yawOffset()));
            if (Float.isNaN(d) || Float.isInfinite(d)) {
                check("delta stayed finite", false);
                return;
            }
        }
        check("no overshoot beyond 10 deg (max " + max + ")", max <= 10.05F);
        check("converged to ~10 deg (got " + s.yawOffset() + ")",
                near(s.yawOffset(), 10.0, 0.05));
    }

    private static void autoCenterDecays() {
        section("autoCenter decays the offset back to the nose");
        FreeLookSolver s = new FreeLookSolver();
        s.begin(0.0F, 0.0F);
        s.addMouse(30.0F, 10.0F);
        for (int i = 0; i < 60; i++) {
            s.step(0.0F, FRAME_60, true);          // 1 秒后
        }
        float after1s = Math.abs(s.yawOffset());
        for (int i = 0; i < 240; i++) {
            s.step(0.0F, FRAME_60, true);          // 共 5 秒
        }
        float after5s = Math.abs(s.yawOffset());
        for (int i = 0; i < 300; i++) {
            s.step(0.0F, FRAME_60, true);          // 共 10 秒
        }
        float after10s = Math.abs(s.yawOffset());
        check("still has offset after 1s (got " + after1s + ")", after1s > 5.0F);
        // τ=1.5s：30° × e^(−5/1.5) ≈ 1.07°，与 SuperbWarfare（τ≈1.7s）同量级
        check("decayed to < 2.5 deg after 5s (got " + after5s + ")", after5s < 2.5F);
        check("decayed to < 0.2 deg after 10s (got " + after10s + ")", after10s < 0.2F);
    }

    private static void shortestArcAcross180() {
        section("yaw wraps along the shortest arc at +/-180");
        FreeLookSolver s = new FreeLookSolver();
        s.begin(179.0F, 0.0F);
        s.addMouse(4.0F, 0.0F);                    // 目标 = -177（跨过 180）
        float d = s.step(0.0F, FRAME_60, false).dYaw;
        check("step delta is small, not ~-356 (got " + d + ")", Math.abs(d) < 10.0F);
        check("offset magnitude stays <= 180 (got " + s.yawOffset() + ")",
                Math.abs(s.yawOffset()) <= 180.0F);
    }

    private static void pitchClampedByBodyPitch() {
        section("pitch offset clamped by body pitch");
        FreeLookSolver s = new FreeLookSolver();
        s.begin(0.0F, 0.0F);
        s.addMouse(0.0F, 200.0F);                  // 想大幅低头
        for (int i = 0; i < 60; i++) {
            s.step(80.0F, FRAME_60, false);        // 机头已低头 80°
        }
        check("offset <= 9 deg when body pitch = 80 (got " + s.pitchOffset() + ")",
                s.pitchOffset() <= 9.001F);
        check("body pitch + offset <= 89 deg (got "
                        + (80.0F + s.pitchOffset()) + ")",
                80.0F + s.pitchOffset() <= 89.001F);
    }

    private static void frameRateIndependent() {
        section("same input, different frame rates");
        FreeLookSolver a = new FreeLookSolver();
        FreeLookSolver b = new FreeLookSolver();
        a.begin(0.0F, 0.0F);
        b.begin(0.0F, 0.0F);
        a.addMouse(25.0F, 0.0F);
        b.addMouse(25.0F, 0.0F);
        float t = 0.0F;
        while (t < 0.5F) {
            a.step(0.0F, FRAME_30, false);
            t += FRAME_30;
        }
        t = 0.0F;
        while (t < 0.5F) {
            b.step(0.0F, FRAME_144, false);
            t += FRAME_144;
        }
        check("30fps vs 144fps offsets match within 0.5 deg ("
                        + a.yawOffset() + " vs " + b.yawOffset() + ")",
                Math.abs(a.yawOffset() - b.yawOffset()) < 0.5F);
    }

    private static void resetClears() {
        section("reset");
        FreeLookSolver s = new FreeLookSolver();
        s.begin(40.0F, 20.0F);
        s.addMouse(5.0F, 5.0F);
        s.step(0.0F, FRAME_60, false);
        s.reset();
        check("inactive after reset", !s.isActive());
        FreeLookSolver.Result r = s.step(0.0F, FRAME_60, false);
        check("step after reset is a no-op", near(r.dYaw, 0.0, 1.0E-6)
                && near(r.dPitch, 0.0, 1.0E-6));
        check("offset cleared", near(s.yawOffset(), 0.0, 1.0E-6));
    }

    /**
     * 优化③：非对称 τ 下输入脉冲仍收敛、无过冲，且松手后的滑行是单调收敛
     * （settle 档 0.09s 比旧对称 0.055s 更柔，但不得停滞或反弹）。
     */
    private static void asymmetricTauStillConverges() {
        section("asymmetric tau: pulse input converges without overshoot");
        FreeLookSolver s = new FreeLookSolver();
        s.begin(0.0F, 0.0F);
        s.addMouse(30.0F, 0.0F);
        float max = 0.0F;
        float prevOffset = 0.0F;
        boolean monotone = true;
        for (int i = 0; i < 300; i++) {
            s.step(0.0F, FRAME_60, false);
            float off = s.yawOffset();
            max = Math.max(max, off);
            if (off < prevOffset - 1.0E-3F) {
                monotone = false;
            }
            prevOffset = off;
        }
        check("no overshoot beyond 30 deg (max " + max + ")", max <= 30.05F);
        check("converged to ~30 deg (got " + s.yawOffset() + ")",
                near(s.yawOffset(), 30.0, 0.1));
        check("settle phase monotone (no bounce)", monotone);
    }

    /**
     * 优化②：响应曲线在机头附近按 centerGain 钝化（0.5×），精瞄不飘。
     */
    private static void gainCurveDampensNearCenter() {
        section("gain curve: near-nose input scaled by centerGain");
        FreeLookSolver s = new FreeLookSolver();
        s.begin(0.0F, 0.0F);
        s.addMouse(10.0F, 0.0F, 0.5F, 30.0F);   // 偏移 0 → 增益 0.5 → 目标 5°
        for (int i = 0; i < 300; i++) {
            s.step(0.0F, FRAME_60, false);
        }
        check("offset converged to ~5 deg (got " + s.yawOffset() + ")",
                near(s.yawOffset(), 5.0, 0.15));
    }

    /**
     * 优化②：偏移超过 ramp 区间后增益回到 1.0，快速回头不吃力。
     */
    private static void gainCurveFullAtLargeOffset() {
        section("gain curve: full gain beyond ramp");
        FreeLookSolver s = new FreeLookSolver();
        s.begin(40.0F, 0.0F);                    // 偏移 40 > ramp 30 → 增益 1.0
        s.addMouse(10.0F, 0.0F, 0.5F, 30.0F);    // 目标增量全额 10° → 目标 50°
        for (int i = 0; i < 300; i++) {
            s.step(0.0F, FRAME_60, false);
        }
        check("offset converged to ~50 deg (got " + s.yawOffset() + ")",
                near(s.yawOffset(), 50.0, 0.15));
    }

    // ------------------------------------------------------------------ 机体轴路径（优化⑦）用例

    /**
     * 约定自检：{@link #qLevel} 构造的机体姿态满足「机体前向（−Z）= MC 方向公式」。
     *
     * <p>这是后续所有机体轴用例的地基——若该约定不成立，失败会级联暴露。
     */
    private static void bodyFrameForwardMatchesMc() {
        section("body-frame: qLevel forward matches MC direction convention");
        float[][] cases = {{137.0F, -23.0F}, {-91.0F, 44.0F}, {0.0F, 0.0F}};
        double worst = 0.0;
        Vector3f fwd = new Vector3f();
        Vector3f expect = new Vector3f();
        for (float[] c : cases) {
            Quaternionf q = qLevel(c[0], c[1]);
            q.transform(0.0F, 0.0F, -1.0F, fwd);
            dir(c[1], c[0], expect);
            worst = Math.max(worst, angleDeg(fwd, expect));
        }
        check("forward within 1e-3 deg of MC formula (worst " + worst + ")",
                worst < 1.0E-3);
    }

    /**
     * begin(Quaternionf,...) 把当前视线反解为机体轴偏移：
     * <ul>
     *   <li>零机体俯仰时与旧世界系语义逐角一致（偏移 = 视线角 − 机头角）；</li>
     *   <li>非零机体俯仰时，「世界偏航差」与「机体轴偏航」相差球面几何因子
     *       （≈ cos(机体俯仰)），但反解必须<b>精确重现该视线方向</b>——
     *       这才是参数化的合同（任何方向都有唯一的机体轴表示）。</li>
     * </ul>
     */
    private static void bodyFrameBeginDerivesOffsets() {
        section("body-frame begin derives offsets from current view");
        Quaternionf q = qLevel(200.0F, 12.0F);

        FreeLookSolver s = new FreeLookSolver();
        s.begin(q, 220.0F, 12.0F);                     // 偏航差 +20°（世界系，俯仰 12°）
        // 合同：偏移反解回世界方向 == 原视线方向（几何因子只改数值、不改合同）
        Vector3f view = new Vector3f();
        Vector3f fromOffsets = new Vector3f();
        dir(12.0F, 220.0F, view);
        dir(s.pitchOffset(), s.yawOffset() + 180.0F, fromOffsets);
        q.transform(fromOffsets.x, fromOffsets.y, fromOffsets.z, fromOffsets);
        check("offsets reproduce the exact view direction (angle "
                + angleDeg(view, fromOffsets) + ")", angleDeg(view, fromOffsets) < 1.0E-3);

        // 零机体俯仰：与旧世界系语义逐角一致
        Quaternionf q0 = qLevel(200.0F, 0.0F);
        FreeLookSolver s2 = new FreeLookSolver();
        s2.begin(q0, 220.0F, 0.0F);                    // 纯偏航差 +20°
        check("yaw offset ~ +20 at level pitch (got " + s2.yawOffset() + ")",
                near(s2.yawOffset(), 20.0, 0.05));

        FreeLookSolver t = new FreeLookSolver();
        t.begin(q, 200.0F, -31.0F);                     // 纯俯仰差 −43°
        check("pitch offset ~ -43 (got " + t.pitchOffset() + ")",
                near(t.pitchOffset(), -43.0, 0.05));

        // 倒飞 180°：机体上轴指向世界下方（座舱盖朝地）；「朝世界下方看 80°」
        // = 透过座舱盖「机体轴抬头」，偏移应为 −80；世界偏航不变。
        Quaternionf inv = qLevel(0.0F, 0.0F);
        inv.rotateZ((float) Math.toRadians(180.0F));
        FreeLookSolver u = new FreeLookSolver();
        u.begin(inv, 0.0F, 80.0F);                     // 低头 80°（世界，朝地面）
        check("inverted: world-down view maps to body pitch offset -80 (got "
                        + u.pitchOffset() + ")",
                near(u.pitchOffset(), -80.0, 0.2));
        check("inverted: yaw offset ~ 0 (got " + u.yawOffset() + ")",
                near(u.yawOffset(), 0.0, 0.2));
    }

    /**
     * 压坡 90° 时纯偏航输入沿<b>翼展线</b>扫动：翼展线在世界系是竖直线，因此
     * 世界<b>俯仰</b>发生大幅扫动、世界<b>偏航恒定</b>（旧世界系路径纯偏航输入
     * 恰相反：俯仰恒 0、沿地平线扫）——这正是优化⑦要修的语义差。
     */
    private static void bodyFrameYawSweepsAlongWingWhenRolled() {
        section("body-frame: pure-yaw input sweeps along the wing line at 90 deg bank");
        Quaternionf q = qLevel(0.0F, 0.0F);
        q.rotateZ((float) Math.toRadians(90.0F));      // 滚转 90°：翼展线竖直
        FreeLookSolver s = new FreeLookSolver();
        s.begin(q, 0.0F, 0.0F);
        s.addMouse(60.0F, 0.0F);                       // 纯偏航「向右看」

        float pitchSweep = 0.0F;
        float yawNet = 0.0F;
        for (int i = 0; i < 300; i++) {
            FreeLookSolver.Result r = s.step(q, FRAME_60, false);
            pitchSweep += Math.abs(r.dPitch);
            yawNet += r.dYaw;
        }
        check("world pitch sweeps along the wing (accum " + pitchSweep + " deg)",
                pitchSweep > 20.0F);
        check("world yaw stays constant in the vertical sweep plane (net "
                + yawNet + " deg)", Math.abs(yawNet) < 0.5F);
        check("body pitch offset stays 0 for pure-yaw input (got " + s.pitchOffset() + ")",
                near(s.pitchOffset(), 0.0, 1.0E-4));
        check("body yaw offset converged to ~60 (got " + s.yawOffset() + ")",
                near(s.yawOffset(), 60.0, 0.1));
    }

    /**
     * 两层合成精确不变式（优化⑦的合同）：
     * <pre>
     *   跟随层：视线方向 ← q_new·q_prev⁻¹ · 视线方向   （CameraFollowSolver 同数学）
     *   自由层：视角 += step(q_new) 的增量
     *   不变式：视角 ≡ q·dir(pitchOff, yawOff+180°)
     * </pre>
     * 场景：连续滚转机动（120°/s）+ 两轮鼠标突发输入 + 后半程自动回中 +
     * 混合帧率（60fps 为主、间插 30fps 帧）。
     */
    private static void bodyFrameExactnessInvariant() {
        section("body-frame exactness: view == q*dir(offset) through rolling + mouse + centering");
        Quaternionf q = qLevel(30.0F, 8.0F);
        Quaternionf prevQ = new Quaternionf(q);
        Quaternionf conjQ = new Quaternionf();
        Quaternionf dq = new Quaternionf();
        Vector3f fwd = new Vector3f();
        Vector3f expect = new Vector3f();
        Vector3f actual = new Vector3f();

        FreeLookSolver s = new FreeLookSolver();
        s.begin(q, 30.0F, 8.0F);                        // 初始正对机头（零偏移）
        float viewYaw = 30.0F;
        float viewPitch = 8.0F;

        final float rollRateDegPerSec = 120.0F;
        double worst = 0.0;
        for (int i = 0; i < 240; i++) {
            float dt = (i % 17 == 0) ? FRAME_30 : FRAME_60;

            // ---- 跟随层：机体滚转增量旋转视线（与 CameraFollowSolver 同数学）----
            q.rotateZ((float) Math.toRadians(rollRateDegPerSec * dt));
            dir(viewPitch, viewYaw, fwd);
            conjQ.set(prevQ);
            conjQ.conjugate();
            dq.set(q).mul(conjQ);
            dq.transform(fwd);
            viewYaw = FreeLookSolver.wrapDegrees(yawDeg(fwd));
            viewPitch = pitchDeg(fwd);
            prevQ.set(q);

            // ---- 鼠标突发输入 + 后半程自动回中 ----
            if (i == 20) {
                s.addMouse(50.0F, -20.0F);
            }
            if (i == 120) {
                s.addMouse(-80.0F, 30.0F);
            }
            boolean autoCenter = i > 150;

            // ---- 自由层：施加增量 ----
            FreeLookSolver.Result r = s.step(q, dt, autoCenter);
            viewYaw = FreeLookSolver.wrapDegrees(viewYaw + r.dYaw);
            viewPitch = Math.max(-90.0F, Math.min(90.0F, viewPitch + r.dPitch));

            // ---- 不变式 ----
            dir(s.pitchOffset(), s.yawOffset() + 180.0F, expect);
            q.transform(expect.x, expect.y, expect.z, expect);
            dir(viewPitch, viewYaw, actual);
            worst = Math.max(worst, angleDeg(actual, expect));
        }
        check("view == q*dir(offset) through 4s rolling maneuver (worst "
                + worst + " deg)", worst < 0.05);
    }

    /** 机体轴俯仰钳制：巨量俯仰输入的偏移被钳在 ±87°（离机体天顶 3°）。 */
    private static void bodyFramePitchClamp() {        section("body-frame pitch offset clamped to +/-87");
        Quaternionf q = qLevel(0.0F, 0.0F);
        FreeLookSolver s = new FreeLookSolver();
        s.begin(q, 0.0F, 0.0F);
        s.addMouse(0.0F, 400.0F);                      // 想一直抬头
        for (int i = 0; i < 120; i++) {
            s.step(q, FRAME_60, false);
        }
        check("pitch offset clamped at 87 (got " + s.pitchOffset() + ")",
                near(s.pitchOffset(), 87.0, 0.01));
        s.addMouse(0.0F, -800.0F);                      // 再想一直低头
        for (int i = 0; i < 120; i++) {
            s.step(q, FRAME_60, false);
        }
        check("pitch offset clamped at -87 (got " + s.pitchOffset() + ")",
                near(s.pitchOffset(), -87.0, 0.01));
    }

    /**
     * 极点保护：视线接近世界竖直时，头部偏移的微小动画不得被 yaw 反解放大成乱甩。
     * 机体抬头至 −89°、视线沿机头，连续注入 0.2°/帧偏航——世界方向几乎不变。
     */
    private static void poleGuardStopsYawBleed() {
        section("pole guard: head-turn deltas near the world pole do not spin the view");
        Quaternionf q = qLevel(0.0F, -89.0F);
        FreeLookSolver s = new FreeLookSolver();
        s.begin(q, 0.0F, -89.0F);
        float worstYaw = 0.0F;
        boolean finite = true;
        for (int i = 0; i < 10; i++) {
            s.addMouse(0.2F, 0.0F);
            FreeLookSolver.Result r = s.step(q, FRAME_60, false);
            worstYaw = Math.max(worstYaw, Math.abs(r.dYaw));
            finite &= Float.isFinite(r.dYaw) && Float.isFinite(r.dPitch);
        }
        check("all deltas finite", finite);
        check("no yaw bleed at the pole (worst |dYaw|=" + worstYaw + ")", worstYaw < 0.01F);
    }

    // ------------------------------------------------------------------ 机体轴用例的数学工具

    /**
     * 平飞姿态（机体→世界，MC 相机系约定）：
     * {@code q = Ry(-(yaw+180))·Rx(-pitch)}，满足 {@code q·(0,0,-1)} = MC 方向公式。
     */
    private static Quaternionf qLevel(float yawDeg, float pitchDeg) {
        return new Quaternionf()
                .rotationY((float) Math.toRadians(-(yawDeg + 180.0F)))
                .rotateX((float) Math.toRadians(-pitchDeg));
    }

    /** MC 方向公式（度，与被测类同约定）：{@code (-cosP*sinY, -sinP, cosP*cosY)}。 */
    private static void dir(float pitchDeg, float yawDeg, Vector3f dest) {
        float p = (float) Math.toRadians(pitchDeg);
        float y = (float) Math.toRadians(yawDeg);
        float cp = (float) Math.cos(p);
        dest.set(-cp * (float) Math.sin(y), -(float) Math.sin(p), cp * (float) Math.cos(y));
    }

    /** 由方向反解 MC 偏航角（度）。 */
    private static float yawDeg(Vector3f dir) {
        return (float) Math.toDegrees(Math.atan2(-dir.x, dir.z));
    }

    /** 由方向反解 MC 俯仰角（度，正 = 低头）。 */
    private static float pitchDeg(Vector3f dir) {
        return (float) -Math.toDegrees(Math.asin(Math.max(-1.0F, Math.min(1.0F, dir.y))));
    }

    /** 两单位方向之间的夹角（度）。 */
    private static double angleDeg(Vector3f a, Vector3f b) {
        double dot = Math.max(-1.0, Math.min(1.0, a.dot(b)));
        return Math.toDegrees(Math.acos(dot));
    }

    // ------------------------------------------------------------------ 工具

    private static boolean near(double a, double b, double tol) {
        return Math.abs(a - b) <= tol;
    }

    /**
     * 自由视角键按住（autoCenter=false）：偏移完全不衰减，可 360° 持续环视。
     * 这是「按住左 Alt 看六点」的核心语义 —— 若这里衰减，视线会自己漂回机头。
     */
    private static void freeLookHoldKeepsOffset() {
        section("free-look hold: offset never decays (autoCenter=false)");
        FreeLookSolver s = new FreeLookSolver();
        s.begin(0.0F, 0.0F);
        s.addMouse(170.0F, -40.0F);
        for (int i = 0; i < 240; i++) {          // 4 s
            s.step(0.0F, FRAME_60, false);
        }
        check("yaw offset preserved near 170 (got " + s.yawOffset() + ")",
                Math.abs(s.yawOffset() - 170.0F) < 0.5F);
        check("pitch offset preserved near -40 (got " + s.pitchOffset() + ")",
                Math.abs(s.pitchOffset() + 40.0F) < 0.5F);
    }

    /**
     * 松开自由视角键：快回中（{@link FreeLookSolver#CENTER_TAU_FAST}）必须在
     * 0.8 s 的回中窗口内把偏移收敛到 1° 以内 —— 对应 {@code JetCameraFollower}
     * 的 {@code FAST_RECENTER_WINDOW_NANOS}，两处常量语义一致。
     */
    private static void fastRecenterConvergesWithinWindow() {
        section("fast recenter converges within 0.8 s window");
        FreeLookSolver s = new FreeLookSolver();
        s.begin(0.0F, 0.0F);
        s.addMouse(150.0F, 30.0F);
        for (int i = 0; i < 120; i++) {          // 先环视 2 s
            s.step(0.0F, FRAME_60, false);
        }
        float before = Math.abs(s.yawOffset());
        int frames = Math.round(0.8F / FRAME_60);  // 0.8 s 窗口
        for (int i = 0; i < frames; i++) {
            s.step(0.0F, FRAME_60, true, FreeLookSolver.CENTER_TAU_FAST);
        }
        check("started far from nose (got " + before + ")", before > 100.0F);
        check("yaw within 1 deg after window (got " + s.yawOffset() + ")",
                Math.abs(s.yawOffset()) < 1.0F);
        check("pitch within 1 deg after window (got " + s.pitchOffset() + ")",
                Math.abs(s.pitchOffset()) < 1.0F);
    }

    /** 快回中必须显著快于默认回中（同一 0.8 s 窗口内剩余偏移更小）。 */
    private static void fastRecenterFasterThanDefault() {
        section("fast recenter is faster than default tau");
        int frames = Math.round(0.8F / FRAME_60);

        FreeLookSolver fast = new FreeLookSolver();
        fast.begin(0.0F, 0.0F);
        fast.addMouse(150.0F, 0.0F);
        for (int i = 0; i < 120; i++) {
            fast.step(0.0F, FRAME_60, false);
        }
        for (int i = 0; i < frames; i++) {
            fast.step(0.0F, FRAME_60, true, FreeLookSolver.CENTER_TAU_FAST);
        }

        FreeLookSolver slow = new FreeLookSolver();
        slow.begin(0.0F, 0.0F);
        slow.addMouse(150.0F, 0.0F);
        for (int i = 0; i < 120; i++) {
            slow.step(0.0F, FRAME_60, false);
        }
        for (int i = 0; i < frames; i++) {
            slow.step(0.0F, FRAME_60, true, FreeLookSolver.CENTER_TAU);
        }

        check("fast residual (" + fast.yawOffset() + ") < slow residual ("
                        + slow.yawOffset() + ")",
                Math.abs(fast.yawOffset()) < Math.abs(slow.yawOffset()) * 0.2F);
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

    private FreeLookSolverTest() {
    }
}
