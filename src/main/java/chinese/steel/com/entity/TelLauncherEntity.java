package chinese.steel.com.entity;

import chinese.steel.com.net.IcbmEventPayload;
import chinese.steel.com.net.IcbmNetwork;
import chinese.steel.com.net.TelControlPayload;
import chinese.steel.com.item.MissileItem;
import chinese.steel.com.menu.TelMissileMenu;
import chinese.steel.com.net.TelStrikeAreaPayload;
import chinese.steel.com.registry.IcbmRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * <b>洲际导弹发射车（TEL，运输-起竖-发射一体车）</b>。
 *
 * <h2>状态机（6 态，tick 驱动，带动画硬锁）</h2>
 * <pre>
 *   IDLE ──起竖──▶ PREPARE ──筒体到位──▶ READY ──点火──▶ LAUNCH ──▶ RETRACT ──▶ IDLE
 *     ▲                │                    │                                      │
 *     └──────────── FAULT ◀──取消/中断──────┘                                      │
 *     └───────────────────────────────────────────────────────────────────────────┘
 * </pre>
 * <ul>
 *   <li><b>IDLE</b>：可驾驶；筒体水平；无弹时不能起竖。</li>
 *   <li><b>PREPARE</b>：底盘锁死（移动/转向全部禁用），筒体 4 秒内 0°→90°。</li>
 *   <li><b>READY</b>：筒体竖直；自检倒计时 2 秒；允许锁定与发射。</li>
 *   <li><b>LAUNCH</b>：8 tick 筒口燃气弹射，导弹出筒后进入 RETRACT。</li>
 *   <li><b>RETRACT</b>：筒体回落，落地后解锁底盘。</li>
 *   <li><b>FAULT</b>：起竖中取消 → 半速回位，回位后转 IDLE。</li>
 * </ul>
 *
 * <h2>驾驶</h2>
 * 客户端逐 tick 上报油门/转向（{@link TelControlPayload}），本地玩家由客户端预测，
 * 服务端只在校验状态机；车身位移统一走 {@code move(MoverType.SELF)} 做碰撞。
 * 底盘模型对齐 ywzj_vehicle 的 WheeledVehicle：方向盘输入先按 {@link #STEER_RATE}
 * 爬升成连续前轮转角，偏航用自行车模型（v·tanδ/L，速度越低舵效越小、倒车自动反舵），
 * 速度方向再按抓地率向车头回正（高速轻微推头）；腾空时无驱动/转向，只保留惯性。
 * 地形表现由客户端 10 轮探地驱动：车身随坡俯仰/侧倾、驾驶位与第一人称视角
 * 同步姿态、翻台阶与落地带悬挂缓冲，坡度还会沿车头方向加减速。
 * 最高 1.15 格/tick（23 格/s ≈ 83 km/h），0→满速约 8.4 秒（40 t 力/质量模型，
 * 参照永无止境 HTF5980 的牵引/滚阻口径）。
 *
 * <h2>地形翻越</h2>
 * 车头 5 点采样 + 实测碰撞面高度：≤ {@link #MAX_STEP_HEIGHT}（1.05 格）的台阶、
 * 半砖、楼梯、雪层自动抬升（不超过 {@link #MAX_STEP_HEIGHT} 1.20 格），
 * 抬升前后都用「只查方块」的整箱校验；
 * 下台阶做同高度的落地吸附，避免每级台阶自由落体。翻不过去的障碍按撞击速度
 * 损失动量并给出闷响/扬尘反馈。
 *
 * <h2>发射</h2>
 * <b>双发齐射</b>：首发出筒后间隔 {@link #SALVO_GAP_TICKS}（2 秒）再打第二发，
 * 两发不会同时离筒（否则会在筒口互相穿过、尾焰叠在一起）。之后
 * {@link #RELOAD_TICKS}（20 秒）装填冷却。导弹是<b>独立实体</b>
 * （{@link IcbmMissileEntity}）：升空后即使本车被摧毁，导弹仍按既定弹道飞行。
 */
public class TelLauncherEntity extends Entity implements ParkableVehicle, AircraftService {

    public static final float WIDTH = 2.8F;
    public static final float HEIGHT = 3.2F;
    public static final float MAX_HEALTH = 500.0F;

    /** 燃油容量（mB）：满速行驶约 800 秒。 */
    public static final int FUEL_CAPACITY = 8_000;
    /** 电力容量（FE）：起竖/发射液压与火控。 */
    public static final int ENERGY_CAPACITY = 10_000;

    /** 起竖时长（4 秒）。 */
    public static final int ERECT_TICKS = 80;
    /** 回平时长（3 秒，略快于起竖，符合液压回程）。 */
    public static final int RETRACT_TICKS = 60;
    /** 自检倒计时（2 秒）。 */
    public static final int SELF_CHECK_TICKS = 40;
    /** 点火后到首发导弹出筒的保持时间（tick）。 */
    public static final int LAUNCH_HOLD_TICKS = 8;
    /** 每轮齐射发数。 */
    public static final int SALVO_COUNT = 2;
    /** 齐射间隔（tick）：2 秒，绝不能同时出筒。 */
    public static final int SALVO_GAP_TICKS = 40;
    /** 整个发射时序长度（末发出筒后余焰），之后转 RETRACT。 */
    public static final int LAUNCH_SEQUENCE_TICKS =
            LAUNCH_HOLD_TICKS + (SALVO_COUNT - 1) * SALVO_GAP_TICKS + 20;
    /** 单发装填冷却（tick）：20 秒。 */
    public static final int RELOAD_TICKS = 400;

    // ---- 行驶动力学 ----
    /**
     * 最高车速（格/tick）：1.15 ≈ 23 格/s ≈ 83 km/h。
     *
     * <p>旧值 0.32（6.4 格/s）：TEL 是 10 格长的重型车，6.4 格/s 在平原上都要开 20 秒
     * 才能挪一个区块，撤离/转场极其拖沓。1.15 仍远低于原版载具包 10 格/tick 的
     * 「moved too quickly」阈值，也不会让 2.8 宽的碰撞箱穿透方块。
     */
    private static final double MAX_SPEED = 1.15D;
    /** 倒车限速（格/tick）：约为前进的 40%。 */
    private static final double MAX_REVERSE = 0.45D;

    // ---- 纵向动力学（参照 ywzj_vehicle 的 WheeledVehicle + PhysicsEngine）----
    /**
     * 整备质量（kg）：取永无止境 HTF5980 的 40 t 口径。
     *
     * <p>加速度换算 {@code a = F / (m · 20²)}（20 tick/s）；每 tick 先施加牵引/
     * 制动力，再扣一道与速度反向的线性滚动阻力。按 HTF5980 的比例
     * （牵引:滚阻 = 2:1）缩放后：
     * <ul>
     *   <li>前进净加速度 {@link #FORWARD_ACCEL} − {@link #ROLLING_DECEL} ≈ 0.006875，
     *       0→1.15 格/tick 约 8.4 秒（旧固定 0.03 只要 1.9 秒，对 40 t 太轻）；</li>
     *   <li>松油门只剩滚阻，满速滑停同约 8.4 秒（旧 0.93 乘性摩擦约 3.9 秒）；</li>
     *   <li>反向踩油门 = 制动力 + 滚阻 ≈ 0.020625，满速刹停约 2.8 秒。</li>
     * </ul>
     */
    private static final double MASS_KG = 40_000D;
    /** 前进牵引力（N）。 */
    private static final double FORWARD_FORCE = 220_000D;
    /** 倒挡牵引力（N）。 */
    private static final double REVERSE_FORCE = 200_000D;
    /** 制动/反向踩油门时的制动力（N）：与牵引力同值（HTF5980 的 brake = forward）。 */
    private static final double BRAKE_FORCE = 220_000D;
    /** 接地滚动阻力（N）：线性减速度，与速度大小无关。 */
    private static final double ROLLING_FRICTION = 110_000D;
    /** 力 → 格/tick²。 */
    private static final double FORCE_TO_ACCEL = 1.0D / (MASS_KG * 400.0D);
    private static final double FORWARD_ACCEL = FORWARD_FORCE * FORCE_TO_ACCEL;
    private static final double REVERSE_ACCEL = REVERSE_FORCE * FORCE_TO_ACCEL;
    private static final double BRAKE_ACCEL = BRAKE_FORCE * FORCE_TO_ACCEL;
    private static final double ROLLING_DECEL = ROLLING_FRICTION * FORCE_TO_ACCEL;
    /** 重力加速度（格/tick²）。 */
    private static final double GRAVITY = 0.08D;
    /** 最大下落速度（格/tick）：限制末端速度，防止高速下穿薄地形。 */
    private static final double MAX_FALL_SPEED = 1.2D;
    /**
     * 方向盘输入爬升率（归一化/tick）：0.10 ≈ 10 tick（0.5 秒）打满。
     *
     * <p>借鉴 ywzj_vehicle 的 WheeledVehicle（turnAngle 以 turnStep 累加到 maxTurn，
     * 其 HTF5980 的 turn_step/max_turn = 0.3/3 = 0.1/ tick）：键盘只有 0/1，
     * 先积分成连续前轮转角再产生偏航，避免一按键车头就以满速率甩过去。
     */
    private static final float STEER_RATE = 0.10F;
    /** 松杆回正率（略快于打舵）：约 7 tick 回到中位。 */
    private static final float STEER_CENTER_RATE = 0.14F;
    /**
     * 自行车模型的等效轴距（格）：偏航角速度 = v·tanδ / L。
     *
     * <p>TEL 模型全长 10.4 格，前后轴大致落在两端内侧，取 9.0。它与
     * {@link #TURN_SPEED_FALLOFF} 一起决定转弯半径：低速最小半径 ≈ 9.4 格、
     * 满速约 18 格；车停着打舵不会让车身原地打转（ywzj 同款）。
     */
    private static final double WHEEL_BASE = 9.0D;
    /**
     * 满速时转向权限衰减比例（ywzj WheeledVehicle 的 1 − v/vmax·0.5）。
     *
     * <p>旧值 0.22 只是给「固定角速度」打折；现在偏航本身随车速增长，
     * 用 0.50 把高速转弯半径再拉开，避免满速像卡丁车一样贴地急转。
     */
    private static final double TURN_SPEED_FALLOFF = 0.50D;
    /**
     * 抓地回正率：水平速度方向（{@link #travelYaw}）每 tick 向车头收敛的比例。
     *
     * <p>低速 0.78、满速 0.46（随速度线性下降）。车头先转、速度方向略滞后，
     * 形成轻微推头/侧滑，松舵后几 tick 内自动归位。比例远高于 ywzj 的
     * k1 = 1 − √(v/vmax)：TEL 是 10 米级重车，不做手刹漂移。
     */
    private static final float GRIP_BASE = 0.78F;
    private static final float GRIP_SPEED_LOSS = 0.32F;

    // ---- 悬挂 / 地形姿态（纯客户端表现，不参与碰撞与位置权威）----
    /**
     * 车轮悬挂探地点（模型坐标，与 {@code sapsan_mesh.json} 的 wheel0..9 枢轴一致）。
     * 模型车头为 −Z、+X 为车体右侧；探地时换算为「车头偏移 = −z、侧向 = x」。
     */
    private static final float[] WHEEL_LOCAL_X = {
            -1.19F, 1.19F, -1.19F, 1.19F, -1.19F, 1.19F, -1.19F, 1.19F, -1.19F, 1.19F};
    private static final float[] WHEEL_LOCAL_Z = {
            -2.837F, -2.837F, -0.962F, -0.962F, 1.226F, 1.226F, 2.288F, 2.288F, 4.163F, 4.163F};
    /** 地形俯仰/侧倾的旋转枢轴高度（模型格）：座位与渲染共用，约车体中部。 */
    public static final float TILT_PIVOT_Y = 0.9F;
    /** 车轮探地时向下、向上扫描的高度（格）。 */
    private static final double WHEEL_PROBE_BELOW = 1.2D;
    /** 地形姿态弹簧：k=0.40、每 tick 衰减 65% 角速度（约 0.55 秒收敛，重车不抖）。 */
    private static final float ATTITUDE_SPRING = 0.40F;
    private static final float ATTITUDE_DAMPING = 0.65F;
    /** 地形姿态最大跟随倾角（度）：台阶/悬崖边不跟。 */
    private static final float MAX_TERRAIN_TILT = 18.0F;
    /**
     * 坡度重力系数：沿车头方向的重力分量强度。
     *
     * <p>从 0.85 降到 0.15：力/质量模型下净牵引加速度只有 0.006875 格/tick²，
     * 旧系数会让 6° 左右的坡就爬不上去（永无止境本身不在驱动速度里叠加坡度重力）。
     * 0.15 保留「上坡掉速、下坡溜车」的反馈，同时 35° 以内的坡面仍能正常爬升。
     */
    private static final double SLOPE_GRAVITY_GAIN = 0.15D;
    /** 加速/刹车造成的车身抬头/点头（度 per (格/tick²)）与上限。 */
    private static final float PITCH_ACCEL_GAIN = 110.0F;
    /** 转向造成的车身外倾（度 per (度/tick × 格/tick)）与上限。 */
    private static final float ROLL_YAW_GAIN = 0.80F;
    private static final float MAX_DRIVE_TILT = 6.0F;

    // ---- 地形翻越 ----
    /**
     * 单次可翻越的最大高差（格）。
     *
     * <p>必须留出「整格 + 零头」的余量：土径/耕地顶面 0.9375 再上一格 = 1.0625，
     * 台阶上有雪层 = 1.125，铺地毯 = 1.0625。旧值 1.05 会把这些**全部判成墙**，
     * 表现为「明明只有一格就是上不去」。栅栏 1.5 仍然拦得住。
     */
    private static final double MAX_STEP_HEIGHT = 1.20D;
    /** 车前探针距车心的最小值 = 碰撞箱半宽 + 该余量（贴合时正好落在障碍列内）。 */
    private static final double STEP_PROBE_PAD = 0.04D;
    /** 贴面扫不到时继续往前找的距离：被斜角/别的实体挡得差一点没贴上时兜底。 */
    private static final double STEP_PROBE_BAND = 0.50D;
    /** 带状扫描的步长。 */
    private static final double STEP_PROBE_STEP = 0.10D;
    /** 车头横向采样点数（每侧）：±3 共 7 个采样点，覆盖 2.8 宽的模型车头。 */
    private static final int STEP_PROBE_SAMPLES = 3;
    /** 成功翻上台阶后的速度保留比例（轮胎啃台阶的能量损失）。 */
    private static final double STEP_SPEED_KEEP = 0.94D;
    /**
     * 翻上台阶后必须带出的距离（格）。
     *
     * <p>抬升瞬间碰撞箱前脸正好与台阶侧面共面，箱体其实还悬在下方地面上空；
     * 不带出一点，松开油门就会看到「车悬在台阶边上」。带出 0.10 格既让前轮
     * 确实压在台阶顶面，也顺带校验「台阶顶上有落脚的余地」——带不出去说明
     * 台阶顶上就是过不去的低洞，此时应当判定为不可翻越。
     */
    private static final double STEP_NUDGE = 0.10D;
    /** 撞上翻不过去的障碍后的速度保留比例。 */
    private static final double CRASH_SPEED_KEEP = 0.35D;
    /** 触发撞击音效/扬尘的最小速度（≈40 km/h）：低速蹭墙不出声。 */
    private static final double IMPACT_MIN_SPEED = 0.55D;
    /**
     * 车身碰撞探针沿车头方向的偏移（格）。
     *
     * <p>实体只有一个轴对齐碰撞箱；越障/碰撞箱前移到车头后，**车身后半段
     * 没有碰撞体**，倒车/侧擦时 10.4 格长的车体会直接穿进山体。这里用 3 个
     * 2.8×3.2 的探针覆盖驾驶室后方到车尾（前脸 2.35..5.15 仍由主箱负责），
     * 每次位移后整段检查一遍，撞进地形就撤销这一 tick 的位移/转向。
     */
    private static final double[] BODY_PROBE_FORWARD = {1.2D, -1.6D, -3.9D};
    /** 车身探针半宽：略小于车体 1.4，斜向时避免轴对齐方箱外扩过多造成误判。 */
    private static final double BODY_PROBE_HALF = 1.2D;
    /**
     * 车身探针底部的离地容差（格）。
     *
     * <p>探针原本从车底 y 一直盖到 3.2 高，连续一格台阶/雪层/半砖落在车身中后段时，
     * 会被误判成「车身插进山体」，于是每 tick 回退、速度清零 —— 表现为移动卡顿/原地不动。
     * 台阶本来就能由前部越障抬升，因此把探针底部抬高 {@link #MAX_STEP_HEIGHT}：
     * 只拦 1.2 格以上的墙，1 格以内的连续地形不再触发回退。
     */
    private static final double BODY_PROBE_STEP_TOLERANCE = MAX_STEP_HEIGHT;
    /** 最小可锁定距离（方块）：防止把弹着点设在自己脚下。 */
    public static final double MIN_LOCK_DISTANCE = 24.0D;
    /**
     * 最大打击射程（方块，水平距离）。
     *
     * <p>所有玩家可用的锁定路径（地图点选 / 坐标输入）都受此上限约束；
     * 服务端在 {@link #lockTarget} 再校验一次，客户端伪造也绕不过去。
     * 注：{@code /icbm selftest} 的诊断弹道直接构造实体，不受本上限影响。
     */
    public static final double MAX_STRIKE_RANGE = 4500.0D;

    // ---- 模型实测参数（tools/bake_gltf_assets.py 输出，单位 = 方块）----
    /** 发射筒枢轴（筒体前端下沿）。 */
    public static final double PIVOT_Y = 1.2065D;
    public static final double PIVOT_Z = -0.7156D;
    /** 发射筒长度（竖直后从枢轴算起）。 */
    public static final double CANISTER_LENGTH = 5.94D;
    /**
     * 碰撞箱沿车头方向的偏心（格）。
     *
     * <p>模型全长 10.4 格，车头在模型 −Z 端 5.2 格处，而实体原点在几何中心。
     * 碰撞箱居中（±1.4）时，要等**车头插进山体 3.8 格**才会判定碰撞，
     * 越障逻辑自然就晚 3.8 格才触发——看起来就是「车头都陷进去了却爬不上去」。
     * 这里把箱体整体前移，使前脸 = 车头（{@code 3.75 + 1.4 = 5.15} 格）。
     *
     * <p>代价：车尾约 5 格（发射筒后段）没有碰撞体，倒车贴着山体时可能穿模。
     */
    private static final double BOX_FORWARD = 3.75D;
    /**
     * 驾驶员落座点沿车头方向的偏移（格，模型 −Z 前端）。
     *
     * <p>从 4.60 再往后退 0.20 格（4.60 → 4.40）：相机距前风挡约 0.44 格，
     * 视野更靠后，风挡框占画面比例会小一些。
     */
    private static final double SEAT_FORWARD = 4.40D;
    /**
     * 驾驶员脚底高度（模型空间，方块）。
     *
     * <p>驾驶室地板面实测 1.21，这里取 0.24（脚踩进地板 0.97 格，很低的坐姿）。
     * 相机落在 1.86，比风挡上沿（Y 2.28）低 0.42 格 —— 视线从风挡玻璃下部看出去，
     * 画面下方会明显被机盖/风挡框占据；这是按需求继续压低的坐姿。
     */
    private static final double SEAT_Y = 0.24D;
    /**
     * 驾驶员落座点向车身左侧的偏移（格）。
     *
     * <p>车头朝向为 −Z，左 = 世界侧向 {@code (cos yaw, sin yaw)}；正值向左。
     * 在 0.15 的基础上再往左 0.30 格（0.15 → 0.45），让驾驶员明显坐在驾驶室左侧座位。
     */
    private static final double SEAT_SIDE = 0.45D;

    public enum State {
        IDLE, PREPARE, READY, LAUNCH, RETRACT, FAULT
    }

    private static final EntityDataAccessor<Integer> DATA_STATE =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.INT);
    /** 起竖进度 0..1（同步；渲染端据此旋转发射筒）。 */
    private static final EntityDataAccessor<Float> DATA_TUBE =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.FLOAT);
    /**
     * 弹位里装填的导弹物品（一发一物品）。
     *
     * <p>用同步字段而不是服务端私有字段：客户端要画弹位与 HUD 型号，且装载/发射
     * 是低频动作，整栈同步的开销可以忽略。
     */
    /**
     * 弹位格数：像背包一样分格存放，每格独立堆叠、独立取放。
     * 单格上限仍是 {@link #MISSILE_SLOT_CAPACITY}。
     *
     * <p>为什么从「单一弹位」改成多格：单弹位只能装一种型号、且一次装填就把整摞塞进
     * 同一个 ItemStack，玩家没法像背包那样「这格放 PL-15、那格放高超」并随时切换。
     * 多格之后发射取「选中格」，打完自动落到下一格有弹的弹位。
     */
    public static final int MISSILE_SLOTS = 4;

    private static final EntityDataAccessor<ItemStack> DATA_SLOT_0 =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.ITEM_STACK);
    private static final EntityDataAccessor<ItemStack> DATA_SLOT_1 =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.ITEM_STACK);
    private static final EntityDataAccessor<ItemStack> DATA_SLOT_2 =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.ITEM_STACK);
    private static final EntityDataAccessor<ItemStack> DATA_SLOT_3 =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.ITEM_STACK);
    @SuppressWarnings("unchecked")
    private static final EntityDataAccessor<ItemStack>[] DATA_SLOTS = new EntityDataAccessor[]{
            DATA_SLOT_0, DATA_SLOT_1, DATA_SLOT_2, DATA_SLOT_3};
    /** 选中的弹位（发射与 HUD 都用这一格）。 */
    private static final EntityDataAccessor<Byte> DATA_SELECTED =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Float> DATA_HEALTH =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.FLOAT);
    /** 装填剩余 tick（同步，HUD 显示）。 */
    private static final EntityDataAccessor<Integer> DATA_RELOAD =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.INT);
    /** 自检倒计时（同步，HUD 显示）。 */
    private static final EntityDataAccessor<Integer> DATA_COUNTDOWN =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> DATA_HAS_TARGET =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> DATA_TARGET_X =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_TARGET_Y =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_TARGET_Z =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.FLOAT);
    /** 燃油储量（mB）。 */
    private static final EntityDataAccessor<Integer> DATA_FUEL =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.INT);
    /** 电力储量（FE）。 */
    private static final EntityDataAccessor<Integer> DATA_ENERGY =
            SynchedEntityData.defineId(TelLauncherEntity.class, EntityDataSerializers.INT);

    // ---- 服务端驾驶输入（客户端每 tick 覆盖）----
    private float inputThrottle;
    private float inputSteer;
    /** 本 tick 待处理的动作（ERECT / LAUNCH），由 {@link #applyControl} 写入。 */
    private byte pendingAction = TelControlPayload.ACT_NONE;

    // ---- 下机末态交接（驻机，见 ParkableVehicle）----
    /**
     * 最近一位驾驶员：最终末态帧是在「客户端已经下机」之后才到的，此时
     * {@code getControllingPassenger()} 已经是 null，必须靠这个凭据校验合法性。
     */
    private Player lastExPilot;
    private int lastExPilotTick;
    /** 上一 tick 的驾驶员：Entity 侧没有现成的「乘员离开」钩子，用上升沿自己检。 */
    private Player prevPilot;
    /** 服务端：等待客户端最终末态期间冻结无人物理（tick）。 */
    private int parkHoldTicks;
    /** 本轮离机是否已布防（避免同一轮重复计时）。 */
    private boolean parkHoldArmed;
    /** 客户端：驻机保护剩余 tick（>0 时丢弃非传送位置包）。 */
    private int parkGuardTicks;
    /** 客户端：最近一次上报的驻机序号；旧序号 ack 直接丢弃。 */
    private int parkAckSeq = -1;
    /** 驻机报文接收窗口（tick）：覆盖网络抖动，又不会接受上一轮乘车的旧报文。 */
    private static final int PARK_ACCEPT_TICKS = 40;
    /** 客户端驻机保护窗口（tick）：等回执期间丢弃滞后位置包。 */
    private static final int PARK_GUARD_TICKS = 20;
    /** 下机后等待最终末态的时间（tick）；超时自动解冻无人物理。 */
    private static final int PARK_HOLD_TICKS = 40;
    /** 收到中间帧后的续期（tick）。 */
    private static final int PARK_HOLD_EXTEND = 10;
    /**
     * 客户端离机冻结（tick）。
     *
     * <p>发出 ACT_DISMOUNT 后立刻停止本地预测：否则在服务端下机包往返的 1~2 tick 里
     * 客户端还会继续往前开，服务端却按离机瞬间的位置放置玩家 —— 两边各站一个位置，
     * 随后被位置包拽回，就是「下车瞬移」。冻结后客户端、驻机末态、服务端三者同位置。
     */
    private static final int CLIENT_DISMOUNT_FREEZE_TICKS = 30;
    /**
     * 客户端离机冻结允许的最高车速（格/tick）。
     *
     * <p>超过该速度不冻结：冻结靠「跳过 physicsTick」实现，行驶中按下车键会让车
     * 在冻结窗口里一动不动（实机「车瞬间停止」）。0.12 ≈ 2.4 格/s 的蠕行速度，
     * 在这个区间里冻结既不影响观感，又能把泊车末态钉死在玩家看到的位置。
     */
    private static final double CLIENT_DISMOUNT_FREEZE_MAX_SPEED = 0.12D;
    private int clientDismountFreezeTicks;

    /** 当前车速（格/tick，带符号）。 */
    private double speed;
    /** 当前方向盘角度（归一化 -1..1，正 = 左）：输入逐 tick 逼近，不是瞬时值。 */
    private float steerAngle;
    /**
     * 实际速度方向（世界 yaw，度）。
     *
     * <p>车头转动后速度方向向车头收敛而不是瞬间跟随——对应 ywzj WheeledVehicle
     * 里「速度矢量向车头回正」的抓地模型。位移方向用它，车头姿态用 {@code getYRot()}。
     */
    private float travelYaw;

    // ---- 客户端地形姿态（纯表现，不进同步字段、不参与碰撞）----
    private float terrainPitch;
    private float terrainPitchPrev;
    private float terrainPitchVel;
    /** 只由地形决定的坡度（度，正 = 上坡）：供坡度重力使用，不含加速/刹车引起的姿态。 */
    private float terrainSlopePitch;
    private float terrainRoll;
    private float terrainRollPrev;
    private float terrainRollVel;
    /** 翻台阶/落地时的车身视觉缓冲（格）：正 = 车身暂时偏高，负 = 压缩下沉。 */
    private float bodyBounce;
    private float bodyBouncePrev;
    private float bodyBounceVel;
    private double terrainPrevY;
    private double terrainPrevX;
    private double terrainPrevZ;
    private float terrainPrevYaw;
    /** 上一 tick 的实际前向速度（格/tick）：用来算加速/刹车引起的抬头/点头。 */
    private float terrainPrevFwdSpeed;
    private boolean terrainPrevOnGround;
    /** 上一 tick 仍悬空时的 Y 位移（≤0）：落地那一下用来换算悬挂压缩。 */
    private double terrainAirDy;
    private boolean terrainInit;

    /**
     * 上一 tick 是否已被判定为「撞上翻不过去的障碍」。
     *
     * <p>用于区分「撞上去的那一刻」和「顶着墙一直踩油门」：前者给一次闷响 + 扬尘，
     * 后者不再每 tick 重复扣速度（旧写法会把车迅速压成 0，表现为原地不动）。
     */
    private boolean blockedLastTick;

    // ---- 伤害守卫链（与 J20Entity / AbstractAircraftEntity 同源）----
    /** 出生保护（tick）：放置后短时间内不结算任何外部伤害。 */
    private static final int SPAWN_GRACE_TICKS = 60;
    private int spawnGraceTicks = SPAWN_GRACE_TICKS;
    /** 上一次结算伤害的 tick 与来源（同 tick 同源的多重接触回调只结算一次）。 */
    private int lastHurtTick = -1;
    private Entity lastHurtDirect;

    /**
     * 客户端本地驾驶输入（由 {@code IcbmClient} 在每个客户端 tick 开头写入）。
     *
     * <p>实例字段：读取点（{@code physicsTick} 调用处）有
     * {@code getControllingPassenger() instanceof Player p && p.isLocalPlayer()}
     * 守卫，只有本地驾驶员的车体会消费这些值。静态实现会在「同 tick 换乘另一台
     * 载具」时把上一台的输入泄漏给新车体（按类型共享所有实例）。
     */
    public float clientThrottle;
    public float clientSteer;

    // ---- 客户端轮组转动（纯表现，不进同步字段，不参与任何碰撞/伤害）----
    /** 轮胎半径（格）：与 sapsan 网格实测的轮盘外缘 0.455 一致，转角换算用。 */
    public static final float WHEEL_RADIUS = 0.455F;
    /** 上一 tick 的世界位置：用于把实际位移换算成滚动距离（不依赖 speed 同步）。 */
    private double visLastX;
    private double visLastZ;
    private boolean visPosInit;
    /** 累计转角（度，绕模型 +X 轴），渲染端在 tick 之间插值。 */
    public float wheelSpin;
    public float wheelSpinPrev;
    private int launchTimer;
    /** 本轮已发射的导弹数（0..SALVO_COUNT）。 */
    private int salvoFired;
    private UUID ownerUuid;

    /**
     * 非 OP 玩家的发射冷却（tick）。
     *
     * <p>公开服里任何人捡到/合成一台 TEL 就能往出生点丢 ICBM，没有任何限流。
     * 这里只做最低限度的“同一玩家 60 秒一发”：OP 与单机房主豁免，
     * 无人机/命令触发的发射不拦。真正的“op-only 发射”属于服务器策略，
     * 不写死在实体里。
     */
    private static final int LAUNCH_COOLDOWN_TICKS = 20 * 60;
    private static final Map<UUID, Long> LAST_LAUNCH = new ConcurrentHashMap<>();

    /** 客户端：上一 tick / 当前 tick 的筒体进度，用于渲染插值（服务端不使用）。 */
    private float tubePrev;
    private float tubeSmooth;

    public TelLauncherEntity(EntityType<? extends TelLauncherEntity> type, Level level) {
        super(type, level);
    }

    public TelLauncherEntity(Level level) {
        this(chinese.steel.com.registry.IcbmRegistry.TEL, level);
    }

    // ---------------------------------------------------------------- 同步字段

    public State state() {
        int i = this.entityData.get(DATA_STATE);
        State[] all = State.values();
        return all[Mth.clamp(i, 0, all.length - 1)];
    }

    private void setState(State s) {
        this.entityData.set(DATA_STATE, s.ordinal());
    }

    /** 起竖进度 0（水平）~ 1（竖直）。 */
    public float tubeProgress() {
        return this.entityData.get(DATA_TUBE);
    }

    private void setTube(float v) {
        this.entityData.set(DATA_TUBE, Mth.clamp(v, 0.0F, 1.0F));
    }

    public float health() {
        return this.entityData.get(DATA_HEALTH);
    }

    // ---------------------------------------------------------------- 地面保障 / 燃油电力

    /** 地面保障锁定（tick）：补给期间禁止登车。 */
    private int serviceLockTicks;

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
    public EntityDataAccessor<Integer> fuelData() {
        return DATA_FUEL;
    }

    @Override
    public EntityDataAccessor<Integer> energyData() {
        return DATA_ENERGY;
    }

    public int reloadTicks() {
        return this.entityData.get(DATA_RELOAD);
    }

    private void setReloadTicks(int ticks) {
        this.entityData.set(DATA_RELOAD, Math.max(0, ticks));
    }

    public int countdown() {
        return this.entityData.get(DATA_COUNTDOWN);
    }

    private void setCountdown(int ticks) {
        this.entityData.set(DATA_COUNTDOWN, Math.max(0, ticks));
    }

    public boolean hasTarget() {
        return this.entityData.get(DATA_HAS_TARGET);
    }

    public Vec3 target() {
        if (!this.hasTarget()) {
            return null;
        }
        return new Vec3(this.entityData.get(DATA_TARGET_X),
                this.entityData.get(DATA_TARGET_Y),
                this.entityData.get(DATA_TARGET_Z));
    }

    private void setTarget(Vec3 t) {
        if (t == null) {
            this.entityData.set(DATA_HAS_TARGET, false);
            return;
        }
        this.entityData.set(DATA_TARGET_X, (float) t.x);
        this.entityData.set(DATA_TARGET_Y, (float) t.y);
        this.entityData.set(DATA_TARGET_Z, (float) t.z);
        this.entityData.set(DATA_HAS_TARGET, true);
    }

    public UUID ownerUuid() {
        return this.ownerUuid;
    }

    public void setOwnerUuid(UUID uuid) {
        this.ownerUuid = uuid;
    }

    /** 当前车速（HUD / 诊断）。 */
    public double speed() {
        return this.speed;
    }

    /** 渲染用筒体进度（客户端按 partialTicks 在两 tick 之间插值）。 */
    public float tubeProgress(float partialTicks) {
        return Mth.lerp(partialTicks, this.tubePrev, this.tubeSmooth);
    }

    // ---------------------------------------------------------------- 控制输入

    /**
     * 服务端入口：接收驾驶员的一帧输入。
     *
     * <p>网络层已校验「发送者 == 当前驾驶员」，这里只做数值钳制与动作派发。
     */
    public void applyControl(float throttle, float steer, byte action,
                             double tx, double ty, double tz, boolean autoHeight) {
        this.inputThrottle = Mth.clamp(throttle, -1.0F, 1.0F);
        this.inputSteer = Mth.clamp(steer, -1.0F, 1.0F);
        switch (action) {
            case TelControlPayload.ACT_ERECT -> {
                if (!VehicleResources.hasEnergy(this)) {
                    this.status("电力不足 · 起竖液压离线");
                    return;
                }
                VehicleResources.consumeEnergy(this, 100);
                this.toggleErect();
            }
            case TelControlPayload.ACT_LOCK -> this.lockTarget(tx, ty, tz, autoHeight);
            case TelControlPayload.ACT_LAUNCH -> this.pendingAction = TelControlPayload.ACT_LAUNCH;
            case TelControlPayload.ACT_DISMOUNT -> {
                // 2026-12-06：取消「仅静止（|speed| < 0.12）可下车」的速度门。
                // 旧门在行驶中<b>静默拒绝</b>：玩家按下 Shift 只看到车被客户端离机冻结
                // 硬生生停住、人却还在驾驶位，HUD 又写着「Shift 下车」——表现为「下不去车」。
                // 现在任何车速都放行；车身动量由 {@link #adoptParkState} 采纳 +
                // {@code physicsTick} 的零油门滑行分支接管（见无人分支注释）。
                if (this.getControllingPassenger() != null) {
                    this.getControllingPassenger().stopRiding();
                }
            }
            default -> {
            }
        }
    }

    /** 起竖 / 回平 / 中止，按当前状态解释同一个按键。 */
    private void toggleErect() {
        switch (this.state()) {
            case IDLE -> {
                if (this.reloadTicks() > 0) {
                    this.status("装填中，无法起竖");
                    return;
                }
                this.setState(State.PREPARE);
                this.level().playSound(null, this.blockPosition(), SoundEvents.PISTON_EXTEND,
                        SoundSource.NEUTRAL, 1.4F, 0.7F);
            }
            case PREPARE -> {
                this.setState(State.FAULT);
                this.status("起竖中止");
            }
            case READY -> {
                this.setState(State.RETRACT);
                this.level().playSound(null, this.blockPosition(), SoundEvents.PISTON_CONTRACT,
                        SoundSource.NEUTRAL, 1.2F, 0.8F);
            }
            default -> {
            }
        }
    }

    /**
     * 锁定目标点。
     *
     * <p><b>射程上限 {@link #MAX_STRIKE_RANGE}（4500 格），不要求目标区块已加载</b> ——
     * 这是洲际导弹。旧实现的 {@code hasChunkAt} 硬拒绝把可打击半径压到约 256 格；
     * 现在：
     * <ul>
     *   <li>已加载区块 → 读真实 {@code WORLD_SURFACE} 高度；</li>
     *   <li>未加载区块 → 用世界生成器的<b>基准高度</b>（无需加载区块），
     *       导弹飞行途中由落点票据把区块生成好，末段再用真实高度修正。</li>
     * </ul>
     *
     * <p>射程、预计飞行时间一并回给驾驶员，让「打了多远」有即时反馈。
     *
     * @param autoHeight true = 客户端只给了 XZ，高度由服务端解算
     */
    private void lockTarget(double tx, double ty, double tz, boolean autoHeight) {
        double y = ty;
        if (autoHeight) {
            if (!(this.level() instanceof ServerLevel sl)) {
                return;
            }
            y = surfaceHeightAt(sl, Mth.floor(tx), Mth.floor(tz)) + 1.0D;
        }
        Vec3 t = new Vec3(tx, y, tz);
        if (t.y < this.level().getMinBuildHeight() || t.y > 4096.0D) {
            this.status("目标无效");
            return;
        }
        double horiz = Math.hypot(tx - this.getX(), tz - this.getZ());
        if (t.distanceTo(this.position()) < MIN_LOCK_DISTANCE) {
            this.status("目标过近（最小 " + (int) MIN_LOCK_DISTANCE + " 格）");
            return;
        }
        if (horiz > MAX_STRIKE_RANGE) {
            this.status(String.format("超出最大射程 %.0f 格（当前 %.0f 格）",
                    MAX_STRIKE_RANGE, horiz));
            return;
        }
        this.setTarget(t);
        this.level().playSound(null, this.blockPosition(), SoundEvents.BEACON_ACTIVATE,
                SoundSource.NEUTRAL, 1.0F, 1.7F);
        this.status(String.format(
                "已锁定 X %.0f Z %.0f · 射程 %.0f 格 · 预计飞行 %.0f 秒",
                t.x, t.z, horiz, IcbmMissileEntity.flightSecondsFor(horiz)));
    }

    /**
     * 目标点地表高度：已加载用高度图，未加载用生成基准高度。
     *
     * <p>{@code ChunkGenerator#getBaseHeight} 只查噪声/生成阶段高度图，
     * <b>不会同步加载或生成区块</b>，因此对几千格外的目标也能立刻给出
     * 一个可用（±十几格）的高度。精确值在导弹末段由
     * {@code IcbmMissileEntity#refineImpactHeight()} 修正。
     */
    private static int surfaceHeightAt(ServerLevel sl, int x, int z) {
        if (sl.hasChunkAt(new BlockPos(x, sl.getMinBuildHeight(), z))) {
            return sl.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
        }
        try {
            return sl.getChunkSource().getGenerator().getBaseHeight(
                    x, z, Heightmap.Types.OCEAN_FLOOR_WG, sl,
                    sl.getChunkSource().randomState());
        } catch (Throwable ignored) {
            // 不同服务端实现可能没有 randomState / 生成器不支持该高度图：
            // 退回海平面，落点票据就绪后仍会在末段被真实高度覆盖。
            return sl.getSeaLevel();
        }
    }

    // ---------------------------------------------------------------- 打击范围

    /** 单条范围方块的半径上限（区块）：避免 32 视距的服务器一次性下发 65×65 的巨框。 */
    private static final int MAX_AREA_RADIUS_CHUNKS = 16;
    /** 参与范围合并的玩家上限（每人 9 字节，32 人 ≈ 288 字节）。 */
    private static final int MAX_AREA_PLAYERS = 32;

    /**
     * 收集「服务器上各玩家已加载的区块」并打包成可打击范围。
     *
     * <p>每个在线玩家贡献一个<b>以自己为中心的方形区块块</b>：半径从服务端视距
     * 逐圈收缩，直到整圈都已加载（{@link #ringLoaded}）。只查外圈而不是逐块全查：
     * 玩家周围的加载票是方环推进的，外圈全加载时内部必然也加载，代价从 O(r²) 降到 O(r)。
     *
     * <p>只统计同一维度、驾驶员的 TEL 上下文里的玩家；末影龙战场/下界等独立维度的
     * 玩家不会把主世界地图撑开。
     */
    public TelStrikeAreaPayload buildStrikeArea() {
        if (!(this.level() instanceof ServerLevel sl)) {
            return TelStrikeAreaPayload.empty(this.getId());
        }
        int view = sl.getServer().getPlayerList().getViewDistance();
        int cap = Mth.clamp(view - 1, 1, MAX_AREA_RADIUS_CHUNKS);
        List<int[]> squares = new ArrayList<>();
        for (ServerPlayer p : sl.players()) {
            if (squares.size() >= MAX_AREA_PLAYERS) {
                break;
            }
            ChunkPos c = p.chunkPosition();
            int r = cap;
            while (r >= 1 && !ringLoaded(sl, c.x, c.z, r)) {
                r--;
            }
            if (r >= 1) {
                squares.add(new int[]{c.x, c.z, r});
            }
        }
        int[] cx = new int[squares.size()];
        int[] cz = new int[squares.size()];
        int[] rr = new int[squares.size()];
        for (int i = 0; i < squares.size(); i++) {
            cx[i] = squares.get(i)[0];
            cz[i] = squares.get(i)[1];
            rr[i] = squares.get(i)[2];
        }
        return new TelStrikeAreaPayload(this.getId(), cx, cz, rr);
    }

    /** 方形区块块的外圈是否全部已加载。 */
    private static boolean ringLoaded(ServerLevel level, int cx, int cz, int r) {
        for (int dx = -r; dx <= r; dx++) {
            if (!level.hasChunk(cx + dx, cz - r) || !level.hasChunk(cx + dx, cz + r)) {
                return false;
            }
        }
        for (int dz = -r + 1; dz <= r - 1; dz++) {
            if (!level.hasChunk(cx - r, cz + dz) || !level.hasChunk(cx + r, cz + dz)) {
                return false;
            }
        }
        return true;
    }

    private void status(String text) {
        if (this.getControllingPassenger() instanceof Player p) {
            p.displayClientMessage(Component.literal(text), true);
        }
    }

    // ---------------------------------------------------------------- 弹位（装填）

    /** 某个弹位里的导弹（越界返回空栈）。 */
    public ItemStack missileSlot(int index) {
        if (index < 0 || index >= MISSILE_SLOTS) {
            return ItemStack.EMPTY;
        }
        return this.entityData.get(DATA_SLOTS[index]);
    }

    public void setMissileSlot(int index, ItemStack stack) {
        if (index < 0 || index >= MISSILE_SLOTS) {
            return;
        }
        this.entityData.set(DATA_SLOTS[index], stack == null ? ItemStack.EMPTY : stack);
    }

    /** 选中弹位（0..MISSILE_SLOTS-1）。 */
    public int selectedSlot() {
        return Mth.clamp((int) this.entityData.get(DATA_SELECTED), 0, MISSILE_SLOTS - 1);
    }

    public void setSelectedSlot(int index) {
        this.entityData.set(DATA_SELECTED,
                (byte) Mth.clamp(index, 0, MISSILE_SLOTS - 1));
    }

    /** 选中弹位里有几发（HUD/装填界面用）。 */
    public int selectedCount() {
        return this.missileSlot(this.selectedSlot()).getCount();
    }

    /** 选中弹位里装填的导弹（空 = 不能发射）。 */
    public ItemStack loadedMissile() {
        return this.missileSlot(this.selectedSlot());
    }

    public void setLoadedMissile(ItemStack stack) {
        this.setMissileSlot(this.selectedSlot(), stack);
    }

    /**
     * 选中「从当前格开始顺时针第一个有弹的格」。
     *
     * <p>打完一发把格子打空时自动切到下一格：玩家不必为了继续开火再打开界面选一次，
     * 同时保持「装什么打什么」——打的就是界面上高亮的那一格。
     */
    public void selectNextLoaded() {
        int from = this.selectedSlot();
        for (int k = 1; k <= MISSILE_SLOTS; k++) {
            int idx = (from + k) % MISSILE_SLOTS;
            if (!this.missileSlot(idx).isEmpty()) {
                this.setSelectedSlot(idx);
                return;
            }
        }
    }

    /** 弹位型号；不是导弹物品（或弹位为空）返回 null。 */
    public MissileItem.Kind missileKind() {
        return MissileItem.kindOf(this.loadedMissile());
    }

    /** 弹位容量（发）：与物品堆叠上限一致，一次装填最多 16 发。 */
    public static final int MISSILE_SLOT_CAPACITY = 16;

    /** 发射窗口期不允许换弹（筒体已起竖、时序进行中）。 */
    public boolean canSwapMissile() {
        return this.state() != State.LAUNCH;
    }

    /**
     * 弹位容器（{@link TelMissileMenu}）内容变化后的整理。
     *
     * <p>选中格被玩家清空时自动落到下一格有弹的弹位，避免 HUD/发射一直
     * 指着一个空格；容器槽位本身的原版同步包已经负责把物品写回实体弹位。
     */
    public void onAmmoSlotsChanged() {
        if (this.missileSlot(this.selectedSlot()).isEmpty()) {
            this.selectNextLoaded();
        }
    }

    /** 四个弹位加起来有几发（HUD / 装填界面显示总容量）。 */
    public int totalLoaded() {
        int n = 0;
        for (int i = 0; i < MISSILE_SLOTS; i++) {
            n += this.missileSlot(i).getCount();
        }
        return n;
    }

    /**
     * 服务端：把玩家背包第 {@code invSlot} 格的导弹装进弹位（像背包一样自动排布）。
     *
     * <p>放置顺序：①先把同型号的未满弹位补齐 → ②再占用空弹位；一摞装不完就顺着
     * 往下装，直到背包那摞空了或四个弹位都满。顺序严格「先扣背包、再进弹位」，
     * 任何时刻都不会复制物品。
     *
     * @return true = 至少装进去一发
     */
    public boolean insertMissile(Player player, int invSlot) {
        if (!this.canSwapMissile()) {
            this.playerStatus(player, "发射时序中无法换弹");
            return false;
        }
        ItemStack src = player.getInventory().getItem(invSlot);
        if (src.isEmpty() || !(src.getItem() instanceof MissileItem)) {
            return false;
        }
        ItemStack moving = src.copy();
        int moved = 0;
        // 两轮：第一轮补同型号（堆叠），第二轮填空位
        for (int pass = 0; pass < 2 && !moving.isEmpty(); pass++) {
            for (int i = 0; i < MISSILE_SLOTS && !moving.isEmpty(); i++) {
                ItemStack slot = this.missileSlot(i);
                boolean target = pass == 0
                        ? (!slot.isEmpty() && ItemStack.isSameItemSameTags(slot, moving))
                        : slot.isEmpty();
                if (!target) {
                    continue;
                }
                int space = MISSILE_SLOT_CAPACITY - slot.getCount();
                if (space <= 0) {
                    continue;
                }
                int take = Math.min(space, moving.getCount());
                ItemStack merged = slot.isEmpty() ? moving.copy() : slot.copy();
                merged.setCount(slot.isEmpty() ? take : slot.getCount() + take);
                this.setMissileSlot(i, merged);
                moving.shrink(take);
                moved += take;
            }
        }
        if (moved <= 0) {
            this.playerStatus(player, "四个弹位都满了（每格上限 "
                    + MISSILE_SLOT_CAPACITY + " 发）");
            return false;
        }
        // 先扣背包、再进弹位：moving 已经是余量
        player.getInventory().setItem(invSlot, moving.isEmpty() ? ItemStack.EMPTY : moving);
        player.getInventory().setChanged();
        // 选中格是空的就自动落到刚装好的格，玩家不用再点一次
        if (this.loadedMissile().isEmpty()) {
            this.selectNextLoaded();
        }
        ItemStack shown = this.loadedMissile().isEmpty() ? src : this.loadedMissile();
        this.playerStatus(player, String.format("已装填 ×%d · 弹位共 %d 发（%s）",
                moved, this.totalLoaded(), shown.getHoverName().getString()));
        return true;
    }

    /** 服务端：选中某个弹位（装填界面左键点击）。 */
    public boolean selectSlot(Player player, int index) {
        if (index < 0 || index >= MISSILE_SLOTS) {
            return false;
        }
        if (!this.canSwapMissile()) {
            this.playerStatus(player, "发射时序中无法切换弹位");
            return false;
        }
        this.setSelectedSlot(index);
        ItemStack stack = this.missileSlot(index);
        this.playerStatus(player, stack.isEmpty()
                ? "已选中 " + (index + 1) + " 号弹位（空）"
                : "已选中 " + stack.getHoverName().getString() + " ×" + stack.getCount());
        return true;
    }

    /**
     * 服务端：把指定弹位（{@code index < 0} = 当前选中格）的导弹取回背包。
     * 背包满则掉在脚边。
     */
    public boolean ejectMissile(Player player, int index) {
        if (!this.canSwapMissile()) {
            this.playerStatus(player, "发射时序中无法换弹");
            return false;
        }
        int i = index < 0 ? this.selectedSlot() : index;
        ItemStack cur = this.missileSlot(i);
        if (cur.isEmpty()) {
            return false;
        }
        this.setMissileSlot(i, ItemStack.EMPTY);
        giveOrDrop(player, cur);
        player.getInventory().setChanged();
        // 取走的是选中格：自动落到下一格有弹的弹位
        if (i == this.selectedSlot()) {
            this.selectNextLoaded();
        }
        this.playerStatus(player, "已取出 " + cur.getHoverName().getString()
                + " ×" + cur.getCount());
        return true;
    }

    private static void giveOrDrop(Player player, ItemStack stack) {
        if (stack.isEmpty()) {
            return;
        }
        if (!player.getInventory().add(stack)) {
            player.drop(stack, false);
        }
    }

    /** 直接给某个玩家发一条状态（弹位操作不一定有驾驶员）。 */
    private void playerStatus(Player player, String text) {
        player.displayClientMessage(Component.literal(text), true);
    }

    /** 消耗一发（发射时调用）：扣选中格；打空则自动转到下一格有弹的弹位。 */
    private void consumeMissile() {
        int i = this.selectedSlot();
        ItemStack cur = this.missileSlot(i);
        if (cur.isEmpty()) {
            return;
        }
        ItemStack left = cur.copy();
        left.shrink(1);
        this.setMissileSlot(i, left.isEmpty() ? ItemStack.EMPTY : left);
        if (left.isEmpty()) {
            this.selectNextLoaded();
        }
    }

    // ---------------------------------------------------------------- 轮组转动

    /**
     * 客户端：把<b>实际位移</b>换算成轮子转角（纯滚动，不靠 speed 同步）。
     *
     * <p>为什么用位移而不是 {@code speed}：{@code speed} 是本地预测量，别的玩家客户端
     * 上没有可信值；而位置每 tick 都会被载具包/插值更新，位移在两种视角下都成立。
     *
     * <p>方向：模型车头为 −Z，渲染时 {@code Y(180° − yaw)}，即 yaw=0 时车头朝世界 +Z，
     * 所以车头单位向量 = (−sin yaw, cos yaw)。前进时轮顶要朝前，绕 +X 轴的角度递减。
     */
    private void clientWheelTick() {
        this.wheelSpinPrev = this.wheelSpin;
        double x = this.getX();
        double z = this.getZ();
        if (!this.visPosInit) {
            this.visPosInit = true;
            this.visLastX = x;
            this.visLastZ = z;
            return;
        }
        double dx = x - this.visLastX;
        double dz = z - this.visLastZ;
        this.visLastX = x;
        this.visLastZ = z;
        double dist = Math.hypot(dx, dz);
        if (dist > 4.0D) {
            // 传送/区块重载造成的位置跳变：丢掉这一帧，避免轮子瞬间甩几百圈
            return;
        }
        double yawRad = Math.toRadians(this.getYRot());
        double forward = dx * -Math.sin(yawRad) + dz * Math.cos(yawRad);
        if (Math.abs(forward) < 1.0E-5D) {
            return;
        }
        this.wheelSpin -= (float) Math.toDegrees(forward / WHEEL_RADIUS);
        // 长跑后角度会累到很大：成对回绕，保持 prev/cur 连续（不会在插值时倒转）
        if (Math.abs(this.wheelSpin) > 36_000.0F) {
            float wrap = Math.copySign(36_000.0F, this.wheelSpin);
            this.wheelSpin -= wrap;
            this.wheelSpinPrev -= wrap;
        }
    }

    /** 渲染用：两 tick 之间插值后的轮子转角（度）。 */
    public float wheelSpin(float partialTicks) {
        return Mth.lerp(partialTicks, this.wheelSpinPrev, this.wheelSpin);
    }

    /** 渲染用：车身地形俯仰角（度，正 = 抬头）。 */
    public float terrainPitch(float partialTicks) {
        return Mth.lerp(partialTicks, this.terrainPitchPrev, this.terrainPitch);
    }

    /** 渲染用：车身地形侧倾角（度，正 = 右侧抬起）。 */
    public float terrainRoll(float partialTicks) {
        return Mth.lerp(partialTicks, this.terrainRollPrev, this.terrainRoll);
    }

    /** 渲染用：翻台阶/落地时的车身缓冲偏移（格）。 */
    public float bodyBounce(float partialTicks) {
        return Mth.lerp(partialTicks, this.bodyBouncePrev, this.bodyBounce);
    }

    /**
     * 客户端：10 轮独立探地，驱动悬挂行程与车身地形姿态（纯表现）。
     *
     * <p>观感对齐 ywzj 的 SuspensionUnit：10 个车轮各自给出地面高度，再用最前轴/
     * 最后轴、左轮/右轮的平均高差得到地形俯仰/侧倾，叠加加速点头、刹车抬头与
     * 转向外倾（ywzj 的 drivePitchTorque / driveRollTorque），经二阶弹簧平滑后
     * 交给渲染端。
     *
     * <p>⚠️ 车轮本身<b>不做</b>独立的升降/转向动画：sapsan 网格的 wheel 部件把
     * 轮胎和半轴切在了一起（wheel0/1 的顶点 x 跨到 ±0.844），单独平移或绕外端转向
     * 会把半轴从车体上甩出去。悬挂观感由「整车随地形倾斜 + 车身缓冲」承担。
     * 车身 Y 仍由原版碰撞决定，姿态不参与碰撞与同步，因此不会影响位置权威链路。
     */
    private void clientTerrainTick() {
        // 上一 tick 快照（渲染在两 tick 间插值）
        this.terrainPitchPrev = this.terrainPitch;
        this.terrainRollPrev = this.terrainRoll;
        this.bodyBouncePrev = this.bodyBounce;

        final double x = this.getX();
        final double y = this.getY();
        final double z = this.getZ();
        final double yawRad = Math.toRadians(this.getYRot());
        final double fx = -Math.sin(yawRad);
        final double fz = Math.cos(yawRad);
        // 模型 +X（车体右侧）在世界中的方向：Y(180° − yaw) 的像
        final double rx = -Math.cos(yawRad);
        final double rz = -Math.sin(yawRad);
        // 实际前向速度与偏航角速度（用位移/姿态差分，非本地驾驶员也成立）。
        // 首 tick 没有上一帧基准，直接给 0，避免用默认字段算出巨大的加速度/角速度。
        final boolean firstTerrainTick = !this.terrainInit;
        final double fwdSpeed = firstTerrainTick ? 0.0D
                : (x - this.terrainPrevX) * fx + (z - this.terrainPrevZ) * fz;
        final float yawRate = firstTerrainTick ? 0.0F
                : Mth.wrapDegrees(this.getYRot() - this.terrainPrevYaw);

        if (firstTerrainTick) {
            this.terrainInit = true;
            this.terrainPrevY = y;
            this.terrainPrevX = x;
            this.terrainPrevZ = z;
            this.terrainPrevYaw = this.getYRot();
            this.terrainPrevFwdSpeed = 0.0F;
            this.terrainPrevOnGround = this.onGround();
        }

        // ---- 台阶/落地冲击 → 车身视觉缓冲 ----
        boolean onGround = this.onGround();
        double dy = y - this.terrainPrevY;
        if (!this.terrainPrevOnGround && onGround) {
            // 落地：用上一 tick 的下落速度压缩悬挂（负速度 → 车身下沉再弹回）
            this.bodyBounceVel += (float) Mth.clamp(this.terrainAirDy * 0.9D, -0.30D, 0.0D);
        }
        if (onGround) {
            if (dy > 0.03D) {
                // 翻上台阶：车体瞬间抬高，视觉上先“压”一下再弹回
                this.bodyBounceVel -= Math.min(0.25D, dy * 0.9D);
            } else if (dy < -0.03D) {
                // 下台阶吸附：视觉上先“悬”一下再落下
                this.bodyBounceVel += Math.min(0.20D, -dy * 0.6D);
            }
        } else {
            this.terrainAirDy = Math.min(0.0D, dy);
        }
        this.bodyBounceVel += (0.0F - this.bodyBounce) * 0.35F;
        this.bodyBounceVel *= 0.65F;
        this.bodyBounce += this.bodyBounceVel;
        this.bodyBounce = Mth.clamp(this.bodyBounce, -0.30F, 0.25F);

        // ---- 10 轮探地：只取地面高度，用于拟合车身姿态 ----
        // 用「最前轴 vs 最后轴」「左侧平均 vs 右侧平均」而不是全点平面拟合：
        // 台阶边缘上全点拟合会把单轮高差放大成几十度，轴距实测值更接近真实俯仰。
        double frontSum = 0.0D;
        int frontCount = 0;
        double rearSum = 0.0D;
        int rearCount = 0;
        double leftSum = 0.0D;
        int leftCount = 0;
        double rightSum = 0.0D;
        int rightCount = 0;
        for (int i = 0; i < WHEEL_LOCAL_X.length; i++) {
            double fwd = -WHEEL_LOCAL_Z[i];
            double wx = x + fx * fwd + rx * WHEEL_LOCAL_X[i];
            double wz = z + fz * fwd + rz * WHEEL_LOCAL_X[i];
            double probeTop = y + MAX_STEP_HEIGHT + 0.05D;
            double top = this.maxCollisionTop(wx, wz, y - WHEEL_PROBE_BELOW, probeTop);
            // maxCollisionTop 返回的是「列内最高碰撞面」，低矮拱顶/墙顶可能高于扫描上界；
            // 那不是车轮下方的支撑面。
            boolean grounded = top != Double.NEGATIVE_INFINITY && top <= probeTop + 1.0E-6D;
            if (!grounded) {
                continue;
            }
            double hh = top - y;
            if (i <= 1) {                // 前轴（模型 z = −2.837）
                frontSum += hh;
                frontCount++;
            }
            if (i >= 8) {                // 后轴（模型 z = 4.163）
                rearSum += hh;
                rearCount++;
            }
            if ((i & 1) == 0) {          // 模型 x = −1.19（左侧）
                leftSum += hh;
                leftCount++;
            } else {                     // 模型 x = +1.19（右侧）
                rightSum += hh;
                rightCount++;
            }
        }

        float targetPitch = this.terrainPitch;
        float targetRoll = this.terrainRoll;
        boolean hasTerrainPitch = false;
        if (this.onGround() && frontCount > 0 && rearCount > 0) {
            // 前轴中心 z=−2.837、后轴中心 z=4.163 → 力臂 7.0 格
            double frontH = frontSum / frontCount;
            double rearH = rearSum / rearCount;
            targetPitch = Mth.clamp((float) Math.toDegrees(Math.atan2(frontH - rearH, 7.0D)),
                    -MAX_TERRAIN_TILT, MAX_TERRAIN_TILT);
            hasTerrainPitch = true;
        }
        if (this.onGround() && leftCount > 0 && rightCount > 0) {
            // 左右轮距 1.19 × 2 = 2.38 格
            double leftH = leftSum / leftCount;
            double rightH = rightSum / rightCount;
            targetRoll = Mth.clamp((float) Math.toDegrees(Math.atan2(rightH - leftH, 2.38D)),
                    -MAX_TERRAIN_TILT, MAX_TERRAIN_TILT);
        }
        // 坡度重力只认地形坡度：若把加速抬头/刹车点头也算进去，坡度项会和踏板形成正反馈。
        this.terrainSlopePitch += ((hasTerrainPitch ? targetPitch : 0.0F) - this.terrainSlopePitch)
                * 0.25F;
        // 加速抬头 / 刹车点头、转向外倾：对应 ywzj 悬挂求解里的 drivePitch/RollTorque。
        // 用位移差分而不是 speed 字段，别的玩家客户端也能看到同样的车身反应。
        if (onGround) {
            float accel = (float) fwdSpeed - this.terrainPrevFwdSpeed;
            targetPitch += Mth.clamp(accel * PITCH_ACCEL_GAIN, -MAX_DRIVE_TILT, MAX_DRIVE_TILT);
            targetRoll += Mth.clamp(yawRate * (float) fwdSpeed * ROLL_YAW_GAIN,
                    -MAX_DRIVE_TILT, MAX_DRIVE_TILT);
            targetPitch = Mth.clamp(targetPitch, -MAX_TERRAIN_TILT, MAX_TERRAIN_TILT);
            targetRoll = Mth.clamp(targetRoll, -MAX_TERRAIN_TILT, MAX_TERRAIN_TILT);
        }
        // 空中 / 接地点不足：保持当前姿态（不强行回正），让弹簧自然收敛
        this.terrainPitchVel += (targetPitch - this.terrainPitch) * ATTITUDE_SPRING;
        this.terrainPitchVel *= 1.0F - ATTITUDE_DAMPING;
        this.terrainPitch += this.terrainPitchVel;
        this.terrainRollVel += (targetRoll - this.terrainRoll) * ATTITUDE_SPRING;
        this.terrainRollVel *= 1.0F - ATTITUDE_DAMPING;
        this.terrainRoll += this.terrainRollVel;
        this.terrainPitch = Mth.clamp(this.terrainPitch, -MAX_TERRAIN_TILT, MAX_TERRAIN_TILT);
        this.terrainRoll = Mth.clamp(this.terrainRoll, -MAX_TERRAIN_TILT, MAX_TERRAIN_TILT);

        this.terrainPrevY = y;
        this.terrainPrevX = x;
        this.terrainPrevZ = z;
        this.terrainPrevYaw = this.getYRot();
        this.terrainPrevFwdSpeed = (float) fwdSpeed;
        this.terrainPrevOnGround = onGround;
    }

    // ---------------------------------------------------------------- tick

    @Override
    public void tick() {
        // 残骸：服务端停止底盘/筒体/武器逻辑，交给 WreckFx 燃烧演出（15 s 后爆炸移除）。
        if (!this.level().isClientSide && WreckFx.isWrecked(this)) {
            super.tick();
            WreckFx.tickWreck(this);
            return;
        }
        super.tick();
        if (this.spawnGraceTicks > 0) {
            this.spawnGraceTicks--;
        }
        if (this.serviceLockTicks > 0) {
            this.serviceLockTicks--;
        }

        // ---- 底盘物理：只有水平状态 + IDLE/FAULT 才允许移动 ----
        State st = this.state();
        boolean canDrive = (st == State.IDLE || st == State.FAULT) && this.tubeProgress() <= 0.02F;

        if (this.level().isClientSide) {
            // 同步字段是 20Hz 的，渲染需要 60fps 的平滑筒体角
            this.tubePrev = this.tubeSmooth;
            this.tubeSmooth = this.tubeProgress();

            // **本地玩家驾驶时客户端预测**：单人不经过服务端往返，移动/转向无延迟。
            // 别人驾驶的同一型号载具不做预测，只读服务端位置包。
            if (this.getControllingPassenger() instanceof Player p && p.isLocalPlayer()) {
                if (this.clientDismountFreezeTicks > 0) {
                    // 已发出离机意图：冻结预测，等服务器下机确认（见字段注释）
                    this.clientDismountFreezeTicks--;
                } else {
                    this.physicsTick(canDrive, clientThrottle, clientSteer);
                }
            } else {
                this.clientDismountFreezeTicks = 0;
            }
            this.clientWheelTick();
            this.clientTerrainTick();
            return;
        }

        // ---- 装填冷却 ----
        int reload = this.reloadTicks();
        if (reload > 0) {
            this.setReloadTicks(reload - 1);
        }

        // 有人驾驶时不再做服务端「整车身」位置回退：
        // 车身探针是轴对齐近似箱，连续台阶/斜坡上很容易把正常行驶误判成插进山体；
        // 服务端一旦把客户端预测的位置拽回 lastGood 并把速度清零，就会表现为
        // 「移动一顿一顿 / 原地不动」。有人驾驶的 TEL 和航空器一样以客户端
        // 碰撞/预测为准，服务端只做状态机与伤害结算。

        // 有人驾驶：位置/朝向由客户端载具包（ServerboundMoveVehiclePacket）同步，
        // 与原版船/矿车同一模型。服务端再积分一次会和客户端预测互相拉扯，
        // 表现为「车在原地抖 / 看不到移动」。
        // 无人时服务端只做重力与摩擦，避免空车悬空。
        // ---- 离机上升沿：记录「刚下机的驾驶员」并布防冻结窗口 ----
        // 客户端权威位置下，服务端副本落后 1~2 tick；不等客户端把末态交过来就开始
        // 无人物理，会把车从它真实停下的位置往回拽 —— 下机后「车在两处各站一个位置」
        // 就是这么来的（航空器走的是同一套 VehicleParkPayload 交接）。
        Player pilot = this.getControllingPassenger() instanceof Player p ? p : null;
        if (this.prevPilot != null && pilot == null) {
            this.lastExPilot = this.prevPilot;
            this.lastExPilotTick = this.tickCount;
            if (!this.parkHoldArmed) {
                this.parkHoldTicks = PARK_HOLD_TICKS;
                this.parkHoldArmed = true;
            }
        }
        this.prevPilot = pilot;

        if (pilot == null) {
            if (this.parkHoldTicks > 0) {
                // 冻结：等最终末态到达（adoptParkState 会清零）或超时。
                this.parkHoldTicks--;
                if (this.parkHoldTicks <= 0) {
                    this.parkHoldArmed = false;
                }
            } else {
                // 2026-12-06：无人时不再无条件「锁死底盘」（旧实现 speed*=0.5 / delta*=0.35，
                // 10 tick 内从满速掉到 0.1% —— 行驶中下车看上去就是「车瞬间停止」）。
                // 只有底盘**被主动锁死**（起竖/发射过程中、筒体未收回）才硬锁；
                // 其余情况走 {@link #coastTick()}：保留动量 + 线性滚阻（≈8.4 s 滑停）。
                // ⛔ 不能直接调 physicsTick(true, 0, 0)：那会跑车身探针与回退
                //    （轴对齐近似箱在台阶/斜坡上会误判，把正常滑行拽回原地）。
                if (canDrive) {
                    this.coastTick();
                } else {
                    this.physicsTick(false, 0.0F, 0.0F);
                }
            }
        }

        // ---- 状态机（始终服务端权威）----
        this.stateTick();
        // ---- 燃油/电力：每秒结算一次（行驶耗油、车载火控待机耗电）----
        if (pilot != null && this.level().getGameTime() % 20L == 0L) {
            boolean moving = Math.abs(this.speed) > 0.02D
                    || Math.abs(this.inputThrottle) > 0.02F;
            // 2026-11-21：行驶约 33 分钟、待机耗电约 2.8 小时
            VehicleResources.burn(this, moving ? 4 : 0, 1);
        }
        this.pendingAction = TelControlPayload.ACT_NONE;
    }

    // ---------------------------------------------------------------- 驻机交接（ParkableVehicle）

    /**
     * 客户端：在发出离机意图的同一 tick 冻结本地预测。
     *
     * <p>由 {@code IcbmClient.startTick} 在离机键按下时调用；只在客户端生效。
     * 冻结期间位置保持不变，{@code VehicleParkPayload} 送出的就是最终位置。
     *
     * <p>⚠️ 2026-12-06：<b>只在低速时冻结</b>。冻结是「跳过 physicsTick」实现的，
     * 行驶中按下车键会让车在 1 秒内一动不动 —— 实机反馈的「车瞬间停止」有一半
     * 来自这里（另一半是服务端采纳末态时把车速清零，已在 {@code adoptParkState} 修掉）。
     * 服务端现在不再限制下车速度，高速时继续按原预测滚动即可，末态由每 tick 采样
     * 的 park 帧给出，不需要靠冻结来对齐。
     */
    public void beginClientDismountFreeze() {
        if (this.level().isClientSide
                && Math.abs(this.speed) <= CLIENT_DISMOUNT_FREEZE_MAX_SPEED) {
            this.clientDismountFreezeTicks = CLIENT_DISMOUNT_FREEZE_TICKS;
        }
    }

    /** 客户端：取消离机冻结（例如 Shift 实际用于开装填菜单，而不是要下车）。 */
    public void cancelClientDismountFreeze() {
        if (this.level().isClientSide) {
            this.clientDismountFreezeTicks = 0;
        }
    }

    @Override
    public boolean canAdoptParkFrom(Player player) {
        if (this.level().isClientSide || this.isRemoved()) {
            return false;
        }
        Player pilot = this.getControllingPassenger() instanceof Player p ? p : null;
        if (pilot != null) {
            return pilot == player;
        }
        // 最终帧在「客户端已下机」之后才到：用「刚下机的驾驶员 + 接收窗口」校验，
        // 既认得出合法末态，也不会接受上一轮乘车留下的旧报文。
        if (player == this.lastExPilot
                && this.tickCount - this.lastExPilotTick <= PARK_ACCEPT_TICKS) {
            return true;
        }
        // 竞态兜底：STOP_RIDING 与本 tick 的末态包可能在同一网络批次里到达。
        // 此时 removePassenger 已经执行（lastExPilot 已写），但还没到服务端 tick；
        // prevPilot 仍是上一 tick 的驾驶员，最后一帧必须认，否则会被冻结超时后
        // 用服务端滞后位置接管 —— 表现就是下机瞬间瞬移。
        return player == this.prevPilot;
    }

    /**
     * 乘员离开的即时钩子：在 {@code stopRiding()} 当下就记录「刚下机的驾驶员」。
     *
     * <p>原来只靠服务端 tick 的上升沿检测，若离机末态包与 STOP_RIDING 在同一个
     * 网络批次里到达（尤其单机/低延迟），末态包会先于 tick 被 {@link #canAdoptParkFrom}
     * 拒绝；服务端随后冻结 40 tick，再用它自己落后 1~2 tick 的位置接管，
     * 客户端就会看到一次不正确的瞬移。
     */
    @Override
    protected void removePassenger(Entity passenger) {
        if (!this.level().isClientSide && passenger instanceof Player player) {
            this.lastExPilot = player;
            this.lastExPilotTick = this.tickCount;
        }
        super.removePassenger(passenger);
    }

    @Override
    public void adoptParkState(double x, double y, double z,
                               float yaw, float pitch, float roll,
                               double vx, double vy, double vz,
                               boolean finalState) {
        if (this.level().isClientSide || this.isRemoved()) {
            return;
        }
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite(yaw) || !Double.isFinite(vx)
                || !Double.isFinite(vy) || !Double.isFinite(vz)) {
            return;
        }
        this.setPos(x, y, z);
        this.setYRot(yaw);
        // 同步渲染插值基准，否则采纳瞬间车身会从旧朝向插值甩一圈
        this.yRotO = yaw;
        // TEL 的驱动力仍按「沿机头的纵向标量速度」记，但速度方向单独用 travelYaw
        // 还原（新的抓地模型允许速度方向与车头有轻微夹角）；末态必须把这个夹角
        // 一并交过去，否则接管第一 tick 会把车拽回机头方向。
        // ⚠️ 2026-12-06：不再因为「已经没人驾驶」就把车速清零。旧实现把 parked 的
        //    速度一律写 0，行驶中下车必然「车瞬间停止」；现在服务端带着采纳到的
        //    车速继续滑行（见 physicsTick 的零油门分支），位置一致性由「客户端此时
        //    已不是驾驶员 ⇒ 停止本地预测、只读服务端位置包」保证，不会出现两处位置。
        double rad = Math.toRadians(yaw);
        this.speed = vx * -Math.sin(rad) + vz * Math.cos(rad);
        if (Math.abs(vx) + Math.abs(vz) < 1.0E-6D) {
            this.travelYaw = yaw;
        } else {
            this.travelYaw = (float) Math.toDegrees(Math.atan2(-vx, vz));
        }
        this.steerAngle = 0.0F;
        // 竖直分量照常保留：车体略高于地面时还要正常落地。
        this.setDeltaMovement(vx, vy, vz);
        // 下机后先冻结无人物理：高延迟下中间帧会晚到，服务端若已经积分过位移，
        // 旧位置会把车往回拽。最终帧到达才解冻；中间帧只续期，超时自动解冻。
        this.parkHoldTicks = finalState
                ? 0
                : Math.max(this.parkHoldTicks, PARK_HOLD_EXTEND);
    }

    @Override
    public void endParkHold() {
        this.parkHoldTicks = 0;
        // parkHoldArmed 保持 true：本轮离机已布防过，避免离机上升沿重复冻结
    }

    @Override
    public void expectParkAck(int seq) {
        this.parkAckSeq = seq;
        this.parkGuardTicks = PARK_GUARD_TICKS;
    }

    @Override
    public void clearParkGuard() {
        this.parkAckSeq = -1;
        this.parkGuardTicks = 0;
    }

    @Override
    public void confirmPark(int seq, boolean accepted, double x, double y, double z) {
        if (!this.level().isClientSide || seq != this.parkAckSeq) {
            return;
        }
        this.parkAckSeq = -1;
        this.parkGuardTicks = 0;
        boolean localDriver = this.getControllingPassenger() instanceof Player p && p.isLocalPlayer();
        if (accepted && !localDriver) {
            // 已离机：钉回服务端采纳的末态，消掉最后一帧的滞后
            this.setPos(x, y, z);
            this.xo = x;
            this.yo = y;
            this.zo = z;
        }
    }

    /**
     * 客户端：驻机保护。回执到达前丢弃服务端位置包 —— 这些包是在服务端采纳末态
     * <b>之前</b>发出的，直接应用会先把车拽回旧位置，再被随后的正确位置弹回来。
     */
    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot,
                       int steps, boolean teleport) {
        if (this.level().isClientSide && this.parkGuardTicks > 0 && !teleport) {
            return;
        }
        if (teleport) {
            this.parkGuardTicks = 0;
        }
        super.lerpTo(x, y, z, yRot, xRot, steps, teleport);
    }

    /**
     * 无人滑行（2026-12-06）：驾驶员下车后车身保留动量自然减速，而不是原地锁死。
     *
     * <p>与 {@link #physicsTick(boolean, float, float)} 的区别只有两点，都是为了
     * <b>不在服务端跑车身探针</b>：
     * <ul>
     *   <li>不做 {@code tryStepUp} / {@code rollbackIfBodyBlocked} / {@code tryStepDown}
     *       —— 这套轴对齐近似箱在台阶与斜坡上会误判「插进山体」，把正常滑行拽回
     *       {@code lastGood} 并清零速度（{@code serverTick} 里「有人驾驶不回退」的
     *       注释就是这条坑的原始记录）；</li>
     *   <li>油门恒为 0，只吃 {@link #updateSpeed} 的线性滚阻。</li>
     * </ul>
     * 服务端的 {@code terrainSlopePitch} 恒为 0（只在本机预测里结算坡度重力），
     * 因此这里保留了同一项计算也不会引入服务端/客户端分歧。
     */
    private void coastTick() {
        Vec3 delta = this.getDeltaMovement();
        double dy = Math.max(delta.y - GRAVITY, -MAX_FALL_SPEED);
        if (this.onGround()) {
            if (Math.abs(this.speed) < 0.005D) {
                this.travelYaw = this.getYRot();
            }
            this.updateSpeed(0.0F);
            double slopeRad = Math.toRadians(Mth.clamp(this.terrainSlopePitch,
                    -MAX_TERRAIN_TILT, MAX_TERRAIN_TILT));
            this.speed -= GRAVITY * Math.sin(slopeRad) * SLOPE_GRAVITY_GAIN;
            this.speed = Mth.clamp(this.speed, -MAX_SPEED, MAX_SPEED);
            double rad = Math.toRadians(this.travelYaw);
            delta = new Vec3(-Math.sin(rad) * this.speed, dy, Math.cos(rad) * this.speed);
        } else {
            // 空中保留水平动量，只有重力接管（与 physicsTick 的失抓地分支一致）
            delta = new Vec3(delta.x, dy, delta.z);
        }
        this.setDeltaMovement(delta);
        if (!this.level().isLoaded(this.blockPosition())) {
            return;
        }
        this.move(MoverType.SELF, delta);
        if (this.onGround()) {
            Vec3 d = this.getDeltaMovement();
            this.setDeltaMovement(d.x, 0.0D, d.z);
        }
    }

    private void physicsTick(boolean canDrive, float throttle, float steer) {
        // 进入本 tick 前是否踩在地面上：下台阶吸附只在「上一 tick 还在地面」时生效
        boolean wasOnGround = this.onGround();
        // 车身回退保护：主碰撞箱只盖车头，中后段靠 bodyProbes 检查。
        // 已经卡在地形里时不做回退（否则永远出不来）。
        double prevX = this.getX();
        double prevY = this.getY();
        double prevZ = this.getZ();
        float prevYaw = this.getYRot();
        // 静止早退：无人、零速、落地、上一 tick 也没位移/转向时，车身探针没有信息量。
        // 基地里停 10 台 TEL 否则每 tick 要跑 30 个 2.4×3.2 的方块形状查询。
        // ⚠️ 只跳过探针；重力、move()、贴地吸附仍然照常执行。
        boolean stationary = this.onGround()
                && Math.abs(this.speed) < 1.0E-4D
                && this.getDeltaMovement().horizontalDistanceSqr() < 1.0E-6D
                && this.getX() == prevX && this.getY() == prevY && this.getZ() == prevZ
                && this.getYRot() == prevYaw;
        boolean bodyFreeBefore = stationary
                || !this.bodyProbesCollide(prevX, prevY, prevZ, prevYaw);

        Vec3 delta = this.getDeltaMovement();
        // 始终施加重力：贴地时 move 会把竖直位移解算回 0。
        // 旧写法的「onGround 时 dy=0」会让 onGround 每 tick 翻转（dy=0 的 move 不算落地），
        // 地面摩擦/吸附判定都跟着抖。
        double dy = Math.max(delta.y - GRAVITY, -MAX_FALL_SPEED);

        if (canDrive) {
            // 前轮转角先爬升（键盘 0/1 → 连续方向盘角度）；空中也照常打舵，
            // 只是轮胎离地，不产生偏航。
            this.updateSteerAngle(steer);
            if (this.onGround()) {
                if (Math.abs(this.speed) < 0.005D) {
                    // 静止时速度方向与车头对齐（必须在 updateSpeed 之前判定）：
                    // 否则刚放置/刚上车的第一次起步会沿 travelYaw 的世界默认值窜出去。
                    this.travelYaw = this.getYRot();
                }
                this.updateSpeed(throttle);
                // 坡度重力：沿车头方向的重力分量（平地 terrainPitch≈0）。
                // 只在本机预测里生效；服务端有人驾驶不积分、无人时 terrainPitch 恒为 0。
                double slopeRad = Math.toRadians(Mth.clamp(this.terrainSlopePitch,
                        -MAX_TERRAIN_TILT, MAX_TERRAIN_TILT));
                this.speed -= GRAVITY * Math.sin(slopeRad) * SLOPE_GRAVITY_GAIN;
                this.speed = Mth.clamp(this.speed, -MAX_SPEED, MAX_SPEED);
                if (Math.abs(this.speed) > 0.005D) {
                    float speedRatio = (float) Mth.clamp(
                            Math.abs(this.speed) / MAX_SPEED, 0.0D, 1.0D);
                    // 自行车模型：偏航率与车速成正比、与轴距成反比。速度带符号，
                    // 倒车打舵时车头自然反向偏转（与真车一致）；速度越低舵效越小，
                    // 去掉旧模型「低速也能近乎满速率原地转圈」的行为。
                    double yawStep = Math.toDegrees(Math.atan2(
                            this.speed * this.steerAngle
                                    * (1.0D - speedRatio * TURN_SPEED_FALLOFF),
                            WHEEL_BASE));
                    this.setYRot(this.getYRot() - (float) yawStep);
                    // 抓地回正：速度方向向车头收敛，但不瞬间跟随。高速抓地率下降
                    // → 车头已转、车身仍往原方向滑一点（轻微推头）。
                    float slip = Mth.wrapDegrees(this.travelYaw - this.getYRot());
                    float grip = GRIP_BASE - GRIP_SPEED_LOSS * speedRatio;
                    this.travelYaw -= slip * grip;
                }
                double rad = Math.toRadians(this.travelYaw);
                delta = new Vec3(-Math.sin(rad) * this.speed, dy, Math.cos(rad) * this.speed);
            } else {
                // 失去抓地（ywzj WheeledVehicle 同款）：空中不驱动、不转向，
                // 只有重力接管；水平动量原样保留，落地后轮胎才重新产生侧向力。
                delta = new Vec3(delta.x, dy, delta.z);
            }
        } else {
            // 锁死底盘：方向盘回正，水平速度快速衰减，竖直方向仍受重力（避免悬空）
            this.updateSteerAngle(0.0F);
            this.speed *= 0.5D;
            delta = new Vec3(delta.x * 0.35D, dy, delta.z * 0.35D);
        }
        this.setDeltaMovement(delta);

        if (!this.level().isLoaded(this.blockPosition())) {
            return;
        }
        this.move(MoverType.SELF, delta);
        if (this.onGround()) {
            Vec3 d = this.getDeltaMovement();
            this.setDeltaMovement(d.x, 0.0D, d.z);
        }

        // ---- 地形翻越：只有真正在行驶时处理，静止贴墙不做无谓探测 ----
        if (canDrive && Math.abs(this.speed) > 0.03D) {
            if (this.horizontalCollision) {
                if (this.tryStepUp()) {
                    this.speed *= STEP_SPEED_KEEP;
                    this.blockedLastTick = false;
                } else {
                    if (this.rollbackIfBodyBlocked(bodyFreeBefore, prevX, prevY, prevZ, prevYaw)) {
                        return;
                    }
                    // 翻不过去：按撞击损失动量，别让车顶着墙继续全速空转
                    this.onBlockedImpact();
                }
            } else {
                if (this.rollbackIfBodyBlocked(bodyFreeBefore, prevX, prevY, prevZ, prevYaw)) {
                    return;
                }
                this.blockedLastTick = false;
                this.tryStepDown(wasOnGround);
            }
        }
    }

    /**
     * 如果这一 tick 的位移/转向把车身中后段推进了方块，撤销位移与转向并结算撞击。
     *
     * @return 是否发生了回退
     */
    private boolean rollbackIfBodyBlocked(boolean bodyFreeBefore,
                                          double x, double y, double z, float yaw) {
        // 只在地面上做“车身中后段插进方块”的回退。
        // 下坡/腾空时车体仍是水平的，后段探针很容易扫到上坡侧的方块；
        // 此时如果回退并把竖直速度清零，车就会停在空中反复回退 —— 必须放行重力。
        if (!bodyFreeBefore || !this.onGround()
                || this.getDeltaMovement().y < -0.02D
                || !this.bodyProbesCollide(
                this.getX(), this.getY(), this.getZ(), this.getYRot())) {
            return false;
        }
        Vec3 motion = this.getDeltaMovement();
        this.setPos(x, y, z);
        this.setYRot(yaw);
        // 水平速度已被清零，速度方向一并回到回退前的车头方向，避免下一 tick
        // 沿被撤销的转向方向滑出去
        this.travelYaw = yaw;
        // 保留竖直速度：回退只处理水平插模，不能把下坠也一并取消。
        this.setDeltaMovement(0.0D, motion.y, 0.0D);
        this.onBlockedImpact();
        return true;
    }

    /**
     * 纵向速度积分（参照 ywzj_vehicle 的力/质量模型）。
     *
     * <p>每 tick 先按油门施加牵引力或制动力，再扣一道与运动方向相反的线性滚阻
     * （{@link #ROLLING_DECEL}，大小与速度无关）。这样：
     * <ul>
     *   <li>前进净加速度 = 牵引 − 滚阻 ≈ 0.006875 格/tick²，0→满速约 8.4 秒；</li>
     *   <li>松油门只剩滚阻，满速滑停同约 8.4 秒；</li>
     *   <li>反向踩油门 = 制动力 + 滚阻 ≈ 0.020625，满速刹停约 2.8 秒；</li>
     *   <li>坡道重力由 {@code physicsTick} 在之后叠加。</li>
     * </ul>
     * 极速仍由 {@link #MAX_SPEED} / {@link #MAX_REVERSE} 硬钳，手感与极速解耦。
     */
    private void updateSpeed(float throttle) {
        // 燃油耗尽：动力断开，只保留滚阻（与客户端预测同一规则）
        if (!VehicleResources.hasFuel(this)) {
            throttle = 0.0F;
        }
        if (throttle > 0.001F) {
            if (this.speed < 0.0D) {
                this.speed = Math.min(0.0D, this.speed + BRAKE_ACCEL * throttle);
            } else {
                this.speed = Math.min(MAX_SPEED, this.speed + FORWARD_ACCEL * throttle);
            }
        } else if (throttle < -0.001F) {
            if (this.speed > 0.0D) {
                this.speed = Math.max(0.0D, this.speed + BRAKE_ACCEL * throttle);
            } else {
                this.speed = Math.max(-MAX_REVERSE, this.speed + REVERSE_ACCEL * throttle);
            }
        }
        // 接地滚阻：始终与运动方向相反，线性大小（ywzj PhysicsEngine.decelerationByFriction）。
        if (this.speed > 0.0D) {
            this.speed = Math.max(0.0D, this.speed - ROLLING_DECEL);
        } else if (this.speed < 0.0D) {
            this.speed = Math.min(0.0D, this.speed + ROLLING_DECEL);
        }
        if (Math.abs(this.speed) < 1.0E-4D) {
            this.speed = 0.0D;
        }
    }

    /**
     * 前轮转角向输入值逼近（归一化 -1..1，正 = 左）。
     *
     * <p>打舵按 {@link #STEER_RATE} 爬升、松杆按 {@link #STEER_CENTER_RATE} 回正，
     * 对应 ywzj_vehicle WheeledVehicle 的 turnAngle 累加/回中；差别是键盘扳机键
     * 只有 0/1，所以把「方向盘缓动」放在这一层，下游的偏航才是连续量。
     */
    private void updateSteerAngle(float steer) {
        float target = Mth.clamp(steer, -1.0F, 1.0F);
        float rate = target == 0.0F ? STEER_CENTER_RATE : STEER_RATE;
        float diff = target - this.steerAngle;
        if (Math.abs(diff) <= rate) {
            this.steerAngle = target;
        } else {
            this.steerAngle += Math.copySign(rate, diff);
        }
    }

    /**
     * 车身中后段是否与方块相交。主碰撞箱只盖车头 2.8×2.8，必须靠这组探针
     * 才能阻止 10.4 格长的车体穿山。探针为轴对齐 2.8×3.2 方箱，沿车头方向
     * 放在 {@link #BODY_PROBE_FORWARD} 处。
     */
    private boolean bodyProbesCollide(double x, double y, double z, float yaw) {
        return this.bodyProbesCollide(x, y, z, yaw, 0.0D);
    }

    /**
     * @param inset 探针向内收缩量：服务端校验用 0.03 容忍客户端/服务端的微小位置差，
     *              只在车身确实深深插进方块时才回退
     */
    private boolean bodyProbesCollide(double x, double y, double z, float yaw, double inset) {
        double rad = Math.toRadians(yaw);
        double fx = -Math.sin(rad);
        double fz = Math.cos(rad);
        double h = BODY_PROBE_HALF;
        for (double forward : BODY_PROBE_FORWARD) {
            double cx = x + fx * forward;
            double cz = z + fz * forward;
            AABB box = new AABB(cx - h + inset,
                    y + inset + BODY_PROBE_STEP_TOLERANCE,
                    cz - h + inset,
                    cx + h - inset, y + HEIGHT - inset, cz + h - inset);
            if (this.blocksCollide(box)) {
                return true;
            }
        }
        return false;
    }

    /**
     * <b>只检查方块</b>的整箱碰撞，忽略乘客/其他实体。
     *
     * <p>不能使用 {@code level.noCollision(AABB)}：那个重载会把<b>舱内驾驶员</b>
     * 也算成碰撞物，而 {@code raised}/{@code entered} 箱体正好包住驾驶员 ——
     * 结果就是「有人驾驶时永远判抬上去会撞、空车却正常」。
     * 这正是导弹车顶着一格台阶上不去的根因。
     */
    private boolean blocksCollide(AABB box) {
        return this.level().getBlockCollisions(null, box).iterator().hasNext();
    }

    /**
     * 尝试翻越车前障碍。
     *
     * <p>与旧实现（{@code setPos(y + 1.0)}）的差别：
     * <ol>
     *   <li>抬升量取<b>实测碰撞面高度</b>而非恒定 1 格：半砖 0.5、楼梯 0.5、雪层 0.125
     *       都只抬实际高差，不会「先浮空一格再掉下来」；</li>
     *   <li>车头 5 点横向采样，斜着啃台阶、单侧轮胎压上马路牙子都能上去；</li>
     *   <li>任一采样点前方是 2 格以上的墙就整体放弃，杜绝「沿墙一格格爬到墙上」；</li>
     *   <li>抬升后用只查方块的整箱校验，头顶净空不足时不会把车塞进方块；
     *       并要求抬升后能带出 {@link #STEP_NUDGE} 格，避免「爬上去才发现过不去」地悬着。</li>
     * </ol>
     *
     * @return 是否成功翻越（false 表示这是墙，调用方应做撞击处理）
     */
    private boolean tryStepUp() {
        double sign = Math.signum(this.speed);
        if (sign == 0.0D) {
            return false;
        }
        double rad = Math.toRadians(this.getYRot());
        // 车头方向（倒车时指向车尾）；右向量与左右无关，采样对称使用
        double fx = -Math.sin(rad) * sign;
        double fz = Math.cos(rad) * sign;
        double rx = -Math.cos(rad);
        double rz = -Math.sin(rad);

        // 从贴合面开始，扫到车前 0.5 格：真实地形里车常被斜角/实体挡得差一点点没贴上，
        // 固定单点探针在这种情况下会「扫到平地 → 判定没有台阶」而卡死。
        double front = this.frontFaceDistance() + STEP_PROBE_PAD;
        double halfWidth = WIDTH * 0.5D;
        double rise = 0.0D;
        for (double extra = 0.0D; extra <= STEP_PROBE_BAND + 1.0E-6D; extra += STEP_PROBE_STEP) {
            double r = this.scanStepRise(fx, fz, rx, rz, front + extra, halfWidth);
            if (r < 0.0D) {
                return false;           // 至少一处是墙，整体翻不过去
            }
            if (r > 2.0E-3D) {
                rise = r;
                break;
            }
        }
        // 斜着开时碰撞箱角点比模型前脸先碰到台阶：前脸中线扫不到，补一次角点扫描
        if (rise <= 2.0E-3D) {
            double cornerRise = this.scanAabbCornerRise(fx, fz);
            if (cornerRise < 0.0D) {
                return false;
            }
            rise = cornerRise;
        }
        if (rise <= 2.0E-3D) {
            return false;               // 前方 0.5 格内没有实体台阶：多半是侧向擦碰
        }
        // +0.1mm 抬升，保证抬升后的箱底与台阶顶面「相切而不相交」
        double lift = rise + 1.0E-4D;
        AABB raised = this.getBoundingBox().move(0.0D, lift, 0.0D);
        if (this.blocksCollide(raised)) {
            return false;               // 抬上去会撞到头顶 / 侧面方块
        }
        // 抬升后必须能往前带出一点，否则就是「台阶顶上正好是过不去的低洞」：
        // 抬上去只会让整车悬在台阶边上，宁可判定为不可翻越。
        double nudge = STEP_NUDGE;
        AABB entered = raised.move(fx * nudge, 0.0D, fz * nudge);
        if (this.blocksCollide(entered)) {
            nudge = STEP_NUDGE * 0.4D;  // 贴得很紧时退到 4cm
            entered = raised.move(fx * nudge, 0.0D, fz * nudge);
            if (this.blocksCollide(entered)) {
                return false;
            }
        }
        // 整车身校验：主碰撞箱只在车头，抬上去时车尾可能仍在山体里。
        if (this.bodyProbesCollide(this.getX() + fx * nudge, this.getY() + lift,
                this.getZ() + fz * nudge, this.getYRot())) {
            return false;
        }
        this.setPos(this.getX() + fx * nudge, this.getY() + lift,
                this.getZ() + fz * nudge);
        Vec3 motion = this.getDeltaMovement();
        this.setDeltaMovement(motion.x, 0.0D, motion.z);
        this.setOnGround(true);
        this.fallDistance = 0.0F;
        return true;
    }

    /**
     * 在「距车心 dist、沿车头方向」的位置横向取样，求最大高差。
     *
     * <p>横向范围为模型车头半宽（2.8/2）；斜向行驶时轴对齐碰撞箱的角点
     * 会比模型前脸更早碰到台阶，另由 {@link #scanAabbCornerRise} 兜底。
     *
     * @return 高差（0 表示该处是平地或空列）；任一点前方是墙时返回 -1
     */
    private double scanStepRise(double fx, double fz, double rx, double rz,
                                double dist, double halfWidth) {
        double rise = 0.0D;
        for (int i = -STEP_PROBE_SAMPLES; i <= STEP_PROBE_SAMPLES; i++) {
            double off = i * (halfWidth / STEP_PROBE_SAMPLES);
            double px = this.getX() + fx * dist + rx * off;
            double pz = this.getZ() + fz * dist + rz * off;
            double top = this.maxCollisionTop(px, pz, this.getY(),
                    this.getY() + MAX_STEP_HEIGHT);
            if (top == Double.NEGATIVE_INFINITY) {
                continue;           // 该采样点前方是空列（缺口 / 已在空中）
            }
            double d = top - this.getY();
            if (d > MAX_STEP_HEIGHT) {
                return -1.0D;       // 墙
            }
            if (d > rise) {
                rise = d;
            }
        }
        return rise;
    }

    /**
     * 下台阶吸附：整车完全离开台面后，若落差不超过 {@link #MAX_STEP_HEIGHT}，
     * 直接落到下方地面，而不是先自由落体 0.08 格再砸下去。
     *
     * <p>只在上一个 tick 还踩着地面时尝试一次：真正开下悬崖时不做吸附，
     * 保持原有的自由落体手感。
     */
    private void tryStepDown(boolean wasOnGround) {
        if (!wasOnGround || this.onGround() || this.getDeltaMovement().y >= 0.0D) {
            return;
        }
        double sign = Math.signum(this.speed);
        if (sign == 0.0D) {
            return;
        }
        double rad = Math.toRadians(this.getYRot());
        double fx = -Math.sin(rad) * sign;
        double fz = Math.cos(rad) * sign;
        double rx = -Math.cos(rad);
        double rz = -Math.sin(rad);

        double front = this.frontFaceDistance() + STEP_PROBE_PAD;
        double halfWidth = WIDTH * 0.5D;
        double top = Double.NEGATIVE_INFINITY;
        for (int i = -STEP_PROBE_SAMPLES; i <= STEP_PROBE_SAMPLES; i++) {
            double off = i * (halfWidth / STEP_PROBE_SAMPLES);
            double px = this.getX() + fx * front + rx * off;
            double pz = this.getZ() + fz * front + rz * off;
            double t = this.maxCollisionTop(px, pz,
                    this.getY() - MAX_STEP_HEIGHT, this.getY() - 0.02D);
            if (t > top) {
                top = t;
            }
        }
        if (top == Double.NEGATIVE_INFINITY) {
            return;                 // 前方悬空超过 1 格：正常自由落体
        }
        double drop = this.getY() - top;
        if (drop <= 0.02D || drop > MAX_STEP_HEIGHT) {
            return;
        }
        // 少落 1mm，保证落地后箱底与地面「相切而不相交」
        double targetY = this.getY() - drop + 1.0E-3D;
        if (this.blocksCollide(
                this.getBoundingBox().move(0.0D, targetY - this.getY(), 0.0D))) {
            return;
        }
        if (this.bodyProbesCollide(this.getX(), targetY, this.getZ(), this.getYRot())) {
            return;
        }
        this.setPos(this.getX(), targetY, this.getZ());
        Vec3 motion = this.getDeltaMovement();
        this.setDeltaMovement(motion.x, 0.0D, motion.z);
        this.setOnGround(true);
        this.fallDistance = 0.0F;
    }

    /**
     * 探测某个水平位置、指定高度区间内最高的碰撞面顶部。
     *
     * @param fromY 扫描下界（含）
     * @param toY   扫描上界（含）
     * @return 碰撞面顶部的世界 Y；区间内没有任何碰撞体时返回 {@link Double#NEGATIVE_INFINITY}
     */
    private double maxCollisionTop(double x, double z, double fromY, double toY) {
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        int y0 = Mth.floor(fromY + 1.0E-3D);
        int y1 = Mth.floor(toY);
        double top = Double.NEGATIVE_INFINITY;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = y0; y <= y1; y++) {
            pos.set(bx, y, bz);
            BlockState state = this.level().getBlockState(pos);
            if (state.isAir()) {
                continue;
            }
            VoxelShape shape = state.getCollisionShape(this.level(), pos);
            if (shape.isEmpty()) {
                continue;
            }
            double t = y + shape.max(Direction.Axis.Y);
            if (t > top) {
                top = t;
            }
        }
        return top;
    }

    /**
     * 撞上翻不过去的障碍：按撞击速度损失动量，真正撞上去的那一刻给一次闷响 + 车头扬尘。
     *
     * <p>只在本机（客户端预测）路径触发 —— 服务端对有人驾驶的 TEL 不做物理积分。
     */
    private void onBlockedImpact() {
        if (this.blockedLastTick) {
            // 同一个障碍持续顶住：只结算一次速度损失/音效。
            // 旧写法每 tick 都 ×0.35，连续地形上几次误判就把速度压成 0，
            // 表现为「车还在动但突然原地不动」。
            return;
        }
        double before = Math.abs(this.speed);
        double sign = Math.signum(this.speed);
        this.speed *= CRASH_SPEED_KEEP;
        this.blockedLastTick = true;
        if (before < IMPACT_MIN_SPEED) {
            return;
        }
        double rad = Math.toRadians(this.getYRot());
        double fx = -Math.sin(rad) * sign;
        double fz = Math.cos(rad) * sign;
        double hitX = this.getX() + fx * 1.45D;
        double hitZ = this.getZ() + fz * 1.45D;
        this.level().playSound(null, hitX, this.getY() + 0.8D, hitZ, SoundEvents.STONE_BREAK,
                SoundSource.NEUTRAL, 1.1F, 0.55F);
        for (int i = 0; i < 6; i++) {
            this.level().addParticle(ParticleTypes.POOF,
                    hitX + (this.random.nextDouble() - 0.5D) * 1.6D,
                    this.getY() + 0.4D + this.random.nextDouble() * 0.9D,
                    hitZ + (this.random.nextDouble() - 0.5D) * 1.6D,
                    0.0D, 0.02D, 0.0D);
        }
    }

    private void stateTick() {
        switch (this.state()) {
            case IDLE -> {
                // 起竖由 toggleErect 直接切换；这里只处理「没起竖就按发射」的提示
                if (this.pendingAction == TelControlPayload.ACT_LAUNCH) {
                    this.status("请先起竖（V 键）");
                }
            }
            case PREPARE -> {
                this.setTube(this.tubeProgress() + 1.0F / ERECT_TICKS);
                if (this.tubeProgress() >= 1.0F) {
                    this.setTube(1.0F);
                    this.setState(State.READY);
                    this.setCountdown(SELF_CHECK_TICKS);
                    this.level().playSound(null, this.blockPosition(),
                            SoundEvents.BEACON_ACTIVATE, SoundSource.NEUTRAL, 1.6F, 1.0F);
                }
            }
            case READY -> {
                int cd = this.countdown();
                if (cd > 0) {
                    this.setCountdown(cd - 1);
                    if (cd - 1 == 0) {
                        this.status("自检完成，可以发射");
                    }
                }
                if (this.pendingAction == TelControlPayload.ACT_LAUNCH) {
                    this.tryLaunch();
                }
            }
            case LAUNCH -> {
                this.launchTimer++;
                // 首发在第 8 tick、第二发在第 48 tick（间隔 2 秒）：错开出筒时序
                if (this.salvoFired < SALVO_COUNT
                        && this.launchTimer >= LAUNCH_HOLD_TICKS + this.salvoFired * SALVO_GAP_TICKS) {
                    if (this.fireMissile(this.salvoFired)) {
                        this.salvoFired++;
                    } else {
                        this.salvoFired = SALVO_COUNT;   // 中止齐射（弹位已空 / 目标丢失）
                    }
                }
                if (this.launchTimer >= LAUNCH_SEQUENCE_TICKS) {
                    this.setState(State.RETRACT);
                }
            }
            case RETRACT -> {
                this.setTube(this.tubeProgress() - 1.0F / RETRACT_TICKS);
                if (this.tubeProgress() <= 0.0F) {
                    this.setTube(0.0F);
                    this.setState(State.IDLE);
                }
            }
            case FAULT -> {
                this.setTube(this.tubeProgress() - 1.0F / (RETRACT_TICKS * 2.0F));
                if (this.tubeProgress() <= 0.0F) {
                    this.setTube(0.0F);
                    this.setState(State.IDLE);
                }
            }
        }
    }

    private void tryLaunch() {
        if (this.countdown() > 0) {
            this.status("自检中，请等待");
            return;
        }
        if (this.reloadTicks() > 0) {
            this.status("装填中：" + (this.reloadTicks() / 20) + " 秒");
            return;
        }
        if (!this.hasTarget()) {
            this.status("未锁定目标（B 键锁定）");
            return;
        }
        if (this.missileKind() == null) {
            this.status("弹位为空 · 蹲下右键装入导弹");
            return;
        }
        // 出筒通道净空校验：导弹前 100 tick 是垂直上升，正上方有方块会立刻撞毁
        Vec3 muzzle = this.muzzlePosition();
        net.minecraft.world.phys.BlockHitResult block = this.level().clip(
                new net.minecraft.world.level.ClipContext(muzzle, muzzle.add(0.0D, 14.0D, 0.0D),
                        net.minecraft.world.level.ClipContext.Block.COLLIDER,
                        net.minecraft.world.level.ClipContext.Fluid.NONE, this));
        if (block.getType() != net.minecraft.world.phys.HitResult.Type.MISS) {
            this.status("发射筒上方被遮挡");
            return;
        }
        // 冷却记录放在所有校验之后：被遮挡/装填中不该白白吃掉 60 秒额度
        if (!this.launchAllowed()) {
            return;
        }
        // 电力闸门放在所有校验之后：自检/装填/遮挡等失败不应白扣电
        if (!VehicleResources.hasEnergy(this)) {
            this.status("电力不足 · 发射系统离线");
            return;
        }
        VehicleResources.consumeEnergy(this, 500);
        this.setState(State.LAUNCH);
        this.launchTimer = 0;
        this.salvoFired = 0;
        this.speed = 0.0D;
        this.level().playSound(null, this.blockPosition(), SoundEvents.PISTON_EXTEND,
                SoundSource.NEUTRAL, 1.8F, 0.55F);
    }

    /** 非 OP 玩家 60 秒一发；OP / 单机房主 / 无人机触发豁免。 */
    private boolean launchAllowed() {
        if (!(this.getControllingPassenger() instanceof ServerPlayer player)) {
            return true;
        }
        MinecraftServer server = player.getServer();
        if (server == null
                || player.hasPermissions(2)
                || server.isSingleplayerOwner(player.getGameProfile())) {
            return true;
        }
        long now = server.overworld().getGameTime();
        Long last = LAST_LAUNCH.get(player.getUUID());
        if (last != null && now - last < LAUNCH_COOLDOWN_TICKS) {
            long remain = (LAUNCH_COOLDOWN_TICKS - (now - last) + 19L) / 20L;
            this.status("发射冷却中：" + remain + " 秒（OP 可跳过）");
            return false;
        }
        LAST_LAUNCH.put(player.getUUID(), now);
        return true;
    }

    /** 筒口世界坐标（导弹出筒点）。 */
    public Vec3 muzzlePosition() {
        double localY = PIVOT_Y + CANISTER_LENGTH + 0.9D;
        // 筒体竖直后，其中轴线相对枢轴在模型的 −Z 侧约半个筒厚
        double localZ = PIVOT_Z - 0.53D;
        double a = Math.toRadians(180.0D - this.getYRot());
        double wx = localZ * Math.sin(a);
        double wz = localZ * Math.cos(a);
        return new Vec3(this.getX() + wx, this.getY() + localY, this.getZ() + wz);
    }

    /**
     * 发射一发。
     *
     * <p>型号取自弹位上那一发物品（{@link MissileItem.Kind}），不是固定值：
     * 装法塔赫就打法塔赫。弹位空则中止整个发射时序（齐射第二发不会凭空出现）。
     *
     * @return true = 确实打出一发
     */
    private boolean fireMissile(int index) {
        Vec3 target = this.target();
        MissileItem.Kind kind = this.missileKind();
        if (target == null || kind == null) {
            this.setState(State.RETRACT);
            this.status(kind == null ? "弹位已空 · 需重新装填" : "目标丢失 · 中止发射");
            return false;
        }
        Vec3 muzzle = this.muzzlePosition();
        IcbmMissileEntity missile =
                new IcbmMissileEntity(this.level(), this, muzzle, target, index, kind.modelId());
        this.consumeMissile();
        this.level().addFreshEntity(missile);
        this.setReloadTicks(RELOAD_TICKS);

        if (this.level() instanceof ServerLevel sl) {
            // 表现事件：筒口燃气 + 点火爆闪由客户端生成；服务端只广播事件
            IcbmNetwork.broadcast(sl, muzzle, IcbmEventPayload.EV_LAUNCH, 3.0F);
            sl.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE,
                    muzzle.x, muzzle.y - 0.6D, muzzle.z, 30, 0.7D, 0.4D, 0.7D, 0.02D);
            // 齐射两发用两段不同的出筒音：index 0 → fire_1，index 1 → fire_2
            SoundEvent launchSound = index == 0
                    ? IcbmRegistry.TEL_LAUNCH_1
                    : IcbmRegistry.TEL_LAUNCH_2;
            sl.playSound(null, muzzle.x, muzzle.y, muzzle.z,
                    launchSound, SoundSource.NEUTRAL, 4.0F, 1.0F);
            sl.playSound(null, this.getX(), this.getY(), this.getZ(),
                    SoundEvents.GENERIC_EXPLODE, SoundSource.NEUTRAL, 3.5F, 0.45F);
        }
        if (index + 1 < SALVO_COUNT && this.missileKind() != null) {
            this.status("首发出筒 · " + (SALVO_GAP_TICKS / 20) + " 秒后第二发");
        } else {
            this.status("发射完成 · 装填 " + (RELOAD_TICKS / 20) + " 秒");
        }
        return true;
    }

    /**
     * 碰撞箱偏心：让前脸落在车头而不是几何中心。
     *
     * <p>{@code Entity} 默认按 position ± width/2 生成方箱，而本车模型长 10.4 格、
     * 原点在中点，居中箱体会让「碰撞发生点」比车头晚 3.8 格——越障判定也跟着晚，
     * 表现就是车头陷入地形后卡住。
     */
    @Override
    protected AABB makeBoundingBox() {
        double rad = Math.toRadians(this.getYRot());
        double cx = this.getX() - Math.sin(rad) * BOX_FORWARD;
        double cz = this.getZ() + Math.cos(rad) * BOX_FORWARD;
        double h = WIDTH * 0.5D;
        return new AABB(cx - h, this.getY(), cz - h,
                cx + h, this.getY() + HEIGHT, cz + h);
    }

    /**
     * 前脸（模型车头方向）距实体原点的距离：碰撞箱前移量 + 半宽。
     *
     * <p>注意这是**模型前脸中心线**的距离。碰撞箱是轴对齐的，斜向行驶时
     * 最先接触台阶的是箱体角点（见 {@link #scanAabbCornerRise}），所以越障
     * 探测同时做「前脸 7 点扫描 + 箱体最前角点扫描」两套，缺一不可。
     */
    private double frontFaceDistance() {
        return BOX_FORWARD + WIDTH * 0.5D;
    }

    /** 轴对齐碰撞箱最靠车头方向的两个角点处，最高障碍相对车底的高差。 */
    private double scanAabbCornerRise(double fx, double fz) {
        double cx = this.getX() + fx * BOX_FORWARD;
        double cz = this.getZ() + fz * BOX_FORWARD;
        double h = WIDTH * 0.5D;
        double maxProj = Double.NEGATIVE_INFINITY;
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sz = -1; sz <= 1; sz += 2) {
                double px = cx + sx * h;
                double pz = cz + sz * h;
                double proj = (px - this.getX()) * fx + (pz - this.getZ()) * fz;
                if (proj > maxProj) {
                    maxProj = proj;
                }
            }
        }
        double rise = 0.0D;
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sz = -1; sz <= 1; sz += 2) {
                double px = cx + sx * h;
                double pz = cz + sz * h;
                double proj = (px - this.getX()) * fx + (pz - this.getZ()) * fz;
                if (proj < maxProj - 0.01D) {
                    continue;
                }
                // 沿车头方向偏 2~22cm 扫一小段：箱体角点可能正好压在方块角上，
                // 单点探针会落进相邻的空气列而漏判。
                for (double pad = 0.02D; pad <= 0.22D + 1.0E-6D; pad += 0.10D) {
                    double top = this.maxCollisionTop(px + fx * pad, pz + fz * pad,
                            this.getY(), this.getY() + MAX_STEP_HEIGHT);
                    if (top == Double.NEGATIVE_INFINITY) {
                        continue;
                    }
                    double d = top - this.getY();
                    if (d > MAX_STEP_HEIGHT) {
                        return -1.0D;
                    }
                    if (d > rise) {
                        rise = d;
                    }
                }
            }
        }
        return rise;
    }

    // ---------------------------------------------------------------- 交互 / 载员

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        // 手持燃油罐 / 电池：优先直接加注，不触发上车/装填界面
        if (VehicleResources.tryHandRefuel(this, player, hand)) {
            return InteractionResult.sidedSuccess(this.level().isClientSide);
        }
        if (this.level().isClientSide) {
            return InteractionResult.SUCCESS;
        }
        // 蹲下 + 右键 = 打开装填窗口（不改乘员状态，8 格内可用）
        if (player.isShiftKeyDown()) {
            if (player.distanceToSqr(this) > 64.0D) {
                return InteractionResult.PASS;
            }
            if (player instanceof ServerPlayer sp) {
                // 与 J-20 弹药舱相同：服务端直接打开箱子式弹位容器
                sp.openMenu(new TelMissileMenu.Provider(this));
            }
            return InteractionResult.CONSUME;
        }
        if (!this.getPassengers().isEmpty()) {
            return InteractionResult.PASS;
        }
        if (this.isServiceLocked()) {
            player.displayClientMessage(net.minecraft.network.chat.Component.translatable(
                    "entity.chinas-heavy-duty-steel-vehicles.service_lock"), true);
            return InteractionResult.FAIL;
        }
        // force：跳过原版下机后的 60 tick boardingCooldown（与航空器基类
        // tryBoard 同一约定），否则「刚下机立刻再上车」没反应
        player.startRiding(this, true);
        return InteractionResult.CONSUME;
    }

    @Override
    public net.minecraft.world.entity.LivingEntity getControllingPassenger() {
        List<Entity> passengers = this.getPassengers();
        if (passengers.isEmpty()) {
            return null;
        }
        Entity first = passengers.get(0);
        return first instanceof net.minecraft.world.entity.LivingEntity living ? living : null;
    }

    @Override
    protected boolean canAddPassenger(Entity passenger) {
        return this.getPassengers().isEmpty() && !this.isServiceLocked();
    }

    /**
     * 驾驶员落座在驾驶室（模型 −Z 前端，约 4.40 格），并向左偏 0.45 格。
     *
     * <p>座位偏移必须随车体 yaw 旋转，否则转弯后玩家会飘在车外。
     * 左向量 = 世界侧向 {@code (cos yaw, sin yaw)}，与车头 forward {@code (−sin, cos)} 正交。
     *
     * <p>地形有俯仰/侧倾时，座位再绕 {@link #TILT_PIVOT_Y} 随机体旋转
     * （与渲染端同一套姿态）；否则坡道上玩家会悬在已经斜掉的驾驶室外面。
     * 姿态只在客户端有值，服务端保持原固定座位。
     *
     * <p><b>坐姿高度按模型实测取值</b>（`sapsan_mesh.json` body 部件）：
     * 驾驶室顶棚板在 y=2.09~2.10，而座椅所在柱体的顶棚在 z −3.4~−2.6 之间是开口、
     * 地板面在 y=1.21 —— 模型本来就是个「敞顶驾驶室」。脚底 0.24、眼高 1.62 →
     * 相机 y ≈ 1.86，比风挡上沿 2.28 低 0.42；往后退到 4.40 后距风挡约 0.44 格。
     */
    @Override
    protected void positionRider(Entity passenger, Entity.MoveFunction moveFunction) {
        if (!this.hasPassenger(passenger)) {
            return;
        }
        double rad = Math.toRadians(this.getYRot());
        double fx = -Math.sin(rad);
        double fz = Math.cos(rad);
        double lx = Math.cos(rad);
        double lz = Math.sin(rad);
        // 座位在模型坐标系里的位置：模型 +X = 右侧，左侧座 = −SEAT_SIDE；车头 = 模型 −Z。
        // 地形姿态只在客户端有值（服务端 terrainPitch/Roll 恒为 0，保持原行为）。
        double px = -SEAT_SIDE;
        double py = SEAT_Y - TILT_PIVOT_Y;
        double pz = -SEAT_FORWARD;
        double pitch = this.level().isClientSide ? Math.toRadians(this.terrainPitch) : 0.0D;
        double roll = this.level().isClientSide ? Math.toRadians(this.terrainRoll) : 0.0D;
        // 与渲染器同序：先绕 Z 滚转、再绕 X 俯仰。
        double cr = Math.cos(roll);
        double sr = Math.sin(roll);
        double x1 = px * cr - py * sr;
        double y1 = px * sr + py * cr;
        double z1 = pz;
        double cp = Math.cos(pitch);
        double sp = Math.sin(pitch);
        double x2 = x1;
        double y2 = y1 * cp - z1 * sp;
        double z2 = y1 * sp + z1 * cp;
        double forward = -z2;
        double left = -x2;
        double up = y2 + TILT_PIVOT_Y;
        moveFunction.accept(passenger,
                this.getX() + fx * forward + lx * left,
                this.getY() + up,
                this.getZ() + fz * forward + lz * left);
    }

    // ---------------------------------------------------------------- 伤害 / 碰撞

    @Override
    public boolean hurt(DamageSource source, float amount) {
        // 守卫链与 J20Entity / AbstractAircraftEntity 同源：客户端 / 已移除 /
        // 非正伤害 / 出生保护 / 己方驾驶员误伤 / 同 tick 同源去重。
        if (this.level().isClientSide || this.isRemoved() || amount <= 0.0F
                || this.spawnGraceTicks > 0) {
            return false;
        }
        // 残骸：已经烧毁的载具不再吃任何伤害（等 WreckFx 15 s 后爆炸移除）
        if (WreckFx.isWrecked(this)) {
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
        float hp = Math.max(0.0F, this.health() - amount);
        this.entityData.set(DATA_HEALTH, hp);
        if (hp <= 0.0F) {
            this.ejectPassengers();
            // 残骸燃烧 15 s：不立即爆炸/移除（WreckFx 负责火焰粒子与最终爆炸）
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
    public void push(Entity entity) {
        // 重型车辆不被实体推动
    }

    /**
     * 视锥剔除包围盒：必须盖住**整台模型**的静态包络 ——
     * 车长 10.44 格（z 半长 5.3）、宽 2.4（x 半宽 1.3）、筒体竖起后高 8.1。
     * 之前用碰撞箱 inflate 的小盒子（z 半长仅 3.2），车头/车尾伸出盒外 2 格；
     * 视线沿车身方向时，中心盒一出视锥整辆车就被整体裁掉，
     * 看起来就是「结构显示不完整 / 一半凭空消失」。
     */
    @Override
    public AABB getBoundingBoxForCulling() {
        return new AABB(-1.6D, -0.3D, -5.6D, 1.6D, 8.4D, 5.6D)
                .move(this.getX(), this.getY(), this.getZ());
    }

    // ---------------------------------------------------------------- NBT / 同步

    @Override
    protected void defineSynchedData() {
        for (EntityDataAccessor<ItemStack> slot : DATA_SLOTS) {
            this.entityData.define(slot, ItemStack.EMPTY);
        }
        this.entityData.define(DATA_SELECTED, (byte) 0);
        this.entityData.define(DATA_STATE, State.IDLE.ordinal());
        this.entityData.define(DATA_TUBE, 0.0F);
        this.entityData.define(DATA_HEALTH, MAX_HEALTH);
        this.entityData.define(DATA_RELOAD, 0);
        this.entityData.define(DATA_COUNTDOWN, 0);
        this.entityData.define(DATA_HAS_TARGET, false);
        this.entityData.define(DATA_TARGET_X, 0.0F);
        this.entityData.define(DATA_TARGET_Y, 0.0F);
        this.entityData.define(DATA_TARGET_Z, 0.0F);
        VehicleResources.define(this.entityData, this);
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        State st = State.values()[Mth.clamp(tag.getInt("State"), 0, State.values().length - 1)];
        // 存档载入时 LAUNCH 时序已失效：直接转到回平，避免筒体永远竖着
        if (st == State.LAUNCH) {
            st = State.RETRACT;
        }
        this.setState(st);
        this.setTube(tag.getFloat("Tube"));
        this.entityData.set(DATA_HEALTH,
                tag.contains("Health") ? tag.getFloat("Health") : MAX_HEALTH);
        VehicleResources.load(this, tag);
        this.setReloadTicks(tag.getInt("Reload"));
        this.setCountdown(tag.getInt("Countdown"));
        if (tag.getBoolean("HasTarget")) {
            this.setTarget(new Vec3(tag.getDouble("TX"), tag.getDouble("TY"), tag.getDouble("TZ")));
        }
        if (tag.hasUUID("Owner")) {
            this.ownerUuid = tag.getUUID("Owner");
        }
        for (int i = 0; i < MISSILE_SLOTS; i++) {
            this.setMissileSlot(i, ItemStack.EMPTY);
        }
        net.minecraft.nbt.ListTag list = tag.getList("Missiles", net.minecraft.nbt.Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag c = list.getCompound(i);
            int idx = c.getByte("Slot") & 0xFF;
            if (idx < MISSILE_SLOTS) {
                this.setMissileSlot(idx, ItemStack.of(c));
            }
        }
        // 兼容旧档：单一弹位的 "Missile" 落到 0 号格
        if (list.isEmpty() && tag.contains("Missile")) {
            this.setMissileSlot(0, ItemStack.of(tag.getCompound("Missile")));
        }
        this.setSelectedSlot(tag.getByte("MissileSel"));
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putInt("State", this.state().ordinal());
        tag.putFloat("Tube", this.tubeProgress());
        tag.putFloat("Health", this.health());
        VehicleResources.save(this, tag);
        tag.putInt("Reload", this.reloadTicks());
        tag.putInt("Countdown", this.countdown());
        tag.putBoolean("HasTarget", this.hasTarget());
        Vec3 t = this.target();
        if (t != null) {
            tag.putDouble("TX", t.x);
            tag.putDouble("TY", t.y);
            tag.putDouble("TZ", t.z);
        }
        if (this.ownerUuid != null) {
            tag.putUUID("Owner", this.ownerUuid);
        }
        net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
        for (int i = 0; i < MISSILE_SLOTS; i++) {
            ItemStack stack = this.missileSlot(i);
            if (stack.isEmpty()) {
                continue;
            }
            CompoundTag c = stack.save(new CompoundTag());
            c.putByte("Slot", (byte) i);
            list.add(c);
        }
        tag.put("Missiles", list);
        tag.putByte("MissileSel", (byte) this.selectedSlot());
    }

    @Override
    public void moveTo(double x, double y, double z, float yaw, float pitch) {
        super.moveTo(x, y, z, yaw, pitch);
        // 首帧朝向：客户端经生成包创建时不会自动同步前值，否则会从 0° 插值到放置角
        this.yRotO = yaw;
        this.xRotO = pitch;
    }
}
