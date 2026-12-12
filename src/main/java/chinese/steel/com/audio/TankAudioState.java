package chinese.steel.com.audio;

import chinese.steel.com.entity.tank.M1A2Entity;
import chinese.steel.com.entity.tank.TrackedDrive;
import net.minecraft.util.Mth;

/**
 * <b>坦克音频状态推导</b>：把实体状态翻译成三个 0..1 的负载量。
 *
 * <p>放在主源集（不是 client）：服务端也需要这套判据来决定「什么时候播事件音」
 * （开火 / 刹车 / 启动 / 停车），客户端只读它算出的负载。若客户端各写一份，
 * 「服务端播了刹车声但客户端认为没刹车」这种分叉迟早出现。
 *
 * <h2>负载的三个定义（都不是随口取的）</h2>
 * <ol>
 *   <li><b>引擎负载</b> = {@code max(|车速|/极速, |转向|/最大转向 × 0.5, |加速度| 的冲击)}。
 *       只用速度会让「原地猛踩油门」完全没声（坦克起步 1.5 s 才动起来）；
 *       加进加速度后，起步瞬间就能听到转速上来。</li>
 *   <li><b>履带负载</b> = {@code |车速|/极速} 与 {@code |转向|/最大转向} 的较大者。
 *       原地转向（车速 0、转向满）必须响 —— 那是双流变速箱在打滑履带。</li>
 *   <li><b>炮塔负载</b> = 角速度 / 额定角速度，炮塔偏航与火炮俯仰取大者。</li>
 * </ol>
 *
 * <p>⚠️ 加速度项必须<b>限幅后作为加分项</b>，不能直接参与除法：物理 tick 是 20 Hz，
 * 一次碰撞或悬挂落地会产生 0.5 格/tick² 的瞬时值，直接映射会让引擎声瞬间飙满。
 */
public final class TankAudioState {

    /** 引擎负载中"加速度"项的上限（避免落地冲击把声音打满）。 */
    private static final float ACCEL_CAP = 0.18F;
    /** 加速度换算系数（格/tick² → 0..ACCEL_CAP）。 */
    private static final float ACCEL_SCALE = 6.0F;
    /** 转向对引擎负载的贡献系数：转向是轻载，只占一半权重。 */
    private static final float TURN_TO_LOAD = 0.5F;

    /** 一帧推导结果。 */
    public static final class Frame {
        /** 引擎 0..1（怠速层权重 = 1−load，加速层 = load）。 */
        public float engineLoad;
        /** 履带 0..1。 */
        public float trackLoad;
        /** 炮塔伺服 0..1。 */
        public float slewLoad;
        /** 是否该出声（驾驶员 + 油 + 未残骸）。 */
        public boolean engineRunning;
        /** 本 tick 是否触发刹车事件。 */
        public boolean braking;
        /** 车速（格/tick），刹车边沿检测用。 */
        public float speed;
    }

    /**
     * 从实体状态推导本 tick 的音频帧。
     *
     * @param prevSpeed 上一 tick 的车速（第一次调用传 {@link Float#NaN} 表示"无历史"）
     */
    public static Frame of(M1A2Entity tank, float prevSpeed) {
        Frame f = new Frame();
        // ⚠️ 必须用 trackSpeed()/trackTurnRate()，不能直接读 drive().forwardSpeed()：
        // 后者只在服务端赋值，客户端恒为 0 —— 客户端音频会静默失声。
        float speed = tank.trackSpeed();
        float turn = tank.trackTurnRate();
        f.speed = speed;

        boolean wrecked = chinese.steel.com.entity.WreckFx.isWrecked(tank);
        boolean crewed = tank.getControllingPassenger() != null;
        f.engineRunning = crewed && tank.hasPower() && !wrecked;

        float speedRatio = Math.abs(speed) / TrackedDrive.MAX_SPEED_FORWARD;
        float turnRatio = Math.abs(turn) / TrackedDrive.MAX_TURN;

        // 加速度：只在有历史时才有意义（首次 tick 的 prevSpeed 是 NaN）
        float accel = 0.0F;
        if (!Float.isNaN(prevSpeed)) {
            accel = Math.min(Math.abs(speed - prevSpeed) * ACCEL_SCALE, ACCEL_CAP);
        }

        f.engineLoad = Mth.clamp(Math.max(speedRatio, turnRatio * TURN_TO_LOAD) + accel,
                0.0F, 1.0F);
        f.trackLoad = Mth.clamp(Math.max(speedRatio, turnRatio), 0.0F, 1.0F);

        // 刹车：从"在跑"掉到"停住"的边沿。用 |speed| 的绝对值判定，
        // 倒车刹车同样要响（不能只认正速度）。
        f.braking = !Float.isNaN(prevSpeed)
                && Math.abs(prevSpeed) >= 0.12F
                && Math.abs(speed) < 0.05F;
        return f;
    }

    /** 炮塔/火炮角速度 → 0..1（度/tick 除以额定角速度）。 */
    public static float slewLoad(float turretYawRate, float gunPitchRate) {
        float rate = Math.max(Math.abs(turretYawRate), Math.abs(gunPitchRate));
        return Mth.clamp(rate / M1A2Entity.TURRET_YAW_SPEED, 0.0F, 1.0F);
    }

    /** 高于此角速度（度/tick）视为"在转" —— 低于它只是伺服抖动，不该出声。 */
    public static final float SLEW_DEADBAND = 0.4F;

    private TankAudioState() {
    }
}
