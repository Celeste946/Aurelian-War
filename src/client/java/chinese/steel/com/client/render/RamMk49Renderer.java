package chinese.steel.com.client.render;

import chinese.steel.com.block.RamMk49Block;
import chinese.steel.com.block.entity.RamMk49BlockEntity;
import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;

/**
 * RAM Mk 49 发射装置的方块实体渲染器（IcbmMesh 直绘，取代旧的 GeckoLib geo.json）。
 *
 * 网格由 {@code tools/bake_ram_mk49.py} 烘焙：Y 向上、**炮口 −Z**、1 单位 = 1 方块，
 * 三个部件 {@code Mk49_Root}（底座）/ {@code Traverse}（转台）/ {@code Elevation}（发射箱）。
 *
 * 实时瞄准：有目标时每帧用 {@code updateRenderAim} 算出的偏航/俯仰覆盖扫描动画；目标被摧毁或消失后不再覆盖，
 * {@link #sweepYaw} 的循环扫描自然接管，并把当前角度回填给方块实体（{@code syncRenderYaw}），
 * 下次捕获目标时从那里平滑过渡。
 *
 * 俯仰基准：{@code Elevation} 部件烘在静止姿态（炮口抬 18°），所以增量是 {@code renderPitch − 18°}；
 * 待机（{@code renderPitch} 收敛到 0）时发射箱回到水平，与旧 GeckoLib 模型的行为一致。
 *
 * 方块朝向：模型原点落在方块底面中心，朝向旋转必须与 {@code RamMk49BlockEntity#blockFacingYaw} 配套
 * （模型 −Z = 炮口 = 方块朝向）。
 */
public class RamMk49Renderer implements BlockEntityRenderer<RamMk49BlockEntity> {

    private static final String PART_BASE = "Mk49_Root";
    private static final String PART_TRAVERSE = "Traverse";
    private static final String PART_ELEVATION = "Elevation";

    /** {@code Elevation} 静止姿态的俯仰（度），与烘焙脚本的 ELEVATION_REST_PITCH 一致。 */
    private static final float ELEVATION_REST_PITCH = 18.0F;

    /** 无目标时的循环扫描：幅度 ±55°、周期 6 秒（原 {@code animation.ram_mk49.traverse}）。 */
    private static final float SWEEP_DEG = 55.0F;
    private static final long SWEEP_PERIOD_TICKS = 120L;

    public RamMk49Renderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(RamMk49BlockEntity be, float partialTick, PoseStack pose,
                       MultiBufferSource buffers, int packedLight, int packedOverlay) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.RAM_MK49);
        Level level = be.getLevel();
        if (mesh == null || level == null) {
            // 资源重载中间态：直接跳过，不崩客户端
            return;
        }
        IcbmMesh.Part base = mesh.part(PART_BASE);
        IcbmMesh.Part traverse = mesh.part(PART_TRAVERSE);
        IcbmMesh.Part elevation = mesh.part(PART_ELEVATION);
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));

        boolean aiming = be.updateRenderAim(partialTick);
        float yaw;
        if (aiming) {
            yaw = be.renderYawRad();
        } else {
            yaw = sweepYaw(level, partialTick);
            be.syncRenderYaw(yaw);
        }
        float pitch = be.renderPitchRad() - (float) Math.toRadians(ELEVATION_REST_PITCH);

        pose.pushPose();
        // 与旧 GeckoLib GeoBlockRenderer 一致：模型原点 = 方块底面中心
        pose.translate(0.5D, 0.0D, 0.5D);
        rotateBlock(be.getBlockState().getValue(RamMk49Block.FACING), pose);
        draw(base, pose, vc, packedLight);

        if (traverse != null || elevation != null) {
            float tx = traverse != null ? traverse.px : 0.0F;
            float ty = traverse != null ? traverse.py : 0.0F;
            float tz = traverse != null ? traverse.pz : 0.0F;
            pose.pushPose();
            pose.translate(tx, ty, tz);
            pose.mulPose(Axis.YP.rotation(yaw));
            pose.translate(-tx, -ty, -tz);
            draw(traverse, pose, vc, packedLight);
            if (elevation != null) {
                // 俯仰轴过 Elevation 枢轴；必须「平移到轴 → 旋转 → 平移回去」，
                // 只平移不还原会让发射箱绕世界原点公转
                pose.pushPose();
                pose.translate(elevation.px, elevation.py, elevation.pz);
                pose.mulPose(Axis.XP.rotation(pitch));
                pose.translate(-elevation.px, -elevation.py, -elevation.pz);
                elevation.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
                pose.popPose();
            }
            pose.popPose();
        }
        pose.popPose();
    }

    /**
     * 循环扫描偏航（弧度）。关键帧沿用原 GeckoLib 动画在游戏内的角度：
     * 0 s → +55°、2.0 s → −55°、2.8 s → −55°、4.8 s → +55°、6.0 s → +55°，线性插值。
     */
    private static float sweepYaw(Level level, float partialTick) {
        float t = ((level.getGameTime() % SWEEP_PERIOD_TICKS) + partialTick) / 20.0F;
        float deg;
        if (t < 2.0F) {
            deg = Mth.lerp(t / 2.0F, SWEEP_DEG, -SWEEP_DEG);
        } else if (t < 2.8F) {
            deg = -SWEEP_DEG;
        } else if (t < 4.8F) {
            deg = Mth.lerp((t - 2.8F) / 2.0F, -SWEEP_DEG, SWEEP_DEG);
        } else {
            deg = SWEEP_DEG;
        }
        return (float) Math.toRadians(deg);
    }

    /** 方块朝向 → 模型偏航（必须与 {@code RamMk49BlockEntity#blockFacingYaw} 一致）。 */
    private static void rotateBlock(Direction facing, PoseStack pose) {
        switch (facing) {
            case SOUTH -> pose.mulPose(Axis.YP.rotationDegrees(180.0F));
            case WEST -> pose.mulPose(Axis.YP.rotationDegrees(90.0F));
            case EAST -> pose.mulPose(Axis.YP.rotationDegrees(270.0F));
            default -> {
                // NORTH：模型默认朝向
            }
        }
    }

    private static void draw(IcbmMesh.Part part, PoseStack pose, VertexConsumer vc, int light) {
        if (part != null) {
            part.draw(pose.last().pose(), pose.last().normal(), vc, light);
        }
    }
}
