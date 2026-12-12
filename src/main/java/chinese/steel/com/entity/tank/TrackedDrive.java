package chinese.steel.com.entity.tank;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * 履带行驶模型（移植自 ywzj_vehicle 的 {@code TrackedVehicle}，数值取
 * {@code vehicles/m1a2.json}）。
 *
 * <h2>双流（dual flow）差速</h2>
 * <ul>
 *   <li>转向速度以 {@link #TURN_ACCELERATION} 爬升到 {@code steering × maxTurn}；</li>
 *   <li>偏航直接加到车身朝向（原地也能中立转向），倒车时自动反舵；</li>
 *   <li>转向时前进速度 ×0.98（履带差速的能量损失）；</li>
 *   <li>驱动力矩按 {@code 油门 ≠ 0} 补偿地面摩擦，否则会被摩擦减速吃掉。</li>
 * </ul>
 */
public final class TrackedDrive {

    public static final float BRAKE_ACCELERATION = 0.025F;
    public static final float FORWARD_ACCELERATION = 0.01F;
    public static final float BACKWARD_ACCELERATION = 0.01F;
    public static final float MAX_SPEED_FORWARD = 0.83333336F;
    public static final float MAX_SPEED_BACKWARD = 0.41666668F;
    public static final float TURN_ACCELERATION = 1.0F;
    public static final float MAX_TURN = 2.0F;
    /** 涉水行驶（ywzj {@code canWade}）。 */
    public static final boolean CAN_WADE = true;

    private final M1A2Entity vehicle;
    private float forwardSpeed;
    private float turnSpeed;

    public TrackedDrive(M1A2Entity vehicle) {
        this.vehicle = vehicle;
    }

    /** 当前前进速度（格/tick，沿车头方向）。 */
    public float forwardSpeed() {
        return this.forwardSpeed;
    }

    /** 当前转向速度（度/tick，正值 = 右转）。 */
    public float turnSpeed() {
        return this.turnSpeed;
    }

    /**
     * 生成驱动力 / 运动输入。
     *
     * @param throttle 1 前进 / −1 倒车 / 0 松油门
     * @param steering 1 右 / −1 左 / 0
     */
    public Vec3 tickMove(int throttle, int steering) {
        Vec3 velocity = this.vehicle.getDeltaMovement();
        Vec3 direction = this.vehicle.forwardDirection();
        if (!this.vehicle.hasPower()) {
            // 断油 = 发动机停转：驱动链不出力，并且**不允许靠惯性继续滑行**。
            //
            // ⚠️ 这里以前只 return、不动 deltaMovement，车体只能靠物理摩擦
            // （FRICTION / MASS / 400 = 0.005 格/tick）慢慢减速 —— 满速 0.833 格/tick
            // 要 167 tick ≈ 8.3 秒才停，表现就是「没油了还能继续跑」。
            //
            // 现在直接清零水平速度（竖直分量留给悬挂求解器：清掉它会把车钉在半空
            // 或丢失下坠初速）。forwardSpeed / turnSpeed 同步归零后，DATA_SPEED /
            // DATA_TURN 也就报 0，客户端履带动画与引擎音随之停止。
            this.forwardSpeed = 0.0F;
            this.turnSpeed = 0.0F;
            this.vehicle.setDeltaMovement(new Vec3(0.0D, velocity.y, 0.0D));
            return Vec3.ZERO;
        }
        // ⚠️ 接地判据必须用物理求解器自己的标志：实体每 tick 先 move()，
        // 原版 onGround 会被 move() 按「竖直位移是否被拦」重写，稳态下恒为 false。
        boolean grounded = this.vehicle.physics().isGrounded()
                || (this.vehicle.isInWater() && CAN_WADE);
        float powerScale = this.vehicle.suspensionPowerScale();
        // 转向**不要求接地**：履带可以原地差速转向，腾空瞬间也不能把转向吞掉
        this.turnSpeed = Mth.approach(this.turnSpeed, steering * MAX_TURN * powerScale,
                TURN_ACCELERATION * powerScale);
        if (!grounded) {
            // 无牵引：只转朝向，速度保持惯性（不再加速）
            this.vehicle.setYRot(this.vehicle.getYRot() + this.turnSpeed);
            this.forwardSpeed = (float) velocity.dot(direction);
            return Vec3.ZERO;
        }
        Vec3 heading = this.vehicle.horizontalForward();
        moveDualFlow(velocity, direction, heading, throttle, powerScale, this.turnSpeed);
        return Vec3.ZERO;
    }

    private void moveDualFlow(Vec3 velocity, Vec3 direction, Vec3 heading,
                              int throttle, float powerScale, float turnSpeed) {
        float previousForwardSpeed = (float) velocity.dot(direction);
        float forwardSpeed = previousForwardSpeed;
        if (throttle == 0 && turnSpeed != 0.0F && forwardSpeed < 0.0F) {
            forwardSpeed = Math.min(0.0F, forwardSpeed + BRAKE_ACCELERATION);
        }
        forwardSpeed = applyThrottle(forwardSpeed, throttle, powerScale);
        // 转向幅度直接作用于车身朝向
        float yawStep = forwardSpeed < 0.0F ? -turnSpeed : turnSpeed;
        float speedRatio = MAX_SPEED_FORWARD > 0.0F
                ? Mth.clamp(Math.abs(forwardSpeed) / MAX_SPEED_FORWARD, 0.0F, 1.0F) : 0.0F;
        this.vehicle.setYRot(this.vehicle.getYRot() + yawStep * (1.0F + speedRatio / 5.0F));
        if (turnSpeed != 0.0F) {
            forwardSpeed *= 0.98F;
        }
        // 轴向加速
        velocity = velocity.add(direction.scale(forwardSpeed - previousForwardSpeed));
        // 水平转向：速度大小不变，方向跟新朝向
        double horizontalSpeed = velocity.dot(heading);
        Vec3 newHeading = this.vehicle.horizontalForward();
        Vec3 movement = new Vec3(newHeading.x * horizontalSpeed, velocity.y, newHeading.z * horizontalSpeed);
        applyDriveMovement(movement, forwardSpeed, turnSpeed, throttle != 0 && powerScale > 0.0F);
    }

    private float applyThrottle(float forwardSpeed, int throttle, float powerScale) {
        if (throttle == 0) {
            return forwardSpeed;
        }
        if (forwardSpeed * throttle < 0.0F) {
            return Mth.approach(forwardSpeed, 0.0F, BRAKE_ACCELERATION * powerScale);
        }
        float limit = throttle > 0 ? MAX_SPEED_FORWARD : MAX_SPEED_BACKWARD;
        if (Math.abs(forwardSpeed) >= limit) {
            return forwardSpeed;
        }
        float acceleration = throttle > 0 ? FORWARD_ACCELERATION : BACKWARD_ACCELERATION;
        return Mth.approach(forwardSpeed, throttle * limit, acceleration * powerScale);
    }

    private void applyDriveMovement(Vec3 movement, float forwardSpeed, float turnSpeed,
                                    boolean poweredDrive) {
        boolean compensateFriction = poweredDrive
                && Math.abs(forwardSpeed) <= (forwardSpeed >= 0.0F
                ? MAX_SPEED_FORWARD : MAX_SPEED_BACKWARD);
        this.vehicle.setDeltaMovement(compensateFriction && movement.horizontalDistanceSqr() > 0.0D
                ? compensateDriveFriction(movement) : movement);
        this.forwardSpeed = forwardSpeed;
        this.turnSpeed = turnSpeed;
    }

    /** 驱动状态下把地面摩擦减速补回来，否则牵引力会被 {@code decelerationByFriction} 吃掉。 */
    private Vec3 compensateDriveFriction(Vec3 velocity) {
        if (!this.vehicle.physics().isGrounded()) {
            return velocity;
        }
        Vec3 frictionVelocity = this.vehicle.physics().suspensions().stream()
                .anyMatch(TankSuspension::isGrounded)
                ? new Vec3(velocity.x, 0.0D, velocity.z) : velocity;
        double length = frictionVelocity.length();
        if (length < 1.0E-9D) {
            return velocity;
        }
        double compensation = TankPhysics.accelerationPerTick(TankPhysics.FRICTION, TankPhysics.MASS);
        return velocity.add(frictionVelocity.scale(compensation / length));
    }
}
