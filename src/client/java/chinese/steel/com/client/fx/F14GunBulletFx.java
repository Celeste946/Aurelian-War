package chinese.steel.com.client.fx;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;

/**
 * <b>F-14 机炮曳光</b>（纯客户端：内存里的弹道状态 + 逐帧顶点色光条）。
 *
 * <p>与 {@link CiwsBulletFx} 的差异（都是「子弹」，但视觉需求不同）：
 * <ul>
 *   <li><b>光条长得多</b>：机炮 1200 发/分、弹速 24 格/tick，60 fps 下每帧
 *       前进 8 格 —— 光条必须 ≥ 8 格才连得成线（近防炮弹速只有 4.4 格/tick，
 *       1.85 格的光条就够）；</li>
 *   <li><b>饱和黄</b>：RGB(255,222,39) 取自卓越前线 {@code IBulletProperties}
 *       的曳光默认色，与近防炮的暖黄（255/214/140）区分；</li>
 *   <li><b>炮口焰在炮口</b>：由 {@link MuzzleFlashFx} 在 {@link #spawn} 里贴着出膛点生成
 *       （锥焰 + 侧向星芒 + 炮口烟），不再是「跟着弹头飞 48 格的一枚圆盘」。</li>
 * </ul>
 *
 * <p>每颗弹画两笔（{@link TracerStrip} 顶点色条带，{@code debugQuads}，
 * 深度测试在 —— 曳光会被地形挡住）：主曳光 / 白热内芯。
 * 弹头最前端不画任何发光圆盘（2026-12-04 按要求移除）。
 *
 * <h2>为什么不跟实体走（两条 2026-11-15 实机反馈的根因）</h2>
 * <ol>
 *   <li><b>不能画服务端同步弹</b>：24 格/tick 下，{@code updateInterval=2} 的
 *       绝对传送包每 2 tick 把客户端自积分的弹丸拽回最多 48 格 —— 曳光在空中
 *       反复回跳、断成错位短条（「持续颠簸」）。</li>
 *   <li><b>也不能把视觉弹做成客户端实体</b>：实体的 section 归属由
 *       {@code EntityInLevelCallback.onMove} 维护，飞出发射时所在区块的
 *       entity-ticking 范围（渲染距离边界）后就不再 {@code tick()} ——
 *       寿命计时/重力/消失全部停摆，曳光会<b>永久钉在天空里</b>
 *       （「过一段距离就卡住」）。</li>
 * </ol>
 * 因此曳光状态完全放在本类的 {@link #TRACERS} 列表里：只依赖客户端 tick，
 * 与区块加载/实体同步无关。弹道形状与服务端 {@code F14GunBulletEntity} 同一份
 * 运动学（初速 24、重力 0.05、寿命 40 tick），但<b>不参与任何结算</b>。
 *
 * <p>来源两条：驾驶员 {@code F14ControlHandler} 逐 tick 本地预测（零延迟）；
 * 附近玩家收到服务端 {@code F14GunFirePayload} 开火事件后复制一颗。
 */
public final class F14GunBulletFx {

    /** 重力（格/tick²）：与服务端 {@code F14GunBulletEntity.GRAVITY} 一致。 */
    private static final double GRAVITY = 0.05D;
    /** 寿命（tick）：与服务端一致，40 tick × 24 格/tick = 960 格。 */
    private static final int MAX_LIFE = 40;
    /** 渲染半径（格）：与服务端弹的 {@code clientTrackingRange(16)} = 256 格一致。 */
    private static final double RENDER_DIST = 256.0D;

    /**
     * 曳光长度系数：<b>1.0 = 恰好覆盖「上一 tick → 本 tick」的位移</b>
     * （24 格/tick × 1.0 = 24 格）。这是第一人称能看到弹道的关键，不是美术参数。
     *
     * <h2>为什么必须 ≥ 1 tick 的位移</h2>
     * 机炮沿视线方向射击，所有平行于视线的弹道在屏幕上<b>收敛到同一个消失点</b>：
     * 26 格与 960 格处的弹丸在屏幕上的位置只差几个像素。单帧内弹丸跳过 24 格
     * （60 fps 下 8 格/帧），若曳光短于这个步长，屏幕上就只剩中线上几个互相
     * 重叠的点 —— 第一人称「什么都看不到」；第三人称相机在机后 8-12 格，
     * 弹道在屏幕上是有明显张角的斜线，所以同一份参数在第三人称反而正常。
     *
     * <p>取 1.0 后，每颗弹的尾端正好落在它上一 tick 的位置：最年轻的一颗画出
     * 「炮口 → 弹头」的完整出膛段（炮口离相机约 5.5 格，屏幕上 ≈130 px 的长光带），
     * 后续每颗接续自己的 24 格段 —— 视觉上是从机头射出的锥形弹幕。
     */
    private static final double STREAK_PER_SPEED = 1.0D;
    /** 距离线性补偿（很小的量，减缓远处退化成点）。 */
    private static final double STREAK_PER_DISTANCE = 0.002D;
    /** 世界长度上限（格）：极端距离下的保险丝。 */
    private static final double STREAK_WORLD_MAX = 64.0D;

    /** 全部曳光（客户端线程独占，不随区块加载/实体同步变化）。 */
    private static final List<Tracer> TRACERS = new ArrayList<>();
    /** 当前所属世界：换维度/退服时整体清空，避免残留曳光带到下一局。 */
    private static ClientLevel tracedLevel;

    /** 一颗纯视觉曳光弹：只有位置/速度/年龄，没有任何世界交互。 */
    private static final class Tracer {
        double x;
        double y;
        double z;
        /** 上一 tick 位置（渲染插值基准）。 */
        double xo;
        double yo;
        double zo;
        double vx;
        double vy;
        double vz;
        int age;
    }

    public static void init() {
        // END：驾驶员预测弹在 START_CLIENT_TICK 生成，本 tick 末统一推进一次，
        // 第一帧就能画出「炮口 → 24 格」的出膛段。
        ClientTickEvents.END_CLIENT_TICK.register(F14GunBulletFx::tick);
        WorldRenderEvents.AFTER_TRANSLUCENT.register(F14GunBulletFx::render);
    }

    private F14GunBulletFx() {
    }

    /**
     * 生成一颗曳光（驾驶员预测 / 收到开火事件）。
     *
     * @param origin     出膛点（世界坐标）
     * @param dir        出膛方向（已含散布，单位向量）
     * @param muzzleSpeed 初速（格/tick），与服务端弹一致
     */
    public static void spawn(Vec3 origin, Vec3 dir, double muzzleSpeed) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        // 炮口焰：驾驶员预测弹与附近玩家的开火事件都走这里，位置永远是炮口本身
        // （旧实现是在弹头位置叠一枚圆盘，24 格/tick 下它跟着弹头飞出 48 格）。
        MuzzleFlashFx.spawn(origin.x, origin.y, origin.z, dir.x, dir.y, dir.z, 1.0F);
        Tracer t = new Tracer();
        t.x = t.xo = origin.x;
        t.y = t.yo = origin.y;
        t.z = t.zo = origin.z;
        t.vx = dir.x * muzzleSpeed;
        t.vy = dir.y * muzzleSpeed;
        t.vz = dir.z * muzzleSpeed;
        TRACERS.add(t);
    }

    /** 每 tick 推进所有曳光：重力 / 方块裁剪 / 寿命。 */
    private static void tick(Minecraft mc) {
        if (mc.level != tracedLevel) {
            TRACERS.clear();
            tracedLevel = mc.level;
        }
        if (TRACERS.isEmpty() || mc.level == null || mc.player == null) {
            return;
        }
        for (int i = TRACERS.size() - 1; i >= 0; i--) {
            Tracer t = TRACERS.get(i);
            t.xo = t.x;
            t.yo = t.y;
            t.zo = t.z;
            if (++t.age > MAX_LIFE) {
                TRACERS.remove(i);
                continue;
            }
            Vec3 from = new Vec3(t.x, t.y, t.z);
            Vec3 to = from.add(t.vx, t.vy, t.vz);
            // 方块/水面裁剪：曳光撞地形要熄灭（不喷粒子、不判实体、不扣血）。
            // ⭐ 熄灭点同时**本地预测一次弹着**（零延迟反馈）：服务端随后会把同一发子弹的
            //    弹着事件发过来，ImpactFx 内部按「1.2 格 / 8 tick」去重，不会叠成双份。
            //    Fluid.ANY 与服务端 F14GunBulletEntity 一致（入水即熄，出水花）。
            BlockHitResult hit = mc.level.clip(new ClipContext(from, to,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, mc.player));
            if (hit.getType() != HitResult.Type.MISS) {
                Vec3 at = hit.getLocation();
                Vec3 n = new Vec3(hit.getDirection().getStepX(),
                        hit.getDirection().getStepY(), hit.getDirection().getStepZ());
                byte surface = chinese.steel.com.entity.ImpactSurface.of(
                        mc.level.getBlockState(hit.getBlockPos()));
                ImpactFx.spawnLocal(at.x, at.y, at.z, n.x, n.y, n.z, surface, 1.0F);
                TRACERS.remove(i);
                continue;
            }
            t.x = to.x;
            t.y = to.y;
            t.z = to.z;
            t.vy -= GRAVITY;
        }
    }

    private static void render(WorldRenderContext ctx) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        MultiBufferSource buffers = ctx.consumers();
        PoseStack pose = ctx.matrixStack();
        if (level == null || buffers == null || pose == null || TRACERS.isEmpty()) {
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

        for (Tracer t : TRACERS) {
            Vec3 motion = new Vec3(t.vx, t.vy, t.vz);
            double speed = motion.length();
            if (speed < 1.0E-4D) {
                continue;
            }
            Vec3 dir = motion.scale(1.0D / speed);
            Vec3 head = new Vec3(
                    Mth.lerp(partial, t.xo, t.x),
                    Mth.lerp(partial, t.yo, t.y),
                    Mth.lerp(partial, t.zo, t.z));
            double depth = head.distanceTo(camPos);
            if (depth > RENDER_DIST) {
                continue;
            }

            // 曳光长度 = 弹速 × 1 tick（覆盖上一 tick 的位移），带轻微距离补偿。
            // ⚠️ 尾端必须钳制：出膛那一 tick 的弹头就在炮口（离相机 ~5.5 格），
            // 24 格曳光的尾端会落到<b>相机后方</b> —— billboard 顶点一旦越过近平面
            // 四边形就会翻折，第一人称表现为「屏幕被一块黄色大三角形盖住」。
            // 两个上限：距相机 0.8 格（近平面余量）、弹头深度的 75%（出膛段张角别盖住 HUD）。
            double maxStreak = Math.min(depth - 0.8D, depth * 0.75D);
            double streak = Math.min(
                    Math.min(speed * STREAK_PER_SPEED + depth * STREAK_PER_DISTANCE,
                            STREAK_WORLD_MAX),
                    maxStreak);
            if (streak <= 1.0E-3D) {
                continue;
            }
            Vec3 tail = head.subtract(dir.scale(streak));

            // 主曳光：饱和黄 —— RGB(255,222,39) 取自卓越前线
            // IBulletProperties 的曳光默认色（DEFAULT_R/G/B）。
            // 线宽 3 px：第一人称下曳光只有 37 px 长（沿视线被压缩），
            // 1.2 px 的细线在 1080p 上几乎看不见 —— 近防炮用 0.85 px 是因为
            // 它的光条长 4 倍以上，宽度靠长度补偿。
            TracerStrip.beam(vc, mat, camPos, tail, head, 3.0F, 255, 222, 39, pxScale);
            // 淡黄白内芯：弹头最近 40% 一段
            Vec3 coreTail = head.subtract(dir.scale(streak * 0.4D));
            TracerStrip.beam(vc, mat, camPos, coreTail, head, 3.6F, 255, 246, 180, pxScale);
            // 弹头最前端不画发光圆盘（2026-12-04 按要求移除；旧实现会叠一枚
            // "最小屏幕直径"补偿的亮斑，即玩家看到的轨迹前端光点）。
            // 出膛闪光也不在这里画：旧实现是「age ≤ 2 时在弹头位置叠一枚圆盘」，
            // 24 格/tick 下它跟着弹头飞出 48 格 —— 炮口从来没有闪光。
            // 现在由 MuzzleFlashFx 在 spawn() 里贴着炮口生成。
        }
        pose.popPose();
    }

    /**
     * 每像素在 1 格距离上对应的世界尺寸（与 {@code CiwsBulletFx} 同式）。
     *
     * <p>⚠️ 2026-11-15：FOV 必须用<b>有效渲染 FOV</b>，不能直接读 {@code options.fov()}
     * —— 驾驶 F-14 时 {@code GameRenderer.getFov} 被速度感应 FOV（巡航 70 / 加力 86）
     * 与机炮右键缩放（×0.45）改写，曳光条宽/弹头亮点/炮口焰盘全部按
     * {@code 像素 ÷ 焦距} 反算，焦距错了视觉元素就按倍率缩水（缩放时细 2.2 倍，
     * 恰好是「开炮时看不到弹道」观感的放大器）。与 {@code HudGfx.project} 同式。
     */
    private static float pxToWorldScale() {
        Minecraft mc = Minecraft.getInstance();
        double baseFov = mc.options.fov().get();
        double fov = chinese.steel.com.client.camera.AircraftCameraConfig.speedFov()
                ? chinese.steel.com.client.camera.JetFovController.SHARED.apply(baseFov)
                : baseFov;
        fov *= chinese.steel.com.client.weapon.ZoomController.factor();
        double height = Math.max(64.0D, mc.getWindow().getHeight());
        double focal = (height * 0.5D) / Math.tan(Math.toRadians(fov) * 0.5D);
        return (float) (1.0D / Math.max(1.0D, focal));
    }
}
