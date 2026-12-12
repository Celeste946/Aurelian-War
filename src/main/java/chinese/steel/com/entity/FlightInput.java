package chinese.steel.com.entity;

/**
 * 飞行输入快照。
 *
 * <p>三轴字段是<b>按键按住状态</b>（W/S/A/D/Q/E → -1 / 0 / +1），不是平滑后的
 * 舵面指令。{@link FlightModel#step} 每 tick 把它们累加成增量杆量，松杆后按
 * 俯仰/坡度自动改平——与永无止境 {@code FixedWingVehicle} 的
 * {@code xRotInput += ±step} 同一条控制链。
 *
 * <p>机动脚本（{@code maneuverMode != 0}）写入的是<b>直接杆量</b>，step 不再累加。
 *
 * <p><b>鼠标瞄准</b>：{@code aimPitch/aimYaw} 是客户端玩家视线角（MC 约定），
 * {@code hasAim = true} 且没有按对应按键时，{@link FlightModel} 按 ywzj 的
 * {@code aim·up / aim·right} 生成俯仰杆、目标坡度和方向舵——鼠标指向哪，
 * 机头就追向哪；视线回地平线即自动改平。
 *
 * <p>轴向约定：
 * <ul>
 *   <li>{@code pitch} &gt; 0 = 抬头（S 键）</li>
 *   <li>{@code pitch} &lt; 0 = 低头（W 键）</li>
 *   <li>{@code turn} &gt; 0 = 右压杆（D 键，目标右坡度）</li>
 *   <li>{@code yaw} &gt; 0 = 右方向舵（E 键）</li>
 * </ul>
 *
 * <p>由客户端采集并打包为 C2S 报文（{@link chinese.steel.com.net.J20FlightInputPayload}）
 * 发送；服务端写入实体后由 {@link FlightModel} 消费。
 */
public final class FlightInput {

    /** 动作位掩码（bit 0~8 与主包一致；bit 9/10 武器开火，bit 11 热诱弹）。 */
    public static final int ACT_THROTTLE_UP = 1;
    public static final int ACT_THROTTLE_DOWN = 1 << 1;
    public static final int ACT_BRAKE = 1 << 2;
    public static final int ACT_AFTERBURNER = 1 << 3;
    public static final int ACT_SNEAK = 1 << 4;
    public static final int ACT_GEAR_TOGGLE = 1 << 5;
    /** 左键：PL-10 格斗弹（上升沿触发，见 J20ControlHandler 边沿检测）。 */
    public static final int ACT_FIRE_PRIMARY = 1 << 9;
    /** 右键：PL-15 中距弹。 */
    public static final int ACT_FIRE_SECONDARY = 1 << 10;
    /** 热诱弹：投放一对（上升沿触发；服务端开启一轮连投波次）。 */
    public static final int ACT_FLARE = 1 << 11;
    /** 中距弹（右键之外的第三武器槽）：仅多武器机型使用（F-14 的 AIM-7）。 */
    public static final int ACT_FIRE_TERTIARY = 1 << 12;
    /** 可变后掠翼：收翼（后掠角增大，按住连续变化）。 */
    public static final int ACT_SWEEP_IN = 1 << 13;
    /** 可变后掠翼：展翼（后掠角减小，按住连续变化）。 */
    public static final int ACT_SWEEP_OUT = 1 << 14;

    /**
     * 机炮（按住持续开火）。
     *
     * <p>⚠️ 这是 `short` 动作掩码的**最后一个空闲位**。再加动作就必须把
     * {@code J20FlightInputPayload.actions} 改成 int，否则最高位会被符号位吃掉。
     */
    public static final int ACT_FIRE_GUN = 1 << 15;

    public float pitch;
    public float turn;
    public float yaw;
    /**
     * 鼠标/相机瞄准角（MC 约定：pitch 正 = 向下，yaw 正 = 顺时针/右转）。
     * 客户端每 tick 写入玩家原始视线角，服务端用它与机体轴的点积生成
     * 「鼠标指向 → 俯仰杆 / 目标坡度」，对齐 ywzj {@code ControlUnit.xRot/yRot}。
     */
    public float aimPitch;
    public float aimYaw;
    /**
     * 本帧是否带有有效鼠标瞄准。客户端每 tick 置 true；服务端输入超时
     * {@link #reset()} 后为 false，飞控回退到「按当前姿态自动改平」，
     * 不会把机头拉向默认的 0° 航向。
     */
    public boolean hasAim;
    public int actions;

    public void reset() {
        this.pitch = 0;
        this.turn = 0;
        this.yaw = 0;
        this.aimPitch = 0;
        this.aimYaw = 0;
        this.hasAim = false;
        this.actions = 0;
    }

    public boolean has(int action) {
        return (this.actions & action) != 0;
    }

    public void set(int action, boolean value) {
        if (value) {
            this.actions |= action;
        } else {
            this.actions &= ~action;
        }
    }

    public FlightInput copyFrom(FlightInput other) {
        this.pitch = other.pitch;
        this.turn = other.turn;
        this.yaw = other.yaw;
        this.aimPitch = other.aimPitch;
        this.aimYaw = other.aimYaw;
        this.hasAim = other.hasAim;
        this.actions = other.actions;
        return this;
    }
}
