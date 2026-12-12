import chinese.steel.com.entity.FlightSpec;

/**
 * F-14 变后掠包线自检：直接读<b>真实</b> {@link FlightSpec#f14(float)} 的返回值，
 * 不做任何复述或重新推导。
 *
 * <p>与 {@code tools/J20ManeuverHarness} 同一条纪律：验证要打在真实实现上。
 * Python 参考模型只能验证「我们对物理的理解」，验证不了「代码里的物理」。
 *
 * <pre>
 *   javac @tools/javac.args -d tools/harness tools/F14SpecProbe.java
 *   java  @tools/javac.args -cp ... F14SpecProbe
 * </pre>
 *
 * 校验项：
 * <ol>
 *   <li><b>升力单调</b>：后掠角增大 ⇒ liftK 下降、升力线斜率下降；</li>
 *   <li><b>极速自洽</b>：平飞极速 = √(推力 / (dragK · cd0))，军推应落在 2.2~2.4、
 *       加力落在 2.85~3.05（项目速度带，见 {@link FlightSpec} 的 F-14 注释）；</li>
 *   <li><b>滚转折点</b>：57° 之前满权限、之后线性衰减（扰流板失效）；</li>
 *   <li><b>坡度-过载约束</b>：maxBankDeg 所需过载 1/cosφ ≤ maxLoadFactor。</li>
 * </ol>
 */
public final class F14SpecProbe {

    private static int failures;

    public static void main(String[] args) {
        System.out.println("=== F-14 变后掠包线自检（真实 FlightSpec 字节码）===\n");
        System.out.printf("%6s %9s %8s %8s %8s%n",
                "sweep", "liftK", "liftSlope", "rollMax", "nMax");
        for (float sweep : new float[]{20.0F, 30.0F, 40.0F, 50.0F, 57.0F, 62.0F, 68.0F, 75.0F}) {
            FlightSpec s = FlightSpec.f14(sweep);
            FlightSpec.Aero a = s.aero();
            FlightSpec.Limits l = s.limits();
            FlightSpec.Handling h = s.handling();
            System.out.printf("%6.1f %9.4f %8.3f %8.3f %8.2f%n",
                    sweep, a.liftK(), a.liftSlope(),
                    h.rateRollMax(), l.maxLoadFactor());
        }

        System.out.println("\n---- 平飞极速（反解 √(T/(dragK·cd0))）----");
        System.out.printf("%6s %9s %9s %9s%n", "sweep", "milV", "abV", "abMult");
        for (float sweep : new float[]{20.0F, 44.0F, 68.0F}) {
            FlightSpec s = FlightSpec.f14(sweep);
            FlightSpec.Aero a = s.aero();
            double mil = Math.sqrt(a.maxThrust() / (a.dragK() * a.cd0()));
            double ab = Math.sqrt(a.maxThrust() * a.abThrustMult() / (a.dragK() * a.cd0()));
            System.out.printf("%6.1f %9.3f %9.3f %9.2f%n", sweep, mil, ab, a.abThrustMult());
            check(mil > 2.10D && mil < 2.45D, "军推极速在 2.10~2.45 带内 @" + sweep + "°");
            check(ab > 2.80D && ab < 3.10D, "加力极速在 2.80~3.10 带内 @" + sweep + "°");
            check(ab <= a.maxSpeed() + 0.02D, "加力极速不超过 maxSpeed 钳制 @" + sweep + "°");
        }

        System.out.println("\n---- 地面滑跑平衡速度（决定「能不能抬轮」）----");
        {
            FlightSpec s = FlightSpec.f14(20.0F);
            FlightSpec.Aero a = s.aero();
            FlightSpec.Ground g = s.ground();
            // T·thrustScale = dragK·v²·cd0 + (1−frictionRoll)·v
            // → A·v² + B·v + C = 0
            double A = a.dragK() * a.cd0();
            double B = 1.0 - g.frictionRoll();
            double vMil = (-B + Math.sqrt(B * B + 4.0 * A * a.maxThrust() * g.thrustScale()))
                    / (2.0 * A);
            double tAb = a.maxThrust() * a.abThrustMult() * g.thrustScale();
            double vAb = (-B + Math.sqrt(B * B + 4.0 * A * tAb)) / (2.0 * A);
            System.out.printf("  军推 %.3f   加力 %.3f   VR %.3f   离地 %.3f%n",
                    vMil, vAb, g.rotateSpeed(), g.liftOffSpeed());
            check(vMil > g.rotateSpeed() * 1.10D,
                    "军推滑跑平衡速度 > VR×1.10（不开加力也能达到抬轮速度）");
            check(vAb > g.rotateSpeed() * 1.35D, "加力平衡速度 > VR×1.35");
            check(g.rotateFullSpeed() > g.rotateSpeed(), "抬满角速度 > 起始抬轮速度");
        }

        System.out.println("\n---- 单调性（20° → 68°）----");
        FlightSpec lo = FlightSpec.f14(20.0F);
        FlightSpec hi = FlightSpec.f14(68.0F);
        check(hi.aero().liftK() < lo.aero().liftK(), "升力系数随后掠下降");
        check(hi.handling().rateRollMax() <= lo.handling().rateRollMax(), "滚转率随后掠不升");
        check(hi.limits().maxLoadFactor() < lo.limits().maxLoadFactor(), "过载上限随后掠收紧");

        System.out.println("\n---- 滚转折点（57° 扰流板失效）----");
        float before = FlightSpec.f14(56.5F).handling().rateRollMax();
        float at = FlightSpec.f14(57.0F).handling().rateRollMax();
        float after = FlightSpec.f14(60.0F).handling().rateRollMax();
        System.out.printf("  56.5° = %.2f   57° = %.2f   60° = %.2f   68° = %.2f%n",
                before, at, after, hi.handling().rateRollMax());
        check(Math.abs(before - FlightSpec.F14_ROLL_MIN_SWEEP) < 0.01F,
                "57° 之前保持满权限 " + FlightSpec.F14_ROLL_MIN_SWEEP);
        check(after < before && after > hi.handling().rateRollMax(), "57° 之后单调衰减");

        System.out.println("\n---- 坡度-过载约束（1/cosφ ≤ nMax）----");
        for (float sweep : new float[]{20.0F, 68.0F}) {
            FlightSpec s = FlightSpec.f14(sweep);
            double need = 1.0D / Math.cos(Math.toRadians(s.handling().maxBankDeg()));
            System.out.printf("  %4.0f° 坡度 %4.1f° 需 %.2fG，上限 %.2fG%n",
                    sweep, s.handling().maxBankDeg(), need, s.limits().maxLoadFactor());
            check(need <= s.limits().maxLoadFactor() + 0.01D, "坡度不超出过载上限 @" + sweep + "°");
        }

        System.out.println("\n---- 端点钳制 ----");
        check(FlightSpec.f14(0.0F) == FlightSpec.F14, "低于 20° 钳到展开表（同一实例）");
        check(FlightSpec.f14(90.0F) == FlightSpec.F14_SWEPT, "高于 68° 钳到后掠表（同一实例）");

        System.out.println();
        if (failures == 0) {
            System.out.println("RESULT: PASS（全部校验通过）");
        } else {
            System.out.println("RESULT: FAIL（" + failures + " 项不通过）");
            System.exit(1);
        }
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            failures++;
            System.out.println("  [FAIL] " + what);
        }
    }

    private F14SpecProbe() {
    }
}
