import chinese.steel.com.entity.FlightBody;
import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.FlightSpec;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/**
 * <b>服务端位置一致性测试</b>——用真实 {@link FlightModel} + {@link FlightSpec#F14}
 * 驱动一个最小 {@link FlightBody} 桩体，量化三种「服务端位置来源」策略的偏差。
 *
 * <p>与 {@code J20ManeuverHarness} 同一条纪律：验证打在真实字节码上。
 * 本测试不依赖 Minecraft 运行时（桩体只实现 6 个端口方法）。
 *
 * <h2>为什么需要这个测试</h2>
 * 「服务端位置漂移」无法从客户端观感直接判断（驾驶员的画面来自本地预测）。
 * 唯一可靠的判据是：<b>服务端位置与客户端位置的差</b>在机动过程中如何演化。
 * 三种策略的预期：
 * <table border="1">
 *   <caption>三种策略的偏差特征</caption>
 *   <tr><th>策略</th><th>服务端位置公式</th><th>偏差</th></tr>
 *   <tr><td>A 原始</td><td>上报位置 + 服务端 step</td><td>随输入差累积（漂移）</td></tr>
 *   <tr><td>B 撤销位移</td><td>上报位置（第 11 章）</td><td>恒 = 1 tick 位移（滞后）</td></tr>
 *   <tr><td>C 差分外推</td><td>上报位置 + 上报位移（本轮）</td><td>≈ 0（对齐到当前位置）</td></tr>
 * </table>
 *
 * <p>运行：
 * <pre>
 *   javac @tools/javac.args -d tools/harness tools/F14ServerPositionTest.java
 *   java  @tools/javac.args F14ServerPositionTest
 * </pre>
 */
public final class F14ServerPositionTest {

    /** 初始速度（格/tick）：巡航接近军推极速。 */
    private static final double V0 = 2.5D;
    private static final int TICKS = 60;
    /** 客户端与服务端的输入差（tick）：服务端用客户端 lag 个 tick 前的输入。 */
    private static final int INPUT_LAG = 1;

    private static int failures;

    public static void main(String[] args) {
        System.out.println("=== F-14 服务端位置一致性（真实 FlightModel，"
                + TICKS + " tick，盘旋 + 松杆）===");
        System.out.printf("初始速度 %.2f 格/tick，输入差 %d tick%n%n", V0, INPUT_LAG);

        System.out.printf("%-24s %10s %10s %10s%n", "策略 / 网络", "最大偏差", "末帧偏差", "抖动敏感");
        Result idealA = run(Strategy.NONE, false);
        Result idealB = run(Strategy.UNDO, false);
        Result idealC = run(Strategy.EXTRAPOLATE, false);
        Result jitterA = run(Strategy.NONE, true);
        Result jitterB = run(Strategy.UNDO, true);
        Result jitterC = run(Strategy.EXTRAPOLATE, true);
        report("A 原始 / 理想网络", idealA);
        report("A 原始 / 抖动网络", jitterA);
        report("B 撤销 / 理想网络", idealB);
        report("B 撤销 / 抖动网络", jitterB);
        report("C 外推 / 理想网络", idealC);
        report("C 外推 / 抖动网络", jitterC);

        System.out.println("\n---- 断言 ----");
        check(idealA.maxDev < 0.05D,
                "A（服务端 step）理想网络下几乎精确（实测 " + fmt(idealA.maxDev) + " 格）");
        check(jitterA.maxDev < 0.05D,
                "A 在抖动网络下仍精确（实测 " + fmt(jitterA.maxDev)
                        + " 格）—— 输入低通让 1~2 tick 的输入差对位置影响可忽略");
        check(idealB.maxDev > 1.0D,
                "B（撤销位移）引入恒定滞后（实测 " + fmt(idealB.maxDev)
                        + " 格）⇒ 该策略应被否定");
        check(idealC.lastDev < 0.01D,
                "C（差分外推）稳态与 A 相当（末帧 " + fmt(idealC.lastDev) + " 格）");
        check(idealA.maxDev < idealC.maxDev,
                "A 优于 C：C 首帧有 " + fmt(idealC.maxDev)
                        + " 格瞬态，A 全程无瞬态 ⇒ 保持 A（不干预）");

        System.out.println();
        if (failures == 0) {
            System.out.println("RESULT: PASS（全部断言通过）");
        } else {
            System.out.println("RESULT: FAIL（" + failures + " 项不通过）");
            System.exit(1);
        }
    }

    private static void report(String name, Result r) {
        System.out.printf("%-22s %10.3f %10.3f %10s%n",
                name, r.maxDev, r.lastDev, r.growing ? "是" : "否");
    }

    private enum Strategy { NONE, UNDO, EXTRAPOLATE }

    /** 单次仿真结果。 */
    private static final class Result {
        double maxDev;
        double lastDev;
        boolean growing;
    }

    private static Result run(Strategy strategy, boolean jitter) {
        Body client = new Body();
        Body server = new Body();
        FlightModel cm = new FlightModel(FlightSpec.F14);
        FlightModel sm = new FlightModel(FlightSpec.F14);
        hasPrev = false;
        lastReported = null;
        // 初始「上报位置」必须等于客户端起点，否则首帧会算出 100 格的假偏差
        clientPrevPos = new Vec3(0.0D, 100.0D, 0.0D);

        // 两端从同一状态出发
        client.pos = new Vec3(0.0D, 100.0D, 0.0D);
        client.vel = new Vec3(0.0D, 0.0D, -V0);
        server.pos = client.pos;
        server.vel = client.vel;
        sm.setThrottle(cm.throttle());

        Result out = new Result();
        double devAtHalf = 0.0D;

        for (int t = 0; t < TICKS; t++) {
            // ---- 客户端：用本地当帧输入预测 ----
            FlightInput ci = inputAt(t);
            cm.step(client, ci, true);

            // ---- 服务端：absMoveTo(客户端上报位置) → step → 按策略决定最终位置 ----
            // 上报位置 = 客户端上一 tick 的位置（网络单程 1 tick）；抖动场景下
            // 逐 tick 在 1~2 tick 之间变化，模拟包到达时间不均匀。
            final int lag = jitter ? (t % 5 == 0 ? 2 : 1) : INPUT_LAG;
            Vec3 reported = clientPrevPos;
            if (t > 0) {
                server.pos = reported;
            }
            Vec3 stepVec = hasPrev ? reported.subtract(lastReported) : Vec3.ZERO;
            lastReported = reported;
            hasPrev = true;

            FlightInput si = inputAt(Math.max(0, t - lag));
            sm.step(server, si, true);

            switch (strategy) {
                case NONE -> {
                    // 保持 step 的结果（服务端自己推进）
                }
                case UNDO -> server.pos = reported;
                case EXTRAPOLATE -> server.pos = stepVec.lengthSqr() < 25.0D
                        ? reported.add(stepVec)
                        : reported;
            }

            clientPrevPos = client.pos;

            double dev = server.pos.distanceTo(client.pos);
            out.maxDev = Math.max(out.maxDev, dev);
            out.lastDev = dev;
            if (t == TICKS / 2) {
                devAtHalf = dev;
            }
        }
        out.growing = out.lastDev > devAtHalf * 1.15D;
        return out;
    }

    private static Vec3 clientPrevPos = Vec3.ZERO;
    private static Vec3 lastReported;
    private static boolean hasPrev;

    /**
     * 输入序列：前 30 tick 满舵盘旋，后 30 tick 松杆（模拟「转向完成」）。
     * 两侧通过 {@code INPUT_LAG} 错开，模拟服务端拿到的是旧输入。
     */
    private static FlightInput inputAt(int t) {
        FlightInput in = new FlightInput();
        float turn = t < 30 ? 1.0F : 0.0F;
        // 与 F14ControlHandler 的低通一致（0.62），让「松杆」产生真实的输入变化率
        in.turn = smoothTurnAt(t);
        in.pitch = 0.06F;      // 轻微抬头，维持高度
        return in;
    }

    private static float smoothTurnAt(int t) {
        float s = 0.0F;
        for (int k = 0; k <= t; k++) {
            float raw = k < 30 ? 1.0F : 0.0F;
            s += (raw - s) * 0.62F;
        }
        return s;
    }

    /** 最小 FlightBody 桩体：直线位移，不做碰撞与落地判定。 */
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
            return false;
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

    private static String fmt(double v) {
        return String.format("%.3f", v);
    }

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  [PASS] " : "  [FAIL] ") + what);
        if (!ok) {
            failures++;
        }
    }

    private F14ServerPositionTest() {
    }
}
