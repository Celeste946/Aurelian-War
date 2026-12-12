package chinese.steel.com.client.gui;

import net.minecraft.client.gui.GuiGraphics;

/**
 * GUI 绘制基元：只提供「画矩形 / 面板 / 凹槽 / 分隔线 / 颜色混合」这类最底层的东西，
 * 不含任何具体机器的界面语义。
 *
 * <p>为什么要这一层：两个机器界面（电力补给 / 提炼机）刻意做成两套独立的视觉语言，
 * 各自组合自己的组件（电池柱 vs 反应釜、能量折线 vs 阀门转轮）；
 * 共用的只有「怎么画一个带倒角的矩形」这种像素级操作，避免两边各写一份重复代码。
 *
 * <p>所有方法坐标都是屏幕绝对坐标，调用方自己加 {@code leftPos/topPos}。
 */
public final class GuiPaint {

    private GuiPaint() {
    }

    /** 实心矩形。 */
    public static void rect(GuiGraphics gg, int x, int y, int w, int h, int color) {
        if (w > 0 && h > 0) {
            gg.fill(x, y, x + w, y + h, color);
        }
    }

    /** 1px 描边矩形。 */
    public static void outline(GuiGraphics gg, int x, int y, int w, int h, int color) {
        rect(gg, x, y, w, 1, color);
        rect(gg, x, y + h - 1, w, 1, color);
        rect(gg, x, y, 1, h, color);
        rect(gg, x + w - 1, y, 1, h, color);
    }

    /**
     * 机器面板：主体 + 左上高光 + 右下阴影，模拟一块内嵌金属板。
     *
     * @param body     主体色
     * @param highlight 受光边（左上）
     * @param shadow   背光边（右下）
     */
    public static void panel(GuiGraphics gg, int x, int y, int w, int h,
                             int body, int highlight, int shadow) {
        rect(gg, x, y, w, h, body);
        rect(gg, x, y, w, 1, highlight);
        rect(gg, x, y, 1, h, highlight);
        rect(gg, x, y + h - 1, w, 1, shadow);
        rect(gg, x + w - 1, y, 1, h, shadow);
    }

    /** 物品槽凹槽：外圈暗、内圈更暗，右下留 1px 反光。 */
    public static void well(GuiGraphics gg, int x, int y, int size, int outer, int inner, int glint) {
        rect(gg, x, y, size, size, outer);
        rect(gg, x + 1, y + 1, size - 2, size - 2, inner);
        rect(gg, x + 1, y + size - 2, size - 2, 1, glint);
        rect(gg, x + size - 2, y + 1, 1, size - 2, glint);
    }

    /** 横向分隔线（带一条暗色投影，看起来是刻进去的）。 */
    public static void dividerH(GuiGraphics gg, int x, int y, int w, int color, int shadow) {
        rect(gg, x, y, w, 1, color);
        rect(gg, x, y + 1, w, 1, shadow);
    }

    /** 竖直刻度线。 */
    public static void tickV(GuiGraphics gg, int x, int y, int h, int color) {
        rect(gg, x, y, 1, h, color);
    }


    /**
     * 玩家背包区底板 + 36 个物品槽凹槽。
     *
     * <p>程序化界面没有整张底图，{@code renderBg} 不画这块就会直接把世界透出来；
     * 槽坑也必须逐个画，否则空槽在暗底上完全看不见，玩家不知道该往哪放东西。
     * 槽位坐标与 {@code AbstractContainerMenu} 里注册的一致：8+col*18, 84+row*18，快捷栏 142。
     */
    public static void inventoryArea(GuiGraphics gg, int x, int y, int width, int body,
                                     int outer, int inner, int glint) {
        rect(gg, x, y + 82, width, 166 - 82, body);
        rect(gg, x, y + 82, width, 1, 0xFF000000);
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                well(gg, x + 7 + col * 18, y + 83 + row * 18, 18, outer, inner, glint);
            }
        }
        for (int col = 0; col < 9; col++) {
            well(gg, x + 7 + col * 18, y + 141, 18, outer, inner, glint);
        }
    }

    /** ARGB 组装。 */
    public static int argb(int alpha, int red, int green, int blue) {
        return (alpha << 24) | (red << 16) | (green << 8) | blue;
    }

    /** 两个不透明颜色按 t∈[0,1] 线性混合（忽略 alpha，输出不透明）。 */
    public static int mix(int from, int to, float t) {
        float k = Math.max(0.0F, Math.min(1.0F, t));
        int r = (int) (((from >> 16) & 0xFF) * (1.0F - k) + ((to >> 16) & 0xFF) * k);
        int g = (int) (((from >> 8) & 0xFF) * (1.0F - k) + ((to >> 8) & 0xFF) * k);
        int b = (int) ((from & 0xFF) * (1.0F - k) + (to & 0xFF) * k);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** 给定 0..1 比例，按「低→中→高」三档色标取色。 */
    public static int levelColor(float fraction, int low, int mid, int high) {
        float f = Math.max(0.0F, Math.min(1.0F, fraction));
        return f < 0.5F ? mix(low, mid, f * 2.0F) : mix(mid, high, (f - 0.5F) * 2.0F);
    }

    /** 时间驱动的 0..1 呼吸值，用于「运行中」的柔光。 */
    public static float breathe(long millis, long periodMs, float min, float max) {
        double phase = (millis % periodMs) / (double) periodMs;
        float wave = (float) ((Math.sin(phase * Math.PI * 2.0D) + 1.0D) * 0.5D);
        return min + (max - min) * wave;
    }
}
