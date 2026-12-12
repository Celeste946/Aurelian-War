package chinese.steel.com.client.gui;

import chinese.steel.com.entity.TelLauncherEntity;
import chinese.steel.com.menu.TelMissileMenu;
import chinese.steel.com.net.TelMissileSlotPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

/**
 * <b>TEL 弹位装填界面</b>：与 J-20 弹药舱同一个做法 —— 箱子式容器 + 玩家背包，
 * 直接把导弹拖进四个弹位。旧的自绘「背包点击装填」窗口已移除。
 *
 * <p>相比 J-20 多出的只有「选中弹位」：按 1~4 选择要发射的弹位，选中格用金框
 * 标出；打空后实体侧会自动落到下一格有弹的弹位。槽位本身仍由原版容器同步，
 * 服务端做距离/导弹物品/发射时序校验。
 */
public class TelMissileBayScreen extends AbstractContainerScreen<TelMissileMenu> {

    private static final int BG = 0xC80E1014;
    private static final int BORDER = 0x40FFFFFF;
    private static final int CELL = 0x30FFFFFF;
    private static final int SELECTED = 0xFFFFD24A;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int DIM = 0xAAFFFFFF;

    public TelMissileBayScreen(TelMissileMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = 176;
        this.imageHeight = 166;
        this.inventoryLabelY = this.imageHeight - 94;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void renderBg(GuiGraphics gg, float partialTick, int mouseX, int mouseY) {
        int x = this.leftPos;
        int y = this.topPos;
        gg.fill(x, y, x + this.imageWidth, y + this.imageHeight, BG);
        frame(gg, x, y, this.imageWidth, this.imageHeight, BORDER);

        // 四个弹位格（与菜单槽位坐标一致：44 + i*18, 20）
        for (int i = 0; i < TelLauncherEntity.MISSILE_SLOTS; i++) {
            int sx = x + 44 + i * 18;
            int sy = y + 20;
            gg.fill(sx, sy, sx + 16, sy + 16, CELL);
        }
        // 玩家背包格底（与原版箱子版式一致）
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                int sx = x + 8 + col * 18;
                int sy = y + 84 + row * 18;
                gg.fill(sx, sy, sx + 16, sy + 16, CELL);
            }
        }
        for (int col = 0; col < 9; col++) {
            int sx = x + 8 + col * 18;
            int sy = y + 142;
            gg.fill(sx, sy, sx + 16, sy + 16, CELL);
        }

        TelLauncherEntity tel = this.menu.tel();
        int selected = tel != null ? tel.selectedSlot() : 0;
        for (int i = 0; i < TelLauncherEntity.MISSILE_SLOTS; i++) {
            int sx = x + 44 + i * 18;
            int sy = y + 20;
            if (i == selected) {
                frame(gg, sx - 1, sy - 1, 18, 18, SELECTED);
            }
            // 弹位编号（画在格子下方，不挡物品数量的原版角标）
            gg.drawString(this.font, String.valueOf(i + 1),
                    sx + 6, y + 39, i == selected ? SELECTED : DIM, false);
        }

        ItemStack loaded = tel != null ? tel.loadedMissile() : ItemStack.EMPTY;
        String status = loaded.isEmpty()
                ? "选中 " + (selected + 1) + " 号弹位 · 空"
                : "选中 " + (selected + 1) + " 号 · "
                + this.font.plainSubstrByWidth(loaded.getHoverName().getString(), 86)
                + " × " + loaded.getCount();
        gg.drawString(this.font, status, x + 8, y + 52, loaded.isEmpty() ? DIM : TEXT, false);
        if (tel != null && !tel.canSwapMissile()) {
            gg.drawString(this.font, "发射时序中 · 禁止换弹", x + 8, y + 62, 0xFFFF5A5A, false);
        } else {
            gg.drawString(this.font, "1-4 选择发射弹位 · 拖入导弹装填 · ESC 关闭",
                    x + 8, y + 62, DIM, false);
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode >= GLFW.GLFW_KEY_1 && keyCode <= GLFW.GLFW_KEY_4) {
            int index = keyCode - GLFW.GLFW_KEY_1;
            if (index < TelLauncherEntity.MISSILE_SLOTS && this.menu.tel() != null) {
                ClientPlayNetworking.send(new TelMissileSlotPayload(
                        this.menu.tel().getId(),
                        TelMissileSlotPayload.ACTION_SELECT, -1, index));
            }
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private static void frame(GuiGraphics gg, int x, int y, int w, int h, int color) {
        gg.fill(x, y, x + w, y + 1, color);
        gg.fill(x, y + h - 1, x + w, y + h, color);
        gg.fill(x, y, x + 1, y + h, color);
        gg.fill(x + w - 1, y, x + w, y + h, color);
    }
}
