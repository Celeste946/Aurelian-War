import chinese.steel.com.entity.FlightBody;
import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.FlightSpec;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Locale;

/**
 * 方向舵智能辅助（A 侧滑自动抑制 + C 地面 A/D 兼转向）的<b>行为探针</b>。
 *
 * <h2>为什么单独写一个台子</h2>
 * {@code F14StepEquivalence} 是<b>逐位等价性</b>基线：它只回答「行为变没变」，不回答
 * 「变得对不对」。本台用同一份生产 {@code FlightModel.step()} 跑三段定向场景，
 * 把<b>机头偏航率（由姿态实测）/ 滚转率 / 侧滑角</b>打出来，直接对照预期：
 *
 * <table border="1">
 *   <tr><th>场景</th><th>输入</th><th>预期</th></tr>
 *   <tr><td>1 地面转向（C）</td><td>滑跑中只按 D（{@code turn=+1}，{@code yaw=0}）</td>
 *       <td>机头偏航率 ≠ 0（转向），<b>滚转率 ≈ 0</b>（地面不再攒滚转杆）</td></tr>
 *   <tr><td>2 空中协调（A）</td><td>空中准星固定偏右 20°（鼠标瞄准给舵），不碰 Q/E</td>
 *       <td>侧滑角被自动协调压住（对照改动前同一场景的数值）</td></tr>
 *   <tr><td>3 手动超控（A 的衰减）</td><td>空中按住 E 蹬满舵</td>
 *       <td>仍能制造侧滑（自动协调按 {@code yawManual} 归零）</td></tr>
 * </table>
 *
 * <p>偏航率<b>从姿态实测</b>（机头航向的逐 tick 差），不是读 {@code rateYaw} ——
 * 那是私有字段，而且实测值才是「飞机真的转了多少」。
 *
 * <h2>用法</h2>
 * <pre>
 * javac -encoding UTF-8 -cp "build/classes/java/main;$MC_JAR;$JOML" \
 *       -d artifacts/intermediate/rudder tools/RudderAssistProbe.java
 * java -cp "artifacts/intermediate/rudder;build/classes/java/main;$MC_JAR;$JOML" RudderAssistProbe
 * </pre>
 * 改动前后各跑一次，比较三行的 {@code maxYaw / maxRoll / maxBeta}。
 */
public final class RudderAssistProbe {

    static final class Body implements FlightBody {
        final Quaternionf orient = new Quaternionf().rotateY((float) Math.PI);
        final FlightModel model = new FlightModel(FlightSpec.F14);
        Vec3 vel = Vec3.ZERO;
        double x;
        double y;
        double z;
        boolean onGround = true;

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
            this.x += movement.x;
            this.y += movement.y;
            this.z += movement.z;
            if (this.y <= 0.0D) {
                this.y = 0.0D;
                if (this.vel.y < 0.0D) {
                    this.vel = new Vec3(this.vel.x, 0.0D, this.vel.z);
                }
                this.onGround = true;
            } else {
                this.onGround = false;
            }
        }

        @Override
        public boolean bodyOnGround() {
            return this.onGround;
        }

        @Override
        public boolean isGearDown() {
            return true;
        }

        @Override
        public double bodyX() {
            return this.x;
        }

        @Override
        public double bodyY() {
            return this.y;
        }

        @Override
        public double bodyZ() {
            return this.z;
        }
    }

    /** 机头航向（度）：与 {@code FlightModel.updateStick} 的 bodyYaw 同式。 */
    private static double headingDeg(Body body) {
        Vector3f nose = body.orient.transform(new Vector3f(0.0F, 0.0F, -1.0F));
        return Math.toDegrees(Math.atan2(-nose.x, nose.z));
    }

    private static double wrapDeg(double d) {
        while (d > 180.0D) {
            d -= 360.0D;
        }
        while (d < -180.0D) {
            d += 360.0D;
        }
        return d;
    }

    /**
     * 跑到空中并稳定：与 {@code F14StepEquivalence} 的起飞时间线逐段一致
     * （地面静止 40 → 滑跑加速 90 → 抬轮 50 → 加力爬升 80），再平飞配平 60 tick。
     */
    private static void takeoff(Body body, FlightInput in) {
        run(body, in, 40, 0.0F, 0.0F, 0.0F, 0, false);
        run(body, in, 90, 0.0F, 0.0F, 0.0F, 1, false);
        run(body, in, 50, 1.0F, 0.0F, 0.0F, 1, false);
        in.set(FlightInput.ACT_AFTERBURNER, true);
        run(body, in, 80, 0.35F, 0.0F, 0.0F, 1, false);
        in.set(FlightInput.ACT_AFTERBURNER, false);
        for (int i = 0; i < 60; i++) {
            in.pitch = 0.0F;
            in.turn = 0.0F;
            in.yaw = 0.0F;
            in.set(FlightInput.ACT_THROTTLE_UP, true);
            in.hasAim = true;
            in.aimYaw = (float) headingDeg(body);
            in.aimPitch = 0.0F;
            body.model.step(body, in, true);
        }
        System.out.printf(Locale.ROOT, "   [takeoff] alt=%.2f airspeed=%.3f onGround=%s%n",
                body.y, body.model.airspeed(), body.onGround);
    }

    private static void run(Body body, FlightInput in, int ticks, float pitch, float turn,
                            float yaw, int throttleDir, boolean aim) {
        in.pitch = pitch;
        in.turn = turn;
        in.yaw = yaw;
        in.set(FlightInput.ACT_THROTTLE_UP, throttleDir > 0);
        in.set(FlightInput.ACT_THROTTLE_DOWN, throttleDir < 0);
        in.hasAim = aim;
        for (int i = 0; i < ticks; i++) {
            body.model.step(body, in, true);
        }
    }

    private static void report(String title, Body body, double maxYaw, double maxRoll,
                               double maxBeta) {
        System.out.printf(Locale.ROOT,
                "%-30s onGround=%-5s alt=%.2f  airspeed=%.3f  maxYaw=%.4f°/t  maxRoll=%.4f°/t  maxBeta=%.3f°%n",
                title, body.onGround, body.y, body.model.airspeed(), maxYaw, maxRoll, maxBeta);
    }

    public static void main(String[] args) {
        // ---------------- 场景 1：地面 A/D 兼作前轮转向 ----------------
        {
            Body body = new Body();
            FlightInput in = new FlightInput();
            run(body, in, 70, 0.0F, 0.0F, 0.0F, 1, false);   // 滑跑加速
            double maxYaw = 0.0D;
            double maxRoll = 0.0D;
            double maxBeta = 0.0D;
            double prev = headingDeg(body);
            for (int i = 0; i < 40; i++) {
                in.pitch = 0.0F;
                in.turn = 1.0F;      // 只按 D
                in.yaw = 0.0F;       // 不碰 Q/E
                in.hasAim = false;
                body.model.step(body, in, true);
                double h = headingDeg(body);
                maxYaw = Math.max(maxYaw, Math.abs(wrapDeg(h - prev)));
                prev = h;
                maxRoll = Math.max(maxRoll, Math.abs(body.model.rateRollDeg()));
                maxBeta = Math.max(maxBeta, Math.abs(body.model.sideslipDeg()));
            }
            report("1 地面 A/D 转向（turn=+1）", body, maxYaw, maxRoll, maxBeta);
            if (maxYaw < 0.05D) {
                System.out.println("   ✗ 期望机头转向（偏航率 > 0），实际几乎为 0");
            }
            if (maxRoll > 0.05D) {
                System.out.println("   ✗ 期望地面不再压坡（滚转率 ≈ 0），实际 " + maxRoll);
            }
        }

        // ---------------- 场景 2：空中鼠标瞄准给舵 + 自动协调 ----------------
        {
            Body body = new Body();
            FlightInput in = new FlightInput();
            takeoff(body, in);
            double maxBeta = 0.0D;
            double maxYaw = 0.0D;
            double maxRoll = 0.0D;
            double prev = headingDeg(body);
            in.set(FlightInput.ACT_AFTERBURNER, true);
            for (int i = 0; i < 60; i++) {
                in.pitch = 0.05F;
                in.turn = 0.0F;      // 不按 A/D，滚转由鼠标瞄准驱动
                in.yaw = 0.0F;       // 不碰 Q/E
                in.hasAim = true;
                // 准星固定偏右 12°：持续横向瞄准（与真实驾驶一致）
                in.aimYaw = (float) (headingDeg(body) + 12.0D);
                in.aimPitch = 0.0F;
                body.model.step(body, in, true);
                double h = headingDeg(body);
                maxYaw = Math.max(maxYaw, Math.abs(wrapDeg(h - prev)));
                prev = h;
                maxBeta = Math.max(maxBeta, Math.abs(body.model.sideslipDeg()));
                maxRoll = Math.max(maxRoll, Math.abs(body.model.rateRollDeg()));
            }
            report("2 空中鼠标瞄准（无 Q/E）", body, maxYaw, maxRoll, maxBeta);
        }

        // ---------------- 场景 3：空中 Q/E 蹬满舵（手动超控）----------------
        {
            Body body = new Body();
            FlightInput in = new FlightInput();
            takeoff(body, in);
            double maxBeta = 0.0D;
            double maxYaw = 0.0D;
            double maxRoll = 0.0D;
            double prev = headingDeg(body);
            in.set(FlightInput.ACT_AFTERBURNER, true);
            for (int i = 0; i < 60; i++) {
                in.pitch = 0.05F;
                in.turn = 0.0F;
                in.yaw = 1.0F;       // 按住 E
                in.hasAim = true;
                in.aimYaw = (float) headingDeg(body);
                in.aimPitch = 0.0F;
                body.model.step(body, in, true);
                double h = headingDeg(body);
                maxYaw = Math.max(maxYaw, Math.abs(wrapDeg(h - prev)));
                prev = h;
                maxBeta = Math.max(maxBeta, Math.abs(body.model.sideslipDeg()));
                maxRoll = Math.max(maxRoll, Math.abs(body.model.rateRollDeg()));
            }
            report("3 空中 Q/E 满舵（手动侧滑）", body, maxYaw, maxRoll, maxBeta);
        }

        System.out.println("（对照：把同一台子在改动前的 class 上跑一遍，比较三行数值）");
    }

    private RudderAssistProbe() {
    }
}
