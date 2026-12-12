package chinese.steel.com.client.render;

import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.TelLauncherEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;

/**
 * 洲际导弹车渲染器。
 *
 * <p>三段式绘制：
 * <ol>
 *   <li><b>body</b>：底盘 / 驾驶室，随实体 yaw 旋转；</li>
 *   <li><b>wheel0..9</b>：车轮（由 tools/split_tel_wheels.py 从 body 切出），
 *       各自绕模型 +X 轴按「行驶距离 / 轮半径」滚动；</li>
 *   <li><b>canister</b>：发射筒，在车体坐标系内绕枢轴（筒体前端下沿）绕 X 轴
 *       旋转 {@code -90° × tubeProgress}。0 = 水平行军状态，1 = 竖直待发。</li>
 *   <li><b>地形姿态</b>：整台车按 10 轮探地得到的俯仰/侧倾旋转；翻台阶/落地
 *       另有车身缓冲偏移。车轮只做自转（部件包含半轴，不能单独平移/转向）。</li>
 * </ol>
 *
 * <p>筒体角用 {@link TelLauncherEntity#tubeProgress(float)} 在两 tick 之间插值，
 * 否则 20Hz 的同步值在 60fps 下会有明显台阶感。
 */
public class TelLauncherRenderer extends EntityRenderer<TelLauncherEntity> {

    public TelLauncherRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 3.2F;
        this.shadowStrength = 0.75F;
    }

    @Override
    public ResourceLocation getTextureLocation(TelLauncherEntity entity) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.SAPSAN);
        return mesh != null ? mesh.texture()
                : chinese.steel.com.IcbmMod.id("textures/entity/sapsan_fixed.png");
    }

    @Override
    public void render(TelLauncherEntity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.SAPSAN);
        if (mesh == null) {
            return;
        }
        // 残骸外观：烧焦 + 烧穿（详见 IcbmMesh.setWreckMode），必须在任何 draw 之前
        IcbmMesh.setWreckMode(entity);
        IcbmMesh.Part body = mesh.part("body");
        IcbmMesh.Part canister = mesh.part("canister");
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));

        pose.pushPose();
        // 模型 −Z 为车头；原版 yaw 0 = +Z，故旋转 180° − yaw
        pose.mulPose(Axis.YP.rotationDegrees(180.0F - entityYaw));

        // 悬挂视觉：翻台阶/落地的车身缓冲（整台车一起，含车轮）
        float bounce = entity.bodyBounce(partialTicks);
        if (bounce != 0.0F) {
            pose.translate(0.0F, bounce, 0.0F);
        }

        // ---- 整台车随地形俯仰、侧倾（悬挂观感）----
        // 车身、发射筒与轮组共用同一套地形姿态：sapsan 的 wheel 部件包含半轴，
        // 轮组不能再单独平移/转向，否则半轴会从车体上甩出去。
        float pitch = entity.terrainPitch(partialTicks);
        float roll = entity.terrainRoll(partialTicks);
        if (pitch != 0.0F || roll != 0.0F) {
            pose.translate(0.0F, TelLauncherEntity.TILT_PIVOT_Y, 0.0F);
            pose.mulPose(Axis.XP.rotationDegrees(pitch));
            pose.mulPose(Axis.ZP.rotationDegrees(roll));
            pose.translate(0.0F, -TelLauncherEntity.TILT_PIVOT_Y, 0.0F);
        }
        if (body != null) {
            body.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        }
        if (canister != null) {
            float tube = entity.tubeProgress(partialTicks);
            pose.pushPose();
            pose.translate(canister.px, canister.py, canister.pz);
            // 绕 X 负向抬尾：+Z 端（车尾）向上翻，直至竖直
            pose.mulPose(Axis.XP.rotationDegrees(-90.0F * tube));
            pose.translate(-canister.px, -canister.py, -canister.pz);
            canister.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
            pose.popPose();
        }

        // ---- 车轮：纯滚动 ----
        // 只绕半轴自转：wheel 部件包含半轴，平移/转向会让半轴偏移。
        // 静止时 spin == 0，仍要照常绘制（不旋转），否则停车时轮子会整组消失。
        float spin = entity.wheelSpin(partialTicks);
        for (int i = 0; ; i++) {
            IcbmMesh.Part wheel = mesh.part("wheel" + i);
            if (wheel == null) {
                break;      // wheel0..N 连续编号，缺号即结束
            }
            pose.pushPose();
            if (spin != 0.0F) {
                pose.translate(wheel.px, wheel.py, wheel.pz);
                pose.mulPose(Axis.XP.rotationDegrees(spin));
                pose.translate(-wheel.px, -wheel.py, -wheel.pz);
            }
            wheel.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
            pose.popPose();
        }
        pose.popPose();
        IcbmMesh.setWreckMode(null);
        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight);
    }
}
