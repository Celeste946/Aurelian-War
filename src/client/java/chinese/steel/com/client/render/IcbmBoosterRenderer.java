package chinese.steel.com.client.render;

import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.IcbmBoosterEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * 助推器残骸渲染器：只画 {@code booster} 部件（弹体尾段），绕自身枢轴翻滚。
 *
 * <p>枢轴由烘焙脚本写入（尾段包围盒中心）；残骸实体原点 = 枢轴，
 * 因此渲染前要平移 {@code -pivot} 把几何对到实体原点。
 */
public class IcbmBoosterRenderer extends EntityRenderer<IcbmBoosterEntity> {

    public IcbmBoosterRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 1.4F;
        this.shadowStrength = 0.4F;
    }

    @Override
    public ResourceLocation getTextureLocation(IcbmBoosterEntity entity) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.ICBM);
        return mesh != null ? mesh.texture()
                : chinese.steel.com.IcbmMod.id("textures/entity/icbm.png");
    }

    @Override
    public boolean shouldRender(IcbmBoosterEntity entity, Frustum frustum,
                                double camX, double camY, double camZ) {
        return entity.distanceToSqr(camX, camY, camZ) <= 256.0D * 256.0D
                && super.shouldRender(entity, frustum, camX, camY, camZ);
    }

    @Override
    public void render(IcbmBoosterEntity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.ICBM);
        if (mesh == null) {
            return;
        }
        IcbmMesh.Part part = mesh.part("booster");
        if (part == null) {
            return;
        }
        float yaw = Mth.rotLerp(partialTicks, entity.yRotO, entity.getYRot());
        float pitch = Mth.lerp(partialTicks, entity.xRotO, entity.getXRot());

        pose.pushPose();
        pose.translate(-part.px, -part.py, -part.pz);
        // 与导弹本体同一套自研朝向约定（yaw 0 = −Z，pitch 正 = 抬头）
        pose.mulPose(Axis.YP.rotationDegrees(yaw));
        pose.mulPose(Axis.XP.rotationDegrees(pitch));
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));
        part.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        pose.popPose();

        // 残骸拖烟：分离后 2 秒内较浓，之后变淡（推进剂残余烧完）
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && entity.life() < 60
                && entity.distanceToSqr(mc.player) < 128.0D * 128.0D) {
            Vec3 p = entity.getPosition(partialTicks);
            if ((entity.tickCount & 1) == 0) {
                entity.level().addParticle(ParticleTypes.LARGE_SMOKE,
                        p.x, p.y, p.z, 0.0D, 0.02D, 0.0D);
            }
            if (entity.life() < 20) {
                entity.level().addParticle(ParticleTypes.FLAME, p.x, p.y, p.z,
                        0.0D, 0.01D, 0.0D);
            }
        }

        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight);
    }
}
