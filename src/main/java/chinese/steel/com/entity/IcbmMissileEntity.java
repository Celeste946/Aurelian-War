package chinese.steel.com.entity;

import chinese.steel.com.net.IcbmEventPayload;
import chinese.steel.com.net.IcbmNetwork;
import chinese.steel.com.net.IcbmStatusPayload;
import chinese.steel.com.registry.IcbmRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.server.level.TicketType;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;

/**
 * <b>洲际导弹（独立实体）· 惯性弹道版</b>。
 *
 * <h2>三阶段弹道</h2>
 * <ol>
 *   <li><b>BOOST</b>（0~100 tick）：垂直离筒 → 程序转弯（gravity turn）。
 *       推力沿速度方向、速度从 0.45 线性增到关机速度；前 16 tick 保持垂直，
 *       之后按 smoothstep 把机体轴压向关机方向 —— 与真实火箭一样由姿态程序
 *       逐渐压低，而不是每 tick 硬设一个俯仰角。</li>
 *   <li><b>COAST</b>（关机后）：<b>纯惯性抛物线</b>。关机瞬间以关机点为起点
 *       解算一条在 {@code T} tick 后精确通过目标点的真空弹道
 *       {@code vx = R/T, vy = (Δy)/T + g·T/2}，之后每 tick 只做
 *       {@code velocity.y -= g}，<b>没有推力、没有转向、没有 S 形摆动</b>。
 *       姿态只是被动跟随速度矢量（真实弹头中段本来就是惯性飞行）。</li>
 *   <li><b>TERMINAL</b>（再入）：恢复放大重力 + 大气阻力，弹头以有限权限
 *       末制导修正阻力/地形高度带来的偏差，加热值上升驱动等离子辉光。</li>
 * </ol>
 *
 * <h2>缩尺世界等效重力（关键设计）</h2>
 * 真实 ICBM 的拱顶约是射程的 1/6；MC 的建筑高度只有 320 格，若照搬真实
 * 重力与速度，几千格射程的拱顶会冲到几千格高、飞出可视范围。因此重力由
 * <b>射程与期望拱顶反解</b>：{@code g = 8·apogee/T²}（抛物线拱顶 = g·T²/8），
 * 期望中段拱顶增量 {@code clamp(射程×0.18, 46, 240)}。结果：近距低平、
 * 远距高抛，叠加助推段爬升后总高度约 200~420 格（MC 的建筑高度只限制
 * 方块，实体可在更高处渲染，跟拍相机仍能覆盖）。远距射程的拱顶/射程比
 * 因此小于真实值，这是为了让弹道在游戏视距内保持可辨认的取舍。
 * 这是「缩尺地球」的等效参数，不是物理常数，注释与离线仿真脚本必须同步。
 *
 * <h2>超远打击链路</h2>
 * <ul>
 *   <li>构造时按射程算出自适应寿命（上限 12000 tick），不再用固定 2400 tick
 *       把远距弹道拦腰截断；</li>
 *   <li>为<b>落点</b>申请独立区块票据（radius 2），飞行途中就把几千格外的
 *       目标区块生成/加载好，引爆时地形才真的会被炸开；</li>
 *   <li>末段用 {@code WORLD_SURFACE} 高度图一次性修正标称落点高度，
 *       吸收「未侦察区域只能用生成基准高度」带来的误差；</li>
 *   <li>命中判定改为「本 tick 位移线段到目标点的最近距离」，避免高速
 *       （4.5 格/tick）一步跨过 4 格近炸半径而漏判；</li>
 *   <li>引爆广播 {@code PHASE_IMPACT} 命中状态 + 全局表现事件，让几千格外的
 *       发射者也能收到明确反馈。</li>
 * </ul>
 *
 * <p><b>服务端权威</b>：位置/阶段/加热全部服务端计算，客户端只负责渲染与特效。
 */
public class IcbmMissileEntity extends Entity {

    /** 助推段时长。 */
    public static final int BOOST_TICKS = 100;
    /** 助推段中保持纯垂直的 tick 数（离筒/清障）。 */
    private static final int VERTICAL_TICKS = 16;
    /**
     * 寿命硬上限（10 分钟）。实际寿命由射程动态计算，见 {@link #lifeTicks}；
     * 这个常量只作为绝对兜底与诊断命令的循环上限。
     */
    public static final int MAX_LIFE_TICKS = 12000;

    // ---- 射程自适应速度 ----
    private static final double CRUISE_MIN = 1.20D;
    /** 巡航速度上限：4.5 格/tick ≈ 90 格/s，6000 格约 67 秒。 */
    private static final double CRUISE_MAX = 4.50D;
    private static final double CRUISE_PER_BLOCK = 0.0006D;

    // ---- 弹道形状 ----
    /** 中段拱顶增量上限（格）：压住超远射程的弹道高度，避免冲进几千格虚空。 */
    private static final double APOGEE_MAX = 240.0D;
    private static final double APOGEE_MIN = 46.0D;
    private static final double APOGEE_RATIO = 0.18D;
    /** 切入再入段的水平距离 / 剩余时间比例。 */
    private static final double TERMINAL_RANGE = 240.0D;
    private static final double TERMINAL_FRACTION = 0.94D;
    /** 再入段重力相对中段重力的倍数（大气层内弹道下弯）。 */
    private static final double TERMINAL_GRAVITY_MULT = 2.5D;
    /** 再入末制导限角（度/tick）：有限权限，不是全程制导。 */
    private static final double TERMINAL_TURN_DEG = 2.5D;
    /** 落点高度修正触发距离（格）。 */
    private static final double IMPACT_HEIGHT_REFINE_RANGE = 360.0D;

    private static final Vec3 UP = new Vec3(0.0D, 1.0D, 0.0D);

    /** 核爆方块破坏半径（冲击波杀伤半径见 {@link NuclearBlast.Profile#ICBM}）。 */
    public static final float EXPLOSION_RADIUS = 12.0F;

    /** 弹体型号：0 = 现役洲际导弹（两级，带可分离助推器）。 */
    public static final int MODEL_ICBM = 0;
    /** 弹体型号：1 = 法塔赫高超音速导弹（单级，无助推器）。 */
    public static final int MODEL_FATTAH = 1;

    public static final int PHASE_BOOST = 0;
    public static final int PHASE_COAST = 1;
    public static final int PHASE_TERMINAL = 2;

    private static final EntityDataAccessor<Integer> DATA_PHASE =
            SynchedEntityData.defineId(IcbmMissileEntity.class, EntityDataSerializers.INT);
    /** 再入加热 0..1（同步：渲染端据此叠加辉光/等离子）。 */
    private static final EntityDataAccessor<Float> DATA_HEAT =
            SynchedEntityData.defineId(IcbmMissileEntity.class, EntityDataSerializers.FLOAT);
    /** 助推器是否仍连接（同步：分离后渲染端不再画尾段）。 */
    private static final EntityDataAccessor<Integer> DATA_MODEL =
            SynchedEntityData.defineId(IcbmMissileEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> DATA_BOOSTER =
            SynchedEntityData.defineId(IcbmMissileEntity.class, EntityDataSerializers.BOOLEAN);

    /**
     * 结构完整度上限：防空火力（近防炮 / 直升机机炮）每命中一次扣一截，
     * <b>归零才解体</b>。旧实现是「命中一次直接 {@code intercept()}」，
     * 20 发/s 的近防炮几乎在第一个点射里就能把导弹打下来。
     *
     * <p>标定：单发 30mm 扣 6 点 → 需要 34 次命中。典型来袭几何（目标在炮位附近，
     * 从 180 格球面飞到爆点）下，一门 1130 的期望命中数随弹速变化：
     * 4.5 格/t ≈ 7 次、3 格/t ≈ 11 次、2 格/t ≈ 16 次、1.2 格/t ≈ 27 次 ——
     * <b>一门打不下来任何速度的洲际导弹</b>；两门能拦下 ≤2 格/t 的慢速弹，
     * 4.5 格/t 的高速弹要三门。
     * 详见 {@code tools/ciws_ballistic_sim.py} 第 6 节。
     */
    public static final float MAX_INTEGRITY = 200.0F;

    /** 目标点（仅服务端需要；客户端不参与制导）。 */
    private Vec3 target = Vec3.ZERO;
    private UUID ownerUuid;
    /** 助推段瞬时速度标量；中段后只读惯性 {@link #velocity}。 */
    private double speed = 0.45D;
    /** 发射点到目标的距离（HUD 进度条用，随状态包同步）。 */
    private double totalRange;
    /** 本次任务的巡航速度（由射程决定，格/tick）。 */
    private double cruise = CRUISE_MIN;
    private int age;
    private boolean detonated;
    /** 剩余结构完整度（仅服务端有意义；被防空火力累计削减）。 */
    private float integrity = MAX_INTEGRITY;

    // ---- 惯性弹道计划（构造时解算，纯数学，不依赖世界）----
    /** 缩尺等效重力（格/tick²）。 */
    private double gravity = 0.004D;
    /** 中段计划飞行 tick。 */
    private double coastTicks = 240.0D;
    /** 中段期望拱顶增量（格）。 */
    private double apogee = APOGEE_MIN;
    /** 本发自适应寿命（tick）。 */
    private int lifeTicks = MAX_LIFE_TICKS;
    /** 惯性速度（COAST 只受重力，TERMINAL 受阻力/末制导）。 */
    private Vec3 velocity = new Vec3(0.0D, 0.45D, 0.0D);
    /** 助推程序转弯的目标方向（关机方向）。 */
    private Vec3 boostTargetDir = UP;
    private double boostFinalSpeed = 1.0D;
    private double boostAccel = 0.01D;
    /** 关机点 → 目标的水平单位向量。 */
    private Vec3 coastDir = new Vec3(0.0D, 0.0D, -1.0D);
    private boolean coastPlanned;
    private boolean impactHeightFixed;

    // ---- 齐射散布：两发用不同的拱顶系数与关机方位微偏，弹道自然分开 ----
    private double loftScale = 1.0D;
    private double lateralBias;

    /** 本 tick 是否已被区块实体 tick 推进（全局控制器据此防重复推进）。 */
    private long lastAdvanceStamp = Long.MIN_VALUE;
    /** 弹体沿途票据（radius 1，只保实体所在区块可被 tick）。 */
    private ChunkPos ticketChunk;
    /** 落点票据（radius 2）：提前生成/加载几千格外的目标区块。 */
    private ChunkPos targetTicket;

    /** dryRun：/icbm selftest 纯数值积分，跳过所有世界副作用。 */
    private boolean dryRun;

    public IcbmMissileEntity(EntityType<? extends IcbmMissileEntity> type, Level level) {
        super(type, level);
        this.noCulling = true;
    }

    /** 发射车出筒（服务端）。 */
    public IcbmMissileEntity(Level level, TelLauncherEntity launcher, Vec3 pos, Vec3 target,
                             int salvoIndex) {
        this(level, launcher, pos, target, salvoIndex, MODEL_ICBM);
    }

    public IcbmMissileEntity(Level level, TelLauncherEntity launcher, Vec3 pos, Vec3 target,
                             int salvoIndex, int model) {
        this(IcbmRegistry.MISSILE, level);
        this.setModel(model);
        this.ownerUuid = launcher == null ? null : launcher.getUUID();
        this.setPos(pos.x, pos.y, pos.z);
        // 齐射散布：制导点相对锁定点偏移 2~6 格
        double spread = 2.0D + this.random.nextDouble() * 4.0D;
        double spreadAngle = this.random.nextDouble() * Math.PI * 2.0D;
        this.target = target.add(Math.cos(spreadAngle) * spread, 0.0D,
                Math.sin(spreadAngle) * spread);
        this.randomizeTrajectory(salvoIndex);
        this.totalRange = pos.distanceTo(this.target);
        this.planBallistic(pos);
        double dx = this.target.x - pos.x;
        double dz = this.target.z - pos.z;
        this.setYRot((float) (Mth.atan2(-dx, -dz) * (180.0D / Math.PI)));
        this.setXRot(90.0F);
        this.setDeltaMovement(0.0D, 0.45D, 0.0D);
        this.speed = 0.45D;
        this.yRotO = this.getYRot();
        this.xRotO = this.getXRot();
        if (!level.isClientSide) {
            IcbmFlightTicker.track(this);
            this.refreshChunkTicket();
            this.ensureTargetTicket();
        }
    }

    public int phase() {
        return this.entityData.get(DATA_PHASE);
    }

    private void setPhase(int p) {
        this.entityData.set(DATA_PHASE, p);
    }

    /** 再入加热 0..1。 */
    public float heat() {
        return this.entityData.get(DATA_HEAT);
    }

    private void setHeat(float h) {
        this.entityData.set(DATA_HEAT, Mth.clamp(h, 0.0F, 1.0F));
    }

    public int model() {
        return this.entityData.get(DATA_MODEL);
    }

    public void setModel(int model) {
        this.entityData.set(DATA_MODEL, model);
    }

    /** 是否带可分离助推器：单级弹（法塔赫）恒为 false。 */
    public boolean hasBooster() {
        return this.model() != MODEL_FATTAH && this.entityData.get(DATA_BOOSTER);
    }

    private void setBooster(boolean b) {
        this.entityData.set(DATA_BOOSTER, b);
    }

    public Vec3 target() {
        return this.target;
    }

    /** 诊断/自检：同步推进一 tick（不依赖区块实体 tick）。 */
    public void debugAdvance() {
        this.advance();
    }

    /** 启用纯数值积分模式（见 {@link #dryRun}）。必须在 addFreshEntity 之前调用。 */
    public void enableDryRun() {
        this.dryRun = true;
    }

    /** 已飞行 tick 数（诊断）。 */
    public int debugAge() {
        return this.age;
    }

    /** 本发的自适应寿命（诊断 / selftest 循环上限）。 */
    public int debugLifeTicks() {
        return this.lifeTicks;
    }

    /** 剩余飞行时间估计（秒，HUD/诊断用）。 */
    public double etaSeconds() {
        if (this.target == null) {
            return 0.0D;
        }
        return this.position().distanceTo(this.target)
                / Math.max(this.velocity.length(), 0.2D) / 20.0D;
    }

    // ---------------------------------------------------------------- 弹道解算

    /**
     * 构造时解算整条弹道计划（纯数学，客户端/服务端结果完全一致）。
     *
     * <p>三次不动点迭代：先猜一个关机方向 → 数值预演 100 tick 助推段得到关机点
     * → 以关机点为起点解惯性初速 → 用该初速方向作为新的关机方向再预演。
     * 收敛后 BOOST 的末速度方向与大小恰好等于 COAST 初速，关机瞬间不出现
     * 「速度突然拐弯」；关机时再用真实位置重解一次，吸收任何数值差异。
     */
    private void planBallistic(Vec3 start) {
        double dx = this.target.x - start.x;
        double dz = this.target.z - start.z;
        double horiz = Math.hypot(dx, dz);
        Vec3 h = horiz > 1.0E-6D
                ? new Vec3(dx / horiz, 0.0D, dz / horiz)
                : new Vec3(0.0D, 0.0D, -1.0D);
        // 齐射横向微偏（±0.7% 弧度）：两发出筒后走两条不同的弧线
        double a = this.lateralBias;
        this.coastDir = new Vec3(
                h.x * Math.cos(a) - h.z * Math.sin(a), 0.0D,
                h.x * Math.sin(a) + h.z * Math.cos(a)).normalize();

        this.cruise = cruiseFor(horiz);
        this.coastTicks = Mth.clamp(horiz / this.cruise, 240.0D, 9000.0D);
        this.apogee = apogeeFor(horiz) * this.loftScale;
        this.gravity = 8.0D * this.apogee / (this.coastTicks * this.coastTicks);

        Vec3 guess = new Vec3(this.coastDir.x, 0.30D, this.coastDir.z).normalize();
        Vec3 burnout = start;
        double v0 = 1.0D;
        for (int i = 0; i < 3; i++) {
            double rx = Math.max(1.0D,
                    Math.hypot(this.target.x - burnout.x, this.target.z - burnout.z));
            double vx = rx / this.coastTicks;
            double vy = (this.target.y - burnout.y) / this.coastTicks
                    + this.gravity * this.coastTicks * 0.5D;
            v0 = Math.sqrt(vx * vx + vy * vy);
            guess = new Vec3(this.coastDir.x * vx, vy, this.coastDir.z * vx).normalize();
            this.boostAccel = (v0 - 0.45D) / BOOST_TICKS;
            burnout = simulateBoost(start, guess, v0, this.boostAccel);
        }
        this.boostTargetDir = guess;
        this.boostFinalSpeed = v0;
        this.lifeTicks = (int) Math.min(MAX_LIFE_TICKS,
                BOOST_TICKS + this.coastTicks * 1.55D + 260.0D);
    }

    /** 纯数学预演助推段，返回关机点（与 {@link #boostStep} 公式逐位一致）。 */
    private static Vec3 simulateBoost(Vec3 start, Vec3 targetDir, double finalSpeed, double accel) {
        Vec3 p = start;
        double speed = 0.45D;
        for (int t = 1; t <= BOOST_TICKS; t++) {
            double f = Mth.clamp((t - VERTICAL_TICKS)
                    / (double) (BOOST_TICKS - VERTICAL_TICKS), 0.0D, 1.0D);
            double ease = f * f * (3.0D - 2.0D * f);
            Vec3 dir = lerpDir(UP, targetDir, ease);
            speed = Math.min(speed + accel, finalSpeed);
            p = p.add(dir.scale(speed));
        }
        return p;
    }

    private static Vec3 lerpDir(Vec3 a, Vec3 b, double t) {
        return a.scale(1.0D - t).add(b.scale(t)).normalize();
    }

    /**
     * 关机点弹道解算：以真实关机位置为起点，求一条在 {@code coastTicks} tick
     * 后精确通过目标点的真空抛物线初速。
     * {@code y(T) = y0 + vy·T − g·T²/2 = yTarget} ⇒ {@code vy = Δy/T + g·T/2}。
     */
    private void planCoast() {
        Vec3 p = this.position();
        double dx = this.target.x - p.x;
        double dz = this.target.z - p.z;
        double rx = Math.hypot(dx, dz);
        Vec3 h = rx > 1.0E-6D
                ? new Vec3(dx / rx, 0.0D, dz / rx) : this.coastDir;
        double t = Math.max(60.0D, this.coastTicks);
        double vx = Math.max(1.0E-4D, rx / t);
        double vy = (this.target.y - p.y) / t + this.gravity * t * 0.5D;
        this.velocity = new Vec3(h.x * vx, vy, h.z * vx);
        this.coastDir = h;
        this.speed = this.velocity.length();
        this.coastPlanned = true;
    }

    /** 每次发射随机一组弹道参数（拱顶系数 + 关机方位微偏），齐射两发反相。 */
    private void randomizeTrajectory(int salvoIndex) {
        this.loftScale = 0.90D + this.random.nextDouble() * 0.20D;
        this.lateralBias = (salvoIndex == 0 ? -1.0D : 1.0D)
                * (0.003D + this.random.nextDouble() * 0.004D);
    }

    public static double cruiseFor(double range) {
        return Mth.clamp(CRUISE_MIN + range * CRUISE_PER_BLOCK, CRUISE_MIN, CRUISE_MAX);
    }

    /** 该射程的期望中段拱顶增量（格）：打击地图信息卡用，与弹道解算同源。 */
    public static double apogeeFor(double horizontalRange) {
        return Mth.clamp(horizontalRange * APOGEE_RATIO, APOGEE_MIN, APOGEE_MAX);
    }

    /** 预计飞行时间（秒）：打击地图信息卡用，与弹道解算同源。 */
    public static double flightSecondsFor(double horizontalRange) {
        double t = Mth.clamp(horizontalRange / cruiseFor(horizontalRange), 240.0D, 9000.0D);
        return (BOOST_TICKS + t) / 20.0D;
    }

    // ---------------------------------------------------------------- tick

    @Override
    public void tick() {
        super.tick();
        if (this.level().isClientSide) {
            return;
        }
        this.lastAdvanceStamp = this.level().getGameTime();
        this.advance();
    }

    /** 全局推进入口：飞出模拟距离后仍由服务端每 tick 积分。 */
    public void globalAdvance() {
        if (this.level().isClientSide) {
            return;
        }
        if (this.isRemoved()) {
            this.releaseChunkTicket();
            this.releaseTargetTicket();
            IcbmFlightTicker.untrack(this);
            return;
        }
        long now = this.level().getGameTime();
        if (now == this.lastAdvanceStamp) {
            return;
        }
        this.lastAdvanceStamp = now;
        this.advance();
    }

    private void advance() {
        this.age++;
        if (this.detonated) {
            return;
        }
        if ((this.age & 3) == 1 && !this.dryRun) {
            this.broadcastStatus(this.phase());
        }
        if (this.age > this.lifeTicks || this.target == null) {
            this.detonate(this.position());
            return;
        }

        Vec3 oldPos = this.position();
        if (!this.dryRun) {
            this.ensureTargetTicket();
        }
        this.refineImpactHeight();
        int phase = this.phase();
        Vec3 delta;

        if (phase == PHASE_BOOST) {
            delta = this.boostStep();
            if (this.age >= BOOST_TICKS) {
                this.planCoast();
                this.setPhase(PHASE_COAST);
                // 单级弹没有可分离的助推器
                if (!this.dryRun && this.model() != MODEL_FATTAH) {
                    this.separateBooster();
                }
            }
        } else if (phase == PHASE_COAST) {
            // 纯惯性：只有重力，无推力、无转向、无摆动
            this.velocity = this.velocity.add(0.0D, -this.gravity, 0.0D);
            delta = this.velocity;
            double remainFrac = (this.age - BOOST_TICKS) / this.coastTicks;
            if (this.horizontalDistanceToTarget() < TERMINAL_RANGE
                    || remainFrac > TERMINAL_FRACTION) {
                this.setPhase(PHASE_TERMINAL);
                if (!this.dryRun) {
                    this.level().playSound(null, this.blockPosition(),
                            SoundEvents.LIGHTNING_BOLT_THUNDER,
                            SoundSource.WEATHER, 0.6F, 1.8F);
                }
            }
        } else {
            // 再入：放大重力 + 大气阻力 + 有限权限末制导（真实弹头具备末修正）
            double alt = Math.max(0.0D, this.getY() - this.target.y);
            double atmos = 1.0D - Mth.clamp(alt / 200.0D, 0.0D, 1.0D);
            double drag = 0.0008D + 0.0035D * atmos;
            Vec3 v = this.velocity.scale(1.0D - drag)
                    .add(0.0D, -this.gravity * TERMINAL_GRAVITY_MULT, 0.0D);
            Vec3 desired = this.target.subtract(this.position()).normalize();
            this.velocity = turnTowards(v.normalize(), desired,
                    Math.toRadians(TERMINAL_TURN_DEG)).normalize().scale(v.length());
            delta = this.velocity;
            this.setHeat(this.heat() + 0.012F);
        }

        this.setDeltaMovement(delta);
        Vec3 next = oldPos.add(delta);

        // ---- 命中检测：方块扫掠 + 实体包围盒 + 线段最近距离近炸 ----
        if (!this.dryRun && (next.y < 300.0D || phase == PHASE_TERMINAL)) {
            BlockHitResult blockHit = this.level().clip(new ClipContext(
                    oldPos, next, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
            if (blockHit.getType() != HitResult.Type.MISS) {
                this.detonate(blockHit.getLocation());
                return;
            }
        }
        // dryRun（selftest）同样跳过实体查询：超远档要跑几千 tick，
        // 每 tick 一次世界实体遍历会把命令线程拖住。
        if (!this.dryRun) {
            Entity hit = this.findEntityHit(oldPos, next);
            if (hit != null) {
                this.detonate(hit.position().add(0.0D, hit.getBbHeight() * 0.5D, 0.0D));
                return;
            }
        }
        // 线段-点最近距离：4.5 格/tick 高速下一步就能跨过旧的 4 格球形判定
        if (this.segmentHitsTarget(oldPos, next)) {
            this.detonate(this.target);
            return;
        }

        this.setPos(next.x, next.y, next.z);
        if (!this.dryRun) {
            this.refreshChunkTicket();
        }
        this.alignRotationToVelocity(delta);
        if (this.getY() < this.level().getMinBuildHeight() - 8) {
            this.detonate(this.position());
        }
    }

    /** 助推段一步：程序转弯（前 16 tick 垂直，之后 smoothstep 压向关机方向）。 */
    private Vec3 boostStep() {
        double f = Mth.clamp((this.age - VERTICAL_TICKS)
                / (double) (BOOST_TICKS - VERTICAL_TICKS), 0.0D, 1.0D);
        double ease = f * f * (3.0D - 2.0D * f);
        Vec3 dir = lerpDir(UP, this.boostTargetDir, ease);
        this.speed = Math.min(this.speed + this.boostAccel, this.boostFinalSpeed);
        return dir.scale(this.speed);
    }

    /** 本 tick 位移线段到目标点的最近距离是否进入近炸半径。 */
    private boolean segmentHitsTarget(Vec3 from, Vec3 to) {
        Vec3 step = to.subtract(from);
        double len2 = step.lengthSqr();
        if (len2 < 1.0E-8D) {
            return to.distanceToSqr(this.target) < 16.0D;
        }
        double u = Mth.clamp(this.target.subtract(from).dot(step) / len2, 0.0D, 1.0D);
        return from.add(step.scale(u)).distanceToSqr(this.target) < 16.0D;
    }

    /**
     * 落点高度修正：目标区块由落点票据提前加载好之后，用真实
     * {@code WORLD_SURFACE} 高度替换「未侦察区域」的生成基准高度。
     * 只在末段前触发一次，竖直偏差交给 TERMINAL 末制导吸收。
     */
    private void refineImpactHeight() {
        if (this.impactHeightFixed || this.dryRun
                || !(this.level() instanceof ServerLevel sl)) {
            return;
        }
        if (this.phase() == PHASE_BOOST
                || this.horizontalDistanceToTarget() > IMPACT_HEIGHT_REFINE_RANGE) {
            return;
        }
        BlockPos probe = BlockPos.containing(this.target.x, 0.0D, this.target.z);
        if (!sl.hasChunkAt(probe)) {
            return;
        }
        double surface = sl.getHeight(Heightmap.Types.WORLD_SURFACE,
                Mth.floor(this.target.x), Mth.floor(this.target.z)) + 1.0D;
        this.target = new Vec3(this.target.x, surface, this.target.z);
        this.impactHeightFixed = true;
    }

    private double horizontalDistanceToTarget() {
        double dx = this.target.x - this.getX();
        double dz = this.target.z - this.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** 单位向量 `from` 向 `to` 限角旋转。 */
    private static Vec3 turnTowards(Vec3 from, Vec3 to, double maxRad) {
        double dot = Mth.clamp(from.dot(to), -1.0D, 1.0D);
        double angle = Math.acos(dot);
        if (angle < 1.0E-5D) {
            return to;
        }
        double t = Math.min(1.0D, maxRad / angle);
        return from.scale(1.0D - t).add(to.scale(t)).normalize();
    }

    /** 由 yaw/pitch 解出机头方向（与渲染器的旋转约定同源：模型 −Z 为前）。 */
    public static Vec3 dirFromRot(float yawDeg, float pitchDeg) {
        float yawRad = yawDeg * ((float) Math.PI / 180.0F);
        float pitchRad = pitchDeg * ((float) Math.PI / 180.0F);
        float cos = Mth.cos(pitchRad);
        return new Vec3(-Mth.sin(yawRad) * cos, Mth.sin(pitchRad), -Mth.cos(yawRad) * cos);
    }

    private void alignRotationToVelocity(Vec3 delta) {
        if (delta.lengthSqr() < 1.0E-8D) {
            return;
        }
        double horiz = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
        this.setYRot((float) (Mth.atan2(-delta.x, -delta.z) * (180.0D / Math.PI)));
        this.setXRot((float) (Mth.atan2(delta.y, horiz) * (180.0D / Math.PI)));
    }

    /** 本 tick 位移包络内的实体命中（排除发射车与其它导弹）。 */
    private Entity findEntityHit(Vec3 from, Vec3 to) {
        AABB sweep = this.getBoundingBox().expandTowards(to.subtract(from)).inflate(1.2D);
        List<Entity> list = this.level().getEntities(this, sweep,
                e -> e.isAlive() && !(e instanceof IcbmMissileEntity) && !isOwner(e));
        Entity best = null;
        double bestD = Double.MAX_VALUE;
        for (Entity e : list) {
            if (!sweep.intersects(e.getBoundingBox())) {
                continue;
            }
            double d = e.distanceToSqr(this);
            if (d < bestD) {
                bestD = d;
                best = e;
            }
        }
        return best;
    }

    private boolean isOwner(Entity e) {
        if (this.ownerUuid == null) {
            return false;
        }
        if (e.getUUID().equals(this.ownerUuid)) {
            return true;
        }
        Entity vehicle = e.getVehicle();
        return vehicle != null && vehicle.getUUID().equals(this.ownerUuid);
    }

    /** 助推器分离：生成残骸实体 + 事件（客户端据此切换模型显示与尾焰）。 */
    private void separateBooster() {
        this.setBooster(false);
        Vec3 tail = this.position().subtract(dirFromRot(this.getYRot(), this.getXRot()).scale(5.16D));
        IcbmBoosterEntity booster = new IcbmBoosterEntity(this.level(), tail,
                this.getDeltaMovement().scale(0.35D).add(
                        (this.random.nextDouble() - 0.5D) * 0.10D,
                        -0.06D,
                        (this.random.nextDouble() - 0.5D) * 0.10D),
                this.getYRot(), this.getXRot());
        this.level().addFreshEntity(booster);
        if (this.level() instanceof ServerLevel sl) {
            IcbmNetwork.broadcast(sl, this.position(), IcbmEventPayload.EV_STAGE, 4.0F);
        }
    }

    /**
     * 被防空火力命中一次：扣结构完整度，<b>只有打到 0 才解体</b>。
     *
     * @param damage 本次命中扣除的点数（30mm 高爆弹取 6）
     * @return true 表示这一发打穿了，弹体已解体
     */
    public boolean hitByInterceptor(float damage) {
        if (this.isRemoved() || this.detonated) {
            return false;
        }
        this.integrity -= Math.max(0.0F, damage);
        if (this.integrity > 0.0F) {
            return false;
        }
        this.intercept();
        return true;
    }

    /** 剩余结构完整度 0..{@link #MAX_INTEGRITY}（调试 / 后续 HUD 用）。 */
    public float integrity() {
        return this.integrity;
    }

    /** 被近防炮拦截：弹体解体，不触发核爆。 */
    public void intercept() {
        if (this.isRemoved() || this.detonated) {
            return;
        }
        this.detonated = true;
        IcbmFlightTicker.untrack(this);
        this.releaseChunkTicket();
        this.releaseTargetTicket();
        if (this.level() instanceof ServerLevel sl) {
            sl.sendParticles(ParticleTypes.EXPLOSION,
                    this.getX(), this.getY(), this.getZ(), 1, 0.0D, 0.0D, 0.0D, 0.0D);
            sl.playSound(null, this.getX(), this.getY(), this.getZ(),
                    SoundEvents.GENERIC_EXPLODE, SoundSource.NEUTRAL, 3.0F, 1.4F);
            this.broadcastStatus(IcbmStatusPayload.PHASE_GONE);
        }
        this.discard();
    }

    /**
     * 核爆：原版爆炸 + 冲击波杀伤 + 命中状态广播 + 全局表现事件。
     *
     * <p>{@code dryRun}（selftest）时只标记引爆并清理跟踪/票据，不产生世界副作用。
     */
    private void detonate(Vec3 at) {
        if (this.detonated) {
            return;
        }
        this.detonated = true;
        IcbmFlightTicker.untrack(this);
        this.releaseChunkTicket();
        this.releaseTargetTicket();
        if (!this.dryRun && this.level() instanceof ServerLevel sl) {
            Entity attacker = this.ownerUuid != null ? sl.getPlayerByUUID(this.ownerUuid) : null;
            NuclearBlast.detonate(sl, this, attacker, at, NuclearBlast.Profile.ICBM);
            // 表现事件全局广播：发射者通常在几千格外，旧的 512 格半径广播
            // 会让他一个包都收不到，主观上就是「打了个寂寞」。
            IcbmNetwork.broadcastGlobal(sl, at,
                    IcbmEventPayload.EV_DETONATE_ICBM, EXPLOSION_RADIUS);
            this.broadcastImpact(at);
        }
        this.discard();
    }

    /**
     * 推送一次实时状态给<b>发射者及其同载具乘员</b>（5Hz）。
     *
     * <p>飞行状态只有发射者的 HUD/跟拍会读；旧实现发给同维度所有人，
     * 100 人在线、2 枚在飞时每秒 1000 个包，其中 98% 是纯噪音。
     * 命中事件走 {@link #broadcastImpact}（仍然全局广播）。
     */
    private void broadcastStatus(int phase) {
        if (!(this.level() instanceof ServerLevel sl) || sl.players().isEmpty()) {
            return;
        }
        if (this.ownerUuid == null) {
            return;
        }
        // ownerUuid 是**发射车实体的 UUID**（见构造函数），不是玩家 UUID。
        // 先解析回载具，再取它的驾驶员；直接 getPlayerByUUID 永远返回 null。
        Entity launcher = sl.getEntity(this.ownerUuid);
        Player ownerPlayer = null;
        if (launcher instanceof Player p) {
            ownerPlayer = p;
        } else if (launcher != null && launcher.getControllingPassenger() instanceof Player p) {
            ownerPlayer = p;
        }
        if (!(ownerPlayer instanceof ServerPlayer owner)) {
            return;
        }
        IcbmStatusPayload payload = new IcbmStatusPayload(this.getId(),
                (float) this.getX(), (float) this.getY(), (float) this.getZ(),
                (float) this.target.x, (float) this.target.y, (float) this.target.z,
                (float) this.velocity.length(), (float) this.totalRange, phase,
                (float) this.velocity.x, (float) this.velocity.y,
                (float) this.velocity.z, this.age);
        ServerPlayNetworking.send(owner, payload);
        Entity root = launcher != null ? launcher : owner;
        if (root != owner) {
            for (Entity passenger : root.getPassengers()) {
                if (passenger instanceof ServerPlayer sp && sp != owner) {
                    ServerPlayNetworking.send(sp, payload);
                }
            }
        }
    }

    /**
     * 命中确认：复用状态包的 {@code speed} 字段携带飞行 tick 数，
     * {@code x/y/z} 携带实际爆点，客户端据此显示「命中 / 射程 / 飞行时间」横幅。
     */
    private void broadcastImpact(Vec3 at) {
        if (!(this.level() instanceof ServerLevel sl) || sl.players().isEmpty()) {
            return;
        }
        IcbmStatusPayload payload = new IcbmStatusPayload(this.getId(),
                (float) at.x, (float) at.y, (float) at.z,
                (float) this.target.x, (float) this.target.y, (float) this.target.z,
                (float) this.age, (float) this.totalRange,
                IcbmStatusPayload.PHASE_IMPACT,
                0.0F, 0.0F, 0.0F, this.age);
        for (ServerPlayer player : sl.players()) {
            ServerPlayNetworking.send(player, payload);
        }
    }

    // ---------------------------------------------------------------- 区块票据

    /**
     * 落点票据：radius 2，让几千格外的目标区块在导弹飞行途中就生成/加载完。
     * 这是「超远打击能真正炸开地形」的前提；没有它，原版 explode 在未加载
     * 区块上什么也破坏不了。幂等，重复调用只做一次 ChunkPos 比较。
     */
    private void ensureTargetTicket() {
        if (this.dryRun || !(this.level() instanceof ServerLevel sl)) {
            return;
        }
        ChunkPos cp = new ChunkPos(Mth.floor(this.target.x) >> 4,
                Mth.floor(this.target.z) >> 4);
        if (cp.equals(this.targetTicket)) {
            return;
        }
        if (this.targetTicket != null) {
            sl.getChunkSource().removeRegionTicket(
                    TicketType.UNKNOWN, this.targetTicket, 2, this.targetTicket);
        }
        sl.getChunkSource().addRegionTicket(TicketType.UNKNOWN, cp, 2, cp);
        this.targetTicket = cp;
    }

    private void releaseTargetTicket() {
        if (this.targetTicket != null && this.level() instanceof ServerLevel sl) {
            sl.getChunkSource().removeRegionTicket(
                    TicketType.UNKNOWN, this.targetTicket, 2, this.targetTicket);
        }
        this.targetTicket = null;
    }

    /**
     * 弹体沿途票据：<b>radius 必须 ≥ 2</b>。
     *
     * <p>{@code addRegionTicket} 给中心区块的等级是 {@code 33 − radius}：
     * radius 2 → 31 = {@code ENTITY_TICKING}；radius 1 → 32 = 仅 {@code TICKING}。
     * 上一轮为减负改成 1 后，导弹飞出玩家模拟距离时所在区块达不到实体 tick
     * 等级，实体会被区块管理器卸载/序列化 —— 弹道随之停止，5Hz 状态包断流，
     * 跟拍相机 40 tick 后自动退出（用户看到的「飞出加载区就不显示、无法运作」）。
     * 正确性优先于沿途 I/O：恢复 radius 2，且只在跨区块时换票。
     */
    private void refreshChunkTicket() {
        if (!(this.level() instanceof ServerLevel sl)) {
            return;
        }
        ChunkPos now = new ChunkPos(Mth.floor(this.getX()) >> 4, Mth.floor(this.getZ()) >> 4);
        if (now.equals(this.ticketChunk)) {
            return;
        }
        sl.getChunkSource().addRegionTicket(TicketType.UNKNOWN, now, 2, now);
        if (this.ticketChunk != null) {
            sl.getChunkSource().removeRegionTicket(
                    TicketType.UNKNOWN, this.ticketChunk, 2, this.ticketChunk);
        }
        this.ticketChunk = now;
    }

    private void releaseChunkTicket() {
        if (this.ticketChunk != null && this.level() instanceof ServerLevel sl) {
            sl.getChunkSource().removeRegionTicket(
                    TicketType.UNKNOWN, this.ticketChunk, 2, this.ticketChunk);
        }
        this.ticketChunk = null;
    }

    /**
     * <b>移除即清理（结构性保障）</b>——把「票据 / 强引用必须成对释放」从
     * 代码审查契约变成运行时保证。
     *
     * <p>原先依赖三条显式路径（`detonate` / `intercept` / `globalAdvance` 的
     * `isRemoved` 分支）调用 {@code releaseChunkTicket + releaseTargetTicket +
     * IcbmFlightTicker.untrack}。新增「残骸消失」「超时清场」「维度切换」这类
     * 分支时一旦漏掉，后果是<b>静默的</b>：区块票据一直挂在 ChunkMap 上，
     * {@code ConcurrentHashMap.newKeySet()} 强引用的实体永远无法 GC。
     *
     * <p>为什么覆写 {@code remove} 而不是 {@code setRemoved}：1.20.1 的
     * {@code Entity.setRemoved} 与 {@code discard()} 都是 {@code final}，
     * 而 {@code discard()} 的实现就是 {@code remove(RemovalReason.DISCARDED)}
     * （已用 javap 核对字节码）—— 覆写唯一可扩展的 {@code remove} 即可覆盖
     * 本模组全部「销毁实体」路径。
     *
     * <p>释放放在 {@code super.remove} <b>之前</b>：此刻 {@code level()} 仍然
     * 有效（{@code ServerLevel} 判断才能成立）。{@code release*} 幂等
     * （字段先置 null），与既有显式调用重复也安全。
     */
    @Override
    public void remove(Entity.RemovalReason reason) {
        if (!this.level().isClientSide) {
            this.releaseChunkTicket();
            this.releaseTargetTicket();
            IcbmFlightTicker.untrack(this);
        }
        super.remove(reason);
    }

    // ---------------------------------------------------------------- 渲染 / 同步

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_MODEL, MODEL_ICBM);
        this.entityData.define(DATA_PHASE, PHASE_BOOST);
        this.entityData.define(DATA_HEAT, 0.0F);
        this.entityData.define(DATA_BOOSTER, true);
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        this.setPhase(tag.getInt("Phase"));
        this.setHeat(tag.getFloat("Heat"));
        this.setModel(tag.getInt("Model"));
        this.setBooster(tag.getBoolean("Booster"));
        this.age = tag.getInt("Age");
        this.speed = tag.contains("Speed") ? tag.getDouble("Speed") : 0.45D;
        this.totalRange = tag.getDouble("Range");
        if (tag.contains("TX")) {
            this.target = new Vec3(tag.getDouble("TX"), tag.getDouble("TY"), tag.getDouble("TZ"));
        }
        if (tag.hasUUID("Owner")) {
            this.ownerUuid = tag.getUUID("Owner");
        }
        this.loftScale = tag.contains("Loft") ? tag.getDouble("Loft") : 1.0D;
        this.lateralBias = tag.contains("Lateral") ? tag.getDouble("Lateral") : 0.0D;
        this.gravity = tag.getDouble("Gravity");
        this.coastTicks = tag.getDouble("CoastTicks");
        this.apogee = tag.getDouble("Apogee");
        this.lifeTicks = tag.contains("Life") ? tag.getInt("Life") : MAX_LIFE_TICKS;
        this.integrity = tag.contains("Integrity")
                ? tag.getFloat("Integrity") : MAX_INTEGRITY;
        if (tag.contains("VX")) {
            this.velocity = new Vec3(tag.getDouble("VX"), tag.getDouble("VY"), tag.getDouble("VZ"));
            this.boostTargetDir = new Vec3(tag.getDouble("BX"), tag.getDouble("BY"),
                    tag.getDouble("BZ"));
            this.boostFinalSpeed = tag.getDouble("BFinal");
            this.boostAccel = tag.getDouble("BAccel");
            this.coastDir = new Vec3(tag.getDouble("CX"), 0.0D, tag.getDouble("CZ"));
            this.coastPlanned = tag.getBoolean("CoastPlanned");
        } else {
            // 旧档 / 缺计划数据：按保存的目标重建弹道计划
            this.planBallistic(this.position());
        }
        this.cruise = tag.contains("Cruise") ? tag.getDouble("Cruise") : cruiseFor(this.totalRange);
        this.impactHeightFixed = tag.getBoolean("HeightFixed");
        if (!this.level().isClientSide) {
            IcbmFlightTicker.track(this);
            this.refreshChunkTicket();
            this.ensureTargetTicket();
        }
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putInt("Phase", this.phase());
        tag.putFloat("Heat", this.heat());
        tag.putInt("Model", this.model());
        tag.putBoolean("Booster", this.hasBooster());
        tag.putInt("Age", this.age);
        tag.putDouble("Speed", this.speed);
        tag.putDouble("Range", this.totalRange);
        tag.putDouble("Cruise", this.cruise);
        tag.putDouble("Gravity", this.gravity);
        tag.putDouble("CoastTicks", this.coastTicks);
        tag.putDouble("Apogee", this.apogee);
        tag.putInt("Life", this.lifeTicks);
        tag.putFloat("Integrity", this.integrity);
        tag.putDouble("VX", this.velocity.x);
        tag.putDouble("VY", this.velocity.y);
        tag.putDouble("VZ", this.velocity.z);
        tag.putDouble("BX", this.boostTargetDir.x);
        tag.putDouble("BY", this.boostTargetDir.y);
        tag.putDouble("BZ", this.boostTargetDir.z);
        tag.putDouble("BFinal", this.boostFinalSpeed);
        tag.putDouble("BAccel", this.boostAccel);
        tag.putDouble("CX", this.coastDir.x);
        tag.putDouble("CZ", this.coastDir.z);
        tag.putBoolean("CoastPlanned", this.coastPlanned);
        tag.putDouble("Loft", this.loftScale);
        tag.putDouble("Lateral", this.lateralBias);
        tag.putBoolean("HeightFixed", this.impactHeightFixed);
        if (this.target != null) {
            tag.putDouble("TX", this.target.x);
            tag.putDouble("TY", this.target.y);
            tag.putDouble("TZ", this.target.z);
        }
        if (this.ownerUuid != null) {
            tag.putUUID("Owner", this.ownerUuid);
        }
    }

    @Override
    public void recreateFromPacket(net.minecraft.network.protocol.game.ClientboundAddEntityPacket packet) {
        super.recreateFromPacket(packet);
        this.yRotO = this.getYRot();
        this.xRotO = this.getXRot();
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;
    }

    @Override
    public AABB getBoundingBoxForCulling() {
        // 14 格长的弹体：按 8 格外扩，避免高速飞行时边缘剔除
        return super.getBoundingBox().inflate(8.0D);
    }
}
