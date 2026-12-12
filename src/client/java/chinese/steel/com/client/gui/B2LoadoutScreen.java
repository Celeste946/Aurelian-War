package chinese.steel.com.client.gui;

import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.GravityBombEntity;
import chinese.steel.com.net.B2LoadoutRefillPayload;
import chinese.steel.com.net.B2LoadoutSelectPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;

/**
 * <b>B-2 弹舱挂载界面</b>（无边框半透明黑底）。
 *
 * <p>由「蹲下右键机体」触发：服务端下发 {@code B2LoadoutOpenPayload} 后客户端打开。
 * 界面只是「读同步字段 + 发包」的薄壳，不持有服务端状态。
 *
 * <h2>弹舱版式</h2>
 * 不再用两行文字列表，而是按轰炸机弹舱画两组挂架：
 * <ul>
 *   <li><b>核航弹挂架</b>：6 个弹位，1×6；</li>
 *   <li><b>GBU-57 挂架</b>：16 个弹位，2×8；</li>
 *   <li>实心弹位 = 还有弹，暗格 = 已打空；两组独立计数，可随时切换；</li>
 *   <li>当前挂架高亮；点击挂架切换弹种，点击下方按钮地勤补给。</li>
 * </ul>
 *
 * <p>视觉仍沿用本项目的扁平半透明风格：单层 {@code 0xB4000000} 黑底、无斜面边框；
 * 选中/悬停只用低透明度白块区分。刻意不调用 {@code renderBackground}。
 */
public class B2LoadoutScreen extends Screen {

    private static final int WIDTH = 300;
    private static final int HEIGHT = 232;

    private static final int RACK_X = 10;
    private static final int RACK_W = WIDTH - 20;

    /** 核航弹挂架区（相对面板）。 */
    private static final int NUKE_RACK_Y = 32;
    private static final int NUKE_RACK_H = 42;
    /** GBU-57 挂架区。 */
    private static final int GBU_RACK_Y = 80;
    private static final int GBU_RACK_H = 62;

    /** 补给按钮。 */
    private static final int BTN_Y = 154;
    private static final int BTN_H = 20;

    /** 面板底色：半透明黑（约 70% 不透明），无描边。 */
    private static final int BG = 0xB4000000;
    /** 区块之间的细分隔线（极淡，不算边框）。 */
    private static final int DIVIDER = 0x24FFFFFF;
    private static final int TEXT = 0xFFE6E6E6;
    private static final int DIM = 0xFF9A9A9A;
    private static final int ACCENT = 0xFF9ADF8C;
    /** 选中/悬停挂架：低透明度白块。 */
    private static final int RACK_SELECTED = 0x2EFFFFFF;
    private static final int RACK_HOVER = 0x16FFFFFF;
    /** 弹位：实心 = 有弹，空格 = 已打空。 */
    private static final int SLOT_NUKE = 0xCCD06A5A;
    private static final int SLOT_GBU = 0xCC9ADF8C;
    private static final int SLOT_EMPTY = 0x12FFFFFF;
    private static final int SLOT_INNER = 0x22FFFFFF;
    private static final int BTN_BG = 0x24FFFFFF;
    private static final int BTN_HOVER = 0x3AFFFFFF;
    private static final int BTN_DISABLED = 0x12FFFFFF;

    private final B2BomberEntity bomber;
    private int left;
    private int top;

    public B2LoadoutScreen(B2BomberEntity bomber) {
        super(Component.literal("B-2 弹舱 · 挂载"));
        this.bomber = bomber;
    }

    @Override
    protected void init() {
        this.left = (this.width - WIDTH) / 2;
        this.top = (this.height - HEIGHT) / 2;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        int x = this.left;
        int y = this.top;
        gg.fill(x, y, x + WIDTH, y + HEIGHT, BG);
        gg.fill(x + 12, y + 28, x + WIDTH - 12, y + 29, DIVIDER);

        gg.drawString(this.font, this.title, x + 12, y + 8, TEXT, false);
        gg.drawString(this.font, "旋转挂架 · 核航弹 / GBU-57 独立计数",
                x + 12, y + 19, DIM, false);

        int selected = this.bomber.selectedBombType();
        this.drawRack(gg, "核航弹  NUKE", this.bomber.nukesLeft(),
                B2BomberEntity.NUKE_CAPACITY, 6, 1, 26, 16, 4,
                NUKE_RACK_Y, NUKE_RACK_H, 50, SLOT_NUKE, 1,
                selected, mouseX, mouseY);
        this.drawRack(gg, "GBU-57 常规航弹", this.bomber.bombsLeft(),
                B2BomberEntity.BOMB_CAPACITY, 8, 2, 24, 14, 3,
                GBU_RACK_Y, GBU_RACK_H, 98, SLOT_GBU, 0,
                selected, mouseX, mouseY);

        // ---- 投放条件 / 当前挂架 ----
        int selectedCount = this.bomber.selectedAmmoLeft();
        boolean bayOpen = this.bomber.bay(1.0F) > 0.85F;
        String selectedName = bombTypeName(selected);
        String status = selectedCount > 0
                ? "投放条件：弹舱" + (bayOpen ? "已开" : "未开")
                + " · " + selectedName + " " + selectedCount + " 枚"
                : "当前弹种已空 · 投弹时自动切换另一种";
        gg.drawString(this.font, status, x + 12, y + 176,
                selectedCount > 0 ? (bayOpen ? ACCENT : TEXT) : 0xFFD06A5A, false);

        // ---- 补给按钮 ----
        int bx = x + 12;
        int by = y + BTN_Y;
        int bw = RACK_W;
        boolean hover = mouseX >= bx && mouseX < bx + bw && mouseY >= by && mouseY < by + BTN_H;
        boolean grounded = this.bomber.onSolidGround();
        gg.fill(bx, by, bx + bw, by + BTN_H,
                grounded ? (hover ? BTN_HOVER : BTN_BG) : BTN_DISABLED);
        String label = grounded
                ? "地勤补给 · 装满核弹 " + this.bomber.nukesLeft() + "/6 · GBU "
                + this.bomber.bombsLeft() + "/16"
                : "地勤补给（需降落在地面）";
        gg.drawString(this.font, label, bx + (bw - this.font.width(label)) / 2, by + 6,
                grounded ? TEXT : DIM, true);

        gg.drawString(this.font, "左键选择挂架 / 补给 · 空中滚轮切换 · ESC 关闭",
                x + 12, y + HEIGHT - 15, 0xFF808080, false);

        super.render(gg, mouseX, mouseY, partialTick);
    }

    /**
     * 画一组挂架：标题 + 容量 + 弹位格。
     *
     * @param type 0 = GBU，1 = 核航弹（与 {@link B2LoadoutSelectPayload} 一致）
     */
    private void drawRack(GuiGraphics gg, String name, int count, int capacity,
                          int cols, int rows, int cellW, int cellH, int gap,
                          int rackY, int rackH, int gridY, int slotColor, int type,
                          int selected, int mouseX, int mouseY) {
        int x = this.left + RACK_X;
        int y = this.top + rackY;
        boolean isSelected = selected == type;
        boolean hovered = mouseX >= x && mouseX < x + RACK_W
                && mouseY >= y && mouseY < y + rackH;

        if (isSelected) {
            gg.fill(x, y, x + RACK_W, y + rackH, RACK_SELECTED);
        } else if (hovered) {
            gg.fill(x, y, x + RACK_W, y + rackH, RACK_HOVER);
        }

        int markX = this.left + 18;
        int markY = y + 6;
        gg.fill(markX, markY, markX + 8, markY + 8, isSelected ? ACCENT : 0x40FFFFFF);
        gg.drawString(this.font, name, markX + 14, y + 6, isSelected ? ACCENT : TEXT, true);

        String amount = count + " / " + capacity;
        gg.drawString(this.font, amount,
                this.left + WIDTH - 18 - this.font.width(amount), y + 6,
                count > 0 ? TEXT : 0xFFD06A5A, true);

        int gridW = cols * cellW + (cols - 1) * gap;
        int gx = this.left + (WIDTH - gridW) / 2;
        int gy = this.top + gridY;
        for (int i = 0; i < capacity; i++) {
            int col = i % cols;
            int row = i / cols;
            int sx = gx + col * (cellW + gap);
            int sy = gy + row * (cellH + gap);
            gg.fill(sx, sy, sx + cellW, sy + cellH,
                    i < count ? slotColor : SLOT_EMPTY);
            if (i < count) {
                gg.fill(sx + 2, sy + 2, sx + cellW - 2, sy + cellH - 2, SLOT_INNER);
            }
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        // 核航弹挂架
        if (this.hitRack(mouseX, mouseY, NUKE_RACK_Y, NUKE_RACK_H)) {
            return this.selectRack(1);
        }
        // GBU-57 挂架
        if (this.hitRack(mouseX, mouseY, GBU_RACK_Y, GBU_RACK_H)) {
            return this.selectRack(0);
        }
        // 补给按钮
        int bx = this.left + 12;
        int by = this.top + BTN_Y;
        if (mouseX >= bx && mouseX < bx + RACK_W
                && mouseY >= by && mouseY < by + BTN_H) {
            if (this.bomber.onSolidGround()) {
                ClientPlayNetworking.send(new B2LoadoutRefillPayload(this.bomber.getId()));
                this.playClick(1.0F);
            } else {
                this.playClick(0.6F);
            }
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private boolean hitRack(double mouseX, double mouseY, int rackY, int rackH) {
        int x = this.left + RACK_X;
        int y = this.top + rackY;
        return mouseX >= x && mouseX < x + RACK_W
                && mouseY >= y && mouseY < y + rackH;
    }

    private boolean selectRack(int type) {
        int count = type == 1 ? this.bomber.nukesLeft() : this.bomber.bombsLeft();
        if (count <= 0) {
            // 弹种已空：允许查看，但不发切换包，避免切过去投不出来
            this.playClick(0.6F);
            return true;
        }
        ClientPlayNetworking.send(new B2LoadoutSelectPayload(this.bomber.getId(), type));
        this.playClick(1.0F);
        return true;
    }

    private void playClick(float pitch) {
        if (this.minecraft != null) {
            this.minecraft.getSoundManager().play(
                    SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, pitch));
        }
    }

    /** 供客户端渲染的弹种显示名（HUD 也用）。 */
    public static String bombTypeName(int type) {
        return type == GravityBombEntity.TYPE_NUKE ? "核航弹" : "GBU-57";
    }
}
