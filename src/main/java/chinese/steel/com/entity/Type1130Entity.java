package chinese.steel.com.entity;

import chinese.steel.com.ballistics.BallisticParams;
import chinese.steel.com.ballistics.BallisticSolver;
import chinese.steel.com.registry.IcbmRegistry;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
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

import java.util.List;

/**
 * <b>Type 1130 近防炮</b>（11 管 30mm CIWS，可放置的自动防空炮）。
 *
 * <h2>行为</h2>
 * <ol>
 *   <li><b>搜索</b>：每 10 tick 在 {@link #RANGE}（48 格）内找最近的敌对生物
 *       （{@link Enemy}：僵尸/骷髅/幻翼/恶魂都算，正好覆盖「防空」语义），并做视线遮挡检查；</li>
 *   <li><b>回旋/俯仰</b>：炮塔以 7°/tick 转向、炮组以 5°/tick 俯仰，带提前量
 *       （按目标速度 × 弹丸飞行时间外推）；</li>
 *   <li><b>射击</b>：炮口方向与目标夹角 &lt; {@link #FIRE_CONE}° 才开火，每
 *       {@link #FIRE_INTERVAL} tick 一发、{@link #BURST_SHOTS} 发一个点射，
 *       点射之间停顿 {@link #BURST_PAUSE} tick（真实近防炮的节奏）；</li>
 *   <li><b>热管理</b>：连续射击积热，到 {@link #HEAT_MAX} 强制停火，冷却到
 *       {@link #HEAT_OVERHEAT_RESUME} 才恢复；连续射击约 60 s 过热（点射节奏下
 *       净散热，不会过热）；</li>
 *   <li><b>生存</b>：{@link #MAX_HEALTH} 点血，被摧毁时爆炸。</li>
 * </ol>
 *
 * <h2>同步</h2>
 * 炮塔朝向直接复用实体自身的 {@code yRot/xRot}（原版逐 tick 同步）；
 * 另外同步枪管转速 {@code DATA_SPIN}、热量 {@code DATA_HEAT}、开火状态
 * {@code DATA_FIRING} 给客户端做动画。
 */
public class Type1130Entity extends Entity {

    public static final float WIDTH = 2.4F;
    public static final float HEIGHT = 2.6F;
    public static final float MAX_HEALTH = 220.0F;

    /**
     * 交战半径（格）：球形包线，水平与垂直同一个半径。
     *
     * <p>48 → 72 → 96 → 180：同时抬高「打多远」和「打多高」。
     *
     * <p><b>180 格不是只改这一个数</b>：旧弹道参数（初速 3.6 / 阻力 0.0046）的最大
     * 射程只有 143.5 格，180 格物理上打不到。所以同步把初速提到 4.4、阻力降到
     * 0.0030（最大射程 216.7 格），180 格需要 22.3° 仰角、飞行 59 tick。
     * 见 {@code BallisticParams.CIWS_30MM}。
     */
    public static final double RANGE = 180.0D;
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
    /** 一个点射的发数与点射间停顿。 */
    private static final int BURST_SHOTS = 24;
    private static final int BURST_PAUSE = 16;
    /**
     * 出膛散布半角（小锥，tan 空间 ≈ 0.52°）。
     *
     * <p>实体弹的命中率由「散布 × 目标尺寸 × 距离」自然给出，不再是常数：
     * 60 格内对生物基本弹弹咬肉，远距离按 {@link #MIN_HIT_CHANCE} 门控停火。
     * 改这个值会同时移动门控距离（≈ acceptance / (SPREAD × √MIN_HIT_CHANCE)），
     * 动了先实测两头。
     */
    private static final double BULLET_SPREAD = 0.0090D;
    /**
     * 开火可行性门控：单发命中概率估计低于该值就只跟踪不开火。
     *
     * <p>估计式 = (接受半径 / (距离 × 散布))²（均匀小锥对方形接受区的几何概率）。
     * 0.12 ≈ 20 发/s × 6 伤害 × 12% ≈ 14 DPS —— 打 20 HP 生物 1.5 秒内解决。
     * 低于门控意味着「泼一整轮点射也未必中一发」：继续打只是无限循环空耗弹药
     * （2026-11-14 用户反馈），此时炮塔照常跟踪，等目标飞近/靠近到有效距离再开火。
     */
    private static final double MIN_HIT_CHANCE = 0.12D;

    // ---- 热管理：按「持续射击时长」反推的参数，不要凭手感调 ----
    //
    // 每 tick 积热 = HEAT_PER_ROUND × 1.5
    //   （开火 tick 先加一半，实际出弹时 fireRound 再加一整份；FIRE_INTERVAL=1 时每
    //    tick 都出弹，所以是 1.5 倍）
    //
    //   连续射击时长 = HEAT_MAX / (HEAT_PER_ROUND × 1.5)
    //                = 500 / 0.42 ≈ 1190 tick ≈ 59.5 s   ← 目标：约 1 分钟
    //   点射循环（24 发 + 16 tick 间隔）净积热
    //                = 24 × 0.42 − 16 × 0.9 = −4.3 / 40 tick
    //                → 净散热：有节奏地点射不会过热，只有不间断压制才会触顶
    //   过热后恢复 = (HEAT_MAX − RESUME) / COOL_OVERHEAT
    //                = (500 − 100) / 4.0 = 100 tick = 5.0 s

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

    /** 炮口方向与目标方向的允许夹角（度）。 */
    private static final float FIRE_CONE = 5.0F;

    /**
     * 交战窗口（tick）：弹丸允许的最长飞行时间。
     *
     * <p>横穿速度远超弹丸的目标（例如 3 格/tick 高速掠过）需要几十格的提前量，
     * 拦截点会跑到交战半径之外、飞行时间超过 1 秒 —— 那时目标早已离开交战线。
     * 超窗时炮塔照常跟踪（朝正确的提前点指），但不开火。
     *
     * <p>24 → 48 → 80：180 格的低伸弹道要飞 59 tick，高抛弹道更长；窗口低于飞行
     * 时间会把「够得着但飞得久」的目标全部判成追不上。
     */
    public static final double ENGAGE_WINDOW_TICKS = 80.0D;

    /** 弹道物理参数：服务端算诸元、客户端重建轨迹共用同一份。 */
    public static final BallisticParams BALLISTICS = BallisticParams.CIWS_30MM;

    /** 开火诸元的重算间隔（tick）：目标高速时每 tick 的滞后就是一格级误差；
     * 2 tick 是「解算成本 vs 提前量新鲜度」的平衡（助推段导弹在加速，解算越旧越偏）。 */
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
    /** 目标扫描间隔（tick）：5 tick 比旧的 10 tick 更跟手，目标丢失也更快恢复。 */
    private static final int SCAN_INTERVAL = 5;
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
     * <p>客户端靠这个序号增量决定「画几发」—— 不能用「tick 奇偶」猜：射速一旦不是
     * 2 tick 一发（现在是 1 tick 一发），奇偶判据会丢掉一半曳光。
     */
    private static final EntityDataAccessor<Integer> DATA_SHOT =
            SynchedEntityData.defineId(Type1130Entity.class, EntityDataSerializers.INT);

    /** 目标（仅服务端使用）：敌对生物，或被拦截的洲际导弹实体。 */
    private Entity target;
    private int scanCooldown;
    /** 目标连续失去可交战状态的 tick 数（用于短暂保持目标，防抖）。 */
    private int targetLostTicks;
    private int fireCooldown;
    private int burst;
    private int burstPause;
    private float heat;
    /** 是否处于过热锁定：到 100% 后必须降到 {@link #HEAT_OVERHEAT_RESUME} 才恢复。 */
    private boolean overheated;
    /** 缓存的弹道开火诸元（抬射角 + 提前量），避免每 tick 重算。 */
    private BallisticSolver.Solution fireSolution;
    private Entity fireSolutionTarget;
    private int fireSolutionAge;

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
     * <p>Type 1130 是「放下去的炮台」，不是原版的静态方块实体：脚下方块被挖掉、
     * 被爆炸掀飞、被推下平台时都应该自然掉落并重新落地，而不是悬空。这里采用
     * 与 TEL 相同的做法——服务端权威积分，客户端只收位置包；不做客户端预测，
     * 避免和实体跟踪包互相拉扯。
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
        if (this.burstPause > 0) {
            this.burstPause--;
        }

        // 过热状态先更新：即使当前无目标，右键状态也应显示正确的「过热冷却」
        if (this.heat >= HEAT_MAX) {
            this.overheated = true;
        } else if (this.overheated && this.heat <= HEAT_OVERHEAT_RESUME) {
            this.overheated = false;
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
        // 注意：保持目标只影响瞄准，**不能**据此开火（见 canEngage 门控）。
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

        // ---- 转向：弹道解算（抬射角 + 提前量），几何原点固定在**炮耳** ----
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
        // 低于门控的远距目标也拦下 —— 否则炮塔会对打不中的目标无限循环点射空耗
        // （2026-11-14 用户反馈）。目标被树挡住时只瞄准不隔墙开火。
        boolean canFire = canEngage && aligned && sol.feasible()
                && canRealisticallyHit(this.target, sol.range())
                && !this.overheated && this.burstPause <= 0;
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
     * <p>缓存 {@link #SOLUTION_INTERVAL} tick：解算要跑几十次试探积分，每 tick 重算
     * 没有必要；但也不能太懒 —— 3 格/tick 的目标在 3 tick 内会移动 9 格。
     */
    private BallisticSolver.Solution aimSolution(Vec3 pivot) {
        if (this.fireSolution != null && this.fireSolutionTarget == this.target
                && this.fireSolutionAge < SOLUTION_INTERVAL) {
            this.fireSolutionAge++;
            return this.fireSolution;
        }
        Vec3 center = this.target.position().add(0.0D, this.target.getBbHeight() * 0.5D, 0.0D);
        BallisticSolver.Mount mount = new BallisticSolver.Mount(pivot, BARREL_LENGTH,
                PITCH_MIN, PITCH_MAX, ENGAGE_WINDOW_TICKS);
        this.fireSolution = BallisticSolver.solveAim(mount, this.getYRot(), center,
                this.targetVelocity(), BALLISTICS);
        this.fireSolutionTarget = this.target;
        this.fireSolutionAge = 0;
        return this.fireSolution;
    }

    /**
     * 提前量用的目标速度。
     *
     * <p>生物的实际位移在 {@code deltaMovement} 里不一定是真实步速（寻路/被推动时会被
     * 改写），做幅度保护，避免提前量被噪声放大；洲际导弹必须用真实速度（巡航可达
     * 3 格/tick），否则提前点会落在弹体后面几十格。
     */
    private Vec3 targetVelocity() {
        Vec3 v = this.target.getDeltaMovement();
        if (!(this.target instanceof IcbmMissileEntity) && v.lengthSqr() > 0.36D) {
            return v.normalize().scale(0.6D);
        }
        return v;
    }

    /** 无目标：停火、降温、枪管减速。 */
    private void idle() {
        this.setFiring(false);
        this.setHeatLevel(this.heat - this.coolRate());
        this.setSpin(Mth.lerp(0.06F, this.spin(), 0.0F));
        this.burst = 0;
        this.burstPause = 0;
        this.fireCooldown = 0;
        // 待机时缓慢回正（不打转）
        this.setXRot(Mth.lerp(0.05F, this.getXRot(), 0.0F));
    }

    /**
     * 一次开火：出膛一发真实弹丸 + 点射计数 + 开火序号。
     *
     * <p><b>命中不再掷骰</b>（参考 SW 实体弹做法）：弹丸沿当前炮管指向出膛，
     * 带 ±0.6° 小锥散布，飞行动力学与 {@link BallisticSolver} 严格同式
     * （{@link CiwsBulletEntity}），命中由弹丸的扫掠碰撞自然发生 —— 近处稳、
     * 远处散、打高速导弹看提前量误差，命中率是物理量的函数而不是写死的常数。
     *
     * <p><b>音效不在这里播</b>：{@code playSound} 是一次性广播，一旦点射提前结束
     * （目标丢失 / 视线被挡 / 过热），录音仍会播完，画面停了耳朵还在响；而中途
     * 恢复射击又因为 {@code burst != 0} 不再出声。音频改由客户端按
     * {@link #shotSeq()} 增量驱动（{@code CiwsFireSound}），起停与炮口严格同 tick。
     */
    private void fireRound() {
        this.fireCooldown = 0;
        this.burst++;
        if (this.burst >= BURST_SHOTS) {
            this.burst = 0;
            this.burstPause = BURST_PAUSE;
        }
        this.setHeatLevel(this.heat + HEAT_PER_ROUND);
        this.entityData.set(DATA_SHOT, this.shotSeq() + 1);

        // ---- 出膛：炮口 + 当前炮管指向 + 小锥散布 ----
        // 散布用「两个与弹道正交的轴各 ±SPREAD」的均匀小锥（SW randomSpreadVec 同构）。
        // 炮塔还在转向时弹会跟着炮管偏 —— 真实近防炮也是这样，首发出膛偏、随扫射收拢。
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

    private Entity findTarget() {
        // 球形包线：y 方向同样按 RANGE 扩，否则高空目标进不了候选集
        AABB box = this.getBoundingBox().inflate(RANGE);
        // Entity.class 而不是 LivingEntity：洲际导弹是普通 Entity，不是生物
        List<Entity> list = this.level().getEntitiesOfClass(Entity.class, box,
                this::isEngageable);
        // 两级选择：**打得中的优先** —— 否则炮塔会盯着一条远距（命中率低于门控）
        // 导弹无限空耗，而放任近处打得中的目标不管（2026-11-14 用户反馈的循环空射）
        Entity bestMissileHit = null;
        double dMissileHit = Double.MAX_VALUE;
        Entity bestMobHit = null;
        double dMobHit = Double.MAX_VALUE;
        Entity bestMissileAny = null;
        double dMissileAny = Double.MAX_VALUE;
        Entity bestMobAny = null;
        double dMobAny = Double.MAX_VALUE;
        for (Entity e : list) {
            double d = Math.sqrt(this.distanceToSqr(e));
            boolean effective = canRealisticallyHit(e, d);
            if (e instanceof IcbmMissileEntity) {
                if (effective) {
                    if (d < dMissileHit) {
                        dMissileHit = d;
                        bestMissileHit = e;
                    }
                } else if (d < dMissileAny) {
                    dMissileAny = d;
                    bestMissileAny = e;
                }
            } else if (effective) {
                if (d < dMobHit) {
                    dMobHit = d;
                    bestMobHit = e;
                }
            } else if (d < dMobAny) {
                dMobAny = d;
                bestMobAny = e;
            }
        }
        // 打得中的：近距导弹 > 近距怪；都打不中：远距导弹 > 远距怪（只跟踪不开火）
        if (bestMissileHit != null) {
            return bestMissileHit;
        }
        if (bestMobHit != null) {
            return bestMobHit;
        }
        return bestMissileAny != null ? bestMissileAny : bestMobAny;
    }

    /**
     * 命中可行性门控：以当前散布在 {@code range} 距离上打 {@code target} 的
     * 单发命中概率估计是否达到 {@link #MIN_HIT_CHANCE}。
     *
     * <p>接受半径与弹丸扫掠碰撞共用 {@link CiwsBulletEntity#acceptanceRadius}，
     * 保证「炮塔认为打得到」和「弹真打得中」同一套几何。
     */
    private static boolean canRealisticallyHit(Entity target, double range) {
        double spread = range * BULLET_SPREAD;
        double acceptance = CiwsBulletEntity.acceptanceRadius(target);
        return acceptance * acceptance >= spread * spread * MIN_HIT_CHANCE;
    }

    /**
     * 可交战目标：敌对生物（{@link Enemy}）或飞行中的洲际导弹实体，且视线通畅。
     *
     * <p>洲际导弹不是 {@link LivingEntity}，所以目标类型从 LivingEntity 放宽到
     * Entity；导弹在 48 格内、未被移除即可拦截。
     */
    private boolean isEngageable(Entity e) {
        if (e == this || e.isRemoved() || !e.isAlive()) {
            return false;
        }
        if (this.distanceToSqr(e) > RANGE * RANGE) {
            return false;
        }
        boolean valid = e instanceof IcbmMissileEntity
                || (e instanceof LivingEntity living && living instanceof Enemy
                    && !living.isSpectator() && !living.isInvisible());
        if (!valid) {
            return false;
        }
        Vec3 from = this.muzzle();
        // 视线检查看**目标当前位置**：弹道提前量是开火诸元的事，不该影响「能不能看见」
        Vec3 to = e.getBoundingBox().getCenter();
        HitResult hit = this.level().clip(new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
        return hit.getType() == HitResult.Type.MISS;
    }

    /**
     * 模型空间点 → 世界空间：先绕炮塔竖轴转 {@code 180° − yaw}，再加实体位置。
     * 与 {@code Type1130Renderer} 的 pose 完全同构，保证「炮口/炮耳」和画面一致。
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
     * <p>解算目标角度必须用这个点，不能用 {@link #muzzle()}：炮口在炮管末端，
     * 位置随俯仰角变化，拿它当原点会形成正反馈（详见 {@code serverTick} 注释）。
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
        // 非正伤害 / 出生保护 / 同 tick 同源去重（近防炮无乘客，无己方误伤过滤）。
        if (this.level().isClientSide || this.isRemoved() || amount <= 0.0F
                || this.spawnGraceTicks > 0) {
            return false;
        }
        // 残骸：已经烧毁的炮塔不再吃任何伤害（等 WreckFx 15 s 后爆炸移除）
        if (WreckFx.isWrecked(this)) {
            return false;
        }
        Entity direct = source.getDirectEntity();
        if (this.tickCount == this.lastHurtTick && direct == this.lastHurtDirect) {
            return false;
        }
        this.lastHurtTick = this.tickCount;
        this.lastHurtDirect = direct;
        float hp = this.health() - amount;
        this.setHealth(hp);
        if (hp <= 0.0F) {
            // 残骸燃烧 15 s：不立即爆炸/移除（WreckFx 负责火焰粒子与最终爆炸）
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

    /** 右键查看状态（装甲 / 热量 / 交战状态）。 */
    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (this.level().isClientSide) {
            return InteractionResult.SUCCESS;
        }
        String state = this.overheated ? "过热冷却"
                : (this.target != null ? "交战中" : "待机");
        int heatPct = Math.round(this.heatLevel() * 100.0F / HEAT_MAX);
        player.displayClientMessage(Component.literal(String.format(
                "1130 近防炮 · 装甲 %.0f/%.0f · 热量 %d%% · %s",
                this.health(), MAX_HEALTH, heatPct, state)), false);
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
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        this.setHealth(tag.contains("Health") ? tag.getFloat("Health") : MAX_HEALTH);
        this.setHeatLevel(tag.getFloat("Heat"));
        this.setYRot(tag.getFloat("Yaw"));
        this.setXRot(tag.getFloat("Pitch"));
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putFloat("Health", this.health());
        tag.putFloat("Heat", this.heat);
        tag.putFloat("Yaw", this.getYRot());
        tag.putFloat("Pitch", this.getXRot());
    }

    @Override
    public void moveTo(double x, double y, double z, float yaw, float pitch) {
        super.moveTo(x, y, z, yaw, pitch);
        this.yRotO = yaw;
        this.xRotO = pitch;
    }
}
