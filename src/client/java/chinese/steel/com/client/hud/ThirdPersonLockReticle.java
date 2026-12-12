package chinese.steel.com.client.hud;

import chinese.steel.com.client.seek.MissileSeek;
import chinese.steel.com.entity.JetCockpit;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * <b>J-20 / F-14 第三人称导弹锁定准星</b>：外圆环 + 居中内圆环，沿机头方向投影到世界，
 * 随机头移动；线条用原版 {@code position_color} 管线的<b>软边环带</b>绘制（平滑无像素感）。
 *
 * <h2>平滑线条的实现（不走 1px 折线）</h2>
 * {@code HudGfx.circleSeg} 是 1 px DDA 折线逼近圆，放大后像素感明显。这里改为
 * <b>三层同心薄环扇形</b>：1 px 核心环（alpha 100%）+ 两侧 1 px 羽化环（alpha 30%），
 * 96 段高分辨率几何直接提交 {@code POSITION_COLOR} 顶点 —— 走原版
 * {@code GameRenderer::getPositionColorShader} 立即绘制，与 {@code GuiGraphics.fillGradient}
 * 是同一套管线（原版自己就这么画渐变暗角），实践证明与世界渲染零互扰。
 * ⛔ 不使用自研核心着色器（lock_reticle 因世界发黑已退役，见 {@link MissileReticleShaders}）。
 *
 * <h2>机头投影（外圈锚点）</h2>
 * 外圈锚点 = 相机位置 + 机头方向（渲染插值四元数）× {@link #ANCHOR_RANGE} 格的世界点，
 * 经 {@link HudGfx#project} 落到屏幕。机头怎么动，准星就跟着怎么走；玩家回头看向机尾
 * （机头落在视线 180° 之外）时投影无效，准星整体隐藏 —— 与座舱 HUD 的机头锚点同源。
 *
 * <h2>状态语义</h2>
 * <ul>
 *   <li><b>外圆环</b>（大、中性白绿）：导引头搜索视野，沿机头方向投影、随机头移动；</li>
 *   <li><b>内圆环</b>（小）：锁定 / 候选目标存在时<b>每帧投影到目标包围盒中心、
 *       实时跟随目标</b>；偏移钳制在外圈之内 —— 目标越出外圈时内圈沿目标方向
 *       贴住外圈内缘（偏轴指示），整圈含计时弧都不越出外圈线条。未识别 = 浅绿白
 *       （停在机头锚点、与外圈同心），识别到候选 = 琥珀，
 *       <b>按住 [Z] 收满锁定 = 红色</b>；</li>
 *   <li>按 [Z] 索敌期间在目标位的内圈外侧叠一条琥珀进度弧，收满一圈对应
 *       {@link MissileSeek#SEEK_TICKS}（1 秒），直接读作「正在锁定这个目标」。</li>
 * </ul>
 */
public final class ThirdPersonLockReticle {

    /** 机头锚点距离（格）：与 {@code AircraftHud} 的机头锚点同量级。 */
    private static final double ANCHOR_RANGE = 220.0D;

    /** 外圆环半径（GUI 像素，ui=1 时）：用户要求外圈明显放大（46 + 40 + 40）。 */
    private static final float OUTER_R = 126.0F;
    /** 内小圆环半径。 */
    private static final float INNER_R = 10.0F;
    /** 索敌计时弧半径相对外环的内缩量与弧线宽。 */
    private static final float ARC_INSET = 5.0F;
    private static final float ARC_W = 1.2F;
    /** 羽化层不透明度（核心环两侧各一圈 1 px 的 30% 过渡带）。 */
    private static final float FEATHER = 0.30F;

    /** 外圆环：无目标时压暗，识别到目标后提亮（始终中性色，不抢内环的状态语义）。 */
    private static final int OUTER_IDLE = 0x8CDCF2DC;
    private static final int OUTER_ACTIVE = 0xE6FFFFFF;
    /** 内圆环：未识别 / 计时中 / 已锁定。红 = 已锁定，项目内统一语义。 */
    private static final int INNER_IDLE = 0xD8CDF5C4;
    private static final int INNER_SEEK = 0xFFFFC24A;
    private static final int INNER_LOCK = 0xFFFF3B30;
    /** 索敌计时弧（琥珀）：只做时间反馈，不参与「锁定色」语义。 */
    private static final int ARC_COLOR = 0xE0FFC24A;

    public static void register() {
        HudRenderCallback.EVENT.register(ThirdPersonLockReticle::render);
    }

    private static void render(GuiGraphics gg, float pt) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null || mc.options.hideGui || mc.screen != null) {
            return;
        }
        Entity vehicle = player.getVehicle();
        // 与锁定状态机同一判据：第三人称 + 导弹模式 + 驾驶位有武器操作权
        if (vehicle == null || !MissileSeek.thirdPersonMissileMode(mc, vehicle)) {
            return;
        }

        // ---- 机头投影锚点：机头怎么动，双环就跟着怎么走 ----
        JetCockpit cockpit = JetCockpit.of(vehicle);
        Vector3f nose = (cockpit == null ? new Quaternionf()
                : cockpit.orientationAt(pt, new Quaternionf()))
                .transform(new Vector3f(0.0F, 0.0F, -1.0F));
        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        int[] p = HudGfx.project(mc, new Vec3(
                cam.x + nose.x * ANCHOR_RANGE,
                cam.y + nose.y * ANCHOR_RANGE,
                cam.z + nose.z * ANCHOR_RANGE));
        if (p == null) {
            // 机头指向相机后方（回头看向机尾，超出视线 180°）：无有效投影，整体隐藏
            return;
        }
        // 屏幕边缘钳制：大角度环视时机头投影点可能跑到屏幕外，贴边保留可读性
        final float ui = Mth.clamp(gg.guiWidth() / 960.0F, 0.8F, 1.3F);
        final int margin = Math.round(OUTER_R * ui) + 2;
        final int cx = Mth.clamp(p[0], margin, gg.guiWidth() - margin);
        final int cy = Mth.clamp(p[1], margin, gg.guiHeight() - margin);

        // 已锁定优先，其次是视线锥内正在索敌的候选 —— 两者都由 MissileSeek 每 tick 写入。
        final boolean locked = MissileSeek.lockedId() >= 0;
        final boolean seeking = !locked && MissileSeek.candidateId() >= 0;

        // ---- 内圈锚点：实时投影锁定 / 候选目标的实际位置（目标跟随）----
        // 有目标时每帧投影到目标包围盒中心；偏移被钳制在外圈之内 ——
        // 目标越出外圈时，内圈沿目标方向贴住外圈内缘（偏轴指示），
        // 整圈含羽化边与计时弧都不越过外圈线条。
        // 无目标或目标不可投影（在相机后方）时回落到机头锚点，与外圈同心。
        final int targetId = locked ? MissileSeek.lockedId() : (seeking ? MissileSeek.candidateId() : -1);
        final Entity target = targetId >= 0 ? mc.level.getEntity(targetId) : null;
        final double outerR = OUTER_R * ui;
        // 内圈中心到外圈中心的最大偏移：外圈内缘 − 内圈自身外延（含 1.5px 羽化），
        // 索敌中还要再让出「内圈 + 内缩量 + 弧宽 + 弧羽化」的计时弧半径。
        final double innerExtent = INNER_R * ui + 1.5D;
        final double arcExtent = (INNER_R + ARC_INSET + ARC_W) * ui + 0.8D + 1.5D;
        final double limit = Math.max(0.0D,
                outerR - 1.5D - Math.max(innerExtent, seeking ? arcExtent : innerExtent));
        int ix = cx;
        int iy = cy;
        if (target != null) {
            final int[] tp = HudGfx.project(mc, target.getBoundingBox().getCenter());
            if (tp != null) {
                final double dx = tp[0] - cx;
                final double dy = tp[1] - cy;
                final double len = Math.hypot(dx, dy);
                if (len > limit && len > 1.0E-3D) {
                    // 钳到外圈内缘：保留方向、截断长度
                    final double k = limit / len;
                    ix = (int) Math.round(cx + dx * k);
                    iy = (int) Math.round(cy + dy * k);
                } else {
                    ix = tp[0];
                    iy = tp[1];
                }
            }
        }

        // ---- 一帧一次批量提交：双环 + 计时弧，全部走原版 position_color 管线 ----
        // ⭐ 必须显式关剔除/深度：世界渲染留下 CULL=ON，屏幕空间环带一旦绕序为背面
        //    就整批被剔除（「准星看不见」的根因）；原版批量 HUD 走 RenderType.gui()
        //    自带 cull=OFF / depth=OFF，立即绘制必须自己补上这两项。
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        Matrix4f mat = gg.pose().last().pose();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        addRing(bb, mat, cx, cy, OUTER_R * ui,
                locked || seeking ? OUTER_ACTIVE : OUTER_IDLE, 160);
        addRing(bb, mat, ix, iy, INNER_R * ui,
                locked ? INNER_LOCK : (seeking ? INNER_SEEK : INNER_IDLE), 40);
        if (seeking && target != null) {
            // 索敌进度弧绕在目标位的内圈上：填充一圈 = 锁定这个目标（与 seekFill 同刻走满）
            addArc(bb, mat, ix, iy, (INNER_R + ARC_INSET) * ui, ARC_W * ui,
                    MissileSeek.seekFill(), ARC_COLOR);
        }
        BufferUploader.drawWithShader(bb.end());
        // 复原世界渲染的常态（后续 RenderType 各自设置，这里显式复原更稳）
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
    }

    /**
     * 追加一个软边圆环：1 px 核心环 + 两侧各 1 px 的 {@link #FEATHER} 羽化环，
     * 高段数扇形逼近，视觉上是平滑连续的线条而不是像素折线。
     */
    private static void addRing(BufferBuilder bb, Matrix4f mat, float cx, float cy,
                                float r, int argb, int segments) {
        final int baseA = (argb >>> 24) & 0xFF;
        final int cr = (argb >> 16) & 0xFF;
        final int cg = (argb >> 8) & 0xFF;
        final int cb = argb & 0xFF;
        final float[] lo = {r - 1.5F, r - 0.5F, r + 0.5F};
        final float[] hi = {r - 0.5F, r + 0.5F, r + 1.5F};
        final float[] bandA = {FEATHER, 1.0F, FEATHER};
        for (int band = 0; band < 3; band++) {
            final int a = (int) (baseA * bandA[band]);
            for (int i = 0; i < segments; i++) {
                final double a0 = Math.PI * 2.0D * i / segments;
                final double a1 = Math.PI * 2.0D * (i + 1) / segments;
                final float c0 = (float) Math.cos(a0);
                final float s0 = (float) Math.sin(a0);
                final float c1 = (float) Math.cos(a1);
                final float s1 = (float) Math.sin(a1);
                // 绕序 = 内θ0 → 内θ1 → 外θ1 → 外θ0：屏幕空间（y 向下）逆时针，
                // 对应 NDC 正面；即使有人移除上面的 disableCull 也不会被背面剔除。
                bb.vertex(mat, cx + lo[band] * c0, cy + lo[band] * s0, 0.0F)
                        .color(cr, cg, cb, a).endVertex();
                bb.vertex(mat, cx + lo[band] * c1, cy + lo[band] * s1, 0.0F)
                        .color(cr, cg, cb, a).endVertex();
                bb.vertex(mat, cx + hi[band] * c1, cy + hi[band] * s1, 0.0F)
                        .color(cr, cg, cb, a).endVertex();
                bb.vertex(mat, cx + hi[band] * c0, cy + hi[band] * s0, 0.0F)
                        .color(cr, cg, cb, a).endVertex();
            }
        }
    }

    /**
     * 索敌进度弧：从正上方顺时针填充，{@code progress}=1 恰好一整圈（与锁定判定同刻）。
     * 同样带羽化软边；段数随进度走，只提交可见的扇区。
     */
    private static void addArc(BufferBuilder bb, Matrix4f mat, float cx, float cy,
                               float r, float halfW, float progress, int argb) {
        final float frac = Mth.clamp(progress, 0.0F, 1.0F);
        if (frac <= 0.01F) {
            return;
        }
        final int baseA = (argb >>> 24) & 0xFF;
        final int cr = (argb >> 16) & 0xFF;
        final int cg = (argb >> 8) & 0xFF;
        final int cb = argb & 0xFF;
        final float[] lo = {r - halfW - 0.8F, r - halfW * 0.5F, r + halfW * 0.5F};
        final float[] hi = {r - halfW * 0.5F, r + halfW * 0.5F, r + halfW + 0.8F};
        final float[] bandA = {FEATHER, 1.0F, FEATHER};
        final int segments = Math.max(4, Math.round(96 * frac));
        final double start = -Math.PI / 2.0D;
        final double sweep = Math.PI * 2.0D * frac;
        for (int band = 0; band < 3; band++) {
            final int a = (int) (baseA * bandA[band]);
            for (int i = 0; i < segments; i++) {
                final double a0 = start + sweep * i / segments;
                final double a1 = start + sweep * (i + 1) / segments;
                final float c0 = (float) Math.cos(a0);
                final float s0 = (float) Math.sin(a0);
                final float c1 = (float) Math.cos(a1);
                final float s1 = (float) Math.sin(a1);
                // 绕序同 addRing：屏幕空间逆时针（正面）
                bb.vertex(mat, cx + lo[band] * c0, cy + lo[band] * s0, 0.0F)
                        .color(cr, cg, cb, a).endVertex();
                bb.vertex(mat, cx + lo[band] * c1, cy + lo[band] * s1, 0.0F)
                        .color(cr, cg, cb, a).endVertex();
                bb.vertex(mat, cx + hi[band] * c1, cy + hi[band] * s1, 0.0F)
                        .color(cr, cg, cb, a).endVertex();
                bb.vertex(mat, cx + hi[band] * c0, cy + hi[band] * s0, 0.0F)
                        .color(cr, cg, cb, a).endVertex();
            }
        }
    }

    private ThirdPersonLockReticle() {
    }
}
