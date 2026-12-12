package chinese.steel.com.client.hud;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.entity.AircraftMissileEntity;
import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.IcbmMissileEntity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.JetCockpit;
import chinese.steel.com.entity.Type1130Entity;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * 机载雷达 HUD —— <b>扇形 PPI 显示</b>（自 chinese-steel 扩展包 {@code F16bRadar} 移植）。
 *
 * <h2>显示形态</h2>
 * 屏幕<b>左上角</b>的扇形雷达盘：顶点在下、机头朝上、左右各张开 {@value #SECTOR_HALF_DEG}°。
 * 盘面由离线烘焙的 {@code textures/hud/radar_sector.png} 一次纹理 quad 画出
 * （2026-12-06 按「永无止境」思路重绘：<b>低透明纯色绿填充</b> + 细线稿 ——
 * 两道距离环、0° 航向线、外弧描边与每 10°/30° 方位刻度；扇形之外全透明，
 * 不再有量程外延伸弧）；运行时只叠加<b>扫描线</b>与<b>目标符号</b>两类动态元素。
 *
 * <h2>目标识别逻辑（与源项目一致）</h2>
 * <ul>
 *   <li>分类：敌机 / 玩家 / 来袭导弹 / 敌方防空炮 / 原版生物；</li>
 *   <li>过滤：自机、自机发射的导弹不标注；</li>
 *   <li>探测半径 {@value #RANGE} 格，超出方位或距离的目标<b>贴边显示</b>并降低透明度；</li>
 *   <li>来袭导弹脉动闪烁；</li>
 *   <li>方位基准 = <b>机头朝向</b>（{@link #noseYaw}），不随鼠标环视晃动。</li>
 * </ul>
 *
 * <h2>距离标签（2026-12-06）</h2>
 * 威胁目标（敌机 / 导弹 / 防空）在方点旁实时标出<b>离本机的三维直线距离</b>
 * （起点 = 自机实体，含高度差；盘面位置仍是水平投影，两者刻意分开）：
 * <ul>
 *   <li>只标威胁类；玩家与原版生物只留方点 —— 红色只表示威胁，盘面不被数字填满；</li>
 *   <li>贴边目标标<b>真实</b>距离（如 230m），不显示被 clamp 后的 {@value #RANGE}；</li>
 *   <li>导弹的脉动只作用于方点，标签 alpha 下限 0.75，避免数字闪到读不出；</li>
 *   <li>标签越出面板右边界时翻到方点左侧；标签互相重叠时近者优先，远者只留方点。</li>
 * </ul>
 *
 * <h2>视觉约定</h2>
 * 红色只表示威胁（敌机 / 导弹 / 防空），玩家为绿色，原版生物为灰绿。
 *
 * <h2>与源项目的三处差异（均为适配本项目架构，不改行为语义）</h2>
 * <ol>
 *   <li>数据源仍是<b>客户端实体扫描</b>（源实现如此）：量程内所有已同步实体都可见，
 *       不经过服务端 {@code RadarService} 的 RCS 判定 —— 服务端雷达目前只扫 J-20，
 *       F-14 会得到空盘，且会丢掉玩家/生物/近防炮目标，故不接那条链路。</li>
 *   <li>绘制后端从自研 SDF 管线（{@code F16bUiRenderer}）换成 {@link GuiGraphics}：
 *       底盘贴图 + {@code fill} 图元，语义与版式一致，不再引入第二套 GL 状态机。</li>
 *   <li>文字用原版字体（源项目自带 TTF 光栅化器），只影响字形不影响内容。</li>
 * </ol>
 */
public final class RadarHud {

    // ---------------------------------------------------------------- 显示参数

    /**
     * 目标探测半径（方块）。扇形半径即该量程：贴边目标 = 此距离。
     *
     * <p>服务端实体的同步范围由 {@code clientTrackingRange} 决定，因此量程之内、
     * 同步范围之外的实体不会出现 —— 这是服务器的自然上限。
     */
    public static final float RANGE = 160.0F;

    /** 扇形半张角（度）。与烘焙纹理一致，改动必须同步 {@code tools/gen_hud_textures.py}。 */
    static final float SECTOR_HALF_DEG = 60.0F;

    // ---- 纹理几何（纹理像素）：与 tools/gen_hud_textures.py 的 SEC_* 常量严格一致 ----
    static final int TEX_W = 1024;
    static final int TEX_H = 576;
    static final float TEX_VX = 512.0F;
    static final float TEX_VY = 560.0F;
    static final float TEX_R = 500.0F;

    /**
     * 基准显示宽度（GUI 逻辑像素）。
     *
     * <p>⚠️ 必须按视口宽度缩放后再用：{@code GuiGraphics} 的坐标是<b>GUI 缩放后</b>的
     * 逻辑像素。同样写死 208，在 GUI Scale=2（guiWidth≈960）下占屏 21.7%，
     * 在 Scale=4（guiWidth≈480）下就变成 43% —— 会直接糊住半个座舱。
     * {@link #uiScale(int)} 以 960 为基准把占比拉回稳定区间。
     */
    private static final int BASE_W = 208;
    /** 基准视口宽度（guiWidth），对应 1920 物理宽 + GUI Scale 2。 */
    private static final float BASE_VIEW_W = 960.0F;
    private static final int MARGIN_X = 10;
    /**
     * 距屏幕<b>顶部</b>的边距。
     *
     * <p>雷达盘固定在左上角（2026-11-15 从左下角迁移）：左下角在 J-20 / F-14 的
     * 机炮 HUD 里紧邻滚转刻度弧与底部武器行，而左上角除了 J-20 的罗盘带
     * （半宽 ≥96，右端远在 x≈330 之后）之外没有其它元素，视觉上也更贴近
     * 真实 MFD 的落位习惯。
     */
    private static final int MARGIN_TOP = 10;

    private static final ResourceLocation TEX_SECTOR =
            IcbmMod.id("textures/hud/radar_sector.png");

    /** 扫描一次（−60° → +60° → −60°）的周期（秒）。 */
    private static final float SWEEP_PERIOD = 3.6F;

    /**
     * 原版生物的<b>显示</b>距离上限（方块）。
     *
     * <p>识别逻辑不因此改变（{@link #classify} 仍把范围内所有非玩家生物归为
     * {@link #BLIP_MOB}），这里只收敛"画不画"：牧场/村庄的动物会把扇形盘面
     * 刷成一片灰绿点，反而盖住真正的威胁。威胁类目标（红）不受此限制。
     */
    private static final float MOB_BLIP_DIST = 80.0F;

    // ---------------------------------------------------------------- 目标分类

    private static final int BLIP_PLANE = 0;
    private static final int BLIP_PLAYER = 1;
    private static final int BLIP_MISSILE = 2;
    private static final int BLIP_AA = 3;
    private static final int BLIP_MOB = 4;

    /** 敌机 / 导弹 / 防空：统一的红色。 */
    private static final int COLOR_THREAT = 0xFFFF3B30;
    /** 玩家（非威胁）：绿色。 */
    private static final int COLOR_PLAYER = 0xFF4DFF7A;
    /** 原版生物：灰绿（不占用红色）。 */
    private static final int COLOR_MOB = 0xFF9FB8A4;
    /** 扫描线颜色。 */
    private static final int COLOR_SWEEP = 0xFF5CFF8A;
    /** 刻度 / 标签颜色。 */
    private static final int COLOR_LABEL = 0x9A5FD08A;

    /** 距离标签的字高（原版字体行高，逻辑像素）。 */
    private static final int LABEL_H = 9;
    /** 标签与方点之间的水平间隙（逻辑像素）。 */
    private static final int LABEL_GAP = 3;
    /**
     * 单帧最多记录的距离标签数。超出只画方点不标数字 —— 实体再多，
     * 盘面也只有 208 逻辑像素宽，再多标签必然叠成一片。
     */
    private static final int MAX_LABELS = 48;

    // 标签缓冲：render() 每帧复用，避免每帧分配数组（HUD 每帧都会走这里）。
    // 客户端渲染线程单线程调用，静态复用安全。
    private static final int[] LBL_X = new int[MAX_LABELS];
    private static final int[] LBL_Y = new int[MAX_LABELS];
    private static final int[] LBL_W = new int[MAX_LABELS];
    private static final double[] LBL_DIST = new double[MAX_LABELS];
    private static final int[] LBL_COLOR = new int[MAX_LABELS];
    private static final String[] LBL_TEXT = new String[MAX_LABELS];
    private static final int[] LBL_ORDER = new int[MAX_LABELS];
    private static final int[] LBL_ACCEPT = new int[MAX_LABELS];

    private static final long START_NANOS = System.nanoTime();

    private RadarHud() {
    }

    public static void register() {
        HudRenderCallback.EVENT.register(RadarHud::render);
    }

    // ---------------------------------------------------------------- 绘制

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
        if (!HudTexture.ready(TEX_SECTOR, TEX_W, TEX_H)) {
            return;
        }

        final int guiW = gg.guiWidth();
        final int guiH = gg.guiHeight();
        // 统一缩放：先定宽度，再按纹理比例算高度（保证宽高比 1024:576 严格一致）
        final float k = BASE_W * uiScale(guiW) / TEX_W;
        final int panelW = Math.round(TEX_W * k);
        final int panelH = Math.round(TEX_H * k);
        final float x0 = MARGIN_X;
        // 左上角：RDR 标签与量程数字仍在盘内角上，随面板一起移动
        final float y0 = MARGIN_TOP;
        final float px = x0 + TEX_VX * k;                // 扇形顶点（显示坐标）
        final float py = y0 + TEX_VY * k;
        final float radius = TEX_R * k;

        // ---- 盘面（一次纹理 quad）----
        HudTexture.beginBlit();
        gg.blit(TEX_SECTOR, Mth.floor(x0), Mth.floor(y0), panelW, panelH,
                0.0F, 0.0F, TEX_W, TEX_H, TEX_W, TEX_H);

        // ---- 扫描线：−60° → +60° 三角波往复 ----
        float t = (float) ((System.nanoTime() - START_NANOS) / 1.0E9);
        float phase = (t / SWEEP_PERIOD) % 1.0F;
        float tri = phase < 0.5F ? phase * 2.0F : 2.0F - phase * 2.0F;
        float sweepDeg = -SECTOR_HALF_DEG + tri * SECTOR_HALF_DEG * 2.0F;
        float sa = (float) Math.toRadians(sweepDeg);
        float ex = px + Mth.sin(sa) * radius * 0.97F;
        float ey = py - Mth.cos(sa) * radius * 0.97F;
        HudGfx.lineThick(gg, px, py, ex, ey, 1.5D, tint(COLOR_SWEEP, 0.34F));

        // ---- 目标符号 ----
        // 方位基准 = 机头朝向：鼠标环视时雷达不跟着晃。
        float yawRad = (float) Math.toRadians(noseYaw(ship));
        float fx = -Mth.sin(yawRad);
        float fz = Mth.cos(yawRad);     // 前
        float rx = -Mth.cos(yawRad);
        float rz = -Mth.sin(yawRad);    // 右

        // 距离标签的起点 = 自机实体（不是玩家）：玩家坐在机内，
        // 与机体原点可能差一个座位偏移，「离本机多远」必须以机体为准。
        final double sx = ship.getX();
        final double sy = ship.getY();
        final double sz = ship.getZ();
        final int panelLeft = Math.round(x0);
        final int panelTop = Math.round(y0);
        final int panelRight = panelLeft + panelW;
        final int panelBottom = panelTop + panelH;
        int labelCount = 0;

        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (e == player || e == ship || e.isRemoved()) {
                continue;
            }
            int kind = classify(e, player, ship);
            if (kind < 0) {
                continue;
            }

            double dx = e.getX() - player.getX();
            double dz = e.getZ() - player.getZ();
            double dist = Math.sqrt(dx * dx + dz * dz);
            if (dist < 0.5D) {
                continue;
            }
            if (kind == BLIP_MOB && dist > MOB_BLIP_DIST) {
                continue;    // 只收敛显示距离，不改变识别分类
            }
            // 世界偏移 → 机头坐标系
            double fwd = dx * fx + dz * fz;
            double right = dx * rx + dz * rz;
            double bearing = Math.toDegrees(Math.atan2(right, fwd));

            // 超出量程或超出张角：贴边（经典雷达行为），并降低不透明度
            boolean clamped = false;
            if (dist > RANGE) {
                dist = RANGE;
                clamped = true;
            }
            if (Math.abs(bearing) > SECTOR_HALF_DEG) {
                bearing = Math.copySign(SECTOR_HALF_DEG, bearing);
                clamped = true;
            }

            double rr = dist / RANGE * radius;
            double br = Math.toRadians(bearing);
            float bx = px + (float) (Math.sin(br) * rr);
            float by = py - (float) (Math.cos(br) * rr);

            int color = switch (kind) {
                case BLIP_PLAYER -> COLOR_PLAYER;
                case BLIP_MOB -> COLOR_MOB;
                default -> COLOR_THREAT;
            };
            float pulse = 1.0F;
            if (clamped) {
                color = tint(color, 0.5F);
            }
            if (kind == BLIP_MISSILE) {
                // 来袭导弹：脉动（高速威胁，靠闪烁抢注意力）
                pulse = 0.45F + 0.55F * (0.5F + 0.5F * (float) Math.sin(t * 12.0D));
                color = tint(color, pulse);
            }
            // 方块符号（对齐参考图的小方点；比圆点在缩略图尺寸下更锐利）
            float d = kind == BLIP_MISSILE ? 2.6F : (kind == BLIP_MOB ? 1.5F : 2.0F);
            int size = Math.max(1, Math.round(d));
            int ix = Math.round(bx - d * 0.5F);
            int iy = Math.round(by - d * 0.5F);
            gg.fill(ix, iy, ix + size, iy + size, color);

            // ---- 距离标签：只给威胁目标（敌机 / 导弹 / 防空）----
            // 玩家与原版生物不标数字 —— 红色只表示威胁，盘面不能被数字填满。
            if (kind == BLIP_PLAYER || kind == BLIP_MOB || labelCount >= MAX_LABELS) {
                continue;
            }
            // 三维直线距离（含高度差）。⚠️ 与上面画点用的水平 dist 是两个量：
            // 盘面位置保持水平投影不变，只有标签数值用三维。
            double ddx = e.getX() - sx;
            double ddy = e.getY() - sy;
            double ddz = e.getZ() - sz;
            double dist3 = Math.sqrt(ddx * ddx + ddy * ddy + ddz * ddz);

            String label = HudGfx.fmt0(dist3) + "m";
            int textW = mc.font.width(label);
            int lx = ix + size + LABEL_GAP;
            if (lx + textW > panelRight) {
                // 右侧会越出面板：翻到方点左侧（等价 textRight 的右对齐结果）
                lx = ix - LABEL_GAP - textW;
            }
            int ly = iy + size / 2 - LABEL_H / 2;
            if (ly < panelTop) {
                ly = panelTop;
            }
            if (ly + LABEL_H > panelBottom) {
                ly = panelBottom - LABEL_H;
            }
            // 标签 alpha：贴边降到 0.5；导弹不跟着脉动闪（下限 0.75），
            // 否则文字闪到读不出数字。贴边优先（贴边导弹恒为 0.5，不闪）。
            float labelAlpha = clamped ? 0.5F : 1.0F;
            if (kind == BLIP_MISSILE) {
                labelAlpha = Math.min(labelAlpha, Math.max(pulse, 0.75F));
            }

            LBL_X[labelCount] = lx;
            LBL_Y[labelCount] = ly;
            LBL_W[labelCount] = textW;
            LBL_DIST[labelCount] = dist3;
            LBL_COLOR[labelCount] = tint(COLOR_THREAT, labelAlpha);
            LBL_TEXT[labelCount] = label;
            labelCount++;
        }

        drawDistanceLabels(gg, mc, labelCount);

        // ---- 角标：左上 "RDR"、右下量程 ----
        HudGfx.text(gg, mc, "RDR", Math.round(x0) + 5, Math.round(y0) + 4, COLOR_LABEL);
        String rng = (int) RANGE + "m";
        HudGfx.textRight(gg, mc, rng, Math.round(x0) + panelW - 5,
                Math.round(y0) + panelH - 12, COLOR_LABEL);
    }

    /**
     * 绘制本帧收集到的距离标签（{@code count} 个，已在目标循环里定好位置与颜色）。
     *
     * <h2>为什么要先排序再画</h2>
     * 多个威胁目标挨在一起时标签会互相压住。这里按<b>距离由近到远</b>处理，
     * 近的优先占位，与已占位标签相交的一律<b>只留方点不标数字</b> ——
     * 近处的威胁信息价值更高，且盘面只有 208 逻辑像素宽，叠字必然读不出。
     *
     * <p>排序用插入排序（n ≤ {@value #MAX_LABELS}，且几乎有序），不分配任何对象。
     */
    private static void drawDistanceLabels(GuiGraphics gg, Minecraft mc, int count) {
        if (count <= 0) {
            return;
        }
        for (int i = 0; i < count; i++) {
            LBL_ORDER[i] = i;
        }
        for (int i = 1; i < count; i++) {
            int idx = LBL_ORDER[i];
            double d = LBL_DIST[idx];
            int j = i - 1;
            while (j >= 0 && LBL_DIST[LBL_ORDER[j]] > d) {
                LBL_ORDER[j + 1] = LBL_ORDER[j];
                j--;
            }
            LBL_ORDER[j + 1] = idx;
        }

        int accepted = 0;
        for (int k = 0; k < count; k++) {
            int i = LBL_ORDER[k];
            boolean clash = false;
            for (int m = 0; m < accepted; m++) {
                int j = LBL_ACCEPT[m];
                if (LBL_X[i] < LBL_X[j] + LBL_W[j] && LBL_X[j] < LBL_X[i] + LBL_W[i]
                        && LBL_Y[i] < LBL_Y[j] + LABEL_H && LBL_Y[j] < LBL_Y[i] + LABEL_H) {
                    clash = true;
                    break;
                }
            }
            if (!clash) {
                LBL_ACCEPT[accepted++] = i;
            }
        }

        for (int m = 0; m < accepted; m++) {
            int i = LBL_ACCEPT[m];
            HudGfx.text(gg, mc, LBL_TEXT[i], LBL_X[i], LBL_Y[i], LBL_COLOR[i]);
        }
    }

    /**
     * HUD 缩放系数：以 {@value #BASE_VIEW_W} 逻辑宽为基准，把雷达的<b>占屏比例</b>
     * 稳定在 20% 左右，而不是固定像素。
     *
     * <p>下限 0.70 / 上限 1.15 是实测取舍：低于 0.70 时扇形里的目标点会挤在一起
     * （2px 方点在 1px 间距内无法分辨）；高于 1.15 时面板开始侵入中央视野。
     */
    private static float uiScale(int guiW) {
        return Mth.clamp(guiW / BASE_VIEW_W, 0.70F, 1.15F);
    }

    /** 雷达面板左边界（GUI 逻辑像素）：供下方叠加的速度/高度读数对齐。 */
    static int panelLeft() {
        return MARGIN_X;
    }

    /**
     * 雷达面板底边 y（GUI 逻辑像素）：供下方叠加的速度/高度读数定位。
     *
     * <p>与 {@link #render} 使用同一套缩放/纹理比例，改这里不会与盘面错位。
     */
    static int panelBottom(int guiW) {
        float k = BASE_W * uiScale(guiW) / TEX_W;
        return MARGIN_TOP + Math.round(TEX_H * k);
    }

    // ---------------------------------------------------------------- 目标属性

    /**
     * 本模组的航空器（雷达上按「敌机」着色，与源项目的 F16bEntity 同义）。
     *
     * <p>与 {@code RwrModel} 共用：RWR 的"被机载雷达照射"也认这个集合，
     * 两处若各写一份，加机型时必然漏改一处。
     */
    public static boolean isAircraft(Entity e) {
        return e instanceof J20Entity || e instanceof F14Entity || e instanceof F22Entity
                || e instanceof B2BomberEntity || e instanceof Ah64Entity;
    }

    /**
     * 机头朝向（度，MC 约定：0 = +Z、90 = −X）。
     *
     * <p>取 {@code noseHorizontal()}（机体四元数前向投影到水平面）而不是
     * {@code getYRot()}：大迎角/侧滑时实体 yaw 与真实机头相差可达十几度，
     * 而雷达方位、RWR 方位、{@code RadarSignature} 的 RCS 方位角都以机头为准。
     *
     * <p>⚠️ 这是雷达与 RWR <b>共用的唯一方位基准</b>。两套仪表各算一份会把
     * 「同一架敌机在雷达上偏左、在 RWR 上偏右」这种幻觉带进座舱。
     */
    public static float noseYaw(Entity ship) {
        Vec3 nose = null;
        if (ship instanceof J20Entity jet) {
            nose = jet.noseHorizontal();
        } else if (ship instanceof F14Entity tomcat) {
            nose = tomcat.noseHorizontal();
        } else if (ship instanceof F22Entity raptor) {
            nose = raptor.noseHorizontal();
        } else if (ship instanceof chinese.steel.com.entity.AbstractAircraftEntity air) {
            nose = air.noseHorizontal();
        }
        if (nose == null || Math.hypot(nose.x, nose.z) < 1.0E-4D) {
            return ship.getYRot();
        }
        return (float) Math.toDegrees(Math.atan2(-nose.x, nose.z));
    }

    /**
     * 目标分类（识别逻辑本体）。
     *
     * @return 分类常量；{@code -1} 表示"不标注"（自机发射的导弹、无关实体）
     */
    private static int classify(Entity e, LocalPlayer player, Entity ship) {
        if (isAircraft(e)) {
            return BLIP_PLANE;
        }
        if (e instanceof Player) {
            return BLIP_PLAYER;
        }
        if (e instanceof AircraftMissileEntity missile) {
            Entity owner = missile.ownerEntity();
            if (owner == player || owner == ship
                    || (owner != null && owner.getRootVehicle() == ship)) {
                return -1;      // 自己打出去的弹不标注
            }
            return BLIP_MISSILE;
        }
        if (e instanceof IcbmMissileEntity) {
            return BLIP_MISSILE;
        }
        if (e instanceof Type1130Entity) {
            return BLIP_AA;
        }
        // 诱饵 / 火箭弹 / 炸弹：体积小、寿命短，不占盘面（源项目同样不标注）
        if (e instanceof chinese.steel.com.entity.FlareDecoyEntity
                || e instanceof chinese.steel.com.entity.AircraftRocketEntity
                || e instanceof chinese.steel.com.entity.GravityBombEntity) {
            return -1;
        }
        if (e instanceof LivingEntity) {
            return BLIP_MOB;
        }
        return -1;
    }

    /** 按系数缩放 alpha（仅用于色调，不做颜色空间转换）。 */
    static int tint(int argb, float alpha) {
        int a = (int) ((argb >>> 24) * Mth.clamp(alpha, 0.0F, 1.0F));
        return (a << 24) | (argb & 0xFFFFFF);
    }
}
