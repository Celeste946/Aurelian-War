package chinese.steel.com.client.gui;

import chinese.steel.com.entity.AircraftAmmoBay;
import chinese.steel.com.entity.AmmoBayHost;
import chinese.steel.com.menu.AircraftAmmoMenu;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import org.jetbrains.annotations.Nullable;

/**
 * <b>机载弹药舱界面</b>：原版潜影盒/箱子版式（3×9），蹲下 + 右键机体打开。
 *
 * <h2>槽位分区提示</h2>
 * 每格只接收一类弹药（见 {@link AmmoBayHost.Group}）。纯箱子纹理无法表达分区，
 * 因此在槽位底图上叠一层低 alpha 分类色；悬停空格时用 tooltip 说明该格收什么。
 * 锁定格（本机不支持的弹种）加一层暗色，避免玩家反复尝试放入。
 *
 * <h2>弹种</h2>
 * 导弹格不再按弹种分家：任意导弹都能放进任意导弹格，同一挂架可以混装。
 * 装进去的是哪种型号，翼下就挂哪种模型、打出去就是哪种弹。
 */
public class AircraftAmmoScreen extends AbstractContainerScreen<AircraftAmmoMenu> {

    private static final ResourceLocation TEXTURE =
            new ResourceLocation("textures/gui/container/shulker_box.png");

    private static final int BAY_COLS = 9;
    private static final int BAY_ROWS = 3;

    public AircraftAmmoScreen(AircraftAmmoMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageHeight = 166;
        this.inventoryLabelY = this.imageHeight - 94;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void renderBg(GuiGraphics gg, float partialTick, int mouseX, int mouseY) {
        gg.blit(TEXTURE, this.leftPos, this.topPos, 0, 0, this.imageWidth, this.imageHeight);
        AircraftAmmoBay bay = bay();
        if (bay == null) {
            return;
        }
        for (int i = 0; i < AircraftAmmoBay.SIZE; i++) {
            int x = this.leftPos + 8 + (i % BAY_COLS) * 18;
            int y = this.topPos + 18 + (i / BAY_COLS) * 18;
            gg.fill(x, y, x + 16, y + 16, tint(bay.groupAt(i)));
        }
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        super.render(gg, mouseX, mouseY, partialTick);
        // 空格 tooltip：说明该格接收哪类弹药（箱子纹理本身无法表达分区）
        AircraftAmmoBay bay = bay();
        if (bay != null && this.hoveredSlot != null && !this.hoveredSlot.hasItem()
                && this.hoveredSlot.index < AircraftAmmoBay.SIZE) {
            AmmoBayHost.Group group = bay.groupAt(this.hoveredSlot.index);
            if (group != null) {
                gg.renderTooltip(this.font, java.util.List.of(Component.literal(groupName(group))),
                        java.util.Optional.empty(), mouseX, mouseY);
            }
        }
    }

    @Nullable
    private AircraftAmmoBay bay() {
        AmmoBayHost host = this.menu.host();
        return host != null ? host.ammoBay() : null;
    }

    private static String groupName(AmmoBayHost.Group group) {
        return switch (group) {
            case CANNON -> "机炮炮弹箱";
            case SRAM -> "格斗弹通道（左键）· 任意导弹";
            case MRAAM -> "中距弹通道（右键）· 任意导弹";
            case PARACHUTE -> "降落伞（应急装备）";
        };
    }

    private static int tint(@Nullable AmmoBayHost.Group group) {
        if (group == null) {
            return 0x55000000;
        }
        return switch (group) {
            case CANNON -> 0x33FFB347;
            case SRAM -> 0x334FC3F7;
            case MRAAM -> 0x3366BB6A;
            case PARACHUTE -> 0x33FFD54F;
        };
    }
}
