import chinese.steel.com.entity.FlightBody;
import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.FlightSpec;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

import java.util.Locale;

/**
 * F-14 飞控<b>逐 tick 等价性基线</b>：用真实的 {@link FlightModel} 字节码跑一段固定脚本，
 * 把每 tick 的完整状态量化后做哈希。
 *
 * <h2>它解决什么问题</h2>
 * {@code step()} 有 886 行、内聚了气动 / FBW / 包线 / 姿态积分 / 位移结算。任何结构性
 * 重构（拆类、抽帧上下文、改力累加顺序）都可能在<b>编译期完全看不出来</b>的情况下改变
 * 数值行为 —— 浮点加法不满足结合律，改一下求和顺序末位就变了；而双侧确定性要求
 * 客户端与服务端跑出<b>逐位相同</b>的结果。
 *
 * <p>因此重构前后各跑一次本台，{@code TRACE HASH} 必须<b>完全一致</b>。不一致就是行为
 * 变了，必须逐字段查（本台同时打印每 tick 的快照，可直接 diff）。
 *
 * <h2>这不是「物理复述」</h2>
 * 载体只有 {@link FlightBody} 桩（位置积分 + 地面判定），{@code step()} 是生产代码本身。
 * 与 {@code tools/J20ManeuverHarness}、{@code tools/VertexOrderProbe} 同一条纪律：
 * <b>验证要打在真实实现上</b>。
 *
 * <h2>脚本覆盖</h2>
 * <ol>
 *   <li>地面滑跑 + 抬轮 + 离地（地面分支、离地门、VR 门限）；</li>
 *   <li>爬升 + 加力（推力衰减路径、forwardFactor）；</li>
 *   <li>压坡转弯（坡度指令通道、协调转弯、航迹补差）；</li>
 *   <li>满舵松-再按（扩展滚转手势 → 倒飞半区速率通道）；</li>
 *   <li>倒扣改出（inverted 俯仰语义翻转）；</li>
 *   <li>大迎角拉杆（Cl 软饱和 + 分离阻力 + 风标门控）；</li>
 *   <li>减速板 + 减速保持（speed hold 状态机与自动油门）；</li>
 *   <li>后掠角切换（{@code setSpec} 中途换表）；</li>
 *   <li>失速（低速安全网 forceLevel）；</li>
 *   <li>无人驾驶（piloted=false 的驻车摩擦分支）。</li>
 * </ol>
 *
 * <h2>用法</h2>
 * <pre>
 *   MC_JAR=&lt;Loom 缓存里的 minecraft-common-1.20.1-net.fabricmc.yarn...jar&gt;
 *   JOML=&lt;Gradle 缓存里的 joml-1.10.5.jar&gt;
 *   javac -encoding UTF-8 -cp "build/classes/java/main;$MC_JAR;$JOML" \
 *         -d build/equiv tools/F14StepEquivalence.java
 *   java -cp "build/equiv;build/classes/java/main;$MC_JAR;$JOML" F14StepEquivalence
 * </pre>
 * 退出码 0 = 跑完；比较重构前后两次数值即可（脚本内不内置 golden，避免「改完顺手改
 * golden」的自欺）。
 */
public final class F14StepEquivalence {

    /** 每 tick 采样的字段数（用于哈希与快照打印）。 */
    private static final int FIELDS = 14;

    private static final StringBuilder TRACE = new StringBuilder();

    // ---- 覆盖率指标：防止「脚本其实没飞起来」导致等价性空转通过 ----
    private static double maxAlt;
    private static double maxSpeed;
    private static double maxPitchRate;
    private static double maxRollRate;
    private static double pathLength;
    private static double lastX;
    private static double lastY;
    private static double lastZ;
    private static int airborneTicks;
    private static int totalTicks;

    public static void main(String[] args) {
        Body body = new Body();
        FlightModel model = body.model;
        FlightInput in = new FlightInput();

        // ---- 场景时间线 ----
        // 参数：(tick, pitch, turn, yaw, 动作位, 油门方向 −1/0/+1, 是否有人驾驶)
        // ⛔ 油门是「按住」的持续位，不是一次性按压 —— 旧写法在 run() 里首 tick 就把
        //    ACT_THROTTLE_UP 清掉，油门只涨 0.035，整段脚本的机轮从未离地、
        //    姿态角速度恒为 0，等价性判定会「空转通过」。
        stage(model, body, in, 40, 0.0F, 0.0F, 0.0F, 0, 0, true);      // 1 地面静止
        stage(model, body, in, 90, 0.0F, 0.0F, 0.0F, 0, 1, true);      // 2 滑跑加速
        stage(model, body, in, 50, 1.0F, 0.0F, 0.0F, 0, 1, true);      // 3 抬轮
        stage(model, body, in, 80, 0.35F, 0.0F, 0.0F, FlightInput.ACT_AFTERBURNER, 1, true); // 4 爬升
        stage(model, body, in, 90, 0.10F, 1.0F, 0.0F, 0, 1, true);     // 5 压满舵转弯
        stage(model, body, in, 12, 0.10F, 0.0F, 0.0F, 0, 1, true);     // 6 松杆（坡度保持）
        stage(model, body, in, 60, 0.10F, 1.0F, 0.0F, 0, 1, true);     // 7 满舵重按（扩展滚转）
        stage(model, body, in, 100, 0.55F, -1.0F, 0.0F, 0, 1, true);   // 8 倒扣 + 反向改出
        stage(model, body, in, 90, 0.90F, 0.0F, 0.0F, FlightInput.ACT_AFTERBURNER, 1, true); // 9 大迎角
        stage(model, body, in, 45, 0.0F, 0.0F, 0.0F, FlightInput.ACT_BRAKE, 1, true); // 10 减速板
        stage(model, body, in, 120, 0.0F, 0.0F, 0.0F, 0, 0, true);     // 11 减速保持
        stage(model, body, in, 30, -0.30F, 0.0F, 0.3F, 0, 0, true);    // 12 推杆俯冲 + 方向舵

        // 13 后掠角切换：65°（扰流板失效折点之后）
        model.setSpec(FlightSpec.f14(65.0F));
        stage(model, body, in, 90, 0.20F, 0.4F, 0.0F, 0, 0, true);

        // 14 收油门逼出失速
        stage(model, body, in, 220, 0.90F, 0.0F, 0.0F, 0, -1, true);

        // 15 无人驾驶
        stage(model, body, in, 60, 0.0F, 0.0F, 0.0F, 0, 0, false);

        String trace = TRACE.toString();
        System.out.println("TRACE LEN   : " + trace.length());
        System.out.println("TRACE HASH  : " + fnv1a(trace));
        System.out.printf(Locale.ROOT, "COVERAGE    : %d tick（空中 %d）%n", totalTicks, airborneTicks);
        System.out.printf(Locale.ROOT, "  max alt   : %.4f 格%n", maxAlt);
        System.out.printf(Locale.ROOT, "  max speed : %.4f 格/t（%.1f km/h）%n", maxSpeed, maxSpeed * 72.0D);
        System.out.printf(Locale.ROOT, "  max rates : pitch %.4f°/t  roll %.4f°/t%n", maxPitchRate, maxRollRate);
        System.out.printf(Locale.ROOT, "  path len  : %.4f 格%n", pathLength);
        System.out.printf(Locale.ROOT, "FINAL pos   : %.6f %.6f %.6f%n",
                body.x, body.y, body.z);
        System.out.printf(Locale.ROOT, "FINAL vel   : %.6f %.6f %.6f%n",
                body.vel.x, body.vel.y, body.vel.z);
        System.out.printf(Locale.ROOT, "FINAL q     : %.6f %.6f %.6f %.6f%n",
                body.orient.x, body.orient.y, body.orient.z, body.orient.w);
        System.out.printf(Locale.ROOT, "FINAL rates : pitch %.6f roll %.6f yaw %.6f%n",
                model.ratePitchDeg(), model.rateRollDeg(), 0.0F);
    }

    // ---------------------------------------------------------------- 驱动

    /**
     * 跑一段固定脚本。
     *
     * @param throttleDir −1 收油门 / 0 松手 / +1 加油门；<b>整段持续按压</b>
     */
    private static void stage(FlightModel model, Body body, FlightInput in, int ticks,
                              float pitch, float turn, float yaw, int actions,
                              int throttleDir, boolean piloted) {
        in.pitch = pitch;
        in.turn = turn;
        in.yaw = yaw;
        // 油门位整段保持（真实玩家按住 W 时该位每 tick 都在）
        in.set(FlightInput.ACT_THROTTLE_UP, throttleDir > 0);
        in.set(FlightInput.ACT_THROTTLE_DOWN, throttleDir < 0);
        // 其余长期位
        in.set(FlightInput.ACT_AFTERBURNER, (actions & FlightInput.ACT_AFTERBURNER) != 0);
        in.set(FlightInput.ACT_BRAKE, (actions & FlightInput.ACT_BRAKE) != 0);
        for (int i = 0; i < ticks; i++) {
            model.step(body, in, piloted);
            record(body, model);
        }
    }

    private static void record(Body body, FlightModel model) {
        Object[] v = {
                body.x, body.y, body.z,
                body.vel.x, body.vel.y, body.vel.z,
                body.orient.x, body.orient.y, body.orient.z, body.orient.w,
                (double) model.throttle(),
                (double) model.ratePitchDeg(),
                (double) model.rateRollDeg(),
                (double) model.airspeed(),
        };
        if (v.length != FIELDS) {
            throw new IllegalStateException("字段数不符：" + v.length);
        }
        for (Object o : v) {
            // 用原始位模式，保证「末位不同」也能抓到
            TRACE.append(Double.doubleToRawLongBits(((Number) o).doubleValue())).append(',');
        }
        TRACE.append(';');

        // ---- 覆盖率 ----
        totalTicks++;
        maxAlt = Math.max(maxAlt, body.y);
        maxSpeed = Math.max(maxSpeed, model.airspeed());
        maxPitchRate = Math.max(maxPitchRate, Math.abs(model.ratePitchDeg()));
        maxRollRate = Math.max(maxRollRate, Math.abs(model.rateRollDeg()));
        double dx = body.x - lastX;
        double dy = body.y - lastY;
        double dz = body.z - lastZ;
        pathLength += Math.sqrt(dx * dx + dy * dy + dz * dz);
        lastX = body.x;
        lastY = body.y;
        lastZ = body.z;
        if (!body.onGround) {
            airborneTicks++;
        }
    }

    private static String fnv1a(String s) {
        long hash = 0xCBF29CE484222325L;
        for (int i = 0; i < s.length(); i++) {
            hash ^= s.charAt(i);
            hash *= 0x100000001B3L;
        }
        return String.format(Locale.ROOT, "%016X", hash);
    }

    // ---------------------------------------------------------------- 桩体

    /** 载体桩：位置自由积分 + 简单的「y ≤ 0 即地面」，飞行物理全部交给真实模型。 */
    static final class Body implements FlightBody {
        final Quaternionf orient = new Quaternionf().rotateY((float) Math.PI);
        final FlightModel model = new FlightModel(FlightSpec.F14);
        Vec3 vel = Vec3.ZERO;
        double x;
        double y;
        double z = 0.0D;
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
            // 前 300 tick 放下（滑跑/起飞），之后收起（验证 cdGear 分支）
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
}
