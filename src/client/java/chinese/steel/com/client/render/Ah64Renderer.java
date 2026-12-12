package chinese.steel.com.client.render;

import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.Ah64Entity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import org.joml.Quaternionf;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;

/**
 * AH-64 渲染器：机体 / 主旋翼 / 尾桨 / 机炮四段。第一人称不隐藏任何部件。
 *
 * <pre>
 *   机体     随实体 yaw（模型 −Z = 机头 → 旋转 180° − yaw），再叠俯仰与滚转
 *   主旋翼   绕桨毂（模型实测 0, 2.8714, −1.854）绕 Y 自转
 *   尾桨     绕 (−0.548, 2.2493, 4.5284) 绕 X 自转，转速 ×2.2
 *   机炮     绕机鼻枢轴先偏航再俯仰（与实体层级的 yaw→pitch 顺序一致）
 * </pre>
 *
 * <p>旋转一律 {@code translate(p) → rotate → translate(−p)}：网格顶点已经在模型空间
 * 摆好，只 translate(p) 再旋转等于「绕原点转完再平移 p」，部件会整体飘走。
 *
 * <p><b>第一人称相机位置</b>：座舱盖是整块不透明蒙皮，相机若放在盖内只会看到
 * 内壁。因此驾驶员落座高度取「眼睛 ≈ 盖顶」（整机放大 1.20 后：seatY 1.04 →
 * 眼睛 2.66，盖顶 2.69，桨叶下沿 ≈3.36）—— 低头能看到机鼻与短翼，
 * 抬头能看到头顶桨叶，机身 / 机炮全程渲染。
 */
public class Ah64Renderer extends EntityRenderer<Ah64Entity> {

    public Ah64Renderer(EntityRendererProvider.Context context) {
        super(context);
        // 阴影随整机缩放，否则放大的机身会「踩」在一个小圆影上
        this.shadowRadius = 4.0F * (float) Ah64Entity.MODEL_SCALE;
        this.shadowStrength = 0.6F;
    }

    @Override
    public ResourceLocation getTextureLocation(Ah64Entity entity) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.AH64);
        return mesh != null ? mesh.texture()
                : chinese.steel.com.IcbmMod.id("textures/entity/ah64.png");
    }

    /**
     * 绕部件枢轴 + 部件自转轴旋转（调用方负责 pushPose，这里只压入旋转）。
     *
     * <p>轴来自烘焙文件的 {@code axis} 字段（节点的世界矩阵列向量）。主旋翼盘面
     * 在源模型里是倾斜的（整机 5° 抬头被烘焙进顶点），绕网格 Y 旋转会让盘面进动，
     * 表现为「桨叶东倒西歪」。
     */
    private static void spin(PoseStack pose, IcbmMesh.Part part, float degrees) {
        pose.pushPose();
        pose.translate(part.px, part.py, part.pz);
        pose.mulPose(new Quaternionf().rotationAxis(
                (float) Math.toRadians(degrees), part.ax, part.ay, part.az));
        pose.translate(-part.px, -part.py, -part.pz);
    }

    @Override
    public void render(Ah64Entity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.AH64);
        if (mesh == null) {
            return;
        }
        // 残骸外观：进度化烧焦 / 烧穿 / 自发光热区 + 区域解体（详见 IcbmMesh.setWreckMode）
        IcbmMesh.setWreckMode(entity);
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));

        pose.pushPose();
        // 整机缩放：模型、枢轴、旋翼/尾桨/机炮的局部平移都在这一层之下，
        // 一处 scale 即可等比放大；实体层的座位/枪口/打桨半径同步乘同一系数。
        float s = (float) Ah64Entity.MODEL_SCALE;
        pose.scale(s, s, s);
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

        // ---- 解体碎片：旋翼盘被打飞后由这里画成飞出的刚体（rotor 从主体剔除）----
        // ⚠️ 紧跟 body：后面切贴图/切半透明都会 endBatch，旧 vc 复位后写入无效。
        chinese.steel.com.client.fx.WreckShell.draw(entity, mesh, pose, vc, packedLight, partialTicks);

        IcbmMesh.Part rotor = mesh.part("rotor");
        if (rotor != null) {
            spin(pose, rotor, entity.rotorAngle(partialTicks));
            rotor.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
            pose.popPose();
        }

        IcbmMesh.Part tail = mesh.part("tailRotor");
        if (tail != null) {
            spin(pose, tail, -entity.rotorAngle(partialTicks) * 2.2F);
            tail.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
            pose.popPose();
        }

        IcbmMesh.Part gun = mesh.part("gun");
        if (gun != null) {
            pose.pushPose();
            pose.translate(gun.px, gun.py, gun.pz);
            // 偏航绕部件自己的轴（机体被烘焙了 5° 抬头，直接用世界 Y 会歪）
            pose.mulPose(new Quaternionf().rotationAxis(
                    (float) Math.toRadians(entity.gunYaw(partialTicks)),
                    gun.ax, gun.ay, gun.az));
            pose.mulPose(Axis.XP.rotationDegrees(entity.gunPitch(partialTicks)));
            pose.translate(-gun.px, -gun.py, -gun.pz);
            gun.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
            pose.popPose();
        }

        pose.popPose();
        IcbmMesh.setWreckMode(null);
        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight);
    }
}
