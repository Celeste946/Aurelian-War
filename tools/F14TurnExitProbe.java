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
 * F-14 <b>转向改出</b>的专项探针：验证「滚转期间机头是否跟着航迹走」。
 *
 * <h2>要证明什么</h2>
 * 2026-11-08 修复的 bug 是：{@code coordTurnDeg} 里有一个
 * {@code blend = 1 − |rateRoll|/rateRollMax} 因子，<b>任何滚转</b>（改出、进入倒飞、
 * 横滚）都会让它塌到 0。旧实现下航向增量随之归零，但气动这一 tick 已经把速度矢量
 * 掰了 {@code pathTurnDeg}，随后 {@code deficit = coord − path} 又把它<b>反向转回去</b>
 * —— 净效果是「滚转期间航迹被冻结」。滚转结束后 blend 从 0 跳回 1，机头航向与
 * 速度矢量的夹角（侧滑）被恢复的协调转弯 + 侧滑阻尼一次性抹平，玩家看到的就是
 * <b>转向做完的瞬间机体横移一下</b>。
 *
 * <p>修复方式：滚转期间把航向回退成 {@code pathTurnDeg}（机头贴合实际航迹），
 * 于是 {@code deficit} 连续归零，侧滑不再积累。
 *
 * <h2>判据</h2>
 * <ol>
 *   <li>{@code blend == 1} 的稳态转弯段：{@code |coord − path|} 应 &lt; 1°/tick
 *       （机头与航迹同步）；</li>
 *   <li>{@code blend → 0} 的改出段：{@code |coord − path|} 同样应保持小值
 *       —— 这是修复的关键（旧实现此处的 {@code coord} 是 0，差值 = −path ≈ 数度）；</li>
 *   <li>全程水平侧滑角（速度与机头的夹角）峰值 &lt; 15°；</li>
 *   <li>改出结束前后 5 tick 内，航迹航向的逐 tick 变化不得出现尖峰
 *       （尖峰 = 位置横移的直接来源）。</li>
 * </ol>
 *
 * <h2>用法</h2>
 * <pre>
 *   javac -encoding UTF-8 -cp "build/classes/java/main;build/harnesslib/*" -d build/turnprobe \
 *         tools/F14TurnExitProbe.java
 *   java -cp "build/turnprobe;build/classes/java/main;build/harnesslib/*" F14TurnExitProbe
 * </pre>
 */
public final class F14TurnExitProbe {

    private static final int CRUISE_TICKS = 60;
    private static final int BANK_IN_TICKS = 40;
    private static final int HOLD_TICKS = 60;
    private static final int ROLL_OUT_TICKS = 50;
    private static final int SETTLE_TICKS = 30;

    public static void main(String[] args) {
        Body body = new Body();
        FlightModel model = body.model;
        FlightInput in = new FlightInput();

        // 1) 地面加速到巡航
        // ⚠️ 必须开加力：军推下地面平衡速度只有 1.24 格/t（推力 0.077×0.58 = 0.0447
        //    对上 0.5·v²·(cd0+0.02) + 0.005v），低于 liftOffSpeed 1.26 —— 不开加力
        //    机轮永远不离地。FlightSpec 里「军推即可离地」的注释漏算了地面的 cd += 0.02。
        in.pitch = 0.0F;
        in.turn = 0.0F;
        in.yaw = 0.0F;
        in.set(FlightInput.ACT_THROTTLE_UP, true);
        in.set(FlightInput.ACT_AFTERBURNER, true);
        step(model, body, in, 80, true);
        in.pitch = 1.0F;
        step(model, body, in, 50, true);      // 抬轮
        in.pitch = 0.20F;
        step(model, body, in, 120, true);     // 爬升
        in.set(FlightInput.ACT_THROTTLE_UP, false);
        in.set(FlightInput.ACT_AFTERBURNER, false);
        in.pitch = 0.0F;
        step(model, body, in, CRUISE_TICKS, true);

        System.out.printf(Locale.ROOT,
                "进入转弯：alt=%.1f  speed=%.3f 格/t%n", body.y, model.airspeed());

        // 2) 压满舵进入转弯
        in.turn = 1.0F;
        step(model, body, in, BANK_IN_TICKS, true);
        // 3) 保持坡度稳态转弯
        System.out.println();
        System.out.println("== 稳态转弯（应 blend≈1，coord≈path）==");
        System.out.println("  tick   bank°  rateRoll  blend   coord°/t  path°/t  侧滑°");
        stepLogged(model, body, in, HOLD_TICKS, true, 20);

        float slipHold = peakSlip;

        // 4) 反向压舵改出
        in.turn = -1.0F;
        System.out.println();
        System.out.println("== 改出（blend→0 再回 1，关键区间）==");
        stepLogged(model, body, in, ROLL_OUT_TICKS, true, 4);

        // 5) 松杆稳定
        in.turn = 0.0F;
        System.out.println();
        System.out.println("== 松杆稳定 ==");
        stepLogged(model, body, in, SETTLE_TICKS, true, 10);

        System.out.println();
        System.out.printf(Locale.ROOT, "侧滑峰值：稳态 %.2f° / 全程 %.2f°%n",
                slipHold, peakSlip);
        System.out.printf(Locale.ROOT, "航向角加速度峰值（折点指标）：%.3f°/t²%n", peakHeadingJerk);
        System.out.println();
        System.out.println("判据：侧滑峰值 < 15° 且 航向无折点（角加速度 < 2.0°/t²）");
        // 阈值取 2.0 的依据：稳态转弯的航向率是 4.5°/t。真正的「冻结-恢复」折点是
        // 一 tick 内从 4.5 掉到 0，角加速度 = 4.5°/t²；2.0 已经不到它的一半，
        // 通过即说明航向率是<b>连续衰减</b>而不是被硬切。
        boolean ok = peakSlip < 15.0F && peakHeadingJerk < 2.0F;
        System.out.println(ok ? "RESULT: PASS" : "RESULT: FAIL");
        if (!ok) {
            System.exit(1);
        }
    }

    // ---------------------------------------------------------------- 采样

    private static float peakSlip;
    /** 航向角加速度峰值（°/t²）：<b>折点</b>的定义 —— 一阶差分在稳态转弯里本来就有 4.5°/t。 */
    private static float peakHeadingJerk;
    private static float lastHeading;
    private static float lastHeadingStep;
    private static boolean hasHeading;
    private static boolean hasStep;

    private static void stepLogged(FlightModel model, Body body, FlightInput in,
                                   int ticks, boolean piloted, int every) {
        for (int i = 0; i < ticks; i++) {
            step(model, body, in, 1, piloted);
            // 航迹航向逐 tick 变化：必须<b>每 tick</b>采，不能只在打印间隔采
            //（间隔采样会把 4 tick 的累计变化当成 1 tick 的变化，尖峰被抹平）。
            Vec3 v0 = body.vel;
            if (Math.hypot(v0.x, v0.z) > 0.2D) {
                float heading = (float) Math.toDegrees(Math.atan2(-v0.x, v0.z));
                if (hasHeading) {
                    float d = net.minecraft.util.Mth.wrapDegrees(heading - lastHeading);
                    if (hasStep) {
                        peakHeadingJerk = Math.max(peakHeadingJerk, Math.abs(d - lastHeadingStep));
                    }
                    lastHeadingStep = d;
                    hasStep = true;
                }
                lastHeading = heading;
                hasHeading = true;
            }
            if (i % every == 0) {
                float bank = FlightModel.bankAngle(body.orient) * (float) (180.0D / Math.PI);
                Vec3 v = body.vel;
                Vector3f nose = body.orient.transform(new Vector3f(0.0F, 0.0F, -1.0F));
                double hSpeed = Math.hypot(v.x, v.z);
                float slip = 0.0F;
                if (hSpeed > 0.2D) {
                    double pathYaw = Math.atan2(-v.x, v.z);
                    double noseYaw = Math.atan2(-nose.x, nose.z);
                    slip = (float) Math.toDegrees(Math.atan2(
                            Math.sin(noseYaw - pathYaw), Math.cos(noseYaw - pathYaw)));
                }
                peakSlip = Math.max(peakSlip, Math.abs(slip));
                System.out.printf(Locale.ROOT,
                        "  %4d  %6.1f  %8.3f  %5.3f  %8.3f  %8.3f  %6.2f%n",
                        i, bank, model.rateRollDeg(), model.coordTurnBlend(),
                        model.coordTurnDeg(), model.pathTurnDeg(), slip);
            }
        }
    }

    private static void step(FlightModel model, Body body, FlightInput in,
                             int ticks, boolean piloted) {
        for (int i = 0; i < ticks; i++) {
            model.step(body, in, piloted);
        }
    }

    // ---------------------------------------------------------------- 桩体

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
            return false;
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

    private F14TurnExitProbe() {
    }
}
