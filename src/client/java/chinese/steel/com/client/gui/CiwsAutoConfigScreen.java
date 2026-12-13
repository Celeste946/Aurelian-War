package chinese.steel.com.client.gui;

import chinese.steel.com.entity.Type1130Entity;
import chinese.steel.com.net.CiwsAutoConfigPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/**
 * 1130 近防炮自动模式配置界面（火控面板「自动模式…」进入）。
 *
 * 配置三件事：拦截导弹、攻击敌对生物（原版 {@link Checkbox}）、交战半径（原版滑块）。
 * 「保存并启用」在至少勾选一类目标时才可用——自动模式必须先配置才能工作，
 * 服务端还会再复核一遍（mask == 0 的包直接丢弃），界面禁用只是提前提示。
 *
 * 控件全部原版（自带原版纹理），界面本身仍是「读同步字段 + 发包」的薄壳。
 */
public class CiwsAutoConfigScreen extends Screen {

    private static final int WIDTH = 240;
    private static final int HEIGHT = 158;

    /** 面板底色：半透明黑（约 70% 不透明），无边框（与 B-2 / J-20 界面同一风格）。 */
    private static final int PANEL = 0xB4000000;
    private static final int TEXT = 0xFFE8F0F8;
    private static final int DIM = 0xFF9AA8B4;
    private static final int HINT = 0xFF6E7E8C;

    private final Type1130Entity turret;

    private Checkbox cbMissile;
    private Checkbox cbMob;
    private RangeSlider rangeSlider;
    private Button saveButton;
    /** 当前滑块语义半径（格）：applyValue 回写，resize 重建控件时也用它恢复。 */
    private int rangeValue;

    public CiwsAutoConfigScreen(Type1130Entity turret) {
        super(Component.literal("1130 近防炮 · 自动模式配置"));
        this.turret = turret;
        this.rangeValue = Mth.clamp(turret.autoRange(),
                Type1130Entity.AUTO_RANGE_MIN, (int) Type1130Entity.RANGE);
    }

    @Override
    protected void init() {
        int x = (this.width - WIDTH) / 2;
        int y = (this.height - HEIGHT) / 2;

        this.cbMissile = new Checkbox(x + 24, y + 30, 180, 20,
                Component.literal("拦截来袭导弹（洲际导弹）"),
                (this.turret.autoMask() & Type1130Entity.MASK_MISSILE) != 0);
        this.cbMob = new Checkbox(x + 24, y + 54, 180, 20,
                Component.literal("攻击敌对生物（僵尸/骷髅等）"),
                (this.turret.autoMask() & Type1130Entity.MASK_MOB) != 0);
        this.rangeSlider = new RangeSlider(x + 24, y + 82, WIDTH - 48, 20,
                sliderFraction(this.rangeValue));
        this.saveButton = Button.builder(Component.literal("保存并启用"),
                        b -> this.save())
                .bounds(x + 24, y + 114, 92, 20).build();
        Button back = Button.builder(Component.literal("返回"),
                        b -> this.minecraft.setScreen(new CiwsControlScreen(this.turret)))
                .bounds(x + WIDTH - 24 - 92, y + 114, 92, 20).build();

        this.addRenderableWidget(this.cbMissile);
        this.addRenderableWidget(this.cbMob);
        this.addRenderableWidget(this.rangeSlider);
        this.addRenderableWidget(this.saveButton);
        this.addRenderableWidget(back);
    }

    @Override
    public void tick() {
        super.tick();
        if (!this.turret.isAlive() || this.turret.isRemoved()) {
            this.onClose();
            return;
        }
        // 至少一类目标才允许启用；勾选状态每 tick 刷新（Checkbox 无独立回调）
        if (this.saveButton != null && this.cbMissile != null && this.cbMob != null) {
            this.saveButton.active = this.cbMissile.selected() || this.cbMob.selected();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void save() {
        int mask = (this.cbMissile.selected() ? Type1130Entity.MASK_MISSILE : 0)
                | (this.cbMob.selected() ? Type1130Entity.MASK_MOB : 0);
        ClientPlayNetworking.send(new CiwsAutoConfigPayload(this.turret.getId(),
                mask, this.rangeValue));
        this.onClose();
    }

    private static double sliderFraction(int range) {
        return Mth.clamp((range - Type1130Entity.AUTO_RANGE_MIN)
                / (Type1130Entity.RANGE - Type1130Entity.AUTO_RANGE_MIN), 0.0D, 1.0D);
    }

    /**
     * 交战半径滑块：value ∈ [0,1] 线性映射 24..180 格，applyValue 回写整数格。
     */
    private class RangeSlider extends AbstractSliderButton {

        private RangeSlider(int x, int y, int w, int h, double value) {
            super(x, y, w, h, Component.empty(), value);
            this.updateMessage();
        }

        @Override
        protected void updateMessage() {
            this.setMessage(Component.literal(
                    "交战半径：" + CiwsAutoConfigScreen.this.rangeValue + " 格"));
        }

        @Override
        protected void applyValue() {
            CiwsAutoConfigScreen.this.rangeValue = Type1130Entity.AUTO_RANGE_MIN
                    + (int) Math.round(this.value * (Type1130Entity.RANGE
                            - Type1130Entity.AUTO_RANGE_MIN));
        }
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        int x = (this.width - WIDTH) / 2;
        int y = (this.height - HEIGHT) / 2;

        // 半透明黑底、无边框：不调 renderBackground，世界透过面板可见（B-2 同款）
        gg.fill(x, y, x + WIDTH, y + HEIGHT, PANEL);

        gg.drawString(this.font, this.title, x + 12, y + 8, TEXT, false);
        gg.drawString(this.font, "至少勾选一类目标，自动模式才会工作",
                x + 12, y + HEIGHT - 14, HINT, false);
        String tip = this.turret.mode() == Type1130Entity.MODE_AUTO
                ? "当前：自动交战中（保存后立即按新配置运行）" : "当前：未启用自动模式";
        gg.drawString(this.font, tip, x + 12, y + HEIGHT - 26, DIM, false);

        super.render(gg, mouseX, mouseY, partialTick);
    }
}
