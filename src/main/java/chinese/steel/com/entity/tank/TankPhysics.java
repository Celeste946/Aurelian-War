package chinese.steel.com.entity.tank;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.DoubleSummaryStatistics;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * M1A2 履带坦克的<b>自研刚体物理</b>（移植自 ywzj_vehicle 的 {@code PhysicsEngine}
 * + {@code SuspensionUnit} + {@code PhysicsHelper}，数值取 {@code vehicles/m1a2.json}）。
 *
 * <h2>每 tick 流程（{@link #tick(Vec3)}）</h2>
 * <ol>
 *   <li>撤销上一步 {@code move()} 造成的竖直位移（竖直方向由悬挂求解器全权负责）；</li>
 *   <li>刷新物理盒与采样点 → 收集方块接触 / 车体支撑；</li>
 *   <li>自动爬台阶（{@link #climb}）；</li>
 *   <li>14 个悬挂各自采样地面（{@link TankSuspension#simulate()}）；</li>
 *   <li>冲击响应（侧面撞墙 / 顶面 / 触底）→ 摩擦减速 → 浮力；</li>
 *   <li><b>悬挂冲量求解</b>（8 子步 × 16 次迭代：弹簧 + 阻尼 + 行程限位 + 车体支撑 + 穿透修正）；</li>
 *   <li>写回姿态（俯仰 / 侧倾 / 偏航）、位置与速度。</li>
 * </ol>
 *
 * <h2>坐标系</h2>
 * 物理盒在<b>模型空间</b>（车头 −Z、+X 为车体左），姿态
 * {@code Q = Ry(180° − yaw) · Rx(pitch) · Rz(roll)}（与渲染器同源）。
 * 求解器内部的力臂用「偏航对齐系」（+Z = 原版视线方向），与 ywzj 保持一致：
 * 俯仰力臂 = −arm.z、侧倾力臂 = +arm.x。
 */
public final class TankPhysics {

    // ==================== 单位换算（ywzj PhysicsHelper）====================

    public static final float TICKS_PER_SECOND = 20.0F;
    public static final float TICKS_PER_SECOND_SQUARED = 400.0F;
    public static final float GRAVITY = 9.8F;
    /** 格/tick²：9.8 / 400 = 0.0245。 */
    public static final float G = GRAVITY / TICKS_PER_SECOND_SQUARED;

    public static double accelerationPerTick(double forceNewtons, double massKilograms) {
        return forceNewtons / massKilograms / TICKS_PER_SECOND_SQUARED;
    }

    public static float forcePerTick(float forceNewtons) {
        return forceNewtons / TICKS_PER_SECOND_SQUARED;
    }

    public static float dampingPerTick(float damping) {
        return damping / TICKS_PER_SECOND;
    }

    // ==================== M1A2 物理参数（vehicles/m1a2.json）====================

    public static final float MASS = 61_000.0F;
    public static final float FRICTION = 122_000.0F;
    public static final float SUSPENSION_RESPONSE = 0.25F;
    public static final float DENSITY = 8.0F;
    public static final float LIQUID_DAMPING = 0.1F;
    /** 重心相对物理盒中心的偏移（模型空间）。 */
    public static final Vec3 CENTER = Vec3.ZERO;

    private static final double BODY_CONTACT_SKIN = 0.02D;
    private static final double BODY_CONTACT_RECOVERY = 0.25D;
    private static final double BODY_CONTACT_SLOP = 0.002D;
    private static final int SUSPENSION_SUBSTEPS = 8;
    private static final int SOLVER_ITERATIONS = 16;
    /** 侧面碰撞的回弹系数。 */
    public static final float BOUNCE = 0.05F;
    /** 悬空时的角阻尼（接地时由悬挂阻尼接管）。 */
    public static final float ANGULAR_DAMPING_AIR = 0.96F;
    /**
     * 自动爬台阶的单次最大抬升（格）。
     *
     * <p>盒底高出轮底 0.45，所以翻 1 格台阶需要抬 1.55 左右；给 1.75 的余量。
     */
    public static final double MAX_UP_STEP = 1.75D;
    /** 自动爬升只针对「高出当前地面 1 格以内」的台阶；更高的墙按撞墙处理。 */
    private static final double MAX_CLIMB_RISE = 1.25D;
    /** 俯仰 / 侧倾角速度上限（rad/tick）。 */
    private static final double MAX_ANGULAR_VELOCITY = 0.08D;
    /** 后坐力放大系数：ywzj 公式 {@code 0.01 × recoil}，坦克按 4 倍取以便肉眼可见。 */
    private static final float RECOIL_SCALE = 4.0F;
    /** 后坐力造成的整车线速度冲量（格/tick 每单位 recoil）。 */
    private static final float RECOIL_PUSH = 0.03F;

    // ==================== 车体几何（烘焙实测，方块）====================

    /**
     * 物理盒全尺寸：车体宽 3.74 × 高 1.55 × 长 7.45 —— <b>只包车体，不含履带与负重轮</b>。
     *
     * <p>⚠️ 盒底必须高于轮底（留出悬挂行程）：实体碰撞箱就是这只盒子的世界 AABB，
     * 若盒底与轮底重合（y=0），悬挂一压缩盒底就会插进地面方块，原版
     * {@code move()} 的水平位移会被整段拦下 —— 表现正是「坦克完全开不动」。
     * 履带接地由 14 个悬挂负责，车体触地只在悬挂压死时由「车体支撑」约束处理。
     */
    public static final double BODY_WIDTH = 3.74D;
    public static final double BODY_HEIGHT = 1.55D;
    public static final double BODY_DEPTH = 7.45D;
    /** 物理盒中心（模型空间）：盒体覆盖 y∈[0.45, 2.0]、z∈[−3.775, 3.675]，底面高于轮底 0.45 格。 */
    public static final Vec3 CENTER_OFFSET = new Vec3(0.0D, 1.225D, -0.05D);
    /** 负重轮半径（轮心枢轴 y = 0.4875）。 */
    public static final double WHEEL_RADIUS = 0.4875D;
    /** 负重轮枢轴（模型空间）：左右各 7 个，z = −2.625 … 2.625 步长 0.875。 */
    public static final double WHEEL_X = 1.4375D;
    public static final double WHEEL_Z_FIRST = -2.625D;
    public static final double WHEEL_Z_STEP = 0.875D;

    private record BodyContacts(List<TankBodyOBB.SamplePoint> touchPoints,
                                Map<TankBodyOBB.SamplePoint, Double> supports) {
    }

    private record BodySupportContact(double pitchArm, double rollArm, double gap) {
    }

    private record SuspensionImpactContact(double pitchArm, double rollArm, double inverseEffectiveMass) {
    }

    private record SuspensionContact(TankSuspension unit, double compression, double minCompression,
                                     double maxCompression, double weight, double verticalArm,
                                     double pitchArm, double rollArm) {
    }

    private record SupportCorrection(double verticalArm, double pitchArm, double rollArm,
                                     double gap, double maxSpeed) {
    }

    private record CalibrationPoint(TankSuspension unit, Vec3 bottom, Vector3d arm) {
    }

    private final M1A2Entity vehicle;
    private final TankBodyOBB body;
    private final List<TankSuspension> suspensions = new ArrayList<>();
    private final Map<BlockPos, List<AABB>> blockCache = new HashMap<>();

    public final Vector3f velocity = new Vector3f();
    public final Vector3f velocityO = new Vector3f();
    private float suspensionPitchVelocity;
    private float suspensionRollVelocity;
    private boolean suspensionGrounded;
    /**
     * 上一 tick 求解器判定的接地状态（悬挂接地或车体触底）。
     *
     * <p>不能直接用原版 {@code Entity#onGround()}：实体每 tick 先 {@code move()}，
     * 而 {@code move()} 会按「竖直位移是否被拦」重写 {@code onGround} —— 稳态下
     * 竖直速度≈0，原版标志会被刷成 false，驱动链读它就永远不出力。
     */
    private boolean grounded;
    private float submergedRatio;
    private double climbStartHeight = Double.NaN;
    private boolean climbBlocked;
    private int stuckTick;

    public TankPhysics(M1A2Entity vehicle) {
        this.vehicle = vehicle;
        this.body = new TankBodyOBB(BODY_WIDTH, BODY_HEIGHT, BODY_DEPTH);
        // 14 个负重轮悬挂：刚度 / 阻尼 / 行程全部取 m1a2.json
        for (int side = 0; side < 2; side++) {
            double x = side == 0 ? WHEEL_X : -WHEEL_X;
            for (int i = 0; i < 7; i++) {
                double z = WHEEL_Z_FIRST + WHEEL_Z_STEP * i;
                this.suspensions.add(new TankSuspension(this,
                        new Vec3(x, WHEEL_RADIUS, z),
                        new Vec3(0.0D, -WHEEL_RADIUS, 0.0D),
                        462_946.428571F, 33_114.285714F, 32.0F,
                        0.2F, 0.2F, 0.15F, 0.1F));
            }
        }
        calibrateRestLengths();
    }

    public TankBodyOBB body() {
        return this.body;
    }

    public List<TankSuspension> suspensions() {
        return this.suspensions;
    }

    public int tickCount() {
        return this.vehicle.tickCount;
    }

    public boolean suspensionGrounded() {
        return this.suspensionGrounded;
    }

    /** 上一 tick 求解器判定的接地状态（驱动链用它决定是否出力）。 */
    public boolean isGrounded() {
        return this.grounded;
    }

    /** 模型空间 → 世界空间的姿态（与渲染器同源）。 */
    public Quaternionf bodyRotation() {
        return new Quaternionf()
                .rotateY((float) Math.toRadians(180.0D - this.vehicle.getYRot()))
                .rotateX((float) Math.toRadians(this.vehicle.getXRot()))
                .rotateZ((float) Math.toRadians(this.vehicle.getRoll()));
    }

    /** 模型空间向量 → 世界空间向量。 */
    public Vec3 rotate(Vec3 modelDirection) {
        Vector3f rotated = bodyRotation().transform(new Vector3f((float) modelDirection.x,
                (float) modelDirection.y, (float) modelDirection.z));
        return new Vec3(rotated);
    }

    /** 模型空间点 → 世界空间点。 */
    public Vec3 modelToWorld(Vec3 modelPoint) {
        return this.vehicle.position().add(rotate(modelPoint));
    }

    /** 重心（世界坐标）。 */
    public Vec3 getCenterOfMass() {
        return modelToWorld(CENTER_OFFSET.add(CENTER));
    }

    private Vec3 getLocalCenterOfMass() {
        return CENTER_OFFSET.add(CENTER);
    }

    // ==================== 方块碰撞查询 ====================

    public List<AABB> blockCollisionBoxes(AABB bounds) {
        List<AABB> boxes = new ArrayList<>();
        for (BlockPos pos : BlockPos.betweenClosed(
                BlockPos.containing(bounds.minX, bounds.minY, bounds.minZ),
                BlockPos.containing(bounds.maxX, bounds.maxY, bounds.maxZ))) {
            for (AABB box : blockCollisionBoxes(pos)) {
                if (box.intersects(bounds)) {
                    boxes.add(box);
                }
            }
        }
        return boxes;
    }

    /** 单个方块的碰撞盒（真实碰撞形状；每 tick 缓存，采样点大量重复命中同一格）。 */
    public List<AABB> blockCollisionBoxes(BlockPos pos) {
        List<AABB> cached = this.blockCache.get(pos);
        if (cached != null) {
            return cached;
        }
        Level level = this.vehicle.level();
        BlockState state = level.getBlockState(pos);
        List<AABB> boxes;
        if (state.isAir() || state.getCollisionShape(level, pos).isEmpty()) {
            boxes = List.of();
        } else {
            boxes = new ArrayList<>();
            for (AABB box : state.getCollisionShape(level, pos).toAabbs()) {
                boxes.add(box.move(pos));
            }
        }
        this.blockCache.put(pos, boxes);
        return boxes;
    }

    /** 该点上方是否留有开放空间（没有方块顶在脸上）—— 支撑面判据。 */
    public boolean isOpenSupportSurface(Vec3 position) {
        return blockCollisionBoxes(new AABB(position.x - BODY_CONTACT_SLOP,
                position.y + BODY_CONTACT_SLOP, position.z - BODY_CONTACT_SLOP,
                position.x + BODY_CONTACT_SLOP, position.y + BODY_CONTACT_SKIN,
                position.z + BODY_CONTACT_SLOP)).isEmpty();
    }

    public static boolean isHalfBlock(BlockState state) {
        if (state == null) {
            return false;
        }
        if (state.getBlock() instanceof SlabBlock) {
            return state.getValue(SlabBlock.TYPE) != SlabType.DOUBLE;
        }
        return state.hasProperty(BlockStateProperties.HALF);
    }

    // ==================== 悬挂自由长度标定 ====================

    /**
     * 按空载重力与力矩平衡标定各悬挂自由长度（ywzj {@code calibrateRestLengths}）。
     *
     * <p>力臂在「偏航对齐系」（+Z = 车头）里取：模型空间臂 (x, y, z) → (−x, y, −z)。
     */
    public void calibrateRestLengths() {
        Quaternionf rotation = bodyRotation();
        double bodyHalfHeight = (Math.abs(rotation.transform(new Vector3f(1.0F, 0.0F, 0.0F)).y) * this.body.width
                + Math.abs(rotation.transform(new Vector3f(0.0F, 1.0F, 0.0F)).y) * this.body.height
                + Math.abs(rotation.transform(new Vector3f(0.0F, 0.0F, 1.0F)).y) * this.body.depth) / 2.0D;
        double ground = CENTER_OFFSET.y - bodyHalfHeight;
        Vec3 center = getLocalCenterOfMass();
        List<CalibrationPoint> points = new ArrayList<>();
        // 微小正则项兼容共线支撑等退化布局
        Matrix3d stiffness = new Matrix3d().scaling(1.0E-9D);
        for (TankSuspension unit : this.suspensions) {
            Vec3 direction = new Vec3(rotation.transform(new Vector3f(0.0F, -1.0F, 0.0F)));
            if (direction.y >= -0.25D) {
                return;
            }
            double k = forcePerTick(unit.springStiffness());
            Vec3 bottom = unit.mountLocal().add(unit.supportLocal());
            ground = Math.min(ground, bottom.y);
            // 模型空间 → 偏航对齐系（绕 Y 转 180°）
            Vec3 arm = new Vec3(-(bottom.x - center.x), bottom.y - center.y, -(bottom.z - center.z));
            Vector3d a = new Vector3d(1.0D, -arm.z, arm.x).div(-direction.y);
            points.add(new CalibrationPoint(unit, bottom, a));
            stiffness.add(new Matrix3d(
                    k * a.x * a.x, k * a.x * a.y, k * a.x * a.z,
                    k * a.y * a.x, k * a.y * a.y, k * a.y * a.z,
                    k * a.z * a.x, k * a.z * a.y, k * a.z * a.z));
        }
        Vector3d deflection;
        try {
            deflection = stiffness.invert().transform(new Vector3d(MASS * G, 0.0D, 0.0D));
        } catch (RuntimeException e) {
            return;
        }
        double[] staticCompression = new double[points.size()];
        for (int i = 0; i < points.size(); i++) {
            staticCompression[i] = points.get(i).arm().dot(deflection);
            if (!Double.isFinite(staticCompression[i]) || staticCompression[i] < 0.0D) {
                return;
            }
        }
        // 留 0.01 格间隙，避免绑定轮底恰好贴地时重复托底
        ground -= 0.01D;
        for (int i = 0; i < points.size(); i++) {
            CalibrationPoint point = points.get(i);
            float rest = (float) (staticCompression[i]
                    + (point.bottom().y - ground) * point.arm().x);
            float maxCompression = (float) Math.max(0.2F, staticCompression[i] + 0.01D);
            point.unit().applyCalibration(rest, maxCompression);
        }
    }

    // ==================== 主 tick ====================

    public void tick(Vec3 force) {
        force = force.scale(1.0D / TICKS_PER_SECOND_SQUARED);
        this.blockCache.clear();
        // 悬挂车辆的竖直位移由求解器负责：先撤销本 tick move() 已经走掉的那一段
        double movedY = Math.abs(this.vehicle.deltaMovementO.y) < 0.001D
                ? 0.0D : this.vehicle.deltaMovementO.y;
        this.vehicle.setPos(this.vehicle.getX(), this.vehicle.getY() - movedY,
                this.vehicle.getZ());
        this.body.update(this.vehicle.position(), CENTER_OFFSET, bodyRotation());
        Vector3f[] axes = this.body.axes();
        this.climbBlocked = false;
        BodyContacts contacts = collectContacts(axes, this.vehicle.collision);
        if (this.vehicle.collision && climb(contacts.touchPoints())) {
            this.body.update(this.vehicle.position(), CENTER_OFFSET, bodyRotation());
            contacts = collectContacts(axes, true);
        }
        this.suspensionGrounded = false;
        this.velocityO.set(this.velocity);
        Vec3 current = this.vehicle.getDeltaMovement();
        this.velocity.set((float) current.x, (float) current.y, (float) current.z);
        for (TankSuspension suspension : this.suspensions) {
            suspension.simulate();
            this.suspensionGrounded |= suspension.isGrounded();
        }
        if (this.vehicle.collision) {
            motionByImpact(contacts.touchPoints(), axes);
        }
        decelerationByFriction(contacts.touchPoints());
        force = force.add(motionByBuoyancy());
        try {
            motionBySuspension(this.suspensions, contacts.supports());
        } finally {
            rightInLiquid();
        }
        this.vehicle.setDeltaMovement(new Vec3(this.velocity));
        this.vehicle.refreshAfterPhysics();
    }

    // ==================== 接触收集 ====================

    private BodyContacts collectContacts(Vector3f[] axes, boolean withBodySupports) {
        List<TankBodyOBB.SamplePoint> touchPoints = new ArrayList<>();
        for (TankBodyOBB.SamplePoint point : this.body.points()) {
            Vec3 position = new Vec3(point.world());
            BlockPos blockPos = BlockPos.containing(position);
            for (AABB box : blockCollisionBoxes(blockPos)) {
                if (box.contains(position)) {
                    point.setBlock(Vec3.atBottomCenterOf(blockPos),
                            this.vehicle.level().getBlockState(blockPos));
                    touchPoints.add(point);
                    break;
                }
            }
        }
        Map<TankBodyOBB.SamplePoint, Double> supports = withBodySupports
                ? collectBodySupports(axes) : new LinkedHashMap<>();
        for (TankBodyOBB.SamplePoint point : supports.keySet()) {
            if (!touchPoints.contains(point)) {
                touchPoints.add(point);
            }
        }
        return new BodyContacts(touchPoints, supports);
    }

    private Map<TankBodyOBB.SamplePoint, Double> collectBodySupports(Vector3f[] axes) {
        Map<TankBodyOBB.SamplePoint, Double> supports = new LinkedHashMap<>();
        for (TankBodyOBB.SamplePoint point : this.body.points()) {
            if (bodySupportAlignment(point, axes) <= 0.0D) {
                continue;
            }
            Vec3 position = new Vec3(point.world());
            BlockPos blockPos = BlockPos.containing(position.x, position.y - BODY_CONTACT_SKIN,
                    position.z);
            double supportHeight = Double.NEGATIVE_INFINITY;
            for (AABB box : blockCollisionBoxes(blockPos)) {
                double gap = position.y - box.maxY;
                if (position.x >= box.minX && position.x <= box.maxX
                        && position.z >= box.minZ && position.z <= box.maxZ
                        && gap <= BODY_CONTACT_SKIN
                        && (gap >= -BODY_CONTACT_RECOVERY
                        || point.face() == TankBodyOBB.Face.BOTTOM)) {
                    supportHeight = Math.max(supportHeight, box.maxY);
                }
            }
            if (supportHeight != Double.NEGATIVE_INFINITY
                    && isOpenSupportSurface(new Vec3(position.x, supportHeight, position.z))) {
                supports.put(point, supportHeight);
                point.setBlock(Vec3.atBottomCenterOf(blockPos),
                        this.vehicle.level().getBlockState(blockPos));
            }
        }
        return supports;
    }

    /** 该面能否被下方托住：外法线朝下时为正。 */
    private double bodySupportAlignment(TankBodyOBB.SamplePoint point, Vector3f[] axes) {
        return -this.body.outward(point.face(), axes).y;
    }

    // ==================== 悬挂冲量求解（核心）====================

    private void motionBySuspension(List<TankSuspension> suspensions,
                                    Map<TankBodyOBB.SamplePoint, Double> bodySupports) {
        this.grounded = false;
        float mass = MASS;
        Quaternionf bodyRotation = bodyRotation();
        Quaternionf yaw = new Quaternionf().rotateY((float) Math.toRadians(-this.vehicle.getYRot()));
        Quaternionf inverseYaw = new Quaternionf(yaw).invert();
        Vec3 centerLocal = getLocalCenterOfMass();
        Vector3f centerOffset = bodyRotation.transform(new Vector3f((float) (centerLocal.x - CENTER_OFFSET.x),
                (float) (centerLocal.y - CENTER_OFFSET.y), (float) (centerLocal.z - CENTER_OFFSET.z)));
        Vec3 centerWorld = this.vehicle.position().add(CENTER_OFFSET).add(new Vec3(centerOffset));
        double inverseMass = 1.0D / mass;
        Vec3 center = CENTER;
        double inversePitchInertia = 12.0D / (mass * Math.max(0.01D,
                this.body.height * this.body.height + this.body.depth * this.body.depth
                        + 12.0D * (center.y * center.y + center.z * center.z)));
        double inverseRollInertia = 12.0D / (mass * Math.max(0.01D,
                this.body.width * this.body.width + this.body.height * this.body.height
                        + 12.0D * (center.x * center.x + center.y * center.y)));
        List<SuspensionContact> contacts = new ArrayList<>();
        double supportHeight = 0.0D;
        double supportWeight = 0.0D;
        for (TankSuspension suspension : suspensions) {
            if (!suspension.isGrounded()) {
                continue;
            }
            double travelPerVertical = 1.0D / -suspension.direction().y;
            for (TankSuspension.SupportContact point : suspension.supportContacts()) {
                Vec3 support = point.position();
                Vector3f arm = inverseYaw.transform(support.subtract(centerWorld).toVector3f());
                contacts.add(new SuspensionContact(suspension, point.compression(),
                        point.minCompression(), point.maxCompression(), point.weight(),
                        travelPerVertical, -arm.z * travelPerVertical, arm.x * travelPerVertical));
                supportHeight += (support.y - centerWorld.y) * point.weight();
                supportWeight += point.weight();
            }
        }
        // 接地后的衰减由悬挂阻尼控制，只有悬空时使用空气角阻尼
        double angularRetention = contacts.isEmpty() ? ANGULAR_DAMPING_AIR : 1.0D;
        double pitchVelocity = this.suspensionPitchVelocity * angularRetention;
        double rollVelocity = this.suspensionRollVelocity * angularRetention;
        double pitchAcceleration = 0.0D;
        double rollAcceleration = 0.0D;
        if (!contacts.isEmpty()) {
            Vector3f acceleration = inverseYaw.transform(new Vector3f(
                    this.velocity.x - this.velocityO.x, 0.0F, this.velocity.z - this.velocityO.z));
            double leverY = supportHeight / supportWeight;
            // 簧载力臂设下限，避免低重心使行驶姿态响应反向
            double responseLever = Math.max(-leverY, this.body.height * 0.35D);
            double rollStiffness = 0.0D;
            double pitchStiffness = 0.0D;
            for (SuspensionContact contact : contacts) {
                double stiffness = forcePerTick(contact.unit().springStiffness()) * contact.weight();
                rollStiffness += stiffness * contact.rollArm() * contact.rollArm();
                pitchStiffness += stiffness * contact.pitchArm() * contact.pitchArm();
            }
            // 行驶力矩按静态偏角限幅，坡面支撑和碰撞不受此限
            double maxDrivePitchTorque = pitchStiffness * Math.toRadians(6.0D);
            double drivePitchTorque = Mth.clamp(
                    -mass * acceleration.z * responseLever * SUSPENSION_RESPONSE,
                    -maxDrivePitchTorque, maxDrivePitchTorque);
            pitchAcceleration = drivePitchTorque * inversePitchInertia;
            double maxDriveRollTorque = rollStiffness * Math.toRadians(8.0D);
            double driveRollTorque = Mth.clamp(
                    mass * acceleration.x * responseLever * SUSPENSION_RESPONSE,
                    -maxDriveRollTorque, maxDriveRollTorque);
            rollAcceleration = driveRollTorque * inverseRollInertia;
        }
        double verticalVelocity = this.velocity.y;
        List<BodySupportContact> bodyContacts = new ArrayList<>();
        for (Map.Entry<TankBodyOBB.SamplePoint, Double> entry : bodySupports.entrySet()) {
            Vec3 point = new Vec3(entry.getKey().world());
            Vector3f arm = inverseYaw.transform(point.subtract(centerWorld).toVector3f());
            double gap = point.y - entry.getValue();
            bodyContacts.add(new BodySupportContact(-arm.z, arm.x, gap));
        }
        List<SupportCorrection> corrections = new ArrayList<>();
        for (SuspensionContact contact : contacts) {
            corrections.add(new SupportCorrection(contact.verticalArm(), contact.pitchArm(),
                    contact.rollArm(), contact.maxCompression() - contact.compression(), 0.05D));
        }
        for (BodySupportContact contact : bodyContacts) {
            corrections.add(new SupportCorrection(1.0D, contact.pitchArm(), contact.rollArm(),
                    contact.gap(), 0.03D));
        }
        double[] impulses = new double[contacts.size()];
        double[] stopImpulses = new double[contacts.size()];
        double[] bodyImpulses = new double[bodyContacts.size()];
        double[] correctionImpulses = new double[corrections.size()];
        double dt = 1.0D / SUSPENSION_SUBSTEPS;
        double verticalDisplacement = 0.0D;
        double pitchDisplacement = 0.0D;
        double rollDisplacement = 0.0D;
        boolean bodyGrounded = false;
        for (int substep = 0; substep < SUSPENSION_SUBSTEPS; substep++) {
            verticalVelocity -= G * dt;
            // 仅在求解前限速，避免破坏求解后的不穿透约束
            pitchVelocity = Mth.clamp(pitchVelocity + pitchAcceleration * dt,
                    -MAX_ANGULAR_VELOCITY, MAX_ANGULAR_VELOCITY);
            rollVelocity = Mth.clamp(rollVelocity + rollAcceleration * dt,
                    -MAX_ANGULAR_VELOCITY, MAX_ANGULAR_VELOCITY);
            Arrays.fill(impulses, 0.0D);
            Arrays.fill(stopImpulses, 0.0D);
            Arrays.fill(bodyImpulses, 0.0D);
            for (int iteration = 0; iteration < SOLVER_ITERATIONS; iteration++) {
                for (int i = 0; i < contacts.size(); i++) {
                    SuspensionContact contact = contacts.get(i);
                    double verticalArm = contact.verticalArm();
                    double pitchArm = contact.pitchArm();
                    double rollArm = contact.rollArm();
                    double stiffness = forcePerTick(contact.unit().springStiffness()) * contact.weight();
                    double damping = dampingPerTick(contact.unit().damping()) * contact.weight();
                    double pointVelocity = verticalArm * verticalVelocity
                            + pitchArm * pitchVelocity + rollArm * rollVelocity;
                    double inverseEffectiveMass = verticalArm * verticalArm * inverseMass
                            + pitchArm * pitchArm * inversePitchInertia
                            + rollArm * rollArm * inverseRollInertia;
                    double contactCompression = contact.compression()
                            - verticalArm * verticalDisplacement
                            - pitchArm * pitchDisplacement
                            - rollArm * rollDisplacement;
                    double compression = Mth.clamp(contactCompression,
                            contact.minCompression(), contact.maxCompression());
                    // J = dt * (k * (compression - dt * v) - damping * v)
                    double velocityResponse = dt * (damping + dt * stiffness);
                    double residual = dt * stiffness * compression
                            - velocityResponse * pointVelocity - impulses[i];
                    double nextImpulse = contactCompression < contact.minCompression() ? 0.0D
                            : Math.max(0.0D, impulses[i]
                            + residual / (1.0D + velocityResponse * inverseEffectiveMass));
                    double deltaImpulse = nextImpulse - impulses[i];
                    impulses[i] = nextImpulse;
                    verticalVelocity += deltaImpulse * verticalArm * inverseMass;
                    pitchVelocity += deltaImpulse * pitchArm * inversePitchInertia;
                    rollVelocity += deltaImpulse * rollArm * inverseRollInertia;

                    // 行程限位
                    double minimumVelocity = Math.min(0.0D,
                            (contactCompression - contact.maxCompression()) / dt);
                    pointVelocity = verticalArm * verticalVelocity
                            + pitchArm * pitchVelocity + rollArm * rollVelocity;
                    double nextStopImpulse = Math.max(0.0D, stopImpulses[i]
                            + (minimumVelocity - pointVelocity) / inverseEffectiveMass);
                    double deltaStopImpulse = nextStopImpulse - stopImpulses[i];
                    stopImpulses[i] = nextStopImpulse;
                    verticalVelocity += deltaStopImpulse * verticalArm * inverseMass;
                    pitchVelocity += deltaStopImpulse * pitchArm * inversePitchInertia;
                    rollVelocity += deltaStopImpulse * rollArm * inverseRollInertia;
                }
                for (int i = 0; i < bodyContacts.size(); i++) {
                    BodySupportContact contact = bodyContacts.get(i);
                    double pointVelocity = verticalVelocity
                            + contact.pitchArm() * pitchVelocity
                            + contact.rollArm() * rollVelocity;
                    double inverseEffectiveMass = inverseMass
                            + contact.pitchArm() * contact.pitchArm() * inversePitchInertia
                            + contact.rollArm() * contact.rollArm() * inverseRollInertia;
                    double gap = contact.gap() + verticalDisplacement
                            + contact.pitchArm() * pitchDisplacement
                            + contact.rollArm() * rollDisplacement;
                    double minimumVelocity = gap >= 0.0D ? -gap / dt : 0.0D;
                    double nextImpulse = Math.max(0.0D, bodyImpulses[i]
                            + (minimumVelocity - pointVelocity) / inverseEffectiveMass);
                    double deltaImpulse = nextImpulse - bodyImpulses[i];
                    bodyImpulses[i] = nextImpulse;
                    verticalVelocity += deltaImpulse * inverseMass;
                    pitchVelocity += deltaImpulse * contact.pitchArm() * inversePitchInertia;
                    rollVelocity += deltaImpulse * contact.rollArm() * inverseRollInertia;
                }
            }
            // 穿透修正
            double verticalCorrection = 0.0D;
            double pitchCorrection = 0.0D;
            double rollCorrection = 0.0D;
            Arrays.fill(correctionImpulses, 0.0D);
            for (int iteration = 0; iteration < SOLVER_ITERATIONS; iteration++) {
                for (int i = 0; i < corrections.size(); i++) {
                    SupportCorrection contact = corrections.get(i);
                    double gap = contact.gap()
                            + contact.verticalArm() * (verticalDisplacement + verticalVelocity * dt)
                            + contact.pitchArm() * (pitchDisplacement + pitchVelocity * dt)
                            + contact.rollArm() * (rollDisplacement + rollVelocity * dt);
                    double minimumVelocity = gap >= 0.0D ? -gap / dt
                            : Math.min(contact.maxSpeed(),
                            Math.max(0.0D, -gap - BODY_CONTACT_SLOP) * 0.2D / dt);
                    double pointVelocity = contact.verticalArm() * verticalCorrection
                            + contact.pitchArm() * pitchCorrection
                            + contact.rollArm() * rollCorrection;
                    double inverseEffectiveMass = contact.verticalArm() * contact.verticalArm() * inverseMass
                            + contact.pitchArm() * contact.pitchArm() * inversePitchInertia
                            + contact.rollArm() * contact.rollArm() * inverseRollInertia;
                    double nextImpulse = Math.max(0.0D, correctionImpulses[i]
                            + (minimumVelocity - pointVelocity) / inverseEffectiveMass);
                    double deltaImpulse = nextImpulse - correctionImpulses[i];
                    correctionImpulses[i] = nextImpulse;
                    verticalCorrection += deltaImpulse * contact.verticalArm() * inverseMass;
                    pitchCorrection += deltaImpulse * contact.pitchArm() * inversePitchInertia;
                    rollCorrection += deltaImpulse * contact.rollArm() * inverseRollInertia;
                }
            }
            verticalDisplacement += (verticalVelocity + verticalCorrection) * dt;
            pitchDisplacement += (pitchVelocity + pitchCorrection) * dt;
            rollDisplacement += (rollVelocity + rollCorrection) * dt;
            for (double impulse : bodyImpulses) {
                bodyGrounded |= impulse > 1.0E-8D;
            }
        }
        this.velocity.y = (float) (this.climbBlocked ? Math.min(verticalVelocity, 0.0D) : verticalVelocity);
        this.suspensionPitchVelocity = (float) pitchVelocity;
        this.suspensionRollVelocity = (float) rollVelocity;
        // ---- 姿态写回：把求解器的俯仰 / 侧倾增量**直接累加到实体字段** ----
        //
        // ⚠️ 不要走「四元数复合 → getEulerAnglesYXZ 分解 → 写回字段」：joml 的
        // getEulerAnglesYXZ 与本项目的 Q = Ry(180°−yaw)·Rx(pitch)·Rz(roll) 约定不一致，
        // 分解再合成会**同时写坏俯仰与偏航**（实测 yaw=0 时分解出 pitch=−177°、车体被
        // 翻面；yaw=90 时分解出 pitch=90°；偏航还会逐 tick 漂移）—— 表现就是
        // 「悬挂失效 + 完全无法转向」。物理也**绝不触碰偏航**：偏航只由 TrackedDrive 决定。
        //
        // 符号约定：求解器在「偏航对齐系」（+Z = 车头、+X = 车体左）里解算
        //   · pitchDisplacement > 0 = 车头下沉；本项目 xRot > 0 = 车头抬起 ⇒ 取反
        //   · rollDisplacement  > 0 = 左（对齐系 +X）侧上抬；本项目 roll > 0 = 模型 +X 侧
        //     上抬，而模型 +X 在世界里是「车体右」⇒ 取反
        this.vehicle.setXRot(Mth.wrapDegrees(this.vehicle.getXRot()
                - (float) Math.toDegrees(pitchDisplacement)));
        this.vehicle.setRoll(Mth.wrapDegrees(this.vehicle.getRoll()
                - (float) Math.toDegrees(rollDisplacement)));
        // 大角度自回正（AllConfigs.selfRighting 同款）
        if (bodyGrounded && (Math.abs(Mth.wrapDegrees(this.vehicle.getXRot())) >= 75.0F
                || Math.abs(Mth.wrapDegrees(this.vehicle.getRoll())) >= 75.0F)) {
            this.vehicle.setXRot(0.0F);
            this.vehicle.setRoll(0.0F);
            this.suspensionPitchVelocity = 0.0F;
            this.suspensionRollVelocity = 0.0F;
        }
        // 补偿实体枢轴偏移，使角运动保持物理重心的位置
        Vector3f rotatedCenter = bodyRotation().transform(new Vector3f(
                (float) (centerLocal.x - CENTER_OFFSET.x), (float) (centerLocal.y - CENTER_OFFSET.y),
                (float) (centerLocal.z - CENTER_OFFSET.z)));
        this.vehicle.setPos(this.vehicle.position()
                .add(new Vec3(centerOffset.sub(rotatedCenter)))
                .add(0.0D, verticalDisplacement, 0.0D));
        this.vehicle.setOnGround(this.suspensionGrounded || bodyGrounded);
        this.grounded = this.suspensionGrounded || bodyGrounded;
    }

    // ==================== 冲击 / 触底 ====================

    private void motionByImpact(List<TankBodyOBB.SamplePoint> touchPoints, Vector3f[] axes) {
        boolean isStuck = false;
        Vec3 velocity = new Vec3(this.velocity);
        List<TankBodyOBB.SamplePoint> bottomContacts = new ArrayList<>();
        for (TankBodyOBB.SamplePoint point : touchPoints) {
            TankBodyOBB.Face face = point.face();
            if (face == TankBodyOBB.Face.LEFT || face == TankBodyOBB.Face.RIGHT
                    || face == TankBodyOBB.Face.FRONT || face == TankBodyOBB.Face.BACK) {
                // 允许攀爬：车身下半部的侧面接触不算撞墙
                if (!this.climbBlocked
                        && point.local().y < -this.body.height / 2.0D + this.body.spaceY) {
                    continue;
                }
                Vec3 normal = new Vec3(this.body.outward(face, axes)).normalize();
                if (this.climbBlocked) {
                    normal = new Vec3(normal.x, 0.0D, normal.z).normalize();
                }
                double normalVelocity = velocity.dot(normal);
                if (normalVelocity < 0.0D) {
                    // 朝面内运动：去掉法向分量（贴墙滑行）
                    velocity = velocity.subtract(normal.scale(normalVelocity));
                    isStuck = true;
                    this.stuckTick++;
                } else if (!this.climbBlocked) {
                    velocity = velocity.subtract(normal.scale(normalVelocity))
                            .add(normal.scale(BOUNCE));
                }
            } else if (face == TankBodyOBB.Face.TOP || face == TankBodyOBB.Face.BOTTOM) {
                if (velocity.y > -0.1D && point.local().y < -this.body.extents().y - 0.01F) {
                    continue;
                }
                if (face == TankBodyOBB.Face.BOTTOM) {
                    // 有悬挂：底面接触交给触底冲量求解
                    bottomContacts.add(point);
                    continue;
                }
                Vec3 axesY = new Vec3(axes[1]).normalize();
                double d = velocity.dot(axesY);
                if (d > 0.0D) {
                    velocity = velocity.subtract(axesY.scale(d));
                } else {
                    velocity = velocity.subtract(axesY.scale(d)).add(axesY.scale(-BOUNCE));
                }
            }
        }
        velocity = motionBySuspensionImpact(velocity, bottomContacts, axes);
        this.velocity.set((float) velocity.x, (float) velocity.y, (float) velocity.z);
        if (!isStuck) {
            this.stuckTick = Math.max(this.stuckTick - 1, 0);
        }
    }

    /** 触底冲量：车体底面压到方块时，允许重心随车身绕支点回落。 */
    private Vec3 motionBySuspensionImpact(Vec3 velocity,
                                          List<TankBodyOBB.SamplePoint> contacts,
                                          Vector3f[] axes) {
        if (contacts.isEmpty()) {
            return velocity;
        }
        double mass = MASS;
        double inverseMass = 1.0D / mass;
        double inversePitchInertia = 12.0D / (mass * Math.max(0.01D,
                this.body.height * this.body.height + this.body.depth * this.body.depth));
        double inverseRollInertia = 12.0D / (mass * Math.max(0.01D,
                this.body.width * this.body.width + this.body.height * this.body.height));
        Quaternionf yaw = new Quaternionf().rotateY((float) Math.toRadians(-this.vehicle.getYRot()));
        Quaternionf inverseYaw = new Quaternionf(yaw).invert();
        Vec3 centerWorld = getCenterOfMass();
        Vec3 normal = new Vec3(axes[1]).normalize();
        List<SuspensionImpactContact> constraints = new ArrayList<>();
        for (TankBodyOBB.SamplePoint contact : new LinkedHashSet<>(contacts)) {
            Vec3 arm = new Vec3(contact.world()).subtract(centerWorld);
            Vector3f torque = inverseYaw.transform(arm.cross(normal).toVector3f());
            double inverseEffectiveMass = inverseMass
                    + torque.x * torque.x * inversePitchInertia
                    + torque.z * torque.z * inverseRollInertia;
            constraints.add(new SuspensionImpactContact(torque.x, torque.z, inverseEffectiveMass));
        }
        double pitchVelocity = this.suspensionPitchVelocity;
        double rollVelocity = this.suspensionRollVelocity;
        double[] impulses = new double[constraints.size()];
        for (int iteration = 0; iteration < 32; iteration++) {
            double maxChange = 0.0D;
            for (int i = 0; i < constraints.size(); i++) {
                SuspensionImpactContact contact = constraints.get(i);
                double pointVelocity = velocity.dot(normal)
                        + contact.pitchArm() * pitchVelocity
                        + contact.rollArm() * rollVelocity;
                double nextImpulse = Math.max(0.0D,
                        impulses[i] - pointVelocity / contact.inverseEffectiveMass());
                double deltaImpulse = nextImpulse - impulses[i];
                impulses[i] = nextImpulse;
                velocity = velocity.add(normal.scale(deltaImpulse * inverseMass));
                pitchVelocity += deltaImpulse * contact.pitchArm() * inversePitchInertia;
                rollVelocity += deltaImpulse * contact.rollArm() * inverseRollInertia;
                maxChange = Math.max(maxChange,
                        Math.abs(deltaImpulse) * contact.inverseEffectiveMass());
            }
            if (maxChange < 1.0E-7D) {
                break;
            }
        }
        this.suspensionPitchVelocity = (float) pitchVelocity;
        this.suspensionRollVelocity = (float) rollVelocity;
        return velocity;
    }

    // ==================== 摩擦 / 浮力 ====================

    private void decelerationByFriction(List<TankBodyOBB.SamplePoint> touchPoints) {
        Vec3 velocity = new Vec3(this.velocity);
        if (!touchPoints.isEmpty() || this.suspensionGrounded) {
            // 悬挂接地摩擦只作用于水平运动，竖直回弹由弹簧和接触约束处理
            Vec3 frictionVelocity = this.suspensionGrounded
                    ? new Vec3(velocity.x, 0.0D, velocity.z) : velocity;
            double speed = frictionVelocity.length();
            if (speed > 1.0E-6D) {
                Vec3 slowed = frictionVelocity.scale(
                        Math.max(0.0D, speed - accelerationPerTick(FRICTION, MASS)) / speed);
                velocity = this.suspensionGrounded
                        ? new Vec3(slowed.x, velocity.y, slowed.z) : slowed;
            }
        }
        this.velocity.set((float) velocity.x, (float) velocity.y, (float) velocity.z);
    }

    private Vec3 motionByBuoyancy() {
        this.submergedRatio = 0.0F;
        TankBodyOBB cube = this.body;
        Vector3f[] axes = cube.axes();
        Vector3f extents = cube.extents();
        int samplesX = buoyancySamples(extents.x * 2.0F);
        int samplesY = 2;
        int samplesZ = buoyancySamples(extents.z * 2.0F);
        int sampleCount = samplesX * samplesY * samplesZ;
        double cubeVolume = cube.volume();
        double sampleVolume = cubeVolume / sampleCount;
        double displacedVolume = 0.0D;
        double displacedFluidMass = 0.0D;
        Level level = this.vehicle.level();
        for (int x = 0; x < samplesX; x++) {
            float localX = sampleCoordinate(extents.x, x, samplesX);
            for (int y = 0; y < samplesY; y++) {
                float localY = sampleCoordinate(extents.y, y, samplesY);
                for (int z = 0; z < samplesZ; z++) {
                    float localZ = sampleCoordinate(extents.z, z, samplesZ);
                    Vector3f worldPos = cube.localToWorld(new Vector3f(localX, localY, localZ));
                    BlockPos blockPos = BlockPos.containing(worldPos.x, worldPos.y, worldPos.z);
                    FluidState fluidState = level.getFluidState(blockPos);
                    if (fluidState.isEmpty()) {
                        continue;
                    }
                    double fluidSurface = blockPos.getY() + fluidState.getHeight(level, blockPos);
                    if (worldPos.y < fluidSurface) {
                        int fluidDensity = fluidDensity(fluidState);
                        if (fluidDensity > 0) {
                            displacedVolume += sampleVolume;
                            displacedFluidMass += sampleVolume * fluidDensity;
                        }
                    }
                }
            }
        }
        double buoyancyForce = G * MASS * displacedFluidMass / (DENSITY * 1000.0D * cubeVolume);
        double buoyancyAcceleration = buoyancyForce / MASS;
        this.submergedRatio = (float) (displacedVolume / cubeVolume);
        double damping = Mth.clamp(1.0D - LIQUID_DAMPING * this.submergedRatio, 0.0D, 1.0D);
        Vec3 velocity = new Vec3(this.velocity).scale(damping);
        if (buoyancyForce > 0.0D) {
            velocity = new Vec3(velocity.x, velocity.y * 0.5D, velocity.z);
        }
        velocity = velocity.add(0.0D, buoyancyAcceleration, 0.0D);
        this.velocity.set((float) velocity.x, (float) velocity.y, (float) velocity.z);
        return new Vec3(0.0D, buoyancyForce, 0.0D);
    }

    /** 原版没有流体密度 API（Forge 才有），这里按水 / 熔岩给固定值。 */
    private static int fluidDensity(FluidState state) {
        if (state.is(Fluids.WATER) || state.is(Fluids.FLOWING_WATER)) {
            return 1000;
        }
        if (state.is(Fluids.LAVA) || state.is(Fluids.FLOWING_LAVA)) {
            return 3000;
        }
        return 0;
    }

    private static int buoyancySamples(float size) {
        return Mth.clamp(Mth.ceil(size * 2.0F), 1, 8);
    }

    private static float sampleCoordinate(float extent, int sample, int sampleCount) {
        return -extent + extent * 2.0F * (sample + 0.5F) / sampleCount;
    }

    private void rightInLiquid() {
        if (this.submergedRatio <= 0.0F) {
            return;
        }
        float influence = (float) Math.sqrt(Mth.clamp(this.submergedRatio, 0.0F, 1.0F));
        this.vehicle.setXRot(rightInLiquid(this.vehicle.getXRot(), influence));
        this.vehicle.setRoll(rightInLiquid(this.vehicle.getRoll(), influence));
    }

    private static float rightInLiquid(float angle, float influence) {
        float step = Mth.clamp(Math.abs(Mth.wrapDegrees(angle)) * 0.2F, 1.5F, 6.0F) * influence;
        return Mth.approachDegrees(angle, 0.0F, step);
    }

    // ==================== 自动爬台阶 ====================

    public boolean climb(List<TankBodyOBB.SamplePoint> touchPoints) {
        TankBodyOBB cube = this.body;
        Vec3 bottomPosition = new Vec3(cube.localToWorld(
                new Vector3f(0.0F, -cube.extents().y + 0.01F, 0.0F)));
        if (!canSuspensionClimb(touchPoints, bottomPosition.y)) {
            return false;
        }
        List<TankBodyOBB.SamplePoint> climbPoints = new ArrayList<>(touchPoints.stream()
                .filter(p -> p.face() == TankBodyOBB.Face.FRONT
                        || p.face() == TankBodyOBB.Face.BOTTOM
                        || p.face() == TankBodyOBB.Face.BACK)
                .toList());
        if (climbPoints.isEmpty()) {
            return false;
        }
        if (this.vehicle.getXRot() < -15.0F) {
            return false;
        }
        DoubleSummaryStatistics stats = climbPoints.stream()
                .mapToDouble(p -> p.local().y)
                .summaryStatistics();
        double yRange = stats.getMax() - stats.getMin();
        double liftLimit = cube.spaceY * 2.0D;
        if (yRange >= liftLimit - BODY_CONTACT_SLOP
                || (yRange < cube.spaceY - BODY_CONTACT_SLOP
                && !(Math.abs(this.vehicle.getXRot()) < 0.1F
                && Math.abs(this.vehicle.getRoll()) < 0.1F))) {
            return false;
        }
        climbPoints.sort(Comparator.comparingDouble(p -> -p.blockPos().y));
        TankBodyOBB.SamplePoint liftPoint = climbPoints.get(0);
        double liftHeight = liftPoint.blockPos().y
                + (isHalfBlock(liftPoint.blockState()) ? 0.5D : 1.0D);
        // 只自动爬 1 格高的台阶；2 格以上的墙交给侧面碰撞（撞墙掉速）
        double groundY = Double.isNaN(this.climbStartHeight) ? bottomPosition.y : this.climbStartHeight;
        if (liftHeight - groundY > MAX_CLIMB_RISE) {
            return false;
        }
        double toLift = Mth.clamp(liftHeight - bottomPosition.y, 0.0D, MAX_UP_STEP);
        if (toLift <= 0.0D) {
            return false;
        }
        this.vehicle.setPos(this.vehicle.position().x, this.vehicle.position().y + toLift,
                this.vehicle.position().z);
        return true;
    }

    private boolean canSuspensionClimb(List<TankBodyOBB.SamplePoint> touchPoints,
                                       double bottomHeight) {
        List<TankBodyOBB.SamplePoint> obstacles = touchPoints.stream()
                .filter(point -> point.face() != TankBodyOBB.Face.TOP)
                .filter(point -> point.blockPos().y
                        + (isHalfBlock(point.blockState()) ? 0.5D : 1.0D) > bottomHeight + BODY_CONTACT_SLOP)
                .toList();
        if (obstacles.isEmpty()) {
            // 只有离开障碍并重新接地才能开始下一次爬升
            if (this.suspensionGrounded) {
                this.climbStartHeight = Double.NaN;
            }
            return true;
        }
        if (Double.isNaN(this.climbStartHeight)) {
            this.climbStartHeight = this.suspensions.stream()
                    .filter(TankSuspension::isGrounded)
                    .flatMap(unit -> unit.supportContacts().stream())
                    .mapToDouble(contact -> contact.position().y)
                    .min().orElse(Double.NaN);
            if (Double.isNaN(this.climbStartHeight)) {
                return false;
            }
        }
        double ceiling = this.climbStartHeight + Math.max(1.0D, structureLength() * 0.6D);
        Map<BlockPos, Boolean> climbable = new HashMap<>();
        for (TankBodyOBB.SamplePoint point : obstacles) {
            BlockPos pos = BlockPos.containing(point.blockPos());
            if (climbable.computeIfAbsent(pos, block -> hasReachableClimbSurface(block, ceiling))) {
                continue;
            }
            this.climbBlocked = true;
            return false;
        }
        return true;
    }

    private double structureLength() {
        return Math.max(this.body.width, this.body.depth);
    }

    private boolean hasReachableClimbSurface(BlockPos pos, double ceiling) {
        double surface = pos.getY();
        double clearance = Math.max(BODY_CONTACT_SKIN, this.body.height);
        AABB column = new AABB(pos.getX(), surface, pos.getZ(), pos.getX() + 1.0D,
                Math.max(surface + 1.0D, ceiling + clearance), pos.getZ() + 1.0D);
        List<AABB> boxes = blockCollisionBoxes(column);
        boxes.sort(Comparator.comparingDouble(box -> box.minY));
        for (AABB box : boxes) {
            if (box.minY > surface + BODY_CONTACT_SLOP) {
                return box.minY >= surface + clearance - BODY_CONTACT_SLOP;
            }
            surface = Math.max(surface, box.maxY);
            if (surface > ceiling + BODY_CONTACT_SLOP) {
                return false;
            }
        }
        return surface > pos.getY();
    }

    // ==================== 后坐力 ====================

    /**
     * 主炮后坐：按 ywzj 的悬挂分支给俯仰 / 侧倾角速度冲量，并沿炮轴反方向推车。
     *
     * @param fireDirection 开火方向（世界坐标）
     * @param recoil        武器后坐系数（ywzj 武器数据里的 {@code recoil}）
     */
    public void recoil(Vec3 fireDirection, float recoil) {
        Vector3f local = new Quaternionf()
                .rotateY((float) Math.toRadians(this.vehicle.getYRot()))
                .transform(fireDirection.normalize().toVector3f());
        float impulse = 0.01F * recoil * RECOIL_SCALE;
        this.suspensionPitchVelocity -= local.z * impulse;
        this.suspensionRollVelocity += local.x * impulse;
        Vec3 push = fireDirection.normalize().scale(-RECOIL_PUSH * recoil);
        this.vehicle.setDeltaMovement(this.vehicle.getDeltaMovement().add(push));
        this.velocity.set((float) this.vehicle.getDeltaMovement().x,
                (float) this.vehicle.getDeltaMovement().y,
                (float) this.vehicle.getDeltaMovement().z);
    }

    // ==================== 姿态写回 ====================
    //
    // ⚠️ 这里曾经有一个「四元数 → getEulerAnglesYXZ → 写回 xRot/yRot/roll」的 setRotation：
    // joml 的 getEulerAnglesYXZ 与本项目 Q = Ry(180°−yaw)·Rx(pitch)·Rz(roll) 的约定不一致，
    // 分解再合成会同时写坏俯仰与偏航（yaw=0 时分解出 pitch=−177° 车体翻面，偏航逐 tick 漂移）。
    // 现已删除：俯仰 / 侧倾在 motionBySuspension 里直接累加到实体字段，偏航只由 TrackedDrive 决定。
}
