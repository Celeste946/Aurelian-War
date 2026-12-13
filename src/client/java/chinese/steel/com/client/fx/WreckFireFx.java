package chinese.steel.com.client.fx;

import chinese.steel.com.client.ClientEntityIndex;
import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.entity.Mh60Entity;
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
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/**
 * 载具残骸机身着火（着色器版）。2026-12-12 起只画「贴着机体的几团火」，不再用火焰覆盖周围。
 *
 * 移除了什么（用户要求：火焰不再盖住周围）
 * 旧实现除了机身火舌，还在机体投影上环形铺一圈火舌、落地后再铺一层水平「贴地火床」和一圈「地面暖光」，俯视时整片地面都被火盖住。现在这三样全部移除：
 * - 环形火舌（按椭圆均匀撒在 {@code halfSpan × halfLen} 范围内）
 * - 贴地火床（水平火面片）
 * - 地面暖光（加色光晕盘）
 *
 * 保留什么
 * 机身中部一团核心火 + 两翼翼根各两团 + 尾段一团（远处再减）。火团锚在模型空间的固定点上并随残骸姿态一起翻滚，所以机体怎么翻火就跟着在哪，不会「机体飞走了火留在原地」。
 *
 * 四段式相位
 * 燃烧进度来自 {@link WreckShell#progress}：0~2 s 火焰长起来，70% 之后火势收小（余烬阶段交给烟柱与焦黑），与「稳定燃烧」段形成节奏差。
 *
 * LOD（三档 + 同屏上限）
 *
 * - &lt; 64，核心火 + 两翼翼根 + 尾段 + 机头
 * - 64~160，核心火 + 两翼翼根 + 尾段
 * - 160~320，只剩核心火 + 两翼翼根
 * - &gt; 320，整场跳过（只看得到一个亮点）
 * 同屏超过 {@link #MAX_FULL} 个残骸时，超出的降一档绘制。
 */
public final class WreckFireFx {

    /** 最大绘制距离（格）。 */
    private static final double MAX_DIST = 320.0D;
    /** 全质量绘制的残骸数量上限。 */
    private static final int MAX_FULL = 4;
    /** 火焰长到最大所需秒数。 */
    private static final float GROW_SECONDS = 2.0F;

    /** 着色器顶点色 b 通道的「几何模式」编码（0 = 竖直火舌；着色器仍认得 1 = 水平火床 / 2 = 地面暖光，本类不再提交这两种几何）。 */
    private static final int MODE_FLAME = 0;

    /** 每帧复用的残骸列表。 */
    private static final List<Entity> WRECKS = new ArrayList<>();

    /** 光影直绘路径的提交缓冲（渲染线程独占）。 */
    private static final MultiBufferSource.BufferSource POST_BUFFERS =
            MultiBufferSource.immediate(new BufferBuilder(16384));

    /** 渲染线程独占的临时量。 */
    private static final Quaternionf SCRATCH_Q = new Quaternionf();
    private static final Vector3f SCRATCH_V = new Vector3f();

    private static boolean initialized;

    public static void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        WorldRenderEvents.AFTER_TRANSLUCENT.register(ctx -> render(ctx, false));
        WorldRenderEvents.END.register(ctx -> render(ctx, true));
        chinese.steel.com.IcbmMod.LOGGER.info("[WreckFire] shader flame ready");
    }

    private WreckFireFx() {
    }

    /** 燃烧成长 0..1（兼容旧调用点）。 */
    public static float burnGrow(Entity wreck) {
        float p = WreckShell.progress(wreck);
        float total = Math.max(1.0F, WreckFx.burnTicks(wreck) / 20.0F);
        return Mth.clamp(p * total / GROW_SECONDS, 0.0F, 1.0F);
    }

    private static void render(WorldRenderContext ctx, boolean post) {
        if (IcbmShaderCompat.useCompatPath() != post) {
            return;
        }
        if (IcbmShaderCompat.isRenderingShadowPass()) {
            return;
        }
        ShaderInstance shader = WreckFireShaders.fireShader();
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
        // 按距离升序：LOD 预算优先给最近的几架残骸（迭代顺序是实体列表顺序，
        // 不排序时「第 5 架起降档」会随实体 id 随机落到远端残骸上）
        final Vec3 camPos = cam;
        WRECKS.sort((a, b) -> Double.compare(
                a.distanceToSqr(camPos.x, camPos.y, camPos.z),
                b.distanceToSqr(camPos.x, camPos.y, camPos.z)));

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
        VertexConsumer vc = buffers.getBuffer(WreckFireRenderTypes.FIRE);

        Vec3 left = new Vec3(camera.getLeftVector());
        left = new Vec3(left.x, 0.0D, left.z);
        if (left.lengthSqr() < 1.0E-6D) {
            left = new Vec3(1.0D, 0.0D, 0.0D);
        } else {
            left = left.normalize();
        }
        Vec3 forward = new Vec3(-left.z, 0.0D, left.x);

        float timeSec = (level.getGameTime() + partial) / 20.0F;
        for (int i = 0; i < WRECKS.size(); i++) {
            Entity e = WRECKS.get(i);
            double dist = Math.sqrt(e.distanceToSqr(cam.x, cam.y, cam.z));
            int lod = lodTier(dist, i);
            drawWreck(vc, mat, e, partial, left, forward, timeSec, lod);
        }
        pose.popPose();

        if (post) {
            POST_BUFFERS.endBatch();
        }
    }

    /** 0 = 全量，1 = 减半，2 = 轮廓。 */
    private static int lodTier(double dist, int index) {
        int tier = dist < 64.0D ? 0 : dist < 160.0D ? 1 : 2;
        if (index >= MAX_FULL) {
            tier = Math.min(2, tier + 1);
        }
        return tier;
    }

    private static void drawWreck(VertexConsumer vc, Matrix4f mat, Entity e,
                                  float partial, Vec3 left, Vec3 forward,
                                  float timeSec, int lod) {
        double ex = Mth.lerp(partial, e.xo, e.getX());
        double ey = Mth.lerp(partial, e.yo, e.getY());
        double ez = Mth.lerp(partial, e.zo, e.getZ());

        WreckShell.Extents ext = WreckShell.extents(e);
        float progress = WreckShell.progress(e);
        float grow = burnGrow(e);
        // 衰减段：70% 之后火势收小，让位给烟与余烬（避免「整场一样旺」）
        float fade = 1.0F - 0.72F * Mth.clamp((progress - 0.70F) / 0.30F, 0.0F, 1.0F);
        // 起火头两秒：从很小的火苗长到满尺寸
        float size = (0.35F + 0.65F * grow) * fade;

        float halfSpan = ext.halfSpan();
        float halfLen = ext.halfLen();
        float top = Math.max(1.2F, ext.top());
        // 火团高度跟着机高走（垂尾高的机型火也高），但不再铺满整机
        float flameH = (top * 0.95F + 0.7F) * size;
        // 锚点高度：机腹上方一点（模型空间）
        float bodyY = ext.bottom() + (top - ext.bottom()) * 0.30F;
        float scale = e instanceof Ah64Entity && !(e instanceof Mh60Entity)
                ? (float) Ah64Entity.MODEL_SCALE : 1.0F;
        int id = e.getId();

        Quaternionf rot = WreckShell.orientation(e, partial, SCRATCH_Q);

        // ---- 机身中部：核心火，最高最亮 ----
        anchor(vc, mat, rot, scale, ex, ey, ez, 0.0F, bodyY, 0.0F,
                (1.5F + halfSpan * 0.09F) * size, flameH * 1.25F,
                hash01(id * 7919 + 11), 0.95F * fade, 0.0F, timeSec, left, forward);

        // ---- 两翼翼根：火跟着机翼根部走，翼面外侧不再铺火 ----
        for (int s = -1; s <= 1; s += 2) {
            int seed = id * 3137 + (s + 1) * 977;
            float r1 = hash01(seed + 13);
            float r2 = hash01(seed + 59);
            anchor(vc, mat, rot, scale, ex, ey, ez,
                    s * halfSpan * (0.30F + 0.10F * r1), bodyY, halfLen * (0.02F + 0.10F * r2),
                    (1.0F + 0.45F * r2) * size, flameH * (0.62F + 0.22F * r1),
                    r1, 0.62F * fade, s * 1.7F, timeSec, left, forward);
            if (lod == 0) {
                anchor(vc, mat, rot, scale, ex, ey, ez,
                        s * halfSpan * (0.42F + 0.10F * r2), bodyY, halfLen * (0.40F + 0.10F * r1),
                        (0.9F + 0.40F * r1) * size, flameH * (0.50F + 0.20F * r2),
                        r2, 0.55F * fade, s * 3.1F, timeSec, left, forward);
            }
        }

        if (lod <= 1) {
            // ---- 尾段：发动机舱起火 ----
            float r1 = hash01(id * 6131 + 29);
            anchor(vc, mat, rot, scale, ex, ey, ez,
                    (r1 - 0.5F) * halfSpan * 0.16F, bodyY, halfLen * (0.58F + 0.08F * r1),
                    (1.1F + 0.5F * r1) * size, flameH * (0.70F + 0.20F * r1),
                    r1, 0.66F * fade, 4.3F, timeSec, left, forward);
        }
        if (lod == 0) {
            // ---- 机头：座舱前段 ----
            float r1 = hash01(id * 4409 + 53);
            anchor(vc, mat, rot, scale, ex, ey, ez,
                    (r1 - 0.5F) * halfSpan * 0.10F, bodyY, -halfLen * (0.50F + 0.06F * r1),
                    (0.8F + 0.3F * r1) * size, flameH * (0.45F + 0.15F * r1),
                    r1, 0.50F * fade, 5.9F, timeSec, left, forward);
        }
    }

    /** 在模型空间锚点上起一团火：锚点先按残骸姿态转到世界系，火舌始终竖直朝上。 */
    private static void anchor(VertexConsumer vc, Matrix4f mat, Quaternionf rot, float scale,
                               double ex, double ey, double ez,
                               float mx, float my, float mz, float w, float h,
                               float seed, float gain, float phase, float timeSec,
                               Vec3 left, Vec3 forward) {
        Vector3f p = rot.transform(SCRATCH_V.set(mx * scale, my * scale, mz * scale));
        float pulse = 1.0F + 0.10F * Mth.sin(timeSec * 1.7F + phase + seed * 6.283F);
        crossed(vc, mat, ex + p.x, ey + p.y, ez + p.z, w * pulse, h * pulse, seed, gain,
                MODE_FLAME, left, forward);
    }

    /** 两片互相垂直的竖直 billboard（同一位置/尺寸/种子）。 */
    private static void crossed(VertexConsumer vc, Matrix4f mat,
                                double x, double y, double z,
                                float w, float h, float seed, float gain, int mode,
                                Vec3 left, Vec3 forward) {
        quad(vc, mat, x, y, z, w, h, seed, gain, mode, left);
        quad(vc, mat, x, y, z, w, h, seed, gain, mode, forward);
    }

    /** 一片竖直火焰：底边在 y，顶边在 y+h，横向沿 axis 展开。 */
    private static void quad(VertexConsumer vc, Matrix4f mat,
                             double x, double y, double z,
                             float w, float h, float seed, float gain, int mode, Vec3 axis) {
        float hw = w * 0.5F;
        float ax = (float) (axis.x * hw);
        float az = (float) (axis.z * hw);
        float x0 = (float) x;
        float y0 = (float) y;
        float z0 = (float) z;
        float y1 = (float) (y + h);
        int sr = Mth.clamp(Math.round(seed * 255.0F), 0, 255);
        int sg = Mth.clamp(Math.round(gain * 255.0F), 0, 255);
        // Position → Color → UV0 → UV1 → UV2 → Normal（NEW_ENTITY 满写）
        vc.vertex(mat, x0 - ax, y0, z0 - az).color(sr, sg, mode, 255)
                .uv(0.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, x0 + ax, y0, z0 + az).color(sr, sg, mode, 255)
                .uv(1.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, x0 + ax, y1, z0 + az).color(sr, sg, mode, 255)
                .uv(1.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, x0 - ax, y1, z0 - az).color(sr, sg, mode, 255)
                .uv(0.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
    }

    /** 稳定的 0..1 哈希（同一 seed 每帧返回值相同，避免火焰几何抖动）。 */
    private static float hash01(int seed) {
        int h = seed * 0x9E3779B9;
        h ^= h >>> 15;
        h *= 0x85EBCA6B;
        h ^= h >>> 13;
        return (h & 0xFFFFFF) / 16777215.0F;
    }
}
