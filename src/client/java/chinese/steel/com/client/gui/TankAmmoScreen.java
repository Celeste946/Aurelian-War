package chinese.steel.com.client.gui;

import chinese.steel.com.entity.tank.M1A2Entity;
import chinese.steel.com.menu.TankAmmoMenu;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;

/**
 * <b>坦克弹药架界面</b>：原版箱子版式（3 行 + 玩家背包）。
 *
 * <p>背景<b>不新增任何贴图</b>：直接用原版 {@code textures/gui/container/generic_54.png}
 * 拼两段 —— 上半取「标题栏 + 3 行格子」（{@code rows * 18 + 17} 高），下半取原版
 * 玩家背包那一段（源 v=126、高 96）。这与原版 {@code ContainerScreen} 对任意行数
 * 箱子的画法完全一致，所以 3 行箱子看起来就是「原版箱子」。
 *
 * <p>槽位坐标与 {@link TankAmmoMenu} 一一对应（原版 {@code ChestMenu(rows=3)} 的排布）。
 */
public class TankAmmoScreen extends AbstractContainerScreen<TankAmmoMenu> {

    private static final ResourceLocation BACKGROUND =
            new ResourceLocation("textures/gui/container/generic_54.png");
    /** 弹药架行数。 */
    private static final int ROWS = 3;
    /** 摘要文字颜色（原版容器标题的深灰）。 */
    private static final int SUMMARY = 0xFF404040;

    public TankAmmoScreen(TankAmmoMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = 176;
        this.imageHeight = 114 + ROWS * 18;
        this.inventoryLabelY = this.imageHeight - 94;
        this.titleLabelY = 6;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void renderBg(GuiGraphics gg, float partialTick, int mouseX, int mouseY) {
        int x = this.leftPos;
        int y = this.topPos;
        // 上半：标题栏 + ROWS 行格子
        gg.blit(BACKGROUND, x, y, 0.0F, 0.0F, this.imageWidth, ROWS * 18 + 17, 256, 256);
        // 下半：玩家背包（源 v = 126 起的 96 px）
        gg.blit(BACKGROUND, x, y + ROWS * 18 + 17, 0.0F, 126.0F,
                this.imageWidth, 96, 256, 256);
    }

    @Override
    protected void renderLabels(GuiGraphics gg, int mouseX, int mouseY) {
        super.renderLabels(gg, mouseX, mouseY);
        // 标题行右侧补一句备弹摘要：容器内容 = 备弹，玩家不用数格子
        M1A2Entity tank = this.menu.tank();
        if (tank == null) {
            return;
        }
        String summary = "主炮 " + tank.shellAmmo() + " 发 · 机枪 " + tank.mgAmmo() + " 发";
        gg.drawString(this.font, summary,
                this.imageWidth - 8 - this.font.width(summary), this.titleLabelY,
                SUMMARY, false);
    }
}
