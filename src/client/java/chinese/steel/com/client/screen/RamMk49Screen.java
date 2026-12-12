package chinese.steel.com.client.screen;

import chinese.steel.com.block.entity.RamMk49BlockEntity;
import chinese.steel.com.menu.RamMk49Menu;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/**
 * RAM Mk 49 界面：60 个弹药槽（10 × 6）+ 发射模式切换 + 状态读数。
 *
 * <p>不引入贴图资源：面板用半透明 fill 绘制，与项目其它自绘 HUD 一致。
 * 槽位坐标与 {@code RamMk49Menu} 的布局一一对应（槽位 y = 绘制底 - 1）。
 */
public class RamMk49Screen extends AbstractContainerScreen<RamMk49Menu> {

    private static final int PANEL_W = 196;
    private static final int PANEL_H = 256;
    private static final int BAY_COLUMNS = 10;
    /** 弹药槽底 / 玩家背包槽底 / 快捷栏槽底的绘制起点（相对面板左上角）。 */
    private static final int BAY_RECT_X = 7;
    private static final int BAY_RECT_Y = 19;
    private static final int INV_RECT_Y = 155;
    private static final int HOTBAR_RECT_Y = 213;

    private Button modeButton;

    public RamMk49Screen(RamMk49Menu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = PANEL_W;
        this.imageHeight = PANEL_H;
        this.inventoryLabelY = 144;
    }

    @Override
    protected void init() {
        super.init();
        this.modeButton = Button.builder(modeLabel(), button -> {
            if (this.minecraft != null && this.minecraft.gameMode != null) {
                this.minecraft.gameMode.handleInventoryButtonClick(
                        this.menu.containerId, RamMk49Menu.BUTTON_MODE);
            }
        }).bounds(this.leftPos + 8, this.topPos + PANEL_H - 24, 96, 18).build();
        this.addRenderableWidget(this.modeButton);
    }

    private Component modeLabel() {
        return Component.translatable(this.menu.mode() == RamMk49BlockEntity.MODE_AUTO
                ? "screen.chinas-heavy-duty-steel-vehicles.ram_mode_auto"
                : "screen.chinas-heavy-duty-steel-vehicles.ram_mode_manual");
    }

    @Override
    protected void renderBg(GuiGraphics gg, float partialTick, int mouseX, int mouseY) {
        gg.fill(this.leftPos, this.topPos, this.leftPos + PANEL_W, this.topPos + PANEL_H,
                0xE00E1216);
        gg.fill(this.leftPos + 1, this.topPos + 1,
                this.leftPos + PANEL_W - 1, this.topPos + PANEL_H - 1, 0xE01C242B);
        // 60 个弹药槽底（10 列 × 6 行，与菜单槽位布局一致）
        for (int i = 0; i < RamMk49BlockEntity.BAYS; i++) {
            int col = i % BAY_COLUMNS;
            int row = i / BAY_COLUMNS;
            int x = this.leftPos + BAY_RECT_X + col * 18;
            int y = this.topPos + BAY_RECT_Y + row * 18;
            gg.fill(x, y, x + 16, y + 16, 0xFF090C0F);
        }
        // 玩家背包槽底
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                int x = this.leftPos + 7 + col * 18;
                int y = this.topPos + INV_RECT_Y + row * 18;
                gg.fill(x, y, x + 16, y + 16, 0xFF090C0F);
            }
        }
        for (int col = 0; col < 9; col++) {
            int x = this.leftPos + 7 + col * 18;
            int y = this.topPos + HOTBAR_RECT_Y;
            gg.fill(x, y, x + 16, y + 16, 0xFF090C0F);
        }
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(gg);
        super.render(gg, mouseX, mouseY, partialTick);
        this.renderTooltip(gg, mouseX, mouseY);

        if (this.modeButton != null) {
            this.modeButton.setMessage(modeLabel());
        }

        gg.drawString(this.font, this.title, this.leftPos + 8, this.topPos + 6,
                0xFFE8F0F8, false);
        String ammo = Component.translatable(
                "screen.chinas-heavy-duty-steel-vehicles.ram_ammo",
                this.menu.ammo(), RamMk49BlockEntity.BAYS).getString();
        gg.drawString(this.font, ammo, this.leftPos + 8, this.topPos + 132,
                0xFF8CE0A0, false);

        int target = this.menu.target();
        String status;
        int color;
        if (this.menu.mode() == RamMk49BlockEntity.MODE_MANUAL) {
            int confirm = this.menu.confirmTicks();
            if (confirm > 0) {
                status = Component.translatable(
                        "screen.chinas-heavy-duty-steel-vehicles.ram_authorized",
                        confirm / 20).getString();
                color = 0xFF8CE0A0;
            } else {
                status = Component.translatable(
                        "screen.chinas-heavy-duty-steel-vehicles.ram_await_confirm").getString();
                color = 0xFFFFC24D;
            }
        } else {
            status = target > 0
                    ? Component.translatable(
                    "screen.chinas-heavy-duty-steel-vehicles.ram_target").getString()
                    : Component.translatable(
                    "screen.chinas-heavy-duty-steel-vehicles.ram_no_target").getString();
            color = target > 0 ? 0xFFFF6B6B : 0xFF8A949E;
        }
        gg.drawString(this.font, status, this.leftPos + 112, this.topPos + PANEL_H - 19,
                color, false);
    }
}
