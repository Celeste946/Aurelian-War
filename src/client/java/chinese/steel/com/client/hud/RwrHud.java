package chinese.steel.com.client.hud;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.client.rwr.RwrContact;
import chinese.steel.com.client.rwr.RwrLevel;
import chinese.steel.com.client.rwr.RwrModel;
import chinese.steel.com.client.rwr.RwrState;
import chinese.steel.com.entity.JetCockpit;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;

/**
 * <b>RWR —— 雷达告警接收器</b>（Radar Warning Receiver，自 chinese-steel 扩展包
 * {@code F16bRwr} 移植）。
 *
 * <h2>它回答什么问题</h2>
 * 扇形雷达（{@link RadarHud}）是<b>主动</b>的：它显示"我看到了谁"。
 * RWR 是<b>被动</b>的：它显示"<b>谁在照射我</b>"—— 即使目标还在视野外、甚至在自己
 * 后方，只要对方的雷达/火控在跟踪本机，就必须让飞行员知道。
 *
 * <h2>显示形态</h2>
 * 屏幕右上角 96×96 的圆形表盘：中心为自机，符号按<b>相对机头的真方位</b>分布
 * （0° 正上、顺时针为正，覆盖 ±180°，不做扇形裁剪）。表盘底盘由
 * {@code textures/hud/rwr_dial.png} 一次 quad 画出，运行时只叠加辐射源符号。
 *
 * <h2>威胁分级与符号</h2>
 * 等级、去抖、强度全部由 {@link RwrModel} / {@code RwrTracker} 在<b>每 tick</b>
 * 决定；本类只负责把快照画出来，不参与任何判定。
 *
 * <table border="1">
 *   <caption>符号语义（与 RwrLevel 一一对应）</caption>
 *   <tr><th>等级</th><th>来源</th><th>符号</th></tr>
 *   <tr><td>LAUNCH</td><td>导弹导引头正在朝本机导引</td>
 *       <td>红色菱形 + 红色脉冲环 + 闪烁 MISSILE（0.25/0.15 s）</td></tr>
 *   <tr><td>LOCK</td><td>火控级照射（近距、高强度）</td>
 *       <td>橙红方框 + 橙色脉冲环 + 闪烁 LOCK（0.4/0.2 s）</td></tr>
 *   <tr><td>TRACK</td><td>敌方 1130 近防炮</td>
 *       <td>橙红方框</td></tr>
 *   <tr><td>SEARCH</td><td>其他玩家驾驶的本模组战机</td>
 *       <td>绿色小点</td></tr>
 * </table>
 *
 * <p><b>符号不透明度 = 0.40 + 0.60 × 接收强度</b>，强度按 1/R² 律（被动接收是
 * 单向传播，与雷达回波的 1/R⁴ 不同）。因此"远距离的淡、近距离的实"不是美术
 * 选择，而是物理量的可视化。解除威胁时符号在 {@code RwrState.FADE_TICKS}
 * 内淡出，而不是瞬间消失。
 *
 * <h2>为什么不新增网络字段</h2>
 * 辐射源信息全部来自客户端已经同步的实体状态（导弹速度矢量 / 驾驶员 / 类型），
 * 不需要服务端额外下发 —— 也就不存在"忘记同步导致 RWR 失效"的一类缺陷。
 *
 * <p>⚠️ 两处<b>语义近似</b>，均因本项目现有实体未暴露对应字段（实现在
 * {@link RwrModel}）：
 * <ul>
 *   <li>源项目的判据是 {@code missile.isTargeting(uuid)}；本项目的
 *       {@code AircraftMissileEntity.targetId} <b>只存在于服务端</b>（刻意不同步，
 *       避免两侧制导分叉），因此改用「弹速方向是否指向本机」的导引几何判定，
 *       对已进入比例导引的弹与源语义等价；</li>
 *   <li>{@code Type1130Entity} 没有 {@code ownerUuid}，自家近防炮也会显示为
 *       火控跟踪（只上符号；是否能升到 LOCK 由距离决定的强度门槛决定）。</li>
 * </ul>
 */
public final class RwrHud {

    /**
     * 表盘基准尺寸（GUI 逻辑像素）。与雷达一样必须按视口缩放：
     * 固定像素在 GUI Scale=4 时会占掉右上角近四分之一屏幕。
     */
    private static final int BASE_SIZE = 96;
    /** 基准视口宽度（与 {@link RadarHud} 保持同一口径）。 */
    private static final float BASE_VIEW_W = 960.0F;
    /** 距屏幕右上角的边距。 */
    private static final int MARGIN = 10;

    /** 符号分布半径范围（相对表盘中心，px）。 */
    private static final float SYM_R_MIN = 11.0F;
    private static final float SYM_R_MAX = 39.0F;

    /** 表盘纹理边长（纹理像素）：与 tools/gen_hud_textures.py 的 RWR_SIZE 一致。 */
    private static final int TEX_SIZE = 512;

    private static final ResourceLocation TEX_DIAL =
            IcbmMod.id("textures/hud/rwr_dial.png");

    // ---- 符号样式 ----
    private static final int COLOR_MISSILE = 0xFFFF3B30;
    private static final int COLOR_TRACK = 0xFFFF8A3C;
    private static final int COLOR_SEARCH = 0xFF7CFFA0;
    private static final int COLOR_LABEL = 0x9A5FD08A;

    /** 锁定脉冲环段数（源项目同值：96 px 表盘上看不出棱角）。 */
    private static final int LOCK_RING_SEGMENTS = 24;

    private RwrHud() {
    }

    public static void register() {
        HudRenderCallback.EVENT.register(RwrHud::render);
    }

    private static void render(GuiGraphics gg, float pt) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.options.hideGui || mc.level == null) {
            return;
        }
        Entity ship = player.getVehicle();
        if (ship == null || JetCockpit.pilotedBy(ship, player) == null) {
            return;
        }
        if (!HudTexture.ready(TEX_DIAL, TEX_SIZE, TEX_SIZE)) {
            return;
        }

        final int guiW = gg.guiWidth();
        final float scale = Mth.clamp(guiW / BASE_VIEW_W, 0.70F, 1.15F);
        final int size = Math.round(BASE_SIZE * scale);
        final int x0 = guiW - MARGIN - size;
        final int y0 = MARGIN;
        final float cx = x0 + size * 0.5F;
        final float cy = y0 + size * 0.5F;
        final float symMin = SYM_R_MIN * scale;
        final float symMax = SYM_R_MAX * scale;

        HudTexture.beginBlit();
        gg.blit(TEX_DIAL, x0, y0, size, size, 0.0F, 0.0F, TEX_SIZE, TEX_SIZE,
                TEX_SIZE, TEX_SIZE);

        // ---- 威胁符号：全部来自 RwrModel 的 tick 级快照 ----
        // ⚠️ 不要在这里重算等级：HUD 每秒 60~150 帧，而状态机按 tick 计时。
        // 在渲染回调里推进会把"去抖 20 tick"变成"去抖 20 帧"，机器越快越灵敏。
        RwrState st = RwrModel.state();
        float fade = st.fade();
        float t = (float) ((System.nanoTime() / 1.0E9) % 1000.0);

        for (RwrContact c : st.contacts()) {
            double rr = symMin + (symMax - symMin)
                    * Math.min(1.0D, c.distance() / RwrModel.RANGE);
            double br = Math.toRadians(c.bearingDeg());
            float bx = cx + (float) (Math.sin(br) * rr);
            float by = cy - (float) (Math.cos(br) * rr);
            // 强度 → 不透明度：弱照射是"淡淡一个点"，强照射才实心。
            // 这就是 1/R² 律在画面上的落点，也是"距离→威胁感"的唯一映射。
            float a = Mth.clamp((0.40F + 0.60F * c.strength()) * fade, 0.0F, 1.0F);

            switch (c.kind()) {
                case MISSILE -> {
                    HudGfx.line(gg, cx, cy, bx, by, tint(COLOR_MISSILE, 0.30F * a));
                    float pulse = 0.55F + 0.45F * (0.5F + 0.5F * (float) Math.sin(t * 10.0D));
                    // 6×6 正方转 45° → 半对角线 6/√2 ≈ 4.24
                    HudGfx.filledDiamond(gg, bx, by, 4.24D, tint(COLOR_MISSILE, pulse * a));
                }
                case TRACK -> {
                    HudGfx.line(gg, cx, cy, bx, by, tint(COLOR_TRACK, 0.30F * a));
                    // 描边方框（空心）：与外缘同色系但更"硬"，与导弹菱形区分
                    HudGfx.frame(gg, Math.round(bx - 3.0F), Math.round(by - 3.0F),
                            7, 7, tint(COLOR_TRACK, a));
                }
                case SEARCH -> gg.fill(Math.round(bx) - 1, Math.round(by) - 1,
                        Math.round(bx) + 2, Math.round(by) + 2, tint(COLOR_SEARCH, a));
            }
        }

        // ---- 锁定及以上：外圈脉冲 + 状态文字 ----
        // 只有真·火控锁定才置环：地面炮塔在 240 格内会长期存在，若也置环，
        // RWR 会变成常亮装饰，反而盖住真正的紧迫告警。
        if (st.level().atLeast(RwrLevel.LOCK)) {
            boolean missile = st.level() == RwrLevel.LAUNCH;
            int color = missile ? COLOR_MISSILE : COLOR_TRACK;
            float pulse = 0.45F + 0.55F
                    * (0.5F + 0.5F * (float) Math.sin(t * (missile ? 14.0D : 9.0D)));
            HudGfx.circleSeg(gg, cx, cy, size * 0.5F - 2.0F * scale, LOCK_RING_SEGMENTS,
                    2.0D * scale, tint(color, 0.75F * pulse * fade));
            // 闪烁节奏按等级区分：导弹 0.25 亮 / 0.15 灭，锁定 0.4 / 0.2
            float period = missile ? 0.40F : 0.60F;
            float on = missile ? 0.25F : 0.40F;
            if ((t % period) < on) {
                HudGfx.textCentered(gg, mc, st.level().label(),
                        Math.round(cx), y0 + size - 3, tint(color, fade));
            }
        }

        // ---- 角标 ----
        HudGfx.text(gg, mc, "RWR", x0 + 4, y0 + size - 12, COLOR_LABEL);
    }

    private static int tint(int argb, float alpha) {
        int a = (int) ((argb >>> 24) * Mth.clamp(alpha, 0.0F, 1.0F));
        return (a << 24) | (argb & 0xFFFFFF);
    }
}
