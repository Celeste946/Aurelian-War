package chinese.steel.com.client.gui;

import chinese.steel.com.menu.MachineMenu;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;

/**
 * 电力补给方块界面：<b>控制台</b>风格，不复用原版熔炉底图。
 *
 * <p>组件（全部程序化绘制，无 GUI 贴图）：
 * <ul>
 *   <li><b>分段电池柱</b>：8 格自下而上点亮，最上面那格按比例横向填充；
 *       颜色随电量 琥珀→黄→青绿，运行中在最高一格叠一层呼吸光；</li>
 *   <li><b>电量折线</b>：客户端每秒采样一次储量，画最近 48 个点的走势（带 3 条刻度）；</li>
 *   <li><b>输出箭头</b>：三枚向右三角，运行中依次点亮，指向输出槽；</li>
 *   <li><b>状态芯片</b>：右上角，运行中/待机 + 当前保障的飞机名（超宽自动截断）。</li>
 * </ul>
 *
 * <p>和提炼机界面的区别是刻意的：这里是冷色（青/蓝灰）、垂直电量条、折线与数码读数；
 * 提炼机是暖色（琥珀/锈红）、立式反应釜与旋转阀门。两边只共用 {@link GuiPaint} 的矩形基元。
 *
 * <p>版面（局部坐标，176×80 机器区）：标题 8,5 · 状态芯片右上 · 电池 10..46 × 16..51 ·
 * 输入槽 55,16 · 输出槽 115,34 · 折线 76..112 × 14..40 · 箭头 78..108 × 44..52 · 读数 8,56。
 */
public class PowerSupplyScreen extends AbstractContainerScreen<MachineMenu> {

    private static final int IMAGE_W = 176;
    private static final int MACHINE_H = 80;

    private static final int PANEL = 0xFF121A22;
    private static final int EDGE_HI = 0xFF33455A;
    private static final int EDGE_LO = 0xFF070C11;
    private static final int WELL_OUTER = 0xFF05090D;
    private static final int WELL_INNER = 0xFF0A121A;
    private static final int WELL_GLINT = 0xFF1D2B3A;

    private static final int TEXT = 0xFFD7E9F7;
    private static final int DIM = 0xFF7E93A6;
    private static final int CYAN = 0xFF41C8F0;
    private static final int LOW = 0xFFD98A2B;
    private static final int MID = 0xFFE8C44B;
    private static final int HIGH = 0xFF3FD08A;
    private static final int IDLE_GREY = 0xFF6E7F8D;

    private static final int BATTERY_CELLS = 8;
    private static final int CELL_H = 3;
    private static final int CELL_GAP = 1;
    private static final int SAMPLES = 48;

    /** 「输送」开关按钮（右上，折线右侧的空位）。 */
    private static final int BTN_X = 140;
    private static final int BTN_Y = 18;
    private static final int BTN_W = 32;
    private static final int BTN_H = 12;

    private final int[] history = new int[SAMPLES];
    private int historyHead;
    private int historyCount;

    public PowerSupplyScreen(MachineMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageHeight = 166;
        this.inventoryLabelY = 73;
        this.titleLabelY = 5;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        this.history[this.historyHead] = this.menu.data(0);
        this.historyHead = (this.historyHead + 1) % SAMPLES;
        if (this.historyCount < SAMPLES) {
            this.historyCount++;
        }
    }

    // ------------------------------------------------------------------ 背景

    @Override
    protected void renderBg(GuiGraphics gg, float partialTick, int mouseX, int mouseY) {
        int x = this.leftPos;
        int y = this.topPos;

        GuiPaint.panel(gg, x, y, IMAGE_W, MACHINE_H, PANEL, EDGE_HI, EDGE_LO);
        // 顶部一条青色装饰线，和提炼机的锈红线条区分开
        GuiPaint.rect(gg, x + 1, y + 1, IMAGE_W - 2, 1, 0xFF2C6E86);

        drawStatusChipBg(gg, x, y);
        // 玩家背包区（程序化界面必须自己铺底，否则 80 行以下会透出世界）
        GuiPaint.inventoryArea(gg, x, y, IMAGE_W, 0xFF0D141B, WELL_OUTER, WELL_INNER, WELL_GLINT);
        drawBattery(gg, x + 12, y + 18);
        drawSparkline(gg, x + 76, y + 14);
        drawOutputArrows(gg, x + 78, y + 44);
        drawDispatchButton(gg, x, y, mouseX, mouseY);

        // 两个物品槽的凹槽（槽位坐标由 MachineMenu 固定：56,17 / 116,35）
        GuiPaint.well(gg, x + 55, y + 16, 18, WELL_OUTER, WELL_INNER, WELL_GLINT);
        GuiPaint.well(gg, x + 115, y + 34, 18, WELL_OUTER, WELL_INNER, WELL_GLINT);
    }

    /** 分段电池：每格按剩余比例横向填充，最高那格自然露出「半格」。 */
    private void drawBattery(GuiGraphics gg, int x, int y) {
        int stored = this.menu.data(0);
        int capacity = Math.max(1, this.menu.data(1));
        float fraction = Math.max(0.0F, Math.min(1.0F, stored / (float) capacity));
        boolean working = this.menu.data(7) != 0;
        long now = Util.getMillis();

        int width = 32;
        int totalH = BATTERY_CELLS * CELL_H + (BATTERY_CELLS - 1) * CELL_GAP;

        GuiPaint.rect(gg, x - 2, y - 2, width + 4, totalH + 4, 0xFF0A1118);
        GuiPaint.outline(gg, x - 2, y - 2, width + 4, totalH + 4, 0xFF26374A);

        float filledCells = fraction * BATTERY_CELLS;
        for (int i = 0; i < BATTERY_CELLS; i++) {
            // i = 0 是最底下一格
            int cellY = y + totalH - (i + 1) * CELL_H - i * CELL_GAP;
            GuiPaint.rect(gg, x, cellY, width, CELL_H, 0xFF0B141C);

            float amount = Math.max(0.0F, Math.min(1.0F, filledCells - i));
            if (amount <= 0.0F) {
                continue;
            }
            int color = GuiPaint.levelColor((i + 0.5F) / BATTERY_CELLS, LOW, MID, HIGH);
            int cellW = Math.max(1, Math.round(width * amount));
            GuiPaint.rect(gg, x, cellY, cellW, CELL_H, color);
            // 内侧高光，让格子看起来是凸的
            GuiPaint.rect(gg, x, cellY, cellW, 1, GuiPaint.mix(color, 0xFFFFFFFF, 0.35F));
        }

        // 顶端呼吸光：只在运行中叠在最高那格上
        if (working && filledCells > 0.05F) {
            int topIndex = Math.min(BATTERY_CELLS - 1, (int) filledCells);
            int cellY = y + totalH - (topIndex + 1) * CELL_H - topIndex * CELL_GAP;
            int alpha = (int) GuiPaint.breathe(now, 1400L, 40.0F, 150.0F);
            GuiPaint.rect(gg, x, cellY, width, CELL_H, (alpha << 24) | 0x00B8E8);
        }
    }

    /** 电量走势折线：3 条刻度 + 最近 48 个采样点。 */
    private void drawSparkline(GuiGraphics gg, int x, int y) {
        int w = 36;
        int h = 26;
        GuiPaint.rect(gg, x, y, w, h, 0xFF0A1118);
        GuiPaint.outline(gg, x, y, w, h, 0xFF233242);

        for (int i = 1; i < 3; i++) {
            int lineY = y + h * i / 3;
            GuiPaint.rect(gg, x + 1, lineY, w - 2, 1, 0xFF16212C);
        }

        int capacity = Math.max(1, this.menu.data(1));
        if (this.historyCount < 2) {
            return;
        }
        int prevX = -1;
        int prevY = 0;
        for (int i = 0; i < this.historyCount; i++) {
            int index = (this.historyHead - this.historyCount + i + SAMPLES * 2) % SAMPLES;
            float value = Math.max(0.0F, Math.min(1.0F, this.history[index] / (float) capacity));
            int px = x + 1 + (w - 3) * i / Math.max(1, this.historyCount - 1);
            int py = y + h - 2 - Math.round((h - 4) * value);
            if (prevX >= 0) {
                GuiPaint.rect(gg, Math.min(prevX, px), Math.min(prevY, py),
                        Math.max(1, Math.abs(px - prevX)), Math.max(1, Math.abs(py - prevY)), CYAN);
            }
            prevX = px;
            prevY = py;
        }
        GuiPaint.rect(gg, prevX, prevY, 2, 2, 0xFFEAF8FF);
    }

    /** 三枚向右三角：运行中依次点亮，指向输出槽。 */
    private void drawOutputArrows(GuiGraphics gg, int x, int y) {
        boolean working = this.menu.data(7) != 0;
        int step = working ? (int) ((Util.getMillis() / 180L) % 4L) : 0;
        for (int i = 0; i < 3; i++) {
            int ax = x + i * 10;
            boolean lit = working && i < step;
            int color = lit ? CYAN : 0xFF2A3A49;
            for (int row = 0; row < 4; row++) {
                GuiPaint.rect(gg, ax + row, y + row, 1, 8 - row * 2, color);
            }
        }
    }

    /** 输送开关：开=青绿、关=灰蓝；悬停提亮。 */
    private void drawDispatchButton(GuiGraphics gg, int x, int y, int mouseX, int mouseY) {
        boolean on = this.menu.data(8) != 0;
        int bx = x + BTN_X;
        int by = y + BTN_Y;
        boolean hover = mouseX >= bx && mouseX < bx + BTN_W && mouseY >= by && mouseY < by + BTN_H;
        int body = on ? 0xFF1B4A32 : 0xFF1A222B;
        if (hover) {
            body = GuiPaint.mix(body, 0xFF6FA8C8, 0.22F);
        }
        GuiPaint.rect(gg, bx, by, BTN_W, BTN_H, body);
        GuiPaint.outline(gg, bx, by, BTN_W, BTN_H, on ? 0xFF3FD08A : 0xFF2A3644);
        GuiPaint.rect(gg, bx + 1, by + 1, BTN_W - 2, 1, 0x33FFFFFF);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && this.minecraft != null && this.minecraft.gameMode != null) {
            int bx = this.leftPos + BTN_X;
            int by = this.topPos + BTN_Y;
            if (mouseX >= bx && mouseX < bx + BTN_W && mouseY >= by && mouseY < by + BTN_H) {
                this.minecraft.gameMode.handleInventoryButtonClick(
                        this.menu.containerId, chinese.steel.com.menu.MachineMenu.BUTTON_DISPATCH);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private void drawStatusChipBg(GuiGraphics gg, int x, int y) {
        int width = this.font.width(this.chipLabel()) + 8;
        int chipX = x + IMAGE_W - 8 - width;
        boolean working = this.menu.data(7) != 0;
        GuiPaint.rect(gg, chipX, y + 4, width, 11, working ? 0xFF14301F : 0xFF1A222B);
        GuiPaint.outline(gg, chipX, y + 4, width, 11, working ? 0xFF2E6B45 : 0xFF2A3644);
    }

    private String chipLabel() {
        String state = Component.translatable(this.menu.data(7) != 0
                ? "gui.chinas-heavy-duty-steel-vehicles.state.running"
                : "gui.chinas-heavy-duty-steel-vehicles.state.idle").getString();
        int target = this.menu.data(2) - 1;
        if (target <= 0) {
            return state;
        }
        Entity entity = Minecraft.getInstance().level == null
                ? null : Minecraft.getInstance().level.getEntity(target);
        String name = entity != null ? entity.getName().getString() : ("#" + target);
        return this.font.plainSubstrByWidth(state + " · " + name, 88);
    }

    // ------------------------------------------------------------------ 文字

    @Override
    protected void renderLabels(GuiGraphics gg, int mouseX, int mouseY) {
        boolean working = this.menu.data(7) != 0;
        int stored = this.menu.data(0);
        int capacity = Math.max(1, this.menu.data(1));
        String unit = Component.translatable(this.menu.fuel()
                ? "gui.chinas-heavy-duty-steel-vehicles.unit.mb"
                : "gui.chinas-heavy-duty-steel-vehicles.unit.fe").getString();

        gg.drawString(this.font, this.title, this.titleLabelX, this.titleLabelY, TEXT, false);

        // 状态芯片文字（底在 renderBg 里画）
        String chip = this.chipLabel();
        gg.drawString(this.font, chip, IMAGE_W - 8 - this.font.width(chip) - 4, 6,
                working ? 0xFF6FE0A0 : IDLE_GREY, false);

        // 数码读数：数值加粗青色，容量与单位灰色，一行放下（y=56 起，避开电池与输出槽）
        String value = String.format("%,d", stored).replace(',', ' ');
        Component number = Component.literal(value).withStyle(ChatFormatting.BOLD);
        gg.drawString(this.font, number, 8, 56, CYAN, false);
        int numberWidth = this.font.width(number);
        gg.drawString(this.font, " / " + String.format("%,d", capacity).replace(',', ' ') + " " + unit,
                8 + numberWidth, 56, DIM, false);

        boolean on = this.menu.data(8) != 0;
        Component dispatch = Component.translatable("gui.chinas-heavy-duty-steel-vehicles.dispatch");
        gg.drawString(this.font, dispatch,
                BTN_X + (BTN_W - this.font.width(dispatch)) / 2, BTN_Y + 2,
                on ? 0xFFB8F0D0 : 0xFF7E93A6, false);

        gg.drawString(this.font, this.playerInventoryTitle,
                this.inventoryLabelX, this.inventoryLabelY, TEXT, false);
    }
}
