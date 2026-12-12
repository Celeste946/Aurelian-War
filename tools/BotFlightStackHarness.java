import chinese.steel.com.entity.FlightBody;
import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.FlightSpec;
import chinese.steel.com.entity.ai.flight.FlightStack;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * <b>人机控制栈离线门禁</b>（重写版）—— 用<b>真实的</b> {@link FlightModel} + {@link FlightStack}
 * 字节码验证「稳定优先」：每技能一个场景 + 12000 tick（10 分钟）无人值守巡逻 + 三类故障注入。
 *
 * <p>与旧台（{@code tools/BotFlightHarness}，已退役为对照）的区别：旧台验证的是被重写掉的
 * 控制律；本台验证新栈的<b>意图接口与技能契约</b>。
 *
 * <p>用法（项目根目录，classpath 取自 {@code gradlew printCp}）：
 * <pre>
 *   javac -encoding UTF-8 -cp "build/classes/java/main;..." -d tools/harness tools/BotFlightStackHarness.java
 *   java  -cp "tools/harness;build/classes/java/main;..." BotFlightStackHarness
 * </pre>
 */
public final class BotFlightStackHarness {

    // ---------------------------------------------------------------- 桩体

    static final class Body implements FlightBody {
        final Quaternionf orient = new Quaternionf().rotateY((float) Math.PI);
        final FlightModel model;
        Vec3 vel;
        double x;
        double y;
        double z;
        boolean gearDown = true;
        double groundY;
        double groundAhead;
        /** 前视净空（格）；&lt;0 = 无遮挡。 */
        double terrainAhead = -1.0D;

        Body(FlightSpec spec, double alt, double speed, float pitchDeg, float bankDeg) {
            this.model = new FlightModel(spec, true);
            this.y = alt;
            this.vel = new Vec3(0.0D, 0.0D, -speed);
            this.orient.rotateY((float) Math.toRadians(180.0D))
                    .rotateX((float) Math.toRadians(pitchDeg))
                    .rotateZ((float) Math.toRadians(-bankDeg))
                    .normalize();
        }

        @Override public Quaternionf orientation() { return this.orient; }
        @Override public Vec3 bodyVelocity() { return this.vel; }
        @Override public void setBodyVelocity(Vec3 v) { this.vel = v; }
        @Override public void moveBody(MoverType type, Vec3 v) {
            this.x += v.x;
            this.y += v.y;
            this.z += v.z;
            if (this.y <= this.groundY) {
                this.y = this.groundY;
                if (this.vel.y < 0.0D) {
                    this.vel = new Vec3(this.vel.x, 0.0D, this.vel.z);
                }
            }
        }
        @Override public boolean bodyOnGround() { return this.y <= this.groundY + 1.0E-6D; }
        @Override public boolean isGearDown() { return this.gearDown; }
        @Override public double bodyX() { return this.x; }
        @Override public double bodyY() { return this.y; }
        @Override public double bodyZ() { return this.z; }

        float heading() {
            Vector3f n = this.orient.transform(new Vector3f(0.0F, 0.0F, -1.0F));
            return (float) Math.toDegrees(Math.atan2(-n.x, n.z));
        }
        float pitch() { return FlightModel.pitchDegrees(this.orient); }
        float bank() { return FlightModel.bankAngle(this.orient) * Mth.RAD_TO_DEG; }
    }

    // ---------------------------------------------------------------- 步进（含故障注入）

    static final FlightStack.Sensors S = new FlightStack.Sensors();
    static final FlightStack.Command C = new FlightStack.Command();
    static final FlightInput IN = new FlightInput();

    /** 传感器噪声幅度（格 / 格每 tick）；0 = 关闭。 */
    static double noisePos;
    static double noiseSpeed;
    /** 每 N tick 丢 1 帧传感器（沿用上一帧）；0 = 关闭。 */
    static int dropEvery;
    static int stepCount;
    static boolean primed;
    static long noiseSeed = 0x9E3779B97F4A7C15L;

    static void fill(Body b) {
        S.onGround = b.bodyOnGround();
        S.speed = (float) b.vel.length();
        S.vy = (float) b.vel.y;
        S.y = b.y;
        S.groundY = b.groundY;
        S.groundAhead = b.groundAhead;
        S.probe = Math.max(64.0D, S.speed * 150.0D);
        S.terrainAhead = b.terrainAhead < 0.0D ? S.probe : Math.min(b.terrainAhead, S.probe);
        S.heading = b.heading();
        S.pitchDeg = b.pitch();
        S.bankDeg = b.bank();
        S.upY = b.orient.transform(new Vector3f(0.0F, 1.0F, 0.0F)).y;
        S.x = b.x;
        S.z = b.z;
        S.gearDown = b.gearDown;
        if (noisePos > 0.0D || noiseSpeed > 0.0D) {
            noiseSeed = noiseSeed * 6364136223846793005L + 1442695040888963407L;
            double u1 = ((noiseSeed >>> 33) & 0x7FFFFFFF) / (double) 0x7FFFFFFF - 0.5D;
            noiseSeed = noiseSeed * 6364136223846793005L + 1442695040888963407L;
            double u2 = ((noiseSeed >>> 33) & 0x7FFFFFFF) / (double) 0x7FFFFFFF - 0.5D;
            S.y += u1 * 2.0D * noisePos;
            S.x += u1 * 2.0D * noisePos;
            S.speed += (float) (u2 * 2.0D * noiseSpeed);
            S.vy += (float) (u2 * noiseSpeed);
        }
    }

    static void step(Body b, FlightStack stack, FlightSpec spec) {
        stepCount++;
        boolean drop = dropEvery > 0 && primed && stepCount % dropEvery == 0;
        if (!drop) {
            fill(b);
            primed = true;
        }
        stack.tick(b.model, spec, S, C);
        IN.reset();
        IN.pitch = C.pitch;
        IN.turn = C.turn;
        IN.actions = C.actions;
        if ((C.actions & FlightInput.ACT_GEAR_TOGGLE) != 0) {
            b.gearDown = !b.gearDown;
        }
        // 与实体同构：AI 驾驶且已离地才置直控标志
        b.model.maneuverMode = S.onGround ? 0 : FlightModel.MANEUVER_BOT_PILOT;
        b.model.step(b, IN, true);
    }

    static void resetFaults() {
        noisePos = 0.0D;
        noiseSpeed = 0.0D;
        dropEvery = 0;
        stepCount = 0;
        primed = false;
        noiseSeed = 0x9E3779B97F4A7C15L;
    }

    // ---------------------------------------------------------------- 工具

    static final class Result {
        String name;
        boolean ok;
        String detail = "";
    }

    /** 坡度翻转计数（滞回：|坡度|>12° 才算进入一侧）。 */
    static final class Flip {
        private int sign = 0;
        int count = 0;

        void sample(float bank) {
            int s = bank > 12.0F ? 1 : bank < -12.0F ? -1 : 0;
            if (s != 0) {
                if (this.sign != 0 && s != this.sign) {
                    this.count++;
                }
                this.sign = s;
            }
        }
    }

    static double bearingTo(Body b, double tx, double tz) {
        double dx = tx - b.x;
        double dz = tz - b.z;
        double len = Math.max(1.0E-4D, Math.hypot(dx, dz));
        Vector3f nose = b.orient.transform(new Vector3f(0.0F, 0.0F, -1.0F));
        double dot = Mth.clamp(((dx / len) * nose.x + (dz / len) * nose.z)
                / Math.max(1.0E-4D, Math.hypot(nose.x, nose.z)), -1.0D, 1.0D);
        return Math.toDegrees(Math.acos(dot));
    }

    static boolean finite(Body b) {
        return Double.isFinite(b.x) && Double.isFinite(b.y) && Double.isFinite(b.z)
                && Double.isFinite(b.vel.x) && Double.isFinite(b.vel.y) && Double.isFinite(b.vel.z);
    }

    /** 巡航起步（离地巡航高度 + 巡航速度），返回已进入 CRUISE 的栈。 */
    static FlightStack cruise(Body b, FlightSpec spec, double agl) {
        FlightStack stack = new FlightStack(60.0F, 28.0F, (float) agl, 0.0D, 0.0D, 180.0F, agl, 0.0D);
        for (int t = 0; t < 200; t++) {
            step(b, stack, spec);
        }
        return stack;
    }

    // ---------------------------------------------------------------- 机动技能

    static final class Run {
        boolean crashed;
        boolean done;
        boolean level;
        String result = "";
        float accumHdg;
        float vMin = 99.0F;
        float pitchAvg;
        float bankMax;
        double aglMin = 1.0E9D;
        double aglMax = -1.0E9D;
        int ticks;
    }

    static Run runManeuver(FlightSpec spec, FlightStack.Maneuver m, int a, int b2, boolean right,
                           double agl, int maxTicks) {
        resetFaults();
        Body b = new Body(spec, agl, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        FlightStack stack = cruise(b, spec, agl);
        Run r = new Run();
        if (stack.state() != FlightStack.State.CRUISE) {
            r.result = "未能进入巡航";
            return r;
        }
        stack.runManeuver(m, a, b2, right);
        float prev = b.heading();
        float pitchSum = 0.0F;
        int pitchN = 0;
        for (int t = 0; t < maxTicks; t++) {
            step(b, stack, spec);
            r.ticks = t;
            r.accumHdg += Math.abs(Mth.wrapDegrees(b.heading() - prev));
            prev = b.heading();
            double cur = b.y - b.groundY;
            r.aglMin = Math.min(r.aglMin, cur);
            r.aglMax = Math.max(r.aglMax, cur);
            r.vMin = Math.min(r.vMin, (float) b.vel.length());
            r.bankMax = Math.max(r.bankMax, Math.abs(b.bank()));
            if (stack.state() == FlightStack.State.MANEUVER && stack.maneuver() == m && t > 20) {
                pitchSum += b.pitch();
                pitchN++;
            }
            if (b.bodyOnGround() || !finite(b)) {
                r.crashed = true;
                break;
            }
            if (stack.state() == FlightStack.State.CRUISE && t > 10) {
                break;
            }
        }
        r.done = stack.state() == FlightStack.State.CRUISE;
        r.result = stack.lastManeuverResult();
        r.level = Math.abs(b.bank()) < 6.0F && Math.abs(b.pitch()) < 12.0F;
        r.pitchAvg = pitchN > 0 ? pitchSum / pitchN : 0.0F;
        return r;
    }

    static Result maneuverCase(String name, Run r, boolean expectComplete, String extra) {
        Result res = new Result();
        res.name = name;
        res.ok = r.done && !r.crashed && r.level
                && (expectComplete ? "完成".equals(r.result) : true);
        res.detail = String.format(Locale.ROOT,
                "结果=%s 完成态=%s 坠毁=%s 回平=%s 航向累积 %.0f° 俯仰均 %.1f° 最低离地 %.1f 最低速 %.2f 最大坡度 %.0f° %s",
                r.result, r.done, r.crashed, r.level, r.accumHdg, r.pitchAvg, r.aglMin, r.vMin,
                r.bankMax, extra);
        return res;
    }

    // ---------------------------------------------------------------- 场景

    /** 起飞：地面滑跑 → 抬轮 → 爬升 → 进入巡航。 */
    static Result takeoff(String name, FlightSpec spec) {
        resetFaults();
        Body b = new Body(spec, 0.0D, 0.0D, 0.0F, 0.0F);
        FlightStack stack = new FlightStack(60.0F, 28.0F, 70.0F, 0.0D, 0.0D, 180.0F, 0.0D, 0.0D);
        Result r = new Result();
        r.name = name;
        int liftoff = -1;
        boolean crashed = false;
        double maxAgl = 0.0D;
        for (int t = 0; t < 1500; t++) {
            step(b, stack, spec);
            double agl = b.y - b.groundY;
            maxAgl = Math.max(maxAgl, agl);
            if (liftoff < 0 && !b.bodyOnGround()) {
                liftoff = t;
            } else if (liftoff >= 0 && t > liftoff + 20 && b.bodyOnGround()) {
                crashed = true;
                break;
            }
        }
        r.ok = !crashed && stack.state() == FlightStack.State.CRUISE && maxAgl >= 60.0D;
        r.detail = String.format(Locale.ROOT, "离地@%d 状态=%s 最高离地 %.1f 坠毁=%s",
                liftoff, stack.state(), maxAgl, crashed);
        return r;
    }

    /** 意图：转到指定航向（+90°），收敛且不振荡。 */
    static Result turnToHeading(String name, FlightSpec spec) {
        resetFaults();
        Body b = new Body(spec, 70.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        FlightStack stack = cruise(b, spec, 70.0D);
        Result r = new Result();
        r.name = name;
        float target = Mth.wrapDegrees(b.heading() + 90.0F);
        stack.gotoHeading(target);
        Flip flip = new Flip();
        int settled = 0;
        boolean crashed = false;
        for (int t = 0; t < 800; t++) {
            step(b, stack, spec);
            flip.sample(b.bank());
            float err = Math.abs(Mth.wrapDegrees(target - b.heading()));
            settled = err < 3.0F ? settled + 1 : 0;
            if (b.bodyOnGround()) {
                crashed = true;
                break;
            }
        }
        float err = Math.abs(Mth.wrapDegrees(target - b.heading()));
        r.ok = !crashed && settled >= 100 && flip.count <= 2 && err < 3.0F;
        r.detail = String.format(Locale.ROOT, "末态误差 %.1f° 稳定保持 %d tick 坡度翻转 %d 次",
                err, settled, flip.count);
        return r;
    }

    /** 巡航稳态三件套：航向保持 / 高度保持 / 速度保持。 */
    static Result hold(String name, FlightSpec spec, int ticks, boolean hdg, boolean alt, boolean spd) {
        resetFaults();
        Body b = new Body(spec, 70.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        FlightStack stack = cruise(b, spec, 70.0D);
        Result r = new Result();
        r.name = name;
        // 钉住航向意图：否则巡逻的定时掉头（900 tick）会干扰航向 / 速度判据
        stack.gotoHeading(b.heading());
        if (spd) {
            stack.holdSpeed(stack.cruiseSpeed());
        }
        float hdg0 = b.heading();
        double sum = 0.0D;
        int n = 0;
        double aglMin = 1.0E9D;
        double aglMax = -1.0E9D;
        float vMin = 99.0F;
        float vMax = 0.0F;
        float hdgErrMax = 0.0F;
        boolean crashed = false;
        for (int t = 0; t < ticks; t++) {
            step(b, stack, spec);
            double agl = b.y - b.groundY;
            aglMin = Math.min(aglMin, agl);
            aglMax = Math.max(aglMax, agl);
            vMin = Math.min(vMin, (float) b.vel.length());
            vMax = Math.max(vMax, (float) b.vel.length());
            hdgErrMax = Math.max(hdgErrMax, Math.abs(Mth.wrapDegrees(b.heading() - hdg0)));
            sum += agl - 70.0D;
            n++;
            if (b.bodyOnGround() || !finite(b)) {
                crashed = true;
                break;
            }
        }
        double meanErr = sum / Math.max(1, n);
        boolean ok = !crashed;
        if (hdg) {
            ok = ok && hdgErrMax < 3.0F;
        }
        if (alt) {
            ok = ok && Math.abs(meanErr) < 2.5D && (aglMax - aglMin) < 6.0D;
        }
        if (spd) {
            ok = ok && (vMax - vMin) < 0.12F;
        }
        r.ok = ok;
        r.detail = String.format(Locale.ROOT, "航向最大漂移 %.1f° 高度均偏 %+.2f 高度带 %.1f~%.1f 速度带 %.2f~%.2f",
                hdgErrMax, meanErr, aglMin, aglMax, vMin, vMax);
        return r;
    }

    /** 追击：直线慢速目标（1.6 格/t），应稳定滑入尾后跟踪位。 */
    static Result pursue(String name, FlightSpec spec) {
        resetFaults();
        Body b = new Body(spec, 70.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        FlightStack stack = cruise(b, spec, 70.0D);
        Result r = new Result();
        r.name = name;
        // 目标放在预热后 bot 正前方 300 格（预热已飞出 ~360 格，不能用绝对坐标）
        double tx = b.x;
        double ty = 120.0D;
        double tz = b.z - 300.0D;
        double minDist = 1.0E9D;
        double finalDist = 0.0D;
        double endBearing = 180.0D;
        boolean crashed = false;
        for (int t = 0; t < 1400; t++) {
            if (stack.state() == FlightStack.State.CRUISE) {
                stack.pursue(tx, ty, tz, 0.0D, 0.0D, -1.6D, 0.0D);
            }
            tz -= 1.6D;
            step(b, stack, spec);
            double d = Math.hypot(tx - b.x, tz - b.z);
            minDist = Math.min(minDist, d);
            finalDist = d;
            endBearing = bearingTo(b, tx, tz);
            if (b.bodyOnGround() || !finite(b)) {
                crashed = true;
                break;
            }
        }
        r.ok = !crashed && endBearing < 40.0D && finalDist < 320.0D && minDist < 160.0D;
        r.detail = String.format(Locale.ROOT, "咬合偏角 %.1f° 最小距离 %.0f 末段距离 %.0f 坠毁=%s",
                endBearing, minDist, finalDist, crashed);
        return r;
    }

    /** 持续规避：每 tick 刷新 300 tick，统计滚转翻转与掉高。 */
    static Result evade(String name, FlightSpec spec) {
        resetFaults();
        Body b = new Body(spec, 150.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        FlightStack stack = cruise(b, spec, 150.0D);
        Result r = new Result();
        r.name = name;
        Flip flip = new Flip();
        double aglMin = 1.0E9D;
        boolean crashed = false;
        for (int t = 0; t < 1000; t++) {
            if (t >= 300 && t < 600) {
                stack.evade();
            }
            step(b, stack, spec);
            if (t >= 300) {
                aglMin = Math.min(aglMin, b.y - b.groundY);
            }
            if (t >= 300 && t < 600) {
                flip.sample(b.bank());
            }
            if (b.bodyOnGround() || !finite(b)) {
                crashed = true;
                break;
            }
        }
        r.ok = !crashed && aglMin >= 110.0D && flip.count <= 5;
        r.detail = String.format(Locale.ROOT, "规避窗翻转 %d 次/300tick 最低离地 %.1f（起始 150） 坠毁=%s",
                flip.count, aglMin, crashed);
        return r;
    }

    /** 10 分钟无人值守巡逻（12000 tick）：不坠毁 / 高度带 / 航向不发散 / 速度带 / 翻转 ≤2 次每分钟。 */
    static Result patrol10min(String name, FlightSpec spec, int ticks) {
        resetFaults();
        Body b = new Body(spec, 70.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        FlightStack stack = cruise(b, spec, 70.0D);
        Result r = new Result();
        r.name = name;
        Flip flip = new Flip();
        double aglMin = 1.0E9D;
        double aglMax = -1.0E9D;
        float vMin = 99.0F;
        float vMax = 0.0F;
        float levelDeltaMax = 0.0F;
        float prevHdg = b.heading();
        boolean prevLevel = false;
        boolean crashed = false;
        for (int t = 0; t < ticks; t++) {
            step(b, stack, spec);
            flip.sample(b.bank());
            double agl = b.y - b.groundY;
            aglMin = Math.min(aglMin, agl);
            aglMax = Math.max(aglMax, agl);
            vMin = Math.min(vMin, (float) b.vel.length());
            vMax = Math.max(vMax, (float) b.vel.length());
            // 航向不发散：机翼水平（|坡度|<5°）的相邻两 tick 之间，航向变化应极小
            boolean levelNow = Math.abs(b.bank()) < 5.0F;
            if (levelNow && prevLevel) {
                levelDeltaMax = Math.max(levelDeltaMax,
                        Math.abs(Mth.wrapDegrees(b.heading() - prevHdg)));
            }
            prevHdg = b.heading();
            prevLevel = levelNow;
            if (b.bodyOnGround() || !finite(b)) {
                crashed = true;
                break;
            }
        }
        int minutes = Math.max(1, ticks / 1200);
        r.ok = !crashed && aglMin > 50.0D && aglMax < 130.0D && (vMax - vMin) < 0.30F
                && levelDeltaMax < 0.5F && flip.count <= 2 * minutes;
        r.detail = String.format(Locale.ROOT,
                "离地带 %.1f~%.1f 速度带 %.2f~%.2f 机翼水平时单tick航向变化 ≤%.2f° 翻转 %d 次/%d 分钟 坠毁=%s",
                aglMin, aglMax, vMin, vMax, levelDeltaMax, flip.count, minutes, crashed);
        return r;
    }

    /** 追击逐 tick 轨迹（诊断用）。 */
    static void tracePursue(FlightSpec spec, int every) {
        resetFaults();
        Body b = new Body(spec, 70.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        FlightStack stack = cruise(b, spec, 70.0D);
        double tx = b.x;
        double ty = 120.0D;
        double tz = b.z - 300.0D;
        System.out.printf(Locale.ROOT, "%5s %-8s %7s %6s %7s %7s %8s %7s%n",
                "tick", "state", "agl", "v", "bank", "pitch", "dist", "bearing");
        for (int t = 0; t < 1400; t++) {
            if (stack.state() == FlightStack.State.CRUISE) {
                stack.pursue(tx, ty, tz, 0.0D, 0.0D, -1.6D, 0.0D);
            }
            tz -= 1.6D;
            step(b, stack, spec);
            if (t % every == 0 || b.bodyOnGround()) {
                System.out.printf(Locale.ROOT, "%5d %-8s %7.1f %6.2f %+7.1f %+7.1f %8.0f %7.1f%n",
                        t, stack.state(), b.y - b.groundY, b.vel.length(), b.bank(), b.pitch(),
                        Math.hypot(tx - b.x, tz - b.z), bearingTo(b, tx, tz));
            }
            if (b.bodyOnGround()) {
                break;
            }
        }
    }

    /** 故障注入：传感器噪声（位置 ±1 格、速度 ±0.05）。 */
    static Result faultNoise(String name, FlightSpec spec) {
        resetFaults();
        noisePos = 1.0D;
        noiseSpeed = 0.05D;
        return patrol10min(name, spec, 3000);
    }

    /** 故障注入：起伏地形 + 前视遮挡。 */
    static Result faultTerrain(String name, FlightSpec spec) {
        resetFaults();
        Body b = new Body(spec, 70.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        FlightStack stack = cruise(b, spec, 70.0D);
        Result r = new Result();
        r.name = name;
        Flip flip = new Flip();
        double aglMin = 1.0E9D;
        boolean crashed = false;
        for (int t = 0; t < 3000; t++) {
            b.groundY = 18.0D * Math.sin(b.z / 70.0D) + (b.z < -500.0D ? 25.0D : 0.0D);
            double za = b.z + b.vel.z * 60.0D;
            b.groundAhead = 18.0D * Math.sin(za / 70.0D) + (za < -500.0D ? 25.0D : 0.0D);
            // 前方 250 格处一堵高 110 的山脊
            double d = b.z - (-250.0D - 1.6D * t);
            b.terrainAhead = d > 0.0D && d < 270.0D ? d : -1.0D;
            step(b, stack, spec);
            flip.sample(b.bank());
            aglMin = Math.min(aglMin, b.y - b.groundY);
            if (b.bodyOnGround() || !finite(b)) {
                crashed = true;
                break;
            }
        }
        r.ok = !crashed && aglMin > 50.0D && flip.count <= 8;
        r.detail = String.format(Locale.ROOT, "最低离地 %.1f 翻转 %d 次/150 秒 坠毁=%s",
                aglMin, flip.count, crashed);
        return r;
    }

    /** 故障注入：每 20 tick 丢 1 帧传感器。 */
    static Result faultDrop(String name, FlightSpec spec) {
        resetFaults();
        dropEvery = 20;
        return patrol10min(name, spec, 3000);
    }

    /** 机动尝试逐 tick 轨迹（诊断用）：看中止后改出能不能回平。 */
    static void traceManeuver(FlightSpec spec, FlightStack.Maneuver m, int every) {
        resetFaults();
        Body b = new Body(spec, 150.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        FlightStack stack = cruise(b, spec, 150.0D);
        stack.runManeuver(m, 0, 0, true);
        System.out.printf(Locale.ROOT, "%5s %-8s %-9s %5s %7s %6s %7s %7s %7s%n",
                "tick", "state", "maneuver", "rec", "agl", "v", "pitch", "bank", "rateP");
        for (int t = 0; t < 1200; t++) {
            step(b, stack, spec);
            if (t % every == 0) {
                System.out.printf(Locale.ROOT, "%5d %-8s %-9s %5s %7.1f %6.2f %+7.1f %+7.1f %+7.2f%n",
                        t, stack.state(), stack.maneuver(), stack.recovering(),
                        b.y - b.groundY, b.vel.length(), b.pitch(), b.bank(),
                        b.model.ratePitchDeg());
            }
            if (stack.state() == FlightStack.State.CRUISE && t > 10) {
                System.out.printf(Locale.ROOT, "END t=%d result=%s pitch=%+.1f bank=%+.1f%n",
                        t, stack.lastManeuverResult(), b.pitch(), b.bank());
                break;
            }
        }
    }

    // ---------------------------------------------------------------- 输出

    static void report(List<Result> rs) {
        int pass = 0;
        for (Result r : rs) {
            System.out.printf(Locale.ROOT, "[%s] %-22s %s%n", r.ok ? "PASS" : "FAIL", r.name, r.detail);
            if (r.ok) {
                pass++;
            }
        }
        System.out.printf(Locale.ROOT, "%n%d / %d PASS%n", pass, rs.size());
    }

    public static void main(String[] args) {
        System.out.println("=== 人机控制栈离线门禁（真实 FlightModel + FlightStack）===");
        if (args.length > 0 && args[0].equals("--trace-pursue")) {
            FlightSpec spec = args.length > 1 && args[1].equals("f22") ? FlightSpec.F22
                    : args.length > 1 && args[1].equals("f14") ? FlightSpec.F14 : FlightSpec.J20;
            tracePursue(spec, args.length > 2 ? Integer.parseInt(args[2]) : 25);
            return;
        }
        if (args.length > 0 && args[0].equals("--trace-loop")) {
            traceManeuver(FlightSpec.J20, FlightStack.Maneuver.LOOP,
                    args.length > 1 ? Integer.parseInt(args[1]) : 20);
            return;
        }
        List<Result> rs = new ArrayList<>();
        for (FlightSpec spec : new FlightSpec[]{FlightSpec.J20, FlightSpec.F22, FlightSpec.F14}) {
            String tag = spec == FlightSpec.J20 ? "J-20" : spec == FlightSpec.F22 ? "F-22" : "F-14";
            rs.add(takeoff(tag + " 起飞", spec));
            rs.add(turnToHeading(tag + " 转向收敛", spec));
            rs.add(hold(tag + " 航向保持", spec, 1200, true, false, false));
            rs.add(hold(tag + " 高度保持", spec, 2400, false, true, false));
            rs.add(hold(tag + " 速度保持", spec, 1200, false, false, true));
            rs.add(maneuverCase(tag + " 横滚", runManeuver(spec, FlightStack.Maneuver.ROLL, 1, 0, true, 150.0D, 800), true, ""));
            rs.add(maneuverCase(tag + " 急转180", runManeuver(spec, FlightStack.Maneuver.BREAK, 0, 0, true, 150.0D, 900), true, ""));
            rs.add(maneuverCase(tag + " 盘旋一圈", runManeuver(spec, FlightStack.Maneuver.ORBIT, 45, 1, true, 150.0D, 1200), true, ""));
            rs.add(maneuverCase(tag + " 跃升", runManeuver(spec, FlightStack.Maneuver.ZOOM, 0, 0, true, 150.0D, 400), true, ""));
            rs.add(maneuverCase(tag + " 俯冲", runManeuver(spec, FlightStack.Maneuver.DIVE, 25, 60, true, 150.0D, 400), true, ""));
            rs.add(maneuverCase(tag + " 爬升保持", runManeuver(spec, FlightStack.Maneuver.CLIMB, 20, 200, true, 150.0D, 600), true, ""));
            // 物理做不到的三件：只要求「尝试 + 安全中止 + 改出回巡航」，不要求完成
            rs.add(maneuverCase(tag + " 筋斗尝试", runManeuver(spec, FlightStack.Maneuver.LOOP, 0, 0, true, 150.0D, 1500), false, "（物理做不到：应安全中止）"));
            rs.add(maneuverCase(tag + " 殷麦曼尝试", runManeuver(spec, FlightStack.Maneuver.IMMELMANN, 0, 0, true, 150.0D, 1500), false, "（物理做不到：应安全中止）"));
            rs.add(maneuverCase(tag + " 眼镜蛇尝试", runManeuver(spec, FlightStack.Maneuver.COBRA, 0, 0, true, 150.0D, 1200), false, "（物理做不到：应安全中止）"));
            rs.add(pursue(tag + " 追击咬尾", spec));
            rs.add(evade(tag + " 持续规避", spec));
            rs.add(patrol10min(tag + " 巡逻10分钟", spec, 12000));
        }
        // 故障注入只跑 J-20（噪声/地形/丢帧）
        rs.add(faultNoise("J-20 故障:传感器噪声", FlightSpec.J20));
        rs.add(faultTerrain("J-20 故障:起伏地形", FlightSpec.J20));
        rs.add(faultDrop("J-20 故障:丢帧", FlightSpec.J20));
        report(rs);
    }
}
