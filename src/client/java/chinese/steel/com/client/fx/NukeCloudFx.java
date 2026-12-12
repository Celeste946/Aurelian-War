package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * <b>B-2 核航弹地爆蘑菇云体积演出</b>（纯客户端；服务端只发一次 {@code EV_DETONATE}）。
 *
 * <p>洲际导弹使用 {@link IcbmAirburstFx} 的独立空爆演出（{@code EV_DETONATE_ICBM}），
 * 不再触发本类，以免两种弹头的爆炸观感完全一致。
 *
 * <h2>分层</h2>
 * <table border="1">
 *   <tr><th>层</th><th>寿命</th><th>形态</th></tr>
 *   <tr><td>火球</td><td>0~62</td><td>球壳内白热烟团，半径 3→14 格并上升</td></tr>
 *   <tr><td>凝结环</td><td>0~42</td><td>Wilson 云：贴地快速外扩的白色薄环</td></tr>
 *   <tr><td>基浪</td><td>0~420</td><td>地面尘环半径 10→68 格，逐渐变暗消散</td></tr>
 *   <tr><td>柱身</td><td>12~420</td><td>带螺旋的烟柱，腰部收窄、底部外扩</td></tr>
 *   <tr><td>伞盖</td><td>22~420</td><td>环形伞盖 + 中央穹顶 + 暗色下沿，半径 11→55 格</td></tr>
 *   <tr><td>云内闪电</td><td>26~150</td><td>伞盖内部短促白闪</td></tr>
 * </table>
 *
 * <h2>着色器 / 光影兼容</h2>
 * <ul>
 *   <li>原版：自研 {@code nuke_cloud} 程序做 fbm 湍流侵蚀、白热核心、云内闪光；</li>
 *   <li>Iris / OptiFine 光影：自动切到 {@link NukeCloudRenderTypes#COMPAT}
 *       （原版发光半透明实体程序），几何/贴图/顶点色完全一致；</li>
 *   <li>几何是相机朝向的软烟团 billboard，CPU 每帧按年龄/距离重算形态，
 *       因此即使兼容路径没有自研动画，云也会持续翻涌、扩张、消散。</li>
 * </ul>
 *
 * <p>性能：单场约 220 个烟团 / 420 tick；距离 &gt;300/520 格自动降 LOD，
 * 同时最多 3 场；粒子层仍由 {@link IcbmBlastFx} 负责。
 */
public final class NukeCloudFx {

    /** 单场寿命（tick）。 */
    private static final int LIFE = 420;
    private static final float LIFE_F = LIFE;
    /** 同屏最多保留的云。 */
    private static final int MAX_CLOUDS = 3;
    /** 超过该距离不再绘制（LOD 在 300/520 格处切换）。 */
    private static final double MAX_RENDER_DIST = 900.0D;

    private static final List<Cloud> CLOUDS = new ArrayList<>();
    private static final RandomSource RANDOM = RandomSource.create();
    private static final float[] COLOR = new float[3];
    private static ClientLevel lastLevel;
    private static boolean initialized;
    private static boolean warnedFallback;
    private static boolean loggedFirstRender;

    public static void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        NukeCloudShaders.register();
        WorldRenderEvents.AFTER_TRANSLUCENT.register(NukeCloudFx::render);
        IcbmMod.LOGGER.info("[NukeCloud] volumetric mushroom cloud renderer ready");
    }

    /** 核爆时调用（客户端）。 */
    public static void spawn(double x, double y, double z, float radius) {
        if (CLOUDS.size() >= MAX_CLOUDS) {
            CLOUDS.remove(0);
        }
        CLOUDS.add(new Cloud(x, y, z, radius, RANDOM.nextInt()));
    }

    /** 每客户端 tick：推进年龄并清理过期云。 */
    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            CLOUDS.clear();
            lastLevel = null;
            return;
        }
        if (level != lastLevel) {
            if (lastLevel != null) {
                CLOUDS.clear();
            }
            lastLevel = level;
        }
        Iterator<Cloud> it = CLOUDS.iterator();
        while (it.hasNext()) {
            Cloud c = it.next();
            if (++c.age > LIFE) {
                it.remove();
            }
        }
    }

    /** 切换世界/断线时清空。 */
    public static void clear() {
        CLOUDS.clear();
        lastLevel = null;
    }

    // ---------------------------------------------------------------- 渲染

    private static void render(WorldRenderContext ctx) {
        if (CLOUDS.isEmpty()) {
            return;
        }
        MultiBufferSource buffers = ctx.consumers();
        PoseStack pose = ctx.matrixStack();
        Camera camera = ctx.camera();
        if (buffers == null || pose == null || camera == null) {
            return;
        }
        RenderType type = NukeCloudRenderTypes.active();
        if (!loggedFirstRender) {
            loggedFirstRender = true;
            IcbmMod.LOGGER.info("[NukeCloud] first cloud render, type={}",
                    type == NukeCloudRenderTypes.COMPAT ? "compat" : "custom");
        }
        if (type == NukeCloudRenderTypes.COMPAT && !warnedFallback
                && NukeCloudShaders.cloudShader() == null && !IcbmShaderCompat.shaderPackActive()) {
            warnedFallback = true;
            IcbmMod.LOGGER.warn("[NukeCloud] 自研着色器未加载，蘑菇云回退到原版发光实体程序");
        }

        Vec3 cam = camera.getPosition();
        float partial = ctx.tickDelta();
        pose.pushPose();
        pose.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f mat = pose.last().pose();
        VertexConsumer vc = buffers.getBuffer(type);

        for (Cloud c : CLOUDS) {
            float t = c.age + partial;
            if (t > LIFE_F) {
                continue;
            }
            double dx = cam.x - c.x;
            double dy = cam.y - c.y;
            double dz = cam.z - c.z;
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dist > MAX_RENDER_DIST) {
                continue;
            }
            float fade = (float) Mth.clamp((MAX_RENDER_DIST - dist) / 180.0D, 0.0D, 1.0D);
            float grow = smoothstep(0.0F, 5.0F, t);
            float decay = 1.0F - smoothstep(300.0F, LIFE_F, t);
            float alphaScale = grow * decay * fade;
            if (alphaScale <= 0.002F) {
                continue;
            }
            float scale = Mth.clamp(0.85F + c.radius / 30.0F, 0.8F, 2.0F);
            int lod = dist > 520.0D ? 2 : (dist > 300.0D ? 1 : 0);

            float capK = smoothstep(22.0F, 190.0F, t);
            double capR = (11.0D + 44.0D * capK) * scale;
            double capY = c.y + (12.0D + 56.0D * capK) * scale;
            double capThick = (6.0D + 22.0D * capK) * scale;

            emitFireball(vc, mat, cam, c, t, scale, alphaScale, lod);
            emitCondensation(vc, mat, cam, c, t, scale, alphaScale, lod);
            emitBase(vc, mat, cam, c, t, scale, alphaScale, lod);
            emitStem(vc, mat, cam, c, t, scale, alphaScale, lod, capK, capY, capThick);
            emitCap(vc, mat, cam, c, t, scale, alphaScale, lod, capK, capR, capY, capThick);
            emitLightning(vc, mat, cam, c, t, scale, alphaScale, lod, capR, capY, capThick);
        }
        pose.popPose();
    }

    // ---------------------------------------------------------------- 各层

    private static void emitFireball(VertexConsumer vc, Matrix4f mat, Vec3 cam, Cloud c,
                                     float t, float scale, float alphaScale, int lod) {
        if (t > 62.0F) {
            return;
        }
        int n = count(24, lod);
        float k = Mth.clamp(t / 62.0F, 0.0F, 1.0F);
        double rr = (3.0D + 11.0D * k) * scale;
        for (int i = 0; i < n; i++) {
            float u = rnd(i, c.seed, 11) * 2.0F - 1.0F;
            float a = rnd(i, c.seed, 12) * (float) (Math.PI * 2.0D);
            float s = (float) Math.sqrt(Math.max(0.0D, 1.0D - u * u));
            double r = rr * (0.25D + 0.75D * rnd(i, c.seed, 13));
            double px = c.x + s * Math.cos(a) * r;
            double py = c.y + 2.0D * scale + u * r * 0.75D + 4.0D * k * scale;
            double pz = c.z + s * Math.sin(a) * r;
            float heat = 1.0F - 0.45F * k;
            float size = (float) ((3.2D + 5.8D * k) * scale * (0.7D + 0.7D * rnd(i, c.seed, 14)));
            float alpha = (1.0F - 0.55F * k) * alphaScale * 0.95F;
            heatColor(heat, 1.0F, COLOR);
            puff(vc, mat, cam, px, py, pz, size, rnd(i, c.seed, 15), heat, (int) t,
                    COLOR[0], COLOR[1], COLOR[2], alpha, i, c.seed);
        }
    }

    private static void emitCondensation(VertexConsumer vc, Matrix4f mat, Vec3 cam, Cloud c,
                                         float t, float scale, float alphaScale, int lod) {
        if (t > 42.0F) {
            return;
        }
        int n = count(18, lod);
        float k = t / 42.0F;
        double rr = (8.0D + 2.4D * t) * scale;
        for (int i = 0; i < n; i++) {
            float a = (float) (Math.PI * 2.0D * i / n + rnd(i, c.seed, 21) * 0.25D);
            double px = c.x + Math.cos(a) * rr;
            double pz = c.z + Math.sin(a) * rr;
            double py = c.y + 1.2D * scale + rnd(i, c.seed, 22) * 1.5D;
            float size = (float) ((1.8D + 0.06D * t) * scale * (0.7D + 0.6D * rnd(i, c.seed, 23)));
            float alpha = 0.30F * (1.0F - k) * alphaScale;
            puff(vc, mat, cam, px, py, pz, size, rnd(i, c.seed, 24), 0.08F, (int) t,
                    0.86F, 0.90F, 0.96F, alpha, i, c.seed);
        }
    }

    private static void emitBase(VertexConsumer vc, Matrix4f mat, Vec3 cam, Cloud c,
                                 float t, float scale, float alphaScale, int lod) {
        int n = count(38, lod);
        float k = smoothstep(0.0F, 100.0F, t);
        double rg = (10.0D + 58.0D * k) * scale;
        float fade = 1.0F - smoothstep(180.0F, 340.0F, t);
        if (fade <= 0.01F) {
            return;
        }
        for (int i = 0; i < n; i++) {
            float a = (float) (Math.PI * 2.0D * i / n + rnd(i, c.seed, 31) * 0.35D);
            double rr = rg * (0.72D + 0.40D * rnd(i, c.seed, 32));
            double px = c.x + Math.cos(a) * rr;
            double pz = c.z + Math.sin(a) * rr;
            double py = c.y + 0.8D * scale + rnd(i, c.seed, 33) * 2.0D * scale;
            float size = (float) ((6.0D + 8.0D * k) * scale * (0.7D + 0.5D * rnd(i, c.seed, 34)));
            float heat = 0.04F;
            float alpha = 0.14F * fade * alphaScale;
            heatColor(heat, 0.85F, COLOR);
            puff(vc, mat, cam, px, py, pz, size, rnd(i, c.seed, 35), heat, (int) t,
                    COLOR[0], COLOR[1], COLOR[2], alpha, i, c.seed);
        }
    }

    private static void emitStem(VertexConsumer vc, Matrix4f mat, Vec3 cam, Cloud c,
                                 float t, float scale, float alphaScale, int lod,
                                 float capK, double capY, double capThick) {
        if (t < 12.0F) {
            return;
        }
        int n = count(56, lod);
        float k = smoothstep(12.0F, 120.0F, t);
        double top = capY - capThick * 0.25D;
        double maxH = Math.max(1.0D, top - c.y);
        for (int i = 0; i < n; i++) {
            float h1 = rnd(i, c.seed, 41);
            float h2 = rnd(i, c.seed, 42);
            float h3 = rnd(i, c.seed, 43);
            float h4 = rnd(i, c.seed, 44);
            float h5 = rnd(i, c.seed, 45);
            double h = h1 * maxH;
            double frac = h / maxH;
            float ang = (float) (h2 * Math.PI * 2.0D + h * 0.018D + t * 0.004D);
            double baseR = (2.5D + 5.0D * k) * scale;
            // 腰部收窄、底部与顶部外扩
            double waist = 0.70D + 0.60D * Math.abs(frac - 0.5D) * 2.0D;
            double rr = baseR * (0.55D + 0.80D * h3) * waist;
            double px = c.x + Math.cos(ang) * rr;
            double pz = c.z + Math.sin(ang) * rr;
            double py = c.y + 2.0D * scale + h;
            float size = (float) ((4.5D + 5.5D * k) * scale * (0.65D + 0.70D * h4));
            float heat = 0.36F * (1.0F - (float) frac) * (1.0F - k) * 0.8F;
            float alpha = (0.16F + 0.10F * (1.0F - k)) * alphaScale;
            heatColor(heat, 0.78F, COLOR);
            puff(vc, mat, cam, px, py, pz, size, h5, heat, (int) t,
                    COLOR[0], COLOR[1], COLOR[2], alpha, i, c.seed);
        }
    }

    private static void emitCap(VertexConsumer vc, Matrix4f mat, Vec3 cam, Cloud c,
                                float t, float scale, float alphaScale, int lod,
                                float capK, double capR, double capY, double capThick) {
        if (t < 22.0F) {
            return;
        }
        int n = count(94, lod);
        float baseAlpha = (0.20F + 0.18F * (1.0F - capK)) * alphaScale;
        double invR = 1.0D / Math.max(1.0D, capR);
        for (int i = 0; i < n; i++) {
            float h1 = rnd(i, c.seed, 51);
            float h2 = rnd(i, c.seed, 52);
            float h3 = rnd(i, c.seed, 53);
            float h4 = rnd(i, c.seed, 54);
            float h5 = rnd(i, c.seed, 55);
            float h6 = rnd(i, c.seed, 56);

            float ang = (float) (h1 * Math.PI * 2.0D + t * 0.0035D + (h2 - 0.5D) * 0.60D);
            boolean dome = h2 < 0.35F;
            double rr = dome
                    ? capR * 0.60D * Math.sqrt(h3)
                    : capR * (0.52D + 0.48D * Math.sqrt(h3));
            double yo = (h4 - 0.5D) * capThick;
            if (dome) {
                yo += (1.0D - rr * invR) * capThick * 0.45D + capThick * 0.10D;
            }
            // 伞盖下沿：少量大半径、低位置的暗色烟，形成平底/裙边
            if (!dome && h6 > 0.78F) {
                rr = capR * (0.86D + 0.25D * h3);
                yo = -capThick * (0.35D + 0.30D * h4);
            }
            double px = c.x + Math.cos(ang) * rr + (h5 - 0.5D) * capR * 0.10D;
            double pz = c.z + Math.sin(ang) * rr + (h6 - 0.5D) * capR * 0.10D;
            double py = capY + yo;

            float size = (float) ((5.5D + 11.0D * capK) * scale * (0.65D + 0.65D * h3));
            float heat = (1.0F - 0.72F * capK)
                    * (yo < 0.0D ? 1.0F : 0.75F)
                    * (0.55F + 0.45F * (1.0F - (float) (rr * invR)));
            if (t > 130.0F) {
                heat *= 0.55F;
            }
            float tint = yo < -capThick * 0.15D ? 0.72F : 1.0F;
            float alpha = baseAlpha * (0.75F + 0.25F * h4) * (dome ? 1.05F : 1.0F);
            heatColor(heat, tint, COLOR);
            puff(vc, mat, cam, px, py, pz, size, h5, heat, (int) t,
                    COLOR[0], COLOR[1], COLOR[2], alpha, i, c.seed);
        }
    }

    private static void emitLightning(VertexConsumer vc, Matrix4f mat, Vec3 cam, Cloud c,
                                      float t, float scale, float alphaScale, int lod,
                                      double capR, double capY, double capThick) {
        if (t < 26.0F || t > 150.0F || (c.age % 11) >= 3) {
            return;
        }
        int n = Math.max(1, 3 - lod);
        for (int i = 0; i < n; i++) {
            float h1 = rnd(i, c.seed, 61);
            float h2 = rnd(i, c.seed, 62);
            float h3 = rnd(i, c.seed, 63);
            float h4 = rnd(i, c.seed, 64);
            float ang = (float) (h1 * Math.PI * 2.0D);
            double rr = capR * 0.50D * Math.sqrt(h2);
            double px = c.x + Math.cos(ang) * rr;
            double pz = c.z + Math.sin(ang) * rr;
            double py = capY + (h3 - 0.5D) * capThick;
            float size = (float) ((2.0D + 3.0D * h4) * scale);
            float alpha = (0.45F + 0.35F * h4) * alphaScale;
            puff(vc, mat, cam, px, py, pz, size, h4, 1.0F, (int) t,
                    0.92F, 0.95F, 1.0F, alpha, i, c.seed);
        }
    }

    // ---------------------------------------------------------------- 烟团

    /**
     * 画一个相机朝向的软烟团 billboard。
     *
     * <p>位置/大小/颜色/温度全部由 CPU 按当前年龄算好；相机空间基向量在这里现算。
     * UV2 打包 {@code seed | heat<<8, age}，供自研片元着色器读取每团差异；
     * 原版兼容程序会忽略它。
     */
    private static void puff(VertexConsumer vc, Matrix4f mat, Vec3 cam,
                             double cx, double cy, double cz, float size,
                             float seed, float heat, int age,
                             float red, float green, float blue, float alpha,
                             int index, int cloudSeed) {
        if (size <= 0.02F || alpha <= 0.004F) {
            return;
        }
        double vx = cam.x - cx;
        double vy = cam.y - cy;
        double vz = cam.z - cz;
        double len = Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (len < 1.0E-4D) {
            return;
        }
        vx /= len;
        vy /= len;
        vz /= len;

        // right = view × upHint；视线接近垂直时换一个 upHint
        double uhx = 0.0D;
        double uhy = 1.0D;
        double uhz = 0.0D;
        if (Math.abs(vy) > 0.98D) {
            uhx = 1.0D;
            uhy = 0.0D;
            uhz = 0.0D;
        }
        double rx = vy * uhz - vz * uhy;
        double ry = vz * uhx - vx * uhz;
        double rz = vx * uhy - vy * uhx;
        double rlen = Math.sqrt(rx * rx + ry * ry + rz * rz);
        if (rlen < 1.0E-4D) {
            return;
        }
        rx /= rlen;
        ry /= rlen;
        rz /= rlen;
        double upx = ry * vz - rz * vy;
        double upy = rz * vx - rx * vz;
        double upz = rx * vy - ry * vx;
        double ulen = Math.sqrt(upx * upx + upy * upy + upz * upz);
        if (ulen < 1.0E-4D) {
            return;
        }
        upx /= ulen;
        upy /= ulen;
        upz /= ulen;

        // 绕视线随机旋转，避免所有烟团同一朝向
        float rot = seed * 6.2831855F + age * 0.013F;
        double cs = Math.cos(rot);
        double sn = Math.sin(rot);
        double arx = rx * cs + upx * sn;
        double ary = ry * cs + upy * sn;
        double arz = rz * cs + upz * sn;
        double aux = -rx * sn + upx * cs;
        double auy = -ry * sn + upy * cs;
        double auz = -rz * sn + upz * cs;

        float aspectA = 0.78F + 0.44F * seed;
        float aspectB = 0.78F + 0.44F * (1.0F - seed);
        double sw = size * aspectA;
        double sh = size * aspectB;

        double x0 = cx + arx * sw + aux * sh;
        double y0 = cy + ary * sw + auy * sh;
        double z0 = cz + arz * sw + auz * sh;
        double x1 = cx - arx * sw + aux * sh;
        double y1 = cy - ary * sw + auy * sh;
        double z1 = cz - arz * sw + auz * sh;
        double x2 = cx - arx * sw - aux * sh;
        double y2 = cy - ary * sw - auy * sh;
        double z2 = cz - arz * sw - auz * sh;
        double x3 = cx + arx * sw - aux * sh;
        double y3 = cy + ary * sw - auy * sh;
        double z3 = cz + arz * sw - auz * sh;

        boolean flipU = (index & 1) != 0;
        boolean flipV = (index & 2) != 0;
        float u0 = flipU ? 1.0F : 0.0F;
        float u1 = flipU ? 0.0F : 1.0F;
        float v0 = flipV ? 1.0F : 0.0F;
        float v1 = flipV ? 0.0F : 1.0F;

        int cr = clamp255(red * 255.0F);
        int cg = clamp255(green * 255.0F);
        int cb = clamp255(blue * 255.0F);
        int ca = clamp255(alpha * 255.0F);
        if (ca <= 1) {
            return;
        }
        int packed = ((int) (Mth.clamp(seed, 0.0F, 1.0F) * 255.0F) & 255)
                | (((int) (Mth.clamp(heat, 0.0F, 1.0F) * 255.0F) & 255) << 8);
        int ageTicks = Mth.clamp(age, 0, LIFE);

        quad(vc, mat, x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3,
                u0, v0, u1, v1, cr, cg, cb, ca, packed, ageTicks);
    }

    private static void quad(VertexConsumer vc, Matrix4f mat,
                             double x0, double y0, double z0,
                             double x1, double y1, double z1,
                             double x2, double y2, double z2,
                             double x3, double y3, double z3,
                             float u0, float v0, float u1, float v1,
                             int cr, int cg, int cb, int ca, int packed, int age) {
        vertex(vc, mat, x0, y0, z0, u0, v0, cr, cg, cb, ca, packed, age);
        vertex(vc, mat, x1, y1, z1, u1, v0, cr, cg, cb, ca, packed, age);
        vertex(vc, mat, x2, y2, z2, u1, v1, cr, cg, cb, ca, packed, age);
        vertex(vc, mat, x3, y3, z3, u0, v1, cr, cg, cb, ca, packed, age);
    }

    private static void vertex(VertexConsumer vc, Matrix4f mat,
                               double x, double y, double z, float u, float v,
                               int cr, int cg, int cb, int ca, int packed, int age) {
        vc.vertex(mat, (float) x, (float) y, (float) z)
                .color(cr, cg, cb, ca)
                .uv(u, v)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(packed, age)
                .normal(0.0F, 0.0F, 1.0F)
                .endVertex();
    }

    // ---------------------------------------------------------------- 工具

    /** 温度 → 颜色：低温灰烬、中温橙红、高温白热。 */
    private static void heatColor(float heat, float tint, float[] out) {
        float h = Mth.clamp(heat, 0.0F, 1.0F);
        float r;
        float g;
        float b;
        if (h > 0.68F) {
            float u = (h - 0.68F) / 0.32F;
            r = 1.0F;
            g = 0.72F + 0.23F * u;
            b = 0.35F + 0.42F * u;
        } else if (h > 0.25F) {
            float u = (h - 0.25F) / 0.43F;
            r = 1.0F;
            g = 0.22F + 0.50F * u;
            b = 0.06F + 0.29F * u;
        } else {
            float u = h / 0.25F;
            r = 0.20F + 0.12F * u;
            g = 0.19F + 0.10F * u;
            b = 0.18F + 0.09F * u;
        }
        out[0] = r * tint;
        out[1] = g * tint;
        out[2] = b * tint;
    }

    private static float smoothstep(float a, float b, float x) {
        float t = Mth.clamp((x - a) / (b - a), 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }

    private static int count(int base, int lod) {
        if (lod <= 0) {
            return base;
        }
        return Math.max(3, lod == 1 ? base / 2 : base / 4);
    }

    private static int clamp255(float v) {
        return Mth.clamp(Math.round(v), 0, 255);
    }

    /** 确定性伪随机：同一团烟在每帧/每端得到一致的形态。 */
    private static float rnd(int i, int seed, int salt) {
        int h = i * 0x9E3779B9 + seed * 0x85EBCA6B + salt * 0xC2B2AE35;
        h ^= h >>> 16;
        h *= 0x7FEB352D;
        h ^= h >>> 15;
        h *= 0x846CA68B;
        h ^= h >>> 16;
        return (h & 0x7FFFFFFF) / (float) Integer.MAX_VALUE;
    }

    private static final class Cloud {
        final double x;
        final double y;
        final double z;
        final float radius;
        final int seed;
        int age;

        Cloud(double x, double y, double z, float radius, int seed) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.radius = radius;
            this.seed = seed;
        }
    }

    private NukeCloudFx() {
    }
}
