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
 * <b>载具残骸机身着火（着色器版，2026-12-11 重写）</b> —— GPU 程序化火焰替换原版粒子。
 *
 * <h2>几何：从「机身中线的一圈竖片」改成「锚点火源 + 贴地火床 + 地面暖光」</h2>
 * 旧实现只在 {@code burnRadius} 内撒一圈竖直 billboard，而半径来自实体 hitbox：
 * F-22 实体宽 5.5、真实翼展 14 —— 机翼外侧 4 格完全没有火，俯视/侧视一眼穿帮。
 * 现在：
 * <ul>
 *   <li><b>尺寸</b>来自烘焙网格包围盒（{@link WreckShell#extents}），不是 hitbox；</li>
 *   <li><b>锚点</b>：机身中线、左右翼根、左右翼尖、尾段各自起一团火，
 *       火焰跟着机体形状走，而不是均匀撒在圆里；</li>
 *   <li><b>贴地火床</b>：落地后铺一层<b>水平朝上</b>的火焰面片盖住机腹/翼下
 *       （着色器 mode=1，用 UV 当平面坐标）；否则俯视时翼面上是空的；</li>
 *   <li><b>地面暖光贴片</b>：火床外再铺一圈加色暖光（mode=2），让地形看起来被火照亮 ——
 *       不碰光照引擎/区块重绘，光影包下也不会打架。</li>
 * </ul>
 *
 * <h2>四段式相位</h2>
 * 燃烧进度来自 {@link WreckShell#progress}：0~2 s 火焰从 38% 半径长满，
 * 70% 之后火势收小（余烬阶段交给烟柱与焦黑），与「稳定燃烧」段形成节奏差。
 *
 * <h2>LOD（三档 + 同屏上限）</h2>
 * <table border="1">
 *   <tr><th>距离</th><th>内容</th></tr>
 *   <tr><td>&lt; 64</td><td>全部锚点 + 火床 + 暖光</td></tr>
 *   <tr><td>64~160</td><td>锚点减半、去掉尾段、火床保留</td></tr>
 *   <tr><td>160~320</td><td>只剩 4 团主火 + 淡暖光（远景不再「瞬灭」）</td></tr>
 *   <tr><td>&gt; 320</td><td>整场跳过（只看得到一个亮点）</td></tr>
 * </table>
 * 同屏超过 {@link #MAX_FULL} 个残骸时，超出的降一档绘制。
 */
public final class WreckFireFx {

    /** 最大绘制距离（格）。 */
    private static final double MAX_DIST = 320.0D;
    /** 全质量绘制的残骸数量上限。 */
    private static final int MAX_FULL = 4;
    /** 火焰铺满整机所需秒数。 */
    private static final float GROW_SECONDS = 2.0F;

    /** 着色器顶点色 b 通道的「几何模式」编码（0 = 竖直火舌 / 1 = 水平火床 / 2 = 地面暖光）。 */
    private static final int MODE_FLAME = 0;
    private static final int MODE_BED = 64;
    private static final int MODE_GLOW = 128;

    /** 每帧复用的残骸列表。 */
    private static final List<Entity> WRECKS = new ArrayList<>();

    /** 光影直绘路径的提交缓冲（渲染线程独占）。 */
    private static final MultiBufferSource.BufferSource POST_BUFFERS =
            MultiBufferSource.immediate(new BufferBuilder(16384));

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

        float halfSpan = ext.halfSpan();
        float halfLen = ext.halfLen();
        float top = Math.max(1.2F, ext.top());
        float radius = halfSpan * (0.42F + 0.58F * grow);
        float flameH = (top * 1.30F + 1.0F) * (0.55F + 0.45F * grow) * fade;
        int id = e.getId();
        boolean grounded = e.onGround();

        // ---- 中心核心：从机身中部拔起，最高最亮 ----
        crossed(vc, mat, ex, ey - 0.12D, ez,
                radius * 0.34F + 0.55F, flameH * 1.35F, 0.50F, 1.0F, MODE_FLAME,
                left, forward);

        // ---- 环形火舌：铺在机体投影上（椭圆，不是正圆） ----
        int fullCount = Mth.clamp(Math.round(halfSpan * 1.15F + halfLen * 0.45F), 8, 26);
        int count = Math.max(4, Math.round(fullCount * (0.45F + 0.55F * grow)));
        if (lod >= 1) {
            count = Math.max(3, count / 2);
        }
        if (lod >= 2) {
            count = Math.min(count, 4);
        }
        for (int i = 0; i < count; i++) {
            int seed = id * 7919 + i * 104729;
            float r1 = hash01(seed + 11);
            float r2 = hash01(seed + 37);
            float r3 = hash01(seed + 71);
            float r4 = hash01(seed + 113);
            float r5 = hash01(seed + 157);
            float r6 = hash01(seed + 211);

            double angle = i * 2.399963D + r1 * 0.55D;
            double rr = Math.sqrt(r2);
            double x = ex + Math.cos(angle) * halfSpan * rr * 0.92D;
            double z = ez + Math.sin(angle) * halfLen * rr * 0.80D;
            double y = ey - 0.15D + r3 * top * 0.42D;
            float pulse = 1.0F + 0.11F * Mth.sin(timeSec * 1.7F + i * 1.31F);
            float h = flameH * (0.50F + 0.72F * r4) * pulse;
            float w = (0.80F + 1.30F * r5) * (1.0F + 0.07F * Mth.sin(timeSec * 2.3F + i * 2.17F));
            float gain = (0.40F + 0.32F * r6) * fade;
            crossed(vc, mat, x, y, z, w, h, r1, gain, MODE_FLAME, left, forward);
        }

        // ---- 翼尖锚点：外侧翼面必须有火，否则俯视像「中间一根火柱」 ----
        if (lod == 0 && halfSpan > 3.5F) {
            for (int s = -1; s <= 1; s += 2) {
                for (int k = 0; k < 2; k++) {
                    int seed = id * 3137 + s * 977 + k * 521;
                    float r1 = hash01(seed + 13);
                    float r2 = hash01(seed + 59);
                    double x = ex + s * halfSpan * (0.80D + 0.12D * r1);
                    double z = ez + (r2 - 0.5D) * halfLen * 0.35D;
                    float w = 0.75F + 0.65F * hash01(seed + 97);
                    float h = flameH * (0.42F + 0.40F * r1);
                    crossed(vc, mat, x, ey - 0.10D, z, w, h, r2, 0.55F * fade,
                            MODE_FLAME, left, forward);
                }
            }
            // 尾段：发动机舱与尾翼起火，把火焰沿机身拉满
            for (int k = 0; k < 2; k++) {
                int seed = id * 6131 + k * 383;
                float r1 = hash01(seed + 29);
                double x = ex + (r1 - 0.5D) * halfSpan * 0.30D;
                double z = ez + halfLen * (0.52D + 0.22D * hash01(seed + 71));
                crossed(vc, mat, x, ey - 0.05D, z, 1.0F + 0.8F * r1,
                        flameH * (0.55F + 0.35F * r1), r1, 0.60F * fade,
                        MODE_FLAME, left, forward);
            }
        }

        // ---- 贴地火床：水平朝上的火面片，盖住机腹与翼下 ----
        if (grounded && lod <= 1 && grow > 0.35F) {
            float bedR = halfSpan * (0.62F + 0.30F * grow);
            float alpha = 0.55F * fade * Mth.clamp((grow - 0.35F) / 0.4F, 0.0F, 1.0F);
            bed(vc, mat, ex, ey + 0.06D, ez, bedR, halfLen * 0.9F, alpha,
                    hash01(id * 131), MODE_BED);
            // 地面暖光：一圈很淡的加色盘，让地形看起来被火照亮
            glow(vc, mat, ex, ey + 0.04D, ez, halfSpan * 1.45F, halfLen * 1.25F,
                    0.20F * fade, MODE_GLOW);
        } else if (grounded && lod == 2) {
            glow(vc, mat, ex, ey + 0.04D, ez, halfSpan * 1.45F, halfLen * 1.25F,
                    0.10F * fade, MODE_GLOW);
        }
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

    /** 水平火床：朝上的一片椭圆面（UV 直接当平面坐标给着色器）。 */
    private static void bed(VertexConsumer vc, Matrix4f mat,
                            double x, double y, double z,
                            float rx, float rz, float gain, float seed, int mode) {
        int sr = Mth.clamp(Math.round(seed * 255.0F), 0, 255);
        int sg = Mth.clamp(Math.round(gain * 255.0F), 0, 255);
        float fx = (float) x;
        float fy = (float) y;
        float fz = (float) z;
        vc.vertex(mat, fx - rx, fy, fz - rz).color(sr, sg, mode, 255)
                .uv(0.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, fx + rx, fy, fz - rz).color(sr, sg, mode, 255)
                .uv(1.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, fx + rx, fy, fz + rz).color(sr, sg, mode, 255)
                .uv(1.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, fx - rx, fy, fz + rz).color(sr, sg, mode, 255)
                .uv(0.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
    }

    /** 地面暖光：同样水平朝上，但着色器按模式 2 走径向衰减。 */
    private static void glow(VertexConsumer vc, Matrix4f mat,
                             double x, double y, double z,
                             float rx, float rz, float gain, int mode) {
        int sg = Mth.clamp(Math.round(gain * 255.0F), 0, 255);
        float fx = (float) x;
        float fy = (float) y;
        float fz = (float) z;
        vc.vertex(mat, fx - rx, fy, fz - rz).color(128, sg, mode, 255)
                .uv(0.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, fx + rx, fy, fz - rz).color(128, sg, mode, 255)
                .uv(1.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, fx + rx, fy, fz + rz).color(128, sg, mode, 255)
                .uv(1.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240).normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, fx - rx, fy, fz + rz).color(128, sg, mode, 255)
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
