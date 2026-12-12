import chinese.steel.com.ballistics.BallisticParams;
import chinese.steel.com.ballistics.BallisticSolver;
import chinese.steel.com.client.fx.TracerStrip;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 近防炮曳光离线预览：调用<b>真实的</b> {@link TracerStrip} 生成顶点，再用一个只写
 * 像素的软件光栅器出图（不碰 GL、不需要开游戏）。
 *
 * <h2>为什么需要它</h2>
 * 曳光是纯视觉功能，"编译通过"什么也证明不了：条带可能宽度为 0、透明度全 0、
 * 顶点退化成一个点、或者时间轴算错导致弹头永远停在炮口。这个预览器把
 * {@link TracerStrip} 的输出录下来直接画成图，一眼就能看出「有没有弧线、有没有拖尾、
 * 昼夜配色对不对」。同时它还能对顶点数据做断言（NaN / 数量 / 透明度范围），
 * 把肉眼检查变成可回归的检查。
 *
 * <h2>如何运行</h2>
 * <pre>
 * javac -cp "$CP" -d tools/build tools/CiwsTracerPreview.java
 * java  -cp "tools/build;$CP" CiwsTracerPreview
 * </pre>
 * {@code $CP} = build/classes/java/main + build/classes/java/client + 映射后 MC jar + 依赖。
 * 输出 {@code tools/ciws_tracer_day.png} / {@code tools/ciws_tracer_night.png}。
 */
public final class CiwsTracerPreview {

    private static final int W = 960;
    private static final int H = 540;
    private static final double FOV_DEG = 50.0D;

    private static final BallisticParams BP = BallisticParams.CIWS_30MM;
    /** 与游戏内 pxToWorldScale 同源：用预览机位自己的焦距，线宽才是真的 3 px。 */
    private static float pxScale() {
        double focal = (H * 0.5D) / Math.tan(Math.toRadians(FOV_DEG) * 0.5D);
        return (float) (1.0D / focal);
    }
    private static final double PIVOT_Y = 2.0D;
    private static final double BARREL = 1.81D;
    private static final float PITCH_MIN = -8.0F;
    private static final float PITCH_MAX = 82.0F;
    private static final double WINDOW = 24.0D;
    private static final double TARGET_RANGE = 36.0D;
    /** 开火间隔（tick），与 Type1130Entity.FIRE_INTERVAL 一致。 */
    private static final int FIRE_INTERVAL = 2;
    /** 截图时刻：此时同屏既有飞行中的曳光，也有已经落地并停留的整条弹道。 */
    private static final int CAPTURE_TICK = 60;

    private static final Vec3 PIVOT = new Vec3(0.0D, PIVOT_Y, 0.0D);
    private static final BallisticSolver.Mount MOUNT =
            new BallisticSolver.Mount(PIVOT, BARREL, PITCH_MIN, PITCH_MAX, WINDOW);

    public static void main(String[] args) throws Exception {
        BallisticSolver.Solution sol = BallisticSolver.solveAim(MOUNT, 0.0F,
                new Vec3(0.0D, PIVOT_Y, TARGET_RANGE), Vec3.ZERO, BP);
        Vec3 muzzle = BallisticSolver.muzzleOf(MOUNT, sol.yaw(), sol.pitch());
        BallisticSolver.Path full = BallisticSolver.simulate(muzzle,
                BallisticSolver.launchDir(sol.yaw(), sol.pitch()), BP);
        BallisticSolver.Path path = trimToRange(full, muzzle, TARGET_RANGE);
        float flight = path.flightTicks();
        float visual = Math.max(flight / TracerStrip.TIME_SCALE, TracerStrip.MIN_VISUAL_TICKS);
        System.out.printf("aim: yaw=%.3f° pitch=%.3f° flight=%.3f tick → 播放 %.1f tick, "
                        + "总寿命 %.1f tick, 采样点 %d%n",
                sol.yaw(), sol.pitch(), flight, visual, visual + TracerStrip.HOLD_TICKS,
                path.size());

        // ---- 生成与游戏同一套时间轴的一轮连射 ----
        Recorder rec = new Recorder();
        List<Float> ages = new ArrayList<>();
        int live = 0;
        int landed = 0;
        for (int start = 0; start <= CAPTURE_TICK; start += FIRE_INTERVAL) {
            float age = CAPTURE_TICK - start;
            if (age > visual + TracerStrip.HOLD_TICKS) {
                continue;
            }
            live++;
            if (age * TracerStrip.TIME_SCALE < flight) {
                // 飞行中：弹头 + 拖尾（与 IcbmTracerFx.drawRound 同构）
                float tPhys = age * TracerStrip.TIME_SCALE;
                float trail = TracerStrip.TRAIL_TICKS * TracerStrip.TIME_SCALE;
                TracerStrip.strip(rec, IDENT, EYE, path, tPhys,
                        Math.max(0.0F, tPhys - trail), 1.0F, TracerStrip.DAY, pxScale());
                TracerStrip.headCap(rec, IDENT, EYE, path.at(tPhys), TracerStrip.DAY,
                        1.0F, pxScale());
            } else {
                landed++;
                float g = 1.0F - (age - visual) / TracerStrip.HOLD_TICKS;
                TracerStrip.strip(rec, IDENT, EYE, path, flight, 0.0F, g * 0.9F,
                        TracerStrip.DAY, pxScale());
                TracerStrip.disc(rec, IDENT, EYE, path.end(), 0.5D * g, 255, 172, 84,
                        (int) (220 * g));
            }
            ages.add(age);
        }
        rec.stats("day", live, landed);
        render("tools/ciws_tracer_day.png", rec, true, path);

        // ---- 夜间配色：同一帧、同一几何，只换配色表 ----
        Recorder night = new Recorder();
        for (int start = 0; start <= CAPTURE_TICK; start += FIRE_INTERVAL) {
            float age = CAPTURE_TICK - start;
            if (age > visual + TracerStrip.HOLD_TICKS) {
                continue;
            }
            if (age * TracerStrip.TIME_SCALE < flight) {
                float tPhys = age * TracerStrip.TIME_SCALE;
                float trail = TracerStrip.TRAIL_TICKS * TracerStrip.TIME_SCALE;
                TracerStrip.strip(night, IDENT, EYE, path, tPhys,
                        Math.max(0.0F, tPhys - trail), 1.0F, TracerStrip.NIGHT, pxScale());
                TracerStrip.headCap(night, IDENT, EYE, path.at(tPhys), TracerStrip.NIGHT,
                        1.0F, pxScale());
            } else {
                float g = 1.0F - (age - visual) / TracerStrip.HOLD_TICKS;
                TracerStrip.strip(night, IDENT, EYE, path, flight, 0.0F, g * 0.9F,
                        TracerStrip.NIGHT, pxScale());
                TracerStrip.disc(night, IDENT, EYE, path.end(), 0.5D * g, 255, 56, 40,
                        (int) (230 * g));
            }
        }
        night.stats("night", live, landed);
        render("tools/ciws_tracer_night.png", night, false, path);

        // 同时把弹道的实际高度曲线打印出来，便于核对「是否真的是一条拱形」
        System.out.printf("trajectory apex: y=%.3f at x=%.1f (muzzle y=%.3f)%n",
                apex(path), apexX(path), muzzle.y);
        System.out.println("preview done");
    }

    // ---------------------------------------------------------------- 弹道裁剪

    /** 截到目标水平距离处（与客户端的世界裁剪等价）。 */
    private static BallisticSolver.Path trimToRange(BallisticSolver.Path full, Vec3 from,
                                                    double range) {
        double prevD = 0.0D;
        for (int i = 1; i < full.size(); i++) {
            double d = from.distanceTo(full.points[i]);
            if (d >= range) {
                double f = (range - prevD) / Math.max(1.0E-9D, d - prevD);
                double t = full.times[i - 1] + (full.times[i] - full.times[i - 1]) * f;
                return full.trimmed(t, full.points[i - 1].lerp(full.points[i], f));
            }
            prevD = d;
        }
        return full;
    }

    private static double apex(BallisticSolver.Path path) {
        double y = -1.0E9D;
        for (Vec3 p : path.points) {
            y = Math.max(y, p.y);
        }
        return y;
    }

    private static double apexX(BallisticSolver.Path path) {
        double y = -1.0E9D;
        double x = 0.0D;
        for (Vec3 p : path.points) {
            if (p.y > y) {
                y = p.y;
                x = p.z;
            }
        }
        return x;
    }

    // ---------------------------------------------------------------- 相机 / 光栅

    private static final Matrix4f IDENT = new Matrix4f();
    /** 机位：侧后方、接近炮口高度（低机位能把 1 格多的弹道拱形读出来）。 */
    private static final Vec3 EYE = new Vec3(18.5D, 2.75D, -7.0D);
    private static final Vec3 LOOK = new Vec3(-0.5D, 2.6D, 16.0D);

    private static void render(String file, Recorder rec, boolean day,
                               BallisticSolver.Path path) throws Exception {
        Vec3 fwd = LOOK.subtract(EYE).normalize();
        // 右手系：right = up × fwd（写成 fwd × up 会得到左手系，图像左右镜像）
        Vec3 right = new Vec3(0.0D, 1.0D, 0.0D).cross(fwd).normalize();
        Vec3 up = fwd.cross(right).normalize();
        double focal = (H * 0.5D) / Math.tan(Math.toRadians(FOV_DEG) * 0.5D);

        int[] px = new int[W * H];
        // ---- 背景：天空渐变 + 地面平面（带网格线做距离参照）----
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                double ndcX = (x - W * 0.5D) / focal;
                double ndcY = -(y - H * 0.5D) / focal;
                Vec3 dir = right.scale(ndcX).add(up.scale(ndcY)).add(fwd).normalize();
                px[y * W + x] = groundOrSky(dir, day);
            }
        }

        // ---- 目标箱（纯场景参照：让「弹道落在哪」一眼可读）----
        drawBox(px, new Vec3(-0.35D, PIVOT_Y - 1.0D, TARGET_RANGE - 0.35D),
                new Vec3(0.35D, PIVOT_Y + 0.9D, TARGET_RANGE + 0.35D),
                right, up, fwd, focal, day);

        // ---- 三角形收集 + 远到近排序 ----
        List<Tri> tris = new ArrayList<>();
        for (int q = 0; q + 3 < rec.vertexCount; q += 4) {
            addTri(tris, rec, q, q + 1, q + 2, EYE, right, up, fwd, focal);
            addTri(tris, rec, q, q + 2, q + 3, EYE, right, up, fwd, focal);
        }
        tris.sort(Comparator.comparingDouble(t -> -t.depth));

        for (Tri t : tris) {
            fill(px, t);
        }

        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        img.setRGB(0, 0, W, H, px, 0, W);
        ImageIO.write(img, "png", new File(file));
        // 放大裁剪：3 px 线宽在全图里看不清「是不是圆头」，切一块 6 倍放大另存
        zoom(px, file.replace(".png", "_zoom.png"), 300, 250, 190, 70, 6);
        System.out.printf("[preview] %s  %d 三角形  → %s%n", day ? "day" : "night",
                tris.size(), file);
        if (tris.isEmpty()) {
            throw new IllegalStateException("没有画出任何三角形");
        }
    }

    /** 画一个轴对齐长方体（目标参照物）。 */
    private static void drawBox(int[] px, Vec3 min, Vec3 max, Vec3 right, Vec3 up, Vec3 fwd,
                                double focal, boolean day) {
        Vec3[] c = new Vec3[8];
        int i = 0;
        for (int xi = 0; xi < 2; xi++) {
            for (int yi = 0; yi < 2; yi++) {
                for (int zi = 0; zi < 2; zi++) {
                    c[i++] = new Vec3(xi == 0 ? min.x : max.x, yi == 0 ? min.y : max.y,
                            zi == 0 ? min.z : max.z);
                }
            }
        }
        int[][] faces = {{0, 1, 3, 2}, {4, 6, 7, 5}, {0, 4, 5, 1},
                         {2, 3, 7, 6}, {0, 2, 6, 4}, {1, 5, 7, 3}};
        int[] shade = {150, 90, 120, 110, 135, 105};
        for (int f = 0; f < faces.length; f++) {
            double[] sx = new double[4];
            double[] sy = new double[4];
            boolean skip = false;
            double depth = 0.0D;
            for (int k = 0; k < 4; k++) {
                Vec3 p = c[faces[f][k]].subtract(EYE);
                double z = p.dot(fwd);
                if (z < 0.08D) {
                    skip = true;
                    break;
                }
                sx[k] = W * 0.5D + p.dot(right) / z * focal;
                sy[k] = H * 0.5D - p.dot(up) / z * focal;
                depth += z;
            }
            if (skip) {
                continue;
            }
            int base = shade[f];
            int col = day ? rgb(base, base + 6, base - 4)
                    : rgb(base / 3, (base + 6) / 3, (base - 4) / 3);
            Tri t1 = new Tri();
            Tri t2 = new Tri();
            int[] order = {0, 1, 2, 0, 2, 3};
            for (int k = 0; k < 3; k++) {
                t1.sx[k] = sx[order[k]];
                t1.sy[k] = sy[order[k]];
                t1.r[k] = (col >> 16) & 0xFF;
                t1.g[k] = (col >> 8) & 0xFF;
                t1.b[k] = col & 0xFF;
                t1.a[k] = 255;
                t2.sx[k] = sx[order[k + 3]];
                t2.sy[k] = sy[order[k + 3]];
                t2.r[k] = (col >> 16) & 0xFF;
                t2.g[k] = (col >> 8) & 0xFF;
                t2.b[k] = col & 0xFF;
                t2.a[k] = 255;
            }
            t1.depth = t2.depth = depth / 4.0D;
            fill(px, t1);
            fill(px, t2);
        }
    }

    /** 最近邻放大裁剪，用来肉眼核对线宽与端帽形状。 */
    private static void zoom(int[] px, String file, int cx, int cy, int w, int h, int scale)
            throws Exception {
        BufferedImage img = new BufferedImage(w * scale, h * scale, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h * scale; y++) {
            for (int x = 0; x < w * scale; x++) {
                int sx = Math.min(W - 1, Math.max(0, cx + x / scale));
                int sy = Math.min(H - 1, Math.max(0, cy + y / scale));
                img.setRGB(x, y, px[sy * W + sx]);
            }
        }
        ImageIO.write(img, "png", new File(file));
        System.out.printf("[zoom] %s  %dx%d @%dx → %s%n", file, w, h, scale, file);
    }

    private static int groundOrSky(Vec3 dir, boolean day) {
        if (dir.y < -1.0E-4D) {
            double t = (0.0D - EYE.y) / dir.y;
            double gx = EYE.x + dir.x * t;
            double gz = EYE.z + dir.z * t;
            double dist = Math.hypot(gx, gz);
            boolean grid = (Math.abs(gx % 4.0D) < 0.10D || Math.abs(gz % 4.0D) < 0.10D);
            double fog = Math.min(1.0D, dist / 90.0D);
            double base = grid ? 0.26D : 0.34D;
            if (day) {
                int r = (int) (255 * lerp(base * 0.62D, 0.72D, fog));
                int g = (int) (255 * lerp(base * 0.72D, 0.78D, fog));
                int b = (int) (255 * lerp(base * 0.55D, 0.80D, fog));
                return (r << 16) | (g << 8) | b;
            }
            int r = (int) (255 * lerp(base * 0.30D, 0.16D, fog));
            int g = (int) (255 * lerp(base * 0.34D, 0.18D, fog));
            int b = (int) (255 * lerp(base * 0.38D, 0.26D, fog));
            return (r << 16) | (g << 8) | b;
        }
        double k = Math.max(0.0D, Math.min(1.0D, dir.y * 2.2D));
        if (day) {
            return (rgb((int) (255 * lerp(0.56D, 0.36D, k)),
                    (int) (255 * lerp(0.72D, 0.58D, k)),
                    (int) (255 * lerp(0.90D, 0.86D, k))));
        }
        return rgb((int) (255 * lerp(0.05D, 0.02D, k)),
                (int) (255 * lerp(0.06D, 0.03D, k)),
                (int) (255 * lerp(0.12D, 0.06D, k)));
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    private static int rgb(int r, int g, int b) {
        return (Math.min(255, r) << 16) | (Math.min(255, g) << 8) | Math.min(255, b);
    }

    private static void addTri(List<Tri> out, Recorder rec, int i0, int i1, int i2,
                               Vec3 eye, Vec3 right, Vec3 up, Vec3 fwd, double focal) {
        Tri t = new Tri();
        int[] idx = {i0, i1, i2};
        for (int k = 0; k < 3; k++) {
            int i = idx[k];
            Vec3 p = new Vec3(rec.pos[i * 3], rec.pos[i * 3 + 1], rec.pos[i * 3 + 2])
                    .subtract(eye);
            double z = p.dot(fwd);
            if (z < 0.08D) {
                return;
            }
            t.sx[k] = W * 0.5D + p.dot(right) / z * focal;
            t.sy[k] = H * 0.5D - p.dot(up) / z * focal;
            int c = rec.col[i];
            t.r[k] = (c >> 16) & 0xFF;
            t.g[k] = (c >> 8) & 0xFF;
            t.b[k] = c & 0xFF;
            t.a[k] = (c >> 24) & 0xFF;
            t.depth += z;
        }
        t.depth /= 3.0D;
        out.add(t);
    }

    private static void fill(int[] px, Tri t) {
        double minX = Math.min(t.sx[0], Math.min(t.sx[1], t.sx[2]));
        double maxX = Math.max(t.sx[0], Math.max(t.sx[1], t.sx[2]));
        double minY = Math.min(t.sy[0], Math.min(t.sy[1], t.sy[2]));
        double maxY = Math.max(t.sy[0], Math.max(t.sy[1], t.sy[2]));
        int x0 = Math.max(0, (int) Math.floor(minX));
        int x1 = Math.min(W - 1, (int) Math.ceil(maxX));
        int y0 = Math.max(0, (int) Math.floor(minY));
        int y1 = Math.min(H - 1, (int) Math.ceil(maxY));
        double d = (t.sy[1] - t.sy[2]) * (t.sx[0] - t.sx[2])
                + (t.sx[2] - t.sx[1]) * (t.sy[0] - t.sy[2]);
        if (Math.abs(d) < 1.0E-9D) {
            return;
        }
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                double w0 = ((t.sy[1] - t.sy[2]) * (x + 0.5D - t.sx[2])
                        + (t.sx[2] - t.sx[1]) * (y + 0.5D - t.sy[2])) / d;
                double w1 = ((t.sy[2] - t.sy[0]) * (x + 0.5D - t.sx[2])
                        + (t.sx[0] - t.sx[2]) * (y + 0.5D - t.sy[2])) / d;
                double w2 = 1.0D - w0 - w1;
                if (w0 < -0.002D || w1 < -0.002D || w2 < -0.002D) {
                    continue;
                }
                double a = w0 * t.a[0] + w1 * t.a[1] + w2 * t.a[2];
                if (a <= 1.0D) {
                    continue;
                }
                double al = Math.min(1.0D, a / 255.0D);
                int r = (int) (w0 * t.r[0] + w1 * t.r[1] + w2 * t.r[2]);
                int g = (int) (w0 * t.g[0] + w1 * t.g[1] + w2 * t.g[2]);
                int b = (int) (w0 * t.b[0] + w1 * t.b[1] + w2 * t.b[2]);
                int i = y * W + x;
                int dr = (px[i] >> 16) & 0xFF;
                int dg = (px[i] >> 8) & 0xFF;
                int db = px[i] & 0xFF;
                px[i] = rgb((int) (r * al + dr * (1.0D - al)),
                        (int) (g * al + dg * (1.0D - al)),
                        (int) (b * al + db * (1.0D - al)));
            }
        }
    }

    private static final class Tri {
        final double[] sx = new double[3];
        final double[] sy = new double[3];
        final int[] r = new int[3];
        final int[] g = new int[3];
        final int[] b = new int[3];
        final int[] a = new int[3];
        double depth;
    }

    // ---------------------------------------------------------------- 顶点记录

    /**
     * 记录型 {@link VertexConsumer}：只存位置与颜色，不上传 GL。
     *
     * <p>顶点顺序在这里就能验证：{@code strip()} 每段写 4 个顶点，{@code endVertex}
     * 计数不整除 4 就说明有条带被写残了。
     */
    private static final class Recorder implements VertexConsumer {
        float[] pos = new float[4096 * 3];
        int[] col = new int[4096];
        int vertexCount;

        @Override
        public VertexConsumer vertex(double x, double y, double z) {
            if (this.vertexCount * 3 + 2 >= this.pos.length) {
                float[] np = new float[this.pos.length * 2];
                System.arraycopy(this.pos, 0, np, 0, this.pos.length);
                this.pos = np;
                int[] nc = new int[this.col.length * 2];
                System.arraycopy(this.col, 0, nc, 0, this.col.length);
                this.col = nc;
            }
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalStateException("顶点坐标非法: " + x + "," + y + "," + z);
            }
            this.pos[this.vertexCount * 3] = (float) x;
            this.pos[this.vertexCount * 3 + 1] = (float) y;
            this.pos[this.vertexCount * 3 + 2] = (float) z;
            return this;
        }

        @Override
        public VertexConsumer color(int r, int g, int b, int a) {
            this.col[this.vertexCount] = (a << 24) | (r << 16) | (g << 8) | b;
            return this;
        }

        @Override
        public VertexConsumer uv(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer overlayCoords(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer uv2(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer normal(float x, float y, float z) {
            return this;
        }

        @Override
        public void endVertex() {
            this.vertexCount++;
        }

        @Override
        public void defaultColor(int r, int g, int b, int a) {
        }

        @Override
        public void unsetDefaultColor() {
        }

        void stats(String tag, int live, int landed) {
            if (this.vertexCount % 4 != 0) {
                throw new IllegalStateException("顶点数 " + this.vertexCount + " 不是 4 的倍数");
            }
            int minA = 255;
            int maxA = 0;
            for (int i = 0; i < this.vertexCount; i++) {
                int a = (this.col[i] >> 24) & 0xFF;
                minA = Math.min(minA, a);
                maxA = Math.max(maxA, a);
            }
            System.out.printf("[%s] 弹丸 %d 发（飞行 %d / 停留 %d） → %d 四边形 %d 顶点, "
                            + "alpha %d..%d%n",
                    tag, live, live - landed, landed, this.vertexCount / 4, this.vertexCount,
                    minA, maxA);
            if (maxA < 200) {
                throw new IllegalStateException("没有足够亮的顶点，曳光会看不见");
            }
            if (this.vertexCount == 0) {
                throw new IllegalStateException("没有生成任何顶点");
            }
        }
    }

    private CiwsTracerPreview() {
    }
}
