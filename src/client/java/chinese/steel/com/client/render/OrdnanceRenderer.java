package chinese.steel.com.client.render;

import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;

/**
 * 通用弹药渲染器（火箭弹 / 航弹）：读 {@code entity/rocket_mesh.json} 或
 * {@code bomb_mesh.json}，按实体 yaw/pitch 对准速度方向。
 *
 * <p>弹药实体把 yaw 写为 {@code atan2(−dx, dz)}、pitch 写为 {@code atan2(dy, 水平)}，
 * 与载具同一约定（模型 −Z = 前方），因此这里用与载具相同的 {@code 180° − yaw}，
 * 而不是导弹那套 {@code rotY(yaw)·rotX(pitch)}（那套是「yaw 0 = 模型 −Z」）。
 */
public class OrdnanceRenderer<T extends Entity> extends EntityRenderer<T> {

    private final String meshId;
    private final float shadow;

    public OrdnanceRenderer(EntityRendererProvider.Context context, String meshId, float shadow) {
        super(context);
        this.meshId = meshId;
        this.shadow = shadow;
        this.shadowRadius = shadow;
        this.shadowStrength = 0.35F;
    }

    /**
     * 弹体网格选择钩子：默认恒用构造传入的网格；子类覆写可按实体状态选弹种
     * （如 {@code AamRenderer} 按 {@code AircraftMissileEntity.model()} 在
     * rocket / aim9 之间切换）。
     */
    protected String meshIdOf(T entity) {
        return this.meshId;
    }

    @Override
    public ResourceLocation getTextureLocation(T entity) {
        IcbmMesh mesh = IcbmMeshLibrary.get(this.meshIdOf(entity));
        return mesh != null ? mesh.texture()
                : chinese.steel.com.IcbmMod.id("textures/entity/ordnance.png");
    }

    @Override
    public void render(T entity, float entityYaw, float partialTicks, PoseStack pose,
                       MultiBufferSource buffers, int packedLight) {
        IcbmMesh mesh = IcbmMeshLibrary.get(this.meshIdOf(entity));
        if (mesh == null) {
            return;
        }
        IcbmMesh.Part body = mesh.part("body");
        if (body == null) {
            return;
        }
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));
        pose.pushPose();
        // ⚠️ 本类用 Y(180°−yaw)——火箭/航弹网格 nose 沿 −Z，与「原版 yaw 0=+Z」
        // 的载具约定相反。IcbmMissileRenderer / IcbmBoosterRenderer 用 Y(yaw)
        // （网格 nose 沿 +Z），是另一套约定：新增弹药渲染器先看清模型朝向再选，
        // 用错会把弹头调转 180°。
        pose.mulPose(Axis.YP.rotationDegrees(180.0F - entityYaw));
        // 俯仰用 tick 前值插值（与 GravityBombRenderer 一致）：高速弹药 20Hz 的
        // 姿态更新在 60fps 下会阶梯微抖
        pose.mulPose(Axis.XP.rotationDegrees(
                Mth.lerp(partialTicks, entity.xRotO, entity.getXRot())));
        body.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        pose.popPose();
        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight);
    }
}
