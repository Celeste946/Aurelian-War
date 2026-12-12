package chinese.steel.com.client.render;

import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.B2BomberEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;

/**
 * B-2 渲染器：飞翼机体 + 可收放起落架。
 *
 * <p>起落架部件（`octagon` 的 16 个轮组）整体沿 Y 上移 {@code 1.35 × gear}：
 * 收起过程中轮组缩进机翼内部（机体是不透明的，先画 body 后画 gear，深度测试会把
 * 缩进去的部分遮住），收到 90% 以上直接跳绘，避免贴面闪烁。
 */
public class B2Renderer extends EntityRenderer<B2BomberEntity> {

    /** 起落架完全收起时的上移量（格，略大于轮组高度 1.25）。 */
    private static final float GEAR_LIFT = 1.35F;

    public B2Renderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 7.0F;
        this.shadowStrength = 0.55F;
    }

    @Override
    public ResourceLocation getTextureLocation(B2BomberEntity entity) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.B2);
        return mesh != null ? mesh.texture()
                : chinese.steel.com.IcbmMod.id("textures/entity/b2.png");
    }

    @Override
    public void render(B2BomberEntity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.B2);
        if (mesh == null) {
            return;
        }
        // 残骸外观：进度化烧焦 / 烧穿 / 自发光热区 + 区域解体（详见 IcbmMesh.setWreckMode）
        IcbmMesh.setWreckMode(entity);
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));

        pose.pushPose();
        pose.mulPose(Axis.YP.rotationDegrees(180.0F - entityYaw));
        // 顺序必须是 Y·X·Z（先滚转、再俯仰、最后偏航）：
        // 写成 Y·Z·X 时大俯仰角下的滚转会被解释成绕机体原纵轴的扭转，
        // 画面里的坡度会「歪」，而 bodyUpVector() 用的是标准顺序，两者会不一致。
        pose.mulPose(Axis.XP.rotationDegrees(entity.pitch(partialTicks)));
        pose.mulPose(Axis.ZP.rotationDegrees(entity.roll(partialTicks)));

        IcbmMesh.Part body = mesh.part("body");
        if (body != null) {
            body.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        }

        // ---- 解体碎片：外侧翼面被撕开后由这里画成飞出的刚体 ----
        // ⚠️ 紧跟 body：后面切贴图/切半透明都会 endBatch，旧 vc 复位后写入无效。
        chinese.steel.com.client.fx.WreckShell.draw(entity, mesh, pose, vc, packedLight, partialTicks);

        IcbmMesh.Part gear = mesh.part("gear");
        float gearOut = entity.gear(partialTicks);
        if (gear != null && gearOut < 0.90F) {
            pose.pushPose();
            pose.translate(0.0F, GEAR_LIFT * gearOut, 0.0F);
            gear.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
            pose.popPose();
        }

        pose.popPose();
        IcbmMesh.setWreckMode(null);
        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight);
    }
}
