package chinese.steel.com.entity;

import chinese.steel.com.net.AircraftControlPayload;
import chinese.steel.com.net.B2LoadoutOpenPayload;
import chinese.steel.com.radar.RadarBand;
import chinese.steel.com.radar.RadarModel;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * <b>B-2 隐身轰炸机</b>（飞翼布局，可驾驶 / 起落架收放 / 弹舱投放）。
 *
 * <h2>飞行模型（卓越前线 {@code aircraftEngine} 同构）</h2>
 * <ul>
 *   <li><b>油门 → 沿机头推力 → 二次阻力</b>：没有「直接设定速度」的代码，加速/减速
 *       全是力与阻力的结果，极速 ≈ 1.45 格/tick（29 格/s）。</li>
 *   <li><b>速度是升力的前提</b>：升力 = 0.055 × clamp(v / 0.72)，速度越低升力越小，
 *       必须先滑跑加速才能离地（2026-11-22 起不再有失速速度门限）。</li>
 *   <li><b>Space 加速 / 左 Ctrl 减速</b>（油门，松杆保持）；<b>S 抬头 / W 低头</b>
 *       （角速度指令，松杆保持俯仰角，与 J-20 同一套语义）；
 *       <b>A/D</b> 方向舵微调，转弯按偏航速率自动压坡度；<b>鼠标</b>是自由视角。</li>
 *   <li><b>姿态</b>：俯仰 ±30°，滚转 ±45°，地面自动回正。</li>
 * </ul>
 *
 * <h2>起落架 / 弹舱</h2>
 * <ul>
 *   <li>起落架 {@code G}：2 秒收放动画。收起后触地 = 机腹擦地，按 tick 掉血并冒火花。</li>
 *   <li>弹舱 {@code H}：1.5 秒开合。舱门未开满时投放会提示。</li>
 *   <li>左键投 1 枚，右键投 4 枚连投（间隔 4 tick）。</li>
 * </ul>
 *
 * <h2>视角限制</h2>
 * 驾驶 B-2 时禁止第一人称（座舱是整块蒙皮，第一人称只会看到机体内壁）：
 * 客户端在骑乘期间强制第三人称并吃掉 F5 的按键（见 {@code IcbmClient}）。
 */
public class B2BomberEntity extends AbstractAircraftEntity {

    public static final float WIDTH = 6.0F;
    public static final float HEIGHT = 2.6F;
    public static final float MAX_HEALTH = 420.0F;

    /** 燃油容量（mB）：四台发动机满推力约 400 秒。 */
    public static final int FUEL_CAPACITY = 16_000;
    /** 电力容量（FE）：航电、弹舱与隐身涂层维护。 */
    public static final int ENERGY_CAPACITY = 40_000;

    // ---- 雷达隐身（全向被动，无主动隐身系统）----
    /**
     * 方向性 RCS（相对基准 1.0）：前向 ±30° 0.05、侧向 0.45、后向 1.0。
     *
     * <p>与战斗机相反 —— 飞翼没有垂尾，后向的镜面/行波反射比侧向更强。
     * 三向比值 1 : 9 : 20，而常规战斗机是 1 : 4 : 3，靠基类的标量 + 全局曲线
     * 无法表达，必须作为机体数据给出。
     */
    public static final RcsProfile RCS_PROFILE = new RcsProfile(0.05F, 0.45F, 1.0F);
    /** 弹舱全开时的 RCS 倍率：舱内框体、挂架与弹体是多面角反射器。 */
    public static final float BAY_RCS_GAIN = 40.0F;
    /** 涂层完整度上限（100 = 完好）。 */
    public static final int COATING_MAX = 100;
    /** 红外特征（1.0 = 常规战斗机油门状态）：上置尾喷口 + S 型埋入进气道。 */
    public static final float IR_SIGNATURE = 0.15F;
    /** 投弹后弹舱自动关闭倒计时（tick）：3 秒，只留必要的暴露窗口。 */
    private static final int BAY_AUTO_CLOSE_TICKS = 60;
    /** 每点伤害折算的涂层损耗（涂层是易损件，蒙皮变形即失效）。 */
    private static final float COATING_WEAR_PER_DAMAGE = 0.35F;
    /** 单次受击的涂层损耗上限：避免一发大当量把整机涂层一次清零。 */
    private static final float COATING_WEAR_CAP = 8.0F;

    // ---- 飞行（卓越前线 Aircraft 引擎同构：油门 → 沿机头推力 → 二次阻力 + 升力）----
    /** 满油门推力（格/tick²）：与 DRAG_QUAD 一起决定极速 ≈ 1.45 格/tick。 */
    private static final double THRUST = 0.09D;
    /** 显示用极速（HUD 空速条归一化）。 */
    private static final double MAX_SPEED = 1.50D;
    /** 油门趋近速率（每 tick）：0.02 ≈ 2.5 秒从慢车到满推，重轰不该像战斗机那样点一下就起转。 */
    private static final float POWER_RATE = 0.02F;
    private static final double GRAVITY = 0.05D;
    /** 水平阻力 = DRAG_BASE − DRAG_QUAD × v²。 */
    private static final double DRAG_BASE = 0.97D;
    private static final double DRAG_QUAD = 0.015D;
    /** 地面滑跑阻力（乘在上面）。 */
    private static final double GROUND_DRAG = 0.95D;
    /** 满升力：略大于重力（0.055 vs 0.05），0.72 格/tick 以上能平飞并缓慢爬升。 */
    private static final double LIFT_COEFF = 0.055D;
    /** 升力到达满值的速度（格/tick）。 */
    private static final double LIFT_FULL_SPEED = 0.72D;
    /**
     * 俯仰角速度（度/tick）—— 按住 W/S 时每秒改变多少度。
     *
     * <p>1.8°/t = 36°/s：从平飞到 30° 抬头约 0.83 秒。旧值是「目标角 14°、按 1.1°/t
     * 逼近」，语义是开关式的；换成角速度指令后必须给足速率，否则松开就停在半路、
     * 手感比原来更闷。
     */
    private static final float PITCH_RATE = 1.8F;
    private static final float PITCH_LIMIT = 30.0F;
    /** 地面抬前轮上限（度）：起落架几何允许的机头抬起量。 */
    private static final float MAX_GROUND_PITCH_DEG = 12.0F;
    /** 地面松杆回平增益（每 tick 消除的比例）：只在地面生效，空中绝不自动回正。 */
    private static final float GROUND_PITCH_LEVEL = 0.12F;
    private static final float ROLL_LIMIT = 45.0F;
    private static final float PEDAL_RATE = 0.9F;
    private static final float ROLL_RATE = 1.6F;
    private static final float ROLL_PER_YAW = 10.0F;
    /** 起落架收放速度（1/40 per tick = 2 秒）。 */
    private static final float GEAR_RATE = 0.025F;
    /** 弹舱开合速度（1/30 per tick = 1.5 秒）。 */
    private static final float BAY_RATE = 0.0334F;

    // ---- 投弹 ----
    /** 常规 GBU-57 弹舱容量。 */
    public static final int BOMB_CAPACITY = 16;
    /** 核航弹弹舱容量：6 枚，一次投一枚。 */
    public static final int NUKE_CAPACITY = 6;
    private static final int STICK_SIZE = 4;
    private static final int STICK_INTERVAL = 4;
    private static final int BOMB_COOLDOWN = 12;
    /** 核弹投放冷却（tick）：2 秒，避免连点。 */
    private static final int NUKE_COOLDOWN = 40;

    private static final EntityDataAccessor<Integer> DATA_BOMBS =
            SynchedEntityData.defineId(B2BomberEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_NUKES =
            SynchedEntityData.defineId(B2BomberEntity.class, EntityDataSerializers.INT);
    /** 当前选中的弹种（0 常规 / 1 核），由挂载界面写入。 */
    private static final EntityDataAccessor<Integer> DATA_BOMB_TYPE =
            SynchedEntityData.defineId(B2BomberEntity.class, EntityDataSerializers.INT);
    /** 涂层完整度 0..100（只在服务端改动，客户端只读）。 */
    private static final EntityDataAccessor<Integer> DATA_COATING =
            SynchedEntityData.defineId(B2BomberEntity.class, EntityDataSerializers.INT);
    /** 电磁静默状态（服务端权威）。 */
    private static final EntityDataAccessor<Boolean> DATA_EM_SILENT =
            SynchedEntityData.defineId(B2BomberEntity.class, EntityDataSerializers.BOOLEAN);
    /** 当前标称 RCS（迎头），HUD 读数用。 */
    private static final EntityDataAccessor<Float> DATA_RCS =
            SynchedEntityData.defineId(B2BomberEntity.class, EntityDataSerializers.FLOAT);

    private int bombsLeft = BOMB_CAPACITY;
    private int nukesLeft = NUKE_CAPACITY;
    private int bombCooldown;
    private int stickLeft;
    private int stickTimer;
    /** 涂层完整度：用 float 累加（每次受击损耗可能是小数），同步时取整。 */
    private float coating = COATING_MAX;
    /** 电磁静默：关闭主动辐射，米波被动通道失去信号源。 */
    private boolean emSilent;
    /** 投弹后弹舱自动关闭倒计时（0 = 不计时）。 */
    private int bayAutoClose;

    public B2BomberEntity(EntityType<? extends B2BomberEntity> type, Level level) {
        super(type, level);
        // 停在地面时必须先放下起落架，否则出生瞬间就是机腹擦地
        this.gearLocal = 0.0F;
    }

    public B2BomberEntity(Level level) {
        this(chinese.steel.com.registry.IcbmRegistry.B2, level);
    }

    public int bombsLeft() {
        return this.entityData.get(DATA_BOMBS);
    }

    public int nukesLeft() {
        return this.entityData.get(DATA_NUKES);
    }

    /** 当前弹种：{@link GravityBombEntity#TYPE_CONVENTIONAL} / {@link GravityBombEntity#TYPE_NUKE}。 */
    public int selectedBombType() {
        return this.entityData.get(DATA_BOMB_TYPE);
    }

    /** 指定弹种的剩余数量（未知类型按常规弹处理）。 */
    public int ammoLeft(int type) {
        return type == GravityBombEntity.TYPE_NUKE ? this.nukesLeft : this.bombsLeft;
    }

    /** 当前选中弹种的剩余数量（HUD/GUI 的投放条件）。 */
    public int selectedAmmoLeft() {
        return this.ammoLeft(this.selectedBombType());
    }

    /** 指定弹种的弹舱容量。 */
    public static int capacityOf(int type) {
        return type == GravityBombEntity.TYPE_NUKE ? NUKE_CAPACITY : BOMB_CAPACITY;
    }

    /**
     * 地勤补给：装满两种弹药 + <b>重敷吸波涂层</b>。
     *
     * <p>涂层是 B-2 唯一的隐身来源，受损后必须能在地面恢复 —— 与其新造一个「维修物品」，
     * 不如复用已有的一次性地勤动作：反正在地面才能补给，语义一致。
     *
     * <p>只允许在「停在地面」时进行 —— 空中补给等于无限弹药 + 无限隐身，
     * 服务端自己做这道校验，客户端界面的按钮只是个入口。
     *
     * @return 是否真的补给了（供界面播放音效/提示）
     */
    public boolean refillAmmo() {
        if (this.level().isClientSide || !this.onSolidGround()) {
            return false;
        }
        boolean needed = this.bombsLeft < BOMB_CAPACITY || this.nukesLeft < NUKE_CAPACITY
                || this.coating < COATING_MAX;
        this.bombsLeft = BOMB_CAPACITY;
        this.nukesLeft = NUKE_CAPACITY;
        this.coating = COATING_MAX;
        this.entityData.set(DATA_BOMBS, this.bombsLeft);
        this.entityData.set(DATA_NUKES, this.nukesLeft);
        this.entityData.set(DATA_COATING, COATING_MAX);
        if (needed) {
            this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                    SoundEvents.IRON_TRAPDOOR_CLOSE, SoundSource.NEUTRAL, 1.6F, 0.6F);
            this.status("地勤完毕 · GBU " + BOMB_CAPACITY + " / 核弹 " + NUKE_CAPACITY
                    + " / 涂层 " + COATING_MAX + "%");
        }
        return needed;
    }

    /** 服务端校验后写入（也用于 NBT 载入）。 */
    public void setBombType(int type) {
        this.entityData.set(DATA_BOMB_TYPE,
                Mth.clamp(type, GravityBombEntity.TYPE_CONVENTIONAL, GravityBombEntity.TYPE_NUKE));
    }

    /**
     * 右键交互：<b>蹲下右键打开挂载界面</b>，普通右键上机。
     *
     * <p>界面打开由服务端发 {@link B2LoadoutOpenPayload} 驱动 —— 实体类在主源集，
     * 拿不到客户端 {@code Screen}；服务端先校验「玩家确实在附近」再下发。
     */
    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (this.level().isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (player.isShiftKeyDown()) {
            if (player instanceof ServerPlayer sp) {
                ServerPlayNetworking.send(sp, new B2LoadoutOpenPayload(this.getId()));
            }
            return InteractionResult.CONSUME;
        }
        return this.tryBoard(player);
    }

    @Override
    public float maxHealth() {
        return MAX_HEALTH;
    }

    @Override
    protected double seatForward() {
        return 3.0D;
    }

    @Override
    protected double seatY() {
        // 机身只有 2.23 高（模型顶面），脚底 0.45 时头顶刚好落在蒙皮下沿，
        // 第三人称看起来是「坐在座舱里」而不是半个身子露在机背上。
        return 0.45D;
    }

    @Override
    protected float explosionPower() {
        return 6.0F;
    }

    @Override
    protected float initialGear() {
        return 0.0F;
    }

    @Override
    protected double hardLandingThreshold() {
        return 0.35D;
    }

    @Override
    protected float impactDamage(double magnitude, boolean vertical) {
        // 飞翼结构强度高，但机腹擦地不吃这个公式（见 flightStep 的刮擦结算）
        return super.impactDamage(magnitude, vertical) * 0.8F;
    }

    // ---------------------------------------------------------------- 雷达 / 红外特征

    @Override
    public RcsProfile rcsProfile() {
        return RCS_PROFILE;
    }

    /** 迎头值（供 StealthState 记录标称基础 RCS）；真正的方向性由 {@link #RCS_PROFILE} 给出。 */
    @Override
    protected float baseRcsForRadar() {
        return RCS_PROFILE.front();
    }

    /**
     * 涂层完整度对 RCS 的倍率：每掉 1 点 +5%，掉光 = ×6。
     *
     * <p>0.05 × 6 = 0.3，正好回到「常规轰炸机」量级 —— 数值与旧实现里 B-2 的标量
     * 基础值一致，说明这条曲线不是拍脑袋：涂层是 B-2 唯一的隐身来源，掉了就没了。
     */
    @Override
    public float stealthRcsFactor() {
        return this.coatingRcsFactor();
    }

    /** 涂层倍率（1.0 = 完好，6.0 = 完全失效）。 */
    public float coatingRcsFactor() {
        return 1.0F + (COATING_MAX - this.coating) * 0.05F;
    }

    /**
     * 弹舱暴露倍率：按实际开度线性放大，关舱瞬间恢复。
     *
     * <p>用开度而不是布尔量：舱门开到一半时舱内反射面已经暴露一部分，1.5 秒的开合
     * 过程本身就是一段「RCS 爬升 → 回落」的窗口，玩家能靠 HUD 的暴露读数感知到。
     */
    @Override
    public float bayRcsFactor() {
        return 1.0F + (BAY_RCS_GAIN - 1.0F) * this.bay();
    }

    // ---------------------------------------------------------------- 燃油 / 电力

    @Override
    public int fuelCapacity() {
        return FUEL_CAPACITY;
    }

    @Override
    public int energyCapacity() {
        return ENERGY_CAPACITY;
    }

    @Override
    protected int fuelBurnPerSecond(float load) {
        // 2026-11-21：满推力约 13 分钟、怠速更长
        return Math.max(3, Math.round(20.0F * load));
    }

    @Override
    protected int energyDrainPerSecond(float load) {
        // 航电基础 12 FE/s + 负载 32 FE/s
        return Math.max(4, Math.round(12.0F + 32.0F * load));
    }

    /** 无加力、全程亚音速：速度对 RCS 的影响远小于战斗机（1.0 → 1.2，而非 1.0 → 2.5）。 */
    @Override
    public float speedRcsFactor() {
        float v = this.airspeed();
        if (v <= 0.8F) {
            return 1.0F;
        }
        return 1.0F + 0.2F * Mth.clamp((v - 0.8F) / 0.7F, 0.0F, 1.0F);
    }

    /**
     * 电磁静默只对米波频段生效（×0.3），厘米波火控雷达照常照射。
     *
     * <p>米波雷达的低频段包含<b>被动接收通道</b>：机载雷达高度表、数据链、敌我识别
     * 应答机都在这个波段工作，静默后这些辐射源全部关闭，被动通道失去信号源。
     * 厘米波是纯主动照射，与目标是否辐射无关，所以不受影响。
     */
    @Override
    public float emSilenceFactor(RadarBand band) {
        return this.emSilent && band == RadarBand.METER ? 0.3F : 1.0F;
    }

    @Override
    public boolean silentRunning() {
        return this.emSilent;
    }

    @Override
    public float irSignature() {
        return IR_SIGNATURE;
    }

    // ---------------------------------------------------------------- 隐身状态读写

    /** 客户端只读：涂层完整度 0..100。 */
    public int coatingPct() {
        return this.entityData.get(DATA_COATING);
    }

    /** 客户端只读：是否电磁静默。 */
    public boolean emSilent() {
        return this.entityData.get(DATA_EM_SILENT);
    }

    /** 客户端只读：迎头标称 RCS（真实值随方位在 0.05..1.0 之间变化）。 */
    public float currentRcs() {
        return this.entityData.get(DATA_RCS);
    }

    /** 服务端：迎头 RCS（含涂层、弹舱、速度全部倍率）。 */
    public float noseRcs() {
        return RadarModel.rcs(this, 0.0F);
    }

    /** 服务端：扣减涂层（受击 / 擦地）。 */
    private void wearCoating(float amount) {
        if (this.level().isClientSide || amount <= 0.0F) {
            return;
        }
        this.coating = Mth.clamp(this.coating - amount, 0.0F, COATING_MAX);
        this.entityData.set(DATA_COATING, Math.round(this.coating));
    }

    /** 服务端：电磁静默开关（客户端 N 键 → ACT_TOGGLE_EM_SILENT）。 */
    public void toggleEmSilent() {
        if (this.level().isClientSide) {
            return;
        }
        this.emSilent = !this.emSilent;
        this.entityData.set(DATA_EM_SILENT, this.emSilent);
        this.status(this.emSilent
                ? "电磁静默 · 米波被动探测 ×0.3，RWR 关闭"
                : "电磁静默解除 · RWR 恢复");
        this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                this.emSilent ? SoundEvents.IRON_TRAPDOOR_CLOSE : SoundEvents.IRON_TRAPDOOR_OPEN,
                SoundSource.NEUTRAL, 0.8F, this.emSilent ? 0.7F : 1.4F);
    }

    /** 巡航上限 1.50 格/tick：1.30 起步的撞击就是「满速撞山」，直接解体。 */
    @Override
    protected double fatalImpactSpeed() {
        return 1.30D;
    }

    /**
     * 受击：涂层随伤害损耗（0.35 / 点，单次上限 8 点）。
     *
     * <p>必须在 {@code super.hurt} 返回 true 之后再扣 —— 出生保护、己方弹药豁免、
     * 同 tick 同源去重都会被基类拦下，那些「没真正打中」的情况不该磨涂层。
     */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        boolean applied = super.hurt(source, amount);
        if (applied) {
            this.wearCoating(Mth.clamp(amount * COATING_WEAR_PER_DAMAGE, 1.0F, COATING_WEAR_CAP));
        }
        return applied;
    }

    // ---------------------------------------------------------------- 飞行

    /**
     * 固定翼飞行积分（卓越前线 {@code aircraftEngine} 的同构实现）。
     *
     * <p>与直升机同样的骨架：油门 → 推力 → 二次阻力 + 重力；差别是推力沿<b>机头方向</b>、
     * 升力只由空速决定（低于失速速度直接归零），所以必须先滑跑加速才能离地。
     *
     * <h2>操纵语言（2026-11-01 起对齐 J-20）</h2>
     * 客户端只上报两根摇杆轴（{@code throttle} = W/S、{@code collective} = Space/Ctrl），
     * 语义映射全部发生在这里 —— 改映射不用动网络报文与键位：
     * <pre>
     *   Space      加速（油门推满）
     *   左 Ctrl    减速（收油门到慢车）
     *   S          抬头
     *   W          低头
     *   A / D      方向舵（带自动压坡度）
     * </pre>
     * 为什么把俯仰从 Space 挪到 W/S：旧方案 Space = 固定 +14° 目标仰角、松手回 0，
     * 是「按住给一个角度」的开关式语义；J-20 是「按住给角速度、松手保持姿态」。
     * 两条链的操作语言不一致时，玩家在两种机型之间切换会持续按错键。现在俯仰轴与
     * J-20 完全同构（含地面 / 空中两态）。
     */
    @Override
    protected void flightStep(float throttle, float steer, float collective) {
        boolean ground = this.onSolidGround();
        // 燃油耗尽：油门目标归零，发动机只剩风车状态（无推力，靠滑翔/迫降）
        boolean pilot = (this.getControllingPassenger() instanceof Player || this.botAiPiloted())
                && VehicleResources.hasFuel(this);

        // ---- 输入重映射（全类唯一的语义映射点）----
        // throttle 轴 = W(+1) / S(-1) → 俯仰；collective 轴 = Space(+1) / Ctrl(-1) → 油门
        final float pitchCmd = -throttle;
        final float powerCmd = collective;

        // ---- 油门：Space 加速 / Ctrl 减速 / 松杆保持 ----
        float target;
        if (!pilot) {
            target = 0.0F;
        } else if (powerCmd > 0.1F) {
            target = 1.0F;
        } else if (powerCmd < -0.1F) {
            target = 0.0F;
        } else {
            target = this.power;    // 松油门保持当前推力，不因俯仰而收油
        }
        this.power = (float) approach(this.power, target, pilot ? POWER_RATE : POWER_RATE * 0.5D);
        this.rpmLocal = this.power;

        double speed = this.velocity.length();
        float authority = (float) Mth.clamp(speed / 0.60D, ground ? 0.35D : 0.12D, 1.0D);

        // ---- 俯仰：J-20 同语义（按住 = 角速度指令，松杆保持当前俯仰角）----
        // 两态（地面 / 空中）：
        //   地面：松杆回平；S 抬前轮（受 MAX_GROUND_PITCH_DEG 限制）；W 不许把机头
        //         压进跑道（低头到 0° 就停住）—— 与 J-20 的地面分支同构。
        //   空中：纯角速度指令，松杆保持、不自动回正。这是与旧 B-2 最大的差异：
        //         旧实现松手会把机头拉回 0°，等于强制平飞，俯仰根本没法保持。
        float pitchRate;
        if (ground) {
            if (Math.abs(pitchCmd) < 0.01F) {
                pitchRate = -this.pitchLocal * GROUND_PITCH_LEVEL;
            } else {
                pitchRate = pitchCmd * PITCH_RATE * authority;
            }
            if (this.pitchLocal > MAX_GROUND_PITCH_DEG) {
                pitchRate = Math.min(pitchRate, -0.4F);      // 抬轮到顶：只许回压
            } else if (this.pitchLocal < 0.0F) {
                pitchRate = Math.max(pitchRate, 0.6F);       // 不许机头扎进地面
            }
        } else {
            pitchRate = pitchCmd * PITCH_RATE * authority;
        }
        this.pitchLocal = Mth.clamp(this.pitchLocal + pitchRate, -PITCH_LIMIT, PITCH_LIMIT);

        // A(+1) 应当左转：MC 里 yaw 增大 = 右转，所以这里减
        float yawStep = -steer * PEDAL_RATE * authority;
        if (this.maySteerYaw()) {
            this.setYRot(this.getYRot() + yawStep);
        }
        this.rollLocal = stepAngle(this.rollLocal,
                Mth.clamp(-yawStep * ROLL_PER_YAW, -ROLL_LIMIT, ROLL_LIMIT),
                ROLL_RATE * authority);

        // ---- 受力 ----
        this.velocity = this.velocity.add(this.bodyForwardVector().scale(this.power * THRUST));
        double lift = LIFT_COEFF * Mth.clamp(speed / LIFT_FULL_SPEED, 0.0D, 1.0D);
        this.velocity = this.velocity.add(0.0D, lift - GRAVITY, 0.0D);

        // 阻力按“水平空速”算，而不是按含垂直分量的总速度：
        // 俯冲时 vy 变大，如果拿总速度算二次阻力，水平速度会被下降速度连带拖慢，
        // 表现为“一按 Ctrl 下降就自动减速”。垂直方向单独用较小的阻尼。
        double horizontalSpeed = Math.hypot(this.velocity.x, this.velocity.z);
        double drag = Mth.clamp(
                DRAG_BASE - DRAG_QUAD * horizontalSpeed * horizontalSpeed,
                0.50D, 0.995D);
        if (ground) {
            drag *= GROUND_DRAG;
        }
        double verticalDrag = Math.min(drag, 0.95D);
        this.velocity = new Vec3(
                this.velocity.x * drag,
                this.velocity.y * verticalDrag,
                this.velocity.z * drag);
        if (ground && this.velocity.y < 0.0D) {
            this.velocity = new Vec3(this.velocity.x, 0.0D, this.velocity.z);
        }

        // ---- 机构 ----
        this.gearLocal = Mth.approach(this.gearLocal, this.gearTarget, GEAR_RATE);
        this.bayLocal = Mth.approach(this.bayLocal, this.bayTarget, BAY_RATE);

        this.bellyScrape(ground);
    }

    /** 起落架目标 0 = 放下，1 = 收起。 */
    private float gearTarget = 0.0F;
    private float bayTarget = 0.0F;

    /** 机腹擦地：起落架收起时接地，按 tick 掉血 + 火花。 */
    private void bellyScrape(boolean ground) {
        if (!ground || this.gearLocal < 0.55F) {
            this.scrapeCooldown = 0;
            return;
        }
        if (this.scrapeCooldown > 0) {
            this.scrapeCooldown--;
            return;
        }
        this.scrapeCooldown = 6;
        if (this.level().isClientSide) {
            return;
        }
        this.applyImpact(0.55D, true, this.position());
        // 机腹擦地会直接磨掉蒙皮上的吸波涂层
        this.wearCoating(1.5F);
        if (this.level() instanceof ServerLevel sl) {
            sl.sendParticles(ParticleTypes.LAVA, this.getX(), this.getY() + 0.2D, this.getZ(),
                    6, 1.2D, 0.1D, 1.2D, 0.0D);
            sl.playSound(null, this.getX(), this.getY(), this.getZ(),
                    SoundEvents.STONE_BREAK, SoundSource.NEUTRAL, 1.4F, 0.5F);
        }
        this.status("起落架未放下 · 机腹擦地");
    }

    private int scrapeCooldown;

    @Override
    protected void updateAim(float aimYaw, float aimPitch) {
        super.updateAim(aimYaw, aimPitch);
    }

    @Override
    protected void toggleGear() {
        if (this.level().isClientSide) {
            return;
        }
        if (this.gearTarget > 0.5F) {
            this.gearTarget = 0.0F;
            this.status("起落架放下");
        } else {
            if (this.onSolidGround()) {
                this.status("必须先离地才能收起落架");
                return;
            }
            this.gearTarget = 1.0F;
            this.status("起落架收起");
        }
        this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                this.gearTarget > 0.5F ? SoundEvents.PISTON_CONTRACT : SoundEvents.PISTON_EXTEND,
                SoundSource.NEUTRAL, 1.4F, 0.75F);
    }

    /** 弹舱开关（客户端 H 键 → ACT_TOGGLE_BAY）。 */
    @Override
    protected void toggleBay() {
        if (this.level().isClientSide) {
            return;
        }
        // 玩家手动操作优先于自动关舱：一旦手动开关，倒计时作废
        this.bayAutoClose = 0;
        this.bayTarget = this.bayTarget > 0.5F ? 0.0F : 1.0F;
        this.status(this.bayTarget > 0.5F ? "弹舱开启" : "弹舱关闭");
        this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                this.bayTarget > 0.5F ? SoundEvents.IRON_TRAPDOOR_OPEN : SoundEvents.IRON_TRAPDOOR_CLOSE,
                SoundSource.NEUTRAL, 1.6F, 0.6F);
    }

    /**
     * 投弹后的自动关舱倒计时（3 秒）。
     *
     * <p>开舱状态下 RCS 乘以 {@link #BAY_RCS_GAIN}，是整机唯一的强暴露窗口；
     * 让它由投弹动作自动收尾，暴露时长就是「投弹批次 + 3 秒」而不是「玩家想起来关」。
     * 玩家随时可以按 H 手动开关，手动操作会清掉倒计时。
     */
    private void tickBayAutoClose() {
        if (this.bayAutoClose <= 0) {
            return;
        }
        if (--this.bayAutoClose > 0) {
            return;
        }
        if (this.bayTarget > 0.5F) {
            this.bayTarget = 0.0F;
            this.status("弹舱自动关闭 · 暴露窗口结束");
            this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                    SoundEvents.IRON_TRAPDOOR_CLOSE, SoundSource.NEUTRAL, 1.6F, 0.6F);
        }
    }

    // ---------------------------------------------------------------- 服务端

    @Override
    protected void weaponTick() {
        if (this.bombCooldown > 0) {
            this.bombCooldown--;
        }
        this.tickBayAutoClose();
        switch (this.pendingAction) {
            case AircraftControlPayload.ACT_FIRE_PRIMARY -> this.requestBombs(1);
            case AircraftControlPayload.ACT_FIRE_SECONDARY -> this.requestBombs(STICK_SIZE);
            case AircraftControlPayload.ACT_TOGGLE_BAY -> this.toggleBay();
            case AircraftControlPayload.ACT_TOGGLE_EM_SILENT -> this.toggleEmSilent();
            default -> {
            }
        }

        // 连投队列：每 STICK_INTERVAL tick 放一枚
        if (this.stickLeft > 0) {
            if (--this.stickTimer <= 0) {
                this.stickTimer = STICK_INTERVAL;
                if (this.dropBomb()) {
                    this.stickLeft--;
                } else {
                    this.stickLeft = 0;
                }
            }
        }
    }

    private void requestBombs(int count) {
        if (!VehicleResources.hasEnergy(this)) {
            this.status("电力不足 · 弹舱与投弹系统离线");
            return;
        }
        if (this.bombCooldown > 0) {
            return;
        }
        if (this.bayLocal < 0.85F) {
            this.status("弹舱未打开（H 键）");
            return;
        }
        int type = this.selectedBombType();
        int pool = this.ammoLeft(type);
        if (pool <= 0) {
            // 当前弹种打空：自动切到另一种还有库存的弹，保证能继续投弹；
            // 玩家仍可随时用挂载界面/J 键手动切回来。
            int other = type == GravityBombEntity.TYPE_NUKE
                    ? GravityBombEntity.TYPE_CONVENTIONAL
                    : GravityBombEntity.TYPE_NUKE;
            int otherPool = this.ammoLeft(other);
            if (otherPool <= 0) {
                this.status("弹舱已空 · 请返航补给");
                return;
            }
            this.setBombType(other);
            type = other;
            pool = otherPool;
            this.status((other == GravityBombEntity.TYPE_NUKE ? "核航弹" : "GBU")
                    + " 自动接管 · 剩余 " + pool);
        }
        boolean nuke = type == GravityBombEntity.TYPE_NUKE;
        this.stickLeft = Math.min(nuke ? 1 : count, pool);
        this.stickTimer = 0;
        this.bombCooldown = nuke ? NUKE_COOLDOWN : BOMB_COOLDOWN;
    }

    // ---------------------------------------------------------------- 人机 PVP 战斗端口

    /**
     * 人机（BotCombat）对地投弹：确保弹舱打开后进入连投队列（与玩家
     * {@code requestBombs} 同一队列与冷却，只是弹种由 BotCombat 按集群规则显式指定）。
     *
     * <p>舱门动画期间返回 false，BotCombat 下一 tick 重试。核弹冷却比常规弹长
     * （{@code NUKE_COOLDOWN}），与玩家侧一致。
     */
    @Override
    public boolean botDropBombs(int count, boolean nuke) {
        if (this.level().isClientSide || this.bombCooldown > 0
                || !VehicleResources.hasEnergy(this)) {
            return false;
        }
        if (this.bayLocal < 0.85F) {
            if (this.bayTarget < 0.5F) {
                this.toggleBay();
            }
            return false;
        }
        int type = nuke ? GravityBombEntity.TYPE_NUKE : GravityBombEntity.TYPE_CONVENTIONAL;
        if (this.ammoLeft(type) <= 0) {
            return false;
        }
        this.setBombType(type);
        this.stickLeft = Math.min(nuke ? 1 : count, this.ammoLeft(type));
        this.stickTimer = 0;
        this.bombCooldown = nuke ? NUKE_COOLDOWN : BOMB_COOLDOWN;
        return true;
    }

    /** 人机装填：常规弹 + 核航弹直接置满（无人版补给，不受 {@code onSolidGround} 闸门）。 */
    @Override
    public void botRearm() {
        if (this.level().isClientSide) {
            return;
        }
        this.bombsLeft = BOMB_CAPACITY;
        this.nukesLeft = NUKE_CAPACITY;
        this.entityData.set(DATA_BOMBS, this.bombsLeft);
        this.entityData.set(DATA_NUKES, this.nukesLeft);
    }

    @Override
    public boolean botHasAmmo() {
        return this.bombsLeft > 0 || this.nukesLeft > 0;
    }

    /** 投放一枚炸弹；返回是否成功。 */
    private boolean dropBomb() {
        if (!VehicleResources.hasEnergy(this)) {
            this.status("电力不足 · 投弹系统离线");
            return false;
        }
        int type = this.selectedBombType();
        int pool = this.ammoLeft(type);
        if (pool <= 0) {
            // 连投队列进行到一半时当前弹种耗尽：同样自动切到另一种。
            int other = type == GravityBombEntity.TYPE_NUKE
                    ? GravityBombEntity.TYPE_CONVENTIONAL
                    : GravityBombEntity.TYPE_NUKE;
            int otherPool = this.ammoLeft(other);
            if (otherPool <= 0) {
                this.status("弹舱已空 · 请返航补给");
                return false;
            }
            this.setBombType(other);
            type = other;
            pool = otherPool;
        }
        boolean nuke = type == GravityBombEntity.TYPE_NUKE;
        if (nuke) {
            this.nukesLeft--;
            this.entityData.set(DATA_NUKES, this.nukesLeft);
        } else {
            this.bombsLeft--;
            this.entityData.set(DATA_BOMBS, this.bombsLeft);
        }
        // 两个弹舱交替：模型 z −1.2 / +1.2
        int remaining = this.ammoLeft(type);
        double mz = (remaining % 2) == 0 ? -1.2D : 1.2D;
        Vec3 origin = this.modelToWorld(0.0D, nuke ? 0.70D : 0.85D, mz);
        // 继承速度直接取本机的速度矢量：有人驾驶时服务端不做 move()，
        // getDeltaMovement() 基本是零，炸弹会「掉了就停」。
        Vec3 inherited = this.velocity.scale(0.65D);
        GravityBombEntity bomb = new GravityBombEntity(this.level(), this, origin, inherited,
                nuke ? GravityBombEntity.TYPE_NUKE : GravityBombEntity.TYPE_CONVENTIONAL);
        this.level().addFreshEntity(bomb);
        // 投弹即进入暴露窗口：3 秒后自动关舱，除非玩家手动干预
        this.bayAutoClose = BAY_AUTO_CLOSE_TICKS;

        if (this.level() instanceof ServerLevel sl) {
            sl.sendParticles(ParticleTypes.CLOUD, origin.x, origin.y, origin.z,
                    4, 0.2D, 0.1D, 0.2D, 0.02D);
            sl.playSound(null, origin.x, origin.y, origin.z, SoundEvents.IRON_TRAPDOOR_CLOSE,
                    SoundSource.NEUTRAL, 1.2F, 0.5F);
        }
        this.status(nuke ? "投放核航弹 · 剩余 " + this.nukesLeft
                : "投弹 · 剩余 " + this.bombsLeft);
        return true;
    }

    // ---------------------------------------------------------------- 同步 / NBT

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(DATA_BOMBS, BOMB_CAPACITY);
        this.entityData.define(DATA_NUKES, NUKE_CAPACITY);
        this.entityData.define(DATA_BOMB_TYPE, GravityBombEntity.TYPE_CONVENTIONAL);
        this.entityData.define(DATA_COATING, COATING_MAX);
        this.entityData.define(DATA_EM_SILENT, false);
        this.entityData.define(DATA_RCS, RCS_PROFILE.front());
    }

    @Override
    protected void pushExtraSync() {
        this.entityData.set(DATA_BOMBS, this.bombsLeft);
        this.entityData.set(DATA_NUKES, this.nukesLeft);
        this.entityData.set(DATA_GEAR, this.gearLocal);
        this.entityData.set(DATA_BAY, this.bayLocal);
        this.entityData.set(DATA_COATING, Math.round(this.coating));
        this.entityData.set(DATA_EM_SILENT, this.emSilent);
        // HUD 读数：迎头 RCS（含涂层/弹舱/速度），与雷达扫描用的是同一个合成函数
        this.entityData.set(DATA_RCS, this.noseRcs());
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        this.bombsLeft = tag.contains("Bombs") ? tag.getInt("Bombs") : BOMB_CAPACITY;
        this.nukesLeft = tag.contains("Nukes") ? tag.getInt("Nukes") : NUKE_CAPACITY;
        this.setBombType(tag.contains("BombType") ? tag.getInt("BombType")
                : GravityBombEntity.TYPE_CONVENTIONAL);
        this.gearTarget = tag.getFloat("GearTarget");
        this.bayTarget = tag.getFloat("BayTarget");
        // 涂层随存档保留：靠受损累积的隐身劣化必须能在重启后继续
        this.coating = tag.contains("Coating")
                ? Mth.clamp(tag.getFloat("Coating"), 0.0F, COATING_MAX) : COATING_MAX;
        this.emSilent = tag.getBoolean("EmSilent");
        this.entityData.set(DATA_BOMBS, this.bombsLeft);
        this.entityData.set(DATA_NUKES, this.nukesLeft);
        this.entityData.set(DATA_COATING, Math.round(this.coating));
        this.entityData.set(DATA_EM_SILENT, this.emSilent);
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putInt("Bombs", this.bombsLeft);
        tag.putInt("Nukes", this.nukesLeft);
        tag.putInt("BombType", this.selectedBombType());
        tag.putFloat("GearTarget", this.gearTarget);
        tag.putFloat("BayTarget", this.bayTarget);
        tag.putFloat("Coating", this.coating);
        tag.putBoolean("EmSilent", this.emSilent);
    }

    /**
     * 视锥剔除：翼展 22 格、机长 9.2 格。按碰撞箱（6×2.6）裁会在屏幕边缘
     * 把整片机翼裁掉，这里用固定包络。
     */
    @Override
    public AABB getBoundingBoxForCulling() {
        return new AABB(-11.4D, -0.4D, -5.0D, 11.4D, 2.8D, 5.0D)
                .move(this.getX(), this.getY(), this.getZ());
    }

    public double maxSpeed() {
        return MAX_SPEED;
    }
}
