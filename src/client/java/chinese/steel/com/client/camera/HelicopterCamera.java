package chinese.steel.com.client.camera;

import chinese.steel.com.entity.Ah64Entity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Camera;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * <b>AH-64 第一人称驾驶视角</b>：逐帧计算座舱眼位，并做帧率无关的动态平滑。
 *
 * <p>架构参考卓越前线（SuperbWarfare）的飞机第一人称视角：
 * {@code getCameraPosition(partialTicks, ...)} / {@code getCameraRotation(partialTicks, ...)}
 * 每帧从载具变换链上取机位，而不是使用原版「玩家实体 + 世界竖直眼高」的相机。
 * 本类按本项目的欧拉姿态（yaw/pitch/roll）重新实现，并额外处理两件原版相机做不到的事：
 *
 * <h2>1) 眼位随机体姿态，而不是世界竖直</h2>
 * 原版第一人称眼位 = 玩家脚底 + {@code (0, eyeHeight, 0)}。玩家脚底由
 * {@code positionRider} 随姿态变换，但眼高这一段始终沿<b>世界 Y</b>：
 * <ul>
 *   <li>压机头 32°：视点比座舱实际位置靠后/靠上约 {@code 1.62·sin32° ≈ 0.86} 格；</li>
 *   <li>压坡度 32°：视点横向偏出约 0.86 格。</li>
 * </ul>
 * 结果就是「座舱绕着相机转」。这里把 {@code (0, seatY + eyeHeight, -seatForward)}
 * 作为<b>一个整体</b>走机体变换（{@link Ah64Entity#cockpitEyeOffset(float, double)}），
 * 相机与座舱刚性连接。
 *
 * <h2>2) 位置平滑只平滑「座舱局部偏移」，不平滑机体平移</h2>
 * 若对世界坐标做指数平滑，高速前飞时稳态滞后 = 速度 × 时间常数：
 * 24 格/秒 × 0.055 秒 ≈ 1.3 格，相机会明显拖在机尾。这里把
 * {@code 机体插值位置 + 平滑后的局部眼位偏移} 相加：
 * <ul>
 *   <li>机体平移逐帧精确跟随（无高速拖尾）；</li>
 *   <li>只对姿态变化引起的座舱摆动做平滑，抑制 20Hz 姿态采样在 60fps 下的台阶；</li>
 *   <li>局部偏移滞后超过 {@link #MAX_OFFSET_LAG} 时钳制，急机动时相机也不会离开座舱。</li>
 * </ul>
 *
 * <h2>3) 朝向逐帧跟随（保留鼠标自由环视）</h2>
 * 第一人称如果只修位置，按 A/D 转向时座舱仍会绕着不动的视线转。这里每帧取机体姿态的
 * <b>世界空间增量</b> {@code dQ = q_now · q_prev⁻¹}，把它叠加到玩家当前视线方向：
 * <pre>
 *   view' = dQ · view
 * </pre>
 * 鼠标输入仍逐帧写入 {@code player.yRot/xRot}，所以自由环视完全保留；机体转向/俯仰时
 * 视线跟着座舱走，而不是被绝对赋值到机头（绝对赋值会在偏航 ±180° 处跳变）。
 * 逐帧而不是逐 tick，是为了消除 20Hz 姿态更新的「三帧不动、一帧猛跳」。
 *
 * <h2>4) 地平线横滚</h2>
 * 原版相机只有 yaw/pitch。{@link #applyCockpitRoll} 在渲染世界的 PoseStack 上追加绕视线
 * 轴的横滚，让地平线随机体倾斜。角度由「机体上方在相机空间的投影」求得
 * （{@code atan2(u.x, u.y)}），与视线相对机头的偏航角无关 —— 看向正后方也不会翻转。
 * 只改渲染矩阵、不改 {@code Camera.getLookVector()}，因此机炮/火箭的瞄准线不受影响。
 */
public final class HelicopterCamera {

    // ---- 平滑参数（全部按秒计，帧率无关）----

    /** 座舱局部偏移的平滑时间常数（秒）。越小越跟手，越大越柔。 */
    private static final double OFFSET_TAU = 0.055D;
    /**
     * 局部偏移允许的最大滞后（格）。
     *
     * <p>0.28 格远小于座舱宽度，急姿态变化时相机也不会「飘出座舱」；
     * 正常飞行（偏航 40°/s、俯仰 44°/s、滚转 56°/s）的滞后约 0.1~0.2 格。
     */
    private static final double MAX_OFFSET_LAG = 0.28D;

    /** 横滚平滑时间常数（秒）。 */
    private static final double ROLL_TAU = 0.065D;
    /** 座舱地平线横滚比例：1 = 完全随机体倾斜，0 = 地平线始终水平。 */
    private static final float ROLL_SCALE = 1.0F;

    /**
     * 视角跟随的角速度上限（度/秒）。正常直升机三轴都在 60°/秒以内；
     * 单帧超过该值一定是传送/网络纠正，按上限分帧追平而不是瞬跳。
     */
    private static final float MAX_FOLLOW_RATE_DEG_PER_SEC = 900.0F;
    /** 视线与机体上下轴重合时，横滚无定义（|u.z| 上限，约 2°）。 */
    private static final float DEGENERATE_DOT = 0.9994F;
    /** 时间步长不可用时的兜底（60fps）。 */
    private static final float FALLBACK_DT = 1.0F / 60.0F;

    // ---- 复用缓冲（渲染线程独占，逐帧零分配）----
    private static final Quaternionf NOW_Q = new Quaternionf();
    private static final Quaternionf PREV_Q = new Quaternionf();
    private static final Quaternionf PREV_CONJ = new Quaternionf();
    private static final Quaternionf DQ = new Quaternionf();
    /** 本帧实际施加的旋转（正常情况下就是 {@link #DQ}；瞬移时是它的部分旋转）。 */
    private static final Quaternionf APPLIED = new Quaternionf();
    private static final Quaternionf PREV_TMP = new Quaternionf();
    private static final Quaternionf CAM_Q = new Quaternionf();
    private static final Vector3f VEC = new Vector3f();
    private static final Vector3f UP = new Vector3f();

    /** 是否已建立姿态增量基准（上机/换机后第一帧对齐机头并以当前姿态建基准）。 */
    private static boolean followActive;
    /** 正在跟踪的载具 id，换乘时清空全部平滑状态。 */
    private static int vehicleId = Integer.MIN_VALUE;
    /** 上一帧时刻（纳秒）。 */
    private static long lastFrameNanos;
    /** 本帧时间步长（秒），由 {@link #beginFrame()} 更新。 */
    private static float frameDt = FALLBACK_DT;

    /** 座舱局部偏移的平滑状态。 */
    private static boolean offsetActive;
    private static Vec3 smoothOffset = Vec3.ZERO;
    /** 地平线横滚的平滑状态。 */
    private static boolean rollActive;
    private static float smoothRoll;
    /** 上机/读档后的第一帧眼位是否要改用“当前姿态”（避免 yRotO 未初始化导致一帧错位）。 */
    private static boolean eyeCurrentPending;

    private HelicopterCamera() {
    }

    /**
     * 每帧在 {@code Camera.setup} <b>HEAD</b> 调用：更新 dt、清换乘状态、把机体姿态增量
     * 叠加到玩家视线，并同步 {@code yRotO/xRotO} 消除原版一 tick 插值滞后。
     *
     * @param firstPerson 第一人称才保留眼位/横滚平滑状态；第三人称跟随朝向但清眼位状态，
     *                    切回第一人称时直接对齐座舱，不从旧机位缓慢滑入
     */
    public static void onFrame(LocalPlayer player, Ah64Entity heli, float partialTick,
                               boolean firstPerson) {
        beginFrame();
        if (vehicleId != heli.getId()) {
            vehicleId = heli.getId();
            followActive = false;
            offsetActive = false;
            rollActive = false;
            smoothOffset = Vec3.ZERO;
            smoothRoll = 0.0F;
        }
        if (!firstPerson) {
            // 第三人称不使用座舱眼位/横滚；清掉“已初始化”标记，
            // 切回第一人称时第一帧直接对齐，避免相机从旧姿态缓慢滑入座舱。
            offsetActive = false;
            rollActive = false;
        }

        orientation(heli, partialTick, NOW_Q);
        if (!followActive) {
            // 上机 / 换机 / 读档第一帧：把视线对齐到机头，并以<b>当前 tick 姿态</b>
            // 建立增量基准。
            //
            // ⚠️ 不能只把 PREV_Q 设为插值姿态：读档时实体的 yRotO 可能还是 0，
            // NOW_Q 与真实机头相差上百度，下一帧会被当成“瞬移”。这里用当前姿态
            // 建基准 + 主动对齐，之后增量天然连续；第一帧眼位也改用当前姿态
            // （见 {@link #eyeCurrentPending}）。
            orientationCurrent(heli, PREV_Q);
            followActive = true;
            eyeCurrentPending = true;
            player.setYRot(player.getYRot()
                    + Mth.wrapDegrees(heli.getYRot() - player.getYRot()));
            // 机体 pitch 正 = 抬头；MC 的 xRot 正 = 低头，所以取反。
            player.setXRot(Mth.clamp(-heli.localPitch(), -90.0F, 90.0F));
            player.yRotO = player.getYRot();
            player.xRotO = player.getXRot();
            return;
        }

        // dQ = q_now · q_prev⁻¹：机体这一帧在世界空间中的旋转增量。
        PREV_CONJ.set(PREV_Q).conjugate();
        DQ.set(NOW_Q).mul(PREV_CONJ);

        float stepDeg = (float) Math.toDegrees(
                2.0D * Math.acos(Math.min(1.0D, Math.abs(DQ.w))));

        // 瞬移/网络纠正：单帧旋转超过上限时不“跳过”（跳过会让视线永久偏离机头），
        // 而是按上限先转一部分，剩余的留给后续帧 —— 视角在 0.1~0.2 秒内平滑追平。
        float maxStep = Math.max(0.05F, MAX_FOLLOW_RATE_DEG_PER_SEC * frameDt);
        boolean whole = stepDeg <= maxStep;
        if (whole) {
            APPLIED.set(DQ);
        } else {
            // 取最短弧：q 与 −q 等价，w<0 时翻转轴，避免绕 360°−θ 的长弧追。
            float sign = DQ.w < 0.0F ? -1.0F : 1.0F;
            float ax = DQ.x * sign;
            float ay = DQ.y * sign;
            float az = DQ.z * sign;
            float axisLen = (float) Math.sqrt(ax * ax + ay * ay + az * az);
            if (axisLen < 1.0E-6F) {
                APPLIED.set(DQ);
                whole = true;
            } else {
                APPLIED.rotationAxis((float) Math.toRadians(maxStep),
                        ax / axisLen, ay / axisLen, az / axisLen);
            }
        }

        // 相机前向（世界）= (−sin yaw·cos pitch, −sin pitch, cos yaw·cos pitch)。
        // 直接用方向矢量而不是给 yaw/pitch 加欧拉增量：过顶/大俯仰时欧拉角会折叠。
        float yawRad = (float) Math.toRadians(player.getYRot());
        float pitchRad = (float) Math.toRadians(player.getXRot());
        float cp = Mth.cos(pitchRad);
        VEC.set(-Mth.sin(yawRad) * cp, -Mth.sin(pitchRad), Mth.cos(yawRad) * cp);
        APPLIED.transform(VEC);

        float newPitch = (float) -Math.toDegrees(
                Math.asin(Mth.clamp(VEC.y, -1.0F, 1.0F)));

        // 视线接近正上/正下时 yaw 无定义（x、z 同时趋近 0）：只更新 pitch，
        // 否则 atan2 的任意值会把视角猛地拧一下。
        if (VEC.x * VEC.x + VEC.z * VEC.z > 1.0E-8F) {
            float newYaw = (float) Math.toDegrees(Math.atan2(-VEC.x, VEC.z));
            // 叠加到当前 yaw 上（不绝对赋值）：鼠标自由环视的偏移被完整保留。
            player.setYRot(player.getYRot()
                    + Mth.wrapDegrees(newYaw - player.getYRot()));
        }
        player.setXRot(Mth.clamp(newPitch, -90.0F, 90.0F));

        // 原版 setup 会在 yRotO→yRot 之间按 partialTick 插值。不同步的话，
        // 本帧刚施加的跟随即刻被插值吞掉一部分，表现为「相机慢半拍」。
        player.yRotO = player.getYRot();
        player.xRotO = player.getXRot();

        if (whole) {
            PREV_Q.set(NOW_Q);
        } else {
            // 只推进了 APPLIED 这一部分：下一帧 dQ 自动只剩“未追平”的余量。
            PREV_TMP.set(APPLIED).mul(PREV_Q);
            PREV_Q.set(PREV_TMP);
        }
    }

    /**
     * 第一人称座舱眼位（世界坐标）：机体插值位置 + 平滑后的座舱局部偏移。
     *
     * <p>只平滑局部偏移，不平滑世界坐标，原因见类注释。
     */
    public static Vec3 eyePosition(Ah64Entity heli, LocalPlayer player, float partialTick) {
        Vec3 base = new Vec3(
                Mth.lerp(partialTick, heli.xo, heli.getX()),
                Mth.lerp(partialTick, heli.yo, heli.getY()),
                Mth.lerp(partialTick, heli.zo, heli.getZ()));

        // 站立眼高：下机要按 Shift，若用 getEyeHeight()，骑乘时按住 Shift 会让
        // 眼高从 1.62 瞬间掉到 1.27，相机在座舱里猛地向下一沉。
        double eyeHeight = player.getEyeHeight(Pose.STANDING);
        Vec3 target = eyeCurrentPending
                ? heli.cockpitEyeOffsetCurrent(eyeHeight)
                : heli.cockpitEyeOffset(partialTick, eyeHeight);
        eyeCurrentPending = false;

        if (vehicleId != heli.getId()) {
            vehicleId = heli.getId();
            offsetActive = false;
        }
        if (!offsetActive) {
            // 上机第一帧直接对齐，不从世界原点/旧机位滑进来。
            smoothOffset = target;
            offsetActive = true;
        } else {
            double alpha = 1.0D - Math.exp(-Math.max(frameDt, 1.0E-4F) / OFFSET_TAU);
            smoothOffset = smoothOffset.add(target.subtract(smoothOffset).scale(alpha));

            Vec3 lag = smoothOffset.subtract(target);
            double lagLen = lag.length();
            if (lagLen > MAX_OFFSET_LAG) {
                smoothOffset = target.add(lag.scale(MAX_OFFSET_LAG / lagLen));
            }
        }
        return base.add(smoothOffset);
    }

    /**
     * 把座舱地平线横滚叠加到世界渲染 PoseStack 上（仅第一人称）。
     *
     * <p>角度 = 机体上方在相机空间的投影与屏幕「上」的夹角：
     * <pre>
     *   u_cam = R_cam · (q_plane · (0,1,0))
     *   roll  = atan2(u_cam.x, u_cam.y)
     * </pre>
     * 相机矩阵与原版 {@code renderLevel} 的两处 {@code mulPose} 同序：
     * {@code Rx(xRot) · Ry(yRot + 180)}。只改渲染矩阵、不改相机旋转，
     * 因此 {@code Camera.getLookVector()} 与机炮瞄准线保持水平。
     */
    public static void applyCockpitRoll(PoseStack poseStack, Camera camera,
                                        Ah64Entity heli, float partialTick) {
        if (ROLL_SCALE <= 0.0F) {
            return;
        }
        Vec3 upWorld = heli.bodyUpVector(partialTick);
        UP.set((float) upWorld.x, (float) upWorld.y, (float) upWorld.z);
        CAM_Q.rotationX((float) Math.toRadians(camera.getXRot()))
                .rotateY((float) Math.toRadians(camera.getYRot() + 180.0F));
        CAM_Q.transform(UP);

        // 视线与机体上下轴重合（正对机背/机腹）：屏幕「上」无定义。
        // 保持上一帧的横滚，不要突然把地平线掰平。
        if (Math.abs(UP.z) > DEGENERATE_DOT) {
            applyRoll(poseStack);
            return;
        }
        float horizontal = (float) Math.sqrt(UP.x * UP.x + UP.y * UP.y);
        if (horizontal < 1.0E-6F) {
            applyRoll(poseStack);
            return;
        }

        float target = (float) Math.toDegrees(Math.atan2(UP.x, UP.y));
        if (!rollActive) {
            smoothRoll = target;
            rollActive = true;
        } else {
            float delta = Mth.wrapDegrees(target - smoothRoll);
            if (Math.abs(delta) > 120.0F) {
                // 传送/视角重置等异常跳变：直接对齐，不绕远路。
                smoothRoll = target;
            } else {
                float alpha = (float) (1.0D
                        - Math.exp(-Math.max(frameDt, 1.0E-4F) / ROLL_TAU));
                smoothRoll += delta * alpha;
            }
            smoothRoll = Mth.wrapDegrees(smoothRoll);
        }
        applyRoll(poseStack);
    }

    /** 只施加滚转矩阵；角度接近 0 时跳过，避免无意义的矩阵乘法。 */
    private static void applyRoll(PoseStack poseStack) {
        if (rollActive && Math.abs(smoothRoll) > 1.0E-4F) {
            poseStack.mulPose(Axis.ZP.rotationDegrees(smoothRoll * ROLL_SCALE));
        }
    }

    /**
     * 离开载具 / 断线 / 换维度时清空全部状态。
     *
     * <p>下一次上机从当前姿态重新对齐，不会把上一次的平滑偏移/横滚带进来。
     */
    public static void reset() {
        followActive = false;
        vehicleId = Integer.MIN_VALUE;
        lastFrameNanos = 0L;
        frameDt = FALLBACK_DT;
        offsetActive = false;
        smoothOffset = Vec3.ZERO;
        rollActive = false;
        smoothRoll = 0.0F;
        eyeCurrentPending = false;
        NOW_Q.identity();
        PREV_Q.identity();
        PREV_CONJ.identity();
        DQ.identity();
        APPLIED.identity();
        PREV_TMP.identity();
        CAM_Q.identity();
    }

    /** 更新并返回本帧 dt（秒），夹在 1/240~0.25 秒，避免暂停/卡顿导致平滑器瞬移。 */
    private static float beginFrame() {
        long now = System.nanoTime();
        if (lastFrameNanos == 0L) {
            frameDt = FALLBACK_DT;
        } else {
            double dt = (now - lastFrameNanos) / 1.0E9D;
            if (!(dt > 0.0D) || !Double.isFinite(dt)) {
                dt = FALLBACK_DT;
            }
            frameDt = (float) Mth.clamp(dt, 1.0D / 240.0D, 0.25D);
        }
        lastFrameNanos = now;
        return frameDt;
    }

    /** 机体姿态（模型→世界）：与原版渲染器同序 Y(180°−yaw)·X(pitch)·Z(roll)。 */
    private static void orientation(Ah64Entity heli, float partialTick, Quaternionf dest) {
        float yaw = Mth.rotLerp(partialTick, heli.yRotO, heli.getYRot());
        float pitch = heli.pitch(partialTick);
        float roll = heli.roll(partialTick);
        dest.rotationY((float) Math.toRadians(180.0F - yaw))
                .rotateX((float) Math.toRadians(pitch))
                .rotateZ((float) Math.toRadians(roll));
    }

    /** 当前 tick 姿态（不插值），只用于上机/读档第一帧建立基准。 */
    private static void orientationCurrent(Ah64Entity heli, Quaternionf dest) {
        dest.rotationY((float) Math.toRadians(180.0F - heli.getYRot()))
                .rotateX((float) Math.toRadians(heli.localPitch()))
                .rotateZ((float) Math.toRadians(heli.localRoll()));
    }
}
