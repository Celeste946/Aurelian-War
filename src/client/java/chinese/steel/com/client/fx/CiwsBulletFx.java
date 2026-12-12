package chinese.steel.com.client.fx;

import chinese.steel.com.entity.CiwsBulletEntity;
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
 * <b>近防炮实体弹曳光</b>（Type-1130，纯客户端，无状态逐帧绘制）。
 *
 * <p>弹丸现在是真实实体（{@link CiwsBulletEntity}，物理两端各算一份），曳光直接
 * 跟着每颗弹画 —— 出膛带散布、脱靶擦着目标飞过、命中即消失，画面与结算严格
 * 一致（旧的「按开火序号重建抛物线慢放」已整体退役，见 {@code IcbmTracerFx}）。
 *
 * <p>每颗弹画三笔（{@link TracerStrip} 顶点色条带，{@code debugQuads}，深度测试
 * 在 —— 曳光会被地形挡住）：
 * <ol>
 *   <li><b>主曳光</b>：弹头身后一截暖黄光条，长度 ∝ 弹速（出膛 4.4 格/tick 最长，
 *       被阻力拖慢后收短）—— 一串弹头连起来就是近防炮标志性的泼弹幕；</li>
 *   <li><b>白热内芯</b>：弹头最近 40% 一段更亮更白，读出「弹头在哪」；</li>
 *   <li><b>弹头亮点</b>：一枚小圆盘标出弹头位置。</li>
 * </ol>
 * 炮口焰由 {@link MuzzleFlashFx} 在<b>炮口</b>生成（按 {@code shotSeq} 增量触发）；
 * 弹着特效由服务端发 {@code WeaponFxPayload} 事件、客户端 {@link ImpactFx} 按表面分档生成
 * （旧实现是服务端 {@code sendParticles}，只到 32 格内的玩家）。
 */
public final class CiwsBulletFx {

    /** 曳光长度系数：主光条长 = 弹速 × 该值（4.4 格/tick 出膛 ≈ 2.4 格）。 */
    private static final double STREAK_PER_SPEED = 0.55D;
    private static final double STREAK_MIN = 0.7D;
    private static final double STREAK_MAX = 3.2D;
    /**
     * 最近可见距离（格）：比这更近的弹不画。
     *
     * <p>卓越前线 {@code ProjectileEntityRenderer} 同款（{@code tickCount >= 2 || distance > 4}）：
     * 出膛头两 tick 的弹就在炮口/镜头前，画出来是一块糊脸的亮斑，还会挡住炮塔本身。
     */
    private static final double NEAR_CULL_DIST = 3.5D;
    /**
     * 出膛宽度渐入（tick）：弹丸从细到粗用 2 tick 过渡。
     *
     * <p>卓越前线 {@code width = min(tickCount * 0.15, 0.6)}：弹刚出膛时是细线，
     * 飞行一小段后才长成完整粗细 —— 直接满宽会出现「炮口瞬间弹出一条粗光棍」。
     */
    private static final float STREAK_RAMP_TICKS = 2.0F;
    /**
     * 远距离加长曳光的观测距离系数：世界长度固定时，远处的光条角尺寸太小
     * （200 格外 1.85 格 ≈ 半个像素点），读不出「一条曳光」—— 按观测距离补
     * 约 1.2% 的长度（200 格 ≈ +2.4 格），近处（<50 格）几乎不受影响。
     * 加长后总长钳到 {@link #STREAK_FAR_MAX}。
     */
    private static final double STREAK_PER_DISTANCE = 0.012D;
    private static final double STREAK_FAR_MAX = 6.0D;

    public static void init() {
        WorldRenderEvents.AFTER_TRANSLUCENT.register(CiwsBulletFx::render);
    }

    private CiwsBulletFx() {
    }

    private static void render(WorldRenderContext ctx) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        MultiBufferSource buffers = ctx.consumers();
        PoseStack pose = ctx.matrixStack();
        if (level == null || buffers == null || pose == null) {
            return;
        }

        List<CiwsBulletEntity> bullets = new ArrayList<>();
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (e instanceof CiwsBulletEntity b && !b.isRemoved()) {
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

        for (CiwsBulletEntity b : bullets) {
            Vec3 motion = b.getDeltaMovement();
            double speed = motion.length();
            if (speed < 1.0E-4D) {
                continue;
            }
            Vec3 dir = motion.scale(1.0D / speed);
            Vec3 head = new Vec3(
                    Mth.lerp(partial, b.xo, b.getX()),
                    Mth.lerp(partial, b.yo, b.getY()),
                    Mth.lerp(partial, b.zo, b.getZ()));
            // 近距离剔除：出膛头两 tick 的弹就在炮口/镜头前，画出来是一块糊脸亮斑
            if (head.distanceTo(camPos) < NEAR_CULL_DIST) {
                continue;
            }
            // 出膛宽度渐入：0 → 2 tick 从细线长到满宽，避免炮口突然弹出粗光棍
            float ramp = Mth.clamp((b.tickCount + partial) / STREAK_RAMP_TICKS, 0.0F, 1.0F);
            double streak = Mth.clamp(speed * STREAK_PER_SPEED, STREAK_MIN, STREAK_MAX);
            // 远距离可读性：按观测距离加长曳光（远处角尺寸太小读不出光条）
            streak = Math.min(streak + head.distanceTo(camPos) * STREAK_PER_DISTANCE,
                    STREAK_FAR_MAX);
            Vec3 tail = head.subtract(dir.scale(streak));

            // 主曳光：暖黄（与 AH-64 的橙 255/186/88 区分，近防炮更白热）
            TracerStrip.beam(vc, mat, camPos, tail, head, 0.85F * ramp, 255, 214, 140, pxScale);
            // 白热内芯：弹头最近 40% 一段
            Vec3 coreTail = head.subtract(dir.scale(streak * 0.4D));
            TracerStrip.beam(vc, mat, camPos, coreTail, head, 1.0F * ramp, 255, 245, 220, pxScale);
            // 弹头亮点
            TracerStrip.disc(vc, mat, camPos, head, 0.09D * ramp, 255, 250, 230, 255,
                    (int) (90 * ramp));
            // 炮口焰不在这里画：旧实现是「出膛 3 tick 内在弹头位置叠一枚圆盘」，
            // 4.4 格/tick 下它跟着弹头飞出 13 格 —— 炮口从来没有闪光。
            // 现在由 MuzzleFlashFx 按 shotSeq 增量在**炮口**生成（锥焰 + 星芒 + 炮口烟）。
        }
        pose.popPose();
    }

    /**
     * 每像素在 1 格距离上对应的世界尺寸（与 {@code IcbmTracerFx} 同式）：
     * 曳光线宽按屏幕像素定义，世界宽度 = 像素 × 距离 / 焦距。
     */
    private static float pxToWorldScale() {
        Minecraft mc = Minecraft.getInstance();
        int fov = mc.options.fov().get();
        double height = Math.max(64.0D, mc.getWindow().getHeight());
        double focal = (height * 0.5D) / Math.tan(Math.toRadians(fov) * 0.5D);
        return (float) (1.0D / Math.max(1.0D, focal));
    }
}
