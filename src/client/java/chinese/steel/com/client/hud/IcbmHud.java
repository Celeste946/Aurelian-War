package chinese.steel.com.client.hud;

import chinese.steel.com.entity.TelLauncherEntity;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * 发射车 HUD：状态机 / 筒体角 / 装填 / 目标 / 车况 / 操作提示。
 *
 * <p>纯客户端绘制，数据全部来自同步字段（不额外发包）。面板固定左下角，
 * 避开原版血条/饥饿条与快捷栏。
 */
public final class IcbmHud {

    private static final int BG = 0xB4121712;
    private static final int TEXT = 0xFFE8E8E8;
    private static final int DIM = 0xFF9AA89A;
    private static final int ACCENT = 0xFF7FBF6A;
    private static final int WARN = 0xFFE0B050;
    private static final int DANGER = 0xFFE06050;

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

        int w = 252;
        int h = 124;
        int x = 10;
        int y = gg.guiHeight() - h - 10;

        // 无边框：只保留半透明底板。面板本身已经压在左下角边缘，
        // 再加 1px 描边会和原版血条/快捷栏的边线抢视线（用户要求移除边框）。
        gg.fill(x, y, x + w, y + h, BG);

        // ---- 标题 + 状态 ----
        TelLauncherEntity.State st = tel.state();
        String stateText;
        int stateColor;
        switch (st) {
            case IDLE -> {
                stateText = "待机";
                stateColor = ACCENT;
            }
            case PREPARE -> {
                stateText = "起竖中";
                stateColor = WARN;
            }
            case READY -> {
                stateText = tel.countdown() > 0 ? "自检中" : "待发射";
                stateColor = tel.countdown() > 0 ? WARN : ACCENT;
            }
            case LAUNCH -> {
                stateText = "发射";
                stateColor = DANGER;
            }
            case RETRACT -> {
                stateText = "回平";
                stateColor = WARN;
            }
            default -> {
                stateText = "故障";
                stateColor = DANGER;
            }
        }
        gg.drawString(mc.font, "洲际导弹车", x + 8, y + 7, TEXT, false);
        int sw = mc.font.width(stateText);
        gg.drawString(mc.font, stateText, x + w - 10 - sw, y + 7, stateColor, false);

        // ---- 筒体角 ----
        float tube = tel.tubeProgress(1.0F);
        gg.drawString(mc.font, "筒体", x + 8, y + 24, DIM, false);
        int barX = x + 40;
        int barW = 96;
        gg.fill(barX, y + 25, barX + barW, y + 31, 0xFF20261F);
        gg.fill(barX, y + 25, barX + (int) (barW * tube), y + 31,
                tube >= 0.999F ? ACCENT : WARN);
        gg.drawString(mc.font, String.format("%d°", Math.round(90.0F * tube)),
                barX + barW + 6, y + 24, TEXT, false);

        // ---- 装填 ----
        int reload = tel.reloadTicks();
        String reloadText = reload > 0 ? String.format("%.0fs", reload / 20.0F) : "就绪";
        gg.drawString(mc.font, "装填", x + 8, y + 40, DIM, false);
        gg.drawString(mc.font, reloadText, x + 40, y + 40,
                reload > 0 ? WARN : ACCENT, false);
        // 弹位型号（装填什么型号 → 打什么型号）：空弹位用红色提示，避免「按了没反应」
        ItemStack missile = tel.loadedMissile();
        int slotNo = tel.selectedSlot() + 1;
        String loadName = missile.isEmpty() ? slotNo + " 号弹位空"
                : missile.getCount() > 1
                ? slotNo + " 号 " + missile.getHoverName().getString() + " ×" + missile.getCount()
                : slotNo + " 号 " + missile.getHoverName().getString();
        int nameMax = 74;
        if (mc.font.width(loadName) > nameMax) {
            loadName = mc.font.plainSubstrByWidth(loadName, nameMax - 6) + "…";
        }
        gg.drawString(mc.font, loadName, x + 72, y + 40,
                missile.isEmpty() ? DANGER : ACCENT, false);
        String spd = String.format("%.0f km/h", Math.abs(tel.speed()) * 72.0D);
        gg.drawString(mc.font, spd, x + 150, y + 40, DIM, false);

        // ---- 目标 ----
        Vec3 target = tel.target();
        if (target != null) {
            double dist = target.distanceTo(tel.position());
            gg.drawString(mc.font, "目标", x + 8, y + 56, DIM, false);
            gg.drawString(mc.font, String.format("X %.0f  Y %.0f  Z %.0f",
                    target.x, target.y, target.z), x + 40, y + 56, TEXT, false);
            gg.drawString(mc.font, String.format("距离 %.0f 格", dist),
                    x + w - 10 - mc.font.width(String.format("距离 %.0f 格", dist)),
                    y + 56, ACCENT, false);
        } else {
            gg.drawString(mc.font, "目标", x + 8, y + 56, DIM, false);
            gg.drawString(mc.font, "未锁定（B 打开打击地图）", x + 40, y + 56, DANGER, false);
        }

        // ---- 车况 ----
        gg.drawString(mc.font, "车况", x + 8, y + 72, DIM, false);
        float hpFrac = Mth.clamp(tel.health() / TelLauncherEntity.MAX_HEALTH, 0.0F, 1.0F);
        gg.fill(x + 40, y + 73, x + 40 + 96, y + 79, 0xFF20261F);
        int hpColor = hpFrac > 0.6F ? ACCENT : (hpFrac > 0.3F ? WARN : DANGER);
        gg.fill(x + 40, y + 73, x + 40 + (int) (96 * hpFrac), y + 79, hpColor);
        gg.drawString(mc.font, String.format("%.0f", tel.health()),
                x + 142, y + 72, TEXT, false);

        // ---- 右侧竖直筒体示意 ----
        int tubeX = x + w - 18;
        int tubeTop = y + 24;
        int tubeH = 64;
        gg.fill(tubeX, tubeTop, tubeX + 6, tubeTop + tubeH, 0xFF20261F);
        int fillH = (int) (tubeH * tube);
        gg.fill(tubeX, tubeTop + tubeH - fillH, tubeX + 6, tubeTop + tubeH,
                tube >= 0.999F ? ACCENT : WARN);

        // ---- 提示 ----
        gg.drawString(mc.font, "W/S 油门  A/D 转向  V 起竖  B 地图  左键 发射  右键 跟拍",
                x + 8, y + 94, DIM, false);
        String hint;
        int hintColor;
        if (missile.isEmpty()) {
            hint = "▲ 弹位为空 · 蹲下右键装填导弹";
            hintColor = WARN;
        } else if (st == TelLauncherEntity.State.READY && tel.countdown() == 0
                && target != null && reload == 0) {
            hint = "▲ 可以发射";
            hintColor = ACCENT;
        } else {
            hint = "Shift 下车";
            hintColor = DIM;
        }
        gg.drawString(mc.font, hint, x + 8, y + 107, hintColor, false);
    }

    private IcbmHud() {
    }
}
