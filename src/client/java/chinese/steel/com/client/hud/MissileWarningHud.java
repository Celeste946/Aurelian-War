package chinese.steel.com.client.hud;

import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.AircraftMissileEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.J20Entity;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * <b>导弹来袭告警</b>（第三人称）：在所有飞机的第三人称视角里，为每一枚正在
 * 逼近本机的导弹画一个<b>目标指示框</b>（红色四角括号 + 白色读数）。
 *
 * <h2>为什么只做第三人称</h2>
 * 第一人称座舱已经有 RWR 表盘（{@link RwrHud}）和 HUD 告警；第三人称是
 * 玩家最容易丢失态势的视角，导弹从侧后方接近时既看不到弹体、也没有舱内仪表，
 * 所以只在第三人称补这层「看得见」的告警。
 *
 * <h2>怎么判定「敌袭」</h2>
 * 客户端拿不到 {@code AircraftMissileEntity} 的 owner / target（两者都只在服务端
 * 保存），因此用<b>运动学判据</b>近似：导弹在 {@value #MAX_RANGE} 格内、速度方向
 * 与「指向本机」的夹角小于约 70°（余弦 &gt; 0.34）。刚发射的己方导弹速度朝前、
 * 本机在弹尾后方，夹角接近 180°，天然被排除；只有真正朝本机飞的弹才会告警。
 *
 * <h2>版式</h2>
 * 2026-11-14 起统一为 {@link TargetDesignator} 的样式：白字 + 红括号，无底色、
 * 无整边框。四行读数与参考图一致 —— 名称（左上）、距离（右上）、速度（右下）、
 * 相对高度（左下），框下另有一个导弹轮廓图标。原先的「世界坐标 XYZ」一行随之
 * 移除：三个坐标不能直接换算成任何一个与机动相关的量，反而挤占读数位。
 *
 * <h2>位置</h2>
 * 屏幕内的导弹：框贴在弹体上方；屏幕外（但在相机前方）的导弹：框钳制到
 * 屏幕边缘；相机后方的导弹 {@link HudGfx#project} 返回 null，按相机基向量的
 * 左右/上下符号贴到对应边缘 —— 保证任何方向来袭都不会完全看不到。
 */
public final class MissileWarningHud {

    /** 告警距离上限（格）：覆盖 PL-15（224）与 AIM-54（400）的常用交战段。 */
    private static final double MAX_RANGE = 300.0D;
    /** 同时显示的最大数量（近距离优先），避免弹幕齐射铺满屏幕。 */
    private static final int MAX_MARKERS = 8;
    /** 导弹速度方向与「指向本机」的最小余弦（≈70° 锥）。 */
    private static final double APPROACH_COS = 0.34D;

    /** 基准视口宽度（与 {@link RadarHud} / {@link RwrHud} 同一口径）。 */
    private static final float BASE_VIEW_W = 960.0F;
    /** 括号半边基准尺寸（px，GUI Scale 2 下的观感）。 */
    private static final int BASE_HALF = 20;

    public static void register() {
        HudRenderCallback.EVENT.register(MissileWarningHud::render);
    }

    private static void render(GuiGraphics gg, float tickDelta) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.level == null || mc.options.hideGui || mc.screen != null) {
            return;
        }
        // 只在第三人称、且玩家正在驾驶/乘坐本模组的飞机时显示
        if (mc.options.getCameraType().isFirstPerson()) {
            return;
        }
        // 第三人称驾驶 J-20 / F-14：只保留 RDR / RWR，来袭导弹告警隐藏
        // （导弹威胁仍由 RWR 的 MISSILE 接触显示）。
        if (AircraftHud.thirdPersonFighterPilot()) {
            return;
        }
        Entity vehicle = player.getVehicle();
        if (!(vehicle instanceof AbstractAircraftEntity)
                && !(vehicle instanceof J20Entity)
                && !(vehicle instanceof F14Entity)
                && !(vehicle instanceof chinese.steel.com.entity.F22Entity)) {
            return;
        }
        Vec3 plane = vehicle.getBoundingBox().getCenter();

        List<AircraftMissileEntity> incoming = new ArrayList<>();
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (!(e instanceof AircraftMissileEntity missile) || missile.isRemoved()) {
                continue;
            }
            Vec3 toPlane = plane.subtract(missile.getBoundingBox().getCenter());
            double dist = toPlane.length();
            if (dist < 1.0E-4D || dist > MAX_RANGE) {
                continue;
            }
            Vec3 vel = missile.getDeltaMovement();
            double speed = vel.length();
            if (speed < 1.0E-4D) {
                continue;
            }
            // 速度方向 vs 指向本机方向：夹角越小越像「冲我来的」
            if (toPlane.dot(vel) / (dist * speed) < APPROACH_COS) {
                continue;
            }
            incoming.add(missile);
        }
        if (incoming.isEmpty()) {
            return;
        }
        incoming.sort(Comparator.comparingDouble(m -> m.distanceToSqr(vehicle)));

        int guiW = gg.guiWidth();
        int guiH = gg.guiHeight();
        float scale = Mth.clamp(guiW / BASE_VIEW_W, 0.80F, 1.20F);
        int half = Math.round(BASE_HALF * scale);
        int count = Math.min(incoming.size(), MAX_MARKERS);
        for (int i = 0; i < count; i++) {
            AircraftMissileEntity missile = incoming.get(i);
            String name = missile.getName().getString();
            Vec3 centre = missile.getBoundingBox().getCenter();
            double dist = plane.distanceTo(centre);
            double speed = missile.getDeltaMovement().length() * 20.0D;   // 格/tick → m/s
            double dy = centre.y - plane.y;

            // 投影点：屏幕内贴弹体上方，屏幕外钳制到边缘
            int[] anchor = screenAnchor(mc, centre, guiW, guiH);
            // 名称在框左上、读数在框右 —— 钳制必须按「整个标记的包围盒」算，
            // 只钳方框会让长机名或 "1234 m/s" 顶出屏幕。
            int left = TargetDesignator.leftExtent(mc, half, name) + 4;
            int right = TargetDesignator.rightExtent(mc, half, dist, speed) + 4;
            int cx = Mth.clamp(anchor[0], left, Math.max(left, guiW - right));
            int cy = Mth.clamp(anchor[1] - half - 10,
                    half + TargetDesignator.LABEL_UP,
                    Math.max(half + TargetDesignator.LABEL_UP,
                            guiH - half - TargetDesignator.LABEL_DOWN));
            TargetDesignator.draw(gg, mc, cx, cy, half, TargetDesignator.Kind.MISSILE,
                    name, dist, speed, dy, TargetDesignator.RED, 1.0F);
        }
    }

    /**
     * 导弹中心在屏幕上的锚点。
     *
     * <p>相机前方：直接投影（屏幕外也会返回越界坐标，由调用方钳制方框）。
     * 相机后方：{@link HudGfx#project} 返回 null，用相机基向量的左右/上下符号
     * 把锚点压到对应屏幕边缘，保证从背后接近的导弹也有告警。
     */
    private static int[] screenAnchor(Minecraft mc, Vec3 world, int guiW, int guiH) {
        int[] p = HudGfx.project(mc, world);
        if (p != null) {
            return p;
        }
        Camera cam = mc.gameRenderer.getMainCamera();
        Vec3 rel = world.subtract(cam.getPosition());
        Vec3 left = new Vec3(cam.getLeftVector());
        Vec3 up = new Vec3(cam.getUpVector());
        double sx = rel.dot(left);      // >0 = 屏幕左
        double sy = rel.dot(up);        // >0 = 屏幕上
        int margin = 20;
        if (Math.abs(sx) >= Math.abs(sy)) {
            return new int[]{sx > 0.0D ? margin : guiW - margin, guiH / 2};
        }
        return new int[]{guiW / 2, sy > 0.0D ? margin : guiH - margin};
    }

    private MissileWarningHud() {
    }
}
