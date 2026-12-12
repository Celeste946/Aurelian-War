package chinese.steel.com.client.hud;

import chinese.steel.com.entity.tank.M1A2Entity;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * <b>M1A2 坦克炮术准星</b>（对齐永无止境 {@code VehicleAimAtOverlay} 的坦克样式）。
 *
 * <h2>为什么准星不在屏幕中心</h2>
 * 炮塔以 1.5°/tick 跟随视线，炮口永远比视角慢一点。把准星钉在屏幕中心会「枪口还没到、
 * 准星已经到了」；这里改为把<b>炮口真实指向</b>沿射线打到世界，再投影回屏幕 ——
 * 准星就是你这一发炮弹真正会去的地方，与模型上的炮管严格一致。
 *
 * <h2>抗锯齿做法（与 ywzj {@code GuiHelper.drawArc} 同款）</h2>
 * 不能用 {@code GuiGraphics.fill} 拼 1px 折线：那只能落在整数 GUI 像素上，圆环会有
 * 明显的阶梯锯齿。这里改用 {@code POSITION_COLOR} 几何直绘：
 * <ul>
 *   <li>每个圆环按 {@code 192 段/圈} 细分（顶点落在亚像素位置，光栅化后边缘更细）；</li>
 *   <li>径向分 4 条 alpha 带（外 0 → 内满 → 内满 → 外 0），边缘半透明羽化，
 *       视觉上就是抗锯齿的软边圆环；</li>
 *   <li>羽化宽度按 GUI 缩放折算（{@code 0.5 / (guiScale × 矩阵缩放)}），
 *       缩放界面下粗细一致。</li>
 * </ul>
 * 横竖刻线仍用 {@code fill}（轴对齐线本身没有锯齿，反而最锐利）。
 *
 * <h2>构成</h2>
 * <ul>
 *   <li><b>主圈</b>：r=9.5px / 2px 粗白色羽化圆环 + 软边中心点 + 四向短刻线；</li>
 *   <li><b>装填弧</b>：外圈 r=13.5px / 2.5px 粗，从 12 点顺时针填充；</li>
 *   <li><b>就绪状态</b>：装满后整圈转绿。</li>
 * </ul>
 *
 * <p>与原版准星的关系：驾驶坦克时原版十字准星由 {@code GuiMixin} 隐藏（同 ywzj
 * 在 {@code OverlayHandler} 里屏蔽 {@code VanillaGuiOverlay.CROSSHAIR}）。
 */
public final class TankAimHud {

    /** 主圈半径（px）。 */
    private static final double RING = 9.5D;
    /** 主圈线宽（px）。 */
    private static final double RING_THICKNESS = 2.0D;
    /** 装填弧半径（px）。 */
    private static final double ARC_R = 13.5D;
    /** 装填弧线宽（px）。 */
    private static final double ARC_THICKNESS = 2.5D;
    /** 每圈的细分数（ywzj 同为 192）。 */
    private static final int SEGMENTS_PER_TURN = 192;
    /** 白色（80%）：主圈。 */
    private static final int RETICLE = 0xCCFFFFFF;
    /** 白色（40%）：四向刻线。 */
    private static final int TICK = 0x66FFFFFF;
    /** 装填弧底色。 */
    private static final int ARC_BG = 0x55FFFFFF;
    /** 装填中填充色。 */
    private static final int ARC_FILL = 0xFFFFFFFF;
    /** 装填完成：整圈绿色。 */
    private static final int READY = 0xFF62FF8A;
    /** 机枪准星：刻线起始间隙（px）。 */
    private static final int MG_GAP = 6;
    /** 机枪准星：刻线长度（px）——比主炮的短刻线长，读作「十字」而不是「圆环」。 */
    private static final int MG_TICK_LEN = 6;
    /** 机枪准星：开火时十字最大外扩量（px）——散布的动态反馈。 */
    private static final int MG_BLOOM_PX = 5;
    /** 开火时外扩收敛时间常数（秒）：快开慢收，松开后能看清余量。 */
    private static final float MG_BLOOM_UP_TAU = 0.08F;
    private static final float MG_BLOOM_DOWN_TAU = 0.25F;
    /** 机枪准星主色（琥珀）：主炮是白色 + 绿色就绪弧，颜色上一眼可分。 */
    private static final int MG_RETICLE = 0xFFFFC24A;
    /** 机枪模式标签色（暗琥珀）。 */
    private static final int MG_LABEL = 0x99FFC24A;
    /** 机枪热量弧线宽（px）：比主炮装填弧细。半径随十字外扩动态取（见绘制处）。 */
    private static final double MG_ARC_THICKNESS = 1.6D;
    /** 机枪过热 / 弹尽（红）。 */
    private static final int MG_DANGER = 0xFFFF5A5A;
    /** 射线长度（格）。 */
    private static final double AIM_RANGE = 260.0D;

    // ---- 机枪准星的动态状态（仅表现，不影响弹道）----
    /** 开火外扩量 0..1。 */
    private static float mgBloom;
    private static long mgLastNanos;
    private static int mgEntityId = -1;

    private TankAimHud() {
    }

    public static void register() {
        HudRenderCallback.EVENT.register(TankAimHud::render);
    }

    private static void render(GuiGraphics gg, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.options == null || mc.options.hideGui || mc.screen != null) {
            return;
        }
        if (!(player.getVehicle() instanceof M1A2Entity tank) || tank.isRemoved()) {
            return;
        }
        if (tank.getControllingPassenger() != player) {
            return;
        }

        // 模式取「客户端期望值」：滚轮一滚准星立刻换样式，不必等服务端回写那 1~2 tick。
        // 服务端确认后两者一致（TankWeaponMode 内部在一致时清掉期望值）。
        byte mode = chinese.steel.com.client.weapon.TankWeaponMode.mode(tank.weaponMode());
        boolean mg = mode == M1A2Entity.WEAPON_COAX_MG;
        if (tank.getId() != mgEntityId) {
            mgEntityId = tank.getId();
            mgBloom = 0.0F;
            mgLastNanos = 0L;
        }

        // 炮口 → 沿炮管方向的真实落点（撞方块则取命中点），再投影到屏幕。
        // 主炮仍用主炮炮口；机枪改用机枪炮口（车长指挥塔上的 Cupola_MG 管口，
        // 模型空间 (0.65, 2.9125, −0.20)）—— 两者弹道平行但不同轴：
        // 共用主炮落点会让机枪准星偏 0.65 格横向、0.89 格竖向。
        Vec3 origin = mg ? tank.coaxMuzzlePosition(partialTick)
                : tank.muzzlePosition(partialTick);
        Vec3 dir = tank.aimDirection(partialTick);
        Vec3 far = origin.add(dir.scale(AIM_RANGE));
        Vec3 aim = far;
        if (mc.level != null) {
            BlockHitResult hit = mc.level.clip(new ClipContext(origin, far,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, tank));
            if (hit.getType() != HitResult.Type.MISS) {
                aim = hit.getLocation();
            }
        }
        int[] p = HudGfx.project(mc, aim);
        if (p == null) {
            return;   // 目标点转到相机背后：不画，避免误导瞄准
        }
        int cx = p[0];
        int cy = p[1];

        // ---- 机枪模式：独立样式（主炮几何与配色完全不动）----
        if (mg) {
            drawMachineGunReticle(gg, mc, tank, cx, cy);
            return;
        }

        // ---- 主圈 + 软边中心点（羽化圆环，无阶梯锯齿）----
        ring(gg, cx, cy, RING, RING_THICKNESS, 0.0D, 1.0D, RETICLE);
        ring(gg, cx, cy, 1.8D, 1.8D, 0.0D, 1.0D, RETICLE);

        // ---- 四向刻线：轴对齐线用 fill，天然锐利 ----
        int gap = (int) Math.round(RING) + 2;
        gg.fill(cx - gap - 4, cy, cx - gap - 1, cy + 1, TICK);
        gg.fill(cx + gap + 1, cy, cx + gap + 4, cy + 1, TICK);
        gg.fill(cx, cy - gap - 4, cx + 1, cy - gap - 1, TICK);
        gg.fill(cx, cy + gap + 1, cx + 1, cy + gap + 4, TICK);

        // ---- 装填弧：底圈常驻，进度从 12 点顺时针填充，装满转绿 ----
        ring(gg, cx, cy, ARC_R, 1.2D, 0.0D, 1.0D, ARC_BG);
        float progress = tank.reloadProgress(partialTick);
        if (progress >= 1.0F) {
            ring(gg, cx, cy, ARC_R, ARC_THICKNESS, 0.0D, 1.0D, READY);
        } else if (progress > 0.0F) {
            ring(gg, cx, cy, ARC_R, ARC_THICKNESS, 0.0D, progress, ARC_FILL);
        }
    }

    /**
     * <b>机枪模式准星</b>：与主炮准星在四个维度上都不同，滚轮切换后一眼可分。
     *
     * <table border="1">
     *   <tr><th></th><th>主炮</th><th>机枪</th></tr>
     *   <tr><td>形状</td><td>闭合羽化圆环 + 软边圆点 + 短刻线</td>
     *       <td><b>无圆环</b>：开放式十字 + 1 px 方点</td></tr>
     *   <tr><td>颜色</td><td>白（装填弧转绿）</td><td><b>琥珀</b>（过热 / 弹尽转红）</td></tr>
     *   <tr><td>大小</td><td>环 r=9.5 / 弧 r=13.5</td><td>十字间隙 6 px、刻线 6 px，弧 r=11 且更细</td></tr>
     *   <tr><td>动态</td><td>装填弧填充</td>
     *       <td><b>开火时十字外扩</b>（散布）、停火收回；过热整组闪烁；热量弧只在有热量时出现</td></tr>
     * </table>
     *
     * <p>外扩量只读客户端扳机状态，是纯表现反馈 —— 真正的散布由服务端
     * {@code MG_SPREAD_DEG} 决定，两者不互相影响。
     */
    private static void drawMachineGunReticle(GuiGraphics gg, Minecraft mc, M1A2Entity tank,
                                              int cx, int cy) {
        final long now = System.nanoTime();
        final float dt = mgLastNanos == 0L
                ? 1.0F / 60.0F
                : Math.min(0.1F, (now - mgLastNanos) / 1.0E9F);
        mgLastNanos = now;

        boolean hot = tank.mgOverheated();
        boolean empty = tank.mgAmmo() <= 0;
        boolean firing = !hot && !empty
                && chinese.steel.com.client.input.VehicleInputMode.isDown(
                        chinese.steel.com.client.input.VehicleKey.PRIMARY);
        // 快开慢收：按住立刻张开，松开后约 0.25 s 收回，看得清余量
        float tau = firing ? MG_BLOOM_UP_TAU : MG_BLOOM_DOWN_TAU;
        mgBloom += ((firing ? 1.0F : 0.0F) - mgBloom) * (float) (1.0D - Math.exp(-dt / tau));
        if (mgBloom < 1.0E-3F && !firing) {
            mgBloom = 0.0F;
        }

        int color = (hot || empty) ? MG_DANGER : MG_RETICLE;
        if (hot) {
            // 过热：整组闪烁（约 0.6 s 一个周期），比常亮红更容易被余光捕捉
            float blink = 0.55F + 0.45F * (float) Math.sin(now / 1.0E8D);
            color = withAlpha(MG_DANGER, blink);
        }

        int gap = MG_GAP + Math.round(mgBloom * MG_BLOOM_PX);
        int len = MG_TICK_LEN;
        // 四向刻线：轴对齐线用 fill，天然锐利（与主炮同一做法）
        gg.fill(cx - gap - len, cy, cx - gap, cy + 1, color);
        gg.fill(cx + gap, cy, cx + gap + len, cy + 1, color);
        gg.fill(cx, cy - gap - len, cx + 1, cy - gap, color);
        gg.fill(cx, cy + gap, cx + 1, cy + gap + len, color);
        // 中心 1 px 方点（主炮是羽化圆点）
        gg.fill(cx, cy, cx + 1, cy + 1, color);

        // 热量弧：只在有热量时出现（主炮的装填底圈是常驻的）。
        // 半径跟着十字外扩一起外移（= 刻线外端 + 4 px），永远套在十字外面，
        // 既不穿过刻线，也不会在开火外扩时被刻线压住。
        double arcR = gap + MG_TICK_LEN + 4;
        float heat = tank.mgHeatFraction();
        if (heat > 0.0F) {
            ring(gg, cx, cy, arcR, MG_ARC_THICKNESS, 0.0D, heat,
                    hot ? MG_DANGER : MG_RETICLE);
        }

        // 模式标签：准星下方一行小字（落在热量弧之外），切换模式的瞬间最直观
        gg.drawString(mc.font, "MG", cx - mc.font.width("MG") / 2,
                cy + (int) Math.round(arcR) + 3, MG_LABEL, false);
    }

    /** 把颜色的 alpha 通道替换成给定系数（0..1）。 */
    private static int withAlpha(int color, float alpha) {
        int a = (int) (((color >> 24) & 0xFF) * Mth.clamp(alpha, 0.0F, 1.0F));
        return (a << 24) | (color & 0x00FFFFFF);
    }

    /**
     * 画一段羽化圆环（0..1 从 12 点顺时针）。
     *
     * <p>α 沿径向分 4 条带：外边缘 0 → 带宽内沿满 → 内沿满 → 内边缘 0，
     * 因此圆环两侧各有一条半透明过渡带，视觉上等价于 1px 抗锯齿。
     * 顶点用亚像素坐标，段数固定 192/圈。
     */
    private static void ring(GuiGraphics gg, double cx, double cy, double radius,
                             double thickness, double startFrac, double endFrac, int color) {
        if (radius <= 0.0D || thickness <= 0.0D || endFrac <= startFrac) {
            return;
        }
        float a = ((color >> 24) & 0xFF) / 255.0F;
        float r = ((color >> 16) & 0xFF) / 255.0F;
        float g = ((color >> 8) & 0xFF) / 255.0F;
        float b = (color & 0xFF) / 255.0F;
        double inner = Math.max(0.0D, radius - thickness);
        int segs = Math.max(12, (int) Math.ceil(SEGMENTS_PER_TURN * (endFrac - startFrac)));
        Matrix4f matrix = gg.pose().last().pose();
        // 羽化宽度按 GUI 缩放折算：1 物理像素在 GUI 坐标里的长度
        float screenScale = (float) (Math.hypot(matrix.m00(), matrix.m01())
                * Minecraft.getInstance().getWindow().getGuiScale());
        float feather = (float) Math.min((radius - inner) * 0.5D,
                0.5D / Math.max(0.001F, screenScale));
        float[] radii = {(float) radius, (float) radius - feather,
                (float) inner + feather, (float) inner};
        float[] alphas = {0.0F, a, a, 0.0F};

        // 先把 GuiGraphics 已缓冲的顶点刷掉，再独占 Tesselator（避免两套批次交错）
        gg.flush();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        Tesselator tess = Tesselator.getInstance();
        BufferBuilder buf = tess.getBuilder();
        buf.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < segs; i++) {
            double f0 = (startFrac + (endFrac - startFrac) * i / segs) * Math.PI * 2.0D
                    - Math.PI * 0.5D;
            double f1 = (startFrac + (endFrac - startFrac) * (i + 1) / segs) * Math.PI * 2.0D
                    - Math.PI * 0.5D;
            float cos0 = (float) Math.cos(f0);
            float sin0 = (float) Math.sin(f0);
            float cos1 = (float) Math.cos(f1);
            float sin1 = (float) Math.sin(f1);
            for (int band = 0; band < radii.length - 1; band++) {
                float outer = radii[band];
                float inset = radii[band + 1];
                buf.vertex(matrix, (float) cx + cos0 * outer, (float) cy + sin0 * outer, 0.0F)
                        .color(r, g, b, alphas[band]).endVertex();
                buf.vertex(matrix, (float) cx + cos0 * inset, (float) cy + sin0 * inset, 0.0F)
                        .color(r, g, b, alphas[band + 1]).endVertex();
                buf.vertex(matrix, (float) cx + cos1 * inset, (float) cy + sin1 * inset, 0.0F)
                        .color(r, g, b, alphas[band + 1]).endVertex();
                buf.vertex(matrix, (float) cx + cos1 * outer, (float) cy + sin1 * outer, 0.0F)
                        .color(r, g, b, alphas[band]).endVertex();
            }
        }
        tess.end();
        RenderSystem.disableBlend();
    }
}
