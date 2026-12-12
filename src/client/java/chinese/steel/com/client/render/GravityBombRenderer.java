package chinese.steel.com.client.render;

import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.GravityBombEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;

/**
 * 航弹渲染器：按同步的弹种在 {@code gbu57_mesh}（GBU-57 钻地弹）与
 * {@code nukebomb_mesh}（Blockbench 核弹）之间切换。
 *
 * <p>朝向与载具同一约定：实体 yaw 写的是 {@code atan2(−dx, dz)}，模型 −Z 为弹头，
 * 因此用 {@code Y(180° − yaw)} 再叠加 {@code X(xRot)}。
 */
public class GravityBombRenderer extends EntityRenderer<GravityBombEntity> {

    public GravityBombRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 0.5F;
        this.shadowStrength = 0.35F;
    }

    @Override
    public ResourceLocation getTextureLocation(GravityBombEntity entity) {
        IcbmMesh mesh = IcbmMeshLibrary.get(meshId(entity));
        return mesh != null ? mesh.texture()
                : chinese.steel.com.IcbmMod.id("textures/entity/ordnance.png");
    }

    private static String meshId(GravityBombEntity entity) {
        return entity.bombType() == GravityBombEntity.TYPE_NUKE
                ? IcbmMeshLibrary.NUKEBOMB : IcbmMeshLibrary.GBU57;
    }

    @Override
    public void render(GravityBombEntity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        IcbmMesh mesh = IcbmMeshLibrary.get(meshId(entity));
        if (mesh == null) {
            return;
        }
        IcbmMesh.Part body = mesh.part("body");
        if (body == null) {
            return;
        }
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));
        pose.pushPose();
        pose.mulPose(Axis.YP.rotationDegrees(180.0F - entityYaw));
        pose.mulPose(Axis.XP.rotationDegrees(
                net.minecraft.util.Mth.lerp(partialTicks, entity.xRotO, entity.getXRot())));
        body.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        pose.popPose();
        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight);
    }
}
