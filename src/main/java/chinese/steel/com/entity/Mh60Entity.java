package chinese.steel.com.entity;

import chinese.steel.com.net.AircraftControlPayload;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * MH-60M「黑鹰」运输直升机：12 座、可开合舱门、索降、悬停定高定点。
 *
 * 飞行、燃油、电力、耐久全部复用 {@link Ah64Entity}（同一套总距/姿态/阻力积分），本类只做四件事：
 * <ul>
 *   <li><b>12 座</b>：驾驶位（右座）+ 副驾驶（左座）+ 左右舱门位各 1 + 舱内 8。座位归属由服务端分配并写进一个
 *       {@code LONG} 同步槽（每位乘客 4 bit，按乘客表顺序编码），所以有人离机时其余人不会跟着换座位。
 *       右键上机时按准星指向的机体部位选座，已在机上时右键也能按准星换到空座位。</li>
 *   <li><b>舱门</b>：左 / 右独立开关，开度 0..1 同步；渲染端做 smoothstep 缓动后沿机体纵轴向后平移
 *       {@link #DOOR_SLIDE} 格。</li>
 *   <li><b>索降</b>：驾驶员一键放绳 / 收绳；<b>放绳到位后不自动下人</b> —— 服务端给驾驶员与乘员各发一条
 *       聊天栏提示，点其中的 {@code [索降]}（即 {@code /mh60 rope <L|R>}）本人才排进该舷队列
 *       （舱内乘员限本舷，驾驶舱两舷都能排），服务端权威队列一人接一人下滑（6 格/秒、间隔 0.6 秒），左右可同时。
 *       放绳到位后还要等绳索垂稳（{@value #ROPE_SETTLE_TICKS} tick）才开始放人；下滑期间服务端只搬位置，
 *       玩家视线不再被强制朝向绳索。绳长实时量到地面（≤ {@value #ROPE_MAX_LENGTH} 格），落地后**不自动收绳**（再按一次该舷键手动收），
 *       地面上的玩家潜行贴近绳端可沿绳爬回舱内自动入座。</li>
 *   <li><b>悬停定高定点</b>：按键切换，锁高度 / 水平 / 偏航，只保留 ≤ {@value #HOVER_NUDGE} 格/tick 的微调。</li>
 * </ul>
 *
 * 无武器：机炮 / 导弹 / 热诱弹 / 座舱锁定全部覆写关闭（运输机不该带攻击直升机那一套按键语义）。
 * 人机 AI 不驾驶本机型（战斗端口一律返回 false），但它仍然是人机的合法目标。
 */
public class Mh60Entity extends Ah64Entity {

    /** 碰撞箱（格）：机身最宽 ±2.97、最高 4.67；旋翼盘半径 9.35 不进碰撞箱（由旋翼打桨判定负责）。 */
    public static final float WIDTH = 6.0F;
    public static final float HEIGHT = 4.4F;

    // ---------------------------------------------------------------- 模型实测（tools/mh60_bake 输出，1:1 不缩放）
    //
    // 坐标系：Y 向上、机头 −Z、1 单位 = 1 方块；实体原点在机身包围盒水平中心、y = 最低点（机轮）。
    /** 12 个座位的模型空间坐标 {x, 脚底 y, z}。舱内座椅取模型自带的 11 个载员座椅中的 8 个
     *  （D 排中间的座椅正对门洞，留空给索降出舱）。 */
    private static final double[][] SEATS = {
            {0.770D, 0.780D, -7.120D},   // 0 驾驶位（右座；累计后移 0.6 格、降低 0.15 格）
            {-0.770D, 0.930D, -7.420D},  // 1 副驾驶（左座；后移 0.3 格：z 由 −7.720 改为 −7.420）
            {-0.705D, 0.754D, -2.015D},  // 2 左舱门位
            {0.705D, 0.754D, -2.015D},   // 3 右舱门位
            {-0.375D, 0.754D, -5.720D},  // 4 舱内 A 排左
            {0.440D, 0.754D, -5.720D},   // 5 舱内 A 排右
            {-0.705D, 0.754D, -4.140D},  // 6 舱内 B 排左
            {0.045D, 0.754D, -4.140D},   // 7 舱内 B 排中
            {0.795D, 0.754D, -4.140D},   // 8 舱内 B 排右
            {-0.705D, 0.754D, -3.412D},  // 9 舱内 C 排左
            {0.045D, 0.754D, -3.412D},   // 10 舱内 C 排中
            {0.795D, 0.754D, -3.412D},   // 11 舱内 C 排右
    };
    private static final int SEAT_COUNT = SEATS.length;
    private static final String[] SEAT_NAMES = {
            "驾驶位", "副驾驶位", "左舱门位", "右舱门位",
            "舱内 A 排左", "舱内 A 排右", "舱内 B 排左", "舱内 B 排中",
            "舱内 B 排右", "舱内 C 排左", "舱内 C 排中", "舱内 C 排右",
    };

    /** 主旋翼桨毂（桨盘中心）模型坐标：桨叶 y 4.303..4.424 的中点、桨根交叉点。 */
    private static final double ROTOR_HUB_Y = 4.364D;
    private static final double ROTOR_HUB_Z = -3.745D;
    /** 旋翼打桨判定半径（格）：桨尖 9.35，留 0.75 余量。 */
    private static final double ROTOR_STRIKE_RADIUS = 8.6D;
    /** 低于该水平速度不判打桨（格/tick）：悬停贴近山坡时不误报。 */
    private static final double ROTOR_STRIKE_MIN_SPEED = 0.20D;

    // ---------------------------------------------------------------- 舱门
    /** 左舷。 */
    public static final int SIDE_L = 0;
    /** 右舷。 */
    public static final int SIDE_R = 1;
    private static final String[] SIDE_NAMES = {"左", "右"};
    /** 开门耗时（tick）：14 tick = 0.7 秒。 */
    private static final float DOOR_TICKS = 14.0F;
    /**
     * 舱门完全打开时沿机体纵轴向后平移的距离（格）。
     *
     * 机身侧蒙皮在 z ≈ 0.90 处结束，舱门原长 2.375（z −2.651..−0.276）：后移量超过约 1.2 格，门板就会
     * 甩到侧蒙皮之外、悬在尾梁旁边。取 1.1 让门板始终贴在机身上，同时把门洞前段（绳索挂点所在的
     * z −2.14 一侧）让出来。
     */
    public static final double DOOR_SLIDE = 1.1D;

    // ---------------------------------------------------------------- 索降
    /** 绳索挂点（模型空间）：门洞前段（座舱后隔板之前）的中线、门楣下方。 */
    private static final double ROPE_X = 1.30D;
    private static final double ROPE_Y = 2.62D;
    private static final double ROPE_Z = -2.14D;
    /** 下滑者相对绳索的外侧偏移（格）：绳在身前，人贴着机身外侧。 */
    private static final double ROPE_BODY_OFFSET = 0.6D;
    /** 放绳 / 收绳速度（格/tick）。 */
    private static final float ROPE_DEPLOY_SPEED = 1.2F;
    /** 下滑速度（格/tick）：0.3 ≈ 6 格/秒。 */
    private static final double ROPE_SLIDE_SPEED = 0.30D;
    /** 两人出舱的最小间隔（tick）：12 tick = 0.6 秒。 */
    private static final int ROPE_INTERVAL = 12;
    /**
     * 放绳到位后到第一位乘员出舱的等待（tick）：10 tick = 0.5 秒。
     *
     * 「绳长数字到位」不等于「绳索已经放好」：客户端还要把绳子按新长度展开、垂稳（见 {@code Mh60RopePhysics}），
     * 这段等待让第一位乘员在绳子完全垂下后才离开舱门，不会出现「人已经开始下滑、绳头还在半空」。
     */
    private static final int ROPE_SETTLE_TICKS = 10;
    /**
     * 绳长上限（格）。取 256：运输机常见作业高度是 20~100 格，旧值 64 会让高空放绳时绳尾停在半空、
     * 人却继续往下滑（看起来就是「绳子不够长」）。真正决定绳长的是挂点到地面的实测距离，这里只是
     * 防止「下方是虚空」时算出天文数字。
     */
    private static final int ROPE_MAX_LENGTH = 256;
    /** 放绳前提：机体速度上限（格/tick）。 */
    private static final double ROPE_MAX_SPEED = 0.10D;
    /** 放绳前提：离地最小高度（格）。 */
    private static final double ROPE_MIN_ALTITUDE = 3.0D;
    /**
     * 「准星指向入座」的射线长度（格）。
     *
     * 机体全长 18.7，而服务端与客户端的交互距离只按 6×6 的碰撞箱算：站在机头前点座舱、站在机尾点舱门时，
     * 眼睛到目标座位的距离会超过默认的 3~4.5 格。这里按机体全长取，保证整机任何一段被指向时都能结算。
     */
    private static final double SEAT_AIM_RANGE = 12.0D;
    /**
     * 整机瞄准包围盒（模型坐标）：用于判断「右键射线是否真的点在机体上」。
     *
     * 碰撞箱只有 6×6×4.4，而机身长 18.7、旋翼高 6.56；这个盒只做瞄准/遮挡判定，不参与物理碰撞。
     */
    private static final AABB AIM_BODY = new AABB(-3.2D, -0.8D, -9.6D, 3.2D, 6.8D, 9.6D);
    /** 右键上机的最大距离（格）：眼睛到机体表面的射线长度。 */
    public static final double BOARD_RANGE = 5.0D;
    /** 被中止后「自由下落且不摔伤」的保护窗口（tick）。 */
    private static final int SAFE_FALL_TICKS = 120;
    /** 攀爬：站在绳端多近可以抓住绳子（水平距离，格）。 */
    private static final double CLIMB_GRAB_RADIUS = 1.4D;
    /** 攀爬：抓绳时允许的垂直范围（相对绳尾，格）。 */
    private static final double CLIMB_GRAB_ABOVE = 3.0D;
    private static final double CLIMB_GRAB_BELOW = 1.0D;

    private static final int ROPE_NONE = 0;
    private static final int ROPE_DEPLOYING = 1;
    private static final int ROPE_READY = 2;
    private static final int ROPE_RETRACTING = 3;

    // ---------------------------------------------------------------- 悬停定高定点
    /** 定高总距 = 重力 / 升力系数 = 0.06 / 0.66（与 AH-64 同一套常数）。 */
    private static final float HOVER_POWER = 0.0909F;
    /** 仪表满刻度（与 AH-64 的 DISPLAY_POWER_MAX 一致）。 */
    private static final float DISPLAY_POWER_MAX = 0.12F;
    private static final float POWER_RATE_UP = 0.006F;
    private static final float POWER_RATE_DOWN = 0.005F;
    private static final float PITCH_RATE = 2.2F;
    private static final float ROLL_RATE = 2.8F;
    /** 微调速度上限（格/tick）。 */
    private static final double HOVER_NUDGE = 0.10D;
    /** 微调加速度（格/tick²）：松杆后 0.5 秒内收敛到 0。 */
    private static final double HOVER_ACCEL = 0.02D;

    /** 换座冷却（tick）。 */
    private static final int SEAT_SWITCH_COOLDOWN = 20;

    /**
     * 第一人称眼位额外抬高（格）。
     *
     * 座位脚底 0.78 + 站立眼高 1.62 = 2.40；加 0.05 后眼位 2.45。驾驶位后移到 z = −7.12 之后，
     * 眼位已经落在风挡（z < −7.37）之后、舱顶之下，不再需要靠抬升越过玻璃。
     */
    private static final double EYE_BOOST = 0.05D;

    // ---------------------------------------------------------------- 同步槽（全部追加在本类，基类槽序不动）
    private static final EntityDataAccessor<Float> DATA_DOOR_L =
            SynchedEntityData.defineId(Mh60Entity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_DOOR_R =
            SynchedEntityData.defineId(Mh60Entity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_ROPE_L =
            SynchedEntityData.defineId(Mh60Entity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_ROPE_R =
            SynchedEntityData.defineId(Mh60Entity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> DATA_HOVER =
            SynchedEntityData.defineId(Mh60Entity.class, EntityDataSerializers.BOOLEAN);
    /** 座位归属：按乘客表顺序每位 4 bit（0..11），最多 12 位 = 48 bit。 */
    private static final EntityDataAccessor<Long> DATA_SEATS =
            SynchedEntityData.defineId(Mh60Entity.class, EntityDataSerializers.LONG);

    // ---------------------------------------------------------------- 服务端状态
    /** 舱门目标状态（true = 开）。 */
    private final boolean[] doorOpen = new boolean[2];
    /** 舱门开度 0..1（服务端推进，同步给客户端做缓动渲染）。 */
    private final float[] doorProgress = new float[2];
    /** 一侧绳索的全部状态。 */
    private static final class Rope {
        int state = ROPE_NONE;
        float length;
        final ArrayDeque<Integer> queue = new ArrayDeque<>();
        int sliderId = -1;
        /**
         * 下滑者的权威高度（世界 Y）。
         *
         * 不能只靠 {@code player.getY()} 逐 tick 减：驾驶员离机的那一 tick，基类的 {@code onPilotLeft}
         * 会把「还卡在机体包围盒里」的乘客摆到机体上方，直接用玩家坐标会让下滑者被弹上去。这里自己记账，
         * 每 tick 末尾按 {@link #reassertSliders()} 重新写回，外部任何传送都纠正不回来。
         */
        double sliderY;
        /** true = 正在沿绳**向上**攀爬回舱（sliderId 复用同一字段）。 */
        boolean sliderUp;
        int cooldown;
    }

    private final Rope[] ropes = {new Rope(), new Rope()};
    /** 座位归属（服务端，实体 id → 座位号）。读档时由 addPassenger 重新分配，不写 NBT。 */
    private final Map<Integer, Integer> seatOf = new HashMap<>();
    private boolean hoverHold;
    /**
     * 无人悬停的锚点（世界坐标）。驾驶员从绳索下机后，机体必须停在离机那一刻的高度等人，
     * 不能因为「没有驾驶员就没有人给总距」而掉下去。
     *
     * 只在服务端使用：{@code tick()} 末尾把位置钉回锚点，客户端按位置包跟随即可。
     */
    private double hoverX;
    private double hoverY;
    private double hoverZ;
    private boolean hoverAnchor;
    private int rotorStrikeCooldown;
    private int lastSeatSwitchTick = -SEAT_SWITCH_COOLDOWN;
    /** 被中止后仍在下落的玩家：实体 id → 剩余保护 tick。 */
    private final Map<Integer, Integer> safeFall = new HashMap<>();

    public Mh60Entity(EntityType<? extends Ah64Entity> type, Level level) {
        super(type, level);
    }

    public Mh60Entity(Level level) {
        this(chinese.steel.com.registry.IcbmRegistry.MH60, level);
    }

    // ---------------------------------------------------------------- 同步读取

    /** 舱门开度 0..1（未插值；渲染端自己做缓动）。 */
    public float doorProgress(int side) {
        return this.entityData.get(side == SIDE_L ? DATA_DOOR_L : DATA_DOOR_R);
    }

    /** 舱门是否已完全打开。 */
    public boolean doorFullyOpen(int side) {
        return this.doorProgress(side) >= 0.999F;
    }

    /** 当前绳长（格）；0 = 没有绳。 */
    public float ropeLength(int side) {
        return this.entityData.get(side == SIDE_L ? DATA_ROPE_L : DATA_ROPE_R);
    }

    /** 悬停定高定点是否开启。 */
    public boolean hoverHold() {
        return this.entityData.get(DATA_HOVER);
    }

    /** 绳索挂点（模型空间）。 */
    public static Vec3 ropeAnchorModel(int side) {
        return new Vec3(side == SIDE_L ? -ROPE_X : ROPE_X, ROPE_Y, ROPE_Z);
    }

    /** 绳索挂点（世界坐标）。 */
    public Vec3 ropeAnchor(int side) {
        Vec3 m = ropeAnchorModel(side);
        return this.modelToWorld(m.x, m.y, m.z);
    }

    /** 下滑者相对挂点的水平外侧偏移（世界向量）。 */
    public Vec3 ropeBodyOffset(int side) {
        return this.bodyOffset(side == SIDE_L ? -ROPE_BODY_OFFSET : ROPE_BODY_OFFSET, 0.0D, 0.0D);
    }

    /** 该座位属于哪一舷（按座位 x 的符号）。 */
    public static int seatSide(int seat) {
        return SEATS[seat][0] < 0.0D ? SIDE_L : SIDE_R;
    }

    /** 座位名（HUD / 提示用）。 */
    public static String seatName(int seat) {
        return seat >= 0 && seat < SEAT_NAMES.length ? SEAT_NAMES[seat] : "座位 " + seat;
    }

    /** 某位乘员当前坐的座位号（双端通用）。 */
    public int seatOf(Entity passenger) {
        if (this.isPilot(passenger)) {
            return 0;
        }
        if (this.level().isClientSide) {
            List<Entity> ps = this.getPassengers();
            int idx = ps.indexOf(passenger);
            if (idx < 0) {
                return 1;
            }
            long bits = this.entityData.get(DATA_SEATS);
            int seat = (int) ((bits >>> (idx * 4)) & 0xFL);
            return seat >= 0 && seat < SEAT_COUNT ? seat : Math.min(idx + 1, SEAT_COUNT - 1);
        }
        Integer seat = this.seatOf.get(passenger.getId());
        return seat != null ? seat : 1;
    }

    private long encodeSeats() {
        long bits = 0L;
        List<Entity> ps = this.getPassengers();
        for (int i = 0; i < ps.size() && i < SEAT_COUNT; i++) {
            Integer seat = this.seatOf.get(ps.get(i).getId());
            if (seat != null) {
                bits |= ((long) (seat & 0xF)) << (i * 4);
            }
        }
        return bits;
    }

    // ---------------------------------------------------------------- 座位

    // ---------------------------------------------------------------- 燃油

    /**
     * 燃油消耗：比 AH-64 省一半（运输机不该和武装直升机一个油耗）。
     *
     * 满油量沿用 AH-64 的 {@link Ah64Entity#FUEL_CAPACITY}（加油瓶的 logistics 不变），只降烧油速率：
     * 满功率约 5/秒 → 满油约 13 分钟；怠速 1/秒 → 约 66 分钟（AH-64 是 400 秒 / 30 分钟）。
     * 想再调续航就改这里的系数：续航秒数 ≈ FUEL_CAPACITY ÷ 本方法返回值。
     */
    @Override
    protected int fuelBurnPerSecond(float load) {
        return Math.max(1, Math.round(5.0F * load));
    }

    @Override
    protected int seatCount() {
        return SEAT_COUNT;
    }

    @Override
    protected Vec3 seatOffset(int seat) {
        int s = seat >= 0 && seat < SEAT_COUNT ? seat : 0;
        return this.bodyOffset(SEATS[s][0], SEATS[s][1], SEATS[s][2]);
    }

    @Override
    protected void positionRider(Entity passenger, Entity.MoveFunction moveFunction) {
        if (!this.hasPassenger(passenger)) {
            return;
        }
        Vec3 off = this.seatOffset(this.seatOf(passenger));
        moveFunction.accept(passenger,
                this.getX() + off.x,
                this.getY() + off.y,
                this.getZ() + off.z);
    }

    /**
     * 第一人称眼位：驾驶位在右座（x = +0.77），基类的眼位恒在机体中线。
     *
     * 再抬高 {@link #EYE_BOOST}：驾驶位正上方的风挡外表面在 y ≈ 2.589，不加抬升时视线会贴在玻璃内侧被整面糊住；
     * 抬升后眼位高于风挡，平视即越过玻璃（与 AH-64「眼睛 ≈ 舱盖顶」同一套做法）。
     */
    @Override
    public Vec3 cockpitEyeOffset(float partialTick, double eyeHeight) {
        return this.bodyOffset(SEATS[0][0],
                this.seatY() + eyeHeight + EYE_BOOST, -this.seatForward());
    }

    @Override
    public Vec3 cockpitEyeOffsetCurrent(double eyeHeight) {
        return this.bodyOffset(SEATS[0][0],
                this.seatY() + eyeHeight + EYE_BOOST, -this.seatForward());
    }

    @Override
    protected double seatForward() {
        return -SEATS[0][2];
    }

    @Override
    protected double seatY() {
        return SEATS[0][1];
    }

    @Override
    protected void addPassenger(Entity passenger) {
        super.addPassenger(passenger);
        if (this.level().isClientSide) {
            return;
        }
        if (!this.seatOf.containsKey(passenger.getId())) {
            this.seatOf.put(passenger.getId(),
                    this.isPilot(passenger) ? 0 : this.firstFreeSeat());
        }
    }

    @Override
    public void removePassenger(Entity passenger) {
        super.removePassenger(passenger);
        if (!this.level().isClientSide) {
            this.seatOf.remove(passenger.getId());
        }
    }

    private int firstFreeSeat() {
        Set<Integer> taken = new HashSet<>(this.seatOf.values());
        for (int s = 0; s < SEAT_COUNT; s++) {
            if (!taken.contains(s)) {
                return s;
            }
        }
        return SEAT_COUNT - 1;
    }

    /** 把某位乘员摆到指定座位（服务端）：座位表与驾驶位归属一起改。 */
    private void moveToSeat(Entity passenger, int seat) {
        int cur = this.seatOf.getOrDefault(passenger.getId(), -1);
        this.seatOf.put(passenger.getId(), seat);
        if (seat == 0) {
            this.setPilot(passenger);
        } else if (cur == 0) {
            this.setPilot(null);
        }
        // 新上机的乘员：绳已放好时补发索降提示（放绳那一刻他不在机上）
        if (cur < 0 && !this.level().isClientSide && passenger instanceof ServerPlayer sp) {
            for (int side = 0; side < 2; side++) {
                if (this.ropes[side].state == ROPE_READY && this.canRopeSide(sp, side)) {
                    this.sendRopePrompt(sp, side);
                }
            }
        }
    }

    /**
     * 上机选座（12 座版）：瞄准哪个空座位就坐哪个，否则按座位号找第一个空位（驾驶位优先）。
     *
     * 基类的 {@code tryBoard} 是双座机逻辑（已有两名乘员就拒绝上机），这里整段重写。
     */
    @Override
    protected InteractionResult tryBoard(Player player) {
        if (this.isServiceLocked()) {
            player.displayClientMessage(Component.translatable(
                    "entity.chinas-heavy-duty-steel-vehicles.service_lock"), true);
            return InteractionResult.FAIL;
        }
        // 残留乘客清理（基类同名方法是 private）：乘客表里有记录、但对方已经不在本机上。
        for (Entity p : List.copyOf(this.getPassengers())) {
            if (p.isRemoved() || p.getVehicle() != this) {
                this.removePassenger(p);
            }
        }
        // 已经坐在机上：右键瞄准哪个空座位就换到哪个座位（与 Tab/滚轮换座互补，不挤走别人）
        if (this.hasPassenger(player)) {
            return this.switchSeatByAim(player);
        }
        int seat = this.pickSeat(player);
        if (seat < 0) {
            return InteractionResult.PASS;
        }
        if (!player.startRiding(this, true)) {
            return InteractionResult.FAIL;
        }
        this.moveToSeat(player, seat);
        player.displayClientMessage(Component.literal("已入座" + seatName(seat)), true);
        return InteractionResult.CONSUME;
    }

    private int pickSeat(Player player) {
        Set<Integer> taken = new HashSet<>(this.seatOf.values());
        int aimed = this.seatUnderCrosshair(player);
        if (aimed >= 0 && aimed < SEAT_COUNT && !taken.contains(aimed)) {
            return aimed;
        }
        for (int s = 0; s < SEAT_COUNT; s++) {
            if (!taken.contains(s)) {
                return s;
            }
        }
        return -1;
    }

    // ---------------------------------------------------------------- 准星指向入座（12 座版）

    /**
     * 视线正对哪个座位：把「眼睛 → 视线」整条射线变换到机体模型坐标，再和各座位的触发盒求交
     * （对齐卓越前线的做法，见类注释）。
     *
     * 为什么不用点/面匹配：本机碰撞箱只有 6×6×4.4，而机身长 18.7 —— 座舱、A/B 排在碰撞箱之外，
     * 客户端能点到的命中点永远落在中段。这里把射线本身放进与机体一起旋转的模型空间里判定，
     * 无论玩家站在机头前、机尾后还是贴在舱门边，指哪一段就落哪一段。
     *
     * 触发盒只当候选门禁：一条射线可能先后穿过舱门与座舱两个盒子，最终取「座位锚点到视线垂距」
     * 最近的那个 —— 如果按沿射线最近取，从舱门外朝座舱瞄准会永远被中途的舱门座位截胡。
     */
    @Override
    protected int seatUnderCrosshair(Player player) {
        Vec3 eye = player.getEyePosition();
        Vec3 dir = player.getViewVector(1.0F);
        if (dir.lengthSqr() < 1.0E-8D) {
            return -1;
        }
        dir = dir.normalize();
        Vec3 localEye = this.worldToModel(eye);
        Vec3 localEnd = this.worldToModel(eye.add(dir.scale(SEAT_AIM_RANGE)));
        Vec3 localDir = localEnd.subtract(localEye);
        if (localDir.lengthSqr() < 1.0E-8D) {
            return -1;
        }
        localDir = localDir.normalize();
        // 眼睛已经在某个触发盒里（正坐在座位上／站在舱内）：退回基类的「视线垂距最近座位」，
        // 否则自己的座位会以「距离 0」永远胜出，没法瞄准邻座换位。
        for (int s = 0; s < SEAT_COUNT; s++) {
            if (this.seatAimBox(s).contains(localEye)) {
                return super.seatUnderCrosshair(player);
            }
        }
        int best = -1;
        double bestPerp = Double.MAX_VALUE;
        for (int s = 0; s < SEAT_COUNT; s++) {
            if (this.seatAimBox(s).clip(localEye, localEnd).isEmpty()) {
                continue;
            }
            // 盒子只是「候选门禁」：命中后按座位锚点到视线的垂距决胜。
            // 机体长 18.7，从舱门外朝座舱瞄准时视线会先穿过舱门座位的触发盒；
            // 若按「沿射线最近」取，就永远选不到座舱——垂距能正确落到真正对准的那个座位。
            Vec3 to = this.seatAnchorLocal(s).subtract(localEye);
            double along = to.dot(localDir);
            if (along <= 0.0D) {
                continue;
            }
            double perp = to.subtract(localDir.scale(along)).length();
            if (perp < bestPerp) {
                bestPerp = perp;
                best = s;
            }
        }
        // 触发盒都没命中（例如站在机体正下方仰头）：退回基类的垂距判定，再不行由 pickSeat 走默认空位
        return best >= 0 ? best : super.seatUnderCrosshair(player);
    }

    /** 座位锚点（模型坐标）。 */
    private Vec3 seatAnchorLocal(int seat) {
        return new Vec3(SEATS[seat][0], SEATS[seat][1], SEATS[seat][2]);
    }

    /**
     * 第 {@code seat} 号座位的瞄准触发盒（模型坐标）。
     *
     * 横向/纵向半宽按相邻座位的间距收紧（舱内相邻 0.75~0.82 格，取 0.36/0.60），避免两个座位互相抢；
     * 座舱两人间距 1.54 格，放宽到 0.70/0.90，点到风挡两侧都能坐进去。高度覆盖「坐姿脚底 → 站立视线」，
     * 从机顶或侧面瞄过来也能落到正确的座位。
     */
    private AABB seatAimBox(int seat) {
        double[] s = SEATS[seat];
        boolean cockpit = seat <= 1;
        double halfX = cockpit ? 0.70D : 0.36D;
        double halfZ = cockpit ? 0.90D : 0.60D;
        return new AABB(s[0] - halfX, s[1] - 0.25D, s[2] - halfZ,
                s[0] + halfX, s[1] + 1.55D, s[2] + halfZ);
    }

    /**
     * 世界坐标 → 机体模型坐标。
     *
     * 复用 {@link #bodyOffset} 的三根基向量做点积（旋转矩阵的逆 = 转置），不复制一套 yaw/pitch/roll
     * 公式：座位落点、渲染姿态、瞄准判定从此共用同一份坐标定义，改姿态链时不会三处漂移。
     */
    private Vec3 worldToModel(Vec3 world) {
        Vec3 d = world.subtract(new Vec3(this.getX(), this.getY(), this.getZ()));
        Vec3 bx = this.bodyOffset(1.0D, 0.0D, 0.0D);
        Vec3 by = this.bodyOffset(0.0D, 1.0D, 0.0D);
        Vec3 bz = this.bodyOffset(0.0D, 0.0D, 1.0D);
        return new Vec3(d.dot(bx), d.dot(by), d.dot(bz));
    }

    /**
     * 已在机上时右键换座：准星指向哪个空座位就换到哪个。
     *
     * 与 {@link #requestSeatSwitch}（Tab / 滚轮）同一套规则：只换空位、不挤走别人、飞行中驾驶员不能
     * 离开驾驶位，并共用换座冷却。
     */
    private InteractionResult switchSeatByAim(Player player) {
        int cur = this.seatOf(player);
        int aimed = this.seatUnderCrosshair(player);
        if (aimed < 0) {
            this.say(player, "准星没有指向座位");
            return InteractionResult.PASS;
        }
        if (aimed == cur) {
            this.say(player, "已经在" + seatName(cur));
            return InteractionResult.CONSUME;
        }
        if (this.tickCount - this.lastSeatSwitchTick < SEAT_SWITCH_COOLDOWN) {
            return InteractionResult.FAIL;
        }
        if (cur == 0 && this.isFlying()) {
            this.say(player, "飞行中不能离开驾驶位");
            return InteractionResult.FAIL;
        }
        if (this.seatOf.containsValue(aimed)) {
            this.say(player, seatName(aimed) + "已被占用");
            return InteractionResult.FAIL;
        }
        this.lastSeatSwitchTick = this.tickCount;
        this.moveToSeat(player, aimed);
        this.say(player, "已换到" + seatName(aimed));
        return InteractionResult.CONSUME;
    }

    /**
     * 视线射线打到整机包围盒的距离（格）；没指向机体返回 -1，眼睛已在机体内返回 0。
     *
     * 供客户端「右键整机任一部位」与服务端复核共用：机体判定在模型坐标里做，和座位触发盒同一套变换，
     * 不受碰撞箱只有 6×6 的限制。
     */
    public double aimRayDistance(Vec3 eye, Vec3 dir, double maxDist) {
        Vec3 localEye = this.worldToModel(eye);
        if (AIM_BODY.contains(localEye)) {
            return 0.0D;
        }
        Vec3 localEnd = this.worldToModel(eye.add(dir.scale(maxDist)));
        Vec3 hit = AIM_BODY.clip(localEye, localEnd).orElse(null);
        return hit == null ? -1.0D : hit.distanceTo(localEye);
    }

    /**
     * 客户端「准星指向入座」请求的服务端复核：必须真的看着机体、在 5 格内、且中间没有方块遮挡，
     * 否则丢弃（防作弊 / 防旧包回放）。通过后走与右键相同的一套 {@link #tryBoard}。
     */
    public void boardFromClient(Player player) {
        if (this.level().isClientSide || this.isRemoved() || player.isSpectator()
                || player.level() != this.level()) {
            return;
        }
        Vec3 eye = player.getEyePosition();
        Vec3 dir = player.getViewVector(1.0F);
        if (dir.lengthSqr() < 1.0E-8D) {
            return;
        }
        dir = dir.normalize();
        double dist = this.aimRayDistance(eye, dir, BOARD_RANGE);
        if (dist < 0.0D || dist > BOARD_RANGE) {
            return;
        }
        // 眼睛在机体内部（机上换座）时 dist = 0，没有可遮挡的区间，跳过方块裁剪
        if (dist > 0.05D) {
            Vec3 to = eye.add(dir.scale(dist));
            HitResult block = this.level().clip(new ClipContext(eye, to,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
            if (block.getType() != HitResult.Type.MISS) {
                return;
            }
        }
        // 手持燃油罐 / 电池：与 {@link #interact} 同一优先级，先加注而不是把人塞进座舱
        if (VehicleResources.tryHandRefuel(this, player, net.minecraft.world.InteractionHand.MAIN_HAND)
                || VehicleResources.tryHandRefuel(this, player,
                        net.minecraft.world.InteractionHand.OFF_HAND)) {
            return;
        }
        this.tryBoard(player);
    }

    /**
     * 换座（Tab / 滚轮，服务端权威）：轮换到下一个空座位。
     *
     * 只换空位、不对调（与 AH-64 同一条规则：不能把别人从座位上挤走）；飞行中驾驶员不能离开驾驶位。
     */
    @Override
    public void requestSeatSwitch(Player player) {
        if (this.level().isClientSide || !this.hasPassenger(player)) {
            return;
        }
        if (this.tickCount - this.lastSeatSwitchTick < SEAT_SWITCH_COOLDOWN) {
            return;
        }
        int cur = this.seatOf(player);
        if (cur == 0 && this.isFlying()) {
            this.say(player, "飞行中不能离开驾驶位");
            return;
        }
        Set<Integer> taken = new HashSet<>(this.seatOf.values());
        int next = -1;
        for (int i = 1; i <= SEAT_COUNT; i++) {
            int s = (cur + i) % SEAT_COUNT;
            if (!taken.contains(s)) {
                next = s;
                break;
            }
        }
        if (next < 0) {
            this.say(player, "没有空座位");
            return;
        }
        this.lastSeatSwitchTick = this.tickCount;
        this.moveToSeat(player, next);
        this.say(player, "已换到" + seatName(next));
    }

    private void say(Entity e, String text) {
        if (e instanceof Player p) {
            p.displayClientMessage(Component.literal(text), true);
        }
    }

    // ---------------------------------------------------------------- 武器 / 人机端口：一律关闭

    @Override
    protected void weaponTick() {
        this.tickDoors();
        this.tickHover();
        this.tickRopes();
        this.checkRotorStrike();
    }

    @Override
    protected boolean acceptsPilotFire() {
        return false;
    }

    @Override
    protected void releaseFlare() {
    }

    @Override
    public void applyGunControl(float aimYaw, float aimPitch, byte action) {
    }

    @Override
    public Entity gunner() {
        return null;
    }

    @Override
    public boolean hasGunner() {
        return false;
    }

    @Override
    public boolean isGunner(Entity e) {
        return false;
    }

    @Override
    public Entity weaponOperator() {
        return this.getControllingPassenger();
    }

    @Override
    public boolean operatesWeapons(Entity e) {
        return false;
    }

    @Override
    public void applySeekLock(int targetId) {
    }

    @Override
    public int seekTargetId() {
        return -1;
    }

    @Override
    public boolean botFireAam(Entity target, boolean dogfight) {
        return false;
    }

    @Override
    public boolean botFireGun() {
        return false;
    }

    @Override
    public void botReleaseFlare() {
    }

    @Override
    public void botRearm() {
    }

    @Override
    public boolean botHasAmmo() {
        return false;
    }

    // ---------------------------------------------------------------- 驾驶员动作

    @Override
    public void applyControl(float throttle, float steer, float collective, byte action,
                             float aimYaw, float aimPitch) {
        super.applyControl(throttle, steer, collective, action, aimYaw, aimPitch);
        if (this.level().isClientSide) {
            return;
        }
        switch (action) {
            case AircraftControlPayload.ACT_MH60_DOOR_L -> this.toggleDoor(SIDE_L);
            case AircraftControlPayload.ACT_MH60_DOOR_R -> this.toggleDoor(SIDE_R);
            case AircraftControlPayload.ACT_MH60_ROPE_L -> this.commandRope(SIDE_L);
            case AircraftControlPayload.ACT_MH60_ROPE_R -> this.commandRope(SIDE_R);
            case AircraftControlPayload.ACT_MH60_HOVER -> this.toggleHover();
            default -> {
            }
        }
    }

    private void toggleDoor(int side) {
        this.doorOpen[side] = !this.doorOpen[side];
        this.status(SIDE_NAMES[side] + "舱门" + (this.doorOpen[side] ? "打开" : "关闭"));
        if (!this.doorOpen[side] && this.ropes[side].state != ROPE_NONE) {
            this.abortRope(side, "舱门关闭，索降中止");
        }
        if (this.level() instanceof ServerLevel sl) {
            sl.playSound(null, this.getX(), this.getY() + 1.5D, this.getZ(),
                    SoundEvents.IRON_DOOR_OPEN, SoundSource.NEUTRAL, 1.2F, 0.7F);
        }
    }

    private void tickDoors() {
        float step = 1.0F / DOOR_TICKS;
        for (int s = 0; s < 2; s++) {
            float target = this.doorOpen[s] ? 1.0F : 0.0F;
            float cur = this.doorProgress[s];
            this.doorProgress[s] = cur < target
                    ? Math.min(target, cur + step)
                    : Math.max(target, cur - step);
        }
    }

    private void toggleHover() {
        if (this.hoverHold) {
            this.hoverHold = false;
            this.status("悬停定高：关闭");
            return;
        }
        if (this.getControllingPassenger() == null) {
            return;
        }
        this.hoverHold = true;
        this.status("悬停定高：开启");
    }

    /**
     * 悬停定高是机体自己的能力，不是驾驶员的：驾驶员从绳索下机后它仍继续供油 / 配平，留在空中等人。
     *
     * 无人时还会把机体钉在离机那一刻的锚点上（见 {@link #hoverAnchor}）：只靠「速度趋零」不够 ——
     * 任何一次外力、下坠速度残留或服务端无人物理的一次积分，都会让机体慢慢沉下去，玩家看到的就是
     * 「一下到地面上了」。
     *
     * 只在三种情况下退出：燃油耗尽、电力耗尽、或无人且已落地。
     */
    private void tickHover() {
        if (!this.hoverHold) {
            this.hoverAnchor = false;
            return;
        }
        if (!VehicleResources.hasFuel(this) || !VehicleResources.hasEnergy(this)) {
            this.hoverHold = false;
            this.hoverAnchor = false;
            return;
        }
        if (this.getControllingPassenger() != null || this.botAiPiloted()) {
            // 有人接手就交还控制权，锚点作废
            this.hoverAnchor = false;
            return;
        }
        if (!this.hoverAnchor) {
            this.setHoverAnchor();
        } else if (this.onSolidGround()) {
            // 无人且已经贴地：结束悬停，避免空机在地面反复离地
            this.hoverHold = false;
            this.hoverAnchor = false;
        }
    }

    /** 记录无人悬停的锚点（当前机体位置）。 */
    private void setHoverAnchor() {
        this.hoverX = this.getX();
        this.hoverY = this.getY();
        this.hoverZ = this.getZ();
        this.hoverAnchor = true;
    }

    /**
     * 悬停定高定点：锁高度 / 水平 / 偏航，只保留 ≤ {@value #HOVER_NUDGE} 格/tick 的微调。
     *
     * 位置权威仍在客户端（有人驾驶时服务端不落位移），所以本方法双端各跑一份：客户端本地预测与服务端副本读同一个
     * 同步标志，结论一致。
     */
    @Override
    protected void flightStep(float throttle, float steer, float collective) {
        if (!this.hoverHold()) {
            super.flightStep(throttle, steer, collective);
            return;
        }
        boolean crewed = this.getControllingPassenger() instanceof Player || this.botAiPiloted();
        // 无人但仍在空中：继续供油保持悬停（驾驶员可能正挂在绳上往下滑）
        boolean powered = this.hoverHold() && VehicleResources.hasFuel(this)
                && (crewed || !this.onSolidGround());
        float target = powered ? HOVER_POWER : 0.0F;
        float rate = target > this.power ? POWER_RATE_UP : POWER_RATE_DOWN;
        this.power = (float) approach(this.power, target, powered ? rate : rate * 0.6F);
        this.rpmLocal = Mth.clamp(this.power / DISPLAY_POWER_MAX, 0.0F, 1.0F);

        float authority = 0.15F + 0.85F * this.rpmLocal;
        this.pitchLocal = stepAngle(this.pitchLocal, 0.0F, PITCH_RATE * authority);
        this.rollLocal = stepAngle(this.rollLocal, 0.0F, ROLL_RATE * authority);

        // steer 正 = 左；偏航不动，只把杆量解释成同向的缓慢平移。
        Vec3 fwd = this.forwardVector();
        Vec3 right = this.rightVector();
        Vec3 want = fwd.scale(throttle * HOVER_NUDGE)
                .add(right.scale(-steer * HOVER_NUDGE));
        double wantY = this.onSolidGround() ? Math.max(0.0D, collective * HOVER_NUDGE)
                : collective * HOVER_NUDGE;
        this.velocity = new Vec3(
                approach(this.velocity.x, want.x, HOVER_ACCEL),
                approach(this.velocity.y, wantY, HOVER_ACCEL),
                approach(this.velocity.z, want.z, HOVER_ACCEL));
        this.gunYawLocal = 0.0F;
        this.gunPitchLocal = 0.0F;
    }

    // ---------------------------------------------------------------- 索降

    /**
     * 驾驶员下令：一侧放绳 / 收绳。
     *
     * 放绳**不自动下人**：绳到位后聊天栏给驾驶员与乘员各发一条可点击的索降提示
     * （{@link #promptRope}），谁点了谁才沿绳下滑（{@link #requestRope}）。
     * 绳已放好且没人抓着绳时再按一次 = 收绳（绳子不会自动回收，必须手动收）。
     */
    private void commandRope(int side) {
        Rope r = this.ropes[side];
        if (r.state == ROPE_NONE) {
            if (this.tryDeployRope(side)) {
                this.status(SIDE_NAMES[side] + "舷放绳");
            }
            return;
        }
        if (r.state == ROPE_RETRACTING) {
            return;
        }
        if (r.state == ROPE_READY && r.sliderId < 0) {
            r.state = ROPE_RETRACTING;
            this.status(SIDE_NAMES[side] + "舷收绳");
        }
    }

    /**
     * 索降确认（聊天栏点击 → {@code /mh60 rope <L|R>}）：把点击者本人排进该舷队列。
     *
     * 绳放好后不会自动下人，必须由玩家自己点提示。服务端复核：
     * - 必须在机上、未被击毁；舱内乘员（座位 2..11）只能排自己那一舷，驾驶舱（座位 0 / 1）两舷都能排；
     * - 绳必须已放出（正在放 / 已放好）；已收起或正在收绳时不接受（防止点过期链接偷偷放绳）；
     * - 已在绳上 / 已在任一舷队列里不重复入队。
     */
    public void requestRope(Player player, int side) {
        if (this.level().isClientSide || (side != SIDE_L && side != SIDE_R)) {
            return;
        }
        if (!this.hasPassenger(player) || WreckFx.isWrecked(this)) {
            return;
        }
        int seat = this.seatOf(player);
        if (seat >= 2 && seatSide(seat) != side) {
            player.displayClientMessage(Component.literal(
                    "你在" + SIDE_NAMES[seatSide(seat)] + "舷，请点"
                            + SIDE_NAMES[seatSide(seat)] + "舷的索降提示"), true);
            return;
        }
        Rope r = this.ropes[side];
        Rope other = this.ropes[1 - side];
        if (r.state == ROPE_NONE || r.state == ROPE_RETRACTING) {
            player.displayClientMessage(Component.literal(
                    SIDE_NAMES[side] + "舷绳索未放出，无法索降"), true);
            return;
        }
        int id = player.getId();
        if (r.sliderId == id || other.sliderId == id
                || r.queue.contains(id) || other.queue.contains(id)) {
            return;
        }
        r.queue.add(id);
        player.displayClientMessage(Component.literal(
                "已加入" + SIDE_NAMES[side] + "舷索降队列"), true);
    }

    /** 绳到位：给机上每位可走这一舷的乘员（含驾驶员）发一条可点击的索降提示。 */
    private void promptRope(int side) {
        for (Entity p : this.getPassengers()) {
            if (p instanceof ServerPlayer sp && this.canRopeSide(p, side)) {
                this.sendRopePrompt(sp, side);
            }
        }
    }

    /** 舱内乘员只能走自己那一舷；驾驶舱两人两舷都能走。 */
    private boolean canRopeSide(Entity passenger, int side) {
        int seat = this.seatOf(passenger);
        return seat >= 0 && (seat < 2 || seatSide(seat) == side);
    }

    private void sendRopePrompt(ServerPlayer player, int side) {
        String command = "/mh60 rope " + (side == SIDE_L ? "L" : "R");
        player.sendSystemMessage(Component.literal("[MH-60M] " + SIDE_NAMES[side] + "舷绳索已放好，点击 ")
                .append(Component.literal("[索降]")
                        .withStyle(Style.EMPTY
                                .withColor(0x55FF55)
                                .withUnderlined(true)
                                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))))
                .append(Component.literal(" 沿绳下滑")));
    }

    /** 放绳前置校验（必须有人在驾驶位 / 舱门全开 / 速度 / 燃油 / 离地高度），通过则开始放绳。 */
    private boolean tryDeployRope(int side) {
        Rope r = this.ropes[side];
        if (r.state != ROPE_NONE) {
            return true;
        }
        if (this.getControllingPassenger() == null) {
            return false;
        }
        if (!this.doorOpen[side] || !this.doorFullyOpen(side)) {
            this.status("需要先打开" + SIDE_NAMES[side] + "舱门");
            return false;
        }
        if (this.velocity.length() > ROPE_MAX_SPEED) {
            this.status("速度过快，先悬停");
            return false;
        }
        if (!VehicleResources.hasFuel(this)) {
            this.status("燃油耗尽");
            return false;
        }
        Vec3 anchor = this.ropeAnchor(side);
        double ground = this.ropeGroundY(anchor);
        if (Double.isNaN(ground)) {
            this.status("下方 " + ROPE_MAX_LENGTH + " 格内没有地面，无法放绳");
            return false;
        }
        double drop = anchor.y - ground;
        if (drop < ROPE_MIN_ALTITUDE) {
            this.status("离地不足 " + (int) ROPE_MIN_ALTITUDE + " 格");
            return false;
        }
        if (drop > ROPE_MAX_LENGTH) {
            this.status("离地超过 " + ROPE_MAX_LENGTH + " 格，无法放绳");
            return false;
        }
        r.state = ROPE_DEPLOYING;
        r.length = 0.0F;
        r.cooldown = 0;
        return true;
    }

    private void tickRopes() {
        for (int s = 0; s < 2; s++) {
            Rope r = this.ropes[s];
            if (r.state == ROPE_NONE) {
                continue;
            }
            // 无人驾驶时不再一律中止：悬停定高开着就继续放人（驾驶员本人也在这条绳上）
            if (WreckFx.isWrecked(this) || !this.doorOpen[s]
                    || (this.getControllingPassenger() == null && !this.hoverHold)
                    || this.velocity.length() > ROPE_MAX_SPEED
                    || !VehicleResources.hasFuel(this)) {
                this.abortRope(s, "索降中止");
                continue;
            }
            Vec3 anchor = this.ropeAnchor(s);
            double ground = this.ropeGroundY(anchor);
            if (Double.isNaN(ground)) {
                // 脚下变成虚空（地形被炸掉 / 区块没加载）：放不下去，直接收绳
                this.abortRope(s, "下方已无地面，索降中止");
                continue;
            }
            double full = Math.min(anchor.y - ground, ROPE_MAX_LENGTH);
            if (r.state == ROPE_DEPLOYING) {
                r.length = (float) Math.min(full, r.length + ROPE_DEPLOY_SPEED);
                if (r.length >= full - 1.0E-3F) {
                    r.state = ROPE_READY;
                    // 放完绳先压住队列：等绳长到位的这一 tick 才开始计时，客户端绳索展开/垂稳后才放人
                    r.cooldown = ROPE_SETTLE_TICKS;
                    // 不自动下人：给驾驶员与乘员各发一条可点击的索降提示，谁点了谁才下
                    this.promptRope(s);
                }
            } else if (r.state == ROPE_READY) {
                this.tryGrabClimber(s, r, anchor, ground);
                this.tickRopeReady(s, r, anchor, ground);
            } else {
                r.length = Math.max(0.0F, r.length - ROPE_DEPLOY_SPEED);
                if (r.length <= 0.0F) {
                    r.state = ROPE_NONE;
                }
            }
        }
    }

    private void tickRopeReady(int side, Rope r, Vec3 anchor, double ground) {
        Vec3 off = this.ropeBodyOffset(side);
        double sx = anchor.x + off.x;
        double sz = anchor.z + off.z;
        // 绳上的人：下滑（出舱）或上爬（回舱），高度都由 Rope.sliderY 记账
        if (r.sliderId >= 0) {
            Entity e = this.level().getEntity(r.sliderId);
            if (!(e instanceof Player p) || p.isRemoved() || !p.isAlive()) {
                r.sliderId = -1;
                r.sliderUp = false;
                r.cooldown = ROPE_INTERVAL;
            } else if (r.sliderUp) {
                this.tickClimber(r, p, anchor, sx, sz);
            } else if (r.sliderY - ROPE_SLIDE_SPEED <= ground) {
                moveSlider(p, sx, ground, sz);
                p.setDeltaMovement(Vec3.ZERO);
                p.fallDistance = 0.0F;
                setRopeGravity(p, false);
                r.sliderId = -1;
                r.cooldown = ROPE_INTERVAL;
                // 落地后告诉玩家怎么爬回去
                if (this.ropes[side].state == ROPE_READY) {
                    p.displayClientMessage(Component.literal(
                            "潜行（Shift）贴近绳端可沿绳返回机舱"), true);
                }
            } else {
                r.sliderY -= ROPE_SLIDE_SPEED;
                moveSlider(p, sx, r.sliderY, sz);
                p.setDeltaMovement(0.0D, -ROPE_SLIDE_SPEED, 0.0D);
                p.fallDistance = 0.0F;
                // 这里刻意不写玩家的 yaw/pitch：下滑期间的视线完全归玩家（鼠标），服务端只搬位置。
                // 旧实现每 tick 强制面朝绳索，既夺走了视角，也通过 moveSlider 的传送包把相机一起拧过去。
            }
        }
        // 出舱：间隔 0.6 秒，一次一人（有人正抓着绳上爬时不再放人下去）
        if (r.sliderId < 0) {
            if (r.cooldown > 0) {
                r.cooldown--;
            }
            if (r.cooldown <= 0 && !r.queue.isEmpty()) {
                int id = r.queue.poll();
                Entity e = this.level().getEntity(id);
                if (e instanceof Player p && this.hasPassenger(p)) {
                    boolean wasPilot = this.isPilot(p);
                    p.stopRiding();
                    // 驾驶员从绳索下机：他不是走 DismountIntent 离机的，客户端不会回传驻机末态。
                    // 不解除这里的冻结窗，服务端会白等 40 tick（空中表现为机体定住 2 秒）。
                    this.endParkHold();
                    // 驾驶员一旦离座就没有人给总距了：立刻转成悬停定高并钉住当前高度，
                    // 机体必须原地等他把人放完，而不是掉到地面。
                    if (wasPilot) {
                        this.hoverHold = true;
                        this.setHoverAnchor();
                    }
                    r.sliderY = anchor.y - 1.2D;
                    r.sliderUp = false;
                    setRopeGravity(p, true);
                    moveSlider(p, sx, r.sliderY, sz);
                    p.setDeltaMovement(0.0D, -ROPE_SLIDE_SPEED, 0.0D);
                    p.fallDistance = 0.0F;
                    r.sliderId = id;
                    r.cooldown = ROPE_INTERVAL;
                }
            }
        }
    }

    /**
     * 地面上「抓绳回舱」：站在绳端附近按潜行（Shift）即可抓住绳子，之后自动匀速上爬，
     * 到舱门高度后自动坐进第一个空座位。
     *
     * 为什么用潜行而不是新增按键：玩家在机体外时载具模态是关闭的（{@code VehicleInputMode}
     * 只拦截坐在载具里的输入），{@code VehicleKey} 在徒步状态下读不到；而潜行状态是服务端能看到的
     * 唯一"玩家主动蹲下"信号（{@code ServerboundPlayerInputPacket}），不需要新增任何网络包。
     */
    private void tryGrabClimber(int side, Rope r, Vec3 anchor, double ground) {
        if (r.sliderId >= 0 || this.getPassengers().size() >= SEAT_COUNT) {
            return;
        }
        Vec3 off = this.ropeBodyOffset(side);
        double sx = anchor.x + off.x;
        double sz = anchor.z + off.z;
        double bottom = ground;
        AABB box = new AABB(sx - CLIMB_GRAB_RADIUS, bottom - CLIMB_GRAB_BELOW, sz - CLIMB_GRAB_RADIUS,
                sx + CLIMB_GRAB_RADIUS, bottom + CLIMB_GRAB_ABOVE, sz + CLIMB_GRAB_RADIUS);
        Player best = null;
        double bestD = Double.MAX_VALUE;
        for (Player p : this.level().getEntitiesOfClass(Player.class, box)) {
            if (p.isRemoved() || !p.isAlive() || p.isPassenger() || p.isSpectator()
                    || !p.isShiftKeyDown() || p.getVehicle() != null) {
                continue;
            }
            double d = p.distanceToSqr(sx, p.getY(), sz);
            if (d < bestD) {
                bestD = d;
                best = p;
            }
        }
        if (best == null) {
            return;
        }
        r.sliderId = best.getId();
        r.sliderUp = true;
        r.sliderY = Math.max(bottom, best.getY());
        r.cooldown = 0;
        setRopeGravity(best, true);
        moveSlider(best, sx, r.sliderY, sz);
        best.fallDistance = 0.0F;
        best.displayClientMessage(Component.literal("抓住" + SIDE_NAMES[side] + "舷绳索，正在上升"), true);
    }

    /** 上爬一 tick：到舱门高度就坐进空座位，舱满则停在顶端等待。 */
    private void tickClimber(Rope r, Player p, Vec3 anchor, double sx, double sz) {
        double top = anchor.y - 1.2D;
        r.sliderY = Math.min(top, r.sliderY + ROPE_SLIDE_SPEED);
        moveSlider(p, sx, r.sliderY, sz);
        p.setDeltaMovement(0.0D, ROPE_SLIDE_SPEED, 0.0D);
        p.fallDistance = 0.0F;
        // 面向绳索（朝向机体）
        double dx = anchor.x - sx;
        double dz = anchor.z - sz;
        if (dx * dx + dz * dz > 1.0E-6D) {
            p.setYRot((float) (Mth.atan2(-dx, dz) * 180.0D / Math.PI));
        }
        if (r.sliderY < top - 1.0E-3D) {
            return;
        }
        int seat = this.pickSeat(p);
        if (seat < 0) {
            return;   // 舱满：挂在顶端等，座位空出来后下一 tick 自动入座
        }
        setRopeGravity(p, false);
        if (p.startRiding(this, true)) {
            this.moveToSeat(p, seat);
            p.displayClientMessage(Component.literal("已入座" + seatName(seat)), true);
        } else {
            // 上机被拒（例如地面保障锁定）：别让人从舱门口直接摔下去
            p.displayClientMessage(Component.literal("座舱暂不可进入"), true);
            this.safeFall.put(p.getId(), SAFE_FALL_TICKS);
        }
        r.sliderId = -1;
        r.sliderUp = false;
        r.cooldown = ROPE_INTERVAL;
    }

    /**
     * 绳索正下方的地面高度（逐方块射线，不是高度图：高度图会把树冠 / 屋檐当成地面）。
     *
     * 射不到方块时返回 {@link Double#NaN}（下方是虚空），由调用方决定拒绝放绳还是中止，
     * **不要**退回「挂点 − 上限」——那会让绳尾停在空中、人却继续下滑。
     */
    private double ropeGroundY(Vec3 anchor) {
        Vec3 to = anchor.add(0.0D, -ROPE_MAX_LENGTH - 1.0D, 0.0D);
        HitResult hit = this.level().clip(new ClipContext(anchor, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
        return hit.getType() == HitResult.Type.MISS ? Double.NaN : hit.getLocation().y;
    }

    /** 中止一侧索降：绳上的人自由下落（不摔伤），队列清空，绳子收回。 */
    private void abortRope(int side, String msg) {
        Rope r = this.ropes[side];
        this.releaseSlider(r);
        r.queue.clear();
        r.state = r.length > 0.0F ? ROPE_RETRACTING : ROPE_NONE;
        this.status(msg);
    }

    private void releaseSlider(Rope r) {
        if (r.sliderId < 0) {
            return;
        }
        Entity e = this.level().getEntity(r.sliderId);
        if (e instanceof Player p) {
            setRopeGravity(p, false);
            p.fallDistance = 0.0F;
            p.setDeltaMovement(0.0D, -0.1D, 0.0D);
            this.safeFall.put(p.getId(), SAFE_FALL_TICKS);
        }
        r.sliderId = -1;
        r.sliderUp = false;
    }

    private void releaseRopeSliders() {
        for (Rope r : this.ropes) {
            this.releaseSlider(r);
            r.queue.clear();
            if (r.state == ROPE_READY || r.state == ROPE_DEPLOYING) {
                r.state = ROPE_RETRACTING;
            }
        }
    }

    /** 被中止后仍在下落的玩家：窗口内每 tick 清零摔落距离，落地即移出。 */
    private void tickSafeFall() {
        if (this.safeFall.isEmpty()) {
            return;
        }
        this.safeFall.entrySet().removeIf(entry -> {
            Entity e = this.level().getEntity(entry.getKey());
            if (!(e instanceof Player p) || p.isRemoved() || !p.isAlive()) {
                return true;
            }
            p.fallDistance = 0.0F;
            entry.setValue(entry.getValue() - 1);
            return entry.getValue() <= 0 || p.onGround() || p.isInWater();
        });
    }

    // ---------------------------------------------------------------- 旋翼打桨（按本机桨盘坐标）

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

    // ---------------------------------------------------------------- 生命周期

    @Override
    public void tick() {
        super.tick();
        if (!this.level().isClientSide) {
            this.tickSafeFall();
            this.reassertSliders();
            this.holdHoverAnchor();
        }
    }

    /**
     * 无人悬停时把机体钉回锚点（每 tick 最后一步，服务端）。
     *
     * 无人物理这一支（{@code AbstractAircraftEntity#serverTick} 的 {@code !piloted} 分支）每 tick 都会
     * 跑 {@code move()}，只要速度里还剩一点分量、或被碰撞/爆炸推了一下，机体就会持续偏移；这里直接
     * 用锚点覆盖位置并清零速度，保证「驾驶员挂在绳上时，直升机停在离机那一刻的高度」。
     */
    private void holdHoverAnchor() {
        if (!this.hoverAnchor || !this.hoverHold) {
            return;
        }
        if (this.getControllingPassenger() != null || this.botAiPiloted()) {
            return;
        }
        this.setPos(this.hoverX, this.hoverY, this.hoverZ);
        this.xo = this.hoverX;
        this.yo = this.hoverY;
        this.zo = this.hoverZ;
        this.velocity = Vec3.ZERO;
        this.setDeltaMovement(Vec3.ZERO);
    }

    /**
     * 把下滑者挪到指定坐标。
     *
     * 玩家位置在服务端是「客户端权威」的：只改服务端坐标，下一个 {@code ServerboundMovePlayerPacket}
     * 就会把它冲掉，绳子上的人会原地抖。必须走 {@code ServerGamePacketListenerImpl#teleport} 发
     * {@code ClientboundPlayerPositionPacket}，客户端才会采纳。
     */
    private static void moveSlider(Player p, double x, double y, double z) {
        if (p instanceof ServerPlayer sp) {
            sp.connection.teleport(x, y, z, sp.getYRot(), sp.getXRot());
        } else {
            p.teleportTo(x, y, z);
        }
    }

    /** 上绳 / 离绳时开关重力：绳上无重力，两个位置包之间不会被客户端自己往下拽出抖动。 */
    private static void setRopeGravity(Player p, boolean onRope) {
        if (p.isSpectator() || p.getAbilities().flying) {
            return;
        }
        p.setNoGravity(onRope);
    }

    /**
     * 把正在下滑的玩家钉回绳索位置（每 tick 最后一步）。
     *
     * 基类 {@code onPilotLeft} 会把「刚离机、且还落在机体包围盒内」的乘客摆到机体外侧/上方 —— 驾驶员
     * 从绳索下机时正好命中（绳在机身侧面 1.9 格处，仍在 6 格宽的碰撞箱里）。绳索位置完全由
     * {@link Rope#sliderY} 记账，这里在实体 tick 的最后无条件写回一次，任何外部传送都不会让下滑者离开绳。
     */
    private void reassertSliders() {
        for (int side = 0; side < 2; side++) {
            Rope r = this.ropes[side];
            if (r.sliderId < 0) {
                continue;
            }
            Entity e = this.level().getEntity(r.sliderId);
            if (!(e instanceof Player p) || p.isRemoved() || !p.isAlive()) {
                continue;
            }
            Vec3 anchor = this.ropeAnchor(side);
            Vec3 off = this.ropeBodyOffset(side);
            moveSlider(p, anchor.x + off.x, r.sliderY, anchor.z + off.z);
            p.setDeltaMovement(0.0D,
                    r.sliderUp ? ROPE_SLIDE_SPEED : -ROPE_SLIDE_SPEED, 0.0D);
            p.fallDistance = 0.0F;
        }
    }

    @Override
    protected void destroyAircraft() {
        if (!this.level().isClientSide) {
            this.releaseRopeSliders();
            this.hoverHold = false;
            this.hoverAnchor = false;
        }
        super.destroyAircraft();
    }

    /**
     * 视锥剔除包围盒：必须盖住整机（旋翼盘直径 18.7、机身长 18.7、高 6.56）+ **放下的绳索全长**。
     *
     * 旧实现只包住机体（y −0.6..6.8）。绳索可以垂到 200+ 格以下，而剔除只按这个盒算 —— 相机转到
     * 「看得到绳、但机体的盒已经出了视锥」的角度时，整台实体被剔除，绳子就会一闪消失。这里按当前
     * 绳长把盒向下延伸，盒子随绳长变化，绳子落地期间始终在盒内。
     */
    @Override
    public AABB getBoundingBoxForCulling() {
        double lower = 0.0D;
        for (int side = 0; side < 2; side++) {
            lower = Math.max(lower, this.ropeLength(side) + 2.0D);
        }
        return new AABB(-9.6D, -0.6D - lower, -13.3D, 9.6D, 6.8D, 10.8D)
                .move(this.getX(), this.getY(), this.getZ());
    }

    // ---------------------------------------------------------------- 同步 / NBT

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(DATA_DOOR_L, 0.0F);
        this.entityData.define(DATA_DOOR_R, 0.0F);
        this.entityData.define(DATA_ROPE_L, 0.0F);
        this.entityData.define(DATA_ROPE_R, 0.0F);
        this.entityData.define(DATA_HOVER, false);
        this.entityData.define(DATA_SEATS, 0L);
    }

    @Override
    protected void pushExtraSync() {
        super.pushExtraSync();
        this.entityData.set(DATA_DOOR_L, this.doorProgress[SIDE_L]);
        this.entityData.set(DATA_DOOR_R, this.doorProgress[SIDE_R]);
        this.entityData.set(DATA_ROPE_L, this.ropes[SIDE_L].length);
        this.entityData.set(DATA_ROPE_R, this.ropes[SIDE_R].length);
        this.entityData.set(DATA_HOVER, this.hoverHold);
        this.entityData.set(DATA_SEATS, this.encodeSeats());
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        this.doorOpen[SIDE_L] = tag.getBoolean("DoorL");
        this.doorOpen[SIDE_R] = tag.getBoolean("DoorR");
        this.doorProgress[SIDE_L] = this.doorOpen[SIDE_L] ? 1.0F : 0.0F;
        this.doorProgress[SIDE_R] = this.doorOpen[SIDE_R] ? 1.0F : 0.0F;
        // 悬停定高 / 绳索是瞬时控制状态，不随存档恢复
        this.hoverHold = false;
        for (Rope r : this.ropes) {
            r.state = ROPE_NONE;
            r.length = 0.0F;
            r.queue.clear();
            r.sliderId = -1;
        }
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putBoolean("DoorL", this.doorOpen[SIDE_L]);
        tag.putBoolean("DoorR", this.doorOpen[SIDE_R]);
    }
}
