package chinese.steel.com.entity;

import chinese.steel.com.net.AircraftControlPayload;
import chinese.steel.com.registry.IcbmRegistry;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * <b>AH-64 武装直升机</b>（双座攻击直升机，可驾驶 / 悬停 / 机炮 / 锁定制导导弹）。
 *
 * <h2>飞行模型（卓越前线 {@code helicopterEngine} 同构）</h2>
 * <ul>
 *   <li><b>没有「按 W 直接前进」</b>：总距只沿旋翼轴产生升力（0..0.12 × 0.66），
 *       前进靠压机头把升力矢量倾斜出去；速度是动量，松杆不会立刻停住。</li>
 *   <li><b>总距自动配平 = 定高</b>：目标是「重力 /(升力系数 × cos俯仰 × cos滚转)」，
 *       所以压机头 32° 时总距会自动补到 0.107，<b>按 W 只前进、不升降</b>
 *       （实测掉高 &lt; 0.2 格）。松杆即定高悬停。</li>
 *   <li><b>Space 上升 / Ctrl 下降</b>：Ctrl 给的是「定高总距 × 0.70」，终端下降
 *       −0.34 格/tick（−6.8 格/s），低于硬着陆阈值 0.45，可以平稳落地；
 *       旧版把总距直接打到 0（−1.14 格/tick），一落地就判硬着陆。</li>
 *   <li><b>W 低头 −32°（前飞，巡航 1.19 格/tick ≈ 85 km/h）/ S 抬头 +10°（减速）</b>：俯仰由 W/S 直接驱动，
 *       姿态与自由视角解耦 —— 视线抬回地平线不会把机头拉平，前飞得以保持。</li>
 *   <li><b>A/D</b>：尾桨转向（40°/s）；转弯按偏航速率自动压坡度（最多 32°）；
 *       <b>鼠标</b>只管自由视角与机炮瞄准，不再绑定姿态。</li>
 *   <li><b>阻力</b>：水平 0.96 − 0.02v²（二次阻力，越快越难加速），垂直 0.95 阻尼，
 *       地面另有 0.85 摩擦 —— 悬停/侧滑/俯冲的手感差异全部来自这里。</li>
 * </ul>
 *
 * <h2>碰撞事件</h2>
 * <ol>
 *   <li><b>水平撞击</b>：客户端本地 {@code move()} 被挡住且速度超过 0.28 → 上报
 *       {@code ACT_IMPACT}，服务端按速度结算伤害（0.28 以下只是蹭了一下）。</li>
 *   <li><b>硬着陆</b>：下沉速度 &gt; 0.45 格/tick 触地 → 服务端自行结算（不信任客户端）。</li>
 *   <li><b>旋翼打桨</b>：旋翼盘（半径 5.52 = 4.6 × MODEL_SCALE，8 点采样）扫到方块 → 掉转速 + 结构伤害。
 *       贴着山体横飞、钻进树冠都会触发，这是直升机最典型的「碰撞事件」。</li>
 * </ol>
 *
 * <h2>武器</h2>
 * <ul>
 *   <li><b>左键</b>：M230 30mm 机炮，12 发一个点射（2 tick/发），沿驾驶员视线射击，
 *       炮塔相对机体可偏转 ±110°、俯仰 −70°~+18°；命中判定走服务端射线。</li>
 *   <li><b>右键</b>：两侧短翼各 1 发制导导弹（共 2 发/次），共 2 组。按住 [Z] 座舱锁定
 *       （30° 锥 / 300 格）后导弹追踪锁定目标；无锁定则沿驾驶员视线直射。</li>
 *   <li><b>J（热诱弹）</b>：一波 3 秒、每 4 tick 左右各投 2 枚，共 15 轮（60 枚）；
 *       弹尽 5 秒后自动补满。<b>驾驶位与武器官位都能触发</b>，共用同一份波次/冷却状态。</li>
 * </ul>
 */
public class Ah64Entity extends AbstractAircraftEntity implements SeekLockable {

    /**
     * 机体整体缩放系数：渲染模型、碰撞箱、座位/眼位、机炮与火箭发射点、
     * 旋翼打桨半径、第三人称相机距离、阴影半径全部共用这一个系数。
     *
     * <p>2026-11-07 用户要求「在当前大小基础继续增大一些」：取 1.20 倍后
     * 旋翼直径 13.2 格、机身长 14.9 格、高 4.5 格（原 11 / 12.4 / 3.76）。
     * 只改这一个常量即可整体缩放，不要在别处再写魔数。
     */
    public static final double MODEL_SCALE = 1.20D;

    public static final float WIDTH = 3.0F * (float) MODEL_SCALE;
    public static final float HEIGHT = 3.0F * (float) MODEL_SCALE;
    public static final float MAX_HEALTH = 260.0F;

    /** 燃油容量（mB）：满功率约 200 秒。 */
    public static final int FUEL_CAPACITY = 4_000;
    /** 电力容量（FE）：航电与武器系统。 */
    public static final int ENERGY_CAPACITY = 20_000;

    // ---- 飞行（卓越前线 Helicopter 引擎同构：功率 → 沿旋翼轴升力 → 二次阻力）----
    /** 总距上限：32° 低头定高需 0.107，0.14 留出爬升余量。 */
    private static final float POWER_MAX = 0.14F;
    /** 仪表/旋翼动画的满刻度（悬停 ≈76%，满总距 100%）。 */
    private static final float DISPLAY_POWER_MAX = 0.12F;
    /** Ctrl 下降时的总距 = 定高总距 × 该系数：终端 −0.36 格/tick，低于硬着陆阈值 0.45。 */
    private static final float DESCEND_FACTOR = 0.70F;
    /** 总距变化速率（每 tick）：增 0.006 / 减 0.005 —— 起转 1.2 秒、收油 1.4 秒。 */
    private static final float POWER_RATE_UP = 0.006F;
    private static final float POWER_RATE_DOWN = 0.005F;
    private static final double LIFT_COEFF = 0.66D;
    /** 直升机重力略小于默认 0.08：满总距(0.14)时爬升终端 ≈0.61 格/tick。 */
    private static final double GRAVITY = 0.06D;
    /** 水平阻力 = DRAG_BASE − DRAG_QUAD × v²：与 32° 低头配合把巡航定在 1.19 格/tick（85 km/h）。 */
    private static final double DRAG_BASE = 0.980D;
    private static final double DRAG_QUAD = 0.007D;
    /** 垂直阻尼：比水平大，避免升降像电梯。 */
    private static final double DRAG_Y = 0.95D;
    private static final double GROUND_FRICTION = 0.85D;
    /** W 低头角（度）：定高前提下水平加速度 = g·tan(pitch)，实测巡航 1.19 格/tick（85 km/h）。 */
    private static final float PITCH_FORWARD = 32.0F;
    /** S 抬头角（度）：减速 / 后飞。 */
    private static final float PITCH_BACK = 10.0F;
    private static final float PITCH_LIMIT = 32.0F;
    private static final float ROLL_LIMIT = 32.0F;
    /** A/D 尾桨偏航（度/tick）。 */
    private static final float PEDAL_RATE = 2.0F;
    private static final float PITCH_RATE = 2.2F;
    private static final float ROLL_RATE = 2.8F;
    /** 转弯自动压坡度：横滚 = −偏航速率 × 该系数。 */
    private static final float ROLL_PER_YAW = 7.0F;
    /** 旋翼打桨判定半径（格）：留 0.9 的余量（桨尖 6.6，打到墙通常先碰到 5.52 一圈）。 */
    private static final double ROTOR_STRIKE_RADIUS = 4.6D * MODEL_SCALE;
    /** 低于该水平速度不判打桨（格/tick）：悬停贴近山坡时不误报。 */
    private static final double ROTOR_STRIKE_MIN_SPEED = 0.20D;

    // ---- 机炮 ----
    private static final int GUN_INTERVAL = 2;
    private static final float GUN_DAMAGE = 6.0F;
    private static final double GUN_RANGE = 96.0D;
    private static final int GUN_AMMO_MAX = 1200;
    /** 射击音重触发周期（tick）：素材只有 1.167 s，长按需按节拍续播。 */
    private static final int GUN_SFX_INTERVAL = 20;
    /** 机炮相对机体的偏转限制（度）。 */
    private static final float GUN_YAW_LIMIT = 110.0F;
    private static final float GUN_PITCH_MIN = -70.0F;
    private static final float GUN_PITCH_MAX = 18.0F;

    // ---- 短翼导弹（右键：制导化，锁定体系与 J-20/F-14 同源）----
    /** 每次齐射的导弹数（两侧各 1 发）。 */
    private static final int ROCKET_SALVO = 2;
    private static final int ROCKET_SALVO_MAX = 2;
    private static final int ROCKET_COOLDOWN = 80;
    /** 导弹飞行包线：直升机弹比喷气机弹慢、转向略钝，10 秒寿命（≈480 格弹道）。 */
    private static final double MISSILE_MAX_SPEED = 2.40D;
    private static final float MISSILE_TURN_DEG = 12.0F;
    private static final int MISSILE_MAX_LIFE = 200;

    // ---- 座舱锁定（SeekLockable，与 J-20/F-14 同一套 MissileSeek 交互）----
    /** 视线锥半角（度）：略宽于喷气机，便于直升机机动中捕获。 */
    public static final double SEEK_CONE = 30.0D;
    /** 最大锁定距离（格）：短于喷气机（420），符合直升机交战距离。 */
    public static final double SEEK_RANGE = 300.0D;
    /** 锁定结果保活窗口（tick）：客户端每 20 tick 重发，超时自动解除。 */
    public static final int SEEK_HOLD_TICKS = 40;

    // ---- 热诱弹（与 J-20 同节奏：一波 3 秒、每 4 tick 一轮（左右各 2 枚）、弹尽 5 秒补满）----
    /** 一波投放持续时间（tick）。 */
    public static final int FLARE_BURST_TICKS = 60;
    /** 每 {@value} tick 投一轮（左右各 2 枚，共 4 枚/轮）。 */
    public static final int FLARE_BURST_INTERVAL = 4;
    /** 波次冷却（tick）：一波打完后重新可用。 */
    public static final int FLARE_BURST_COOLDOWN = 100;
    /** 弹尽自动补满时长（tick）。 */
    public static final int FLARE_RELOAD_TICKS = 100;
    /** 挂载量（投放单位，1 单位 = 左右各 2 枚）。 */
    public static final int FLARE_COUNT = FLARE_BURST_TICKS / FLARE_BURST_INTERVAL;
    /**
     * 热诱弹发射器挂点（模型空间，机身尾段两侧）：乘 {@link #MODEL_SCALE} 后使用。
     *
     * <p>AH-64 的 AN/ALE-47 干扰弹发射器就在尾梁两侧，从机身中部抛放会直接穿进
     * 短翼/火箭巢里；取 z = 3.2（机头为 −z）落在尾梁前段、水平安定面之前。
     */
    private static final double FLARE_POD_X = 0.95D;
    private static final double FLARE_POD_Y = 1.15D;
    private static final double FLARE_POD_Z = 3.20D;

    // ---- 模型实测（tools/bake_aircraft.py 输出，单位 = 方块）----
    // 以下全是「模型空间」坐标，必须与渲染模型一起乘 MODEL_SCALE，
    // 否则放大后枪口/桨毂/打桨判定会停在旧尺寸上。
    /** 主旋翼桨毂（旋转轴）。 */
    public static final double ROTOR_HUB_Y = 2.8714D * MODEL_SCALE;
    public static final double ROTOR_HUB_Z = -1.854D * MODEL_SCALE;
    /** 尾桨轴（在垂直安定面左侧）。 */
    public static final double TAIL_HUB_X = -0.548D * MODEL_SCALE;
    public static final double TAIL_HUB_Y = 2.2493D * MODEL_SCALE;
    public static final double TAIL_HUB_Z = 4.5284D * MODEL_SCALE;
    /** 机炮枢轴（机鼻下方）与炮口前伸。 */
    public static final double GUN_PIVOT_Y = 1.3644D * MODEL_SCALE;
    public static final double GUN_PIVOT_Z = -5.1554D * MODEL_SCALE;
    private static final double GUN_BARREL = 0.26D * MODEL_SCALE;

    private static final EntityDataAccessor<Integer> DATA_AMMO =
            SynchedEntityData.defineId(Ah64Entity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_ROCKETS =
            SynchedEntityData.defineId(Ah64Entity.class, EntityDataSerializers.INT);
    /** 剩余热诱弹（单位 = 一对）：0..{@link #FLARE_COUNT}。 */
    private static final EntityDataAccessor<Byte> DATA_FLARE_COUNT =
            SynchedEntityData.defineId(Ah64Entity.class, EntityDataSerializers.BYTE);

    private int gunAmmo = GUN_AMMO_MAX;
    private int rocketSalvosLeft = ROCKET_SALVO_MAX;
    private int gunTickCounter;
    private int gunSfxCooldown;
    private int rocketCooldown;
    private int rotorStrikeCooldown;

    /** 座舱锁定目标 id（服务端采纳客户端 MissileSeek 的结果）：-1 = 无。 */
    private int seekTargetId = -1;
    /** 锁定保活窗口（tick）：客户端定期重发，过期自动解除。 */
    private int seekHoldTicks;

    /** 本波还剩几对未投；>0 表示波次进行中。 */
    private int flareBurstRemaining;
    /** 距下一对投放的 tick 计数。 */
    private int flareBurstTimer;
    /** 本波打完后到何时才能再次开启（tickCount 基准）。 */
    private int flareBurstCooldownTick;
    /** 弹尽后到何时补满（tickCount 基准），0 = 不需要补。 */
    private int flareReloadAtTick;

    /** 客户端旋翼角（上一 tick / 当前 tick），渲染插值用。 */
    private float rotorAnglePrev;
    private float rotorAngleCur;

    public Ah64Entity(EntityType<? extends Ah64Entity> type, Level level) {
        super(type, level);
    }

    public Ah64Entity(Level level) {
        this(chinese.steel.com.registry.IcbmRegistry.AH64, level);
    }

    public int gunAmmo() {
        return this.entityData.get(DATA_AMMO);
    }

    public int rocketSalvos() {
        return this.entityData.get(DATA_ROCKETS);
    }

    /** 剩余热诱弹（单位 = 一对，HUD 显示用）。 */
    public int flareCount() {
        return this.entityData.get(DATA_FLARE_COUNT) & 0xFF;
    }

    /** 本波还剩几对未投（>0 = 投放中）。 */
    public int flareBurstLeft() {
        return this.flareBurstRemaining;
    }

    /** 是否正在连投（HUD 反馈用）。 */
    public boolean releasingFlares() {
        return this.flareBurstRemaining > 0;
    }

    /** 渲染用旋翼角（度）。 */
    /**
     * 客户端音效读取的旋翼转速 0..1。
     *
     * <p>与 {@link #tick()} 里驱动旋翼动画用的是同一个取值口径
     * （本地驾驶员读本地预测值，旁观者读同步值）—— 两者若不一致，
     * 会出现"桨叶转得快但声音慢半拍"。
     */
    public float rotorRpmForSound() {
        return this.isLocalDriver() ? this.rpmLocal : this.rpm();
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
        // 2026-11-21：消耗速率减半，满功率约 400 秒、怠速约 30 分钟
        return Math.max(2, Math.round(10.0F * load));
    }

    @Override
    protected int energyDrainPerSecond(float load) {
        // 航电基础 8 FE/s + 负载 24 FE/s（满功率约 10 分钟）
        return Math.max(4, Math.round(8.0F + 24.0F * load));
    }

    public float rotorAngle(float partialTicks) {
        return Mth.lerp(partialTicks, this.rotorAnglePrev, this.rotorAngleCur);
    }

    @Override
    public float maxHealth() {
        return MAX_HEALTH;
    }

    @Override
    protected double seatForward() {
        // 座舱在机身 z −4.4..−2.4（tools 实测），取中段前座；3.75 再往前一点。
        // 模型放大后座舱跟着外移，座位必须同比缩放，否则驾驶员会坐进机鼻里。
        return 3.75D * MODEL_SCALE;
    }

    @Override
    protected double seatY() {
        // 座舱几何随模型同比放大（0.60 → 0.72），但玩家眼高固定 1.62 格：
        // 若只乘 MODEL_SCALE，眼睛会相对盖顶下沉 (1.20−1)×1.62 ≈ 0.32 格，
        // 第一人称相机就落进不透明舱盖内部、被内壁挡住。
        // 这里把这段差值补回来，保持「眼睛 ≈ 盖顶」的原关系：
        //   脚底 1.04 → 眼睛 2.66，盖顶 2.24×1.20 = 2.69
        // 第三人称看玩家像坐在座椅上（脚底比舱底高 0.32），比第一人称失效好。
        return 0.60D * MODEL_SCALE + 1.62D * (MODEL_SCALE - 1.0D);
    }

    // ---------------------------------------------------------------- 双座位

    /** 座位总数：0 号 = 驾驶员（控制者），1 号 = 武器官 / 副驾驶（纯乘客）。 */
    private static final int SEAT_COUNT = 2;

    /**
     * 副驾驶座位（模型 z，座舱后段）。驾驶位在 3.75，座舱后沿在 2.4 ——
     * 取 2.70 正好落在舱盖内、驾驶位后方，两人不会穿模。
     */
    private static final double COPILOT_SEAT_FORWARD = 2.70D;

    /** 副驾驶座位基准高度（模型系），比驾驶位略低，与纵列座舱的前低后高一致。 */
    private static final double COPILOT_SEAT_Y = 0.50D;

    // ---------------------------------------------------------------- 武器操作权

    /**
     * 武器官（副驾驶）：机上不是驾驶员的那名乘员。
     *
     * <p>AH-64 的纵列座舱在现实中就是「前座武器官操作链炮、后座飞行员管飞行」，
     * 这里按同一分工：机炮与火箭巢归武器官，飞行控制归驾驶员。
     */
    public Entity gunner() {
        for (Entity p : this.getPassengers()) {
            // 只认玩家：万一有生物被挤进武器官位，不能让它把驾驶员的武器也锁掉
            if (!this.isPilot(p) && p instanceof Player) {
                return p;
            }
        }
        return null;
    }

    public boolean hasGunner() {
        return this.gunner() != null;
    }

    /** 该乘员是否坐的是武器官位。 */
    public boolean isGunner(Entity e) {
        return e != null && this.hasPassenger(e) && !this.isPilot(e);
    }

    /**
     * 当前持有武器操作权的人。
     *
     * <p>有武器官就归武器官；<b>没有武器官时回落到驾驶员</b>——单人驾驶时若把武器
     * 彻底上锁，直升机就成了没有牙齿的观光机。
     */
    public Entity weaponOperator() {
        Entity g = this.gunner();
        return g != null ? g : this.getControllingPassenger();
    }

    public boolean operatesWeapons(Entity e) {
        return e != null && e == this.weaponOperator();
    }

    /** 有武器官时，驾驶员的开火按键不再生效（见 {@link #acceptsPilotFire()} 的注释）。 */
    @Override
    protected boolean acceptsPilotFire() {
        return !this.hasGunner();
    }

    /**
     * 武器官上报的一帧：瞄准角 + 开火 / 热诱弹动作。
     *
     * <p>只取瞄准、开火、热诱弹三项，飞行输入完全忽略——武器官不该能碰到总距和周期变距。
     *
     * <p><b>热诱弹不区分座位</b>：驾驶员与武器官都能投，所以这里与
     * {@link AbstractAircraftEntity#applyControl} 走同一个 {@link #releaseFlare()}。
     * 波次开启本身有「进行中/冷却中/无弹」三重闸门，两人同 tick 按键也只会开一波。
     */
    public void applyGunControl(float aimYaw, float aimPitch, byte action) {
        if (this.level().isClientSide) {
            return;
        }
        this.aimYawWorld = aimYaw;
        this.aimPitchWorld = aimPitch;
        switch (action) {
            case AircraftControlPayload.ACT_FIRE_PRIMARY,
                 AircraftControlPayload.ACT_FIRE_SECONDARY -> this.pendingAction = action;
            case AircraftControlPayload.ACT_FLARE -> this.releaseFlare();
            default -> {
            }
        }
    }

    /** 机炮有效射程（HUD 目标距离判定用）。 */
    public double gunRange() {
        return GUN_RANGE;
    }

    /** 换座冷却（tick）：鼠标滚轮每次切换后 2 秒内不再响应。 */
    private static final int SEAT_SWITCH_COOLDOWN = 40;
    private int lastSeatSwitchTick = -SEAT_SWITCH_COOLDOWN;

    /**
     * 换座请求（鼠标滚轮，服务端权威）。
     *
     * <p>只允许换到<b>空座位</b>，不做两人对调：
     * <ul>
     *   <li>对调意味着一个人就能强行把另一个人从驾驶位挪走、并夺走飞控——
     *       多人服里这是抢机，不是换座；</li>
     *   <li>驾驶位的同伴离机/掉线后座位变空，剩下的人滚一下就能接管，
     *       需要接管的场景本来就已被覆盖。</li>
     * </ul>
     *
     * <p>另一个限制：<b>飞行中不能离开驾驶位</b>。驾驶员移到空着的武器官位会让
     * {@code getControllingPassenger()} 立刻变 null，飞机当场失去控制往下掉——
     * 那不是「换座」，那是跳机。地面上（已驻机）允许，方便先坐进后座等别人来开。
     *
     * <p>换座只改 {@link #DATA_PILOT}，不动乘客表：{@code positionRider} 每 tick
     * 按归属重算位置，所以下一 tick 人就落到对应座位了。
     */
    public void requestSeatSwitch(Player player) {
        if (this.level().isClientSide || !this.hasPassenger(player)) {
            return;
        }
        if (this.tickCount - this.lastSeatSwitchTick < SEAT_SWITCH_COOLDOWN) {
            return;
        }
        for (Entity p : this.getPassengers()) {
            if (p != player) {
                this.tell(player, "另一个座位有人，无法换位");
                return;
            }
        }
        if (this.isPilot(player)) {
            if (this.isFlying()) {
                this.tell(player, "飞行中不能离开驾驶位");
                return;
            }
            this.lastSeatSwitchTick = this.tickCount;
            this.setPilot(null);
            this.tell(player, "已换到武器官位");
            return;
        }
        this.lastSeatSwitchTick = this.tickCount;
        this.setPilot(player);
        this.tell(player, "已换到驾驶位");
    }

    private void tell(Entity e, String text) {
        if (e instanceof Player p) {
            p.displayClientMessage(Component.literal(text), true);
        }
    }

    /** 双座机：0 号 = 驾驶位（控制位），1 号 = 武器官 / 副驾驶（纯乘客）。 */
    @Override
    protected int seatCount() {
        return SEAT_COUNT;
    }

    /**
     * 座位偏移：0 号 = 驾驶位，1 号 = 武器官位。
     *
     * <p>与驾驶位同一套约束——座位偏移必须走完整机体变换（含俯仰/滚转），只随
     * yaw 旋转的话，机头一压低坐在机鼻处的乘员就会「飘」到机身外半空。
     * Y 项同样要补眼高差（见 {@link #seatY()} 的推导），否则副驾驶的第一人称
     * 会被舱盖内壁挡住。
     *
     * <p>这份偏移同时被「上机瞄准选座」使用（{@link #seatUnderCrosshair}），
     * 所以必须只有一处定义——否则点击判定与实际落座会错位。
     */
    @Override
    protected Vec3 seatOffset(int seat) {
        if (seat == 0) {
            return super.seatOffset(0);
        }
        return this.bodyOffset(0.0D,
                COPILOT_SEAT_Y * MODEL_SCALE + 1.62D * (MODEL_SCALE - 1.0D),
                -COPILOT_SEAT_FORWARD * MODEL_SCALE);
    }

    /**
     * 双座位定位：驾驶位看 {@link #isPilot}，其余乘员一律坐武器官位。
     *
     * <p>用「是不是驾驶位」而不是「乘客表下标」来决定座位：飞行员先下机、武器官
     * 留在机上时，武器官的下标会变成 0，按下标算就会把他挪到驾驶位去。
     */
    @Override
    protected void positionRider(Entity passenger, Entity.MoveFunction moveFunction) {
        if (!this.hasPassenger(passenger)) {
            return;
        }
        Vec3 seat = this.seatOffset(this.isPilot(passenger) ? 0 : 1);
        moveFunction.accept(passenger,
                this.getX() + seat.x,
                this.getY() + seat.y,
                this.getZ() + seat.z);
    }

    @Override
    protected float explosionPower() {
        return 4.5F;
    }

    // ---------------------------------------------------------------- 飞行

    /**
     * 直升机飞行积分（卓越前线 {@code helicopterEngine} 的同构实现）。
     *
     * <p>核心差别：<b>没有任何「按 W 就直接前进」的代码</b>。总距只产生沿旋翼轴的升力，
     * 前进靠压机头把升力矢量倾斜出去；速度是动量，松杆不会瞬间停住。
     * <ol>
     *   <li>总距：W/S（或 Space/Ctrl）推目标值，每 tick 逼近；松杆在空中自动配平到悬停；</li>
     *   <li>姿态：航向/俯仰追驾驶员视线（鼠标飞行），A/D 是尾桨微调，转弯自动压坡度；</li>
     *   <li>受力：升力沿机体上方向 → 重力 → 水平二次阻力 + 垂直阻尼 → 地面摩擦。</li>
     * </ol>
     */
    @Override
    protected void flightStep(float throttle, float steer, float collective) {
        boolean ground = this.onSolidGround();
        // 燃油耗尽：发动机不再输出功率（总距目标归零、旋翼转速自然下降）
        boolean pilot = (this.getControllingPassenger() instanceof Player || this.botAiPiloted())
                && VehicleResources.hasFuel(this);

        // ---- 1) 总距：定高配平 / Space 爬升 / Ctrl 受控下降 ----
        // 升力沿旋翼轴，压机头后垂直分量只剩 cos(pitch)：要让「W 只前进、不升降」，
        // 总距必须随姿态补偿到 重力 /(升力系数 × cos俯仰 × cos滚转)。
        double tilt = Math.max(0.35D, Math.cos(Math.toRadians(this.pitchLocal))
                * Math.cos(Math.toRadians(this.rollLocal)));
        double hoverPower = Mth.clamp(GRAVITY / (LIFT_COEFF * tilt), 0.0D, POWER_MAX);
        float target;
        if (!pilot) {
            target = 0.0F;
        } else if (collective > 0.1F) {
            target = POWER_MAX;                                   // Space：爬升
        } else if (collective < -0.1F) {
            target = (float) (hoverPower * DESCEND_FACTOR);       // Ctrl：受控下降
        } else if (ground) {
            target = 0.0F;                                        // 地面不自动起转
        } else {
            target = (float) hoverPower;                          // 松杆：定高巡航
        }
        float rate = target > this.power ? POWER_RATE_UP : POWER_RATE_DOWN;
        this.power = (float) approach(this.power, target, pilot ? rate : rate * 0.6F);
        this.rpmLocal = Mth.clamp((float) (this.power / DISPLAY_POWER_MAX), 0.0F, 1.0F);

        // ---- 2) 姿态：W/S 直接驱动俯仰（周期变距），A/D 尾桨转向，鼠标自由视角 ----
        // 俯仰不再追驾驶员视线：视线是自由相机，若绑死姿态，「重新看向地平线」
        // 会立刻把机头拉平，前飞根本保持不住 —— 这正是「无法前进」的第二个来源。
        float authority = 0.15F + 0.85F * this.rpmLocal;
        float targetPitch;
        if (throttle > 0.1F) {
            targetPitch = -PITCH_FORWARD;
        } else if (throttle < -0.1F) {
            targetPitch = PITCH_BACK;
        } else {
            targetPitch = 0.0F;
        }
        if (ground) {
            targetPitch *= 0.25F;
        }
        // A(+1) 应当左转：MC 里 yaw 增大 = 右转，所以这里减
        float yawStep = -steer * PEDAL_RATE * authority;
        if (this.maySteerYaw()) {
            this.setYRot(this.getYRot() + yawStep);
        }
        this.pitchLocal = stepAngle(this.pitchLocal, targetPitch, PITCH_RATE * authority);
        float rollTarget = Mth.clamp(-yawStep * ROLL_PER_YAW, -ROLL_LIMIT, ROLL_LIMIT);
        this.rollLocal = stepAngle(this.rollLocal,
                ground ? rollTarget * 0.25F : rollTarget, ROLL_RATE * authority);

        // ---- 3) 受力 ----
        // 升力沿旋翼轴：压机头 → 升力前倾 → 前进（而不是直接给前向速度）
        this.velocity = this.velocity.add(this.bodyUpVector().scale(this.power * LIFT_COEFF));
        this.velocity = this.velocity.add(0.0D, -GRAVITY, 0.0D);
        double v2 = this.velocity.lengthSqr();
        double drag = Mth.clamp(DRAG_BASE - DRAG_QUAD * v2, 0.45D, 0.995D);
        this.velocity = new Vec3(this.velocity.x * drag, this.velocity.y * DRAG_Y,
                this.velocity.z * drag);
        if (ground) {
            this.velocity = new Vec3(this.velocity.x * GROUND_FRICTION, this.velocity.y,
                    this.velocity.z * GROUND_FRICTION);
        }

        this.gunYawLocal = Mth.clamp(-this.relativeYaw(this.aimYawWorld),
                -GUN_YAW_LIMIT, GUN_YAW_LIMIT);
        this.gunPitchLocal = Mth.clamp(-this.aimPitchWorld - this.pitchLocal,
                GUN_PITCH_MIN, GUN_PITCH_MAX);

    }

    /**
     * 客户端表现：旋翼转动 + 近地扬尘。
     *
     * <p>必须先 {@code super.tick()}（基类在里面跑 flightStep / 采样渲染值），再推进旋翼角。
     * 旋翼角只在本机推进、不进同步字段：20Hz 的同步角在 60fps 下插值也追不上每秒两圈，
     * 本地算既便宜又不会卡顿。
     *
     * <p>放在 {@code tick()} 而不是 {@code flightStep()} 里，是因为后者只在「本地玩家驾驶」
     * 时执行 —— 否则别人驾驶、或停在地面空转的直升机旋翼会一动不动。
     */
    @Override
    public void tick() {
        super.tick();
        if (!this.level().isClientSide) {
            return;
        }
        float rpm = this.isLocalDriver() ? this.rpmLocal : this.rpm();
        this.rotorAnglePrev = this.rotorAngleCur;
        // 残骸：旋翼卡死在最后角度 —— 被摧毁的机体不该保持空转外观
        if (!WreckFx.isWrecked(this)) {
            this.rotorAngleCur += 3.0F + 52.0F * rpm;
        }
        // 环绕安全值：1000 整圈（360000°）后 prev/cur 同时减掉同样的量，
        // 视觉朝向不变、插值连续，同时避免浮点在千万度量级上丢精度。
        if (this.rotorAngleCur > 360000.0F) {
            this.rotorAngleCur -= 360000.0F;
            this.rotorAnglePrev -= 360000.0F;
        }

        // 旋翼下洗气流：贴地且转速够高时踢起尘土
        if (this.onSolidGround() && rpm > 0.45F && (this.tickCount & 3) == 0) {
            double ang = this.random.nextDouble() * Math.PI * 2.0D;
            double r = ROTOR_STRIKE_RADIUS * (0.55D + 0.45D * this.random.nextDouble());
            double px = this.getX() + Math.cos(ang) * r;
            double pz = this.getZ() + Math.sin(ang) * r;
            this.level().addParticle(ParticleTypes.CLOUD, px, this.getY() + 0.15D, pz,
                    Math.cos(ang) * 0.12D, 0.02D, Math.sin(ang) * 0.12D);
        }
    }

    @Override
    protected void updateAim(float aimYaw, float aimPitch) {
        // 有武器官时，驾驶员上报的视线不再驱动炮塔：炮管只跟武器官走，
        // 否则两人抢同一根炮管，炮口会随驾驶员的视线乱摆。
        if (this.hasGunner()) {
            return;
        }
        super.updateAim(aimYaw, aimPitch);
        this.gunYawLocal = Mth.clamp(-this.relativeYaw(aimYaw), -GUN_YAW_LIMIT, GUN_YAW_LIMIT);
        this.gunPitchLocal = Mth.clamp(-aimPitch - this.pitchLocal, GUN_PITCH_MIN, GUN_PITCH_MAX);
    }

    /**
     * 客户端撞击表现：闷响 + 机头扬尘。
     *
     * <p>只在客户端跑（服务端由 {@code applyImpact} 出粒子），避免同一次撞击响两声。
     */
    @Override
    protected void onImpactFx(double magnitude, boolean vertical) {
        Vec3 fwd = this.forwardVector();
        double hx = this.getX() + fwd.x * 4.2D;
        double hz = this.getZ() + fwd.z * 4.2D;
        double hy = this.getY() + (vertical ? 0.3D : 1.6D);
        this.level().playSound(null, hx, hy, hz,
                vertical ? SoundEvents.STONE_BREAK : SoundEvents.ANVIL_LAND,
                SoundSource.NEUTRAL, 1.5F, vertical ? 0.6F : 0.5F);
        for (int i = 0; i < 8; i++) {
            this.level().addParticle(ParticleTypes.POOF,
                    hx + (this.random.nextDouble() - 0.5D) * 1.8D,
                    hy + this.random.nextDouble() * 0.8D,
                    hz + (this.random.nextDouble() - 0.5D) * 1.8D,
                    0.0D, 0.02D, 0.0D);
        }
    }

    // ---------------------------------------------------------------- 服务端

    @Override
    protected void weaponTick() {
        if (this.rocketCooldown > 0) {
            this.rocketCooldown--;
        }
        if (this.rotorStrikeCooldown > 0) {
            this.rotorStrikeCooldown--;
        }
        // 锁定保活窗口：客户端 MissileSeek 每 20 tick 重发一次，过期自动解除
        if (this.seekHoldTicks > 0) {
            this.seekHoldTicks--;
        }

        // 机炮：按住持续射击、松开立即停火（与 F-14 的扳机语义一致）。
        // 客户端按住时逐 tick 重发 ACT_FIRE_PRIMARY；本 tick 没有该动作就停火。
        final boolean triggerHeld =
                this.pendingAction == AircraftControlPayload.ACT_FIRE_PRIMARY;
        if (triggerHeld && this.gunAmmo > 0 && this.rpmLocal > 0.5F
                && VehicleResources.hasEnergy(this)) {
            if (++this.gunTickCounter >= GUN_INTERVAL) {
                this.gunTickCounter = 0;
                this.fireChainGun();
            }
            if (this.gunSfxCooldown > 0) {
                this.gunSfxCooldown--;
            } else {
                // 连发素材 1.167 s：按 1 s 节拍续播，长按不会只响一下。
                this.gunSfxCooldown = GUN_SFX_INTERVAL;
                this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                        IcbmRegistry.CANNON_FIRE, SoundSource.NEUTRAL, 3.0F, 1.0F);
            }
        } else {
            this.gunTickCounter = 0;
            // 松开 / 弹尽 / 转速不足：清节拍，下次扣扳机立即出声。
            this.gunSfxCooldown = 0;
        }

        // 火箭巢：右键仍是点击式（客户端 consumeClick 产生上升沿）。
        if (this.pendingAction == AircraftControlPayload.ACT_FIRE_SECONDARY
                && this.rocketCooldown <= 0 && this.rocketSalvosLeft > 0
                && VehicleResources.hasEnergy(this)) {
            this.fireRockets();
        }

        this.checkRotorStrike();
        // 热诱弹波次：与开火结算无关，放在最后保证每 tick 一定推进
        // （前面的分支没有 return，但把它与武器动作分开更不容易在后续改动中被跳过）
        this.tickFlares();
    }

    /**
     * 发射一发机炮：与 F-14 同一套「实体弹 + 开火事件」管线。
     *
     * <p>旧实现是瞬时射线（伤害立刻到账、空中没有弹道），视觉靠 {@code DATA_SHOT}
     * 序号让 {@code IcbmTracerFx} 重画一条抛物线。现在改成真实实体弹：
     * 服务端 {@link F14GunBulletEntity} 负责弹道/命中，附近客户端收到
     * {@code F14GunFirePayload} 后用 {@link chinese.steel.com.client.fx.F14GunBulletFx}
     * 画同一条曳光 —— 与 F-14 机炮完全一致的观感。
     *
     * <p>弹速取 {@link F14Entity#gunMuzzleSpeed()}：客户端的曳光重建用的是同一个
     * 常量，两端弹道形状必须一致，不能各写一个速度。
     */
    private void fireChainGun() {
        Vec3 from = this.gunMuzzle();
        Vec3 dir = this.gunDirectionWorld();

        this.gunAmmo--;
        if (this.level() instanceof ServerLevel sl) {
            // 与 F-14 共用服务端弹道列表：不再为每发炮弹生成实体。
            F14GunBallistics.fire(sl, this, from, dir,
                    F14Entity.gunMuzzleSpeed(), GUN_DAMAGE);
            // 包含射手本人：AH-64 没有本地预测曳光，射手也靠这条事件看到弹道。
            chinese.steel.com.net.IcbmNetwork.broadcastGunFire(sl, from, dir, null);
            sl.playSound(null, from.x, from.y, from.z, SoundEvents.CROSSBOW_SHOOT,
                    SoundSource.NEUTRAL, 2.5F, 1.9F);
        }
    }

    /**
     * 短翼导弹齐射：两侧各 1 发制导导弹（{@link AircraftMissileEntity}，
     * 外观沿用火箭弹网格 {@link AircraftMissileEntity#MODEL_AH64}）。
     *
     * <p>有座舱锁定（按住 Z 锁定且仍在保活窗口内）时两发都追踪锁定目标；
     * 无锁定则沿驾驶员视线直射 —— 保留原来的应急直射手感。
     */
    private void fireRockets() {
        // 武器操作权：有武器官归武器官，否则归驾驶员（与机炮 / 右键开火同一判据）
        Player operator = this.weaponOperator() instanceof Player p ? p : null;
        Entity target = this.lockedTarget(operator);
        this.launchMissileSalvo(target);
        this.status(target != null
                ? "导弹齐射 ▶ " + target.getName().getString()
                : "导弹齐射 · 直射");
    }

    /** 齐射本体（玩家路径与人机路径共用）：扣弹 + 冷却 + 两侧各 1 发制导导弹。 */
    private void launchMissileSalvo(Entity target) {
        this.rocketSalvosLeft--;
        this.rocketCooldown = ROCKET_COOLDOWN;
        Vec3 dir = this.aimDirection();
        Vec3 side = this.rightVector();
        for (int i = 0; i < ROCKET_SALVO; i++) {
            int sign = (i % 2 == 0) ? 1 : -1;
            Vec3 origin = this.modelToWorld(sign * 2.05D * MODEL_SCALE,
                    1.05D * MODEL_SCALE, -1.35D * MODEL_SCALE);
            Vec3 launch = dir.add(side.scale(sign * 0.035D)).normalize();
            AircraftMissileEntity missile = new AircraftMissileEntity(this.level(), this,
                    origin, launch, this.velocity, target,
                    MISSILE_MAX_SPEED, MISSILE_TURN_DEG, MISSILE_MAX_LIFE,
                    AircraftMissileEntity.MODEL_AH64);
            this.level().addFreshEntity(missile);
            if (this.level() instanceof ServerLevel sl) {
                sl.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE,
                        origin.x, origin.y, origin.z, 6, 0.2D, 0.2D, 0.2D, 0.02D);
            }
        }
    }

    // ---------------------------------------------------------------- 人机 PVP 战斗端口

    /**
     * 人机（BotCombat）专用：目标显式注入的制导齐射（能量 / 冷却 / 弹药闸门与玩家右键同款）。
     */
    @Override
    public boolean botFireAam(Entity target, boolean dogfight) {
        if (this.level().isClientSide || !CombatTargets.isValid(target, this, null)
                || this.rocketCooldown > 0 || this.rocketSalvosLeft <= 0
                || !VehicleResources.hasEnergy(this)) {
            return false;
        }
        this.launchMissileSalvo(target);
        return true;
    }

    /** 人机机炮：复用玩家扳机的节拍 / 弹药 / 转速 / 能量闸门（与 {@code tickServer} 机炮块同款）。 */
    @Override
    public boolean botFireGun() {
        if (this.level().isClientSide
                || this.gunAmmo <= 0 || this.rpmLocal <= 0.5F
                || !VehicleResources.hasEnergy(this)) {
            this.gunTickCounter = 0;
            return false;
        }
        if (++this.gunTickCounter >= GUN_INTERVAL) {
            this.gunTickCounter = 0;
            this.fireChainGun();
            return true;
        }
        return false;
    }

    @Override
    public void botReleaseFlare() {
        this.releaseFlare();
    }

    /** 人机装填：机炮 / 火箭巢直接置满（热诱弹已有自带弹尽自动补满，无需处理）。 */
    @Override
    public void botRearm() {
        if (this.level().isClientSide) {
            return;
        }
        this.gunAmmo = GUN_AMMO_MAX;
        this.rocketSalvosLeft = ROCKET_SALVO_MAX;
    }

    @Override
    public boolean botHasAmmo() {
        return this.rocketSalvosLeft > 0 || this.gunAmmo > 0;
    }

    // ---------------------------------------------------------------- 座舱锁定（SeekLockable）

    /**
     * 服务端：采纳客户端 {@code MissileSeek} 的锁定结果。
     *
     * <p>客户端只提交「我锁上了谁」，合法性由服务端按 {@link #lockCandidateValid}
     * 复核（存活 / 距离 / 视线锥 / 遮挡 / 不是自己人），伪造报文最多只是锁一个
     * 合法目标，不会越权。
     */
    @Override
    public void applySeekLock(int targetId) {
        if (this.level().isClientSide) {
            return;
        }
        Player operator = this.weaponOperator() instanceof Player p ? p : null;
        if (targetId < 0 || operator == null) {
            this.seekTargetId = -1;
            this.seekHoldTicks = 0;
            return;
        }
        Entity target = this.level().getEntity(targetId);
        if (!this.lockCandidateValid(target, operator)) {
            this.seekTargetId = -1;
            this.seekHoldTicks = 0;
            return;
        }
        this.seekTargetId = targetId;
        this.seekHoldTicks = SEEK_HOLD_TICKS;
    }

    @Override
    public int seekTargetId() {
        return this.seekTargetId;
    }

    @Override
    public double seekConeDeg() {
        return SEEK_CONE;
    }

    @Override
    public double seekRange() {
        return SEEK_RANGE;
    }

    /** 发射用：保活窗口内且仍合法的锁定目标；否则 {@code null}（直射）。 */
    @Nullable
    private Entity lockedTarget(@Nullable Player pilot) {
        if (pilot == null || this.seekHoldTicks <= 0) {
            return null;
        }
        Entity target = this.level().getEntity(this.seekTargetId);
        return this.lockCandidateValid(target, pilot) ? target : null;
    }

    /**
     * 锁定候选复核：存活、距离锥内、无地形遮挡、属于可打目标集合。
     * 与客户端 {@code MissileSeek} 的筛选同口径（否则 HUD 锁上了却打不中）。
     */
    private boolean lockCandidateValid(@Nullable Entity target, Player pilot) {
        if (target == null || !target.isAlive() || target == this || target == pilot
                || target.getVehicle() == this) {
            return false;
        }
        if (!isValidTarget(target, pilot)) {
            return false;
        }
        Vec3 from = this.getBoundingBox().getCenter();
        Vec3 to = target.getBoundingBox().getCenter();
        double d = from.distanceTo(to);
        if (d > SEEK_RANGE || d < 1.0E-3D) {
            return false;
        }
        // 遮挡：机体中心到目标中心之间不能有实体方块（山体后面的目标锁不上）
        return this.level().clip(new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this))
                .getType() == HitResult.Type.MISS;
    }

    /** 可锁定目标：活体 / 航空器 / 洲际导弹；排除自家弹药与残骸（唯一真源见 CombatTargets）。 */
    private boolean isValidTarget(Entity e, Player pilot) {
        return CombatTargets.isValid(e, this, pilot);
    }

    // ---------------------------------------------------------------- 热诱弹

    /**
     * <b>开启一轮热诱弹投放波</b>：{@value #FLARE_BURST_TICKS} tick 内每
     * {@value #FLARE_BURST_INTERVAL} tick 投一轮（左右各 2 枚），共 {@value #FLARE_COUNT} 轮。
     *
     * <p>驾驶员（{@code applyControl}）与武器官（{@code applyGunControl}）共用本方法：
     * 双座机谁按都能放，但「投放中 / 冷却中 / 弹尽」三重闸门共用同一份状态，
     * 两人同 tick 按键也不会开出两波。
     */
    @Override
    protected void releaseFlare() {
        if (this.level().isClientSide) {
            return;
        }
        if (this.flareBurstRemaining > 0
                || this.tickCount < this.flareBurstCooldownTick
                || this.flareCount() <= 0) {
            return;
        }
        this.flareBurstRemaining = FLARE_COUNT;
        this.flareBurstTimer = 0;
        this.notifyCrew("热诱弹投放");
    }

    /**
     * 服务端每 tick：推进投放波次 + 弹尽补满。
     *
     * <p>中止条件用「机上没有任何玩家」而不是「没有驾驶员」：副驾驶（武器官）
     * 独自留在机上时仍应能继续投放——这正是双座机与单座机的差别。
     */
    private void tickFlares() {
        if (this.level().isClientSide) {
            return;
        }
        if (this.flareBurstRemaining > 0 && !this.hasCrew()) {
            this.flareBurstRemaining = 0;
        }
        if (this.flareBurstRemaining > 0) {
            if (this.flareBurstTimer > 0) {
                this.flareBurstTimer--;
            }
            if (this.flareBurstTimer <= 0) {
                this.deployFlarePair();
                this.flareBurstRemaining--;
                this.flareBurstTimer = FLARE_BURST_INTERVAL;
                if (this.flareBurstRemaining <= 0) {
                    this.flareBurstCooldownTick = this.tickCount + FLARE_BURST_COOLDOWN;
                }
            }
        }
        if (this.flareCount() <= 0 && this.flareReloadAtTick > 0
                && this.tickCount >= this.flareReloadAtTick) {
            this.entityData.set(DATA_FLARE_COUNT, (byte) FLARE_COUNT);
            this.flareReloadAtTick = 0;
        }
    }

    /**
     * 投出一轮热诱弹（左右各 2 枚，共 4 枚）：从尾梁两侧的发射器向「机后 + 外侧 + 下方」抛出。
     *
     * <p>抛向与挂点都走机体空间变换（{@link #bodyOffset} / {@link #modelToWorld}），
     * 压坡度或压机头时诱饵才会跟着机体姿态走；只用 yaw 旋转的话，
     * 侧飞时诱饵会朝机身侧上方飞、甚至穿进旋翼盘。
     *
     * <p>初速复用 {@link FlareDecoyEntity#launchFrom(Vec3, Vec3, double, double)}：
     * 显式传本机 {@code velocity}，因为有人驾驶时服务端不跑 {@code move()}，
     * {@code getDeltaMovement()} 可能是落地时的旧值（0），诱饵会原地垂直掉落。
     */
    private void deployFlarePair() {
        int count = this.flareCount();
        if (count <= 0) {
            this.flareBurstRemaining = 0;
            return;
        }
        double speed = this.velocity.length() * 0.3D + 0.7D;
        // 每轮左右各投 2 枚（共 4 枚）：第二枚抛向更外侧、更向下，形成一小簇
        for (int i = 0; i < 4; i++) {
            double sign = (i % 2 == 0) ? 1.0D : -1.0D;
            double spread = i < 2 ? 0.55D : 0.90D;
            double drop = i < 2 ? -0.20D : -0.50D;
            Vec3 base = this.modelToWorld(sign * FLARE_POD_X * MODEL_SCALE,
                    FLARE_POD_Y * MODEL_SCALE, FLARE_POD_Z * MODEL_SCALE);
            // 模型空间：+z = 机尾方向（座位用 −z 表示机头），故抛向 z = +0.75。
            // y 只给小幅下抛：贴地平飞时诱饵才会横向甩出 1~2 格而不是直接砸进地面
            // （FlareDecoyEntity 着地即消失，向下太陡就成了「按 J 没反应」）。
            Vec3 dir = this.bodyOffset(sign * spread, drop, 0.75D).normalize();
            FlareDecoyEntity flare = new FlareDecoyEntity(this.level());
            flare.setPos(base.x, base.y, base.z);
            flare.launchFrom(this.velocity, dir, speed, 8.0D);
            this.level().addFreshEntity(flare);
        }
        // 连续投放每轮一声轻爆破（音量压低，避免十几声烟花轰鸣）
        this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                SoundEvents.FIREWORK_ROCKET_LAUNCH, SoundSource.NEUTRAL,
                0.55F, 0.9F + this.random.nextFloat() * 0.25F);

        count--;
        this.entityData.set(DATA_FLARE_COUNT, (byte) Math.max(0, count));
        if (count <= 0) {
            this.flareReloadAtTick = this.tickCount + FLARE_RELOAD_TICKS;
        }
    }

    /** 机上是否还有玩家乘员（驾驶员或武器官）。 */
    private boolean hasCrew() {
        for (Entity p : this.getPassengers()) {
            if (p instanceof Player) {
                return true;
            }
        }
        return false;
    }

    /** 通知所有乘员（热诱弹两人都能按，反馈不能只发给驾驶员）。 */
    private void notifyCrew(String text) {
        for (Entity p : this.getPassengers()) {
            if (p instanceof Player player) {
                player.displayClientMessage(Component.literal(text), true);
            }
        }
    }

    /**
     * 旋翼打桨：桨盘扫到方块就掉转速 + 结构伤害。
     *
     * <p>每 4 tick 查 8 个采样点（半径 4.6）—— 比逐方块扫整圈便宜得多，而直升机
     * 撞树/撞山时桨盘总会有一个采样点落在方块里。
     */
    /**
     * 旋翼打桨：只有「带着速度撞进地形」才算，悬停/贴地掠过不算。
     *
     * <h2>为什么原来会一直误报</h2>
     * 旧实现每 4 tick 沿桨盘扫一整圈（半径 4.6、8 个点），只要桨盘高度上有方块就判撞击。
     * 但直升机正常悬停时离地只有 1~3 格，桨盘在机体上方 ≈2.9 格处、半径 4.6 —— 山区里
     * 旁边一坡缓坡就会落在扫描环上，于是「每秒一次旋翼撞击」，20 tick 冷却下三下就摔机。
     *
     * <h2>现在的判据</h2>
     * <ol>
     *   <li>水平速度 ≥ {@link #ROTOR_STRIKE_MIN_SPEED}：悬停不扫桨；</li>
     *   <li>只扫<b>速度方向 ±60°</b> 的桨叶扇区：真正会撞上的是迎风面那几片；</li>
     *   <li>只查方块（{@code touchesBlocks}）：避免把旁边的生物/乘客算成撞击；</li>
     *   <li>伤害按 0.55 的等效撞击速度结算（约 28 点），并让速度明显掉下来。</li>
     * </ol>
     */
    private void checkRotorStrike() {
        if (this.rotorStrikeCooldown > 0 || this.rpmLocal < 0.35F || this.onSolidGround()) {
            return;
        }
        if ((this.tickCount & 3) != 0) {
            return;
        }
        double horizontal = Math.hypot(this.velocity.x, this.velocity.z);
        if (horizontal < ROTOR_STRIKE_MIN_SPEED) {
            return;
        }
        Vec3 hub = this.modelToWorld(0.0D, ROTOR_HUB_Y, ROTOR_HUB_Z);
        double base = Math.atan2(this.velocity.z, this.velocity.x);
        for (int i = -2; i <= 2; i++) {
            double ang = base + i * Math.PI / 6.0D;
            double px = hub.x + Math.cos(ang) * ROTOR_STRIKE_RADIUS;
            double pz = hub.z + Math.sin(ang) * ROTOR_STRIKE_RADIUS;
            AABB probe = new AABB(px - 0.40D, hub.y - 0.30D, pz - 0.40D,
                    px + 0.40D, hub.y + 0.30D, pz + 0.40D);
            if (!this.touchesBlocks(probe)) {
                continue;
            }
            this.rotorStrikeCooldown = 40;
            this.rpmLocal = Math.max(0.35F, this.rpmLocal - 0.15F);
            this.velocity = new Vec3(this.velocity.x * 0.35D,
                    Math.min(this.velocity.y, -0.10D), this.velocity.z * 0.35D);
            this.applyImpact(0.55D, true, new Vec3(px, hub.y, pz));
            if (this.level() instanceof ServerLevel sl) {
                sl.sendParticles(ParticleTypes.CRIT, px, hub.y, pz, 14, 0.4D, 0.3D, 0.4D, 0.25D);
                sl.playSound(null, px, hub.y, pz, SoundEvents.ANVIL_LAND,
                        SoundSource.NEUTRAL, 1.4F, 0.45F);
            }
            this.status("旋翼撞击！");
            return;
        }
    }

    /** 驾驶员视线方向（MC 约定：pitch 正 = 向下看）。 */
    private Vec3 aimDirection() {
        double yawRad = Math.toRadians(this.aimYawWorld);
        double pitchRad = Math.toRadians(this.aimPitchWorld);
        double cp = Math.cos(pitchRad);
        return new Vec3(-Math.sin(yawRad) * cp, -Math.sin(pitchRad), Math.cos(yawRad) * cp);
    }

    /**
     * 炮管世界方向（单位向量）：由「炮耳 → 炮口」两点经同一套机体变换求得，
     * 与渲染器完全一致。
     *
     * <p>不能用 yaw/pitch 手算：机体有俯仰/滚转、炮塔还有自己的偏航，叠加顺序错了
     * 曳光就会脱离炮管。这里两点同变换，差值方向天然正确。
     */
    public Vec3 gunDirectionWorld() {
        Vec3 base = this.modelToWorld(0.0D, GUN_PIVOT_Y, GUN_PIVOT_Z);
        Vec3 tip = this.gunMuzzle();
        Vec3 d = tip.subtract(base);
        return d.lengthSqr() < 1.0E-9D ? this.bodyForwardVector() : d.normalize();
    }

    /** 炮口世界坐标：枢轴 + 机体空间炮管方向 × 长度。 */
    public Vec3 gunMuzzle() {
        double gy = Math.toRadians(this.gunYawLocal);
        double gp = Math.toRadians(this.gunPitchLocal);
        double dx = -Math.sin(gy) * Math.cos(gp);
        double dy = Math.sin(gp);
        double dz = -Math.cos(gy) * Math.cos(gp);
        return this.modelToWorld(dx * GUN_BARREL, GUN_PIVOT_Y + dy * GUN_BARREL,
                GUN_PIVOT_Z + dz * GUN_BARREL);
    }

    // ---------------------------------------------------------------- 同步 / NBT

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(DATA_AMMO, GUN_AMMO_MAX);
        this.entityData.define(DATA_ROCKETS, ROCKET_SALVO_MAX);
        this.entityData.define(DATA_FLARE_COUNT, (byte) FLARE_COUNT);
    }

    @Override
    protected void readAdditionalSaveData(net.minecraft.nbt.CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        this.gunAmmo = tag.contains("GunAmmo") ? tag.getInt("GunAmmo") : GUN_AMMO_MAX;
        this.rocketSalvosLeft = tag.contains("Rockets") ? tag.getInt("Rockets") : ROCKET_SALVO_MAX;
        this.entityData.set(DATA_AMMO, this.gunAmmo);
        this.entityData.set(DATA_ROCKETS, this.rocketSalvosLeft);
        // 热诱弹库存随存档保留：与机炮/火箭同一套「用完自己补」的语义，
        // 但读档不该白送满弹。
        int flares = Mth.clamp(
                tag.contains("Flares") ? tag.getInt("Flares") : FLARE_COUNT, 0, FLARE_COUNT);
        this.entityData.set(DATA_FLARE_COUNT, (byte) flares);
        // 存的是「弹尽」状态时补满计时器已经丢了：不在这里重新布置，
        // tickFlares 的 `flareReloadAtTick > 0` 前置条件会让它永远不补。
        this.flareReloadAtTick = flares <= 0 ? this.tickCount + FLARE_RELOAD_TICKS : 0;
    }

    @Override
    protected void addAdditionalSaveData(net.minecraft.nbt.CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putInt("GunAmmo", this.gunAmmo);
        tag.putInt("Rockets", this.rocketSalvosLeft);
        tag.putInt("Flares", this.flareCount());
    }

    @Override
    protected void pushExtraSync() {
        this.entityData.set(DATA_AMMO, this.gunAmmo);
        this.entityData.set(DATA_ROCKETS, this.rocketSalvosLeft);
        // 热诱弹不走这里：DATA_FLARE_COUNT 只在「投出一对 / 补满」时变化，
        // 直接由 deployFlarePair / tickFlares 写入即可（写入相同值不会触发同步）。
    }

    /**
     * 视锥剔除包围盒：必须盖住整机 —— 旋翼 11 格直径（半宽 5.5）、机身长 12.4 格
     * （z −7.34..5.10）、高 3.76。用小盒会在屏幕边缘把整机裁掉。
     */
    @Override
    public AABB getBoundingBoxForCulling() {
        double s = MODEL_SCALE;
        return new AABB(-5.9D * s, -0.5D * s, -7.8D * s,
                5.9D * s, 4.3D * s, 5.6D * s)
                .move(this.getX(), this.getY(), this.getZ());
    }
}
