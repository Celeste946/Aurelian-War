package chinese.steel.com.client.fx;

import chinese.steel.com.entity.tank.TankMgBulletEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;

/**
 * <b>12.7mm 并列机枪弹曳光</b>（纯客户端，无状态逐帧绘制）。
 *
 * <p>结构与 {@link CiwsBulletFx} 同构（弹丸是真实实体，曳光跟着每颗弹画，画面与
 * 服务端结算严格一致），差别只在配色与长度：机枪弹更细、更短、偏橙红，
 * 与近防炮的白热弹幕区分开。
 *
 * <h2>2026-12-06 两处调整</h2>
 * <ul>
 *   <li><b>移除头部发光</b>：原实现有三层头部高亮 —— {@code TracerStrip.beam} 内部
 *       的圆头 + 外圈光晕（{@link TracerStrip#headCap}），以及这里额外叠的一枚
 *       「弹头亮点」圆盘。前者的圆头本来是为盖住条带平头设计的，在这里读成了
 *       「轨迹前端的光点」，一并关掉（{@code cap = false}）。</li>
 *   <li><b>拖尾两端各延长 2 px</b>（{@link #STREAK_EXTEND_PX}）：光条宽度是屏幕
 *       空间的，所以「2 px」必须按弹头距离换算成世界长度，不能直接加到 {@code streak}。</li>
 * </ul>
 */
public final class TankMgBulletFx {

    /** 曳光长度系数：主光条长 = 弹速 × 该值（6 格/tick 出膛 ≈ 1.8 格）。 */
    private static final double STREAK_PER_SPEED = 0.30D;
    private static final double STREAK_MIN = 0.5D;
    private static final double STREAK_MAX = 2.4D;
    /** 最近可见距离（格）：出膛头两 tick 的弹就在炮口/镜头前，画出来是糊脸亮斑。 */
    private static final double NEAR_CULL_DIST = 3.5D;
    /** 出膛宽度渐入（tick）。 */
    private static final float STREAK_RAMP_TICKS = 2.0F;
    /** 远距离加长系数：远处的光条角尺寸太小，按观测距离补约 1% 的长度。 */
    private static final double STREAK_PER_DISTANCE = 0.010D;
    private static final double STREAK_FAR_MAX = 5.0D;
    /**
     * 拖尾两端各延长的屏幕像素（2026-12-06）。
     *
     * <p>光条宽度是屏幕空间恒定的，长度是世界空间的 —— 「延长 N px」只能在弹头
     * 所在距离上换算成世界长度（`N × 距离 × pxScale`）。两端各延长一次，
     * 所以整条曳光净增 {@code 2 × 2 = 4} px；只想净增 2 px 就把这个数改成 1.0。
     */
    private static final double STREAK_EXTEND_PX = 2.0D;

    public static void init() {
        WorldRenderEvents.AFTER_TRANSLUCENT.register(TankMgBulletFx::render);
    }

    private TankMgBulletFx() {
    }

    private static void render(WorldRenderContext ctx) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        MultiBufferSource buffers = ctx.consumers();
        PoseStack pose = ctx.matrixStack();
        if (level == null || buffers == null || pose == null) {
            return;
        }

        List<TankMgBulletEntity> bullets = new ArrayList<>();
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (e instanceof TankMgBulletEntity b && !b.isRemoved()) {
                bullets.add(b);
            }
        }
        if (bullets.isEmpty()) {
            return;
        }

        Camera camera = ctx.camera();
        Vec3 camPos = camera.getPosition();
        pose.pushPose();
        pose.translate(-camPos.x, -camPos.y, -camPos.z);
        Matrix4f mat = pose.last().pose();
        VertexConsumer vc = buffers.getBuffer(RenderType.debugQuads());
        float pxScale = pxToWorldScale();
        float partial = ctx.tickDelta();

        for (TankMgBulletEntity b : bullets) {
            // ⚠️ 位置与方向<b>只读本地解析弹道</b>，不读实体位置。
            // 实体位置每 updateInterval(=2) tick 才被服务端移动包写一次，而客户端
            // 又在自己的 tick 里积分 —— 两份位置源不同相，逐帧在 6 格量级上反复
            // 横跳，就是「曳光抽搐」。tracerHead() 的解析解与帧率、封包节拍都无关。
            if (!b.hasTracerAnchor()) {
                continue;
            }
            Vec3 vel = b.tracerVelocity(partial);
            double speed = vel.length();
            if (speed < 1.0E-4D) {
                continue;
            }
            Vec3 dir = vel.scale(1.0D / speed);
            Vec3 head = b.tracerHead(partial);
            if (head.distanceTo(camPos) < NEAR_CULL_DIST) {
                continue;
            }
            float ramp = Mth.clamp((b.tickCount + partial) / STREAK_RAMP_TICKS, 0.0F, 1.0F);
            double streak = Mth.clamp(speed * STREAK_PER_SPEED, STREAK_MIN, STREAK_MAX);
            streak = Math.min(streak + head.distanceTo(camPos) * STREAK_PER_DISTANCE,
                    STREAK_FAR_MAX);

            // ---- 拖尾两端各延长 STREAK_EXTEND_PX 个屏幕像素（2026-12-06）----
            // 光条的宽度是屏幕空间的，长度却是世界空间的；「延长 2 px」只能在
            // 弹头所在距离上换算：1 px 的世界尺寸 = 距离 × pxScale（与 band 里
            // pa/pb 同一套公式），两端各延长一次 ⇒ 整条光条净增 2 × 2 = 4 px。
            double extend = STREAK_EXTEND_PX * head.distanceTo(camPos) * pxScale;
            double totalLen = streak + extend * 2.0D;
            Vec3 tail = head.subtract(dir.scale(streak + extend));
            Vec3 front = head.add(dir.scale(extend));

            // 主曳光：橙红（与近防炮的暖黄 / AH-64 的橙区分）。
            // cap = false：<b>不画弹头圆头 + 光晕</b>，条带平头收口 —— 这就是
            // 原来的「轨迹前端光点」，2026-12-06 按要求移除。
            TracerStrip.beam(vc, mat, camPos, tail, front,
                    0.6F * ramp, 255, 150, 90, pxScale, false);
            // 白热内芯：弹头最近 35% 一段（同样不加圆帽，否则又会在前端聚成光点）
            Vec3 coreTail = front.subtract(dir.scale(totalLen * 0.35D));
            TracerStrip.beam(vc, mat, camPos, coreTail, front,
                    0.8F * ramp, 255, 226, 190, pxScale, false);
        }
        pose.popPose();
    }

    /** 每像素在 1 格距离上对应的世界尺寸（与 {@code CiwsBulletFx} 同式）。 */
    private static float pxToWorldScale() {
        Minecraft mc = Minecraft.getInstance();
        int fov = mc.options.fov().get();
        double height = Math.max(64.0D, mc.getWindow().getHeight());
        double focal = (height * 0.5D) / Math.tan(Math.toRadians(fov) * 0.5D);
        return (float) (1.0D / Math.max(1.0D, focal));
    }
}
