package chinese.steel.com.client.gui;

import chinese.steel.com.menu.MachineMenu;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;

/**
 * 燃油泵 / 供电方块界面：原版熔炉底图 + 熔炉火焰/箭头精灵，无自定义 GUI 贴图。
 *
 * <p>火焰高度 = 储量比例；箭头在运行时显示；右侧标题栏显示运行/待机；
 * 下方两行显示储量与 6 格内飞机的名称/血量/距离/锁定状态。
 */
public class MachineScreen extends AbstractContainerScreen<MachineMenu> {

    private static final ResourceLocation TEXTURE =
            new ResourceLocation("textures/gui/container/furnace.png");
    private static final int FONT = 0x404040;
    private static final int RUNNING = 0x2E7D32;
    private static final int IDLE = 0x777777;

    /** 「输送」开关按钮（右上角，压在熔炉底图的空白区）。 */
    private static final int BTN_X = 138;
    private static final int BTN_Y = 4;
    private static final int BTN_W = 32;
    private static final int BTN_H = 12;

    public MachineScreen(MachineMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageHeight = 166;
        this.inventoryLabelY = 72;
        this.titleLabelY = 6;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void renderBg(GuiGraphics gg, float partialTick, int mouseX, int mouseY) {
        gg.blit(TEXTURE, this.leftPos, this.topPos, 0, 0, this.imageWidth, this.imageHeight);

        int stored = this.menu.data(0);
        int capacity = Math.max(1, this.menu.data(1));
        int flame = Math.min(14, Math.round(14.0F * stored / capacity));
        if (flame > 0) {
            gg.blit(TEXTURE, this.leftPos + 79, this.topPos + 34 + 14 - flame,
                    176, 14 - flame, 14, flame);
        }
        if (this.menu.data(7) != 0) {
            gg.blit(TEXTURE, this.leftPos + 93, this.topPos + 34, 176, 14, 24, 16);
        }
        drawDispatchButton(gg, mouseX, mouseY);
    }

    /** 输送开关：绿=开、灰=关，悬停提亮。 */
    private void drawDispatchButton(GuiGraphics gg, int mouseX, int mouseY) {
        boolean on = this.menu.data(8) != 0;
        int x = this.leftPos + BTN_X;
        int y = this.topPos + BTN_Y;
        boolean hover = mouseX >= x && mouseX < x + BTN_W && mouseY >= y && mouseY < y + BTN_H;
        int body = on ? 0xFF5E9B57 : 0xFF8E8E8E;
        if (hover) {
            body = GuiPaint.mix(body, 0xFFFFFFFF, 0.18F);
        }
        GuiPaint.rect(gg, x, y, BTN_W, BTN_H, body);
        GuiPaint.outline(gg, x, y, BTN_W, BTN_H, on ? 0xFF2F5A2B : 0xFF4A4A4A);
        GuiPaint.rect(gg, x + 1, y + 1, BTN_W - 2, 1, 0x44FFFFFF);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && this.minecraft != null && this.minecraft.gameMode != null) {
            int x = this.leftPos + BTN_X;
            int y = this.topPos + BTN_Y;
            if (mouseX >= x && mouseX < x + BTN_W && mouseY >= y && mouseY < y + BTN_H) {
                this.minecraft.gameMode.handleInventoryButtonClick(
                        this.menu.containerId, chinese.steel.com.menu.MachineMenu.BUTTON_DISPATCH);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    protected void renderLabels(GuiGraphics gg, int mouseX, int mouseY) {
        gg.drawString(this.font, this.title, this.titleLabelX, this.titleLabelY, FONT, false);

        boolean working = this.menu.data(7) != 0;
        Component state = Component.translatable(working
                ? "gui.chinas-heavy-duty-steel-vehicles.state.running"
                : "gui.chinas-heavy-duty-steel-vehicles.state.idle");
        int stateX = this.imageWidth - 8 - this.font.width(state);
        gg.drawString(this.font, state, stateX, 18, working ? RUNNING : IDLE, false);

        int stored = this.menu.data(0);
        int capacity = Math.max(1, this.menu.data(1));
        Component unit = Component.translatable(this.menu.fuel()
                ? "gui.chinas-heavy-duty-steel-vehicles.unit.mb"
                : "gui.chinas-heavy-duty-steel-vehicles.unit.fe");
        gg.drawString(this.font, Component.translatable(
                "gui.chinas-heavy-duty-steel-vehicles.stored", stored, capacity, unit),
                8, 48, FONT, false);

        int target = this.menu.data(2) - 1;
        if (target > 0) {
            Entity entity = Minecraft.getInstance().level == null
                    ? null : Minecraft.getInstance().level.getEntity(target);
            String name = entity != null ? entity.getName().getString() : ("#" + target);
            int hp = this.menu.data(3);
            int maxHp = this.menu.data(4);
            int distance = this.menu.data(6);
            Component lock = Component.translatable(this.menu.data(5) != 0
                    ? "gui.chinas-heavy-duty-steel-vehicles.locked"
                    : "gui.chinas-heavy-duty-steel-vehicles.unlocked");
            gg.drawString(this.font, Component.translatable(
                    "gui.chinas-heavy-duty-steel-vehicles.aircraft",
                    name, hp, maxHp, String.format("%.1f", distance / 10.0F), lock),
                    8, 58, FONT, false);
        } else {
            gg.drawString(this.font, Component.translatable(
                    "gui.chinas-heavy-duty-steel-vehicles.no_aircraft"), 8, 58, FONT, false);
        }

        // 开关标签
        boolean on = this.menu.data(8) != 0;
        Component label = Component.translatable("gui.chinas-heavy-duty-steel-vehicles.dispatch");
        gg.drawString(this.font, label,
                BTN_X + (BTN_W - this.font.width(label)) / 2, BTN_Y + 2,
                on ? 0xFFFFFFFF : 0xFF2A2A2A, false);

        gg.drawString(this.font, this.playerInventoryTitle,
                this.inventoryLabelX, this.inventoryLabelY, FONT, false);
    }
}
