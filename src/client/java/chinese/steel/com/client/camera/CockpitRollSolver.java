package chinese.steel.com.client.camera;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 第一人称座舱「地平线横滚」的解算器。
 * （1:1 复刻自主包 chinese-steel 的 {@code CockpitRollSolver}。）
 *
 * <p><b>零 Minecraft 依赖</b>（只 import JOML），因此可用 {@code tools/run-camera-tests.sh}
 * 直接验证。
 *
 * <h2>要解决什么</h2>
 * 第一人称相机只有 yaw/pitch 两个自由度，表示不了横滚。于是把<b>世界</b>绕视线轴反向旋转，
 * 让地平线随机体倾斜 —— 这就是座舱视角的横滚感。
 *
 * <h2>⭐ 旧实现为何在「看向后方」时出错</h2>
 * 旧代码取 {@code REL = R_cam · q_plane}（机体姿态在相机空间的表示），再做绕相机 Z 轴的
 * swing-twist 分解、取 {@code (z,w)} 分量求角：{@code roll = 2·atan2(REL.z, REL.w)}。
 *
 * <p>令 ψ 为「视线相对机头的偏航角」。可以证明（把 REL 展开成四元数）：
 * <pre>
 *   REL = (sin(ψ/2)·sin(α/2), cos(α/2)·sin(ψ/2), cos(ψ/2)·sin(α/2), cos(ψ/2)·cos(α/2))
 * </pre>
 * ⇒ {@code z = cos(ψ/2)·sin(α/2)}、{@code w = cos(ψ/2)·cos(α/2)}。于是
 * {@code 2·atan2(z,w) = α}，<b>与 ψ 无关</b> —— 在 |ψ| &lt; 180° 内是对的；
 * 但那个 {@code cos(ψ/2)} 因子在 <b>ψ 越过 180° 时变号</b>，{@code atan2} 随之整体偏移 180°
 * ⇒ <b>玩家转头看向正后方时，地平线会瞬间翻转 180°</b>；恰好 180° 时 z 与 w 同时为 0，
 * 旧代码的 {@code zz²+ww² > 1e-8} 判据直接失败、横滚彻底消失。这正是
 * 「第一人称转向后面时很不舒服」的来源。
 *
 * <h2>现方案：直接用机体上方在相机空间中的投影</h2>
 * <pre>
 *   u_world = q_plane · (0,1,0)              // 机体上方（世界）
 *   u_cam   = R_cam · u_world                // → 相机空间（x 右、y 上）
 *   roll    = atan2(u_cam.x, u_cam.y)        // 机体上方相对屏幕"上"的偏角
 * </pre>
 * 把世界绕视线轴旋转 {@code roll} 即让<b>机体上方对齐屏幕上方</b>——这正是座舱视角的语义，
 * 而且<b>与 ψ 完全无关</b>（机体上方是客观方向，不随你把头转向哪边而改变）。
 * 据此，看向正后方时得到的是物理正确的镜像侧倾，而不是突变或消失。
 *
 * <p>唯一退化情形：视线与机体上下轴重合（正对机腹/机背看）—— 此时"上方"在屏幕上无定义，
 * 返回 {@link Float#NaN}，调用方跳过本帧横滚。
 *
 * <h2>⭐ 输出值的施加契约：相机空间（绕视线轴），必须左乘相机旋转</h2>
 * 返回值是 {@code u_cam} 在屏幕平面 (x 右、y 上) 中相对 +Y 的偏角，
 * 正角 = 屏幕 x→y 逆时针。施加时必须满足：
 * <pre>
 *   M_view = Rz(roll) · Rx(xRot) · Ry(yRot + 180)
 * </pre>
 * 也就是「先滚、后乘相机 yaw/pitch」。{@code PoseStack.mulPose} 只右乘，因此必须把
 * 横滚放在相机两次 mulPose <b>之前</b>（{@code Camera.setup} 返回点），而不是
 * {@code prepareCullFrustum} 之前 —— 后者得到 {@code Rx·Ry·Rz}，Rz 绕世界 Z 轴，
 * yaw=0 时符号相反，其他朝向退化成世界偏航/俯仰混合。
 * {@code enjarai/do-a-barrel-roll} 用 {@code rotationYXZ(yaw,pitch,roll)} 把横滚放进
 * 相机自身旋转，是同一条约束的另一种写法。
 */
public final class CockpitRollSolver {

    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0D);
    /**
     * 判定「视线与机体上下轴重合」的阈值（|u_cam.z| 的上限）。
     * 取 cos(约 2°) ≈ 0.9994 —— 再靠近就该判为退化。
     */
    private static final float DEGENERATE_DOT = 0.9994F;

    /**
     * 第三人称「倒飞舒适」过渡的起始坡度（度）。
     *
     * <p>坡度 ≤ 该值时保持完整随机体滚转（正飞到刀刃边缘都有横滚沉浸感）；
     * 从该值到 180° 用 smoothstep 把滚转平滑收敛到 0 —— 完全倒飞时地平线正立、
     * 机身显示为倒飞，姿态最易读。仅第三人称使用，第一人称始终保留完整滚转。
     */
    public static final float INVERTED_BLEND_START_DEG = 90.0F;

    // 复用实例，避免逐帧分配（渲染线程独占；rollDegrees 与 invertedComfortFactor
    // 在 JetCockpitView 中串行调用，共用 CAM/UP/FWD 安全）
    private static final Quaternionf CAM = new Quaternionf();
    private static final Vector3f UP = new Vector3f();
    private static final Vector3f FWD = new Vector3f();

    private CockpitRollSolver() {
    }

    /**
     * 求应施加到世界渲染 PoseStack 上的绕视线轴滚转角。
     *
     * @param planeOrientation 机体姿态（模型→世界四元数），只读
     * @param cameraYawDeg     相机偏航角（MC 约定，度）
     * @param cameraPitchDeg   相机俯仰角（度）
     * @return 角度（度，正负与 {@code Axis.ZP.rotationDegrees} 同向）；
     *         视线与机体上下轴重合时返回 {@link Float#NaN}
     */
    public static float rollDegrees(Quaternionf planeOrientation, float cameraYawDeg,
                                   float cameraPitchDeg) {
        // 相机旋转与原版 renderLevel 的两次 mulPose 同序：XP(xRot) 然后 YP(yRot + 180)
        CAM.rotationX(cameraPitchDeg * DEG_TO_RAD)
                .rotateY((cameraYawDeg + 180.0F) * DEG_TO_RAD);

        // 机体上方：先由机体姿态转到世界，再由相机旋转转到相机空间
        planeOrientation.transform(0.0F, 1.0F, 0.0F, UP);
        CAM.transform(UP);

        if (Math.abs(UP.z) > DEGENERATE_DOT) {
            return Float.NaN;
        }
        float horizontal = (float) Math.sqrt(UP.x * UP.x + UP.y * UP.y);
        if (horizontal < 1.0E-6F) {
            return Float.NaN;
        }
        return (float) Math.toDegrees(Math.atan2(UP.x, UP.y));
    }

    /**
     * 第三人称「倒飞舒适」因子：{@code 1 = 完整随机体滚转}，{@code 0 = 地平线锁定}。
     *
     * <p>判据是<b>机体绕自身机头的倾角</b>（0° 正飞、90° 刀刃、180° 倒飞），
     * 由 {@link #rollDegrees} 在「视线 = 机头」的参考系里求得 —— 与玩家当前看向哪里
     * 无关，因此环视时不会改变倒飞处理。相比直接用机体上方的世界 Y 分量，这个判据
     * 在<b>倒飞 + 抬头/低头</b>时仍然精确等于 180°（后者会被俯仰稀释成 135° 之类，
     * 导致倒飞时地平线仍歪 90°）：
     * <ul>
     *   <li>倾角 ≤ {@link #INVERTED_BLEND_START_DEG}（90°）：返回 1，
     *       第三人称继续与第一人称一样完整滚转；</li>
     *   <li>90° → 180°：smoothstep 平滑降到 0。画面等效于「世界横滚比例」从 1 缓降到 0，
     *       机身在屏幕上逐渐显示为倒飞；</li>
     *   <li>180°（完全倒飞）：返回 0，地平线正立、机身倒飞，天地可读；</li>
     * </ul>
     * 该因子同时用于第三人称<b>视角横滚</b>与<b>机位滚转耦合</b>，两者同源 ⇒
     * 机身始终保持在画面中心，不会因视角与机位不同步而横向漂移。
     *
     * @param bodyOrientation 机体姿态（模型→世界四元数），只读
     * @return 0..1 的滚转比例
     */
    public static float invertedComfortFactor(Quaternionf bodyOrientation) {
        // 机头方向的 MC yaw/pitch：用「视线 = 机头」求机体倾角，排除玩家环视的影响。
        bodyOrientation.transform(0.0F, 0.0F, -1.0F, FWD);
        float ny = FWD.y;
        if (ny > 1.0F) {
            ny = 1.0F;
        } else if (ny < -1.0F) {
            ny = -1.0F;
        }
        final float noseYaw = (float) Math.toDegrees(Math.atan2(-FWD.x, FWD.z));
        final float nosePitch = (float) -Math.toDegrees(Math.asin(ny));

        final float roll = rollDegrees(bodyOrientation, noseYaw, nosePitch);
        if (Float.isNaN(roll)) {
            return 1.0F;   // 退化（理论上不会：机体上方 ⟂ 机头）→ 保持完整滚转
        }
        final float bankDeg = Math.abs(roll);   // rollDegrees 已在 ±180 内
        if (bankDeg <= INVERTED_BLEND_START_DEG) {
            return 1.0F;
        }
        final float t = (bankDeg - INVERTED_BLEND_START_DEG)
                / (180.0F - INVERTED_BLEND_START_DEG);
        if (t >= 1.0F) {
            return 0.0F;
        }
        // smoothstep：两端一阶导为 0，进入/退出倒飞段没有折角
        return 1.0F - t * t * (3.0F - 2.0F * t);
    }
}
