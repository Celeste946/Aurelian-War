package chinese.steel.com.entity.tank;

import chinese.steel.com.entity.WreckFx;
import chinese.steel.com.audio.TankAudioState;
import chinese.steel.com.net.M1A2ControlPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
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
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.UUID;

/**
 * <b>M1A2 艾布拉姆斯主战坦克</b>（可驾驶 / 履带差速 / 14 悬挂刚体物理 / 炮塔随视线 / 120mm 主炮）。
 *
 * <h2>权威模型</h2>
 * 物理、炮塔与火炮全部在<b>服务端</b>推进（{@link TankPhysics} + {@link TrackedDrive}），
 * 客户端每 tick 只上报意图（{@link M1A2ControlPayload}）并做插值渲染。
 * 水平位移走原版 {@code move(MoverType.SELF)}（方块碰撞），竖直 / 姿态由悬挂求解器负责。
 *
 * <h2>下车</h2>
 * 不实现 {@code ParkableVehicle}：Shift 由 {@code VehicleInputMode.syncVanillaShiftDismount}
 * 镜像给原版，走原版 {@code STOP_RIDING} 链路。
 */
public class M1A2Entity extends Entity implements chinese.steel.com.entity.AircraftService {

    public static final float WIDTH = 3.8F;
    public static final float HEIGHT = 3.3F;
    public static final float MAX_HEALTH = 3000.0F;

    /** 车体姿态旋转枢轴高度（模型格）：必须与物理盒中心一致，否则渲染与物理姿态分叉。 */
    public static final float TILT_PIVOT_Y = (float) TankPhysics.CENTER_OFFSET.y;
    /** 履带轮距（格）：左右履带枢轴间距。 */
    public static final double TRACK_GAUGE = 2.875D;

    // ---- 炮塔 / 火炮（ywzj m1a2.json 的 rot_info）----
    public static final float TURRET_YAW_SPEED = 1.5F;
    public static final float GUN_PITCH_SPEED = 1.5F;
    public static final float GUN_PITCH_MAX = 5.0F;
    public static final float GUN_PITCH_MIN = -13.0F;

    // ---- 主炮（ywzj weapons/cannon_120mm_*.json）----
    /** 装填间隔（tick）：20 秒。 */
    /** 装填间隔（tick）：3 秒一发（60 tick）。 */
    public static final int RELOAD_TICKS = 60;

    // ---- 燃油 / 电力（套用项目现有 VehicleResources / AircraftService 体系）----
    /** 燃油容量（mB）：与 TEL 同量级。 */
    public static final int FUEL_CAPACITY = 8_000;
    /** 电力容量（FE）：火控 / 炮塔伺服 / 观瞄。 */
    public static final int ENERGY_CAPACITY = 10_000;
    /** 行驶耗油：每 {@link #FUEL_BURN_PERIOD_TICKS} 结算一次，每次这么多 mB。 */
    private static final int FUEL_PER_BURN = 5;
    /**
     * 油耗结算节拍（tick）：4 秒。
     *
     * <p>{@code 5 mB / 4 s = 1.25 mB/s} ⇒ 满箱 8 000 mB 可连续行驶约 <b>107 分钟</b>。
     * 之所以不用「每秒 N mB」的整数口径：整数只能取 1（133 分钟）或 2（67 分钟），
     * 都偏离目标；把节拍拉长到 4 秒才能用整数表达 1.25。
     *
     * <p>⚠️ 必须是 20 的整数倍：它在 {@code tickCount % 20 == 0} 的分支里判，
     * 否则某些 tick 永远不会命中。
     */
    private static final int FUEL_BURN_PERIOD_TICKS = 80;
    /** 怠速每秒耗电（FE）：火控待机。 */
    private static final int ENERGY_PER_SECOND_IDLE = 1;
    /** 炮塔回转 / 火炮俯仰时每秒额外耗电（FE）。 */
    private static final int ENERGY_PER_SECOND_SLEW = 2;
    /** 炮口相对火炮枢轴的前伸量（格）：枢轴 z = −1.425，炮口 z = −5.8。 */
    public static final double MUZZLE_FORWARD = 4.375D;
    /** 出膛散布（度）：稳像火控，远距离基本指哪打哪。 */
    public static final float SHELL_SPREAD_DEG = 0.35F;
    /** 后坐系数（ywzj 武器数据的 recoil）。 */
    public static final float SHELL_RECOIL = 1.0F;

    // ---- 武器模式 / 并列机枪 / 弹药架 ----
    /** 武器模式：主炮。 */
    public static final byte WEAPON_MAIN_GUN = 0;
    /** 武器模式：12.7mm 并列机枪。 */
    public static final byte WEAPON_COAX_MG = 1;
    /** 机枪射击间隔（tick）：2 tick 一发 = 600 发/分。 */
    public static final int MG_FIRE_INTERVAL = 2;
    /** 机枪出膛散布（度）：比主炮散得多，远距离压制用。 */
    public static final float MG_SPREAD_DEG = 0.9F;
    /** 机枪热量上限（点）。 */
    public static final int MG_HEAT_MAX = 100;
    /** 每发机枪弹增加的热量：连射 25 发（约 2.5 秒）打满。 */
    public static final int MG_HEAT_PER_SHOT = 4;
    /** 每 tick 冷却的热量（未在开火时）。 */
    public static final int MG_HEAT_COOL_PER_TICK = 1;
    /** 过热后必须降到这个热量才恢复射击（留滞回区间，避免在阈值上抖动）。 */
    public static final int MG_HEAT_RESUME = 35;
    /** 机枪声重播间隔（tick）：600 发/分逐发播会叠成噪音墙，整段素材按 0.5 s 重播。 */
    private static final int MG_SOUND_INTERVAL = 10;
    /** 弹药架格数：3 行 × 9 列，正好是原版 3 行箱子的版式。 */
    public static final int AMMO_RACK_SLOTS = 27;
    /** 出厂备弹：主炮 42 发（16+16+10）。 */
    private static final int DEFAULT_SHELLS = 42;
    /** 出厂备弹：机枪 1200 发 = 6 条弹链。 */
    private static final int DEFAULT_MG_BELTS = 6;
    /**
     * <b>并列机枪枪口（模型空间）</b> = {@code Cupola_MG} 炮管前端面中心。
     *
     * <p>数值直接取自烘焙网格（{@code entity/m1a2_mesh.json}）：
     * 该部件 bbox 为 x[0.500,0.925] / y[2.725,2.962] / z[−0.200,0.775]，
     * z 最小的端面 = x[0.625,0.675]、y[2.888,2.938]（0.05 见方的管口截面），
     * 中心即 (0.65, 2.9125, −0.20)。管口朝 −Z（车头方向）。
     *
     * <p>⚠️ 这台坦克的「并列机枪」在模型里没有独立几何 —— 唯一的机枪件就是
     * 车长指挥塔上的 {@code Cupola_MG}，所以炮口焰与弹丸起点都落在它上面。
     */
    public static final Vec3 COAX_MUZZLE = new Vec3(0.65D, 2.9125D, -0.20D);

    /** 炮塔枢轴 / 火炮枢轴（模型空间，来自烘焙）。 */
    public static final Vec3 TURRET_PIVOT = new Vec3(0.0D, 1.575D, 0.5D);
    public static final Vec3 GUN_PIVOT = new Vec3(0.0D, 2.025D, -1.425D);
    /**
     * 驾驶员座位（模型空间）：<b>车体正中、车体内部</b>。
     *
     * <p>玩家模型因此完全落在车体/炮塔几何内部 —— 第三人称下被不透明装甲遮住，
     * 不再从舱盖里探出半个身子。第一人称的机位另行接管（见 {@link #barrelCameraPosition}）。
     */
    private static final Vec3 SEAT = new Vec3(0.0D, 0.90D, 0.0D);

    /**
     * <b>第三人称玩家模型的额外下沉量（格）</b> —— 纯渲染偏移，不移动实体。
     *
     * <p>为什么不去改 {@link #SEAT}：第三人称相机的锚点是<b>玩家眼位</b>
     * （{@code Camera.setup} 取 {@code entity.getEyePosition}），{@code CameraMixin}
     * 对 M1A2 只改「距离」不改「锚点」。把玩家实体真的往下挪 2 格，相机会跟着
     * 沉进地面 —— 第三人称直接变成从地下往上看。
     *
     * <p>因此下沉只作用于绘制：{@code PlayerRendererMixin} 在 HEAD 里
     * {@code translate(0, −RIDER_RENDER_DROP, 0)}，hitbox / 相机 / 交互全不受影响。
     */
    public static final double RIDER_RENDER_DROP = 2.0D;

    /**
     * 第一人称机位：沿炮管轴距炮耳的距离（格）。
     *
     * <p><b>0.22 = 炮管最里端</b>：炮尾在炮耳处（z=−1.425），炮塔前装甲面在 z=−1.55，
     * 取 0.22 后机位落在 z≈−1.645 —— 刚好是「炮管从里往外的起点」，且已经越过炮塔
     * 前装甲，向前视线不会被自己的装甲挡住。
     */
    public static final double BARREL_CAM_DISTANCE = 0.22D;
    /**
     * 第一人称机位向右偏移（格）：模型 +X = 驾驶员右手侧（车长舱盖同侧）。
     *
     * <p><b>必须大于炮管半径</b>：炮管在 z=−1.65 处的截面是 x∈[−0.15, 0.15]、
     * y∈[1.875, 2.175]，机位若落在截面内会被管壁内表面糊住（画面全黑或全贴图）。
     * 0.34 = 0.15 半径 + 0.19 余量，保证相机在炮管外侧、能看见整根炮管。
     */
    public static final double BARREL_CAM_RIGHT = 0.34D;
    /** 第一人称机位向下偏移（格）：0.26 ⇒ 机位 y≈1.765，高于车体顶面 1.675，仍是「右下角」视角。 */
    public static final double BARREL_CAM_DOWN = 0.26D;

    private static final EntityDataAccessor<Float> DATA_TURRET_YAW =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_GUN_PITCH =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_ROLL =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_SPEED =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_TURN =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Integer> DATA_RELOAD =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Float> DATA_HEALTH =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Byte> DATA_HATCH =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.BYTE);
    /**
     * 车身偏航（度）。<b>独立于原版旋转包</b>：单人模式下客户端可能通过
     * {@code ServerboundMoveVehiclePacket} 把滞后的朝向回写服务端（见
     * {@link #absMoveTo} 覆写），原版旋转包也可能被载具定位包顶掉 —— 渲染器
     * 只认这一条同步槽，保证「服务端转了多少度，客户端就看到多少度」。
     */
    private static final EntityDataAccessor<Float> DATA_YAW =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.FLOAT);
    /** 燃油储量（mB）：同步槽必须由本实体类自己声明（跨类共用会撞 id）。 */
    private static final EntityDataAccessor<Integer> DATA_FUEL =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.INT);
    /** 电力储量（FE）。 */
    private static final EntityDataAccessor<Integer> DATA_ENERGY =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.INT);
    /** 武器模式（{@link #WEAPON_MAIN_GUN} / {@link #WEAPON_COAX_MG}）。 */
    private static final EntityDataAccessor<Byte> DATA_WEAPON_MODE =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.BYTE);
    /** 主炮弹种（{@code TankShellEntity.KIND_APFSDS} / {@code KIND_HEAT}）。 */
    private static final EntityDataAccessor<Byte> DATA_SHELL_KIND =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.BYTE);
    /** 主炮备弹（发）：弹药架里炮弹物品的总数，由服务端重算后同步。 */
    private static final EntityDataAccessor<Integer> DATA_SHELL_AMMO =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.INT);
    /** 机枪备弹（发）：弹药架里所有弹链的剩余发数之和。 */
    private static final EntityDataAccessor<Integer> DATA_MG_AMMO =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.INT);
    /** 机枪热量（0..{@link #MG_HEAT_MAX}）。 */
    private static final EntityDataAccessor<Integer> DATA_MG_HEAT =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.INT);
    /** 机枪过热锁（1 = 过热停火，降到 {@link #MG_HEAT_RESUME} 才解除）。 */
    private static final EntityDataAccessor<Byte> DATA_MG_OVERHEAT =
            SynchedEntityData.defineId(M1A2Entity.class, EntityDataSerializers.BYTE);

    /** 上一步的位移（悬挂求解器用它撤销本 tick 的竖直位移）。 */
    public Vec3 deltaMovementO = Vec3.ZERO;
    /** 是否参与方块碰撞（ywzj 的 {@code collision}）。 */
    public boolean collision = true;

    // ---- 音频状态（服务端：事件音的边沿检测；规格见 audio/TankAudioSpec）----
    /** 上一 tick 的车速（格/tick）：刹车边沿判据用。NaN = 无历史。 */
    private float prevSpeedForAudio = Float.NaN;
    /** 上一 tick 的引擎运行状态：启动/停车边沿判据用。 */
    private boolean engineWasRunning;

    private final TankPhysics physics;
    private final TrackedDrive drive;

    // ---- 服务端输入（客户端逐 tick 覆盖）----
    private float inputThrottle;
    private float inputSteer;
    private float inputAimYaw;
    private float inputAimPitch;
    private boolean pendingFire;
    /** 诊断：首次收到非零转向输入时打一条日志。 */
    private boolean steerInputLogged;
    /** 诊断：首次出现「有转向输入但转向速度为 0」时打一条日志。 */
    private boolean turnStallLogged;
    /** 地面保障锁定剩余 tick（加油 / 充电 / 维修期间禁止上车）。 */
    private int serviceLockTicks;

    // ---- 状态 ----
    private float turretYaw;
    private float gunPitch;
    private float roll;
    private float rollO;
    private float turretYawO;
    private float gunPitchO;
    /** 客户端车身偏航（来自 {@link #DATA_YAW}，含上一 tick 值用于插值）。 */
    private float hullYaw;
    private float hullYawO;
    private int reload;
    private boolean hatchOpen;
    private UUID ownerUuid;

    // ---- 武器模式 / 机枪 / 弹药架（服务端权威）----
    /** 弹药架：容器内容即备弹，HUD 与开火读的是同一份数据。 */
    private final net.minecraft.world.SimpleContainer ammoRack;
    private byte weaponMode = WEAPON_MAIN_GUN;
    private byte shellKind = TankShellEntity.KIND_APFSDS;
    /** 机枪扳机（客户端逐 tick 覆盖的持有型输入）。 */
    private boolean mgTrigger;
    private int mgHeat;
    private boolean mgOverheated;
    /** 距下一发机枪弹的 tick 数。 */
    private int mgCooldown;
    /** 距下一次机枪声的 tick 数。 */
    private int mgSoundCooldown;

    // ---- 客户端动画累计（仅表现）----
    private float spinPos;
    private float spinNeg;
    private float spinPosO;
    private float spinNegO;
    /** 舱盖开合进度（0 = 关闭，1 = 全开），客户端按 1.5 s 推进。 */
    private float hatchProgress;
    private float hatchProgressO;

    public M1A2Entity(EntityType<? extends M1A2Entity> type, Level level) {
        super(type, level);
        this.physics = new TankPhysics(this);
        this.drive = new TrackedDrive(this);
        this.noCulling = true;
        this.ammoRack = new net.minecraft.world.SimpleContainer(AMMO_RACK_SLOTS);
        // 容器任何改动（玩家拖入 / 拖出、开火消耗）都重算一次备弹并同步给 HUD
        this.ammoRack.addListener(container -> this.recountAmmo());
        this.fillDefaultAmmo();
    }

    public TankPhysics physics() {
        return this.physics;
    }

    public TrackedDrive drive() {
        return this.drive;
    }

    /**
     * <b>前进速度（格/tick），两侧都可安全调用</b>。
     *
     * <p>⚠️ 不要在客户端直接读 {@code drive().forwardSpeed()}：{@code TrackedDrive} 的
     * 那个字段只在服务端的 {@code tickMove()} 里赋值，客户端永远是 0 ——
     * 客户端音频/特效若读它，履带与引擎加速层会静默失效（而服务端一切正常，
     * 属于最难查的一类分叉）。客户端走同步槽 {@code DATA_SPEED}，
     * 与轮组滚动（{@code clientTick} 里同一个槽）保持同源。
     */
    public float trackSpeed() {
        return this.level() != null && this.level().isClientSide
                ? this.entityData.get(DATA_SPEED)
                : this.drive.forwardSpeed();
    }

    /**
     * <b>转向角速度（度/tick），两侧都可安全调用</b>（理由同 {@link #trackSpeed()}）。
     */
    public float trackTurnRate() {
        return this.level() != null && this.level().isClientSide
                ? this.entityData.get(DATA_TURN)
                : this.drive.turnSpeed();
    }

    // ==================== 物理 / 驱动访问器 ====================

    /** 车头方向（世界坐标，含俯仰）：模型 −Z。 */
    public Vec3 forwardDirection() {
        return this.physics.rotate(new Vec3(0.0D, 0.0D, -1.0D));
    }

    /** 车头水平方向（世界坐标）。 */
    public Vec3 horizontalForward() {
        double rad = Math.toRadians(this.getYRot());
        return new Vec3(-Math.sin(rad), 0.0D, Math.cos(rad));
    }

    public boolean hasPower() {
        // 断油 = 发动机停转：驱动链整体不出力（与 TEL 的 hasFuel 门控同一口径）
        return !WreckFx.isWrecked(this)
                && chinese.steel.com.entity.VehicleResources.hasFuel(this);
    }

    /** 悬挂功率系数：完好悬挂占比（本坦克不做悬挂损坏，恒为 1）。 */
    public float suspensionPowerScale() {
        return 1.0F;
    }

    public float getRoll() {
        return this.roll;
    }

    public void setRoll(float value) {
        this.roll = value;
        if (!this.level().isClientSide) {
            this.entityData.set(DATA_ROLL, value);
        }
    }

    /** 物理写回位置 / 姿态后刷新碰撞箱与乘员。 */
    public void refreshAfterPhysics() {
        this.setBoundingBox(this.makeBoundingBox());
        for (Entity passenger : this.getPassengers()) {
            this.positionRider(passenger, (entity, x, y, z) -> entity.setPos(x, y, z));
        }
        this.hasImpulse = true;
    }

    // ==================== tick ====================

    @Override
    public void tick() {
        super.tick();
        this.deltaMovementO = this.getDeltaMovement();
        if (WreckFx.isWrecked(this)) {
            // 变残骸 = 发动机必然停转：这里补一次停机声（正常分支在 tickAudioEvents，
            // 但残骸分支提前 return，不补就永远不响"熄火"）。
            this.playEngineStopIfRunning();
            WreckFx.tickWreck(this);
            return;
        }
        // 水平位移走原版碰撞；竖直位移由悬挂求解器接管（下一步会撤销）
        this.move(MoverType.SELF, this.getDeltaMovement());
        if (this.level().isClientSide) {
            clientTick();
        } else {
            serverTick();
        }
    }

    private void serverTick() {
        int throttle = this.inputThrottle > 0.15F ? 1 : (this.inputThrottle < -0.15F ? -1 : 0);
        int steering = this.inputSteer > 0.15F ? 1 : (this.inputSteer < -0.15F ? -1 : 0);
        if (this.getControllingPassenger() == null) {
            throttle = 0;
            steering = 0;
        } else if (this.getControllingPassenger() instanceof Player pilot
                && pilot.containerMenu != pilot.inventoryMenu) {
            // 驾驶员打开了容器（弹药架）：客户端此时不再上报输入，但持有型字段
            // （油门 / 机枪扳机）是「服务端保持上一次输入」的语义 —— 不清零的话
            // 开着弹药架时车还在跑、机枪还在连发。
            throttle = 0;
            steering = 0;
            this.mgTrigger = false;
            this.pendingFire = false;
        }
        this.physics.tick(this.drive.tickMove(throttle, steering));
        this.entityData.set(DATA_SPEED, this.drive.forwardSpeed());
        this.entityData.set(DATA_TURN, this.drive.turnSpeed());
        this.entityData.set(DATA_ROLL, this.roll);
        this.entityData.set(DATA_YAW, this.getYRot());
        if (this.serviceLockTicks > 0) {
            this.serviceLockTicks--;
        }
        // ---- 燃油 / 电力结算 ----
        // 油、电的节拍**不同**：电要按秒算（值机 + 炮塔回转），油的目标速率
        // 1.25 mB/s 在整数 API 下表达不出来（1 → 133 min、2 → 67 min 都不是 107 min），
        // 所以油用「4 秒一次、每次 5 mB」的节拍。
        if (this.tickCount % 20 == 0) {
            boolean slewing = this.getControllingPassenger() != null
                    && (Math.abs(Mth.wrapDegrees(this.inputAimYaw - this.getYRot()
                    + this.turretYaw)) > 1.0F
                    || Math.abs(-this.inputAimPitch - this.gunPitch) > 1.0F);
            chinese.steel.com.entity.VehicleResources.consumeEnergy(this,
                    ENERGY_PER_SECOND_IDLE + (slewing ? ENERGY_PER_SECOND_SLEW : 0));

            boolean moving = Math.abs(this.drive.forwardSpeed()) > 0.01F
                    || Math.abs(this.drive.turnSpeed()) > 0.01F;
            if (moving && this.tickCount % FUEL_BURN_PERIOD_TICKS == 0) {
                chinese.steel.com.entity.VehicleResources.consumeFuel(this, FUEL_PER_BURN);
            }
        }
        if (steering != 0 && this.drive.turnSpeed() == 0.0F && !this.turnStallLogged) {
            // 一次性诊断日志：有转向输入但转向速度为 0（接地/功率判据把转向吞了）
            this.turnStallLogged = true;
            chinese.steel.com.IcbmMod.LOGGER.warn(
                    "[M1A2] 有转向输入但 turnSpeed=0：hasPower={} grounded={}（id={}）",
                    this.hasPower(), this.physics.isGrounded(), this.getId());
        }

        tickTurret();
        if (this.reload > 0) {
            this.reload--;
        }
        this.entityData.set(DATA_RELOAD, this.reload);
        if (this.pendingFire) {
            this.pendingFire = false;
            // 主炮开火只在主炮模式下生效：机枪模式下 PRIMARY 是「按住连发」，
            // 由 tickMachineGun 读 mgTrigger，不走这条一次性动作。
            if (this.weaponMode == WEAPON_MAIN_GUN) {
                tryFire();
            }
        }
        tickMachineGun();
        this.tickAudioEvents();
    }

    // ==================== 武器模式 / 机枪 ====================

    /**
     * <b>机枪逐 tick 推进</b>：扳机 → 冷却 → 连发 → 过热。
     *
     * <p>热量只在「本 tick 没有开火」时下降；过热后必须降到
     * {@link #MG_HEAT_RESUME} 才解锁（滞回区间，避免在阈值上反复抖动）。
     */
    private void tickMachineGun() {
        if (this.mgCooldown > 0) {
            this.mgCooldown--;
        }
        if (this.mgSoundCooldown > 0) {
            this.mgSoundCooldown--;
        }
        boolean wantFire = this.weaponMode == WEAPON_COAX_MG
                && this.mgTrigger
                && this.getControllingPassenger() != null;
        if (this.mgOverheated && this.mgHeat <= MG_HEAT_RESUME) {
            this.mgOverheated = false;
        }
        boolean fired = false;
        if (wantFire && !this.mgOverheated && this.mgCooldown <= 0) {
            fired = tryFireMachineGun();
            if (fired) {
                this.mgCooldown = MG_FIRE_INTERVAL;
            }
        }
        if (!fired && this.mgHeat > 0) {
            this.mgHeat = Math.max(0, this.mgHeat - MG_HEAT_COOL_PER_TICK);
        }
        this.entityData.set(DATA_MG_HEAT, this.mgHeat);
        this.entityData.set(DATA_MG_OVERHEAT, (byte) (this.mgOverheated ? 1 : 0));
    }

    /**
     * 打一发机枪弹。返回是否真的打出（备弹 / 过热任一不满足都返回 false）。
     *
     * <p>与主炮同一口径：<b>开火不消耗燃油也不消耗电力</b>，只受备弹与过热限制。
     */
    private boolean tryFireMachineGun() {
        if (!(this.level() instanceof ServerLevel sl)) {
            return false;
        }
        if (this.entityData.get(DATA_MG_AMMO) <= 0) {
            return false;
        }
        if (!consumeMgRound()) {
            return false;
        }
        Vec3 dir = gunDirection();
        float spread = (float) Math.toRadians(MG_SPREAD_DEG);
        dir = dir.add(new Vec3((this.random.nextDouble() - 0.5D) * 2.0D * spread,
                        (this.random.nextDouble() - 0.5D) * 2.0D * spread,
                        (this.random.nextDouble() - 0.5D) * 2.0D * spread)
                .scale(dir.length())).normalize();
        Vec3 muzzle = coaxMuzzlePosition();
        sl.addFreshEntity(new TankMgBulletEntity(sl, this, muzzle, dir));
        // 开火不扣电（2026-12-06）：机炮只要备弹与不过热就能打。
        chinese.steel.com.net.WeaponFxBus.queueMuzzle(sl, muzzle, dir, 1.0F);
        this.mgHeat = Math.min(MG_HEAT_MAX, this.mgHeat + MG_HEAT_PER_SHOT);
        if (this.mgHeat >= MG_HEAT_MAX) {
            this.mgOverheated = true;
        }
        if (this.mgSoundCooldown <= 0) {
            this.mgSoundCooldown = MG_SOUND_INTERVAL;
            // 复用机炮连发素材：整段点射声按 0.5 s 重播，逐发播会叠成噪音墙
            //（与 F-14 / AH-64 / 1130 同一教训）。音量低于主炮，音调略高；
            // 音源类别与坦克其余音效一致（TankAudioSpec 全部用 NEUTRAL）。
            sl.playSound(null, muzzle.x, muzzle.y, muzzle.z,
                    chinese.steel.com.registry.IcbmRegistry.CANNON_FIRE,
                    net.minecraft.sounds.SoundSource.NEUTRAL, 1.1F,
                    1.22F + this.random.nextFloat() * 0.08F);
        }
        return true;
    }

    /**
     * <b>服务端事件音</b>：启动 / 停车 / 刹车三个边沿。
     *
     * <p>为什么在服务端而不是客户端：
     * <ul>
     *   <li>三者都是<b>权威状态</b>的跳变（有人上车 / 断油 / 停下），客户端只能看到
     *       同步后的近似值，判边界会晚 1~2 tick，双人游戏里还会各自播一次；</li>
     *   <li>{@code Level.playSound} 天然按距离广播，附近玩家都听得到。</li>
     * </ul>
     *
     * <p>⚠️ 刹车判据必须用 {@link TankAudioState#of} 的同一份定义（速度从
     * ≥0.12 掉到 <0.05）。若这里另写一份，就会出现"服务端播了刹车声、客户端
     * 却在引擎层显示还在跑"的分叉。
     */
    private void tickAudioEvents() {
        TankAudioState.Frame frame = TankAudioState.of(this, this.prevSpeedForAudio);
        this.prevSpeedForAudio = frame.speed;

        if (frame.engineRunning != this.engineWasRunning) {
            this.engineWasRunning = frame.engineRunning;
            this.level().playSound(null, this.getX(), this.getY() + 1.0D, this.getZ(),
                    frame.engineRunning ? chinese.steel.com.registry.IcbmRegistry.TANK_ENGINE_START
                            : chinese.steel.com.registry.IcbmRegistry.TANK_ENGINE_STOP,
                    chinese.steel.com.audio.TankAudioSpec.ENGINE_START.source,
                    frame.engineRunning
                            ? chinese.steel.com.audio.TankAudioSpec.ENGINE_START.volume()
                            : chinese.steel.com.audio.TankAudioSpec.ENGINE_STOP.volume(),
                    1.0F);
        }
        if (frame.braking) {
            this.level().playSound(null, this.getX(), this.getY() + 0.4D, this.getZ(),
                    chinese.steel.com.registry.IcbmRegistry.TANK_BRAKE,
                    chinese.steel.com.audio.TankAudioSpec.BRAKE.source,
                    chinese.steel.com.audio.TankAudioSpec.BRAKE.volume(), 1.0F);
        }
    }

    /**
     * 残骸分支专用：引擎若还在"运行"状态，补一次停机声（只响一次）。
     *
     * <p>⚠️ 必须挡掉客户端：{@code ClientLevel.playSound} 会<b>本地</b>再播一次，
     * 与服务端广播的那一次叠成双重音。{@code tick()} 的残骸分支在两侧都会进，
     * 所以这个守卫写在这里、不是依赖调用方。
     */
    private void playEngineStopIfRunning() {
        if (!this.engineWasRunning) {
            return;
        }
        this.engineWasRunning = false;
        if (this.level().isClientSide) {
            return;
        }
        this.level().playSound(null, this.getX(), this.getY() + 1.0D, this.getZ(),
                chinese.steel.com.registry.IcbmRegistry.TANK_ENGINE_STOP,
                chinese.steel.com.audio.TankAudioSpec.ENGINE_STOP.source,
                chinese.steel.com.audio.TankAudioSpec.ENGINE_STOP.volume(), 1.0F);
    }

    private void clientTick() {
        this.rollO = this.roll;
        this.turretYawO = this.turretYaw;
        this.gunPitchO = this.gunPitch;
        this.hullYawO = this.hullYaw;
        this.roll = this.entityData.get(DATA_ROLL);
        this.turretYaw = this.entityData.get(DATA_TURRET_YAW);
        this.gunPitch = this.entityData.get(DATA_GUN_PITCH);
        this.hullYaw = this.entityData.get(DATA_YAW);
        // 同步槽是唯一真源：顺带盖掉原版载具定位包可能带来的滞后朝向
        this.setYRot(this.hullYaw);
        // 轮组滚动：左右履带差速（外侧快）。按枢轴 x 符号分侧，不依赖 _L/_R 命名。
        float speed = this.entityData.get(DATA_SPEED);
        float yawRate = (float) Math.toRadians(this.entityData.get(DATA_TURN));
        double outer = speed + yawRate * TRACK_GAUGE * 0.5D;
        double inner = speed - yawRate * TRACK_GAUGE * 0.5D;
        this.spinPosO = this.spinPos;
        this.spinNegO = this.spinNeg;
        // 前进（模型 −Z）时轮子绕 +X 负向转（与模型 Move 动画 0 → −360° 同向）
        this.spinPos -= (float) (inner / TankPhysics.WHEEL_RADIUS);
        this.spinNeg -= (float) (outer / TankPhysics.WHEEL_RADIUS);
        // 物理盒也要在客户端刷新，渲染器的姿态插值与碰撞箱都依赖它
        this.physics.body().update(this.position(), TankPhysics.CENTER_OFFSET,
                this.physics.bodyRotation());
        // 舱盖：1.5 s（30 tick）开 / 合
        this.hatchProgressO = this.hatchProgress;
        boolean wantOpen = this.entityData.get(DATA_HATCH) != 0;
        this.hatchProgress = Mth.clamp(
                this.hatchProgress + (wantOpen ? 1.0F : -1.0F) / 30.0F, 0.0F, 1.0F);
    }

    // ==================== 炮塔 / 火炮 / 开火 ====================

    private void tickTurret() {
        boolean piloted = this.getControllingPassenger() != null;
        float targetYaw = this.turretYaw;
        float targetPitch = 0.0F;
        if (piloted) {
            // 渲染用 Y(180 − hullYaw)，模型内 Axis.YP(α) 相当于世界 yaw = hullYaw − α
            targetYaw = Mth.wrapDegrees(this.getYRot() - this.inputAimYaw);
            // 原版 xRot 正值 = 俯视；火炮俯仰正值 = 炮口上抬
            targetPitch = Mth.clamp(-this.inputAimPitch, GUN_PITCH_MIN, GUN_PITCH_MAX);
        }
        this.turretYaw = approachDegrees(this.turretYaw, targetYaw, TURRET_YAW_SPEED);
        this.gunPitch = approachDegrees(this.gunPitch, targetPitch, GUN_PITCH_SPEED);
        this.entityData.set(DATA_TURRET_YAW, this.turretYaw);
        this.entityData.set(DATA_GUN_PITCH, this.gunPitch);
    }

    private static float approachDegrees(float value, float target, float step) {
        float diff = Mth.wrapDegrees(target - value);
        if (Math.abs(diff) <= step) {
            return Mth.wrapDegrees(target);
        }
        return Mth.wrapDegrees(value + Math.copySign(step, diff));
    }

    /** 火炮指向（世界坐标，单位向量）。 */
    public Vec3 gunDirection() {
        Vector3f dir = new Vector3f(0.0F, 0.0F, -1.0F);
        new Quaternionf().rotateX((float) Math.toRadians(this.gunPitch)).transform(dir);
        new Quaternionf().rotateY((float) Math.toRadians(this.turretYaw)).transform(dir);
        this.physics.bodyRotation().transform(dir);
        return new Vec3(dir).normalize();
    }

    /**
     * <b>插值后的火炮指向</b>（HUD 准星专用）。
     *
     * <p>与渲染器同源的中间态：炮塔偏航 {@link #turretYaw(float)}、火炮俯仰
     * {@link #gunPitch(float)}、车体姿态 {@link #bodyRotation(float)} —— 准星
     * 因此贴住模型上真正的炮口朝向，不会比模型慢一帧。
     */
    public Vec3 aimDirection(float partialTicks) {
        Vector3f dir = new Vector3f(0.0F, 0.0F, -1.0F);
        new Quaternionf().rotateX((float) Math.toRadians(this.gunPitch(partialTicks)))
                .transform(dir);
        new Quaternionf().rotateY((float) Math.toRadians(this.turretYaw(partialTicks)))
                .transform(dir);
        this.bodyRotation(partialTicks).transform(dir);
        return new Vec3(dir).normalize();
    }

    /** 插值后的炮口位置（HUD 射线起点）。 */
    public Vec3 muzzlePosition(float partialTicks) {
        Vector3f local = new Vector3f(0.0F, 0.0F, -(float) MUZZLE_FORWARD);
        new Quaternionf().rotateX((float) Math.toRadians(this.gunPitch(partialTicks)))
                .transform(local);
        local.add((float) GUN_PIVOT.x, (float) GUN_PIVOT.y, (float) GUN_PIVOT.z);
        local.sub((float) TURRET_PIVOT.x, (float) TURRET_PIVOT.y, (float) TURRET_PIVOT.z);
        new Quaternionf().rotateY((float) Math.toRadians(this.turretYaw(partialTicks)))
                .transform(local);
        local.add((float) TURRET_PIVOT.x, (float) TURRET_PIVOT.y, (float) TURRET_PIVOT.z);
        this.bodyRotation(partialTicks).transform(local);
        return this.getPosition(partialTicks).add(new Vec3(local));
    }

    /** 剩余装填 tick（0 = 已就绪）。 */
    public int reloadTicks() {
        return this.entityData.get(DATA_RELOAD);
    }

    /** 装填进度 0..1（1 = 已就绪），用于准星外圈的装填弧。 */
    public float reloadProgress(float partialTicks) {
        int remaining = this.entityData.get(DATA_RELOAD);
        if (remaining <= 0) {
            return 1.0F;
        }
        return Mth.clamp(1.0F - (remaining - partialTicks) / (float) RELOAD_TICKS, 0.0F, 1.0F);
    }

    /** 炮口位置（世界坐标）。 */
    public Vec3 muzzlePosition() {
        Vector3f local = new Vector3f(0.0F, 0.0F, -(float) MUZZLE_FORWARD);
        new Quaternionf().rotateX((float) Math.toRadians(this.gunPitch)).transform(local);
        local.add((float) GUN_PIVOT.x, (float) GUN_PIVOT.y, (float) GUN_PIVOT.z);
        local.sub((float) TURRET_PIVOT.x, (float) TURRET_PIVOT.y, (float) TURRET_PIVOT.z);
        new Quaternionf().rotateY((float) Math.toRadians(this.turretYaw)).transform(local);
        local.add((float) TURRET_PIVOT.x, (float) TURRET_PIVOT.y, (float) TURRET_PIVOT.z);
        this.physics.bodyRotation().transform(local);
        return this.position().add(new Vec3(local));
    }

    private void tryFire() {
        if (this.reload > 0 || this.getControllingPassenger() == null) {
            return;
        }
        if (!(this.level() instanceof ServerLevel sl)) {
            return;
        }
        // ⚠️ 开火**不看也不扣燃油 / 电力**：断油只是发动机停转（不能行驶），
        // 击发机构与火控由炮塔自带伺服供电，资源见底也照样能打；反过来打炮
        // 也不会吃掉油表 —— 油耗只发生在行驶（见 serverTick 的燃料结算）。
        // 备弹打空 = 拒火：弹药架是唯一真源，HUD 显示的备弹数就是这里判的数
        if (this.entityData.get(DATA_SHELL_AMMO) <= 0 || !consumeShell()) {
            return;
        }
        Vec3 dir = gunDirection();
        // 出膛小锥散布
        float spread = (float) Math.toRadians(SHELL_SPREAD_DEG);
        dir = dir.add(new Vec3((this.random.nextDouble() - 0.5D) * 2.0D * spread,
                        (this.random.nextDouble() - 0.5D) * 2.0D * spread,
                        (this.random.nextDouble() - 0.5D) * 2.0D * spread)
                .scale(dir.length())).normalize();
        Vec3 muzzle = muzzlePosition();
        TankShellEntity shell = new TankShellEntity(sl, this, muzzle, dir, this.shellKind);
        sl.addFreshEntity(shell);
        // 开火不扣电（2026-12-06）：主炮只要备弹与装填就绪就能打。
        // 炮口焰走事件总线（与其它弹药同一条表现管线）
        chinese.steel.com.net.WeaponFxBus.queueMuzzle(sl, muzzle, dir, 3.0F);
        this.reload = RELOAD_TICKS;
        this.entityData.set(DATA_RELOAD, this.reload);
        this.physics.recoil(dir, SHELL_RECOIL);
        // 主炮声：从<b>炮口</b>起播，不是车体。56 格衰减 ⇒ 168 格可听，
        // 因此远处的玩家听到的是"闷响"，近处才是"炸"。pitch 微随机防止连发像机器。
        sl.playSound(null, muzzle.x, muzzle.y, muzzle.z,
                chinese.steel.com.registry.IcbmRegistry.TANK_CANNON_FIRE,
                chinese.steel.com.audio.TankAudioSpec.CANNON_FIRE.source,
                chinese.steel.com.audio.TankAudioSpec.CANNON_FIRE.volume(),
                0.96F + this.random.nextFloat() * 0.08F);
    }

    // ==================== 弹药架 ====================

    /** 弹药架容器（27 格）：容器内容即备弹，菜单直接读写这一份。 */
    public net.minecraft.world.SimpleContainer ammoRack() {
        return this.ammoRack;
    }

    /** 出厂 / 旧档升级的默认备弹：主炮 42 发 + 机枪 6 条弹链（1200 发）。 */
    private void fillDefaultAmmo() {
        // ⚠️ 不用 SimpleContainer#clearContent：1.20.1 的实现直接清空内部列表，
        // 之后 getContainerSize() 会变成 0、setItem 直接越界。逐格置空最稳。
        for (int i = 0; i < this.ammoRack.getContainerSize(); i++) {
            this.ammoRack.setItem(i, net.minecraft.world.item.ItemStack.EMPTY);
        }
        int shells = DEFAULT_SHELLS;
        int used = 0;
        for (int i = 0; i < this.ammoRack.getContainerSize() && shells > 0; i++) {
            int n = Math.min(16, shells);
            this.ammoRack.setItem(i, new net.minecraft.world.item.ItemStack(
                    chinese.steel.com.registry.IcbmRegistry.TANK_SHELL_ITEM, n));
            shells -= n;
            used = i + 1;
        }
        // 弹链从最后一格往前放，绝不覆盖前面已放的炮弹
        for (int i = 0; i < DEFAULT_MG_BELTS; i++) {
            int slot = this.ammoRack.getContainerSize() - 1 - i;
            if (slot < used) {
                break;
            }
            this.ammoRack.setItem(slot, new net.minecraft.world.item.ItemStack(
                    chinese.steel.com.registry.IcbmRegistry.TANK_MG_BELT_ITEM, 1));
        }
    }

    /**
     * 重算备弹并同步。
     *
     * <p>只在服务端做：客户端的容器内容来自菜单同步包，自己再算一遍只会在
     * 「服务端还没推新值」的那一两 tick 里把本地同步槽改成错值。
     */
    private void recountAmmo() {
        if (this.level() != null && this.level().isClientSide) {
            return;
        }
        int shells = 0;
        int rounds = 0;
        for (int i = 0; i < this.ammoRack.getContainerSize(); i++) {
            net.minecraft.world.item.ItemStack stack = this.ammoRack.getItem(i);
            if (stack.is(chinese.steel.com.registry.IcbmRegistry.TANK_SHELL_ITEM)) {
                shells += stack.getCount();
            } else if (stack.getItem() instanceof chinese.steel.com.item.TankMgBeltItem) {
                rounds += chinese.steel.com.item.TankMgBeltItem.roundsLeft(stack);
            }
        }
        this.entityData.set(DATA_SHELL_AMMO, shells);
        this.entityData.set(DATA_MG_AMMO, rounds);
    }

    /** 消耗一发主炮炮弹；弹药架里没有炮弹返回 false。 */
    private boolean consumeShell() {
        for (int i = 0; i < this.ammoRack.getContainerSize(); i++) {
            net.minecraft.world.item.ItemStack stack = this.ammoRack.getItem(i);
            if (!stack.is(chinese.steel.com.registry.IcbmRegistry.TANK_SHELL_ITEM)) {
                continue;
            }
            stack.shrink(1);
            this.ammoRack.setItem(i, stack.isEmpty()
                    ? net.minecraft.world.item.ItemStack.EMPTY : stack);
            return true;
        }
        return false;
    }

    /** 消耗一发机枪弹；当前弹链打空后自动换下一条。 */
    private boolean consumeMgRound() {
        for (int i = 0; i < this.ammoRack.getContainerSize(); i++) {
            net.minecraft.world.item.ItemStack stack = this.ammoRack.getItem(i);
            if (!(stack.getItem() instanceof chinese.steel.com.item.TankMgBeltItem)
                    || chinese.steel.com.item.TankMgBeltItem.roundsLeft(stack) <= 0) {
                continue;
            }
            if (stack.getDamageValue() + 1 >= stack.getMaxDamage()) {
                // 这条打空了：整条移除；同一格还有多条时换上一条全新的
                if (stack.getCount() <= 1) {
                    this.ammoRack.setItem(i, net.minecraft.world.item.ItemStack.EMPTY);
                } else {
                    this.ammoRack.setItem(i, new net.minecraft.world.item.ItemStack(
                            stack.getItem(), stack.getCount() - 1));
                }
            } else {
                stack.setDamageValue(stack.getDamageValue() + 1);
                this.ammoRack.setItem(i, stack);
            }
            return true;
        }
        return false;
    }

    // ==================== 武器状态访问器（HUD / 客户端输入）====================

    /** 当前武器模式（{@link #WEAPON_MAIN_GUN} / {@link #WEAPON_COAX_MG}）。 */
    public byte weaponMode() {
        return this.entityData.get(DATA_WEAPON_MODE);
    }

    /** 当前主炮弹种（{@code TankShellEntity.KIND_*}）。 */
    public byte shellKind() {
        return this.entityData.get(DATA_SHELL_KIND);
    }

    /** 主炮备弹（发）。 */
    public int shellAmmo() {
        return this.entityData.get(DATA_SHELL_AMMO);
    }

    /** 机枪备弹（发）。 */
    public int mgAmmo() {
        return this.entityData.get(DATA_MG_AMMO);
    }

    /** 机枪热量（0..{@link #MG_HEAT_MAX}）。 */
    public int mgHeat() {
        return this.entityData.get(DATA_MG_HEAT);
    }

    /** 机枪是否处于过热停火。 */
    public boolean mgOverheated() {
        return this.entityData.get(DATA_MG_OVERHEAT) != 0;
    }

    /** 机枪热量占比 0..1。 */
    public float mgHeatFraction() {
        return Mth.clamp(this.mgHeat() / (float) MG_HEAT_MAX, 0.0F, 1.0F);
    }

    /**
     * 并列机枪炮口（服务端，未插值）。
     *
     * <p>变换链 = <b>炮塔偏航（绕 {@link #TURRET_PIVOT}）→ 车体姿态</b>，
     * <b>不含火炮俯仰</b>：{@code Cupola_MG} 在渲染器里画在炮塔姿态内、不跟主炮俯仰
     * 也不吃后座（{@code M1A2Renderer} 的炮塔组），炮口位置必须与它同源。
     */
    public Vec3 coaxMuzzlePosition() {
        Vector3f local = new Vector3f((float) COAX_MUZZLE.x,
                (float) COAX_MUZZLE.y, (float) COAX_MUZZLE.z);
        local.sub((float) TURRET_PIVOT.x, (float) TURRET_PIVOT.y, (float) TURRET_PIVOT.z);
        new Quaternionf().rotateY((float) Math.toRadians(this.turretYaw)).transform(local);
        local.add((float) TURRET_PIVOT.x, (float) TURRET_PIVOT.y, (float) TURRET_PIVOT.z);
        this.physics.bodyRotation().transform(local);
        return this.position().add(new Vec3(local));
    }

    /** 并列机枪炮口（客户端插值，与渲染器同源）。 */
    public Vec3 coaxMuzzlePosition(float partialTicks) {
        Vector3f local = new Vector3f((float) COAX_MUZZLE.x,
                (float) COAX_MUZZLE.y, (float) COAX_MUZZLE.z);
        local.sub((float) TURRET_PIVOT.x, (float) TURRET_PIVOT.y, (float) TURRET_PIVOT.z);
        new Quaternionf().rotateY((float) Math.toRadians(this.turretYaw(partialTicks)))
                .transform(local);
        local.add((float) TURRET_PIVOT.x, (float) TURRET_PIVOT.y, (float) TURRET_PIVOT.z);
        this.bodyRotation(partialTicks).transform(local);
        return this.getPosition(partialTicks).add(new Vec3(local));
    }

    // ==================== 控制报文入口 ====================

    public void applyControl(M1A2ControlPayload payload) {
        this.inputThrottle = Mth.clamp(payload.throttle(), -1.0F, 1.0F);
        this.inputSteer = Mth.clamp(payload.steer(), -1.0F, 1.0F);
        this.inputAimYaw = payload.aimYaw();
        this.inputAimPitch = payload.aimPitch();
        if (this.inputSteer != 0.0F && !this.steerInputLogged) {
            // 一次性诊断日志：确认「转向输入到达服务端」，便于区分输入链路与物理链路问题
            this.steerInputLogged = true;
            chinese.steel.com.IcbmMod.LOGGER.info(
                    "[M1A2] 首次收到转向输入 steer={}（id={}）", this.inputSteer, this.getId());
        }
        if (payload.action() == M1A2ControlPayload.ACT_FIRE) {
            this.pendingFire = true;
        } else if (payload.action() == M1A2ControlPayload.ACT_HATCH) {
            this.hatchOpen = !this.hatchOpen;
            this.entityData.set(DATA_HATCH, (byte) (this.hatchOpen ? 1 : 0));
        }
        // 武器模式 / 弹种是「客户端想要什么」的绝对值，不是切换指令：
        // 滚轮连滚两格时不会因为丢包而停在中间态。取值先钳位再落槽。
        this.weaponMode = payload.weaponMode() == WEAPON_COAX_MG
                ? WEAPON_COAX_MG : WEAPON_MAIN_GUN;
        this.shellKind = payload.shellKind() == TankShellEntity.KIND_HEAT
                ? TankShellEntity.KIND_HEAT : TankShellEntity.KIND_APFSDS;
        this.entityData.set(DATA_WEAPON_MODE, this.weaponMode);
        this.entityData.set(DATA_SHELL_KIND, this.shellKind);
        this.mgTrigger = payload.mgTrigger();
    }

    // ==================== 乘员 ====================

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        // 手持燃油罐 / 储能电池右键：先加注（与 TEL / 各机型同一入口）
        if (chinese.steel.com.entity.VehicleResources.tryHandRefuel(this, player, hand)) {
            return InteractionResult.sidedSuccess(this.level().isClientSide);
        }
        if (this.level().isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (WreckFx.isWrecked(this) || this.getPassengers().size() >= 1) {
            return InteractionResult.PASS;
        }
        if (this.isServiceLocked()) {
            player.displayClientMessage(net.minecraft.network.chat.Component.translatable(
                    "entity.chinas-heavy-duty-steel-vehicles.service_lock"), true);
            return InteractionResult.FAIL;
        }
        if (player.startRiding(this, true)) {
            this.ownerUuid = player.getUUID();
            return InteractionResult.CONSUME;
        }
        return InteractionResult.PASS;
    }

    @Override
    public LivingEntity getControllingPassenger() {
        Entity first = this.getFirstPassenger();
        return first instanceof LivingEntity living ? living : null;
    }

    @Override
    protected boolean canAddPassenger(Entity passenger) {
        return this.getPassengers().isEmpty() && !this.isServiceLocked();
    }

    @Override
    protected void positionRider(Entity passenger, Entity.MoveFunction moveFunction) {
        if (!this.hasPassenger(passenger)) {
            return;
        }
        Vec3 seat = this.physics.modelToWorld(SEAT);
        moveFunction.accept(passenger, seat.x, seat.y, seat.z);
    }

    public UUID ownerUuid() {
        return this.ownerUuid;
    }

    public void setOwnerUuid(UUID uuid) {
        this.ownerUuid = uuid;
    }

    // ==================== 燃油 / 电力 / 地面保障（AircraftService）====================

    @Override
    public EntityDataAccessor<Integer> fuelData() {
        return DATA_FUEL;
    }

    @Override
    public EntityDataAccessor<Integer> energyData() {
        return DATA_ENERGY;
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
    public float serviceHealth() {
        return this.health();
    }

    @Override
    public float serviceMaxHealth() {
        return MAX_HEALTH;
    }

    @Override
    public void serviceRepair(float amount) {
        if (!this.level().isClientSide) {
            this.entityData.set(DATA_HEALTH,
                    Math.min(MAX_HEALTH, this.health() + Math.max(0.0F, amount)));
        }
    }

    @Override
    public void setServiceLock(int ticks) {
        this.serviceLockTicks = Math.max(this.serviceLockTicks, ticks);
    }

    @Override
    public boolean isServiceLocked() {
        return this.serviceLockTicks > 0;
    }

    /** 机身连接口（世界坐标）：车体侧面中段，燃油泵 / 供电方块的管道末端对接这里。 */
    @Override
    public Vec3 servicePort() {
        return new Vec3(this.getX(), this.getY() + 1.2D, this.getZ());
    }

    /** 车体半宽：管道/软管末端要推到装甲表面，而不是按战斗机机身半宽插进车体里。 */
    @Override
    public double serviceHullRadius() {
        return TankPhysics.BODY_WIDTH / 2.0D;
    }

    // ==================== 伤害 ====================

    public float health() {
        return this.entityData.get(DATA_HEALTH);
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (this.level().isClientSide || this.isInvulnerable() || WreckFx.isWrecked(this)) {
            return false;
        }
        float health = this.health() - amount;
        this.entityData.set(DATA_HEALTH, Math.max(0.0F, health));
        if (health <= 0.0F) {
            WreckFx.begin(this);
        }
        return true;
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
    protected AABB makeBoundingBox() {
        // ⚠️ Entity 构造器里就会 setPos(0,0,0) → 回调这里，此时 physics 还没初始化
        // （字段初始化在 super() 之后），必须回退到原版盒，否则生成实体直接 NPE。
        if (this.physics == null) {
            return super.makeBoundingBox();
        }
        // 无状态现算：setPos 会立刻回调这里，用缓存会拿到上一 tick 的旧盒
        return this.physics.body().worldAabb(this.position(), TankPhysics.CENTER_OFFSET,
                this.physics.bodyRotation());
    }

    @Override
    public AABB getBoundingBoxForCulling() {
        // 炮管伸出车体（炮口 z = −5.8），剔除盒必须覆盖
        return super.getBoundingBoxForCulling().inflate(2.4D, 0.6D, 2.4D);
    }

    // ==================== 渲染插值访问器 ====================

    /** 炮塔相对车体的偏航（度，模型空间）。 */
    public float turretYaw(float partialTicks) {
        return Mth.rotLerp(partialTicks, this.turretYawO, this.turretYaw);
    }

    /** 火炮俯仰（度，正值 = 炮口上抬）。 */
    public float gunPitch(float partialTicks) {
        return Mth.lerp(partialTicks, this.gunPitchO, this.gunPitch);
    }

    public float roll(float partialTicks) {
        return Mth.lerp(partialTicks, this.rollO, this.roll);
    }

    /** 车身偏航（度）：走自己的同步槽，不依赖原版旋转包 / 载具定位包。 */
    public float hullYaw(float partialTicks) {
        return Mth.rotLerp(partialTicks, this.hullYawO, this.hullYaw);
    }

    /**
     * <b>插值后的车体姿态</b>（第一人称相机专用）。
     *
     * <p>与 {@code M1A2Renderer} 完全同源：偏航取同步槽插值 {@link #hullYaw(float)}，
     * 俯仰取 {@code xRotO→xRot}，侧倾取 {@link #roll(float)}。
     *
     * <p>⛔ 相机若用未插值的 tick 值（{@code physics.bodyRotation()} 读的是
     * {@code getYRot()/getXRot()/getRoll()} 当前值），就会与「按 partialTicks 插值后
     * 绘制」的坦克模型错开最多一个 tick —— 20Hz 的物理步进在 60fps 下表现为
     * <b>第一人称里整车模型持续抖动</b>。
     */
    public Quaternionf bodyRotation(float partialTicks) {
        boolean client = this.level() != null && this.level().isClientSide;
        float yaw = client ? this.hullYaw(partialTicks) : this.getYRot();
        float pitch = Mth.lerp(partialTicks, this.xRotO, this.getXRot());
        float roll = client ? this.roll(partialTicks) : this.roll;
        return new Quaternionf()
                .rotateY((float) Math.toRadians(180.0F - yaw))
                .rotateX((float) Math.toRadians(pitch))
                .rotateZ((float) Math.toRadians(roll));
    }

    /**
     * <b>第一人称（炮管机位）世界坐标</b>：位于炮管最里端（炮尾出口），略微偏向
     * 驾驶员<b>右下</b>（{@link #BARREL_CAM_RIGHT} / {@link #BARREL_CAM_DOWN}），
     * 朝炮口方向看向外。
     *
     * <p>变换链与渲染器同源：偏移 → 炮耳 → 火炮俯仰（绕 +X）→ 炮塔偏航（绕 Y，
     * 枢轴 {@code TURRET_PIVOT}）→ 车体姿态（{@link #bodyRotation(float)}）。
     * 位置与姿态都按 {@code partialTicks} 插值，与模型绘制使用同一份中间态，
     * 因此第一人称下模型不会相对镜头抖动。
     */
    public Vec3 barrelCameraPosition(float partialTicks) {
        if (this.physics == null) {
            return this.getPosition(partialTicks);
        }
        double pitchRad = Math.toRadians(this.gunPitch(partialTicks));
        // 炮耳局部：右下偏移 + 沿炮管轴前移（炮管指向 −Z）
        Vector3f local = new Vector3f((float) BARREL_CAM_RIGHT,
                -(float) BARREL_CAM_DOWN, -(float) BARREL_CAM_DISTANCE);
        new Quaternionf().rotateX((float) pitchRad).transform(local);
        local.add((float) GUN_PIVOT.x, (float) GUN_PIVOT.y, (float) GUN_PIVOT.z);
        // 炮塔偏航：绕竖直轴（枢轴 z = TURRET_PIVOT.z），y 不受影响
        Vector3f rel = new Vector3f(local.x, 0.0F, local.z - (float) TURRET_PIVOT.z);
        new Quaternionf().rotateY((float) Math.toRadians(this.turretYaw(partialTicks)))
                .transform(rel);
        local.set(rel.x, local.y, rel.z + (float) TURRET_PIVOT.z);
        this.bodyRotation(partialTicks).transform(local);
        return this.getPosition(partialTicks).add(new Vec3(local));
    }

    /** 枢轴 x > 0 一侧（模型 +X）的轮组转角（弧度）。 */
    public float spinPositiveX(float partialTicks) {
        return Mth.lerp(partialTicks, this.spinPosO, this.spinPos);
    }

    /** 枢轴 x < 0 一侧（模型 −X）的轮组转角（弧度）。 */
    public float spinNegativeX(float partialTicks) {
        return Mth.lerp(partialTicks, this.spinNegO, this.spinNeg);
    }

    /** 距上次开火的秒数（未开过火 = 一个装填周期以上）。 */
    public float secondsSinceShot(float partialTicks) {
        int reload = this.entityData.get(DATA_RELOAD);
        return (RELOAD_TICKS - reload + partialTicks) / 20.0F;
    }

    public boolean hatchOpen() {
        return this.entityData.get(DATA_HATCH) != 0;
    }

    /** 舱盖开合进度（0 = 关闭，1 = 全开）。 */
    public float hatchProgress(float partialTicks) {
        return Mth.lerp(partialTicks, this.hatchProgressO, this.hatchProgress);
    }

    // ==================== 同步 / 存档 ====================

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_TURRET_YAW, 0.0F);
        this.entityData.define(DATA_GUN_PITCH, 0.0F);
        this.entityData.define(DATA_ROLL, 0.0F);
        this.entityData.define(DATA_SPEED, 0.0F);
        this.entityData.define(DATA_TURN, 0.0F);
        this.entityData.define(DATA_RELOAD, 0);
        this.entityData.define(DATA_HEALTH, MAX_HEALTH);
        this.entityData.define(DATA_HATCH, (byte) 0);
        this.entityData.define(DATA_YAW, 0.0F);
        this.entityData.define(DATA_WEAPON_MODE, WEAPON_MAIN_GUN);
        this.entityData.define(DATA_SHELL_KIND, TankShellEntity.KIND_APFSDS);
        this.entityData.define(DATA_SHELL_AMMO, 0);
        this.entityData.define(DATA_MG_AMMO, 0);
        this.entityData.define(DATA_MG_HEAT, 0);
        this.entityData.define(DATA_MG_OVERHEAT, (byte) 0);
        // 燃油 / 电力两个储量槽（初始满值，避免升级旧世界后直接趴窝）
        chinese.steel.com.entity.VehicleResources.define(this.entityData, this);
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        if (tag.contains("Health")) {
            this.entityData.set(DATA_HEALTH, tag.getFloat("Health"));
        }
        if (tag.hasUUID("Owner")) {
            this.ownerUuid = tag.getUUID("Owner");
        }
        this.reload = tag.getInt("Reload");
        this.entityData.set(DATA_RELOAD, this.reload);
        this.hatchOpen = tag.getBoolean("Hatch");
        this.entityData.set(DATA_HATCH, (byte) (this.hatchOpen ? 1 : 0));
        if (tag.contains("TurretYaw")) {
            this.turretYaw = tag.getFloat("TurretYaw");
            this.entityData.set(DATA_TURRET_YAW, this.turretYaw);
        }
        if (tag.contains("GunPitch")) {
            this.gunPitch = tag.getFloat("GunPitch");
            this.entityData.set(DATA_GUN_PITCH, this.gunPitch);
        }
        // 弹药架：没有该标签 = 旧档 / 新生成，出厂备弹（构造器已填，这里只需重算）
        if (tag.contains("AmmoRack")) {
            net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> items =
                    net.minecraft.core.NonNullList.withSize(AMMO_RACK_SLOTS,
                            net.minecraft.world.item.ItemStack.EMPTY);
            net.minecraft.world.ContainerHelper.loadAllItems(tag.getCompound("AmmoRack"), items);
            for (int i = 0; i < items.size(); i++) {
                this.ammoRack.setItem(i, items.get(i));
            }
        }
        this.recountAmmo();
        this.weaponMode = tag.getByte("WeaponMode") == WEAPON_COAX_MG
                ? WEAPON_COAX_MG : WEAPON_MAIN_GUN;
        this.shellKind = tag.getByte("ShellKind") == TankShellEntity.KIND_HEAT
                ? TankShellEntity.KIND_HEAT : TankShellEntity.KIND_APFSDS;
        this.entityData.set(DATA_WEAPON_MODE, this.weaponMode);
        this.entityData.set(DATA_SHELL_KIND, this.shellKind);
        this.mgHeat = Mth.clamp(tag.getInt("MgHeat"), 0, MG_HEAT_MAX);
        this.mgOverheated = tag.getBoolean("MgOverheat");
        this.entityData.set(DATA_MG_HEAT, this.mgHeat);
        this.entityData.set(DATA_MG_OVERHEAT, (byte) (this.mgOverheated ? 1 : 0));
        chinese.steel.com.entity.VehicleResources.load(this, tag);
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putFloat("Health", this.health());
        if (this.ownerUuid != null) {
            tag.putUUID("Owner", this.ownerUuid);
        }
        tag.putInt("Reload", this.reload);
        tag.putBoolean("Hatch", this.hatchOpen);
        tag.putFloat("TurretYaw", this.turretYaw);
        tag.putFloat("GunPitch", this.gunPitch);
        net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> items =
                net.minecraft.core.NonNullList.withSize(AMMO_RACK_SLOTS,
                        net.minecraft.world.item.ItemStack.EMPTY);
        for (int i = 0; i < items.size(); i++) {
            items.set(i, this.ammoRack.getItem(i));
        }
        CompoundTag rack = new CompoundTag();
        net.minecraft.world.ContainerHelper.saveAllItems(rack, items);
        tag.put("AmmoRack", rack);
        tag.putByte("WeaponMode", this.weaponMode);
        tag.putByte("ShellKind", this.shellKind);
        tag.putInt("MgHeat", this.mgHeat);
        tag.putBoolean("MgOverheat", this.mgOverheated);
        chinese.steel.com.entity.VehicleResources.save(this, tag);
    }

    @Override
    public void moveTo(double x, double y, double z, float yaw, float pitch) {
        super.moveTo(x, y, z, yaw, pitch);
        if (this.physics != null) {
            this.physics.body().update(this.position(), TankPhysics.CENTER_OFFSET,
                    this.physics.bodyRotation());
        }
    }

    /**
     * <b>服务端拒绝客户端的位置 / 朝向回写</b>（本坦克服务端权威）。
     *
     * <p>单人模式下本地玩家骑乘时，客户端可能发出 {@code ServerboundMoveVehiclePacket}，
     * 原版 {@code handleMoveVehicle} 会用 {@code absMoveTo} 把客户端的（滞后一 tick 的）
     * 位置与朝向写回服务端 —— 转向角每 tick 刚加上就被旧值覆盖，表现为「完全无法左右
     * 转向」；位置因为是同一来源的定点而看不出异常，所以只有转向失灵。
     *
     * <p>客户端侧的 {@code absMoveTo}（{@code ClientboundTeleportEntityPacket}）照常放行。
     */
    @Override
    public void absMoveTo(double x, double y, double z, float yaw, float pitch) {
        if (!this.level().isClientSide) {
            return;
        }
        super.absMoveTo(x, y, z, yaw, pitch);
    }

    @Override
    public void absMoveTo(double x, double y, double z) {
        if (!this.level().isClientSide) {
            return;
        }
        super.absMoveTo(x, y, z);
    }

    /** 生成时的落点高度修正：避免首 tick 卡进地里。 */
    public void placeAt(BlockPos pos, float yaw) {
        this.moveTo(pos.getX() + 0.5D, pos.getY() + 0.05D, pos.getZ() + 0.5D, yaw, 0.0F);
    }
}
