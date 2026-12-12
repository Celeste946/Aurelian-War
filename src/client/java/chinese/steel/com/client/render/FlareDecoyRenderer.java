package chinese.steel.com.client.render;

import chinese.steel.com.client.fx.IcbmShaderCompat;

import chinese.steel.com.client.fx.FlareRenderTypes;
import chinese.steel.com.entity.FlareDecoyEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * 热诱弹的<b>白热核心光晕</b>（三层加色 billboard）。
 *
 * <p>三层从外到内：橙红外晕（1.35 格）→ 琥珀中晕（0.85）→ 白热核心（0.42）。
 * 加色混合叠加后中心自然过曝成白色，外缘留一圈橙色；核心色温随燃烧时间从
 * 白热过渡到橙红（照明弹镁剂烧完的过程）。
 *
 * <p>火星与体积烟团不在这里画：它们需要跨帧历史（烟团要留在世界膨胀），
 * 由 {@code FlareDecoyFx} 统一模拟。本渲染器只画「当前这一帧的灯」。
 */
public class FlareDecoyRenderer extends EntityRenderer<FlareDecoyEntity> {

    /** 燃烧核心在实体原点上的抬高（与烟团发射点一致）。 */
    private static final double CORE_LIFT = 0.16D;

    public FlareDecoyRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 0.0F;
        this.shadowStrength = 0.0F;
    }

    @Override
    public ResourceLocation getTextureLocation(FlareDecoyEntity entity) {
        return FlareRenderTypes.GLOW_TEXTURE;
    }

    @Override
    public void render(FlareDecoyEntity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffer, int packedLight) {
        if (IcbmShaderCompat.isRenderingShadowPass()) {
            return;
        }
        if (entity.isRemoved()) {
            return;
        }
        float age = entity.tickCount + partialTicks;
        float t = Mth.clamp(age / FlareDecoyEntity.LIFE, 0.0F, 1.0F);
        // 前 4 tick 点亮、后 18% 熄灭；中间轻微闪烁（燃烧不稳定）
        float ramp = Mth.clamp(age / 4.0F, 0.0F, 1.0F);
        float fade = 1.0F - smoothstep(0.82F, 1.0F, t);
        float flicker = 0.82F + 0.18F * Mth.sin(age * 2.3F + entity.getId() * 1.7F);
        float alpha = ramp * fade * flicker;
        if (alpha <= 0.002F) {
            return;
        }
        // 色温：0 tick 白热 → 70 tick 橙红
        float heat = Mth.clamp(1.0F - age / 70.0F, 0.0F, 1.0F);

        Minecraft mc = Minecraft.getInstance();
        Camera cam = mc.gameRenderer.getMainCamera();
        Vec3 leftV = new Vec3(cam.getLeftVector());
        Vec3 upV = new Vec3(cam.getUpVector());

        double cx = Mth.lerp(partialTicks, entity.xo, entity.getX());
        double cy = Mth.lerp(partialTicks, entity.yo, entity.getY()) + CORE_LIFT;
        double cz = Mth.lerp(partialTicks, entity.zo, entity.getZ());
        Vec3 camPos = cam.getPosition();

        pose.pushPose();
        pose.translate(cx - camPos.x, cy - camPos.y, cz - camPos.z);
        Matrix4f mat = pose.last().pose();
        VertexConsumer vc = buffer.getBuffer(FlareRenderTypes.GLOW);
        // 光影 HDR + Bloom 会把加色光晕放大成光斑，统一衰减（无光影为 1）
        float gs = IcbmShaderCompat.glowScale();

        // 外晕：橙红，半透明
        quad(vc, mat, leftV, upV, 0.0D, 0.0D, 0.0D, 1.35F,
                1.00F * gs, 0.42F * gs, 0.10F * gs, 0.50F * alpha);
        // 中晕：琥珀
        quad(vc, mat, leftV, upV, 0.0D, 0.0D, 0.0D, 0.85F,
                1.00F * gs, 0.68F * gs, 0.26F * gs, 0.78F * alpha);
        // 核心：白热 → 橙
        float cr = 1.00F * gs;
        float cg = Mth.lerp(heat, 0.55F, 0.97F) * gs;
        float cb = Mth.lerp(heat, 0.18F, 0.88F) * gs;
        quad(vc, mat, leftV, upV, 0.0D, 0.0D, 0.0D, 0.42F,
                cr, cg, cb, alpha);

        pose.popPose();
        super.render(entity, entityYaw, partialTicks, pose, buffer, packedLight);
    }

    /** 相机朝向的方形 billboard（POSITION_COLOR_TEX）。 */
    static void quad(VertexConsumer vc, Matrix4f mat, Vec3 left, Vec3 up,
                     double x, double y, double z, float size,
                     float r, float g, float b, float a) {
        float lx = (float) (left.x * size);
        float ly = (float) (left.y * size);
        float lz = (float) (left.z * size);
        float ux = (float) (up.x * size);
        float uy = (float) (up.y * size);
        float uz = (float) (up.z * size);
        // 面法线 = left × up：billboard 正对相机，光影重算光照时不忽明忽暗。
        float nx = ly * uz - lz * uy;
        float ny = lz * ux - lx * uz;
        float nz = lx * uy - ly * ux;
        float nl = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (nl > 1.0E-6F) {
            nx /= nl;
            ny /= nl;
            nz /= nl;
        } else {
            nx = 0.0F;
            ny = 1.0F;
            nz = 0.0F;
        }
        float px = (float) x;
        float py = (float) y;
        float pz = (float) z;

        vc.vertex(mat, px - lx - ux, py - ly - uy, pz - lz - uz)
                .color(r, g, b, a).uv(0.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(mat, px + lx - ux, py + ly - uy, pz + lz - uz)
                .color(r, g, b, a).uv(1.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(mat, px + lx + ux, py + ly + uy, pz + lz + uz)
                .color(r, g, b, a).uv(1.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(mat, px - lx + ux, py - ly + uy, pz - lz + uz)
                .color(r, g, b, a).uv(0.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = Mth.clamp((x - edge0) / (edge1 - edge0), 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }
}
