package chinese.steel.com.client.render;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.AircraftAmmoBay;
import chinese.steel.com.entity.AircraftMissileEntity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.F22Stations;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.item.AmmoKind;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.joml.Quaternionf;

/**
 * F-22 渲染器（{@code tools/bake_f22.py} 烘焙的 16 部件网格）。
 *
 * <pre>
 *   机体     body（不透明 cutout）+ interior（座舱内饰，同一张贴图）
 *   舵面     stabL/R 随俯仰、rudderL/R 随滚转、flapL/R 随俯仰（绕各自烘焙枢轴）
 *   起落架   放下原样绘制；收起 = 折叠 + 内收，完全收起后<b>不绘制</b>
 *            （源模型没有轮舱内腔，画进去必然穿模）
 *   武器舱   bayMainL/R（机腹，铰链在外缘）与 baySideL/R（机身侧，铰链在下缘）
 *            按服务端同步的开合目标位做客户端动画；主舱中距弹始终绘制
 *            （舱门关闭时被门板遮住），侧舱格斗弹仅在侧舱门打开时绘制
 *   座舱盖   canopy（UV 已重映射到专用玻璃 texel）单独半透明 pass，最后画
 * </pre>
 *
 * <p>旋转一律 {@code translate(p) → rotate → translate(−p)}，轴与枢轴来自烘焙文件。
 */
public class F22Renderer extends EntityRenderer<F22Entity> {

    /** 起落架完全收起时的折叠角（度）。 */
    private static final float GEAR_FOLD_DEG = 92.0F;
    /** 前起落架收起时的上提量（格）。 */
    private static final float GEAR_F_LIFT = 0.30F;
    /** 主起落架收起时的内移 / 上提 / 前移量（格）。 */
    private static final float GEAR_SIDE_INSET = 0.55F;
    private static final float GEAR_SIDE_LIFT = 0.25F;
    private static final float GEAR_SIDE_FWD = -0.50F;
    /** 起落架收放速度（每帧逼近量）。 */
    private static final float GEAR_ANIM_STEP = 0.03F;

    /** 主舱门 / 侧舱门完全打开角（度）。 */
    private static final float BAY_MAIN_OPEN_DEG = 95.0F;
    private static final float BAY_SIDE_OPEN_DEG = 100.0F;
    /**
     * 舱门动画每帧逼近量：服务端开门 8 tick（0.4 s），
     * 60fps 下 0.4 s ≈ 24 帧 ⇒ 每帧 1/24 ≈ 0.042，取 0.045 让动画略快于逻辑门限。
     */
    private static final float BAY_ANIM_STEP = 0.045F;

    /** 全动平尾偏转：俯仰角 × 系数。 */
    private static final float STAB_PER_PITCH = 0.9F;
    private static final float STAB_LIMIT = 24.0F;
    /** 垂尾方向舵偏转：滚转角 × 系数。 */
    private static final float RUDDER_PER_ROLL = 0.9F;
    private static final float RUDDER_LIMIT = 26.0F;
    /** 襟副翼偏转：俯仰角 × 系数。 */
    private static final float FLAP_PER_PITCH = 0.6F;
    private static final float FLAP_LIMIT = 20.0F;

    public F22Renderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 6.0F;
        this.shadowStrength = 0.55F;
    }

    @Override
    public ResourceLocation getTextureLocation(F22Entity entity) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.F22);
        return mesh != null ? mesh.texture()
                : IcbmMod.id("textures/entity/f22.png");
    }

    /** 渲染线程独占的临时四元数：{@code mulPose} 内部立即拷贝，逐帧复用安全。 */
    private static final Quaternionf SCRATCH_Q = new Quaternionf();
    /** 部件自转专用临时四元数（与姿态插值缓冲分开，避免互相覆盖）。 */
    private static final Quaternionf SPIN_Q = new Quaternionf();

    /** 绕部件枢轴 + 自转轴旋转后绘制（pushPose/popPose 自包含）。 */
    private static void drawSpun(PoseStack pose, VertexConsumer vc, IcbmMesh.Part part,
                                 float degrees, int light) {
        if (part == null) {
            return;
        }
        pose.pushPose();
        pose.translate(part.px, part.py, part.pz);
        if (Math.abs(degrees) > 1.0E-4F) {
            pose.mulPose(SPIN_Q.rotationAxis(
                    (float) Math.toRadians(degrees), part.ax, part.ay, part.az));
        }
        pose.translate(-part.px, -part.py, -part.pz);
        part.draw(pose.last().pose(), pose.last().normal(), vc, light);
        pose.popPose();
    }

    @Override
    public void render(F22Entity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.F22);
        if (mesh == null) {
            return;
        }
        // 残骸外观：进度化烧焦 / 烧穿 / 自发光热区 + 区域解体（详见 IcbmMesh.setWreckMode）
        IcbmMesh.setWreckMode(entity);
        // ⚠️ 不透明 / 半透明 VertexConsumer 的获取顺序决定 flush 顺序：半透明必须最后创建。
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));

        pose.pushPose();
        Quaternionf orient = entity.orientationAt(partialTicks, SCRATCH_Q);
        pose.mulPose(orient);

        IcbmMesh.Part body = mesh.part("body");
        if (body != null) {
            body.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        }
        IcbmMesh.Part interior = mesh.part("interior");
        if (interior != null) {
            interior.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        }

        // ---- 解体碎片：被撕开的翼面用同一份几何单独绘制 ----
        // ⚠️ 必须紧跟 body/interior：后面切贴图（内埋弹）或切半透明（座舱玻璃）都会
        //    触发 endBatch，届时这个 VertexConsumer 已复位，再写就画不出来。
        chinese.steel.com.client.fx.WreckShell.draw(entity, mesh, pose, vc, packedLight, partialTicks);

        // ---- 舵面：平尾随俯仰、方向舵随滚转、襟副翼随俯仰 ----
        float pitchDeg = FlightModel.pitchDegrees(orient);
        float bankDeg = FlightModel.bankAngle(orient) * Mth.RAD_TO_DEG;
        float stab = Mth.clamp(pitchDeg * STAB_PER_PITCH, -STAB_LIMIT, STAB_LIMIT);
        drawSpun(pose, vc, mesh.part("stabL"), stab, packedLight);
        drawSpun(pose, vc, mesh.part("stabR"), stab, packedLight);
        float rudder = Mth.clamp(-bankDeg * RUDDER_PER_ROLL, -RUDDER_LIMIT, RUDDER_LIMIT);
        drawSpun(pose, vc, mesh.part("rudderL"), rudder, packedLight);
        drawSpun(pose, vc, mesh.part("rudderR"), rudder, packedLight);
        float flap = Mth.clamp(pitchDeg * FLAP_PER_PITCH, -FLAP_LIMIT, FLAP_LIMIT);
        drawSpun(pose, vc, mesh.part("flapL"), flap, packedLight);
        drawSpun(pose, vc, mesh.part("flapR"), flap, packedLight);

        // ---- 起落架动画（客户端状态机：isGearDown 为目标）----
        // 第一人称驾驶员不绘制起落架（避免支柱穿舱入镜）；完全收起后不绘制
        // （源模型没有轮舱内腔）。
        if (!isFirstPersonPilot(entity)) {
            float gear = gearAnim(entity);
            if (gear < 0.999F) {
                IcbmMesh.Part gearF = mesh.part("gearF");
                if (gearF != null) {
                    pose.pushPose();
                    pose.translate(0.0F, GEAR_F_LIFT * gear, 0.0F);
                    // 支柱在枢轴下方：绕 +X 负向旋转 ⇒ 轮组向后上方收起
                    drawSpun(pose, vc, gearF, -GEAR_FOLD_DEG * gear, packedLight);
                    pose.popPose();
                }
                IcbmMesh.Part gearL = mesh.part("gearL");
                if (gearL != null) {
                    pose.pushPose();
                    pose.translate(GEAR_SIDE_INSET * gear, GEAR_SIDE_LIFT * gear, GEAR_SIDE_FWD * gear);
                    // −X 侧主起：绕 +Z 正向旋转 ⇒ 轮组向机身中线内收
                    drawSpun(pose, vc, gearL, GEAR_FOLD_DEG * gear, packedLight);
                    pose.popPose();
                }
                IcbmMesh.Part gearR = mesh.part("gearR");
                if (gearR != null) {
                    pose.pushPose();
                    pose.translate(-GEAR_SIDE_INSET * gear, GEAR_SIDE_LIFT * gear, GEAR_SIDE_FWD * gear);
                    drawSpun(pose, vc, gearR, -GEAR_FOLD_DEG * gear, packedLight);
                    pose.popPose();
                }
            }
        }

        // ---- 武器舱门：客户端按服务端目标位做开合动画 ----
        // 主舱门铰链在外缘：+X 半侧绕 +Z 正转 = 内缘下摆；−X 半侧取反。
        // 侧舱门铰链在下缘：+X 侧绕 +Z 负转 = 上缘外摆；−X 侧取反。
        float mainBay = bayAnim(entity, true);
        float sideBay = bayAnim(entity, false);
        drawSpun(pose, vc, mesh.part("bayMainR"), BAY_MAIN_OPEN_DEG * mainBay, packedLight);
        drawSpun(pose, vc, mesh.part("bayMainL"), -BAY_MAIN_OPEN_DEG * mainBay, packedLight);
        drawSpun(pose, vc, mesh.part("baySideR"), -BAY_SIDE_OPEN_DEG * sideBay, packedLight);
        drawSpun(pose, vc, mesh.part("baySideL"), BAY_SIDE_OPEN_DEG * sideBay, packedLight);

        // ---- 内埋导弹：必须在所有使用机体贴图的几何之后（切贴图会 endBatch）----
        drawBayOrdnance(entity, pose, buffers, packedLight);

        // ---- 座舱盖玻璃：半透明 pass，最后绘制 ----
        VertexConsumer vcGlass = buffers.getBuffer(RenderType.entityTranslucentCull(mesh.texture()));
        IcbmMesh.Part canopy = mesh.part("canopy");
        if (canopy != null) {
            // 玻璃 texel RGBA(72,92,108,255)：tint 只调制透明度，颜色交给贴图
            canopy.drawTinted(pose.last().pose(), pose.last().normal(), vcGlass, packedLight,
                    255, 255, 255, 110);
        }

        // ---- 光影阴影代理：只在 Iris shadow pass 执行（主渲染路径直接返回）----
        // ⚠️ 必须在 popPose 之前调用：代理需要与机体同一份模型空间 pose。
        chinese.steel.com.client.fx.J20FlameFx.emitShadowProxy(entity, pose, buffers);

        pose.popPose();
        IcbmMesh.setWreckMode(null);
        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight);
    }

    /** 客户端起落架动画：进度存在实体实例上，随实体回收自动释放。 */
    private static float gearAnim(F22Entity entity) {
        float target = entity.isGearDown() ? 0.0F : 1.0F;
        float v = entity.gearAnimClient();
        if (v < 0.0F) {
            v = target;   // 首次渲染：从当前目标态开始，无跳变
        }
        v = Mth.approach(v, target, GEAR_ANIM_STEP);
        entity.gearAnimClient(v);
        return v;
    }

    /** 客户端武器舱门动画（0 = 关闭，1 = 完全打开）。 */
    private static float bayAnim(F22Entity entity, boolean main) {
        float target = main
                ? (entity.isMainBayOpen() ? 1.0F : 0.0F)
                : (entity.isSideBayOpen() ? 1.0F : 0.0F);
        float v = main ? entity.mainBayAnimClient() : entity.sideBayAnimClient();
        if (v < 0.0F) {
            v = target;
        }
        v = Mth.approach(v, target, BAY_ANIM_STEP);
        if (main) {
            entity.mainBayAnimClient(v);
        } else {
            entity.sideBayAnimClient(v);
        }
        return v;
    }

    /**
     * 内埋导弹渲染：逐槽按该槽实际装填的弹种选网格、按该槽的挂点绘制。
     *
     * <ul>
     *   <li><b>主舱中距弹通道（槽 2..7）</b>：始终绘制 —— 舱门关闭时被门板自然遮住；</li>
     *   <li><b>侧舱格斗弹通道（槽 0..1）</b>：仅在侧舱门打开时绘制（门后没有开口，
     *       关闭时画在门板外侧会读成外挂）。</li>
     * </ul>
     *
     * <p>弹种来自同步槽 {@code DATA_SLOT_KINDS}，挂点来自
     * {@link F22Stations#SLOT_STATIONS} 的同一行 —— 发射走的是同一张表。
     */
    private static void drawBayOrdnance(F22Entity entity, PoseStack pose,
                                        MultiBufferSource buffers, int light) {
        boolean sideOpen = entity.isSideBayOpen();
        for (int i = 0; i < F22Stations.SLOT_STATIONS.length; i++) {
            // 侧舱 4 格门后没有开口，关着画会读成外挂
            if (i < F22Stations.SIDE_SLOTS && !sideOpen) {
                continue;
            }
            AmmoKind kind = AircraftAmmoBay.unpackKind(
                    entity.slotKinds(i / AircraftAmmoBay.SLOTS_PER_WORD),
                    i % AircraftAmmoBay.SLOTS_PER_WORD);
            if (kind == null) {
                continue;
            }
            AamRenderer.drawAtStation(pose, buffers, light,
                    AamRenderer.meshIdOfModel(AircraftMissileEntity.modelOf(kind)),
                    F22Stations.SLOT_STATIONS[i]);
        }
    }

    /** 当前视角是否为该机驾驶员的第一人称（此时隐藏起落架，避免穿舱入镜）。 */
    private static boolean isFirstPersonPilot(F22Entity entity) {
        Minecraft mc = Minecraft.getInstance();
        return mc.options.getCameraType().isFirstPerson()
                && mc.player != null
                && mc.player == entity.getControllingPassenger();
    }
}
