package chinese.steel.com.client.camera;

import chinese.steel.com.entity.JetCockpit;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Camera;
import org.joml.Quaternionf;

/**
 * 驾驶视角（<b>第一人称座舱 + 第三人称跟随机位</b>）的横滚世界变换
 * （源自自主包 chinese-steel 的 {@code F16bCockpitView}），并叠加由飞行模型实时解算、
 * 平滑插值的<b>座舱朝向提示</b>
 * （{@link #applyMotionCues}：点头 / 摆头 / 压坡摆头，纯渲染、aim-safe）。
 *
 * <h2>解决什么问题</h2>
 * 原版相机只有 yaw / pitch 两个自由度，而本机是全姿态飞行（四元数同步，
 * 支持横滚 / 筋斗）。{@link JetCameraFollower} 把机体姿态的 yaw / pitch <b>增量</b>
 * 叠加到玩家视角上实现跟随，但横滚没有自由度可叠加 —— 压坡度转弯时地平线纹丝不动。
 * 这里在世界渲染的主 PoseStack 上追加<b>横滚变换</b>，让世界绕视线滚转，
 * 地平线随飞机倾斜。第一人称与第三人称共用同一横滚：第三人称机位由
 * {@link JetCameraController} 按全姿态放在机后，机身在画面中正立，视觉与座舱一致。
 *
 * <h2>相机位置</h2>
 * 第一人称已由 {@code CameraMixin} 接管为<b>固定座舱机位</b>
 * （{@link JetCockpit#cockpitEyePos}）；第三人称由 {@link JetCameraController#chasePos}
 * 按全姿态（含滚转）接管。本类只负责朝向侧的横滚，不再做眼位补偿。
 *
 * <h2>横滚角的提取</h2>
 * ⭐ 由 {@link CockpitRollSolver} 按「<b>机体上方在相机空间中的投影</b>」求角：
 * <pre>
 *   u_cam = R_cam · (q_plane · (0,1,0))
 *   roll  = atan2(u_cam.x, u_cam.y)
 * </pre>
 * 把世界绕视线轴旋转该角，即让机体上方对齐屏幕上方 —— 这正是座舱视角的语义，
 * 且<b>与视线相对机头的偏航角无关</b>。
 *
 * <p>⛔ <b>旧实现（勿回头）</b>：取 {@code REL = R_cam · q_plane} 再绕相机 Z 做 swing-twist
 * 分解、用 {@code (z,w)} 分量求角。它的正确性依赖因子 {@code cos(ψ/2)}（ψ = 视线相对机头的
 * 偏航角）：ψ 越过 180° 时该因子变号，角度整体偏移 180° ⇒ <b>转头看向正后方时地平线
 * 瞬间翻转</b>；恰好 180° 时 z 与 w 同时为 0，旧判据 {@code zz²+ww² > 1e-8} 失败 ⇒
 * <b>横滚彻底消失</b>。这正是「第一人称转向后面时很不舒服」的根因。
 *
 * <h2>调用时机与矩阵顺序（⭐ 不可改回 prepareCullFrustum）</h2>
 * 由 {@code GameRendererMixin} 注入 1.20.1 {@code GameRenderer.renderLevel} 中
 * {@code Camera.setup} 的<b>返回点</b>（相机 yaw/pitch 已确定，PoseStack 仍为单位阵）。
 * {@code PoseStack.mulPose} 只右乘，所以此处的旋转会排在相机旋转<b>左侧</b>：
 * <pre>
 *   M = Rz(横滚) · Rx(camera.getXRot()) · Ry(camera.getYRot() + 180)
 * </pre>
 * 即横滚作用在<b>相机空间</b>（绕视线轴），与 {@link CockpitRollSolver#rollDegrees}
 * 的契约（正角 = 屏幕 x→y 逆时针）一致。若改成在 {@code prepareCullFrustum} 之前注入，
 * 矩阵变成 {@code Rx·Ry·Rz} —— Rz 绕的是<b>世界 Z 轴</b>：yaw=0 时符号相反、
 * 其他朝向则变成世界偏航/俯仰的混合，地平线不再随机体坡度倾斜。
 * 这与 {@code enjarai/do-a-barrel-roll} 把 roll 放进 {@code Camera} 自身
 * {@code rotationYXZ(yaw,pitch,roll)} 第三参数的做法同源：横滚属于相机局部旋转，
 * 不是世界系后乘。
 *
 * <p>因为横滚在 {@code prepareCullFrustum} 之前已进入共享 PoseStack，
 * <b>视锥体剔除自动与渲染变换一致</b>。
 *
 * <h2>⭐ 第三人称倒飞舒适</h2>
 * 第一人称始终保留完整滚转（座舱会随飞机倒过来）。第三人称在坡度
 * 90°→180° 之间额外乘 {@link CockpitRollSolver#invertedComfortFactor} 的
 * smoothstep 因子，并与 {@code JetCameraController} 的机位耦合使用<b>同一个</b>
 * 因子：完全倒飞时视角横滚为 0（世界正立、机身显示为倒飞），机位也从机身下方
 * 回到机头偏航/俯仰参考系，避免低空倒飞时相机贴地/穿地。
 */
public final class JetCockpitView {

    private static final Quaternionf PLANE_Q = new Quaternionf();

    /**
     * 横滚毛刺限幅（度/秒）——纯数值防护而非平滑手段。
     *
     * <p>600°/s 高于任何真实滚转（物理上限 ≈180°/s）与快速转头引起的横滚角
     * 扫掠，不产生可感知滞后；只拦截未被「参数化翻转免疫」覆盖的残余异常
     * （{@link CockpitRollSolver} 长缺 NaN 恢复等）的跳变。平滑本身由
     * {@link RollOutputFilter} 的速率跟踪（{@code cockpitRollLagTau}）承担。
     */
    private static final float ROLL_RATE_LIMIT_DEG_PER_SEC = 600.0F;

    /** 速率跟踪 + 参数化翻转免疫 + 毛刺限幅（状态随实例，{@link #reset()} 清空）。 */
    private static final RollOutputFilter ROLL_FILTER = new RollOutputFilter();

    private JetCockpitView() {
    }

    /**
     * 把驾驶视角的横滚变换叠加到渲染 PoseStack 上（第一/第三人称、驾驶本机时均调用）。
     *
     * @param poseStack    renderLevel 的主矩阵栈（相机 yaw/pitch 旋转<b>尚未</b>乘入，
     *                     因此本方法追加的旋转会成为相机空间旋转）
     * @param camera       当前相机（{@code getXRot/getYRot} 为已插值角度）
     * @param jet          正在驾驶的飞机
     * @param partialTicks 帧间插值系数
     */
    public static void apply(PoseStack poseStack, Camera camera, JetCockpit jet, float partialTicks) {
        // 晕动症缓解：允许把地平线横滚按比例削减（AircraftCameraConfig.cockpitRollScale）。
        // 完整横滚（±180°、桶滚）会让整幅画面旋转，是最强的晕动症诱因；
        // 敏感玩家可降到 0.5~0.7 —— 仍看得出坡度方向，但画面旋转幅度显著减小。
        final float baseScale = AircraftCameraConfig.cockpitRollScale();
        if (baseScale > 1.0E-4F) {
            jet.orientationAt(partialTicks, PLANE_Q);
            // 第三人称：视角横滚必须与机位滚转同源（同一个平滑系数 + 倒飞舒适因子），
            // 否则机身会在转弯/倒飞时横向漂移。第一人称不受倒飞因子影响。
            float scale = baseScale;
            if (camera.isDetached()) {
                scale *= JetCameraController.currentRollCoupling()
                        * CockpitRollSolver.invertedComfortFactor(PLANE_Q);
            }
            // ⭐ 滚转角由 CockpitRollSolver 求（机体上方在相机空间的投影），
            //    与「视线相对机头的偏航角」无关 —— 旧实现用 swing-twist 的 (z,w) 分量，
            //    其 cos(ψ/2) 因子在 ψ 越过 180° 时变号 ⇒ 看向正后方时地平线瞬间翻转 180°，
            //    恰好在 180° 时 z 与 w 同时为 0 ⇒ 横滚彻底消失。
            float rollDeg = CockpitRollSolver.rollDegrees(PLANE_Q, camera.getYRot(), camera.getXRot());
            if (!Float.isNaN(rollDeg)) {
                // NaN 帧直接跳过且不推进滤波器——恢复后经「参数化翻转免疫」平移衔接，
                // 不再产生 0.3s 的地平线自旋。
                // 速率跟踪（aim-safe：只绕视线轴旋转，不改视线方向）+ 毛刺限幅：
                // 匀速滚转零稳态滞后，滚转率变化由 τ 柔化。
                // ⭐ 缩放施加在滤波器<b>输出</b>侧而不是目标侧：滤波器始终在原始域
                //    跟踪，180° 参数化翻转在任何缩放系数下都 >90° 阈值、
                //    必被瞬时平移处理（若先缩放，scale&lt;0.5 时翻转降到阈值以下，
                //    过顶自旋会在晕动症缓解档复活）。线性滤波下两序等价。
                //    输出侧缩放为 0（完全倒飞）时仍推进滤波器，退出倒飞时无追赶滞后。
                float filtered = ROLL_FILTER.update(rollDeg,
                        AircraftCameraConfig.cockpitRollLagTau(),
                        ROLL_RATE_LIMIT_DEG_PER_SEC, dtSeconds());
                float limited = filtered * scale;
                if (Math.abs(limited) >= 1.0E-4F) {
                    poseStack.mulPose(Axis.ZP.rotationDegrees(limited));
                }
            }
        }
        applyShakeRoll(poseStack);
        applyMotionCues(poseStack);
    }

    /** 距上一帧的秒数（首帧/复位后为 0，滤波器直通对齐）。 */
    private static float dtSeconds() {
        long now = System.nanoTime();
        float dt = rollTimed ? (now - rollNanos) / 1.0E9F : 0.0F;
        rollNanos = now;
        rollTimed = true;
        return dt;
    }

    /** 滤波器时间基准（纳秒）；{@link #rollTimed} 为 false 时无效。 */
    private static long rollNanos;
    private static boolean rollTimed;

    /** 离开载具/切换视角模式时清空滤波状态（由 {@code JetCameraFollower.reset} 调用）。 */
    public static void reset() {
        rollTimed = false;
        rollNanos = 0L;
        ROLL_FILTER.reset();
    }

    /**
     * 导弹发射后坐的座舱横滚微震（纯渲染，不写回相机旋转）。
     *
     * <p>没有接到 {@code Camera.setRotation} 上：那样会改变 {@code getLookVector()}，
     * 进而改变导弹/机炮的出膛方向与锁定基准。世界 PoseStack 的附加横滚只影响画面观感。
     */
    private static void applyShakeRoll(PoseStack poseStack) {
        float deg = J20CombatShake.rollDeg();
        if (Math.abs(deg) > 1.0E-4F) {
            poseStack.mulPose(Axis.ZP.rotationDegrees(deg));
        }
    }

    /**
     * 座舱朝向提示（点头 / 摆头 / 压坡摆头）——纯渲染叠加，不写回相机旋转。
     *
     * <p>数据源与眼位偏移同源：{@link CockpitDynamics} 每帧从本机飞行模型实时解算、
     * 一阶指数平滑（帧率无关、无振荡）。这里把相机系头部运动换算成世界渲染矩阵旋转：
     * <ul>
     *   <li>俯仰（视线上抬为正）⇒ {@code XP(−pitch)}：世界绕相机右轴转，准星相对画面微移；</li>
     *   <li>偏航（视线右转为正）⇒ {@code YP(+yaw)}：世界绕相机上轴转；</li>
     *   <li>横滚（与地平线横滚同向）⇒ {@code ZP(+roll)}：绕视线轴，<b>零视差、aim-safe</b>。</li>
     * </ul>
     *
     * <p>⛔ 与 {@link #applyShakeRoll} 同一纪律：<b>不接 {@code Camera.setRotation}</b>，
     * 因此 {@code getLookVector()}（导弹/机炮出膛方向、锁定基准）与玩家 yaw/pitch
     * 记账完全不变。俯仰/偏航只让<b>画面</b>产生 ≤1° 量级的有界视差；需要绝对
     * 「弹道沿准星」时把 {@code cockpitMotionCueScale} 设 0。叠加在地平线横滚之后，
     * 提示相对已横滚的座舱框架施加（头随座椅倾斜，符合真实飞行员颈部运动语义）。
     */
    private static void applyMotionCues(PoseStack poseStack) {
        if (!AircraftCameraConfig.cockpitMotionCues()) {
            return;
        }
        final float scale = AircraftCameraConfig.cockpitMotionCueScale();
        if (scale <= 1.0E-4F) {
            return;
        }
        final float pitch = CockpitDynamics.cuePitchDeg() * scale;
        final float yaw = CockpitDynamics.cueYawDeg() * scale;
        final float roll = CockpitDynamics.cueRollDeg() * scale;
        if (Math.abs(pitch) < 1.0E-4F && Math.abs(yaw) < 1.0E-4F && Math.abs(roll) < 1.0E-4F) {
            return;
        }
        if (Math.abs(pitch) >= 1.0E-4F) {
            poseStack.mulPose(Axis.XP.rotationDegrees(-pitch));
        }
        if (Math.abs(yaw) >= 1.0E-4F) {
            poseStack.mulPose(Axis.YP.rotationDegrees(yaw));
        }
        if (Math.abs(roll) >= 1.0E-4F) {
            poseStack.mulPose(Axis.ZP.rotationDegrees(roll));
        }
    }
}
