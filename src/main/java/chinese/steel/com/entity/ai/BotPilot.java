package chinese.steel.com.entity.ai;

import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.FlightBody;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.ai.flight.FlightStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * 人机驾驶员（服务端），采集传感器，把「我想飞到哪」交给控制律。
 *
 * 分工
 * - 本类：生命周期（接管/让位/存档）、传感器采集（地形前视、地表高度、姿态）、按机型把控制律的输出写进载具的输入通道；
 * - {@link FlightStack}：喷气机（F-22 / J-20 / F-14）的飞行控制栈，状态机 + 技能库 + 单控制器（纯逻辑），离线门禁 {@code tools/BotFlightStackHarness} 直接跑它；
 * - AH-64 / B-2 的三轴杆量逻辑留在本类（它们各有自己的 {@code flightStep}，离线台跑不了真实现，只能在这里按语义写）。
 *
 * 纪律
 * AI 不算位置、不写速度、不改姿态四元数。所有积分仍由 {@code FlightModel} / 各机型 {@code flightStep} 完成，AI 只输出与玩家按键等价的那几根杆。这条纪律保证「人机」与「人」走的是同
 * 一条控制链，手感不会分裂成无人机。
 *
 * 客户端不需要知道 AI 的相位（它只看实体位置/姿态/油门同步值），这张表用弱键，实体卸载/移除后自动回收；持久化只存一个布尔标记（{@link #TAG}）。
 */
public final class BotPilot {

    /** NBT 标记：该载具读档后仍由 AI 驾驶。 */
    private static final String TAG = "IcbmAiPilot";

    /** 反应延迟（tick）。 */
    private static final int REACTION_TICKS = 4;
    /** 杆量平滑时间常数（秒）。 */
    private static final float TAU = 0.35F;
    /** 地形前探距离下限（格）。 */
    private static final double TERRAIN_PROBE_MIN = 64.0D;
    /**
     * 地形前探距离随空速的系数（格 / (格/tick)）。
     *
     * 约 7.5 秒航程：巡航 1.8 格/t 时前探 270 格、离地 70 格巡航时能在 200 格外发现高 40 格的坡并留出爬升时间。旧值 26（1.3 秒）只够躲 10 格高的坎。
     */
    private static final double TERRAIN_PROBE_PER_SPEED = 150.0D;
    /** 地表高度预瞄的航程（tick）：约 3 秒，用于巡航高度参考的提前量。 */
    private static final double TERRAIN_LOOKAHEAD_TICKS = 60.0D;
    /** 低于该离地高度且在下沉 → 强制拉起（格）。 */
    private static final double PULL_UP_AGL = 14.0D;
    /** 速度容差（格/t）：油门迟滞带宽。 */
    private static final float SPEED_BAND = 0.08F;

    private static final Map<Entity, Brain> BRAINS = new WeakHashMap<>();

    private BotPilot() {
    }

    // ------------------------------------------------------------------ 生命周期

    /** 让某架飞机由 AI 接管（服务端；已接管则重置状态）。 */
    public static void attach(Entity craft) {
        if (!(craft instanceof BotFlyable host)) {
            return;
        }
        host.botSetAiPiloted(true);
        BRAINS.put(craft, new Brain(craft, host));
    }

    /** 解除 AI 驾驶（玩家上机接管 / 机体损毁时调用）。 */
    public static void detach(Entity craft) {
        BRAINS.remove(craft);
        if (craft instanceof BotFlyable host) {
            host.botSetAiPiloted(false);
        }
    }

    /** 当前由 AI 驾驶的载具数量（诊断/命令反馈）。 */
    public static int activeCount() {
        int n = 0;
        for (Entity e : BRAINS.keySet()) {
            if (!e.isRemoved()) {
                n++;
            }
        }
        return n;
    }

    /**
     * 对全部人机驾驶的喷气机下发一次机动技能（{@code /j20 maneuver} 的 bot 入口）。
     *
     * 技能在新控制栈 {@link FlightStack} 内闭环执行（完成 / 中止 / 超时），不走玩家侧的 {@code ManeuverController} 开环脚本，两套控制源不共存。
     * @return 收到指令的 bot 数量
     */
    public static int requestManeuver(FlightStack.Maneuver m, int paramA, int paramB, boolean right) {
        int n = 0;
        for (Brain b : BRAINS.values()) {
            if (b.jet && !b.craft.isRemoved()) {
                b.stack.runManeuver(m, paramA, paramB, right);
                n++;
            }
        }
        return n;
    }

    /**
     * 中止全部人机喷气机当前的机动（{@code /j20 maneuver abort} 的 bot 入口）。
     * @return 受影响的 bot 数量
     */
    public static int requestManeuverAbort() {
        int n = 0;
        for (Brain b : BRAINS.values()) {
            if (b.jet && !b.craft.isRemoved()) {
                b.stack.abortManeuver();
                n++;
            }
        }
        return n;
    }

    /** 诊断：每架人机的状态摘要（{@code /icbm bot status}），用于排查「不追击 / 不规避」。 */
    public static java.util.List<String> describe() {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (Brain b : BRAINS.values()) {
            if (b.craft.isRemoved()) {
                continue;
            }
            Entity t = b.combat.target();
            out.add(String.format(java.util.Locale.ROOT,
                    "%s @(%.0f,%.0f,%.0f) state=%s target=%s dist=%s threat=%s evade=%s pvp=%s",
                    b.craft.getName().getString(),
                    b.craft.getX(), b.craft.getY(), b.craft.getZ(),
                    b.jet ? b.stack.state().toString() : "AXES",
                    t == null ? "none" : t.getName().getString(),
                    t == null ? "-" : String.format(java.util.Locale.ROOT, "%.0f",
                            t.position().distanceTo(b.craft.position())),
                    b.combat.hasThreat(), b.combat.evading(), PvpRules.enabled()));
        }
        return out;
    }

    /** 写 NBT（由各机型的 {@code addAdditionalSaveData} 调用）。 */
    public static void save(Entity craft, CompoundTag tag) {
        if (craft instanceof BotFlyable host && host.botAiPiloted()) {
            tag.putBoolean(TAG, true);
        }
    }

    /** 读 NBT（由各机型的 {@code readAdditionalSaveData} 调用）。 */
    public static void load(Entity craft, CompoundTag tag) {
        if (tag.getBoolean(TAG) && craft instanceof BotFlyable host) {
            host.botSetAiPiloted(true);
            // Brain 延迟到首个 tick 创建：读档阶段拿不到可靠的世界坐标
        }
    }

    /**
     * 服务端每 tick 推进（由载具的 {@code tickServer} 在算完 piloted 之后调用）。
     *
     * 注意：必须在 {@code flight.step} 之前，AI 写的是本 tick 的输入，晚一步就会被当成上一帧的旧输入。
     */
    public static void tick(Entity craft) {
        if (!(craft instanceof BotFlyable host) || !host.botAiPiloted()) {
            return;
        }
        if (craft.isRemoved() || craft.level().isClientSide) {
            return;
        }
        Brain brain = BRAINS.get(craft);
        if (brain == null) {
            brain = new Brain(craft, host);
            BRAINS.put(craft, brain);
        }
        // 清掉已移除的条目：Brain 强引用实体，弱键在这种引用方向下不会被回收，
        // 机体被 discard / 区块卸载后必须显式摘掉，否则这张表会随战局无限增长。
        if (BRAINS.size() > 8) {
            BRAINS.entrySet().removeIf(e -> e.getKey().isRemoved());
        }
        brain.tick();
    }

    /** 玩家上机后让位：由各机型检测到「有玩家驾驶位乘客」时调用。 */
    public static void yieldToPlayer(Entity craft) {
        if (craft instanceof BotFlyable host && host.botAiPiloted()) {
            detach(craft);
        }
    }

    // ------------------------------------------------------------------ 大脑

    /** AH-64 / B-2 的阶段。 */
    private enum Phase {
        ROLL, ROTATE, CLIMB, CRUISE
    }

    private static final class Brain {
        private final Entity craft;
        private final BotFlyable host;
        private final BotProfile profile;
        /** 喷气机：走 {@link FlightStack}；否则走三轴杆量。 */
        private final boolean jet;
        private final Vector3f scratchV = new Vector3f();

        // ---- 喷气机 ----
        private final FlightStack stack;
        private final FlightStack.Sensors sensors = new FlightStack.Sensors();
        private final FlightStack.Command command = new FlightStack.Command();

        // ---- PVP 战斗大脑（索敌 / 开火 / 防御 / 补弹；PVP 关闭时零开销）----
        private final BotCombat combat = new BotCombat();

        // ---- AH-64 / B-2 ----
        private Phase phase;
        private double centerX;
        private double centerZ;
        private float altTarget;
        private float hdgTarget;
        private final float[] hdgQ = new float[REACTION_TICKS];
        private final float[] pitchQ = new float[REACTION_TICKS];
        private int qi;
        private float pitchAxS;
        private float turnAxS;
        private float collectiveS;
        private int legTicks = 320;
        private int legSign = 1;
        private int rollTicks;
        private final float noisePhase;

        private int tick;

        Brain(Entity craft, BotFlyable host) {
            this.craft = craft;
            this.host = host;
            this.profile = resolve(craft);
            this.jet = craft instanceof F22Entity || craft instanceof J20Entity
                    || craft instanceof F14Entity;
            this.phase = this.profile.helo ? Phase.CLIMB : Phase.ROLL;
            this.centerX = craft.getX();
            this.centerZ = craft.getZ();
            double gy = craft.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    Mth.floor(craft.getX()), Mth.floor(craft.getZ()));
            // 巡航高度取「当前高度」与「地面 + 巡航高度」的较大者：
            // 刚生成时两者相等 → 爬到地面 + cruiseAlt；读档时飞机已在空中 →
            // 不会再多爬一截（避免每次重启都往上堆高度）。
            this.altTarget = (float) Math.max(craft.getY(), gy + this.profile.cruiseAlt);
            this.hdgTarget = craft.getYRot();
            this.noisePhase = (craft.getId() * 0.618F) % 6.283F;
            this.stack = this.jet
                    ? new FlightStack(this.profile.bankLimitDeg, this.profile.pitchLimitDeg,
                    this.profile.cruiseAlt, craft.getX(), craft.getZ(),
                    craft.getYRot(), craft.getY(), gy)
                    : null;
            for (int i = 0; i < REACTION_TICKS; i++) {
                this.hdgQ[i] = this.hdgTarget;
                this.pitchQ[i] = 0.0F;
            }
        }

        private static BotProfile resolve(Entity craft) {
            if (craft instanceof F22Entity) {
                return BotProfile.F22;
            }
            if (craft instanceof J20Entity) {
                return BotProfile.J20;
            }
            if (craft instanceof F14Entity) {
                return BotProfile.F14;
            }
            if (craft instanceof chinese.steel.com.entity.B2BomberEntity) {
                return BotProfile.B2;
            }
            return BotProfile.AH64;
        }

        void tick() {
            // 玩家上机即让位：AI 不再写输入，交回人工（座位留空策略的直接收益）
            if (this.craft.getControllingPassenger() instanceof net.minecraft.world.entity.player.Player) {
                detach(this.craft);
                return;
            }
            // 机体已进入残骸燃烧 / 已被移除：AI 一并终止，不再往飞控里写输入
            if (this.craft.isRemoved() || chinese.steel.com.entity.WreckFx.isWrecked(this.craft)) {
                detach(this.craft);
                return;
            }
            this.tick++;
            // PVP 战斗层：目标集按机型分，四型空战机打飞行载具玩家，B-2 打地面载具玩家
            this.combat.tick((ServerLevel) this.craft.level(), this.craft, this.profile, this.host,
                    this.profile != BotProfile.B2);
            if (this.jet) {
                tickJet();
            } else {
                tickAxes();
            }
        }

        // -------------------------------------------------------------- 喷气机

        private void tickJet() {
            ServerLevel level = (ServerLevel) this.craft.level();
            Vec3 pos = this.craft.position();
            Vec3 vel = this.craft.getDeltaMovement();
            FlightStack.Sensors s = this.sensors;
            s.onGround = this.craft.onGround();
            s.speed = (float) vel.length();
            s.vy = (float) vel.y;
            s.y = pos.y;
            s.groundY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    Mth.floor(pos.x), Mth.floor(pos.z));
            // 前方 3 秒航程处的地表高度：巡航高度参考的预瞄值（坡地提前爬，不等撞到再爬）
            s.groundAhead = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    Mth.floor(pos.x + vel.x * TERRAIN_LOOKAHEAD_TICKS),
                    Mth.floor(pos.z + vel.z * TERRAIN_LOOKAHEAD_TICKS));
            s.probe = Math.max(TERRAIN_PROBE_MIN, s.speed * TERRAIN_PROBE_PER_SPEED);
            s.terrainAhead = terrainDistance(level, pos, vel, s.speed, s.probe);
            s.heading = this.craft.getYRot();
            s.pitchDeg = pitchDeg();
            s.bankDeg = rollDeg();
            s.upY = upY();
            s.x = pos.x;
            s.z = pos.z;
            s.gearDown = this.craft instanceof FlightBody body && body.isGearDown();

            FlightModel model = this.host.botFlightModel();
            if (model == null) {
                return;
            }
            // PVP 交战：目标快照 → 栈内 pursue 技能；威胁 → evade 意图。
            // 只在巡航段追击：爬升段被目标劫持会把起飞高度压到交战下限。
            Entity tgt = this.combat.target();
            if (tgt != null && !s.onGround && this.stack.state() == FlightStack.State.CRUISE) {
                Vec3 tp = tgt.position();
                Vec3 tv = tgt.getDeltaMovement();
                this.stack.pursue(tp.x, tp.y, tp.z, tv.x, tv.y, tv.z, s.groundY);
            } else {
                this.stack.clearPursue();
            }
            if (this.combat.evading()) {
                this.stack.evade();
            }
            this.stack.tick(model, this.host.botSpec(), s, this.command);
            this.host.botWriteJetInput(this.command.pitch, this.command.turn, this.command.actions);
        }

        // -------------------------------------------------------------- AH-64 / B-2

        private void tickAxes() {
            ServerLevel level = (ServerLevel) this.craft.level();
            Vec3 pos = this.craft.position();
            Vec3 vel = this.craft.getDeltaMovement();
            double speed = vel.length();
            boolean ground = this.craft.onGround();
            double groundY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    Mth.floor(pos.x), Mth.floor(pos.z));
            double agl = pos.y - groundY;
            float hdg = this.craft.getYRot();
            float pitchDeg = pitchDeg();
            float climbRate = (float) vel.y;

            // ---- 阶段推进 ----
            switch (this.phase) {
                case ROLL -> {
                    this.rollTicks++;
                    if (speed >= this.profile.rotateSpeed || this.rollTicks > 400) {
                        this.phase = Phase.ROTATE;
                    }
                }
                case ROTATE -> {
                    if (!ground) {
                        this.phase = Phase.CLIMB;
                    }
                }
                case CLIMB -> {
                    if (agl > this.profile.cruiseAlt * 0.88D
                            && speed > this.profile.cruiseSpeed * 0.92F) {
                        this.phase = Phase.CRUISE;
                    }
                }
                default -> {
                }
            }
            // 低空下沉 → 复飞：转回爬升段并把目标高度抬起来
            if (this.phase == Phase.CRUISE && !ground && agl < 26.0D && climbRate < -0.02F) {
                this.phase = Phase.CLIMB;
                this.altTarget = (float) (pos.y + 45.0D);
            }

            // ---- 目标生成 ----
            float desiredPitch = 0.0F;
            float desiredSpeed = 99.0F;
            switch (this.phase) {
                case ROLL -> {
                    desiredPitch = 0.0F;
                    desiredSpeed = 99.0F;             // 滑跑：满油门
                }
                case ROTATE -> {
                    desiredPitch = this.profile.pitchLimitDeg * 0.6F;
                    desiredSpeed = 99.0F;
                }
                case CLIMB -> {
                    desiredPitch = Math.min(9.0F, this.profile.pitchLimitDeg * 0.4F);
                    desiredSpeed = this.profile.helo ? this.profile.climbSpeed
                            : (speed < this.profile.climbSpeed ? 99.0F : this.profile.climbSpeed);
                }
                default -> {
                    // 巡航：目标高度跟着地形缓变（0.02/tick），否则翻过山脊就撞山
                    float want = (float) groundY + this.profile.cruiseAlt;
                    this.altTarget += (want - this.altTarget) * 0.02F;
                    float altErr = this.altTarget - (float) pos.y;
                    desiredPitch = Mth.clamp(altErr * 0.5F, -7.0F, 9.0F);
                    desiredSpeed = this.profile.cruiseSpeed;
                    // 巡逻航段：守航向飞一段，再换 25°（左右交替）
                    if (--this.legTicks <= 0) {
                        this.legTicks = 340 + Math.abs((this.craft.getId() * 37 + this.tick) % 180);
                        double fromBase = Math.hypot(pos.x - this.centerX, pos.z - this.centerZ);
                        if (fromBase > 260.0D) {
                            this.hdgTarget = Mth.wrapDegrees((float) Math.toDegrees(
                                    Math.atan2(-(this.centerX - pos.x), this.centerZ - pos.z)));
                        } else {
                            this.legSign = -this.legSign;
                            this.hdgTarget = Mth.wrapDegrees(this.hdgTarget + 25.0F * this.legSign);
                        }
                    }
                }
            }

            // ---- PVP 交战：目标航向 / 高度覆盖（AH-64 咬飞行载具 / B-2 临空对地）----
            Entity tgt = this.combat.target();
            if (tgt != null && this.phase == Phase.CRUISE) {
                // 前置追踪航向：AH-64 按导弹速度解提前量，B-2 按巡航速度
                this.hdgTarget = this.combat.pursueHeading(this.craft,
                        this.profile.helo ? 2.4D : Math.max(0.5D, this.profile.cruiseSpeed));
                if (this.profile.helo) {
                    // AH-64：从目标下方 40 格咬住（保持射击仰角，总距环自己追高度）
                    this.altTarget = (float) Math.max(this.altTarget, tgt.getY() + 40.0D);
                } else {
                    // B-2：临空轰炸高度 = 目标上方 ~100 格，缓变过去
                    this.altTarget += ((float) (tgt.getY() + 100.0D) - this.altTarget) * 0.02F;
                }
            }
            if (this.combat.evading()) {
                // 规避：朝垂直于威胁的方向急转；AH-64 顺势抬头拉高度
                this.hdgTarget = this.combat.evadeHeading();
                if (this.profile.helo) {
                    desiredPitch = Math.max(desiredPitch, 5.0F);
                }
            }

            // ---- 地形回避：先把高度挣回来，不边拉边转 ----
            double probe = Math.max(TERRAIN_PROBE_MIN, speed * TERRAIN_PROBE_PER_SPEED);
            double ahead = terrainDistance(level, pos, vel, speed, probe);
            boolean terrain = ahead < probe * 0.75D;
            float desiredHdg = this.hdgTarget;
            if (terrain) {
                desiredPitch = Math.max(desiredPitch, 10.0F);
                desiredHdg = hdg;
                if (agl < PULL_UP_AGL) {
                    desiredPitch = Math.min(this.profile.pitchLimitDeg * 0.85F, 16.0F);
                }
            } else if (agl < PULL_UP_AGL && climbRate < -0.02F) {
                desiredPitch = Math.max(desiredPitch, 8.0F);
            }

            // ---- 人类延迟 + 平滑 ----
            float[] delayed = pushTargets(desiredHdg, desiredPitch);
            float humanHdg = delayed[0];
            float humanPitch = delayed[1];
            float wobble = Math.abs(Mth.wrapDegrees(humanHdg - hdg)) < 9.0F
                    ? Mth.sin((this.tick + this.noisePhase) * 0.047F) * 0.9F : 0.0F;
            float yawErr = Mth.clamp(Mth.wrapDegrees(humanHdg - hdg) + wobble,
                    -this.profile.bankLimitDeg * 1.4F, this.profile.bankLimitDeg * 1.4F);

            writeAxes(humanPitch, pitchDeg, yawErr, desiredSpeed, speed, agl, terrain);
        }

        /**
         * AH-64 / B-2：三轴杆量。
         *
         * 这两型的 {@code flightStep} 里三根轴是「姿态目标 / 功率目标」，不是速度指令，所以这里做的是姿态误差的比例控制。
         *
         * 轴向约定（{@code AbstractAircraftEntity}）：{@code throttle} = W(+1)/S(−1) = 压机头/抬头；{@code steer} = A(+1) = 左转（客户端
         * {@code axis(VehicleKey.LEFT, VehicleKey.RIGHT)}）；{@code collective} = Space/Ctrl。航向误差为正表示「要右转」（MC 的 yaw 增大 = 右转）⇒ 舵量取负。
         */
        private void writeAxes(float targetPitchUp, float currentPitch,
                               float yawErr, float targetSpeed,
                               double speed, double agl, boolean terrain) {
            float k = smoothing();
            float throttle;
            float collective;
            if (this.profile.helo) {
                // 旋翼机：总距直接管高度（松杆时直升机自己定高），W/S 只管前飞姿态
                if (agl < 8.0D && this.tick < 200) {
                    collective = 1.0F;
                } else {
                    float altErr = this.altTarget - (float) this.craft.getY();
                    collective = Math.abs(altErr) < 2.0F
                            ? 0.0F : Mth.clamp(altErr * 0.12F, -1.0F, 1.0F);
                }
                if (terrain) {
                    collective = 1.0F;
                }
                // 前飞：压机头加速 ⇒ 速度不足给正轴、超速给负轴
                throttle = 0.0F;
                if (agl > 12.0D) {
                    if (speed < targetSpeed - 0.03D) {
                        throttle = 1.0F;
                    } else if (speed > targetSpeed + 0.06D) {
                        throttle = -1.0F;
                    }
                }
            } else {
                // B-2：总距 = 推力，俯仰靠杆轴（推力矢量掰航迹），起降与巡航共用同一条 P 控制
                throttle = Mth.clamp(-(targetPitchUp - currentPitch) * 0.22F, -1.0F, 1.0F);
                collective = speed < targetSpeed - SPEED_BAND ? 1.0F
                        : speed > targetSpeed + SPEED_BAND ? -0.2F : 0.0F;
                if (this.phase == Phase.CLIMB || this.phase == Phase.ROLL
                        || this.phase == Phase.ROTATE) {
                    collective = 1.0F;
                }
            }
            float steer = Math.abs(yawErr) > 1.5F
                    ? Mth.clamp(-yawErr * 0.10F, -1.0F, 1.0F) : 0.0F;

            this.pitchAxS += (throttle - this.pitchAxS) * k;
            this.turnAxS += (steer - this.turnAxS) * k;
            this.collectiveS += (collective - this.collectiveS) * k;
            this.host.botWriteAxes(this.pitchAxS, this.turnAxS, this.collectiveS);
        }

        /** 把本 tick 的目标塞进环形缓冲，取最旧的一条（= 200 ms 前的自己）。 */
        private float[] pushTargets(float hdg, float pitch) {
            this.hdgQ[this.qi] = hdg;
            this.pitchQ[this.qi] = pitch;
            int read = (this.qi + 1) % REACTION_TICKS;
            float[] out = new float[2];
            out[0] = this.hdgQ[read];
            out[1] = this.pitchQ[read];
            this.qi = (this.qi + 1) % REACTION_TICKS;
            return out;
        }

        // ---------------------------------------------------------------- 传感器

        private float pitchDeg() {
            if (this.craft instanceof FlightBody body) {
                Quaternionf q = body.orientation();
                q.transform(new Vector3f(0.0F, 0.0F, -1.0F), this.scratchV);
                return (float) Math.toDegrees(Math.asin(Mth.clamp(this.scratchV.y, -1.0F, 1.0F)));
            }
            if (this.craft instanceof AbstractAircraftEntity air) {
                return air.localPitch();
            }
            return 0.0F;
        }

        /** 坡度（度，右翼下沉为正），与 {@link FlightModel#bankAngle} 同一口径。 */
        private float rollDeg() {
            if (this.craft instanceof FlightBody body) {
                return FlightModel.bankAngle(body.orientation()) * Mth.RAD_TO_DEG;
            }
            if (this.craft instanceof AbstractAircraftEntity air) {
                return air.localRoll();
            }
            return 0.0F;
        }

        /** 机体上方向的世界 Y 分量（倒飞为负）。 */
        private float upY() {
            if (this.craft instanceof FlightBody body) {
                Quaternionf q = body.orientation();
                q.transform(new Vector3f(0.0F, 1.0F, 0.0F), this.scratchV);
                return this.scratchV.y;
            }
            return 1.0F;
        }

        /** 前方地形距离（格）；无命中返回探测长度。 */
        private double terrainDistance(ServerLevel level, Vec3 pos, Vec3 vel, double speed,
                                       double probe) {
            Vec3 dir = speed > 0.15D ? vel.normalize()
                    : new Vec3(-Math.sin(Math.toRadians(this.craft.getYRot())), 0.0D,
                    Math.cos(Math.toRadians(this.craft.getYRot())));
            Vec3 from = pos.add(0.0D, 1.2D, 0.0D);
            Vec3 to = from.add(dir.scale(probe));
            BlockHitResult hit = level.clip(new ClipContext(from, to,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this.craft));
            return hit.getType() == HitResult.Type.MISS
                    ? probe : hit.getLocation().distanceTo(from);
        }

        private float smoothing() {
            return 1.0F - (float) Math.exp(-0.05D / TAU);
        }
    }
}
