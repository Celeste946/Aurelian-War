package chinese.steel.com.client.render;

import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.IcbmMissileEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * 洲际导弹渲染器：弹体 + 尾段（助推器未分离时）+ 再入辉光。
 *
 * <p><b>尾迹已改为 GPU 着色器管线</b>：{@code IcbmPlumeFx} 在世界渲染阶段
 * 绘制双层锥焰（马赫钻石 / 湍流后掠）+ 沿飞行轨迹留在空中的体积烟柱 +
 * 发射台尘云 + 再入等离子尾迹。原 {@code spawnTrail()} 的 FLAME /
 * LARGE_SMOKE / CAMPFIRE_COSY_SMOKE / END_ROD 粒子已全部移除：2D 方片粒子
 * 既不会随气流膨胀，也无法形成连续尾迹，且与自研烟羽叠加会出现两套观感。
 *
 * <p>渲染距离由 {@link #shouldRender} 控制（250 格）；烟羽有独立的
 * 760 格可见范围与三级 LOD，因此导弹飞出实体渲染范围后烟柱仍会继续消散。
 * 实体追踪范围仍保持 32 区块（512 格），烟羽采样不受影响。
 */
public class IcbmMissileRenderer extends EntityRenderer<IcbmMissileEntity> {

    /** 弹体/辉光的最远绘制距离（格）：再远只有烟羽，弹体不足 2 像素。 */
    private static final double RENDER_RANGE_SQR = 250.0D * 250.0D;
    /**
     * 再入辉光的最远绘制距离（格）。
     *
     * <p>辉光会把整份几何用自发光 RenderType <b>再画一遍</b>（法塔赫单枚约 7.9 万顶点），
     * 120 格外的屏幕上增益已低于纹理噪点，不值得付这份顶点成本。
     */
    private static final double GLOW_RANGE_SQR = 120.0D * 120.0D;

    public IcbmMissileRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 1.2F;
        this.shadowStrength = 0.4F;
    }

    /** 按型号选网格：单级法塔赫用 fattah，其余默认 icbm。 */
    private static IcbmMesh meshFor(IcbmMissileEntity entity) {
        String id = entity.model() == IcbmMissileEntity.MODEL_FATTAH
                ? IcbmMeshLibrary.FATTAH : IcbmMeshLibrary.ICBM;
        return IcbmMeshLibrary.get(id);
    }

    @Override
    public ResourceLocation getTextureLocation(IcbmMissileEntity entity) {
        IcbmMesh mesh = meshFor(entity);
        if (mesh != null) {
            return mesh.texture();
        }
        return chinese.steel.com.IcbmMod.id(entity.model() == IcbmMissileEntity.MODEL_FATTAH
                ? "textures/entity/fattah.png" : "textures/entity/icbm.png");
    }

    @Override
    public boolean shouldRender(IcbmMissileEntity entity, Frustum frustum,
                                double camX, double camY, double camZ) {
        return entity.distanceToSqr(camX, camY, camZ) <= RENDER_RANGE_SQR
                && super.shouldRender(entity, frustum, camX, camY, camZ);
    }

    @Override
    public void render(IcbmMissileEntity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        IcbmMesh mesh = meshFor(entity);
        if (mesh == null) {
            return;
        }
        float yaw = Mth.rotLerp(partialTicks, entity.yRotO, entity.getYRot());
        float pitch = Mth.lerp(partialTicks, entity.xRotO, entity.getXRot());

        pose.pushPose();
        // 姿态约定与 IcbmMissileEntity#dirFromRot 严格一致：
        //   yaw 0 = 模型 −Z 指向世界 −Z；pitch 正 = 抬头。
        // 基础模组 GuidedMissileRenderer 同款写法（rotY(yaw)·rotX(pitch)）。
        // ⚠️ 本项目存在两套弹药 yaw 约定（均有注释说明，新增弹药渲染器先看清模型
        //    朝向再选）：本类与 IcbmBoosterRenderer 用 Y(yaw)——弹体网格 nose 沿 +Z；
        //    OrdnanceRenderer（火箭/航弹）用 Y(180°−yaw)——网格 nose 沿 −Z。
        //    不要混用：用错会把弹头调转 180°。
        pose.mulPose(Axis.YP.rotationDegrees(yaw));
        pose.mulPose(Axis.XP.rotationDegrees(pitch));

        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));
        IcbmMesh.Part body = mesh.part("body");
        if (body != null) {
            body.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        }
        if (entity.hasBooster()) {
            IcbmMesh.Part booster = mesh.part("booster");
            if (booster != null) {
                booster.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
            }
        }

        // ---- 再入辉光：叠加一层自发光贴图，alpha 随加热值上升 ----
        // 距离门控：远处辉光在屏幕上只剩几个像素，却要为整份几何再写一遍顶点。
        Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        boolean glowVisible = entity.distanceToSqr(cam.x, cam.y, cam.z) <= GLOW_RANGE_SQR;
        float heat = entity.heat();
        if (heat > 0.04F && glowVisible) {
            VertexConsumer glow = buffers.getBuffer(RenderType.entityTranslucentEmissive(
                    chinese.steel.com.IcbmMod.id("textures/entity/icbm_glow.png")));
            int alpha = (int) (200.0F * Mth.clamp(heat, 0.0F, 1.0F));
            int red = 255;
            int green = (int) (90.0F + 130.0F * heat);
            int blue = (int) (30.0F + 150.0F * heat * heat);
            if (body != null) {
                body.drawTinted(pose.last().pose(), pose.last().normal(), glow, 0xF000F0,
                        red, green, blue, alpha);
            }
            if (entity.hasBooster()) {
                IcbmMesh.Part booster = mesh.part("booster");
                if (booster != null) {
                    booster.drawTinted(pose.last().pose(), pose.last().normal(), glow, 0xF000F0,
                            red, green, blue, alpha);
                }
            }
        }
        pose.popPose();

        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight);
    }
}
