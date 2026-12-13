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
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 载具残骸燃烧烟（着色器版，2026-12-12 重写）：从「围着实体算的循环 billboard」改成世界空间里真正有状态的烟团。
 *
 * 旧实现为什么不像烟
 * 每个烟团的位置是「实体当前位置 + 循环相位 × 固定柱高」，实体一移动整根烟柱跟着平移 —— 下坠的残骸身后没有拖尾，烟像被拴在机体上的一根杆子；而且烟团起点均匀撒在一个
 * 水平椭圆里，没有「从哪烧起来就从哪冒」的对应关系。
 *
 * 现在的烟团
 * - 发射点锚在模型空间的机身中线与翼根上，随残骸姿态翻滚；脱离后完全留在世界坐标里 → 下坠的残骸会拉出一条斜的烟迹。
 * - 继承一小部分机体速度（很快被空气吃掉），所以烟迹沿航迹有厚度而不是一条细线。
 * - 上升速度随年龄松弛（底部冲得快、越高越慢），水平速度向「风 × 高度切变」松弛 → 烟柱先竖直上升、再被风压弯，而不是一根斜线。
 * - 叠加两路不同频率的横向摆动（湍流），尺寸按 √年龄 膨胀，密度按燃烧相位走（余烬段更浓）。
 *
 * 与火焰的分工
 * {@link WreckFireFx} 画贴着机身的几团火；本类画火上方翻腾上升的烟。两者共用同一套「渲染阶段分流」（无光影 AFTER_TRANSLUCENT / 光影 END 直绘），但混合方式不同：火用加法（发光），
 * 烟用 alpha（遮挡）。烟团按离相机由远到近排序后再画，alpha 叠加的层次才正确。
 *
 * LOD
 * 与火焰同三档：&lt;64 格 9 团/秒（上限 56 团）、64~160 格 5 团/秒（上限 30 团）、160~320 格 2.5 团/秒（上限 14 团）；&gt;320 格不发射。机体高速运动时额外加密布点，保证拖尾连续。
 */
public final class WreckSmokeFx {

    /** 最大绘制距离（格）。 */
    private static final double MAX_DIST = 320.0D;
    /** 全质量绘制的残骸数量上限（与火焰同一口径）。 */
    private static final int MAX_FULL = 4;
    /** 全局烟团硬上限：超出后不再发射，已有烟团自然消散。 */
    private static final int MAX_PUFFS = 280;

    /** 固定风（世界系，格/秒）。 */
    private static final float WIND_X = 1.05F;
    private static final float WIND_Z = 0.40F;
    /** 风速从 25% 线性涨到 100% 所需的高度（格）。 */
    private static final float WIND_SHEAR_HEIGHT = 10.0F;
    /** 烟团出生 / 老化后的目标上升速度（格/秒）。 */
    private static final float RISE_BIRTH = 2.3F;
    private static final float RISE_OLD = 0.9F;
    /** 上升速度向目标松弛的速率（1/秒）。 */
    private static final float RISE_RELAX = 1.6F;
    /** 水平速度向风松弛的速率（1/秒）：继承来的机体速度由此被空气吃掉。 */
    private static final float WIND_RELAX = 2.4F;
    /** 湍流摆动幅度（格/秒）。 */
    private static final float WOBBLE = 0.35F;
    /** 烟团继承机体速度的比例。 */
    private static final float INHERIT = 0.25F;
    /** 发射时相对机体速度的额外加密系数（团/秒 每 格/秒）。 */
    private static final float SPEED_EMIT = 0.16F;
    /** 单帧最多补算的时间（秒）。 */
    private static final float MAX_DT = 0.1F;

    private static final List<Puff> PUFFS = new ArrayList<>();
    private static final Map<Entity, Emitter> EMITTERS = new WeakHashMap<>();
    private static final List<Entity> WRECKS = new ArrayList<>();

    /** 光影直绘路径的提交缓冲（渲染线程独占）。 */
    private static final MultiBufferSource.BufferSource POST_BUFFERS =
            MultiBufferSource.immediate(new BufferBuilder(16384));

    private static final Quaternionf SCRATCH_Q = new Quaternionf();
    private static final Vector3f SCRATCH_V = new Vector3f();

    /** 上一帧的世界时间（秒）：时间基与帧率无关。 */
    private static float lastTime = -1.0F;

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

    /** 一团烟的运行态（世界空间）。 */
    private static final class Puff {
        double x;
        double y;
        double z;
        float vx;
        float vy;
        float vz;
        /** 出生高度：风切变按「离出生点多高」算。 */
        double y0;
        float age;
        float life;
        float size0;
        float size1;
        float seed;
        float density;
        /** 离相机的距离平方（排序用，每帧刷新）。 */
        double dist2;
        Emitter owner;
    }

    /** 一架残骸的发射器状态（弱键：实体被移除后自动回收）。 */
    private static final class Emitter {
        float acc;
        int live;
        int seq;
        boolean hasLast;
        double lastX;
        double lastY;
        double lastZ;
        /** 机体速度估计（格/秒），用于加密布点与速度继承。 */
        float vx;
        float vy;
        float vz;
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
            PUFFS.clear();
            EMITTERS.clear();
            lastTime = -1.0F;
            return;
        }
        Vec3 cam = camera.getPosition();
        float partial = ctx.tickDelta();
        float timeSec = (level.getGameTime() + partial) / 20.0F;
        float dt = lastTime < 0.0F ? 0.0F : timeSec - lastTime;
        lastTime = timeSec;
        if (dt < 0.0F) {
            // 世界重载 / 时间回拨：丢弃旧烟团重新开始
            PUFFS.clear();
            EMITTERS.clear();
            dt = 0.0F;
        }
        dt = Math.min(dt, MAX_DT);

        // ---- 发射：每架残骸按自己的 LOD 速率往世界里放烟团 ----
        WRECKS.clear();
        for (Entity e : ClientEntityIndex.all()) {
            if (e.isRemoved() || !WreckFx.isWrecked(e)) {
                continue;
            }
            double d2 = e.distanceToSqr(cam.x, cam.y, cam.z);
            if (d2 > MAX_DIST * MAX_DIST) {
                continue;
            }
            WRECKS.add(e);
        }
        if (dt > 0.0F) {
            for (int i = 0; i < WRECKS.size(); i++) {
                Entity e = WRECKS.get(i);
                double dist = Math.sqrt(e.distanceToSqr(cam.x, cam.y, cam.z));
                int lod = dist < 64.0D ? 0 : dist < 160.0D ? 1 : 2;
                if (i >= MAX_FULL) {
                    lod = Math.min(2, lod + 1);
                }
                emit(e, level, partial, dt, lod);
            }
        }

        // ---- 推进 + 清理 ----
        for (int i = PUFFS.size() - 1; i >= 0; i--) {
            Puff p = PUFFS.get(i);
            p.age += dt;
            if (p.age >= p.life) {
                if (p.owner != null) {
                    p.owner.live--;
                }
                PUFFS.remove(i);
                continue;
            }
            if (dt > 0.0F) {
                advance(p, dt);
            }
            p.dist2 = dist2(p, cam);
        }
        if (PUFFS.isEmpty()) {
            return;
        }
        // alpha 混合必须由远到近画
        PUFFS.sort(Comparator.comparingDouble((Puff p) -> p.dist2).reversed());

        Uniform time = shader.getUniform("Time");
        if (time != null) {
            time.set(timeSec);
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
        double cull = (MAX_DIST + 48.0D) * (MAX_DIST + 48.0D);
        for (int i = 0; i < PUFFS.size(); i++) {
            Puff p = PUFFS.get(i);
            if (p.dist2 > cull) {
                continue;
            }
            float k = p.age / p.life;
            float size = Mth.lerp(p.size0, p.size1, (float) Math.sqrt(k));
            puff(vc, mat, p.x, p.y, p.z, size, p.seed, k, p.density, left, up);
        }
        pose.popPose();

        if (post) {
            POST_BUFFERS.endBatch();
        }
    }

    /** 一架残骸本帧的发射。 */
    private static void emit(Entity e, ClientLevel level, float partial, float dt, int lod) {
        Emitter em = EMITTERS.computeIfAbsent(e, k -> new Emitter());
        double ex = Mth.lerp(partial, e.xo, e.getX());
        double ey = Mth.lerp(partial, e.yo, e.getY());
        double ez = Mth.lerp(partial, e.zo, e.getZ());
        if (em.hasLast) {
            float vx = (float) ((ex - em.lastX) / dt);
            float vy = (float) ((ey - em.lastY) / dt);
            float vz = (float) ((ez - em.lastZ) / dt);
            if (Math.abs(vx) + Math.abs(vy) + Math.abs(vz) < 200.0F) {
                em.vx = vx;
                em.vy = vy;
                em.vz = vz;
            }
        }
        em.lastX = ex;
        em.lastY = ey;
        em.lastZ = ez;
        em.hasLast = true;

        int cap = lod == 0 ? 56 : lod == 1 ? 30 : 14;
        float rate = lod == 0 ? 9.0F : lod == 1 ? 5.0F : 2.5F;
        float speed = (float) Math.sqrt(em.vx * em.vx + em.vy * em.vy + em.vz * em.vz);
        rate += Math.min(8.0F, speed * SPEED_EMIT);
        if (em.live >= cap || PUFFS.size() >= MAX_PUFFS) {
            return;
        }
        em.acc += rate * dt;

        WreckShell.Extents ext = WreckShell.extents(e);
        float progress = WreckShell.progress(e);
        float total = Math.max(1.0F, WreckFx.burnTicks(e) / 20.0F);
        float grow = Mth.clamp(progress * total / 2.0F, 0.0F, 1.0F);
        // 余烬段（65% 之后）火收小、烟更浓；末段 12% 淡出
        float ember = Mth.clamp((progress - 0.65F) / 0.25F, 0.0F, 1.0F);
        float density = Mth.clamp(0.58F + 0.34F * ember
                - 0.45F * Mth.clamp((progress - 0.88F) / 0.12F, 0.0F, 1.0F), 0.0F, 1.0F);
        float scale = e instanceof Ah64Entity && !(e instanceof Mh60Entity)
                ? (float) Ah64Entity.MODEL_SCALE : 1.0F;
        Quaternionf rot = WreckShell.orientation(e, partial, SCRATCH_Q);
        float bodyY = ext.bottom() + (ext.top() - ext.bottom()) * 0.45F;
        int id = e.getId();

        int n = 0;
        while (em.acc >= 1.0F && n < 4) {
            em.acc -= 1.0F;
            n++;
            int seed = id * 5279 + (++em.seq) * 23497;
            float r1 = hash01(seed + 17);
            float r2 = hash01(seed + 43);
            float r3 = hash01(seed + 89);
            float r4 = hash01(seed + 131);
            float r5 = hash01(seed + 179);

            // 锚点：六成落在机身中线、四成落在两翼翼根（模型空间），再按残骸姿态转到世界系
            float mx;
            if (r1 < 0.60F) {
                mx = (r2 - 0.5F) * ext.halfSpan() * 0.24F;
            } else {
                mx = (r2 < 0.5F ? -1.0F : 1.0F) * ext.halfSpan() * (0.22F + 0.30F * r3);
            }
            float mz = (-0.50F + 1.25F * r4) * ext.halfLen() * 0.80F;
            Vector3f p = rot.transform(SCRATCH_V.set(mx * scale, bodyY * scale, mz * scale));

            Puff puff = new Puff();
            puff.x = ex + p.x;
            puff.y = ey + p.y;
            puff.z = ez + p.z;
            puff.y0 = puff.y;
            puff.vx = em.vx * INHERIT;
            puff.vy = Math.max(em.vy, 0.0F) * INHERIT + RISE_BIRTH * (0.80F + 0.40F * r5);
            puff.vz = em.vz * INHERIT;
            puff.life = (lod == 0 ? 6.2F : lod == 1 ? 5.4F : 4.4F) + 2.3F * r5;
            puff.size0 = (0.75F + ext.halfSpan() * 0.07F) * (0.85F + 0.40F * r3) * (0.50F + 0.50F * grow);
            puff.size1 = puff.size0 * (3.4F + 1.0F * r4);
            puff.seed = r1;
            puff.density = density;
            puff.owner = em;
            em.live++;
            PUFFS.add(puff);
        }
    }

    /** 一团烟的推进：浮力松弛 + 风切变 + 湍流摆动。 */
    private static void advance(Puff p, float dt) {
        float k = p.age / p.life;
        float rise = RISE_BIRTH + (RISE_OLD - RISE_BIRTH) * k;
        p.vy += (rise - p.vy) * (1.0F - (float) Math.exp(-RISE_RELAX * dt));

        float shear = 0.25F + 0.75F * Mth.clamp((float) (p.y - p.y0) / WIND_SHEAR_HEIGHT, 0.0F, 1.0F);
        float relax = 1.0F - (float) Math.exp(-WIND_RELAX * dt);
        p.vx += (WIND_X * shear - p.vx) * relax;
        p.vz += (WIND_Z * shear - p.vz) * relax;

        p.x += (p.vx + Mth.sin(p.age * 1.9F + p.seed * 41.0F) * WOBBLE) * dt;
        p.z += (p.vz + Mth.cos(p.age * 1.5F + p.seed * 57.0F) * WOBBLE) * dt;
        p.y += p.vy * dt;
    }

    private static double dist2(Puff p, Vec3 cam) {
        double dx = p.x - cam.x;
        double dy = p.y - cam.y;
        double dz = p.z - cam.z;
        return dx * dx + dy * dy + dz * dz;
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
