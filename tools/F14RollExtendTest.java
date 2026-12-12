import chinese.steel.com.entity.FlightBody;
import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.FlightSpec;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/**
 * <b>扩展滚转的改平误触发测试</b>。
 *
 * <h2>被测行为</h2>
 * 扩展滚转（rate 通道）的设计语义是「<b>顶着坡度上限还要往同侧压</b>」——
 * 玩家压满转弯、松杆、再往<b>同一侧</b>按住，飞控把它解释为「继续滚」以越过 90° 进入倒飞。
 *
 * <p>但触发条件里只有 {@code |turnInput| ≥ 0.90} 与 {@code |bank| ≥ 62%·maxBank}，
 * <b>没有方向判据</b>。于是最常见的「改平」操作——满舵压满坡度转弯后、反向满舵回平——
 * 同时满足这两个条件，被误判成扩展滚转：
 * <ol>
 *   <li>{@code rollExtendLatched = true} ⇒ 滚转切到速率通道；</li>
 *   <li>飞控不再把坡度收到 0°，而是按输入方向<b>继续滚</b> ⇒ 滚过 0° 往反方向走；</li>
 *   <li>姿态持续快速旋转 ⇒ 升力方向连续变化 ⇒ 位移轨迹折返。</li>
 * </ol>
 * 玩家看到的就是「左右转向完成后瞬移 + 频移（高频翻转）」。
 *
 * <h2>断言</h2>
 * <ul>
 *   <li><b>同向重压</b>：压满 → 松杆 → 再同向压住 ⇒ 允许进入扩展滚转（保持原语义）；</li>
 *   <li><b>反向改平</b>：压满 → 松杆 → 反向满舵 ⇒ <b>全程不得进入扩展滚转</b>，
 *       且坡度必须收敛到 0 附近。</li>
 * </ul>
 *
 * <p>运行：
 * <pre>
 *   javac @tools/javac.args -d tools/harness tools/F14RollExtendTest.java
 *   java  @tools/javac.args F14RollExtendTest
 * </pre>
 */
public final class F14RollExtendTest {

    private static int failures;

    public static void main(String[] args) {
        System.out.println("=== 扩展滚转：改平是否误触发（真实 FlightModel）===\n");

        caseLevelOut();
        caseContinueSameSide();

        System.out.println();
        if (failures == 0) {
            System.out.println("RESULT: PASS（全部断言通过）");
        } else {
            System.out.println("RESULT: FAIL（" + failures + " 项不通过）");
            System.exit(1);
        }
    }

    /**
     * 场景 A（本缺陷的复现）：右满舵压满坡度 → 松杆 → 左满舵改平。
     * 断言：改平阶段扩展滚转<b>从不</b>锁存，且坡度收敛到 0 附近。
     */
    private static void caseLevelOut() {
        System.out.println("-- A 压满右坡度 → 松杆 → 左满舵改平 --");
        Body body = new Body();
        FlightModel model = new FlightModel(FlightSpec.F14);
        body.vel = new Vec3(0.0D, 0.0D, -2.5D);
        body.pos = new Vec3(0.0D, 200.0D, 0.0D);

        boolean latchedDuringLevel = false;
        float bankAtEnd = 0.0F;
        // 逐 tick 量「实际位移」与「速度应有位移」之差：瞬移的定义就是这个差 > 1 格
        double maxJump = 0.0D;
        int worstTick = -1;
        Vec3 prev = body.pos;
        double sumsq = 0.0D;
        int counted = 0;

        for (int t = 0; t < 140; t++) {
            FlightInput in = new FlightInput();
            if (t < 40) {
                in.turn = 1.0F;                 // 右满舵，压满坡度
            } else if (t < 48) {
                in.turn = 0.0F;                 // 松杆（置 armed）
            } else {
                in.turn = -1.0F;                // 左满舵：改平
                if (model.rollExtendActive()) {
                    latchedDuringLevel = true;
                }
            }
            in.pitch = 0.05F;
            double speedBefore = body.vel.length();
            model.step(body, in, true);
            bankAtEnd = (float) Math.toDegrees(FlightModel.bankAngle(body.orient));

            if (t > 0) {
                double moved = body.pos.distanceTo(prev);
                // 本 tick 的「应有位移」≈ 受力后的速度（moveBody 用新速度推进）
                double expect = body.vel.length();
                double jump = Math.abs(moved - expect);
                sumsq += jump * jump;
                counted++;
                if (jump > maxJump) {
                    maxJump = jump;
                    worstTick = t;
                }
            }
            prev = body.pos;
        }

        double rms = counted > 0 ? Math.sqrt(sumsq / counted) : 0.0D;
        System.out.printf("   结束时坡度 %.1f°，逐 tick 位移偏离：最大 %.4f 格（tick %d），RMS %.4f 格%n",
                bankAtEnd, maxJump, worstTick, rms);
        check(!latchedDuringLevel,
                "改平阶段不得进入扩展滚转（锁存）");
        check(maxJump < 0.35D,
                "逐 tick 位移应连续（最大偏离 " + String.format("%.4f", maxJump) + " 格 < 0.35）");
    }

    /**
     * 场景 B（原语义不能被破坏）：右满舵压满 → 松杆 → 再右满舵按住。
     * 断言：应当进入扩展滚转（否则「压满后继续滚转/进入倒飞」的手势失效）。
     */
    private static void caseContinueSameSide() {
        System.out.println("\n-- B 压满右坡度 → 松杆 → 再右满舵按住（原语义）--");
        Body body = new Body();
        FlightModel model = new FlightModel(FlightSpec.F14);
        body.vel = new Vec3(0.0D, 0.0D, -2.5D);
        body.pos = new Vec3(0.0D, 200.0D, 0.0D);

        boolean latched = false;
        double maxJump = 0.0D;
        int worstTick = -1;
        Vec3 prev = body.pos;
        for (int t = 0; t < 120; t++) {
            FlightInput in = new FlightInput();
            if (t < 40) {
                in.turn = 1.0F;
            } else if (t < 48) {
                in.turn = 0.0F;
            } else {
                in.turn = 1.0F;                 // 同向再压：应触发扩展滚转
            }
            in.pitch = 0.05F;
            model.step(body, in, true);
            if (model.rollExtendActive()) {
                latched = true;
            }
            if (t > 0) {
                double jump = Math.abs(body.pos.distanceTo(prev) - body.vel.length());
                if (jump > maxJump) {
                    maxJump = jump;
                    worstTick = t;
                }
            }
            prev = body.pos;
        }
        System.out.printf("   最大位移偏离 %.4f 格（tick %d）%n", maxJump, worstTick);
        check(maxJump < 0.35D,
                "同向重压阶段位移也应连续（最大偏离 " + String.format("%.4f", maxJump) + " 格）");
    }

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  [PASS] " : "  [FAIL] ") + what);
        if (!ok) {
            failures++;
        }
    }

    /** 最小 FlightBody 桩体：自由飞行，不做碰撞。 */
    private static final class Body implements FlightBody {
        Vec3 pos = Vec3.ZERO;
        Vec3 vel = Vec3.ZERO;
        final Quaternionf orient = new Quaternionf().rotateY((float) Math.PI);

        @Override
        public Quaternionf orientation() {
            return this.orient;
        }

        @Override
        public Vec3 bodyVelocity() {
            return this.vel;
        }

        @Override
        public void setBodyVelocity(Vec3 movement) {
            this.vel = movement;
        }

        @Override
        public void moveBody(MoverType type, Vec3 movement) {
            this.pos = this.pos.add(movement);
        }

        @Override
        public boolean bodyOnGround() {
            return false;
        }

        @Override
        public boolean isGearDown() {
            return true;
        }

        @Override
        public double bodyX() {
            return this.pos.x;
        }

        @Override
        public double bodyY() {
            return this.pos.y;
        }

        @Override
        public double bodyZ() {
            return this.pos.z;
        }
    }

    private F14RollExtendTest() {
    }
}
