package chinese.steel.com.client.fx;

import chinese.steel.com.client.ClientEntityIndex;
import chinese.steel.com.entity.WreckFx;
import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;

/**
 * <b>载具残骸燃烧烟柱（着色器版，2026-12-11 重写）</b> —— 替换原版 SMOKE / LARGE_SMOKE。
 *
 * <h2>与火焰的分工</h2>
 * {@link WreckFireFx} 画贴着机身的火；本类画火焰上方翻腾上升的烟。两者共用同一套
 * 「渲染阶段分流」（无光影 AFTER_TRANSLUCENT / 光影 END 直绘），但混合方式不同：
 * 火用加法（发光），烟用 alpha（遮挡）。
 *
 * <h2>相位联动</h2>
 * 烟团强度与尺寸跟着 {@link WreckShell#progress} 走：
 * <ul>
 *   <li>0~2 s：烟团从无到有（与火势蔓延同步）；</li>
 *   <li>2 s~70%：稳定烟柱；</li>
 *   <li>70%~100%：火焰收小，<b>烟反而变浓</b>（余烬阶段的主视觉），末段淡出 ——
 *       这一段把「烧完了」和「还在烧」区分开；</li>
 * </ul>
 *
 * <h2>烟柱的运动</h2>
 * 每个烟团一条独立的循环时间轴：从机体各处升起 → 上升中扩散 → 淡出，相位错开，
 * 整体形成持续的烟柱；上升过程叠加固定风向的横向漂移，避免烟柱笔直得像根杆子。
 *
 * <h2>LOD</h2>
 * 与火焰同三档：&lt;64 格 12 团、64~160 格 7 团、160~320 格 4 团；&gt;320 跳过。
 */
public final class WreckSmokeFx {

    /** 最大绘制距离（格）。 */
    private static final double MAX_DIST = 320.0D;
    /** 全质量绘制的残骸数量上限（与火焰同一口径）。 */
    private static final int MAX_FULL = 4;

    /** 满质量烟团数量（要连成整条柱，太少会散成几团浮灰）。 */
    private static final int PUFFS = 12;

    private static final List<Entity> WRECKS = new ArrayList<>();

    /** 光影直绘路径的提交缓冲（渲染线程独占）。 */
    private static final MultiBufferSource.BufferSource POST_BUFFERS =
            MultiBufferSource.immediate(new BufferBuilder(8192));

    private static boolean initialized;

    public static void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        // 必须先于火焰注册：同阶段按注册顺序 flush，烟先画、火后画叠在上面，
        // 火焰才能「穿透烟雾发光」（反过来烟会把火压暗成一片灰）。
        WorldRenderEvents.AFTER_TRANSLUCENT.register(ctx -> render(ctx, false));
        WorldRenderEvents.END.register(ctx -> render(ctx, true));
        chinese.steel.com.IcbmMod.LOGGER.info("[WreckSmoke] shader smoke ready");
    }

    private WreckSmokeFx() {
    }

    private static void render(WorldRenderContext ctx, boolean post) {
        if (IcbmShaderCompat.useCompatPath() != post) {
            return;
        }
        if (IcbmShaderCompat.isRenderingShadowPass()) {
            return;
        }
        ShaderInstance shader = WreckSmokeShaders.smokeShader();
        if (shader == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        PoseStack pose = ctx.matrixStack();
        Camera camera = ctx.camera();
        if (level == null || pose == null || camera == null) {
            return;
        }
        Vec3 cam = camera.getPosition();
        float partial = ctx.tickDelta();

        WRECKS.clear();
        for (Entity e : ClientEntityIndex.all()) {
            if (e.isRemoved() || !WreckFx.isWrecked(e)) {
                continue;
            }
            if (e.distanceToSqr(cam.x, cam.y, cam.z) > MAX_DIST * MAX_DIST) {
                continue;
            }
            WRECKS.add(e);
        }
        if (WRECKS.isEmpty()) {
            return;
        }

        Uniform time = shader.getUniform("Time");
        if (time != null) {
            time.set((level.getGameTime() + partial) / 20.0F);
        }

        MultiBufferSource buffers = post ? POST_BUFFERS : ctx.consumers();
        if (buffers == null) {
            return;
        }
        pose.pushPose();
        pose.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f mat = pose.last().pose();
        VertexConsumer vc = buffers.getBuffer(WreckSmokeRenderTypes.SMOKE);

        Vec3 left = new Vec3(camera.getLeftVector());
        Vec3 up = new Vec3(camera.getUpVector());

        float timeSec = (level.getGameTime() + partial) / 20.0F;
        for (int i = 0; i < WRECKS.size(); i++) {
            Entity e = WRECKS.get(i);
            double dist = Math.sqrt(e.distanceToSqr(cam.x, cam.y, cam.z));
            int puffs = dist < 64.0D ? PUFFS : dist < 160.0D ? 7 : 4;
            if (i >= MAX_FULL) {
                puffs = Math.min(puffs, 6);
            }
            drawWreck(vc, mat, e, partial, left, up, timeSec, puffs);
        }
        pose.popPose();

        if (post) {
            POST_BUFFERS.endBatch();
        }
    }

    /** 一架残骸：若干条循环上升的烟团。位置/相位由实体 id 哈希确定（逐帧稳定）。 */
    private static void drawWreck(VertexConsumer vc, Matrix4f mat, Entity e, float partial,
                                  Vec3 left, Vec3 up, float timeSec, int puffs) {
        double ex = Mth.lerp(partial, e.xo, e.getX());
        double ey = Mth.lerp(partial, e.yo, e.getY());
        double ez = Mth.lerp(partial, e.zo, e.getZ());

        WreckShell.Extents ext = WreckShell.extents(e);
        float progress = WreckShell.progress(e);
        float total = Math.max(1.0F, WreckFx.burnTicks(e) / 20.0F);
        float grow = Mth.clamp(progress * total / 2.0F, 0.0F, 1.0F);

        // 烟柱高度：比火焰高得多，形成「火在下、烟在上」的层次；翼展越大柱子越粗
        float columnH = Math.max(2.0F, ext.top()) * 1.35F + 3.6F + ext.halfSpan() * 0.12F;
        // 余烬段（70% 之后）烟更浓：火收小后由烟承担主视觉；末段 12% 淡出
        float ember = Mth.clamp((progress - 0.65F) / 0.25F, 0.0F, 1.0F);
        float density = Mth.clamp(0.62F + 0.38F * ember
                - 0.45F * Mth.clamp((progress - 0.88F) / 0.12F, 0.0F, 1.0F), 0.0F, 1.0F);
        int id = e.getId();

        for (int i = 0; i < puffs; i++) {
            int seed = id * 5279 + i * 23497;
            float r1 = hash01(seed + 17);
            float r2 = hash01(seed + 43);
            float r3 = hash01(seed + 89);
            float r4 = hash01(seed + 131);
            float r5 = hash01(seed + 179);

            // 循环时间轴：相位均匀错开 + 速度小幅差异 → 烟柱连续但不呆板
            float speed = 0.100F + 0.040F * r1;
            float prog = (timeSec * speed + i / (float) puffs + r2 * 0.05F) % 1.0F;

            // 起点集中在机体中部附近；整体随统一风向漂移，形成一条斜烟柱
            double ox = (r3 * 2.0D - 1.0D) * ext.halfSpan() * 0.42D;
            double oz = (r4 * 2.0D - 1.0D) * ext.halfLen() * 0.32D;
            double spread = 1.0D + 0.55D * prog;
            double x = ex + ox * spread + 1.70D * prog;
            double z = ez + oz * spread + 0.45D * prog;
            double y = ey + 0.35D + prog * columnH;

            // 尺寸：随年龄扩散变大；底部也要有体量，否则烟柱根部会「断」在空中
            float size = (1.30F + 0.90F * r5 + ext.halfSpan() * 0.10F)
                    * (1.00F + 1.55F * prog) * (0.45F + 0.55F * grow);
            puff(vc, mat, x, y, z, size, r1, prog, density, left, up);
        }
    }

    /** 一个面向相机的柔和烟团 billboard。 */
    private static void puff(VertexConsumer vc, Matrix4f mat,
                             double x, double y, double z, float size,
                             float seed, float age, float density, Vec3 left, Vec3 up) {
        float hw = size * 0.5F;
        float lx = (float) (left.x * hw);
        float ly = (float) (left.y * hw);
        float lz = (float) (left.z * hw);
        float ux = (float) (up.x * hw);
        float uy = (float) (up.y * hw);
        float uz = (float) (up.z * hw);
        float x0 = (float) x;
        float y0 = (float) y;
        float z0 = (float) z;
        int sr = Mth.clamp(Math.round(seed * 255.0F), 0, 255);
        int sg = Mth.clamp(Math.round(age * 255.0F), 0, 255);
        // b 通道 = 烟浓度（着色器乘到 alpha 上），不参与年龄/颜色计算
        int sd = Mth.clamp(Math.round(density * 255.0F), 0, 255);
        // Position → Color → UV0 → UV1 → UV2 → Normal（NEW_ENTITY 满写）
        vc.vertex(mat, x0 - lx - ux, y0 - ly - uy, z0 - lz - uz)
                .color(sr, sg, sd, 255).uv(0.0F, 0.0F)
                .overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, x0 + lx - ux, y0 + ly - uy, z0 + lz - uz)
                .color(sr, sg, sd, 255).uv(1.0F, 0.0F)
                .overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, x0 + lx + ux, y0 + ly + uy, z0 + lz + uz)
                .color(sr, sg, sd, 255).uv(1.0F, 1.0F)
                .overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, x0 - lx + ux, y0 - ly + uy, z0 - lz + uz)
                .color(sr, sg, sd, 255).uv(0.0F, 1.0F)
                .overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
    }

    /** 稳定的 0..1 哈希（同一 seed 每帧返回值相同）。 */
    private static float hash01(int seed) {
        int h = seed * 0x9E3779B9;
        h ^= h >>> 15;
        h *= 0x85EBCA6B;
        h ^= h >>> 13;
        return (h & 0xFFFFFF) / 16777215.0F;
    }
}
