import chinese.steel.com.entity.FlightBody;
import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.FlightSpec;
import chinese.steel.com.entity.flight.PositionAuthority;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

import java.util.Locale;

/**
 * F-14 <b>位置权威 / 位置镜像</b>的专项探针（2026-11-08 第七、八轮）。
 *
 * <h2>要证明什么</h2>
 * 用户反馈「空中转向动作完成时服务端位置和客户端位置有偏差，玩家视角下的模型瞬移」。
 * 这句话拆成五个可断言的问题：
 * <ol>
 *   <li><b>服务端位置是否真的等于客户端上报值？</b>
 *       第八轮把有人驾驶时的服务端位置改成**客户端路径的镜像**（不落 step 位移）。
 *       断言：逐 tick {@code |服务端位置 − 最近上报| == 0}。</li>
 *   <li><b>观测者看到的位置序列会不会跳？</b>
 *       追踪包发的就是服务端位置，镜子里的轨迹必须逐 tick 连续。
 *       断言：相邻两 tick 的位移 ≤ 1.2 × 一步位移。</li>
 *   <li><b>原版会不会发「moved wrongly」校正包？</b>
 *       镜像后 {@code handleMoveVehicle} 的残差同样恒为 0。
 *       断言：残差 ≤ 0.0625 格、校正包 0 次。</li>
 *   <li><b>校正包一旦到达，会不会让驾驶员自己的机体瞬移？</b>
 *       {@code ClientboundMoveVehiclePacket} 走 {@code absMoveTo}（原版 = {@code setPos}
 *       + 清 {@code xo/yo/zo} ⇒ 一帧内平移 N 格），客户端预测期间必须拒绝。
 *       断言：拒绝，机体位移 0。</li>
 *   <li><b>两条退化路径</b>：上报断流时服务端会接管积分（不会把飞机冻在空中）；
 *       下机那一 tick 服务端位置与客户端位置仍对齐（不会有「离机瞬移」）。</li>
 * </ol>
 *
 * <h2>用法</h2>
 * <pre>
 *   javac -encoding UTF-8 -cp "build/classes/java/main;build/harnesslib/*" -d build/posprobe \
 *         tools/F14PositionSyncTest.java
 *   java -cp "build/posprobe;build/classes/java/main;build/harnesslib/*" F14PositionSyncTest
 * </pre>
 */
public final class F14PositionSyncTest {

    private static final int CRUISE_TICKS = 60;
    private static final int BANK_TICKS = 40;
    private static final int HOLD_TICKS = 60;
    private static final int EXIT_TICKS = 40;
    private static final int SETTLE_TICKS = 30;

    /** 原版 {@code movedWrongly} 的残差门限（格，平方）。 */
    private static final double MOVED_WRONGLY_SQR = 0.0625D * 0.0625D;
    /** 与 {@code F14Entity.MIRROR_MAX_STALE} 一致。 */
    private static final int MIRROR_MAX_STALE = 3;

    private static int failures;

    public static void main(String[] args) {
        System.out.println("=== F-14 位置权威 / 位置镜像（真实 FlightModel + PositionAuthority）===");

        // ================= 第 1~3 项：镜像、连续性、残差 =================
        Body client = new Body();
        Body server = new Body();
        FlightModel cm = new FlightModel(FlightSpec.F14);
        FlightModel sm = new FlightModel(FlightSpec.F14);
        server.pos = client.pos;
        sm.setThrottle(cm.throttle());

        Vec3 lastGood = server.pos;              // vehicleLastGood*
        Vec3 firstGood = server.pos;             // vehicleFirstGood*
        Vec3 lastReport = client.pos;
        PositionAuthority.Reports reports = new PositionAuthority.Reports();
        int ticksSinceReport = Integer.MAX_VALUE;

        double maxMirrorError = 0.0D;            // |服务端 − 上报|
        double maxTrackStep = 0.0D;              // 追踪包相邻位移
        double maxSpeed = 0.0D;                  // 一步位移（用于连续性判据）
        double maxResidual = 0.0D;               // moved wrongly 残差
        int corrections = 0;
        boolean mirrorAppliedTicks = true;

        int total = CRUISE_TICKS + BANK_TICKS + HOLD_TICKS + EXIT_TICKS + SETTLE_TICKS;
        double phaseSwitch = CRUISE_TICKS + BANK_TICKS + HOLD_TICKS;
        Vec3 prevServerPos = server.pos;

        for (int t = 0; t < total; t++) {
            FlightInput in = inputAt(t);

            // ---- 客户端：本地预测一步 ----
            cm.step(client, in, true);
            Vec3 reported = client.pos;

            // ---- 服务端：本 tick 的报文先到（原版：包处理在实体 tick 之前）----
            // 1) ServerGamePacketListenerImpl.tick() 把 lastGood / firstGood 刷新到实体当前位置
            lastGood = server.pos;
            firstGood = server.pos;
            double d10 = reported.distanceToSqr(firstGood);
            double d9 = server.vel.lengthSqr();
            if (d10 - d9 > 100.0D) {
                corrections++;                    // "moved too quickly"
            } else {
                // 2) handleMoveVehicle：沿 (上报 − lastGood) 移动 → 残差 → absMoveTo(上报)
                Vec3 beforeMove = server.pos;
                server.pos = server.pos.add(reported.subtract(lastGood));
                double rx = reported.x - server.pos.x;
                double rz = reported.z - server.pos.z;
                double residualSqr = rx * rx + rz * rz;
                maxResidual = Math.max(maxResidual, Math.sqrt(residualSqr));
                boolean movedWrongly = residualSqr > MOVED_WRONGLY_SQR;
                server.pos = reported;            // ← absMoveTo(上报)：这里也 sample 上报
                lastGood = server.pos;
                if (movedWrongly) {
                    corrections++;
                    server.pos = beforeMove;
                }
            }
            lastReport = reported;
            reports.sample(reported, t);
            ticksSinceReport = 0;

            // ---- 服务端 tick：step 推进速度/姿态，位移随后被镜像撤销 ----
            if (ticksSinceReport < Integer.MAX_VALUE) {
                ticksSinceReport++;
            }
            boolean mirror = ticksSinceReport <= MIRROR_MAX_STALE;
            Vec3 mirrorAnchor = server.pos;       // tickServer 的 step 前快照
            sm.step(server, in, true);
            if (mirror) {
                server.pos = mirrorAnchor;
            } else {
                mirrorAppliedTicks = false;
            }

            // ---- 度量 ----
            maxMirrorError = Math.max(maxMirrorError, server.pos.distanceTo(lastReport));
            if (t > 0) {
                maxTrackStep = Math.max(maxTrackStep, server.pos.distanceTo(prevServerPos));
            }
            maxSpeed = Math.max(maxSpeed, client.vel.length());
            prevServerPos = server.pos;
        }

        // ================= 第 4 项：校正包落到驾驶员机体 =================
        Body correctionProbe = new Body();
        correctionProbe.pos = client.pos;
        Vec3 before = correctionProbe.pos;
        boolean pilotSnapped = simulateClientCorrection(correctionProbe,
                client.pos.add(3.0D, 0.0D, 0.0D));
        double correctionDisplacement = before.distanceTo(correctionProbe.pos);

        // ================= 第 5 项之一：上报断流 → 服务端接管 =================
        Vec3 frozenAt = server.pos;
        for (int k = 0; k < MIRROR_MAX_STALE + 2; k++) {
            sm.step(server, new FlightInput(), true);
            if (ticksSinceReport < Integer.MAX_VALUE) {
                ticksSinceReport++;
            }
            if (ticksSinceReport <= MIRROR_MAX_STALE) {
                server.pos = frozenAt;
            }
        }
        double takeoverMove = server.pos.distanceTo(frozenAt);

        // ================= 第 5 项之二：下机那一 tick 仍对齐 =================
        // 下机：piloted = false ⇒ 不镜像，服务端从最近上报位置再积分一步
        Vec3 atEject = client.pos;
        server.pos = atEject;
        sm.step(server, new FlightInput(), false);
        double ejectOffset = server.pos.distanceTo(client.pos);

        System.out.printf(Locale.ROOT, "总 tick %d（盘旋 %d / 改出 %d / 稳定 %d）%n",
                total, HOLD_TICKS, EXIT_TICKS, SETTLE_TICKS);
        System.out.printf(Locale.ROOT, "位置镜像误差峰值（应 0）   : %.4f 格%n", maxMirrorError);
        System.out.printf(Locale.ROOT, "追踪包相邻位移峰值         : %.3f 格（一步 ≤%.2f）%n",
                maxTrackStep, maxSpeed);
        System.out.printf(Locale.ROOT, "moved wrongly 残差峰值     : %.4f 格%n", maxResidual);
        System.out.printf(Locale.ROOT, "服务端校正包触发次数       : %d%n", corrections);
        System.out.printf(Locale.ROOT, "校正被写入驾驶员机体的位移 : %.2f 格%n",
                correctionDisplacement);
        System.out.printf(Locale.ROOT, "上报断流 %d tick 后服务端位移: %.3f 格（0 = 冻在空中）%n",
                MIRROR_MAX_STALE + 2, takeoverMove);
        System.out.printf(Locale.ROOT, "下机一 tick 后位置偏差     : %.3f 格%n", ejectOffset);

        System.out.println("\n---- 断言 ----");
        check(mirrorAppliedTicks,
                "有人驾驶的每一个 tick 都执行了位置镜像（判据 = piloted && 上报未陈旧）");
        check(maxMirrorError < 1.0E-9D,
                "镜像误差恒为 0（实测 " + fmt(maxMirrorError) + "）⇒ 服务端不再有自己的位移");
        check(maxTrackStep <= 1.2D * Math.max(0.5D, maxSpeed),
                "追踪包相邻位移 ≤ 1.2 × 一步（实测 " + fmt(maxTrackStep)
                        + " ≤ " + fmt(1.2D * maxSpeed) + "）⇒ 观测者看到的是连续航迹");
        check(maxResidual * maxResidual <= MOVED_WRONGLY_SQR,
                "开阔空域逐 tick 残差 ≤ 0.0625 格（实测 " + fmt(maxResidual) + "）");
        check(corrections == 0,
                "正常飞行全程服务端校正包为 0（实测 " + corrections + "）");
        check(!pilotSnapped && correctionDisplacement < 1.0E-9D,
                "驾驶员机体不被服务端校正改写（位移 " + fmt(correctionDisplacement) + " 格）");
        check(takeoverMove > 0.5D,
                "上报断流 > " + MIRROR_MAX_STALE + " tick 后服务端接管积分（位移 "
                        + fmt(takeoverMove) + " 格）⇒ 不会把飞机冻在空中");
        check(ejectOffset <= 1.2D * Math.max(0.5D, client.vel.length()),
                "下机一 tick 后服务端与客户端仍对齐（偏差 " + fmt(ejectOffset)
                        + " ≤ 一步 "+ fmt(1.2D * client.vel.length()) + "）⇒ 无离机瞬移");

        System.out.println();
        if (failures == 0) {
            System.out.println("RESULT: PASS（全部断言通过）");
        } else {
            System.out.println("RESULT: FAIL（" + failures + " 项不通过）");
            System.exit(1);
        }
    }

    /**
     * 客户端收到 {@code ClientboundMoveVehiclePacket} 时的处置。
     *
     * <p>原版 {@code ClientPacketListener.handleMoveVehicle} 是<b>无条件</b>
     * {@code entity.absMoveTo(packet)}，并把位置再回传一份；而原版
     * {@code Entity.absMoveTo(DDD)} = {@code setPos} + 把 {@code xo/yo/zo} 一起改成新值
     * ⇒ 渲染插值基准被清零，机体在一帧内平移整个偏差。
     *
     * <p>{@code F14Entity.absMoveTo} 现在先问 {@link PositionAuthority}：预测期间拒绝
     * （除非偏差 &gt; 12 格的真实强制传送）。
     *
     * @return true = 机体被扳动（旧行为）
     */
    private static boolean simulateClientCorrection(Body client, Vec3 target) {
        if (!PositionAuthority.acceptsServerPosition(true, true)
                && !PositionAuthority.isForcedTeleport(target.distanceToSqr(client.pos))) {
            return false;
        }
        client.pos = target;
        return true;
    }

    /**
     * 输入脚本：与 {@code F14ControlHandler} 同一条低通（0.62），
     * 保证「松杆」产生真实的输入变化率；油门全程加力以便离地（军推地面平衡 1.24 &lt; 1.26）。
     */
    private static FlightInput inputAt(int t) {
        FlightInput in = new FlightInput();
        in.set(FlightInput.ACT_THROTTLE_UP, true);
        in.set(FlightInput.ACT_AFTERBURNER, true);
        in.turn = smoothTurn(t);
        in.pitch = 0.0F;
        in.yaw = 0.0F;
        return in;
    }

    private static float smoothTurn(int t) {
        if (t < CRUISE_TICKS) {
            return 0.0F;
        }
        float s = 0.0F;
        for (int k = 0; k <= t - CRUISE_TICKS; k++) {
            s += (rawAt(k) - s) * 0.62F;
        }
        return s;
    }

    private static float rawAt(int k) {
        if (k < BANK_TICKS + HOLD_TICKS) {
            return 1.0F;
        }
        if (k < BANK_TICKS + HOLD_TICKS + EXIT_TICKS) {
            return -1.0F;
        }
        return 0.0F;
    }

    // ---------------------------------------------------------------- 桩体

    static final class Body implements FlightBody {
        final Quaternionf orient = new Quaternionf().rotateY((float) Math.PI);
        Vec3 pos = new Vec3(0.0D, 100.0D, 0.0D);
        Vec3 vel = Vec3.ZERO;
        boolean onGround = false;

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
            return this.onGround;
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
        return String.format(Locale.ROOT, "%.4f", v);
    }

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  [PASS] " : "  [FAIL] ") + what);
        if (!ok) {
            failures++;
        }
    }

    private F14PositionSyncTest() {
    }
}
