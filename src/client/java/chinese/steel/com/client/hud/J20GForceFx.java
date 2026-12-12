package chinese.steel.com.client.hud;

import chinese.steel.com.client.camera.AircraftCameraConfig;
import chinese.steel.com.client.camera.JetFovController;
import chinese.steel.com.entity.J20Entity;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.player.Player;

/**
 * <b>J-20 大过载屏幕暗角</b>（G-LOC 前兆的视觉提示，纯客户端 HUD）。
 *
 * <p>强度直接取 {@link JetFovController#gExcess()}（2.5G 开始、6.5G 满值），
 * 与 FOV 压缩、镜头下沉共享同一份平滑状态 —— 三者同时出现、同时消失，
 * 不会出现「视野先收、暗角后到」的割裂。
 *
 * <h2>为什么用四边渐变而不是贴图</h2>
 * 径向暗角需要一张 512² 的贴图 + 动态纹理上传（还要处理 {@code GL_UNPACK_*}
 * 状态），而飞行中只需要「边缘压暗」这一层语义。这里用上下两条
 * {@link GuiGraphics#fillGradient} + 左右各 20 条竖向色带拼出近似的径向衰减，
 * 零资产、零纹理绑定，分辨率无关。
 *
 * <p>只在第一人称驾驶 J-20 时绘制：第三人称追尾视角不需要削弱屏幕边缘的态势感知。
 */
public final class J20GForceFx {

    /** 上下渐变的带高（屏高占比）。 */
    private static final float TOP_BAND = 0.22F;
    /** 左右渐变的带宽（屏宽占比）。 */
    private static final float SIDE_BAND = 0.16F;
    /** 左右两侧的色带条数（越多越平滑，20 条已看不出台阶）。 */
    private static final int SIDE_STRIPS = 20;

    public static void register() {
        HudRenderCallback.EVENT.register(J20GForceFx::render);
    }

    private static void render(GuiGraphics gg, float tickDelta) {
        if (!AircraftCameraConfig.gForceEffect()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.options.hideGui || mc.screen != null
                || !mc.options.getCameraType().isFirstPerson()) {
            return;
        }
        net.minecraft.world.entity.Entity root = player.getRootVehicle();
        boolean j20 = root instanceof J20Entity jet && !jet.isRemoved()
                && jet.getControllingPassenger() == player;
        boolean f22 = root instanceof chinese.steel.com.entity.F22Entity raptor
                && !raptor.isRemoved()
                && raptor.getControllingPassenger() == player;
        if (!j20 && !f22) {
            return;
        }
        float k = JetFovController.SHARED.gExcess();
        if (k <= 0.01F) {
            return;
        }

        int w = gg.guiWidth();
        int h = gg.guiHeight();
        int maxAlpha = Math.round(k * 255.0F * JetFovController.G_VIGNETTE);
        if (maxAlpha <= 0) {
            return;
        }
        int clear = 0x00000000;

        // 上下：整条水平渐变
        int topH = Math.max(1, (int) (h * TOP_BAND));
        gg.fillGradient(0, 0, w, topH, (maxAlpha << 24), clear);
        gg.fillGradient(0, h - topH, w, h, clear, (maxAlpha << 24));

        // 左右：竖向色带，透明度按 (1-t)² 衰减
        int sideW = Math.max(1, (int) (w * SIDE_BAND));
        int stripW = Math.max(1, sideW / SIDE_STRIPS);
        for (int i = 0; i < SIDE_STRIPS; i++) {
            float t = 1.0F - (i + 1.0F) / SIDE_STRIPS;
            int a = Math.round(maxAlpha * t * t);
            if (a <= 0) {
                continue;
            }
            int x0 = i * stripW;
            int x1 = Math.min(sideW, x0 + stripW);
            gg.fill(x0, 0, x1, h, (a << 24));
            gg.fill(w - x1, 0, w - x0, h, (a << 24));
        }
    }

    private J20GForceFx() {
    }
}
