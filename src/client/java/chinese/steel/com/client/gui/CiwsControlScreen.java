package chinese.steel.com.client.gui;

import chinese.steel.com.entity.Type1130Entity;
import chinese.steel.com.net.CiwsModePayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * 1130 近防炮火控面板（右键炮塔打开）。
 *
 * 两个模式入口 + 停机：
 * - 「手动操控」：请求登炮操作（服务端复核后骑乘），鼠标瞄准、左键开火；
 * - 「自动模式…」：进入配置界面（目标类型 + 交战半径），保存后才工作；
 * - 「停机」：任何模式回待机。
 *
 * 界面只是「读同步字段 + 发包」的薄壳（与 B-2 / J-20 挂载界面同一模式），不持有服务端状态。
 * 按钮全部用原版 {@link Button} 控件（自带原版纹理），不自制贴图。
 */
public class CiwsControlScreen extends Screen {

    private static final int WIDTH = 220;
    private static final int HEIGHT = 148;

    /** 面板底色：半透明黑（约 70% 不透明），无边框（与 B-2 / J-20 界面同一风格）。 */
    private static final int PANEL = 0xB4000000;
    private static final int TEXT = 0xFFE8F0F8;
    private static final int DIM = 0xFF9AA8B4;
    private static final int HINT = 0xFF6E7E8C;
    private static final int ACCENT = 0xFF9ADF8C;

    private final Type1130Entity turret;

    public CiwsControlScreen(Type1130Entity turret) {
        super(Component.literal("1130 近防炮 · 火控面板"));
        this.turret = turret;
    }

    @Override
    protected void init() {
        int x = (this.width - WIDTH) / 2;
        int y = (this.height - HEIGHT) / 2;

        this.addRenderableWidget(Button.builder(
                        Component.literal("手动操控（登炮操作）"),
                        b -> this.sendMode(Type1130Entity.MODE_MANUAL))
                .bounds(x + 15, y + 54, WIDTH - 30, 20).build());
        this.addRenderableWidget(Button.builder(
                        Component.literal("自动模式…"),
                        b -> this.minecraft.setScreen(new CiwsAutoConfigScreen(this.turret)))
                .bounds(x + 15, y + 80, 92, 20).build());
        this.addRenderableWidget(Button.builder(
                        Component.literal("停机"),
                        b -> this.sendMode(Type1130Entity.MODE_IDLE))
                .bounds(x + WIDTH - 15 - 92, y + 80, 92, 20).build());
        this.addRenderableWidget(Button.builder(
                        Component.literal("关闭"),
                        b -> this.onClose())
                .bounds(x + 15, y + 106, WIDTH - 30, 20).build());
    }

    @Override
    public void tick() {
        super.tick();
        // 炮塔被打掉/卸载时立刻退出，避免界面悬在幽灵实体上
        if (!this.turret.isAlive() || this.turret.isRemoved()) {
            this.onClose();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void sendMode(int mode) {
        ClientPlayNetworking.send(new CiwsModePayload(this.turret.getId(), (byte) mode));
        this.onClose();
    }

    private Component modeText() {
        int mask = this.turret.autoMask();
        return switch (this.turret.mode()) {
            case Type1130Entity.MODE_MANUAL -> Component.literal("模式：手动操控 · 操作员在炮位");
            case Type1130Entity.MODE_AUTO -> {
                if (mask == 0) {
                    yield Component.literal("模式：自动（未配置 · 不工作）");
                }
                StringBuilder sb = new StringBuilder("模式：自动交战 · ");
                if ((mask & Type1130Entity.MASK_MISSILE) != 0) {
                    sb.append("拦截导弹 ");
                }
                if ((mask & Type1130Entity.MASK_MOB) != 0) {
                    sb.append("攻击生物 ");
                }
                sb.append("· 半径 ").append(this.turret.autoRange()).append(" 格");
                yield Component.literal(sb.toString());
            }
            default -> Component.literal("模式：待机");
        };
    }

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTick) {
        int x = (this.width - WIDTH) / 2;
        int y = (this.height - HEIGHT) / 2;

        // 半透明黑底、无边框：不调 renderBackground，世界透过面板可见（B-2 同款）
        gg.fill(x, y, x + WIDTH, y + HEIGHT, PANEL);

        gg.drawString(this.font, this.title, x + 12, y + 8, TEXT, false);
        gg.drawString(this.font, this.modeText(), x + 12, y + 22, ACCENT, false);
        gg.drawString(this.font, String.format("装甲 %.0f/%.0f · 热量 %d%%",
                        this.turret.health(), Type1130Entity.MAX_HEALTH,
                        this.turret.heatPct()),
                x + 12, y + 34, DIM, false);

        gg.drawString(this.font, "手动：鼠标瞄准 · 左键开火 · Shift 下车",
                x + 12, y + HEIGHT - 14, HINT, false);

        super.render(gg, mouseX, mouseY, partialTick);
    }
}
