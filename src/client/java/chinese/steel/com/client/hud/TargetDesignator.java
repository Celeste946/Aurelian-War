package chinese.steel.com.client.hud;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;

/**
 * <b>目标指示框</b> —— 「已识别目标」在屏幕上的统一标记（2026-11-14 改版）。
 *
 * <h2>版式（对齐参考图）</h2>
 * <pre>
 *   名称                    ← 框左上，左对齐到括号左缘
 *   ┌        ┐  距离         ← 右上：贴上方括号线的行高
 *        ·     速度         ← 右下：贴下方括号线的行高
 *   └        ┘
 *   相对高度                 ← 框左下
 *      ✈                    ← 框下：目标类别图标
 * </pre>
 * <b>颜色只有两类，且只有括号随状态变</b>：文字恒白；括号在<b>未锁定</b>时白
 * （{@link #LOCK_FREE}）、<b>锁定成功后</b>红（{@link #RED}）。来袭导弹告警恒红 ——
 * 它不是「我锁定的目标」，而是「正在冲我来的威胁」。无底色、无整边框：目标框浮在
 * 天空与地景上，实心底板会把「目标后面是什么」这层信息盖掉，而这层信息恰恰是
 * 飞行员判断目标姿态与相对运动的依据。
 *
 * <h2>为什么收成一个类</h2>
 * 「来袭导弹告警」({@link MissileWarningHud}) 与「导弹锁定框」
 * （{@link AircraftHud}）是同一件事的两个触发源：一个自动识别威胁，一个由玩家
 * 主动索敌。两处各画一套的话，加一个读数要改两遍、字号与间距必然漂移，最终
 * 「同一架敌机在两种状态下长得不一样」。
 *
 * <p>⚠️ 四角括号的<b>臂长</b>按边长的 {@value #ARM_RATIO} 取，而不是固定像素：
 * 索敌动画里括号半径会从 {@code half + CONVERGE} 收到 {@code half}，固定臂长会在
 * 收拢末端变成「四个完整的方角」。
 */
final class TargetDesignator {

    /** 括号红：与 {@link RadarHud} / {@link RwrHud} 的威胁红同一支。已锁定专属。 */
    static final int RED = 0xFFFF3B30;

    /** 未锁定（候选 / 索敌中）时的括号色：白。锁定成功才换红。 */
    static final int LOCK_FREE = 0xFFFFFFFF;

    /** 白色进度条轨道（索敌中）。 */
    static final int WHITE_DIM = 0x55FFFFFF;

    /** 文字白（名称 / 距离 / 速度 / 相对高度同色，靠字号与位置分级）。 */
    static final int WHITE = 0xFFFFFFFF;

    /** 括号臂长占半边长的比例（参考图约 0.76：臂略短于边长的 40%）。 */
    static final float ARM_RATIO = 0.76F;

    /** 标记在框中心<b>之上</b>额外占用的像素（名称行 + 3 px 间隙），边缘钳制用。 */
    static final int LABEL_UP = 17;

    /** 标记在框中心<b>之下</b>额外占用的像素（相对高度行 + 类别图标），边缘钳制用。 */
    static final int LABEL_DOWN = 26;

    /** 目标类别：决定框下小图标。 */
    enum Kind {
        /** 航空器（俯视轮廓）。 */
        AIRCRAFT,
        /** 导弹 / 火箭（细长弹体 + 尾翼）。 */
        MISSILE,
        /** 其他（玩家、地面单位）：空心小方块。 */
        OTHER
    }

    /**
     * 完整标记：四角括号 + 四行读数 + 类别图标。
     *
     * @param bracketColor 括号色：{@link #LOCK_FREE} 未锁定 / {@link #RED} 已锁定或来袭威胁。
     *                     这是<b>唯一</b>随状态变化的颜色 —— 文字恒白。
     */
    static void draw(GuiGraphics gg, Minecraft mc, int cx, int cy, int half, Kind kind,
                     String name, double distM, double speedMps, double dyM,
                     int bracketColor, float alpha) {
        brackets(gg, cx, cy, half, bracketColor, alpha);
        labels(gg, mc, cx, cy, half, kind, name, distM, speedMps, dyM, alpha);
    }

    /**
     * 仅四角括号（供索敌收拢动画直接控制半径时使用）。
     *
     * @param half  括号中心到边的距离（px）；收拢过程中由调用方逐帧给出
     * @param color 括号色（未锁定白 / 已锁定红）
     */
    static void brackets(GuiGraphics gg, int cx, int cy, int half, int color, float alpha) {
        int c = tint(color, alpha);
        int arm = Math.max(4, Math.round(half * ARM_RATIO));
        arm = Math.min(arm, half * 2);
        int x0 = cx - half;
        int x1 = cx + half;
        int y0 = cy - half;
        int y1 = cy + half;
        HudGfx.hline(gg, x0, y0, arm, c);
        HudGfx.vline(gg, x0, y0, arm, c);
        HudGfx.hline(gg, x1 - arm + 1, y0, arm, c);
        HudGfx.vline(gg, x1, y0, arm, c);
        HudGfx.hline(gg, x0, y1, arm, c);
        HudGfx.vline(gg, x0, y1 - arm + 1, arm, c);
        HudGfx.hline(gg, x1 - arm + 1, y1, arm, c);
        HudGfx.vline(gg, x1, y1 - arm + 1, arm, c);
    }

    /**
     * 仅读数（名称 / 距离 / 速度 / 相对高度 / 图标）。
     *
     * <p>与 {@link #brackets} 分开，是因为索敌动画期间括号半径在变、而读数锚点
     * 必须固定在最终框位 —— 否则数字会跟着括号一起往里缩，看起来像在「呼吸」。
     */
    static void labels(GuiGraphics gg, Minecraft mc, int cx, int cy, int half, Kind kind,
                       String name, double distM, double speedMps, double dyM, float alpha) {
        int white = tint(WHITE, alpha);
        // 名称：框左上外侧。行与距离行之间留 3 px —— 中文名带下伸部（"苏"没有，
        // "鸟""等"有），零间距时两行会粘成一片。
        HudGfx.text(gg, mc, fit(mc, name, half * 2 + 30), cx - half, cy - half - 16, white);
        // 距离 / 速度：贴右侧括号线，分别对齐上下两条横线
        HudGfx.text(gg, mc, range(distM), cx + half + 4, cy - half - 4, white);
        HudGfx.text(gg, mc, speed(speedMps), cx + half + 4, cy + half - 4, white);
        // 相对高度：框左下
        HudGfx.text(gg, mc, altitude(dyM), cx - half, cy + half + 4, white);
        // 类别图标：框下（与上方的相对高度同一条左缘，按 11 px 槽居中）
        icon(gg, kind, cx - half, cy + half + 15, white);
    }

    /**
     * 名称截断：超宽时按字符裁到 {@code maxW} 并补 ".."。
     *
     * <p>框右边是要放距离/速度的固定列，长机名（"AIM-9 响尾蛇"、"F-14A Tomcat"）
     * 会一路铺到那一列的上方。行高能保证不叠字，但读数会被长名字压住视线，
     * 所以名字自身限宽。
     */
    private static String fit(Minecraft mc, String s, int maxW) {
        if (s == null) {
            return "";
        }
        if (mc.font.width(s) <= maxW) {
            return s;
        }
        String tail = "..";
        int budget = maxW - mc.font.width(tail);
        int w = 0;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            String ch = s.substring(i, i + 1);
            int cw = mc.font.width(ch);
            if (w + cw > budget) {
                break;
            }
            sb.append(ch);
            w += cw;
        }
        return sb + tail;
    }

    /** 名称左缘之外还占多少像素（调用方做屏幕边缘钳制用，按截断后的实际宽度算）。 */
    static int leftExtent(Minecraft mc, int half, String name) {
        return Math.max(half, mc.font.width(fit(mc, name, half * 2 + 30)));
    }

    /** 右缘之外还占多少像素（距离 / 速度两行取宽者）。 */
    static int rightExtent(Minecraft mc, int half, double distM, double speedMps) {
        return half + 4 + Math.max(mc.font.width(range(distM)), mc.font.width(speed(speedMps)));
    }

    // ---------------------------------------------------------------- 数值格式

    /** 距离：1 km 以上用 km（保留 1 位），否则整数米。 */
    private static String range(double m) {
        return m >= 1000.0D
                ? String.format("%.1f km", m / 1000.0D)
                : String.format("%.0f m", Math.max(0.0D, m));
    }

    /** 速度：整数 m/s（格/tick × 20，与 HUD 其它速度读数的换算同源）。 */
    private static String speed(double mps) {
        return String.format("%.0f m/s", Math.max(0.0D, mps));
    }

    /**
     * 相对高度：带符号。
     *
     * <p>±100 m 以内用米（近距离编队看的是几十米的高度差，用 km 会把 -30 m 显示成
     * "-0.0 km"），更远才切 km —— 参考图里的 "-0.3 km" 即 300 m，正是这个阈值之上。
     */
    private static String altitude(double m) {
        return Math.abs(m) >= 100.0D
                ? String.format("%+.1f km", m / 1000.0D)
                : String.format("%+.0f m", m);
    }

    // ---------------------------------------------------------------- 图标

    /**
     * 框下的类别图标（11×9 px 槽，纯 fill 像素稿，不占纹理）。
     *
     * <p>⚠️ 9 px 高度上 1 px 线稿会被读成「±」，所以机体用<b>实心</b>块面：
     * 机头 1 px、机身 3 px 宽、主翼满 11 px、平尾 5 px。导弹窄一半（7 px 槽），
     * 靠尖头 + 双尾翼与飞机区分。
     */
    private static void icon(GuiGraphics gg, Kind kind, int x, int y, int color) {
        switch (kind) {
            case AIRCRAFT -> {
                gg.fill(x + 5, y, x + 6, y + 1, color);          // 机头
                gg.fill(x + 4, y + 1, x + 7, y + 3, color);      // 前机身
                gg.fill(x, y + 3, x + 11, y + 4, color);         // 主翼
                gg.fill(x + 4, y + 4, x + 7, y + 6, color);      // 后机身
                gg.fill(x + 3, y + 6, x + 8, y + 7, color);      // 平尾
                gg.fill(x + 4, y + 7, x + 7, y + 8, color);      // 尾段
                gg.fill(x + 5, y + 8, x + 6, y + 9, color);      // 尾锥
            }
            case MISSILE -> {
                int ox = x + 2;                                  // 7 px 槽居中
                gg.fill(ox + 3, y, ox + 4, y + 1, color);        // 尖头
                gg.fill(ox + 2, y + 1, ox + 5, y + 2, color);    // 头锥
                HudGfx.vline(gg, ox + 3, y + 2, 4, color);       // 弹体
                HudGfx.vline(gg, ox + 2, y + 5, 3, color);       // 左尾翼
                HudGfx.vline(gg, ox + 4, y + 5, 3, color);       // 右尾翼
            }
            default -> HudGfx.frame(gg, x + 3, y + 2, 5, 5, color);
        }
    }

    private static int tint(int argb, float alpha) {
        int a = (int) ((argb >>> 24) * Mth.clamp(alpha, 0.0F, 1.0F));
        return (a << 24) | (argb & 0xFFFFFF);
    }

    private TargetDesignator() {
    }
}
