package chinese.steel.com.client.render;

import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.Type1130Entity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/**
 * Type 1130 近防炮渲染器（分层动画）。
 *
 * <p>层级（全部在「车体 yaw」这一层之内）：
 * <pre>
 *   yaw(180° − 实体 yaw)
 *     ├─ stand      底座（不动）
 *     ├─ turret     炮塔（随 yaw）
 *     ├─ antenna    天线（随 yaw）
 *     ├─ radar      绕自身 Y 轴连续扫掠
 *     └─ gun                             ← 绕炮耳 X 轴俯仰
 *          └─ barrels                    ← 再绕炮管轴 Z 自转（加特林）
 * </pre>
 *
 * <p>俯仰角取实体 {@code xRot}（本实体约定<b>正值=炮口抬起</b>，与生物视线的
 * 「正值=俯视」相反，只在本包内部使用）。开火时叠加一个小幅后坐位移。
 */
public class Type1130Renderer extends EntityRenderer<Type1130Entity> {

    public Type1130Renderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 1.2F;
        this.shadowStrength = 0.7F;
    }

    @Override
    public ResourceLocation getTextureLocation(Type1130Entity entity) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.TYPE1130);
        return mesh != null ? mesh.texture()
                : chinese.steel.com.IcbmMod.id("textures/entity/type1130.png");
    }

    @Override
    public void render(Type1130Entity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.TYPE1130);
        if (mesh == null) {
            return;
        }
        // 残骸外观：烧焦 + 烧穿（详见 IcbmMesh.setWreckMode），必须在任何 draw 之前
        IcbmMesh.setWreckMode(entity);
        IcbmMesh.Part stand = mesh.part("stand");
        IcbmMesh.Part turret = mesh.part("turret");
        IcbmMesh.Part antenna = mesh.part("antenna");
        IcbmMesh.Part radar = mesh.part("radar");
        IcbmMesh.Part gun = mesh.part("gun");
        IcbmMesh.Part barrels = mesh.part("barrels");

        float yaw = Mth.rotLerp(partialTicks, entity.yRotO, entity.getYRot());
        float pitch = Mth.lerp(partialTicks, entity.xRotO, entity.getXRot());
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));

        // 旋转轴一律从**网格几何**取（IcbmMesh.Part.centerX/Y/Z），不依赖烘焙文件里的 pivot：
        // 只要几何没变，旋转就一定是「原地转」，不会出现部件绕错点公转。
        float turretX = turret != null ? turret.centerX : 0.0F;
        float turretZ = turret != null ? turret.centerZ : 0.0F;

        pose.pushPose();
        // 模型 −Z 是炮口方向，原版 yaw 0 = +Z，故旋转 180° − yaw
        pose.translate(turretX, 0.0F, turretZ);
        pose.mulPose(Axis.YP.rotationDegrees(180.0F - yaw));
        pose.translate(-turretX, 0.0F, -turretZ);

        draw(stand, pose, vc, packedLight);
        draw(turret, pose, vc, packedLight);
        draw(antenna, pose, vc, packedLight);

        // ---- 雷达：绕自身竖轴连续扫掠 ----
        if (radar != null) {
            // 绕雷达自身的竖轴（几何中心）原地扫掠
            float rx = radar.centerX;
            float rz = radar.centerZ;
            pose.pushPose();
            pose.translate(rx, 0.0F, rz);
            pose.mulPose(Axis.YP.rotationDegrees(entity.radarAngle(partialTicks)));
            pose.translate(-rx, 0.0F, -rz);
            radar.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
            pose.popPose();
        }

        // ---- 炮组：俯仰 + 后坐；炮管束再加自转 ----
        if (gun != null || barrels != null) {
            // 炮耳 = 炮管束轴线的中心 + 炮束尾端（几何反推，见 IcbmMesh.Part）
            IcbmMesh.Part pivotPart = barrels != null ? barrels : gun;
            float gx = pivotPart.centerX;
            float gy = pivotPart.centerY;
            float gz = pivotPart.maxZ;
            pose.pushPose();
            // 俯仰轴 = 过炮耳 (y=gy, z=gz) 的 X 轴。
            // 必须「平移到轴 → 旋转 → 平移回去」：几何本身已经在正确位置，
            // 只 translate 不 translate 回来会把整个炮组平移 (gy,gz)，再绕
            // 世界原点旋转 —— 游戏内表现就是炮管飘在炮塔上方/前方。
            pose.translate(0.0F, gy, gz);
            pose.mulPose(Axis.XP.rotationDegrees(pitch));
            if (entity.firing()) {
                // 后坐：沿炮管轴 +Z（炮尾方向）小幅抖动
                pose.translate(0.0F, 0.0F,
                        0.03F + 0.018F * Mth.sin(entity.tickCount * 2.3F));
            }
            pose.translate(0.0F, -gy, -gz);
            if (gun != null) {
                gun.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
            }
            if (barrels != null) {
                // 自转轴 = 过炮束中心 (gx, gy) 的 Z 轴；同样要平移到轴再转回来
                pose.pushPose();
                pose.translate(gx, gy, 0.0F);
                pose.mulPose(Axis.ZP.rotationDegrees(entity.spinAngle(partialTicks)));
                pose.translate(-gx, -gy, 0.0F);
                barrels.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
                pose.popPose();
            }
            pose.popPose();
        }

        pose.popPose();
        IcbmMesh.setWreckMode(null);
        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight);
    }

    private static void draw(IcbmMesh.Part part, PoseStack pose, VertexConsumer vc, int light) {
        if (part != null) {
            part.draw(pose.last().pose(), pose.last().normal(), vc, light);
        }
    }
}
