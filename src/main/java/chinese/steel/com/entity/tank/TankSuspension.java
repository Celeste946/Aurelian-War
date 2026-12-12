package chinese.steel.com.entity.tank;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * 单个负重轮悬挂单元（移植自 ywzj_vehicle 的 {@code SuspensionUnit}）。
 *
 * <h2>模型</h2>
 * <ul>
 *   <li>安装点 {@code mountLocal}（模型空间 = 轮心枢轴）沿<b>悬挂方向</b>（车体 −Y）伸出；</li>
 *   <li>从「绑定姿态的轮底」({@code mount + supportLocal}) 沿方向量到地面的距离 = 接触长度；</li>
 *   <li>压缩量 {@code compression = restLength − contactLength}；</li>
 *   <li>轮子的视觉位移 = {@code compression − restLength}（负值 = 下垂，正值 = 压入车体）。</li>
 * </ul>
 *
 * <p>自由长度 {@code restLength} 由 {@link TankPhysics#calibrateRestLengths()} 按空载重力与
 * 力矩平衡标定（ywzj 同款），不是直接用配置值。
 */
public final class TankSuspension {

    public static final double CONTACT_EPSILON = 0.001D;
    public static final double CONTACT_RECOVERY = 0.25D;

    /** 一次接地采样：位置 / 当前压缩 / 行程上下限 / 权重。 */
    public record SupportContact(Vec3 position, double compression, double minCompression,
                                 double maxCompression, double weight) {
    }

    private final TankPhysics physics;
    /** 悬挂安装点（模型空间，轮心枢轴）。 */
    private final Vec3 mountLocal;
    /** 安装点 → 绑定姿态轮底接触点（模型空间）。 */
    private final Vec3 supportLocal;
    private final float springStiffness;
    private final float damping;
    private final float acceleration;
    private final float cfgRestLength;
    private final float cfgMaxCompression;
    private final float maxExtension;
    private final float maxDroop;

    private float restLength;
    private float maxCompression;
    private float compression;
    private float contactCompression;
    private float extensionVelocity;
    private int extensionTick = Integer.MIN_VALUE;
    private boolean grounded;
    private final List<SupportContact> supportContacts = new ArrayList<>();

    public TankSuspension(TankPhysics physics, Vec3 mountLocal, Vec3 supportLocal,
                          float springStiffness, float damping, float acceleration,
                          float restLength, float maxCompression, float maxExtension,
                          float maxDroop) {
        this.physics = physics;
        this.mountLocal = mountLocal;
        this.supportLocal = supportLocal;
        this.springStiffness = springStiffness;
        this.damping = damping;
        this.acceleration = acceleration;
        this.cfgRestLength = restLength;
        this.cfgMaxCompression = Math.min(restLength, maxCompression);
        this.maxExtension = maxExtension;
        this.maxDroop = maxDroop;
        this.restLength = restLength;
        this.maxCompression = this.cfgMaxCompression;
        this.compression = getMinCompression();
        this.contactCompression = this.compression;
    }

    public Vec3 mountLocal() {
        return this.mountLocal;
    }

    public Vec3 supportLocal() {
        return this.supportLocal;
    }

    public float springStiffness() {
        return this.springStiffness;
    }

    public float damping() {
        return this.damping;
    }

    public float restLength() {
        return this.restLength;
    }

    public float compression() {
        return this.compression;
    }

    public boolean isGrounded() {
        return this.grounded;
    }

    public List<SupportContact> supportContacts() {
        return this.supportContacts;
    }

    public float getMaxCompression() {
        return Math.max(this.maxCompression, getMinCompression());
    }

    /** 压缩量以自由长度为零点；总下垂量以模型绑定位置为零点。 */
    public float getMinCompression() {
        return (float) Math.max(-this.maxExtension, this.restLength - this.maxDroop);
    }

    /** 轮子相对绑定姿态的视觉位移（模型 +Y）。 */
    public float visualOffset() {
        return this.compression - this.restLength;
    }

    /** 悬挂方向（世界坐标，单位向量）：车体 −Y。 */
    public Vec3 direction() {
        return new Vec3(this.physics.bodyRotation().transform(new Vector3f(0.0F, -1.0F, 0.0F)))
                .normalize();
    }

    /** 标定结果写回（{@link TankPhysics#calibrateRestLengths()}）。 */
    void applyCalibration(float restLength, float maxCompression) {
        this.restLength = restLength;
        this.maxCompression = maxCompression;
        this.compression = clampCompression(this.compression);
        this.contactCompression = this.compression;
    }

    private float clampCompression(float value) {
        return net.minecraft.util.Mth.clamp(value, getMinCompression(), getMaxCompression());
    }

    /** 每 tick 采样地面并推进行程。 */
    public void simulate() {
        Vec3 mountWorld = this.physics.modelToWorld(this.mountLocal);
        this.grounded = false;
        this.supportContacts.clear();
        this.compression = clampCompression(this.compression);
        this.contactCompression = this.compression;
        Vec3 direction = direction();
        if (direction.y >= -0.25D) {
            this.extensionVelocity = 0.0F;
            return;
        }
        double contactLength = findContactLength(mountWorld, direction, CONTACT_RECOVERY);
        this.contactCompression = contactLength == Double.POSITIVE_INFINITY
                ? getMinCompression() : (float) (this.restLength - contactLength);
        advanceCompression(clampCompression(this.contactCompression));
        if (contactLength > this.restLength - this.compression + CONTACT_EPSILON) {
            return;
        }
        Vec3 position = mountWorld.add(this.physics.rotate(this.supportLocal))
                .add(direction.scale(contactLength));
        this.supportContacts.add(new SupportContact(position, this.contactCompression,
                getMinCompression(), getMaxCompression(), 1.0D));
        this.grounded = true;
    }

    /** 行程推进：悬挂自身有伸缩加速度，不能一 tick 跳到位。 */
    private void advanceCompression(float target) {
        if (this.extensionTick == this.physics.tickCount()) {
            return;
        }
        this.extensionTick = this.physics.tickCount();
        float remaining = this.compression - target;
        if (remaining == 0.0F) {
            this.extensionVelocity = 0.0F;
            return;
        }
        if (this.extensionVelocity * remaining < 0.0F) {
            this.extensionVelocity = 0.0F;
        }
        float signedAcceleration = Math.copySign(
                this.acceleration / TankPhysics.TICKS_PER_SECOND_SQUARED, remaining);
        float travel = this.extensionVelocity + 0.5F * signedAcceleration;
        if (Math.abs(travel) >= Math.abs(remaining)) {
            this.compression = target;
            this.extensionVelocity = 0.0F;
        } else {
            this.compression = clampCompression(this.compression - travel);
            this.extensionVelocity += signedAcceleration;
        }
    }

    /**
     * 沿悬挂方向找地面：返回「绑定姿态轮底」到地面的距离（无接触 = +∞）。
     *
     * <p>允许 {@code recovery} 的轻微穿透恢复，避免触底后误判悬空。
     */
    private double findContactLength(Vec3 mount, Vec3 direction, double recovery) {
        double nearest = Double.POSITIVE_INFINITY;
        Quaternionf rotation = this.physics.bodyRotation();
        double maxLength = this.restLength - getMinCompression();
        double minLength = this.restLength - getMaxCompression();
        Vec3 origin = mount.add(this.physics.rotate(this.supportLocal));
        double probeMinLength = minLength - recovery;
        Vec3 compressedPoint = origin.add(direction.scale(minLength));
        Vec3 start = origin.add(direction.scale(probeMinLength));
        Vec3 end = origin.add(direction.scale(maxLength));
        AABB probe = new AABB(start, end).inflate(CONTACT_EPSILON);
        for (AABB box : this.physics.blockCollisionBoxes(probe)) {
            double length = (box.maxY - origin.y) / direction.y;
            Vec3 contact = origin.add(direction.scale(length));
            boolean onTop = contact.x >= box.minX - CONTACT_EPSILON
                    && contact.x <= box.maxX + CONTACT_EPSILON
                    && contact.z >= box.minZ - CONTACT_EPSILON
                    && contact.z <= box.maxZ + CONTACT_EPSILON
                    && length >= probeMinLength && length <= maxLength + CONTACT_EPSILON;
            if (!onTop) {
                if (!box.contains(compressedPoint)) {
                    continue;
                }
                contact = new Vec3(compressedPoint.x, box.maxY, compressedPoint.z);
            }
            if (!this.physics.isOpenSupportSurface(contact)) {
                continue;
            }
            nearest = Math.min(nearest, length);
        }
        return nearest;
    }
}
