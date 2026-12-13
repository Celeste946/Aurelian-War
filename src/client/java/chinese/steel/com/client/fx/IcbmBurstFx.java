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
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 洲际导弹空爆的**体积**蘑菇云（纯客户端）。与 {@link IcbmAirburstFx} 的粒子层并行存在：
 * 粒子负责近场颗粒感（火球碎屑、落灰、闪电、飞散团块），本类负责整体轮廓与光影。
 *
 * 为什么不另写一份片元程序
 * {@link IcbmPlumeFx} 的 {@code icbm_plume} 已经是一套调好的「fbm 域扭曲侵蚀 + 体积光影 + 逆光银边」，
 * 且带 {@link IcbmPlumeRenderTypes} 的光影兼容回退。这里只加两个层号复用同一程序：
 *
 * - layer 7 核爆火球（加色）：菜花状轮廓 + 径向白热核心，把原版 FLAME/LAVA 方块包成连续球体；
 * - layer 8 核爆烟团（半透明）：灰褐→冷灰的温度梯度、下沿压暗成雨云底；
 * - layer 5 凝结环（Wilson 云）：贴爆高外扩的薄白环。
 *
 * 分层（与 {@link IcbmAirburstFx} 的时序对齐，但更慢更大）
 * - 火球，0~44，加色球壳 3→15 格，白热转橙红
 * - 凝结环，0~46，半径 8→52 格
 * - 柱身，8~180，腰部收窄、顶部外扩
 * - 伞盖，24~寿命，外环 + 中央穹顶 + 裙摆
 * - 基浪，0~130，贴地外翻尘埃环
 *
 * 时序/性能：单场 400 tick、约 220 个烟团；同屏最多 2 场；距离 520/900 格两级 LOD。
 * 渲染阶段与 {@link IcbmPlumeFx} 完全一致（光影下 BEFORE_ENTITIES，否则 AFTER_TRANSLUCENT），
 * 两条批次因此同帧 flush 一次，半透明排序不被打断。
 */
public final class IcbmBurstFx {

    /** 单场寿命（tick）。 */
    private static final int LIFE = 400;
    private static final float LIFE_F = LIFE;
    /** 同屏最多同时存在的体积云。 */
    private static final int MAX_BURSTS = 2;
    /** 超过该距离不再绘制（LOD 在 520 格处切换）。 */
    private static final double MAX_RENDER_DIST = 900.0D;

    private static final List<Burst> BURSTS = new ArrayList<>();
    private static final RandomSource RANDOM = RandomSource.create();
    private static final float[] COLOR = new float[3];
    private static ClientLevel lastLevel;
    private static boolean initialized;
    private static boolean loggedFirstRender;

    public static void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        WorldRenderEvents.BEFORE_ENTITIES.register(ctx -> render(ctx, true));
        WorldRenderEvents.AFTER_TRANSLUCENT.register(ctx -> render(ctx, false));
        IcbmMod.LOGGER.info("[IcbmBurst] volumetric mushroom cloud ready (shares icbm_plume program)");
    }

    /** 洲际导弹空爆时调用（客户端）。 */
    public static void spawn(double x, double y, double z, float radius) {
        if (BURSTS.size() >= MAX_BURSTS) {
            BURSTS.remove(0);
        }
        BURSTS.add(new Burst(x, y, z, radius, RANDOM.nextInt()));
    }

    /** 每客户端 tick：推进年龄并清理过期云。 */
    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            clear();
            return;
        }
        if (level != lastLevel) {
            if (lastLevel != null) {
                BURSTS.clear();
            }
            lastLevel = level;
        }
        Iterator<Burst> it = BURSTS.iterator();
        while (it.hasNext()) {
            Burst b = it.next();
            if (++b.age > LIFE) {
                it.remove();
            }
        }
    }

    /** 切换世界/断线时清空。 */
    public static void clear() {
        BURSTS.clear();
        lastLevel = null;
    }

    // ---------------------------------------------------------------- 渲染

    private static void render(WorldRenderContext ctx, boolean early) {
        // 与尾羽同一条判定：只在当前光影状态对应的阶段画，避免同帧画两遍。
        if (IcbmPlumeRenderTypes.compatActive() != early) {
            return;
        }
        if (IcbmShaderCompat.isRenderingShadowPass()) {
            return;
        }
        render(ctx);
    }

    private static void render(WorldRenderContext ctx) {
        if (BURSTS.isEmpty()) {
            return;
        }
        MultiBufferSource buffers = ctx.consumers();
        PoseStack pose = ctx.matrixStack();
        Camera camera = ctx.camera();
        if (buffers == null || pose == null || camera == null) {
            return;
        }
        Vec3 cam = camera.getPosition();
        float partial = ctx.tickDelta();
        boolean compat = IcbmPlumeRenderTypes.compatActive();
        if (!loggedFirstRender) {
            loggedFirstRender = true;
            IcbmMod.LOGGER.info("[IcbmBurst] first burst render, path={}",
                    compat ? "compat" : "custom shader");
        }
        pose.pushPose();
        pose.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f mat = pose.last().pose();
        VertexConsumer fire = buffers.getBuffer(IcbmPlumeRenderTypes.fire());
        VertexConsumer smoke = buffers.getBuffer(IcbmPlumeRenderTypes.smoke());

        for (Burst b : BURSTS) {
            float t = b.age + partial;
            if (t > LIFE_F) {
                continue;
            }
            double dx = cam.x - b.x;
            double dy = cam.y - b.y;
            double dz = cam.z - b.z;
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dist > MAX_RENDER_DIST) {
                continue;
            }
            float fade = (float) Mth.clamp((MAX_RENDER_DIST - dist) / 180.0D, 0.0D, 1.0D);
            float grow = smoothstep(0.0F, 4.0F, t);
            float decay = 1.0F - smoothstep(300.0F, LIFE_F, t);
            float alphaScale = grow * decay * fade;
            if (alphaScale <= 0.002F) {
                continue;
            }
            float scale = Mth.clamp(0.90F + b.radius / 26.0F, 0.85F, 2.0F);
            int lod = dist > 520.0D ? 1 : 0;

            emitFireball(fire, mat, cam, b, t, scale, alphaScale, lod, compat);
            emitShockShell(fire, mat, cam, b, t, scale, alphaScale, compat);
            emitCondensation(smoke, mat, cam, b, t, scale, alphaScale, lod, compat);
            emitBaseSurge(smoke, mat, cam, b, t, scale, alphaScale, lod, compat);
            emitStem(smoke, mat, cam, b, t, scale, alphaScale, lod, compat);
            emitCap(smoke, mat, cam, b, t, scale, alphaScale, lod, compat);
        }
        pose.popPose();
    }

    /**
     * 冲击波壳：从爆心向外扩张的加色亮环，前 80 tick 内扩到约 5 倍爆半径。
     *
     * 自研路径用一块固定大小的 billboard + 片元里的「环半径」参数（layer 9），
     * 几何每帧不变、冲击波自己外扩；光影兼容路径没有片元，就在环上摆一圈软光盘，
     * 两条路径都能看到同一道激波（不会在光影下凭空消失）。
     */
    private static void emitShockShell(VertexConsumer vc, Matrix4f mat, Vec3 cam, Burst b,
                                       float t, float scale, float alphaScale, boolean compat) {
        if (t > 80.0F) {
            return;
        }
        float k = Mth.clamp(t / 80.0F, 0.0F, 1.0F);
        // 激波前段快、后段慢（真实 blast wave 的速度随半径衰减）
        float ringR = 0.06F + 0.94F * (float) Math.sqrt(k);
        float alpha = (1.0F - k) * (1.0F - k) * alphaScale * 0.45F;
        float size = (float) (b.radius * 2.4D * scale);
        double cy = b.y + 2.0D;
        if (!compat) {
            IcbmPlumeFx.puff(vc, mat, cam, b.x, cy, b.z, size, 0.5F, 0.0F, 0.0F, 9, ringR,
                    0.86F, 0.90F, 1.00F, alpha, 0, b.seed, false);
            return;
        }
        // 兼容路径：环上 32 个软光盘（顶点色 + 白色软盘贴图），拼出一圈亮环
        double rad = size * ringR;
        Vec3 view = new Vec3(cam.x - b.x, cam.y - cy, cam.z - b.z);
        double vlen = view.length();
        if (vlen < 1.0E-4D) {
            return;
        }
        view = view.scale(1.0D / vlen);
        Vec3 upHint = Math.abs(view.y) > 0.98D ? new Vec3(1.0D, 0.0D, 0.0D) : new Vec3(0.0D, 1.0D, 0.0D);
        Vec3 right = view.cross(upHint).normalize();
        Vec3 up = right.cross(view).normalize();
        int n = 32;
        for (int i = 0; i < n; i++) {
            double a = Math.PI * 2.0D * i / n;
            double px = b.x + (right.x * Math.cos(a) + up.x * Math.sin(a)) * rad;
            double py = cy + (right.y * Math.cos(a) + up.y * Math.sin(a)) * rad;
            double pz = b.z + (right.z * Math.cos(a) + up.z * Math.sin(a)) * rad;
            float puff = size * 0.10F;
            IcbmPlumeFx.puff(vc, mat, cam, px, py, pz, puff, i * 0.031F, 0.0F, 0.0F, 6, 1.0F,
                    0.86F, 0.90F, 1.00F, alpha * 0.42F, i, b.seed, true);
        }
    }

    // ---------------------------------------------------------------- 各层

    /**
     * 消散进度 0..1（给片元的侵蚀阈值用）。
     *
     * 只能跟寿命晚段走，不能复用成型进度 capK：成型期的 capK 才 0.5，如果拿它当侵蚀阈值，
     * 烟团一边长大一边被 noise 掏空，整朵云读成一层薄纱。核爆云在 7~8 秒前后才开始变淡。
     */
    private static float dissolve(float t) {
        return smoothstep(140.0F, 330.0F, t);
    }

    /** 火球：加色球壳，菜花瓣随方位翻滚，白热核心外包橙红。 */
    private static void emitFireball(VertexConsumer vc, Matrix4f mat, Vec3 cam, Burst b,
                                     float t, float scale, float alphaScale, int lod, boolean compat) {
        if (t > 44.0F) {
            return;
        }
        int n = count(26, lod);
        float k = Mth.clamp(t / 44.0F, 0.0F, 1.0F);
        double rr = (3.0D + 12.0D * k) * scale;
        for (int i = 0; i < n; i++) {
            float h1 = rnd(i, b.seed, 11);
            float h2 = rnd(i, b.seed, 12);
            float h3 = rnd(i, b.seed, 13);
            double u = h1 * 2.0D - 1.0D;
            double ang = h2 * Math.PI * 2.0D;
            double s = Math.sqrt(Math.max(0.0D, 1.0D - u * u));
            // 菜花状翻卷：方位 3 阶相位 + 缓慢旋转，让火球边缘「一团团翻出来」
            double lobe = 1.0D + 0.22D * Math.sin(ang * 3.0D + t * 0.35D);
            double r = rr * (0.30D + 0.70D * h3) * lobe;
            double px = b.x + s * Math.cos(ang) * r;
            double py = b.y + 2.5D + u * r * 0.72D + k * 4.0D * scale;
            double pz = b.z + s * Math.sin(ang) * r;
            float heat = 1.0F - 0.55F * k;
            float size = (float) ((3.4D + 6.4D * k) * scale * (0.70D + 0.70D * h3));
            // 26 个加色 billboard 叠在同一处：单团 alpha 必须压到 ~0.18，否则中心
            // 直接烧成一整片白方块（形状被饱和吃掉），只剩外围一圈能看出菜花。
            float alpha = (1.0F - 0.45F * k) * alphaScale * 0.18F;
            burstColor(heat, 7, COLOR);
            IcbmPlumeFx.puff(vc, mat, cam, px, py, pz, size, h1, t * 0.02F, 0.0F, 7, heat,
                    COLOR[0], COLOR[1], COLOR[2], alpha, i, b.seed, compat);
        }
    }

    /** 凝结环：爆高处的薄白盘，随冲击波外扩变淡（Wilson 云）。 */
    private static void emitCondensation(VertexConsumer vc, Matrix4f mat, Vec3 cam, Burst b,
                                         float t, float scale, float alphaScale, int lod, boolean compat) {
        if (t > 46.0F) {
            return;
        }
        int n = count(20, lod);
        float k = t / 46.0F;
        double rr = (8.0D + 44.0D * k) * scale;
        for (int i = 0; i < n; i++) {
            float h1 = rnd(i, b.seed, 21);
            float h2 = rnd(i, b.seed, 22);
            float h3 = rnd(i, b.seed, 23);
            double ang = Math.PI * 2.0D * i / n + h1 * 0.28D;
            double px = b.x + Math.cos(ang) * rr * (0.90D + 0.12D * h2);
            double pz = b.z + Math.sin(ang) * rr * (0.90D + 0.12D * h2);
            double py = b.y + 2.5D + 1.2D + h3 * 2.0D + 8.0D * k * scale;
            float size = (float) ((2.6D + 6.0D * k) * scale * (0.70D + 0.60D * h3));
            float alpha = 0.42F * (1.0F - k) * (1.0F - k) * alphaScale;
            burstColor(0.06F, 5, COLOR);
            IcbmPlumeFx.puff(vc, mat, cam, px, py, pz, size, h1, k, k * 0.55F, 5, 0.06F,
                    COLOR[0], COLOR[1], COLOR[2], alpha, i, b.seed, compat);
        }
    }

    /** 基浪：贴地向外翻滚的尘埃环，后期转成冷灰薄纱。 */
    private static void emitBaseSurge(VertexConsumer vc, Matrix4f mat, Vec3 cam, Burst b,
                                      float t, float scale, float alphaScale, int lod, boolean compat) {
        if (t > 130.0F) {
            return;
        }
        int n = count(30, lod);
        float k = Mth.clamp(t / 100.0F, 0.0F, 1.0F);
        double rr = (10.0D + 62.0D * k) * scale;
        float fade = 1.0F - smoothstep(60.0F, 130.0F, t);
        if (fade <= 0.01F) {
            return;
        }
        for (int i = 0; i < n; i++) {
            float h1 = rnd(i, b.seed, 31);
            float h2 = rnd(i, b.seed, 32);
            float h3 = rnd(i, b.seed, 33);
            float h4 = rnd(i, b.seed, 34);
            double ang = Math.PI * 2.0D * i / n + h1 * 0.35D;
            double r = rr * (0.68D + 0.42D * h2);
            double px = b.x + Math.cos(ang) * r;
            double pz = b.z + Math.sin(ang) * r;
            double py = b.y + 0.9D * scale + h3 * (1.6D + 4.0D * k) * scale;
            float size = (float) ((6.0D + 9.0D * k) * scale * (0.70D + 0.50D * h4));
            float heat = 0.42F * (1.0F - k);
            float alpha = 0.16F * fade * alphaScale;
            burstColor(heat, 8, COLOR);
            IcbmPlumeFx.puff(vc, mat, cam, px, py, pz, size, h1, k * 0.3F,
                    smoothstep(60.0F, 130.0F, t), 8, heat,
                    COLOR[0], COLOR[1], COLOR[2], alpha, i, b.seed, compat);
        }
    }

    /** 柱身：底部宽、腰部收窄、接近伞盖时重新外扩，带缓慢螺旋。 */
    private static void emitStem(VertexConsumer vc, Matrix4f mat, Vec3 cam, Burst b,
                                 float t, float scale, float alphaScale, int lod, boolean compat) {
        if (t < 8.0F) {
            return;
        }
        int n = count(44, lod);
        float k = smoothstep(8.0F, 120.0F, t);
        float capK = smoothstep(24.0F, 190.0F, t);
        double capY = b.y + (16.0D + 54.0D * capK) * scale;
        double top = capY - 4.0D * scale;
        double maxH = Math.max(1.0D, top - b.y);
        for (int i = 0; i < n; i++) {
            float h1 = rnd(i, b.seed, 41);
            float h2 = rnd(i, b.seed, 42);
            float h3 = rnd(i, b.seed, 43);
            float h4 = rnd(i, b.seed, 44);
            float h5 = rnd(i, b.seed, 45);
            double h = h1 * maxH;
            double frac = h / maxH;
            float ang = (float) (h2 * Math.PI * 2.0D + h * 0.030D + t * 0.006D);
            double baseR = (3.0D + 5.5D * k) * scale;
            // 底部外扩、腰部收窄、顶部再外扩（真实蘑菇柱的三段剖面）
            double waist = 0.62D + 0.62D * Math.abs(frac - 0.45D) * 2.0D;
            double rr = baseR * (0.55D + 0.75D * h3) * waist;
            double px = b.x + Math.cos(ang) * rr;
            double pz = b.z + Math.sin(ang) * rr;
            double py = b.y + 2.0D * scale + h;
            float size = (float) ((4.5D + 5.5D * k) * scale * (0.65D + 0.70D * h4));
            // 柱底仍被火球照亮 ⇒ 暖褐；越往上越冷
            float heat = 0.34F * (1.0F - (float) frac) * (1.0F - k) * 0.9F;
            float alpha = (0.22F + 0.12F * (1.0F - k)) * alphaScale;
            burstColor(heat, 8, COLOR);
            IcbmPlumeFx.puff(vc, mat, cam, px, py, pz, size, h5, k * 0.4F, dissolve(t), 8, heat,
                    COLOR[0], COLOR[1], COLOR[2], alpha, i, b.seed, compat);
        }
    }

    /** 伞盖：外环 + 中央穹顶 + 裙摆，下沿更冷更暗。 */
    private static void emitCap(VertexConsumer vc, Matrix4f mat, Vec3 cam, Burst b,
                                float t, float scale, float alphaScale, int lod, boolean compat) {
        if (t < 24.0F) {
            return;
        }
        int n = count(110, lod);
        float capK = smoothstep(24.0F, 190.0F, t);
        double capR = (9.0D + 46.0D * capK) * scale;
        double capY = b.y + (16.0D + 54.0D * capK) * scale;
        double capThick = (6.0D + 24.0D * capK) * scale;
        float baseAlpha = (0.30F + 0.20F * (1.0F - capK)) * alphaScale;
        double invR = 1.0D / Math.max(1.0D, capR);
        for (int i = 0; i < n; i++) {
            float h1 = rnd(i, b.seed, 51);
            float h2 = rnd(i, b.seed, 52);
            float h3 = rnd(i, b.seed, 53);
            float h4 = rnd(i, b.seed, 54);
            float h5 = rnd(i, b.seed, 55);
            float h6 = rnd(i, b.seed, 56);
            float ang = (float) (h1 * Math.PI * 2.0D + t * 0.004D + (h2 - 0.5D) * 0.60D);
            boolean dome = h2 < 0.34F;
            boolean skirt = !dome && h6 > 0.80F;
            double rr = dome
                    ? capR * 0.58D * Math.sqrt(h3)
                    : capR * (0.52D + 0.48D * Math.sqrt(h3));
            double yo = (h4 - 0.5D) * capThick;
            if (dome) {
                yo += (1.0D - rr * invR) * capThick * 0.45D + capThick * 0.10D;
            }
            if (skirt) {
                // 裙摆：伞盖下方那圈薄云，半径略小、位置明显偏低
                rr = capR * (0.70D + 0.22D * h3);
                yo = -capThick * (0.55D + 0.35D * h4);
            }
            double px = b.x + Math.cos(ang) * rr + (h5 - 0.5D) * capR * 0.10D;
            double pz = b.z + Math.sin(ang) * rr + (h6 - 0.5D) * capR * 0.10D;
            double py = capY + yo;
            float size = (float) ((5.5D + 11.0D * capK) * scale * (0.65D + 0.65D * h3));
            float heat = (1.0F - 0.70F * capK)
                    * (yo < 0.0D ? 1.0F : 0.78F)
                    * (0.50F + 0.50F * (1.0F - (float) (rr * invR)));
            if (t > 130.0F) {
                heat *= 0.55F;
            }
            float alpha = baseAlpha * (0.75F + 0.25F * h4) * (dome ? 1.05F : 1.0F)
                    * (skirt ? 0.80F : 1.0F);
            burstColor(heat, 8, COLOR);
            IcbmPlumeFx.puff(vc, mat, cam, px, py, pz, size, h5, capK, dissolve(t), 8, heat,
                    COLOR[0], COLOR[1], COLOR[2], alpha, i, b.seed, compat);
        }
    }

    // ---------------------------------------------------------------- 工具

    /**
     * CPU 侧配色（光影兼容路径用；自研片元按同一端点重算）。
     * layer 7 火球 / 5 凝结尾 / 其余按「暖褐 → 冷灰」的核爆烟温度梯度。
     */
    private static void burstColor(float heat, int layer, float[] out) {
        float h = Mth.clamp(heat, 0.0F, 1.0F);
        if (layer == 5) {
            out[0] = 0.86F;
            out[1] = 0.90F;
            out[2] = 0.97F;
            return;
        }
        if (layer == 7) {
            out[0] = 1.00F;
            out[1] = 0.72F + 0.24F * h;
            out[2] = 0.28F + 0.62F * h;
            return;
        }
        float k = smoothstep(0.05F, 0.85F, h);
        out[0] = 0.30F + (0.80F - 0.30F) * k;
        out[1] = 0.28F + (0.68F - 0.28F) * k;
        out[2] = 0.27F + (0.55F - 0.27F) * k;
    }

    private static float smoothstep(float a, float b, float x) {
        float t = Mth.clamp((x - a) / (b - a), 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }

    private static int count(int base, int lod) {
        if (lod <= 0) {
            return base;
        }
        return Math.max(3, base / 2);
    }

    /** 确定性伪随机：同一烟团在每帧/每端得到一致形态。 */
    private static float rnd(int i, int seed, int salt) {
        int h = i * 0x9E3779B9 + seed * 0x85EBCA6B + salt * 0xC2B2AE35;
        h ^= h >>> 16;
        h *= 0x7FEB352D;
        h ^= h >>> 15;
        h *= 0x846CA68B;
        h ^= h >>> 16;
        return (h & 0x7FFFFFFF) / (float) Integer.MAX_VALUE;
    }

    private static final class Burst {
        final double x;
        final double y;
        final double z;
        final float radius;
        final int seed;
        int age;

        Burst(double x, double y, double z, float radius, int seed) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.radius = radius;
            this.seed = seed;
        }
    }

    private IcbmBurstFx() {
    }
}
