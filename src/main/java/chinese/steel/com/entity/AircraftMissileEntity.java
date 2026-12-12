package chinese.steel.com.entity;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * <b>航空导弹</b>（J-20 挂载，PL-10 格斗弹 / PL-15 中距弹共用实体）。
 *
 * <h2>飞行与制导（移植自 SuperbWarfare 卓越前线）</h2>
 * <ul>
 *   <li><b>推进段</b>：每 tick 加速（默认 {@link #ACCEL}，RAM 经构造注入 0.06），
 *       直到弹种极速；随后匀速。</li>
 *   <li><b>前置追踪</b>（SW {@code RangeTool.calculateFiringSolution}）：不瞄目标
 *       当前位置，而是解算「以当前弹速飞多少 tick 后恰好与目标相遇」的拦截点
 *       —— 对目标速度分量解四次方程，牛顿迭代求飞行时间 t（最多
 *       {@link #SOLVER_MAX_ITER} 次、容差 {@link #SOLVER_TOLERANCE}），解出
 *       期望速度向量 {@code d0/t + targetVel}。纯追踪打横向机动目标会永久尾追
 *       永不收敛，前置追踪打的是「目标将要到的地方」。</li>
 *   <li><b>大圆旋转转向</b>（SW {@code guideHoming}）：期望方向与弹道夹角为
 *       θ 时，新方向 = {@code dir·cos(step) + tangent·sin(step)}（tangent 为
 *       期望方向在垂直于 dir 平面上的投影）—— 这是精确的绕轴旋转，旧的
 *       线性插值 {@code dir·(1−t) + desired·t} 在大夹角下走弦不走弧、
 *       实际转角偏小。</li>
 *   <li><b>转向率爬坡</b>（SW {@code Ru9m336MissileEntity}）：离轨后转向权限
 *       每 tick +0.5°，封顶弹种 {@code turnRateDeg} —— 模拟导弹加速过程中
 *       气动舵面权限逐渐建立，出生瞬间不会瞬移转向。</li>
 *   <li><b>丢目标判定</b>（SW {@code Ru9m336MissileEntity}）：解算方向与弹道
 *       夹角超过 {@link #LOST_TARGET_ANGLE_DEG}（目标已经在弹尾）→ 放弃制导
 *       直线飞行，不再做物理上不可能的 180° 掉头。</li>
 *   <li><b>来袭告警</b>（SW {@code MISSILE_WARNING}）：制导期间每
 *       {@link #WARN_INTERVAL_TICKS} tick 在目标位置播放 L4 导弹来袭音
 *       （{@code RWR_LAUNCH}，1.53 s 循环件按循环长度重触发 ≈ 无缝循环），
 *       给被锁定一方留出抛热诱弹/机动的反应窗口。</li>
 *   <li><b>保险</b>：离轨前 {@link #ARM_TICKS} tick 不转向、不碰方块 —— 导弹出舱点
 *       就在载机蒙皮旁，没有保险会出生即撞载机。</li>
 *   <li><b>近炸引信</b>：距目标质心小于 {@link #PROX_FUSE} 直接在半路引爆，
 *       不要求弹头精确擦上（高速弹逐 tick 点检会穿过细目标）。</li>
 *   <li><b>地形规避</b>（仅 {@link #MODEL_RAM}）：沿弹道前探 8/16/24 格，被地形
 *       阻挡时按「逐级爬升 → 垂直爬升 → 左右侧绕」选择无障碍方向，以
 *       {@value #AVOID_TURN_DEG}°/tick 平滑转入；目标进入 24 格后释放，保证
 *       地面发射的防空弹不会在丘陵前撞地自毁。</li>
 *   <li><b>追击加力</b>（仅 {@link #MODEL_RAM}）：目标正在远离且速度高于弹速时，
 *       极速临时抬到「目标速度 + 0.8」（上限 4.20 格/tick），保证对满速 J-20
 *       的尾追能在寿命内收敛；迎头/侧向/慢目标不触发，不破坏常规平衡。</li>
 * </ul>
 *
 * <p>碰撞判定沿用 {@link AircraftRocketEntity} 的「上一 tick → 本 tick」线段裁剪：
 * 2 格/tick 的速度下逐 tick 点检会直接穿过薄墙。物理两端各算一份（与火箭弹一致，
 * 短寿命投射物不另做权威仲裁），爆炸/伤害只在服务端结算。
 */
public class AircraftMissileEntity extends Entity {

    /** 每 tick 推进加速度（格/tick²，弹种默认值；RAM 等可经构造参数覆盖）。 */
    private static final double ACCEL = 0.09D;
    /** 战斗部威力（TNT=4）。 */
    public static final float POWER = 3.5F;
    /**
     * 直接命中载具的伤害（点）。
     *
     * <p>⛔ 不能只靠原版爆炸的伤害：原版按「爆心到<b>实体原点</b>」的距离衰减，而飞机
     * 实体的原版包围盒只有 5×2.8×5，OBB 的机头 / 机尾 / 翼尖在原点 7 格外（见
     * {@code ObbHitbox}）。导弹在机头引爆时爆心离原点 ≈7 格，正好是爆炸半径
     * （{@link #POWER}×2）的上限 —— 伤害衰减到只剩 1 点。迎头 / 尾追命中几乎不掉血，
     * 表现为「打多少轮都打不掉」。
     *
     * <p>所以对<b>被命中的那架载具</b>（OBB 命中或近炸引信触发）直接结算一次固定伤害；
     * 爆炸照常结算，同 tick 同源去重会吞掉爆炸对同一架的第二次结算，不会双扣。
     * 100 点：三型战斗机（260~320）3~4 发击落，B-2（420）5 发。
     */
    public static final float DIRECT_HIT_DAMAGE = 100.0F;
    /** 近炸引信半径（格，目标包围盒外扩前）。 */
    private static final double PROX_FUSE = 1.8D;
    /** 出膛保险时间（tick）：期间不转向、不检方块碰撞。 */
    private static final int ARM_TICKS = 5;
    /** 热诱弹搜索半径（格）。 */
    private static final double DECOY_SEEK_RANGE = 32.0D;
    /** 热诱弹视场锥半角余弦（60° 锥，与主包 GuidedMissileEntity 同值）。 */
    private static final double DECOY_CONE_COS = 0.5D;
    /** 前置追踪解算（牛顿迭代）最大迭代次数（SW RangeTool 同值）。 */
    private static final int SOLVER_MAX_ITER = 50;
    /** 前置追踪解算残差容差（SW RangeTool 同值）。 */
    private static final double SOLVER_TOLERANCE = 1.0E-3D;
    /** 丢目标判定角（度）：解算方向与弹道夹角超过此值 → 目标在弹尾，放弃制导直飞
     *  （SW Ru9m336 的 {@code calculateAngle > 120} 同值）。 */
    private static final double LOST_TARGET_ANGLE_DEG = 120.0D;
    /** 转向权限爬坡速率（度/tick 每 tick，SW Ru9m336 的 {@code (tick-1)*0.5} 同值）。 */
    private static final double TURN_RAMP_DEG_PER_TICK = 0.5D;
    /** 来袭告警周期（tick）：RWR_LAUNCH 素材 1.53 s ≈ 30.6 tick，按循环长度重触发。 */
    private static final int WARN_INTERVAL_TICKS = 30;
    /** 渲染半径（格）²：与注册处 {@code clientTrackingRange(32)} = 512 格一致。 */
    private static final double RENDER_DIST_SQR = 512.0D * 512.0D;

    // ---------------------------------------------------------------- 地形规避（仅 RAM）
    /** 前探点间隔（格）：沿弹道取 8/16/24 三个采样点。 */
    private static final double AVOID_PROBE_STEP = 8.0D;
    private static final int AVOID_PROBE_COUNT = 3;
    /** 规避转向角速度（度/tick）：12° 既能及时拉起，又不会显得瞬移。 */
    private static final double AVOID_TURN_DEG = 12.0D;
    /** 爬升候选仰角（度），由缓到陡依次试探。 */
    private static final double[] AVOID_CLIMB_DEG = {25.0D, 50.0D, 75.0D};
    /** 侧绕候选方向（爬升 70° 后左右偏移的符号）。 */
    private static final double[] AVOID_SIDE_SIGNS = {1.0D, -1.0D};
    /** 目标进入该距离后停止规避（格）：保证能命中贴地目标，不自作聪明爬升）。 */
    private static final double AVOID_RELEASE_DIST = 24.0D;
    /** 探测周期（tick）：规避方向有缓存，不必每 tick 打射线。 */
    private static final int AVOID_INTERVAL = 2;

    // ---------------------------------------------------------------- RAM 追击加力
    /**
     * 目标远离时额外给的速度余量（格/tick）与极速上限。
     *
     * <p>平衡后的 RAM 巡航只有 2.60，而 J-20 满速 3.40 —— 纯尾追在物理上永远
     * 收敛不了（拦截解算没有实数解，只能退化为追当前点）。这里只在「目标正在
     * 远离且速度超过弹速的 75%」时把极速临时抬到 目标速度 + {@value #RAM_CHASE_BONUS}
     * （上限 {@value #RAM_CHASE_MAX}，高于满速 J-20），保证 450 格内尾追能在寿命
     * 内收敛；迎头/侧向/慢目标仍按 2.60 飞，不影响此前确认的平衡。
     */
    private static final double RAM_CHASE_BONUS = 0.80D;
    private static final double RAM_CHASE_MAX = 4.20D;

    /** 外观型号：0 = PL 系（rocket 网格，默认），1 = AIM-9（aim9 网格），
     *  2 = AIM-120（aim120 网格），3 = RIM-116A RAM（ram 网格），
     *  4 = AH-64 制导火箭（rocket 网格，但有座舱锁定制导与地形规避），
     *  5~8 = PL-10 / PL-11 / PL-12 / PL-15（各自专属网格）。
     *  只影响渲染网格；飞行/制导参数由构造注入。 */
    public static final int MODEL_PL = 0;
    public static final int MODEL_AIM9 = 1;
    public static final int MODEL_AIM120 = 2;
    public static final int MODEL_RAM = 3;
    public static final int MODEL_AH64 = 4;
    public static final int MODEL_PL10 = 5;
    public static final int MODEL_PL11 = 6;
    public static final int MODEL_PL12 = 7;
    public static final int MODEL_PL15 = 8;

    /** 合法化外观型号：越界值一律回落 {@link #MODEL_PL}。 */
    public static int clampModel(int model) {
        return model >= MODEL_PL && model <= MODEL_PL15 ? model : MODEL_PL;
    }

    /**
     * 弹种 → 外观型号（发射时用：槽里装的是哪种导弹，打出去的就是哪种）。
     *
     * <p>混装后每个挂点都可能挂任意弹种，机型不再需要各自的
     * {@code sramModelOf / aamModelOf} 分支 —— 全部走这一张表。
     */
    public static int modelOf(chinese.steel.com.item.AmmoKind kind) {
        if (kind == null) {
            return MODEL_PL;
        }
        return switch (kind) {
            case AIM9 -> MODEL_AIM9;
            case AIM120 -> MODEL_AIM120;
            case PL10 -> MODEL_PL10;
            case PL11 -> MODEL_PL11;
            case PL12 -> MODEL_PL12;
            case PL15 -> MODEL_PL15;
            default -> MODEL_PL;
        };
    }

    private double maxSpeed = 2.2D;
    private float turnRateDeg = 6.0F;
    /** 每 tick 加速度（格/tick²）：默认 0.09，RAM 传 0.06（更长助推段）。 */
    private double accel = ACCEL;
    /** 寿命（tick）：默认 400 = 20 秒（发射点显式传入；读档缺省走此值）。
     *  20 秒内未命中/未撞任何物体才自毁消失——持久显示，不再几秒蒸发。 */
    private int maxLife = 400;

    /** 外观型号同步（客户端渲染选网格）。
     *  ⛔ 必须是 static final：defineSynchedData() 在 Entity 构造器（super()）内
     *  被调用，实例字段初始化器那时还没执行 —— 写成实例字段就是
     *  「define(null) → NPE: entityDataAccessor is null」崩溃（2026-10-31 实锤）。 */
    private static final EntityDataAccessor<Integer> DATA_MODEL =
            SynchedEntityData.defineId(AircraftMissileEntity.class, EntityDataSerializers.INT);

    private Entity owner;
    private int targetId = -1;
    private int life;
    private int armTimer = ARM_TICKS;
    /** 当前规避方向（null = 弹道畅通，走正常制导）；两端各自按本地地形计算。 */
    @Nullable
    private Vec3 avoidDir;
    private int avoidTimer;
    /**
     * 导引头对热诱弹的敏感度（每 tick、每枚诱饵的改锁概率）。
     *
     * <p>只有服务端使用：客户端不跑改锁判定（targetId 在客户端恒为 -1，
     * 位置由实体追踪包同步），因此不会出现两侧制导分叉。
     * 0 = 完全免疫（例如激光半主动弹）；PL-10 0.25 / PL-15 0.05。
     */
    private float decoyChance;

    public AircraftMissileEntity(EntityType<? extends AircraftMissileEntity> type, Level level) {
        super(type, level);
        // 弹体网格 2 格长而实体 AABB 仅 0.4³：视锥剔除按 AABB 判定，会把半出屏/
        // 迎面飞来的模型整只裁掉（贴边闪现闪失）。与 FlareDecoyEntity /
        // IcbmMissileEntity / SW 投射物同一处理：关闭剔除（场上导弹数量少，
        // 代价可忽略），保证弹体始终整只可见（2026-11-14 用户反馈看不清模型）。
        this.noCulling = true;
    }

    /** 发射者（载机）。载具 {@code hurt()} 用它识别「自家弹药」的爆炸并豁免。 */
    @Nullable
    public Entity ownerEntity() {
        return this.owner;
    }

    /** 制导目标（人机威胁检测 / 诊断用）；无制导或目标已被移除返回 {@code null}。 */
    @Nullable
    public Entity currentTarget() {
        int id = this.targetId;
        return id >= 0 ? this.level().getEntity(id) : null;
    }

    /**
     * @param owner       载机（碰撞永久豁免，含其乘员）
     * @param target      制导目标（可为 null = 无制导直射）
     * @param maxSpeed    弹种极速（格/tick）
     * @param turnRateDeg 每 tick 最大转向角（度）
     * @param maxLife     寿命（tick），超时自毁
     */
    public AircraftMissileEntity(Level level, Entity owner, Vec3 origin, Vec3 direction,
                                 Vec3 inherited, Entity target,
                                 double maxSpeed, float turnRateDeg, int maxLife) {
        this(level, owner, origin, direction, inherited, target,
                maxSpeed, turnRateDeg, maxLife, MODEL_PL);
    }

    /** 带外观型号的完整构造（{@link #MODEL_PL} / {@link #MODEL_AIM9} /
     *  {@link #MODEL_AIM120}）。使用载机弹通用推进参数（初速下限 0.9、加速 0.09）。 */
    public AircraftMissileEntity(Level level, Entity owner, Vec3 origin, Vec3 direction,
                                 Vec3 inherited, Entity target,
                                 double maxSpeed, float turnRateDeg, int maxLife, int model) {
        this(level, owner, origin, direction, inherited, target,
                maxSpeed, turnRateDeg, maxLife, model, 0.9D, ACCEL);
    }

    /**
     * 全参数构造：额外指定<b>初速下限</b>与<b>每 tick 加速度</b>。
     *
     * <p>RAM-MK49 需要独立的发射包线（初速 0.60、加速 0.06/tick、巡航 2.60、
     * 转向 18°/tick），而 J-20 / F-14 / AH-64 共用默认值（0.9 / 0.09）——
     * 平衡调整不能波及别的弹种。
     */
    public AircraftMissileEntity(Level level, Entity owner, Vec3 origin, Vec3 direction,
                                 Vec3 inherited, Entity target,
                                 double maxSpeed, float turnRateDeg, int maxLife, int model,
                                 double minLaunchSpeed, double accel) {
        this(chinese.steel.com.registry.IcbmRegistry.AAM, level);
        this.owner = owner;
        this.targetId = target != null ? target.getId() : -1;
        this.maxSpeed = maxSpeed;
        this.turnRateDeg = turnRateDeg;
        this.maxLife = maxLife;
        this.accel = accel;
        this.entityData.set(DATA_MODEL, clampModel(model));
        this.setPos(origin.x, origin.y, origin.z);
        Vec3 dir = direction.lengthSqr() > 1.0E-8 ? direction.normalize()
                : new Vec3(0.0D, 0.0D, -1.0D);
        // 初始速度 = 载机当前速度（2026-10-31 用户要求）：速率完整继承载机速率，
        // 方向沿发射线（视线/机头）。旧实现「方向×0.70 + 载机速度×0.45」会让
        // 高速发射时导弹骤降到大半速率、被载机追上——像"扔出去"而不是"打出去"。
        // 下限防止悬停/低速载机或固定发射器发射出静止弹（默认 0.9，RAM 传 0.60）。
        double launchSpeed = Math.max(inherited.length(), minLaunchSpeed);
        this.setDeltaMovement(dir.scale(launchSpeed));
        this.applyOrientation(this.getDeltaMovement());

        // ---- 发射声 ----
        // 放在这里而不是各机型的 spawnMissile：这是**唯一**确定「真的生成了一枚弹」的
        // 位置（J-20 的 PL-10/PL-15、F-14 的 AIM-9/AIM-54 都走这个构造），加机型不会漏。
        // 仅服务端播：客户端由实体追踪自然得到位置，重复播会双声。
        if (level instanceof ServerLevel sl) {
            sl.playSound(null, origin.x, origin.y, origin.z,
                    chinese.steel.com.registry.IcbmRegistry.MISSILE_SHOT,
                    SoundSource.NEUTRAL, 1.6F, 1.0F);
        }
    }

    /** 外观型号（客户端渲染选网格用）。 */
    public int model() {
        return this.entityData.get(DATA_MODEL);
    }

    /** 导引头对热诱弹的敏感度（0 = 免疫；服务端发射时注入）。 */
    public void setDecoyChance(float chance) {
        this.decoyChance = Mth.clamp(chance, 0.0F, 1.0F);
    }

    private void applyOrientation(Vec3 motion) {
        this.setYRot((float) (Math.atan2(-motion.x, motion.z) * (180.0D / Math.PI)));
        this.setXRot((float) (Math.atan2(motion.y, Math.hypot(motion.x, motion.z))
                * (180.0D / Math.PI)));
        this.yRotO = this.getYRot();
        this.xRotO = this.getXRot();
    }

    /**
     * 在弹道前方 32 格 / 60° 视场锥内寻找最近的热诱弹（服务端）。
     *
     * <p>用「弹道方向」而不是机头/视线：导引头看到的是相对速度方向上的热源，
     * 与主包 {@code GuidedMissileEntity.distractByDecoy} 同一判据。
     */
    @Nullable
    private FlareDecoyEntity findDecoy(Vec3 dir) {
        if (dir.lengthSqr() < 1.0E-6D) {
            return null;
        }
        // 场上没有诱饵时直接返回：getEntities + List 分配是每 tick 的纯开销。
        if (!FlareDecoyEntity.mayExist(this.level(), this.level().getGameTime())) {
            return null;
        }
        Vec3 forward = dir.normalize();
        FlareDecoyEntity best = null;
        double bestDist = Double.MAX_VALUE;
        List<Entity> candidates = this.level().getEntities(this,
                this.getBoundingBox().inflate(DECOY_SEEK_RANGE),
                e -> e instanceof FlareDecoyEntity f && f.isAlive());
        for (Entity e : candidates) {
            Vec3 to = e.position().add(0.0D, e.getBbHeight() * 0.5D, 0.0D)
                    .subtract(this.position());
            double dist = to.length();
            if (dist < 1.0E-4D || dist > DECOY_SEEK_RANGE) {
                continue;
            }
            if (to.scale(1.0D / dist).dot(forward) < DECOY_CONE_COS) {
                continue;
            }
            if (dist < bestDist) {
                bestDist = dist;
                best = (FlareDecoyEntity) e;
            }
        }
        return best;
    }

    /**
     * <b>前置追踪拦截解算</b>（移植自 SuperbWarfare {@code RangeTool.calculateFiringSolution}）。
     *
     * <p>求一个速度向量：弹以恒定速率 {@code speed} 沿它飞行、目标以
     * {@code targetVel} 匀速运动并受重力 {@code gravity} 下坠时，两者恰好在
     * {@code t} tick 后相遇。相遇条件对 t 是四次方程：
     * <pre>  ¼g²·t⁴ + g·u_y·t³ + (|u|² + g·d0_y − v²)·t² + 2(d0·u)·t + |d0|² = 0</pre>
     * （d0 = 位置差，u = 目标速度，v = 弹速）。牛顿迭代求正根，初值取无重力
     * 直达时间 {@code |d0|/v}，最多 {@link #SOLVER_MAX_ITER} 次、残差小于
     * {@link #SOLVER_TOLERANCE} 即收敛。解出 t 后期望速度 =
     * {@code d0/t + u + (0, ½gt, 0)}。
     *
     * <p>导弹 {@code noGravity}，调用方传 {@code gravity = 0}（方程退化为二次，
     * 迭代照样收敛）；保留参数与 SW 原实现一致，供将来重力弹种复用。
     * 迭代失败（t ≤ 0，目标比弹快且在前方远离）时退回线性外推预测点。
     *
     * @param launchPos     弹当前质心
     * @param targetPos     目标质心（本 tick 位置）
     * @param targetVel     目标速度（格/tick）
     * @param speed         弹速标量（格/tick）
     * @param gravity       每 tick 重力加速度（导弹传 0）
     * @return 期望飞行速度向量（未归一化，长度 ≈ speed 量级）
     */
    static Vec3 interceptSolution(Vec3 launchPos, Vec3 targetPos, Vec3 targetVel,
                                  double speed, double gravity) {
        Vec3 d0 = targetPos.subtract(launchPos);
        double dSqr = d0.lengthSqr();
        double dot = d0.dot(targetVel);
        double absSqr = targetVel.lengthSqr();

        double a = 0.25D * gravity * gravity;
        double b = gravity * targetVel.y;
        double c = absSqr + gravity * d0.y - speed * speed;
        double d = 2.0D * dot;

        double t = d0.length() / Math.max(speed, 1.0E-4D);
        double prevT = t;
        for (int i = 0; i < SOLVER_MAX_ITER; i++) {
            double t2 = t * t;
            double t3 = t2 * t;
            double t4 = t3 * t;
            double f = a * t4 + b * t3 + c * t2 + d * t + dSqr;
            if (Math.abs(f) < SOLVER_TOLERANCE) {
                break;
            }
            double df = 4.0D * a * t3 + 3.0D * b * t2 + 2.0D * c * t + d;
            if (Math.abs(df) < 1.0E-10D) {
                t = prevT + 0.1D;
                continue;
            }
            prevT = t;
            t -= f / df;
            if (t < 0.0D) {
                t = 0.1D;
            }
        }
        if (t > 0.0D) {
            double invT = 1.0D / t;
            return new Vec3(d0.x * invT + targetVel.x,
                    d0.y * invT + targetVel.y + 0.5D * gravity * t,
                    d0.z * invT + targetVel.z);
        }
        // 备选（SW 同款兜底）：线性外推预测点方向
        double fallbackT = Math.sqrt(dSqr) / Math.max(speed, 1.0E-4D);
        return targetPos.add(targetVel.scale(fallbackT)).subtract(launchPos);
    }

    @Override
    public void tick() {
        super.tick();
        if (this.life++ > this.maxLife) {
            this.discard();
            return;
        }
        if (this.armTimer > 0) {
            this.armTimer--;
        }

        Vec3 motion = this.getDeltaMovement();
        double speed = motion.length();
        if (speed < 1.0E-4D) {
            // 静止生成（读档丢速度）的兜底方向：机头 −Z
            motion = new Vec3(0.0D, 0.0D, -0.30D);
            speed = 0.30D;
        }
        Vec3 dir = motion.scale(1.0D / speed);

        // ---- 制导 ----
        Entity target = this.targetId >= 0 ? this.level().getEntity(this.targetId) : null;
        if (target != null && !target.isAlive()) {
            target = null;
        }
        // 目标已进入残骸状态（无敌 + 15~30 s 燃烧）：继续追只会把导弹浪费在一个
        // 打不动的壳上。按「丢目标」处理，弹体保持当前弹道直飞。
        if (target != null && chinese.steel.com.entity.WreckFx.isWrecked(target)) {
            this.targetId = -1;
            target = null;
        }
        // ---- 热诱弹改锁（仅服务端）：目标仍在、尚未被诱骗时，每 tick 在
        //      32 格 + 60° 视场锥内掷概率；成功则永久改锁到该诱饵。
        //      诱饵烧完消失后 target 变 null → 按当前弹道直飞（与主包同语义）。----
        if (!this.level().isClientSide && this.armTimer <= 0
                && this.decoyChance > 0.0F && target != null
                && !(target instanceof FlareDecoyEntity)) {
            FlareDecoyEntity decoy = this.findDecoy(dir);
            if (decoy != null && this.random.nextFloat() < this.decoyChance) {
                this.targetId = decoy.getId();
                target = decoy;
            }
        }
        if (target != null && this.armTimer <= 0) {
            Vec3 aim = target.position().add(0.0D, target.getBbHeight() * 0.5D, 0.0D);
            Vec3 toTarget = aim.subtract(this.position());
            double dist = toTarget.length();
            if (dist < PROX_FUSE + target.getBbWidth() * 0.5D) {
                // 近炸：空爆（没有地表，没有土柱与焦痕）
                this.detonate(this.position().add(toTarget.scale(0.5D)), false, target);
                return;
            }
            // ---- 前置追踪（SW RangeTool.calculateFiringSolution 移植）----
            // 解算「以当前弹速飞行 t tick 后与目标相遇」的期望速度向量，
            // 目标速度全分量参与迭代 —— 打提前量而不是追 CurrentPos。
            Vec3 desired = interceptSolution(this.position(), aim,
                    target.getDeltaMovement(), speed, 0.0D);
            double desiredLen = desired.length();
            if (desiredLen > 1.0E-6D) {
                desired = desired.scale(1.0D / desiredLen);
                double angle = Math.acos(Mth.clamp(dir.dot(desired), -1.0D, 1.0D));
                // ---- 丢目标判定（SW Ru9m336）----
                // 解算角 > 120°：目标已在弹尾，制导头转不过去 → 放弃制导直线飞。
                if (Math.toDegrees(angle) > LOST_TARGET_ANGLE_DEG) {
                    this.targetId = -1;
                    target = null;
                } else if (angle > 1.0E-4D) {
                    // ---- 转向权限爬坡（SW Ru9m336：(tick-1)·0.5° 封顶弹种极限）----
                    double turnNow = Math.min(this.turnRateDeg,
                            TURN_RAMP_DEG_PER_TICK * Math.max(0, this.tickCount - 1));
                    double step = Math.min(angle, Math.toRadians(turnNow));
                    // ---- 大圆旋转（SW guideHoming）：dir·cosθ + tangent·sinθ ----
                    // tangent = 期望方向在垂直于弹道平面上的投影；绕该轴转 step
                    // 是精确球面旋转，大夹角下不像线性插值那样走弦偏短。
                    Vec3 tangent = desired.subtract(dir.scale(dir.dot(desired)));
                    double tanLen = tangent.length();
                    if (tanLen > 1.0E-6D) {
                        tangent = tangent.scale(1.0D / tanLen);
                        dir = dir.scale(Math.cos(step)).add(tangent.scale(Math.sin(step)));
                        double len = dir.length();
                        if (len > 1.0E-6D) {
                            dir = dir.scale(1.0D / len);
                        }
                    }
                }
            }
            // ---- 来袭告警（SW MISSILE_WARNING 移植）----
            // 制导期间周期性在目标处播放 L4 来袭音；诱饵不是人，不告警。
            // （丢目标分支已把局部 target 置 null，这里须再判一次非空。）
            if (target != null && !this.level().isClientSide
                    && !(target instanceof FlareDecoyEntity)
                    && this.tickCount % WARN_INTERVAL_TICKS == 0) {
                this.level().playSound(null, target.getX(), target.getY(), target.getZ(),
                        chinese.steel.com.registry.IcbmRegistry.RWR_LAUNCH,
                        SoundSource.PLAYERS, 2.0F, 1.0F);
            }
        }
        // ---- 地形规避（RAM 地面发射 / AH-64 低空制导）：丘陵与山体会挡住直射弹道 ----
        if (this.model() == MODEL_RAM || this.model() == MODEL_AH64) {
            dir = this.avoidTerrain(dir, target);
        }
        // ---- 追击加力（仅 RAM）：目标在远离且比弹速快时临时提极速 ----
        // 巡航 2.60 追不上满速 J-20（3.40），尾追时给到 目标速度 + 0.8（上限 4.20）；
        // 迎头 / 侧向 / 慢目标不加力，保持平衡调整后的手感。
        double speedCap = this.maxSpeed;
        if (this.model() == MODEL_RAM && target != null) {
            Vec3 targetVel = target.getDeltaMovement();
            double targetSpeed = targetVel.length();
            boolean receding = targetVel.dot(
                    target.position().subtract(this.position())) > 0.0D;
            // 阈值取弹速的 75%：J-20 巡航并不总是满速（2.0~2.6 常见），
            // 只在「严格快于弹速」时才加力的话，追赶余量仍会长期不足。
            if (receding && targetSpeed > this.maxSpeed * 0.75D) {
                speedCap = Math.min(RAM_CHASE_MAX,
                        Math.max(this.maxSpeed, targetSpeed + RAM_CHASE_BONUS));
            }
        }
        // 加力段用双倍加速度，尽快进入追击极速（否则加速期间会被目标持续拉开）
        double accelNow = speedCap > this.maxSpeed ? this.accel * 2.0D : this.accel;
        // 推进段：加速到极速；加力结束后按 0.10/tick 平滑回落，避免速度瞬间掉档
        double nextSpeed = speed > speedCap
                ? Math.max(speedCap, speed - 0.10D)
                : Math.min(speed + accelNow, speedCap);
        motion = dir.scale(nextSpeed);

        Vec3 from = this.position();
        Vec3 to = from.add(motion);

        // ---- 碰撞 ----
        if (this.armTimer <= 0) {
            BlockHitResult blockHit = this.level().clip(new ClipContext(from, to,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
            if (blockHit.getType() != HitResult.Type.MISS) {
                this.detonate(blockHit.getLocation(), true, null);
                return;
            }
            AABB sweep = new AABB(from, to).inflate(
                    chinese.steel.com.entity.hitbox.ObbHitbox.QUERY_MARGIN);
            List<Entity> hits = this.level().getEntities(this, sweep,
                    e -> e != this && e != this.owner && e.isAlive() && !e.isSpectator()
                            && !(e instanceof AircraftMissileEntity)
                            && e.getVehicle() != this.owner);
            for (Entity e : hits) {
                // 线段求交（OBB 目标走有向盒）：薄机翼也不会被点判定穿过去
                Vec3 hitPos = chinese.steel.com.entity.hitbox.ObbHitbox.clip(e, from, to, 0.30D);
                if (hitPos != null) {
                    // 命中实体：空爆（与撞方块的地爆分开，客户端演出不同）
                    this.detonate(hitPos, false, e);
                    return;
                }
            }
        }

        this.setPos(to.x, to.y, to.z);
        this.setDeltaMovement(motion);
        this.applyOrientation(motion);

        // 尾烟 + 发动机光晕由客户端 AamTrailFx 逐渲染帧绘制（参考 SW mediumTrail 的
        // 按距离连续布烟 + 长寿命膨胀烟团；原版 2D 粒子已被整体取代），实体不再撒粒子。
    }

    /**
     * 引爆：结算（爆炸伤害/地形）留在服务端，<b>表现改走事件总线</b>。
     *
     * <p>旧实现这里还发 2 个 {@code EXPLOSION} 粒子 —— {@code ServerLevel.sendParticles}
     * 只发给 32 格内的玩家，而空空弹常在几百格外命中，等于画面上什么都没有。
     * 现在由 {@code WeaponFxBus} 把「地爆/空爆」作为事件发给 512 格内的玩家，
     * 客户端按距离自行决定演出等级（见 {@code DetonationFx}）。
     *
     * @param ground    true = 撞方块/地面（地爆：贴地尘环 + 土柱 + 焦痕），false = 命中实体/近炸
     * @param directHit 被直接命中的实体（OBB 命中 / 近炸引信触发）；撞方块为 null
     */
    private void detonate(Vec3 at, boolean ground, @Nullable Entity directHit) {
        if (this.level() instanceof ServerLevel sl) {
            // 直接命中载具：按固定伤害结算（原因见 DIRECT_HIT_DAMAGE）。
            // 必须排在 explode 之前：同 tick 同源去重会吞掉爆炸对同一架的第二次结算。
            if (directHit != null && directHit.isAlive()
                    && CombatTargets.isVehicle(directHit)) {
                // 伤害源与原版爆炸同构（directEntity = 本弹）：自家导弹豁免、同 tick 同源去重都照常生效
                directHit.hurt(this.damageSources().explosion(this, this), DIRECT_HIT_DAMAGE);
            }
            // 地形破坏由 /icbm terrain 控制：关闭时只保留伤害、粒子与音效。
            sl.explode(this, at.x, at.y, at.z, POWER,
                    MunitionRules.get(sl.getServer()).explosionInteraction());
            chinese.steel.com.net.WeaponFxBus.queueDetonation(sl, at,
                    this.heading(), ground, POWER);
            sl.playSound(null, at.x, at.y, at.z, SoundEvents.GENERIC_EXPLODE,
                    SoundSource.NEUTRAL, 3.0F, 1.5F);
        }
        this.discard();
    }

    /** 当前弹道来向（单位向量）；静止时退回 +Y。 */
    private Vec3 heading() {
        Vec3 v = this.getDeltaMovement();
        double len = v.length();
        return len > 1.0E-4D ? v.scale(1.0D / len) : new Vec3(0.0D, 1.0D, 0.0D);
    }

    // ---------------------------------------------------------------- 地形规避

    /**
     * <b>智能地形规避</b>（仅 {@link #MODEL_RAM}；地面发射的防空弹最容易撞山）。
     *
     * <p>沿当前弹道前探 8/16/24 格，发现方块阻挡就选择一条「爬升优先、垂直兜底、
     * 左右侧绕最后」的无障碍方向，并以受限角速度（{@value #AVOID_TURN_DEG}°/tick）
     * 平滑转入 —— 既不会瞬间折向造成抖动，也不会像纯抬升那样在悬垂地形前卡死。
     *
     * <p>释放条件：目标进入 {@value #AVOID_RELEASE_DIST} 格后停止规避（保证能命中
     * 贴地目标）；出膛保险期内不探测（发射点紧贴发射器方块）。
     */
    private Vec3 avoidTerrain(Vec3 dir, @Nullable Entity target) {
        if (this.armTimer > 0) {
            return dir;
        }
        if (target != null && this.distanceTo(target) < AVOID_RELEASE_DIST) {
            this.avoidDir = null;
            return dir;
        }
        if (--this.avoidTimer <= 0) {
            this.avoidTimer = AVOID_INTERVAL;
            this.avoidDir = pathBlocked(this.position(), dir)
                    ? this.chooseAvoidDir(dir) : null;
        }
        if (this.avoidDir == null) {
            return dir;
        }
        double angle = Math.acos(Mth.clamp(dir.dot(this.avoidDir), -1.0D, 1.0D));
        if (angle < 1.0E-4D) {
            return dir;
        }
        return rotateToward(dir, this.avoidDir,
                Math.min(angle, Math.toRadians(AVOID_TURN_DEG)));
    }

    /** 规避方向选择：逐级爬升 → 垂直爬升 → 左右侧绕；全被挡则维持原弹道。 */
    @Nullable
    private Vec3 chooseAvoidDir(Vec3 dir) {
        Vec3 from = this.position();
        Vec3 up = new Vec3(0.0D, 1.0D, 0.0D);
        for (double deg : AVOID_CLIMB_DEG) {
            Vec3 cand = rotateToward(dir, up, Math.toRadians(deg));
            if (!pathBlocked(from, cand)) {
                return cand;
            }
        }
        if (!pathBlocked(from, up)) {
            return up;
        }
        Vec3 side = dir.cross(up);
        if (side.lengthSqr() < 1.0E-6D) {
            side = new Vec3(1.0D, 0.0D, 0.0D);
        }
        side = side.normalize();
        Vec3 climbing = rotateToward(dir, up, Math.toRadians(70.0D));
        for (double sign : AVOID_SIDE_SIGNS) {
            Vec3 cand = climbing.add(side.scale(sign * 0.9D)).normalize();
            if (!pathBlocked(from, cand)) {
                return cand;
            }
        }
        return null;
    }

    /** 从 from 沿 dir 前探 {@link #AVOID_PROBE_COUNT} 个采样点，命中方块即被阻挡。 */
    private boolean pathBlocked(Vec3 from, Vec3 dir) {
        for (int i = 1; i <= AVOID_PROBE_COUNT; i++) {
            Vec3 to = from.add(dir.scale(AVOID_PROBE_STEP * i));
            BlockHitResult hit = this.level().clip(new ClipContext(from, to,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
            if (hit.getType() != HitResult.Type.MISS) {
                return true;
            }
        }
        return false;
    }

    /** 把 dir 朝 target 所在平面旋转 angle 弧度（大圆旋转；方向重合时直接返回 target）。 */
    private static Vec3 rotateToward(Vec3 dir, Vec3 target, double angle) {
        Vec3 tangent = target.subtract(dir.scale(dir.dot(target)));
        double len = tangent.length();
        if (len < 1.0E-6D) {
            return target;
        }
        tangent = tangent.scale(1.0D / len);
        return dir.scale(Math.cos(angle)).add(tangent.scale(Math.sin(angle))).normalize();
    }

    // ---------------------------------------------------------------- NBT / 杂项

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_MODEL, MODEL_PL);
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        this.targetId = tag.getInt("Target");
        this.life = tag.getInt("Life");
        this.armTimer = tag.getInt("Arm");
        this.maxSpeed = tag.contains("MaxSpeed") ? tag.getDouble("MaxSpeed") : 2.2D;
        this.turnRateDeg = tag.contains("Turn") ? tag.getFloat("Turn") : 6.0F;
        this.maxLife = tag.contains("MaxLife") ? tag.getInt("MaxLife") : 400;
        this.entityData.set(DATA_MODEL, clampModel(tag.getInt("Model")));
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putInt("Target", this.targetId);
        tag.putInt("Life", this.life);
        tag.putInt("Arm", this.armTimer);
        tag.putDouble("MaxSpeed", this.maxSpeed);
        tag.putFloat("Turn", this.turnRateDeg);
        tag.putInt("MaxLife", this.maxLife);
        tag.putInt("Model", this.model());
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    /**
     * 渲染半径放宽到与实体追踪范围一致（32 区块 = 512 格）。
     *
     * <p>原版默认按「包围盒最大边长 × 64」判渲染距离：0.4³ 弹体只有 ~25.6 格，
     * 而导弹极速 3.2+ 格/tick —— 出膛约一秒后模型就停止渲染，但实体仍在被追踪、
     * 烟迹粒子仍在生成，表现成「只看见烟、看不见弹」（2026-11-14 用户反馈的
     * 直接根因）。与注册处 {@code clientTrackingRange(32)} 保持一致，改一处
     * 记得同步另一处。
     */
    @Override
    public boolean shouldRenderAtSqrDistance(double distance) {
        return distance < RENDER_DIST_SQR;
    }
}
