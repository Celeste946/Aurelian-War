package chinese.steel.com.client.render;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.block.ServicePipeBlock;
import chinese.steel.com.block.ServicePipeDock;
import chinese.steel.com.block.entity.ServiceMachine;
import chinese.steel.com.block.entity.ServicePipeBlockEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.fabricmc.fabric.api.client.model.loading.v1.FabricBakedModelManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * 服务管道的油柱动画 + 两端自动接管。
 *
 * <h2>方块本体</h2>
 * {@code service_pipe.json} 只有不透明的钢壳与法兰（cutout 层，正常写深度，能把管内的东西挡住）。
 * 这里每帧补画三样半透明件，<b>从内到外</b>：
 * <ol>
 *   <li>{@code service_pipe_pulse}：单个高亮脉冲，按 (1.6 + i*2.4 + phase) 画 5 遍；</li>
 *   <li>{@code service_pipe_fuel}：连续油柱，压在脉冲上把它们“包”进油里；</li>
 *   <li>{@code service_pipe_glass}：视液玻璃，最后画，作为最外层薄膜。</li>
 * </ol>
 * 顺序不能反：三个模型都用 {@code RenderType.translucent()}（写深度），
 * 从远到近提交才不会互相深度剔除。
 *
 * <h2>自动接管</h2>
 * 从管道两端沿自身轴线打射线，命中功能方块整格 AABB / 飞机 AABB 时，
 * 在「管口 → 命中面」之间补一段同材质钢制接管 + 一片法兰，法兰中心落在命中面上
 * （一半埋进目标，与 {@code ServiceRenderer} 的接缝处理一致）。于是：
 * <ul>
 *   <li>目标紧贴方块 → 命中距离为 0，不补管，模型自带法兰就是接缝；</li>
 *   <li>目标离得远 → 接管长度精确等于间隙，端点正好落在表面上，<b>不悬空也不插进去</b>；</li>
 *   <li>打不到目标（超出 {@link ServicePipeDock#MAX_SPAN}，或轴线从旁边掠过）→ 不画，
 *       管道保持独立的一段直管。</li>
 * </ul>
 *
 * <p>接管按世界坐标轴画在<b>未旋转</b>的 pose 里（方块模型的 y 旋转只作用于模型本身），
 * 否则接管方向会和方块朝向重复叠加。
 */
public class ServicePipeRenderer implements BlockEntityRenderer<ServicePipeBlockEntity> {

    private static final ResourceLocation FUEL_MODEL = IcbmMod.id("block/service_pipe_fuel");
    private static final ResourceLocation PULSE_MODEL = IcbmMod.id("block/service_pipe_pulse");
    private static final ResourceLocation GLASS_MODEL = IcbmMod.id("block/service_pipe_glass");
    private static final ResourceLocation STEEL_TEXTURE = IcbmMod.id("textures/block/service_pipe_steel.png");

    /** 相邻脉冲间距（模型单位，16 = 1 格）。 */
    private static final float PULSE_SPACING = 2.4F;
    /** 首个脉冲的基准 Z（模型单位，与 .bbmodel 里 fuel_pulse_01 平移后的位置对应）。 */
    private static final float PULSE_START = 1.6F;
    /** 流速：模型单位/秒。一个循环走 2.4 单位 = 正好一个间距 → 无缝。 */
    private static final float PULSE_SPEED = 3.03F;
    private static final int PULSE_COUNT = 5;
    /** 模型单位 → 方块。 */
    private static final float UNIT = 1.0F / 16.0F;

    /** 接管截面半宽：对齐模型外接八边形 2.7/16，略收一点避免与法兰边缘共面闪烁。 */
    private static final float SLEEVE_HALF = 0.165F;
    /** 小于这个距离说明管口已经贴住目标，不用再补接管。 */
    private static final double MIN_LINK = 0.06D;
    /** 接管端法兰：半宽 3.45/16、半长 1.6/16/2 —— 与模型法兰同尺寸。 */
    private static final float FLANGE_HALF = 0.215F;
    private static final float FLANGE_LEN = 0.05F;

    public ServicePipeRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(ServicePipeBlockEntity be, float partialTick, PoseStack pose,
                       MultiBufferSource buffer, int packedLight, int packedOverlay) {
        if (be.getLevel() == null) {
            return;
        }

        FabricBakedModelManager models = (FabricBakedModelManager) Minecraft.getInstance().getModelManager();
        BakedModel pulse = models.getModel(PULSE_MODEL);
        BakedModel fuel = models.getModel(FUEL_MODEL);
        BakedModel glass = models.getModel(GLASS_MODEL);
        if (pulse == null || fuel == null || glass == null) {
            return;
        }

        BlockState state = be.getBlockState();
        int light = LevelRenderer.getLightColor(be.getLevel(), be.getBlockPos());

        // 目标缓存过期就先重算；放置后的第一帧也靠这一步拿到接管端点
        if (be.dockStale()) {
            be.refreshDock();
        }

        // ---- 自动接管：用世界轴坐标，不能被 blockstate 的 y 旋转叠加 ----
        VertexConsumer steel = buffer.getBuffer(RenderType.entityCutoutNoCull(STEEL_TEXTURE));
        drawDocks(pose, steel, be, state, light);

        ModelBlockRenderer modelRenderer = Minecraft.getInstance().getBlockRenderer().getModelRenderer();
        VertexConsumer translucent = buffer.getBuffer(RenderType.translucent());

        float phase = ((be.getLevel().getGameTime() + partialTick) / 20.0F * PULSE_SPEED) % PULSE_SPACING;

        pose.pushPose();
        applyFacing(pose, state.getValue(ServicePipeBlock.FACING));

        // 输送开关关闭（或网络没接机器）时，管内是空的：不画油柱、不画脉冲，只留玻璃套管
        if (isFeeding(be)) {
            for (int i = 0; i < PULSE_COUNT; i++) {
                pose.pushPose();
                pose.translate(0.0D, 0.0D, (PULSE_START + i * PULSE_SPACING + phase) * UNIT);
                modelRenderer.renderModel(pose.last(), translucent, state, pulse, 1.0F, 1.0F, 1.0F, light, packedOverlay);
                pose.popPose();
            }
            modelRenderer.renderModel(pose.last(), translucent, state, fuel, 1.0F, 1.0F, 1.0F, light, packedOverlay);
        }
        modelRenderer.renderModel(pose.last(), translucent, state, glass, 1.0F, 1.0F, 1.0F, light, packedOverlay);

        pose.popPose();
    }

    /**
     * 这条管道此刻有没有在输送。
     *
     * <p>判据来自它所在网络的那台功能方块（{@link ServiceMachine#isFeeding()}）：
     * 只有 GUI 里把「输送」打开、并且真的锁定了飞机时才为 true。
     * 每帧现查 {@code getBlockEntity}（Map 查找，可忽略），所以开关一拨动，动画立刻响应。
     */
    private static boolean isFeeding(ServicePipeBlockEntity be) {
        if (be.getLevel() == null) {
            return false;
        }
        var source = be.dockSource();
        return source != null
                && be.getLevel().getBlockEntity(source) instanceof ServiceMachine machine
                && machine.isFeeding();
    }

    /**
     * 两端各打一条射线，命中就补一段接管。
     *
     * <p>先试飞机（通常离得更远、最需要补），没命中再试功能方块 ——
     * 两个目标分处管子两端时正好各补一段。
     */
    private static void drawDocks(PoseStack pose, VertexConsumer vc, ServicePipeBlockEntity be,
                                 BlockState state, int light) {
        Direction facing = state.getValue(ServicePipeBlock.FACING);
        Vec3 axis = new Vec3(facing.getStepX(), 0.0D, facing.getStepZ());
        BlockPos pos = be.getBlockPos();
        Vec3 center = Vec3.atCenterOf(pos);
        Vec3 origin = Vec3.atLowerCornerOf(pos);
        Vec3 localCenter = new Vec3(0.5D, 0.5D, 0.5D);

        Vec3[] localMouth = {
                localCenter.add(axis.scale(0.5D)),
                localCenter.subtract(axis.scale(0.5D))
        };
        Vec3[] worldMouth = {center.add(axis.scale(0.5D)), center.subtract(axis.scale(0.5D))};

        Entity aircraft = be.dockAircraft();
        BlockPos machine = be.dockMachine();

        // ---- 飞机端：用 servicePort 锚点 + 机身半径，不用碰撞箱 ----
        int planeSide = -1;
        if (aircraft != null) {
            Vec3 dock = ServicePipeDock.aircraftDock(aircraft, center);
            double d0 = worldMouth[0].distanceTo(dock);
            double d1 = worldMouth[1].distanceTo(dock);
            planeSide = d0 <= d1 ? 0 : 1;
            double dist = Math.min(d0, d1);
            if (dist >= MIN_LINK && dist <= ServicePipeDock.MAX_SPAN) {
                link(pose, vc, localMouth[planeSide], dock.subtract(origin), light);
            } else {
                // 太近（已经贴住）或太远（超出接管长度）都不画
                planeSide = -1;
            }
        }

        // ---- 功能方块端：整格 AABB 是精确的，轴线求交就行 ----
        if (machine != null) {
            for (int side = 0; side < 2; side++) {
                if (side == planeSide) {
                    continue;
                }
                Vec3 dir = side == 0 ? axis : axis.scale(-1.0D);
                ServicePipeDock.Hit hit = ServicePipeDock.entry(new AABB(machine), worldMouth[side], dir);
                if (hit == null) {
                    continue;
                }
                link(pose, vc, localMouth[side], hit.point().subtract(origin), light);
                break;
            }
        }
    }

    /**
     * 从 {@code from} 到 {@code to} 画一段方管 + 端点法兰（都是相对方块原点的局部坐标）。
     *
     * <p>带 yaw + pitch：飞机停在机腹高度之上时，接管要斜着爬上去才接得到机身侧面；
     * 只做水平方向的话又会回到「管口停在半空」的老问题。
     */
    private static void link(PoseStack pose, VertexConsumer vc, Vec3 from, Vec3 to, int light) {
        Vec3 delta = to.subtract(from);
        double len = delta.length();
        if (len < 0.02D) {
            return;
        }
        float yaw = (float) Math.toDegrees(Math.atan2(delta.x, delta.z));
        float pitch = (float) -Math.toDegrees(Math.asin(Mth.clamp(delta.y / len, -1.0D, 1.0D)));
        Vec3 mid = from.add(to).scale(0.5D);

        pose.pushPose();
        pose.translate(mid.x, mid.y, mid.z);
        pose.mulPose(Axis.YP.rotationDegrees(yaw));
        pose.mulPose(Axis.XP.rotationDegrees(pitch));
        // +0.004 让接管与管口法兰有微小重叠，避免接缝处露出细缝
        box(pose.last().pose(), vc, SLEEVE_HALF, (float) (len * 0.5D) + 0.004F, light);
        pose.popPose();

        // 端点法兰：中心落在对接点上，一半埋进蒙皮（与 ServiceRenderer 同做法）
        pose.pushPose();
        pose.translate(to.x, to.y, to.z);
        pose.mulPose(Axis.YP.rotationDegrees(yaw));
        pose.mulPose(Axis.XP.rotationDegrees(pitch));
        box(pose.last().pose(), vc, FLANGE_HALF, FLANGE_LEN, light);
        pose.popPose();
    }

    /**
     * 复制 blockstate 里的 {@code y} 旋转（pivot = 区块中心 0.5）。
     *
     * <p>blockstate 的 y 是「俯视顺时针」，与 JOML 的右手定则差一个负号：
     * facing=west 时 y=90 → 这里转 -90°，管道 +Z 端指向 -X（西），与方块模型一致。
     */
    private static void applyFacing(PoseStack pose, Direction facing) {
        float yRot = switch (facing) {
            case WEST -> 90.0F;
            case NORTH -> 180.0F;
            case EAST -> 270.0F;
            default -> 0.0F;
        };
        if (yRot == 0.0F) {
            return;
        }
        pose.translate(0.5F, 0.5F, 0.5F);
        pose.mulPose(Axis.YP.rotationDegrees(-yRot));
        pose.translate(-0.5F, -0.5F, -0.5F);
    }

    /**
     * 以原点为中心、截面 2×halfCross、长 2×halfLen 的方管。
     * 侧面取钢贴图中间带、顶面取高光带、底面取暗带 —— 与管身八边形的受光一致。
     */
    private static void box(Matrix4f m, VertexConsumer vc, float halfCross, float halfLen, int light) {
        float x0 = -halfCross;
        float x1 = halfCross;
        float y0 = -halfCross;
        float y1 = halfCross;
        float z0 = -halfLen;
        float z1 = halfLen;

        quad(vc, m, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0, 0, 1, light, 0.0F, 0.4375F, 1.0F, 0.625F);
        quad(vc, m, x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, 0, 0, -1, light, 0.0F, 0.4375F, 1.0F, 0.625F);
        quad(vc, m, x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, 1, 0, 0, light, 0.0F, 0.4375F, 1.0F, 0.625F);
        quad(vc, m, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, -1, 0, 0, light, 0.0F, 0.4375F, 1.0F, 0.625F);
        quad(vc, m, x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, 0, 1, 0, light, 0.0F, 0.0F, 1.0F, 0.25F);
        quad(vc, m, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0, -1, 0, light, 0.0F, 0.65F, 1.0F, 0.80F);
    }

    private static void quad(VertexConsumer vc, Matrix4f m,
                             float ax, float ay, float az, float bx, float by, float bz,
                             float cx, float cy, float cz, float dx, float dy, float dz,
                             float nx, float ny, float nz, int light,
                             float u0, float v0, float u1, float v1) {
        vertex(vc, m, ax, ay, az, nx, ny, nz, light, u0, v0);
        vertex(vc, m, bx, by, bz, nx, ny, nz, light, u1, v0);
        vertex(vc, m, cx, cy, cz, nx, ny, nz, light, u1, v1);
        vertex(vc, m, dx, dy, dz, nx, ny, nz, light, u0, v1);
    }

    private static void vertex(VertexConsumer vc, Matrix4f m, float x, float y, float z,
                               float nx, float ny, float nz, int light, float u, float v) {
        vc.vertex(m, x, y, z).color(255, 255, 255, 255).uv(u, v)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(nx, ny, nz).endVertex();
    }
}
