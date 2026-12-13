package chinese.steel.com.client.hud;

import chinese.steel.com.client.ClientEntityIndex;
import chinese.steel.com.entity.JetCockpit;
import chinese.steel.com.entity.WreckFx;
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

/**
 * 敌机目视标记：本地玩家驾驶喷气机（J-20 / F-14 / F-22）时，给出现在视野里的敌机套一个白色小方框。
 *
 * 口径
 * - 敌机 = 本模组的航空器（{@link RadarHud#isAircraft}，与雷达盘上的「敌机」红点同一份判据），排除自机与残骸；
 * - 视野里 = 机体中心投影落在屏幕内且在相机前方（{@link HudGfx#project} 对相机后方的点返回 null），不判方块遮挡；
 * - 只认驾驶位（{@link JetCockpit#pilotedBy}）：后座武器官 / 副驾驶不是「驾驶喷气式飞机」；
 * - 第一人称座舱视角不显示（座舱内已有雷达盘与锁定框，目视小框只服务机外视角）；
 *   环绕观察（OrbitCamera）相机在机外，仍按机外视角显示，与 {@code AircraftHud.hudFirstPerson} 同一口径。
 *
 * 绘制
 * 走 {@code POSITION_COLOR} 几何直绘（与 {@link TankAimHud} / {@link ThirdPersonLockReticle} 同一套）：
 * 顶点落在亚像素位置，方框两侧各带一条半透明羽化带，边缘没有 {@code GuiGraphics.fill} 拼整数像素的阶梯锯齿；
 * 整帧所有方框合批一次提交。⛔ 不走自研核心着色器 —— 本项目已有两条在 {@code HudRenderCallback} 里立即绘制
 * 而与世界渲染互扰的退役先例（{@code MissileReticleShaders} / {@code J20MinimapShaders}）。
 *
 * 读数
 * 方框上方一行白字：左上角是敌机载具名称（实体显示名，随客户端语言本地化）、右上角是它离本机的三维直线距离。
 * 名称与距离走项目既有的 {@link HudGfx#text} / {@link HudGfx#textRight}，与框同为白色，读数不另起配色语义。
 */
public final class EnemyBoxHud {

    /** 基准视口宽度（逻辑像素）：与其它 HUD 同一口径，方框的占屏比例不随 GUI 缩放漂移。 */
    private static final float BASE_VIEW_W = 960.0F;
    /** 方框半边长（逻辑像素）。 */
    private static final float HALF = 8.0F;
    /** 线宽（逻辑像素）。 */
    private static final float THICKNESS = 1.5F;
    /** 框色：纯白。 */
    private static final int COLOR = 0xFFFFFFFF;
    /** 读数色：与框同为白色（文字恒白，不引入第二种配色语义）。 */
    private static final int TEXT_COLOR = 0xFFFFFFFF;
    /** 读数行与框上沿的间隙、以及名称与距离之间的最小间隙（逻辑像素）。 */
    private static final int LABEL_GAP = 3;
    /** 读数行离屏幕右边缘的保留量（逻辑像素）。 */
    private static final int EDGE = 2;
    /** 单帧最多标记的目标数（静态缓冲上限，防止异常实体数量把缓冲撑爆）。 */
    private static final int MAX_BOXES = 64;

    // 投影点 / 目标 / 距离缓冲：render() 每帧复用，客户端渲染线程单线程调用，静态复用安全。
    private static final int[] BOX_X = new int[MAX_BOXES];
    private static final int[] BOX_Y = new int[MAX_BOXES];
    private static final Entity[] BOX_ENTITY = new Entity[MAX_BOXES];
    private static final double[] BOX_DIST = new double[MAX_BOXES];

    private EnemyBoxHud() {
    }

    public static void register() {
        HudRenderCallback.EVENT.register(EnemyBoxHud::render);
    }

    private static void render(GuiGraphics gg, float pt) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null || mc.options.hideGui || mc.screen != null) {
            return;
        }
        Entity ship = player.getVehicle();
        if (ship == null || JetCockpit.pilotedBy(ship, player) == null) {
            return;
        }
        // 第一人称座舱视角不画（用户要求）；环绕观察相机在机外，仍显示
        if (mc.options.getCameraType().isFirstPerson()
                && !chinese.steel.com.client.camera.OrbitCamera.isEngaged()) {
            return;
        }

        final int guiW = gg.guiWidth();
        final int guiH = gg.guiHeight();
        int count = 0;
        for (Entity e : ClientEntityIndex.all()) {
            if (count >= MAX_BOXES) {
                break;
            }
            if (e == ship || e == player || e.isRemoved()
                    || !RadarHud.isAircraft(e) || WreckFx.isWrecked(e)) {
                continue;
            }
            // 位置取渲染插值中间态：与 EntityRenderDispatcher 画模型用的是同一份，
            // 直接读 tick 值会让框相对平滑的机体以 20Hz 台阶跳动。
            Vec3 centre = new Vec3(
                    Mth.lerp(pt, e.xo, e.getX()),
                    Mth.lerp(pt, e.yo, e.getY()) + e.getBbHeight() * 0.5D,
                    Mth.lerp(pt, e.zo, e.getZ()));
            int[] p = HudGfx.project(mc, centre);
            if (p == null || p[0] < 0 || p[0] >= guiW || p[1] < 0 || p[1] >= guiH) {
                continue;   // 相机后方或已出屏：不在视野里
            }
            BOX_X[count] = p[0];
            BOX_Y[count] = p[1];
            BOX_ENTITY[count] = e;
            // 距离起点 = 自机实体（不是玩家）：玩家坐在机内，与机体原点差一个座位偏移
            double dx = centre.x - ship.getX();
            double dy = centre.y - ship.getY();
            double dz = centre.z - ship.getZ();
            BOX_DIST[count] = Math.sqrt(dx * dx + dy * dy + dz * dz);
            count++;
        }
        if (count == 0) {
            return;
        }
        drawBoxes(gg, count, guiW);
    }

    /** 把本帧收集到的投影点一次性合批成羽化方框提交。 */
    private static void drawBoxes(GuiGraphics gg, int count, int guiW) {
        final float ui = Mth.clamp(guiW / BASE_VIEW_W, 0.8F, 1.3F);
        final float half = HALF * ui;
        final float line = THICKNESS * ui;
        final Matrix4f mat = gg.pose().last().pose();
        // 羽化宽度 = 1 物理像素在 GUI 坐标里的长度，且不超过线宽的一半
        float screenScale = (float) (Math.hypot(mat.m00(), mat.m01())
                * Minecraft.getInstance().getWindow().getGuiScale());
        float feather = Math.min(line * 0.5F, 0.5F / Math.max(0.001F, screenScale));
        float outer = half + line * 0.5F;
        float inner = Math.max(0.0F, half - line * 0.5F);
        final float[] radii = {outer, outer - feather, inner + feather, inner};
        final float a = ((COLOR >>> 24) & 0xFF) / 255.0F;
        final float r = ((COLOR >> 16) & 0xFF) / 255.0F;
        final float g = ((COLOR >> 8) & 0xFF) / 255.0F;
        final float b = (COLOR & 0xFF) / 255.0F;
        final float[] alphas = {0.0F, a, a, 0.0F};

        // 先把 GuiGraphics 已缓冲的顶点刷掉，再独占 Tesselator（避免两套批次交错）
        gg.flush();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        // 世界渲染留下 CULL=ON / 深度测试开启，屏幕空间几何必须自己关掉这两项
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < count; i++) {
            addFrame(bb, mat, BOX_X[i], BOX_Y[i], radii, alphas, r, g, b);
        }
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        drawLabels(gg, Minecraft.getInstance(), count, half, line, guiW);
    }

    /**
     * 读数行：框左上角是敌机载具名称，框右上角是它离本机的距离。
     *
     * 名称左对齐到框左缘、距离右对齐到框右缘；文字行比框宽时距离整体右移（绝不压住名称），
     * 整行越出屏幕右缘时再整体左移。几何批次已提交完毕，文字回到 GuiGraphics 自己的批次。
     */
    private static void drawLabels(GuiGraphics gg, Minecraft mc, int count,
                                   float half, float line, int guiW) {
        final int boxHalf = Math.round(half + line * 0.5F);
        final int textH = mc.font.lineHeight;
        for (int i = 0; i < count; i++) {
            String name = BOX_ENTITY[i].getName().getString();
            String dist = range(BOX_DIST[i]);
            int nameW = mc.font.width(name);
            int distW = mc.font.width(dist);
            int left = BOX_X[i] - boxHalf;
            int right = BOX_X[i] + boxHalf;
            if (left + nameW + LABEL_GAP + distW > right) {
                right = left + nameW + LABEL_GAP + distW;
            }
            int overflow = right - (guiW - EDGE);
            if (overflow > 0) {
                left -= overflow;
                right -= overflow;
            }
            int y = Math.max(0, BOX_Y[i] - boxHalf - LABEL_GAP - textH);
            HudGfx.text(gg, mc, name, left, y, TEXT_COLOR);
            HudGfx.textRight(gg, mc, dist, right, y, TEXT_COLOR);
        }
    }

    /** 距离：1 km 以上用 km（保留 1 位），否则整数米（与 {@link TargetDesignator} 同一口径）。 */
    private static String range(double m) {
        return m >= 1000.0D
                ? HudGfx.fmt1(m / 1000.0D) + " km"
                : HudGfx.fmt0(m) + " m";
    }

    /**
     * 追加一个羽化方框：径向 3 条 alpha 带（外 0 → 满 → 满 → 外 0），每条带由四条斜接梯形围成一圈。
     *
     * 四角沿对角线拼合，相邻两条梯形在公共对角线上的端点 alpha 相同，线性插值后无接缝、无重叠。
     */
    private static void addFrame(BufferBuilder bb, Matrix4f mat, float cx, float cy,
                                 float[] radii, float[] alphas,
                                 float r, float g, float b) {
        for (int band = 0; band < radii.length - 1; band++) {
            float ro = radii[band];
            float ri = radii[band + 1];
            float ao = alphas[band];
            float ai = alphas[band + 1];
            quad(bb, mat, r, g, b,
                    cx - ro, cy - ro, ao, cx + ro, cy - ro, ao,
                    cx + ri, cy - ri, ai, cx - ri, cy - ri, ai);
            quad(bb, mat, r, g, b,
                    cx - ro, cy + ro, ao, cx + ro, cy + ro, ao,
                    cx + ri, cy + ri, ai, cx - ri, cy + ri, ai);
            quad(bb, mat, r, g, b,
                    cx - ro, cy - ro, ao, cx - ri, cy - ri, ai,
                    cx - ri, cy + ri, ai, cx - ro, cy + ro, ao);
            quad(bb, mat, r, g, b,
                    cx + ro, cy - ro, ao, cx + ri, cy - ri, ai,
                    cx + ri, cy + ri, ai, cx + ro, cy + ro, ao);
        }
    }

    private static void quad(BufferBuilder bb, Matrix4f mat, float r, float g, float b,
                             float x0, float y0, float a0, float x1, float y1, float a1,
                             float x2, float y2, float a2, float x3, float y3, float a3) {
        bb.vertex(mat, x0, y0, 0.0F).color(r, g, b, a0).endVertex();
        bb.vertex(mat, x1, y1, 0.0F).color(r, g, b, a1).endVertex();
        bb.vertex(mat, x2, y2, 0.0F).color(r, g, b, a2).endVertex();
        bb.vertex(mat, x3, y3, 0.0F).color(r, g, b, a3).endVertex();
    }
}
