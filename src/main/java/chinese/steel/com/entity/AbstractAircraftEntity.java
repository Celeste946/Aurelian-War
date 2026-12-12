package chinese.steel.com.entity;

import chinese.steel.com.entity.flight.AircraftDismount;
import chinese.steel.com.entity.flight.PositionAuthority;
import chinese.steel.com.net.AircraftControlPayload;
import chinese.steel.com.net.VehicleParkAckPayload;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * <b>航空器公共基类</b>：载员 / 血量 / 同步 / 撞击结算 / 下机末态同步。
 *
 * <h2>为什么客户端权威位置</h2>
 * 与原版船、矿车以及本包的 {@link TelLauncherEntity} 同一条链路：本地驾驶员由客户端
 * 逐 tick 预测移动，位置经 {@code ServerboundMoveVehiclePacket} 同步；服务端不重复
 * 积分位移（否则两端互相拉扯，表现为抖动/移不动）。服务端负责的是<b>标量飞行状态</b>
 * （速度、垂直速度、旋翼转速、起落架/弹舱、姿态角）与<b>武器/伤害</b>——这些由同一份
 * 输入确定性积分，两端不会分叉。
 *
 * <h2>离机为什么还要回传末态</h2>
 * 客户端权威不等于服务端副本实时：载具包天然慢 1~2 tick。离机那一刻如果直接让服务端
 * 从自己的副本继续无人物理，玩家会看到机体先瞬移回「身后」再坠落/滑行。因此客户端在
 * {@code DismountIntentPayload} 之前发送 {@code VehicleParkPayload}，服务端先
 * {@link #adoptParkState} 再执行停骑与落点；客户端随后用 ack 解除驻机保护。
 * 详见 {@code VehicleParkPayload} 的类注释。
 *
 * <h2>姿态为什么同步而不是本地算</h2>
 * 俯仰/滚转只影响渲染，但旁观者也要看到「它在压坡度转弯」。因此姿态进同步字段，
 * 本地驾驶员例外：直接用本地积分值，避免 20Hz 同步 + 插值带来 50~100ms 手感延迟。
 * {@link #sampleRenderState()} 每 tick 采样一次 prev/cur，渲染按 partialTicks 插值。
 *
 * <h2>撞击</h2>
 * 水平撞击无法由服务端从载具包反推（位置是客户端权威的，服务端只看到「没动」），
 * 所以客户端在本地 {@code move()} 报告 {@code horizontalCollision} 后上报
 * {@link AircraftControlPayload#ACT_IMPACT}；服务端钳制数值后按速度结算伤害。
 * 垂直撞击（硬着陆）两端都能从自己积分的垂直速度判断，服务端自行结算，不信任客户端。
 */
public abstract class AbstractAircraftEntity extends Entity
        implements AircraftService, RadarSignature, ParkableVehicle,
        chinese.steel.com.entity.ai.BotFlyable {

    /**
     * AI 驾驶标志（服务端）。
     *
     * <p>与「驾驶位有没有玩家」并列使用：{@code piloted = 玩家乘客 != null || aiPiloted}。
     * 之所以不能只靠「有没有乘客」，见 {@code BotPilot} 类注释：AI 没有客户端，
     * 位置上报/镜像那条链路对它是死路，必须走服务端权威积分。
     */
    private boolean aiPiloted;

    @Override
    public boolean botAiPiloted() {
        return this.aiPiloted;
    }

    @Override
    public void botSetAiPiloted(boolean on) {
        this.aiPiloted = on;
        if (!on) {
            this.inputThrottle = 0.0F;
            this.inputSteer = 0.0F;
            this.inputCollective = 0.0F;
        }
    }

    /**
     * AI 写入本 tick 的三轴杆量（AH-64 / B-2）。
     *
     * <p>这三根轴就是玩家按键的等价物：{@code throttle} = W/S、{@code steer} = A/D、
     * {@code collective} = Space/Ctrl。写入后由各自的 {@code flightStep} 解释成姿态目标 ——
     * AI 不碰姿态、不碰速度。
     */
    @Override
    public void botWriteAxes(float throttle, float steer, float collective) {
        this.inputThrottle = Mth.clamp(throttle, -1.0F, 1.0F);
        this.inputSteer = Mth.clamp(steer, -1.0F, 1.0F);
        this.inputCollective = Mth.clamp(collective, -1.0F, 1.0F);
    }

    /** 重力（格/tick²），与 TEL 一致。 */
    protected static final double GRAVITY = 0.08D;
    /** 低速蹭地不结算伤害的门槛（格/tick）。 */
    public static final double IMPACT_MIN_SPEED = 0.28D;
    /** 客户端撞击上报的最小间隔（tick），避免贴着墙滑行时每 tick 都报。 */
    private static final int IMPACT_REPORT_COOLDOWN = 8;

    // ---- 同步字段（两机型共用，子类只解释不同语义）----
    protected static final EntityDataAccessor<Float> DATA_HEALTH =
            SynchedEntityData.defineId(AbstractAircraftEntity.class, EntityDataSerializers.FLOAT);
    /**
     * 驾驶位归属：坐在驾驶位的乘客实体 id（0 = 无人驾驶）。
     *
     * <p>同步到客户端不是为了显示，而是因为<b>座位定位两端都要算</b>：
     * {@code positionRider} 在客户端也会跑（乘客的平滑跟随），它必须知道谁是驾驶员、
     * 谁是副驾驶。用「乘客表首位」推断时，双座机上「飞行员先下、武器官留下」会让
     * 武器官顶上首位、被两端同时误判成新驾驶员。
     */
    protected static final EntityDataAccessor<Integer> DATA_PILOT =
            SynchedEntityData.defineId(AbstractAircraftEntity.class, EntityDataSerializers.INT);
    /** 旋翼 / 发动机转速 0..1。 */
    protected static final EntityDataAccessor<Float> DATA_RPM =
            SynchedEntityData.defineId(AbstractAircraftEntity.class, EntityDataSerializers.FLOAT);
    /** 起落架收放 0（放下）..1（收起）。 */
    protected static final EntityDataAccessor<Float> DATA_GEAR =
            SynchedEntityData.defineId(AbstractAircraftEntity.class, EntityDataSerializers.FLOAT);
    /** 弹舱开度 0..1（B-2）。 */
    protected static final EntityDataAccessor<Float> DATA_BAY =
            SynchedEntityData.defineId(AbstractAircraftEntity.class, EntityDataSerializers.FLOAT);
    /** 机头俯仰（度，正 = 抬头）。 */
    protected static final EntityDataAccessor<Float> DATA_PITCH =
            SynchedEntityData.defineId(AbstractAircraftEntity.class, EntityDataSerializers.FLOAT);
    /** 机体滚转（度，正 = 右翼抬起）。 */
    protected static final EntityDataAccessor<Float> DATA_ROLL =
            SynchedEntityData.defineId(AbstractAircraftEntity.class, EntityDataSerializers.FLOAT);
    /** 机炮相对机体的偏航（度，AH-64）。 */
    protected static final EntityDataAccessor<Float> DATA_GUN_YAW =
            SynchedEntityData.defineId(AbstractAircraftEntity.class, EntityDataSerializers.FLOAT);
    /** 机炮俯仰（度，AH-64）。 */
    protected static final EntityDataAccessor<Float> DATA_GUN_PITCH =
            SynchedEntityData.defineId(AbstractAircraftEntity.class, EntityDataSerializers.FLOAT);
    /** 开火序号：每发 +1，客户端据此生成曳光（不需要额外事件包）。 */
    protected static final EntityDataAccessor<Integer> DATA_SHOT =
            SynchedEntityData.defineId(AbstractAircraftEntity.class, EntityDataSerializers.INT);
    /** 燃油储量（mB）。 */
    private static final EntityDataAccessor<Integer> DATA_FUEL =
            SynchedEntityData.defineId(AbstractAircraftEntity.class, EntityDataSerializers.INT);
    /** 电力储量（FE）。 */
    private static final EntityDataAccessor<Integer> DATA_ENERGY =
            SynchedEntityData.defineId(AbstractAircraftEntity.class, EntityDataSerializers.INT);

    /**
     * 本地驾驶输入（由客户端 {@code IcbmClient} 每 tick 写入<b>当前驾驶的机体</b>）。
     *
     * <p>实例字段：读取点（{@link #flightStep} 调用处）有 {@code isLocalDriver()}
     * 守卫，只有本地驾驶员的机体会消费这些值。改成实例字段是为了避免静态实现
     * 在「同 tick 换乘另一台载具」时把上一台的油门/杆量泄漏给新机体
     * （静态 Map 按类型共享所有实例）。
     */
    public float clientThrottle;
    public float clientSteer;
    public float clientCollective;

    /** 本 tick 收到的驾驶员输入（服务端）。 */
    protected float inputThrottle;
    protected float inputSteer;
    protected float inputCollective;
    /** 驾驶员视线（世界角度，MC 约定：pitch 正 = 向下看）。 */
    protected float aimYawWorld;
    protected float aimPitchWorld;
    protected byte pendingAction = AircraftControlPayload.ACT_NONE;

    /** 机体耐久（服务端权威；{@link #setHealth} 同时写同步字段）。 */
    protected float health;

    /** 地面保障锁定（tick）：加油/充电管道对接期间禁止登机与驾驶。 */
    private int serviceLockTicks;

    // ---- 伤害守卫链（与 J20Entity 同源：出生保护 + 同 tick 同源去重）----
    /** 出生保护（tick）：放置/生成后短时间内不结算任何外部伤害。 */
    private static final int SPAWN_GRACE_TICKS = 60;
    private int spawnGraceTicks = SPAWN_GRACE_TICKS;
    /** 上一次结算伤害的 tick 与来源（同 tick 同源的多重接触回调只结算一次）。 */
    private int lastHurtTick = -1;
    private Entity lastHurtDirect;

    /** 本 tick 的本地标量状态（客户端预测与服务端各算一份，输入相同 → 结果相同）。 */
    protected float rpmLocal;
    protected float pitchLocal;
    protected float rollLocal;
    protected float gearLocal = 1.0F;
    protected float bayLocal;
    protected float gunYawLocal;
    protected float gunPitchLocal;
    protected int shotSeqLocal;

    /** 上一 tick 的垂直速度：落地结算用。 */
    private double vyBeforeMove;
    private int impactReportCooldown;
    /** 待上报的水平撞击速度（客户端）。 */
    private float pendingImpact;
    /** 最近一次撞击结算的 tick（服务端兜底扫掠用它做去重窗口）。 */
    private int lastImpactTick = -1000;
    /** 服务端兜底扫掠的机头前伸量（格）：bbox 中心到机头尖端的安全余量。 */
    private static final double NOSE_REACH = 1.6D;

    /**
     * 速度矢量（格/tick）—— 卓越前线那套「动量」飞行模型的唯一状态量。
     *
     * <p>不再维护「前向速度 + 垂直速度」两个标量：升力沿机体上方向、推力沿机头方向，
     * 阻力对各轴分别衰减，姿态一变速度就跟着弯 —— 这才是直升机/固定翼的手感来源。
     * 前向速度、垂直速度都由它投影得到（{@link #forwardSpeed()} / {@link #verticalSpeed()}）。
     */
    protected Vec3 velocity = Vec3.ZERO;

    /**
     * 雷达隐身状态（惰性构造）。
     *
     * <p>AH-64 / B-2 不具备主动隐身（{@code capable = false}），但基础 RCS 差异很大：
     * 直升机旋翼是强反射体（8.0），飞翼轰炸机只有 0.9。惰性构造让
     * {@link #baseRcsForRadar()} 能在子类覆盖后再被读到，避免在基类构造期调用虚方法。
     */
    private StealthState stealthState;

    /** 发动机功率：直升机 = 总距（0..maxPower），固定翼 = 油门（0..1）。 */
    protected float power;

    /** 上一 tick 的驾驶员（服务端），用于检测「刚刚离机」并统一收尾。 */
    private Entity lastPilot;

    /** 下机末态同步：最近一位驾驶员（驻机报文的合法性凭据，见 {@link #canAdoptParkFrom}）。 */
    private Player lastExPilot;
    private int lastExPilotTick;
    /** 驻机报文接受窗口（tick）：足够覆盖网络抖动，又不会接受上一轮乘车的旧报文。 */
    private static final int PARK_ACCEPT_TICKS = 40;
    /** 客户端驻机保护窗口（tick）：等待服务端回执期间丢弃滞后的位置包。 */
    private static final int PARK_GUARD_TICKS = 20;
    /** 下机后等待客户端「最终末态」的时间（tick）；超时自动解冻无人物理。 */
    private static final int PARK_HOLD_TICKS = 40;
    /** 收到中间帧后的续期（tick）：末态流还在继续时不要提前解冻。 */
    private static final int PARK_HOLD_EXTEND = 10;

    /** 服务端：下机后冻结无人物理，等待客户端最终末态（见 {@link #adoptParkState}）。 */
    private int parkHoldTicks;
    /** 本次离机是否已经布防过「等待最终末态」——避免 onPilotLeft 被调用两次时重置冷却。 */
    private boolean parkHoldArmed;

    // ---- 着陆驻机（与 F-14 / J-20 同构）----
    /** 无人着陆后判定「已停稳」的水平速度阈值（格/tick）。 */
    private static final double GROUND_REST_SPEED = 0.05D;
    /** 停稳判定需要的连续 tick 数。 */
    private static final int GROUND_REST_TICKS = 10;
    /** 连续贴地静止的 tick 计数（服务端）。 */
    private int groundRestTicks;
    /** 无人 + 已着陆停稳：锁定驻机，跳过无人物理（服务端）。 */
    private boolean parked;

    /**
     * 客户端：已发送离机意图，等待「乘客包」到达。
     *
     * <p>期间冻结本地预测（{@link #clientMove()}），并继续丢弃服务端旧位置包。
     * 意图里上报的是发意图那一刻的坐标；若客户端继续本地积分，停止预测时
     * 会比服务端多飞 1~3 tick，切回服务端坐标的瞬间就是向后拉回/瞬移。
     */
    private boolean dismountPending;
    private int dismountPendingTicks;

    /** 客户端调用：发送离机意图后冻结本地预测（20 tick 超时兜底）。 */
    public void markDismountPending() {
        if (this.level().isClientSide) {
            this.dismountPending = true;
            this.dismountPendingTicks = 20;
        }
    }

    /**
     * 服务端调用：离机意图已经携带最终末态，后续驻机报文（客户端在下一 tick
     * 还会补发一帧 {@code VehicleParkPayload}）<b>不得再采纳</b>。
     *
     * <p>那一帧用的是「离机前」捕获的旧快照；无人物理已经开始推进后再采纳它，
     * 会把机体拽回离机点 —— 空中高速离机时就是明显的倒退/瞬移。
     * 校验失败走既有分支：回执带上服务端真实位置，客户端只解除驻机保护、不改坐标。
     */
    public void invalidateParkReports() {
        if (this.level().isClientSide) {
            return;
        }
        this.lastExPilot = null;
        this.lastExPilotTick = 0;
        this.parkHoldTicks = 0;
        // 本轮离机已处理完：onPilotLeft 不得再重新布防冻结
        this.parkHoldArmed = true;
    }

    /** 客户端：驻机保护剩余 tick（>0 时忽略非传送位置包）。 */
    private int parkGuardTicks;
    /** 客户端：最近一次上报的驻机序号；旧序号 ack 直接丢弃。 */
    private int parkAckSeq = -1;

    protected AbstractAircraftEntity(EntityType<?> type, Level level) {
        super(type, level);
        this.blocksBuilding = true;
        // Entity 构造期已调用 defineSynchedData()，这里再把本地血量字段对齐一次：
        // 服务端每 tick 会 pushSync 本字段，若保持 0 会把耐久瞬间刷没。
        this.health = this.maxHealth();
    }

    // ---------------------------------------------------------------- 子类契约

    /** 最大耐久。 */
    public abstract float maxHealth();

    /** 一名驾驶员的落座点（沿机头方向的距离，格）。 */
    protected abstract double seatForward();

    /** 驾驶员脚底高度（模型空间，格）。 */
    protected abstract double seatY();

    /** 摧毁时的爆炸威力。 */
    protected abstract float explosionPower();

    /**
     * 初始起落架状态（0 = 放下，1 = 收起）。默认 1（收起）。
     *
     * <p>该值只有消费方才有意义：起落架固定、渲染不读取的机型（如 AH-64）
     * 无需覆写；地面滑跑/起飞需要放下起落架的机型（如 B-2）覆写返回 0。
     */
    protected float initialGear() {
        return 1.0F;
    }

    /**
     * 一 tick 的飞行积分：只更新标量状态（速度/垂直速度/转速/姿态），不做位移。
     *
     * @param throttle   前向油门
     * @param steer      航向（正 = 左转）
     * @param collective 总距 / 俯仰配平
     */
    protected abstract void flightStep(float throttle, float steer, float collective);

    /** 服务端每 tick 的武器/机构逻辑。 */
    protected abstract void weaponTick();

    /** 客户端撞击反馈（音效/粒子），默认空。 */
    protected void onImpactFx(double magnitude, boolean vertical) {
    }

    // ---------------------------------------------------------------- 同步读取

    public float health() {
        return this.entityData.get(DATA_HEALTH);
    }

    /** 地面保障中：禁止登机/驾驶（由燃油泵、供电方块的管道对接逻辑维护）。 */
    @Override
    public boolean isServiceLocked() {
        return this.serviceLockTicks > 0;
    }

    @Override
    public void setServiceLock(int ticks) {
        this.serviceLockTicks = Math.max(this.serviceLockTicks, ticks);
    }

    @Override
    public float serviceHealth() {
        // 读字段而不是 DATA_HEALTH：读档后两者可能短暂不同步
        return this.health;
    }

    @Override
    public float serviceMaxHealth() {
        return this.maxHealth();
    }

    /** 地面保障维修：只加不超上限，服务端调用。 */
    @Override
    public void serviceRepair(float amount) {
        if (!this.level().isClientSide) {
            this.setHealth(Math.min(this.maxHealth(), this.health() + amount));
        }
    }

    /** 机身连接口：管道末端对接位置（机体中心、约半高）。 */
    @Override
    public Vec3 servicePort() {
        return new Vec3(this.getX(), this.getY() + this.getBbHeight() * 0.55D, this.getZ());
    }

    @Override
    public abstract int fuelCapacity();

    @Override
    public abstract int energyCapacity();

    @Override
    public EntityDataAccessor<Integer> fuelData() {
        return DATA_FUEL;
    }

    @Override
    public EntityDataAccessor<Integer> energyData() {
        return DATA_ENERGY;
    }

    /** 发动机满负荷时每秒消耗的燃油（mB）。 */
    protected abstract int fuelBurnPerSecond(float load);

    /** 发动机满负荷时每秒消耗的电力（FE）。 */
    protected abstract int energyDrainPerSecond(float load);

    /** 旋翼/发动机转速（0..1）。 */
    public float rpm() {
        return this.entityData.get(DATA_RPM);
    }

    /** 起落架 0=放下 1=收起。 */
    public float gear() {
        return this.entityData.get(DATA_GEAR);
    }

    /** 弹舱开度。 */
    public float bay() {
        return this.entityData.get(DATA_BAY);
    }

    protected void setHealth(float hp) {
        this.health = Mth.clamp(hp, 0.0F, this.maxHealth());
        this.entityData.set(DATA_HEALTH, this.health);
    }

    /** 前向速度（格/tick，带符号）= 速度在机头方向上的投影。 */
    public double forwardSpeed() {
        return this.velocity.dot(this.bodyForwardVector());
    }

    /** 垂直速度（格/tick），HUD 用。 */
    public double verticalSpeed() {
        return this.velocity.y;
    }

    /** 地速（格/tick，矢量模长），HUD 的速度表用它。 */
    public double groundSpeed() {
        return this.velocity.length();
    }

    /** 当前功率（直升机总距 0..0.12 / 固定翼油门 0..1）。 */
    public float power() {
        return this.power;
    }

    /** 本地姿态俯仰（度）—— 客户端下机末态回传用。 */
    public float localPitch() {
        return this.pitchLocal;
    }

    /** 本地姿态滚转（度）—— 客户端下机末态回传用。 */
    public float localRoll() {
        return this.rollLocal;
    }

    /** 本地权威速度（格/tick）—— 客户端下机末态回传用。 */
    public Vec3 velocity() {
        return this.velocity;
    }

    public boolean isFlying() {
        return !this.onSolidGround();
    }

    // ---------------------------------------------------------------- 渲染插值

    /** 一维 prev/cur 插值器：同步字段是 20Hz，渲染是 60fps。 */
    protected static final class Lerp {
        private float prev;
        private float cur;

        void push(float v) {
            this.prev = this.cur;
            this.cur = v;
        }

        float get(float partialTicks) {
            return Mth.lerp(partialTicks, this.prev, this.cur);
        }
    }

    private final Lerp rpmRender = new Lerp();
    private final Lerp gearRender = new Lerp();
    private final Lerp bayRender = new Lerp();
    private final Lerp pitchRender = new Lerp();
    private final Lerp rollRender = new Lerp();
    private final Lerp gunYawRender = new Lerp();
    private final Lerp gunPitchRender = new Lerp();

    /** 本地驾驶员：姿态直接用本地积分值，其他情况读同步值。 */
    private boolean useLocalState() {
        return !this.level().isClientSide || this.isLocalDriver();
    }

    protected boolean isLocalDriver() {
        return this.getControllingPassenger() instanceof Player p && p.isLocalPlayer();
    }

    private void sampleRenderState() {
        boolean local = this.useLocalState();
        this.rpmRender.push(local ? this.rpmLocal : this.rpm());
        // 起落架/弹舱一律用同步值：它们的「目标状态」只在服务端（按键动作走服务端），
        // 客户端本地没有目标值，用本地量会永远朝「放下/关闭」跑。
        this.gearRender.push(this.gear());
        this.bayRender.push(this.bay());
        this.pitchRender.push(local ? this.pitchLocal : this.entityData.get(DATA_PITCH));
        this.rollRender.push(local ? this.rollLocal : this.entityData.get(DATA_ROLL));
        this.gunYawRender.push(local ? this.gunYawLocal : this.entityData.get(DATA_GUN_YAW));
        this.gunPitchRender.push(local ? this.gunPitchLocal : this.entityData.get(DATA_GUN_PITCH));
    }

    public float rpm(float partialTicks) {
        return this.rpmRender.get(partialTicks);
    }

    public float gear(float partialTicks) {
        return this.gearRender.get(partialTicks);
    }

    public float bay(float partialTicks) {
        return this.bayRender.get(partialTicks);
    }

    public float pitch(float partialTicks) {
        return this.pitchRender.get(partialTicks);
    }

    public float roll(float partialTicks) {
        return this.rollRender.get(partialTicks);
    }

    public float gunYaw(float partialTicks) {
        return this.gunYawRender.get(partialTicks);
    }

    public float gunPitch(float partialTicks) {
        return this.gunPitchRender.get(partialTicks);
    }

    public int shotSeq() {
        return this.entityData.get(DATA_SHOT);
    }

    // ---------------------------------------------------------------- tick

    @Override
    public void tick() {
        // 残骸：服务端停止飞控/武器/预测，交给 WreckFx 燃烧演出（15 s 后爆炸移除）。
        // 客户端保持正常 tick（姿态插值/旋翼动画继续，不冻结）。
        if (!this.level().isClientSide && WreckFx.isWrecked(this)) {
            super.tick();
            WreckFx.tickWreck(this);
            return;
        }
        super.tick();
        if (this.serviceLockTicks > 0) {
            this.serviceLockTicks--;
        }
        this.tickImpactCooldown();
        if (this.spawnGraceTicks > 0) {
            this.spawnGraceTicks--;
        }
        if (this.level().isClientSide) {
            if (this.parkGuardTicks > 0) {
                this.parkGuardTicks--;
            }
            // 离机意图已发出：本地预测停在报告点，等乘客包到达后交给服务端
            if (this.dismountPending
                    && (--this.dismountPendingTicks <= 0 || !this.isLocalDriver())) {
                this.dismountPending = false;
            }
            if (this.isLocalDriver() && !this.dismountPending) {
                // 本地驾驶员的视线就是机炮/火箭的瞄准线。服务端从报文里拿同样的角度，
                // 客户端没有报文，必须在这里补上，否则第三人称下炮管会朝着世界 +Z 摆。
                if (this.getControllingPassenger() instanceof Player p) {
                    this.aimYawWorld = p.getYRot();
                    this.aimPitchWorld = p.getXRot();
                }
                this.flightStep(clientThrottle, clientSteer, clientCollective);
                this.clientMove();
            }
        } else {
            this.serverTick();
        }
        this.sampleRenderState();
    }

    /**
     * 客户端预测位移。只有本地驾驶员走这里——别人驾驶的同一台机器只读服务端位置包，
     * 否则会和网络同步打架。
     */
    private void clientMove() {
        if (!this.level().isLoaded(this.blockPosition())) {
            return;
        }
        Vec3 motion = this.desiredMotion();
        this.vyBeforeMove = this.velocity.y;
        this.setDeltaMovement(motion);
        this.move(MoverType.SELF, motion);
        this.afterMove(true);
    }

    private void serverTick() {
        // 先自愈：客户端本地离机（原版 STOP_RIDING 之外的路径）可能让服务端乘客表
        // 残留一条「已经不在车上」的记录。残留会让本机被当成有人驾驶（不做无人物理），
        // 并且 interact 会因「已有乘客」而拒绝再次上机。
        this.pruneStalePassengers();
        // AI 驾驶：必须在 flightStep 之前写输入，且要在 piloted 判定之前推进状态机
        if (this.aiPiloted) {
            chinese.steel.com.entity.ai.BotPilot.tick(this);
        }
        boolean piloted = this.getControllingPassenger() instanceof Player || this.aiPiloted;
        // 所有离机都统一走服务端 DismountIntent（AircraftDismount）：
        // 只要「这一 tick 没驾驶员、上一 tick 有」，就做一次统一收尾。
        if (this.lastPilot != null && !piloted) {
            this.onPilotLeft(this.lastPilot);
        }
        if (piloted && this.lastPilot == null) {
            // 重新上机：立即停止离机速度衰减
            AircraftDismount.clearSpeedFade(this);
        }
        this.lastPilot = this.getControllingPassenger();

        // ---- 着陆驻机：无人 + 贴地 + 基本静止 → 锁定，停掉无人物理 ----
        this.tickGroundPark(piloted);

        if (!piloted && this.parkHoldTicks > 0) {
            // 下机末态等待：高延迟下客户端还会继续发几帧末态，先保持离机位置/姿态，
            // 不跑无人物理。否则中间帧到达时会把已经前进过的机体往回拽 = B-2 的回响。
            // 最终末态（VehicleParkPayload.finalState）到达会把 parkHoldTicks 清零并解冻；
            // 超时自动解冻，避免报文丢失时永久冻结。
            this.parkHoldTicks--;
            if (this.parkHoldTicks <= 0) {
                this.parkHoldArmed = false;
            }
        } else if (this.parked) {
            // 着陆停稳：不再积分气动/位移，位置保持锁定
            this.velocity = Vec3.ZERO;
            this.setDeltaMovement(Vec3.ZERO);
        } else {
            float throttle = piloted ? this.inputThrottle : 0.0F;
            float steer = piloted ? this.inputSteer : 0.0F;
            float collective = piloted ? this.inputCollective : 0.0F;
            this.flightStep(throttle, steer, collective);

            // ---- 位置权威分流（三态，不是两态）----
            //   玩家驾驶：位置由客户端载具包同步，服务端只跑 step 拿速度/碰撞；
            //   AI 驾驶：没有客户端可同步，服务端必须自己落位移（与无人物理同一条
            //            move 通道，但不做速度衰减 —— 它还要飞）；
            //   无人：先按 smoothstep 衰减水平速度，再自然放下。
            if (this.aiPiloted && this.level().isLoaded(this.blockPosition())) {
                Vec3 motion = this.desiredMotion();
                this.vyBeforeMove = this.velocity.y;
                this.setDeltaMovement(motion);
                this.move(MoverType.SELF, motion);
                this.afterMove(false);
            } else if (!piloted && this.level().isLoaded(this.blockPosition())) {
                // 无人：水平速度先按 smoothstep 平滑衰减（垂直仍由气动/重力积分），
                // 再让服务端把飞机自然放下来（悬停的直升机失去动力、固定翼失速坠落）。
                this.velocity = AircraftDismount.applySpeedFade(this, this.velocity);
                // 有人驾驶时位置完全由客户端载具包同步，服务端不做任何位置回退；
                // 回退只会把服务端副本拽到落后位置，下机后再被观测到 = 机体瞬移。
                Vec3 motion = this.desiredMotion();
                this.vyBeforeMove = this.velocity.y;
                this.setDeltaMovement(motion);
                this.move(MoverType.SELF, motion);
                this.afterMove(false);
            }
        }

        if (piloted) {
            this.serverImpactSweep();
        }
        this.tickResources();
        this.weaponTick();
        this.pushSync();
        this.pendingAction = AircraftControlPayload.ACT_NONE;
    }

    /**
     * 每秒结算一次燃油/电力消耗。
     *
     * <p>只看转速不看「有没有人坐」：熄火停放的飞机不会掉油，
     * 而旋翼/发动机还在转（无人滑翔、下机未停稳）仍会继续耗油。
     * AI 演示机不耗油（否则飞 15 分钟就断油掉下来）。
     */
    private void tickResources() {
        if (this.aiPiloted
                || this.level().getGameTime() % 20L != 0L || this.rpmLocal <= 0.02F) {
            return;
        }
        float load = Mth.clamp(this.rpmLocal, 0.0F, 1.0F);
        VehicleResources.burn(this,
                this.fuelBurnPerSecond(load), this.energyDrainPerSecond(load));
    }

    /**
     * 着陆驻机判定（服务端，每 tick；与 F-14 / J-20 同构）。
     *
     * <p>无人机体踩在方块上且连续 {@value #GROUND_REST_TICKS} tick 基本静止后锁定：
     * 速度清零、无人物理停止、离机速度衰减取消，并<b>广播一次最终位置</b>。
     *
     * <p>为什么必须锁定：无人物理每 tick 仍在跑 {@link #flightStep} 与 {@link #move}，
     * 落地后哪怕只有厘米级残余位移，客户端（只按原版增量包跟随、有位移才发）也可能
     * 在离机预测结束的窗口里丢掉最后几帧 —— 表现为<b>着陆完成后服务端坐标与客户端
     * 坐标对不上</b>。锁定后坐标不再变化，再用 teleport 包对齐一次即可保证两端一致。
     */
    private void tickGroundPark(boolean piloted) {
        if (piloted) {
            this.parked = false;
            this.groundRestTicks = 0;
            return;
        }
        // 驻机冻结窗口内不判定：此时机体位置本来就不可信（等客户端最终末态）
        if (this.parked || this.parkHoldTicks > 0) {
            return;
        }
        boolean settled = this.onSolidGround()
                && Math.hypot(this.velocity.x, this.velocity.z) < GROUND_REST_SPEED
                && Math.abs(this.velocity.y) < 0.08D;
        if (!settled) {
            this.groundRestTicks = 0;
            return;
        }
        if (++this.groundRestTicks < GROUND_REST_TICKS) {
            return;
        }
        this.parked = true;
        this.velocity = Vec3.ZERO;
        this.setDeltaMovement(Vec3.ZERO);
        this.power = 0.0F;
        this.rpmLocal = 0.0F;
        AircraftDismount.clearSpeedFade(this);
        AircraftDismount.forceClientSync(this);
    }

    /** 位移后的公共收尾：落地归零垂直速度、硬着陆/水平撞击结算。 */
    protected void afterMove(boolean clientSide) {
        boolean ground = this.onSolidGround();
        if (ground && this.velocity.y < 0.0D) {
            double landing = -this.vyBeforeMove;
            this.velocity = new Vec3(this.velocity.x, 0.0D, this.velocity.z);
            if (landing > this.hardLandingThreshold()) {
                if (clientSide) {
                    this.onImpactFx(landing, true);
                } else {
                    this.applyImpact(landing, true, null);
                }
            }
        }
        // 水平撞击：客户端本地 move() 被地形挡住。服务端在有人驾驶时不跑 move()，
        // 拿不到这个标志，所以客户端上报（见 AircraftControlPayload.ACT_IMPACT）。
        double horizontal = Math.hypot(this.velocity.x, this.velocity.z);
        if (this.horizontalCollision && horizontal > IMPACT_MIN_SPEED) {
            this.velocity = new Vec3(this.velocity.x * 0.12D, this.velocity.y * 0.4D,
                    this.velocity.z * 0.12D);
            if (clientSide) {
                if (this.canReportImpact()) {
                    // 不再截断到 1.0：服务端把 collective 钳到 2.0，截断会让
                    // 「满速撞山」被压缩成 91 点伤害（AH-64 260 血 / B-2 420 血
                    // 都炸不掉），这正是「撞地形不爆炸」的直接原因。
                    this.pendingImpact = (float) Math.min(2.0D, horizontal);
                    this.markImpactReported();
                    this.onImpactFx(horizontal, false);
                }
            } else {
                this.applyImpact(horizontal, false, null);
            }
        }
    }

    /** 取出并清空「本 tick 待上报的撞击速度」（客户端 → 服务端）。 */
    public float consumePendingImpact() {
        float v = this.pendingImpact;
        this.pendingImpact = 0.0F;
        return v;
    }

    /**
     * 服务端兜底：按速度矢量扫掠方块，判定「撞山 / 撞墙」。
     *
     * <p>有人驾驶时服务端<b>不跑 {@code move()}</b>，{@code horizontalCollision} 永远是
     * false，撞击完全依赖客户端的 {@code ACT_IMPACT} 报文。丢一帧报文（或者客户端
     * 恰好没被方块挡住，比如机体从方块边缘擦过）就等于「撞了没事」。这里用一次
     * raycast 兜底：成本 1 次/ tick，只在高速且离上次结算 20 tick 以上时才做。
     *
     * <p>与 J-20 的 {@code detectAndResolveCollisions} 同一套语义（bbox 中心沿速度
     * 矢量前伸 {@link #NOSE_REACH}），只是简化到「撞到就按当前速度结算」。
     */
    private void serverImpactSweep() {
        double speed = this.velocity.length();
        if (speed < 0.5D || this.onSolidGround()) {
            return;
        }
        if (this.tickCount - this.lastImpactTick < 20) {
            return;   // 刚结算过（客户端报文或上一次扫掠）
        }
        Vec3 from = this.getBoundingBox().getCenter();
        Vec3 to = from.add(this.velocity.scale(1.0D + NOSE_REACH / speed));
        BlockHitResult hit = this.level().clip(new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
        if (hit.getType() == HitResult.Type.BLOCK
                && hit.getLocation().distanceTo(from) <= speed + NOSE_REACH) {
            this.applyImpact(speed, false, hit.getLocation());
        }
    }

    /**
     * 本端是否允许改写实体 yaw。
     *
     * <p><b>有人驾驶时服务端必须返回 false</b>：航向已经由客户端的
     * {@code ServerboundMoveVehiclePacket} 同步上来，服务端若再积分一次，实体追踪包会把
     * 这个「多走一步」的角度回传给客户端；下一 tick 客户端在它基础上再走一步 —— 每 tick
     * 叠加一次，机身会越转越快（表现为原地打转、压着满坡度画圈、无法前进）。
     * 无人时服务端是唯一的积分者，必须返回 true。
     */
    protected boolean maySteerYaw() {
        return this.level().isClientSide || !(this.getControllingPassenger() instanceof Player);
    }

    /** 角度步进（自动走最短弧）。 */
    protected static float stepAngle(float current, float target, float maxStep) {
        return current + Mth.clamp(Mth.wrapDegrees(target - current), -maxStep, maxStep);
    }

    /** 双精度数值逼近（功率、转速这类 0..1 的标量）。 */
    protected static double approach(double value, double target, double step) {
        if (value < target) {
            return Math.min(value + step, target);
        }
        return Math.max(value - step, target);
    }

    /** 硬着陆开始结算伤害的下沉速度（格/tick）。 */
    protected double hardLandingThreshold() {
        return 0.45D;
    }

    /** 期望位移向量 = 速度矢量。 */
    protected Vec3 desiredMotion() {
        return this.velocity;
    }

    /**
     * 机体前向单位向量（含俯仰）。
     *
     * <p>与渲染器的 {@code Y(180°−yaw)·X(pitch)·Z(roll)} 同序推导：
     * 先滚转、再俯仰、最后偏航。姿态顺序写反（例如先俯仰再绕机体纵轴滚转）会让
     * 大俯仰角下的滚转看起来像偏航，升力方向也会算歪。
     */
    // ---------------------------------------------------------------- 雷达签名

    @Override
    public StealthState stealth() {
        if (this.stealthState == null) {
            this.stealthState = new StealthState(this.baseRcsForRadar(), false);
        }
        return this.stealthState;
    }

    /**
     * 机体方向性 RCS：基类按「均匀反射体」处理（旋翼、无方向性数据的机型）。
     *
     * <p>有实测/设定数据的机型覆写本方法给出三向值 —— B-2 的飞翼是 0.05 / 0.45 / 1.0，
     * 侧向与后向的关系与战斗机完全相反，靠基类的标量无法表达。
     */
    @Override
    public RcsProfile rcsProfile() {
        return RcsProfile.uniform(this.baseRcsForRadar());
    }

    /** 基础 RCS：直升机旋翼反射强，飞翼小。子类可覆盖。 */
    protected float baseRcsForRadar() {
        return 8.0F;
    }

    @Override
    public Vec3 noseHorizontal() {
        Vec3 fwd = this.bodyForwardVector();
        double len = Math.hypot(fwd.x, fwd.z);
        if (len < 1.0E-4D) {
            double yawRad = Math.toRadians(this.getYRot());
            return new Vec3(-Math.sin(yawRad), 0.0D, Math.cos(yawRad));
        }
        return new Vec3(fwd.x / len, 0.0D, fwd.z / len);
    }

    @Override
    public float airspeed() {
        return (float) this.velocity.length();
    }

    public Vec3 bodyForwardVector() {
        double yawRad = Math.toRadians(this.getYRot());
        double p = Math.toRadians(this.pitchLocal);
        double cp = Math.cos(p);
        return new Vec3(-Math.sin(yawRad) * cp, Math.sin(p), Math.cos(yawRad) * cp);
    }

    /** 机体上方向（= 旋翼轴 / 升力方向），含俯仰与滚转。 */
    public Vec3 bodyUpVector() {
        return bodyUpAt(this.getYRot(), this.pitchLocal, this.rollLocal);
    }

    /**
     * 按 {@code partialTick} 插值的机体上方向。
     *
     * <p>第一人称座舱的「地平线横滚」必须和<b>渲染出来的机体姿态</b>一致：
     * 用当前 tick 的姿态会在 60fps 下比模型快/慢半帧，横滚看起来像在抖。
     * 这里与渲染器使用同一组插值角（yaw 用 {@link Mth#rotLerp}，pitch/roll 用
     * {@link #pitch(float)} / {@link #roll(float)}）。
     */
    public Vec3 bodyUpVector(float partialTick) {
        float yaw = Mth.rotLerp(partialTick, this.yRotO, this.getYRot());
        return bodyUpAt(yaw, this.pitch(partialTick), this.roll(partialTick));
    }

    /** 机体上方向（给定姿态角，度）。 */
    private static Vec3 bodyUpAt(float yaw, float pitch, float roll) {
        double a = Math.toRadians(180.0D - yaw);
        double p = Math.toRadians(pitch);
        double r = Math.toRadians(roll);
        double x = -Math.sin(r);
        double y = Math.cos(r) * Math.cos(p);
        double z = Math.cos(r) * Math.sin(p);
        double c = Math.cos(a);
        double s = Math.sin(a);
        return new Vec3(x * c + z * s, y, -x * s + z * c).normalize();
    }

    /**
     * 机体是否踩在实体方块上。
     *
     * <p>不用 {@code onGround()}：服务端在有人驾驶时不做 {@code move()}，碰撞标志不会
     * 刷新；这里按位置直接探一次，两端结果一致。
     *
     * <p><b>必须只查方块、不能走 {@code level.noCollision(AABB)}</b>：那个重载会把
     * <b>骑在舱内的驾驶员实体</b>也算作碰撞物 —— 只要有人驾驶，盒体永远和玩家相交，
     * 本方法恒返回 true。后果是飞行模型把「空中」当「地面」处理：W 的低头角被钳到
     * 1/4（−6°）、每 tick 还要乘 0.85 地面摩擦，前飞速度根本建立不起来。
     */
    public boolean onSolidGround() {
        return this.touchesBlocks(this.getBoundingBox().move(0.0D, -0.06D, 0.0D));
    }

    /** 盒体是否与任何<b>方块</b>碰撞形状相交（刻意忽略所有实体）。 */
    protected boolean touchesBlocks(AABB box) {
        for (net.minecraft.world.phys.shapes.VoxelShape ignored :
                this.level().getBlockCollisions(null, box)) {
            return true;
        }
        return false;
    }

    /** 把本地标量写进同步字段（服务端每 tick 一次）。 */
    private void pushSync() {
        this.entityData.set(DATA_HEALTH, this.health);
        this.entityData.set(DATA_RPM, this.rpmLocal);
        this.entityData.set(DATA_GEAR, this.gearLocal);
        this.entityData.set(DATA_BAY, this.bayLocal);
        this.entityData.set(DATA_PITCH, this.pitchLocal);
        this.entityData.set(DATA_ROLL, this.rollLocal);
        this.entityData.set(DATA_GUN_YAW, this.gunYawLocal);
        this.entityData.set(DATA_GUN_PITCH, this.gunPitchLocal);
        this.entityData.set(DATA_SHOT, this.shotSeqLocal);
        this.pushExtraSync();
    }

    /** 子类附加同步字段（弹药等），默认空。 */
    protected void pushExtraSync() {
    }

    // ---------------------------------------------------------------- 输入 / 动作

    /**
     * 服务端入口：接收驾驶员一帧输入。网络层已校验「发送者 == 当前驾驶员」。
     */
    public void applyControl(float throttle, float steer, float collective, byte action,
                             float aimYaw, float aimPitch) {
        this.inputThrottle = Mth.clamp(throttle, -1.0F, 1.0F);
        this.inputSteer = Mth.clamp(steer, -1.0F, 1.0F);
        this.inputCollective = Mth.clamp(collective, -1.0F, 1.0F);
        this.updateAim(aimYaw, aimPitch);
        switch (action) {
            case AircraftControlPayload.ACT_FIRE_PRIMARY,
                 AircraftControlPayload.ACT_FIRE_SECONDARY -> {
                if (this.acceptsPilotFire()) {
                    this.pendingAction = action;
                }
            }
            case AircraftControlPayload.ACT_TOGGLE_GEAR -> this.toggleGear();
            case AircraftControlPayload.ACT_TOGGLE_BAY -> this.toggleBay();
            case AircraftControlPayload.ACT_FLARE -> this.releaseFlare();
            case AircraftControlPayload.ACT_IMPACT -> this.applyImpact(
                    // collective 字段复用为撞击速度（见 AircraftControlPayload 注释）
                    Mth.clamp(Math.abs(collective), 0.0D, 2.0D), false, null);
            default -> {
            }
        }
    }

    /**
     * 驾驶员的开火动作是否生效。
     *
     * <p>双座机把武器操作权交给武器官后，驾驶员的 FIRE 动作必须被丢弃：
     * 两人抢同一门炮时，炮塔跟着武器官的视线、却由驾驶员的按键触发，
     * 会出现「炮口指着 A、子弹打向 B」的错位。
     */
    protected boolean acceptsPilotFire() {
        return true;
    }

    /** 机炮解算基准（子类按需实现）。 */
    protected void updateAim(float aimYaw, float aimPitch) {
        this.aimYawWorld = aimYaw;
        this.aimPitchWorld = aimPitch;
    }

    protected void toggleGear() {
    }

    protected void toggleBay() {
    }

    /**
     * 热诱弹投放（驾驶员入口）。
     *
     * <p>默认空实现：只有携带干扰弹的机型（AH-64）覆盖它。武器官走
     * {@code Ah64Entity.applyGunControl} 的同名动作，两条入口最终进同一个波次状态机。
     */
    protected void releaseFlare() {
    }

    /**
     * 离机统一收尾（所有离机路径共用）。
     *
     * <p>只做四件事：清输入、记录「刚下机的驾驶员」（驻机报文合法性凭据）、
     * 地面离机时关车并按 smoothstep 平滑衰减速度/总距、把「还卡在机体里」的乘员摆到外侧。
     * 离机本身由 {@code AircraftDismount} 在服务端执行；玩家此时已在机体外，
     * 不会再被摆第二次 —— 这正是之前「模型/玩家连瞬移两下」的来源。
     */
    private void onPilotLeft(Entity former) {
        this.inputThrottle = 0.0F;
        this.inputSteer = 0.0F;
        this.inputCollective = 0.0F;
        if (former instanceof Player p) {
            // removePassenger 通常已经记录过；这里兜底（异常路径 / 残留乘客清理）
            this.lastExPilot = p;
            this.lastExPilotTick = this.tickCount;
        }
        // 地面离机 = 驻机：关车（总距/转速归零），但速度不再瞬间清零 ——
        // 交给 AircraftDismount 的 smoothstep 水平衰减 + 地面阻力平滑停下。
        // 空中离机同样保留速度，由无人物理自然坠落。
        if (this.onSolidGround()) {
            this.power = 0.0F;
            this.rpmLocal = 0.0F;
        }
        AircraftDismount.beginSpeedFadeIfAbsent(this, this.velocity);
        // 兜底布防：正常路径已在 removePassenger 里布防；这里只防止异常路径漏掉。
        // 已布防时绝不能重新计时（dismount() 与 serverTick 都会调用本方法）；
        // 异常离机（掉线/被移除）也不布防 —— 对方不会再回传末态，布防只会白等 40 tick。
        if (former instanceof Player && !this.parkHoldArmed && !isAbnormalDismount(former)) {
            this.parkHoldTicks = PARK_HOLD_TICKS;
            this.parkHoldArmed = true;
        }
        if (former instanceof LivingEntity living && !living.isRemoved()
                && living.getVehicle() == null
                && this.getBoundingBox().inflate(0.75D).contains(living.position())) {
            this.placeBeside(living, this.isFlying());
        }
    }

    /**
     * 乘客是否属于「不会再回传末态」的异常离机：掉线、实体移除、死亡。
     *
     * <p>正常下机由客户端发 DismountIntent + 最终末态报文；异常路径没有这些包，
     * 若仍布防 {@link #parkHoldTicks} 冻结窗，载具会原地悬停到超时（40 tick）
     * 才开始无人物理 —— 空中掉线表现为「飞机在空中定住 2 秒再掉」。
     */
    private static boolean isAbnormalDismount(Entity passenger) {
        if (passenger.isRemoved() || !passenger.isAlive()) {
            return true;
        }
        return passenger instanceof ServerPlayer sp && sp.hasDisconnected();
    }

    /**
     * 把乘员摆到机体外。
     *
     * <p>地面离机优先放右侧（被方块占住退左侧、再退整机上方）；空中离机优先放到
     * <b>整机可视包络上方</b> —— B-2 翼展 22 格、AH-64 旋翼 11 格，只按碰撞箱摆到侧面
     * 会把人放进机翼/桨盘内部，第三人称相机会被模型表面反复扫过，观感就是「机体回响/残影」。
     */
    private void placeBeside(LivingEntity mover, boolean airborne) {
        Vec3 right = this.rightVector();
        double side = this.getBbWidth() * 0.5D + 1.0D;
        // 地面停放时落在地面（实体原点即地面），空中离机落在座位高度
        double height = airborne ? this.seatY() + 0.1D : 0.0D;
        // 整机可视包络（B-2 翼展 22 格、AH-64 旋翼 11 格）远大于碰撞箱：
        // 空中离机若只按碰撞箱摆到侧面，玩家会落进机翼/桨盘内部，第三人称相机
        // 随后被模型表面反复扫过，观感就是「机体延迟回响/残影」。空中优先摆到整机上方。
        double top = Math.max(this.getBbHeight(),
                this.getBoundingBoxForCulling().maxY - this.getY()) + 0.6D;
        Vec3 spotRight = this.position().add(right.scale(side)).add(0.0D, height, 0.0D);
        Vec3 spotLeft = this.position().add(right.scale(-side)).add(0.0D, height, 0.0D);
        Vec3 spotAbove = this.position().add(0.0D, top, 0.0D);
        Vec3[] spots = airborne
                ? new Vec3[]{spotAbove, spotRight, spotLeft}
                : new Vec3[]{spotRight, spotLeft, spotAbove};
        for (Vec3 spot : spots) {
            AABB probe = mover.getBoundingBox().move(
                    spot.x - mover.getX(), spot.y - mover.getY(), spot.z - mover.getZ());
            if (this.touchesBlocks(probe)) {
                continue;
            }
            mover.teleportTo(spot.x, spot.y, spot.z);
            if (airborne) {
                mover.setDeltaMovement(0.0D, -0.08D, 0.0D);
            }
            return;
        }
    }

    /**
     * 上机：清理残留乘客 + 绕过原版 60 tick 上机冷却。
     *
     * <p>{@code Entity.boardingCooldown} 是 protected，外部改不了；它由
     * {@code removePassenger} 在每次下车时置 60 —— 表现为「刚下车立刻再上车没反应」。
     * 用 {@code startRiding(this, true)}（force）跳过该冷却与 canAddPassenger 检查；
     * 空位判断上面已经做过，不会出现两人同乘。
     */
    protected InteractionResult tryBoard(Player player) {
        if (this.isServiceLocked()) {
            player.displayClientMessage(Component.translatable(
                    "entity.chinas-heavy-duty-steel-vehicles.service_lock"), true);
            return InteractionResult.FAIL;
        }
        this.pruneStalePassengers();
        int seat = this.pickBoardingSeat(player);
        if (seat < 0) {
            return InteractionResult.PASS;
        }
        if (!player.startRiding(this, true)) {
            return InteractionResult.FAIL;
        }
        // addPassenger 会在驾驶位空着时把新乘员提成驾驶员；明确选副驾驶位时要撤销。
        if (seat == 0) {
            this.setPilot(player);
        } else if (this.isPilot(player)) {
            this.setPilot(null);
        }
        // 新乘员上机：取消上一轮离机的末态等待，恢复正常驾驶物理
        this.parkHoldTicks = 0;
        this.parkHoldArmed = false;
        if (this.seatCount() > 1) {
            player.displayClientMessage(Component.literal(
                    seat == 0 ? "已入座驾驶位" : "已入座武器官位"), true);
        }
        return InteractionResult.CONSUME;
    }

    /**
     * 第 {@code seat} 号座位相对机体原点的偏移（已含俯仰/滚转）。
     *
     * <p>基类只有一个座位；多座机覆写本方法补上其余座位。{@link #positionRider}
     * 与「瞄准选座」共用这一份坐标，避免两处各写一套偏移后对不上。
     */
    protected Vec3 seatOffset(int seat) {
        return this.bodyOffset(0.0D, this.seatY(), -this.seatForward());
    }

    /** 第 {@code seat} 号座位的世界坐标。 */
    public Vec3 seatWorldPos(int seat) {
        Vec3 off = this.seatOffset(seat);
        return new Vec3(this.getX() + off.x, this.getY() + off.y, this.getZ() + off.z);
    }

    /**
     * 视线正对哪个座位：返回座位号，-1 = 没瞄准任何一个。
     *
     * <p>用「点到视线射线的垂距」判断，而不是「射线打到哪个碰撞箱」：
     * Minecraft 实体只有<b>一个</b> AABB，没法给座位各挂一个碰撞箱（那是末影龙那种
     * 多部件实体，要另建实体类型、逐 tick 跟随、存档与同步都得另做）。而本机两个座位
     * 在机头方向 3.24 / 4.5 格处、<b>都在 3.6³ 碰撞箱之外</b>，按命中点分座并不可靠。
     * 视线垂距不需要额外实体，且瞄准哪个座位就是哪个，容差可以随距离缩放。
     */
    protected int seatUnderCrosshair(Player player) {
        int n = this.seatCount();
        if (n <= 1) {
            return -1;
        }
        Vec3 eye = player.getEyePosition();
        Vec3 dir = player.getViewVector(1.0F);
        if (dir.lengthSqr() < 1.0E-6D) {
            return -1;
        }
        dir = dir.normalize();
        double bestPerp = Double.MAX_VALUE;
        int best = -1;
        for (int i = 0; i < n; i++) {
            Vec3 to = this.seatWorldPos(i).subtract(eye);
            double along = to.dot(dir);
            if (along <= 0.0D) {
                continue;
            }
            double perp = to.subtract(dir.scale(along)).length();
            // 容差随距离放大：3 格处 ±0.75 格，远处也不会因为手抖就选不中
            double tolerance = Math.max(0.45D, along * 0.25D);
            if (perp <= tolerance && perp < bestPerp) {
                bestPerp = perp;
                best = i;
            }
        }
        return best;
    }

    /**
     * 选座：返回要坐的座位号（0 = 驾驶位，1 = 副驾驶/武器官位），-1 = 上不了机。
     *
     * <p>优先级：
     * <ol>
     *   <li><b>瞄准哪个座位就坐哪个</b>——右键时视线的垂距决定，最直观；</li>
     *   <li>瞄不准（比如站在正侧面）时：驾驶位空着就坐驾驶位，否则坐副驾驶位；</li>
     *   <li>想坐的座位已被占 → 自动换另一个空位，不会把正在飞的人挤下来；</li>
     *   <li>两个座位都占满 → -1，右键继续走别的交互（比如开舱门）。</li>
     * </ol>
     *
     * <p>上机后想换位不用再上下来：坐在机上滚动鼠标滚轮即可（见
     * {@code Ah64Entity#requestSeatSwitch}，带 2 秒冷却）。
     */
    private int pickBoardingSeat(Player player) {
        int pilotTaken = this.getControllingPassenger() != null ? 1 : 0;
        int coPilotTaken = this.getPassengers().size() - pilotTaken;
        boolean pilotFree = pilotTaken == 0;
        boolean coPilotFree = coPilotTaken == 0;

        int aimed = this.seatUnderCrosshair(player);
        if ((aimed == 0 && pilotFree) || (aimed == 1 && coPilotFree)) {
            return aimed;
        }
        if (pilotFree) {
            return 0;
        }
        return coPilotFree ? 1 : -1;
    }

    /**
     * 清理「乘客表里有记录、但对方已经不在本机车上」的残留项。
     *
     * <p>必须用 {@code removePassenger(passenger)} 而不是 {@code ejectPassengers()}：
     * 后者的实现是遍历并调用 {@code passenger.stopRiding()}，而残留乘客的
     * {@code vehicle} 已经是 null，{@code stopRiding()} 直接 return —— 列表项根本删不掉。
     */
    private void pruneStalePassengers() {
        if (this.level().isClientSide || this.getPassengers().isEmpty()) {
            return;
        }
        for (Entity passenger : List.copyOf(this.getPassengers())) {
            if (passenger.isRemoved() || passenger.getVehicle() != this) {
                this.removePassenger(passenger);
            }
        }
    }

    protected void status(String text) {
        if (this.getControllingPassenger() instanceof Player p) {
            p.displayClientMessage(Component.literal(text), true);
        }
    }

    // ---------------------------------------------------------------- 撞击 / 伤害

    /**
     * 结算一次撞击。
     *
     * <p><b>致命阈值</b>：旧实现只有「按速度线性扣血」，且客户端上报的速度被
     * {@code min(1.0)} 截断 → 单次撞击最多 91 点，而 AH-64 机体 260 点、B-2 420 点，
     * 于是<b>满速撞山只会掉三分之一血、机体弹开继续飞</b>（游戏内表现就是
     * 「撞地形不爆炸」）。现在高于 {@link #fatalImpactSpeed()} 的撞击直接解体，
     * 低于阈值的擦撞仍按速度线性结算。
     *
     * @param magnitude 撞击速度（格/tick）
     * @param vertical  true = 垂直硬着陆
     * @param at        撞击点（null = 用本机位置）
     */
    public void applyImpact(double magnitude, boolean vertical, Vec3 at) {
        if (this.level().isClientSide || this.isRemoved() || this.spawnGraceTicks > 0) {
            return;
        }
        Vec3 p = at != null ? at : this.position().add(0.0D, this.getBbHeight() * 0.5D, 0.0D);
        this.lastImpactTick = this.tickCount;
        // 猛撞解体：阈值按「该机型自身巡航速度」缩放，避免直升机被同一条绝对
        // 阈值豁免（旧实现下 AH-64 永远撞不炸）。
        if (magnitude >= this.fatalImpactSpeed()) {
            this.velocity = Vec3.ZERO;
            this.setHealth(0.0F);
            if (this.level() instanceof ServerLevel sl) {
                sl.sendParticles(ParticleTypes.EXPLOSION_EMITTER, p.x, p.y, p.z,
                        1, 0.0D, 0.0D, 0.0D, 0.0D);
            }
            this.destroyAircraft();
            return;
        }
        float dmg = this.impactDamage(magnitude, vertical);
        if (dmg <= 0.0F) {
            return;
        }
        if (!vertical) {
            // 水平撞击后两端都要掉速：与客户端 afterMove 的口径<b>完全一致</b>
            // （水平 ×0.12、垂直 ×0.4），否则服务端 HUD/姿态还按别的速度算，
            // 和客户端看到的对不上（旧实现整体 scale(0.15) 与客户端 0.12/0.4
            // 不匹配，两端表现发散）。
            this.velocity = new Vec3(this.velocity.x * 0.12D, this.velocity.y * 0.4D,
                    this.velocity.z * 0.12D);
        }
        this.setHealth(this.health() - dmg);
        if (this.level() instanceof ServerLevel sl) {
            sl.sendParticles(ParticleTypes.CRIT, p.x, p.y, p.z, 12, 0.6D, 0.4D, 0.6D, 0.25D);
            sl.playSound(null, p.x, p.y, p.z, SoundEvents.ANVIL_LAND,
                    SoundSource.NEUTRAL, 1.0F, 0.55F);
        }
        if (this.health() <= 0.0F) {
            this.destroyAircraft();
        }
    }

    /**
     * 致命撞击速度（格/tick）。
     *
     * <p>默认 1.35（约 27 m/s）：低于此值算擦撞，高于此值机体直接解体。B-2 巡航
     * 上限只有 1.50，覆盖为 1.30 —— 满速撞山必毁；AH-64 巡航 0.5~0.7 达不到阈值，
     * 撞墙只按线性伤害结算（直升机抗坠毁，符合直觉）。
     */
    protected double fatalImpactSpeed() {
        return 1.35D;
    }

    /** 撞击速度 → 伤害。子类可覆盖（轰炸机更抗撞）。 */
    protected float impactDamage(double magnitude, boolean vertical) {
        double tol = vertical ? 0.40D : 0.30D;
        double scale = vertical ? 190.0D : 130.0D;
        return (float) Math.max(0.0D, magnitude - tol) * (float) scale;
    }

    /** 摧毁：弹出乘员 → 进入 15 秒残骸燃烧（{@link WreckFx}）→ 最终爆炸粒子并移除。 */
    protected void destroyAircraft() {
        if (this.level().isClientSide) {
            this.discard();
            return;
        }
        this.ejectPassengers();
        // 不再立即爆炸/移除：模型保留燃烧，末段爆炸由 WreckFx 在第 300 tick 结算
        WreckFx.begin(this);
    }

    /**
     * 原版伤害入口，过滤链与 {@link J20Entity#hurt} 同源：
     * <ol>
     *   <li>客户端 / 已移除 / 非正伤害 / 出生保护（{@link #SPAWN_GRACE_TICKS}）；</li>
     *   <li><b>自家弹药爆炸豁免</b>：本机发射的火箭 / 航弹 / 导弹低空引爆时波及
     *       自己——倒射火箭、贴地投弹属于正常战术动作，不该炸掉自己的载具
     *       （敌方弹药照常结算）；</li>
     *   <li>己方驾驶员（乘客）的近战 / 抛射物误伤；</li>
     *   <li><b>同 tick 同源去重</b>：同一爆炸实体的多重接触回调只结算一次
     *       （不同来源的齐射仍各自结算——多弹同时命中是合法战术）。</li>
     * </ol>
     */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (this.level().isClientSide || this.isRemoved() || amount <= 0.0F) {
            return false;
        }
        // 残骸：已经烧毁的机体不再吃任何伤害（等 WreckFx 15 s 后爆炸移除）
        if (WreckFx.isWrecked(this)) {
            return false;
        }
        // ---- 创造模式：玩家直接攻击（左键 / 近战）一击摧毁 ----
        // 必须排在出生保护之前：出生护盾是给生存模式防「刚落地就被打爆」的，
        // 创造模式玩家显然不该被它挡住。也不经 {@link #damage}（那里同样有护盾与
        // 最小伤害过滤），直接归零 + 走销毁流程。
        if (isCreativeDirectAttack(source)) {
            this.setHealth(0.0F);
            this.destroyAircraft();
            return true;
        }
        if (this.spawnGraceTicks > 0) {
            return false;
        }
        if (this.isOwnOrdnanceBlast(source)) {
            return false;
        }
        if (source.getEntity() instanceof Player shooter
                && shooter.isPassengerOfSameVehicle(this)) {
            return false;
        }
        Entity direct = source.getDirectEntity();
        if (this.tickCount == this.lastHurtTick && direct == this.lastHurtDirect) {
            return false;
        }
        this.lastHurtTick = this.tickCount;
        this.lastHurtDirect = direct;
        this.setHealth(this.health() - amount);
        if (this.health() <= 0.0F) {
            this.destroyAircraft();
        }
        return true;
    }

    /**
     * 伤害源是否为<b>创造模式玩家的直接攻击</b>（近战 / 左键）。
     *
     * <h2>为什么需要单独的判据</h2>
     * 原版创造模式玩家的攻击力仍是 {@code ATTACK_DAMAGE} 属性值（空手 1.0），
     * 打 250~320 血的飞机要打几百下 —— 与「创造模式可以随便拆」的直觉不符。
     * 这里把「创造模式玩家的直接攻击」识别为一次性摧毁。
     *
     * <h2>为什么必须排除弹药</h2>
     * 创造模式玩家发射的导弹 / 火箭 / 航弹，其 {@code source.getEntity()} 同样是
     * 那名玩家 —— 若不排除，就会出现「创造模式打出的导弹反而不能一次炸毁目标」
     * 或「弹丸伤害被跳过」的语义混乱。弹药仍走常规爆炸结算。
     *
     * <p>这是 {@code static} 工具而不是抽象方法：J-20（{@code LivingEntity}）与
     * F-14（纯 {@code Entity}）不共享继承链，三者只能共用静态判据。
     */
    public static boolean isCreativeDirectAttack(DamageSource source) {
        Entity direct = source.getDirectEntity();
        if (direct instanceof AircraftMissileEntity || direct instanceof AircraftRocketEntity
                || direct instanceof GravityBombEntity || direct instanceof IcbmMissileEntity
                || direct instanceof F14GunBulletEntity) {
            return false;
        }
        return source.getEntity() instanceof Player player && player.getAbilities().instabuild;
    }

    /** 伤害源是否为本机发射的弹药（owner 指向本机）的爆炸。 */
    private boolean isOwnOrdnanceBlast(DamageSource source) {
        Entity direct = source.getDirectEntity();
        if (direct instanceof AircraftRocketEntity rocket) {
            return rocket.ownerEntity() == this;
        }
        if (direct instanceof GravityBombEntity bomb) {
            return bomb.ownerEntity() == this;
        }
        if (direct instanceof AircraftMissileEntity missile) {
            return missile.ownerEntity() == this;
        }
        return false;
    }

    @Override
    public boolean isPickable() {
        return true;
    }

    @Override
    public boolean canBeCollidedWith() {
        return true;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public void push(Entity entity) {
        // 重型航空器不被实体推动
    }

    // ---------------------------------------------------------------- 下机末态同步（驻机）

    /**
     * 服务端：最近一位驾驶员是否可以把「末态」交给本机。
     *
     * <p>两种合法时机：
     * <ul>
     *   <li>玩家仍在本机驾驶 —— 客户端把驻机报文排在 {@code ACT_DISMOUNT} 之前，
     *       服务端先采纳末态，再执行离机与落点，机体和玩家都从正确位置开始；</li>
     *   <li>玩家刚离机（{@link #removePassenger} 记录，40 tick 内）—— 覆盖报文晚到、
     *       或离机由其他路径触发的情况。</li>
     * </ul>
     * 其他人已上机时旧驾驶员不再有资格，防止旧报文把载具拽走。
     */
    public boolean canAdoptParkFrom(Player player) {
        if (this.level().isClientSide || this.isRemoved()) {
            return false;
        }
        LivingEntity pilot = this.getControllingPassenger();
        if (pilot != null) {
            return pilot == player;
        }
        return player == this.lastExPilot
                && this.tickCount - this.lastExPilotTick <= PARK_ACCEPT_TICKS;
    }

    /**
     * 服务端：采纳客户端下机瞬间的权威末态（位置 + 姿态 + 速度）。
     *
     * <p>这是「载具停在玩家离开的位置」的唯一正确来源：客户端权威模式下服务端副本
     * 天然落后 1~2 tick，不能拿它作为无人物理的起点。
     *
     * <p>速度不瞬间清零：地面离机关车后按 smoothstep 在
     * {@link AircraftDismount#SPEED_FADE_TICKS} 内把水平速度平滑衰减到 15%
     * （{@link AircraftDismount#applySpeedFade}），避免「按一下 Shift 机体瞬间钉住」
     * 的断手感；空中离机同样走这条衰减，垂直速度留给气动/重力自然坠落。
     *
     * @param finalState true = 本轮离机的最后一帧，立即解冻无人物理；
     *                   false = 中间帧，只更新末态并给冻结窗口续期（见 {@link #parkHoldTicks}）
     */
    public void adoptParkState(double x, double y, double z,
                               float yaw, float pitch, float roll,
                               double vx, double vy, double vz,
                               boolean finalState) {
        if (this.level().isClientSide || this.isRemoved()) {
            return;
        }
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite(yaw) || !Float.isFinite(pitch) || !Float.isFinite(roll)
                || !Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)) {
            return;
        }
        this.setPos(x, y, z);
        this.setYRot(yaw);
        this.setYHeadRot(yaw);
        // 同步更新渲染插值基准，避免采纳瞬间朝向从旧值插值甩一圈
        this.yRotO = yaw;
        this.pitchLocal = Mth.clamp(pitch, -90.0F, 90.0F);
        this.rollLocal = Mth.clamp(roll, -180.0F, 180.0F);
        this.entityData.set(DATA_PITCH, this.pitchLocal);
        this.entityData.set(DATA_ROLL, this.rollLocal);

        // 采纳客户端末速度：空中/地面都保留，地面只关车；速度由
        // AircraftDismount 的 smoothstep 衰减 + 地面阻力平滑收敛，不再瞬间清零。
        this.velocity = new Vec3(vx, vy, vz);
        this.setDeltaMovement(this.velocity);
        if (this.getControllingPassenger() == null && this.onSolidGround()) {
            this.power = 0.0F;
            this.rpmLocal = 0.0F;
        }
        this.pendingImpact = 0.0F;

        // 下机后先冻结无人物理：高延迟下中间帧会晚到，若服务端已经积分过位移，
        // 旧位置会把机体往回拽（B-2 的「延迟回响」）。最终帧到达才解冻；
        // 中间帧只续期，超时则由服务端自行恢复物理。
        this.parkHoldTicks = finalState
                ? 0
                : Math.max(this.parkHoldTicks, PARK_HOLD_EXTEND);
    }

    /** 服务端：结束「等待最终末态」的冻结（最终帧到达或校验失败时调用）。 */
    public void endParkHold() {
        this.parkHoldTicks = 0;
        // parkHoldArmed 保持 true：本轮离机已布防过，避免 onPilotLeft 再次调用时重新冻结
    }

    /** 客户端：收到服务端对某条驻机报文的回执（见 {@link VehicleParkAckPayload}）。 */
    public void confirmPark(int seq, boolean accepted, double x, double y, double z) {
        if (!this.level().isClientSide || seq != this.parkAckSeq) {
            return;
        }
        // ack 是服务端→客户端流里的「采纳点」：它之前发出的滞后位置包都已经到齐，
        // 因此无论玩家是否已经下机，都可以安全解除驻机保护。
        // （仍在机上时不要 setPos：客户端本地预测才是权威，回执位置可能比它旧一 tick。）
        this.parkAckSeq = -1;
        this.parkGuardTicks = 0;
        if (accepted && !this.isLocalDriver()) {
            // 已离机：把机体钉回服务端采纳的末态，消除最后一帧的滞后
            this.setPos(x, y, z);
            this.xo = x;
            this.yo = y;
            this.zo = z;
        }
    }

    /** 客户端：本 tick 上报了驻机报文，记录序号；旧 ack 直接丢弃。 */
    public void expectParkAck(int seq) {
        this.parkAckSeq = seq;
        this.parkGuardTicks = PARK_GUARD_TICKS;
    }

    /** 客户端：离机完成 / 换乘时强制解除驻机保护（不改变机体位置）。 */
    public void clearParkGuard() {
        this.parkAckSeq = -1;
        this.parkGuardTicks = 0;
    }

    /**
     * 客户端：驻机保护 + 本地驾驶员的逐 tick 对账。
     *
     * <p>回执到达前丢弃服务端位置包 —— 这些包是在服务端采纳末态
     * <b>之前</b>发出的，直接应用会先把机体拽回旧位置，再被随后的正确位置弹回来。
     *
     * <p>本地驾驶员（位置权威）同样丢弃服务端回发的旧位置：服务端在有人驾驶时
     * 不跑 {@code move()}，它的位置只是客户端上报值晚 1~2 tick 的回声；每 tick
     * 写回本地就是「拉回→再前进」的橡皮筋/拖尾。真正的 {@code /tp} 由
     * {@link #absMoveTo} 的大偏差判据放行。
     */
    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot,
                       int steps, boolean teleport) {
        if (this.level().isClientSide && !teleport
                && (this.parkGuardTicks > 0 || this.isLocalDriver() || this.dismountPending)) {
            return;
        }
        if (teleport) {
            this.parkGuardTicks = 0;
        }
        super.lerpTo(x, y, z, yRot, xRot, steps, teleport);
    }

    /**
     * 服务端定位包（{@code ClientboundMoveVehiclePacket} → {@code absMoveTo}）。
     *
     * <p>本地驾驶员预测期间只接受「偏差超过强制传送阈值」的写入，其余一律丢弃：
     * 服务端对合法位移的回包与本地轨迹本该一致，差异只来自 tick 相位/网络抖动；
     * 把它写回本地会让渲染插值基准（{@code xo/yo/zo}）被清零，表现为一帧内瞬移。
     * 与 J-20 / F-14 的 {@code absMoveTo} 使用同一条 {@link PositionAuthority} 判据。
     */
    @Override
    public void absMoveTo(double x, double y, double z, float yRot, float xRot) {
        if (this.level().isClientSide
                && (this.parkGuardTicks > 0 || this.isLocalDriver() || this.dismountPending)) {
            double dx = x - this.getX();
            double dy = y - this.getY();
            double dz = z - this.getZ();
            double d2 = dx * dx + dy * dy + dz * dz;
            if (!PositionAuthority.isForcedTeleport(d2)) {
                return;
            }
        }
        super.absMoveTo(x, y, z, yRot, xRot);
    }

    /** 本地驾驶员预测期间忽略服务端速度包（否则预测速度被 1 tick 旧值覆盖 → 抖动）。 */
    @Override
    public void lerpMotion(double x, double y, double z) {
        if (this.level().isClientSide
                && (this.parkGuardTicks > 0 || this.isLocalDriver() || this.dismountPending)) {
            return;
        }
        super.lerpMotion(x, y, z);
    }

    /** 客户端撞击上报节流。 */
    protected boolean canReportImpact() {
        return this.impactReportCooldown <= 0;
    }

    protected void markImpactReported() {
        this.impactReportCooldown = IMPACT_REPORT_COOLDOWN;
    }

    protected void tickImpactCooldown() {
        if (this.impactReportCooldown > 0) {
            this.impactReportCooldown--;
        }
    }

    // ---------------------------------------------------------------- 乘员

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        // 手持燃油罐 / 电池：优先直接加注，不触发上机
        if (VehicleResources.tryHandRefuel(this, player, hand)) {
            return InteractionResult.sidedSuccess(this.level().isClientSide);
        }
        if (this.level().isClientSide) {
            return InteractionResult.SUCCESS;
        }
        return this.tryBoard(player);
    }

    @Override
    public LivingEntity getControllingPassenger() {
        int id = this.pilotId();
        if (id == 0) {
            return null;
        }
        // 只在乘客表里找：驾驶位归属以 {@link #DATA_PILOT} 为准，不看列表顺序。
        // 这样「飞行员下机、武器官仍留在机上」不会被误判成有人驾驶。
        for (Entity p : this.getPassengers()) {
            if (p.getId() == id) {
                return p instanceof LivingEntity living ? living : null;
            }
        }
        return null;
    }

    /** 驾驶位归属（实体 id，0 = 无人驾驶）。同步字段：客户端要据此把两名乘员分到不同座位。 */
    public int pilotId() {
        return this.entityData.get(DATA_PILOT);
    }

    /** 该乘员是否坐在驾驶位（不是「乘客表首位」）。 */
    public boolean isPilot(Entity e) {
        return e != null && this.pilotId() == e.getId();
    }

    /** 写入驾驶位归属（null = 无人驾驶）。子类换座时使用。 */
    protected void setPilot(Entity e) {
        this.entityData.set(DATA_PILOT, e == null ? 0 : e.getId());
    }

    /** 座位数：基类是单座机；双座机（AH-64）覆写为 2。 */
    protected int seatCount() {
        return 1;
    }

    /**
     * 在移除乘员的<b>那一刻</b>记录「刚下机的驾驶员」。
     *
     * <p>必须在 {@code super.removePassenger} 之前判断：此时乘客表里还有本人，
     * {@link #getControllingPassenger()} 仍返回他。{@link #onPilotLeft} 是在下一 tick
     * 才检测到的，若只靠它，驻机报文可能先到而被误拒。
     */
    @Override
    public void removePassenger(Entity passenger) {
        if (!this.level().isClientSide
                && passenger instanceof Player p
                && passenger == this.getControllingPassenger()) {
            this.lastExPilot = p;
            this.lastExPilotTick = this.tickCount;
            if (isAbnormalDismount(passenger)) {
                // 掉线 / 被移除 / 被传送的乘客不会再回传「最后一帧末态」。
                // 布防冻结窗只会让载具原地悬停到超时（40 tick），空中表现为
                // 「飞机在空中定住 2 秒才开始坠落」。直接清零进入无人物理；
                // parkHoldArmed 仍置位，防止 onPilotLeft 下一 tick 重新布防。
                this.parkHoldTicks = 0;
                this.parkHoldArmed = true;
            } else {
                // 正常下机：冻结无人物理，等客户端把「玩家看到的最后一帧」发来。
                // 必须在 removePassenger 里做：最终末态报文可能早于下一次 serverTick 到达。
                this.parkHoldTicks = PARK_HOLD_TICKS;
                this.parkHoldArmed = true;
            }
        }
        super.removePassenger(passenger);
        // 驾驶位乘客离机：清空归属。必须在 super 之后——基类的驻机判定用的是
        // 「离机者 == getControllingPassenger()」，提前清空会让判定拿不到人。
        if (!this.level().isClientSide && this.pilotId() == passenger.getId()) {
            this.setPilot(null);
        }
    }

    @Override
    protected boolean canAddPassenger(Entity passenger) {
        return !this.isServiceLocked() && this.getPassengers().size() < this.seatCount();
    }

    /**
     * 上机兜底：驾驶位空着时，第一个上机的人自动接管驾驶位。
     *
     * <p>覆盖两类非 {@link #tryBoard} 的上机路径：
     * <ul>
     *   <li>读档——乘客表随存档恢复，实体 id 会变，驾驶位归属必须重新指派，
     *       否则双座机读档后会变成「有人坐在机上却无人驾驶」；</li>
     *   <li>生物自己爬上机体。</li>
     * </ul>
     * 「Shift 明确坐副驾」由 {@link #tryBoard} 在 {@code startRiding} 之后把归属清掉，
     * 不会被这里提成驾驶员。
     */
    @Override
    protected void addPassenger(Entity passenger) {
        super.addPassenger(passenger);
        if (!this.level().isClientSide && this.pilotId() == 0) {
            this.setPilot(passenger);
        }
    }

    /**
     * 驾驶员落座点：按机体 yaw 旋转后放到座舱。座位偏移不随 yaw 旋转的话，
     * 转个弯玩家就飘到机外了。
     */
    @Override
    protected void positionRider(Entity passenger, Entity.MoveFunction moveFunction) {
        if (!this.hasPassenger(passenger)) {
            return;
        }
        // 座位偏移必须走完整机体变换（含俯仰/滚转）：只随 yaw 旋转的话，
        // 机头一压低，坐在机鼻处的驾驶员就会「飘」在机身外半空。
        Vec3 seat = this.seatOffset(0);
        moveFunction.accept(passenger,
                this.getX() + seat.x,
                this.getY() + seat.y,
                this.getZ() + seat.z);
    }

    // ---------------------------------------------------------------- NBT / 同步

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_HEALTH, this.maxHealth());
        this.entityData.define(DATA_PILOT, 0);
        this.entityData.define(DATA_RPM, 0.0F);
        this.entityData.define(DATA_GEAR, this.initialGear());
        this.entityData.define(DATA_BAY, 0.0F);
        this.entityData.define(DATA_PITCH, 0.0F);
        this.entityData.define(DATA_ROLL, 0.0F);
        this.entityData.define(DATA_GUN_YAW, 0.0F);
        this.entityData.define(DATA_GUN_PITCH, 0.0F);
        this.entityData.define(DATA_SHOT, 0);
        // 燃油 / 电力储量（同步字段；容量由子类常量给出）
        VehicleResources.define(this.entityData, this);
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        this.setHealth(tag.contains("Health") ? tag.getFloat("Health") : this.maxHealth());
        this.rpmLocal = tag.getFloat("Rpm");
        this.power = tag.getFloat("Power");
        this.gearLocal = tag.contains("Gear") ? tag.getFloat("Gear") : this.initialGear();
        this.bayLocal = tag.getFloat("Bay");
        VehicleResources.load(this, tag);
        chinese.steel.com.entity.ai.BotPilot.load(this, tag);
        if (tag.contains("Velocity")) {
            this.velocity = new Vec3(tag.getDouble("VelocityX"),
                    tag.getDouble("VelocityY"), tag.getDouble("VelocityZ"));
        }
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putFloat("Health", this.health());
        tag.putFloat("Rpm", this.rpmLocal);
        tag.putFloat("Power", this.power);
        tag.putFloat("Gear", this.gearLocal);
        tag.putFloat("Bay", this.bayLocal);
        VehicleResources.save(this, tag);
        chinese.steel.com.entity.ai.BotPilot.save(this, tag);
        tag.putDouble("VelocityX", this.velocity.x);
        tag.putDouble("VelocityY", this.velocity.y);
        tag.putDouble("VelocityZ", this.velocity.z);
    }

    @Override
    public void moveTo(double x, double y, double z, float yaw, float pitch) {
        super.moveTo(x, y, z, yaw, pitch);
        // 首帧朝向：客户端经生成包创建时不会自动同步前值，否则会从 0° 插值到放置角
        this.yRotO = yaw;
        this.xRotO = pitch;
    }

    // ---------------------------------------------------------------- 工具

    /** 机体 yaw 对应的世界前向单位向量。 */
    public Vec3 forwardVector() {
        double rad = Math.toRadians(this.getYRot());
        return new Vec3(-Math.sin(rad), 0.0D, Math.cos(rad));
    }

    /** 机体 yaw 对应的世界右向单位向量。 */
    protected Vec3 rightVector() {
        double rad = Math.toRadians(this.getYRot());
        return new Vec3(-Math.cos(rad), 0.0D, -Math.sin(rad));
    }

    /** 相对机体的目标偏航（−180..180，度）。 */
    protected float relativeYaw(float worldYaw) {
        return Mth.wrapDegrees(worldYaw - this.getYRot());
    }

    /**
     * 机体空间偏移 → 世界偏移（完整变换：偏航 → 俯仰 → 滚转，与渲染器同序）。
     *
     * <p>座位、炮口、旋翼桨毂等「长在机体上」的点都必须走这个变换：
     * 机头压低 25° 时，前座 3.4 格的驾驶员如果只随 yaw 旋转，会比座舱高出
     * 3.4 × sin25° ≈ 1.4 格，看起来就是「人飘在机身外」。
     */
    public Vec3 bodyOffset(double mx, double my, double mz) {
        return bodyOffsetAt(mx, my, mz, this.getYRot(), this.pitchLocal, this.rollLocal);
    }

    /**
     * 座舱眼位相对机体原点的偏移，按 {@code partialTick} 插值。
     *
     * <p>关键点：眼高不是「座位 + 世界竖直 Y」，而是<b>沿机体竖直轴</b>再加
     * {@code eyeHeight}。机体俯仰 32° 时两者相差约 0.86 格、滚转 32° 时约 0.86 格；
     * 第一人称若用世界竖直眼高，压坡度/压机头时相机就会在座舱里横向/纵向滑出去，
     * 看起来像「座舱在绕着相机转」。
     *
     * @param partialTick 帧间插值系数（0~1）
     * @param eyeHeight   眼睛相对脚底的高度（格），应传站立眼高，避免下机按 Shift
     *                    蹲下时相机突然下降
     */
    public Vec3 cockpitEyeOffset(float partialTick, double eyeHeight) {
        float yaw = Mth.rotLerp(partialTick, this.yRotO, this.getYRot());
        return bodyOffsetAt(0.0D, this.seatY() + eyeHeight, -this.seatForward(),
                yaw, this.pitch(partialTick), this.roll(partialTick));
    }

    /**
     * 座舱眼位的<b>当前 tick 姿态</b>版本（不插值）。
     *
     * <p>只用于上机/读档后的第一帧：此时 {@code yRotO} 可能尚未初始化（还是 0），
     * 若用插值版，眼位会在一帧里跑到机头另一侧。第一帧直接取当前姿态，
     * 下一帧起再回到插值版即可。
     */
    public Vec3 cockpitEyeOffsetCurrent(double eyeHeight) {
        return bodyOffsetAt(0.0D, this.seatY() + eyeHeight, -this.seatForward(),
                this.getYRot(), this.pitchLocal, this.rollLocal);
    }

    /** 机体空间偏移 → 世界偏移（给定姿态角，度）。 */
    private static Vec3 bodyOffsetAt(double mx, double my, double mz,
                                     float yaw, float pitch, float roll) {
        double a = Math.toRadians(180.0D - yaw);
        double p = Math.toRadians(pitch);
        double r = Math.toRadians(roll);
        // 滚转（绕机体纵轴 Z）
        double x1 = mx * Math.cos(r) - my * Math.sin(r);
        double y1 = mx * Math.sin(r) + my * Math.cos(r);
        double z1 = mz;
        // 俯仰（绕机体横轴 X）
        double y2 = y1 * Math.cos(p) - z1 * Math.sin(p);
        double z2 = y1 * Math.sin(p) + z1 * Math.cos(p);
        // 偏航（绕世界 Y）
        double c = Math.cos(a);
        double s = Math.sin(a);
        return new Vec3(x1 * c + z2 * s, y2, -x1 * s + z2 * c);
    }

    /**
     * 机体空间坐标 → 世界坐标（含姿态，见 {@link #bodyOffset}）。
     */
    public Vec3 modelToWorld(double mx, double my, double mz) {
        Vec3 off = this.bodyOffset(mx, my, mz);
        return new Vec3(this.getX() + off.x, this.getY() + off.y, this.getZ() + off.z);
    }
}
