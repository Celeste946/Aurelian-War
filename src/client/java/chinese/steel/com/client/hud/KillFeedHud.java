package chinese.steel.com.client.hud;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.List;

/**
 * 右上角的玩家击杀播报（对齐卓越前线的击杀信息条）。
 *
 * 一行 = 击杀图标 + 击杀者 + 「击杀」+ 被击杀者，整体右对齐、新消息压在最上面；最多同时显示
 * {@value #MAX_ROWS} 行，超出的旧行直接挤掉。每行存活 {@value #LIFE_MS} 毫秒，末尾淡出。
 *
 * 数据来自服务端 {@code KillFeedPayload}（只播报玩家之间的击杀）：客户端不自己判定死亡，
 * 否则多人环境下每个人看到的击杀列表会不一致。
 *
 * 图标是玩家提供的白色 128² 图形，用 {@link HudTexture} 上传（GL_LINEAR），缩小到 13 px 后边缘平滑。
 */
public final class KillFeedHud {

    private static final ResourceLocation ICON = IcbmMod.id("textures/hud/kill_icon.png");
    /** 图标贴图原始边长（{@link HudTexture#ready} 会按这个值校验，改图必须同步）。 */
    private static final int ICON_PX = 128;
    /** 行内图标绘制尺寸（逻辑像素）。 */
    private static final int ICON_DRAW = 13;
    private static final int ROW_H = 17;
    private static final int ROW_GAP = 3;
    private static final int MARGIN = 8;
    private static final int MAX_ROWS = 5;
    private static final long LIFE_MS = 6500L;
    private static final long FADE_IN_MS = 180L;
    private static final long FADE_OUT_MS = 900L;
    private static final String KILL_WORD = "击杀";

    /** 行底色（深青黑，压住背后的天空/地形）。 */
    private static final int COLOR_PANEL = 0x8C0B1114;
    /** 击杀者：亮白绿。 */
    private static final int COLOR_KILLER = 0xFFE9F6EE;
    /** 「击杀」二字：中性灰。 */
    private static final int COLOR_WORD = 0xFF9DAEA4;
    /** 被击杀者：警示红。 */
    private static final int COLOR_VICTIM = 0xFFFF7066;

    private static final class Entry {
        final String killer;
        final String victim;
        final long born;

        Entry(String killer, String victim, long born) {
            this.killer = killer;
            this.victim = victim;
            this.born = born;
        }
    }

    /** 渲染线程与本类同线程（HudRenderCallback 在渲染线程），列表无需同步。 */
    private static final List<Entry> ENTRIES = new ArrayList<>();

    private KillFeedHud() {
    }

    public static void register() {
        HudRenderCallback.EVENT.register(KillFeedHud::render);
    }

    /** 收到一条播报：插到最前面（最新在上）。 */
    public static void push(String killer, String victim) {
        ENTRIES.add(0, new Entry(killer, victim, System.currentTimeMillis()));
        while (ENTRIES.size() > MAX_ROWS) {
            ENTRIES.remove(ENTRIES.size() - 1);
        }
    }

    private static void render(GuiGraphics gg, float pt) {
        Minecraft mc = Minecraft.getInstance();
        // 不判断载具、也不判断界面：这是全服公共信息，玩家在飞机/坦克/徒步、开着背包时都该看得到
        if (mc.player == null || mc.level == null || mc.options.hideGui) {
            return;
        }
        long now = System.currentTimeMillis();
        ENTRIES.removeIf(e -> now - e.born > LIFE_MS);
        if (ENTRIES.isEmpty()) {
            return;
        }
        if (!HudTexture.ready(ICON, ICON_PX, ICON_PX)) {
            return;
        }

        HudTexture.beginBlit();
        final int right = gg.guiWidth() - MARGIN;
        for (int i = 0; i < ENTRIES.size(); i++) {
            Entry e = ENTRIES.get(i);
            long age = now - e.born;
            float fade = age < FADE_IN_MS
                    ? age / (float) FADE_IN_MS
                    : Mth.clamp((LIFE_MS - age) / (float) FADE_OUT_MS, 0.0F, 1.0F);
            if (fade <= 0.02F) {
                continue;
            }
            // 新行从右侧滑入一点，出现有方向感
            int rowRight = right - Math.round((1.0F - fade) * 10.0F);

            int wKiller = mc.font.width(e.killer);
            int wWord = mc.font.width(KILL_WORD);
            int wVictim = mc.font.width(e.victim);
            int content = ICON_DRAW + 4 + wKiller + 4 + wWord + 4 + wVictim;
            int rowLeft = rowRight - content - 10;
            int top = MARGIN + i * (ROW_H + ROW_GAP);

            gg.fill(rowLeft, top, rowRight, top + ROW_H, alpha(COLOR_PANEL, fade));
            // 左侧 1px 竖线：主题绿，给整条消息一个"仪表"边
            gg.fill(rowLeft, top, rowLeft + 1, top + ROW_H, alpha(0xFF5CFF8A, fade * 0.85F));

            gg.blit(ICON, rowLeft + 4, top + (ROW_H - ICON_DRAW) / 2, ICON_DRAW, ICON_DRAW,
                    0.0F, 0.0F, ICON_PX, ICON_PX, ICON_PX, ICON_PX);

            int tx = rowLeft + 4 + ICON_DRAW + 4;
            int ty = top + (ROW_H - 8) / 2;
            HudGfx.text(gg, mc, e.killer, tx, ty, alpha(COLOR_KILLER, fade));
            tx += wKiller + 4;
            HudGfx.text(gg, mc, KILL_WORD, tx, ty, alpha(COLOR_WORD, fade));
            tx += wWord + 4;
            HudGfx.text(gg, mc, e.victim, tx, ty, alpha(COLOR_VICTIM, fade));
        }
    }

    /** 按比例缩放 alpha 通道（颜色本身不变）。 */
    private static int alpha(int argb, float k) {
        int a = Math.round(((argb >>> 24) & 0xFF) * Mth.clamp(k, 0.0F, 1.0F));
        return (a << 24) | (argb & 0xFFFFFF);
    }
}
