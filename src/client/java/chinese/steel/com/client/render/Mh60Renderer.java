package chinese.steel.com.client.render;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.client.Mh60RopePhysics;
import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.Mh60Entity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

/**
 * MH-60M 渲染器：机体 / 主旋翼 / 尾桨 / 左右舱门四类部件 + 两根索降绳。
 *
 * 机体姿态与 AH-64 完全同序（{@code Y(180°−yaw) · X(pitch) · Z(roll)}），模型 1:1 不缩放。
 * 舱门开度是 0..1 的同步量，这里做 smoothstep 缓动后沿机体纵轴向后平移
 * {@link Mh60Entity#DOOR_SLIDE} 格（机头 −Z，向后 = +Z）。
 *
 * 绳索画在机体变换之外：挂点偏移走 {@code bodyOffset}（含俯仰/滚转），但绳体由
 * {@link chinese.steel.com.client.Mh60RopePhysics} 的 Verlet 链给出世界坐标，整根绳沿重力下垂、
 * 随挂点拖拽摆动，不跟随机体滚转倾斜。渲染时只把节点插值后投影成朝相机的公告板带。
 */
public class Mh60Renderer extends EntityRenderer<Mh60Entity> {

    private static final ResourceLocation ROPE_TEX =
            IcbmMod.id("textures/entity/mh60m_rope.png");
    /** 绳体半宽（格）。 */
    private static final float ROPE_HALF = 0.045F;
    /**
     * 玻璃顶点 alpha（0..255）：96 ≈ 38% 不透明度 —— 既看得出是玻璃，也能透过它看到舱内 / 舱外
     * （与 J-20 座舱盖同一取值口径）。
     */
    private static final int GLASS_ALPHA = 96;

    // 绳索渲染的每帧临时表（渲染线程单线程，字段复用避免每帧分配）
    private final double[] ropePoints = new double[Mh60RopePhysics.NODES * 3];
    private final float[] ropeSide = new float[Mh60RopePhysics.NODES * 3];
    private final float[] ropeNormal = new float[Mh60RopePhysics.NODES * 2];
    private final float[] ropeV = new float[Mh60RopePhysics.NODES];

    public Mh60Renderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 7.0F;
        this.shadowStrength = 0.6F;
    }

    @Override
    public ResourceLocation getTextureLocation(Mh60Entity entity) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.MH60);
        return mesh != null ? mesh.texture()
                : IcbmMod.id("textures/entity/mh60m.png");
    }

    /**
     * 绕部件枢轴 + 部件自转轴旋转（调用方负责 pushPose，这里只压入旋转）。
     *
     * 轴来自烘焙文件的 {@code axis} 字段：桨盘法线不是网格 Y 轴时绕 Y 转会让盘面进动。
     */
    private static void spin(PoseStack pose, IcbmMesh.Part part, float degrees) {
        pose.pushPose();
        pose.translate(part.px, part.py, part.pz);
        pose.mulPose(new Quaternionf().rotationAxis(
                (float) Math.toRadians(degrees), part.ax, part.ay, part.az));
        pose.translate(-part.px, -part.py, -part.pz);
    }

    @Override
    public void render(Mh60Entity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.MH60);
        if (mesh == null) {
            return;
        }
        this.renderRopes(entity, pose, buffers, packedLight, partialTicks);

        IcbmMesh.setWreckMode(entity);
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));

        pose.pushPose();
        pose.mulPose(Axis.YP.rotationDegrees(180.0F - entityYaw));
        pose.mulPose(Axis.XP.rotationDegrees(entity.pitch(partialTicks)));
        pose.mulPose(Axis.ZP.rotationDegrees(entity.roll(partialTicks)));

        IcbmMesh.Part body = mesh.part("body");
        if (body != null) {
            body.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        }

        // 解体碎片紧跟 body：后面切渲染类型都会 endBatch，旧 vc 复位后写入无效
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

        for (int side = 0; side < 2; side++) {
            IcbmMesh.Part door = mesh.part(side == Mh60Entity.SIDE_L ? "doorL" : "doorR");
            if (door == null) {
                continue;
            }
            float p = Mth.clamp(entity.doorProgress(side), 0.0F, 1.0F);
            float eased = p * p * (3.0F - 2.0F * p);
            pose.pushPose();
            pose.translate(0.0D, 0.0D, Mh60Entity.DOOR_SLIDE * eased);
            door.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
            pose.popPose();
        }

        // ---- 玻璃：半透明批次 ----
        // vcGlass 必须在所有不透明几何（机身 / 旋翼 / 舱门 / 绳索）之后再取，保证半透明批次最后 flush。
        // 玻璃面成对出现（外侧面 + 内侧面，法线相反），Cull 只画朝向自己那一面：
        // 从外面看是外侧面、从舱内看是内侧面，两边都有一层玻璃色，也都能透过它看到对面。
        IcbmMesh.Part glass = mesh.part("glass");
        if (glass != null) {
            VertexConsumer vcGlass =
                    buffers.getBuffer(RenderType.entityTranslucentCull(mesh.texture()));
            glass.drawTinted(pose.last().pose(), pose.last().normal(), vcGlass, packedLight,
                    255, 255, 255, GLASS_ALPHA);
        }

        pose.popPose();
        IcbmMesh.setWreckMode(null);
        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight);
    }

    /**
     * 两根索降绳：节点取自 {@link Mh60RopePhysics}（世界坐标的 Verlet 链），这里插值后画成公告板带。
     *
     * 与旧实现的差别：绳不再是「挂点 → 挂点下方一根直线」，而是 24 个节点连成的折线，节点由重力、阻尼与
     * 距离约束算出 —— 机体加速/转向时绳尾滞后、悬停时轻微摆动，收放绳时段长平滑变化。
     *
     * 每一段是**朝向相机的公告板四边形**（0.09 格宽）。横向偏移按**节点**计算（相邻两段共用同一条边），
     * 弯折处不会裂开；线段与视线几乎平行时退化成固定朝向，避免叉乘退化后宽度为 0 而「闪没」。
     */
    private void renderRopes(Mh60Entity entity, PoseStack pose, MultiBufferSource buffers,
                             int packedLight, float partialTicks) {
        if (chinese.steel.com.entity.WreckFx.isWrecked(entity)) {
            return;
        }
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(ROPE_TEX));
        Matrix4f mat = pose.last().pose();
        Matrix3f nrm = pose.last().normal();
        // 顶点是实体局部坐标，而相机在世界坐标：pose 已经平移到实体的插值位置，节点减掉它就得到局部坐标
        Vec3 cam = net.minecraft.client.Minecraft.getInstance()
                .gameRenderer.getMainCamera().getPosition();
        Vec3 base = entity.getPosition(partialTicks);
        float camX = (float) (cam.x - base.x);
        float camY = (float) (cam.y - base.y);
        float camZ = (float) (cam.z - base.z);
        for (int side = 0; side < 2; side++) {
            if (entity.ropeLength(side) <= 0.05F) {
                continue;
            }
            int n = Mh60RopePhysics.copyPoints(entity, side, partialTicks, this.ropePoints);
            if (n < 2) {
                continue;   // 模拟状态还没建出来：下一 tick 再画
            }
            for (int i = 0; i < n; i++) {
                this.ropePoints[i * 3] -= base.x;
                this.ropePoints[i * 3 + 1] -= base.y;
                this.ropePoints[i * 3 + 2] -= base.z;
            }
            for (int i = 0; i < n; i++) {
                int a = Math.max(0, i - 1);
                int b = Math.min(n - 1, i + 1);
                double tx = this.ropePoints[b * 3] - this.ropePoints[a * 3];
                double ty = this.ropePoints[b * 3 + 1] - this.ropePoints[a * 3 + 1];
                double tz = this.ropePoints[b * 3 + 2] - this.ropePoints[a * 3 + 2];
                double vx = camX - this.ropePoints[i * 3];
                double vy = camY - this.ropePoints[i * 3 + 1];
                double vz = camZ - this.ropePoints[i * 3 + 2];
                // 屏幕横向 = 切线 × 视线；长度归一后乘半宽
                double cx = ty * vz - tz * vy;
                double cy = tz * vx - tx * vz;
                double cz = tx * vy - ty * vx;
                double cl = Math.sqrt(cx * cx + cy * cy + cz * cz);
                double hl = Math.sqrt(vx * vx + vz * vz);
                if (cl < 1.0E-5D) {
                    // 视线与绳段几乎平行（正上/正下看）：退化成固定朝向（此时绳在屏上本来就是一个点）
                    if (hl < 1.0E-5D) {
                        this.ropeSide[i * 3] = ROPE_HALF;
                        this.ropeSide[i * 3 + 1] = 0.0F;
                        this.ropeSide[i * 3 + 2] = 0.0F;
                        this.ropeNormal[i * 2] = 0.0F;
                        this.ropeNormal[i * 2 + 1] = 1.0F;
                    } else {
                        this.ropeSide[i * 3] = (float) (-vz / hl * ROPE_HALF);
                        this.ropeSide[i * 3 + 1] = 0.0F;
                        this.ropeSide[i * 3 + 2] = (float) (vx / hl * ROPE_HALF);
                        this.ropeNormal[i * 2] = (float) (vx / hl);
                        this.ropeNormal[i * 2 + 1] = (float) (vz / hl);
                    }
                } else {
                    float k = (float) (ROPE_HALF / cl);
                    this.ropeSide[i * 3] = (float) (cx * k);
                    this.ropeSide[i * 3 + 1] = (float) (cy * k);
                    this.ropeSide[i * 3 + 2] = (float) (cz * k);
                    if (hl < 1.0E-5D) {
                        this.ropeNormal[i * 2] = 0.0F;
                        this.ropeNormal[i * 2 + 1] = 1.0F;
                    } else {
                        this.ropeNormal[i * 2] = (float) (vx / hl);
                        this.ropeNormal[i * 2 + 1] = (float) (vz / hl);
                    }
                }
            }
            // 贴图 v = 从挂点算起的累计长度：每格重复一次（缠纹间距 0.5 格），收放绳时纹理不会跟着跳
            this.ropeV[0] = 0.0F;
            for (int i = 1; i < n; i++) {
                double dx = this.ropePoints[i * 3] - this.ropePoints[(i - 1) * 3];
                double dy = this.ropePoints[i * 3 + 1] - this.ropePoints[(i - 1) * 3 + 1];
                double dz = this.ropePoints[i * 3 + 2] - this.ropePoints[(i - 1) * 3 + 2];
                this.ropeV[i] = this.ropeV[i - 1] + (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            }
            for (int i = 0; i < n - 1; i++) {
                int j = i + 1;
                float ax = (float) (this.ropePoints[i * 3] + this.ropeSide[i * 3]);
                float ay = (float) (this.ropePoints[i * 3 + 1] + this.ropeSide[i * 3 + 1]);
                float az = (float) (this.ropePoints[i * 3 + 2] + this.ropeSide[i * 3 + 2]);
                float bx = (float) (this.ropePoints[i * 3] - this.ropeSide[i * 3]);
                float by = (float) (this.ropePoints[i * 3 + 1] - this.ropeSide[i * 3 + 1]);
                float bz = (float) (this.ropePoints[i * 3 + 2] - this.ropeSide[i * 3 + 2]);
                float cx = (float) (this.ropePoints[j * 3] - this.ropeSide[j * 3]);
                float cy = (float) (this.ropePoints[j * 3 + 1] - this.ropeSide[j * 3 + 1]);
                float cz = (float) (this.ropePoints[j * 3 + 2] - this.ropeSide[j * 3 + 2]);
                float dx = (float) (this.ropePoints[j * 3] + this.ropeSide[j * 3]);
                float dy = (float) (this.ropePoints[j * 3 + 1] + this.ropeSide[j * 3 + 1]);
                float dz = (float) (this.ropePoints[j * 3 + 2] + this.ropeSide[j * 3 + 2]);
                quad(vc, mat, nrm, packedLight, ax, ay, az, bx, by, bz, cx, cy, cz, dx, dy, dz,
                        this.ropeNormal[i * 2], this.ropeNormal[i * 2 + 1],
                        this.ropeNormal[j * 2], this.ropeNormal[j * 2 + 1],
                        this.ropeV[i], this.ropeV[j]);
            }
        }
    }

    /**
     * 一个公告板四边形。顶点属性顺序必须是 Position → Color → UV0 → UV1(overlay) → UV2(light) → Normal
     * （1.20.1 实体格式），写错顺序会在运行期抛 {@code Not filled all elements of the vertex}。
     *
     * @param v0    上边（节点 i）的贴图 v
     * @param v1    下边（节点 i+1）的贴图 v
     * @param nax   节点 i 的朝相机法线（水平分量 x）
     * @param nbx   节点 i+1 的朝相机法线（水平分量 x）
     */
    private static void quad(VertexConsumer vc, Matrix4f mat, Matrix3f nrm, int light,
                             float ax, float ay, float az, float bx, float by, float bz,
                             float cx, float cy, float cz, float dx, float dy, float dz,
                             float nax, float naz, float nbx, float nbz,
                             float v0, float v1) {
        vc.vertex(mat, ax, ay, az).color(255, 255, 255, 255).uv(0.0F, v0)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(nrm, nax, 0.0F, naz).endVertex();
        vc.vertex(mat, bx, by, bz).color(255, 255, 255, 255).uv(1.0F, v0)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(nrm, nax, 0.0F, naz).endVertex();
        vc.vertex(mat, cx, cy, cz).color(255, 255, 255, 255).uv(1.0F, v1)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(nrm, nbx, 0.0F, nbz).endVertex();
        vc.vertex(mat, dx, dy, dz).color(255, 255, 255, 255).uv(0.0F, v1)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(nrm, nbx, 0.0F, nbz).endVertex();
    }
}
