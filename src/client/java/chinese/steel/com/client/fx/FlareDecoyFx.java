package chinese.steel.com.client.fx;

import chinese.steel.com.entity.FlareDecoyEntity;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * <b>热诱弹的体积烟团 + 火星</b>（纯客户端，逐渲染帧模拟）。
 *
 * <p>主包用原版 {@code FLAME/SMOKE} 粒子：2D 方片、寿命短、不随气流膨胀，
 * 高速投放时只是一串离散小方块。这里换成 CPU 模拟的两层效果：
 *
 * <ul>
 *   <li><b>烟团</b>：每 60 ms 在诱饵当前位置生成一团，留在世界（不跟着弹走），
 *       半径 0.10 → 0.9 格线性膨胀、上浮、alpha 衰减；用
 *       {@link FlareRenderTypes#SMOKE} 排序半透明绘制；</li>
 *   <li><b>火星</b>：每秒约 30 颗，初速沿「弹体速度反向 + 随机扩散」，受重力与
 *       空气阻力；用加色 {@link FlareRenderTypes#GLOW} 绘制，寿命 0.35~0.65 s。</li>
 * </ul>
 *
 * <p>状态按实体 id 缓存，实体消失即清理；所有时间步长用 {@code System.nanoTime}
 * 实测（帧率无关）。每枚诱饵最多 {@value #SMOKE_MAX} 团烟、
 * {@value #SPARK_MAX} 颗火星，12 对连投时也不会把帧率打穿。
 */
public final class FlareDecoyFx {

    /** 烟团生成间隔（秒）。 */
    private static final float SMOKE_INTERVAL = 0.06F;
    /** 烟团寿命范围（秒）。 */
    private static final float SMOKE_LIFE_MIN = 1.25F;
    private static final float SMOKE_LIFE_MAX = 1.75F;
    /** 单枚诱饵的烟团/火星上限。 */
    private static final int SMOKE_MAX = 26;
    private static final int SPARK_MAX = 48;
    /** 火星生成率（颗/秒）与寿命范围（秒）。 */
    private static final float SPARK_RATE = 30.0F;
    private static final float SPARK_LIFE_MIN = 0.35F;
    private static final float SPARK_LIFE_MAX = 0.65F;
    /** 时间步长钳制（秒）：切维度/卡顿后不让粒子瞬移一大段。 */
    private static final float MAX_DT = 0.10F;

    private static final Map<Integer, Trail> TRAILS = new HashMap<>();

    public static void init() {
        WorldRenderEvents.AFTER_TRANSLUCENT.register(FlareDecoyFx::render);
    }

    private FlareDecoyFx() {
    }

    // ---------------------------------------------------------------- 渲染

    private static void render(WorldRenderContext ctx) {
        if (IcbmShaderCompat.isRenderingShadowPass()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        MultiBufferSource buffers = ctx.consumers();
        PoseStack pose = ctx.matrixStack();
        if (level == null || buffers == null || pose == null) {
            TRAILS.clear();
            return;
        }

        List<FlareDecoyEntity> flares = new ArrayList<>();
        Set<Integer> active = new HashSet<>();
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (e instanceof FlareDecoyEntity f && !f.isRemoved()) {
                flares.add(f);
                active.add(f.getId());
            }
        }
        if (flares.isEmpty()) {
            TRAILS.clear();
            return;
        }
        TRAILS.keySet().removeIf(id -> !active.contains(id));

        Camera camera = ctx.camera();
        Vec3 camPos = camera.getPosition();
        Vec3 left = new Vec3(camera.getLeftVector());
        Vec3 up = new Vec3(camera.getUpVector());
        float partial = ctx.tickDelta();
        long now = System.nanoTime();

        pose.pushPose();
        pose.translate(-camPos.x, -camPos.y, -camPos.z);
        Matrix4f mat = pose.last().pose();
        VertexConsumer smokeVc = buffers.getBuffer(FlareRenderTypes.SMOKE);
        VertexConsumer glowVc = buffers.getBuffer(FlareRenderTypes.GLOW);
        // 光影的 HDR + Bloom 会把加色火星放大成光斑，统一衰减（无光影为 1）
        float glowScale = IcbmShaderCompat.glowScale();

        for (FlareDecoyEntity flare : flares) {
            Trail tr = TRAILS.computeIfAbsent(flare.getId(), id -> new Trail());
            step(tr, flare, partial, now);

            for (Puff p : tr.puffs) {
                float k = Mth.clamp(p.age / p.life, 0.0F, 1.0F);
                float a = 0.42F * (float) Math.pow(1.0F - k, 1.4D)
                        * Mth.clamp(p.age / 0.05F, 0.0F, 1.0F);
                if (a <= 0.003F) {
                    continue;
                }
                float warm = Mth.clamp(1.0F - p.age / 0.45F, 0.0F, 1.0F);
                float size = p.size0 + p.age * 0.62F;
                // 烟体每帧取所在位置的世界光：夜景/穿云时烟自然变暗
                float ls = IcbmShaderCompat.smokeLightScale(level, p.x, p.y, p.z);
                quad(smokeVc, mat, left, up, p.x, p.y, p.z, size,
                        (0.70F + 0.26F * warm) * ls, (0.70F + 0.14F * warm) * ls,
                        0.72F * ls, a);
            }
            for (Spark s : tr.sparks) {
                float k = Mth.clamp(s.age / s.life, 0.0F, 1.0F);
                float a = (1.0F - k) * (1.0F - k);
                if (a <= 0.01F) {
                    continue;
                }
                float size = s.size0 * (1.0F - 0.6F * k);
                // 白热 → 金 → 暗红；光影下整体衰减防泛光过曝
                float r = 1.0F * glowScale;
                float g = Mth.lerp(k, 0.85F, 0.30F) * glowScale;
                float b = Mth.lerp(k, 0.55F, 0.08F) * glowScale;
                // 火星沿自身速度方向拉成短条（点状方片看起来像像素噪点）
                streak(glowVc, mat, left, camPos,
                        s.x, s.y, s.z, s.vx, s.vy, s.vz, size,
                        r, g, b, a);
            }
        }
        pose.popPose();
    }

    // ---------------------------------------------------------------- 模拟

    private static void step(Trail tr, FlareDecoyEntity flare, float partial, long now) {
        float dt = tr.lastNanos == 0L ? (1.0F / 60.0F) : (now - tr.lastNanos) / 1.0E9F;
        tr.lastNanos = now;
        if (!(dt > 0.0F) || !Float.isFinite(dt)) {
            dt = 1.0F / 60.0F;
        }
        dt = Math.min(dt, MAX_DT);

        double x = Mth.lerp(partial, flare.xo, flare.getX());
        double y = Mth.lerp(partial, flare.yo, flare.getY()) + 0.16D;
        double z = Mth.lerp(partial, flare.zo, flare.getZ());
        double vx = 0.0D;
        double vy = 0.0D;
        double vz = 0.0D;
        if (tr.hasPos && dt > 1.0E-4F) {
            vx = (x - tr.lastX) / dt;
            vy = (y - tr.lastY) / dt;
            vz = (z - tr.lastZ) / dt;
        }
        tr.hasPos = true;
        tr.lastX = x;
        tr.lastY = y;
        tr.lastZ = z;

        RandomSource random = tr.random;
        tr.smokeAcc += dt;
        while (tr.smokeAcc >= SMOKE_INTERVAL) {
            tr.smokeAcc -= SMOKE_INTERVAL;
            Puff p = new Puff();
            p.x = x + (random.nextDouble() - 0.5D) * 0.14D;
            p.y = y + (random.nextDouble() - 0.5D) * 0.14D;
            p.z = z + (random.nextDouble() - 0.5D) * 0.14D;
            // 烟团只继承很小一部分弹体速度，随后靠自身浮力上升 —— 于是会「留在身后」
            p.vx = -vx * 0.02D + (random.nextDouble() - 0.5D) * 0.14D;
            p.vy = -vy * 0.02D + 0.10D + random.nextDouble() * 0.08D;
            p.vz = -vz * 0.02D + (random.nextDouble() - 0.5D) * 0.14D;
            p.life = SMOKE_LIFE_MIN + random.nextFloat() * (SMOKE_LIFE_MAX - SMOKE_LIFE_MIN);
            p.size0 = 0.12F + random.nextFloat() * 0.08F;
            tr.puffs.add(p);
        }
        tr.sparkAcc += dt;
        float sparkStep = 1.0F / SPARK_RATE;
        while (tr.sparkAcc >= sparkStep) {
            tr.sparkAcc -= sparkStep;
            Spark s = new Spark();
            s.x = x;
            s.y = y;
            s.z = z;
            s.vx = -vx * 0.08D + (random.nextDouble() - 0.5D) * 0.8D;
            s.vy = -vy * 0.08D + (random.nextDouble() - 0.3D) * 0.8D;
            s.vz = -vz * 0.08D + (random.nextDouble() - 0.5D) * 0.8D;
            s.life = SPARK_LIFE_MIN + random.nextFloat() * (SPARK_LIFE_MAX - SPARK_LIFE_MIN);
            s.size0 = 0.050F + random.nextFloat() * 0.035F;
            tr.sparks.add(s);
        }

        Iterator<Puff> pi = tr.puffs.iterator();
        while (pi.hasNext()) {
            Puff p = pi.next();
            p.age += dt;
            if (p.age >= p.life) {
                pi.remove();
                continue;
            }
            p.x += p.vx * dt;
            p.y += p.vy * dt;
            p.z += p.vz * dt;
            p.vy += 0.05D * dt;       // 热烟上浮
            p.vx *= (1.0D - 0.8D * dt);   // 空气阻力
            p.vz *= (1.0D - 0.8D * dt);
        }
        Iterator<Spark> si = tr.sparks.iterator();
        while (si.hasNext()) {
            Spark s = si.next();
            s.age += dt;
            if (s.age >= s.life) {
                si.remove();
                continue;
            }
            s.x += s.vx * dt;
            s.y += s.vy * dt;
            s.z += s.vz * dt;
            s.vy -= 5.5D * dt;        // 重力
            float drag = (float) Math.exp(-1.8D * dt);
            s.vx *= drag;
            s.vz *= drag;
        }
        while (tr.puffs.size() > SMOKE_MAX) {
            tr.puffs.remove(0);
        }
        while (tr.sparks.size() > SPARK_MAX) {
            tr.sparks.remove(0);
        }
    }

    /** 相机朝向 quad（POSITION_COLOR_TEX）。 */
    private static void quad(VertexConsumer vc, Matrix4f mat, Vec3 left, Vec3 up,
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

    /** 沿速度方向拉长的火星短条（视平面内定向，避免点状方片）。 */
    private static void streak(VertexConsumer vc, Matrix4f mat, Vec3 left, Vec3 camPos,
                               double x, double y, double z,
                               double vx, double vy, double vz, float size,
                               float r, float g, float b, float a) {
        double wx = camPos.x - x;
        double wy = camPos.y - y;
        double wz = camPos.z - z;
        double wl = Math.sqrt(wx * wx + wy * wy + wz * wz);
        if (wl < 1.0E-4D) {
            wx = 0.0D;
            wy = 0.0D;
            wz = 1.0D;
            wl = 1.0D;
        }
        wx /= wl;
        wy /= wl;
        wz /= wl;

        double dot = vx * wx + vy * wy + vz * wz;
        double ax = vx - wx * dot;
        double ay = vy - wy * dot;
        double az = vz - wz * dot;
        double al = Math.sqrt(ax * ax + ay * ay + az * az);
        if (al < 1.0E-4D) {
            ax = left.x;
            ay = left.y;
            az = left.z;
            al = 1.0D;
        }
        ax /= al;
        ay /= al;
        az /= al;

        double bx = wy * az - wz * ay;
        double by = wz * ax - wx * az;
        double bz = wx * ay - wy * ax;
        double bl = Math.sqrt(bx * bx + by * by + bz * bz);
        if (bl < 1.0E-4D) {
            bx = 0.0D;
            by = 1.0D;
            bz = 0.0D;
            bl = 1.0D;
        }
        bx /= bl;
        by /= bl;
        bz /= bl;

        float hl = size * 3.0F;
        float hw = size * 0.85F;
        float lax = (float) (ax * hl);
        float lay = (float) (ay * hl);
        float laz = (float) (az * hl);
        float lbx = (float) (bx * hw);
        float lby = (float) (by * hw);
        float lbz = (float) (bz * hw);
        float px = (float) x;
        float py = (float) y;
        float pz = (float) z;
        // 面法线 = 轴向 × 横向：火星短条也朝向相机，光影下不会忽明忽暗。
        float nx = (float) (ay * bz - az * by);
        float ny = (float) (az * bx - ax * bz);
        float nz = (float) (ax * by - ay * bx);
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

        vc.vertex(mat, px - lax - lbx, py - lay - lby, pz - laz - lbz)
                .color(r, g, b, a).uv(0.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(mat, px + lax - lbx, py + lay - lby, pz + laz - lbz)
                .color(r, g, b, a).uv(1.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(mat, px + lax + lbx, py + lay + lby, pz + laz + lbz)
                .color(r, g, b, a).uv(1.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
        vc.vertex(mat, px - lax + lbx, py - lay + lby, pz - laz + lbz)
                .color(r, g, b, a).uv(0.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240).normal(nx, ny, nz).endVertex();
    }

    // ---------------------------------------------------------------- 状态

    private static final class Trail {
        final RandomSource random = RandomSource.create();
        long lastNanos;
        float smokeAcc;
        float sparkAcc;
        boolean hasPos;
        double lastX;
        double lastY;
        double lastZ;
        final List<Puff> puffs = new ArrayList<>();
        final List<Spark> sparks = new ArrayList<>();
    }

    private static final class Puff {
        double x;
        double y;
        double z;
        double vx;
        double vy;
        double vz;
        float age;
        float life;
        float size0;
    }

    private static final class Spark {
        double x;
        double y;
        double z;
        double vx;
        double vy;
        double vz;
        float age;
        float life;
        float size0;
    }
}
