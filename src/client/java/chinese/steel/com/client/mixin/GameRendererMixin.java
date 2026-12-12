package chinese.steel.com.client.mixin;

import chinese.steel.com.client.camera.AircraftCameraConfig;
import chinese.steel.com.client.camera.CockpitRollSolver;
import chinese.steel.com.client.camera.HelicopterCamera;
import chinese.steel.com.client.camera.JetCockpitView;
import chinese.steel.com.client.camera.JetFovController;
import chinese.steel.com.client.weapon.ZoomController;
import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.JetCockpit;
import chinese.steel.com.entity.TelLauncherEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * <b>飞行器第一人称座舱的地平线横滚</b>（AH-64 欧拉姿态 + J-20 四元数姿态两条分支）。
 *
 * <p>J-20 / F-14 分支沿用主包 chinese-steel 的「横滚由 {@code CockpitRollSolver} 求、
 * 只在渲染矩阵上施加」设计，但<b>注入点已修正</b>：主包在
 * {@code prepareCullFrustum} 之前追加 {@code Axis.ZP}，而 1.20.1 的 PoseStack 只右乘，
 * 那个位置得到的是绕<b>世界 Z 轴</b>的旋转（详见下节）。
 *
 * <h2>为什么必须注入在 {@code Camera.setup} 返回之后、相机 mulPose 之前</h2>
 * 1.20.1 {@code GameRenderer.renderLevel(float, long, PoseStack)} 的真实顺序：
 * <pre>
 *   camera.setup(...)                                   // 相机位置/朝向
 *   poseStack.mulPose(XP(camera.getXRot()))             // ← 本类横滚必须在它们之前
 *   poseStack.mulPose(YP(camera.getYRot() + 180))
 *   ...
 *   levelRenderer.prepareCullFrustum(poseStack, camPos, projection)
 *   levelRenderer.renderLevel(poseStack, ...)
 * </pre>
 * {@code PoseStack.mulPose} 只能<b>右乘</b>（{@code Matrix4f.rotate}）：先调用的旋转在左、
 * 后调用的在右。因此：
 * <ul>
 *   <li>在相机 mulPose <b>之前</b>追加 {@code ZP(roll)} ⇒
 *       {@code M = Rz(roll)·Rx(xRot)·Ry(yRot+180)} = <b>相机空间</b>的绕视线轴横滚
 *       （与 {@code CockpitRollSolver} 的契约一致：正角 = 屏幕 x→y 逆时针）；</li>
 *   <li>在相机 mulPose <b>之后</b>追加（旧实现的 prepareCullFrustum 注入点）⇒
 *       {@code M = Rx·Ry·Rz(roll)}，Rz 作用在<b>世界 Z 轴</b>：yaw=0 时等价于
 *       相机空间横滚但<b>符号相反</b>，其他朝向则退化成世界偏航/俯仰的混合。</li>
 * </ul>
 * 参考 {@code enjarai/do-a-barrel-roll}：它把横滚作为 {@code Camera} 自身旋转的第三个
 * 自由度（{@code rotationYXZ(yaw, pitch, roll)} 的 roll 参数）注入 —— 横滚永远属于
 * <b>相机局部旋转</b>，而不是世界系的后乘。本项目 1.20.1 的相机旋转由 GameRenderer
 * 用 yaw/pitch 重建，因此等价做法是在它重建之前把 roll 放进同一个 PoseStack。
 *
 * <p>横滚在 {@code prepareCullFrustum} 之前已经进入共享 PoseStack，
 * <b>视锥体剔除仍与渲染一致</b>。
 *
 * <p>只改渲染矩阵，不改 {@link Camera} 的 yaw/pitch，因此：
 * <ul>
 *   <li>准星仍在屏幕中心，机炮/火箭的瞄准线不受横滚影响；</li>
 *   <li>HUD 保持水平，不会跟着地平线一起歪；</li>
 *   <li>第一人称与第三人称<b>都施加</b>：第三人称机位由
 *       {@code JetCameraController} 按全姿态（含滚转）放在机后，视角再按同一
 *       机体上方向滚转，机身在画面中保持正立、地平线随机体倾斜 —— 与第一人称
 *       座舱的视觉一致。</li>
 * </ul>
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {

    @Shadow
    @Final
    private Camera mainCamera;

    // TEL 第一人称姿态：渲染线程独占的复用缓冲，逐帧零分配
    private static final Quaternionf TEL_BODY = new Quaternionf();
    private static final Quaternionf TEL_CAM = new Quaternionf();
    private static final Vector3f TEL_FWD = new Vector3f();

    @Inject(method = "renderLevel",
            at = @At(value = "INVOKE", target =
                    "Lnet/minecraft/client/renderer/LevelRenderer;prepareCullFrustum"
                            + "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/phys/Vec3;Lorg/joml/Matrix4f;)V"))
    private void icbm$helicopterCockpitRoll(float partialTicks, long finishNanoTime,
                                            PoseStack poseStack, CallbackInfo ci) {
        if (this.mainCamera.isDetached()) {
            return;
        }
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null || this.mainCamera.getEntity() != player) {
            return;
        }
        if (!(player.getRootVehicle() instanceof Ah64Entity heli) || heli.isRemoved()) {
            return;
        }
        if (heli.getControllingPassenger() != player) {
            return;
        }
        HelicopterCamera.applyCockpitRoll(poseStack, this.mainCamera, heli, partialTicks);
    }

    /**
     * <b>J-20 / F-14 第一人称 + 第三人称的地平线横滚</b>。
     *
     * <p>机制与 AH-64 分支一致，差异在<b>注入点</b>、<b>视角模式</b>与<b>姿态源</b>：
     * <ul>
     *   <li>注入点在 {@code Camera.setup} 返回之后：此时相机 yaw/pitch 已确定
     *       （第三人称的反向视角也已由原版完成 180° 翻转），而 PoseStack 尚未被
     *       相机旋转污染 —— 横滚因此落在<b>相机空间</b>（见类注释的矩阵顺序推导）；</li>
     *   <li>不再排除 {@code detached}：第三人称机位由 {@code JetCameraController}
     *       以全姿态（含滚转）放在机后，这里再施加同一横滚，机身在画面中保持正立、
     *       地平线随机体倾斜，与座舱视角一致；</li>
     *   <li>姿态源是实体四元数（全姿态可表示）；横滚角由 {@code CockpitRollSolver}
     *       按「机体上方在相机空间的投影」求出，与视线相对机头的偏航角无关
     *       （旧 swing-twist 实现在看向正后方时会翻转 180°/彻底消失）。</li>
     * </ul>
     */
    @Inject(method = "renderLevel",
            at = @At(value = "INVOKE", target =
                    "Lnet/minecraft/client/Camera;setup"
                            + "(Lnet/minecraft/world/level/BlockGetter;"
                            + "Lnet/minecraft/world/entity/Entity;ZZF)V",
                    shift = At.Shift.AFTER))
    private void icbm$j20CockpitRoll(float partialTicks, long finishNanoTime,
                                     PoseStack poseStack, CallbackInfo ci) {
        Entity entity = this.mainCamera.getEntity();
        if (entity == null) {
            return;
        }
        Entity root = entity.getRootVehicle();
        JetCockpit jet = JetCockpit.pilotedBy(root, entity);
        if (jet == null) {
            return;
        }
        if (!AircraftCameraConfig.cockpitRollView()) {
            return;
        }
        JetCockpitView.apply(poseStack, this.mainCamera, jet, partialTicks);
    }

    /**
     * <b>TEL 第一人称驾驶视角随机体地形姿态俯仰/横滚</b>（纯渲染，不改视线逻辑方向）。
     *
     * <p>与 J-20 横滚同一注入点、同一条相机空间约束：
     * <pre>
     *   M = Rx(-pitch) · Rz(roll) · Rx(cameraPitch) · Ry(cameraYaw + 180)
     * </pre>
     * 因此准星/HUD 不歪、{@code getLookVector()} 不变（TEL 的打击瞄准走 GUI）。
     *
     * <p>横滚由 {@link CockpitRollSolver} 按「机体上方在相机空间投影」求，环视时
     * 仍正确；俯仰只取机体前向在相机前向分量上的投影，环视越大衰减越多，
     * 避免侧看时被强行抬头。第三人称不施加（与 ywzj HTF5980 的
     * {@code rot_by_vehicle_in_third_person=false} 一致），车身倾斜仍完整可见。
     */
    @Inject(method = "renderLevel",
            at = @At(value = "INVOKE", target =
                    "Lnet/minecraft/client/Camera;setup"
                            + "(Lnet/minecraft/world/level/BlockGetter;"
                            + "Lnet/minecraft/world/entity/Entity;ZZF)V",
                    shift = At.Shift.AFTER))
    private void icbm$telCockpitTilt(float partialTicks, long finishNanoTime,
                                     PoseStack poseStack, CallbackInfo ci) {
        if (this.mainCamera.isDetached()) {
            return;
        }
        Entity entity = this.mainCamera.getEntity();
        if (!(entity instanceof LocalPlayer player)) {
            return;
        }
        if (!(player.getVehicle() instanceof TelLauncherEntity tel) || tel.isRemoved()
                || tel.getControllingPassenger() != player) {
            return;
        }
        float pitch = tel.terrainPitch(partialTicks);
        float roll = tel.terrainRoll(partialTicks);
        if (Math.abs(pitch) < 1.0E-4F && Math.abs(roll) < 1.0E-4F) {
            return;
        }
        float bodyYaw = Mth.rotLerp(partialTicks, tel.yRotO, tel.getYRot());
        TEL_BODY.rotationY((float) Math.toRadians(180.0F - bodyYaw))
                .rotateX((float) Math.toRadians(pitch))
                .rotateZ((float) Math.toRadians(roll));

        // 横滚：机体上方在相机空间的投影
        float rollDeg = CockpitRollSolver.rollDegrees(TEL_BODY,
                this.mainCamera.getYRot(), this.mainCamera.getXRot());

        // 俯仰：机体前向在相机前向分量上的仰角，按「正对程度」衰减
        TEL_BODY.transform(0.0F, 0.0F, -1.0F, TEL_FWD);
        TEL_CAM.rotationX((float) Math.toRadians(this.mainCamera.getXRot()))
                .rotateY((float) Math.toRadians(this.mainCamera.getYRot() + 180.0F));
        TEL_CAM.transform(TEL_FWD);
        float align = Mth.clamp(-TEL_FWD.z, 0.0F, 1.0F);
        float pitchDeg = (float) Math.toDegrees(Math.atan2(TEL_FWD.y,
                Math.max(1.0E-4D, -TEL_FWD.z))) * align;

        if (Math.abs(pitchDeg) >= 1.0E-4F) {
            poseStack.mulPose(Axis.XP.rotationDegrees(-pitchDeg));
        }
        if (!Float.isNaN(rollDeg) && Math.abs(rollDeg) >= 1.0E-4F) {
            poseStack.mulPose(Axis.ZP.rotationDegrees(rollDeg));
        }
    }

    /**
     * <b>取消原版视角摇晃（bobView）</b>——SuperbWarfare 第一人称稳定性的第一层。
     *
     * <p>原版在玩家「行走」时给相机叠加低频上下/左右摇晃，这对高速高动态的
     * 战斗机是第一大噪声源；即使乘客状态下行进距离通常为 0，也不应依赖这个前提
     * （服务端修正、上下机瞬间、载具被推挤都可能让 walkDist 产生差值）。
     * 驾驶 J-20 的第一人称一律取消。
     *
     * <p>目标方法在 1.20.1 是 {@code private void bobView(PoseStack, float)}，
     * 已用 {@code javap} 对官方映射核对过签名。
     */
    @Inject(method = "bobView", at = @At("HEAD"), cancellable = true)
    private void icbm$noBobView(PoseStack poseStack, float partialTicks, CallbackInfo ci) {
        if (isStableCockpitPilot()) {
            ci.cancel();
        }
    }

    /**
     * <b>取消原版受击镜头抖动（bobHurt）</b>。
     *
     * <p>原版在玩家受伤时给相机叠一次倾斜+位移；空战中每一发命中都会触发，
     * 叠加在机体自身的剧烈姿态上就是「被打了就晃一下」——与飞行机动无关，
     * 属于纯噪声。伤害反馈仍由 HUD 血条/受击音/座舱抖动（{@code J20CombatShake}）
     * 承担，不会丢失可读性。
     */
    @Inject(method = "bobHurt", at = @At("HEAD"), cancellable = true)
    private void icbm$noBobHurt(PoseStack poseStack, float partialTicks, CallbackInfo ci) {
        if (isStableCockpitPilot()) {
            ci.cancel();
        }
    }

    /** 是否「第一人称驾驶 J-20 且开启了稳定座舱」。 */
    private static boolean isStableCockpitPilot() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || !AircraftCameraConfig.smoothCockpitView()
                || !mc.options.getCameraType().isFirstPerson()) {
            return false;
        }
        Entity root = player.getRootVehicle();
        // 驾驶身份由端口判定：F-14 是纯 Entity，写 instanceof LivingEntity 会把它排除。
        return JetCockpit.pilotedBy(root, player) != null;
    }

    /**
     * <b>速度感应 FOV</b>：在原版 {@code getFov} 的返回值上叠加
     * {@link JetFovController} 的平滑偏移（巡航 70 / 加力 86 / 低速 65，
     * 大过载再压缩 4°）。
     *
     * <p>用「返回值叠加」而不是替换：原版已经把玩家 FOV 设置、望远镜/缩放、
     * 水下/药水修正都算进去了，叠加偏移不会破坏这些逻辑；偏移量按
     * {@code baseFov / 70} 等比缩放。
     */
    @Inject(method = "getFov", at = @At("RETURN"), cancellable = true)
    private void icbm$j20SpeedFov(Camera camera, float partialTicks, boolean useFovSetting,
                                  CallbackInfoReturnable<Double> cir) {
        final boolean speedFov = AircraftCameraConfig.speedFov();
        final float zoom = ZoomController.factor();
        final boolean zoomed = Math.abs(zoom - 1.0F) > 1.0E-4F;
        if (!speedFov && !zoomed) {
            return;
        }
        Entity entity = camera.getEntity();
        // ⚠️ 相机实体在这里可能为 null：进入世界 / 重生 / 维度切换后的第一帧，
        // renderLevel 会先用一个「尚未绑定实体」的 Camera 调 getFov。
        // 2026-11-07 实机崩溃（NPE at getRootVehicle）就是漏了这个判空。
        if (entity == null) {
            return;
        }
        Entity root = entity.getRootVehicle();
        JetCockpit jet = JetCockpit.pilotedBy(root, entity);
        if (jet == null) {
            // M1A2 坦克：右键缩放（与机炮缩放共用 ZoomController 的帧率无关曲线）
            if (zoomed && root instanceof chinese.steel.com.entity.tank.M1A2Entity) {
                Double base = cir.getReturnValue();
                if (base != null) {
                    cir.setReturnValue(base * zoom);
                }
            }
            return;
        }
        Double base = cir.getReturnValue();
        if (base == null) {
            return;
        }
        double fov = base;
        if (speedFov) {
            fov = JetFovController.SHARED.apply(fov);
        }
        // 机炮右鍵缩放：乘性叠加在速度感应 FOV 之后（ZoomController 已帧率无关）
        if (zoomed) {
            fov *= zoom;
        }
        cir.setReturnValue(fov);
    }

    /**
     * 取出「可驾驶喷气机」的视角端口；不是喷气机或已移除时返回 {@code null}。
     *
     * <p>⛔ 唯一真源是 {@link JetCockpit#of(Entity)} / {@link JetCockpit#pilotedBy(Entity, Entity)}。
     * 本地不要再写一遍 {@code instanceof}：F-14 是纯 {@code Entity}，
     * 任何 `instanceof LivingEntity` 的判定都会把它静默排除（第八轮实机事故）。
     */
    private static JetCockpit jetCockpitOf(Entity root) {
        return JetCockpit.of(root);
    }
}
