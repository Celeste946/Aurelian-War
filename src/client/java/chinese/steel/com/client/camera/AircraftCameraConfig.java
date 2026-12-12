package chinese.steel.com.client.camera;

import net.minecraft.util.Mth;

/**
 * 飞机相机子系统的<b>可调参数</b>（1:1 复刻主包 {@code F16bClientConfig} 的相机部分）。
 *
 * <h2>为什么单独拆出来</h2>
 * 主包把这几个值放在自己的客户端配置里（{@code config/chinese-steel-client.json}），
 * 并配了一个设置界面。本模组的相机架构要与之一致，但<b>不引入配置系统</b> ——
 * 这里做成纯内存常量持有者：默认值、夹紧范围与主包逐项相同，
 * {@link #setCameraDistance} 等 setter 也保留（未来接 GUI 时零改动）。
 *
 * <h2>四项参数各自解决什么</h2>
 * <ul>
 *   <li>{@link #cameraDistance()}：第三人称机位在机尾方向的基准距离。
 *       {@code JetCameraController} 会把它平滑（τ=0.20 s），滑块/切换机型不瞬跳；</li>
 *   <li>{@link #cockpitRollView()}：驾驶视角地平线横滚总开关（第一/第三人称共用）。
 *       关掉后第一人称停在原版眼位、第三人称机位保持水平，
 *       地平线不再随机体倾斜（晕动症敏感玩家的退路）；</li>
 *   <li>{@link #cockpitRollScale()}：地平线横滚比例（第一/第三人称共用）。完整横滚
 *       （±180°、桶滚）会让整幅画面旋转，是最强的晕动症诱因；降到 0.5~0.7
 *       仍看得出坡度方向；</li>
 *   <li>{@link #thirdPersonRollCoupling()}：第三人称机位绕机头轴的滚转跟随系数。
 *       默认 1.0 = 全姿态机位，视觉与第一人称座舱一致（机身在画面中正立、
 *       地平线随机体倾斜）；详见 {@link JetCameraController} 的类注释。</li>
 * </ul>
 */
public final class AircraftCameraConfig {

    /** 第三人称距离下限（方块）。 */
    public static final float MIN_DISTANCE = 2.0F;
    /** 第三人称距离上限（方块）。 */
    public static final float MAX_DISTANCE = 24.0F;
    /** 默认距离（方块）——比原版第三人称的 4 格更远，能看到完整机身。 */
    public static final float DEFAULT_DISTANCE = 8.0F;

    // ---- 晕动症（motion sickness）相关 ----

    /**
     * 第三人称机位滚转跟随系数的取值范围与默认值（见 {@link JetCameraController}）。
     *
     * <p>默认 <b>0.0 = 第三人称地平线锁定</b>（2026-11-28 用户要求移除战斗机的
     * 滚筒视觉）：机位与视角都不随机体滚转，滚转只体现在机身模型本身，
     * 画面地平线始终水平，不再出现「整个世界跟着翻」的桶滚观感。
     * 设为 1.0 可恢复「机位与视角全姿态跟随机体滚转、机身在画面中保持正立」
     * 的第一人称式观感。
     */
    public static final float MIN_ROLL_COUPLING = 0.0F;
    public static final float MAX_ROLL_COUPLING = 1.0F;
    public static final float DEFAULT_ROLL_COUPLING = 0.0F;

    /**
     * 地平线横滚比例的取值范围与默认值（见 {@link JetCockpitView}）。
     * 第一人称座舱与第三人称跟随机位共用同一比例。
     */
    public static final float MIN_COCKPIT_ROLL_SCALE = 0.0F;
    public static final float MAX_COCKPIT_ROLL_SCALE = 1.0F;
    public static final float DEFAULT_COCKPIT_ROLL_SCALE = 1.0F;

    /**
     * 横滚「速率跟踪」的瞬态柔化时间常数（秒，舒适向）。
     *
     * <p>2026-11-14 起 {@link RollOutputFilter} 为<b>速率前馈跟踪</b>：
     * 匀速滚转零稳态滞后（地平线与机体刚性固连），τ 只作用于<b>滚转率变化</b>
     * （进入/改出的角动量收势）。0 = 完全刚性直通；默认 0.06s（柔而不拖）。
     * <b>aim-safe</b>——横滚只绕视线轴旋转世界，不改视线方向，枪线/锁定不受影响
     * （yaw/pitch 仍零滞后）。
     */
    public static final float MIN_ROLL_LAG_TAU = 0.0F;
    public static final float MAX_ROLL_LAG_TAU = 0.30F;
    public static final float DEFAULT_ROLL_LAG_TAU = 0.06F;

    // ---- 第一人称座舱朝向提示（点头 / 摆头 / 压坡摆头，纯渲染、低频平滑） ----

    /**
     * 座舱朝向提示总开关（默认开）。
     *
     * <p>打开后由 {@code CockpitDynamics} 从本机飞行模型实时解算头部运动提示
     * （过载低头、加速后仰、侧滑摆头、压坡/滚转摆头），经一阶指数平滑后由
     * {@code JetCockpitView} 叠加到世界渲染矩阵 —— <b>不写回相机/玩家朝向</b>，
     * 弹道与锁定基准不变。关闭即恢复「纯稳定座舱」（只有地平线横滚 + 眼位偏移）。
     */
    public static final boolean DEFAULT_COCKPIT_MOTION_CUES = true;

    /**
     * 朝向提示强度比例（0..1，默认 1）。
     *
     * <p>0 = 完全关闭朝向提示（绝对「弹道沿准星」，晕动症敏感或精瞄时的退路）；
     * 1 = 全额。横滚分量绕视线轴、零视差；俯仰/偏航分量有 ≤1° 量级的有界画面视差。
     */
    public static final float MIN_COCKPIT_MOTION_CUE_SCALE = 0.0F;
    public static final float MAX_COCKPIT_MOTION_CUE_SCALE = 1.0F;
    public static final float DEFAULT_COCKPIT_MOTION_CUE_SCALE = 1.0F;

    // ---- 第一人称「稳定座舱」输入模型（对齐 SuperbWarfare 的四层做法） ----

    /**
     * 座舱稳定模式总开关（默认开）。
     *
     * <p>打开后第一人称驾驶 J-20 会启用三件事：
     * <ul>
     *   <li>取消原版 {@code bobView}/{@code bobHurt} 的视角摇晃与受击倾斜；</li>
     *   <li>鼠标视角改为<b>相对机头的偏移量</b>：按载具灵敏度缩放（默认 0.4×）、
     *       经时间常数平滑后再施加，而不是直接改玩家 yaw；</li>
     *   <li>松手后偏移量<b>保持不变</b>：视线停在玩家转开的方向，与真实座舱一致，
     *       不做「鼠标停住后缓慢归位到机头」的自动回正。只有按住环绕观察键
     *       （默认左 Alt）时相机才离开座舱，松开后回到座舱视点。</li>
     * </ul>
     * 关闭后恢复为「原版鼠标 + 逐帧姿态增量」的旧行为。
     */
    public static final boolean DEFAULT_SMOOTH_COCKPIT_VIEW = true;

    /** 第一人称载具视角灵敏度（相对于原版鼠标），2026-11-29 起默认 1.0。 */
    public static final float MIN_LOOK_SENSITIVITY = 0.10F;
    public static final float MAX_LOOK_SENSITIVITY = 1.00F;
    /**
     * 默认 1.0：ywzj 的鼠标瞄准直接使用相机视线，没有 0.4× 缩放。
     * 旧值 0.4 是“稳定座舱精瞄”向的参数，会让飞机明显追不上鼠标。
     */
    public static final float DEFAULT_LOOK_SENSITIVITY = 1.00F;

    // ---- 响应曲线（优化②）：近机头精瞄、大偏移快速回看 ----

    /** 视线贴近机头时的增益下限（相对全额灵敏度）。 */
    public static final float MIN_LOOK_CENTER_GAIN = 0.10F;
    public static final float MAX_LOOK_CENTER_GAIN = 1.00F;
    /** 默认 1.0 = 关闭“近机头减半”曲线；ywzj 鼠标瞄准没有该曲线。 */
    public static final float DEFAULT_LOOK_CENTER_GAIN = 1.00F;

    /** 偏移角增益从 centerGain 升到 1.0 的过渡区间（度）。 */
    public static final float MIN_LOOK_GAIN_RAMP_DEG = 5.0F;
    public static final float MAX_LOOK_GAIN_RAMP_DEG = 90.0F;
    /** 默认 30°——机头 ±30° 内渐升，超出后全额。 */
    public static final float DEFAULT_LOOK_GAIN_RAMP_DEG = 30.0F;

    /** 速度感应 FOV（巡航 70 / 加力 86 / 低速 65）。 */
    public static final boolean DEFAULT_SPEED_FOV = true;
    /** 过载视觉（FOV 压缩 + 镜头下沉 + 屏幕暗角）。 */
    public static final boolean DEFAULT_G_FORCE_EFFECT = true;

    /**
     * 姿态三样本 Hermite 插值开关（优化④，默认开）。
     *
     * <p>开：{@code orientationAt} 走 squad（20Hz 物理采样之间的角速度斜率
     * C1 连续，消除快速机动时每 tick 边界的「折角」）；关：回退原 nlerp。
     * 关闭立即生效（逐帧读取开关位），是实机 A/B 对照与兜底退路。
     */
    public static final boolean DEFAULT_SMOOTH_ATTITUDE_INTERP = true;

    /**
     * 机体轴自由视角开关（优化⑦，默认开）。
     *
     * <p>开：第一人称鼠标环视的偏移量定义在<b>机体轴</b>上（偏航绕机体上轴、
     * 俯仰绕机体右轴）——压坡/倒飞时「看右」沿翼展方向扫动，与横滚补偿后的
     * 座舱框架一致（真实飞行员的头绕颈部轴转）。关：回退旧「世界 yaw/pitch」
     * 偏移路径（对照退路，沿地平线扫动 + 机头俯仰 ±89° 包线）。
     * 逐帧读取开关位，切换立即生效。
     */
    public static final boolean DEFAULT_BODY_FRAME_FREE_LOOK = true;

    /**
     * 第一人称「准星锁机头」开关（2026-12-06，默认开）。
     *
     * <p><b>为什么需要它</b>：客户端每 tick 把 {@code player.getYRot()/getXRot()} 当
     * <b>瞄准角</b>上报（{@code J20/F14/F22ControlHandler} 的 {@code in.aimYaw/aimPitch}），
     * 服务端 {@code FlightModel.updateStick} 用 {@code aim·up} / {@code aim·right} /
     * {@code aimYawErr} 生成俯仰杆、滚转杆与方向舵杆。
     * 而第一人称的环视偏移（{@link FreeLookSolver}）旧实现是<b>写进玩家视角角</b>的 ——
     * 视线随机体刚性固连 ⇒ 那三个量在机体旋转下<b>恒定不变</b> ⇒ 杆量永不收敛
     * ⇒ 飞机持续自转/自俯仰（实机「飞机自己乱晃难控」，加力阶段最明显）。
     *
     * <p>开：第一人称的鼠标环视改为<b>纯渲染相机偏移</b>（{@code CameraMixin} 在
     * {@code setup} TAIL 施加），玩家视角角只随机体姿态增量走 ⇒ 瞄准角恒等于机头
     * ⇒ 三个误差量恒为 0 ⇒ 稳定。环视视觉与旧实现完全一致。
     * 关：回退旧行为（环视写进玩家视角角 ⇒ 鼠标可操纵飞机，但会自转）。
     */
    public static final boolean DEFAULT_FP_AIM_LOCK_TO_NOSE = true;

    private static boolean smoothCockpitView = DEFAULT_SMOOTH_COCKPIT_VIEW;
    private static boolean bodyFrameFreeLook = DEFAULT_BODY_FRAME_FREE_LOOK;
    private static boolean fpAimLockToNose = DEFAULT_FP_AIM_LOCK_TO_NOSE;
    private static float lookSensitivity = DEFAULT_LOOK_SENSITIVITY;
    private static boolean speedFov = DEFAULT_SPEED_FOV;
    private static boolean gForceEffect = DEFAULT_G_FORCE_EFFECT;
    private static boolean smoothAttitudeInterp = DEFAULT_SMOOTH_ATTITUDE_INTERP;
    private static float lookCenterGain = DEFAULT_LOOK_CENTER_GAIN;
    private static float lookGainRampDeg = DEFAULT_LOOK_GAIN_RAMP_DEG;

    private static float cameraDistance = DEFAULT_DISTANCE;
    /** 驾驶视角地平线横滚默认开启（第一/第三人称共用：机位 + 地平线随横滚倾斜）。 */
    private static boolean cockpitRollView = true;
    private static float cockpitRollScale = DEFAULT_COCKPIT_ROLL_SCALE;
    private static float thirdPersonRollCoupling = DEFAULT_ROLL_COUPLING;
    private static float cockpitRollLagTau = DEFAULT_ROLL_LAG_TAU;
    private static boolean cockpitMotionCues = DEFAULT_COCKPIT_MOTION_CUES;
    private static float cockpitMotionCueScale = DEFAULT_COCKPIT_MOTION_CUE_SCALE;

    static {
        // 类加载即同步优化④开关到主源码集（主源码集不引用 client，单向写入）。
        // 保证「改 DEFAULT_SMOOTH_ATTITUDE_INTERP」只有一个真源。
        chinese.steel.com.entity.flight.OrientationInterp.SMOOTH_ENABLED =
                DEFAULT_SMOOTH_ATTITUDE_INTERP;
    }

    private AircraftCameraConfig() {
    }

    public static float cameraDistance() {
        return cameraDistance;
    }

    /** 设置并夹紧到合法范围（未来 GUI 滑块可实时调用，立即生效）。 */
    public static void setCameraDistance(float value) {
        cameraDistance = Mth.clamp(value, MIN_DISTANCE, MAX_DISTANCE);
    }

    public static boolean cockpitRollView() {
        return cockpitRollView;
    }

    public static void setCockpitRollView(boolean value) {
        cockpitRollView = value;
    }

    public static float cockpitRollScale() {
        return cockpitRollScale;
    }

    public static void setCockpitRollScale(float value) {
        cockpitRollScale = Mth.clamp(value, MIN_COCKPIT_ROLL_SCALE, MAX_COCKPIT_ROLL_SCALE);
    }

    public static float cockpitRollLagTau() {
        return cockpitRollLagTau;
    }

    public static void setCockpitRollLagTau(float value) {
        cockpitRollLagTau = Mth.clamp(value, MIN_ROLL_LAG_TAU, MAX_ROLL_LAG_TAU);
    }

    // ---- 第一人称座舱朝向提示 ----

    public static boolean cockpitMotionCues() {
        return cockpitMotionCues;
    }

    public static void setCockpitMotionCues(boolean value) {
        cockpitMotionCues = value;
    }

    public static float cockpitMotionCueScale() {
        return cockpitMotionCueScale;
    }

    public static void setCockpitMotionCueScale(float value) {
        cockpitMotionCueScale = Mth.clamp(value, MIN_COCKPIT_MOTION_CUE_SCALE, MAX_COCKPIT_MOTION_CUE_SCALE);
    }

    public static float thirdPersonRollCoupling() {
        return thirdPersonRollCoupling;
    }

    public static void setThirdPersonRollCoupling(float value) {
        thirdPersonRollCoupling = Mth.clamp(value, MIN_ROLL_COUPLING, MAX_ROLL_COUPLING);
    }

    // ---- 第一人称稳定座舱 ----

    public static boolean smoothCockpitView() {
        return smoothCockpitView;
    }

    public static void setSmoothCockpitView(boolean value) {
        smoothCockpitView = value;
    }

    // ---- 机体轴自由视角（优化⑦） ----

    public static boolean bodyFrameFreeLook() {
        return bodyFrameFreeLook;
    }

    public static void setBodyFrameFreeLook(boolean value) {
        bodyFrameFreeLook = value;
    }

    // ---- 第一人称准星锁机头（2026-12-06） ----

    public static boolean fpAimLockToNose() {
        return fpAimLockToNose;
    }

    public static void setFpAimLockToNose(boolean value) {
        fpAimLockToNose = value;
    }

    public static float lookSensitivity() {
        return lookSensitivity;
    }

    public static void setLookSensitivity(float value) {
        lookSensitivity = Mth.clamp(value, MIN_LOOK_SENSITIVITY, MAX_LOOK_SENSITIVITY);
    }

    // ---- 响应曲线（优化②） ----

    public static float lookCenterGain() {
        return lookCenterGain;
    }

    public static void setLookCenterGain(float value) {
        lookCenterGain = Mth.clamp(value, MIN_LOOK_CENTER_GAIN, MAX_LOOK_CENTER_GAIN);
    }

    public static float lookGainRampDeg() {
        return lookGainRampDeg;
    }

    public static void setLookGainRampDeg(float value) {
        lookGainRampDeg = Mth.clamp(value, MIN_LOOK_GAIN_RAMP_DEG, MAX_LOOK_GAIN_RAMP_DEG);
    }

    // ---- 姿态 Hermite 插值开关（优化④） ----

    public static boolean smoothAttitudeInterp() {
        return smoothAttitudeInterp;
    }

    public static void setSmoothAttitudeInterp(boolean value) {
        smoothAttitudeInterp = value;
        // 主源码集不引用 client：经此静态位单向同步（见 OrientationInterp 类注释）
        chinese.steel.com.entity.flight.OrientationInterp.SMOOTH_ENABLED = value;
    }

    public static boolean speedFov() {
        return speedFov;
    }

    public static void setSpeedFov(boolean value) {
        speedFov = value;
    }

    public static boolean gForceEffect() {
        return gForceEffect;
    }

    public static void setGForceEffect(boolean value) {
        gForceEffect = value;
    }
}
