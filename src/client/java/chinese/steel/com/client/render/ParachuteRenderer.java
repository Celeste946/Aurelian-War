package chinese.steel.com.client.render;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.ParachuteEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;

/**
 * 降落伞渲染器：绘制 {@code entity/parachute_mesh.json}（由 GeckoLib 资产烘焙）。
 *
 * <h2>为什么渲染位置取「伞降者的插值坐标」而不是实体自己的坐标</h2>
 * 实体的位置由服务端每 tick 用服务端的玩家副本重写，再经位置包发回客户端：
 * 服务端副本本身慢 1~2 tick，客户端实体又走 3 tick 的 {@code lerpTo} 插值。
 * 两段延迟叠加后，玩家（本地预测、无延迟）与伞（服务端回环）每 tick 都在
 * 互相追赶 —— 游戏内表现为「伞在空中频繁抖动」。
 *
 * <p>这里把伞钉在伞降者<b>客户端已插值</b>的位置上：本地玩家零延迟，
 * 远程玩家也只有一层网络插值，伞与人的相对位置逐帧严格一致。
 * 实体自身的坐标只用于生成/追踪，不参与绘制。
 */
public class ParachuteRenderer extends EntityRenderer<ParachuteEntity> {

    /** 伞衣摆动幅度（度）。 */
    private static final float SWAY_DEG = 2.0F;
    /**
     * 伞整体相对玩家中心前移的距离（格）。
     *
     * <p>玩家上举的双手落在身前约 0.5 格；当前取 0.35，挂具略靠后收进
     * 双手之间，避免伞尖过于前探。负数即整体后移。
     */
    private static final double FORWARD_OFFSET = 0.35D;

    public ParachuteRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 0.0F;
        this.shadowStrength = 0.0F;
    }

    @Override
    public ResourceLocation getTextureLocation(ParachuteEntity entity) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.PARACHUTE);
        return mesh != null ? mesh.texture()
                : IcbmMod.id("textures/entity/parachute.png");
    }

    @Override
    public void render(ParachuteEntity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.PARACHUTE);
        if (mesh == null) {
            return;
        }
        IcbmMesh.Part body = mesh.part("parachute");
        if (body == null) {
            return;
        }
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));
        LivingEntity owner = entity.ownerEntity();
        float yaw = Mth.lerp(partialTicks, entity.yRotO, entity.getYRot());
        pose.pushPose();
        if (owner != null) {
            // 实体渲染坐标 = lerp(实体自身 prev/cur)；把差值补到伞降者的插值坐标上
            double selfX = Mth.lerp(partialTicks, entity.xOld, entity.getX());
            double selfY = Mth.lerp(partialTicks, entity.yOld, entity.getY());
            double selfZ = Mth.lerp(partialTicks, entity.zOld, entity.getZ());
            double ownerX = Mth.lerp(partialTicks, owner.xOld, owner.getX());
            double ownerY = Mth.lerp(partialTicks, owner.yOld, owner.getY());
            double ownerZ = Mth.lerp(partialTicks, owner.zOld, owner.getZ());
            yaw = Mth.lerp(partialTicks, owner.yRotO, owner.getYRot());
            // 玩家朝向（MC 约定：yaw 0 = +Z，前方 = (-sin, 0, cos)）
            double yawRad = Math.toRadians(yaw);
            pose.translate(ownerX - selfX - Math.sin(yawRad) * FORWARD_OFFSET,
                    ownerY - selfY + ParachuteEntity.HANG_OFFSET_Y,
                    ownerZ - selfZ + Math.cos(yawRad) * FORWARD_OFFSET);
        }
        pose.mulPose(Axis.YP.rotationDegrees(180.0F - yaw));
        float t = entity.tickCount + partialTicks;
        pose.mulPose(Axis.ZP.rotationDegrees((float) Math.sin(t * 0.09F) * SWAY_DEG));
        pose.mulPose(Axis.XP.rotationDegrees((float) Math.cos(t * 0.07F) * SWAY_DEG * 0.6F));
        body.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        pose.popPose();
        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight);
    }
}
