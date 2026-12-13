package chinese.steel.com.client.mixin;

import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.TelLauncherEntity;
import chinese.steel.com.entity.Type1130Entity;
import chinese.steel.com.entity.tank.M1A2Entity;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.util.Mth;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 载具座舱内的玩家模型变换（纯视觉，不影响碰撞/交互/hitbox）。
 *
 * AH-64：玩家模型随机体姿态倾斜 + 缩放进座舱
 * 实体的 {@code positionRider} 已经把玩家位置放到座舱（含俯仰/滚转），但原版 {@link PlayerRenderer} 只应用玩家的 yaw，玩家的身体始终是竖直的：直升机压 30° 坡度时，第三人称看到的
 * 是「一个人笔直竖在倾斜的座舱里」，头/肩穿出舱盖，脚还可能悬空。
 *
 * 这里在渲染前把整具玩家模型绕脚底旋转到机体姿态：
 *
 *   R = Y(180−bodyYaw) · X(pitch) · Z(roll) · Y(180−bodyYaw)⁻¹
 *
 * 原版随后会施加自己的 {@code Y(180−entityYaw)}，两者相乘后得到 {@code Y·X·Z}，与 {@code Ah64Renderer} 绘制机体时的顺序完全一致（先滚转、再俯仰、最后偏航）。之所以要先做「共轭
 * 」，是因为 HEAD 注入点时原版的 Y 还没入栈；直接 {@code X·Z} 会被原版的 Y 夹在中间，得到 {@code Y·X·Z·Y} 的错误顺序，大坡度下模型会绕着机体纵轴扭转。
 *
 * 用机体 yaw 而不是玩家 yaw 做共轭基准：第一人称允许鼠标环视，玩家 yaw 与机头有偏差；用玩家 yaw 会让倾斜轴跟着视线转，身体看起来像「斜着挂在座位上」。机体 yaw 保证倾斜轴始终是机身横
 * 轴/纵轴。
 *
 * 缩放：整机放大 1.20 后座舱净高约 1.65 格（脚底 1.04 → 盖顶 2.69，{@code seatY} 已补偿固定眼高），1.8 格高的玩家模型按 {@value #AH64_PILOT_SCALE} 缩到约 1.51 格，头顶 2.55、
 * 留 0.13 格余量。玩家模型保持世界尺寸，座舱变大后显得更宽敞，不跟着放大玩家，否则 1.8 格身高会被拉到 2.16 格。
 *
 * J-20：四元数姿态对齐 + 缩放
 * 座舱竖直空间约 0.9 格（canopyFrame y 1.34~2.28），1.0 倍时上半身整段穿出舱盖，因此保持 {@value #J20_PILOT_SCALE}（约 1.19 格高）。
 *
 * 姿态直接取实体四元数 {@code orientationAt}，在 HEAD 施加 {@code Q_full · Y(180−bodyYaw)⁻¹}：原版随后会施加 {@code Y(180−entityYaw)}，无环视时两者相乘恰好等于机体完整姿
 * 态。J-20 常做 90° 滚转、筋斗与大迎角，不补这一层的话第三人称里驾驶员始终竖直坐着，机翼滚到 90° 时人会横穿座舱。第一人称眼位/横滚/开火抖动由 {@code JetCameraFollower} +
 * {@code JetCockpitView} 负责（Camera.setup HEAD/TAIL 与 GameRenderer 的 PoseStack 横滚），本 mixin 只影响第三人称 / F5。
 *
 * 第一人称
 * 原版第一人称不渲染自身全身模型，本 mixin 只影响第三人称 / F5。第一人称的座舱眼位、视线随机体增量、地平线横滚由 {@code HelicopterCamera} + {@code GameRendererMixin} 负责，两者
 * 共用同一套 {@code Y·X·Z} 姿态约定，切视角时身体与相机不会错位。
 *
 * M1A2：只下沉、不旋转
 * 坦克驾驶员模型需要再藏进车体 2 格（{@link M1A2Entity#RIDER_RENDER_DROP}）。这里只做 {@code translate}，不给姿态：车体俯仰/侧倾对第三人称的影响由 10.5 格的相机距离吸收，玩家模
 * 型跟着倾斜反而会在坡道上把头穿出舱口。关键约束是「只能动绘制」，实体的 {@code SEAT} 一变，第三人称相机锚点（玩家眼位）会一起下沉，直接变成钻地视角。
 */
@Mixin(PlayerRenderer.class)
public abstract class PlayerRendererMixin {

    /** J-20 座舱内玩家模型缩放比例。 */
    private static final float J20_PILOT_SCALE = 0.66F;
    /** AH-64 座舱内玩家模型缩放比例（1.8 × 0.84 ≈ 1.51 格）。 */
    private static final float AH64_PILOT_SCALE = 0.84F;
    /**
     * F-14 座舱内玩家模型缩放比例：1.0（不缩放）。
     *
     * 不是漏调。F-14 的 {@code RIDER_SEAT.y = 0.70} 是按「玩家站姿眼高 1.62 + 第一人称相机 2.30」反解出来的，两者本就自洽；座舱竖直空间 0.70 → 舱盖顶 2.63 有 1.93 格，1.8
     * 格高的模型放得下。缩放反而会让第三人称看到的头位与第一人称相机错开（切视角时视点上下跳）。
     */
    private static final float F14_PILOT_SCALE = 1.0F;

    // 渲染线程独占的复用缓冲，逐帧零分配（与 HelicopterCamera 同款做法）
    private static final Quaternionf BODY_YAW = new Quaternionf();
    private static final Quaternionf BODY_ROT = new Quaternionf();
    private static final Quaternionf BODY_YAW_CONJ = new Quaternionf();
    private static final Quaternionf BODY_OUT = new Quaternionf();
    // J-20 / F-14：姿态源是实体四元数，单独一组缓冲，避免与 AH-64 的欧拉路径互相覆盖
    private static final Quaternionf J20_ORIENT = new Quaternionf();
    private static final Quaternionf J20_YAW = new Quaternionf();
    private static final Quaternionf J20_YAW_CONJ = new Quaternionf();
    private static final Quaternionf J20_OUT = new Quaternionf();
    private static final Quaternionf F14_ORIENT = new Quaternionf();
    private static final Quaternionf F14_YAW = new Quaternionf();
    private static final Quaternionf F14_YAW_CONJ = new Quaternionf();
    private static final Quaternionf F14_OUT = new Quaternionf();

    /**
     * 1130 近防炮操作员：整具玩家模型不渲染。
     *
     * 操作员骑在炮塔顶（座位高出炮体 2.55 格），第三人称 / F5 下人形直接立在雷达与
     * 炮管之间，视觉上把自动武器站演成了「扛着炮的人」。近防炮本来就是无人值守的
     * 自动武器，手动接管时把操作员模型整体隐藏（对所有观察者生效，含名牌），
     * 画面保持「一座炮」而不是「一个人 + 一座炮」。只取消绘制：碰撞 / 交互 /
     * hitbox / 第一人称手臂（ItemInHandRenderer 独立渲染）都不受影响。
     */
    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void icbm$hideCiwsOperator(AbstractClientPlayer player, float entityYaw,
                                       float partialTicks, PoseStack poseStack,
                                       MultiBufferSource buffer,
                                       int packedLight, CallbackInfo ci) {
        if (player.getVehicle() instanceof Type1130Entity) {
            ci.cancel();
        }
    }

    @Inject(method = "render", at = @At("HEAD"))
    private void icbm$riderPoseBegin(AbstractClientPlayer player, float entityYaw,
                                     float partialTicks, PoseStack poseStack,
                                     MultiBufferSource buffer,
                                     int packedLight, CallbackInfo ci) {
        if (player.getVehicle() instanceof J20Entity jet) {
            poseStack.pushPose();
            // R = Q_full · Y(180−bodyYaw)⁻¹。
            // 原版随后会施加 Y(180−entityYaw)，无环视时两者相乘恰好等于 Q_full
            // （机体完整姿态，含俯仰/滚转），与 J20Renderer 的姿态同源。
            // J-20 常做 90° 滚转/大迎角，不补这一层的话第三人称里驾驶员始终
            // 竖直坐着，机翼滚到 90° 时人会横穿座舱。
            jet.orientationAt(partialTicks, J20_ORIENT);
            float bodyYaw = Mth.rotLerp(partialTicks, jet.yRotO, jet.getYRot());
            J20_YAW.rotationY((float) Math.toRadians(180.0F - bodyYaw));
            J20_YAW_CONJ.set(J20_YAW).conjugate();
            J20_OUT.set(J20_ORIENT).mul(J20_YAW_CONJ);
            poseStack.mulPose(J20_OUT);
            poseStack.scale(J20_PILOT_SCALE, J20_PILOT_SCALE, J20_PILOT_SCALE);
            return;
        }
        if (player.getVehicle() instanceof F14Entity f14 && !f14.isRemoved()) {
            // 与 J-20 同一条变换链：R = Q_full · Y(180−bodyYaw)⁻¹。
            // 落座位置已由 F14Entity.positionRider 用同一个四元数摆好；
            // 这里补的是玩家模型的朝向，否则压 60° 坡度时人笔直竖着，
            // 上半身横穿舱盖；筋斗时更是整个人反着挂在座舱里。
            poseStack.pushPose();
            f14.orientationAt(partialTicks, F14_ORIENT);
            float bodyYaw = Mth.rotLerp(partialTicks, f14.yRotO, f14.getYRot());
            F14_YAW.rotationY((float) Math.toRadians(180.0F - bodyYaw));
            F14_YAW_CONJ.set(F14_YAW).conjugate();
            F14_OUT.set(F14_ORIENT).mul(F14_YAW_CONJ);
            poseStack.mulPose(F14_OUT);
            poseStack.scale(F14_PILOT_SCALE, F14_PILOT_SCALE, F14_PILOT_SCALE);
            return;
        }
        if (player.getVehicle() instanceof F22Entity raptor && !raptor.isRemoved()) {
            // 与 J-20 同一条变换链（R = Q_full · Y(180−bodyYaw)⁻¹），复用同一组临时四元数：
            // 同一时刻只有一个分支执行。
            poseStack.pushPose();
            raptor.orientationAt(partialTicks, J20_ORIENT);
            float bodyYaw = Mth.rotLerp(partialTicks, raptor.yRotO, raptor.getYRot());
            J20_YAW.rotationY((float) Math.toRadians(180.0F - bodyYaw));
            J20_YAW_CONJ.set(J20_YAW).conjugate();
            J20_OUT.set(J20_ORIENT).mul(J20_YAW_CONJ);
            poseStack.mulPose(J20_OUT);
            poseStack.scale(J20_PILOT_SCALE, J20_PILOT_SCALE, J20_PILOT_SCALE);
            return;
        }
        if (player.getVehicle() instanceof TelLauncherEntity tel && !tel.isRemoved()) {
            // TEL：与 AH-64 同一套共轭 R = Y·X·Z·Y⁻¹。落座位置已由
            // TelLauncherEntity.positionRider 按同一俯仰/侧倾摆好，这里补玩家模型朝向，
            // 否则坡道上「车斜了、人还笔直竖着」。
            poseStack.pushPose();
            float bodyYaw = Mth.rotLerp(partialTicks, tel.yRotO, tel.getYRot());
            float pitch = tel.terrainPitch(partialTicks);
            float roll = tel.terrainRoll(partialTicks);
            BODY_YAW.rotationY((float) Math.toRadians(180.0F - bodyYaw));
            BODY_ROT.rotationX((float) Math.toRadians(pitch))
                    .rotateZ((float) Math.toRadians(roll));
            BODY_YAW_CONJ.set(BODY_YAW).conjugate();
            BODY_OUT.set(BODY_YAW).mul(BODY_ROT).mul(BODY_YAW_CONJ);
            poseStack.mulPose(BODY_OUT);
            return;
        }
        if (player.getVehicle() instanceof M1A2Entity tank && !tank.isRemoved()) {
            // ---- M1A2：把驾驶员模型再往下藏 {@value M1A2Entity#RIDER_RENDER_DROP} 格 ----
            //
            // 必须只动「绘制」，不能动实体：第三人称相机的锚点是玩家眼位
            // （Camera.setup 取 entity.getEyePosition），CameraMixin 对 M1A2 只改距离
            // 不改锚点。真把实体往下挪 2 格，相机跟着沉进地面，第三人称变钻地视角。
            //
            // HEAD 注入点仍在「已平移到实体脚下、但尚未施加实体朝向旋转」的坐标系里，
            // 所以这里的 translate 是纯世界 Y 位移，方向不会随车头转向漂移。
            poseStack.pushPose();
            poseStack.translate(0.0D, -M1A2Entity.RIDER_RENDER_DROP, 0.0D);
            return;
        }
        if (!(player.getVehicle() instanceof Ah64Entity heli) || heli.isRemoved()) {
            return;
        }
        poseStack.pushPose();
        float bodyYaw = Mth.rotLerp(partialTicks, heli.yRotO, heli.getYRot());
        float pitch = heli.pitch(partialTicks);
        float roll = heli.roll(partialTicks);

        // 共轭：R = Y·X·Z·Y⁻¹，原版随后的 Y 与之相乘得到与机体渲染同序的 Y·X·Z
        BODY_YAW.rotationY((float) Math.toRadians(180.0F - bodyYaw));
        BODY_ROT.rotationX((float) Math.toRadians(pitch))
                .rotateZ((float) Math.toRadians(roll));
        BODY_YAW_CONJ.set(BODY_YAW).conjugate();
        BODY_OUT.set(BODY_YAW).mul(BODY_ROT).mul(BODY_YAW_CONJ);
        poseStack.mulPose(BODY_OUT);

        poseStack.scale(AH64_PILOT_SCALE, AH64_PILOT_SCALE, AH64_PILOT_SCALE);
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void icbm$riderPoseEnd(AbstractClientPlayer player, float entityYaw,
                                   float partialTicks, PoseStack poseStack,
                                   MultiBufferSource buffer,
                                   int packedLight, CallbackInfo ci) {
        if (player.getVehicle() instanceof J20Entity
                || player.getVehicle() instanceof F14Entity
                || player.getVehicle() instanceof F22Entity
                || player.getVehicle() instanceof Ah64Entity
                || (player.getVehicle() instanceof M1A2Entity tank && !tank.isRemoved())
                || (player.getVehicle() instanceof TelLauncherEntity tel && !tel.isRemoved())) {
            poseStack.popPose();
        }
    }
}
