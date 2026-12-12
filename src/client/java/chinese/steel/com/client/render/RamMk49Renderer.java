package chinese.steel.com.client.render;

import chinese.steel.com.block.entity.RamMk49BlockEntity;
import chinese.steel.com.client.model.RamMk49Model;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.Direction;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.renderer.GeoBlockRenderer;

/**
 * RAM Mk 49 的 GeckoLib 方块实体渲染器。
 *
 * <p><b>实时瞄准</b>：有目标时每帧按目标位置计算平滑后的偏航/俯仰，写到
 * {@code Traverse} / {@code Elevation} 骨骼上（骨骼矩阵在 {@code handleAnimations}
 * 之后才应用，所以这里写入不会被动画覆盖）；<b>目标被摧毁或消失后不再覆盖</b>，
 * 常驻的 {@code traverse} 循环扫描动画自然恢复。
 *
 * <p>{@link #rotateBlock} 把方块的 {@code FACING} 应用到模型上：
 * GeckoLib 的方块渲染默认不读朝向，重写后放置时的朝向才会生效。
 * 方块实体计算骨骼角度时已扣除了同一套朝向旋转。
 */
public class RamMk49Renderer extends GeoBlockRenderer<RamMk49BlockEntity> {

    private static final String BONE_TRAVERSE = "Traverse";
    private static final String BONE_ELEVATION = "Elevation";

    public RamMk49Renderer(BlockEntityRendererProvider.Context context) {
        super(new RamMk49Model());
    }

    @Override
    public void renderRecursively(PoseStack poseStack, RamMk49BlockEntity animatable, GeoBone bone,
                                  RenderType renderType, MultiBufferSource bufferSource,
                                  VertexConsumer buffer, boolean isReRender, float partialTick,
                                  int packedLight, int packedOverlay,
                                  float red, float green, float blue, float alpha) {
        // Traverse 是 base 的第一个子骨骼，每帧只在这里更新一次瞄准；
        // Elevation 在其子树中随后渲染，直接读取更新后的俯仰角。
        switch (bone.getName()) {
            case BONE_TRAVERSE -> {
                if (animatable.updateRenderAim(partialTick)) {
                    // 有目标：覆盖动画骨骼，炮口实时指向目标
                    bone.setRotY(animatable.renderYawRad());
                } else {
                    // 目标被摧毁/消失：不覆盖，让 traverse 循环扫描继续；
                    // 同时记录动画当前角度，下次捕获目标时从这里平滑接管。
                    animatable.syncRenderYaw(bone.getRotY());
                }
            }
            case BONE_ELEVATION -> bone.setRotX(animatable.renderPitchRad());
            default -> {
            }
        }
        super.renderRecursively(poseStack, animatable, bone, renderType, bufferSource, buffer,
                isReRender, partialTick, packedLight, packedOverlay, red, green, blue, alpha);
    }

    @Override
    protected void rotateBlock(Direction facing, PoseStack poseStack) {
        switch (facing) {
            case SOUTH -> poseStack.mulPose(Axis.YP.rotationDegrees(180.0F));
            case WEST -> poseStack.mulPose(Axis.YP.rotationDegrees(90.0F));
            case EAST -> poseStack.mulPose(Axis.YP.rotationDegrees(270.0F));
            default -> {
                // NORTH：模型默认朝向
            }
        }
    }
}
