package chinese.steel.com.client.gui;

import chinese.steel.com.client.input.VehicleInputMode;
import chinese.steel.com.client.input.VehicleKey;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * <b>载具独立按键面板</b>（与「选项 → 控制」完全隔离）。
 *
 * <p>里面列的 {@link VehicleKey} 不注册进原版 KeyMapping 池，因此：
 * <ul>
 *   <li>不会和任何模组抢同一个键位冲突池，重键也不报警；</li>
 *   <li>只在坐进本模组载具（{@code VehicleInputMode} 模态开启）时生效；</li>
 *   <li>基础操纵（WASD / 空格 / 鼠标左右键）默认跟随原版绑定，这里显示的是
 *       它们当前的实际键；玩家也可以单独覆盖，只影响载具内。</li>
 * </ul>
 *
 * <p>操作：点击条目 → 按任意键绑定；右键条目 → 恢复该项默认；
 * Delete / Backspace → 清除覆盖；底部按钮一次重置全部。
 */
public final class VehicleKeysScreen extends Screen {

    private static final int ROW_HEIGHT = 20;
    private static final int BUTTON_HEIGHT = 18;
    private static final int GAP = 6;

    private record Entry(VehicleKey key, Button button) {
    }

    private final List<Entry> entries = new ArrayList<>();
    private VehicleKey listening;
    private int scroll;
    private int maxScroll;
    private int columns;
    private int buttonWidth;
    private int viewTop;
    private int viewBottom;

    public VehicleKeysScreen() {
        super(Component.translatable("screen.chinas-heavy-duty-steel-vehicles.vehicle_keys"));
    }

    @Override
    protected void init() {
        entries.clear();
        listening = null;
        scroll = 0;

        viewTop = 32;
        int resetY = this.height - 30;
        viewBottom = resetY - 18;

        columns = this.width >= 420 ? 3 : 2;
        buttonWidth = (this.width - 16 - (columns - 1) * GAP) / columns;

        VehicleKey[] keys = VehicleKey.values();
        int rows = Mth.ceil(keys.length / (float) columns);
        maxScroll = Math.max(0, rows * ROW_HEIGHT - (viewBottom - viewTop));

        for (int i = 0; i < keys.length; i++) {
            VehicleKey key = keys[i];
            Button button = Button.builder(label(key), b -> listening = key)
                    .bounds(0, 0, buttonWidth, BUTTON_HEIGHT)
                    .build();
            entries.add(new Entry(key, button));
            addRenderableWidget(button);
        }

        addRenderableWidget(Button.builder(
                        Component.translatable("screen.chinas-heavy-duty-steel-vehicles.reset_all"),
                        b -> VehicleInputMode.resetAll())
                .bounds(this.width / 2 - 80, resetY, 160, 20)
                .build());

        applyScroll();
        updateLabels();
    }

    @Override
    public void tick() {
        super.tick();
        updateLabels();
    }

    private Component label(VehicleKey key) {
        MutableComponent name = Component.translatable(key.labelKey());
        if (listening == key) {
            return name.withStyle(ChatFormatting.YELLOW)
                    .append(Component.literal(": ").withStyle(ChatFormatting.DARK_GRAY))
                    .append(Component.translatable(
                            "screen.chinas-heavy-duty-steel-vehicles.press_key")
                            .withStyle(ChatFormatting.YELLOW));
        }
        if (VehicleInputMode.isOverridden(key)) {
            name.withStyle(ChatFormatting.AQUA);
        }
        return name.append(Component.literal(": ").withStyle(ChatFormatting.DARK_GRAY))
                .append(VehicleInputMode.binding(key).getDisplayName()
                        .copy().withStyle(ChatFormatting.WHITE));
    }

    private void updateLabels() {
        for (Entry entry : entries) {
            entry.button().setMessage(label(entry.key()));
        }
    }

    private void applyScroll() {
        scroll = Mth.clamp(scroll, 0, maxScroll);
        int left = (this.width - (columns * buttonWidth + (columns - 1) * GAP)) / 2;
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            int col = i % columns;
            int row = i / columns;
            int x = left + col * (buttonWidth + GAP);
            int y = viewTop + row * ROW_HEIGHT - scroll;
            entry.button().setX(x);
            entry.button().setY(y);
            entry.button().visible = y >= viewTop && y + BUTTON_HEIGHT <= viewBottom;
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);
        graphics.drawCenteredString(this.font,
                Component.translatable("screen.chinas-heavy-duty-steel-vehicles.scroll_hint"),
                this.width / 2, this.height - 44, 0x808080);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (mouseY >= viewTop && mouseY <= viewBottom && maxScroll > 0) {
            scroll -= (int) Math.round(delta * ROW_HEIGHT * 2);
            applyScroll();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (listening != null) {
            // 监听期间左键也是绑定目标（放在 super 之前，避免误触其他按钮）。
            VehicleInputMode.setBinding(listening,
                    InputConstants.Type.MOUSE.getOrCreate(button));
            listening = null;
            updateLabels();
            return true;
        }
        if (button == 1) {
            // 右键条目 = 清除该项覆盖，回到「跟随原版 / 默认键」。
            for (Entry entry : entries) {
                if (entry.button().visible && entry.button().isMouseOver(mouseX, mouseY)) {
                    VehicleInputMode.clearBinding(entry.key());
                    updateLabels();
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (listening != null) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                listening = null;
                updateLabels();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_DELETE || keyCode == GLFW.GLFW_KEY_BACKSPACE) {
                VehicleInputMode.clearBinding(listening);
                listening = null;
                updateLabels();
                return true;
            }
            VehicleInputMode.setBinding(listening,
                    InputConstants.Type.KEYSYM.getOrCreate(keyCode));
            listening = null;
            updateLabels();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
}
