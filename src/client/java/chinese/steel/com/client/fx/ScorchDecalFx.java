package chinese.steel.com.client.fx;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * <b>焦痕贴花</b>（弹着 / 地爆在命中面留下的黑色软斑）。
 *
 * <h2>为什么是非持久环形缓冲</h2>
 * 持久化要方块实体或世界保存数据，成本与风险都远高于收益；弹着本来就密集
 * （机炮 20 发/秒），旧痕迹被新痕迹覆盖是自然结果。这里用 64 格环形缓冲，
 * 每块 60 秒淡出，区块卸载/重进游戏即消失 —— 表现层不写世界数据。
 *
 * <h2>支撑方块消失就作废</h2>
 * 爆炸会炸掉地形，贴花不能悬空。每帧对每块贴花做一次方块查询（≤64 次，区块已加载时），
 * 支撑方块变成空气就立刻停用。
 *
 * <p>渲染：贴花层在粒子之前提交（先压暗表面，再让火花/尘土叠在上面）。
 */
public final class ScorchDecalFx {

    /** 环形缓冲容量。 */
    private static final int MAX = 64;
    /** 单块贴花寿命（tick）：60 秒。 */
    private static final float LIFE = 1200.0F;
    /** 末段淡出占比。 */
    private static final float FADE = 0.20F;
    /** 沿法线外推（格）：与 POLYGON_OFFSET 一起防 z-fighting。 */
    private static final double LIFT = 0.015D;

    private static final Decal[] DECALS = new Decal[MAX];
    private static int cursor;
    private static ClientLevel trackedLevel;

    private static final class Decal {
        double x;
        double y;
        double z;
        /** 贴面内的两条切向半轴（已含半径与随机旋转）。 */
        float ax;
        float ay;
        float az;
        float bx;
        float by;
        float bz;
        float nx;
        float ny;
        float nz;
        float age;
        float life = LIFE;
        float alpha;
        boolean active;
    }

    /**
     * 贴一块焦痕。
     *
     * @param radius 半径（格）
     * @param alpha  峰值不透明度（0..1）
     */
    public static void spawn(double x, double y, double z,
                             double nx, double ny, double nz,
                             float radius, float alpha) {
        if (radius <= 0.02F || alpha <= 0.01F) {
            return;
        }
        Vec3 n = new Vec3(nx, ny, nz);
        double len = n.length();
        if (len < 1.0E-4D) {
            return;
        }
        n = n.scale(1.0D / len);
        // 贴面内的正交基：与世界 Y 叉乘（法线接近竖直时换 X 轴），再随机旋转
        Vec3 ref = Math.abs(n.y) < 0.9D ? new Vec3(0.0D, 1.0D, 0.0D) : new Vec3(1.0D, 0.0D, 0.0D);
        Vec3 a = ref.cross(n).normalize();
        Vec3 b = n.cross(a).normalize();
        double rot = Minecraft.getInstance().level != null
                ? Minecraft.getInstance().level.random.nextDouble() * Math.PI * 2.0D
                : 0.0D;
        double cr = Math.cos(rot);
        double sr = Math.sin(rot);
        Vec3 ra = a.scale(cr).add(b.scale(sr));
        Vec3 rb = b.scale(cr).subtract(a.scale(sr));

        Decal d = DECALS[cursor];
        if (d == null) {
            d = new Decal();
            DECALS[cursor] = d;
        }
        cursor = (cursor + 1) % MAX;
        d.x = x + n.x * LIFT;
        d.y = y + n.y * LIFT;
        d.z = z + n.z * LIFT;
        d.ax = (float) (ra.x * radius);
        d.ay = (float) (ra.y * radius);
        d.az = (float) (ra.z * radius);
        d.bx = (float) (rb.x * radius);
        d.by = (float) (rb.y * radius);
        d.bz = (float) (rb.z * radius);
        d.nx = (float) n.x;
        d.ny = (float) n.y;
        d.nz = (float) n.z;
        d.age = 0.0F;
        d.life = LIFE;
        d.alpha = alpha;
        d.active = true;
    }

    /** 每帧推进寿命，并作废支撑方块已消失的贴花。 */
    public static void advance(float dt) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level != trackedLevel) {
            // 换维度 / 退服：贴花不跨世界保留
            clear();
            trackedLevel = level;
        }
        for (Decal d : DECALS) {
            if (d == null || !d.active) {
                continue;
            }
            d.age += dt;
            if (d.age >= d.life) {
                d.active = false;
                continue;
            }
            if (level != null) {
                BlockPos support = BlockPos.containing(
                        d.x - d.nx * 0.12D, d.y - d.ny * 0.12D, d.z - d.nz * 0.12D);
                if (level.hasChunk(support.getX() >> 4, support.getZ() >> 4)
                        && level.getBlockState(support).isAir()) {
                    d.active = false;
                }
            }
        }
    }

    /** 提交贴花批次（调用方保证与其他 RenderType 的 consumer 不同时持有）。 */
    public static void draw(WorldRenderContext ctx) {
        boolean any = false;
        for (Decal d : DECALS) {
            if (d != null && d.active) {
                any = true;
                break;
            }
        }
        if (!any) {
            return;
        }
        MultiBufferSource buffers = ctx.consumers();
        PoseStack pose = ctx.matrixStack();
        Camera camera = ctx.camera();
        if (buffers == null || pose == null || camera == null) {
            return;
        }
        Vec3 cam = camera.getPosition();
        pose.pushPose();
        pose.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f mat = pose.last().pose();
        VertexConsumer vc = buffers.getBuffer(WeaponFxRenderTypes.DECAL);
        for (Decal d : DECALS) {
            if (d == null || !d.active) {
                continue;
            }
            float t = d.age / d.life;
            float k = t > 1.0F - FADE ? (1.0F - t) / FADE : 1.0F;
            int a = Mth.clamp(Math.round(d.alpha * k * 255.0F), 0, 255);
            if (a <= 2) {
                continue;
            }
            float x = (float) d.x;
            float y = (float) d.y;
            float z = (float) d.z;
            // NEW_ENTITY：Position → Color → UV0 → UV1 → UV2 → Normal
            vc.vertex(mat, x - d.ax - d.bx, y - d.ay - d.by, z - d.az - d.bz)
                    .color(0, 0, 0, a).uv(0.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240)
                    .normal(d.nx, d.ny, d.nz).endVertex();
            vc.vertex(mat, x + d.ax - d.bx, y + d.ay - d.by, z + d.az - d.bz)
                    .color(0, 0, 0, a).uv(1.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240)
                    .normal(d.nx, d.ny, d.nz).endVertex();
            vc.vertex(mat, x + d.ax + d.bx, y + d.ay + d.by, z + d.az + d.bz)
                    .color(0, 0, 0, a).uv(1.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240)
                    .normal(d.nx, d.ny, d.nz).endVertex();
            vc.vertex(mat, x - d.ax + d.bx, y - d.ay + d.by, z - d.az + d.bz)
                    .color(0, 0, 0, a).uv(0.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240)
                    .normal(d.nx, d.ny, d.nz).endVertex();
        }
        pose.popPose();
    }

    /** 当前有效贴花数（诊断用）。 */
    public static int active() {
        int n = 0;
        for (Decal d : DECALS) {
            if (d != null && d.active) {
                n++;
            }
        }
        return n;
    }

    /** 全部作废（退服 / 换维度）。 */
    public static void clear() {
        for (Decal d : DECALS) {
            if (d != null) {
                d.active = false;
            }
        }
    }

    private ScorchDecalFx() {
    }
}
