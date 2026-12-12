package chinese.steel.com.entity;

import chinese.steel.com.entity.flight.AircraftAttitudeCodec;
import chinese.steel.com.entity.flight.AircraftDismount;
import chinese.steel.com.entity.flight.OrientationInterp;
import chinese.steel.com.entity.flight.PositionAuthority;
import chinese.steel.com.entity.hitbox.OBB;
import chinese.steel.com.entity.hitbox.ObbEntity;
import chinese.steel.com.item.AmmoKind;
import chinese.steel.com.menu.AircraftAmmoMenu;
import chinese.steel.com.net.J20SeekPayload;
import chinese.steel.com.radar.RadarBand;
import chinese.steel.com.registry.IcbmRegistry;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Arrays;
import java.util.List;

/**
 * <b>F-22「猛禽」战斗机</b>（以 {@link J20Entity} 为模板的独立实体）。
 *
 * <h2>与 J-20 的关系</h2>
 * 本类<b>不继承</b> {@code J20Entity}（同步槽 id、静态常量、NBT 键各自独立，
 * 与 F-14 同样的「复制 + 改机型数据」范式），但共用同一份
 * {@link FlightModel#step}、{@link ManeuverController}、{@link StealthState} 与
 * {@link AircraftMissileEntity} 链路。机型差异只落在 {@link FlightSpec#F22} 与
 * {@link F22Stations}。
 *
 * <h2>内埋武器舱（本机型独有）</h2>
 * <ul>
 *   <li><b>1 个主舱 + 2 个侧舱</b>：主舱 6 发中距弹（两排各 3），
 *       侧舱各 1 发格斗弹；挂点唯一真源在 {@link F22Stations}；</li>
 *   <li><b>舱门自动开合</b>：收到发射指令时开门，舱门到位后才出弹，
 *       最后一发打完后保持 {@link #BAY_HOLD_TICKS} tick 再关闭 ——
 *       把雷达反射暴露时间压到最短（舱门开合状态走 {@code DATA_BAY} 同步）；</li>
 *   <li><b>发射序列</b>：主舱按左右交替出弹（横向力矩自配平），
 *       与渲染的「还剩哪些」严格互补。</li>
 * </ul>
 *
 * <p>弹种只支持 AIM-9 / AIM-120（项目硬约束：本模组挂载导弹仅这两种）。
 */
public class F22Entity extends Entity implements RadarSignature, FlightBody, ManeuverHost,
        JetCockpit, SeekLockable, ObbEntity, AmmoBayHost, AircraftService , chinese.steel.com.entity.ai.BotFlyable {

    // ---------------------------------------------------------------- AI 驾驶

    /**
     * AI 驾驶标志（服务端）。
     *
     * <p>与「驾驶位有玩家」并列：{@code piloted = 玩家乘客 != null || aiPiloted}。
     * AI 没有客户端，位置上报/镜像那条链路对它是死路（{@code ticksSinceReport}
     * 永远停在 MAX_VALUE，会被 {@code starved} 分支冻结），所以 AI 驾驶时
     * 服务端必须自己积分 —— 见 {@code BotPilot} 类注释。
     */
    private boolean aiPiloted;

    @Override
    public boolean botAiPiloted() {
        return this.aiPiloted;
    }

    /** AI 需要的飞控参数表：抬轮速度 / 最小平飞速度都从真实 {@code FlightSpec} 取。 */
    @Override
    public chinese.steel.com.entity.FlightSpec botSpec() {
        return this.flight.spec();
    }

    @Override
    public void botSetAiPiloted(boolean on) {
        this.aiPiloted = on;
        if (!on) {
            this.serverInput.reset();
        }
    }

    /**
     * AI 写入本 tick 的输入（喷气机方言）。
     *
     * <p>地面：{@code pitch/turn} 是按键（S 抬轮、A/D 前轮转向，走键盘累加通道）；
     * 空中：它们是模拟杆量，由 {@code tickServer} 置位的
     * {@link FlightModel#MANEUVER_BOT_PILOT} 通道直接当作体轴角速度指令。
     */
    @Override
    public void botWriteJetInput(float pitch, float turn, int actions) {
        this.serverInput.pitch = Mth.clamp(pitch, -1.0F, 1.0F);
        this.serverInput.turn = Mth.clamp(turn, -1.0F, 1.0F);
        this.serverInput.yaw = 0.0F;
        this.serverInput.hasAim = false;
        this.serverInput.actions = actions & 0xFFFF;
        this.ticksSinceInput = 0;
    }

    /** AI 只读飞控的角速度 / 油门 / 阻力读数，不写。 */
    @Override
    public chinese.steel.com.entity.FlightModel botFlightModel() {
        return this.flight;
    }

    // ---------------------------------------------------------------- 常量

    public static final float MAX_HEALTH = 260.0F;

    /** 燃油容量（mB）：军推约 230 秒、全程加力约 140 秒（比 J-20 略大）。 */
    public static final int FUEL_CAPACITY = 14_000;
    /** 电力容量（FE）：雷达、火控与隐身系统。 */
    public static final int ENERGY_CAPACITY = 40_000;

    /** 地面保障锁定（tick）：管道对接时禁止登机。 */
    private int serviceLockTicks;
    /**
     * 物理碰撞箱（J-20 机身 13.67×3.60，取中段近似）。
     *
     * <p>⚠️ 这只是<b>物理/相机</b>用的 AABB；<b>弹道命中判定</b>走
     * {@link #getOBBs()} 的两段有向盒（机身+三角翼 / 双垂尾），
     * 会跟随滚转俯仰与机翼一同旋转。
     */
    public static final float WIDTH = 5.5F;
    public static final float HEIGHT = 2.8F;

    /** 与主包一致：客户端权威位移（本地模拟经 ServerboundMoveVehiclePacket 转发）。 */
    public static final boolean CLIENT_AUTHORITATIVE_MOVEMENT = true;

    /** 弹射座椅偏移（模型空间：座舱内，机头 −Z）。由 f22_mesh 的 interior 包围盒定标。 */
    public static final Vector3f SEAT_OFFSET = new Vector3f(0.0F, 2.30F, -5.90F);

    /** 武器容量：主舱 22 发中距弹（右键）/ 侧舱 4 发格斗弹（左键，每侧 2 发）。 */
    public static final int AAM_CAPACITY = 22;
    public static final int SRAM_CAPACITY = 4;

    /**
     * 弹药舱槽位分区：侧舱格斗弹通道 4 格 + 主舱中距弹通道铺满其余 22 格。
     *
     * <p>导弹格<b>不按弹种分家</b>：两个通道都接收任意导弹（6 种全收）且允许混装，
     * 分区只决定由哪个开火键打出去。本机没有机炮，不接受机炮弹箱；容量 = 槽位数。
     */
    private static final AmmoBayHost.Group[] AMMO_LAYOUT = ammoLayout();

    private static AmmoBayHost.Group[] ammoLayout() {
        AmmoBayHost.Group[] layout = new AmmoBayHost.Group[AircraftAmmoBay.SIZE];
        // 侧舱格斗弹 4 格（每侧 2 发，上下叠放）
        Arrays.fill(layout, 0, SRAM_CAPACITY, AmmoBayHost.Group.SRAM);
        // 主舱中距弹铺满剩下的全部槽位（只剩最后一格留给降落伞）
        Arrays.fill(layout, SRAM_CAPACITY, AircraftAmmoBay.SIZE - 1,
                AmmoBayHost.Group.MRAAM);
        // 最后一格固定放降落伞（应急装备，与弹药容量互不影响）
        layout[AircraftAmmoBay.SIZE - 1] = AmmoBayHost.Group.PARACHUTE;
        return layout;
    }
    private static final int AAM_COOLDOWN = 30;
    private static final int SRAM_COOLDOWN = 12;

    // ---- 内埋武器舱（舱门开合 + 发射序列）----
    /** 舱门从关闭到完全打开所需 tick（发射必须等舱门到位）。 */
    public static final int BAY_OPEN_TICKS = 8;
    /** 最后一发打完后舱门保持开启的 tick（暴露时间下限）。 */
    public static final int BAY_HOLD_TICKS = 20;
    /** 舱门开合状态位（DATA_BAY）。 */
    public static final int BAY_MAIN_OPEN = 1;
    public static final int BAY_SIDE_OPEN = 1 << 1;

    // ---- 热诱弹投放（对齐主包 F16bEntity / SW releaseDecoy）----
    /** 一波投放持续时间（tick）。 */
    public static final int FLARE_BURST_TICKS = 60;
    /** 每 {@value} tick 投一轮（左右各 2 枚，共 4 枚/轮）。 */
    public static final int FLARE_BURST_INTERVAL = 4;
    /** 波次冷却（tick）。 */
    public static final int FLARE_BURST_COOLDOWN = 100;
    /** 弹尽自动补满时长（tick）。 */
    public static final int FLARE_RELOAD_TICKS = 100;
    /** 挂载量（投放单位，1 单位 = 左右各 2 枚）。 */
    public static final int FLARE_COUNT = FLARE_BURST_TICKS / FLARE_BURST_INTERVAL;
    private static final double AAM_CONE = 20.0D;
    private static final double AAM_RANGE = 224.0D;
    private static final double SRAM_CONE = 40.0D;
    private static final double SRAM_RANGE = 64.0D;
    private static final int LOCK_HOLD = 100;
    /** 座舱锁定：可用视线锥（度）与距离（格）。比弹种自身的锁定锥更宽——
     *  玩家在座舱里「看见并压住」一个目标就该能锁，不必精确对准。 */
    public static final double SEEK_CONE = 26.0D;
    public static final double SEEK_RANGE = 420.0D;

    /** 座舱锁定结果的保活窗口（tick）。客户端只在状态变化时发报文，这里兜底过期。 */
    public static final int SEEK_HOLD_TICKS = 40;

    /**
     * 方向性 RCS：前向 0.25 / 侧向 1.0 / 后向 0.75。
     *
     * <p>数值由「旧实现标量基础值 0.5 × 全局姿态曲线（0.5 / 2.0 / 1.5）」反推而来，
     * 迁移时刻意保持逐点等价，避免换模型时连带改变 J-20 的可探测距离。
     * 与 B-2 的 0.05 / 0.45 / 1.0 对照可以看清两种设计取向：战斗机侧向最亮（垂尾 + 机身侧面），
     * 飞翼后向最亮（无垂尾、后缘镜面反射）。
     */
    public static final RcsProfile RCS_PROFILE = new RcsProfile(0.18F, 0.85F, 0.65F);

    /** 硬着陆伤害的速度阈值与系数（格/tick）。 */
    private static final double HARD_LAND_SPEED = 0.55D;
    private static final float HARD_LAND_DAMAGE = 24.0F;

    // ---- 碰撞事件管线（detectAndResolveCollisions）参数 ----
    /** 出生自检护盾（tick）：护盾内免疫一切伤害，且硬着陆/撞击不会触发坠毁。
     *  覆盖「物品右键生成在斜坡/半空 → 首 tick 立刻吃硬着陆甚至 fatal crash」
     *  与「刚出生即被集火」两类边界；NBT 持久化防止读档刷新无敌。 */
    public static final int SPAWN_GRACE_TICKS = 60;
    /** 空中撞墙的扫掠检测最低速度（格/tick）：低于此值的贴墙滑行不检测（省 raycast）。 */
    private static final double AIR_IMPACT_MIN_SPEED = 1.5D;
    /** 判定「猛烈撞击」的全速阈值（格/tick）：≥此值直接坠毁。
     *  巡航 3.0 / 军推 ~2.4——满速撞山必毁、军推贴脸重创，符合直觉。 */
    private static final double FATAL_IMPACT_SPEED = 2.4D;
    /** 撞墙伤害系数：dmg = (speed − AIR_IMPACT_MIN_SPEED) × 此值。
     *  speed=2.4（猛撞门槛）时 36 伤 —— 轻碰几次不致死、猛撞重创。 */
    private static final float AIR_IMPACT_DAMAGE = 40.0F;
    /** 扫掠 raycast 的机头前伸量（格）：bbox 中心到机头尖端的安全余量。 */
    private static final double NOSE_REACH = 4.5D;
    /** 实体碰撞扫描的最低速度（格/tick）。 */
    private static final double ENTITY_IMPACT_MIN_SPEED = 0.6D;
    /** 与硬目标（其他载具）相撞的坠毁阈值（相对速度，格/tick）。 */
    private static final double FATAL_ENTITY_IMPACT_SPEED = 2.4D;
    /** 实体碰撞伤害系数：dmg = (relSpeed − ENTITY_IMPACT_MIN_SPEED) × 此值。 */
    private static final float ENTITY_IMPACT_DAMAGE = 45.0F;

    // ---------------------------------------------------------------- 同步数据

    /**
     * 姿态四元数 → 1 个 {@code LONG}（20bit × 3 + 2bit 最大分量索引）。
     *
     * <p>旧实现是 4 个 {@code FLOAT} 槽：线格式下每个条目带索引/类型头 + 4 字节，
     * 姿态一项约 24 字节/tick；合并后约 10 字节/tick（−58%）。
     * 编码器与 F-14 共用 {@link AircraftAttitudeCodec}，无版本协商，双端必须同版本。
     */
    private static final EntityDataAccessor<Long> DATA_ATTITUDE =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.LONG);
    private static final EntityDataAccessor<Byte> DATA_THROTTLE =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Byte> DATA_IN_PITCH =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Byte> DATA_IN_TURN =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Byte> DATA_IN_YAW =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Integer> DATA_ACTIONS =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.INT);
    /**
     * 机动脚本对本 tick 物理的覆写位（{@link FlightModel#maneuverMode} 的服务端镜像）。
     *
     * <p>⚠️ 必须同步，否则客户端与服务端跑的<b>不是同一份物理</b>：客户端预测吃的是
     * 中转回来的 DATA_IN_*，但覆写位只在服务端 tick 里写进 {@code FlightModel}，
     * 客户端恒为 0。表现是横滚（强制速率通道）在服务端转满 360°、在驾驶员的屏幕上
     * 滚到 68° 就卡住；筋斗/殷麦曼/眼镜蛇在客户端会丢失强制速率/推力衰减覆写，
     * 姿态从此分叉且<b>不会自愈</b>（预测态不读 DATA_ATTITUDE）。
     */
    private static final EntityDataAccessor<Byte> DATA_MANEUVER =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.BYTE);
    /** 主动隐身开关（服务端权威，DataTracker 同步）。 */
    private static final EntityDataAccessor<Boolean> DATA_STEALTH =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.BOOLEAN);
    /** 当前 RCS（含速度项，不含姿态项）：HUD 与告警阈值用。 */
    private static final EntityDataAccessor<Float> DATA_RCS =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.FLOAT);
    /** 隐身能量（0..600）：HUD 能量条用。 */
    private static final EntityDataAccessor<Integer> DATA_STEALTH_ENERGY =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.INT);
    /** 隐身冷却剩余 tick（>0 时无法开启）。 */
    private static final EntityDataAccessor<Integer> DATA_STEALTH_COOLDOWN =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.INT);
    /** 机载雷达频段（0 = 厘米波，1 = 米波）。 */
    private static final EntityDataAccessor<Byte> DATA_RADAR_BAND =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Byte> DATA_FLAGS =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Float> DATA_HEALTH =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Integer> DATA_LOCK =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_AAM =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_SRAM =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.INT);
    /** 格斗弹挂架型号（由弹药舱内容推导；空舱时为 AIM-9）。 */
    private static final EntityDataAccessor<Integer> DATA_SRAM_MODEL =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.INT);
    /** 中距弹挂架型号（由弹药舱内容推导；空舱时为 AIM-120）。 */
    private static final EntityDataAccessor<Integer> DATA_AAM_MODEL =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.INT);
    /** 热诱弹余量（投放单位，1 = 一对）。 */
    private static final EntityDataAccessor<Byte> DATA_FLARE_COUNT =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.BYTE);
    /** 燃油储量（mB）。 */
    private static final EntityDataAccessor<Integer> DATA_FUEL =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.INT);
    /** 电力储量（FE）。 */
    private static final EntityDataAccessor<Integer> DATA_ENERGY =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.INT);
    /**
     * 内埋武器舱舱门状态（位掩码：{@link #BAY_MAIN_OPEN} / {@link #BAY_SIDE_OPEN}）。
     *
     * <p>服务端权威：收到发射指令即置位（舱门开始打开），最后一发打完后保持
     * {@link #BAY_HOLD_TICKS} tick 再清零。渲染器按位做客户端开合动画，
     * 不自行推进服务端裁决（与起落架同构）。
     */
    private static final EntityDataAccessor<Byte> DATA_BAY =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.BYTE);
    /**
     * 全部导弹槽的弹种打包值（每槽 3 bit，0 = 空，见 {@code AircraftAmmoBay#packKinds()}）。
     *
     * <p>声明在静态字段块<b>末尾</b>：访问器 id 按声明顺序递增，插在中间会挤占既有槽。
     */
    private static final EntityDataAccessor<Long> DATA_SLOT_KINDS =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.LONG);
    /**
     * 导弹槽弹种打包值的<b>第二段</b>（槽 21..25）。
     *
     * <p>本机 26 个导弹槽 × 3 bit = 78 bit，一个 LONG 装不下（见
     * {@code AircraftAmmoBay#SLOTS_PER_WORD}）。J-20 / F-14 只有一个段。
     */
    private static final EntityDataAccessor<Long> DATA_SLOT_KINDS_HI =
            SynchedEntityData.defineId(F22Entity.class, EntityDataSerializers.LONG);

    public static final int FLAG_GEAR_DOWN = 1;
    public static final int FLAG_AFTERBURNER = 1 << 1;

    // ---- 格斗弹挂架型号（与 AircraftMissileEntity.MODEL_* 一致）----
    /** 格斗弹挂架：AIM-9（弹舱为空时的默认型号）。 */
    public static final int SRAM_MODEL_AIM9 = AircraftMissileEntity.MODEL_AIM9;
    /** 格斗弹挂架：PL-10。 */
    public static final int SRAM_MODEL_PL10 = AircraftMissileEntity.MODEL_PL10;

    // ---- 中距弹挂架型号（与 AircraftMissileEntity.MODEL_* 一致）----
    /** 中距弹挂架：AIM-120（弹舱为空时的默认型号）。 */
    public static final int AAM_MODEL_AIM120 = AircraftMissileEntity.MODEL_AIM120;
    /** 中距弹挂架：PL-11。 */
    public static final int AAM_MODEL_PL11 = AircraftMissileEntity.MODEL_PL11;
    /** 中距弹挂架：PL-12。 */
    public static final int AAM_MODEL_PL12 = AircraftMissileEntity.MODEL_PL12;
    /** 中距弹挂架：PL-15。 */
    public static final int AAM_MODEL_PL15 = AircraftMissileEntity.MODEL_PL15;

    // ---------------------------------------------------------------- 状态

    /** 服务端权威气动模型（驾驶端各自一份本地实例用于预测）。
     *  机型参数由 {@link FlightSpec#J20} 注入：换机型只换这张表，物理实现共用一份。
     *  第二参数开启「诱导阻力按实际升力」口径：拉满杆急转不再按未限幅的理论 Cl
     *  收阻力（旧口径阻力可达平飞 7 倍，是「大角度转向速度暴跌」的根因）。 */
    private final FlightModel flight = new FlightModel(FlightSpec.F22, true);
    /** 机动动作系统（服务端脚本，客户端经输入中转跟随，构造上无分叉）。 */
    private final ManeuverController maneuver = new ManeuverController();
    /** 姿态（机体参考系 → 世界）。 */
    private final Quaternionf orient = new Quaternionf().rotateY((float) Math.PI);
    /** 上一 tick 姿态（渲染插值用）。 */
    private final Quaternionf prevOrient = new Quaternionf().rotateY((float) Math.PI);
    /**
     * 上上 tick 姿态（优化④：Hermite 切线样本）。初值与 {@link #orient} 相等
     * → 三样本全等 → {@link OrientationInterp} 走退化回退，spawn 无毛刺。
     */
    private final Quaternionf prevPrevOrient = new Quaternionf().rotateY((float) Math.PI);
    /** 姿态三样本 Hermite 求解器（实例持有 scratch：线程安全 + 热路径零分配）。 */
    private final OrientationInterp attitudeInterp = new OrientationInterp();

    /** 服务端：本 tick 的驾驶员输入。 */
    private final FlightInput serverInput = new FlightInput();
    /**
     * 服务端：本 tick <b>真正喂给物理</b>的输入 = 驾驶员输入 + 机动脚本覆写。
     *
     * <p>⛔ 不能让脚本直接写 {@link #serverInput}：那份缓冲同时是
     * {@link ManeuverController#playerInterrupted} 的判据。脚本写进去以后，
     * 只要下一 tick 的 C2S 输入包晚到/丢失一次（网络抖动、客户端卡顿），服务端
     * 就会把<b>自己刚下发的满舵</b>误判成「玩家在抢杆」，机动当场以「手动接管」
     * 中断——表现为随机失败，且越卡越容易触发。
     */
    private final FlightInput maneuverInput = new FlightInput();
    /** 客户端：本地模拟所用的输入（客户端权威 = 本地当帧采样）。 */
    private final FlightInput localInput = new FlightInput();
    /** 客户端：是否正在本地预测（驾驶中）。 */
    private boolean predicting;

    /** 起落架（服务端权威：FLAG_GEAR_DOWN）。 */
    private boolean gearDown = true;
    private int aamLeft = 0;
    private int sramLeft = 0;
    private int aamCooldown;
    private int sramCooldown;

    // ---- 内埋武器舱（服务端权威瞬态，不入 NBT：读档后舱门视为关闭）----
    /** 主舱 / 侧舱舱门保持开启的剩余 tick。 */
    private int mainBayHoldTicks;
    private int sideBayHoldTicks;
    /** 主舱 / 侧舱舱门已开启的 tick 数（≥ {@link #BAY_OPEN_TICKS} 视为到位）。 */
    private int mainBayOpenTicks;
    private int sideBayOpenTicks;
    /** 挂起的一次发射（0 = 无 / 1 = 格斗弹 / 2 = 中距弹），舱门到位后由 tickBay 兑现。 */
    private int pendingBayFire;

    /** 机载弹药舱（唯一弹药真源；内容变化时重建剩余弹数缓存并下发 HUD）。 */
    private final AircraftAmmoBay ammoBay = new AircraftAmmoBay(this, this, AMMO_LAYOUT);
    /** 本波剩余投放次数（>0 = 投放中；服务端权威）。 */
    private int flareBurstRemaining;
    /** 距下次投放的 tick。 */
    private int flareBurstTimer;
    /** 波次冷却结束的 tick。 */
    private int flareBurstCooldownTick;
    /** 弹尽后补满的 tick（0 = 未在装填）。 */
    private int flareReloadAtTick;
    private int lockHoldTicks;
    /**
     * 座舱锁定交互（客户端 [Z] 键）上传的目标实体 id。
     *
     * <p>与 {@link #DATA_LOCK} 的区别：DATA_LOCK 是「刚打出去的那发导弹锁的是谁」，
     * 纯展示用；这里是<b>发射前</b>的锁定结论，下一发导弹会优先制导到这个目标。
     * {@code seekHoldTicks} 是保活窗口——客户端锁定后不再逐 tick 发报文，超时即失效。
     */
    private int seekTargetId = -1;
    /** 隐身状态（基础 RCS 0.5：隐身外形但非全向隐身设计）。 */
    private final StealthState stealth = new StealthState(0.5F, true);
    /** 机载雷达频段（服务端权威）：厘米波压制常规目标，米波反隐身。 */
    private RadarBand radarBand = RadarBand.CENTIMETER;
    private int seekHoldTicks;

    /** 服务端健康（实体自维护）。 */
    private float health = MAX_HEALTH;
    /** 上一 tick 的垂直速度（硬着陆伤害判定）。 */
    private double lastVy;
    /** 受击红闪计时（自维护，纯 Entity 无此字段）。 */
    private int hurtTime;
    /** 上一 tick 是否有驾驶员（上机闸门上升沿检测）。 */
    private boolean wasPiloted;
    /** 距离上次收到输入的 tick 数（服务端失联判定）。 */
    private int ticksSinceInput;

    // ---- 逐 tick 对账（服务端位置 = 客户端最近一次上报值）----
    /** 客户端位置上报状态（与 F-14 共用同一套 {@link PositionAuthority} 判据）。 */
    private final PositionAuthority.Reports reports = new PositionAuthority.Reports();
    /** 被速率闸拒绝的客户端位置上报次数（诊断）。 */
    public int rejectedReports;
    private int lastRejectLogTick = -100;
    /** 上一次收到位置上报的 tick（被拒绝也算）。 */
    private int lastReportArrivalTick = Integer.MIN_VALUE;
    /** 自最近一次上报以来的服务端 tick 数（镜像存活判据）。 */
    private int ticksSinceReport = Integer.MAX_VALUE;
    /** 本轮「上报断流」是否已经打过日志（每次恢复上报后复位）。 */
    private boolean reportGapLogged;
    /**
     * 镜像允许的最大上报陈旧度（tick）。
     *
     * <p>正常 jitter 最多晚 1~2 tick；3 tick 足以区分「抖动」与「断流」。
     * 超过它时<b>冻结物理</b>、停在最后上报点等待下一次上报（见 {@code tickServer} 的
     * starved 分支）—— 绝不回到服务端自积分，那会沿陈旧航向飞出几十格。
     */
    private static final int MIRROR_MAX_STALE = 3;

    // ---- 着陆驻机（与 F-14 同构）----
    /** 无人着陆后判定「已停稳」的水平速度阈值（格/tick）。 */
    private static final double GROUND_REST_SPEED = 0.05D;
    /** 停稳判定需要的连续 tick 数。 */
    private static final int GROUND_REST_TICKS = 10;
    /** 连续贴地静止的 tick 计数（服务端）。 */
    private int groundRestTicks;
    /** 无人 + 已着陆停稳：锁定驻机，跳过气动与位移（服务端）。 */
    private boolean parked;

    /**
     * 客户端：已发送离机意图，等待「乘客包」到达（与 F-14 同构）。
     *
     * <p>期间冻结本地预测：意图里上报的是发意图那一刻的坐标，继续用旧油门
     * {@code flight.step} 会让客户端多飞 1~3 tick，切回服务端坐标时向后拉回。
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

    // ---- 碰撞事件管线状态（全部服务端权威） ----
    /** 出生自检护盾剩余 tick（>0 = 无敌）。NBT 持久化；构造默认满值，读旧档无
     *  key 时归零（已服役的载具不应重新获得无敌）。 */
    private int spawnGraceTicks = SPAWN_GRACE_TICKS;
    /** 坠毁流程重入守卫：crash() 中 explode() 会连锁回调（伤及附近载具 → 对方
     *  hurt/爆炸 → 可能再次触达本机 hurt → health<=0 → crash），discard 发生在
     *  explode 之后，isRemoved 守卫来不及拦截 —— 必须有显式标志。 */
    private boolean crashing;
    /** 同源去重：上次实际结算伤害的 tick 与直接来源实体。同一爆炸实体的多次
     *  接触判定只结算一次；不同来源（两发导弹齐射）各自结算。 */
    private int lastHurtTick = -1;
    private Entity lastHurtDirect;
    /** 碰撞扫描去重：本 tick 已处理过实体碰撞则跳过（多对象同 tick 聚合）。 */
    private int collisionScanTick = -1;

    // ---- 起飞阶段一次性提示（加力 → 抬轮 → 离地）----
    private boolean abCalled;
    private boolean rotateCalled;
    private boolean wasOnGround = true;
    /** 上一 tick 减速保持状态（进入/退出时给驾驶员一次性提示）。 */
    private boolean prevSpeedHold;

    // ---------------------------------------------------------------- 构造

    public F22Entity(EntityType<? extends F22Entity> type, Level level) {
        super(type, level);
        this.blocksBuilding = true;
    }

    // ---------------------------------------------------------------- 访问器

    public Quaternionf orientation() {
        return this.orient;
    }

    public Quaternionf prevOrientation() {
        return this.prevOrient;
    }

    /**
     * 渲染插值姿态（优化④：开启时走三样本因果 Hermite——常速无纹波、
     * tick 边界斜率突变量减半；关闭或样本退化时回退 nlerp）。
     */
    public Quaternionf orientationAt(float partialTicks, Quaternionf dest) {
        if (OrientationInterp.SMOOTH_ENABLED) {
            return this.attitudeInterp.squad3(this.prevPrevOrient, this.prevOrient,
                    this.orient, partialTicks, dest);
        }
        float x = this.prevOrient.x;
        float y = this.prevOrient.y;
        float z = this.prevOrient.z;
        float wq = this.prevOrient.w;
        float dot = x * this.orient.x + y * this.orient.y
                + z * this.orient.z + wq * this.orient.w;
        if (dot < 0.0F) {
            x = -x;
            y = -y;
            z = -z;
            wq = -wq;
        }
        dest.set(Mth.lerp(partialTicks, x, this.orient.x),
                Mth.lerp(partialTicks, y, this.orient.y),
                Mth.lerp(partialTicks, z, this.orient.z),
                Mth.lerp(partialTicks, wq, this.orient.w)).normalize();
        return dest;
    }

    /**
     * tick 边界快照：历史前移一位（{@code prevPrev ← prev ← orient}）。
     * 保持三样本连续，Hermite 切线才有上一段的角速度可用。
     */
    private void shiftOrientationHistory() {
        this.prevPrevOrient.set(this.prevOrient);
        this.prevOrient.set(this.orient);
    }

    /**
     * 姿态跳变（服务器重同步 / 离机末态采纳 / 读档）：三样本对齐到当前姿态，
     * 本 tick 插值退化为静止、下一段切线干净——跳变处不产生跨历史的甩尾。
     */
    private void alignOrientationHistory() {
        this.prevOrient.set(this.orient);
        this.prevPrevOrient.set(this.orient);
    }

    // ---------------------------------------------------------------- 座舱机位（相机子系统）
    //
    // 1:1 复刻自主包 chinese-steel 的 F16bEntity#cockpitEyePos / #thirdPersonCamera：
    // 「机体上有哪些点」是机型数据，属于实体；相机只负责消费，不硬编码机位。

    /**
     * <b>第一人称座舱眼偏移</b>（机体系：+Y 上、−Z 机头，单位方块，相对实体原点）。
     *
     * <p>实测值（两次上调 1.50→1.80→2.00）：眼点位于座舱盖 (y 1.84~2.31) 上段视线，
     * 与前起落架（z −3.52~−3.08）近邻 —— 因此 {@code J20Renderer} 在第一人称下
     * 不绘制起落架，否则低头即见支柱穿舱。
     *
     * <p><b>已含眼高</b>（不同于主包「座位 + 1.62 眼高」的拆分）：J-20 的座舱竖直
     * 空间只有约 0.9 格，眼高与座位无法独立取值，实测直接给合成值更稳。
     */
    public static final Vector3f COCKPIT_EYE_OFFSET = new Vector3f(0.0F, 3.15F, -5.90F);

    /** cockpitEyePos 的复用四元数与向量缓冲（避免逐帧分配）。 */
    private final Quaternionf camQScratch = new Quaternionf();
    private final Vector3f camEyeOffScratch = new Vector3f();
    private final Vector3f camEyeScratch = new Vector3f();

    /**
     * J-20 第三人称机位：默认设置（8 格）下 {@code 7.0 + 0.82×8 ≈ 13.6} 格，
     * 与旧版硬编码的 13.5 格基本一致（机身 13.67 长，刚好框住整机与尾焰）。
     *
     * <p>类型来自 {@link JetCockpit.ThirdPersonCamera}（2026-11-07 提取）：相机链
     * 改为吃接口后，机位档案必须是一个共享类型，否则 J-20 与 F-14 的 record
     * 互不相识、调用方要写两份重载。
     */
    public static final JetCockpit.ThirdPersonCamera DEFAULT_THIRD_PERSON_CAMERA =
            new JetCockpit.ThirdPersonCamera(9.0F, 1.7F, 0.95F, 2.4F);

    /** 第三人称机位档案（机型可覆写）。 */
    @Override
    public JetCockpit.ThirdPersonCamera thirdPersonCamera() {
        return DEFAULT_THIRD_PERSON_CAMERA;
    }

    /** {@link JetCockpit}：加力状态（相机 FOV / 尾焰用）。 */
    @Override
    public boolean camAfterburner() {
        return this.isAfterburnerOn();
    }

    /**
     * <b>第一人称固定座舱机位</b>（参考卓越前线的 {@code UseFixedCameraPos}）：
     * 机体插值位置 + 姿态旋转后的座舱眼偏移。
     *
     * <p>由 {@code CameraMixin} 在第一人称时直接 {@code setPosition} 到该位置 ——
     * 相机不依赖玩家实体的眼睛（原版眼睛沿<b>世界竖直</b>，横滚时会甩出座舱），
     * 因此无需任何"眼位补偿"补丁：机位本身就是变换链的正确结果。
     *
     * <p><b>位置必须用 {@code xo→x} 插值</b>（与原版 {@code Camera.setup} 一致）：
     * 实体渲染位置是插值后的，若这里直接用 {@code getX()}，相机与机身会错开
     * 「本 tick 位移 × (1−partialTicks)」（巡航 2.5 格/tick 时最大 2.5 格），
     * 表现为座舱内视线的高频抽搐。姿态侧同理用 {@link #orientationAt}。
     */
    public Vec3 cockpitEyePos(float partialTicks) {
        this.orientationAt(partialTicks, this.camQScratch)
                .transform(this.camEyeOffScratch.set(COCKPIT_EYE_OFFSET), this.camEyeScratch);
        double t = Mth.clamp(partialTicks, 0.0D, 1.0D);
        return new Vec3(Mth.lerp(t, this.xo, this.getX()) + this.camEyeScratch.x,
                Mth.lerp(t, this.yo, this.getY()) + this.camEyeScratch.y,
                Mth.lerp(t, this.zo, this.getZ()) + this.camEyeScratch.z);
    }

    public boolean isGearDown() {
        return (this.entityData.get(DATA_FLAGS) & FLAG_GEAR_DOWN) != 0;
    }

    // ---------------------------------------------------------------- FlightBody 端口
    // ⚠️ 这些方法必须保留 body 前缀，不能直接实现 getDeltaMovement/setDeltaMovement/
    //    move/onGround/getX/getY/getZ：Loom 会把 Entity 的同名方法重映射成
    //    intermediary 名，而自定义接口的方法名不映射，运行期就会 AbstractMethodError
    //    （2026-11-07 服务器崩溃的根因，详见 FlightBody 类注释）。

    @Override
    public Vec3 bodyVelocity() {
        return this.getDeltaMovement();
    }

    @Override
    public void setBodyVelocity(Vec3 movement) {
        this.setDeltaMovement(movement);
    }

    @Override
    public void moveBody(MoverType type, Vec3 movement) {
        this.move(type, movement);
    }

    @Override
    public boolean bodyOnGround() {
        return this.onGround();
    }

    @Override
    public double bodyX() {
        return this.getX();
    }

    @Override
    public double bodyY() {
        return this.getY();
    }

    @Override
    public double bodyZ() {
        return this.getZ();
    }

    // ---- 客户端起落架动画状态（渲染器本地，不同步、不持久化）----
    /**
     * 起落架动画进度（0 = 放下，1 = 收起；负值 = 未初始化，首次渲染时取当前目标态）。
     *
     * <p>放在实体实例上而不是渲染器的静态 Map：实体移除后随对象一起回收
     * （静态 Map 按实体 id 键控会缓慢泄漏，且 MC 回收复用实体 id 时会让
     * 新机体的起落架动画从旧机体的进度继续）。
     */
    private float gearAnimClient = -1.0F;

    /** 渲染器读取/推进客户端起落架动画进度（见 {@code J20Renderer#gearAnim}）。 */
    public float gearAnimClient() {
        return this.gearAnimClient;
    }

    /** 渲染器写回客户端起落架动画进度。 */
    public void gearAnimClient(float v) {
        this.gearAnimClient = v;
    }

    // ---- 客户端武器舱门动画进度（主舱 / 侧舱各一份；服务端只同步开合目标位）----
    private float mainBayAnimClient = -1.0F;
    private float sideBayAnimClient = -1.0F;

    /** 渲染器读取客户端主舱门动画进度。 */
    public float mainBayAnimClient() {
        return this.mainBayAnimClient;
    }

    /** 渲染器写回客户端主舱门动画进度。 */
    public void mainBayAnimClient(float v) {
        this.mainBayAnimClient = v;
    }

    /** 渲染器读取客户端侧舱门动画进度。 */
    public float sideBayAnimClient() {
        return this.sideBayAnimClient;
    }

    /** 渲染器写回客户端侧舱门动画进度。 */
    public void sideBayAnimClient(float v) {
        this.sideBayAnimClient = v;
    }

    public boolean isAfterburnerOn() {
        return (this.entityData.get(DATA_FLAGS) & FLAG_AFTERBURNER) != 0;
    }

    public float getThrottle() {
        return (this.entityData.get(DATA_THROTTLE) & 0xFF) / 100.0F;
    }

    /**
     * 当前纵向过载（{@code |升力| / 重力}，1 ≈ 平飞）。
     *
     * <p>客户端每 tick 跑同一份 {@link FlightModel#step}，所以驾驶员本地值是最新的；
     * 仅用于表现层（FOV 压缩 / 镜头下沉 / 暗角），不参与物理与同步。
     */
    public float loadFactor() {
        return this.flight.lastLoadFactor();
    }

    public float getInputPitch() {
        return this.entityData.get(DATA_IN_PITCH) / 100.0F;
    }

    public float getInputTurn() {
        return this.entityData.get(DATA_IN_TURN) / 100.0F;
    }

    public float getInputYaw() {
        return this.entityData.get(DATA_IN_YAW) / 100.0F;
    }

    public float getHealth() {
        return this.entityData.get(DATA_HEALTH);
    }

    /**
     * 残骸化（{@link WreckFx#begin} 调用）：同步血量归零、熄油门与加力。
     *
     * <p>致命撞击路径（速度阈值直接触发 {@code crash()}）可能还没扣血，
     * 这里统一把同步血量写成 0 —— 客户端 {@code tick()} 以血量 ≤ 0 冻结本地预测，
     * 尾焰 / 发动机音也据此停机，只留下 WreckFx 的火焰粒子。
     */
    public void markWreckedForFx() {
        this.health = 0.0F;
        this.entityData.set(DATA_HEALTH, 0.0F);
        this.entityData.set(DATA_THROTTLE, (byte) 0);
        byte flags = this.entityData.get(DATA_FLAGS);
        this.entityData.set(DATA_FLAGS, (byte) (flags & ~FLAG_AFTERBURNER));
    }

    @Override
    public float serviceHealth() {
        // 读字段而不是 DATA_HEALTH：读档后两者可能短暂不同步
        return this.health;
    }

    @Override
    public float serviceMaxHealth() {
        return MAX_HEALTH;
    }

    @Override
    public void serviceRepair(float amount) {
        this.health = Math.min(MAX_HEALTH, this.health + amount);
        this.entityData.set(DATA_HEALTH, this.health);
    }

    @Override
    public void setServiceLock(int ticks) {
        this.serviceLockTicks = Math.max(this.serviceLockTicks, ticks);
    }

    @Override
    public boolean isServiceLocked() {
        return this.serviceLockTicks > 0;
    }

    @Override
    public Vec3 servicePort() {
        return new Vec3(this.getX(), this.getY() + this.getBbHeight() * 0.55D, this.getZ());
    }

    @Override
    public int fuelCapacity() {
        return FUEL_CAPACITY;
    }

    @Override
    public int energyCapacity() {
        return ENERGY_CAPACITY;
    }

    @Override
    public net.minecraft.network.syncher.EntityDataAccessor<Integer> fuelData() {
        return DATA_FUEL;
    }

    @Override
    public net.minecraft.network.syncher.EntityDataAccessor<Integer> energyData() {
        return DATA_ENERGY;
    }

    /**
     * 燃油耗尽时切断油门与加力（双端同规则）。
     *
     * <p>必须在 {@code flight.step} 之前调用：推力由油门/加力在 step 内计算，
     * 事后再改速度会与客户端预测分叉。
     */
    private void applyFuelGate(FlightInput input) {
        if (VehicleResources.hasFuel(this)) {
            return;
        }
        input.set(FlightInput.ACT_THROTTLE_UP, false);
        input.set(FlightInput.ACT_AFTERBURNER, false);
        this.flight.cutThrottle();
    }

    public int aamLeft() {
        return this.entityData.get(DATA_AAM);
    }

    public int sramLeft() {
        return this.entityData.get(DATA_SRAM);
    }

    // ---------------------------------------------------------------- 机载弹药舱

    @Override
    public AircraftAmmoBay ammoBay() {
        return this.ammoBay;
    }

    @Nullable
    @Override
    public AmmoBayHost.Group ammoGroup(AmmoKind kind) {
        return switch (kind) {
            // 导弹格（侧舱 2 格 / 主舱 6 格）接收任意导弹，槽位校验只看
            // AmmoKind#isMissile()（见 AircraftAmmoBay#accepts）。这里仍给出
            // 「弹种 → 通道」的映射，供任何按分区查询的调用方使用 —— 6 种弹都能挂，
            // 不要再把 PL 系列挡在 F-22 弹舱之外。
            case AIM9, PL10 -> AmmoBayHost.Group.SRAM;
            case AIM120, PL11, PL12, PL15 -> AmmoBayHost.Group.MRAAM;
            case PARACHUTE -> AmmoBayHost.Group.PARACHUTE;
            default -> null;
        };
    }

    @Override
    public void onAmmoBayChanged() {
        if (!this.level().isClientSide) {
            this.syncModelFromBay();
            this.refreshAmmoCounts();
        }
    }

    /**
     * 挂架型号由弹药舱内容推导（装什么打什么）。
     *
     * <p>分区里第一个已装填弹种决定挂架型号；空舱时回落 AIM-9 / AIM-120。
     * 每次弹药舱变化都重写 DataTracker，保证渲染、HUD、发射三处读到的型号一致。
     */
    private void syncModelFromBay() {
        this.entityData.set(DATA_SRAM_MODEL, sramModelOf(this.sramKind()));
        this.entityData.set(DATA_AAM_MODEL, aamModelOf(this.aamKind()));
    }

    /**
     * 从弹药舱内容重建剩余弹数缓存并下发 HUD。
     *
     * <p>按<b>分区</b>计数（格斗弹 4 / 中距弹 8），与挂点渲染的容量口径一致；
     * 型号只影响外观与弹种名，不影响容量。
     */
    private void refreshAmmoCounts() {
        this.sramLeft = this.ammoBay.countGroup(AmmoBayHost.Group.SRAM);
        this.aamLeft = this.ammoBay.countGroup(AmmoBayHost.Group.MRAAM);
        this.entityData.set(DATA_SRAM, this.sramLeft);
        this.entityData.set(DATA_AAM, this.aamLeft);
        this.entityData.set(DATA_SLOT_KINDS, this.ammoBay.packKinds(0));
        this.entityData.set(DATA_SLOT_KINDS_HI, this.ammoBay.packKinds(1));
    }

    /** 第 {@code word} 段导弹槽弹种打包值（客户端渲染逐槽选网格用）。 */
    public long slotKinds(int word) {
        return word == 0 ? this.entityData.get(DATA_SLOT_KINDS)
                : word == 1 ? this.entityData.get(DATA_SLOT_KINDS_HI) : 0L;
    }

    /** 格斗弹槽当前装填的弹种（空槽回落 AIM-9）。 */
    private AmmoKind sramKind() {
        AmmoKind kind = this.ammoBay.firstKind(AmmoBayHost.Group.SRAM);
        return kind != null ? kind : AmmoKind.AIM9;
    }

    /** 中距弹槽当前装填的弹种（空槽回落 AIM-120）。 */
    private AmmoKind aamKind() {
        AmmoKind kind = this.ammoBay.firstKind(AmmoBayHost.Group.MRAAM);
        return kind != null ? kind : AmmoKind.AIM120;
    }

    /** 弹种 → 挂架型号（格斗弹通道；混装后任意弹种都可能出现在这里）。 */
    public static int sramModelOf(AmmoKind kind) {
        return kind == null ? SRAM_MODEL_AIM9 : AircraftMissileEntity.modelOf(kind);
    }

    /** 弹种 → 挂架型号（中距弹通道）；空槽回落 AIM-120。 */
    public static int aamModelOf(AmmoKind kind) {
        return kind == null ? AAM_MODEL_AIM120 : AircraftMissileEntity.modelOf(kind);
    }

    /** 热诱弹余量（投放单位，1 = 一对）。 */
    public int flareCount() {
        return this.entityData.get(DATA_FLARE_COUNT) & 0xFF;
    }

    /** 格斗弹挂架当前型号（由弹舱内容推导）。 */
    public int sramModel() {
        return this.entityData.get(DATA_SRAM_MODEL);
    }

    /**
     * 旧协议入口（{@code J20LoadoutSelectPayload}）：型号已改为由弹药舱推导，
     * 这里不再接受外部指定，只把 DataTracker 重新对齐到弹舱内容。
     */
    public void setSramModel(int model) {
        this.syncModelFromBay();
        this.refreshAmmoCounts();
    }

    /** 型号显示名（GUI/HUD 共用；混装后两个通道都可能显示任意弹种）。 */
    public static String sramModelName(int model) {
        return J20Entity.modelName(model);
    }

    /** 型号短标签（HUD 图标下方 32 px 位宽，长名会溢出）。 */
    public static String sramModelLabel(int model) {
        return J20Entity.modelLabel(model);
    }

    /** 中距弹挂架当前型号（由弹舱内容推导）。 */
    public int aamModel() {
        return this.entityData.get(DATA_AAM_MODEL);
    }

    /**
     * 旧协议入口（{@code J20LoadoutSelectPayload}）：同 {@link #setSramModel}，
     * 型号由弹药舱内容决定，外部入参忽略。
     */
    public void setAamModel(int model) {
        this.syncModelFromBay();
        this.refreshAmmoCounts();
    }

    /** 中距弹型号显示名（GUI/HUD 共用）。 */
    public static String aamModelName(int model) {
        return J20Entity.modelName(model);
    }

    /** 中距弹型号短标签（HUD 32 px 位宽）。 */
    public static String aamModelLabel(int model) {
        return J20Entity.modelLabel(model);
    }

    public int lockTargetId() {
        return this.entityData.get(DATA_LOCK);
    }

    // ---------------------------------------------------------------- 隐身 / 雷达

    @Override
    public StealthState stealth() {
        return this.stealth;
    }

    @Override
    public RcsProfile rcsProfile() {
        return RCS_PROFILE;
    }

    /** 机载雷达当前频段（客户端只读，服务端权威）。 */
    public RadarBand radarBand() {
        return RadarBand.byId(this.entityData.get(DATA_RADAR_BAND));
    }

    /**
     * 服务端：切换机载雷达频段（网络层已校验发送者是驾驶员）。
     *
     * <p>刻意做成「只有一个开关」而不是两种雷达：现实中同一部有源相控阵换波形即可，
     * 而且两个频段互有胜负（厘米波打常规目标、米波打隐身），玩家必须临场判断。
     */
    public void requestRadarBandToggle() {
        if (this.level().isClientSide) {
            return;
        }
        this.radarBand = this.radarBand == RadarBand.METER ? RadarBand.CENTIMETER : RadarBand.METER;
        this.entityData.set(DATA_RADAR_BAND, this.radarBand.id());
        if (this.getControllingPassenger() instanceof Player p) {
            p.displayClientMessage(Component.literal("雷达频段 · " + this.radarBand.label()
                    + (this.radarBand == RadarBand.METER ? "（反隐身：低 RCS 目标增益，常规目标 −40%）"
                    : "（火控：常规目标满距，隐身目标无增益）")), true);
        }
    }

    /** 客户端只读：主动隐身是否开启。 */
    public boolean stealthActive() {
        return this.entityData.get(DATA_STEALTH);
    }

    /** 客户端只读：当前 RCS（不含姿态项）。 */
    public float currentRcs() {
        return this.entityData.get(DATA_RCS);
    }

    /** 客户端只读：隐身能量（0..{@link StealthState#ENERGY_MAX}）。 */
    public int stealthEnergy() {
        return this.entityData.get(DATA_STEALTH_ENERGY);
    }

    /** 客户端只读：隐身冷却剩余 tick。 */
    public int stealthCooldown() {
        return this.entityData.get(DATA_STEALTH_COOLDOWN);
    }

    @Override
    public Vec3 noseHorizontal() {
        Vector3f nose = this.orient.transform(new Vector3f(0.0F, 0.0F, -1.0F));
        double len = Math.hypot(nose.x, nose.z);
        if (len < 1.0E-4D) {
            double yawRad = Math.toRadians(this.getYRot());
            return new Vec3(-Math.sin(yawRad), 0.0D, Math.cos(yawRad));
        }
        return new Vec3(nose.x / len, 0.0D, nose.z / len);
    }

    /** 服务端：切换隐身（网络层已校验发送者是驾驶员）。 */
    public void requestStealthToggle() {
        if (this.level().isClientSide) {
            return;
        }
        StealthState.ToggleResult result = this.stealth.toggle();
        if (this.getControllingPassenger() instanceof Player p) {
            String msg = switch (result) {
                case ON -> "隐身系统开启 · RCS 压缩至 0.005%（−43 dB）";
                case OFF -> "隐身系统关闭";
                case COOLDOWN -> "隐身冷却中（" + (this.stealth.cooldown() / 20 + 1) + "s）";
                case NO_ENERGY -> "隐身能量不足";
                case NOT_CAPABLE -> "本机型不具备主动隐身";
            };
            p.displayClientMessage(Component.literal(msg), true);
        }
        this.pushStealth();
    }

    /** 把隐身状态写进同步字段（服务端每 tick 一次）。 */
    private void pushStealth() {
        this.entityData.set(DATA_STEALTH, this.stealth.active());
        this.entityData.set(DATA_RCS, this.stealth.currentRcs(this.airspeed()));
        this.entityData.set(DATA_STEALTH_ENERGY, this.stealth.energy());
        this.entityData.set(DATA_STEALTH_COOLDOWN, this.stealth.cooldown());
        this.entityData.set(DATA_RADAR_BAND, this.radarBand.id());
    }

    public float rollInput() {
        return this.flight.rollInput();
    }

    public float airspeed() {
        return this.flight.airspeed();
    }

    public FlightModel flightModel() {
        return this.flight;
    }

    // ---------------------------------------------------------------- ManeuverHost 端口
    // 同样必须加 host 前缀，原因见 FlightBody 的类注释。

    @Override
    public boolean hostOnGround() {
        return this.onGround();
    }

    @Override
    public double hostY() {
        return this.getY();
    }

    @Override
    public float hostYaw() {
        return this.getYRot();
    }

    @Override
    public Vec3 hostVelocity() {
        return this.getDeltaMovement();
    }

    /** 机动动作控制器（命令层触发用）。 */
    public ManeuverController maneuverController() {
        return this.maneuver;
    }

    // ---------------------------------------------------------------- 输入（客户端权威）

    /** 由客户端控制处理器写入本地模拟所用的输入（客户端权威，零延迟）。 */
    public void setLocalInput(FlightInput src) {
        this.localInput.copyFrom(src);
    }

    public void setPredicting(boolean value) {
        this.predicting = value;
        if (value) {
            this.flight.alignForPrediction(this.getThrottle());
        } else {
            // 停止预测 = 离机流程已经落地（乘客包已到），冻结期结束
            this.dismountPending = false;
            this.readSyncedAttitude();
            this.alignOrientationHistory();
        }
    }

    public boolean isPredicting() {
        return this.predicting;
    }

    /**
     * 服务端：采纳客户端离机末态（位置 + 四元数姿态 + 速度）。
     *
     * <p>与 F-14 同构：离机后无人物理从玩家看到的最后一帧继续，姿态用客户端
     * 四元数，操纵瞬态全部清零，避免带着旧角速度在空中翻筋斗。
     */
    public void adoptDismountState(Vec3 pos, Vec3 velocity, Quaternionf attitude) {
        this.setPos(pos.x, pos.y, pos.z);
        this.setDeltaMovement(velocity);
        this.orient.set(attitude).normalize();
        this.alignOrientationHistory();
        this.setYRot(this.computeNoseYaw(this.orient));
        this.setXRot(this.computeNosePitch(this.orient));
        this.syncOrientation();
        this.serverInput.reset();
        this.localInput.reset();
        this.flight.setThrottle(0.0F);
        this.flight.resetControlTransients();
    }

    /** 由网络报文调用（仅服务端）：写入驾驶员输入。 */
    public void applyClientInput(float pitch, float turn, float yaw, int actions,
                                 float aimPitch, float aimYaw) {
        this.serverInput.pitch = Mth.clamp(pitch, -1.0F, 1.0F);
        this.serverInput.turn = Mth.clamp(turn, -1.0F, 1.0F);
        this.serverInput.yaw = Mth.clamp(yaw, -1.0F, 1.0F);
        this.serverInput.aimPitch = Mth.clamp(aimPitch, -90.0F, 90.0F);
        this.serverInput.aimYaw = Mth.wrapDegrees(aimYaw);
        this.serverInput.hasAim = true;
        this.serverInput.actions = actions & 0xFFFF;
        this.ticksSinceInput = 0;
    }

    /**
     * 「输入中转」（§5.5）：用服务端同步回来的输入组装本地模拟所用输入。
     *
     * <p>与「本地预测」的唯一区别在输入来源：本地预测吃本地当帧输入，比服务端早
     * 1 tick，航迹以 v·sinΔθ 缓慢分叉、必须持续对账（抖动）；输入中转两侧输入序列
     * 完全一致，从同一状态跑同一份代码，构造上不会分叉。
     *
     * <p>油门单独处理：服务端已把积分后的油门同步在 {@code DATA_THROTTLE}，客户端
     * 先采用该值再让 {@code step()} 按同一份 actions 积分一次，恰好等于服务端
     * 当前 tick 的油门值（主包同款技巧）。
     */
    private void relayInputFromServer() {
        final int maneuver = this.entityData.get(DATA_MANEUVER) & 0xFF;
        this.flight.maneuverMode = maneuver;
        if (maneuver != 0) {
            // 机动脚本运行中：本 tick 的输入由服务端脚本生成，客户端必须照抄
            // 服务端广播的**有效输入**才能复现同一段物理（脚本会覆盖玩家的杆量）。
            this.localInput.pitch = this.getInputPitch();
            this.localInput.turn = this.getInputTurn();
            this.localInput.yaw = this.getInputYaw();
        }
        // 常规飞行：pitch/turn/yaw 保持 setLocalInput() 写入的**本地当帧值**。
        // ⛔ 不要无条件改用 DATA_IN_*：那是服务端上一 tick 用过的值，
        //    时间线是「客户端 N 采集 → 发包 → 服务端 N+1 用 → 广播 → 客户端 N+2 读」，
        //    客户端实际会落后整整两 tick。压杆稳定时两轨迹重合，**松杆瞬间**
        //    一个 tick 就差一半的坡度指令（smoothTurn 平滑通道，当时 0.62），实测位移差 1.17 格；
        //    再被每 tick 一个的 teleport 包抹平 ⇒ 「做完转向机动瞬移」。
        this.localInput.actions = this.entityData.get(DATA_ACTIONS) & 0xFFFF;
        this.flight.setThrottle(this.getThrottle());
    }

    // ---------------------------------------------------------------- tick

    @Override
    public void tick() {
        // 残骸：服务端停止飞控/武器/预测，交给 WreckFx 燃烧演出（15 s 后爆炸移除）。
        // 客户端不冻结 tick —— 它还负责按同步数据推进姿态历史，冻结会让模型在
        // 最后两帧姿态之间来回插值（抖动）；本地预测在驾驶员被弹出后自然停止。
        if (!this.level().isClientSide && WreckFx.isWrecked(this)) {
            super.tick();
            WreckFx.tickWreck(this);
            return;
        }
        super.tick();
        if (this.serviceLockTicks > 0) {
            this.serviceLockTicks--;
        }

        if (this.level().isClientSide) {
            // 残骸（同步血量 ≤ 0）：停止本地预测，位置/姿态完全交给服务端包
            if (this.getHealth() <= 0.0F) {
                this.setPredicting(false);
            }
            this.shiftOrientationHistory();
            // 离机意图已发出：本地预测停在报告点，等乘客包到达后交给服务端
            if (this.dismountPending && --this.dismountPendingTicks <= 0) {
                this.dismountPending = false;
            }
            // 离机冻结窗内若本地驾驶员已经不在驾驶位（乘客包已到），立即停止预测 ——
            // 不能等 20 tick 超时。⛔ 超时后客户端会恢复 step()，而离机后的无人管线
            // （收油 + 速度衰减）只在服务端跑：客户端少这一项会沿「无衰减」轨迹继续
            // 积分，与服务端越拉越开，偏差一旦超过 12 格就触发 lerpTo 的「强制传送」
            // 把机体拽回 —— 实机表现就是「离机后飞机先定住、然后被拉回」。
            // J-20 没有 F-14 的 DATA_PILOT 同步槽，这里直接按「本地驾驶员是否还在」判定。
            if (this.dismountPending && this.predicting
                    && !(this.getControllingPassenger() instanceof Player p && p.isLocalPlayer())) {
                this.dismountPending = false;
                this.setPredicting(false);
            }
            if (this.predicting) {
                if (!this.dismountPending) {
                    // 输入中转（§5.1 主包选型）：客户端物理吃「服务端广播回来的同一份输入」，
                    // 两侧输入序列一致 → 构造上无分叉；位置仍是客户端权威
                    // （原版 ServerboundMoveVehiclePacket 转发）。
                    this.relayInputFromServer();
                    this.applyFuelGate(this.localInput);
                    this.flight.step(this, this.localInput, true);
                }
            } else {
                this.readSyncedAttitude();
            }
        } else {
            this.tickServer();
        }

        // 两侧都用姿态四元数反推原版 yaw/pitch（命名牌 / 乘客朝向 / 摄像机）
        this.setYRot(this.computeNoseYaw(this.orient));
        this.setXRot(this.computeNosePitch(this.orient));

        if (this.hurtTime > 0) {
            this.hurtTime--;
        }
    }

    /** 服务端 tick：物理推进 + 输入失联切断油门 + 武器 + 机构 + 损管（§4.9）。 */
    private void tickServer() {
        this.shiftOrientationHistory();
        LivingEntity pilot = this.getControllingPassenger();
        // AI 驾驶与玩家驾驶并列：AI 没有客户端，必须走服务端权威积分
        if (this.aiPiloted) {
            chinese.steel.com.entity.ai.BotPilot.tick(this);
        }
        final boolean piloted = pilot != null || this.aiPiloted;

        // ---- 上机：清除离机速度衰减（ywzj 没有「油门先松再按」闸门）----
        if (piloted && !this.wasPiloted) {
            AircraftDismount.clearSpeedFade(this);
            if (this.spawnGraceTicks > 0) {
                this.status("机体自检护盾 " + ((this.spawnGraceTicks + 19) / 20) + "s");
            }
        }
        final boolean justLeft = this.wasPiloted && !piloted;
        this.wasPiloted = piloted;

        // 失联保护：1 秒没有输入视同无输入（对齐主包 20 tick）
        if (piloted && this.ticksSinceInput++ > 20) {
            this.serverInput.reset();
        }
        if (!piloted) {
            this.serverInput.reset();
            this.flight.cutThrottle();
            // 只在驾驶员刚离开的 tick 清操纵瞬态；之后交给风标/气动
            if (justLeft) {
                this.flight.resetControlTransients();
                AircraftDismount.beginSpeedFadeIfAbsent(this, this.getDeltaMovement());
            }
        }

        // ---- 机动动作系统（服务端生成输入；客户端经 DATA_IN_* 中转跟随）----
        // 校验顺序：无驾驶员 / 玩家显著杆量 → 中断；否则脚本覆盖本 tick 的**有效输入**。
        // ⛔ 脚本只写 maneuverInput，绝不写 serverInput：后者是打断判据（见字段注释）。
        this.maneuverInput.copyFrom(this.serverInput);
        if (this.maneuver.isRunning()) {
            if (!piloted || this.maneuver.playerInterrupted(this.serverInput)) {
                this.maneuver.abort(this, "机动中断 · 手动接管");
            } else {
                this.maneuver.tick(this, this.maneuverInput);
            }
        }
        final int maneuverFlags = this.maneuver.flightFlags();
        // AI 驾驶且已离地：三轴杆量走直控通道（地面仍走键盘通道：A/D 前轮转向、S 抬轮）。
        // ⛔ 只在服务端生效，且不同步给客户端：AI 机体没有本地驾驶员，客户端不预测。
        this.flight.maneuverMode = maneuverFlags
                | (this.aiPiloted && !this.onGround() ? FlightModel.MANEUVER_BOT_PILOT : 0);

        // ---- 热诱弹：波次推进 + 自动装填（服务端权威，客户端只读余量）----
        this.tickFlares();

        // ---- 内埋武器舱：舱门开合计时 + 挂起发射兑现 ----
        this.tickBay();

        // ---- 着陆驻机：无人 + 贴地 + 基本静止 → 锁定，停掉气动与位移 ----
        this.tickGroundPark(piloted);

        // ---- 逐 tick 对账：有人驾驶时服务端位置 = 客户端最近一次上报值 ----
        // 与 F-14 同构（docs/F-14-接入与方案适配.md §11.3）。服务端仍然跑 step()
        // 拿到速度/碰撞/姿态，但<b>不把这一步的位移落进位置</b>：位置每 tick 被
        // setPos 拉回上报点，漂移没有累积通道 ⇒ 不会越过阈值触发一次拉回瞬移。
        if (this.ticksSinceReport < Integer.MAX_VALUE) {
            this.ticksSinceReport++;
        }
        final boolean mirror = piloted && !this.aiPiloted
                && this.ticksSinceReport <= MIRROR_MAX_STALE;
        final double mirrorX = this.getX();
        final double mirrorY = this.getY();
        final double mirrorZ = this.getZ();

        // ---- 上报断流：客户端仍在机上，但位置权威端突然没有数据 ----
        // 与 F-14 同构：客户端卡顿/暂停/弱网时，服务端不能用陈旧输入自己积分
        // （会沿旧航向飞出几十格，恢复上报后又被拽回 = 橡皮筋）。冻结在最后上报点，
        // 等下一次上报（absMoveTo）采纳客户端当前位置后继续。
        final boolean starved = piloted && !this.aiPiloted
                && this.ticksSinceReport > MIRROR_MAX_STALE;
        if (starved && !this.reportGapLogged && this.reports.hasSample()) {
            this.reportGapLogged = true;
            // 日志分级（与 F-14 同构）：单机（驾驶员即本机房主）时断流几乎总是本机客户端
            // 停顿 —— 暂停/切窗口边缘的失焦抖动、窗口拖拽、加载卡顿。冻结-恢复机制自动
            // 兜底，属预期行为，降为 INFO 避免误当故障；多人（含 LAN 远程驾驶员）的断流
            // 才真正意味着弱网/丢包，保留 WARN。真暂停期间集成服务器不 tick 实体
            // （tickPaused 分支），计数器不会增长，不存在「暂停本身触发告警」的路径。
            if (pilot instanceof Player hostPilot
                    && this.level().getServer().isSingleplayerOwner(hostPilot.getGameProfile())) {
                chinese.steel.com.IcbmMod.LOGGER.info(
                        "[F22] 位置上报暂停 {} tick（单机客户端停顿，属预期：暂停/切窗口/卡顿）："
                                + "服务端冻结物理等待，恢复后自动继续。",
                        this.ticksSinceReport);
            } else {
                chinese.steel.com.IcbmMod.LOGGER.warn(
                        "[F22] 客户端位置上报中断 {} tick：服务端已冻结物理等待（不再用陈旧输入积分）。"
                                + "常见原因：客户端卡顿/暂停/切窗口/弱网；恢复上报后自动继续。",
                        this.ticksSinceReport);
            }
        }

        if (starved) {
            // 冻结：位置停在最后上报点，不跑气动/碰撞，避免服务端自己飞出航迹
            this.setDeltaMovement(Vec3.ZERO);
        } else if (!this.parked) {
            double preVy = this.getDeltaMovement().y;
            double preH = Math.hypot(this.getDeltaMovement().x, this.getDeltaMovement().z);
            this.applyFuelGate(this.maneuverInput);
            this.flight.step(this, this.maneuverInput, piloted);

            // ---- 碰撞事件管线（统一检测/结算：致命撞击/硬着陆/撞墙扫掠/实体碰撞）----
            if (this.detectAndResolveCollisions(preVy, preH)) {
                return;   // 本 tick 已坠毁
            }

            // 有人驾驶：撤销 step() 的位移，服务端位置严格等于客户端最近上报值
            if (mirror) {
                this.setPos(mirrorX, mirrorY, mirrorZ);
            }
            if (!piloted) {
                // 离机后水平速度按 smoothstep 平滑衰减（垂直仍由气动/重力积分）
                this.setDeltaMovement(AircraftDismount.applySpeedFade(this, this.getDeltaMovement()));
            }
        } else {
            // 着陆停稳：气动/位移全部停止，位置不再被任何残量改写
            this.setDeltaMovement(Vec3.ZERO);
        }

        // ---- 隐身：能量 / 冷却 / 武器破环，然后同步给客户端 ----
        this.stealth.tickServer(piloted);
        this.pushStealth();

        // ---- 损管（§4.9）：血量 <45% 持续冒烟（状态反馈类服务端粒子）----
        if (this.health < MAX_HEALTH * 0.45F && this.tickCount % 4 == 0
                && this.level() instanceof ServerLevel sl) {
            Vec3 tail = this.modelToWorld(0.0D, 1.5D, 5.0D);
            sl.sendParticles(ParticleTypes.SMOKE, tail.x, tail.y, tail.z,
                    2, 0.4D, 0.2D, 0.4D, 0.01D);
        }

        // ---- 座舱锁定保活窗口（客户端锁定后不再逐 tick 发报文）----
        if (this.seekHoldTicks > 0) {
            this.seekHoldTicks--;
            if (this.seekHoldTicks == 0) {
                this.seekTargetId = -1;
            }
        }

        // ---- 武器 ----
        if (this.aamCooldown > 0) {
            this.aamCooldown--;
        }
        if (this.sramCooldown > 0) {
            this.sramCooldown--;
        }
        if (this.lockHoldTicks > 0) {
            this.lockHoldTicks--;
            Entity t = this.level().getEntity(this.entityData.get(DATA_LOCK));
            if (t == null || !t.isAlive()) {
                this.lockHoldTicks = 0;
                this.entityData.set(DATA_LOCK, -1);
            }
        } else if (this.entityData.get(DATA_LOCK) != -1) {
            this.entityData.set(DATA_LOCK, -1);
        }

        // 起落架：玩家与 AI 都能收放（AI 离地后要收起减阻）
        if (this.serverInput.has(FlightInput.ACT_GEAR_TOGGLE)
                && (pilot instanceof Player || this.aiPiloted)) {
            this.serverInput.set(FlightInput.ACT_GEAR_TOGGLE, false);
            this.toggleGear();
        }
        if (pilot instanceof Player shooter) {
            if (this.serverInput.has(FlightInput.ACT_FIRE_PRIMARY)) {
                this.serverInput.set(FlightInput.ACT_FIRE_PRIMARY, false);
                if (VehicleResources.hasEnergy(this)) {
                    this.fireSram(shooter);
                } else {
                    this.status("电力不足 · 武器离线");
                }
            }
            if (this.serverInput.has(FlightInput.ACT_FIRE_SECONDARY)) {
                this.serverInput.set(FlightInput.ACT_FIRE_SECONDARY, false);
                if (VehicleResources.hasEnergy(this)) {
                    this.fireAam(shooter);
                } else {
                    this.status("电力不足 · 武器离线");
                }
            }
            if (this.serverInput.has(FlightInput.ACT_FLARE)) {
                this.serverInput.set(FlightInput.ACT_FLARE, false);
                this.releaseFlare();
            }
        }

        // ---- 起飞阶段提示（一次性 callout：帮助掌握「加力 → 抬轮 → 离地」条件）----
        if (piloted) {
            float v = this.flight.airspeed();
            float vr = this.flight.spec().ground().rotateSpeed();
            if (this.onGround()) {
                if (!this.abCalled && this.flight.throttle() > 0.20F
                        && v > 1.05F && v < vr) {
                    this.abCalled = true;
                    this.status("推力不足 · 按住 W 加油门");
                }
                if (!this.rotateCalled && v >= vr) {
                    this.rotateCalled = true;
                    this.status("达到抬轮速度 · 按住空格抬轮");
                }
            } else if (this.wasOnGround) {
                this.status("离地 · 收起落架（R）");
            }
        }
        if (!this.onGround()) {
            this.abCalled = false;
            this.rotateCalled = false;
        }
        this.wasOnGround = this.onGround();

        // ---- 减速保持状态提示（减速板松开 → 自动油门维持新基准速度）----
        boolean speedHold = this.flight.speedHoldActive();
        if (piloted && speedHold != this.prevSpeedHold) {
            this.prevSpeedHold = speedHold;
            if (speedHold) {
                this.status("减速保持 · " + String.format("%.2f",
                        this.flight.speedHoldTarget()) + " 格/t（油门自动维持）");
            } else {
                this.status("减速保持解除 · 手动油门");
            }
        } else if (!piloted) {
            this.prevSpeedHold = speedHold;
        }

        // ---- 燃油 / 电力：每秒结算一次（有人驾驶时发动机与航电在工作）----
        if (piloted && !this.aiPiloted && this.level().getGameTime() % 20L == 0L) {
            float thr = this.flight.throttle();
            boolean ab = this.serverInput.has(FlightInput.ACT_AFTERBURNER);
            // 2026-11-22：续航增强——军推约 15 分钟、全程加力约 9 分钟；航电约 20 分钟
            VehicleResources.burn(this,
                    1 + Math.round(12.0F * thr) + (ab ? 9 : 0),
                    8 + Math.round(24.0F * thr));
        }

        // ---- 同步 ----
        this.writeFlags();
        this.syncOrientation();
        this.entityData.set(DATA_HEALTH, this.health);
        this.entityData.set(DATA_THROTTLE, (byte) Math.round(this.flight.throttle() * 100.0F));
        // 中转的是**有效输入**（含机动脚本覆写）——客户端要凭它复现同一段物理。
        this.entityData.set(DATA_IN_PITCH, (byte) Math.round(this.maneuverInput.pitch * 100.0F));
        this.entityData.set(DATA_IN_TURN, (byte) Math.round(this.maneuverInput.turn * 100.0F));
        this.entityData.set(DATA_IN_YAW, (byte) Math.round(this.maneuverInput.yaw * 100.0F));
        this.entityData.set(DATA_ACTIONS, this.maneuverInput.actions);
        // 覆写位必须与上面的输入一起下发：两者在同一批 DATA 里到达，客户端才能
        // 「同一 tick 的输入 + 同一 tick 的覆写位」复现服务端物理（见 DATA_MANEUVER）。
        this.entityData.set(DATA_MANEUVER, (byte) (maneuverFlags & 0xFF));

        if (this.health <= 0.0F) {
            this.crash();
            return;
        }

        // ---- 出生护盾计时（tick 最末尾递减）：整个 tick 期间（含管线之后到达
        //      的爆炸/碰撞回调 hurt()）grace 恒 ≥1，只读豁免零缝隙 —— 递减若放在
        //      tick 开头或管线内，归零当 tick 的后至回调会穿透护盾（参考模型
        //      j20_collision_sim.py T4 实测暴露）。精确保护 SPAWN_GRACE_TICKS 个
        //      tick，NBT 持久化防读档刷新。----
        if (this.spawnGraceTicks > 0) {
            this.spawnGraceTicks--;
        }
    }

    /**
     * 着陆驻机判定（服务端，每 tick；与 {@link F14Entity} 同构）。
     *
     * <p>无人机体贴地且连续 {@value #GROUND_REST_TICKS} tick 基本静止后锁定：
     * 速度清零、气动积分停止、离机速度衰减取消，并<b>广播一次最终位置</b>。
     * 否则离机后的无人物理会在落地后持续产生厘米级位移，客户端只按原版增量包
     * 跟随（有位移才发），预测结束窗口里的最后几帧可能被丢弃，表现为
     * <b>着陆完成后服务端坐标与客户端坐标对不上</b>。
     */
    private void tickGroundPark(boolean piloted) {
        if (piloted) {
            this.parked = false;
            this.groundRestTicks = 0;
            return;
        }
        if (this.parked) {
            return;
        }
        Vec3 v = this.getDeltaMovement();
        boolean settled = this.onGround()
                && Math.hypot(v.x, v.z) < GROUND_REST_SPEED
                && Math.abs(v.y) < 0.08D;
        if (!settled) {
            this.groundRestTicks = 0;
            return;
        }
        if (++this.groundRestTicks < GROUND_REST_TICKS) {
            return;
        }
        this.parked = true;
        this.setDeltaMovement(Vec3.ZERO);
        this.serverInput.reset();
        this.flight.setThrottle(0.0F);
        this.flight.resetControlTransients();
        AircraftDismount.clearSpeedFade(this);
        AircraftDismount.forceClientSync(this);
    }

    // ---------------------------------------------------------------- 碰撞事件管线

    /**
     * 统一碰撞事件管线（服务端，flight.step 之后每 tick 恰好一次）。
     *
     * <p>检测顺序按「致死优先」排列：致命撞击 → 硬着陆 → 空中撞墙扫掠 → 实体
     * 碰撞；任何一步触发坠毁立即返回，后续检测跳过。出生护盾（{@code
     * spawnGraceTicks}）在管线入口统一豁免——护盾内只跑物理，不结算任何碰撞，
     * 覆盖「生成在斜坡/半空首 tick 吃硬着陆/猛撞坠毁」与「刚出生即被集火」。
     *
     * <p>地面信号可信性：{@code FlightModel.step} 服务端同样执行 {@code move()}
     * （输入中转保证两端轨迹一致），因此服务端 {@code onGround()} 每 tick 刷新，
     * 与主包 {@code AbstractAircraftEntity}「不能信任 onGround」的情形不同。
     *
     * @return true = 本 tick 已坠毁（调用方须立即 return）
     */
    private boolean detectAndResolveCollisions(double preVy, double preH) {
        // ---- 出生护盾：豁免一切碰撞结算（只读检查）----
        if (this.spawnGraceTicks > 0) {
            this.lastVy = this.onGround() ? 0.0D : this.getDeltaMovement().y;
            return false;
        }

        // ---- ① 致命撞击（§4.9：地面 + 高速俯冲）----
        if (this.onGround() && preH >= 1.8D && preVy <= -1.6D) {
            this.crash();
            return true;
        }

        // ---- ② 硬着陆伤害（起落架未放 double）----
        if (this.onGround() && this.lastVy < -HARD_LAND_SPEED
                && this.getDeltaMovement().y >= -1.0E-4D) {
            float dmg = (float) ((-this.lastVy - HARD_LAND_SPEED) * HARD_LAND_DAMAGE);
            if (!this.isGearDown()) {
                dmg *= 2.0F;
            }
            if (dmg > 1.0F) {
                this.damage(dmg, this.damageSources().fall());
            }
            if (this.crashing || this.isRemoved()) {
                return true;   // 硬着陆伤害致死
            }
        }
        this.lastVy = this.onGround() ? 0.0D : this.getDeltaMovement().y;

        Vec3 vel = this.getDeltaMovement();
        double speed = vel.length();

        // ---- ③ 空中撞墙扫掠（补齐「高速撞山无损」漏洞）----
        // 从 bbox 中心沿速度矢量做一次方块 raycast：命中点在本 tick 可达范围内
        // 即判定撞击。onGround 时跳过（地面撞击由 ①② 处理，滑跑 raycast 会
        // 误命中脚下地面）。
        if (!this.onGround() && speed >= AIR_IMPACT_MIN_SPEED) {
            Vec3 from = this.getBoundingBox().getCenter();
            Vec3 to = from.add(vel.normalize().scale(speed + NOSE_REACH));
            BlockHitResult hit = this.level().clip(new ClipContext(from, to,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
            if (hit.getType() == HitResult.Type.BLOCK
                    && hit.getLocation().distanceTo(from) <= speed + NOSE_REACH) {
                this.resolveHardImpact(speed, hit.getLocation());
                if (this.crashing || this.isRemoved()) {
                    return true;
                }
            }
        }

        // ---- ④ 实体碰撞（同 tick 去重 + 多目标聚合）----
        if (!this.onGround() && speed >= ENTITY_IMPACT_MIN_SPEED
                && this.collisionScanTick != this.tickCount) {
            this.collisionScanTick = this.tickCount;
            this.resolveEntityCollisions(vel);
            if (this.crashing || this.isRemoved()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 空中撞墙结算：猛撞（≥{@link #FATAL_IMPACT_SPEED}）坠毁；轻碰按速度线性
     * 伤害。不主动改写速度——客户端权威物理下两端各自处理方块碰撞，服务端影子
     * 模拟的掉速没有同步意义（位置以客户端转发为准）。
     */
    private void resolveHardImpact(double speed, Vec3 at) {
        if (speed >= FATAL_IMPACT_SPEED) {
            this.crash();
            return;
        }
        float dmg = (float) ((speed - AIR_IMPACT_MIN_SPEED) * AIR_IMPACT_DAMAGE);
        if (dmg > 1.0F) {
            this.damage(dmg, this.damageSources().flyIntoWall());
        }
        if (this.level() instanceof ServerLevel sl) {
            sl.sendParticles(ParticleTypes.CRIT, at.x, at.y, at.z,
                    10, 0.5D, 0.5D, 0.5D, 0.2D);
            sl.playSound(null, at.x, at.y, at.z,
                    SoundEvents.ANVIL_LAND, SoundSource.NEUTRAL, 1.2F, 0.55F);
        }
        this.status("机体擦撞 · 结构受损");
    }

    /**
     * 实体碰撞结算：扫掠盒内所有可碰撞实体（排除本机乘员/导弹），按相对速度
     * 各自结算伤害；与硬目标（其他载具）相对速度过猛则本机坠毁（对方由其自身
     * tick 的扫描对称处理）。多目标同 tick 聚合：本机只吃最强单次伤害，不叠加
     * 成秒杀；被撞目标各吃各的（回调健壮性由各实体自身的 hurt/grace 守卫保证）。
     */
    private void resolveEntityCollisions(Vec3 vel) {
        AABB swept = this.getBoundingBox().expandTowards(vel).inflate(0.5D);
        float worstDmg = 0.0F;
        boolean anyHit = false;
        for (Entity e : this.level().getEntities(this, swept, this::isSolidObstacle)) {
            Vec3 relVel = vel.subtract(e.getDeltaMovement());
            double rel = relVel.length();
            boolean hardTarget = e.canBeCollidedWith() && !(e instanceof LivingEntity);
            if (hardTarget && rel >= FATAL_ENTITY_IMPACT_SPEED) {
                this.crash();
                return;
            }
            float dmg = (float) Math.max(0.0D, rel - ENTITY_IMPACT_MIN_SPEED)
                    * ENTITY_IMPACT_DAMAGE;
            if (dmg > 1.0F) {
                anyHit = true;
                // 被撞方受伤：归源为撞击（kill 统计/击退由原版处理）；对方是
                // 载具时其自身的 grace/crashing/dedup 守卫保证回调安全。
                e.hurt(this.damageSources().flyIntoWall(), dmg);
                if (dmg > worstDmg) {
                    worstDmg = dmg;
                }
            }
        }
        if (anyHit) {
            // 本机伤害取最强单次（碰撞是相互的，但不因一次撞进生物群而叠加暴毙）
            this.damage(worstDmg, this.damageSources().flyIntoWall());
        }
    }

    /** 实体碰撞目标过滤：可碰撞、存活、非本机乘员（驾驶员在舱内会被扫到）、
     *  非导弹（引信自管，撞击由其自身爆炸逻辑处理）。 */
    private boolean isSolidObstacle(Entity e) {
        if (!e.isAlive() || e.isPassengerOfSameVehicle(this)) {
            return false;
        }
        if (e instanceof AircraftMissileEntity) {
            return false;
        }
        return e.isPickable() || e instanceof LivingEntity;
    }

    private void writeFlags() {
        int f = 0;
        if (this.gearDown) {
            f |= FLAG_GEAR_DOWN;
        }
        if (this.serverInput.has(FlightInput.ACT_AFTERBURNER) && this.flight.throttle() > 0.05F) {
            f |= FLAG_AFTERBURNER;
        }
        this.entityData.set(DATA_FLAGS, (byte) f);
    }

    private void syncOrientation() {
        this.entityData.set(DATA_ATTITUDE, AircraftAttitudeCodec.encode(this.orient));
    }

    /** 从同步槽解回姿态（旁观者 / 离机冻结结束时用）。 */
    private void readSyncedAttitude() {
        AircraftAttitudeCodec.decode(this.entityData.get(DATA_ATTITUDE), this.orient);
    }

    /** 由姿态四元数反推原版 yaw（供命名牌 / 乘客朝向 / 摄像机）。 */
    private float computeNoseYaw(Quaternionf q) {
        Vector3f n = q.transform(new Vector3f(0, 0, -1));
        return (float) Math.toDegrees(Math.atan2(-n.x, n.z));
    }

    /** 由姿态四元数反推原版 pitch。 */
    private float computeNosePitch(Quaternionf q) {
        Vector3f n = q.transform(new Vector3f(0, 0, -1));
        return (float) Math.toDegrees(Math.asin(Mth.clamp(n.y, -1.0F, 1.0F)));
    }

    // ---------------------------------------------------------------- 武器

    /** 发射方向：驾驶员视线（含俯仰），无输入时沿机头。 */
    private Vec3 aimDirection(Player pilot) {
        Vec3 view = pilot.getViewVector(1.0F);
        return view.lengthSqr() > 1.0E-8D ? view.normalize() : this.noseDirection();
    }

    private Vec3 noseDirection() {
        Vector3f n = this.orient.transform(new Vector3f(0, 0, -1));
        return new Vec3(n.x, n.y, n.z);
    }

    /** 格斗弹（AIM-9）：宽锥近距锁定，高转率。
     *
     * <p><b>无锁定也允许发射</b>：视线锥内没有目标时按视线方向直射
     * （{@code AircraftMissileEntity} 的 {@code target == null} 即无制导弹道，
     * 撞方块/实体引爆）；有目标时才写入制导与锁定 HUD。 */
    // ---------------------------------------------------------------- 内埋武器舱

    /** 主舱舱门当前是否处于开启状态（渲染器读取）。 */
    public boolean isMainBayOpen() {
        return (this.entityData.get(DATA_BAY) & BAY_MAIN_OPEN) != 0;
    }

    /** 侧舱舱门当前是否处于开启状态（渲染器读取）。 */
    public boolean isSideBayOpen() {
        return (this.entityData.get(DATA_BAY) & BAY_SIDE_OPEN) != 0;
    }

    /** 指定舱门是否已完全打开（可出弹）。 */
    private boolean bayReady(int flag) {
        int open = flag == BAY_MAIN_OPEN ? this.mainBayOpenTicks : this.sideBayOpenTicks;
        return (this.entityData.get(DATA_BAY) & flag) != 0 && open >= BAY_OPEN_TICKS;
    }

    /** 申请打开舱门并刷新暴露时间窗（发射指令与挂起发射都会调用）。 */
    private void holdBay(int flag) {
        if (flag == BAY_MAIN_OPEN) {
            this.mainBayHoldTicks = BAY_HOLD_TICKS;
        } else {
            this.sideBayHoldTicks = BAY_HOLD_TICKS;
        }
        this.pushBayState();
    }

    private void pushBayState() {
        int bits = 0;
        if (this.mainBayHoldTicks > 0) {
            bits |= BAY_MAIN_OPEN;
        }
        if (this.sideBayHoldTicks > 0) {
            bits |= BAY_SIDE_OPEN;
        }
        this.entityData.set(DATA_BAY, (byte) bits);
    }

    /**
     * 格斗弹发射入口：侧舱舱门未到位时<b>挂起</b>，舱门到位后由 {@link #tickBay()} 兑现。
     *
     * <p>冷却中 / 弹尽时直接交给 {@link #launchSram}（提示文案与判定都在那里）。
     */
    private void fireSram(Player shooter) {
        if (this.sramCooldown > 0 || this.sramLeft <= 0) {
            this.launchSram(shooter);
            return;
        }
        if (!this.bayReady(BAY_SIDE_OPEN)) {
            this.pendingBayFire = 1;
            this.holdBay(BAY_SIDE_OPEN);
            this.status("侧武器舱开启中");
            return;
        }
        this.holdBay(BAY_SIDE_OPEN);
        this.launchSram(shooter);
    }

    /** 中距弹发射入口：主舱舱门未到位时挂起（语义同 {@link #fireSram}）。 */
    private void fireAam(Player shooter) {
        if (this.aamCooldown > 0 || this.aamLeft <= 0) {
            this.launchAam(shooter);
            return;
        }
        if (!this.bayReady(BAY_MAIN_OPEN)) {
            this.pendingBayFire = 2;
            this.holdBay(BAY_MAIN_OPEN);
            this.status("主武器舱开启中");
            return;
        }
        this.holdBay(BAY_MAIN_OPEN);
        this.launchAam(shooter);
    }

    /**
     * 服务端每 tick：推进舱门开合计时，并在舱门到位后兑现挂起的发射。
     *
     * <p>同一时刻只保留一个挂起发射（后到的覆盖先到的）—— 两个舱门各自独立计时，
     * 而挂起位只有一个；实战中连按两个发射键的窗口远小于舱门开启时间。
     */
    private void tickBay() {
        boolean changed = false;
        if (this.mainBayHoldTicks > 0) {
            this.mainBayOpenTicks++;
            if (--this.mainBayHoldTicks == 0) {
                this.mainBayOpenTicks = 0;
                changed = true;
            }
        }
        if (this.sideBayHoldTicks > 0) {
            this.sideBayOpenTicks++;
            if (--this.sideBayHoldTicks == 0) {
                this.sideBayOpenTicks = 0;
                changed = true;
            }
        }
        if (changed) {
            this.pushBayState();
        }
        if (this.pendingBayFire == 0) {
            return;
        }
        int flag = this.pendingBayFire == 1 ? BAY_SIDE_OPEN : BAY_MAIN_OPEN;
        if (!this.bayReady(flag)) {
            // 舱门被提前关闭（理论上不会发生）：重新申请，保证挂起发射一定能兑现
            this.holdBay(flag);
            return;
        }
        int kind = this.pendingBayFire;
        this.pendingBayFire = 0;
        Player pilot = this.getControllingPassenger() instanceof Player p ? p : null;
        if (pilot == null) {
            return;
        }
        if (kind == 1) {
            this.launchSram(pilot);
        } else {
            this.launchAam(pilot);
        }
    }

    private void launchSram(Player shooter) {
        if (this.sramCooldown > 0) {
            return;
        }
        if (this.sramLeft <= 0) {
            this.status(sramModelName(this.sramModel()) + " 耗尽 · 蹲下右键机体装填");
            return;
        }
        Entity target = this.lockedOrAcquired(SRAM_CONE, SRAM_RANGE, shooter);
        // 槽里装的是哪种导弹，就从那个槽的挂点打出哪种 —— 型号与挂点都取自同一格。
        int slot = this.ammoBay.firstLoadedSlot(AmmoBayHost.Group.SRAM);
        AmmoKind kind = slot >= 0 ? this.ammoBay.kindAt(slot) : null;
        if (kind == null) {
            this.refreshAmmoCounts();
            this.status("格斗弹弹药舱为空");
            return;
        }
        int model = AircraftMissileEntity.modelOf(kind);
        String name = sramModelName(model);
        float[] st = F22Stations.SLOT_STATIONS[this.ammoBay.missileIndexOf(slot)];
        if (!this.ammoBay.consumeSlot(slot)) {
            this.refreshAmmoCounts();
            this.status(name + " 弹药舱为空");
            return;
        }
        this.sramCooldown = SRAM_COOLDOWN;
        Vec3 dir = this.aimDirection(shooter);
        // 发射点 = 画面上的同一个挂点（{@link F22Stations#SLOT_STATIONS} 唯一真源）。
        Vec3 origin = this.modelToWorld(st[0], st[1], st[2]);
        // 弹种性能：格斗弹飞行包线（换型号不换包线，避免「换皮即换平衡」）。
        // 极速 3.60 必须高于载机 maxSpeed(3.40)：出膛初速=载机速率，之后由
        // 弹体推力逐渐加速——极速若低于载机速度，全速发射时导弹反而「减速」
        // （旧值 1.90 的问题）。保持与旧版相同的 +0.2 余量（3.00/3.20 → 3.40/3.60）。
        // 寿命 400 tick = 20 s（旧 80 tick 仅 4 秒，「几秒后导弹消失」的直接原因）。
        this.spawnMissile(origin, dir, target, 3.60D, 9.0F, 400, model, 0.25F);
        this.stealth.onWeaponFire();
        if (target != null) {
            this.markLock(target);
            this.status(name + " ▶ " + target.getName().getString());
        } else {
            this.status(name + " 直射 · 无锁定");
        }
    }

    /** 中距弹（AIM-120 / PL-11 / PL-12 / PL-15）：窄锥远程锁定。 */
    private void launchAam(Player shooter) {
        if (this.aamCooldown > 0) {
            return;
        }
        if (this.aamLeft <= 0) {
            this.status(aamModelName(this.aamModel()) + " 耗尽 · 蹲下右键机体装填");
            return;
        }
        Entity target = this.lockedOrAcquired(AAM_CONE, AAM_RANGE, shooter);
        // 槽里装的是哪种导弹，就从那个槽的挂点打出哪种 —— 型号与挂点都取自同一格。
        int slot = this.ammoBay.firstLoadedSlot(AmmoBayHost.Group.MRAAM);
        AmmoKind kind = slot >= 0 ? this.ammoBay.kindAt(slot) : null;
        if (kind == null) {
            this.refreshAmmoCounts();
            this.status("中距弹弹药舱为空");
            return;
        }
        int model = AircraftMissileEntity.modelOf(kind);
        String name = aamModelName(model);
        float[] st = F22Stations.SLOT_STATIONS[this.ammoBay.missileIndexOf(slot)];
        if (!this.ammoBay.consumeSlot(slot)) {
            this.refreshAmmoCounts();
            this.status(name + " 弹药舱为空");
            return;
        }
        this.aamCooldown = AAM_COOLDOWN;
        Vec3 dir = this.aimDirection(shooter);
        Vec3 origin = this.modelToWorld(st[0], st[1], st[2]);
        // 弹种性能：中距弹飞行包线。
        // 换型号不改变飞行包线，避免「换皮即换平衡」。
        // 极速 3.80（> 载机 maxSpeed 3.40，确保全速发射时仍是加速段；
        // 旧版 3.40 对应载机 3.00，余量同为 +0.4）
        // 寿命 400 tick = 20 s（旧 200 tick = 10 s）
        this.spawnMissile(origin, dir, target, 3.80D, 5.5F, 400, model, 0.05F);
        this.stealth.onWeaponFire();
        if (target != null) {
            this.markLock(target);
            this.status(name + " ▶ " + target.getName().getString());
        } else {
            this.status(name + " 直射 · 无锁定");
        }
    }

    private void spawnMissile(Vec3 origin, Vec3 dir, Entity target,
                              double maxSpeed, float turnRate, int maxLife, int model,
                              float decoyChance) {
        Vec3 start = origin.add(dir.scale(0.8D));
        AircraftMissileEntity missile = new AircraftMissileEntity(
                this.level(), this, start, dir, this.getDeltaMovement(), target,
                maxSpeed, turnRate, maxLife, model);
        // 红外/雷达导引头对热诱弹的敏感度：格斗弹高、中距弹低。
        // 仅服务端使用（改锁判定），不参与同步。
        missile.setDecoyChance(decoyChance);
        this.level().addFreshEntity(missile);
        if (this.level() instanceof ServerLevel sl) {
            sl.sendParticles(ParticleTypes.CLOUD, start.x, start.y, start.z,
                    4, 0.2D, 0.2D, 0.2D, 0.02D);
            // 发射声不在这里：统一由 AircraftMissileEntity 的构造播放（见该类注释）
        }
    }

    // ---------------------------------------------------------------- 人机 PVP 战斗端口

    /**
     * 人机（BotCombat）专用：目标显式注入，发射方向 = 机头。
     *
     * <p>⚠️ 不走 {@code pendingBayFire} 挂起路径：{@code tickBay} 兑现挂起发射时
     * 要求 {@code Player} 驾驶员，无人机会被<b>静默丢弃</b>。这里改为：舱门未到位
     * 就 {@code holdBay} 申请开舱并返回 false，BotCombat 下一 tick 重试 ——
     * 行为与玩家路径（舱门开启中 → 到位后兑现）等价，但不依赖玩家存在。
     */
    @Override
    public boolean botFireAam(Entity target, boolean dogfight) {
        if (this.level().isClientSide || !CombatTargets.isValid(target, this, null)) {
            return false;
        }
        int flag = dogfight ? BAY_SIDE_OPEN : BAY_MAIN_OPEN;
        this.holdBay(flag);
        if (!this.bayReady(flag)) {
            return false;
        }
        if (dogfight) {
            if (this.sramCooldown > 0 || this.sramLeft <= 0) {
                return false;
            }
            return this.botLaunchMissile(AmmoBayHost.Group.SRAM, target, SRAM_COOLDOWN,
                    3.60D, 9.0F, 400, 0.25F);
        }
        if (this.aamCooldown > 0 || this.aamLeft <= 0) {
            return false;
        }
        return this.botLaunchMissile(AmmoBayHost.Group.MRAAM, target, AAM_COOLDOWN,
                3.80D, 5.5F, 400, 0.05F);
    }

    /** bot 发射的公共管线：取槽 → 扣弹 → 机头方向出膛。 */
    private boolean botLaunchMissile(AmmoBayHost.Group group, Entity target, int cooldown,
                                      double maxSpeed, float turnRate, int maxLife,
                                      float decoyChance) {
        int slot = this.ammoBay.firstLoadedSlot(group);
        AmmoKind kind = slot >= 0 ? this.ammoBay.kindAt(slot) : null;
        if (kind == null || !this.ammoBay.consumeSlot(slot)) {
            this.refreshAmmoCounts();
            return false;
        }
        if (group == AmmoBayHost.Group.SRAM) {
            this.sramCooldown = cooldown;
        } else {
            this.aamCooldown = cooldown;
        }
        float[] st = F22Stations.SLOT_STATIONS[this.ammoBay.missileIndexOf(slot)];
        this.spawnMissile(this.modelToWorld(st[0], st[1], st[2]), this.noseDirection(),
                target, maxSpeed, turnRate, maxLife, AircraftMissileEntity.modelOf(kind),
                decoyChance);
        this.stealth.onWeaponFire();
        return true;
    }

    @Override
    public void botReleaseFlare() {
        this.releaseFlare();
    }

    /** 人机装填：格斗槽 AIM-9、中距槽 AIM-120（F-22 的美系弹配置）。 */
    @Override
    public void botRearm() {
        if (this.level().isClientSide) {
            return;
        }
        for (int i = 0; i < AircraftAmmoBay.SIZE; i++) {
            AmmoBayHost.Group g = this.ammoBay.groupAt(i);
            if (g == AmmoBayHost.Group.SRAM) {
                this.ammoBay.setItem(i, new ItemStack(IcbmRegistry.AIM9_ITEM));
            } else if (g == AmmoBayHost.Group.MRAAM) {
                this.ammoBay.setItem(i, new ItemStack(IcbmRegistry.AIM120_ITEM));
            }
        }
        this.ammoBay.setChanged();
        this.refreshAmmoCounts();
    }

    @Override
    public boolean botHasAmmo() {
        return this.sramLeft > 0 || this.aamLeft > 0;
    }

    // ---------------------------------------------------------------- 热诱弹

    /**
     * <b>开启一轮热诱弹投放波</b>：{@value #FLARE_BURST_TICKS} tick 内每
     * {@value #FLARE_BURST_INTERVAL} tick 投一轮（左右各 2 枚），共 {@value #FLARE_COUNT} 轮；
     * 投放中 / 冷却中 / 没弹时按键被忽略（与主包 F16bEntity 同节奏）。
     */
    private void releaseFlare() {
        if (this.flareBurstRemaining > 0
                || this.tickCount < this.flareBurstCooldownTick
                || this.flareCount() <= 0) {
            return;
        }
        this.flareBurstRemaining = FLARE_COUNT;
        this.flareBurstTimer = 0;
    }

    /** 服务端每 tick：推进波次 + 弹尽自动补满。 */
    private void tickFlares() {
        // 驾驶员离开即中止本波（无人载具不该继续抛诱饵）
        if (this.getControllingPassenger() == null) {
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
     * 投出一轮热诱弹（左右各 2 枚，共 4 枚），向机后外侧抛出。
     *
     * <p>初速 = 载具速度 × 0.75 + 抛向 × (载具速 × 0.3 + 0.7)，带三角散布；
     * 生成点 = 机体位置 + 本 tick 速度 + 0.5 格高（对齐主包/SW 的 shootDecoy）。
     */
    private void deployFlarePair() {
        int count = this.flareCount();
        if (count <= 0) {
            this.flareBurstRemaining = 0;
            return;
        }
        Vec3 planeVel = this.getDeltaMovement();
        double speed = planeVel.length() * 0.3D + 0.7D;
        Vec3 base = new Vec3(this.getX() + planeVel.x,
                this.getY() + 0.5D + planeVel.y, this.getZ() + planeVel.z);
        // 每轮左右各投 2 枚（共 4 枚）：第二枚抛向更外侧、更向下，形成一小簇
        // 而不是单点，诱骗效果更接近真实干扰弹投放。
        this.releaseOneFlare(base, new Vector3f(1.00F, -0.20F, 0.60F), speed);
        this.releaseOneFlare(base, new Vector3f(-1.00F, -0.20F, 0.60F), speed);
        this.releaseOneFlare(base, new Vector3f(1.20F, -0.55F, 0.95F), speed);
        this.releaseOneFlare(base, new Vector3f(-1.20F, -0.55F, 0.95F), speed);

        // 连续投放时每轮一声轻爆破（音量压低，避免十几声烟花轰鸣）
        this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                SoundEvents.FIREWORK_ROCKET_LAUNCH, SoundSource.NEUTRAL,
                0.55F, 0.9F + this.random.nextFloat() * 0.25F);

        count--;
        this.entityData.set(DATA_FLARE_COUNT, (byte) Math.max(0, count));
        if (count <= 0) {
            this.flareReloadAtTick = this.tickCount + FLARE_RELOAD_TICKS;
        }
    }

    private void releaseOneFlare(Vec3 base, Vector3f localDir ,double speed) {
        Vector3f world = this.orient.transform(new Vector3f(localDir));
        FlareDecoyEntity flare = new FlareDecoyEntity(this.level());
        flare.setPos(base.x, base.y, base.z);
        flare.launchFrom(this, new Vec3(world.x, world.y, world.z), speed, 8.0D);
        this.level().addFreshEntity(flare);
    }

    /** 视线锥内选目标：评分 = 距离 × (1 + 偏角/90°)。 */    private Entity acquireTarget(double coneDeg, double range, Player shooter) {
        Vec3 from = this.getBoundingBox().getCenter();
        Vec3 dir = this.aimDirection(shooter);
        Entity best = null;
        double bestScore = Double.MAX_VALUE;
        for (Entity e : this.level().getEntities(this,
                new AABB(from, from).inflate(range), e2 -> this.isValidTarget(e2 ,shooter))) {
            Vec3 to = e.getBoundingBox().getCenter().subtract(from);
            double d = to.length();
            if (d > range || d < 1.0E-3D) {
                continue;
            }
            double ang = Math.toDegrees(Math.acos(Mth.clamp(to.scale(1.0D / d).dot(dir), -1.0D, 1.0D)));
            if (ang > coneDeg) {
                continue;
            }
            double score = d * (1.0D + ang / 90.0D);
            if (score < bestScore) {
                bestScore = score;
                best = e;
            }
        }
        return best;
    }

    private boolean isValidTarget(Entity e, Player shooter) {
        // 唯一真源：机型血缘不同（三型喷气机都不是 AbstractAircraftEntity 子类），
        // 手抄一份就必然漏一份 —— 2026-12-11「锁上人机却打不到」的根因。
        return CombatTargets.isValid(e, this, shooter);
    }

    private void markLock(Entity target) {
        this.entityData.set(DATA_LOCK, target.getId());
        this.lockHoldTicks = 100;
    }

    // ---------------------------------------------------------------- 座舱锁定（[Z] 键）

    /**
     * 服务端：采纳客户端座舱锁定结果。
     *
     * <p>客户端只提交「我锁上了谁」，合法性由服务端复核（存活 / 距离 / 视线锥 /
     * 遮挡 / 不是自己人），因此伪造报文最多只是「锁了一个合法目标」，不会越权。
     */
    @Override
    public void applySeekLock(int targetId) {
        if (this.level().isClientSide) {
            return;
        }
        if (targetId == J20SeekPayload.NO_TARGET || targetId < 0) {
            this.seekTargetId = -1;
            this.seekHoldTicks = 0;
            return;
        }
        Player pilot = this.getControllingPassenger() instanceof Player p ? p : null;
        Entity target = this.level().getEntity(targetId);
        if (pilot == null || !this.lockCandidateValid(target, pilot)) {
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

    /**
     * 锁定目标是否仍然合法（用于发射时复核与 HUD 显示）。
     *
     * <p>⛔ 不校验机头视线锥：客户端锁定用<b>相机</b>方向（可自由环视、相机带
     * 姿态补偿），机头锥复核会把「HUD 已锁定」的目标在开火瞬间拒掉
     * （2026-11-15「锁定后导弹不打锁定目标」根因，与 F-14 同一条修复）。
     * 合法性只保留：目标合法 / 距离 ≤ {@link #SEEK_RANGE} / 视线无遮挡。
     * 弹种锥与射程只用于无锁时的自动截获。
     */
    private boolean lockCandidateValid(@Nullable Entity target, Player pilot) {
        if (target == null || !target.isAlive() || target == this || target == pilot
                || target.getVehicle() == this) {
            return false;
        }
        if (!this.isValidTarget(target, pilot)) {
            return false;
        }
        Vec3 from = this.getBoundingBox().getCenter();
        Vec3 to = target.getBoundingBox().getCenter();
        double d = from.distanceTo(to);
        if (d > SEEK_RANGE || d < 1.0E-3D) {
            return false;
        }
        // 遮挡：爆心到目标之间不能有实体方块（山体后面的目标锁不上）
        return this.level().clip(new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this))
                .getType() == HitResult.Type.MISS;
    }

    /** 发射时优先用座舱锁定目标；弹种锥/射程只管无锁时的自动截获。 */
    @Nullable
    private Entity lockedOrAcquired(double cone, double range, Player shooter) {
        Entity locked = this.level().getEntity(this.seekTargetId);
        if (this.seekHoldTicks > 0 && this.lockCandidateValid(locked, shooter)) {
            return locked;
        }
        return this.acquireTarget(cone, range, shooter);
    }

    private Vec3 modelToWorld(double mx, double my, double mz) {
        Vector3f v = this.orient.transform(new Vector3f((float) mx, (float) my, (float) mz));
        double ox = 0.0D;
        double oy = 0.0D;
        double oz = 0.0D;
        // 有人驾驶时服务端位置 = 客户端最近一次上报值（滞后 1 tick ≈ 3 格）：
        // 发射点必须外推一步，否则高速发射的导弹出膛点在机身后方，近炸引信
        // 可能反过来伤到载机。与 F14Entity.modelToWorld 同一处理。
        if (!this.level().isClientSide && this.getControllingPassenger() != null) {
            Vec3 vel = this.getDeltaMovement();
            ox = vel.x;
            oy = vel.y;
            oz = vel.z;
        }
        return new Vec3(this.getX() + v.x + ox, this.getY() + v.y + oy, this.getZ() + v.z + oz);
    }

    /**
     * 地面维修（旧挂载界面的补给按钮 → {@code J20LoadoutRefillPayload}）。
     *
     * <p>弹药已改为从机载弹药舱手动装填：这里不再凭空补弹，只修复机体。
     */
    public boolean refillAmmo() {
        if (this.level().isClientSide || !this.onGround() || this.health >= MAX_HEALTH) {
            return false;
        }
        this.health = MAX_HEALTH;
        this.entityData.set(DATA_HEALTH, this.health);
        this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                SoundEvents.IRON_TRAPDOOR_CLOSE, SoundSource.NEUTRAL, 1.6F, 0.6F);
        this.status("机体维修完成 · 弹药需从机载弹药舱手动装填");
        return true;
    }

    // ---------------------------------------------------------------- 机构

    /** 起落架收放（服务端）。 */
    private void toggleGear() {
        this.gearDown = !this.gearDown;
        this.status(this.gearDown ? "起落架放下" : "起落架收起");
        this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                this.gearDown ? SoundEvents.PISTON_EXTEND : SoundEvents.PISTON_CONTRACT,
                SoundSource.NEUTRAL, 1.4F, 0.9F);
    }

    public void status(String msg) {
        Player p = this.getControllingPassenger() instanceof Player pl ? pl : null;
        if (p != null) {
            p.displayClientMessage(Component.literal(msg), true);
        }
    }

    // ---------------------------------------------------------------- 损伤

    /**
     * 载具伤害统一入口（内部：硬着陆/撞墙/撞实体/原版 hurt 均汇入此处）。
     *
     * <p>守卫链：客户端 / 已移除 / 坠毁流程中 / 出生护盾 —— 四类一律忽略。
     * health 由实体自维护（非 LivingEntity），坠毁判定集中在此处。
     */
    public void damage(float amount, DamageSource source) {
        if (this.level().isClientSide || this.isRemoved() || this.crashing
                || amount <= 0.0F || this.spawnGraceTicks > 0) {
            return;
        }
        this.health = Math.max(0.0F, this.health - amount);
        this.entityData.set(DATA_HEALTH, this.health);
        this.hurtTime = 10;
        // 命中破环：被弹片/导弹打中时隐身失效一段时间（现实里蒙皮破损/等离子鞘扰动）
        this.stealth.onHurt();
        if (this.health <= 0.0F) {
            this.crash();
        }
    }

    /**
     * 原版伤害入口（爆炸/箭/玩家攻击等外部伤害源）。
     *
     * <p>过滤链：坠毁中 / 出生护盾 / 导弹直击（其爆炸统一结算，避免引信伤害与
     * 爆炸伤害双扣）/ 己方驾驶员误伤。之后做<b>同 tick 同源去重</b>：同一爆炸
     * 实体的多重接触回调只结算一次（不同来源的齐射仍各自结算——多弹同时命中
     * 是合法战术，不该被一刀切的无敌帧吞掉），最后汇入 {@link #damage}。
     */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (this.isRemoved() || this.level().isClientSide || this.crashing) {
            return false;
        }
        // 创造模式玩家的直接攻击：一击摧毁（绕过出生护盾与同 tick 去重）
        if (AbstractAircraftEntity.isCreativeDirectAttack(source)) {
            this.health = 0.0F;
            this.entityData.set(DATA_HEALTH, 0.0F);
            this.crash();
            return true;
        }
        if (this.spawnGraceTicks > 0) {
            return false;
        }
        // 只豁免「自家导弹」的爆炸（载机不会被自己打的弹片伤到）；
        // ⛔ 不能写成 `instanceof AircraftMissileEntity` 一刀切：爆炸伤害的
        //    directEntity 就是导弹本身，一刀切会让 J-20 对所有导弹爆炸免疫
        //    （2026-11-28 用户反馈「RAM 打不动 J-20」的根因）。
        if (source.getDirectEntity() instanceof AircraftMissileEntity missile
                && missile.ownerEntity() == this) {
            return false;
        }
        if (source.getEntity() instanceof Player shooter
                && shooter.isPassengerOfSameVehicle(this)) {
            return false;   // 己方驾驶员不误伤
        }
        Entity direct = source.getDirectEntity();
        if (this.tickCount == this.lastHurtTick && direct == this.lastHurtDirect) {
            return false;   // 同 tick 同源去重
        }
        this.lastHurtTick = this.tickCount;
        this.lastHurtDirect = direct;
        this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                SoundEvents.ANVIL_HIT, SoundSource.NEUTRAL, 1.0F, 1.4F);
        this.damage(amount, source);
        return true;
    }

    /**
     * 坠毁：弹射乘员 → 进入 15 秒残骸燃烧（{@link WreckFx}）→ 最终爆炸粒子并移除。
     *
     * <p>回调健壮性：{@code isRemoved()}（已移除）、{@code crashing}
     * （坠毁流程重入）守卫；乘员先弹离再进入残骸，避免玩家被困在燃烧的机体里。
     * 不再立即 {@code explode + discard}：模型要保留下来燃烧，最后的爆炸由
     * {@link WreckFx} 在第 300 tick 统一结算。
     */
    private void crash() {
        if (this.level().isClientSide || this.isRemoved() || this.crashing) {
            return;
        }
        this.crashing = true;
        for (Entity p : List.copyOf(this.getPassengers())) {
            p.stopRiding();
            double side = (this.random.nextDouble() - 0.5D) * 0.6D;
            p.setDeltaMovement(
                    this.getDeltaMovement().x * 0.25D + side,
                    0.45D,
                    this.getDeltaMovement().z * 0.25D - side);
            p.hurtMarked = true;   // 速度变更广播到客户端（弹射动作可见）
            if (p instanceof Player pl) {
                pl.displayClientMessage(Component.literal("机体损毁 · 强制弹射"), true);
            }
        }
        WreckFx.begin(this);
    }

    // ---------------------------------------------------------------- 同步数据

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_ATTITUDE,
                AircraftAttitudeCodec.encode(0.0F, 1.0F, 0.0F, 0.0F));
        this.entityData.define(DATA_THROTTLE, (byte) 0);
        this.entityData.define(DATA_IN_PITCH, (byte) 0);
        this.entityData.define(DATA_IN_TURN, (byte) 0);
        this.entityData.define(DATA_IN_YAW, (byte) 0);
        this.entityData.define(DATA_ACTIONS, 0);
        this.entityData.define(DATA_MANEUVER, (byte) 0);
        this.entityData.define(DATA_STEALTH, false);
        this.entityData.define(DATA_RCS, 0.5F);
        this.entityData.define(DATA_STEALTH_ENERGY, StealthState.ENERGY_MAX);
        this.entityData.define(DATA_STEALTH_COOLDOWN, 0);
        this.entityData.define(DATA_RADAR_BAND, RadarBand.CENTIMETER.id());
        this.entityData.define(DATA_FLAGS, (byte) FLAG_GEAR_DOWN);
        this.entityData.define(DATA_HEALTH, MAX_HEALTH);
        this.entityData.define(DATA_LOCK, -1);
        this.entityData.define(DATA_AAM, 0);
        this.entityData.define(DATA_SRAM, 0);
        this.entityData.define(DATA_SRAM_MODEL, SRAM_MODEL_AIM9);
        this.entityData.define(DATA_AAM_MODEL, AAM_MODEL_AIM120);
        this.entityData.define(DATA_FLARE_COUNT, (byte) FLARE_COUNT);
        this.entityData.define(DATA_BAY, (byte) 0);
        this.entityData.define(DATA_SLOT_KINDS, 0L);
        this.entityData.define(DATA_SLOT_KINDS_HI, 0L);
        VehicleResources.define(this.entityData, this);
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        chinese.steel.com.entity.ai.BotPilot.load(this, tag);
        this.stealth.load(tag);
        this.radarBand = RadarBand.byId(tag.getByte("RadarBand"));
        this.entityData.set(DATA_RADAR_BAND, this.radarBand.id());
        this.health = tag.contains("Health") ? tag.getFloat("Health") : MAX_HEALTH;
        this.gearDown = !tag.contains("GearDown") || tag.getBoolean("GearDown");
        // 出生护盾持久化：读档不能刷新无敌。旧档（无 key，已服役载具）归零。
        this.spawnGraceTicks = tag.contains("SpawnGrace") ? tag.getInt("SpawnGrace") : 0;
        // 旧存档可能写过 0（老 PL 占位值）：型号一律由弹药舱内容重算。
        if (tag.contains("AmmoBay", Tag.TAG_COMPOUND)) {
            this.ammoBay.load(tag.getCompound("AmmoBay"));
        } else {
            // 旧档迁移：把整数弹药余量转成弹药舱物品（老存档不丢弹，新档走空舱）
            this.ammoBay.load(new CompoundTag());
            this.migrateLegacyAmmo(tag);
        }
        this.syncModelFromBay();
        this.refreshAmmoCounts();
        VehicleResources.load(this, tag);
        if (tag.contains("Qw")) {
            this.orient.set(tag.getFloat("Qx"), tag.getFloat("Qy"),
                    tag.getFloat("Qz"), tag.getFloat("Qw")).normalize();
            this.alignOrientationHistory();
        }
        this.entityData.set(DATA_HEALTH, this.health);
    }

    /**
     * 旧档迁移：把 {@code Sram/Aam} 整数余量转成弹药舱物品。
     *
     * <p>只在存档没有 {@code AmmoBay} 键时调用；旧档只有整数余量、没有弹种信息，
     * 统一迁移为 AIM-9 / AIM-120 物品。
     */
    private void migrateLegacyAmmo(CompoundTag tag) {
        addLegacyItems(tag.contains("Sram") ? tag.getInt("Sram") : 0, IcbmRegistry.AIM9_ITEM);
        addLegacyItems(tag.contains("Aam") ? tag.getInt("Aam") : 0, IcbmRegistry.AIM120_ITEM);
    }

    private void addLegacyItems(int count, Item item) {
        for (int i = 0; i < count; i++) {
            if (!this.ammoBay.insert(new ItemStack(item))) {
                return;
            }
        }
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        chinese.steel.com.entity.ai.BotPilot.save(this, tag);
        this.stealth.save(tag);
        tag.putByte("RadarBand", this.radarBand.id());
        tag.putFloat("Health", this.health);
        tag.putBoolean("GearDown", this.gearDown);
        CompoundTag bayTag = new CompoundTag();
        this.ammoBay.save(bayTag);
        tag.put("AmmoBay", bayTag);
        // 旧键保留：只作为余量快照/诊断，读档以 AmmoBay 为准
        tag.putInt("Aam", this.aamLeft);
        tag.putInt("Sram", this.sramLeft);
        tag.putInt("SpawnGrace", this.spawnGraceTicks);
        tag.putInt("SramModel", this.sramModel());
        tag.putInt("AamModel", this.aamModel());
        VehicleResources.save(this, tag);
        tag.putFloat("Qx", this.orient.x);
        tag.putFloat("Qy", this.orient.y);
        tag.putFloat("Qz", this.orient.z);
        tag.putFloat("Qw", this.orient.w);
    }

    // ---------------------------------------------------------------- 乘客 / 交互

    @Override
    public LivingEntity getControllingPassenger() {
        return this.getFirstPassenger() instanceof LivingEntity living ? living : null;
    }

    @Override
    protected boolean canAddPassenger(Entity passenger) {
        return !this.isServiceLocked() && this.getPassengers().isEmpty();
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        // 手持燃油罐 / 电池：优先直接加注，不触发上机/弹药舱
        if (VehicleResources.tryHandRefuel(this, player, hand)) {
            return InteractionResult.sidedSuccess(this.level().isClientSide);
        }
        if (!this.level().isClientSide) {
            if (this.isServiceLocked()) {
                player.displayClientMessage(Component.translatable(
                        "entity.chinas-heavy-duty-steel-vehicles.service_lock"), true);
                return InteractionResult.FAIL;
            }
            // 蹲下右键 = 打开机载弹药舱（箱子版式容器）。普通右键 = 上机。
            if (player.isShiftKeyDown()) {
                if (!this.onGround()) {
                    player.displayClientMessage(Component.literal("需停在地面才能打开弹药舱"), true);
                } else if (player instanceof net.minecraft.server.level.ServerPlayer sp) {
                    sp.openMenu(new AircraftAmmoMenu.Provider(this));
                }
                return InteractionResult.CONSUME;
            }
            if (this.getPassengers().isEmpty() && this.getHealth() > 0.0F) {
                // force：跳过原版下机后的 60 tick boardingCooldown（与基类
                // tryBoard 同一约定），否则「刚下机立刻再上机」没反应
                player.startRiding(this, true);
            }
        }
        return InteractionResult.sidedSuccess(this.level().isClientSide);
    }

    /** 用姿态四元数把座椅偏移变换到世界空间（横滚/筋斗时驾驶员仍固定在座舱内）。 */
    @Override
    protected void positionRider(Entity passenger, Entity.MoveFunction moveFunction) {
        if (!this.hasPassenger(passenger)) {
            return;
        }
        Vector3f seat = this.orient.transform(new Vector3f(SEAT_OFFSET));
        moveFunction.accept(passenger,
                this.getX() + seat.x,
                this.getY() + seat.y,
                this.getZ() + seat.z);
        // ⚠️ 绝不在此强制设置乘客朝向——会覆盖玩家鼠标环视（F16bEntity 同注）。
    }

    @Override
    public double getPassengersRidingOffset() {
        return SEAT_OFFSET.y;
    }

    @Override
    protected float getEyeHeight(Pose pose, EntityDimensions dimensions) {
        return dimensions.height * 0.62F;
    }

    @Override
    public boolean isPickable() {
        return !this.isRemoved();
    }

    @Override
    public boolean canBeCollidedWith() {
        return !this.isRemoved();
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public void push(Entity entity) {
        // 大型载具不参与推挤
    }

    // ---------------------------------------------------------------- 位移同步

    /**
     * 服务端定位入口 —— 与 F-14 使用同一条逐 tick 对账判据。
     *
     * <p>服务端：记录客户端上报位置（{@link PositionAuthority.Reports}），供
     * {@code tickServer} 把服务端副本每 tick 对齐到「客户端最近一次上报值」；
     * 客户端预测期间：丢弃服务端回发的旧位置，只有真正的强制传送（{@code /tp}、
     * 维度切换、重生）才写入。
     */
    @Override
    public void absMoveTo(double x, double y, double z, float yRot, float xRot) {
        if (!PositionAuthority.acceptsServerPosition(this.level().isClientSide, this.predicting)) {
            // 预测期间位置权威在本地：本方法在客户端只会被 ClientboundMoveVehiclePacket
            // 调用 —— 它同时承载「服务端碰撞校正」和「拒绝上报后的旧位置回发」。
            // 大角度转弯时 AABB 不随姿态旋转，容易扫进方块触发校正；旧实现用
            // 12 格阈值区分“真传送”，但上报被连续拒绝时服务端位置会越落越远，
            // 某一帧偏差超过阈值就被当成传送接受 ⇒ 机体瞬间被拉回。
            // 真正的传送走 ClientboundTeleportEntityPacket → lerpTo，不经过这里，
            // 所以预测期间可以对车辆定位包一律丢弃。
            return;
        }
        if (!this.level().isClientSide) {
            if (this.getControllingPassenger() == null) {
                // 无人：位置权威在服务端无人物理，拒绝一切位置写回（原版
                // handleMoveVehicle 已按 controllingPassenger 门控，这里挡直调），
                // 防止任何来源把无人机体拽回滞后的客户端快照 → 来回拉回。
                return;
            }
            // 速率闸：原版 handleMoveVehicle 只挡“每包 10 格”，高频发送仍可超速。
            int gap = this.lastReportArrivalTick == Integer.MIN_VALUE ? 1
                    : Math.max(1, this.tickCount - this.lastReportArrivalTick);
            this.lastReportArrivalTick = this.tickCount;
            double rdx = x - this.getX();
            double rdy = y - this.getY();
            double rdz = z - this.getZ();
            // 断流恢复与碰撞回弹豁免（原因同 F-14）
            boolean recovering = this.ticksSinceReport > MIRROR_MAX_STALE;
            if (!recovering && !this.horizontalCollision && !this.verticalCollision
                    && !PositionAuthority.isPlausibleReport(rdx, rdy, rdz, gap)) {
                this.rejectedReports++;
                if (this.tickCount - this.lastRejectLogTick > 40) {
                    this.lastRejectLogTick = this.tickCount;
                    chinese.steel.com.IcbmMod.LOGGER.warn(
                            "[F22] 拒绝异常位置上报：{} 格 / {} tick（累计 {} 次）",
                            String.format("%.1f", Math.sqrt(rdx * rdx + rdy * rdy + rdz * rdz)),
                            gap, this.rejectedReports);
                }
                // 不再回发 ClientboundMoveVehiclePacket：客户端预测期间会一律丢弃，
                // 回发只会让服务端位置继续停在旧值，没有收益。
                // 本条已到达，只是被拒；不要让它伪装成“断流”把下一包洗白。
                this.ticksSinceReport = 0;
                return;
            }
            this.reports.sample(new Vec3(x, y, z), this.tickCount);
            this.ticksSinceReport = 0;
            this.reportGapLogged = false;
        }
        super.absMoveTo(x, y, z, yRot, xRot);
    }

    /**
     * 客户端权威模式下：服务端位置 = 我们上一 tick 转发过去的值，不做任何校正
     * （被服务端强制传送时才对齐）。非预测（旁观者）走原版插值。
     */
    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps, boolean teleport) {
        if (this.predicting && CLIENT_AUTHORITATIVE_MOVEMENT) {
            if (teleport) {
                double dx = x - this.getX();
                double dy = y - this.getY();
                double dz = z - this.getZ();
                // 只有真正的强制传送才接受。1.20.1 的 ServerEntity 在单 tick 位移
                // 平方 ≥ 7.0（2.646 格）时改发 teleport 包 —— 加力 3.00 格/tick
                // 就是每 tick 一个，无条件 setPos 会让机体每 tick 被拉一次。
                // 阈值与 F-14 共用 PositionAuthority.FORCED_TELEPORT_MIN。
                double d2 = dx * dx + dy * dy + dz * dz;
                if (PositionAuthority.isForcedTeleport(d2)) {
                    this.setPos(x, y, z);
                }
            }
            return;
        }
        super.lerpTo(x, y, z, yRot, xRot, 1, teleport);
    }

    /** 本地预测期间忽略服务端速度包（否则本地预测速度被 1 tick 旧值覆盖 → 抖动）。 */
    @Override
    public void lerpMotion(double x, double y, double z) {
        if (this.predicting) {
            return;
        }
        super.lerpMotion(x, y, z);
    }

    /** 视锥剔除：机身 13.67×9.5×3.60，用固定包络。 */
    @Override
    public AABB getBoundingBoxForCulling() {
        return new AABB(-4.9D, -0.4D, -7.0D, 4.9D, 3.4D, 7.0D)
                .move(this.getX(), this.getY(), this.getZ());
    }

    // ---------------------------------------------------------------- OBB 命中箱

    /**
     * <b>机炮/导弹用的有向命中箱</b>（卓越前线 {@code OBBEntity} 方案的本项目移植）。
     *
     * <p>原版 AABB 保持 5×2.5×5 不变（只负责飞行物理与相机）；命中判定用：
     * <ul>
     *   <li><b>机身 + 三角翼</b>：模型 x ±4.75、y 0.79~2.28、z ±6.83
     *       （J-20 的机翼与机身同属 {@code body} 网格，一个扁盒即可完整覆盖；
     *       判定盒外扩到 y 0.755~2.315 / z ±6.85，把座舱盖顶部也包住）；</li>
     *   <li><b>双垂尾</b>：模型 x ±2.45、y 1.83~3.60、z 4.10~6.41（判定盒 x ±2.47）。</li>
     * </ul>
     * 鸭翼完全落在机身盒内，不单独建盒。前起落架舱门是悬挂在机腹下方的薄板，
     * 不纳入命中盒（与起落架同一取舍）。
     *
     * <p>几何校验（2026-11-15，{@code tools/f14_j20_obb_coverage.py}）：J-20 除前起落架
     * 舱门外的全部顶点 100% 落在上述盒内。
     *
     * <p>⚠️ 返回的是复用列表：调用方立即消费，不要保存引用。
     */
    @Override
    public List<OBB> getOBBs() {
        List<OBB> out = this.obbScratch;
        out.clear();
        Quaternionf q = this.orient;
        double bx = this.getX();
        double by = this.getY();
        double bz = this.getZ();
        // 机身 + 主翼（body 网格整体包围盒：x ±7.00 / y 1.17~3.05 / z −9.65~8.87）
        out.add(localBox(q, bx, by, bz, 0.0D, 2.10D, -0.39D, 6.95D, 0.95D, 9.26D));
        // 双垂尾（rudderL/R 包围盒：x ±3.06 / y 2.74~5.34 / z 5.71~7.59）
        out.add(localBox(q, bx, by, bz, 0.0D, 4.04D, 6.65D, 3.06D, 1.30D, 0.94D));
        return out;
    }

    /** OBB 复用列表（单线程/服务端判定用，见 {@link #getOBBs()}）。 */
    private final List<OBB> obbScratch = new java.util.ArrayList<>(2);

    /** 模型本地盒 → 世界 OBB（姿态四元数即机体姿态，机头 −Z）。 */
    private static OBB localBox(Quaternionf body, double bx, double by, double bz,
                                double cx, double cy, double cz,
                                double ex, double ey, double ez) {
        Vector3f center = new Vector3f((float) cx, (float) cy, (float) cz);
        body.transform(center);
        return new OBB(new Vec3(bx + center.x, by + center.y, bz + center.z),
                ex, ey, ez, new Quaternionf(body));
    }

    // ---------------------------------------------------------------- 未使用但保留语义

    /** 起落架切换入口（供输入动作调用；服务端专用）。 */
    public void applyGearAction() {
        if (!this.level().isClientSide) {
            this.toggleGear();
        }
    }
}
