package chinese.steel.com.client.render;

import chinese.steel.com.block.entity.ServiceMachine;
import chinese.steel.com.entity.AircraftService;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * 燃油泵 / 供电方块的“工作态”渲染。
 *
 * <p>管道不再是一串悬浮小方块，而是：
 * <ul>
 *   <li>从方块<b>正面</b>（按 {@code facing}）的接口出发，先沿法线出一段再弯；</li>
 *   <li>用<b>三次贝塞尔</b>接到载具侧面（{@code servicePort()} 再沿水平方向推出
 *       {@code serviceHullRadius()}，落在蒙皮/装甲表面）；</li>
 *   <li>每一段按切线方向旋转成<b>连续的方管</b>，段间有 0.012 重叠，端头各加一个法兰，
 *       法兰一半埋进方块/机身，保证接缝贴合；</li>
 *   <li>纹理为自定义 32×32 枪灰软管（`pipe.png`），不再使用原版材质。</li>
 * </ul>
 *
 * <p>⚠️ <b>坐标系</b>：{@code BlockEntityRenderer} 的 pose 已经平移到方块原点，
 * 所有顶点都必须是<b>相对方块</b>的坐标。目标的 {@code servicePort()} 是世界坐标，
 * 必须先减掉 {@code be.getBlockPos()} —— 漏掉这一步软管末端会落到
 * {@code (方块坐标 + 实体坐标)}，离原点越远偏得越离谱（截图里那根伸向天边的黑杆）。
 */
public class ServiceRenderer<T extends BlockEntity> implements BlockEntityRenderer<T> {

    private static final int PIPE_STEPS = 28;
    private static final float PIPE_HALF = 0.075F;
    private static final float FLANGE_CROSS = 0.135F;
    private static final float FLANGE_HALF_LEN = 0.075F;
    /**
     * 软管最长能拉多长（格）。
     *
     * <p>目标可以由管道网络送达（管口 6 格内），所以这里给得比直连半径宽；
     * 它的作用是<b>兜底</b>：任何坐标算错都不该再表现成一根伸向天边的黑线。
     */
    private static final double MAX_SPAN = 24.0D;

    public ServiceRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(T be, float partialTick, PoseStack pose, MultiBufferSource buffer,
                       int packedLight, int overlay) {
        if (!(be instanceof ServiceMachine machine)
                || !machine.isClientWorking()
                || machine.clientTargetId() <= 0
                || be.getLevel() == null) {
            return;
        }
        Entity entity = be.getLevel().getEntity(machine.clientTargetId());
        if (!(entity instanceof AircraftService service)) {
            return;
        }

        BlockState state = be.getBlockState();
        Direction facing = state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                ? state.getValue(BlockStateProperties.HORIZONTAL_FACING) : Direction.SOUTH;

        // 方块正面接口：面板在 y≈0.56、z≈0.9；从面心向外 0.45，法兰一半埋进方块
        Vec3 start = new Vec3(0.5D + facing.getStepX() * 0.45D, 0.50D,
                0.5D + facing.getStepZ() * 0.45D);

        // ⚠️ BER 的 pose 已经平移到方块原点：这里必须用「相对方块」的坐标。
        //    直接拿实体的世界坐标当局部坐标用，末端会落在 (方块坐标 + 实体坐标) ——
        //    离原点越远偏得越离谱，表现为一根从泵口伸向天边的黑色长杆。
        BlockPos origin = be.getBlockPos();
        Vec3 port = service.servicePort().subtract(origin.getX(), origin.getY(), origin.getZ());

        Vec3 toBlock = new Vec3(0.5D - port.x, 0.0D, 0.5D - port.z);
        if (toBlock.lengthSqr() < 1.0E-4D) {
            toBlock = new Vec3(facing.getStepX(), 0.0D, facing.getStepZ());
        }
        toBlock = toBlock.normalize();
        Vec3 end = port.add(toBlock.scale(service.serviceHullRadius()));

        double span = start.distanceTo(end);
        if (span < 0.35D || span > MAX_SPAN) {
            return;
        }

        // 三次贝塞尔：P1 沿机器法线出管，P2 沿“机身→机器”方向进入机身
        double out = Mth.clamp(span * 0.35D, 0.35D, 1.1D);
        Vec3 p1 = start.add(new Vec3(facing.getStepX(), 0.0D, facing.getStepZ()).scale(out))
                .add(0.0D, 0.22D, 0.0D);
        Vec3 p2 = end.add(toBlock.scale(out)).add(0.0D, 0.35D, 0.0D);

        int light = LevelRenderer.getLightColor(be.getLevel(), be.getBlockPos());
        VertexConsumer pipe = buffer.getBuffer(RenderType.entityCutoutNoCull(machine.pipeTexture()));

        // 端头法兰：贴平在方块正面 / 机身侧面，一半埋进去
        flange(pose, pipe, start,
                new Vec3(facing.getStepX(), 0.0D, facing.getStepZ()), light);
        flange(pose, pipe, end, toBlock, light);

        Vec3 prev = start;
        for (int i = 1; i <= PIPE_STEPS; i++) {
            Vec3 point = cubic(start, p1, p2, end, (double) i / PIPE_STEPS);
            segment(pose, pipe, prev, point, light);
            prev = point;
        }

        // 工作动画：顶部四叶叶轮
        VertexConsumer rotor = buffer.getBuffer(RenderType.entityCutoutNoCull(machine.rotorTexture()));
        pose.pushPose();
        pose.translate(0.5D, 1.02D, 0.5D);
        pose.mulPose(Axis.YP.rotationDegrees(
                (be.getLevel().getGameTime() + partialTick) * 14.0F));
        box(pose, rotor, Vec3.ZERO, 0.012F, light, 0.34F, 0.055F);
        box(pose, rotor, Vec3.ZERO, 0.012F, light, 0.055F, 0.34F);
        pose.popPose();
    }

    private static Vec3 cubic(Vec3 a, Vec3 b, Vec3 c, Vec3 d, double t) {
        double u = 1.0D - t;
        return new Vec3(
                u * u * u * a.x + 3.0D * u * u * t * b.x + 3.0D * u * t * t * c.x + t * t * t * d.x,
                u * u * u * a.y + 3.0D * u * u * t * b.y + 3.0D * u * t * t * c.y + t * t * t * d.y,
                u * u * u * a.z + 3.0D * u * u * t * b.z + 3.0D * u * t * t * c.z + t * t * t * d.z);
    }

    /** 一段方管：长度 = 两点距离 + 0.012 重叠，截面 2×PIPE_HALF。 */
    private static void segment(PoseStack pose, VertexConsumer vc, Vec3 a, Vec3 b, int light) {
        Vec3 delta = b.subtract(a);
        double len = delta.length();
        if (len < 1.0E-4D) {
            return;
        }
        float yaw = (float) Math.toDegrees(Math.atan2(delta.x, delta.z));
        float pitch = (float) -Math.toDegrees(Math.asin(Mth.clamp(delta.y / len, -1.0D, 1.0D)));
        Vec3 mid = a.add(b).scale(0.5D);
        pose.pushPose();
        pose.translate(mid.x, mid.y, mid.z);
        pose.mulPose(Axis.YP.rotationDegrees(yaw));
        pose.mulPose(Axis.XP.rotationDegrees(pitch));
        box(pose, vc, Vec3.ZERO, PIPE_HALF, light, PIPE_HALF, (float) (len / 2.0D + 0.012D));
        pose.popPose();
    }

    /** 法兰：短粗方环，中心落在接缝上，一半埋进方块/机身。 */
    private static void flange(PoseStack pose, VertexConsumer vc, Vec3 center, Vec3 dir, int light) {
        double len = dir.length();
        if (len < 1.0E-4D) {
            return;
        }
        float yaw = (float) Math.toDegrees(Math.atan2(dir.x, dir.z));
        float pitch = (float) -Math.toDegrees(Math.asin(Mth.clamp(dir.y / len, -1.0D, 1.0D)));
        pose.pushPose();
        pose.translate(center.x, center.y, center.z);
        pose.mulPose(Axis.YP.rotationDegrees(yaw));
        pose.mulPose(Axis.XP.rotationDegrees(pitch));
        box(pose, vc, Vec3.ZERO, FLANGE_CROSS, light, FLANGE_CROSS, FLANGE_HALF_LEN);
        pose.popPose();
    }

    private static void box(PoseStack pose, VertexConsumer vc, Vec3 center, float half, int light) {
        box(pose, vc, center, half, light, half, half);
    }

    /** 以 center 为中心、x/z 半长 hx/hz、y 半高 hy 的立方体（6 面全画）。 */
    private static void box(PoseStack pose, VertexConsumer vc, Vec3 center,
                            float hy, int light, float hx, float hz) {
        Matrix4f m = pose.last().pose();
        float x0 = (float) center.x - hx;
        float x1 = (float) center.x + hx;
        float y0 = (float) center.y - hy;
        float y1 = (float) center.y + hy;
        float z0 = (float) center.z - hz;
        float z1 = (float) center.z + hz;

        quad(vc, m, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0, 0, 1, light);
        quad(vc, m, x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, 0, 0, -1, light);
        quad(vc, m, x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, 1, 0, 0, light);
        quad(vc, m, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, -1, 0, 0, light);
        quad(vc, m, x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, 0, 1, 0, light);
        quad(vc, m, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0, -1, 0, light);
    }

    private static void quad(VertexConsumer vc, Matrix4f m,
                             float ax, float ay, float az, float bx, float by, float bz,
                             float cx, float cy, float cz, float dx, float dy, float dz,
                             float nx, float ny, float nz, int light) {
        vc.vertex(m, ax, ay, az).color(255, 255, 255, 255).uv(0.0F, 0.0F)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(nx, ny, nz).endVertex();
        vc.vertex(m, bx, by, bz).color(255, 255, 255, 255).uv(1.0F, 0.0F)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(nx, ny, nz).endVertex();
        vc.vertex(m, cx, cy, cz).color(255, 255, 255, 255).uv(1.0F, 1.0F)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(nx, ny, nz).endVertex();
        vc.vertex(m, dx, dy, dz).color(255, 255, 255, 255).uv(0.0F, 1.0F)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(nx, ny, nz).endVertex();
    }
}
