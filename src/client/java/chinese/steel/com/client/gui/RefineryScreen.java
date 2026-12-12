package chinese.steel.com.client.gui;

import chinese.steel.com.block.entity.RefineryBlockEntity;
import chinese.steel.com.menu.RefineryMenu;
import com.mojang.math.Axis;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/**
 * 航空燃油提炼机界面：<b>化工厂</b>风格，不复用原版熔炉底图。
 *
 * <p>组件（全部程序化绘制，无 GUI 贴图）：
 * <ul>
 *   <li><b>卧式反应釜</b>：左侧竖直罐体，液面高度 = 进度，运行时液面下冒气泡、液面有一道亮边；</li>
 *   <li><b>带刻度的推进条</b>：琥珀色渐变 + 每 6px 一道刻线 + 一道来回扫的高光；</li>
 *   <li><b>进料指示灯</b>：煤 / 岩浆桶两个槽旁边各一颗 4×4 指示灯，有料亮、空槽暗；</li>
 *   <li><b>旋转阀门</b>：右上角四辐手轮，提炼中持续转动；</li>
 *   <li><b>状态芯片</b>：右上角，按 运行 / 待机 / 缺料 / 输出满 分色。</li>
 * </ul>
 *
 * <p>和电力补给界面的区别是刻意的：这里是暖色（琥珀/锈红）、罐体液位、机械手轮；
 * 那边是冷色、分段电池与电量折线。两边只共用 {@link GuiPaint} 的矩形基元。
 */
public class RefineryScreen extends AbstractContainerScreen<RefineryMenu> {

    private static final int IMAGE_W = 176;
    private static final int MACHINE_H = 80;

    private static final int PANEL = 0xFF1D1712;
    private static final int EDGE_HI = 0xFF4B3826;
    private static final int EDGE_LO = 0xFF0B0705;
    private static final int WELL_OUTER = 0xFF080503;
    private static final int WELL_INNER = 0xFF120D09;
    private static final int WELL_GLINT = 0xFF2A1E14;

    private static final int TEXT = 0xFFF3E5CA;
    private static final int DIM = 0xFF9C8768;
    private static final int AMBER = 0xFFE8A33C;
    private static final int DEEP = 0xFF9C5A1E;
    private static final int RUNNING = 0xFF6FD08A;
    private static final int PROBLEM = 0xFFE0573F;
    private static final int IDLE_GREY = 0xFF87765E;

    public RefineryScreen(RefineryMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageHeight = 166;
        this.inventoryLabelY = 73;
        this.titleLabelY = 5;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ------------------------------------------------------------------ 背景

    @Override
    protected void renderBg(GuiGraphics gg, float partialTick, int mouseX, int mouseY) {
        int x = this.leftPos;
        int y = this.topPos;

        GuiPaint.panel(gg, x, y, IMAGE_W, MACHINE_H, PANEL, EDGE_HI, EDGE_LO);
        drawRivets(gg, x, y);
        // 玩家背包区（程序化界面必须自己铺底，否则 80 行以下会透出世界）
        GuiPaint.inventoryArea(gg, x, y, IMAGE_W, 0xFF161009, WELL_OUTER, WELL_INNER, WELL_GLINT);
        // 顶部锈红装饰线
        GuiPaint.rect(gg, x + 1, y + 1, IMAGE_W - 2, 1, 0xFF7A4A22);

        int progress = this.menu.data(0);
        int max = Math.max(1, this.menu.data(1));
        int status = this.menu.data(2);
        float fraction = Math.max(0.0F, Math.min(1.0F, progress / (float) max));
        boolean running = status == RefineryBlockEntity.STATUS_RUNNING;

        drawTank(gg, x + 10, y + 18, fraction, running);
        drawProgressBar(gg, x + 76, y + 18, fraction);
        drawValve(gg, x + 152, y + 30, running);

        // 物品槽凹槽（槽位坐标由 RefineryMenu 固定：56,17 / 56,53 / 116,35）
        GuiPaint.well(gg, x + 55, y + 16, 18, WELL_OUTER, WELL_INNER, WELL_GLINT);
        GuiPaint.well(gg, x + 55, y + 52, 18, WELL_OUTER, WELL_INNER, WELL_GLINT);
        GuiPaint.well(gg, x + 115, y + 34, 18, WELL_OUTER, WELL_INNER, WELL_GLINT);

        drawFeedLamp(gg, x + 47, y + 21, !this.menu.getSlot(0).getItem().isEmpty());
        drawFeedLamp(gg, x + 47, y + 57, !this.menu.getSlot(1).getItem().isEmpty());

        // 输出方向的箭头：指向输出槽
        for (int row = 0; row < 4; row++) {
            GuiPaint.rect(gg, x + 108 + row, y + 38 + row, 1, 8 - row * 2,
                    running ? AMBER : 0xFF3A2A1B);
        }

        drawStatusChipBg(gg, x, y, status);
    }

    /** 四角 + 中点的铆钉，化工厂外壳的固定件。 */
    private void drawRivets(GuiGraphics gg, int x, int y) {
        int rivet = 0xFF3B2C1E;
        int[] xs = {4, IMAGE_W / 2, IMAGE_W - 6};
        for (int px : xs) {
            GuiPaint.rect(gg, x + px, y + 4, 2, 2, rivet);
            GuiPaint.rect(gg, x + px, y + MACHINE_H - 6, 2, 2, rivet);
        }
        for (int py : new int[]{MACHINE_H / 2}) {
            GuiPaint.rect(gg, x + 4, y + py, 2, 2, rivet);
            GuiPaint.rect(gg, x + IMAGE_W - 6, y + py, 2, 2, rivet);
        }
    }

    /** 竖直反应釜：液位 = 进度，运行时液面冒泡、液面有一条亮边。 */
    private void drawTank(GuiGraphics gg, int x, int y, float fraction, boolean running) {
        int w = 30;
        int h = 44;
        GuiPaint.rect(gg, x, y, w, h, 0xFF0B0705);
        GuiPaint.outline(gg, x, y, w, h, 0xFF3E3020);
        // 上下法兰盖
        GuiPaint.rect(gg, x + 2, y - 3, w - 4, 3, 0xFF3A2C1D);
        GuiPaint.rect(gg, x + 2, y + h, w - 4, 3, 0xFF3A2C1D);

        int innerX = x + 2;
        int innerY = y + 2;
        int innerW = w - 4;
        int innerH = h - 4;
        int liquidH = Math.round(innerH * fraction);

        if (liquidH > 0) {
            int top = innerY + innerH - liquidH;
            gg.fillGradient(innerX, top, innerX + innerW, innerY + innerH, 0xFFE8A33C, 0xFF8A4A16);
            // 液面亮边
            GuiPaint.rect(gg, innerX, top, innerW, 1, 0xFFFFE7B0);
            if (running) {
                // 气泡：三个相位错开的上升亮点
                long now = Util.getMillis();
                for (int i = 0; i < 3; i++) {
                    int travel = (int) ((now / 6L + i * 37L) % Math.max(1, liquidH));
                    int bubbleY = top + liquidH - travel;
                    if (bubbleY > top + 2 && bubbleY < innerY + innerH - 1) {
                        GuiPaint.rect(gg, innerX + 4 + i * 8, bubbleY, 2, 2, 0xCCFFF0C8);
                    }
                }
            }
        }

        // 刻度
        for (int i = 1; i < 4; i++) {
            int lineY = innerY + innerH * i / 4;
            GuiPaint.rect(gg, innerX, lineY, innerW, 1, 0x33FFFFFF);
        }

        // 底部百分比铭牌
        GuiPaint.rect(gg, x + 3, y + h - 11, w - 6, 9, 0xCC0B0705);
        GuiPaint.outline(gg, x + 3, y + h - 11, w - 6, 9, 0xFF3E3020);
    }

    /** 带刻度的推进条：琥珀渐变 + 每 6px 一道刻线 + 一道来回扫的高光。 */
    private void drawProgressBar(GuiGraphics gg, int x, int y, float fraction) {
        int w = 60;
        int h = 8;
        GuiPaint.rect(gg, x, y, w, h, 0xFF0B0705);
        GuiPaint.outline(gg, x, y, w, h, 0xFF3E3020);

        int fill = Math.max(0, Math.min(w - 2, Math.round((w - 2) * fraction)));
        if (fill > 0) {
            gg.fillGradient(x + 1, y + 1, x + 1 + fill, y + h - 1, AMBER, DEEP);
            for (int i = 6; i < fill; i += 6) {
                GuiPaint.rect(gg, x + 1 + i, y + 1, 1, h - 2, 0x40000000);
            }
            // 一扫而过的高光
            int sweep = (int) ((Util.getMillis() / 14L) % Math.max(1, fill));
            GuiPaint.rect(gg, x + 1 + sweep, y + 1, 2, h - 2, 0x66FFF2C0);
        }
        for (int i = 6; i < w - 2; i += 6) {
            GuiPaint.rect(gg, x + 1 + i, y + h - 2, 1, 1, 0x55FFFFFF);
        }
    }

    /** 四辐手轮：提炼中持续转动。 */
    private void drawValve(GuiGraphics gg, int cx, int cy, boolean running) {
        int radius = 10;
        int rim = running ? 0xFF8C5A2A : 0xFF3E3020;
        for (int i = 0; i < 8; i++) {
            double angle = Math.PI / 4.0D * i;
            int px = cx + (int) Math.round(Math.cos(angle) * radius);
            int py = cy + (int) Math.round(Math.sin(angle) * radius);
            GuiPaint.rect(gg, px - 1, py - 1, 2, 2, rim);
        }
        float spin = running ? (Util.getMillis() / 12L) % 360L : 0.0F;
        for (int i = 0; i < 4; i++) {
            gg.pose().pushPose();
            gg.pose().translate(cx, cy, 0.0F);
            gg.pose().mulPose(Axis.ZP.rotationDegrees(spin + i * 90.0F));
            GuiPaint.rect(gg, -radius + 2, -1, radius - 2, 2, rim);
            gg.pose().popPose();
        }
        GuiPaint.rect(gg, cx - 2, cy - 2, 4, 4, running ? 0xFFB8793A : 0xFF4E3A24);
    }

    /** 进料指示灯：4×4，有料亮琥珀、空槽暗。 */
    private void drawFeedLamp(GuiGraphics gg, int x, int y, boolean present) {
        GuiPaint.rect(gg, x, y, 4, 4, 0xFF0B0705);
        GuiPaint.outline(gg, x, y, 4, 4, 0xFF3E3020);
        GuiPaint.rect(gg, x + 1, y + 1, 2, 2, present ? AMBER : 0xFF2A2118);
    }

    private void drawStatusChipBg(GuiGraphics gg, int x, int y, int status) {
        int width = this.font.width(this.statusText(status)) + 8;
        int chipX = x + IMAGE_W - 8 - width;
        GuiPaint.rect(gg, chipX, y + 4, width, 11, chipBackground(status));
        GuiPaint.outline(gg, chipX, y + 4, width, 11, chipBorder(status));
    }

    private static int chipBackground(int status) {
        return switch (status) {
            case RefineryBlockEntity.STATUS_RUNNING -> 0xFF2C2413;
            case RefineryBlockEntity.STATUS_IDLE -> 0xFF1C1712;
            default -> 0xFF31150F;
        };
    }

    private static int chipBorder(int status) {
        return switch (status) {
            case RefineryBlockEntity.STATUS_RUNNING -> 0xFF7A5E22;
            case RefineryBlockEntity.STATUS_IDLE -> 0xFF3E3020;
            default -> 0xFF7C3226;
        };
    }

    private static String statusKey(int status) {
        return switch (status) {
            case RefineryBlockEntity.STATUS_RUNNING -> "gui.chinas-heavy-duty-steel-vehicles.state.refining";
            case RefineryBlockEntity.STATUS_NO_COAL -> "gui.chinas-heavy-duty-steel-vehicles.state.no_coal";
            case RefineryBlockEntity.STATUS_NO_LAVA -> "gui.chinas-heavy-duty-steel-vehicles.state.no_lava";
            case RefineryBlockEntity.STATUS_OUTPUT_FULL -> "gui.chinas-heavy-duty-steel-vehicles.state.output_full";
            default -> "gui.chinas-heavy-duty-steel-vehicles.state.idle";
        };
    }

    private String statusText(int status) {
        return Component.translatable(statusKey(status)).getString();
    }

    // ------------------------------------------------------------------ 文字

    @Override
    protected void renderLabels(GuiGraphics gg, int mouseX, int mouseY) {
        int progress = this.menu.data(0);
        int max = Math.max(1, this.menu.data(1));
        int status = this.menu.data(2);
        int percent = progress * 100 / max;

        gg.drawString(this.font, this.title, this.titleLabelX, this.titleLabelY, TEXT, false);

        // 状态芯片文字
        String chip = this.statusText(status);
        int color = status == RefineryBlockEntity.STATUS_RUNNING ? RUNNING
                : (status == RefineryBlockEntity.STATUS_IDLE ? IDLE_GREY : PROBLEM);
        gg.drawString(this.font, chip, IMAGE_W - 8 - this.font.width(chip) - 4, 6, color, false);

        // 反应釜百分比（画在 renderBg 里那块暗色铭牌上）
        Component pct = Component.literal(percent + "%").withStyle(ChatFormatting.BOLD);
        int pctX = 25 - this.font.width(pct) / 2;
        gg.drawString(this.font, pct, pctX, 52, 0xFFFFE7B0, false);

        // 推进条读数
        gg.drawString(this.font, Component.translatable(
                "gui.chinas-heavy-duty-steel-vehicles.progress", percent), 76, 29, TEXT, false);

        // 底部配方提示（截断到面板内）
        String hint = Component.translatable(
                "gui.chinas-heavy-duty-steel-vehicles.refinery_hint").getString();
        gg.drawString(this.font, this.font.plainSubstrByWidth(hint, 96), 76, 62, DIM, false);

        gg.drawString(this.font, this.playerInventoryTitle,
                this.inventoryLabelX, this.inventoryLabelY, TEXT, false);
    }
}
