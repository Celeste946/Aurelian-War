package chinese.steel.com.client.fx;

import chinese.steel.com.ballistics.BallisticSolver;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * <b>曳光条带几何</b>：把一条已解算的弹道变成顶点色四边形，不碰 GL 状态、不碰实体。
 *
 * <h2>为什么单独拆出来</h2>
 * 「什么时候画、画哪一发」属于 {@link IcbmTracerFx} 的调度问题；「一条曳光长什么样」
 * 是纯几何问题。拆开之后，条带可以用一个<b>记录型 {@link VertexConsumer}</b> 在无 GL
 * 的环境里跑出生顶点（见 {@code tools/CiwsTracerPreview.java}），把「宽度曲线、透明度
 * 曲线、顶点顺序」这类肉眼才能发现的错误变成可断言、可出图的东西。
 *
 * <h2>为什么是「圆角描边」而不是方头条带</h2>
 * 四个顶点拼出来的条带，两端是<b>平的</b>、两侧是<b>硬边</b>的 —— 在屏幕上看就是一根
 * 方块截面的直线，离近了尤其像贴了一条胶带。真实曳光弹是燃烧的圆柱体，视觉上是一根
 * <b>圆头、边缘发虚</b>的光条。这里用三个手段把「方」去掉：
 * <ol>
 *   <li><b>屏幕空间恒定 3 px 线宽</b>：世界宽度按 {@code 像素 × 距离 / 焦距} 反算，
 *       所以 8 格和 48 格看起来一样粗，不会远处缩成一条发丝、近处变成一根木棍；</li>
 *   <li><b>横向三段渐变</b>：核心 3 px 实心，两侧各留 0.8 px 从 alpha 1 渐隐到 0，
 *       等于手工做了一次横向抗锯齿，硬边消失后轮廓就读成圆的；</li>
 *   <li><b>圆头端帽</b>：弹头位置叠一个放射渐变的圆盘（中心亮、边缘全透明），
 *       把条带的平头盖住 —— 这就是「圆角」的来源。</li>
 * </ol>
 *
 * <p>代价是每个弹道段从 1 个四边形变成 3 个（三段横带）。48 格射程、10 发/s、
 * 同屏约 20 发时是 ~1900 个四边形 / 帧，仍在 {@code debugQuads} 的舒适区。
 */
public final class TracerStrip {

    // ---- 视觉时长规格（IcbmTracerFx 与离线预览共用）----

    /** 视觉慢放系数：真实飞行时间 × (1 / TIME_SCALE) = 屏幕上的播放时长。 */
    public static final float TIME_SCALE = 0.45F;
    /** 播放时长下限（tick）：极近目标也至少让人看到一条完整弹道。 */
    public static final float MIN_VISUAL_TICKS = 8.0F;
    /**
     * 播放时长上限（tick）：远射/高射的真实飞行时间可以到 45 tick，
     * 按 0.45 慢放会变成 100 tick（5 秒）一条弹道 —— 屏幕上会积压成一堵光墙。
     * 超过上限就按比例压缩慢放系数，长弹道放快一点，但形状仍然完整。
     */
    public static final float MAX_VISUAL_TICKS = 48.0F;
    /** 弹丸落地后整条弹道停留淡出的时长（tick）。 */
    public static final float HOLD_TICKS = 8.0F;
    /** 曳光拖尾长度（视觉 tick）：弹头后面那条亮条有多长。 */
    public static final float TRAIL_TICKS = 10.0F;

    /** 核心线宽（屏幕像素）。3 px 一圈反馈"偏细"，加大到 5 px。 */
    public static final float CORE_PX = 5.0F;
    /** 实心核心的半宽（像素）：3.2 px，剩下留给两侧的明暗过渡。 */
    public static final double CORE_HALF_PX = 1.60D;
    /** 柔边外沿的半宽（像素）：1.6→2.6 逐级压暗并透明，横截面读成圆柱。 */
    public static final double EDGE_HALF_PX = 2.60D;
    /** 弹头圆帽直径（屏幕像素）：实心部分略大于线宽，才能盖住条带的平头。 */
    public static final float HEAD_CAP_PX = CORE_PX + 2.0F;
    /** 圆盘分段数：12 段在 3~5 px 的尺寸下已经看不出多边形。 */
    private static final int DISC_SEGMENTS = 12;

    /**
     * 单发条带最多画多少段。
     *
     * <p>20 发/s、96 格射程时同屏可达 56 发；弹道采样间隔 0.5 tick，一条 34 tick 的
     * 弹道有 68 个采样点，逐点画就是 68×3 个四边形/发 —— 一共 1.1 万四边形。
     * 抽稀到 20 段后每段约 3 格，而 96 格弹道的拱高只有 5 格，单段内的弯曲量
     * 不到 0.03 格，肉眼完全看不出折线，开销降到 1/3。
     */
    private static final int MAX_SEGMENTS = 20;

    /**
     * 配色：弹头色 / 尾端色 / 整体透明度倍率。
     *
     * <p>白天暖黄白（镁/磷曳光弹的实际色温约 2500K）；夜间用红 —— 低亮度场景里暖白
     * 会丢掉色相（看着发灰），红色在深蓝夜色里对比度最高，也不会把夜视氛围冲白。
     */
    public record Palette(int coreR, int coreG, int coreB,
                          int tailR, int tailG, int tailB,
                          int flashR, int flashG, int flashB,
                          int impactR, int impactG, int impactB,
                          float alphaMul) {
    }

    public static final Palette DAY = new Palette(
            255, 246, 214,
            255, 132, 46,
            255, 238, 190,
            255, 172, 84,
            1.0F);

    public static final Palette NIGHT = new Palette(
            255, 78, 62,
            128, 10, 10,
            255, 120, 96,
            255, 56, 40,
            1.12F);

    // ---------------------------------------------------------------- 条带

    /**
     * 画 {@code [tailT, headT]} 这一段弹道（真实时间轴，单位 tick）。
     *
     * <p>端点用 {@link BallisticSolver.Path#at} 插值，不能用最近的采样点：采样间隔 0.5
     * tick 合 1.8 格，60 fps 下弹头每帧只前进约 0.5 格，直接取采样点会让弹头一格一格地跳。
     *
     * @param pxScale 距离 1 格处 1 像素对应的世界尺寸（= 1 / 屏幕焦距像素）
     */
    public static void strip(VertexConsumer vc, Matrix4f mat, Vec3 camPos,
                             BallisticSolver.Path path, float headT, float tailT,
                             float alphaScale, Palette pal, float pxScale) {
        if (path.size() < 2 || headT <= tailT + 1.0E-4F) {
            return;
        }
        Vec3 tail = path.at(tailT);
        Vec3 head = path.at(headT);
        float span = headT - tailT;

        int inside = 0;
        for (int i = 0; i < path.size(); i++) {
            float ti = path.times[i];
            if (ti > tailT && ti < headT) {
                inside++;
            }
        }
        int stride = Math.max(1, (inside + MAX_SEGMENTS - 1) / MAX_SEGMENTS);

        Vec3 prev = tail;
        float prevT = tailT;
        int seen = 0;
        for (int i = 0; i < path.size(); i++) {
            float ti = path.times[i];
            if (ti <= tailT) {
                continue;
            }
            if (ti >= headT) {
                break;
            }
            if (seen++ % stride != 0) {
                continue;
            }
            Vec3 cur = path.points[i];
            segment(vc, mat, camPos, prev, prevT, cur, ti, tailT, span, alphaScale, pal, pxScale);
            prev = cur;
            prevT = ti;
        }
        segment(vc, mat, camPos, prev, prevT, head, headT, tailT, span, alphaScale, pal, pxScale);
    }

    /**
     * 一段条带：横向三段（左渐隐 / 核心 / 右渐隐），线宽按屏幕像素反算。
     *
     * <p>横向用三段而不是一段，是为了让两侧顶点拿到不同的 alpha —— 一段四边形只有
     * 左右两组顶点，做不出「中间实、两边虚」的横截面。
     */
    private static void segment(VertexConsumer vc, Matrix4f mat, Vec3 camPos,
                                Vec3 a, float ta, Vec3 b, float tb, float tailT, float span,
                                float alphaScale, Palette pal, float pxScale) {
        Vec3 dir = b.subtract(a);
        if (dir.lengthSqr() < 1.0E-8D) {
            return;
        }
        dir = dir.normalize();
        Vec3 mid = a.add(b).scale(0.5D);
        Vec3 view = camPos.subtract(mid);
        if (view.lengthSqr() < 1.0E-6D) {
            return;
        }
        Vec3 side = dir.cross(view.normalize());
        if (side.lengthSqr() < 1.0E-8D) {
            return;
        }
        side = side.normalize();

        float ua = Mth.clamp((ta - tailT) / span, 0.0F, 1.0F);
        float ub = Mth.clamp((tb - tailT) / span, 0.0F, 1.0F);
        // 该端「1 像素」对应的世界尺寸：远端更大，所以两端分开算，避免斜看时楔形
        double pa = a.distanceTo(camPos) * pxScale;
        double pb = b.distanceTo(camPos) * pxScale;

        band(vc, mat, side, a, b, pa, pb, ua, ub, alphaScale, pal,
                -EDGE_HALF_PX, -CORE_HALF_PX, 0.0F, 1.0F, 0.50F, 0.74F);
        band(vc, mat, side, a, b, pa, pb, ua, ub, alphaScale, pal,
                -CORE_HALF_PX, CORE_HALF_PX, 1.0F, 1.0F, 0.92F, 1.0F);
        band(vc, mat, side, a, b, pa, pb, ua, ub, alphaScale, pal,
                CORE_HALF_PX, EDGE_HALF_PX, 1.0F, 0.0F, 1.0F, 0.50F);
    }

    /** 一条横带：{@code off0/off1} 是相对中心线的像素偏移，{@code e0/e1} 是两侧的 alpha 系数。 */
    private static void band(VertexConsumer vc, Matrix4f mat, Vec3 side,
                             Vec3 a, Vec3 b, double pa, double pb,
                             float ua, float ub, float alphaScale, Palette pal,
                             double off0, double off1, float e0, float e1,
                             float s0, float s1) {
        Vec3 a0 = a.add(side.scale(off0 * pa));
        Vec3 a1 = a.add(side.scale(off1 * pa));
        Vec3 b0 = b.add(side.scale(off0 * pb));
        Vec3 b1 = b.add(side.scale(off1 * pb));
        int ca0 = color(pal, ua, alphaScale * e0, s0);
        int ca1 = color(pal, ua, alphaScale * e1, s1);
        int cb0 = color(pal, ub, alphaScale * e0, s0);
        int cb1 = color(pal, ub, alphaScale * e1, s1);
        vc.vertex(mat, (float) a0.x, (float) a0.y, (float) a0.z).color(ca0).endVertex();
        vc.vertex(mat, (float) a1.x, (float) a1.y, (float) a1.z).color(ca1).endVertex();
        vc.vertex(mat, (float) b1.x, (float) b1.y, (float) b1.z).color(cb1).endVertex();
        vc.vertex(mat, (float) b0.x, (float) b0.y, (float) b0.z).color(cb0).endVertex();
    }

    /** 沿条带的顶点色：尾端暗、弹头亮；{@code shade} 再压一次亮度做横截面明暗。 */
    public static int color(Palette pal, float u, float alphaScale, float shade) {
        float k = u * u;
        int r = (int) ((pal.tailR() + (pal.coreR() - pal.tailR()) * k) * shade);
        int g = (int) ((pal.tailG() + (pal.coreG() - pal.tailG()) * k) * shade);
        int b = (int) ((pal.tailB() + (pal.coreB() - pal.tailB()) * k) * shade);
        // alpha 沿长度按 u² 走：只有靠近弹头的一段是亮的，尾端迅速隐没 —— 否则十几发
        // 叠在一起会糊成一根实心管子（看着像激光，不像曳光弹）
        int alpha = (int) (255.0F * (0.02F + 0.98F * u * u * u) * alphaScale * pal.alphaMul());
        return (Mth.clamp(alpha, 0, 255) << 24)
                | (Mth.clamp(r, 0, 255) << 16)
                | (Mth.clamp(g, 0, 255) << 8)
                | Mth.clamp(b, 0, 255);
    }

    // ---------------------------------------------------------------- 圆盘 / 圆帽

    /**
     * 弹头圆帽（像素半径）：盖住条带的平头，让端部读成半圆。
     *
     * @param pxScale 距离 1 格处 1 像素对应的世界尺寸
     */
    public static void headCap(VertexConsumer vc, Matrix4f mat, Vec3 camPos, Vec3 at,
                               Palette pal, float alphaScale, float pxScale) {
        double px = at.distanceTo(camPos) * pxScale;
        int r0 = Math.min(255, pal.coreR() + 20);
        int g0 = Math.min(255, pal.coreG() + 16);
        int b0 = Math.min(255, pal.coreB() + 16);
        float k = Mth.clamp(alphaScale * pal.alphaMul(), 0.0F, 1.0F);
        // 两层：实心圆头（边缘仍不透明，才盖得住条带平头）+ 外圈光晕
        disc(vc, mat, camPos, at, HEAD_CAP_PX * 0.5D * px,
                r0, g0, b0, (int) (252 * k), (int) (232 * k));
        disc(vc, mat, camPos, at, HEAD_CAP_PX * 1.35D * px,
                r0, g0, b0, (int) (96 * k), 0);
    }

    /**
     * 面向相机的圆盘：中心 alpha 最高、边缘 0，用 12 段扇形近似。
     *
     * <p>用退化四边形（前两个顶点重合）表达三角形 —— {@code debugQuads} 只接受 QUADS
     * 图元，退化边不会画出任何东西，剩下的那半个四边形就是三角形本体。
     */
    public static void disc(VertexConsumer vc, Matrix4f mat, Vec3 camPos, Vec3 at,
                            double radius, int r, int g, int b, int a) {
        disc(vc, mat, camPos, at, radius, r, g, b, a, 0);
    }

    /** 圆盘：中心 {@code centerA}、边缘 {@code rimA}，边缘不必透明（做实心圆头用）。 */
    public static void disc(VertexConsumer vc, Matrix4f mat, Vec3 camPos, Vec3 at,
                            double radius, int r, int g, int b, int centerA, int rimA) {
        if (radius <= 1.0E-5D || centerA <= 2) {
            return;
        }
        Vec3 view = camPos.subtract(at);
        if (view.lengthSqr() < 1.0E-6D) {
            return;
        }
        view = view.normalize();
        Vec3 right = new Vec3(0.0D, 1.0D, 0.0D).cross(view);
        if (right.lengthSqr() < 1.0E-6D) {
            right = new Vec3(1.0D, 0.0D, 0.0D).cross(view);
        }
        right = right.normalize();
        Vec3 up = view.cross(right).normalize();
        int center = (centerA << 24) | (r << 16) | (g << 8) | b;
        int rim = (rimA << 24) | (r << 16) | (g << 8) | b;
        for (int i = 0; i < DISC_SEGMENTS; i++) {
            double t0 = Math.PI * 2.0D * i / DISC_SEGMENTS;
            double t1 = Math.PI * 2.0D * (i + 1) / DISC_SEGMENTS;
            Vec3 p0 = at.add(right.scale(Math.cos(t0) * radius))
                    .add(up.scale(Math.sin(t0) * radius));
            Vec3 p1 = at.add(right.scale(Math.cos(t1) * radius))
                    .add(up.scale(Math.sin(t1) * radius));
            vc.vertex(mat, (float) at.x, (float) at.y, (float) at.z).color(center).endVertex();
            vc.vertex(mat, (float) at.x, (float) at.y, (float) at.z).color(center).endVertex();
            vc.vertex(mat, (float) p1.x, (float) p1.y, (float) p1.z).color(rim).endVertex();
            vc.vertex(mat, (float) p0.x, (float) p0.y, (float) p0.z).color(rim).endVertex();
        }
    }

    /** 直射光束（AH-64 机炮）：同样用圆头 —— 两条武器线在观感上保持一致。 */
    public static void beam(VertexConsumer vc, Matrix4f mat, Vec3 camPos,
                            Vec3 from, Vec3 to, float k, int r, int g, int b, float pxScale) {
        beam(vc, mat, camPos, from, to, k, r, g, b, pxScale, true);
    }

    /**
     * 直射光束，可关闭弹头圆帽。
     *
     * @param cap false = <b>不在末端叠圆头 + 光晕</b>。条带因此是平头收口，
     *            没有那枚「轨迹前端光点」。M1A2 并列机枪曳光按 2026-12-06 的要求
     *            走这条路（其余调用方仍传 true，行为不变）。
     */
    public static void beam(VertexConsumer vc, Matrix4f mat, Vec3 camPos,
                            Vec3 from, Vec3 to, float k, int r, int g, int b,
                            float pxScale, boolean cap) {
        Vec3 dir = to.subtract(from);
        if (dir.lengthSqr() < 1.0E-6D) {
            return;
        }
        dir = dir.normalize();
        Vec3 mid = from.add(to).scale(0.5D);
        Vec3 view = camPos.subtract(mid);
        if (view.lengthSqr() < 1.0E-6D) {
            return;
        }
        Vec3 side = dir.cross(view.normalize());
        if (side.lengthSqr() < 1.0E-6D) {
            return;
        }
        side = side.normalize();
        double pa = from.distanceTo(camPos) * pxScale;
        double pb = to.distanceTo(camPos) * pxScale;
        float alphaScale = k;
        band(vc, mat, side, from, to, pa, pb, 1.0F, 1.0F, alphaScale, mono(r, g, b),
                -EDGE_HALF_PX, -CORE_HALF_PX, 0.0F, 1.0F, 0.50F, 0.74F);
        band(vc, mat, side, from, to, pa, pb, 1.0F, 1.0F, alphaScale, mono(r, g, b),
                -CORE_HALF_PX, CORE_HALF_PX, 1.0F, 1.0F, 0.92F, 1.0F);
        band(vc, mat, side, from, to, pa, pb, 1.0F, 1.0F, alphaScale, mono(r, g, b),
                CORE_HALF_PX, EDGE_HALF_PX, 1.0F, 0.0F, 1.0F, 0.50F);
        if (cap) {
            headCap(vc, mat, camPos, to, mono(r, g, b), k, pxScale);
        }
    }

    /** 单色配色表（AH-64 直射用）。 */
    private static Palette mono(int r, int g, int b) {
        return new Palette(r, g, b, r, g, b, r, g, b, r, g, b, 1.0F);
    }

    private TracerStrip() {
    }
}
