package chinese.steel.com.client.hud;

import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.GravityBombEntity;
import chinese.steel.com.net.B2LoadoutSelectPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;

/**
 * B-2 弹舱的<b>滚轮 HUD</b>：屏幕右下角的双弹种选择轮。
 *
 * <p>版式参考《卓越前线 / SuperbWarfare》飞机 HUD 的武器轮：不占用准星附近，
 * 固定在屏幕右下，滚轮上下切换挂架。
 *
 * <p>视觉改为<b>两张独立的白框挂架卡</b>，而不是把两种弹塞进同一个面板：
 * <ul>
 *   <li>上方 = 核航弹卡，下方 = GBU-57 卡，各自独立白框/黑底；</li>
 *   <li>当前挂架亮白框，另一张降为灰白细框；</li>
 *   <li>切换时白色选择框在两张卡之间滑动（180ms 三次方缓出），形成“滚轮换挡”动画。</li>
 * </ul>
 *
 * <p>职责只做三件事：捕获滚轮、发 {@link B2LoadoutSelectPayload}、画 HUD。
 */
public final class B2WeaponWheel {

    /** 单张挂架卡尺寸；两卡之间留 8px，形成两个独立面板。 */
    private static final int CARD_W = 112;
    private static final int CARD_H = 46;
    private static final int CARD_GAP = 8;
    private static final int MARGIN_RIGHT = 10;
    /** 底部留出原版快捷栏的高度。 */
    private static final int MARGIN_BOTTOM = 44;

    /** 切换动画时长（纳秒）。 */
    private static final long ANIM_NS = 180_000_000L;
    /** 防止高刷新率滚轮/触控板一帧发多个切换包。 */
    private static final long SWITCH_COOLDOWN_NS = 120_000_000L;

    private static long lastSwitchNanos;
    /** 上一次画到的弹种；用于检测服务端同步后的切换并启动动画。 */
    private static int lastSelected = Integer.MIN_VALUE;
    /** 动画起始弹种与起始时刻。 */
    private static int animFrom = Integer.MIN_VALUE;
    private static long animStartNanos;

    private static final int WHITE = 0xFFFFFFFF;
    private static final int WHITE_SOFT = 0xCCFFFFFF;
    private static final int WHITE_DIM = 0x66FFFFFF;
    private static final int TEXT_ACTIVE = 0xFFFFFFFF;
    private static final int TEXT_IDLE = 0xFFB8B8B8;
    private static final int TEXT_DIM = 0xFF8A8A8A;
    private static final int DANGER = 0xFFFF6B6B;

    private B2WeaponWheel() {
    }

    /**
     * 处理一次滚轮。
     *
     * @return 是否消费本次滚轮（驾驶 B-2 时为 true，避免同时滚动原版快捷栏）
     */
    public static boolean onScroll(double yOffset) {
        if (yOffset == 0.0D) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen != null) {
            return false;
        }
        if (!(mc.player.getVehicle() instanceof B2BomberEntity bomber)) {
            return false;
        }
        int current = bomber.selectedBombType();
        int next = cycleAvailable(bomber, current, yOffset > 0.0D ? -1 : 1);
        if (next == current) {
            return true;            // 只有一种有弹，或两种都空：消费滚轮但不发包
        }
        long now = System.nanoTime();
        if (now - lastSwitchNanos < SWITCH_COOLDOWN_NS) {
            return true;
        }
        lastSwitchNanos = now;
        ClientPlayNetworking.send(new B2LoadoutSelectPayload(bomber.getId(), next));
        return true;
    }

    /**
     * 在 {@code [核航弹, GBU]} 顺序里循环，只返回仍有库存的弹种。
     *
     * @param dir +1 向下滚（下一项），−1 向上滚（上一项）
     */
    private static int cycleAvailable(B2BomberEntity bomber, int current, int dir) {
        int[] order = {GravityBombEntity.TYPE_NUKE, GravityBombEntity.TYPE_CONVENTIONAL};
        int index = current == GravityBombEntity.TYPE_NUKE ? 0 : 1;
        for (int step = 1; step <= order.length; step++) {
            int candidate = order[(index + dir * step + order.length * 2) % order.length];
            if (bomber.ammoLeft(candidate) > 0) {
                return candidate;
            }
        }
        return current;
    }

    /** 屏幕右下角的弹舱滚轮 HUD（由 {@link AircraftHud} 在 B-2 分支调用）。 */
    public static void render(GuiGraphics gg, Minecraft mc, B2BomberEntity bomber) {
        int selected = bomber.selectedBombType();
        long now = System.nanoTime();

        // 服务端同步的弹种变化后启动/重启切换动画
        if (lastSelected == Integer.MIN_VALUE) {
            lastSelected = selected;
            animFrom = selected;
            animStartNanos = now - ANIM_NS;
        } else if (lastSelected != selected) {
            animFrom = lastSelected;
            lastSelected = selected;
            animStartNanos = now;
        }

        float t = Mth.clamp((now - animStartNanos) / (float) ANIM_NS, 0.0F, 1.0F);
        float ease = 1.0F - (1.0F - t) * (1.0F - t) * (1.0F - t);

        int x = gg.guiWidth() - CARD_W - MARGIN_RIGHT;
        int yTop = gg.guiHeight() - (CARD_H * 2 + CARD_GAP) - MARGIN_BOTTOM;
        int nukeY = yTop;
        int gbuY = yTop + CARD_H + CARD_GAP;

        // 两张卡各自独立：核航弹在上、GBU 在下
        drawCard(gg, mc, x, nukeY, "NUKE", "核航弹",
                bomber.nukesLeft(), B2BomberEntity.NUKE_CAPACITY,
                selected == GravityBombEntity.TYPE_NUKE);
        drawCard(gg, mc, x, gbuY, "GBU", "常规航弹",
                bomber.bombsLeft(), B2BomberEntity.BOMB_CAPACITY,
                selected == GravityBombEntity.TYPE_CONVENTIONAL);

        // 白色选择框在两张卡之间滑动；滑动过程本身就是切换动画
        int fromY = animFrom == GravityBombEntity.TYPE_NUKE ? nukeY : gbuY;
        int toY = selected == GravityBombEntity.TYPE_NUKE ? nukeY : gbuY;
        int frameY = Math.round(Mth.lerp(ease, fromY, toY));
        HudGfx.frame(gg, x - 2, frameY - 2, CARD_W + 4, CARD_H + 4, WHITE);
        HudGfx.frame(gg, x - 1, frameY - 1, CARD_W + 2, CARD_H + 2, WHITE);
        // 刚切换时加一层短暂白色高光
        int glow = (int) (34.0F * (1.0F - t));
        if (glow > 0) {
            gg.fill(x - 1, frameY - 1, x + CARD_W + 1, frameY + CARD_H + 1,
                    (glow << 24) | 0x00FFFFFF);
        }

        // 滚轮方向提示：放在两张卡右侧，白色细线
        // 箭头放在卡片左侧外侧，避免压住右侧的余弹数字
        drawChevron(gg, x - 7, nukeY + 6, true);
        drawChevron(gg, x - 7, gbuY + CARD_H - 12, false);

        // 只在全空时提示状态；「滚轮」按键提示已按需求移除（方向箭头保留）
        if (bomber.nukesLeft() + bomber.bombsLeft() <= 0) {
            HudGfx.textCentered(gg, mc, "EMPTY", x + CARD_W / 2,
                    yTop + CARD_H * 2 + CARD_GAP + 4, DANGER);
        }
    }

    /** 一张独立挂架卡：白框 + 黑底 + 弹种/余弹。 */
    private static void drawCard(GuiGraphics gg, Minecraft mc, int x, int y,
                                 String name, String subtitle, int count, int capacity,
                                 boolean active) {
        gg.fill(x, y, x + CARD_W, y + CARD_H, active ? 0x78000000 : 0x52000000);
        HudGfx.frame(gg, x, y, CARD_W, CARD_H, active ? WHITE : WHITE_DIM);
        if (active) {
            // 选中卡左上角的小白块，强化“当前挂架”
            gg.fill(x + 5, y + 5, x + 8, y + 8, WHITE);
        }

        int nameColor = active ? TEXT_ACTIVE : TEXT_IDLE;
        HudGfx.text(gg, mc, name, x + 12, y + 6, nameColor);
        HudGfx.text(gg, mc, subtitle, x + 12, y + 18, active ? WHITE_SOFT : TEXT_DIM);

        String amount = count + "/" + capacity;
        HudGfx.textRight(gg, mc, amount, x + CARD_W - 7, y + 6,
                count > 0 ? nameColor : DANGER);
        HudGfx.textRight(gg, mc, active ? "ACTIVE" : "", x + CARD_W - 7, y + 18,
                active ? WHITE_SOFT : TEXT_DIM);
    }

    /** 小号上/下箭头，提示滚轮方向。 */
    private static void drawChevron(GuiGraphics gg, int cx, int y, boolean up) {
        int d = up ? 1 : -1;
        HudGfx.line(gg, cx - 3, y + 3 - d, cx, y + 3 + d, WHITE_SOFT);
        HudGfx.line(gg, cx, y + 3 + d, cx + 3, y + 3 - d, WHITE_SOFT);
    }
}
