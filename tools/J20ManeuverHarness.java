import chinese.steel.com.entity.FlightBody;
import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.FlightSpec;
import chinese.steel.com.entity.ManeuverController;
import chinese.steel.com.entity.ManeuverHost;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * J-20 机动动作离线验证台：用<b>真实的</b> {@link FlightModel} + {@link ManeuverController}
 * 字节码，跑完 9 个动作并输出可对比指标。
 *
 * <p>不是物理复述：{@code step()} / {@code tick()} 都是生产代码本身，只有载体是桩体
 * （{@link FlightBody} + {@link ManeuverHost}）。因此这里跑绿，等价于「游戏里这段代码
 * 的数值行为跑绿」；Python 参考模型做不到这一点。
 *
 * <p>用法（项目根目录）：
 * <pre>
 *   javac -encoding UTF-8 -cp "build/classes/java/main;MC_JAR;JOML" -d tools/harness tools/J20ManeuverHarness.java
 *   java  -cp "tools/harness;build/classes/java/main;MC_JAR;JOML" J20ManeuverHarness
 * </pre>
 */
public final class J20ManeuverHarness {

    // ---------------------------------------------------------------- 桩体

    /** 载体桩：姿态/速度/位置自持，飞行物理全部交给真实 FlightModel。 */
    static final class Body implements FlightBody, ManeuverHost {
        final Quaternionf orient = new Quaternionf().rotateY((float) Math.PI);
        final FlightModel model = new FlightModel(FlightSpec.J20);
        final List<String> log = new ArrayList<>();
        Vec3 vel = Vec3.ZERO;
        double x;
        double y;
        double z;

        Body(double alt, double speed, float pitchDeg, float bankDeg) {
            this.y = alt;
            this.vel = new Vec3(0.0D, 0.0D, -speed);
            // 机头指向 −Z（yaw = 180），再叠加俯仰/坡度
            this.orient.rotateY((float) Math.toRadians(180.0D))
                    .rotateX((float) Math.toRadians(pitchDeg))
                    .rotateZ((float) Math.toRadians(-bankDeg));
            this.orient.normalize();
        }

        // ---- FlightBody（body 前缀：接口方法不得与 Entity 同名）----
        @Override public Quaternionf orientation() { return this.orient; }
        @Override public Vec3 bodyVelocity() { return this.vel; }
        @Override public void setBodyVelocity(Vec3 v) { this.vel = v; }
        @Override public void moveBody(MoverType type, Vec3 v) {
            this.x += v.x;
            this.y += v.y;
            this.z += v.z;
            if (this.y < 0.0D) {              // 落地：贴地 + 吃掉向下速度（模拟原版碰撞）
                this.y = 0.0D;
                if (this.vel.y < 0.0D) {
                    this.vel = new Vec3(this.vel.x, 0.0D, this.vel.z);
                }
            }
        }
        @Override public boolean bodyOnGround() { return this.y <= 0.0D; }
        @Override public boolean isGearDown() { return false; }
        @Override public double bodyX() { return this.x; }
        @Override public double bodyY() { return this.y; }
        @Override public double bodyZ() { return this.z; }

        // ---- ManeuverHost（host 前缀：同一 remap 限制）----
        @Override public boolean hostOnGround() { return this.y <= 0.0D; }
        @Override public double hostY() { return this.y; }
        @Override public float hostYaw() {
            Vector3f n = this.orient.transform(new Vector3f(0.0F, 0.0F, -1.0F));
            return (float) Math.toDegrees(Math.atan2(-n.x, n.z));
        }
        @Override public Vec3 hostVelocity() { return this.vel; }
        @Override public float airspeed() { return this.model.airspeed(); }
        @Override public FlightModel flightModel() { return this.model; }
        @Override public void status(String msg) { this.log.add(msg); }

        float pitch() { return FlightModel.pitchDegrees(this.orient); }
        float bank() { return FlightModel.bankAngle(this.orient) * Mth.RAD_TO_DEG; }

        /** 与世界水平面的姿态差（度）：双端一致性度量。 */
        float attitudeErrorDeg(Body other) {
            float dot = Math.abs(this.orient.x * other.orient.x + this.orient.y * other.orient.y
                    + this.orient.z * other.orient.z + this.orient.w * other.orient.w);
            return (float) Math.toDegrees(2.0D * Math.acos(Math.min(1.0D, dot)));
        }
    }

    // ---------------------------------------------------------------- 用例

    /** 单次机动运行结果。 */
    static final class Result {
        String name;
        ManeuverController.Action action;
        int ticks = -1;
        boolean timeout;
        float alt0;
        float altEnd;
        float altMin;
        float altMax;
        float pitchEnd;
        float bankEnd;
        float vEnd;
        float vMin;
        float alphaMax;
        float bankErrMax;      // 与指令坡度的最大偏差（orbit 用）
        float headingDelta;
        float headingAfterRelease;
        float bankAfterRelease;
        String lastMessage = "";
        boolean crashed;       // 掉到 0 高度以下
    }

    static Result run(String label, ManeuverController.Action action, float paramA, int paramB,
                      boolean right, double alt, double speed, float pitchDeg, float bankDeg,
                      double throttle, int maxTicks) {
        Body body = new Body(alt, speed, pitchDeg, bankDeg);
        body.model.setThrottle((float) throttle);
        ManeuverController ctrl = new ManeuverController();
        Result r = new Result();
        r.name = label;
        r.action = action;
        // 预热 20 tick：让 airspeed/迎角/角速度读数进入稳态（游戏里这些都是「上一 tick」值，
        // 冷启动直接 start() 会读到 airspeed=0 而被速度门槛拒绝——那是桩体的初始化假象）。
        FlightInput warm = new FlightInput();
        for (int i = 0; i < 20; i++) {
            warm.reset();
            body.model.maneuverMode = 0;
            body.model.step(body, warm, true);
        }
        r.vMin = body.model.airspeed();
        if (!ctrl.start(body, action, paramA, paramB, right, s -> { })) {
            r.lastMessage = "start rejected";
            return r;
        }
        FlightInput in = new FlightInput();
        r.alt0 = (float) body.y;
        r.altMin = r.altMax = r.alt0;
        float heading0 = body.hostYaw();
        int ticks = 0;
        for (; ticks < maxTicks; ticks++) {
            in.reset();                       // 玩家不按任何键
            if (ctrl.isRunning()) {
                ctrl.tick(body, in);
            }
            body.model.maneuverMode = ctrl.flightFlags();
            body.model.step(body, in, true);
            r.altMin = Math.min(r.altMin, (float) body.y);
            r.altMax = Math.max(r.altMax, (float) body.y);
            r.vMin = Math.min(r.vMin, body.model.airspeed());
            r.alphaMax = Math.max(r.alphaMax, Math.abs(body.model.angleOfAttackDeg()));
            if (action == ManeuverController.Action.ORBIT) {
                r.bankErrMax = Math.max(r.bankErrMax,
                        Math.abs(Math.abs(body.bank()) - paramA));
            }
            if (body.y < 0.0D) { r.crashed = true; ticks++; break; }
            if (!ctrl.isRunning()) { ticks++; break; }
        }
        r.ticks = ticks;
        r.timeout = ctrl.isRunning();
        if (r.timeout) ctrl.abort(body, "harness abort");
        r.altEnd = (float) body.y;
        r.pitchEnd = body.pitch();
        r.bankEnd = body.bank();
        r.vEnd = body.model.airspeed();
        float headingEnd = body.hostYaw();
        r.headingDelta = Mth.wrapDegrees(headingEnd - heading0);
        r.lastMessage = body.log.isEmpty() ? "" : body.log.get(body.log.size() - 1);
        // 「交还手动」后 40 tick（玩家不碰杆）：航向是否还在自己变？
        // 机动结束若把飞机留在坡里，机头会继续转 —— 这就是「完成 180° 却停不下来」。
        for (int i = 0; i < 40 && !r.crashed; i++) {
            in.reset();
            body.model.maneuverMode = 0;
            body.model.step(body, in, true);
            if (body.y < 0.0D) r.crashed = true;
        }
        r.headingAfterRelease = Mth.wrapDegrees(body.hostYaw() - headingEnd);
        r.bankAfterRelease = body.bank();
        return r;
    }

    // ---------------------------------------------------------------- 输出

    static void table(List<Result> rs) {
        System.out.printf(Locale.ROOT,
                "%-20s %-6s %5s %7s %7s %7s %7s %6s %6s %8s%n",
                "动作", "结果", "tick", "Δalt", "altMin", "pitch", "bank", "vMin", "aMax", "交还后(Δyaw/bank)");
        for (Result r : rs) {
            String verdict = r.crashed ? "CRASH" : r.timeout ? "TIMEOUT" : "OK";
            System.out.printf(Locale.ROOT,
                    "%-20s %-6s %5d %+7.1f %7.1f %7.1f %7.1f %6.2f %6.1f %+8.1f / %+5.1f°   %s%n",
                    r.name, verdict, r.ticks, r.altEnd - r.alt0, r.altMin,
                    r.pitchEnd, r.bankEnd, r.vMin, r.alphaMax,
                    r.headingAfterRelease, r.bankAfterRelease,
                    r.lastMessage);
        }
    }

    public static void main(String[] args) {
        System.out.println("=== J-20 机动动作离线验证台（真实 FlightModel + ManeuverController）===");
        System.out.println("参数表：maxThrust=" + FlightSpec.J20.aero().maxThrust()
                + " ratePitchMax=" + FlightSpec.J20.handling().ratePitchMax()
                + " rateRollMax=" + FlightSpec.J20.handling().rateRollMax()
                + " bankPerSpeed=" + FlightSpec.J20.handling().bankPerSpeed() + "\n");

        if (args.length > 0 && args[0].equals("--knife")) {
            knife();
            return;
        }
        if (args.length > 0 && args[0].equals("--ground")) {
            ground();
            return;
        }
        if (args.length > 0 && args[0].equals("--chain")) {
            chainTrace();
            return;
        }
        if (args.length > 0 && args[0].equals("--combo")) {
            combo();
            return;
        }
        final boolean withCombo = args.length > 0 && args[0].equals("--all");
        if (args.length > 0 && args[0].equals("--trace")) {
            ManeuverController.Action a = ManeuverController.Action.valueOf(args[1]);
            float pa = args.length > 2 ? Float.parseFloat(args[2]) : 0.0F;
            int pb = args.length > 3 ? Integer.parseInt(args[3]) : 0;
            if (args.length > 4) TRACE_THROTTLE = Float.parseFloat(args[4]);
            trace(a, pa, pb, true, 700);
            return;
        }

        List<Result> rs = new ArrayList<>();
        // 巡航基线：v≈2.0、海平面以上 200 格、0.7 油门（军推）
        rs.add(run("climb 20/120t", ManeuverController.Action.CLIMB, 20, 120, true, 200, 2.0, 0, 0, 0.70, 700));
        rs.add(run("dive 20/120t", ManeuverController.Action.DIVE, 20, 120, true, 200, 2.0, 0, 0, 0.70, 700));
        rs.add(run("roll 1", ManeuverController.Action.ROLL, 1, 0, true, 200, 2.0, 0, 0, 0.70, 700));
        rs.add(run("roll 3", ManeuverController.Action.ROLL, 3, 0, true, 200, 2.0, 0, 0, 0.70, 700));
        rs.add(run("loop", ManeuverController.Action.LOOP, 0, 0, true, 200, 2.0, 0, 0, 0.70, 700));
        rs.add(run("immelmann", ManeuverController.Action.IMMELMANN, 0, 0, true, 200, 2.0, 0, 0, 0.70, 700));
        rs.add(run("break right", ManeuverController.Action.BREAK, 0, 0, true, 200, 2.0, 0, 0, 0.70, 700));
        rs.add(run("orbit 30/1", ManeuverController.Action.ORBIT, 30, 1, true, 200, 2.0, 0, 0, 0.70, 700));
        rs.add(run("orbit 45/1", ManeuverController.Action.ORBIT, 45, 1, true, 200, 2.0, 0, 0, 0.70, 700));
        rs.add(run("orbit 60/1", ManeuverController.Action.ORBIT, 60, 1, true, 200, 2.0, 0, 0, 0.70, 700));
        rs.add(run("cobra", ManeuverController.Action.COBRA, 0, 0, true, 200, 2.0, 0, 0, 0.70, 700));
        // 边界：刚好达到速度门槛时是否还能收敛（过顶类动作的最坏进入条件）
        rs.add(run("loop @1.5 (min)", ManeuverController.Action.LOOP, 0, 0, true, 200, 1.5, 0, 0, 0.90, 700));
        rs.add(run("loop @2.8 (fast)", ManeuverController.Action.LOOP, 0, 0, true, 300, 2.8, 0, 0, 0.90, 700));
        rs.add(run("immelmann @1.6 (min)", ManeuverController.Action.IMMELMANN, 0, 0, true, 200, 1.6, 0, 0, 0.90, 700));
        table(rs);

        // ---- 筋斗下探标定：门槛必须随转弯半径（= v/ω）走 ----
        System.out.println("\n=== 筋斗下探量 vs 进入速度（高度门槛标定）===");
        float omega = FlightSpec.J20.handling().ratePitchMax() * Mth.DEG_TO_RAD;
        System.out.printf(Locale.ROOT, "%6s %10s %10s %8s %8s%n",
                "v", "R=v/ω", "下探", "下探/R", "tick");
        for (double sp : new double[]{1.5, 1.8, 2.0, 2.4, 2.8}) {
            Result loop = run("cal", ManeuverController.Action.LOOP, 0, 0, true, 400, sp, 0, 0, 0.90, 700);
            float radius = (float) sp / omega;
            float dip = loop.alt0 - loop.altMin;
            System.out.printf(Locale.ROOT, "%6.1f %10.1f %10.1f %8.2f %8d%s%n",
                    sp, radius, dip, dip / radius, loop.ticks,
                    loop.timeout || loop.crashed ? "  <-- 未收敛" : "");
        }
        System.out.printf(Locale.ROOT, "\n=== 筋斗：能量不足时的行为（v=2.0，门槛 0.85 触发中止）===%n");
        System.out.printf(Locale.ROOT, "%6s %8s %10s  %s%n", "油门", "tick", "下探", "回执");
        for (double th : new double[]{0.20, 0.35, 0.50, 0.60, 0.70, 0.90, 1.0}) {
            Result loop = run("cal", ManeuverController.Action.LOOP, 0, 0, true, 400, 2.0, 0, 0, th, 700);
            System.out.printf(Locale.ROOT, "%6.2f %8d %10.1f  %s%n",
                    th, loop.ticks, loop.alt0 - loop.altMin, loop.lastMessage);
        }

        // ---- 双端一致性：服务端带覆写位 / 客户端（旧实现）恒为 0 ----
        System.out.println("\n=== 双端姿态一致性（两端同一份输入、同一份 step）===");
        System.out.printf(Locale.ROOT, "%-14s %16s %16s%n",
                "动作", "缺覆写位(修复前)", "同步覆写位(修复后)");
        for (ManeuverController.Action a : new ManeuverController.Action[]{
                ManeuverController.Action.ROLL, ManeuverController.Action.IMMELMANN,
                ManeuverController.Action.LOOP}) {
            float[] errs = new float[2];
            for (int mode = 0; mode < 2; mode++) {
                Body server = new Body(200, 2.0, 0, 0);
                Body client = new Body(200, 2.0, 0, 0);
                server.model.setThrottle(0.70F);
                client.model.setThrottle(0.70F);
                FlightInput warm = new FlightInput();
                for (int i = 0; i < 20; i++) {
                    warm.reset();
                    server.model.step(server, warm, true);
                    client.model.step(client, warm, true);
                }
                ManeuverController ctrl = new ManeuverController();
                ctrl.start(server, a, 1, 0, true, s -> { });
                FlightInput in = new FlightInput();
                float err = 0.0F;
                for (int t = 0; t < 400 && ctrl.isRunning(); t++) {
                    in.reset();
                    ctrl.tick(server, in);
                    int flags = ctrl.flightFlags();
                    server.model.maneuverMode = flags;
                    client.model.maneuverMode = mode == 1 ? flags : 0;
                    server.model.step(server, in, true);
                    client.model.step(client, in, true);
                    err = Math.max(err, server.attitudeErrorDeg(client));
                }
                errs[mode] = err;
            }
            System.out.printf(Locale.ROOT, "%-14s %16.2f %16.4f%n",
                    a.id(), errs[0], errs[1]);
        }

        // ---- 触发门槛（start 校验）----
        System.out.println("\n=== 触发校验 ===");
        check("地面拒绝", () -> {
            Body b = new Body(0, 2.0, 0, 0);
            return !new ManeuverController().start(b, ManeuverController.Action.LOOP, 0, 0, true, s -> { });
        });
        check("筋斗低速拒绝", () -> !new ManeuverController()
                .start(new Body(200, 1.2, 0, 0), ManeuverController.Action.LOOP, 0, 0, true, s -> { }));
        check("筋斗低高拒绝(80)", () -> !new ManeuverController()
                .start(warm(80, 2.0), ManeuverController.Action.LOOP, 0, 0, true, s -> { }));
        check("筋斗门槛 100 允许", () -> new ManeuverController()
                .start(warm(110, 2.0), ManeuverController.Action.LOOP, 0, 0, true, s -> { }));
        check("盘旋坡度越界拒绝", () -> !new ManeuverController()
                .start(new Body(200, 2.0, 0, 0), ManeuverController.Action.ORBIT, 70, 1, true, s -> { }));
        check("盘旋 15°/1 圈 时长拒绝", () -> !new ManeuverController()
                .start(warm(200, 2.0), ManeuverController.Action.ORBIT, 15, 1, true, s -> { }));
        check("盘旋 30°/2 圈 时长拒绝", () -> !new ManeuverController()
                .start(warm(200, 2.0), ManeuverController.Action.ORBIT, 30, 2, true, s -> { }));
        check("盘旋 60°/3 圈 允许", () -> new ManeuverController()
                .start(warm(200, 2.0), ManeuverController.Action.ORBIT, 60, 3, true, s -> { }));
        check("手动扩展滚转仍可用(松杆重按→滚过90°)", () -> {
            Body b = new Body(300, 2.0, 0, 0);
            b.model.setThrottle(0.90F);
            FlightInput in = new FlightInput();
            for (int i = 0; i < 20; i++) { in.reset(); b.model.step(b, in, true); }
            for (int i = 0; i < 40; i++) {            // 压满舵到坡度上限
                in.reset(); in.turn = 1.0F; b.model.step(b, in, true);
            }
            for (int i = 0; i < 2; i++) {             // 松杆 2 tick
                in.reset(); b.model.step(b, in, true);
            }
            float maxBank = 0.0F;
            for (int i = 0; i < 30; i++) {            // 重按满舵
                in.reset(); in.turn = 1.0F; b.model.step(b, in, true);
                maxBank = Math.max(maxBank, Math.abs(b.bank()));
            }
            return maxBank > 100.0F;                  // 曾经滚过倒飞半区
        });
        check("重复启动拒绝", () -> {
            ManeuverController c = new ManeuverController();
            Body b = new Body(200, 2.0, 0, 0);
            return c.start(b, ManeuverController.Action.ORBIT, 30, 1, true, s -> { })
                    && !c.start(b, ManeuverController.Action.LOOP, 0, 0, true, s -> { });
        });

        if (withCombo) {
            combo();
            knife();
            ground();
        }
    }

    /** 预热后的桩体：让 airspeed 等「上一 tick 读数」进入稳态（同 run() 的预热）。 */
    static Body warm(double alt, double speed) {
        Body b = new Body(alt, speed, 0, 0);
        b.model.setThrottle(0.70F);          // 军推巡航：让空速稳在目标值附近
        FlightInput in = new FlightInput();
        for (int i = 0; i < 20; i++) {
            in.reset();
            b.model.step(b, in, true);
        }
        return b;
    }

    interface Case { boolean ok(); }

    /** 大坡度/刀锋（90°）转弯：航向是否还跟得动。 */
    static void knife() {
        System.out.println("=== 坡度 vs 转向响应（松杆保持坡度，60 tick）===");
        System.out.printf(Locale.ROOT, "%8s %10s %10s %8s %10s%n",
                "初始坡度", "Δyaw", "终止坡度", "β", "Δalt");
        for (float bank : new float[]{60, 75, 85, 88, 90, 92, 100, 120}) {
            Body b = new Body(400, 2.2, 0, bank);
            b.model.setThrottle(0.90F);
            FlightInput in = new FlightInput();
            for (int i = 0; i < 20; i++) { in.reset(); b.model.step(b, in, true); }
            float yaw0 = b.hostYaw();
            float alt0 = (float) b.y;
            for (int i = 0; i < 60; i++) {          // 松杆：坡度由阻尼保持
                in.reset();
                b.model.step(b, in, true);
            }
            Vec3 vm = b.vel;
            float velYaw = (float) Math.toDegrees(Math.atan2(-vm.x, vm.z));
            System.out.printf(Locale.ROOT, "%8.0f %10.1f %10.1f %8.1f %10.1f%n",
                    bank, Mth.wrapDegrees(b.hostYaw() - yaw0), b.bank(),
                    Mth.wrapDegrees(velYaw - b.hostYaw()), (float) b.y - alt0);
        }
    }

    /** 地面滑行：W 的语义与俯仰摆动。 */
    static void ground() {
        System.out.println("=== 地面：按住 W 100 tick（油门怠速 0）===");
        System.out.printf(Locale.ROOT, "%-22s %8s %10s %14s %10s%n",
                "工况", "前进速度", "Δ位置", "俯仰摆动", "离地");
        runGround("W（滑行前进）", 0.0F, -1.0F, 0.0F, 100);
        runGround("W + 空格（油门）", 0.6F, -1.0F, 1.0F, 100);
        runGround("S（抬轮）", 0.6F, 1.0F, 0.0F, 60);
        runGround("无输入", 0.0F, 0.0F, 0.0F, 100);
        takeoffFlow();
    }

    /** 完整起飞流程：W 滑行 → 松 W 加油门 → 到 VR 按 S 抬轮 → 离地。 */
    static void takeoffFlow() {
        Body b = new Body(0, 0.05, 0, 0);
        b.model.setThrottle(0.0F);
        FlightInput in = new FlightInput();
        for (int t = 0; t < 40; t++) {                 // 1) W 滑行
            in.reset();
            in.pitch = -1.0F;
            b.model.step(b, in, true);
        }
        float taxiV = b.model.airspeed();
        int t2 = 0;
        while (b.model.airspeed() < 1.50F && t2 < 400) { // 2) 松 W，空格加油门
            in.reset();
            in.set(FlightInput.ACT_THROTTLE_UP, true);
            in.set(FlightInput.ACT_AFTERBURNER, true);
            b.model.step(b, in, true);
            t2++;
        }
        float vr = b.model.airspeed();
        int t3 = 0;
        while (b.bodyOnGround() && t3 < 200) {              // 3) 按住 S 抬轮
            in.reset();
            in.pitch = 1.0F;
            in.set(FlightInput.ACT_THROTTLE_UP, true);
            b.model.step(b, in, true);
            t3++;
        }
        System.out.printf(Locale.ROOT,
                "起飞流程：滑行 v=%.2f（40t）→ 加油门 v=%.2f（%dt）→ 抬轮离地 %s（%dt，alt=%.1f，pitch=%.1f）%n",
                taxiV, vr, t2, b.bodyOnGround() ? "失败" : "成功", t3, b.y, b.pitch());
    }

    static void runGround(String name, float throttle, float pitchIn, float ab, int ticks) {
        Body b = new Body(0, 0.05, 0, 0);
        b.model.setThrottle(throttle);
        FlightInput in = new FlightInput();
        float minP = 0.0F;
        float maxP = 0.0F;
        double z0 = b.z;
        for (int t = 0; t < ticks; t++) {
            in.reset();
            in.pitch = pitchIn;
            if (ab > 0.5F) in.set(FlightInput.ACT_AFTERBURNER, true);
            b.model.step(b, in, true);
            if (t > 10) {
                minP = Math.min(minP, b.pitch());
                maxP = Math.max(maxP, b.pitch());
            }
        }
        System.out.printf(Locale.ROOT, "%-22s %8.3f %10.1f %14s %10s%n",
                name, b.model.airspeed(), Math.abs(b.z - z0),
                String.format(Locale.ROOT, "[%+.1f, %+.1f]", minP, maxP),
                b.bodyOnGround() ? "是" : "否");
    }

    /** 串接诊断：殷麦曼完成后立刻急转弯，逐 20 tick 打印。 */
    static void chainTrace() {
        Body b = new Body(400, 2.2, 0, 0);
        b.model.setThrottle(0.90F);
        FlightInput in = new FlightInput();
        for (int i = 0; i < 20; i++) { in.reset(); b.model.step(b, in, true); }
        ManeuverController c = new ManeuverController();
        int ta = runTo(b, c, in, ManeuverController.Action.IMMELMANN, 0, 0, 700);
        System.out.printf(Locale.ROOT, "A=immelmann ticks=%d  v=%.2f pitch=%.1f bank=%.1f alt=%.1f yaw=%.1f%n",
                ta, b.model.airspeed(), b.pitch(), b.bank(), b.y, b.hostYaw());
        if (!c.start(b, ManeuverController.Action.BREAK, 0, 0, true, s -> { })) {
            System.out.println("B start rejected");
            return;
        }
        float yaw0 = b.hostYaw();
        for (int t = 0; t < 620; t++) {
            in.reset();
            if (c.isRunning()) c.tick(b, in);
            b.model.maneuverMode = c.flightFlags();
            b.model.step(b, in, true);
            if (t % 20 == 0 || !c.isRunning()) {
                System.out.printf(Locale.ROOT, "  t=%3d v=%.2f pitch=%6.1f bank=%6.1f alt=%6.1f dyaw=%7.1f %s%n",
                        t, b.model.airspeed(), b.pitch(), b.bank(), b.y,
                        Mth.wrapDegrees(b.hostYaw() - yaw0), c.isRunning() ? "" : "END");
            }
            if (!c.isRunning()) break;
            if (b.y < 0) { System.out.println("CRASH"); break; }
        }
        System.out.println("log=" + b.log);
    }

    /** 组合机动探测：爬升转弯响应、带坡度/倒扣进入筋斗、动作串接。 */
    static void combo() {
        System.out.println("=== A. 爬升转弯：压满舵 80 tick 的航向响应（旧门控 |nose.y|<0.60）===");
        System.out.printf(Locale.ROOT, "%8s %10s %10s %8s %8s%n",
                "俯仰", "Δyaw", "坡度", "β", "altΔ");
        for (float p : new float[]{0, 20, 35, 45, 55, 65}) {
            Body b = new Body(300, 2.0, 0, 0);
            b.model.setThrottle(0.90F);
            FlightInput in = new FlightInput();
            for (int i = 0; i < 120; i++) {          // 先建立目标俯仰
                in.reset();
                in.pitch = Mth.clamp((p - b.pitch()) * 0.09F, -1.0F, 1.0F);
                b.model.step(b, in, true);
            }
            float yaw0 = b.hostYaw();
            float alt0 = (float) b.y;
            for (int i = 0; i < 80; i++) {           // 压满右舵
                in.reset();
                in.pitch = Mth.clamp((p - b.pitch()) * 0.09F, -1.0F, 1.0F);
                in.turn = 1.0F;
                b.model.step(b, in, true);
            }
            Vec3 vm = b.vel;
            float velYaw = (float) Math.toDegrees(Math.atan2(-vm.x, vm.z));
            float beta = Mth.wrapDegrees(velYaw - b.hostYaw());
            System.out.printf(Locale.ROOT, "%8.0f %10.1f %10.1f %8.1f %8.1f%n",
                    p, Mth.wrapDegrees(b.hostYaw() - yaw0), b.bank(), beta, (float) b.y - alt0);
        }

        System.out.println("\n=== B. 带坡度/倒扣进入筋斗（组合机动最常见）===");
        System.out.printf(Locale.ROOT, "%10s %8s %10s %10s %10s%n",
                "进入坡度", "结果", "tick", "Δyaw", "altMinΔ");
        for (float bank : new float[]{0, 30, 60, 90, 180}) {
            Body b = new Body(300, 2.0, 0, bank);
            b.model.setThrottle(0.90F);
            FlightInput warm = new FlightInput();
            for (int i = 0; i < 20; i++) { warm.reset(); b.model.step(b, warm, true); }
            ManeuverController c = new ManeuverController();
            FlightInput in = new FlightInput();
            if (!c.start(b, ManeuverController.Action.LOOP, 0, 0, true, s -> { })) {
                System.out.printf(Locale.ROOT, "%10.0f %8s%n", bank, "拒绝");
                continue;
            }
            float yaw0 = b.hostYaw();
            float alt0 = (float) b.y;
            float altMin = alt0;
            int t = 0;
            for (; t < 700; t++) {
                in.reset();
                if (c.isRunning()) c.tick(b, in);
                b.model.maneuverMode = c.flightFlags();
                b.model.step(b, in, true);
                altMin = Math.min(altMin, (float) b.y);
                if (b.y < 0) break;
                if (!c.isRunning()) { t++; break; }
            }
            System.out.printf(Locale.ROOT, "%10.0f %8s %10d %10.1f %10.1f%n",
                    bank, c.isRunning() ? "超时" : "完成", t,
                    Mth.wrapDegrees(b.hostYaw() - yaw0), altMin - alt0);
        }

        System.out.println("\n=== C. 动作串接（前一个完成立刻接下一个）===");
        System.out.printf(Locale.ROOT, "%-30s %8s %8s %10s%n", "串接", "A_tick", "B_tick", "B 结果");
        chain("roll 2 → loop", ManeuverController.Action.ROLL, 2, 0,
                ManeuverController.Action.LOOP, 0, 0);
        chain("break → orbit 45", ManeuverController.Action.BREAK, 0, 0,
                ManeuverController.Action.ORBIT, 45, 1);
        chain("loop → roll 1", ManeuverController.Action.LOOP, 0, 0,
                ManeuverController.Action.ROLL, 1, 0);
        chain("immelmann → break", ManeuverController.Action.IMMELMANN, 0, 0,
                ManeuverController.Action.BREAK, 0, 0);
    }

    static void chain(String name, ManeuverController.Action a, float pa, int pb,
                      ManeuverController.Action bAct, float pbA, int pbB) {
        Body body = new Body(400, 2.2, 0, 0);
        body.model.setThrottle(0.90F);
        FlightInput warm = new FlightInput();
        for (int i = 0; i < 20; i++) { warm.reset(); body.model.step(body, warm, true); }
        ManeuverController c = new ManeuverController();
        FlightInput in = new FlightInput();
        int ta = runTo(body, c, in, a, pa, pb, 700);
        int tb = runTo(body, c, in, bAct, pbA, pbB, 700);
        System.out.printf(Locale.ROOT, "%-30s %8d %8d %10s%n", name, ta, tb,
                c.isRunning() ? "超时" : "完成");
    }

    static int runTo(Body body, ManeuverController c, FlightInput in,
                     ManeuverController.Action a, float pa, int pb, int max) {
        if (!c.start(body, a, pa, pb, true, s -> { })) return -1;
        for (int t = 0; t < max; t++) {
            in.reset();
            if (c.isRunning()) c.tick(body, in);
            body.model.maneuverMode = c.flightFlags();
            body.model.step(body, in, true);
            if (body.y < 0) return -2;
            if (!c.isRunning()) return t + 1;
        }
        c.abort(body, "harness");
        return -3;
    }

    /** 逐 tick 追踪（定位「为什么筋斗转不过顶」用）。 */
    static void trace(ManeuverController.Action action, float paramA, int paramB,
                      boolean right, int ticks) {
        Body body = new Body(400, 2.0, 0, 0);
        body.model.setThrottle(TRACE_THROTTLE);
        ManeuverController ctrl = new ManeuverController();
        FlightInput in = new FlightInput();
        for (int i = 0; i < 20; i++) {
            in.reset();
            body.model.step(body, in, true);
        }
        ctrl.start(body, action, paramA, paramB, right, s -> { });
        System.out.printf(Locale.ROOT,
                "%4s %8s %8s %8s %7s %6s %7s %6s %6s %6s%n",
                "t", "pitch", "bank", "rateP", "alpha", "v", "alt", "pIn", "tIn", "post");
        for (int t = 0; t < ticks; t++) {
            in.reset();
            if (ctrl.isRunning()) ctrl.tick(body, in);
            body.model.maneuverMode = ctrl.flightFlags();
            float pin = in.pitch;
            float tIn = in.turn;
            body.model.step(body, in, true);
            if (t % 5 == 0 || t > ticks - 120) {
                System.out.printf(Locale.ROOT,
                        "%4d %8.1f %8.1f %8.2f %7.1f %6.2f %7.1f %6.2f %6.2f%n",
                        t, body.pitch(), body.bank(), body.model.ratePitchDeg(),
                        body.model.angleOfAttackDeg(), body.model.airspeed(), body.y,
                        pin, tIn);
            }
            if (!ctrl.isRunning()) {
                System.out.println("finished at t=" + t + " msg=" + (body.log.isEmpty() ? "" : body.log.get(body.log.size() - 1)));
                return;
            }
            if (t > 20 && t % 40 == 0) {
                System.out.println("  ---");
            }
        }
    }

    static void check(String name, Case c) {
        boolean ok;
        try {
            ok = c.ok();
        } catch (RuntimeException e) {
            ok = false;
        }
        System.out.printf(Locale.ROOT, "  %-22s %s%n", name, ok ? "PASS" : "FAIL");
    }

    static float TRACE_THROTTLE = 0.70F;

    private J20ManeuverHarness() {
    }
}
