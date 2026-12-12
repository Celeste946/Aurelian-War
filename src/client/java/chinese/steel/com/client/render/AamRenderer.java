package chinese.steel.com.client.render;

import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.AircraftMissileEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;

/**
 * 空空导弹渲染器：按 {@code AircraftMissileEntity.model()} 选网格——
 * {@code MODEL_PL}（旧协议默认 / 无专属网格的中距弹）走 rocket 网格，
 * {@code MODEL_AIM9} 走 aim9 网格、{@code MODEL_AIM120} 走 aim120 网格
 * （均由 tools/bake_aircraft.py 烘焙），
 * {@code MODEL_RAM}（RAM Mk 49）走 RAM-RIM116A 转换出的 ram 网格，
 * {@code MODEL_PL10/11/12/15} 走各自的 PL 网格（tools/bake_pl_missile.py 烘焙）。
 *
 * <p>{@link #meshIdOfModel(int)} 与 {@link #drawAtStation} 同时服务三架战机的
 * 挂载渲染：混装后每个挂点各挂各的型号，两处必须用同一张型号 → 网格表。
 */
public class AamRenderer extends OrdnanceRenderer<AircraftMissileEntity> {

    public AamRenderer(EntityRendererProvider.Context context) {
        super(context, IcbmMeshLibrary.ROCKET, 0.25F);
    }

    @Override
    protected String meshIdOf(AircraftMissileEntity entity) {
        return meshIdOfModel(entity.model());
    }

    /** 外观型号 → 网格 id（挂载渲染与飞行弹体共用）。 */
    public static String meshIdOfModel(int model) {
        return switch (model) {
            case AircraftMissileEntity.MODEL_AIM9 -> IcbmMeshLibrary.AIM9;
            case AircraftMissileEntity.MODEL_AIM120 -> IcbmMeshLibrary.AIM120;
            case AircraftMissileEntity.MODEL_RAM -> IcbmMeshLibrary.RAM;
            case AircraftMissileEntity.MODEL_PL10 -> IcbmMeshLibrary.PL10;
            case AircraftMissileEntity.MODEL_PL11 -> IcbmMeshLibrary.PL11;
            case AircraftMissileEntity.MODEL_PL12 -> IcbmMeshLibrary.PL12;
            case AircraftMissileEntity.MODEL_PL15 -> IcbmMeshLibrary.PL15;
            // AH-64 制导火箭：沿用无制导火箭的弹体外观，行为由实体参数决定
            case AircraftMissileEntity.MODEL_AH64 -> IcbmMeshLibrary.ROCKET;
            default -> IcbmMeshLibrary.ROCKET;
        };
    }

    /**
     * 在机体模型空间按挂点行绘制一枚弹体
     * （{@code station = {x, y, z, refTop, budget, maxScale}}）。
     *
     * <ul>
     *   <li><b>弹顶对齐</b>：{@code drawY = y - (弹顶*s - refTop)}，弹顶恒落在
     *       {@code y + refTop}，换弹种不改变与翼面的净空；</li>
     *   <li><b>放不下就缩小</b>：{@code s = min(maxScale, budget / 弹体半宽)}。
     *       {@code budget} 管横向半宽，{@code maxScale} 管弹长与弹高（内埋舱多层
     *       排布时两者都要限）。缩放只影响外观，飞行弹体尺寸不变。</li>
     * </ul>
     *
     * <p>发射点取同一行的 {@code (x, y, z)}，因此「看得见的弹」与「打出去的弹」同源。
     */
    public static void drawAtStation(PoseStack pose, MultiBufferSource buffers, int light,
                                     String meshId, float[] station) {
        IcbmMesh mesh = IcbmMeshLibrary.get(meshId);
        if (mesh == null) {
            return;
        }
        IcbmMesh.Part body = mesh.part("body");
        if (body == null) {
            return;
        }
        float halfWidth = Math.max(Math.abs(body.minX), Math.abs(body.maxX));
        float scale = halfWidth > 1.0E-4F ? Math.min(station[5], station[4] / halfWidth) : 1.0F;
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));
        pose.pushPose();
        pose.translate(station[0], station[1] - (body.maxY * scale - station[3]), station[2]);
        if (scale != 1.0F) {
            pose.scale(scale, scale, scale);
        }
        body.draw(pose.last().pose(), pose.last().normal(), vc, light);
        pose.popPose();
    }
}
