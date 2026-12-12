import chinese.steel.com.entity.FlightBody;
import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.FlightSpec;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/**
 * <b>无人离机物理模拟</b>——复现「驾驶员以某初态离机后，服务端无人物理 +
 * AircraftDismount.applySpeedFade」联合作用下机体 120 tick 的行为。
 *
 * <p>目的：定位用户报告的「离机后无人状态来回拉回」现象。观测：
 * 水平速度是否存在锯齿/回弹、迎角与失速判定是否振荡、坡度是否被
 * 失速安全网（forceLevel）来回拉平。
 *
 * <p>运行：
 * <pre>
 *   javac @tools/javac.args -d tools/harness tools/F14UnmannedFadeTest.java
 *   java  -cp @tools/javac.args F14UnmannedFadeTest
 * </pre>
 */
public final class F14UnmannedFadeTest {

    private static final int TICKS = 120;

    /** 与 AircraftDismount 相同的衰减窗口/下限（该类依赖 MC 运行时，测试内联等价逻辑）。 */
    private static final int SPEED_FADE_TICKS = 40;
    private static final double SPEED_FADE_FLOOR = 0.15D;

    /** 内联版 AircraftDismount.applySpeedFade（数学等价，仅作用于水平分量）。 */
    private static Vec3 applySpeedFade(double initialHorizontal, int[] ticksLeft,
                                       boolean onGround, Vec3 current) {
        if (ticksLeft[0] <= 0) {
            return current;
        }
        if (!onGround) {
            // 空中不压速度（2026-12-04）：只消耗窗口，保留自然滑翔轨迹
            if (--ticksLeft[0] <= 0) {
                ticksLeft[0] = 0;
            }
            return current;
        }
        double t = 1.0D - ticksLeft[0] / (double) SPEED_FADE_TICKS;
        double eased = t * t * (3.0D - 2.0D * t);
        double target = initialHorizontal * (1.0D - (1.0D - SPEED_FADE_FLOOR) * eased);
        ticksLeft[0]--;
        double currentHorizontal = Math.hypot(current.x, current.z);
        if (currentHorizontal <= target || currentHorizontal < 1.0E-4D) {
            return current;
        }
        double k = target / currentHorizontal;
        return new Vec3(current.x * k, current.y, current.z * k);
    }

    public static void main(String[] args) {
        // 场景 1：平飞巡航离机（水平速度 2.0）
        run("平飞 v2.0", 2.0D, 0.0F, 0.0F);
        // 场景 2：带坡度离机（正在转弯时下机）
        run("带坡30° v1.5", 1.5D, 30.0F, 0.0F);
        // 场景 3：低速平飞离机（容易失速）
        run("低速 v0.8", 0.8D, 0.0F, 0.0F);
        // 场景 4：爬升离机
        run("爬升15° v1.6", 1.6D, 0.0F, 15.0F);
    }

    /** @param v0 水平速度（格/tick） @param bank0 初始坡度（度） @param pitch0 初始俯仰（度） */
    private static void run(String name, double v0, float bank0, float pitch0) {
        System.out.println("=== " + name + " ===");
        Body b = new Body();
        FlightModel fm = new FlightModel(FlightSpec.f14(20.0F));
        b.pos = new Vec3(0.0D, 200.0D, 0.0D);
        b.vel = new Vec3(0.0D, 0.0D, -v0);
        // 姿态：机头 = 局部 -Z（FlightModel 约定），与世界速度 (0,0,-v) 一致；
        // 再叠加坡度/俯仰。单位四元数为平飞基准，不再 rotateY(π)（那会把机头
        // 转到 +Z，与速度反向 = 倒飞尾冲，物理完全不同）。
        Quaternionf q = new Quaternionf();
        if (bank0 != 0.0F) {
            q.rotateZ((float) Math.toRadians(bank0));
        }
        if (pitch0 != 0.0F) {
            q.rotateX((float) Math.toRadians(-pitch0));
        }
        b.orient.set(q);
        // 无人：油门清零 + 操纵瞬态清零（复刻 adoptDismountState）
        fm.setThrottle(0.0F);
        fm.resetControlTransients();
        final double fadeInit = Math.hypot(b.vel.x, b.vel.z);
        int[] fadeTicks = {SPEED_FADE_TICKS};

        FlightInput in = new FlightInput();   // 无人恒零输入
        System.out.printf("%-5s %9s %9s %8s %8s %8s %8s %7s%n",
                "tick", "posH", "posY", "vH", "vY", "bank", "pitch", "aoa");
        double prevPosH = 0.0D;
        double prevBank = 0.0D;
        int reversalsH = 0;
        int reversalsBank = 0;
        for (int t = 0; t < TICKS; t++) {
            fm.step(b, in, false);
            // 服务端无人管线：step 后应用平滑衰减
            b.vel = applySpeedFade(fadeInit, fadeTicks, b.bodyOnGround(), b.vel);

            if (t % 10 == 0 || t < 10) {
                double posH = Math.hypot(b.pos.x, b.pos.z);
                double bank = Math.toDegrees(Math.atan2(
                        b.orient.transform(new org.joml.Vector3f(1, 0, 0)).y * -1,
                        b.orient.transform(new org.joml.Vector3f(0, 1, 0)).y));
                double pitch = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1,
                        b.orient.transform(new org.joml.Vector3f(0, 0, -1)).y))));
                System.out.printf("%-5d %9.2f %9.2f %8.3f %8.3f %8.1f %8.1f %7.1f%n",
                        t, posH, b.pos.y, Math.hypot(b.vel.x, b.vel.z), b.vel.y,
                        bank, pitch, fm.angleOfAttackDeg());
            }
            // 统计水平位置倒退（回拉）与坡度方向反转
            double posH = Math.hypot(b.pos.x, b.pos.z);
            if (t > 0) {
                if (posH < prevPosH - 1.0E-4D) {
                    reversalsH++;
                }
                double bank = Math.toDegrees(Math.atan2(
                        b.orient.transform(new org.joml.Vector3f(1, 0, 0)).y * -1,
                        b.orient.transform(new org.joml.Vector3f(0, 1, 0)).y));
                if (Math.abs(bank - prevBank) > 0.5D
                        && Math.signum(bank) != Math.signum(prevBank)
                        && Math.abs(bank) > 1.0D) {
                    reversalsBank++;
                }
                prevBank = bank;
            }
            prevPosH = posH;
            if (b.pos.y < 0.0D) {
                System.out.println("  → 落地于 tick " + t);
                break;
            }
        }
        System.out.printf("汇总：水平位置回拉 %d 次，坡度方向反转 %d 次%n%n",
                reversalsH, reversalsBank);
    }

    /** 最小 FlightBody 桩体（无碰撞，落地即停）。 */
    private static final class Body implements FlightBody {
        Vec3 pos = Vec3.ZERO;
        Vec3 vel = Vec3.ZERO;
        final Quaternionf orient = new Quaternionf();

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

    private F14UnmannedFadeTest() {
    }
}
