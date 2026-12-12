import chinese.steel.com.client.camera.CockpitRollSolver;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * CockpitRollSolver 的零依赖验证 harness（不使用 JUnit、不需要 Minecraft 运行时）。
 *
 * <h2>正确性判据（独立推导，不是复述实现）</h2>
 * 设机体坡度 φ（右滚为正，模型绕 +Z 转 −φ），ψ 为视线相对机头的偏航偏移。
 * 机体上方在相机空间为
 * <pre>
 *   u_cam = (−sin α·cos ψ , cos α , sin α·sin ψ)     其中 α = −φ
 * </pre>
 * 于是 {@code roll = atan2(u_cam.x, u_cam.y)} 满足闭式规律
 * <b>{@code tan(roll) = tan(φ)·cos(ψ)}</b>。它给出三个可独立断言的推论：
 * <ol>
 *   <li>{@code roll(ψ=0) = φ}（正视机头时读数等于坡度）；</li>
 *   <li>{@code roll(ψ+180) = −roll(ψ)}（看向正后方时<b>镜像取反</b> —— 这是物理正确的，
 *       因为横滚轴与视线反向；<b>不是</b> bug）；</li>
 *   <li>{@code roll(ψ=90° 或 270°) = 0}（横滚轴垂直于视线时，视线本身不倾斜）。</li>
 * </ol>
 *
 * <h2>被钉住的旧缺陷（用户反馈：第一人称「转头看向后方」时很不舒服）</h2>
 * 旧实现用 swing-twist 的 {@code (z,w)} 分量提取横滚，其正确性依赖因子 {@code cos(ψ/2)}：
 * <ul>
 *   <li>ψ 越过 180° 时该因子变号 ⇒ 角度整体偏移 180°（<b>地平线瞬间翻转</b>）；</li>
 *   <li>恰好 180° 时 z 与 w 同时为 0 ⇒ 旧判据 {@code zz²+ww² > 1e-8} 失败 ⇒
 *       <b>横滚彻底消失</b>。</li>
 * </ul>
 * 两者都会让上表的闭式规律明显不成立，因此下面的 law 断言就是该缺陷的回归测试。
 *
 * <h2>运行方式</h2>
 * 见 {@code tools/run-camera-tests.sh}。
 */
public final class CockpitRollSolverTest {

    private static final float D2R = (float) (Math.PI / 180.0D);
    /** 机体水平、机头朝 +Z 时的姿态（MC yaw = 0）。 */
    private static final Quaternionf LEVEL_YAW0 = new Quaternionf().rotateY((float) Math.PI);

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        System.out.println("CockpitRollSolver harness");

        levelFlightHasNoRoll();
        matchesClosedFormLaw();
        mirrorRuleLookingBack();
        perpendicularLookHasNoTilt();
        continuousAcrossFullSweep();
        invertedFlight();
        degenerateLookAlongBodyUpIsNaN();
        bodyUpEndsUpAtScreenUp();
        rollMustBeAppliedInViewSpace();
        invertedComfortBlend();

        System.out.println();
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------------------ 用例

    private static void levelFlightHasNoRoll() {
        section("level flight -> zero roll for every look angle");
        float worst = 0.0F;
        for (int psi = 0; psi < 360; psi += 10) {
            worst = Math.max(worst, Math.abs(roll(plane(0.0F), psi)));
        }
        check("|roll| < 0.01 for all psi (worst " + worst + ")", worst < 0.01F);
    }

    /** 核心回归：必须满足 tan(roll) = tan(φ)·cos(ψ)。 */
    private static void matchesClosedFormLaw() {
        section("REGRESSION: matches tan(roll) = tan(bank) * cos(psi)");
        float worst = 0.0F;
        String worstAt = "";
        for (float bank : new float[] {10.0F, 25.0F, 45.0F, 60.0F}) {
            Quaternionf plane = plane(-bank);
            for (int psi = 0; psi < 360; psi += 5) {
                float expected = (float) Math.toDegrees(
                        Math.atan(Math.tan(bank * D2R) * Math.cos(psi * D2R)));
                float actual = roll(plane, psi);
                float err = Math.abs(wrap(actual - expected));
                if (err > worst) {
                    worst = err;
                    worstAt = "bank=" + bank + " psi=" + psi + " got " + actual
                            + " expected " + expected;
                }
            }
        }
        check("worst deviation " + worst + " deg < 0.2 (" + worstAt + ")", worst < 0.2F);
    }

    private static void mirrorRuleLookingBack() {
        section("mirror rule when looking backward");
        for (float bank : new float[] {15.0F, 40.0F, 75.0F}) {
            Quaternionf plane = plane(-bank);
            for (int psi = 0; psi < 180; psi += 15) {
                float front = roll(plane, psi);
                float back = roll(plane, psi + 180);
                check("bank " + bank + " psi " + psi + ": back == -front ("
                                + back + " vs " + front + ")",
                        near(wrap(back + front), 0.0, 0.05));
            }
        }
        // 用户反馈的具体位置：正后方读数必须是 -φ，而不是 0（旧实现）或 +φ
        float at180 = roll(plane(-30.0F), 180);
        check("exactly psi=180 reads -30, not 0 and not +30 (got " + at180 + ")",
                near(at180, -30.0F, 0.5F));
    }

    private static void perpendicularLookHasNoTilt() {
        section("bank axis perpendicular to the view -> no screen tilt");
        Quaternionf plane = plane(-30.0F);
        check("psi=90 reads ~0 (got " + roll(plane, 90) + ")", near(roll(plane, 90), 0.0, 0.2));
        check("psi=270 reads ~0 (got " + roll(plane, 270) + ")", near(roll(plane, 270), 0.0, 0.2));
    }

    private static void continuousAcrossFullSweep() {
        section("continuity while turning the view all the way around (twice)");
        Quaternionf plane = plane(-25.0F);
        float prev = roll(plane, 0.0F);
        float worst = 0.0F;
        for (int psi = 2; psi <= 720; psi += 2) {
            float now = roll(plane, psi);
            worst = Math.max(worst, Math.abs(wrap(now - prev)));
            prev = now;
        }
        // 闭式规律的最大斜率 = tanφ = tan25° ≈ 0.466 °/°，2° 步长 ⇒ 上限约 0.94°
        check("max wrapped step < 1.2 deg over 2 deg sweep (got " + worst + ")", worst < 1.2F);
    }

    private static void invertedFlight() {
        section("inverted flight");
        for (int psi = 0; psi < 360; psi += 45) {
            float r = roll(plane(-180.0F), psi);
            check("180 deg bank at psi=" + psi + " reads +/-180 (got " + r + ")",
                    near(Math.abs(r), 180.0F, 0.5F));
        }
    }

    private static void degenerateLookAlongBodyUpIsNaN() {
        section("degenerate: looking straight up along body up");
        float up = CockpitRollSolver.rollDegrees(LEVEL_YAW0, 0.0F, 90.0F);
        check("returns NaN (got " + up + ")", Float.isNaN(up));
        float fwd = CockpitRollSolver.rollDegrees(LEVEL_YAW0, 0.0F, 0.0F);
        check("normal forward look is not NaN (got " + fwd + ")", !Float.isNaN(fwd));
    }

    /**
     * 语义性质（与实现公式无关）：施加返回角后，机体上方必须落在屏幕上方
     * （相机空间 x' ≈ 0 且 y' &gt; 0）。覆盖多种坡度、相机俯仰与观察方向。
     */
    private static void bodyUpEndsUpAtScreenUp() {
        section("property: after applying the roll, body-up lands on screen-up");
        boolean allOk = true;
        float worstX = 0.0F;
        int checked = 0;
        for (float bank : new float[] {-80.0F, -45.0F, -20.0F, 0.0F, 20.0F, 45.0F, 80.0F}) {
            for (float camPitch : new float[] {-60.0F, -30.0F, 0.0F, 30.0F, 60.0F}) {
                for (int psi = 0; psi < 360; psi += 30) {
                    Quaternionf plane = plane(bank);
                    // ⚠️ 读数与性质评估必须用**同一组**相机角度
                    float applied = CockpitRollSolver.rollDegrees(plane, psi, camPitch);
                    if (Float.isNaN(applied)) {
                        continue;
                    }
                    Vector3f uCam = bodyUpInCamera(plane, psi, camPitch);
                    double th = Math.toRadians(applied);
                    double x2 = uCam.x * Math.cos(th) - uCam.y * Math.sin(th);
                    double y2 = uCam.x * Math.sin(th) + uCam.y * Math.cos(th);
                    worstX = (float) Math.max(worstX, Math.abs(x2));
                    checked++;
                    if (Math.abs(x2) > 1.0E-3 || y2 <= 0.0) {
                        allOk = false;
                    }
                }
            }
        }
        check(checked + " combinations checked; body-up aligned (worst |x| = " + worstX + ")",
                allOk && checked > 100);
    }

    /**
     * 第三人称倒飞舒适因子：0~90° 保持完整随机体滚转；90°→180° smoothstep 收敛到 0。
     * 完全倒飞（180°）时因子为 0 ⇒ 显示横滚为 0，地平线正立、机身倒飞。
     */
    private static void invertedComfortBlend() {
        section("third-person inverted comfort: full roll until 90 deg, upright at 180 deg");
        check("upright -> 1 (got " + comfort(0.0F) + ")", near(comfort(0.0F), 1.0, 1.0E-4));
        check("knife-edge 90 -> 1 (got " + comfort(90.0F) + ")",
                near(comfort(90.0F), 1.0, 1.0E-4));
        check("inverted 180 -> 0 (got " + comfort(180.0F) + ")",
                near(comfort(180.0F), 0.0, 1.0E-4));

        float mid = comfort(135.0F);
        check("135 deg is in (0,1) (got " + mid + ")", mid > 0.05F && mid < 0.95F);

        boolean monotone = true;
        float worstStep = 0.0F;
        float prev = comfort(90.0F);
        for (int deg = 91; deg <= 180; deg++) {
            float now = comfort(deg);
            if (now > prev + 1.0E-5F) {
                monotone = false;
            }
            worstStep = Math.max(worstStep, prev - now);
            prev = now;
        }
        check("monotonic decrease over 90..180", monotone);
        check("smoothstep: per-degree step <= 0.03 (got " + worstStep + ")", worstStep < 0.03F);

        // 完全倒飞：solver 的 ±180 被因子 0 消掉 ⇒ 显示横滚 0（世界正立）
        float roll = CockpitRollSolver.rollDegrees(plane(-180.0F), 0.0F, 0.0F);
        float display = roll * comfort(180.0F);
        check("inverted display roll is 0 (solver " + roll + " -> " + display + ")",
                near(display, 0.0, 1.0E-3));

        // 倒飞 + 抬头 45°：机体上方的世界 Y 分量只有 −0.707（旧判据会算出 135°），
        // 但绕机头倾角仍是 180° ⇒ 因子必须为 0，否则地平线还会歪 90°。
        Quaternionf invertedPitched = plane(-180.0F)
                .mul(new Quaternionf().rotationX(45.0F * D2R));
        float pitched = CockpitRollSolver.invertedComfortFactor(invertedPitched);
        check("inverted + 45 deg pitch still -> 0 (got " + pitched + ")",
                near(pitched, 0.0, 1.0E-3));
    }

    /** 机体坡度对应的第三人称倒飞舒适因子（右滚/左滚对称）。 */
    private static float comfort(float bank) {
        return CockpitRollSolver.invertedComfortFactor(plane(-bank));
    }

    // ------------------------------------------------------------------ 工具

    /**
     * 施加顺序回归：横滚角是<b>相机空间</b>（绕视线轴）的量，必须排在相机
     * yaw/pitch 旋转<b>左侧</b>：{@code M = Rz(roll)·C}。
     *
     * <p>{@code PoseStack.mulPose} 只右乘，所以旧实现（在相机 mulPose 之后、
     * {@code prepareCullFrustum} 之前追加 {@code Axis.ZP}）实际得到 {@code C·Rz} ——
     * Rz 绕<b>世界 Z 轴</b>。两者只在 yaw=180 时碰巧一致；yaw=0 时符号相反
     * （{@code C = Ry(180)} 把世界 +Z 翻成 −Z），yaw=90/270 时轴都不共线。
     *
     * <p>本用例与 {@link CockpitRollSolver} 使用同一相机矩阵 C，复算两种顺序，
     * 断言只有相机空间顺序能让机体上方落到屏幕上方（|x|≈0、y&gt;0）。
     * 参考 {@code enjarai/do-a-barrel-roll}：roll 属于 {@code Camera} 自身的
     * {@code rotationYXZ(yaw,pitch,roll)}，从来不是世界系后乘。
     */
    private static void rollMustBeAppliedInViewSpace() {
        section("REGRESSION: roll is a view-space rotation (apply before camera yaw/pitch)");
        float worstView = 0.0F;
        float worstWorld = 0.0F;
        int checked = 0;
        for (float bank : new float[] {-60.0F, -30.0F, 30.0F, 60.0F}) {
            for (float yaw : new float[] {0.0F, 90.0F, 180.0F, 270.0F}) {
                Quaternionf plane = plane(-bank);
                float roll = CockpitRollSolver.rollDegrees(plane, yaw, 0.0F);
                if (Float.isNaN(roll)) {
                    continue;
                }
                Vector3f worldUp = plane.transform(0.0F, 1.0F, 0.0F, new Vector3f());
                Quaternionf cam = new Quaternionf().rotationX(0.0F)
                        .rotateY((yaw + 180.0F) * D2R);

                // 正确顺序：先相机变换到相机空间，再绕视线轴 +roll。
                Vector3f viewUp = cam.transform(new Vector3f(worldUp));
                rotateZ(viewUp, roll * D2R);

                // 旧实现：先在世界系绕 +Z 转 roll，再乘相机旋转。
                Vector3f worldOrderUp = rotateZ(new Vector3f(worldUp), roll * D2R);
                cam.transform(worldOrderUp);

                worstView = Math.max(worstView, Math.abs(viewUp.x));
                worstWorld = Math.max(worstWorld, Math.abs(worldOrderUp.x));
                checked++;
            }
        }
        check(checked + " combos: view-space keeps body-up at screen-up (worst |x| = "
                + worstView + ")", checked == 16 && worstView < 1.0E-3F);
        check("world-space order visibly misaligns (worst |x| = "
                + worstWorld + " > 0.5)", worstWorld > 0.5F);
    }

    /** 相机空间绕视线轴（+Z）的 2D 旋转：x→y 逆时针。 */
    private static Vector3f rotateZ(Vector3f v, float radians) {
        float c = (float) Math.cos(radians);
        float s = (float) Math.sin(radians);
        float x = v.x * c - v.y * s;
        float y = v.x * s + v.y * c;
        return v.set(x, y, v.z);
    }

    /** 机体姿态：MC yaw 固定为 0（机头 +Z），模型绕 +Z 转 {@code modelRoll} 度。 */
    private static Quaternionf plane(float modelRoll) {
        return new Quaternionf(LEVEL_YAW0).mul(new Quaternionf().rotationZ(modelRoll * D2R));
    }

    /** 相机俯仰为 0 时的滚转读数。 */
    private static float roll(Quaternionf plane, float psi) {
        return CockpitRollSolver.rollDegrees(plane, psi, 0.0F);
    }

    /** 独立复算 u_cam，仅用于语义性质断言。 */
    private static Vector3f bodyUpInCamera(Quaternionf plane, float yawDeg, float pitchDeg) {
        Quaternionf cam = new Quaternionf().rotationX(pitchDeg * D2R)
                .rotateY((yawDeg + 180.0F) * D2R);
        Vector3f u = plane.transform(0.0F, 1.0F, 0.0F, new Vector3f());
        cam.transform(u);
        return u;
    }

    private static float wrap(float degrees) {
        float f = degrees % 360.0F;
        if (f >= 180.0F) {
            f -= 360.0F;
        }
        if (f < -180.0F) {
            f += 360.0F;
        }
        return f;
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

    private CockpitRollSolverTest() {
    }
}
