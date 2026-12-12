package chinese.steel.com.client.fx;

import chinese.steel.com.entity.Ah64Entity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * <b>机炮曳光</b>（AH-64 直射弹道，按开火序号增量触发）。
 * 「一条曳光长什么样」在 {@link TracerStrip}（纯几何，可离线出图验证）。
 *
 * <h2>1130 近防炮已改为实体弹</h2>
 * Type-1130 现在出膛真实弹丸（{@code CiwsBulletEntity}，物理与解算器同式），
 * 曳光由 {@code CiwsBulletFx} 直接跟着弹画，画面与命中结算严格一致 ——
 * 旧的「按 {@code shotSeq} 重建抛物线 + 慢放 + 定格」管线已退役。
 *
 * <h2>为什么不用粒子</h2>
 * 原版粒子是贴图广告牌、寿命固定、无法做「一根逐渐变细的光束」。这里用自拼的
 * 顶点色条带（{@link RenderType#debugQuads}，POSITION_COLOR，无贴图、无深度写、
 * 半透明混合，深度测试仍在 —— 光束会被地形挡住，不会穿墙）。
 */
public final class IcbmTracerFx {

    /** AH-64 直射曳光寿命 / 炮口焰 / 命中火花（tick）。 */
    private static final int AH64_BEAM_LIFE = 4;
    private static final int FLASH_LIFE = 3;
    /** 只在玩家周围这个半径内生成（与炮台索敌半径同量级）。 */
    private static final double FX_RANGE = 110.0D;
    /** AH-64 机炮曳光的推算距离（格），与实体的射线射程一致。 */
    private static final double AH64_RANGE = 96.0D;

    /** AH-64 的直射曳光（保持原样，不参与弹道解算）。 */
    private static final List<Shot> SHOTS = new ArrayList<>();
    /** 每台 AH-64 上一次看到的开火序号（把同步序号增量还原成「打了几发」）。 */
    private static final Map<Integer, Integer> AH64_SEQ = new HashMap<>();

    // ---------------------------------------------------------------- tick

    /** 每客户端 tick：推进寿命（1130 实体弹曳光无状态，不需要 tick）。 */
    public static void tick(Minecraft mc) {
        if (!SHOTS.isEmpty()) {
            for (Shot s : SHOTS) {
                s.age++;
            }
            SHOTS.removeIf(s -> s.age > s.life);
        }
        Level level = mc.level;
        if (level == null || mc.player == null) {
            return;
        }
        AABB area = mc.player.getBoundingBox().inflate(FX_RANGE);
        tickAircraftGuns(mc, level, area);
    }

    /**
     * 直升机机炮：靠 {@code DATA_SHOT} 序号增量触发，不额外发包。
     *
     * <p>首次见到某台机体只记录基线（否则一进场就会补画一串历史弹道）；
     * 单 tick 增量上限 3 发，避免卡顿后一次性刷满屏。
     */
    private static void tickAircraftGuns(Minecraft mc, Level level, AABB area) {
        if (mc.player == null) {
            return;
        }
        Set<Integer> seen = new HashSet<>();
        for (Ah64Entity heli : level.getEntitiesOfClass(Ah64Entity.class, area)) {
            int id = heli.getId();
            seen.add(id);
            int seq = heli.shotSeq();
            Integer last = AH64_SEQ.put(id, seq);
            if (last == null || seq <= last) {
                continue;
            }
            int shots = Math.min(seq - last, 3);
            for (int i = 0; i < shots; i++) {
                spawnGunShot(level, heli);
            }
        }
        AH64_SEQ.keySet().removeIf(id -> !seen.contains(id));
    }

    /** 用同步的炮口位置 + 炮管方向本地推算一发机炮弹道。 */
    private static void spawnGunShot(Level level, Ah64Entity heli) {
        Vec3 from = heli.gunMuzzle();
        Vec3 dir = heli.gunDirectionWorld();
        Vec3 to = from.add(dir.scale(AH64_RANGE));
        BlockHitResult block = level.clip(new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, heli));
        if (block.getType() != HitResult.Type.MISS) {
            to = block.getLocation();
        }
        // 暖橙色弹道，和近防炮的黄白弹道区分开
        SHOTS.add(new Shot(from, to, AH64_BEAM_LIFE, 0, 255, 186, 88));
        SHOTS.add(new Shot(from, from, FLASH_LIFE, 1, 255, 236, 190));
        SHOTS.add(new Shot(to, to, FLASH_LIFE, 2, 255, 160, 70));
    }

    // ---------------------------------------------------------------- 渲染

    /** 世界渲染：把所有未过期的 AH-64 曳光画成顶点色条带。 */
    public static void render(WorldRenderContext ctx) {
        if (SHOTS.isEmpty()) {
            return;
        }
        MultiBufferSource buffers = ctx.consumers();
        if (buffers == null) {
            return;
        }
        Camera camera = ctx.camera();
        Vec3 camPos = camera.getPosition();
        PoseStack pose = ctx.matrixStack();
        pose.pushPose();
        pose.translate(-camPos.x, -camPos.y, -camPos.z);
        Matrix4f mat = pose.last().pose();
        VertexConsumer vc = buffers.getBuffer(RenderType.debugQuads());

        float pxScale = pxToWorldScale();
        for (Shot s : SHOTS) {
            float k = 1.0F - s.age / (float) s.life;
            if (s.kind == 0) {
                TracerStrip.beam(vc, mat, camPos, s.from, s.to, k, s.cr, s.cg, s.cb, pxScale);
            } else if (s.kind == 1) {
                TracerStrip.disc(vc, mat, camPos, s.from, 0.42D * k,
                        s.cr, s.cg, s.cb, (int) (235 * k));
            } else {
                TracerStrip.disc(vc, mat, camPos, s.to, 0.34D * k,
                        s.cr, s.cg, s.cb, (int) (210 * k));
            }
        }
        pose.popPose();
    }

    /**
     * 每像素在 1 格距离上对应的世界尺寸（= 1 / 屏幕焦距像素）。
     *
     * <p>曳光线宽是<b>屏幕空间</b>定的（3 px）：世界宽度 = 像素 × 距离 / 焦距，
     * 这样 8 格和 48 格看起来一样粗。焦距用「垂直 FOV + 帧缓冲高度」算，
     * FOV 特效（冲刺/望远镜）会让它略有偏差，线宽上完全看不出来。
     */
    private static float pxToWorldScale() {
        Minecraft mc = Minecraft.getInstance();
        int fov = mc.options.fov().get();
        double height = Math.max(64.0D, mc.getWindow().getHeight());
        double focal = (height * 0.5D) / Math.tan(Math.toRadians(fov) * 0.5D);
        return (float) (1.0D / Math.max(1.0D, focal));
    }

    // ---------------------------------------------------------------- 数据结构

    /** AH-64 的一条直射记录：kind 0=光束 1=炮口焰 2=命中火花。 */
    private static final class Shot {
        final Vec3 from;
        final Vec3 to;
        final int life;
        final int kind;
        final int cr;
        final int cg;
        final int cb;
        int age;

        Shot(Vec3 from, Vec3 to, int life, int kind, int cr, int cg, int cb) {
            this.from = from;
            this.to = to;
            this.life = life;
            this.kind = kind;
            this.cr = cr;
            this.cg = cg;
            this.cb = cb;
        }
    }

    private IcbmTracerFx() {
    }
}
