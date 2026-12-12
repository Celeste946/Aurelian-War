package chinese.steel.com.client.hud;

import chinese.steel.com.entity.AircraftService;
import chinese.steel.com.entity.TelLauncherEntity;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * <b>燃油 / 电量条</b>：外观与屏幕左下角的 {@link VehicleStatusBarHud}（HULL 血条）
 * 完全同一套版式 —— 70px 细条、6px 高、50% 黑底、绿色描边、按阈值变绿/琥珀/红，
 * 标签在条上方 11px、无阴影。
 *
 * <p>位置：
 * <ul>
 *   <li>飞机：叠在 HULL 血条正上方（HULL 在 guiHeight−14，PWR 在 −36，FUEL 在 −58）；</li>
 *   <li>TEL：叠在其左下角主面板（252×124，底边距 10）正上方。</li>
 * </ul>
 * 不再单独画大黑面板，避免与血条/HULL 区域的风格割裂。
 */
public final class VehicleResourceHud {

    /** 以下颜色与 {@link VehicleStatusBarHud} / 主包 hudBar 逐位一致。 */
    private static final int GREEN = 0xFF3CFF6E;
    private static final int GREEN_DIM = 0xB42BD45A;
    private static final int AMBER = 0xFFFFC24D;
    private static final int RED = 0xFFFF5A5A;
    private static final int BAR_BG = 0x66000000;

    /** 与血条同宽同高，保证上下对齐。 */
    private static final int BX = 8;
    private static final int BW = 70;
    private static final int BAR_H = 6;
    /** IcbmHud 左下主面板的高度与底边距（见该类常量）。 */
    private static final int TEL_PANEL_H = 124;
    private static final int TEL_PANEL_MARGIN = 10;

    private VehicleResourceHud() {
    }

    public static void register() {
        HudRenderCallback.EVENT.register(VehicleResourceHud::render);
    }

    private static void render(GuiGraphics gg, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.options.hideGui || mc.screen != null) {
            return;
        }
        // 第三人称驾驶 J-20 / F-14：只保留 RDR / RWR，FUEL / PWR 条隐藏。
        if (AircraftHud.thirdPersonFighterPilot()) {
            return;
        }
        Entity vehicle = player.getVehicle();
        if (!(vehicle instanceof AircraftService service)) {
            return;
        }

        int h = gg.guiHeight();
        int x = BX;
        int fuelY;
        int powerY;
        if (vehicle instanceof TelLauncherEntity) {
            // TEL 的左下角主面板占住 H−134…H−10，资源条叠在面板正上方
            x = TEL_PANEL_MARGIN;
            int panelTop = h - TEL_PANEL_H - TEL_PANEL_MARGIN;
            fuelY = panelTop - 44;
            powerY = panelTop - 22;
        } else {
            // 与 HULL 血条同一列：HULL 在 H−14，PWR 在 H−36，FUEL 在 H−58
            fuelY = h - 58;
            powerY = h - 36;
        }

        bar(gg, mc, x, fuelY, "FUEL", service.serviceFuel(), service.serviceMaxFuel());
        bar(gg, mc, x, powerY, "PWR", service.serviceEnergy(), service.serviceMaxEnergy());
    }

    /** 与 {@link VehicleStatusBarHud} 的 hudBar + 标签版式逐位一致。 */
    private static void bar(GuiGraphics gg, Minecraft mc, int x, int y,
                            String label, int value, int maximum) {
        float ratio = maximum <= 0 ? 0.0F
                : Mth.clamp(value / (float) maximum, 0.0F, 1.0F);
        int color = ratio > 0.6F ? GREEN : (ratio > 0.3F ? AMBER : RED);
        gg.fill(x, y, x + BW, y + BAR_H, BAR_BG);
        gg.fill(x, y, x + Math.round(BW * ratio), y + BAR_H, color);
        HudGfx.frame(gg, x - 1, y - 1, BW + 2, BAR_H + 2, GREEN_DIM);
        gg.drawString(mc.font, String.format("%s %d%%", label, Math.round(ratio * 100.0F)),
                x, y - 11, color, false);
    }
}
