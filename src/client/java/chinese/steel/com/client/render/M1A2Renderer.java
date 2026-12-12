package chinese.steel.com.client.render;

import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.WreckFx;
import chinese.steel.com.entity.tank.M1A2Entity;
import chinese.steel.com.entity.tank.TankPhysics;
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
 * M1A2 艾布拉姆斯渲染器（分层骨骼 + 程序化动画）。
 *
 * <h2>绘制层级</h2>
 * <pre>
 *   yaw(180° − 实体 yaw)
 *     └─ 车体姿态（服务端物理：俯仰 / 侧倾，绕物理盒中心）
 *          ├─ Hull / Track_L / Track_R / Skirt_L / Skirt_R
 *          ├─ 18 个转动件（14 负重轮 + 2 主动轮 + 2 诱导轮）：绕各自枢轴 +X 滚动
 *          └─ 炮塔（绕 Turret 枢轴 Y）
 *               ├─ Turret / Bustle / Cupola_MG / Smoke_L / Smoke_R（层级上属炮塔）
 *               ├─ Hatch_Commander / Hatch_Loader（绕后缘枢轴 +X 开合）
 *               └─ Gun（空骨骼，只提供炮耳枢轴）+ GunBarrel + Barrel_F00..F11
 *                  （绕炮耳 +X 俯仰 + 后座平移）
 * </pre>
 *
 * <p>动画曲线（后座 / 舱盖）直接取自模型自带的 Fire / Hatch_Open / Hatch_Close
 * 关键帧（glTF 单位 ×2 = 方块），不是凭感觉写的近似。
 */
public class M1A2Renderer extends EntityRenderer<M1A2Entity> {

    /** 18 个绕 +X 滚动的部件。 */
    private static final String[] ROTATING = {
            "Wheel_L1", "Wheel_L2", "Wheel_L3", "Wheel_L4", "Wheel_L5", "Wheel_L6", "Wheel_L7",
            "Wheel_R1", "Wheel_R2", "Wheel_R3", "Wheel_R4", "Wheel_R5", "Wheel_R6", "Wheel_R7",
            "Sprocket_L", "Sprocket_R", "Idler_L", "Idler_R"
    };

    /**
     * 火炮几何部件：炮口内膛塞 + 12 片管壁（圆管炮身）。
     *
     * <p>2026-12-05 重新导出的模型把方盒炮管换成了「12 片管壁拼成的圆管」，骨骼层级变成
     * {@code Turret → Gun → GunBarrel → Barrel_F00..F11}。其中 {@code Gun} 是<b>空骨骼</b>
     * （只带枢轴、零三角形），几何体全在这 13 个部件上 —— 只画 {@code Gun} 会让火炮整体消失。
     * 它们的枢轴都是 GunBarrel 的枢轴，但俯仰 / 后座必须绕 <b>Gun</b> 的枢轴（炮耳），
     * 因此统一在 {@link #render} 的火炮姿态里绘制，不单独套各自的枢轴。
     */
    private static final String[] GUN_PARTS = {
            "GunBarrel",
            "Barrel_F00", "Barrel_F01", "Barrel_F02", "Barrel_F03",
            "Barrel_F04", "Barrel_F05", "Barrel_F06", "Barrel_F07",
            "Barrel_F08", "Barrel_F09", "Barrel_F10", "Barrel_F11"
    };

    /** 车体姿态枢轴的 z（模型格）：物理盒中心。 */
    private static final float TILT_PIVOT_Z = (float) TankPhysics.CENTER_OFFSET.z;

    /** Fire：后座位移（秒 → 格，向车尾 +Z）。 */
    private static final float[][] RECOIL_Z = {
            {0.0F, 0.0F}, {0.0417F, 0.1374F}, {0.0833F, 0.2874F}, {0.1667F, 0.275F},
            {0.25F, 0.2F}, {0.3333F, 0.1126F}, {0.4167F, 0.05F}, {0.5F, 0.0688F},
            {0.625F, 0.0224F}, {0.75F, 0.0124F}, {0.9167F, 0.0024F}, {1.5F, 0.0F}
    };

    /** Fire：炮口上抬（秒 → 度）。 */
    private static final float[][] RECOIL_PITCH = {
            {0.0F, 0.0F}, {0.0417F, 0.8F}, {0.125F, 0.55F}, {0.25F, 0.25F},
            {0.375F, 0.05F}, {0.5417F, -0.05F}, {0.9167F, 0.0F}, {1.5F, 0.0F}
    };

    /** Hatch_Open：车长舱盖（秒 → 度）。 */
    private static final float[][] HATCH_COMMANDER_OPEN = {
            {0.0F, 0.0F}, {0.125F, 0.0F}, {0.4583F, 26.0F}, {0.9167F, 74.0F},
            {1.2917F, 100.0F}, {1.5F, 104.0F}
    };

    /** Hatch_Open：装填手舱盖（秒 → 度，延迟起）。 */
    private static final float[][] HATCH_LOADER_OPEN = {
            {0.0F, 0.0F}, {0.3333F, 0.0F}, {0.6667F, 18.0F}, {1.0833F, 70.0F}, {1.5F, 95.0F}
    };

    /** Hatch_Close：车长舱盖（秒 → 度）。 */
    private static final float[][] HATCH_COMMANDER_CLOSE = {
            {0.0F, 104.0F}, {0.2083F, 100.0F}, {0.5833F, 74.0F}, {1.0417F, 26.0F},
            {1.375F, 0.0F}, {1.5F, 0.0F}
    };

    /** Hatch_Close：装填手舱盖（秒 → 度）。 */
    private static final float[][] HATCH_LOADER_CLOSE = {
            {0.0F, 95.0F}, {0.4167F, 70.0F}, {0.8333F, 18.0F}, {1.1667F, 0.0F}, {1.5F, 0.0F}
    };

    public M1A2Renderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 3.0F;
        this.shadowStrength = 0.8F;
    }

    @Override
    public ResourceLocation getTextureLocation(M1A2Entity entity) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.M1A2);
        return mesh != null ? mesh.texture()
                : chinese.steel.com.IcbmMod.id("textures/entity/m1a2.png");
    }

    @Override
    public void render(M1A2Entity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.M1A2);
        if (mesh == null) {
            return;
        }
        // 残骸外观：烧焦 + 烧穿（详见 IcbmMesh.setWreckMode），必须在任何 draw 之前
        IcbmMesh.setWreckMode(entity);
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));

        // ⚠️ 车身偏航走实体自己的同步槽：原版旋转包在「载具被玩家驾驶」时可能被
        // 载具定位包顶掉，而载具定位包又可能被客户端回写覆盖（单人模式）—— 只认同步槽。
        float yaw = entity.hullYaw(partialTicks);
        float pitch = Mth.lerp(partialTicks, entity.xRotO, entity.getXRot());
        float roll = entity.roll(partialTicks);

        pose.pushPose();
        // 模型 −Z 是车头；原版 yaw 0 = +Z，故旋转 180° − yaw
        pose.mulPose(Axis.YP.rotationDegrees(180.0F - yaw));
        // 车体姿态：服务端物理给的真实俯仰 / 侧倾，绕物理盒中心
        pose.translate(0.0F, M1A2Entity.TILT_PIVOT_Y, TILT_PIVOT_Z);
        pose.mulPose(Axis.XP.rotationDegrees(pitch));
        pose.mulPose(Axis.ZP.rotationDegrees(roll));
        pose.translate(0.0F, -M1A2Entity.TILT_PIVOT_Y, -TILT_PIVOT_Z);

        // ---- 车体 ----
        draw(mesh.part("Hull"), pose, vc, packedLight);
        draw(mesh.part("Track_L"), pose, vc, packedLight);
        draw(mesh.part("Track_R"), pose, vc, packedLight);
        draw(mesh.part("Skirt_L"), pose, vc, packedLight);
        draw(mesh.part("Skirt_R"), pose, vc, packedLight);

        // ---- 轮组：左右履带差速滚动（按枢轴 x 符号分侧，不依赖 _L/_R 命名）----
        float spinPos = entity.spinPositiveX(partialTicks);
        float spinNeg = entity.spinNegativeX(partialTicks);
        for (String name : ROTATING) {
            IcbmMesh.Part part = mesh.part(name);
            if (part == null) {
                continue;
            }
            drawSpinning(part, part.px > 0.0F ? spinPos : spinNeg, pose, vc, packedLight);
        }

        // ---- 炮塔组 ----
        IcbmMesh.Part turret = mesh.part("Turret");
        float tx = turret != null ? turret.px : 0.0F;
        float tz = turret != null ? turret.pz : 0.0F;
        pose.pushPose();
        pose.translate(tx, 0.0F, tz);
        pose.mulPose(Axis.YP.rotationDegrees(entity.turretYaw(partialTicks)));
        pose.translate(-tx, 0.0F, -tz);
        draw(turret, pose, vc, packedLight);
        // 层级上属炮塔、枢轴却在车体原点的部件：必须画在炮塔姿态内
        draw(mesh.part("Bustle"), pose, vc, packedLight);
        draw(mesh.part("Cupola_MG"), pose, vc, packedLight);
        draw(mesh.part("Smoke_L"), pose, vc, packedLight);
        draw(mesh.part("Smoke_R"), pose, vc, packedLight);

        // ---- 舱盖：1.5 s 缓入缓出 ----
        float hatchTime = entity.hatchProgress(partialTicks) * 1.5F;
        boolean opening = entity.hatchOpen();
        drawHatch(mesh.part("Hatch_Commander"),
                opening ? sample(HATCH_COMMANDER_OPEN, hatchTime)
                        : sample(HATCH_COMMANDER_CLOSE, hatchTime), pose, vc, packedLight);
        drawHatch(mesh.part("Hatch_Loader"),
                opening ? sample(HATCH_LOADER_OPEN, hatchTime)
                        : sample(HATCH_LOADER_CLOSE, hatchTime), pose, vc, packedLight);

        // ---- 火炮：俯仰 + 后座 ----
        // Gun 是空骨骼（零三角形），但枢轴仍是炮耳；几何体在 GunBarrel + 12 片 Barrel_F。
        IcbmMesh.Part gun = mesh.part("Gun");
        if (gun != null) {
            float since = entity.secondsSinceShot(partialTicks);
            float recoilZ = sample(RECOIL_Z, since);
            float recoilPitch = sample(RECOIL_PITCH, since);
            pose.pushPose();
            pose.translate(0.0F, gun.py, gun.pz);
            pose.mulPose(Axis.XP.rotationDegrees(entity.gunPitch(partialTicks) + recoilPitch));
            // 后座沿炮管轴 +Z（炮尾方向）
            pose.translate(0.0F, 0.0F, recoilZ);
            pose.translate(0.0F, -gun.py, -gun.pz);
            draw(gun, pose, vc, packedLight);
            for (String name : GUN_PARTS) {
                draw(mesh.part(name), pose, vc, packedLight);
            }
            pose.popPose();
        }
        pose.popPose();

        pose.popPose();
        IcbmMesh.setWreckMode(null);
        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight);
    }

    private static void draw(IcbmMesh.Part part, PoseStack pose, VertexConsumer vc, int light) {
        if (part != null) {
            part.draw(pose.last().pose(), pose.last().normal(), vc, light);
        }
    }

    /** 绕自身枢轴的 +X 轴滚动（弧度）。 */
    private static void drawSpinning(IcbmMesh.Part part, float spinRadians, PoseStack pose,
                                     VertexConsumer vc, int light) {
        pose.pushPose();
        pose.translate(part.px, part.py, part.pz);
        pose.mulPose(Axis.XP.rotationDegrees((float) Math.toDegrees(spinRadians)));
        pose.translate(-part.px, -part.py, -part.pz);
        part.draw(pose.last().pose(), pose.last().normal(), vc, light);
        pose.popPose();
    }

    /** 舱盖绕后缘枢轴的 +X 轴开合（正值 = 打开）。 */
    private static void drawHatch(IcbmMesh.Part part, float angle, PoseStack pose,
                                  VertexConsumer vc, int light) {
        if (part == null) {
            return;
        }
        pose.pushPose();
        pose.translate(part.px, part.py, part.pz);
        pose.mulPose(Axis.XP.rotationDegrees(angle));
        pose.translate(-part.px, -part.py, -part.pz);
        part.draw(pose.last().pose(), pose.last().normal(), vc, light);
        pose.popPose();
    }

    /**
     * 分段线性采样关键帧表。
     */
    private static float sample(float[][] table, float time) {
        if (time <= table[0][0]) {
            return table[0][1];
        }
        for (int i = 1; i < table.length; i++) {
            if (time <= table[i][0]) {
                float span = table[i][0] - table[i - 1][0];
                float k = span <= 1.0E-6F ? 1.0F : (time - table[i - 1][0]) / span;
                return Mth.lerp(k, table[i - 1][1], table[i][1]);
            }
        }
        return table[table.length - 1][1];
    }
}
