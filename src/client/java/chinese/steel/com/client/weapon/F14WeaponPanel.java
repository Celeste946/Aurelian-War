package chinese.steel.com.client.weapon;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.entity.F14Entity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/**
 * <b>F-14 右下角武器选择面板</b>：两枚小方块（机炮 / 导弹），透明底 + 白色边框，
 * 滚轮切换、选中态滑动高亮。
 *
 * <h2>版式</h2>
 * <pre>
 *                         ┌──────┐┌──────┐
 *                         │ M61  ││ AAM  │      ← 34×34，间距 5，右下 margin 12
 *                         └──────┘└──────┘
 *                          ▔▔▔▔▔▔            ← 2 px 指示条，随模式滑动
 * </pre>
 *
 * <h2>过渡动画（用户要求的「平滑过渡」）</h2>
 * <ul>
 *   <li><b>blend</b>：0 = 机炮、1 = 导弹，按 {@link #BLEND_TAU}=0.09 s 一阶收敛
 *       —— 约 5 帧完成，肉眼是「滑过去」而不是「跳过去」；</li>
 *   <li><b>指示条滑动</b>：x 位置由 blend 直接插值，是切换的主要视觉线索；</li>
 *   <li><b>边框/图标亮度</b>：选中方框 alpha 0x44→0xFF、图标 50%→100%，
 *       与 blend 同步，两个面板此消彼长；</li>
 *   <li><b>切换脉冲</b>：{@code lastSwitchNanos} 之后 0.2 s 内边框额外加亮，
 *       给滚轮操作一个「已生效」的即时反馈（即使视线没在面板上）。</li>
 * </ul>
 *
 * <p>图标资源：{@code textures/gui/weapon/gun.png} / {@code missile.png}
 * （32×32 白色线稿，透明底；由 {@code tools/process_ai_icons.py} 从 AI 素材后处理）。
 * 着色用 {@code GuiGraphics.setColor} 统一压暗，不改贴图本身。
 */
public final class F14WeaponPanel {

    private static final ResourceLocation GUN_ICON =
            IcbmMod.id("textures/gui/weapon/gun.png");
    private static final ResourceLocation MISSILE_ICON =
            IcbmMod.id("textures/gui/weapon/missile.png");

    /**
     * 单个面板边长（GUI 像素）。
     *
     * <p>38 = 26（图标，1:1 原生）+ 8（弹药数字字高）+ 4 内边距 —— 34 时
     * 「26 图标 + 8 字高」放不下，数字会压在图标上。
     */
    private static final int PANEL = 38;
    /** 面板间距。 */
    private static final int GAP = 5;
    /** 距屏幕右下角的边距。 */
    private static final int MARGIN = 12;
    /**
     * 图标在面板内的绘制尺寸 = 贴图原生尺寸（1:1，<b>不做缩放</b>）。
     *
     * <p>⛔ 图标必须按绘制尺寸原生绘制：早先用 32×32 的 AI 缩图在 26×26 里
     * NEAREST 采样，1 px 细线被整条丢掉 —— 实机表现为「白色一团 / 灰色横条」。
     * 所以贴图、采样区、显示尺寸三者恒等（{@code tools/gen_weapon_icons.py}）。
     */
    private static final int ICON = 26;

    /** 过渡时间常数（秒）。 */
    private static final float BLEND_TAU = 0.09F;
    /** 切换脉冲衰减时间常数（秒）。 */
    private static final float PULSE_TAU = 0.20F;

    /** 0 = 机炮选中，1 = 导弹选中（按帧向目标收敛）。 */
    private static float blend;
    private static long lastNanos;

    private F14WeaponPanel() {
    }

    /**
     * 每帧调用一次（第一人称 / 第三人称都画：面板是「飞机状态」而不是「视野 HUD」）。
     *
     * <p>第一人称机炮版式里 HUD 的底部武器行已有「20毫米M61机炮 N」文本，
     * 面板不与之重复：面板只承担<b>模式选择</b>与两侧弹药摘要。
     */
    public static void render(GuiGraphics gg, Minecraft mc, F14Entity air) {
        final long now = System.nanoTime();
        final float dt = lastNanos == 0L
                ? 1.0F / 60.0F
                : Math.min(0.1F, (now - lastNanos) / 1.0E9F);
        lastNanos = now;

        final float target = F14WeaponMode.isGun() ? 0.0F : 1.0F;
        blend += (target - blend) * (float) (1.0D - Math.exp(-dt / BLEND_TAU));
        if (Math.abs(target - blend) < 1.0E-3F) {
            blend = target;
        }

        // 切换脉冲：0.2 s 内线性衰减到 0
        float pulse = 0.0F;
        long sinceSwitch = now - F14WeaponMode.lastSwitchNanos();
        if (F14WeaponMode.lastSwitchNanos() > 0L && sinceSwitch < (long) (PULSE_TAU * 1.0E9F * 3.0F)) {
            pulse = (float) Math.exp(-sinceSwitch / (PULSE_TAU * 1.0E9F));
        }

        final int x0 = gg.guiWidth() - MARGIN - PANEL * 2 - GAP;
        final int y0 = gg.guiHeight() - MARGIN - PANEL;

        panel(gg, mc, x0, y0, GUN_ICON, "M61", air.gunAmmo(), 1.0F - blend, pulse);
        panel(gg, mc, x0 + PANEL + GAP, y0, MISSILE_ICON, "AAM",
                air.aim9Left(), blend, pulse);

        // ---- 指示条：随 blend 在两个面板之间滑动（切换的主要视觉线索）----
        int barX = Math.round(x0 + blend * (PANEL + GAP));
        gg.fill(barX, y0 + PANEL + 3, barX + PANEL, y0 + PANEL + 5, 0xFFFFFFFF);
    }

    /**
     * 单个面板。
     *
     * @param sel   0 = 未选中、1 = 选中（由 blend 插值，切换时两格此消彼长）
     * @param pulse 切换脉冲 0~1
     */
    private static void panel(GuiGraphics gg, Minecraft mc, int x, int y,
                              ResourceLocation icon, String tag, int ammo,
                              float sel, float pulse) {
        // 透明底（黑 16%）：比纯透明更能压住背景，同时不破坏「透明面板」的观感
        gg.fill(x, y, x + PANEL, y + PANEL, 0x28000000);

        // 边框：未选中 27% 白、选中 100% 白；切换瞬间再叠脉冲
        int borderAlpha = (int) (0x44 + (0xFF - 0x44) * sel);
        int glow = (int) (90.0F * (sel * 0.5F + pulse));
        if (glow > 0) {
            // 外侧 1 px 光晕（先画外圈，再画本体边框盖住内侧）
            int g = (glow << 24) | 0x00FFFFFF;
            frame(gg, x - 1, y - 1, PANEL + 2, PANEL + 2, g);
        }
        frame(gg, x, y, PANEL, PANEL, (borderAlpha << 24) | 0x00FFFFFF);

        // 图标：亮度随选中度 62% → 100%（0.5 在深色面板上轮廓会糊掉）
        float lum = 0.62F + 0.38F * sel;
        int ix = x + (PANEL - ICON) / 2;
        // 图标上移 3 px：给底部弹药数字让出 8 px 字高（34 面板时会与图标重叠）
        int iy = y + 2;
        gg.setColor(lum, lum, lum, 1.0F);
        // uWidth/vHeight/textureWidth/textureHeight 必须都是 ICON：
        // 写死 32 会去采样 26×26 贴图之外的区域（表现为整块白/黑）
        gg.blit(icon, ix, iy, ICON, ICON, 0.0F, 0.0F, ICON, ICON, ICON, ICON);
        gg.setColor(1.0F, 1.0F, 1.0F, 1.0F);

        // 顶部小标签（M61 / AAM）：8 px 字，选中时更亮
        int labelAlpha = (int) (0x70 + 0x8F * sel);
        gg.drawString(mc.font, tag, x + (PANEL - mc.font.width(tag)) / 2, y - 9,
                (labelAlpha << 24) | 0x00DDEEDD, true);

        // 弹药数：面板右下角，弹尽转红
        String count = Integer.toString(ammo);
        int color = ammo > 0
                ? ((int) (0x90 + 0x6F * sel) << 24) | 0x00DDFFDD
                : 0xFFFF5A4A;
        gg.drawString(mc.font, count,
                x + PANEL - 2 - mc.font.width(count), y + PANEL - 9, color, true);
    }

    private static void frame(GuiGraphics gg, int x, int y, int w, int h, int color) {
        gg.fill(x, y, x + w, y + 1, color);
        gg.fill(x, y + h - 1, x + w, y + h, color);
        gg.fill(x, y, x + 1, y + h, color);
        gg.fill(x + w - 1, y, x + w, y + h, color);
    }

    /** 下机时清掉动画基准，避免下次上机第一帧 dt 巨大。 */
    public static void reset() {
        blend = 0.0F;
        lastNanos = 0L;
    }
}
