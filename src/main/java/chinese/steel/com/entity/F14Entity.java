package chinese.steel.com.entity;

import chinese.steel.com.entity.flight.AircraftAttitudeCodec;
import chinese.steel.com.entity.flight.AircraftDismount;
import chinese.steel.com.entity.flight.AircraftInputCodec;
import chinese.steel.com.entity.flight.OrientationInterp;
import chinese.steel.com.entity.flight.PositionAuthority;
import chinese.steel.com.entity.hitbox.OBB;
import chinese.steel.com.entity.hitbox.ObbEntity;
import chinese.steel.com.item.AmmoKind;
import chinese.steel.com.item.CannonAmmoItem;
import chinese.steel.com.menu.AircraftAmmoMenu;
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
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Optional;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Arrays;
import java.util.List;

/**
 * <b>F-14A「雄猫」</b>—— 双发双垂尾可变后掠翼舰载截击机。
 *
 * <h2>与 J-20 的关系（继承链的选择）</h2>
 * F-14 与 J-20 同为「四元数姿态 + {@link FlightModel} 真气动」的固定翼战斗机，
 * 但 <b>不继承 {@link J20Entity}</b>：后者的武器（PL-10 / PL-15）、主动隐身、
 * 机动脚本、雷达频段全是 J-20 专属语义，继承会把整条子系统链一起拖进来。
 * 本类直接 {@code extends Entity} 并实现同样的三个端口（{@link FlightBody}、
 * {@link RadarSignature}），共用 {@link FlightModel} 的<b>同一份 step()</b> ——
 * 这正是 {@link FlightSpec} 设计的目的：换机型只换表。
 *
 * <h2>可变后掠翼（本机型的核心机制）</h2>
 * <pre>
 *   后掠角        20° ── 68°      正常飞行包线（12°/秒 = 0.6°/tick）
 *                 68° ── 75°      过度后掠位：<b>只在地面</b>可用（甲板停放/机库）
 *   气动耦合      20° liftK 0.133  →  68° liftK 0.0448（{@link FlightSpec#f14}）
 *   滚转分界      57°：低于 = 扰流板 + 差动平尾联动（满权限）
 *                       高于 = 仅差动平尾（权限衰减到 70%）
 * </pre>
 *
 * <p><b>双侧确定性</b>：后掠角是<b>服务端权威</b>值，经 {@code DATA_SWEEP} 同步；
 * 客户端预测直接读同步值、<b>不做本地推进</b>。代价是客户端的气动表比服务端晚
 * 一 tick（0.6°），收益是两侧永远用同一个后掠角，不会像油门那样需要「先读再
 * 积分一次」的补偿技巧 —— 后掠角的推进只在服务端发生，没有第二处可以漂移。
 *
 * <h2>操纵（与 J-20 同一套永无止境式语言）</h2>
 * <pre>
 *   鼠标        控制飞机指向（上下俯仰 / 左右航向滚转）
 *   W / S      油门加 / 减（满油门继续按 W 点加力）
 *   空格        抬头
 *   左 Ctrl     低头
 *   A / D      滚转（按住持续滚转）
 *   Q / E      方向舵（地面为前轮转向）
 *   X          减速板 / 机轮刹车
 *   R          起落架收放
 *   Z / C      后掠翼 收 / 展（按住连续变化，12°/秒）
 *   J          热诱弹投放（一波 3 秒、左右成对；弹尽 5 秒后自动补满）
 *   鼠标滚轮     前座驾驶位 / 后座副驾驶位切换（仅地面，另一座位须空）
 *   鼠标左键     AIM-9 格斗弹
 *   Shift       离机（地面单击；空中需再按确认；双击 Shift 弹射）
 * </pre>
 */
public class F14Entity extends Entity implements RadarSignature, FlightBody, JetCockpit,
        SeekLockable, ObbEntity, AmmoBayHost, AircraftService , chinese.steel.com.entity.ai.BotFlyable {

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

    public static final float MAX_HEALTH = 320.0F;

    /** 燃油容量（mB）：军推约 200 秒、全程加力约 100 秒。 */
    public static final int FUEL_CAPACITY = 12_000;
    /** 电力容量（FE）：雷达、火控与可变后掠翼液压。 */
    public static final int ENERGY_CAPACITY = 40_000;

    /** 地面保障锁定（tick）：管道对接时禁止登机。 */
    private int serviceLockTicks;
    /**
     * 物理碰撞箱：模型 14.0 翼展 × 13.79 长 × 3.60 高。
     *
     * <p>取中段机身近似（不含翼展）—— 机翼在 68° 后掠时会扫到机身后方，
     * 若按翼展做碰撞箱，滑行时两翼会持续蹭墙。机翼的视觉穿插由渲染层
     * 承担，物理只保证机身不穿墙（与 J-20 / B-2 同一取舍）。
     *
     * <p>⚠️ 这只是<b>物理/相机</b>用的 AABB；<b>弹道命中判定</b>不走它，
     * 而是走 {@link #getOBBs()} 的多段有向盒（机身 + 双机翼 + 平尾）。
     */
    public static final float WIDTH = 5.0F;
    public static final float HEIGHT = 2.8F;

    /** 客户端权威位移（原版 ServerboundMoveVehiclePacket 转发）。 */
    public static final boolean CLIENT_AUTHORITATIVE_MOVEMENT = true;

    /** 弹射座椅偏移（机体系：机头 −Z）。双座机取前座。 */
    public static final Vector3f SEAT_OFFSET = new Vector3f(0.0F, 1.05F, -3.10F);

    /**
     * <b>主驾驶位（前座）</b>落座点（机体系）：玩家<b>脚底</b>的位置。
     *
     * <p>y 取 0.70 不是估的：第一人称眼位 {@link #COCKPIT_EYE_OFFSET} 是 2.30，
     * 而原版玩家站姿眼高 1.62，{@code 2.30 − 1.62 = 0.68} —— 取 0.70 让
     * <b>第三人称里看到的头部与第一人称相机是同一个位置</b>，切视角不跳。
     *
     * <p>z 由烘焙网格的<b>前座</b>几何反解：前座靠背在 z −3.59..−3.45、坐垫向前
     * 延伸到 −4.07，取 −3.70 落在靠背前方、坐垫中段（F-14 是纵列双座，
     * 飞行员在前座、RIO 在后座）。
     *
     * <p>⚠️ 与 {@link #SEAT_OFFSET} 不是一回事：后者是<b>弹射座椅</b>（机体坐标，
     * 用于弹射/解体时的抛出点），本常量才是玩家落座点。
     */
    public static final Vector3f RIDER_SEAT = new Vector3f(0.0F, 0.70F, -3.70F);

    /**
     * <b>副驾驶 / RIO 位（后座）</b>落座点（机体系）。
     *
     * <p>后座几何：靠背在 z −2.38..−2.20、坐垫向前延伸到 −2.82，取 −2.55
     * 落在坐垫中段。与 {@link #RIDER_SEAT} 相距 1.15 格，两人不会互相穿模。
     */
    public static final Vector3f RIO_SEAT = new Vector3f(0.0F, 0.70F, -2.55F);

    // ---------------------------------------------------------------- 导弹挂架
    //
    // 挂点表已收口到 {@link F14Stations#SLOT_STATIONS}（唯一真源）：渲染与发射读同一张表，
    // 不再各写一套。挂载显示在机身中间底部（2×2 机腹挂架）；
    // 几何依据与调整目标都写在那个类的注释里，改动前先读它。

    /** 后掠翼角速度（度/tick）：12°/秒 ÷ 20 = 0.6。 */
    public static final float SWEEP_RATE = 0.6F;

    /** 武器容量（对应用户方案的挂点布局）。 */
    public static final int AIM9_CAPACITY = 20;

    /**
     * 弹药舱槽位分区：机炮 6 箱 / 格斗弹通道铺满其余 20 格 / 降落伞 1。
     *
     * <p>槽位数即容量（一格一件），因此不存在「总量超载」校验，
     * 也不会把「容器内挪位」误判成超载。
     */
    private static final AmmoBayHost.Group[] AMMO_LAYOUT = ammoLayout();

    private static AmmoBayHost.Group[] ammoLayout() {
        AmmoBayHost.Group[] layout = new AmmoBayHost.Group[AircraftAmmoBay.SIZE];
        Arrays.fill(layout, 0, 6, AmmoBayHost.Group.CANNON);
        // 格斗弹通道铺满剩下的全部槽位（只剩最后一格留给降落伞）
        Arrays.fill(layout, 6, AircraftAmmoBay.SIZE - 1, AmmoBayHost.Group.SRAM);
        // 最后一格固定放降落伞（应急装备，与弹药容量互不影响）
        layout[AircraftAmmoBay.SIZE - 1] = AmmoBayHost.Group.PARACHUTE;
        return layout;
    }

    private static final int AIM9_COOLDOWN = 12;

    // ---- 热诱弹投放（对齐 J20Entity / 主包 F16bEntity）----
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

    // ---- 座舱锁定（与 J-20 同一套交互，见 SeekLockable）----
    /** 视线锥半角：F-14 的座舱视野比 J-20 窄一点，锁定时更难"顺带"扫到别的目标。 */
    public static final double SEEK_CONE = 22.0D;
    /** 最大锁定距离：AWG-9 口径（本机雷达实际探测另由 RadarModel 决定）。 */
    public static final double SEEK_RANGE = 220.0D;
    /** 锁定保持窗口（tick）：客户端 20 tick 一次保活，40 tick 过期。 */
    private static final int SEEK_HOLD_TICKS = 40;

    private int seekTargetId = -1;
    private int seekHoldTicks;

    private static final double AIM9_CONE = 40.0D;
    private static final double AIM9_RANGE = 64.0D;

    // ---- M61A1 机炮 ----
    /** 实机 660 发。 */
    private static final int GUN_AMMO_MAX = 660;
    /**
     * 每个「射击事件」消耗的弹数 = 1（每 tick 一颗实体弹丸 = 1200 发/分）。
     *
     * <p>改 1 的原因：弹丸从 hitscan 换成实体后，{@code 5 发/tick} 会产生
     * 5×40 = 200 个同屏实体 —— 与卓越前线 GAU-8 的 {@code RPM 1200}
     * （1 发/tick）对齐后，弹幕密度仍然充足，实体预算回到可接受区间。
     */
    private static final int GUN_ROUNDS_PER_SHOT = 1;
    /**
     * 射击周期（tick）：1 = 每 tick 一发 = 1200 发/分（与 GAU-8 同速）。
     *
     * <p>⛔ 不要恢复「一次触发打满 N 发的点射队列」：那样点一下鼠标，
     * 弹数会在点射剩余的 2 秒里<b>持续下降</b>，松手也停不下来
     * （2026-11-15 实机反馈）。现在扳机是唯一开关，见 {@code tickServer}。
     */
    private static final int GUN_INTERVAL = 1;
    /**
     * 射击音重触发周期（tick）：素材 {@code cannon_fire.ogg} 只有 1.17 s，
     * 按住连发时每 1 s 续一次，否则长按 1 秒后就哑了。
     */
    private static final int GUN_SFX_INTERVAL = 20;
    /** 20 mm 单发伤害：弹道变成真实弹丸后命中率下降，单发回报相应提高。 */
    private static final float GUN_DAMAGE = 8.0F;
    /** 出膛初速（格/tick）：24 = 480 格/s，与卓越前线 GAU-8 的 {@code Velocity: 24} 同值。 */
    private static final double GUN_MUZZLE_SPEED = 24.0D;
    /** 出膛散布（度）：与参考实现的 {@code Spread: 0.5} 同值（连发弹幕需要自然扩散）。 */
    private static final double GUN_SPREAD_DEG = 0.5D;

    /**
     * 武器动作位：只有这几位归 {@link #weaponOperator()}。
     *
     * <p>其余动作（油门/刹车/起落架/热诱弹/后掠翼）无论何时都只认驾驶员 ——
     * 后座不该能碰飞控，这与 AH-64 的 {@code applyGunControl} 是同一条边界。
     */
    private static final int WEAPON_ACTIONS = FlightInput.ACT_FIRE_PRIMARY
            | FlightInput.ACT_FIRE_SECONDARY
            | FlightInput.ACT_FIRE_TERTIARY
            | FlightInput.ACT_FIRE_GUN;

    /**
     * 方向性 RCS：前向 0.8 / 侧向 1.6 / 后向 1.2。
     *
     * <p>F-14 是<b>非隐身设计</b>：大型平板雷达罩、外挂 6 枚导弹、双垂尾与双发
     * 尾喷口。三个方向全面高于 J-20（0.25 / 1.0 / 0.75），侧向最亮是垂尾与机身
     * 侧面的镜面反射，后向次之（双发喷口 + 平尾）。
     */
    public static final RcsProfile RCS_PROFILE = new RcsProfile(0.8F, 1.6F, 1.2F);

    /** 硬着陆判定（格/tick）。 */
    private static final double HARD_LAND_SPEED = 0.55D;
    private static final float HARD_LAND_DAMAGE = 26.0F;

    /** 出生自检护盾（tick）。 */
    public static final int SPAWN_GRACE_TICKS = 60;

    private static final double AIR_IMPACT_MIN_SPEED = 1.5D;
    private static final double FATAL_IMPACT_SPEED = 2.4D;
    private static final float AIR_IMPACT_DAMAGE = 42.0F;
    private static final double NOSE_REACH = 3.2D;
    private static final double ENTITY_IMPACT_MIN_SPEED = 0.6D;
    private static final double FATAL_ENTITY_IMPACT_SPEED = 2.4D;
    private static final float ENTITY_IMPACT_DAMAGE = 46.0F;

    // ---------------------------------------------------------------- 同步数据

    /**
     * 姿态：<b>单个 LONG 槽</b>，smallest-three 量化四元数（2 + 3×20 bit）。
     *
     * <p>旧实现是 {@code DATA_ORIENT_X/Y/Z/W} 四个 {@code FLOAT} 槽 —— 线格式下
     * 每槽 6 字节（索引 1 + 序列化器 id 1 + 载荷 4），共 <b>24 字节/tick</b>，
     * 且飞行中四分量每 tick 都在变 ⇒ 每 tick 全脏。打包成一个 LONG 槽是 <b>10 字节</b>
     * （省 58%），并少发 3 次槽头。
     *
     * <p>精度代价经 {@code tools/F14AttitudeCodecProbe} 实测：最大角误差
     * 0.00026°、均值 0.00008°，单位/180°/垂直/连续横滚等病态姿态无尖峰。
     */
    private static final EntityDataAccessor<Long> DATA_ATTITUDE =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.LONG);
    private static final EntityDataAccessor<Byte> DATA_THROTTLE =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.BYTE);
    /**
     * 三轴操纵输入：<b>单个 INT 槽</b>，3 × 8 bit 定点（1/100 一级）。
     *
     * <p>旧实现是 {@code DATA_IN_PITCH/TURN/YAW} 三个 {@code BYTE} 槽，9 字节/tick
     * 加两次额外槽头；打包后 6 字节，实际省 11 字节/tick。
     * 精度与旧的 C2S 报文 {@code J20FlightInputPayload} 完全一致（也是 /100）。
     */
    private static final EntityDataAccessor<Integer> DATA_INPUT =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_ACTIONS =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Byte> DATA_FLAGS =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Float> DATA_HEALTH =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Integer> DATA_LOCK =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_AIM9 =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.INT);
    /** 机炮剩余弹数（客户端 HUD 只读）。 */
    private static final EntityDataAccessor<Integer> DATA_GUN_AMMO =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.INT);
    /**
     * 后掠角（度 ×2 的字节编码）：{@code value = (sweepDeg − 20) × 2}，范围 0..110。
     *
     * <p>不直接存 float：后掠角是「构型」而非「连续物理量」，0.5° 的量化对
     * 气动表（线性插值）与渲染（铰链旋转）都不可感知，用 byte 省三个同步槽。
     */
    private static final EntityDataAccessor<Byte> DATA_SWEEP =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.BYTE);
    /**
     * 驾驶位归属（实体 id，0 = 无人驾驶）。
     *
     * <p>双座机不能用「乘客表首位」判定驾驶员：飞行员先下机、RIO 仍留在机上时，
     * RIO 的下标会变成 0，会被误当成有人驾驶。归属只认这个同步槽，
     * 客户端也据此把两名乘员分到不同座位（与 AH-64 同一套机制）。
     */
    private static final EntityDataAccessor<Integer> DATA_PILOT =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.INT);
    /** 热诱弹余量（投放单位，1 = 一对）。 */
    private static final EntityDataAccessor<Byte> DATA_FLARE_COUNT =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.BYTE);
    /** 燃油储量（mB）。 */
    private static final EntityDataAccessor<Integer> DATA_FUEL =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.INT);
    /** 电力储量（FE）。 */
    private static final EntityDataAccessor<Integer> DATA_ENERGY =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.INT);
    /**
     * 全部导弹槽的弹种打包值（每槽 3 bit，0 = 空，见 {@code AircraftAmmoBay#packKinds()}）。
     *
     * <p>声明在静态字段块<b>末尾</b>：访问器 id 按声明顺序递增，插在中间会挤占既有槽。
     */
    private static final EntityDataAccessor<Long> DATA_SLOT_KINDS =
            SynchedEntityData.defineId(F14Entity.class, EntityDataSerializers.LONG);

    public static final int FLAG_GEAR_DOWN = 1;
    public static final int FLAG_AFTERBURNER = 1 << 1;

    /**
     * 出生姿态默认值：{@code (0,1,0,0)} = 绕 Y 轴 180°，即机头朝世界 −Z。
     *
     * <p>⛔ 必须与 {@link #orient} 的初始值一致。旧实现用四个 FLOAT 槽时，默认值
     * 正是 {@code DATA_ORIENT_Y = 1.0F}；如果这里改成单位四元数（{@code IDENTITY}），
     * 远端客户端在收到第一个 {@code SetEntityDataPacket} 之前会把新实体渲染成
     * <b>机头朝反</b>——实体刚生成的那一 tick 就会看到掉头。
     */
    private static final long ATTITUDE_SPAWN =
            AircraftAttitudeCodec.encode(0.0F, 1.0F, 0.0F, 0.0F);

    // ---------------------------------------------------------------- 状态

    /** 气动模型（机型参数由 {@link FlightSpec#f14(float)} 随后掠角注入）。 */
    private final FlightModel flight = new FlightModel(FlightSpec.F14);
    /** 姿态（机体参考系 → 世界）。初始机头朝世界 −Z（与出生 yaw=0 一致）。 */
    private final Quaternionf orient = new Quaternionf().rotateY((float) Math.PI);
    private final Quaternionf prevOrient = new Quaternionf().rotateY((float) Math.PI);
    /**
     * 上上 tick 姿态（优化④：Hermite 切线样本）。初值与 {@link #orient} 相等
     * → 三样本全等 → {@link OrientationInterp} 走退化回退，spawn 无毛刺。
     */
    private final Quaternionf prevPrevOrient = new Quaternionf().rotateY((float) Math.PI);
    /** 姿态三样本 Hermite 求解器（实例持有 scratch：线程安全 + 热路径零分配）。 */
    private final OrientationInterp attitudeInterp = new OrientationInterp();

    private final FlightInput serverInput = new FlightInput();
    private final FlightInput localInput = new FlightInput();
    private boolean predicting;

    /** 后掠角（度）。服务端权威；客户端每 tick 从 {@code DATA_SWEEP} 覆写。 */
    private float sweepDeg = FlightSpec.F14_SWEEP_MIN;
    /** 上次构建气动表时的后掠角量化键（避免每 tick 重复 new record）。 */
    private int specKey = -1;

    private boolean gearDown = true;
    private int aim9Left = 0;
    private int aim9Cooldown;
    private int lockHoldTicks;

    /** 机载弹药舱（唯一弹药真源；内容变化时重建剩余弹数缓存并下发 HUD）。 */
    private final AircraftAmmoBay ammoBay = new AircraftAmmoBay(this, this, AMMO_LAYOUT);

    // ---- 机炮状态（仅服务端推进）----
    private int gunAmmo = 0;
    /** 距离下一发可开火还要等几 tick（= {@link #GUN_INTERVAL} 的倒计时）。 */
    private int gunCooldown;
    /** 射击音续播倒计时（见 {@link #GUN_SFX_INTERVAL}）。 */
    private int gunSfxCooldown;
    /** 上一 tick 扳机是否按下：用于「耗尽」提示只播一次、射击音按节拍重触发。 */
    private boolean gunTriggerHeld;
    /** 本次点射的开火者：逐发结算时需要它做归属判定（伤害记在谁头上）。 */
    private Player gunOwner;
    /**
     * 副驾驶（RIO）上报的武器动作位。
     *
     * <p>与 {@code serverInput.actions} 同一语义：客户端每 tick 整帧覆盖，
     * 服务端消费后清空。单独一份是为了避免 RIO 的报文覆盖驾驶员的飞行动作。
     */
    private int rioActions;

    // ---- 热诱弹波次状态（服务端权威，与 J20Entity 同节奏）----
    /** 本波剩余投放对数（>0 = 投放中）。 */
    private int flareBurstRemaining;
    /** 距下次投放的 tick。 */
    private int flareBurstTimer;
    /** 波次冷却结束的 tick。 */
    private int flareBurstCooldownTick;
    /** 弹尽后补满的 tick（0 = 未在装填）。 */
    private int flareReloadAtTick;

    // ---- 双座换位 ----
    /** 换座冷却（tick）：鼠标滚轮每次切换后 2 秒内不再响应。 */
    private static final int SEAT_SWITCH_COOLDOWN = 40;
    private int lastSeatSwitchTick = -SEAT_SWITCH_COOLDOWN;

    private float health = MAX_HEALTH;
    private double lastVy;
    private int hurtTime;
    private boolean wasPiloted;
    private int ticksSinceInput;

    private int spawnGraceTicks = SPAWN_GRACE_TICKS;
    private boolean crashing;
    private int lastHurtTick = -1;
    private Entity lastHurtDirect;
    private int collisionScanTick = -1;

    private boolean abCalled;
    private boolean rotateCalled;
    private boolean wasOnGround = true;
    private boolean prevSpeedHold;

    /** 无人着陆后判定「已停稳」的水平速度阈值（格/tick）。 */
    private static final double GROUND_REST_SPEED = 0.05D;
    /** 停稳判定需要的连续 tick 数。 */
    private static final int GROUND_REST_TICKS = 10;
    /** 连续贴地静止的 tick 计数（服务端）。 */
    private int groundRestTicks;
    /** 无人 + 已着陆停稳：锁定驻机，跳过气动与位移（服务端）。 */
    private boolean parked;

    /**
     * 客户端：已发送离机意图，等待「乘客包」到达。
     *
     * <p>这段时间里本地预测必须停住：意图里上报的坐标是发意图那一刻的位置，
     * 若客户端还用旧油门继续 {@code flight.step}，停止预测时会比服务端多飞
     * 1~3 tick，切回服务端坐标的瞬间就是肉眼可见的向后拉回/瞬移。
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
     * 渲染位置探针（诊断用，仅客户端渲染线程写）。
     *
     * <p>「瞬移」可能发生在两处完全不同的地方：<b>物理位置</b>（tick 内改 x/y/z）
     * 或<b>渲染插值</b>（`partialTicks` 在 xo→x 之间插值时的取值异常）。
     * 离线测试已证明物理位置逐 tick 连续（偏离 0.0000 格），所以实机若仍看到瞬移，
     * 就必须先分清是哪一层——这三个字段配合 {@code F14Renderer} 的跳变检测，
     * 能直接把答案打进日志。
     */
    public double diagRenderX = Double.NaN;
    public double diagRenderY = Double.NaN;
    public double diagRenderZ = Double.NaN;

    /** 客户端起落架动画进度（渲染器写回，不参与同步）。 */
    private float gearAnimClient = -1.0F;

    /** 俯冲拉起告警：过载显示（物理 3.0 × 2.17 ≈ 6.5G 告警线）。 */
    private boolean overG;

    /** StealthState 只是 RadarSignature 的必需端口：F-14 无主动隐身能力。 */
    private final StealthState stealth = new StealthState(1.2F, false);

    // ---------------------------------------------------------------- 构造

    public F14Entity(EntityType<? extends F14Entity> type, Level level) {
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
        float w = this.prevOrient.w;
        float dot = x * this.orient.x + y * this.orient.y + z * this.orient.z + w * this.orient.w;
        if (dot < 0.0F) {
            x = -x;
            y = -y;
            z = -z;
            w = -w;
        }
        dest.set(Mth.lerp(partialTicks, x, this.orient.x),
                Mth.lerp(partialTicks, y, this.orient.y),
                Mth.lerp(partialTicks, z, this.orient.z),
                Mth.lerp(partialTicks, w, this.orient.w)).normalize();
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

    /** 当前后掠角（度）。渲染器与 HUD 都读这个。 */
    public float sweepDeg() {
        return this.sweepDeg;
    }

    /** 后掠构型 0..1（0 = 20° 展开，1 = 68° 完全后掠）。HUD 与气动表共用。 */
    public float sweepFactor() {
        return Mth.clamp((this.sweepDeg - FlightSpec.F14_SWEEP_MIN)
                / (FlightSpec.F14_SWEEP_MAX - FlightSpec.F14_SWEEP_MIN), 0.0F, 1.0F);
    }

    public boolean isSweepOverDeck() {
        return this.sweepDeg > FlightSpec.F14_SWEEP_MAX + 0.01F;
    }

    public boolean isGearDown() {
        return (this.entityData.get(DATA_FLAGS) & FLAG_GEAR_DOWN) != 0;
    }

    public boolean isAfterburnerOn() {
        return (this.entityData.get(DATA_FLAGS) & FLAG_AFTERBURNER) != 0;
    }

    public float getThrottle() {
        return (this.entityData.get(DATA_THROTTLE) & 0xFF) / 100.0F;
    }

    public float loadFactor() {
        return this.flight.lastLoadFactor();
    }

    /** 物理过载 → HUD 显示值（方案 6.5G 告警线的映射）。 */
    public float loadFactorDisplay() {
        return this.flight.lastLoadFactor() * FlightSpec.F14_G_DISPLAY_SCALE;
    }

    public boolean isOverG() {
        return this.overG;
    }

    public float getInputPitch() {
        return AircraftInputCodec.pitch(this.entityData.get(DATA_INPUT));
    }

    public float getInputTurn() {
        return AircraftInputCodec.turn(this.entityData.get(DATA_INPUT));
    }

    public float getInputYaw() {
        return AircraftInputCodec.yaw(this.entityData.get(DATA_INPUT));
    }

    public float getHealth() {
        return this.entityData.get(DATA_HEALTH);
    }

    /**
     * 残骸化（{@link WreckFx#begin} 调用）：同步血量归零、熄油门与加力。
     * 与 J-20 同源：致命撞击可能绕过扣血，必须显式归零让客户端冻结预测。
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

    /** 燃油耗尽时切断油门与加力（双端同规则，必须在 flight.step 之前调用）。 */
    private void applyFuelGate(FlightInput input) {
        if (VehicleResources.hasFuel(this)) {
            return;
        }
        input.set(FlightInput.ACT_THROTTLE_UP, false);
        input.set(FlightInput.ACT_AFTERBURNER, false);
        this.flight.cutThrottle();
    }

    public int aim9Left() {
        return this.entityData.get(DATA_AIM9);
    }

    public int lockTargetId() {
        return this.entityData.get(DATA_LOCK);
    }

    /** 热诱弹余量（对）。 */
    public int flareCount() {
        return this.entityData.get(DATA_FLARE_COUNT) & 0xFF;
    }

    /** 驾驶位归属（实体 id，0 = 无人驾驶）。 */
    public int pilotId() {
        return this.entityData.get(DATA_PILOT);
    }

    /** 该乘员是否坐在驾驶位（不是「乘客表首位」）。 */
    public boolean isPilot(Entity e) {
        return e != null && this.pilotId() == e.getId();
    }

    private void setPilot(Entity e) {
        this.entityData.set(DATA_PILOT, e == null ? 0 : e.getId());
    }

    /**
     * <b>副驾驶 / RIO（后座）玩家</b>；没有则 {@code null}。
     *
     * <p>只认玩家：生物被挤进后座时不能让它把驾驶员的武器权限锁掉
     * （与 {@code Ah64Entity#gunner()} 同一条规则）。
     */
    @Nullable
    public Entity rio() {
        for (Entity p : this.getPassengers()) {
            if (p instanceof Player && !this.isPilot(p)) {
                return p;
            }
        }
        return null;
    }

    public boolean hasRio() {
        return this.rio() != null;
    }

    /**
     * 当前持有武器操作权的人：<b>后座有玩家就归 RIO，没有就回落到驾驶员</b>。
     *
     * <p>F-14 是纵列双座：前座飞行员管飞行，后座 RIO 管雷达与武器。
     * 单人驾驶时若把武器彻底上锁，F-14 就成了没有牙齿的观光机 ——
     * 所以副驾驶座位空着时，驾驶员保留原权限（与 AH-64 武器官规则一致）。
     */
    public Entity weaponOperator() {
        Entity rear = this.rio();
        return rear != null ? rear : this.getControllingPassenger();
    }

    /** 该乘员当前是否持有武器操作权（客户端 HUD / 服务端校验共用）。 */
    public boolean operatesWeapons(Entity e) {
        return e != null && e == this.weaponOperator();
    }

    public float airspeed() {
        return this.flight.airspeed();
    }

    public FlightModel flightModel() {
        return this.flight;
    }

    // ---------------------------------------------------------------- 座舱机位

    /**
     * 座舱眼偏移（机体系）。<b>前座（主驾驶）</b>眼位：座舱盖在模型 y 1.3~2.6（缩放后），
     * 取 y 2.30 为眼高、z −3.75 为前座座椅纵向（前座靠背 −3.59..−3.45 的前方）。
     *
     * <p>2026-11-08：眼高 1.85 → 2.15 → <b>2.30</b>（两轮实机反馈「视点偏低」）。
     * 2026-11-14：双座化 —— 主驾驶移到烘焙模型的<b>前座</b>（原实现落在后座），
     * z 由 −2.60 前移到 −3.75，与 {@link #RIDER_SEAT} 保持同一纵向基准。
     * ⛔ 只改这一处：它是第一人称相机的<b>唯一</b>真源（{@link #cockpitEyePos} 直接
     * 读它，{@code JetCockpitView} 不含独立机位）。副驾驶（RIO）没有座舱相机，
     * 走原版乘客相机（与 AH-64 武器官同一条路径）。
     */
    public static final Vector3f COCKPIT_EYE_OFFSET = new Vector3f(0.0F, 2.30F, -3.75F);

    private final Quaternionf camQScratch = new Quaternionf();
    private final Vector3f camEyeOffScratch = new Vector3f();
    private final Vector3f camEyeScratch = new Vector3f();
    /** 落座点变换的复用缓冲（逐 tick 每乘客一次，禁止分配）。 */
    private final Vector3f riderSeatScratch = new Vector3f();

    /**
     * 机身 13.79 长：默认 8 格设置下 {@code 7.6 + 0.86×8 ≈ 14.5} 格，刚好框住整机。
     * 比 J-20 略远（14.5 vs 13.6）：F-14 的可变后掠翼在 20° 时翼展 14 格，
     * 需要更大的取景范围才能同时看到两翼。
     */
    public static final JetCockpit.ThirdPersonCamera DEFAULT_THIRD_PERSON_CAMERA =
            new JetCockpit.ThirdPersonCamera(7.6F, 1.7F, 0.86F, 2.0F);

    @Override
    public JetCockpit.ThirdPersonCamera thirdPersonCamera() {
        return DEFAULT_THIRD_PERSON_CAMERA;
    }

    /** {@link JetCockpit}：滚转输入（相机判定「正在主动滚转」）。 */
    @Override
    public float rollInput() {
        return this.flight.rollInput();
    }

    /** {@link JetCockpit}：加力状态。 */
    @Override
    public boolean camAfterburner() {
        return this.isAfterburnerOn();
    }

    public Vec3 cockpitEyePos(float partialTicks) {
        this.orientationAt(partialTicks, this.camQScratch)
                .transform(this.camEyeOffScratch.set(COCKPIT_EYE_OFFSET), this.camEyeScratch);
        double t = Mth.clamp(partialTicks, 0.0D, 1.0D);
        return new Vec3(Mth.lerp(t, this.xo, this.getX()) + this.camEyeScratch.x,
                Mth.lerp(t, this.yo, this.getY()) + this.camEyeScratch.y,
                Mth.lerp(t, this.zo, this.getZ()) + this.camEyeScratch.z);
    }

    // ---------------------------------------------------------------- FlightBody 端口
    // ⚠️ 方法名必须带 body 前缀：Entity 的同名方法会被 Loom 重映射成 intermediary 名，
    //    而自定义接口不映射 → 运行期 AbstractMethodError（详见 FlightBody 类注释）。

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

    // ---- 客户端动画状态 ----

    public float gearAnimClient() {
        return this.gearAnimClient;
    }

    public void gearAnimClient(float v) {
        this.gearAnimClient = v;
    }

    // ---------------------------------------------------------------- RadarSignature

    @Override
    public StealthState stealth() {
        return this.stealth;
    }

    @Override
    public RcsProfile rcsProfile() {
        return RCS_PROFILE;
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

    // ---------------------------------------------------------------- 输入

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
            this.orient.normalize();
            this.alignOrientationHistory();
        }
    }

    public boolean isPredicting() {
        return this.predicting;
    }

    /**
     * 服务端：采纳客户端离机末态（位置 + 四元数姿态 + 速度）。
     *
     * <p>离机后无人物理必须从「玩家看到的最后一帧」继续：姿态用客户端四元数，
     * 操纵瞬态（ratePitch/rateRoll/rateYaw、减速保持、过失速门控）全部清零。
     * ⛔ 否则服务端会带着最后一 tick 的角速度继续积分，飞机在空中自己翻筋斗。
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
     * 服务端：采纳副驾驶（RIO）上报的<b>武器动作</b>。
     *
     * <p>只接收 {@link #WEAPON_ACTIONS} 里的位：飞行轴、起落架、热诱弹、后掠翼
     * 一律丢弃 —— 后座不碰飞控。客户端每 tick 整帧覆盖，语义与驾驶员的
     * {@code actions} 完全一致。
     */
    public void applyRioInput(int actions) {
        if (this.level().isClientSide) {
            return;
        }
        this.rioActions = actions & WEAPON_ACTIONS;
    }

    /** 输入中转：客户端用服务端广播回的同一份输入跑同一份物理。 */
    /**
     * 客户端预测用的输入组装。
     *
     * <h2>⛔ 三轴操纵不能用回传值（2026-11-07 第三轮修正）</h2>
     * 初版照搬 J-20 的「输入中转」：{@code localInput.pitch/turn/yaw} 取自
     * {@code DATA_IN_*}。但那是<b>服务端上一 tick 用过</b>的值 —— 时间线是
     * {@code 客户端 tick N 发 → 服务端 tick N+1 用 → 广播 → 客户端 tick N+2 读}，
     * 所以客户端永远比服务端<b>落后整整一 tick</b>。
     *
     * <p>落后本身不致命，致命的是它和服务端位置叠加：
     * <ul>
     *   <li>服务端位置 = 客户端上一 tick 的位置 + <b>服务端用新输入</b>积分的一步
     *       = 真实的「当前」位置；</li>
     *   <li>客户端预测位置 = 同一基点 + <b>旧输入</b>积分的一步 ≠ 真实位置；</li>
     *   <li>teleport 包（速度 &gt; 2.646 格/tick 时每 tick 一个）把客户端拉向真实位置
     *       ⇒ 差值在一个 tick 内被强行抹平 ⇒ <b>松杆/压杆的瞬间跳一下</b>。</li>
     * </ul>
     *
     * <p>压杆期间输入稳定，两侧速度一致，看不出问题；<b>只有输入变化的瞬间才暴露</b>
     * —— 这正是「做完转向机动后瞬移」的由来。J-20 用的 {@code smoothTurn} 平滑系数
     * 0.62 意味着松杆后每 tick 变化 38%，一 tick 的输入差足以造成可见的位移跳变。
     *
     * <p>因此三轴改回<b>本地当帧值</b>：客户端领先一 tick，位置由它自己决定（客户端
     * 权威），服务端落后一 tick 且每 tick 被 {@code ServerboundMoveVehiclePacket}
     * 覆盖 —— 两侧是<b>同一条输入序列的时间偏移</b>，不再是两条不同的轨迹。
     *
     * <p>{@code actions} 仍然走中转：油门靠「先读服务端值、再按同一 actions 积分一次」
     * 与服务端对齐（主包同款技巧），这一项必须与服务端逐 tick 一致。
     */
    private void relayInputFromServer() {
        // pitch/turn/yaw 保持 setLocalInput() 写入的本地当帧值，**不要**覆写成 DATA_IN_*
        this.localInput.actions = this.entityData.get(DATA_ACTIONS) & 0xFFFF;
        this.flight.setThrottle(this.getThrottle());
        // 后掠角：与服务端<b>同规则</b>本地推进一次（油门同款技巧）。
        // 同步值是「服务端上一 tick 结束」的角度，再按本 tick 的 actions 推一次，
        // 恰好等于服务端本 tick 的值。
        // ⛔ 不能只读不推：DATA_SWEEP 是 0.25° 量化的台阶，只读会让机翼
        //    每 tick 一停；按本 tick 输入再推一次才能与服务端本 tick 的值对齐。
        this.sweepDeg = decodeSweep(this.entityData.get(DATA_SWEEP));
        this.advanceSweep(this.localInput);
        this.refreshSpec();
    }

    // ---------------------------------------------------------------- tick

    @Override
    public void tick() {
        // 残骸：服务端停止飞控/武器/预测，交给 WreckFx 燃烧演出（15 s 后爆炸移除）。
        // 客户端保持正常 tick（姿态历史/插值不能冻结，否则模型在最后两帧间抖动）。
        if (!this.level().isClientSide && WreckFx.isWrecked(this)) {
            super.tick();
            WreckFx.tickWreck(this);
            return;
        }
        super.tick();
        if (this.serviceLockTicks > 0) {
            this.serviceLockTicks--;
        }
        // 渲染插值基准：必须在任何一处改写 sweepDeg 之前抓取
        // （客户端 relayInputFromServer 与服务端 tickSweep 都会改它）
        this.prevSweepDeg = this.sweepDeg;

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
            // 离机冻结窗内若驾驶位归属已被服务端清零（dismount 落地，DATA_PILOT
            // 的同步包先/独立于乘客包到达），立即停止预测 —— 不能等 20 tick 超时。
            // ⛔ 客户端在超时后会恢复 step()，而离机速度衰减（applySpeedFade）
            // 只在服务端无人管线里跑：客户端少这一项会沿「无衰减」轨迹继续积分，
            // 与服务端的减速滑翔越拉越开，偏差一旦超过 12 格就触发 lerpTo 的
            // 「强制传送」阈值 ⇒ 反复把机体拽回服务端位置 —— 实机表现为
            // 「离机后无人状态经常来回拉回」。停预测后位置完全由服务端位置包驱动，
            // 两端只差网络固有延迟，不存在分叉累积。
            if (this.dismountPending && this.predicting && this.pilotId() == 0) {
                this.dismountPending = false;
                this.setPredicting(false);
            }
            if (this.predicting) {
                if (!this.dismountPending) {
                    this.relayInputFromServer();
                    this.applyFuelGate(this.localInput);
                    this.flight.step(this, this.localInput, true);
                }
            } else {
                // 远端观察者：姿态是「表现」而非「权威」——直接反解量化四元数，
                // 不做本地重演（重演需要与服务端逐位一致的输入序列，观察者没有）。
                this.readSyncedAttitude();
                this.sweepDeg = decodeSweep(this.entityData.get(DATA_SWEEP));
                this.refreshSpec();
            }
        } else {
            this.tickServer();
        }

        this.setYRot(this.computeNoseYaw(this.orient));
        this.setXRot(this.computeNosePitch(this.orient));

        if (this.hurtTime > 0) {
            this.hurtTime--;
        }
        // 过载显示（服务端权威，供 HUD/乘员视觉使用；不影响物理）
        this.overG = this.flight.lastLoadFactor() * FlightSpec.F14_G_DISPLAY_SCALE >= 6.5F;
    }

    private void tickServer() {
        this.shiftOrientationHistory();
        LivingEntity pilot = this.getControllingPassenger();
        // AI 驾驶与玩家驾驶并列：AI 没有客户端，必须走服务端权威积分
        if (this.aiPiloted) {
            chinese.steel.com.entity.ai.BotPilot.tick(this);
        }
        final boolean piloted = pilot != null || this.aiPiloted;

        if (piloted && !this.wasPiloted) {
            AircraftDismount.clearSpeedFade(this);
            if (this.spawnGraceTicks > 0) {
                this.status("机体自检护盾 " + ((this.spawnGraceTicks + 19) / 20) + "s");
            }
        }
        final boolean justLeft = this.wasPiloted && !piloted;
        this.wasPiloted = piloted;

        if (piloted && this.ticksSinceInput++ > 20) {
            this.serverInput.reset();
        }
        if (!piloted) {
            this.serverInput.reset();
            this.flight.cutThrottle();
            // 只在「驾驶员刚离开」这一 tick 清操纵瞬态；之后让风标/气动自然接管，
            // 避免每 tick 清零导致无人机体动作发僵。
            if (justLeft) {
                this.flight.resetControlTransients();
                // 非 DismountIntent 路径（/kill、异常下机）兜底起表；正常路径已用
                // 客户端末速度起表，不能被晚一 tick 的速度覆盖。
                AircraftDismount.beginSpeedFadeIfAbsent(this, this.getDeltaMovement());
            }
        }

        // ---- 可变后掠翼推进（服务端唯一真源）----
        this.tickSweep(piloted);

        // ---- 着陆驻机：无人 + 贴地 + 基本静止 → 锁定，停掉气动与位移 ----
        this.tickGroundPark(piloted);

        // ---- 位置镜像判据（必须在 step 之前定：step 会平移实体）----
        // 见下方「服务端位置 = 客户端的路径镜像」一节。
        if (this.ticksSinceReport < Integer.MAX_VALUE) {
            this.ticksSinceReport++;
        }
        final boolean mirror = piloted && !this.aiPiloted
                && this.ticksSinceReport <= MIRROR_MAX_STALE;
        final double mirrorX = this.getX();
        final double mirrorY = this.getY();
        final double mirrorZ = this.getZ();

        // ---- 上报断流：客户端仍在机上，但位置权威端突然没有数据 ----
        // 常见来源：客户端卡顿 / 暂停 / 切窗口 / 弱网。此时服务端**绝不能**
        // 拿陈旧的 serverInput 自己积分：无人接管会沿旧航向飞出几十格，
        // 等上报恢复时再被客户端拉回（橡皮筋），日志里就是「中断 227 tick，偏差 76 格」。
        // 正确做法是冻结在最后上报点，等下一次上报再继续（位置权威本来就在客户端）。
        final boolean starved = piloted && !this.aiPiloted
                && this.ticksSinceReport > MIRROR_MAX_STALE;
        if (starved && !this.reportGapLogged && this.reports.hasSample()) {
            this.reportGapLogged = true;
            // 日志分级：单机（驾驶员即本机房主）时断流几乎总是本机客户端停顿 ——
            // 暂停/切窗口边缘的失焦抖动、窗口拖拽、加载卡顿。冻结-恢复机制自动兜底，
            // 属预期行为，降为 INFO 避免误当故障；多人（含 LAN 远程驾驶员）的断流
            // 才真正意味着弱网/丢包，保留 WARN。真暂停期间集成服务器不 tick 实体
            // （tickPaused 分支），计数器不会增长，不存在「暂停本身触发告警」的路径。
            if (pilot instanceof Player hostPilot
                    && this.level().getServer().isSingleplayerOwner(hostPilot.getGameProfile())) {
                chinese.steel.com.IcbmMod.LOGGER.info(
                        "[F14] 位置上报暂停 {} tick（单机客户端停顿，属预期：暂停/切窗口/卡顿）："
                                + "服务端冻结物理等待，恢复后自动继续。",
                        this.ticksSinceReport);
            } else {
                chinese.steel.com.IcbmMod.LOGGER.warn(
                        "[F14] 客户端位置上报中断 {} tick：服务端已冻结物理等待（不再用陈旧输入积分）。"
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
            this.refreshSpec();
            this.applyFuelGate(this.serverInput);
            // AI 驾驶且已离地：三轴杆量走直控通道（地面仍走键盘通道：A/D 前轮转向、S 抬轮）。
            // ⛔ 只在服务端生效：AI 机体没有本地驾驶员，客户端不预测。
            this.flight.maneuverMode = this.aiPiloted && !this.onGround()
                    ? FlightModel.MANEUVER_BOT_PILOT : 0;
            this.flight.step(this, this.serverInput, piloted);

            if (this.detectAndResolveCollisions(preVy, preH)) {
                return;
            }

            // ---- 服务端位置 = 客户端的路径镜像（2026-11-08 第八轮）----
            //
            // 有人驾驶时位置权威在客户端：服务端副本只负责「保持速度/姿态/碰撞状态」，
            // **不再把 step() 的位移落进位置**。于是本方法结束时 位置 ≡ 客户端最近一次上报值，
            // 是客户端真实航迹上的一个点（晚 1 tick），不是另一条积分出来的近似轨迹。
            //
            // 为什么必须这么做（实机日志，12:46 那一轮）：
            //   `[F14] 服务端位置与客户端偏差 0.53~3.07 格（上报间隔 1~2 tick）` 连续刷屏。
            //   偏差 = |服务端一步 − 客户端一步|，而服务端「一步」来自它自己的 `deltaMovement`、
            //   客户端「一步」来自两份上报的差分 —— 两者的时间基准（tick 相位、包到达节奏）
            //   对不齐，于是这个差值既无法收敛也无法观测（离线台理想网络下是 0.003~0.1 格，
            //   实机可以达到一整步）。**只要服务端自己还在平移位置，这个差值就永远存在。**
            //
            // 与 docs 第 11/13 章的结论不冲突：
            //   · 第 13 章否证的是「离线台里服务端 step 是好的延迟补偿（0.003 格）」——
            //     那是**规划层**结论，实机做不到；
            //   · 第 11 章否证的是「撤销位移后服务端恒定滞后 1.34 格会变差」——
            //     它把「与客户端当前位置的偏差」当成缺陷，而那份偏差是**报告延迟本身**，
            //     任何「服务端只知道上一 tick 上报」的实现都必然有，且不可观测
            //     （没人能同时看到驾驶员画面与另一个玩家画面）。
            //   ⇒ 唯一同时满足「偏差 = 0（相对上报）」「观测者看到的就是驾驶员航迹」的方案
            //     就是镜像。这与本仓库 `AbstractAircraftEntity`（AH-64 / B-2）的做法一致：
            //     「有人驾驶时服务端不跑 move() 的位置」。
            //
            // 退化保护：上报断流（丢包 / 客户端卡顿）超过 {@link #MIRROR_MAX_STALE} tick 时
            // **冻结**在最后上报点（见上方 starved 分支），等上报恢复后由 absMoveTo 直接
            // 采纳客户端当前位置继续镜像 —— 绝不回到服务端自积分（那会飞出航迹）。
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

        // ---- 位置一致性诊断（镜像后应恒为 0，不需要再"调阈值"）----
        if (this.reports.hasSample() && mirror) {
            double dev = this.position().distanceTo(this.reports.last());
            if (dev > 0.05D) {
                // 镜像失效：只可能是 setPos 被别处改写（碰撞/传送/别的 mixin）
                chinese.steel.com.IcbmMod.LOGGER.warn(
                        "[F14] 位置镜像失效：{} 格（应为 0）", String.format("%.3f", dev));
            }
        }

        // ---- 武器 / 机构 ----
        if (this.aim9Cooldown > 0) {
            this.aim9Cooldown--;
        }
        if (this.seekHoldTicks > 0 && --this.seekHoldTicks == 0) {
            this.seekTargetId = -1;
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

        boolean gunTrigger = false;
        Player gunShooter = null;
        // 飞行 / 机构动作始终归驾驶员（起落架、热诱弹）；起落架 AI 也能收放（离地后收起减阻）。
        if (this.serverInput.has(FlightInput.ACT_GEAR_TOGGLE)
                && (pilot instanceof Player || this.aiPiloted)) {
            this.serverInput.set(FlightInput.ACT_GEAR_TOGGLE, false);
            this.toggleGear();
        }
        if (pilot instanceof Player) {
            if (this.serverInput.has(FlightInput.ACT_FLARE)) {
                this.serverInput.set(FlightInput.ACT_FLARE, false);
                this.releaseFlare();
            }
        }
        // 武器动作归 weaponOperator：后座有玩家时由 RIO 接管，否则仍是驾驶员。
        final Entity weaponUser = this.weaponOperator();
        if (weaponUser instanceof Player shooter) {
            final int actions = weaponUser == pilot
                    ? this.serverInput.actions
                    : this.rioActions;
            if ((actions & FlightInput.ACT_FIRE_PRIMARY) != 0) {
                if (VehicleResources.hasEnergy(this)) {
                    this.fireAim9(shooter);
                } else {
                    this.status("电力不足 · 武器离线");
                }
            }
            if ((actions & FlightInput.ACT_FIRE_GUN) != 0
                    && VehicleResources.hasEnergy(this)) {
                // 客户端每 tick 重发，所以"按住"= 每 tick 再触发一次。
                gunTrigger = true;
                gunShooter = shooter;
            }
        }
        // 本 tick 的武器位一律消费掉：
        //   · 有 RIO 时驾驶员的武器位必须丢弃，否则 RIO 离机后残留位会延迟开火；
        //   · RIO 的位由客户端整帧覆盖，服务端清空保证停发时不会空转开火。
        this.serverInput.actions &= ~WEAPON_ACTIONS;
        this.rioActions = 0;

        // ---- 机炮：按住 = 每 tick 一发，松开立即停火（服务端权威，逐发结算）----
        // ⛔ 不要改回「一次扳机打满 40 发点射」：点一下鼠标后弹数会继续掉 2 秒，
        //    松手也停不下来 —— 机炮的扳机必须是唯一开关。
        // 无人驾驶时立即掐断：飞行员中途下机不能继续打空。
        if (weaponUser == null) {
            gunTrigger = false;
            this.gunTriggerHeld = false;
        }
        if (this.gunCooldown > 0) {
            this.gunCooldown--;
        }
        if (this.gunSfxCooldown > 0) {
            this.gunSfxCooldown--;
        }
        if (gunTrigger && !this.gunTriggerHeld) {
            // 新一次扣扳机：不继承上一次的续播节拍，音效立即重新起
            this.gunSfxCooldown = 0;
        }
        if (gunTrigger && this.gunCooldown <= 0) {
            if (this.fireGunRound(gunShooter)) {
                this.gunCooldown = GUN_INTERVAL;
                if (this.gunSfxCooldown <= 0) {
                    // 射击音按节拍重触发（素材只有 1.17 s，长按不能只响一下）
                    this.gunSfxCooldown = GUN_SFX_INTERVAL;
                    this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                            chinese.steel.com.registry.IcbmRegistry.CANNON_FIRE,
                            SoundSource.NEUTRAL, 3.0F, 1.0F);
                }
            } else if (!this.gunTriggerHeld) {
                this.weaponStatus("机炮炮弹耗尽");
            }
        }
        this.gunTriggerHeld = gunTrigger;

        // ---- 热诱弹波次（与 J20 同一条状态机）----
        this.tickFlares();

        // ---- 起飞提示 ----
        if (piloted) {
            float v = this.flight.airspeed();
            float vr = this.flight.spec().ground().rotateSpeed();
            if (this.onGround()) {
                if (!this.abCalled && this.flight.throttle() > 0.20F && v > 1.05F && v < vr) {
                    this.abCalled = true;
                    this.status("推力不足 · 按住 W 加油门");
                }
                if (!this.rotateCalled && v >= vr) {
                    this.rotateCalled = true;
                    this.status("达到抬轮速度 · 按住空格抬轮");
                }
            } else if (this.wasOnGround) {
                this.status("离地 · 收起落架（R） · 收翼（Z）");
            }
        }
        if (!this.onGround()) {
            this.abCalled = false;
            this.rotateCalled = false;
        }
        this.wasOnGround = this.onGround();

        boolean speedHold = this.flight.speedHoldActive();
        if (piloted && speedHold != this.prevSpeedHold) {
            this.prevSpeedHold = speedHold;
            this.status(speedHold
                    ? "减速保持 · " + String.format("%.2f", this.flight.speedHoldTarget())
                    + " 格/t（油门自动维持）"
                    : "减速保持解除 · 手动油门");
        } else if (!piloted) {
            this.prevSpeedHold = speedHold;
        }

        // ---- 燃油 / 电力：每秒结算一次（有人驾驶时发动机与航电在工作；AI 演示机不耗油）----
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
        this.entityData.set(DATA_SWEEP, encodeSweep(this.sweepDeg));
        this.entityData.set(DATA_HEALTH, this.health);
        this.entityData.set(DATA_THROTTLE, (byte) Math.round(this.flight.throttle() * 100.0F));
        this.entityData.set(DATA_INPUT, AircraftInputCodec.encode(
                this.serverInput.pitch, this.serverInput.turn, this.serverInput.yaw));
        this.entityData.set(DATA_ACTIONS, this.serverInput.actions);

        if (this.health <= 0.0F) {
            this.crash();
            return;
        }
        if (this.spawnGraceTicks > 0) {
            this.spawnGraceTicks--;
        }
    }

    /**
     * 着陆驻机判定（服务端，每 tick）。
     *
     * <p>无人机体贴地且连续 {@value #GROUND_REST_TICKS} tick 基本静止后锁定：
     * 速度清零、气动积分停止、离机速度衰减取消，并<b>广播一次最终位置</b>。
     *
     * <p>为什么必须锁定：离机后的无人物理每 tick 仍会跑气动/重力，落地后哪怕只有
     * 厘米级的残余位移，也意味着「停稳」这个状态从来没有被确认过；客户端只按
     * 原版增量包跟随（有位移才发），最后这段微小位移可能在预测结束的窗口里被丢弃，
     * 表现为<b>着陆完成后服务端坐标与客户端坐标对不上</b>。锁定后位置不再变化，
     * 并用 teleport 包对齐一次，两端坐标必然一致。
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

    // ---------------------------------------------------------------- 可变后掠翼

    /**
     * 后掠角推进（服务端，每 tick）。
     *
     * <ul>
     *   <li>输入 {@code ACT_SWEEP_IN} 收翼（角度增大）、{@code ACT_SWEEP_OUT} 展翼；</li>
     *   <li>速率固定 {@link #SWEEP_RATE}（12°/秒），与用户方案一致；</li>
     *   <li>过度后掠位（68~75°）<b>只在地面</b>可达：空中自动压回 68°，</li>
     *   <li>无驾驶员时角度冻结（不被风吹、不被读档重置）。</li>
     * </ul>
     */
    private void tickSweep(boolean piloted) {
        this.advanceSweep(this.serverInput, piloted, true);
    }

    /**
     * 按输入推进后掠角（服务端与客户端预测共用同一份规则）。
     *
     * <p>双侧确定性依赖「同一份规则 + 同一串输入」：服务端用 {@code serverInput}，
     * 客户端用 {@code localInput}（来自 {@code DATA_ACTIONS} 中转），因此不会分叉。
     *
     * @param piloted       是否有驾驶员；客户端恒为 true（没有驾驶员就不会在预测）
     * @param authoritative 是否由服务端裁决构型纠正（75° 甲板位的自动压回）。
     *                      客户端传 false —— 它读到的 {@code DATA_SWEEP} 已经是
     *                      服务端纠正后的值，再压一次会让两侧的 {@code onGround}
     *                      判定不同步时产生额外的角度差（气动分叉的隐藏来源）。
     */
    private void advanceSweep(FlightInput in, boolean piloted, boolean authoritative) {
        float dir = 0.0F;
        if (piloted && in.has(FlightInput.ACT_SWEEP_IN)) {
            dir += 1.0F;
        }
        if (piloted && in.has(FlightInput.ACT_SWEEP_OUT)) {
            dir -= 1.0F;
        }
        if (dir != 0.0F) {
            float upper = this.onGround() ? FlightSpec.F14_SWEEP_OVER : FlightSpec.F14_SWEEP_MAX;
            float next = Mth.clamp(this.sweepDeg + dir * SWEEP_RATE,
                    FlightSpec.F14_SWEEP_MIN, upper);
            if (next != this.sweepDeg) {
                boolean crossed = (this.sweepDeg <= FlightSpec.F14_ROLL_SPLIT_DEG)
                        != (next <= FlightSpec.F14_ROLL_SPLIT_DEG);
                this.sweepDeg = next;
                if (crossed && piloted) {
                    this.status(next > FlightSpec.F14_ROLL_SPLIT_DEG
                            ? "后掠 " + Math.round(next) + "° · 扰流板失效，仅差动平尾"
                            : "后掠 " + Math.round(next) + "° · 扰流板 + 差动平尾联动");
                }
            }
        }
        // 起飞后必须收回到正常包线：75° 是甲板停放位，飞行中结构不允许。
        // 只由服务端裁决：客户端若也跑这一段，两侧的 onGround 判定一旦错开
        // （出生贴地、跨区块边界），后掠角就会多减/少减，气动表随之分叉。
        if (authoritative && !this.onGround() && this.sweepDeg > FlightSpec.F14_SWEEP_MAX) {
            this.sweepDeg = Math.max(FlightSpec.F14_SWEEP_MAX,
                    this.sweepDeg - SWEEP_RATE * 2.0F);
        }
    }

    /** 客户端预测版：本地恒有驾驶员，且不做构型裁决。 */
    private void advanceSweep(FlightInput in) {
        this.advanceSweep(in, true, false);
    }

    /** 按当前后掠角重建气动表（量化到 0.25°，避免每 tick 分配）。 */
    private void refreshSpec() {
        int key = Math.round(this.sweepDeg * 4.0F);
        if (key == this.specKey) {
            return;
        }
        this.specKey = key;
        this.flight.setSpec(FlightSpec.f14(this.sweepDeg));
    }

    /**
     * 后掠角 → 字节：{@code (deg − 20) × 4}，0.25° 一级，无符号 0..255 覆盖 20..83.75°。
     *
     * <p>用 0.25° 而不是 0.5°：机翼的可见位移是「角度 × 7 格力臂」，0.5° 对应
     * 翼尖 6 cm 的台阶，后掠动画里能看出来；0.25° 在 20 tick/s 下小于一个像素。
     * byte 的符号位由解码侧的 {@code & 0xFF} 抹掉，不要改用 127 上限。
     */
    private static byte encodeSweep(float deg) {
        return (byte) Math.round(Mth.clamp((deg - FlightSpec.F14_SWEEP_MIN) * 4.0F, 0.0F, 255.0F));
    }

    private static float decodeSweep(byte v) {
        return FlightSpec.F14_SWEEP_MIN + (v & 0xFF) / 4.0F;
    }

    // ---------------------------------------------------------------- 武器

    /**
     * <b>机炮出膛点</b>（世界系，含 1 tick 位置外推）—— 服务端实体弹与客户端
     * 预测弹（{@code F14ControlHandler}）共用这<b>唯一</b>一份定义。
     *
     * <p>坐标依据：烘焙后 bbox {@code Z=-6.90..+6.90}、{@code Y=0..3.60}，
     * 机头尖在 -6.90；取 -7.00 = 机头外 0.10 格、Y 0.55 = 机腹上方的炮口高度
     * （M61 装在雷达罩下方）。
     *
     * <p>⚠️ 旧值 {@code (0, 0.30, -3.30)} 是 hitscan 时代遗留 —— 它在<b>机身内部</b>
     * （座舱下方靠后 3.6 格），实体弹从那里出生时前几格全被机身几何遮挡，
     * 第一人称看到的只是「弹丸在屏幕中线上凭空出现」。
     *
     * <p>外推 1 tick：有人驾驶时服务端位置是客户端上一 tick 的镜像
     * （{@code PositionAuthority}），不外推会把出生点放回驾驶员视野后方。
     */
    public Vec3 gunMuzzleWorld() {
        return this.modelToWorld(0.0D, 0.55D, -7.00D).add(this.getDeltaMovement());
    }

    /** 机炮射线方向（沿机体 -Z，与准星轴线平行）。 */
    public Vec3 gunFireDirection() {
        return this.aimDirection(this.gunOwner);
    }

    /** 出膛初速（格/tick）：客户端预测弹与服务端弹共用。 */
    public static double gunMuzzleSpeed() {
        return GUN_MUZZLE_SPEED;
    }

    /** 出膛散布（度）：客户端预测弹与服务端弹共用。 */
    public static double gunSpreadDeg() {
        return GUN_SPREAD_DEG;
    }

    /**
     * 单发：生成一颗实体弹丸（弹道与命中全部在 {@link F14GunBulletEntity} 内推进）。
     *
     * <p>旧的瞬时射线实现（{@code clip} 求最近命中点后立即扣血）已退役：
     * 它在画面上不留任何痕迹，玩家看不到曳光也读不出提前量。现在出膛方向
     * 带 {@value #GUN_SPREAD_DEG}° 圆锥散布（参考实现 {@code Spread: 0.5}），
     * 命中判定交给真实弹道的扫掠碰撞 —— 「打提前量」成为真实的操作要求。
     *
     * @return 是否真的打出去了一发（弹尽返回 {@code false}，由调用方给一次提示）
     */
    private boolean fireGunRound(Player shooter) {
        if (this.gunAmmo < GUN_ROUNDS_PER_SHOT) {
            return false;
        }
        this.gunOwner = shooter;
        // 弹药从机载弹药舱扣除（唯一真源）；扣弹会重建 HUD 计数。
        if (!this.ammoBay.consumeCannonRound()) {
            this.refreshAmmoCounts();
            return false;
        }

        Vec3 from = this.gunMuzzleWorld();
        Vec3 dir = this.gunFireDirection();

        // 散布：在机体右/上基里各取 ±0.5° 的均匀偏置（圆锥近似，小角度下 tan≈rad）
        Vec3 side = dir.cross(new Vec3(0.0D, 1.0D, 0.0D));
        side = side.lengthSqr() < 1.0E-6D ? new Vec3(1.0D, 0.0D, 0.0D) : side.normalize();
        Vec3 up = side.cross(dir).normalize();
        double yawOff = Math.toRadians((this.random.nextDouble() - 0.5D) * 2.0D * GUN_SPREAD_DEG);
        double pitchOff = Math.toRadians((this.random.nextDouble() - 0.5D) * 2.0D * GUN_SPREAD_DEG);
        Vec3 spread = dir.add(side.scale(Math.tan(yawOff)))
                .add(up.scale(Math.tan(pitchOff))).normalize();

        // 服务端弹道列表：不再为每发炮弹生成实体（20 发/s × 40 tick = 800 个实体的
        // spawn/metadata/位置同步全部消失）。飞行时间、重力、扫掠碰撞与实体版同式。
        if (this.level() instanceof ServerLevel serverLevel) {
            F14GunBallistics.fire(serverLevel, this, from, spread,
                    GUN_MUZZLE_SPEED, GUN_DAMAGE);
            // 曳光广播：24 格/tick 的弹丸**不能**靠原版实体位置同步来画。
            // 把「开火事件」发给附近玩家，各自本地模拟一颗纯视觉弹（与驾驶员预测弹
            // 同一份运动学），位置永远连续。
            chinese.steel.com.net.IcbmNetwork.broadcastGunFire(serverLevel, from, spread,
                    this.gunOwner);
        }
        return true;
    }

    /** 机炮剩余弹数（HUD/命令用）。 */
    public int gunAmmo() {
        return this.entityData.get(DATA_GUN_AMMO);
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
            case CANNON -> AmmoBayHost.Group.CANNON;
            case PARACHUTE -> AmmoBayHost.Group.PARACHUTE;
            // 本机只有 4 个导弹格（单通道），任意导弹都归 SRAM。
            // 槽位校验只看 AmmoKind#isMissile()（见 AircraftAmmoBay#accepts）。
            case AIM9, AIM120, PL10, PL11, PL12, PL15 -> AmmoBayHost.Group.SRAM;
            default -> null;
        };
    }

    @Override
    public void onAmmoBayChanged() {
        if (!this.level().isClientSide) {
            this.refreshAmmoCounts();
        }
    }

    /** 第 {@code word} 段导弹槽弹种打包值（客户端渲染逐槽选网格用）。 */
    public long slotKinds(int word) {
        return word == 0 ? this.entityData.get(DATA_SLOT_KINDS) : 0L;
    }

    /**
     * 从弹药舱内容重建剩余弹数缓存并下发 HUD。
     *
     * <p>⛔ 不要在其他地方单独改 {@code aim*Left/gunAmmo}：这些字段是容器的
     * 派生缓存，发射与装填都必须先改容器再走本方法，否则 HUD 会与弹药舱分叉。
     */
    private void refreshAmmoCounts() {
        this.aim9Left = this.ammoBay.countGroup(AmmoBayHost.Group.SRAM);
        this.gunAmmo = this.ammoBay.cannonRounds();
        this.entityData.set(DATA_AIM9, this.aim9Left);
        this.entityData.set(DATA_GUN_AMMO, this.gunAmmo);
        this.entityData.set(DATA_SLOT_KINDS, this.ammoBay.packKinds(0));
    }

    private void fireAim9(Player shooter) {
        if (this.aim9Cooldown > 0) {
            return;
        }
        if (this.aim9Left <= 0) {
            this.weaponStatus("导弹耗尽 · 蹲下右键机体装填");
            return;
        }
        Entity target = this.lockedOrAcquired(AIM9_CONE, AIM9_RANGE, shooter);
        // 槽里装的是哪种导弹，就从那个槽的挂点打出哪种 —— 型号与挂点都取自同一格。
        int slot = this.ammoBay.firstLoadedSlot(AmmoBayHost.Group.SRAM);
        AmmoKind kind = slot >= 0 ? this.ammoBay.kindAt(slot) : null;
        if (kind == null) {
            this.refreshAmmoCounts();
            this.weaponStatus("导弹弹药舱为空");
            return;
        }
        int model = AircraftMissileEntity.modelOf(kind);
        String name = J20Entity.modelName(model);
        float[] st = F14Stations.SLOT_STATIONS[this.ammoBay.missileIndexOf(slot)];
        if (!this.ammoBay.consumeSlot(slot)) {
            this.refreshAmmoCounts();
            this.weaponStatus(name + " 弹药舱为空");
            return;
        }
        this.aim9Cooldown = AIM9_COOLDOWN;
        Vec3 dir = this.aimDirection(shooter);
        Vec3 origin = this.modelToWorld(st[0], st[1], st[2]);
        // 极速 4.40 / 12° per tick：载机加力极速 3.05~3.15，旧值 3.20 只快
        // 0.15 格/tick —— 尾追时 400 tick 寿命内最多追 60 格，超过这个距离的
        // 锁定目标永远追不上（实机「导弹打不到锁定目标」的第二半原因）。
        // 速度与转率同步提高，转弯半径保持 ~21 格不变。
        this.spawnMissile(origin, dir, target, 4.40D, 12.0F, 400, model, 0.25F);
        if (target != null) {
            this.markLock(target);
        }
        this.weaponStatus(target != null
                ? name + " ▶ " + target.getName().getString()
                : name + " 直射 · 无锁定");
    }

    private void spawnMissile(Vec3 origin, Vec3 dir, Entity target,
                              double maxSpeed, float turnRate, int maxLife, int model,
                              float decoyChance) {
        Vec3 start = origin.add(dir.scale(0.8D));
        AircraftMissileEntity missile = new AircraftMissileEntity(
                this.level(), this, start, dir, this.getDeltaMovement(), target,
                maxSpeed, turnRate, maxLife, model);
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
     * 人机（BotCombat）专用：单导弹通道（SRAM），AIM-9 弹道包线，目标显式注入。
     * 本机 {@link #aimDirection(Player)} 本来就返回机头方向，直接复用。
     */
    @Override
    public boolean botFireAam(Entity target, boolean dogfight) {
        if (this.level().isClientSide || !CombatTargets.isValid(target, this, null)
                || this.aim9Cooldown > 0 || this.aim9Left <= 0) {
            return false;
        }
        int slot = this.ammoBay.firstLoadedSlot(AmmoBayHost.Group.SRAM);
        AmmoKind kind = slot >= 0 ? this.ammoBay.kindAt(slot) : null;
        if (kind == null || !this.ammoBay.consumeSlot(slot)) {
            this.refreshAmmoCounts();
            return false;
        }
        this.aim9Cooldown = AIM9_COOLDOWN;
        float[] st = F14Stations.SLOT_STATIONS[this.ammoBay.missileIndexOf(slot)];
        Vec3 origin = this.modelToWorld(st[0], st[1], st[2]);
        this.spawnMissile(origin, this.aimDirection(null), target, 4.40D, 12.0F, 400,
                AircraftMissileEntity.modelOf(kind), 0.25F);
        return true;
    }

    /** 人机机炮：无射手（曳光广播 owner=null，与 AH-64 同款先例）。 */
    @Override
    public boolean botFireGun() {
        if (this.level().isClientSide) {
            return false;
        }
        return this.fireGunRound(null);
    }

    @Override
    public void botReleaseFlare() {
        this.releaseFlare();
    }

    /** 人机装填：格斗槽 AIM-9 + M61A1 炮弹箱，走派生缓存链同步 HUD。 */
    @Override
    public void botRearm() {
        if (this.level().isClientSide) {
            return;
        }
        for (int i = 0; i < AircraftAmmoBay.SIZE; i++) {
            AmmoBayHost.Group g = this.ammoBay.groupAt(i);
            if (g == AmmoBayHost.Group.SRAM) {
                this.ammoBay.setItem(i, new ItemStack(IcbmRegistry.AIM9_ITEM));
            } else if (g == AmmoBayHost.Group.CANNON) {
                this.ammoBay.setItem(i, new ItemStack(IcbmRegistry.CANNON_AMMO_ITEM));
            }
        }
        this.ammoBay.setChanged();
        this.refreshAmmoCounts();
    }

    @Override
    public boolean botHasAmmo() {
        return this.aim9Left > 0 || this.gunAmmo > 0;
    }

    private Vec3 aimDirection(Player shooter) {
        Vector3f nose = this.orient.transform(new Vector3f(0.0F, 0.0F, -1.0F));
        return new Vec3(nose.x, nose.y, nose.z).normalize();
    }

    // ---------------------------------------------------------------- 热诱弹
    //
    // 做法与 J20Entity 完全一致（同一套波次状态机 + FlareDecoyEntity 的被动诱饵）：
    //   J 键上升沿 → ACT_FLARE → 本类 tickServer 开启一波 3 秒连投，每 4 tick 一轮（左右各 2 枚）；
    //   投放中 / 冷却中 / 弹尽时按键被忽略；弹尽 5 秒后自动补满。
    // 唯一的机型差异是生成点：J-20 在机体中心 +0.5 格高，F-14 从尾部两侧投放，
    // 更符合「双发战机在机尾抛撒干扰弹」的观感。

    /**
     * 开启一轮热诱弹投放波：{@value #FLARE_BURST_TICKS} tick 内每
     * {@value #FLARE_BURST_INTERVAL} tick 投一轮（左右各 2 枚），共 {@value #FLARE_COUNT} 轮。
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
     * 投出一轮热诱弹（左右各 2 枚，共 4 枚），从机尾两侧向机后外侧抛出。
     *
     * <p>初速 = 载具速度 × 0.75 + 抛向 × (载具速 × 0.3 + 0.7)（{@link FlareDecoyEntity}
     * 内部的公式）；生成点额外加一个 tick 的位移，抵消服务端位置比客户端晚一 tick
     * 造成的「诱饵掉在机身后方」。
     */
    private void deployFlarePair() {
        int count = this.flareCount();
        if (count <= 0) {
            this.flareBurstRemaining = 0;
            return;
        }
        Vec3 planeVel = this.getDeltaMovement();
        double speed = planeVel.length() * 0.3D + 0.7D;
        Vector3f tail = this.orient.transform(new Vector3f(0.0F, 1.05F, 5.60F));
        Vec3 base = new Vec3(this.getX() + planeVel.x + tail.x,
                this.getY() + planeVel.y + tail.y,
                this.getZ() + planeVel.z + tail.z);
        // 每轮左右各投 2 枚（共 4 枚）：第二枚抛向更外侧、更向下，形成一小簇
        this.releaseOneFlare(base, new Vector3f(1.00F, -0.35F, 0.80F), speed);
        this.releaseOneFlare(base, new Vector3f(-1.00F, -0.35F, 0.80F), speed);
        this.releaseOneFlare(base, new Vector3f(1.20F, -0.70F, 1.10F), speed);
        this.releaseOneFlare(base, new Vector3f(-1.20F, -0.70F, 1.10F), speed);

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

    private void releaseOneFlare(Vec3 base, Vector3f localDir, double speed) {
        Vector3f world = this.orient.transform(new Vector3f(localDir));
        FlareDecoyEntity flare = new FlareDecoyEntity(this.level());
        flare.setPos(base.x, base.y, base.z);
        flare.launchFrom(this, new Vec3(world.x, world.y, world.z), speed, 8.0D);
        this.level().addFreshEntity(flare);
    }

    private Vec3 modelToWorld(double mx, double my, double mz) {
        Vector3f v = this.orient.transform(new Vector3f((float) mx, (float) my, (float) mz));
        double ox = 0.0D;
        double oy = 0.0D;
        double oz = 0.0D;
        // 服务端位置由客户端上报（滞后 1 tick ≈ 3 格），发射点需要外推一步对齐；
        // 否则高速发射的导弹出膛点在机身后方 3 格，近炸引信可能伤到载机。
        if (!this.level().isClientSide && this.getControllingPassenger() != null) {
            Vec3 vel = this.getDeltaMovement();
            ox = vel.x;
            oy = vel.y;
            oz = vel.z;
        }
        return new Vec3(this.getX() + v.x + ox, this.getY() + v.y + oy, this.getZ() + v.z + oz);
    }

    @Nullable
    private Entity acquireTarget(double coneDeg, double range, Player shooter) {
        // 座舱锁定优先：玩家按住索敌键选定的目标，只要仍在锥内且合法，就用它。
        // 否则"锁了 A 却打向更近的 B"—— 交互白做。
        if (this.seekHoldTicks > 0 && this.seekTargetId >= 0) {
            Entity locked = this.level().getEntity(this.seekTargetId);
            if (locked != null && this.isValidTarget(locked, shooter)) {
                Vec3 to = locked.getBoundingBox().getCenter()
                        .subtract(this.getBoundingBox().getCenter());
                double d = to.length();
                if (d > 1.0E-3D && d <= range) {
                    Vec3 dir = this.aimDirection(shooter);
                    double ang = Math.toDegrees(Math.acos(
                            Mth.clamp(to.scale(1.0D / d).dot(dir), -1.0D, 1.0D)));
                    if (ang <= coneDeg) {
                        return locked;
                    }
                }
            }
        }
        Vec3 from = this.getBoundingBox().getCenter();
        Vec3 dir = this.aimDirection(shooter);
        Entity best = null;
        double bestScore = Double.MAX_VALUE;
        for (Entity e : this.level().getEntities(this,
                new AABB(from, from).inflate(range), e2 -> this.isValidTarget(e2, shooter))) {
            Vec3 to = e.getBoundingBox().getCenter().subtract(from);
            double d = to.length();
            if (d > range || d < 1.0E-3D) {
                continue;
            }
            double ang = Math.toDegrees(Math.acos(
                    Mth.clamp(to.scale(1.0D / d).dot(dir), -1.0D, 1.0D)));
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

    /**
     * 发射时优先用座舱锁定目标。
     *
     * <h2>⛔ 不要再用机头锥/弹种射程复核锁（2026-11-15「锁了却打不到」根因）</h2>
     * 客户端锁定用的是<b>相机</b>方向（座舱相机带姿态补偿，且允许自由环视），
     * 而这里过去用<b>机头</b>锥 + 弹种射程复核：
     * <ul>
     *   <li>自由环视/相机滞后时，机头与相机夹角可达二三十度 → 锁被拒；</li>
     *   <li>AIM-9 射程只有 64 格，而座舱锁定距离是 220 格 —— 100 格外的锁
     *       在开火瞬间被射程检查丢掉，HUD 上明明「已锁定」，导弹却无锁直射。</li>
     * </ul>
     * 锁定合法性只保留<b>目标合法 / 距离 ≤ {@link #SEEK_RANGE} / 视线无遮挡</b>；
     * 弹种锥与射程只用于「没有座舱锁时的自动截获」兜底路径。导弹出膛后由
     * {@code AircraftMissileEntity} 自己拐向目标（允许 120° 以内的大离轴）。
     */
    @Nullable
    private Entity lockedOrAcquired(double cone, double range, Player shooter) {
        Entity locked = this.level().getEntity(this.seekTargetId);
        if (this.seekHoldTicks > 0 && this.lockCandidateValid(locked, shooter)) {
            return locked;
        }
        return this.acquireTarget(cone, range, shooter);
    }

    /** 锁定目标是否仍然合法（用于发射时复核与 HUD 显示）。 */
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

    // ---------------------------------------------------------------- 座舱锁定

    @Override
    public void applySeekLock(int targetId) {
        if (this.level().isClientSide) {
            return;
        }
        // 锁定是武器系统的一部分：有 RIO 时锁只认 RIO（网络层已按 weaponOperator 放行）。
        Player operator = this.weaponOperator() instanceof Player p ? p : null;
        Entity target = targetId < 0 ? null : this.level().getEntity(targetId);
        if (operator == null || target == null || !this.isValidTarget(target, operator)) {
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

    @Override
    public Entity seekTarget() {
        return this.seekTargetId < 0 ? null : this.level().getEntity(this.seekTargetId);
    }

    private void markLock(Entity target) {
        this.entityData.set(DATA_LOCK, target.getId());
        this.lockHoldTicks = 100;
    }

    // ---------------------------------------------------------------- 机构

    private void toggleGear() {
        // 高速锁定：空速 > 1.6 格/tick 时拒绝收放（与用户方案的「高速锁定」一致）
        if (!this.onGround() && this.flight.airspeed() > 1.60F) {
            this.status("空速过高 · 起落架锁定");
            return;
        }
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

    /** 武器相关提示：发给当前武器操作者（有 RIO 时发给后座）。 */
    private void weaponStatus(String msg) {
        if (this.weaponOperator() instanceof Player p) {
            p.displayClientMessage(Component.literal(msg), true);
        }
    }

    // ---------------------------------------------------------------- 碰撞

    /**
     * 统一碰撞管线（服务端，flight.step 之后每 tick 一次）。
     *
     * <p>与 {@link J20Entity} 同构：致命撞击 → 硬着陆 → 空中撞墙扫掠 → 实体碰撞，
     * 任何一步触发坠毁即返回。出生护盾在入口统一豁免。
     *
     * @return true = 本 tick 已坠毁
     */
    private boolean detectAndResolveCollisions(double preVy, double preH) {
        if (this.spawnGraceTicks > 0 || this.crashing) {
            return false;
        }
        // ---- 1. 致命撞击：本 tick 位移方向上的方块扫掠 ----
        Vec3 vel = this.getDeltaMovement();
        double speed = vel.length();
        if (speed >= AIR_IMPACT_MIN_SPEED) {
            Vec3 from = this.position().add(0.0D, this.getBbHeight() * 0.5D, 0.0D);
            Vec3 dir = vel.normalize();
            Vec3 to = from.add(dir.scale(speed + NOSE_REACH));
            var hit = this.level().clip(new ClipContext(from, to,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
            if (hit.getType() == HitResult.Type.BLOCK) {
                double dist = from.distanceTo(hit.getLocation());
                if (dist <= speed + NOSE_REACH) {
                    if (speed >= FATAL_IMPACT_SPEED) {
                        this.status("撞击 · 机体解体");
                        this.crash();
                        return true;
                    }
                    this.damage((float) ((speed - AIR_IMPACT_MIN_SPEED) * AIR_IMPACT_DAMAGE),
                            this.damageSources().flyIntoWall());
                }
            }
        }
        // ---- 2. 硬着陆 ----
        if (this.onGround() && this.wasOnGround) {
            double descent = -preVy;
            if (descent > HARD_LAND_SPEED) {
                this.damage((float) ((descent - HARD_LAND_SPEED) * HARD_LAND_DAMAGE * 20.0F),
                        this.damageSources().flyIntoWall());
                this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                        SoundEvents.ANVIL_LAND, SoundSource.NEUTRAL, 1.2F, 0.7F);
            }
        }
        // ---- 3. 实体碰撞 ----
        if (speed >= ENTITY_IMPACT_MIN_SPEED && this.tickCount != this.collisionScanTick) {
            this.collisionScanTick = this.tickCount;
            AABB box = this.getBoundingBox().inflate(0.4D);
            for (Entity e : this.level().getEntities(this, box,
                    ent -> ent != this && ent.isAlive()
                            && (ent instanceof AbstractAircraftEntity
                            || ent instanceof J20Entity || ent instanceof F14Entity
                            || ent instanceof F22Entity))) {
                double rel = vel.subtract(e.getDeltaMovement()).length();
                if (rel >= FATAL_ENTITY_IMPACT_SPEED) {
                    this.crash();
                    return true;
                }
                this.damage((float) ((rel - ENTITY_IMPACT_MIN_SPEED) * ENTITY_IMPACT_DAMAGE),
                        this.damageSources().flyIntoWall());
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- 损伤

    public void damage(float amount, DamageSource source) {
        if (this.level().isClientSide || this.isRemoved() || this.crashing
                || amount <= 0.0F || this.spawnGraceTicks > 0) {
            return;
        }
        this.health = Math.max(0.0F, this.health - amount);
        this.entityData.set(DATA_HEALTH, this.health);
        this.hurtTime = 10;
        if (this.health <= 0.0F) {
            this.crash();
        }
    }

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
        // 只豁免「自家导弹」的爆炸；一刀切会让 F-14 对所有导弹爆炸免疫
        // （与 J-20 同一根因，2026-11-28 修正）。
        if (source.getDirectEntity() instanceof AircraftMissileEntity missile
                && missile.ownerEntity() == this) {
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
        this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                SoundEvents.ANVIL_HIT, SoundSource.NEUTRAL, 1.0F, 1.4F);
        this.damage(amount, source);
        return true;
    }

    /**
     * 坠毁：弹射乘员 → 进入 15 秒残骸燃烧（{@link WreckFx}）→ 最终爆炸粒子并移除。
     *
     * <p>与 J-20 一致：不再立即爆炸/移除，模型保留燃烧，末段爆炸由 WreckFx
     * 在第 300 tick 统一结算。
     */
    private void crash() {
        if (this.level().isClientSide || this.isRemoved() || this.crashing) {
            return;
        }
        this.crashing = true;
        for (Entity p : List.copyOf(this.getPassengers())) {
            p.stopRiding();
            double side = (this.random.nextDouble() - 0.5D) * 0.6D;
            p.setDeltaMovement(this.getDeltaMovement().x * 0.25D + side, 0.45D,
                    this.getDeltaMovement().z * 0.25D - side);
            p.hurtMarked = true;
            if (p instanceof Player pl) {
                pl.displayClientMessage(Component.literal("机体损毁 · 强制弹射"), true);
            }
        }
        WreckFx.begin(this);
    }

    // ---------------------------------------------------------------- 同步 / 存储

    private void writeFlags() {
        int flags = 0;
        if (this.gearDown) {
            flags |= FLAG_GEAR_DOWN;
        }
        // 加力门控与 J20 完全一致：必须「按住加力键」且油门 > 0.05。
        // 旧判据是 throttle >= 0.99，而油门是跨 tick 保留的 —— 松开空格后推力仍
        // 保持满档，尾焰会一直亮着，看起来像「加力关不掉」。改后点火即亮、断油即灭。
        if (this.serverInput.has(FlightInput.ACT_AFTERBURNER) && this.flight.throttle() > 0.05F) {
            flags |= FLAG_AFTERBURNER;
        }
        this.entityData.set(DATA_FLAGS, (byte) flags);
    }

    private void syncOrientation() {
        this.entityData.set(DATA_ATTITUDE, AircraftAttitudeCodec.encode(this.orient));
    }

    /** 从同步槽反解姿态（<b>就地写入</b> {@link #orient}，不分配）。 */
    private void readSyncedAttitude() {
        AircraftAttitudeCodec.decode(this.entityData.get(DATA_ATTITUDE), this.orient);
    }

    /** 姿态 → 原版 yaw（用于命名牌 / 乘客朝向 / 摄像机）。 */
    private float computeNoseYaw(Quaternionf q) {
        Vector3f nose = q.transform(new Vector3f(0.0F, 0.0F, -1.0F));
        return (float) (Math.atan2(-nose.x, nose.z) * (180.0D / Math.PI));
    }

    private float computeNosePitch(Quaternionf q) {
        Vector3f nose = q.transform(new Vector3f(0.0F, 0.0F, -1.0F));
        return (float) (Math.atan2(nose.y, Math.hypot(nose.x, nose.z)) * (180.0D / Math.PI));
    }

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_ATTITUDE, ATTITUDE_SPAWN);
        this.entityData.define(DATA_THROTTLE, (byte) 0);
        this.entityData.define(DATA_INPUT, 0);
        this.entityData.define(DATA_ACTIONS, 0);
        this.entityData.define(DATA_FLAGS, (byte) FLAG_GEAR_DOWN);
        this.entityData.define(DATA_HEALTH, MAX_HEALTH);
        this.entityData.define(DATA_LOCK, -1);
        this.entityData.define(DATA_AIM9, 0);
        this.entityData.define(DATA_GUN_AMMO, 0);
        this.entityData.define(DATA_SWEEP, encodeSweep(FlightSpec.F14_SWEEP_MIN));
        this.entityData.define(DATA_PILOT, 0);
        this.entityData.define(DATA_FLARE_COUNT, (byte) FLARE_COUNT);
        this.entityData.define(DATA_SLOT_KINDS, 0L);
        VehicleResources.define(this.entityData, this);
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        chinese.steel.com.entity.ai.BotPilot.load(this, tag);
        this.health = tag.contains("Health") ? tag.getFloat("Health") : MAX_HEALTH;
        this.gearDown = !tag.contains("GearDown") || tag.getBoolean("GearDown");
        if (tag.contains("AmmoBay", Tag.TAG_COMPOUND)) {
            this.ammoBay.load(tag.getCompound("AmmoBay"));
        } else {
            // 旧档迁移：把整数弹药余量转成弹药舱物品（老存档不丢弹，新档走空舱）
            this.ammoBay.load(new CompoundTag());
            this.migrateLegacyAmmo(tag);
        }
        this.refreshAmmoCounts();
        this.sweepDeg = tag.contains("Sweep") ? tag.getFloat("Sweep") : FlightSpec.F14_SWEEP_MIN;
        this.spawnGraceTicks = tag.contains("SpawnGrace") ? tag.getInt("SpawnGrace") : 0;
        VehicleResources.load(this, tag);
        if (tag.contains("Qw")) {
            this.orient.set(tag.getFloat("Qx"), tag.getFloat("Qy"),
                    tag.getFloat("Qz"), tag.getFloat("Qw")).normalize();
            this.alignOrientationHistory();
        }
        this.entityData.set(DATA_HEALTH, this.health);
        this.entityData.set(DATA_SWEEP, encodeSweep(this.sweepDeg));
    }

    /**
     * 旧档迁移：把 {@code Aim9/GunAmmo} 整数余量转成弹药舱物品。
     *
     * <p>只在存档没有 {@code AmmoBay} 键时调用；新档的弹药余量本来就是从
     * 弹药舱派生的，不需要也不会走这里。机炮弹按 110 发/箱拆成部分耐久的箱子。
     */
    private void migrateLegacyAmmo(CompoundTag tag) {
        addLegacyItems(tag.contains("Aim9") ? tag.getInt("Aim9") : 0,
                IcbmRegistry.AIM9_ITEM);
        int rounds = tag.contains("GunAmmo") ? tag.getInt("GunAmmo") : 0;
        while (rounds > 0) {
            int loaded = Math.min(rounds, CannonAmmoItem.ROUNDS_PER_BOX);
            ItemStack box = new ItemStack(IcbmRegistry.CANNON_AMMO_ITEM);
            box.setDamageValue(CannonAmmoItem.ROUNDS_PER_BOX - loaded);
            if (!this.ammoBay.insert(box)) {
                break;
            }
            rounds -= loaded;
        }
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
        tag.putFloat("Health", this.health);
        tag.putBoolean("GearDown", this.gearDown);
        CompoundTag bayTag = new CompoundTag();
        this.ammoBay.save(bayTag);
        tag.put("AmmoBay", bayTag);
        // 旧键保留：只作为余量快照/诊断，读档以 AmmoBay 为准
        tag.putInt("Aim9", this.aim9Left);
        tag.putInt("GunAmmo", this.gunAmmo);
        tag.putFloat("Sweep", this.sweepDeg);
        tag.putInt("SpawnGrace", this.spawnGraceTicks);
        VehicleResources.save(this, tag);
        tag.putFloat("Qx", this.orient.x);
        tag.putFloat("Qy", this.orient.y);
        tag.putFloat("Qz", this.orient.z);
        tag.putFloat("Qw", this.orient.w);
    }

    // ---------------------------------------------------------------- 乘客 / 交互

    /**
     * 驾驶位归属以 {@link #DATA_PILOT} 为准（<b>不是</b>乘客表首位）。
     *
     * <p>双座机的关键差异：RIO 先上机、飞行员后上机时，乘客表首位是 RIO。
     * 若按首位判定，RIO 会被当成驾驶员 —— 飞控输入、相机、位置权威全部挂到他身上。
     * 归属槽由服务端维护、经 DataTracker 同步，客户端读同一个值，两侧判定一致。
     */
    @Override
    public LivingEntity getControllingPassenger() {
        int id = this.pilotId();
        if (id == 0) {
            return null;
        }
        for (Entity p : this.getPassengers()) {
            if (p.getId() == id) {
                return p instanceof LivingEntity living ? living : null;
            }
        }
        return null;
    }

    /** 双座：驾驶位（0）+ 副驾驶 / RIO（1）。 */
    private static final int SEAT_COUNT = 2;

    @Override
    protected boolean canAddPassenger(Entity passenger) {
        return this.getPassengers().size() < SEAT_COUNT;
    }

    /** 上机兜底：驾驶位空着时，第一个上机的人自动接管驾驶位（读档 / 生物爬机同款路径）。 */
    @Override
    protected void addPassenger(Entity passenger) {
        super.addPassenger(passenger);
        if (!this.level().isClientSide && this.pilotId() == 0) {
            this.setPilot(passenger);
        }
    }

    @Override
    public void removePassenger(Entity passenger) {
        super.removePassenger(passenger);
        // 驾驶位乘客离机：清空归属，避免「无人驾驶但飞控输入仍记在旧 id 上」。
        if (!this.level().isClientSide && this.pilotId() == passenger.getId()) {
            this.setPilot(null);
        } else {
            // 副驾驶离机：丢弃它可能残留的武器位，武器权当帧交还驾驶员。
            this.rioActions = 0;
        }
    }

    /** 第 {@code seat} 号座位相对机体原点的偏移（已含俯仰/滚转）。 */
    private Vec3 seatOffset(int seat) {
        Vector3f local = seat == 0 ? RIDER_SEAT : RIO_SEAT;
        Vector3f world = this.orient.transform(new Vector3f(local));
        return new Vec3(world.x, world.y, world.z);
    }

    /** 第 {@code seat} 号座位的世界坐标（上机瞄准选座用）。 */
    private Vec3 seatWorldPos(int seat) {
        Vec3 off = this.seatOffset(seat);
        return new Vec3(this.getX() + off.x, this.getY() + off.y, this.getZ() + off.z);
    }

    /**
     * 视线正对哪个座位：返回座位号，-1 = 没瞄准任何一个。
     *
     * <p>与 {@code AbstractAircraftEntity#seatUnderCrosshair} 同一套判定（点到视线
     * 射线的垂距 + 随距离放大的容差），保证「看哪个座就坐哪个座」。
     */
    private int seatUnderCrosshair(Player player) {
        Vec3 eye = player.getEyePosition();
        Vec3 dir = player.getViewVector(1.0F);
        if (dir.lengthSqr() < 1.0E-6D) {
            return -1;
        }
        dir = dir.normalize();
        double bestPerp = Double.MAX_VALUE;
        int best = -1;
        for (int i = 0; i < SEAT_COUNT; i++) {
            Vec3 to = this.seatWorldPos(i).subtract(eye);
            double along = to.dot(dir);
            if (along <= 0.0D) {
                continue;
            }
            double perp = to.subtract(dir.scale(along)).length();
            double tolerance = Math.max(0.45D, along * 0.25D);
            if (perp <= tolerance && perp < bestPerp) {
                bestPerp = perp;
                best = i;
            }
        }
        return best;
    }

    /**
     * 选座：返回要坐的座位号（0 = 驾驶位，1 = 副驾驶 / RIO），-1 = 上不了机。
     *
     * <p>优先级与 AH-64 一致：瞄准哪个座就坐哪个 → 瞄不准时驾驶位空着坐驾驶位，
     * 否则坐副驾驶位 → 想坐的座位被占就换另一个空位 → 两个都满则上不了机。
     */
    private int pickBoardingSeat(Player player) {
        boolean pilotFree = this.getControllingPassenger() == null;
        boolean coPilotFree = true;
        for (Entity p : this.getPassengers()) {
            if (!this.isPilot(p)) {
                coPilotFree = false;
                break;
            }
        }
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
     * 换座请求（鼠标滚轮，服务端权威）。
     *
     * <p>与 AH-64 同一套限制：
     * <ul>
     *   <li>只允许换到<b>空座位</b>，不做两人对调（避免多人服里「滚一下抢机」）；</li>
     *   <li><b>飞行中不能离开驾驶位</b> —— 否则 {@code getControllingPassenger()}
     *       立刻变 null，飞机会当场失去控制；地面上允许，方便先坐后座等别人来开。</li>
     * </ul>
     * 换座只改 {@link #DATA_PILOT}，不动乘客表：{@code positionRider} 每 tick
     * 按归属重算位置，下一 tick 人就落到对应座位。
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
            if (!this.onGround()) {
                this.tell(player, "飞行中不能离开驾驶位");
                return;
            }
            this.lastSeatSwitchTick = this.tickCount;
            this.setPilot(null);
            this.tell(player, "已换到副驾驶位");
            return;
        }
        this.lastSeatSwitchTick = this.tickCount;
        this.setPilot(player);
        this.tell(player, "已换到驾驶位");
    }

    private void tell(Player player, String text) {
        player.displayClientMessage(Component.literal(text), true);
    }

    /**
     * <b>落座点：随机体完整姿态变换</b>（含俯仰与滚转，不只是 yaw）。
     *
     * <h2>为什么必须覆写</h2>
     * 旧实现没有覆写本方法，走的是 {@code Entity.positionRider} 默认路径：
     * 玩家被放在<b>机体原点</b>（重心处）、并且只按 yaw 摆位。于是：
     * <ul>
     *   <li>位置上——人坐在机身中段的油箱里，而不是座舱；</li>
     *   <li>姿态上——压 60° 坡度时人<b>笔直竖着</b>，上半身横穿舱盖；</li>
     *   <li>做筋斗时人始终竖直，而机体已经翻过来。</li>
     * </ul>
     * 这里用机体四元数直接变换座位点，位置与姿态一步到位 ——
     * 渲染侧的倾角由 {@code PlayerRendererMixin} 的 F-14 分支补齐（同一个四元数源）。
     *
     * <h2>双座</h2>
     * 驾驶位用 {@link #RIDER_SEAT}（前座）、副驾驶用 {@link #RIO_SEAT}（后座）。
     * 用「是不是驾驶位」而不是「乘客表下标」决定座位：飞行员先下机、RIO 留在机上时，
     * RIO 的下标会变成 0，按下标算会把他挪到驾驶位去。
     *
     * <h2>为什么用四元数而不是 Y·X·Z 欧拉角</h2>
     * F-14 能稳定保持 90° 垂直爬升、能连续横滚 360°。欧拉角在这两个姿态下
     * 都会退化（pitch=±90° 时 yaw/roll 不可分），座位会绕着机身乱飞。
     * 四元数没有奇点，代价只是一次 {@code transform}。
     */
    @Override
    protected void positionRider(Entity passenger, Entity.MoveFunction moveFunction) {
        if (!this.hasPassenger(passenger)) {
            return;
        }
        // 复用缓冲：positionRider 每 tick 每个乘客调用一次，不能在这里分配
        Vector3f local = this.isPilot(passenger) ? RIDER_SEAT : RIO_SEAT;
        this.orient.transform(this.riderSeatScratch.set(local));
        moveFunction.accept(passenger,
                this.getX() + this.riderSeatScratch.x,
                this.getY() + this.riderSeatScratch.y,
                this.getZ() + this.riderSeatScratch.z);
    }

    /**
     * 落座高度（脚底相对机体原点）。
     *
     * <p>必须与 {@link #positionRider} 的 y 一致：原版有几条路径（船/矿车的
     * {@code getRiderPosition}、部分客户端预测）只读这个标量而不走
     * {@code positionRider}，两者不一致时会出现「上机瞬间弹一下」。
     * 两个座位的 y 相同，所以一个标量足够。
     */
    @Override
    public double getPassengersRidingOffset() {
        return RIDER_SEAT.y;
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
            if (player.isShiftKeyDown()) {
                // 蹲下右键 = 打开机载弹药舱（箱子版式容器）；空中不可操作
                if (!this.onGround()) {
                    player.displayClientMessage(Component.literal("需停在地面才能打开弹药舱"), true);
                } else if (player instanceof ServerPlayer serverPlayer) {
                    serverPlayer.openMenu(new AircraftAmmoMenu.Provider(this));
                }
                return InteractionResult.CONSUME;
            }
            int seat = this.pickBoardingSeat(player);
            if (seat < 0) {
                return InteractionResult.PASS;
            }
            // force 绕过原版 60 tick 的上机冷却（刚下机立刻再上机没反应）。
            // 空位判断上面已经做过，不会出现两人同乘。
            if (!player.startRiding(this, true)) {
                return InteractionResult.FAIL;
            }
            // addPassenger 会在驾驶位空着时把新乘员提成驾驶员；明确选副驾驶位时要撤销。
            if (seat == 0) {
                this.setPilot(player);
            } else if (this.isPilot(player)) {
                this.setPilot(null);
            }
            player.displayClientMessage(Component.literal(
                    seat == 0 ? "已入座驾驶位（前座）" : "已入座副驾驶位（后座）· 武器系统由你接管"), true);
            return InteractionResult.CONSUME;
        }
        return InteractionResult.sidedSuccess(this.level().isClientSide);
    }

    /**
     * 地面维修（旧蹲右键入口的遗留方法）。
     *
     * <p>弹药已改为从机载弹药舱手动装填：这里不再凭空补弹，只修复机体。
     */
    public boolean refill() {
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

    /**
     * 裁剪盒固定包络：后掠翼会把机翼扫到机身后方（z 从 ±7.0 收拢到 +6.25），
     * 用固定的整机尺寸而不是动态包围盒 —— 动态盒会让机翼在后掠途中被剔除。
     */
    @Override
    public AABB getBoundingBoxForCulling() {
        return new AABB(-7.2D, -0.5D, -7.2D, 7.2D, 3.8D, 7.2D)
                .move(this.getX(), this.getY(), this.getZ());
    }

    // ---------------------------------------------------------------- OBB 命中箱

    /**
     * <b>机炮/导弹用的有向命中箱</b>（卓越前线 {@code OBBEntity} 方案的本项目移植）。
     *
     * <p>原版 AABB 保持 5×2.8×5 不变（{@link #WIDTH}/{@link #HEIGHT}）：
     * 它负责飞行/滑行的物理与相机，宽了会让后掠翼在地面持续蹭墙。
     * 命中判定改用下面这组跟着机体姿态旋转的盒子：
     * <ul>
     *   <li><b>机身</b>：模型 x ±2.31、y 0.26~3.60、z ±6.90（含座舱与双垂尾，
     *       判定盒留 0.02~0.04 格余量）；</li>
     *   <li><b>左/右机翼</b>：模型 20° 展开位的机翼包围盒，绕翼根铰链随机体
     *       <b>后掠角</b>同步旋转（与 {@code F14Renderer.drawSpun} 完全同一变换）；</li>
     *   <li><b>平尾</b>：模型 x ±3.39、z 3.79~6.45 的全动平尾段（判定盒取 ±3.42）。</li>
     * </ul>
     *
     * <p>几何校验（2026-11-15，{@code tools/f14_j20_obb_coverage.py}）：F-14 全部
     * 机体/机翼/尾翼/座舱/舱门顶点 100% 落在上述盒内，机身与平尾之间的空白区不命中。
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
        // 机身（含座舱盖与双垂尾）
        out.add(localBox(q, bx, by, bz, 0.0D, 1.94D, 0.0D,
                2.33D, 1.70D, 6.90D, 0.0F));
        // 机翼：渲染层 drawSpun(wingL, +Δ) / drawSpun(wingR, −Δ)，Δ = 后掠角 − 20°
        float delta = this.sweepDeg - FlightSpec.F14_SWEEP_MIN;
        out.add(wingBox(q, bx, by, bz, -1, delta));
        out.add(wingBox(q, bx, by, bz, 1, -delta));
        // 平尾（两侧全动平尾）
        out.add(localBox(q, bx, by, bz, 0.0D, 1.365D, 5.12D,
                3.42D, 0.08D, 1.33D, 0.0F));
        return out;
    }

    /** OBB 复用列表（单线程/服务端判定用，见 {@link #getOBBs()}）。 */
    private final List<OBB> obbScratch = new java.util.ArrayList<>(4);

    /** 机翼盒：20° 展开位包围盒绕翼根铰链（{@code pivot}）在本地空间自转。 */
    private static OBB wingBox(Quaternionf body, double bx, double by, double bz,
                               int side, float localYawDeg) {
        double pivotX = side < 0 ? -1.6994D : 1.6963D;
        Quaternionf local = new Quaternionf().rotationY((float) Math.toRadians(localYawDeg));
        Vector3f rel = new Vector3f(
                (float) (side * 4.35D - pivotX),
                (float) (1.73D - 1.7298D),
                (float) (1.68D - 0.7618D));
        local.transform(rel);
        Vector3f center = new Vector3f(
                (float) (pivotX + rel.x),
                (float) (1.7298D + rel.y),
                (float) (0.7618D + rel.z));
        body.transform(center);
        return new OBB(new Vec3(bx + center.x, by + center.y, bz + center.z),
                2.65D, 0.10D, 1.41D, new Quaternionf(body).mul(local));
    }

    /**
     * 模型本地盒 → 世界 OBB。
     *
     * @param localYawDeg 额外的本地 Y 轴自转（机翼后掠用；0 = 随机体姿态）
     */
    private static OBB localBox(Quaternionf body, double bx, double by, double bz,
                                double cx, double cy, double cz,
                                double ex, double ey, double ez, float localYawDeg) {
        Quaternionf local = new Quaternionf();
        if (localYawDeg != 0.0F) {
            local.rotationY((float) Math.toRadians(localYawDeg));
        }
        Vector3f center = new Vector3f((float) cx, (float) cy, (float) cz);
        local.transform(center);
        body.transform(center);
        return new OBB(new Vec3(bx + center.x, by + center.y, bz + center.z),
                ex, ey, ez, new Quaternionf(body).mul(local));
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
        // 大型载具不参与推挤：被其他实体推动会让本地预测的位置被外力改写，
        // 表现为「贴着别的飞机滑行时机体被弹开」。
    }

    // ---------------------------------------------------------------- 位移同步（客户端权威）

    /**
     * <b>本地预测期间忽略服务端位置包</b>（除真正的强制传送）。
     *
     * <h2>为什么「瞬移」偏偏在高速转向时出现</h2>
     * 1.20.1 的 {@code ServerEntity.sendChanges} 里有一条判定：本 tick 的位移
     * 平方 ≥ 7.0（即 <b>2.646 格</b>）就改发 {@code ClientboundTeleportEntityPacket}。
     * F-14 的加力速度是 <b>2.95 格/tick</b> —— 高于阈值，于是<b>每一 tick 都收到
     * 一个 teleport 包</b>；军推 2.27 低于阈值，走普通位置包。
     *
     * <p>而 teleport 包里的坐标是「服务端本 tick step 之后」的位置，它等于
     * <b>客户端上一 tick 的位置 + 服务端自己积分的一步</b>。无条件 {@code setPos}
     * 会把机体按回去再让它自己走一遍 —— 直线飞行时这只是沿直线前后挪（观感是
     * 速度略快），<b>转弯时航迹是曲线</b>，前后两点在曲线上错开，渲染插值就在
     * 两个位置之间来回摆 ⇒ 玩家看到的就是「转完弯的一瞬间模型瞬移」。
     *
     * <p>修法：只有偏差超过 {@link PositionAuthority#FORCED_TELEPORT_MIN} 才认为是真正的强制传送
     * （{@code /tp}、维度切换、重生）。正常飞行的最大偏差是 1 tick 位移（3 格），
     * 落在阈值内被静默吸收。
     *
     * <p>⚠️ 本方法<b>不是</b>唯一的位置写入路径：{@code ClientboundMoveVehiclePacket}
     * 走的是 {@link #absMoveTo}（原版校正包），那条闸门在同一轮补上 —— 详见该方法注释。
     *
     * <p>与 {@link J20Entity#lerpTo} 的差异：J-20 无条件接受 teleport，在本条
     * 判定下同样会抖，只是它的军推极速 2.69 才刚过阈值、触发频率低。
     */
    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot,
                       int steps, boolean teleport) {
        if (this.predicting && CLIENT_AUTHORITATIVE_MOVEMENT) {
            if (teleport) {
                double dx = x - this.getX();
                double dy = y - this.getY();
                double dz = z - this.getZ();
                double d2 = dx * dx + dy * dy + dz * dz;
                if (PositionAuthority.isForcedTeleport(d2)) {
                    // 真正的强制传送：必须立即生效，否则玩家会看到飞机「拒绝被传送」
                    chinese.steel.com.IcbmMod.LOGGER.debug(
                            "[F14] 接受强制传送：偏差 {} 格", String.format("%.2f", Math.sqrt(d2)));
                    this.setPos(x, y, z);
                } else if (d2 > 36.0D) {
                    // 偏差 6 格以上：这不是「1~2 tick 的正常滞后」（正常 ≤3 格/弱网 ≤12），
                    // 说明两端真的分叉了。用 warn 级，玩家可直接在日志里看到，不必开 debug。
                    // 常见来源：predicting 未复位（客户端仍在替无人的飞机积分）、
                    // 或服务端 step 用了与客户端不同的一份输入。
                    chinese.steel.com.IcbmMod.LOGGER.warn(
                            "[F14] 客户端与服务端位置分叉 {} 格（已忽略该位置包）",
                            String.format("%.2f", Math.sqrt(d2)));
                } else if (d2 > 1.0D) {
                    chinese.steel.com.IcbmMod.LOGGER.debug(
                            "[F14] 忽略位置包：偏差 {} 格", String.format("%.2f", Math.sqrt(d2)));
                }
            }
            return;
        }
        super.lerpTo(x, y, z, yRot, xRot, 1, teleport);
    }

    /**
     * 客户端位置上报记录（服务端诊断用）。
     *
     * <p>刻意<b>不</b>存「最近两次上报的差值」：{@code absMoveTo} 的调用间隔并不恒为 1 tick
     * （原版允许同一 tick 重复、也允许隔 tick 一次），拿差值当一步位移会把偏差读数
     * 放大成「一整步」（日志里长期出现的 2~4 格假偏差）。{@link PositionAuthority.Reports}
     * 按 tick 数归一化后再外推，读数才等于真实的「服务端一步 vs 客户端一步」之差。
     */
    private final PositionAuthority.Reports reports = new PositionAuthority.Reports();

    /**
     * 位置镜像策略允许的最大上报陈旧度（tick）。
     *
     * <p>有人驾驶时服务端位置 = 客户端最近一次上报值（见 {@code tickServer} 的镜像段）。
     * 上报断流（丢包、客户端卡顿、切窗口）超过这个窗口时<b>冻结物理</b>、停在最后上报点，
     * 等下一次上报再继续 —— 绝不回到服务端自积分（那会沿着陈旧航向飞出几十格）。
     * 取 3：正常 jitter 最多晚 1~2 tick，3 tick 足够区分「抖动」与「断流」。
     */
    private static final int MIRROR_MAX_STALE = 3;

    /** 自最近一次位置上报以来的服务端 tick 数（镜像存活判据）。 */
    private int ticksSinceReport = Integer.MAX_VALUE;
    /** 本轮「上报断流」是否已经打过日志（每次恢复上报后复位）。 */
    private boolean reportGapLogged;

    /** 预测期间被丢弃的服务端定位次数（诊断：非 0 说明服务端在发位置校正包）。 */
    public int suppressedCorrections;
    /** 最近一次被丢弃的服务端定位偏差（格）；NaN = 尚未发生。 */
    public double lastSuppressedDeviation = Double.NaN;
    /** 被速率闸拒绝的客户端位置上报次数（诊断）。 */
    public int rejectedReports;
    private int lastRejectLogTick = -100;
    /** 上一次收到位置上报的 tick（被拒绝也算；速率闸按“到包间隔”算，不按有效样本）。 */
    private int lastReportArrivalTick = Integer.MIN_VALUE;

    /**
     * 服务端定位入口 —— <b>同时是客户端位置权威的最后一道闸门</b>。
     *
     * <h2>三条服务端→客户端的位置写入路径</h2>
     * <pre>
     *   ClientboundMoveEntityPacket      → lerpTo()       predicting 时丢弃 ✅
     *   ClientboundSetEntityMotionPacket → lerpMotion()   predicting 时丢弃 ✅
     *   ClientboundMoveVehiclePacket     → absMoveTo()    本方法          ✅（2026-11-08 第七轮补上）
     * </pre>
     *
     * <h2>为什么第三条必须先堵住</h2>
     * {@code ClientboundMoveVehiclePacket} 是服务端把「本次位移非法」的车辆拉回上一位置的
     * 校正包（原版 {@code handleMoveVehicle}：沿速度矢量移动后与方块相交，或残差 &gt; 0.0625 格）。
     * 它走 {@code absMoveTo}，而原版 {@code Entity.absMoveTo(DDD)} 是
     * <b>{@code setPos()} 且把 {@code xo/yo/zo} 一并改成新值</b> —— 渲染插值基准被清零，
     * 机体在<b>一帧内</b>平移「服务端位置 − 客户端位置」。
     *
     * <p>开阔空域的残差恒为 0（{@code tools/F14PositionSyncTest} 实测 230 tick 峰值 0.0000），
     * 所以真正的触发者是<b>碰撞分支</b>：机体包围盒 5.0 × 2.8 × 5.0 且<b>不随姿态旋转</b>，
     * 低空/贴地转弯时最容易扫进方块 —— 这正是用户描述的
     * <b>「转向动作完成时模型瞬移」</b>。客户端预测期间位置权威本来就在本地
     * （服务端副本 = 上一 tick 上报 + 服务端一步积分），把这份校正写回本地没有任何好处，
     * 而且客户端收到后还会把位置回传一份（原版 {@code handleMoveVehicle} 的末尾），
     * 等于位置被两头来回拽一次。
     *
     * <p>偏差 &gt; {@link PositionAuthority#FORCED_TELEPORT_MIN} 的写入仍按「真实强制传送」
     * 接受，避免 {@code /tp} 被吞掉。
     *
     * <p>覆写的是 {@code Entity} 的原方法，Loom 会正常重映射（与自定义接口方法的
     * AbstractMethodError 问题无关）。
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
            this.suppressedCorrections++;
            this.lastSuppressedDeviation = this.position().distanceTo(new Vec3(x, y, z));
            return;
        }
        // 服务端：记录上报，供位置镜像与诊断使用
        if (!this.level().isClientSide) {
            if (this.getControllingPassenger() == null) {
                // 无人：位置权威在服务端无人物理。原版 handleMoveVehicle 只采纳
                // controlling passenger 的 MoveVehicle 上报（已挡住 RIO / 已离机
                // 玩家的滞后快照），这里再挡一层直调（mixin / 其他 mod）：
                // 任何来源都不许把无人机体拽回一份滞后的客户端位置快照 ——
                // 那会在每个 tick 与无人物理的位移互相覆盖，表现为来回拉回。
                return;
            }
            // 速率闸：原版 handleMoveVehicle 只挡“每包 10 格”，高频发送仍可超速。
            // 按「最大速度 × 到包间隔 + 余量」收紧；拒绝时回发服务端位置校正。
            int gap = this.lastReportArrivalTick == Integer.MIN_VALUE ? 1
                    : Math.max(1, this.tickCount - this.lastReportArrivalTick);
            this.lastReportArrivalTick = this.tickCount;
            double dx = x - this.getX();
            double dy = y - this.getY();
            double dz = z - this.getZ();
            // 断流恢复（服务端已冻结）与碰撞回弹（vanilla 的 lastGood 校正）豁免：
            // 这两条路径的“大位移”是合法的，不能误杀。
            boolean recovering = this.ticksSinceReport > MIRROR_MAX_STALE;
            if (!recovering && !this.horizontalCollision && !this.verticalCollision
                    && !PositionAuthority.isPlausibleReport(dx, dy, dz, gap)) {
                this.rejectedReports++;
                if (this.tickCount - this.lastRejectLogTick > 40) {
                    this.lastRejectLogTick = this.tickCount;
                    chinese.steel.com.IcbmMod.LOGGER.warn(
                            "[F14] 拒绝异常位置上报：{} 格 / {} tick（累计 {} 次）",
                            String.format("%.1f", Math.sqrt(dx * dx + dy * dy + dz * dz)),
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

    /** 本地预测期间忽略服务端速度包（否则预测速度被 1 tick 旧值覆盖 → 抖动）。 */
    @Override
    public void lerpMotion(double x, double y, double z) {
        if (this.predicting) {
            return;
        }
        super.lerpMotion(x, y, z);
    }

    // ---------------------------------------------------------------- 后掠角渲染插值

    /**
     * 上一 tick 的后掠角（渲染插值用）。
     *
     * <p>同步值 {@code DATA_SWEEP} 量化为 0.25°（字节编码 {@code (deg−20)×4}），
     * 12°/秒的机构在 20 tick/s 下每 tick 走 0.6° —— 量化后是 2~3 级台阶。
     * 直接拿台阶值渲染，机翼会一跳一跳；用 partialTicks 在两级之间线性过渡才是
     * 帧率无关的连续运动（与姿态四元数的 {@code prevOrient→orient} 同一套做法）。
     */
    private float prevSweepDeg = FlightSpec.F14_SWEEP_MIN;

    /** 渲染用后掠角（度）：在上一 tick 与本 tick 之间按 {@code partialTicks} 插值。 */
    public float sweepDegAt(float partialTicks) {
        return Mth.lerp(Mth.clamp(partialTicks, 0.0F, 1.0F), this.prevSweepDeg, this.sweepDeg);
    }
}
