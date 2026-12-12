package chinese.steel.com.client.camera;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * <b>驾驶视角跟随的解算器</b>——把「机体本帧姿态增量叠加到玩家朝向」这件事抽成一个
 * <b>可实例化、可注入时间步长、零 Minecraft 依赖</b>的纯数学对象。
 * （1:1 复刻自主包 chinese-steel 的 {@code CameraFollowSolver}。）
 *
 * <h2>为什么必须与调用方拆开</h2>
 * 若把「角度 wrap、断裂检测、增量叠加、反解 yaw/pitch」与 {@code LocalPlayer} 的副作用
 * （{@code setYRot}/{@code setXRot}）以及若干 {@code static} 可变字段写在一起，dt 又取自
 * 内部的 {@code System.nanoTime()}，后果是<b>这些纯数学行为无法脱离 Minecraft 运行时验证</b>：
 * 过顶、倒飞、角度环绕、瞬移判定都只能靠实机手感判断。拆出本类后：
 * <ul>
 *   <li>类内<b>只 import JOML</b>，不碰 {@code net.minecraft.*}；</li>
 *   <li>时间步长由调用方显式注入 ⇒ 任意帧率都可在测试里复现；</li>
 *   <li>状态属于实例 ⇒ 多个用例互不干扰，无需 {@code reset} 全局。</li>
 * </ul>
 * 调用方（{@link JetCameraFollower}）只剩「算 dt → 调 step → 写回玩家」三件事。
 *
 * <h2>算法：方向矢量法（不是欧拉角增量）</h2>
 * <pre>
 *   aimFwdNow  = R(aimYaw, aimPitch)⁻¹ · (0,0,−1)  // 理想视角（含鼠标环视偏移）
 *   aimFwdNext = dQ · aimFwdNow                    // dQ = q_now·q_prev⁻¹，机体本帧旋转增量
 *   aimYaw = atan2(−f.x, f.z)（极点保护区保持）;  aimPitch = −asin(f.y)
 *   输出 = 玩家当前视角朝 aim 限速收敛（yaw），俯仰直接贴合
 * </pre>
 * 对任意机体姿态（含过顶、倒飞）都成立，且旋转的是「理想前向」而非重置鼠标偏移，
 * 因此鼠标环视完全保留。横滚不在此处理 —— yaw/pitch 无法表示横滚，
 * 由 {@link JetCockpitView} 在世界 PoseStack 上单独施加。
 *
 * <h2>⭐ 为什么要有独立的 aim 状态</h2>
 * 极点附近输出端需要限速（见下节），若仍用「当前视角随机体旋转」的增量式写法，
 * 被限速吞掉的那一段增量会<b>永久残留</b>（机体停转后目标就等于当前视角，不再收敛）。
 * 因此这里单独维护 aim：机体/鼠标增量永远全额记在 aim 上，输出只是朝它插值；
 * 机体一旦停转，输出几帧内必定追平，不会偏头。
 *
 * <p>⛔ <b>不要改回「机头 yaw/pitch 反解 + 欧拉角增量」</b>：
 * <ol>
 *   <li>{@code −asin(nose.y)} 在 ±90° 处折叠（91°→89°、120°→60°、180°→0°），
 *       机头接近或越过垂直时相机俯仰被顶到 ±90° 钳位 ⇒「视角自己往上抬、然后转不动」；</li>
 *   <li>MC 相机朝向是 {@code Rx(pitch)·Ry(yaw+180)}，{@code +dPitch} 绕的是<b>相机自身右轴</b>，
 *       而机体俯仰绕<b>机体右轴</b>，环视 180° 后恰好反向 ⇒ 机体抬头被施加成相机低头。</li>
 * </ol>
 *
 * <h2>⭐ 极点保护（垂直爬升 / 俯冲）</h2>
 * 方向矢量法解决了「机体 yaw/pitch 在 ±90° 折叠」，但<b>世界竖直方向本身</b>仍是
 * yaw 的坐标奇点：前向的水平分量 → 0 时，{@code atan2(−f.x, f.z)} 对任何微小扰动
 * 都极其敏感。垂直爬升时机体滚转/气流抖动会让水平分量绕竖直轴转，反解出的 yaw
 * 随之大幅摆动 —— 观感就是「过顶时视角疯狂乱甩」。
 *
 * <p>处理：aim 的水平分量低于 {@link #POLE_HORIZONTAL_EPS}（≈5.7°）时视为 yaw
 * 无定义，<b>保持 aimYaw 不动</b>（此时 yaw 本来就不影响视线方向），只让俯仰继续跟随；
 * 离开极点后方位角可能已翻转 180°，输出端再用
 * {@link #MAX_YAW_FOLLOW_RATE_DEG_PER_SEC} 把这次修正摊成连续转动
 * （正常机动低于该速率，不受影响）。鼠标增量直接进 aim 与玩家角度，不经限速。
 *
 * <h2>⭐ 断裂判据：角速度，而不是角增量</h2>
 * 单帧角增量与帧率强相关（tick 固定 20Hz，单 tick 最猛约 11°），而阈值是常数：
 * <table border="1">
 *   <caption>固定角增量阈值在不同帧率下的表现</caption>
 *   <tr><th>帧率</th><th>每帧跨 tick</th><th>最大真实 stepDeg</th><th>是否误判为瞬移</th></tr>
 *   <tr><td>60 fps</td><td>0.33</td><td>≈4°</td><td>否</td></tr>
 *   <tr><td>20 fps</td><td>1</td><td>≈11°</td><td>否</td></tr>
 *   <tr><td>8 fps</td><td>2.5</td><td>≈28°</td><td>否</td></tr>
 *   <tr><td><b>4 fps</b></td><td>5</td><td><b>≈55°</b></td><td><b>是 ⇒ 整帧不跟随</b></td></tr>
 * </table>
 * 加载区块、GC 造成的 4~5fps 会让<b>正常机动</b>被误判成瞬移，表现为「视角脱离飞机不再跟随」，
 * 而卡顿结束后又因增量式跟随而<b>永久落后一段</b>。反过来，为迁就低帧率而抬高阈值，
 * 又会让真实瞬移更容易漏检被甩飞 —— 一个常数无法同时满足两端。
 *
 * <p>因此判据改为<b>角速度</b> {@code stepDeg / dt}：真实机动的角速度与帧率无关，
 * 恒在数百 °/s 以内；而瞬移是「极小的 dt 里出现极大的角度」，角速度会高出几个数量级。
 * 这样低帧率不再误判，瞬移仍然灵敏。
 *
 * <p><b>阈值取值</b>：J-20 三轴角速度上限分别为
 * {@code RATE_YAW_TURN_MAX≈10.0} / {@code RATE_ROLL_MAX≈9.0} / {@code RATE_PITCH_MAX≈2.8}（度/tick），
 * 单帧旋转增量的模长上限约 {@code √(10.9² + 9² + 2.8²) ≈ 14.4°/tick ≈ 288°/s}；
 * 再叠加坡度追随 PD 的瞬态，取 <b>{@value #DEFAULT_MAX_RATE_DEG_PER_SEC} °/s</b>（≈3 倍余量）。
 * 一次真实的瞬移（如 90° 在 1/60 s 内）角速度为 5400°/s，会被明确拦下。
 *
 * <p><b>放弃「绝对角度上限」是刻意的</b>：绝对上限同样与帧率相关，
 * 在 1~2fps 的极端卡顿下会重新引入本缺陷。暂停恢复、跨维度等长 dt 场景由角速度判据
 * 自然处理正确（长 dt 下角速度回落到真实量级 ⇒ 照常施加，画面跳一下但<b>方向正确</b>，
 * 不会像旧实现那样丢帧后永久偏离机头）。
 */
public final class CameraFollowSolver {

    /**
     * 判定为「瞬移」的角速度阈值（度/秒）。
     *
     * <p>真实机动上限约 288°/s，取 3 倍余量；真实瞬移会高出 1~2 个数量级。
     */
    public static final float DEFAULT_MAX_RATE_DEG_PER_SEC = 900.0F;

    /**
     * 极点保护区的水平分量阈值（≈5.7°）。
     *
     * <p>相机前向接近世界竖直时，{@code yaw = atan2(−f.x, f.z)} 的输入趋近 (0,0)：
     * 机体的滚转/气流抖动哪怕只让水平分量转 0.1°，反解出的 yaw 也会跳几十度。
     * 水平分量低于本值时视为「yaw 无定义」，<b>保持玩家当前 yaw</b>，只跟随俯仰。
     */
    public static final float POLE_HORIZONTAL_EPS = 0.10F;

    /**
     * 极点外 yaw 跟随的最大角速度（度/秒）。
     *
     * <p>正常机动合成角速度 ≤288°/s，因此该上限对常规飞行<b>完全无感</b>；
     * 它只把「过顶瞬间方位角翻转 180°」摊成约 0.5 s 的连续转动，
     * 避免单帧甩一整圈。注意它作用于<b>机体跟随分量</b>，鼠标输入不受限制。
     */
    public static final float MAX_YAW_FOLLOW_RATE_DEG_PER_SEC = 360.0F;

    /** 时间步长不可用时的兜底值（秒）：按 60fps 估计，避免除零。 */
    public static final float FALLBACK_DT_SECONDS = 1.0F / 60.0F;

    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0D);
    private static final float RAD_TO_DEG = (float) (180.0D / Math.PI);

    /**
     * 单帧解算结果。<b>实例被复用</b>（逐帧零分配），调用方必须在本帧内读取完，
     * 不得跨帧持有。
     */
    public static final class Result {
        /** 解算后的视角偏航角（度，已 wrap 到离传入值最近的等价角）。 */
        public float yaw;
        /** 解算后的视角俯仰角（度，已钳制到 ±90）。 */
        public float pitch;
        /** 本帧是否真的施加了机体增量；false 表示被判为瞬移，朝向保持原值。 */
        public boolean applied;
        /** 是否走了「上机 / 换机」的一次性对齐分支（此时 {@code applied=false}）。 */
        public boolean aligned;
    }

    // ---- 复用实例，避免逐帧分配 ----
    private final Quaternionf nowQ = new Quaternionf();
    private final Quaternionf prevQ = new Quaternionf();
    private final Quaternionf dq = new Quaternionf();
    private final Quaternionf tmp = new Quaternionf();
    private final Quaternionf camQ = new Quaternionf();
    private final Vector3f fwd = new Vector3f();
    private final Result result = new Result();

    /** 是否已在跟踪（首次进入 / 换机时触发一次性对齐）。 */
    private boolean active;
    /** 正在跟踪的载具 id，换乘时强制重新对齐。 */
    private int vehicleId = Integer.MIN_VALUE;
    /** 瞬移判定阈值（度/秒），可调以便测试。 */
    private float maxRateDegPerSec = DEFAULT_MAX_RATE_DEG_PER_SEC;

    // ---- 视角状态（原始 yaw/pitch，度）----
    /**
     * <b>理想视角</b>：机体增量 + 鼠标增量都全额作用后的机头相对方向。
     *
     * <p>输出端（玩家实际看到的视角）在极点附近可能因限速暂时落后，但 aim 始终
     * 按真实姿态推进；输出每帧朝 aim 收敛，因此<b>不会出现「丢一段增量后永久偏头」</b>。
     */
    private float aimYaw;
    private float aimPitch;
    /** 上一帧写回玩家的原始视角（用于从玩家角度里剥离鼠标/外部改动）。 */
    private float outYaw;
    private float outPitch;

    /**
     * 解算一帧。调用方提供<b>原始</b>玩家视角角（{@code getYRot/getXRot}，不是
     * tick 插值后的 {@code getViewYRot}），并把返回的 yaw/pitch 与传入值的差
     * 同时写回 {@code yRot/yRotO}（载具乘客还要写 {@code yHeadRot/yHeadRotO}，
     * 因为 {@code LocalPlayer.getViewYRot} 在乘客状态下读的是头朝向）。
     *
     * @param orientation 本帧插值后的机体姿态（世界→模型四元数），只读
     * @param vehicleId   载具实体 id，用于识别换乘
     * @param playerYaw   玩家当前原始偏航角（度）
     * @param playerPitch 玩家当前原始俯仰角（度）
     * @param dtSeconds   距上一帧的秒数；&le;0 或非有限时退回 {@link #FALLBACK_DT_SECONDS}
     * @return 复用中的 {@link Result}，仅本帧有效
     */
    public Result step(Quaternionf orientation, int vehicleId, float playerYaw, float playerPitch,
                       float dtSeconds) {
        final float dt = (dtSeconds > 0.0F && Float.isFinite(dtSeconds))
                ? dtSeconds : FALLBACK_DT_SECONDS;

        nowQ.set(orientation);

        final boolean fresh = !active || this.vehicleId != vehicleId;
        result.aligned = fresh;
        result.applied = false;

        if (fresh) {
            // ---- 上机 / 换机：一次性把视角对齐到机头 ----
            // yaw 必须 wrap 到离当前视角最近的等价角，否则机头朝正后方（±180°）时
            // 会让视角瞬移一整圈。
            noseForward(nowQ, fwd);
            float alignedYaw = playerYaw + wrapDegrees(yawOf(fwd) - playerYaw);
            float alignedPitch = clampPitch(pitchOf(fwd));
            aimYaw = alignedYaw;
            aimPitch = alignedPitch;
            outYaw = alignedYaw;
            outPitch = alignedPitch;
            result.yaw = alignedYaw;
            result.pitch = alignedPitch;
        } else {
            // ---- 机体本帧的世界空间姿态增量：dQ = now · conj(prev) ----
            conjInto(prevQ, tmp);
            dq.set(nowQ).mul(tmp);

            // 增量大小（度）：四元数角 = 2·acos(|w|)
            final float stepDeg = (float) Math.toDegrees(
                    2.0D * Math.acos(clamp(Math.abs(dq.w), -1.0F, 1.0F)));
            final float rateDegPerSec = stepDeg / dt;

            if (rateDegPerSec <= maxRateDegPerSec) {
                // 玩家原始角度相对上一帧输出的变化 = 鼠标/外部视角输入（tick 插值不计入）
                final float mouseYaw = wrapDegrees(playerYaw - outYaw);
                final float mousePitch = playerPitch - outPitch;

                // 鼠标增量先并入理想视角，再随机体增量旋转 —— 与旧实现「旋转含鼠标的
                // 当前视线」等价，但 aim 独立保存，限速产生的滞后不会变成永久偏差。
                aimYaw = wrapDegrees(aimYaw + mouseYaw);
                aimPitch = clampPitch(aimPitch + mousePitch);
                cameraForward(aimYaw, aimPitch, fwd);
                dq.transform(fwd);

                // 极点保护：aim 前向接近世界竖直时 yaw 反解病态，保持 aimYaw，
                // 只让俯仰跟随（此时改变 yaw 对视线方向本来也没有意义）。
                final float horizontal = (float) Math.sqrt(fwd.x * fwd.x + fwd.z * fwd.z);
                if (horizontal >= POLE_HORIZONTAL_EPS) {
                    aimYaw = wrapDegrees(aimYaw + wrapDegrees(yawOf(fwd) - aimYaw));
                }
                aimPitch = clampPitch(pitchOf(fwd));

                // 输出端朝 aim 收敛：yaw 限速（过顶方位翻转摊成连续转动，正常机动
                // ≤288°/s 低于 360°/s 上限、无感），俯仰直接贴合。
                float dYaw = wrapDegrees(aimYaw - playerYaw);
                final float maxStep = MAX_YAW_FOLLOW_RATE_DEG_PER_SEC * dt;
                if (dYaw > maxStep) {
                    dYaw = maxStep;
                } else if (dYaw < -maxStep) {
                    dYaw = -maxStep;
                }
                result.yaw = wrapDegrees(playerYaw + dYaw);
                result.pitch = aimPitch;
                result.applied = true;
            } else {
                // 判定为瞬移：不施加增量、也不动视角；aim 重置到当前视角，
                // 避免下一帧朝瞬移前的旧目标追赶。
                aimYaw = playerYaw;
                aimPitch = playerPitch;
                result.yaw = playerYaw;
                result.pitch = playerPitch;
            }
        }

        // 推进基准
        outYaw = result.yaw;
        outPitch = result.pitch;
        prevQ.set(nowQ);
        active = true;
        this.vehicleId = vehicleId;
        return result;
    }

    /** 由 MC 的 yaw/pitch 还原相机前向（与原版 renderLevel 的两处 mulPose 同序）。 */
    private void cameraForward(float yawDeg, float pitchDeg, Vector3f dest) {
        camQ.rotationX(pitchDeg * DEG_TO_RAD)
                .rotateY((yawDeg + 180.0F) * DEG_TO_RAD);
        dest.set(0.0F, 0.0F, -1.0F);
        camQ.conjugate().transform(dest);
    }

    /** 是否正在跟踪某个载具（用于下机时判定是否需要复位）。 */
    public boolean isActive() {
        return active;
    }

    /** 离开载具 / 换乘时调用，下次进入强制重新对齐。 */
    public void reset() {
        active = false;
        vehicleId = Integer.MIN_VALUE;
        prevQ.identity();
        nowQ.identity();
        dq.identity();
        aimYaw = 0.0F;
        aimPitch = 0.0F;
        outYaw = 0.0F;
        outPitch = 0.0F;
    }

    /** 当前瞬移判定阈值（度/秒）。 */
    public float maxRateDegPerSec() {
        return maxRateDegPerSec;
    }

    /** 设置瞬移判定阈值（度/秒），非正值忽略 —— 仅供测试与调参。 */
    public void setMaxRateDegPerSec(float value) {
        if (value > 0.0F && Float.isFinite(value)) {
            this.maxRateDegPerSec = value;
        }
    }

    /**
     * 把角度 wrap 到 {@code [-180, 180)}，语义与原版 {@code Mth.wrapDegrees} 一致。
     *
     * <p>本类不依赖 Minecraft，故自带实现。用途：机头朝正后（yaw≈±180°）时
     * {@code atan2} 的返回值会在 +179.9 / −179.9 之间瞬跳，若直接作差会得到 −359.8°
     * （物理上只转了 0.2°）。
     */
    public static float wrapDegrees(float degrees) {
        float f = degrees % 360.0F;
        if (f >= 180.0F) {
            f -= 360.0F;
        }
        if (f < -180.0F) {
            f += 360.0F;
        }
        return f;
    }

    /** 俯仰角钳制（MC 相机俯仰范围为 ±90°）。 */
    private static float clampPitch(float pitch) {
        return clamp(pitch, -90.0F, 90.0F);
    }

    private static float clamp(float value, float min, float max) {
        return value < min ? min : (value > max ? max : value);
    }

    /** {@code conj} 写入独立目标，避免 JOML {@code conjugate()} 原地修改的副作用。 */
    private static void conjInto(Quaternionf src, Quaternionf dst) {
        dst.set(-src.x, -src.y, -src.z, src.w);
    }

    /** 取机体机头方向（模型 −Z 轴）在世界中的朝向。 */
    private static void noseForward(Quaternionf q, Vector3f dest) {
        q.transform(0.0F, 0.0F, -1.0F, dest);
    }

    /** 由方向反解 MC 偏航角（度）。 */
    private static float yawOf(Vector3f dir) {
        return (float) Math.atan2(-dir.x, dir.z) * RAD_TO_DEG;
    }

    /**
     * 由方向反解 MC 俯仰角（度，抬头为正）。
     *
     * <p>MC 的视线方向为 {@code (−cos p·sin y, −sin p, cos p·cos y)}，故 {@code p = −asin(f.y)}。
     */
    private static float pitchOf(Vector3f dir) {
        return (float) -Math.asin(clamp(dir.y, -1.0F, 1.0F)) * RAD_TO_DEG;
    }
}
