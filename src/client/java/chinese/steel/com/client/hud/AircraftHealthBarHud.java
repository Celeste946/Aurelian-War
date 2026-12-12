package chinese.steel.com.client.hud;

import chinese.steel.com.client.camera.AircraftCameraConfig;
import chinese.steel.com.client.camera.JetFovController;
import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.TelLauncherEntity;
import chinese.steel.com.entity.Type1130Entity;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;

/**
 * <b>实体头顶血条 HUD</b> —— 主包 {@code chinese-steel}
 * {@code EntityHealthBarHud} 的 1:1 复刻（2026-11-06）。
 *
 * <p>逐位对齐：显示半径 64 格、锚点上提 12px、距离参考 512 格、局部几何
 * （40.5/2.0/41.5/3.0/40.0/1.5）、底色 {@code 0x80000000}、白色边框与填充、
 * 距离缩放 {@code (30/fov)*0.9*clamp((512-d)/512, 0.4, 1)}、指数平滑
 * τ=0.06s、逐实体弱引用状态与 id 复用防护、远先近后排序、6 次矩形绘制顺序。
 *
 * <p><b>架构适配</b>（扩展包无主包自研 GL 管线）：
 * <ul>
 *   <li>投影 {@code F16bHudProjection.worldToScreen} → {@link HudGfx#project}
 *       （同一套「相机基向量 + 垂直 FOV」算法，返回屏幕像素坐标）；</li>
 *   <li>{@code F16bUiRenderer.rect} → {@link GuiGraphics#fill}（坐标四舍五入到整数像素）；</li>
 *   <li>显示对象换成扩展包载具：J-20 / AH-64 / B-2 / TEL / 1130 近防炮；
 *       血量来自各实体的 {@code health()} / {@code getHealth()} 与 {@code MAX_HEALTH}；</li>
 *   <li>「驾驶飞机时不显示」保持同一语义（扩展包两类航空器基类）。</li>
 * </ul>
 */
public final class AircraftHealthBarHud {

    /** 显示半径（方块）。主包同值。 */
    private static final double SHOW_RANGE = 64.0D;
    /** 锚点相对屏幕投影点的上提量（像素）。主包同值。 */
    private static final float ANCHOR_LIFT_PX = 12.0F;
    /** 距离缩放参考视距（方块）。主包同值。 */
    private static final double DIST_REF = 512.0D;

    /** 血条局部几何（像素），与主包常量逐条对应。 */
    private static final float BG_HALF_W = 40.5F;
    private static final float BG_HALF_H = 2.0F;
    private static final float CAP_HALF_W = 41.5F;
    private static final float FRAME_HALF_H = 3.0F;
    private static final float FILL_HALF_W = 40.0F;
    private static final float FILL_HALF_H = 1.5F;

    /** 50% 黑底。 */
    private static final int BG_COLOR = 0x80000000;
    /** 白框 + 白填充。 */
    private static final int BAR_COLOR = 0xFFFFFFFF;

    /** 指数平滑时间常数（秒），主包标定值。 */
    private static final float SMOOTH_TAU = 0.06F;
    private static long lastFrameNanos;

    /** 每个实体一份平滑状态（按 entityId 索引）。 */
    private static final class Smooth {
        float x;
        float y;
        boolean primed;
        /** 弱引用实体：防止实体销毁后 id 被复用、新实体继承旧坐标。 */
        java.lang.ref.WeakReference<Entity> owner = new java.lang.ref.WeakReference<>(null);
    }

    private static final java.util.Map<Integer, Smooth> SMOOTH = new java.util.HashMap<>();

    private AircraftHealthBarHud() {
    }

    public static void register() {
        HudRenderCallback.EVENT.register(AircraftHealthBarHud::render);
    }

    private static void render(GuiGraphics gg, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null || mc.options.hideGui) {
            return;
        }
        // 驾驶飞机时不显示（与主包同语义：此时玩家有自己的平显）
        Entity riding = player.getVehicle();
        if (riding instanceof J20Entity || riding instanceof AbstractAircraftEntity
                || riding instanceof chinese.steel.com.entity.F22Entity) {
            return;
        }

        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        double rangeSqr = SHOW_RANGE * SHOW_RANGE;

        // 帧级 dt（帧率无关的指数平滑）
        final long now = System.nanoTime();
        float dt = lastFrameNanos == 0L ? 1.0F / 60.0F : (now - lastFrameNanos) / 1.0E9F;
        if (dt <= 0.0F || dt > 0.5F) {
            dt = 1.0F / 60.0F;
        }
        lastFrameNanos = now;
        final float k = 1.0F - (float) Math.exp(-dt / SMOOTH_TAU);

        List<Entity> visible = new ArrayList<>();
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (isWatched(e) && !e.isRemoved()
                    && e.distanceToSqr(cam.x, cam.y, cam.z) <= rangeSqr) {
                visible.add(e);
            }
        }

        // 清理已不可见实体的平滑状态，防止 Map 无限增长
        for (Iterator<Integer> it = SMOOTH.keySet().iterator(); it.hasNext(); ) {
            int id = it.next();
            if (!isStillVisible(id, visible)) {
                it.remove();
            }
        }
        if (visible.isEmpty()) {
            return;
        }
        // 远的先画、近的后画
        visible.sort(Comparator.comparingDouble(
                (Entity e) -> -e.distanceToSqr(cam.x, cam.y, cam.z)));

        // 与 HudGfx.project 同理：用实际渲染 FOV，否则高速 FOV 扩张时血条会被放大
        double baseFov = mc.options.fov().get();
        double effectiveFov = AircraftCameraConfig.speedFov()
                ? JetFovController.SHARED.apply(baseFov) : baseFov;
        float distScale = (float) (30.0D / Math.max(1.0D, effectiveFov) * 0.9D);

        for (Entity e : visible) {
            Vec3 anchor = new Vec3(
                    Mth.lerp(partialTick, e.xo, e.getX()),
                    Mth.lerp(partialTick, e.yo, e.getY()) + e.getBbHeight() + 0.5D,
                    Mth.lerp(partialTick, e.zo, e.getZ()));
            int[] p = HudGfx.project(mc, anchor);
            if (p == null) {
                continue;   // 相机后方 / 出屏
            }
            double dist = Math.sqrt(e.distanceToSqr(cam.x, cam.y, cam.z));
            float s = distScale * (float) Mth.clamp((DIST_REF - dist) / DIST_REF, 0.4D, 1.0D);

            Smooth sm = SMOOTH.computeIfAbsent(e.getId(), key -> new Smooth());
            boolean sameEntity = sm.owner.get() == e;
            if (!sm.primed || !sameEntity) {
                sm.x = p[0];
                sm.y = p[1];
                sm.primed = true;
                sm.owner = new java.lang.ref.WeakReference<>(e);
            } else {
                sm.x = Mth.lerp(k, sm.x, (float) p[0]);
                sm.y = Mth.lerp(k, sm.y, (float) p[1]);
            }
            drawBar(gg, sm.x, sm.y - ANCHOR_LIFT_PX, s, healthRatio(e));
        }
    }

    private static boolean isStillVisible(int id, List<Entity> visible) {
        for (Entity e : visible) {
            if (e.getId() == id) {
                return true;
            }
        }
        return false;
    }

    /** 主包画 F16bEntity / 96 式 / RIM-116；扩展包对应 J-20 / 航空器 / TEL / 1130。 */
    private static boolean isWatched(Entity e) {
        if (!(e instanceof J20Entity)
                && !(e instanceof chinese.steel.com.entity.F22Entity)
                && !(e instanceof AbstractAircraftEntity)
                && !(e instanceof TelLauncherEntity)
                && !(e instanceof Type1130Entity)) {
            return false;
        }
        // 血量归零 = 燃烧残骸：不再画 0% 头顶血条，把画面让给火焰粒子
        return healthRatio(e) > 0.0F;
    }

    private static float healthRatio(Entity e) {
        if (e instanceof J20Entity jet) {
            return Mth.clamp(jet.getHealth() / J20Entity.MAX_HEALTH, 0.0F, 1.0F);
        }
        if (e instanceof chinese.steel.com.entity.F22Entity raptor) {
            return Mth.clamp(raptor.getHealth() / chinese.steel.com.entity.F22Entity.MAX_HEALTH,
                    0.0F, 1.0F);
        }
        if (e instanceof AbstractAircraftEntity air) {
            return Mth.clamp(air.health() / Math.max(1.0F, air.maxHealth()), 0.0F, 1.0F);
        }
        if (e instanceof TelLauncherEntity tel) {
            return Mth.clamp(tel.health() / TelLauncherEntity.MAX_HEALTH, 0.0F, 1.0F);
        }
        Type1130Entity aa = (Type1130Entity) e;
        return Mth.clamp(aa.health() / Type1130Entity.MAX_HEALTH, 0.0F, 1.0F);
    }

    /**
     * 与主包 {@code drawBar} 的 6 次矩形一一对应：
     * 底色 → 左端帽 → 上边 → 下边 → 右端帽 → 按比例的白色填充。
     */
    private static void drawBar(GuiGraphics gg, float cx, float cy, float s, float ratio) {
        int bgL = Math.round(cx - BG_HALF_W * s);
        int bgR = Math.round(cx + BG_HALF_W * s);
        int bgT = Math.round(cy - BG_HALF_H * s);
        int bgB = Math.round(cy + BG_HALF_H * s);
        int fT = Math.round(cy - FRAME_HALF_H * s);
        int fB = Math.round(cy + FRAME_HALF_H * s);
        int capL = Math.round(cx - CAP_HALF_W * s);
        int capR = Math.round(cx + CAP_HALF_W * s);

        gg.fill(bgL, bgT, bgR, bgB, BG_COLOR);
        gg.fill(capL, fT, bgL, fB, BAR_COLOR);              // 左端帽
        gg.fill(bgL, fT, bgR, bgT, BAR_COLOR);              // 上边
        gg.fill(bgL, bgB, bgR, fB, BAR_COLOR);              // 下边
        gg.fill(bgR, fT, capR, fB, BAR_COLOR);              // 右端帽
        float fillW = FILL_HALF_W * 2.0F * ratio * s;
        if (fillW > 0.0F) {
            int fl = Math.round(cx - FILL_HALF_W * s);
            int ft = Math.round(cy - FILL_HALF_H * s);
            int fb = Math.round(cy + FILL_HALF_H * s);
            gg.fill(fl, ft, fl + Math.round(fillW), fb, BAR_COLOR);
        }
    }
}
