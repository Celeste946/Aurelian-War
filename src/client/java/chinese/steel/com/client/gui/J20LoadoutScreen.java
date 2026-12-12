package chinese.steel.com.client.gui;

import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.net.J20LoadoutRefillPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;

/**
 * <b>J-20 挂载界面</b>（对齐 {@code B2LoadoutScreen} 的扁平半透明风格）。
 *
 * <p>由「蹲下右键机体」触发：服务端下发 {@code J20LoadoutOpenPayload} 后客户端
 * 打开。界面只是「读同步字段 + 发包」的薄壳，不持有服务端状态。
 *
 * <h2>挂载清单（除核弹外全部可挂）</h2>
 * <ul>
 *   <li><b>格斗弹通道（左键）</b> / <b>中距弹通道（右键）</b>：只显示弹药舱里
 *       下一发实际装填的型号；任意导弹都能放进任意导弹格，同一挂架可以混装；</li>
 *   <li><b>核弹头武器</b>：ICBM 核导弹不适用本机挂架，条目置灰标注——明确
 *       「除核弹之外都可携带」的边界。</li>
 * </ul>
 *
 * <p>弹种不再由玩家手动选择，而是由弹药舱内容决定；本界面只负责显示与地勤补给。
 */
public class J20LoadoutScreen extends Screen {

    private static final int WIDTH = 300;
    private static final int HEIGHT = 208;

    private static final int RACK_X = 10;
    private static final int RACK_W = WIDTH - 20;

    /** 格斗弹挂架区（AIM-9）。 */
    private static final int SRAM_Y = 32;
    /** 中距弹挂架区（AIM-120）。 */
    private static final int MRAAM_Y = 94;
    /** 单条选项高度。 */
    private static final int ITEM_H = 28;
    /** 补给按钮。 */
    private static final int BTN_Y = 156;
    private static final int BTN_H = 20;

    private static final int BG = 0xB4000000;
    private static final int DIVIDER = 0x24FFFFFF;
    private static final int TEXT = 0xFFE6E6E6;
    private static final int DIM = 0xFF9A9A9A;
    private static final int ACCENT = 0xFF9ADF8C;
    private static final int ITEM_SELECTED = 0x2EFFFFFF;
    private static final int BTN_BG = 0x24FFFFFF;
    private static final int BTN_HOVER = 0x3AFFFFFF;
    private static final int BTN_DISABLED = 0x12FFFFFF;

    private final J20Entity jet;
    private int left;
    private int top;

    public J20LoadoutScreen(J20Entity jet) {
        super(Component.literal("J-20 挂载 · 空空导弹"));
        this.jet = jet;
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
        gg.drawString(this.font, "装什么型号就挂什么模型、打什么型号 · 核弹头武器不适用本机",
                x + 12, y + 19, DIM, false);

        boolean grounded = this.jet.onGround();

        // ---- 挂架型号：只显示弹药舱里实际装填的型号，不再提供切换 ----
        this.drawLoadedRow(gg, "格斗弹通道（左键）", J20Entity.sramModelName(this.jet.sramModel()),
                this.jet.sramLeft(), J20Entity.SRAM_CAPACITY, y + SRAM_Y);
        this.drawLoadedRow(gg, "中距弹通道（右键）", J20Entity.aamModelName(this.jet.aamModel()),
                this.jet.aamLeft(), J20Entity.AAM_CAPACITY, y + MRAAM_Y);
        gg.drawString(this.font, "任意导弹都能放进任意导弹格，同一挂架可以混装",
                x + RACK_X, y + MRAAM_Y + ITEM_H + 10, DIM, false);

        // ---- 补给按钮 ----
        int bx = x + 12;
        int by = y + BTN_Y;
        boolean hover = mouseX >= bx && mouseX < bx + RACK_W
                && mouseY >= by && mouseY < by + BTN_H;
        gg.fill(bx, by, bx + RACK_W, by + BTN_H,
                grounded ? (hover ? BTN_HOVER : BTN_BG) : BTN_DISABLED);
        String label = grounded
                ? "地勤补给 · 装满格斗弹 " + this.jet.sramLeft() + "/4 · 中距弹 "
                + this.jet.aamLeft() + "/8 · 机体维修"
                : "地勤补给（需降落在地面）";
        gg.drawString(this.font, label, bx + (RACK_W - this.font.width(label)) / 2,
                by + 6, grounded ? TEXT : DIM, true);

        String footer = grounded
                ? "左键补给 / 维修 · ESC 关闭"
                : "地勤补给需机体落地 · ESC 关闭";
        gg.drawString(this.font, footer, x + 12, y + HEIGHT - 15, 0xFF808080, false);

        super.render(gg, mouseX, mouseY, partialTick);
    }

    /**
     * 画一条只读挂架状态：标题 / 当前实际型号 / 余量。
     *
     * <p>型号不是玩家选的，而是 {@link J20Entity#onAmmoBayChanged()} 根据弹药舱
     * 里的物品自动同步到实体的；这里只负责显示，避免「界面写一套、实际打另一套」。
     */
    private void drawLoadedRow(GuiGraphics gg, String title, String model,
                               int count, int capacity, int absY) {
        int x = this.left + RACK_X;
        int y = absY;
        gg.fill(x, y, x + RACK_W, y + ITEM_H, ITEM_SELECTED);
        int markX = this.left + 18;
        gg.fill(markX, y + 6, markX + 8, y + 14, ACCENT);
        gg.drawString(this.font, title + " · " + model, markX + 14, y + 6, ACCENT, true);
        gg.drawString(this.font, "该通道下一发型号（由弹药舱内容决定）",
                markX + 14, y + 17, DIM, false);
        String amount = count + " / " + capacity;
        gg.drawString(this.font, amount,
                this.left + RACK_X + RACK_W - 14 - this.font.width(amount),
                y + 6, count <= 0 ? 0xFFD06A5A : TEXT, true);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        boolean grounded = this.jet.onGround();
        // 弹种已改为自动跟随弹药舱，这里只剩补给按钮
        int bx = this.left + 12;
        int by = this.top + BTN_Y;
        if (mouseX >= bx && mouseX < bx + RACK_W
                && mouseY >= by && mouseY < by + BTN_H) {
            if (grounded) {
                ClientPlayNetworking.send(new J20LoadoutRefillPayload(this.jet.getId()));
                this.playClick(1.0F);
            } else {
                this.playClick(0.6F);
            }
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private void playClick(float pitch) {
        if (this.minecraft != null) {
            this.minecraft.getSoundManager().play(
                    SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, pitch));
        }
    }
}
