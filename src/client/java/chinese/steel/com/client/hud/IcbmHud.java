package chinese.steel.com.client.hud;

import chinese.steel.com.entity.TelLauncherEntity;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;

/**
 * 发射车 HUD：只保留左下角的冷却 CD 小条。
 *
 * 旧版整块面板（状态机 / 筒体角 / 装填 / 目标 / 车况 / 操作提示）已按用户要求移除，
 * 只保留冷却信息：装填倒计时（含进度条）> 发射自检倒计时 > 就绪常显。纯客户端绘制，
 * 数据全部来自同步字段（不额外发包）。
 */
public final class IcbmHud {

    /** 小条底色：比旧面板更淡的半透明黑，压得住字又不抢视线。 */
    private static final int BG = 0x66000000;
    private static final int TEXT = 0xFFE8E8E8;
    private static final int ACCENT = 0xFF7FBF6A;
    private static final int WARN = 0xFFE0B050;
    private static final int BAR_BG = 0xFF20261F;

    private static final int W = 96;
    private static final int H = 16;

    public static void register() {
        HudRenderCallback.EVENT.register(IcbmHud::render);
    }

    private static void render(GuiGraphics gg, float tickDelta) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui || mc.screen != null) {
            return;
        }
        if (!(mc.player.getVehicle() instanceof TelLauncherEntity tel)) {
            return;
        }

        int x = 10;
        int y = gg.guiHeight() - H - 10;
        gg.fill(x, y, x + W, y + H, BG);

        String text;
        int color;
        float progress = -1.0F;
        int reload = tel.reloadTicks();
        if (reload > 0) {
            text = String.format("装填 %.1fs", reload / 20.0F);
            color = WARN;
            progress = 1.0F - reload / (float) TelLauncherEntity.RELOAD_TICKS;
        } else if (tel.countdown() > 0) {
            text = String.format("自检 %ds", Mth.ceil(tel.countdown() / 20.0F));
            color = WARN;
        } else {
            text = "就绪";
            color = ACCENT;
        }
        gg.drawString(mc.font, text, x + 6, y + 4, color, false);

        // 装填进度：CD 底部 2px 细条，就绪/自检时不画（自检总长未同步，无进度可画）
        if (progress >= 0.0F) {
            int barY = y + H - 3;
            gg.fill(x + 1, barY, x + W - 1, barY + 2, BAR_BG);
            gg.fill(x + 1, barY, x + 1 + (int) ((W - 2) * progress), barY + 2, color);
        }
    }

    private IcbmHud() {
    }
}
