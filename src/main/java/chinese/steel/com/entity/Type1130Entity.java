package chinese.steel.com.entity;

import chinese.steel.com.ballistics.BallisticParams;
import chinese.steel.com.ballistics.BallisticSolver;
import chinese.steel.com.net.CiwsOpenScreenPayload;
import chinese.steel.com.registry.IcbmRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.List;

/**
 * Type 1130 近防炮（11 管 30mm CIWS，可放置的自动防空炮）。
 *
 * 行为
 * - 工作模式（右键打开火控面板切换）：待机（默认，不索敌不开火）/ 手动（操作员骑乘，鼠标瞄准、左键开火，共用热量与过热链路）/ 自动（必须先在配置界面选目标类型与交战半径，
 * 掩码为 0 时服务端强制待机）；
 * - 搜索（自动）：每 5 tick 在配置交战半径内按掩码找目标（{@link Enemy} 生物 / 洲际导弹），并做视线遮挡检查；
 * - 回旋/俯仰：炮塔以 7°/tick 转向、炮组以 5°/tick 俯仰，带二阶提前量（目标速度 + 加速度，
 * 由位置差分估计；导弹助推段在加速、中段受重力弯弧、末段在转弯，纯线性外推会系统性
 * 落后好几格——表现为「一直开火但永远打不中」）。机动越猛交战窗口越短：外推不可信的
 * 远距只跟踪不开火，等目标进入可信包线；
 * - 射击：炮口方向与目标夹角 &lt; {@link #FIRE_CONE}° 才开火，每 {@link #FIRE_INTERVAL} tick 一发、火力不间断（旧版的点射停顿已移除），唯一的持续输出上限是热量：连续射击
 * ~59.5 s 触发过热锁，冷却 5 s 后恢复；
 * - 热管理：连续射击积热，到 {@link #HEAT_MAX} 强制停火，冷却到 {@link #HEAT_OVERHEAT_RESUME} 才恢复；火力不间断下连续射击约 60 s 过热、5 s 恢复；
 * - 生存：{@link #MAX_HEALTH} 点血，被摧毁时爆炸。
 *
 * 同步
 * 炮塔朝向直接复用实体自身的 {@code yRot/xRot}（原版逐 tick 同步）；另外同步枪管转速 {@code DATA_SPIN}、热量 {@code DATA_HEAT}、开火状态 {@code DATA_FIRING} 给客户端做动画。
 */
public class Type1130Entity extends Entity {

    public static final float WIDTH = 2.4F;
    public static final float HEIGHT = 2.6F;
    public static final float MAX_HEALTH = 220.0F;

    /**
     * 交战半径（格）：球形包线，水平与垂直同一个半径。
     *
     * 48 → 72 → 96 → 180 → 300：同时抬高「打多远」和「打多高」。
     *
     * 300 格不是只改这一个数：旧弹道参数（初速 4.4 / 阻力 0.0030）的最大射程只有 216.7 格，300 格物理上打不到。所以同步把初速提到 6.0、阻力降到 0.0024（最大射程 340 格 @39.2°），
     * 300 格需要 23.8° 仰角、飞行 81.5 tick、弹道顶点 42 格。见 {@code BallisticParams.CIWS_30MM}。
     *
     * 注意生物目标的实际开火距离仍受 {@link #canRealisticallyHit} 命中率门控（散布 × 尺寸 × 距离的几何概率）：0.6 宽的僵尸在 ~160 格外命中概率就低到不值得开火，300 格半径
     * 对生物意味着「更早发现、更早跟踪」，对导弹（接受半径 0.8）则是可开火到 ~257 格。这不是缩水：命中率门控挡下的都是「打不中白耗弹药」的距离，那正是本炮最初那个
     * 「一直打一直不中」bug 的根源。
     */
    public static final double RANGE = 300.0D;
    /** 炮塔回旋速度（度/tick）。 */
    private static final float SLEW_YAW = 7.0F;
    /** 炮组俯仰速度（度/tick）。 */
    private static final float SLEW_PITCH = 5.0F;
    private static final float PITCH_MIN = -8.0F;
    /** 仰角上限。82° → 85°：高仰角是打高空目标的唯一手段（见 {@link #RANGE}）。 */
    private static final float PITCH_MAX = 85.0F;

    /** 开火间隔（tick）：1 = 20 发/秒（真实 1130 是 4200 发/分 ≈ 70 发/秒，游戏里取 1/3.5）。 */
    private static final int FIRE_INTERVAL = 1;
    /** 单发伤害（30mm 高爆弹：4.0 → 6.0，DPS 约 35 → 53）。 */
    private static final float ROUND_DAMAGE = 6.0F;
    /**
     * 出膛散布半角（小锥，tan 空间 ≈ 0.52°）。
     *
     * 实体弹的命中率由「散布 × 目标尺寸 × 距离」自然给出，不再是常数：60 格内对生物基本弹弹咬肉，远距离按 {@link #MIN_HIT_CHANCE} 门控停火。改这个值会同时移动门控距离（≈
     * acceptance / (SPREAD × √MIN_HIT_CHANCE)），动了先实测两头。
     */
    private static final double BULLET_SPREAD = 0.0090D;
    /**
     * 开火可行性门控：单发命中概率估计低于该值就只跟踪不开火。
     *
     * 估计式 = (接受半径 / (距离 × 散布))²（均匀小锥对方形接受区的几何概率）。0.12 ≈ 20 发/s × 6 伤害 × 12% ≈ 14 DPS，打 20 HP 生物 1.5 秒内解决。低于门控意味着「泼一整
     * 轮点射也未必中一发」：继续打只是无限循环空耗弹药，此时炮塔照常跟踪，等目标飞近/靠近到有效距离再开火。
     */
    private static final double MIN_HIT_CHANCE = 0.12D;

    // ---- 热管理：按「持续射击时长」反推的参数，不要凭手感调 ----
    //
    // 每 tick 积热 = HEAT_PER_ROUND × 1.5
    // （开火 tick 先加一半，实际出弹时 fireRound 再加一整份；FIRE_INTERVAL=1 时每
    // tick 都出弹，所以是 1.5 倍）
    //
    // 连续射击时长 = HEAT_MAX / (HEAT_PER_ROUND × 1.5)
    // = 500 / 0.42 ≈ 1190 tick ≈ 59.5 s ← 目标：约 1 分钟
    // 火力不间断（点射停顿已移除），过热锁是唯一的持续输出上限；
    // 过热后恢复 = (HEAT_MAX − RESUME) / COOL_OVERHEAT
    // = (500 − 100) / 4.0 = 100 tick = 5.0 s

    /** 热量上限。280 → 500：按「连续射击 1 分钟」重新标定。 */
    private static final int HEAT_MAX = 500;
    /** 过热后降到该值才恢复开火（越大恢复越快）。60 → 100。 */
    private static final int HEAT_OVERHEAT_RESUME = 100;
    /** 每发弹增加的热量（另有一半在开火 tick 里叠加）。0.55 → 0.28。 */
    private static final float HEAT_PER_ROUND = 0.28F;
    /** 正常冷却速率（每 tick）。 */
    private static final float HEAT_COOL = 0.9F;
    /** 过热锁期间的冷却速率：3.5 → 4.0。 */
    private static final float HEAT_COOL_OVERHEAT = 4.0F;

    /** 炮口方向与目标方向的允许夹角（度）。
     *
     * 5° → 3°：回旋是 bang-bang 控制（一步走满 {@code min(步长, 夹角)}），错位只出现在
     * 解算刷新后的一两 tick；5° 时远距错位可达 8.7 格（100 格外），那几发基本全空。
     * 3° 只影响「刷新后那发」的出膛时机，跟踪不受影响（下一 tick 就转到位）。
     */
    private static final float FIRE_CONE = 3.0F;

    /**
     * 交战窗口（tick）：弹丸允许的最长飞行时间。
     *
     * 横穿速度远超弹丸的目标（例如 3 格/tick 高速掠过）需要几十格的提前量，拦截点会跑到交战半径之外、飞行时间超过 1 秒，那时目标早已离开交战线。超窗时炮塔照常跟踪（朝正确的提前点
     * 指），但不开火。
     *
     * 80 → 120：300 格的低伸弹道要飞 81.5 tick，高抛弹道更长；窗口低于飞行时间会把「够得着但飞得久」的目标全部判成追不上。
     */
    public static final double ENGAGE_WINDOW_TICKS = 120.0D;

    /** 弹道物理参数：服务端算诸元、客户端重建轨迹共用同一份。 */
    public static final BallisticParams BALLISTICS = BallisticParams.CIWS_30MM;

    /**
     * 开火诸元的重算间隔（tick）：目标高速时每 tick 的滞后就是一格级误差；2 tick 是「解算成本 vs 提前量新鲜度」的平衡（助推段导弹在加速，解算越旧越偏）。
     */
    private static final int SOLUTION_INTERVAL = 2;

    // ---- 物理 ----
    /** 重力加速度（格/tick²）。 */
    private static final double GRAVITY = 0.08D;
    /** 最大下落速度（格/tick）：防止高速下穿薄地形。 */
    private static final double MAX_FALL_SPEED = 1.2D;
    /** 落地后水平速度衰减（每 tick 保留比例）。 */
    private static final double GROUND_FRICTION = 0.55D;
    /** 空中水平阻尼（每 tick 保留比例）。 */
    private static final double AIR_DRAG = 0.98D;

    // ---- 目标跟踪 ----
    /**
     * 目标扫描间隔（tick）：5 → 10。
     *
     * 300 格包线的实体查询横跨约 38×38 个区块的实体分区，是本炮最贵的单次操作；
     * 10 tick（0.5 s）的获取延迟对远距目标无感（炮塔转向目标本身就要十几 tick），
     * 查询频率减半。跟踪中的目标靠每 tick 的 {@code isEngageable} 维持，不受影响。
     */
    private static final int SCAN_INTERVAL = 10;
    /** 短暂失去视线/超距时的保持时间（tick）：避免炮塔在两个目标之间打摆子。 */
    private static final int TARGET_GRACE_TICKS = 10;
    /** 切换目标需要新目标近多少（平方比例）：0.64 = 新目标至少近 20%。 */
    private static final double TARGET_SWITCH_RATIO = 0.64D;

    // ---- 炮口几何（与 Type1130Renderer 的层级变换严格一致，单位=方块）----
    /** 炮塔竖轴（模型空间 X/Z）：渲染器绕它转 {@code 180° − yaw}。 */
    private static final double TURRET_AXIS_X = -0.0336D;
    private static final double TURRET_AXIS_Z = -0.0733D;
    /** 炮耳高度（=炮管轴线高度，模型空间）。 */
    public static final double GUN_PIVOT_Y = 1.366D;
    /** 炮耳沿模型 Z 轴的偏移（负 = 车头侧）。 */
    public static final double GUN_PIVOT_Z = -0.553D;
    /** 炮管从炮耳到炮口的长度。 */
    public static final double BARREL_LENGTH = 1.81D;

    private static final EntityDataAccessor<Float> DATA_HEALTH =
            SynchedEntityData.defineId(Type1130Entity.class, EntityDataSerializers.FLOAT);
    /** 枪管转速 0..1。 */
    private static final EntityDataAccessor<Float> DATA_SPIN =
            SynchedEntityData.defineId(Type1130Entity.class, EntityDataSerializers.FLOAT);
    /** 当前热量 0..HEAT_MAX。 */
    private static final EntityDataAccessor<Integer> DATA_HEAT =
            SynchedEntityData.defineId(Type1130Entity.class, EntityDataSerializers.INT);
    /** 本 tick 是否在开火。 */
    private static final EntityDataAccessor<Boolean> DATA_FIRING =
            SynchedEntityData.defineId(Type1130Entity.class, EntityDataSerializers.BOOLEAN);
    /**
     * 累计开火发数。
     *
     * 客户端靠这个序号增量决定「画几发」，不能用「tick 奇偶」猜：射速一旦不是 2 tick 一发（现在是 1 tick 一发），奇偶判据会丢掉一半曳光。
     */
    private static final EntityDataAccessor<Integer> DATA_SHOT =
            SynchedEntityData.defineId(Type1130Entity.class, EntityDataSerializers.INT);

    // ---- 工作模式（同步槽：客户端界面直接读）----
    /** 待机：不索敌不开火，炮塔回正。放置后的默认模式。 */
    public static final int MODE_IDLE = 0;
    /** 手动：操作员骑乘，鼠标瞄准 / 左键开火，自动索敌关闭。 */
    public static final int MODE_MANUAL = 1;
    /** 自动：按配置的目标类型与交战半径自动索敌开火。 */
    public static final int MODE_AUTO = 2;
    /** 自动配置掩码：拦截来袭导弹。 */
    public static final int MASK_MISSILE = 1;
    /** 自动配置掩码：攻击敌对生物。 */
    public static final int MASK_MOB = 2;
    /** 自动交战半径下限（格）：再近就贴脸了，手动打更合适。 */
    public static final int AUTO_RANGE_MIN = 24;

    /** 当前工作模式（0/1/2）。 */
    private static final EntityDataAccessor<Integer> DATA_MODE =
            SynchedEntityData.defineId(Type1130Entity.class, EntityDataSerializers.INT);
    /** 自动配置目标掩码（bit0 导弹 / bit1 生物）：0 = 未配置，自动模式拒绝工作。 */
    private static final EntityDataAccessor<Integer> DATA_MASK =
            SynchedEntityData.defineId(Type1130Entity.class, EntityDataSerializers.INT);
    /** 自动交战半径（格），24..RANGE。 */
    private static final EntityDataAccessor<Integer> DATA_RANGE =
            SynchedEntityData.defineId(Type1130Entity.class, EntityDataSerializers.INT);

    /** 目标（仅服务端使用）：敌对生物，或被拦截的洲际导弹实体。 */
    private Entity target;
    private int scanCooldown;
    /** 目标连续失去可交战状态的 tick 数（用于短暂保持目标，防抖）。 */
    private int targetLostTicks;

    // ---- 目标运动估计（仅服务端）：位置差分 → 速度/加速度，供二阶提前量外推 ----
    /** 单次采样间隔上限（tick）：解算每 2~3 tick 刷新一次，差分间隔超出该窗视为不可信。 */
    private static final int TRACK_GAP_MAX = 4;
    /** 加速度估计限幅（格/tick²）：生物被推动/寻路折向会产生尖峰，限幅防提前量被甩飞。 */
    private static final double TRACK_ACCEL_MAX = 0.5D;
    /** 速度/加速度低通系数：寻路的折向抖动被平均掉，持续机动（助推/转弯/重力弯弧）保留。 */
    private static final double VEL_SMOOTH = 0.5D;
    private static final double ACCEL_SMOOTH = 0.5D;
    private static final double JERK_SMOOTH = 0.4D;
    /** 机动判据（加速度变化率，格/tick³）：超过它说明目标在转弯/变推力，外推视界收短。 */
    private static final double MANEUVER_JERK = 0.005D;
    /** 机动目标的交战窗口（tick）：二阶外推残差随 t³ 增长，强机动只打近界。 */
    private static final double MANEUVER_WINDOW_TICKS = 30.0D;
    /** 硬机动判据（加速度大小，格/tick²）：末段转弯导弹 a ≈ v·ω 可达 0.2。 */
    private static final double HARD_ACCEL = 0.10D;
    /** 硬机动目标的交战窗口（tick）。 */
    private static final double HARD_ACCEL_WINDOW_TICKS = 20.0D;

    private Entity trackTarget;
    private Vec3 trackPos = Vec3.ZERO;
    /** 上一采样时刻的原始速度（未低通），差分加速度用。 */
    private Vec3 trackVelRaw = Vec3.ZERO;
    /** 低通后的速度/加速度（传给解算器的外推参数）。 */
    private Vec3 trackVel = Vec3.ZERO;
    private Vec3 trackAccel = Vec3.ZERO;
    private int trackTick;
    /** 低通后的加速度变化率（机动强度代理）。 */
    private double trackJerk;

    private int fireCooldown;
    private float heat;
    /** 是否处于过热锁定：到 100% 后必须降到 {@link #HEAT_OVERHEAT_RESUME} 才恢复。 */
    private boolean overheated;
    /** 缓存的弹道开火诸元（抬射角 + 提前量），避免每 tick 重算。 */
    private BallisticSolver.Solution fireSolution;
    private Entity fireSolutionTarget;
    private int fireSolutionAge;

    // ---- 手动操控（仅服务端）：操作员视角/扳机由客户端逐 tick 上报 ----
    /** 扳机超时（tick）：4 tick 没收到操控包就松扳机（界面打开/切窗/掉线自动停火）。 */
    private static final int MANUAL_FIRE_TIMEOUT = 4;
    private float manualYaw;
    private float manualPitch;
    private boolean manualFire;
    private int manualFireAge;

    // ---- 伤害守卫链（与 J20Entity / AbstractAircraftEntity 同源）----
    /** 出生保护（tick）：放置后短时间内不结算任何外部伤害。 */
    private static final int SPAWN_GRACE_TICKS = 60;
    private int spawnGraceTicks = SPAWN_GRACE_TICKS;
    /** 上一次结算伤害的 tick 与来源（同 tick 同源的多重接触回调只结算一次）。 */
    private int lastHurtTick = -1;
    private Entity lastHurtDirect;

    // ---- 客户端动画状态 ----
    private float spinAngle;
    private float spinPrev;
    private float radarAngle;
    private float radarPrev;

    public Type1130Entity(EntityType<? extends Type1130Entity> type, Level level) {
        super(type, level);
        this.setHealth(MAX_HEALTH);
        this.setXRot(0.0F);
    }

    public Type1130Entity(Level level) {
        this(IcbmRegistry.TYPE1130, level);
    }

    // ---------------------------------------------------------------- 同步字段

    public float health() {
        return this.entityData.get(DATA_HEALTH);
    }

    private void setHealth(float hp) {
        this.entityData.set(DATA_HEALTH, Mth.clamp(hp, 0.0F, MAX_HEALTH));
    }

    public float spin() {
        return this.entityData.get(DATA_SPIN);
    }

    private void setSpin(float s) {
        this.entityData.set(DATA_SPIN, Mth.clamp(s, 0.0F, 1.0F));
    }

    public int heatLevel() {
        return this.entityData.get(DATA_HEAT);
    }

    /** 当前热量百分比（0..100），HUD / 火控面板共用。 */
    public int heatPct() {
        return Math.round(this.heatLevel() * 100.0F / HEAT_MAX);
    }

    /** 当前冷却速率：过热锁期间更快，缩短过热 CD。 */
    private float coolRate() {
        return this.overheated ? HEAT_COOL_OVERHEAT : HEAT_COOL;
    }

    private void setHeatLevel(float h) {
        this.heat = Mth.clamp(h, 0.0F, HEAT_MAX);
        this.entityData.set(DATA_HEAT, (int) this.heat);
    }

    public boolean firing() {
        return this.entityData.get(DATA_FIRING);
    }

    /** 客户端渲染用：累计开火发数（增量即本 tick 新打出的发数）。 */
    public int shotSeq() {
        return this.entityData.get(DATA_SHOT);
    }

    private void setFiring(boolean f) {
        this.entityData.set(DATA_FIRING, f);
    }

    /** 客户端渲染用：枪管累积转角（度）。 */
    public float spinAngle(float partial) {
        return Mth.lerp(partial, this.spinPrev, this.spinAngle);
    }

    /** 客户端渲染用：雷达累积转角（度）。 */
    public float radarAngle(float partial) {
        return Mth.lerp(partial, this.radarPrev, this.radarAngle);
    }

    // ---------------------------------------------------------------- tick

    @Override
    public void tick() {
        // 残骸：服务端停止物理/雷达/武器逻辑，交给 WreckFx 燃烧演出（15 s 后爆炸移除）。
        if (!this.level().isClientSide && WreckFx.isWrecked(this)) {
            super.tick();
            WreckFx.tickWreck(this);
            return;
        }
        super.tick();
        if (this.spawnGraceTicks > 0) {
            this.spawnGraceTicks--;
        }
        if (this.level().isClientSide) {
            this.clientAnim();
            return;
        }
        this.physicsTick();
        this.serverTick();
    }

    /**
     * 基础物理：重力 + 方块碰撞 + 落地摩擦。
     *
     * Type 1130 是「放下去的炮台」，不是原版的静态方块实体：脚下方块被挖掉、被爆炸掀飞、被推下平台时都应该自然掉落并重新落地，而不是悬空。这里采用与 TEL 相同的做法，服务端权威积
     * 分，客户端只收位置包；不做客户端预测，避免和实体跟踪包互相拉扯。
     */
    private void physicsTick() {
        Vec3 motion = this.getDeltaMovement();
        double dy = Math.max(motion.y - GRAVITY, -MAX_FALL_SPEED);
        double dx = motion.x * (this.onGround() ? 1.0D : AIR_DRAG);
        double dz = motion.z * (this.onGround() ? 1.0D : AIR_DRAG);
        this.setDeltaMovement(dx, dy, dz);
        this.move(MoverType.SELF, this.getDeltaMovement());
        if (this.onGround()) {
            Vec3 d = this.getDeltaMovement();
            this.setDeltaMovement(d.x * GROUND_FRICTION, 0.0D, d.z * GROUND_FRICTION);
            this.fallDistance = 0.0F;
        }
    }

    /** 客户端动画：枪管自转、雷达扫掠（纯表现，不影响服务端判定）。 */
    private void clientAnim() {
        this.spinPrev = this.spinAngle;
        this.radarPrev = this.radarAngle;
        // 满转 55°/tick（≈ 3 转/秒），停下时缓慢归零
        this.spinAngle += this.spin() * 55.0F;
        this.radarAngle += 2.2F;
        if (this.spinAngle > 360.0F) {
            this.spinAngle -= 360.0F;
            this.spinPrev -= 360.0F;
        }
        if (this.radarAngle > 360.0F) {
            this.radarAngle -= 360.0F;
            this.radarPrev -= 360.0F;
        }
    }

    private void serverTick() {
        // 过热状态先更新：即使当前无目标，右键状态也应显示正确的「过热冷却」
        if (this.heat >= HEAT_MAX) {
            this.overheated = true;
        } else if (this.overheated && this.heat <= HEAT_OVERHEAT_RESUME) {
            this.overheated = false;
        }

        // ---- 模式门控：手动 / 待机不走自动索敌链路 ----
        int mode = this.mode();
        if (mode == MODE_MANUAL) {
            this.manualTick();
            return;
        }
        // 自动模式必须已配置目标类型（mask != 0）：「需要玩家配置才能工作」
        // 在服务端强制，客户端按钮禁用只是提示，掩码为 0 时这里一律按待机处理。
        if (mode != MODE_AUTO || this.autoMask() == 0) {
            this.idle();
            return;
        }

        // ---- 目标获取：保留原目标，只有新目标明显更近才切换 ----
        if (--this.scanCooldown <= 0) {
            this.scanCooldown = SCAN_INTERVAL;
            Entity best = this.findTarget();
            boolean bestIsMissile = best instanceof IcbmMissileEntity;
            boolean targetIsMissile = this.target instanceof IcbmMissileEntity;
            if (best != null && (this.target == null || !this.target.isAlive()
                    || (bestIsMissile && !targetIsMissile)
                    || best.distanceToSqr(this)
                    < this.target.distanceToSqr(this) * TARGET_SWITCH_RATIO)) {
                this.target = best;
            }
        }
        if (this.target != null && (!this.target.isAlive() || this.target.isRemoved())) {
            this.target = null;
            this.targetLostTicks = 0;
        }
        // 短暂失去视线/超距时不要立刻丢目标：原实现每 tick 直接清空，
        // 目标在树后/边缘移动时炮塔会在「转过去 → 停 → 再转」之间反复抽搐。
        // 注意：保持目标只影响瞄准，不能据此开火（见 canEngage 门控）。
        boolean canEngage = false;
        if (this.target != null) {
            canEngage = this.isEngageable(this.target);
            if (!canEngage) {
                if (++this.targetLostTicks > TARGET_GRACE_TICKS) {
                    this.target = null;
                    this.targetLostTicks = 0;
                }
            } else {
                this.targetLostTicks = 0;
            }
        }

        if (this.target == null) {
            this.idle();
            return;
        }

        // ---- 转向：弹道解算（抬射角 + 提前量），几何原点固定在炮耳 ----
        // 炮口在炮管末端、随俯仰角移动，拿它当原点会形成正反馈：
        // 抬高 → 炮口跟着抬高 → 从炮口看目标需要的俯仰角变小 → 压低 → 炮口下降
        // → 又需要抬高…… 表现为炮塔持续抽搐，且稳态误差可能超过开火锥角
        // （目标越近越明显），于是「明明在交战却不攻击」。
        // 炮管轴线过炮耳，用「炮耳 → 拦截点」的向量解算才是无反馈的稳定解；
        // 炮口只负责出弹与出声。
        Vec3 pivot = this.gunPivot();
        BallisticSolver.Solution sol = this.aimSolution(pivot);
        float wantYaw = sol.yaw();
        float wantPitch = sol.pitch();
        this.setYRot(stepAngle(this.getYRot(), wantYaw, SLEW_YAW));
        this.setXRot(Mth.clamp(stepAngle(this.getXRot(), wantPitch, SLEW_PITCH),
                PITCH_MIN, PITCH_MAX));

        boolean aligned = Math.abs(Mth.wrapDegrees(wantYaw - this.getYRot())) < FIRE_CONE
                && Math.abs(wantPitch - this.getXRot()) < FIRE_CONE;

        // ---- 开火 ----
        // canEngage 包含视线遮挡/射程校验；sol.feasible 表示提前点还在交战窗口内
        // （高速横穿目标追不上时只跟踪、不浪费弹药）；canRealisticallyHit 把命中率
        // 低于门控的远距目标也拦下，否则炮塔会对打不中的目标无限循环点射空耗
        // 。目标被树挡住时只瞄准不隔墙开火。
        boolean canFire = canEngage && aligned && sol.feasible()
                && canRealisticallyHit(this.target, sol.range())
                && !this.overheated;
        this.setFiring(canFire);
        if (!canFire) {
            this.fireCooldown = 0;
            this.setHeatLevel(this.heat - this.coolRate());
            this.setSpin(Mth.lerp(0.08F, this.spin(), 0.0F));
            return;
        }

        // 转速跟上（视觉上先转起来再喷弹）
        this.setSpin(Mth.lerp(0.2F, this.spin(), 1.0F));
        this.setHeatLevel(this.heat + HEAT_PER_ROUND * 0.5F);

        if (++this.fireCooldown >= FIRE_INTERVAL) {
            this.fireCooldown = 0;
            this.fireRound();
        }
    }

    /**
     * 弹道开火诸元（服务端权威）：抬射角 + 提前量，由 {@link BallisticSolver} 解出。
     *
     * 缓存 {@link #SOLUTION_INTERVAL} tick：解算要跑几十次试探积分，每 tick 重算没有必要；但也不能太懒，3 格/tick 的目标在 3 tick 内会移动 9 格。
     * 每次重算顺带刷新目标运动估计（{@link #trackMotion()}），并把交战窗口按机动强度收短（{@link #maneuverWindow()}）——外推不可信的远距解算出来也是 {@code feasible=false}，
     * 炮塔只跟踪不开火。
     */
    private BallisticSolver.Solution aimSolution(Vec3 pivot) {
        if (this.fireSolution != null && this.fireSolutionTarget == this.target
                && this.fireSolutionAge < SOLUTION_INTERVAL) {
            this.fireSolutionAge++;
            return this.fireSolution;
        }
        this.trackMotion();
        Vec3 center = this.target.position().add(0.0D, this.target.getBbHeight() * 0.5D, 0.0D);
        BallisticSolver.Mount mount = new BallisticSolver.Mount(pivot, BARREL_LENGTH,
                PITCH_MIN, PITCH_MAX, this.maneuverWindow());
        this.fireSolution = BallisticSolver.solveAim(mount, this.getYRot(), center,
                this.trackVel, this.trackAccel, BALLISTICS);
        this.fireSolutionTarget = this.target;
        this.fireSolutionAge = 0;
        return this.fireSolution;
    }

    /**
     * 目标运动估计（每次重算开火诸元时采样一次）。
     *
     * 为什么不用 {@code getDeltaMovement()}：生物的实际位移由寻路直接改写位置，{@code deltaMovement} 里往往是零或噪声；洲际导弹虽然每 tick 写回真实速度，但统一用
     * 「位置差分 → 速度 → 加速度 → 加速度变化率」一条链，所有目标同一套估计器。速度/加速度各做一阶低通：折向抖动被平均，持续机动保留。换目标或采样间隔异常时清零，
     * 下个刷新重建。
     */
    private void trackMotion() {
        Entity t = this.target;
        int gap = this.tickCount - this.trackTick;
        if (t != this.trackTarget || gap < 1 || gap > TRACK_GAP_MAX) {
            this.trackTarget = t;
            this.trackTick = this.tickCount;
            this.trackPos = t.position();
            this.trackVelRaw = Vec3.ZERO;
            this.trackVel = Vec3.ZERO;
            this.trackAccel = Vec3.ZERO;
            this.trackJerk = 0.0D;
            return;
        }
        Vec3 vNow = t.position().subtract(this.trackPos).scale(1.0D / gap);
        Vec3 aNow = vNow.subtract(this.trackVelRaw).scale(1.0D / gap);
        if (aNow.lengthSqr() > TRACK_ACCEL_MAX * TRACK_ACCEL_MAX) {
            aNow = aNow.normalize().scale(TRACK_ACCEL_MAX);
        }
        Vec3 aPrev = this.trackAccel;
        this.trackVel = this.trackVel.lengthSqr() < 1.0E-8D ? vNow
                : this.trackVel.lerp(vNow, VEL_SMOOTH);
        this.trackAccel = aPrev.lengthSqr() < 1.0E-8D ? aNow
                : aPrev.lerp(aNow, ACCEL_SMOOTH);
        double jerkNow = aNow.subtract(aPrev).length() / gap;
        this.trackJerk = Mth.lerp(JERK_SMOOTH, this.trackJerk, jerkNow);
        this.trackVelRaw = vNow;
        this.trackPos = t.position();
        this.trackTick = this.tickCount;
    }

    /**
     * 本次解算允许的交战窗口：机动越猛，外推可信的视界越短。
     *
     * 巡航/惯性段加速度恒定、jerk ≈ 0，不受影响——二阶外推在那里就是精确解，远距拦截照常。
     * 强机动（转弯/变推力）只打近界；加速度本身就大的末段转弯打更近界。窗口收短后
     * {@code Solution.feasible} 自然为 false：炮塔照常跟踪，等目标进入可信包线再开火，
     * 而不是对着打不中的方向无限倾泻弹药（旧版「一直打一个目标一直打不中」的主因之一）。
     */
    private double maneuverWindow() {
        double window = ENGAGE_WINDOW_TICKS;
        if (this.trackJerk > MANEUVER_JERK) {
            window = Math.min(window, MANEUVER_WINDOW_TICKS);
        }
        if (this.trackAccel.length() > HARD_ACCEL) {
            window = Math.min(window, HARD_ACCEL_WINDOW_TICKS);
        }
        return window;
    }

    /** 无目标：停火、降温、枪管减速。 */
    private void idle() {
        this.setFiring(false);
        this.setHeatLevel(this.heat - this.coolRate());
        this.setSpin(Mth.lerp(0.06F, this.spin(), 0.0F));
        this.fireCooldown = 0;
        // 待机时缓慢回正（不打转）
        this.setXRot(Mth.lerp(0.05F, this.getXRot(), 0.0F));
    }

    // ---------------------------------------------------------------- 手动模式

    /**
     * 手动模式：操作员视角即炮口指向，服务端按回旋/俯仰限速转向、按扳机开火。
     *
     * 与自动模式共用热量 / 过热链路——手动也顶不满 20 发/s 的持续输出，
     * 这是近防炮的物理，不是自动化程度。操作员下车（原版 Shift）自动回待机；
     * 扳机是「本包维持 4 tick」语义，界面打开 / 切窗 / 掉线时不再续包即停火。
     */
    private void manualTick() {
        if (!(this.getFirstPassenger() instanceof ServerPlayer)) {
            this.setMode(MODE_IDLE);
            this.manualFire = false;
            this.idle();
            return;
        }
        if (++this.manualFireAge > MANUAL_FIRE_TIMEOUT) {
            this.manualFire = false;
        }
        this.setYRot(stepAngle(this.getYRot(), this.manualYaw, SLEW_YAW));
        this.setXRot(Mth.clamp(stepAngle(this.getXRot(), this.manualPitch, SLEW_PITCH),
                PITCH_MIN, PITCH_MAX));
        boolean aligned = Math.abs(Mth.wrapDegrees(this.manualYaw - this.getYRot())) < FIRE_CONE
                && Math.abs(this.manualPitch - this.getXRot()) < FIRE_CONE;
        boolean canFire = aligned && this.manualFire && !this.overheated;
        this.setFiring(canFire);
        if (!canFire) {
            this.fireCooldown = 0;
            this.setHeatLevel(this.heat - this.coolRate());
            this.setSpin(Mth.lerp(0.08F, this.spin(), 0.0F));
            return;
        }
        this.setSpin(Mth.lerp(0.2F, this.spin(), 1.0F));
        this.setHeatLevel(this.heat + HEAT_PER_ROUND * 0.5F);
        if (++this.fireCooldown >= FIRE_INTERVAL) {
            this.fireCooldown = 0;
            this.fireRound();
        }
    }

    // ---------------------------------------------------------------- 模式与配置

    /** 当前工作模式（0 待机 / 1 手动 / 2 自动）。 */
    public int mode() {
        return this.entityData.get(DATA_MODE);
    }

    /** 自动配置目标掩码（bit0 导弹 / bit1 生物），0 = 未配置。 */
    public int autoMask() {
        return this.entityData.get(DATA_MASK);
    }

    /** 自动交战半径（格）。 */
    public int autoRange() {
        return this.entityData.get(DATA_RANGE);
    }

    private void setMode(int m) {
        this.entityData.set(DATA_MODE, m);
    }

    /**
     * 登炮操作（火控面板「手动操控」按钮，服务端复核后调用）。
     *
     * 前置：8 格内、无人骑乘、未损毁。接管瞬间丢掉自动目标并从当前朝向开始，
     * 避免炮塔在操作员上身的同一 tick 又朝旧目标转走。
     */
    public void boardFromClient(ServerPlayer player) {
        if (WreckFx.isWrecked(this) || this.getFirstPassenger() != null) {
            return;
        }
        if (player.distanceToSqr(this) > 64.0D) {
            return;
        }
        this.setMode(MODE_MANUAL);
        this.manualYaw = this.getYRot();
        this.manualPitch = 0.0F;
        this.manualFire = false;
        this.manualFireAge = 0;
        this.target = null;
        this.targetLostTicks = 0;
        this.fireSolution = null;
        player.startRiding(this, true);
    }

    /**
     * 停机（火控面板「停机」按钮）：回待机并丢掉自动目标。
     * 有人骑乘时只接受操作员本人——不能把别人从炮位上踢下来。
     */
    public void shutdown(Entity requester) {
        Entity operator = this.getFirstPassenger();
        if (operator != null && operator != requester) {
            return;
        }
        this.setMode(MODE_IDLE);
        this.target = null;
        this.targetLostTicks = 0;
    }

    /**
     * 写入自动配置并启用（火控面板配置界面「保存并启用」）。
     * 掩码为 0（什么都没勾）不启用：自动模式必须至少选一类目标。
     */
    public void applyAutoConfig(int mask, int range) {
        mask &= MASK_MISSILE | MASK_MOB;
        if (mask == 0) {
            return;
        }
        this.entityData.set(DATA_MASK, mask);
        this.entityData.set(DATA_RANGE, Mth.clamp(range, AUTO_RANGE_MIN, (int) RANGE));
        this.setMode(MODE_AUTO);
        this.target = null;
        this.targetLostTicks = 0;
    }

    /** 手动操控上报（服务端已校验操作员身份）：视角 + 扳机。 */
    public void applyManualControl(float yaw, float pitch, boolean fire) {
        this.manualYaw = yaw;
        this.manualPitch = Mth.clamp(pitch, -90.0F, 90.0F);
        this.manualFire = fire;
        this.manualFireAge = 0;
    }

    /**
     * 一次开火：出膛一发真实弹丸 + 开火序号。
     *
     * 命中不再掷骰（参考 SW 实体弹做法）：弹丸沿当前炮管指向出膛，带 ±0.6° 小锥散布，飞行动力学与 {@link BallisticSolver} 严格同式（{@link CiwsBulletEntity}），命中由弹丸的
     * 扫掠碰撞自然发生，近处稳、远处散、打高速导弹看提前量误差，命中率是物理量的函数而不是写死的常数。
     *
     * 音效不在这里播：{@code playSound} 是一次性广播，一旦开火提前结束（目标丢失 / 视线被挡 / 过热），录音仍会播完，画面停了耳朵还在响。音频改由客户端按 {@link #shotSeq()}
     * 增量驱动（{@code CiwsFireSound}），起停与炮口严格同 tick。
     */
    private void fireRound() {
        this.fireCooldown = 0;
        this.setHeatLevel(this.heat + HEAT_PER_ROUND);
        this.entityData.set(DATA_SHOT, this.shotSeq() + 1);

        // ---- 出膛：炮口 + 当前炮管指向 + 小锥散布 ----
        // 散布用「两个与弹道正交的轴各 ±SPREAD」的均匀小锥（SW randomSpreadVec 同构）。
        // 炮塔还在转向时弹会跟着炮管偏，真实近防炮也是这样，首发出膛偏、随扫射收拢。
        Vec3 dir = BallisticSolver.launchDir(this.getYRot(), this.getXRot());
        Vec3 side = Math.abs(dir.y) < 0.99D
                ? new Vec3(0.0D, 1.0D, 0.0D).cross(dir).normalize()
                : new Vec3(1.0D, 0.0D, 0.0D);
        Vec3 up = dir.cross(side);
        double a = (this.random.nextDouble() - 0.5D) * 2.0D * BULLET_SPREAD;
        double b = (this.random.nextDouble() - 0.5D) * 2.0D * BULLET_SPREAD;
        Vec3 spread = dir.add(side.scale(a)).add(up.scale(b)).normalize();

        CiwsBulletEntity bullet = new CiwsBulletEntity(this.level(), this,
                this.muzzle(), spread, BALLISTICS, ROUND_DAMAGE);
        this.level().addFreshEntity(bullet);
    }

    // ---------------------------------------------------------------- 目标

    /** 单次扫描的视线裁剪预算（条）：只有排序入围的前几名才做昂贵的方块射线。 */
    private static final int MAX_LOS_PROBES = 6;

    /**
     * 目标选择（两阶段，300 格包线的性能预算内）：
     *
     * 第一阶段（便宜）：{@link #isCandidate} 只做存活/掩码/类型/距离的纯数学过滤，
     * 不做任何方块射线。300 格包线的实体查询横跨约 38×38 个区块分区，怪物密集时
     * 候选可能有几十个——旧实现把视线射线夹在查询谓词里，等于每 10 tick 硬吃几十条
     * 射线，服务器难以承受。
     *
     * 第二阶段（贵）：按「导弹 > 生物、打得中 > 只跟踪、近 > 远」排序后，只给前
     * {@link #MAX_LOS_PROBES} 名做视线裁剪，第一个看得见的就是目标。排序语义与
     * 旧实现的四级选择一致（打得中的近距导弹最优先，都打不中时导弹仍优先跟踪）。
     */
    private Entity findTarget() {
        // 球形包线：y 方向同样按交战半径扩，否则高空目标进不了候选集
        AABB box = this.getBoundingBox().inflate(this.engageRange());
        // Entity.class 而不是 LivingEntity：洲际导弹是普通 Entity，不是生物
        List<Entity> candidates = this.level().getEntitiesOfClass(Entity.class, box,
                this::isCandidate);
        Comparator<Entity> rank = Comparator
                .comparingInt((Entity e) -> (e instanceof IcbmMissileEntity ? 0 : 2)
                        + (canRealisticallyHit(e, Math.sqrt(this.distanceToSqr(e)))
                                ? 0 : 1))
                .thenComparingDouble(this::distanceToSqr);
        candidates.sort(rank);
        int probes = Math.min(MAX_LOS_PROBES, candidates.size());
        for (int i = 0; i < probes; i++) {
            Entity e = candidates.get(i);
            if (this.hasLineOfSight(e)) {
                return e;
            }
        }
        return null;
    }

    /**
     * 命中可行性门控：以当前散布在 {@code range} 距离上打 {@code target} 的单发命中概率估计是否达到 {@link #MIN_HIT_CHANCE}。
     *
     * 接受半径与弹丸扫掠碰撞共用 {@link CiwsBulletEntity#acceptanceRadius}，保证「炮塔认为打得到」和「弹真打得中」同一套几何。
     */
    private static boolean canRealisticallyHit(Entity target, double range) {
        double spread = range * BULLET_SPREAD;
        double acceptance = CiwsBulletEntity.acceptanceRadius(target);
        return acceptance * acceptance >= spread * spread * MIN_HIT_CHANCE;
    }

    /**
     * 本次索敌的交战半径：自动模式用配置值（24..RANGE）。手动/待机不索敌，
     * 这里按满半径返回，不影响任何链路。
     */
    private double engageRange() {
        if (this.mode() != MODE_AUTO) {
            return RANGE;
        }
        return Mth.clamp(this.autoRange(), AUTO_RANGE_MIN, (int) RANGE);
    }

    /**
     * 便宜候选过滤（无射线）：存活 / 距离 / 掩码 / 类型，全部纯数学。
     *
     * 掩码里没有的类型直接不可交战——「自动模式按配置工作」的判定点在这里。
     * 视线遮挡在 {@link #hasLineOfSight}，两者合起来才是完整可交战判定。
     */
    private boolean isCandidate(Entity e) {
        if (e == this || e.isRemoved() || !e.isAlive()) {
            return false;
        }
        double range = this.engageRange();
        if (this.distanceToSqr(e) > range * range) {
            return false;
        }
        int mask = this.autoMask();
        return e instanceof IcbmMissileEntity
                ? (mask & MASK_MISSILE) != 0
                : (e instanceof LivingEntity living && living instanceof Enemy
                    && !living.isSpectator() && !living.isInvisible()
                    && (mask & MASK_MOB) != 0);
    }

    /** 视线通畅：炮口到目标包围盒中心无方块遮挡。 */
    private boolean hasLineOfSight(Entity e) {
        Vec3 from = this.muzzle();
        // 视线检查看目标当前位置：弹道提前量是开火诸元的事，不该影响「能不能看见」
        Vec3 to = e.getBoundingBox().getCenter();
        HitResult hit = this.level().clip(new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
        return hit.getType() == HitResult.Type.MISS;
    }

    /**
     * 完整可交战判定：候选过滤 + 视线通畅。
     *
     * 跟踪中的目标每 tick 走这里维持（一条射线）；扫描期的新目标只在排序入围后
     * 才做同样的射线（预算 {@link #MAX_LOS_PROBES} 条）。
     */
    private boolean isEngageable(Entity e) {
        return this.isCandidate(e) && this.hasLineOfSight(e);
    }

    /**
     * 模型空间点 → 世界空间：先绕炮塔竖轴转 {@code 180° − yaw}，再加实体位置。与 {@code Type1130Renderer} 的 pose 完全同构，保证「炮口/炮耳」和画面一致。
     */
    private Vec3 modelToWorld(double mx, double my, double mz) {
        double rad = Math.toRadians(180.0D - this.getYRot());
        double c = Math.cos(rad);
        double s = Math.sin(rad);
        double dx = mx - TURRET_AXIS_X;
        double dz = mz - TURRET_AXIS_Z;
        double wx = TURRET_AXIS_X + dx * c + dz * s;
        double wz = TURRET_AXIS_Z - dx * s + dz * c;
        return new Vec3(this.getX() + wx, this.getY() + my, this.getZ() + wz);
    }

    /**
     * 炮耳（俯仰轴）世界坐标。炮管绕它俯仰，轴线也过它。
     *
     * 解算目标角度必须用这个点，不能用 {@link #muzzle()}：炮口在炮管末端，位置随俯仰角变化，拿它当原点会形成正反馈（详见 {@code serverTick} 注释）。
     */
    public Vec3 gunPivot() {
        return this.modelToWorld(TURRET_AXIS_X, GUN_PIVOT_Y, GUN_PIVOT_Z);
    }

    /** 炮口世界坐标（绕炮耳俯仰后）。 */
    public Vec3 muzzle() {
        double pitchRad = Math.toRadians(this.getXRot());
        return this.modelToWorld(TURRET_AXIS_X,
                GUN_PIVOT_Y + BARREL_LENGTH * Math.sin(pitchRad),
                GUN_PIVOT_Z - BARREL_LENGTH * Math.cos(pitchRad));
    }

    private static float stepAngle(float current, float want, float maxStep) {
        float delta = Mth.wrapDegrees(want - current);
        return current + Mth.clamp(delta, -maxStep, maxStep);
    }

    // ---------------------------------------------------------------- 伤害

    @Override
    public boolean hurt(DamageSource source, float amount) {
        // 守卫链与 J20Entity / AbstractAircraftEntity 同源：客户端 / 已移除 /
        // 非正伤害 / 出生保护 / 同 tick 同源去重 / 操作员误触过滤。
        if (this.level().isClientSide || this.isRemoved() || amount <= 0.0F
                || this.spawnGraceTicks > 0) {
            return false;
        }
        // 残骸：已经烧毁的炮塔不再吃任何伤害（等 WreckFx 15 s 后爆炸移除）
        if (WreckFx.isWrecked(this)) {
            return false;
        }
        Entity direct = source.getDirectEntity();
        // 操作员误触炮体：骑乘中准星可能戳进炮体碰撞箱，左键挥拳不该打坏自己的炮
        if (direct != null && direct.getVehicle() == this) {
            return false;
        }
        if (this.tickCount == this.lastHurtTick && direct == this.lastHurtDirect) {
            return false;
        }
        this.lastHurtTick = this.tickCount;
        this.lastHurtDirect = direct;
        float hp = this.health() - amount;
        this.setHealth(hp);
        if (hp <= 0.0F) {
            // 操作员先下炮（残骸燃烧 15 s 不该带着人一起烧）+ 模式回待机
            this.ejectPassengers();
            this.setMode(MODE_IDLE);
            this.manualFire = false;
            // 残骸燃烧 15 s：不立即爆炸/移除（WreckFx 负责火焰粒子与最终爆炸）
            KillFeedEvents.vehicleDestroyed(this, source);
            WreckFx.begin(this);
        }
        return true;
    }

    @Override
    public boolean isPickable() {
        return true;
    }

    /** 落地后是实体障碍：玩家/生物不能直接穿过炮塔。 */
    @Override
    public boolean canBeCollidedWith() {
        return true;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    /**
     * 操作员座位：炮塔顶。
     *
     * 视线必须高于炮体（碰撞箱 2.6 高）：坐低了第一人称准星会戳进自家碰撞箱，
     * 开火被自己的包围盒挡住；坐顶上俯仰 -8° 以内都不会。
     */
    @Override
    public double getPassengersRidingOffset() {
        return 2.55D;
    }

    @Override
    public void push(Entity entity) {
        // 固定炮台不被实体推动
    }

    @Override
    public AABB getBoundingBoxForCulling() {
        // 炮塔回旋时炮管前伸 2.4 格；炮管抬到 82° 时炮口高度约 3.16 格，
        // 包围盒必须包住炮口，否则仰射时炮管尖端会被视锥裁掉。
        return new AABB(-2.7D, -0.3D, -2.7D, 2.7D, 3.6D, 2.7D)
                .move(this.getX(), this.getY(), this.getZ());
    }

    /**
     * 右键：打开火控面板（模式选择 / 自动配置）。
     *
     * 操作员骑乘中右键照常打在炮体碰撞箱上——这时只报状态不开界面，
     * 免得瞄准时准星一戳进炮体就弹窗打断操作；换模式先 Shift 下车。
     */
    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (this.level().isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (WreckFx.isWrecked(this)) {
            return InteractionResult.CONSUME;
        }
        if (this.getFirstPassenger() == player) {
            String state = this.overheated ? "过热冷却"
                    : switch (this.mode()) {
                        case MODE_MANUAL -> "手动操控";
                        case MODE_AUTO -> "自动交战";
                        default -> "待机";
                    };
            int heatPct = Math.round(this.heatLevel() * 100.0F / HEAT_MAX);
            player.displayClientMessage(Component.literal(String.format(
                    "1130 近防炮 · 装甲 %.0f/%.0f · 热量 %d%% · %s",
                    this.health(), MAX_HEALTH, heatPct, state)), false);
            return InteractionResult.CONSUME;
        }
        if (player instanceof ServerPlayer sp) {
            ServerPlayNetworking.send(sp, new CiwsOpenScreenPayload(this.getId()));
        }
        return InteractionResult.CONSUME;
    }

    // ---------------------------------------------------------------- NBT

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_HEALTH, MAX_HEALTH);
        this.entityData.define(DATA_SPIN, 0.0F);
        this.entityData.define(DATA_HEAT, 0);
        this.entityData.define(DATA_FIRING, false);
        this.entityData.define(DATA_SHOT, 0);
        this.entityData.define(DATA_MODE, MODE_IDLE);
        this.entityData.define(DATA_MASK, 0);
        this.entityData.define(DATA_RANGE, (int) RANGE);
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        this.setHealth(tag.contains("Health") ? tag.getFloat("Health") : MAX_HEALTH);
        this.setHeatLevel(tag.getFloat("Heat"));
        this.setYRot(tag.getFloat("Yaw"));
        this.setXRot(tag.getFloat("Pitch"));
        this.entityData.set(DATA_MASK,
                Mth.clamp(tag.getInt("AutoMask"), 0, MASK_MISSILE | MASK_MOB));
        this.entityData.set(DATA_RANGE, Mth.clamp(tag.getInt("AutoRange"),
                AUTO_RANGE_MIN, (int) RANGE));
        // 手动模式不持久化：读档时操作员不在场，一律回待机
        this.setMode(tag.getInt("Mode") == MODE_AUTO ? MODE_AUTO : MODE_IDLE);
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putFloat("Health", this.health());
        tag.putFloat("Heat", this.heat);
        tag.putFloat("Yaw", this.getYRot());
        tag.putFloat("Pitch", this.getXRot());
        tag.putInt("Mode", this.mode());
        tag.putInt("AutoMask", this.autoMask());
        tag.putInt("AutoRange", this.autoRange());
    }

    @Override
    public void moveTo(double x, double y, double z, float yaw, float pitch) {
        super.moveTo(x, y, z, yaw, pitch);
        this.yRotO = yaw;
        this.xRotO = pitch;
    }
}
