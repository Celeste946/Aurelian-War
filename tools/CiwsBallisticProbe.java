import chinese.steel.com.ballistics.BallisticParams;
import chinese.steel.com.ballistics.BallisticSolver;
import net.minecraft.world.phys.Vec3;

/**
 * 近防炮弹道解算探针：直接跑<b>编译产物里的</b> {@link BallisticSolver}，与
 * {@code tools/ciws_ballistic_sim.py} 的 Python 镜像逐项对照。
 *
 * <h2>为什么需要它</h2>
 * {@code ciws_ballistic_sim.py} 是把 Java 公式「抄」一份到 Python 里做数值回归的。
 * 抄写错误（正负号、插值方式、迭代顺序）不会被它自己发现 —— 两边一起错就都通过。
 * 这个探针跑真实字节码，用<b>独立</b>的验证路径（重新 simulate 一遍，用 {@code Path.at}
 * 量落点）复核，并打印与 Python 表一致的量级供人工比对。
 *
 * <h2>如何运行</h2>
 * 需要映射后的 MC jar + 依赖（Vec3 的静态初始化会拉 datafixerupper）：
 * <pre>
 * javac -cp "$CP" -d tools/build tools/CiwsBallisticProbe.java
 * java  -cp "tools/build;$CP" CiwsBallisticProbe
 * </pre>
 * 其中 {@code $CP} 至少包含 minecraft(映射后) + datafixerupper + joml + guava +
 * gson + slf4j-api + fastutil + build/classes/java/main。
 */
public final class CiwsBallisticProbe {

    /** 与 Type1130Entity 一致的几何常量。 */
    private static final double PIVOT_Y = 1.366D;
    private static final double BARREL = 1.81D;
    private static final float PITCH_MIN = -8.0F;
    private static final float PITCH_MAX = 85.0F;
    private static final double WINDOW = 80.0D;

    private static final BallisticParams BP = BallisticParams.CIWS_30MM;

    public static void main(String[] args) {
        System.out.printf("params: v0=%.2f k=%.5f g=%.3f%n", BP.muzzleSpeed(), BP.drag(),
                BP.gravity());
        geometry();
        table();
        highAltitude();
        movingTargets();
        determinism();
        System.out.println("all probe checks passed");
    }

    private static BallisticSolver.Mount mount(Vec3 pivot) {
        return new BallisticSolver.Mount(pivot, BARREL, PITCH_MIN, PITCH_MAX, WINDOW);
    }

    /**
     * 炮口几何自洽：{@code muzzleOf} 必须等价于实体的
     * {@code modelToWorld(TURRET_AXIS_X, GUN_PIVOT_Y + L·sin p, GUN_PIVOT_Z − L·cos p)}。
     */
    private static void geometry() {
        double axisX = -0.0336D;
        double axisZ = -0.0733D;
        double worst = 0.0D;
        for (float yaw = -180.0F; yaw <= 180.0F; yaw += 17.0F) {
            for (float pitch = PITCH_MIN; pitch <= PITCH_MAX; pitch += 7.0F) {
                double rad = Math.toRadians(180.0D - yaw);
                double c = Math.cos(rad);
                double s = Math.sin(rad);
                double pr = Math.toRadians(pitch);
                double dx = 0.0D;
                double dz = -BARREL * Math.cos(pr);
                Vec3 expect = new Vec3(axisX + dx * c + dz * s,
                        PIVOT_Y + BARREL * Math.sin(pr),
                        axisZ - dx * s + dz * c);
                // 实体在原点时，炮耳世界坐标就是 (axisX, PIVOT_Y, axisZ)
                Vec3 pivot = new Vec3(axisX, PIVOT_Y, axisZ);
                Vec3 actual = BallisticSolver.muzzleOf(mount(pivot), yaw, pitch);
                worst = Math.max(worst, expect.distanceTo(actual));
            }
        }
        System.out.printf("[geometry] muzzleOf vs modelToWorld 最大偏差 %.6f 格%n", worst);
        if (worst > 1.0E-6D) {
            throw new IllegalStateException("炮口几何与渲染器不一致");
        }
    }

    /** 与 Python 表 1 对照：飞行时间 / 抬射角 / 独立复算的落点残差。 */
    private static void table() {
        System.out.println("[table] 射程 飞行tick 抬角° 落点残差格 末速");
        Vec3 pivot = new Vec3(0.5D, PIVOT_Y, 0.5D);
        double worst = 0.0D;
        for (int range : new int[]{16, 48, 96, 144, 180}) {
            Vec3 aim = new Vec3(0.5D, PIVOT_Y, 0.5D + range);
            BallisticSolver.Solution sol = BallisticSolver.solveAim(mount(pivot), 0.0F,
                    aim, Vec3.ZERO, BP);
            Vec3 muzzle = BallisticSolver.muzzleOf(mount(pivot), sol.yaw(), sol.pitch());
            BallisticSolver.Path path = BallisticSolver.simulate(muzzle,
                    BallisticSolver.launchDir(sol.yaw(), sol.pitch()), BP);
            double miss = closestApproach(path, aim);
            worst = Math.max(worst, Math.abs(miss));
            Vec3 end = path.at(sol.flight());
            System.out.printf("  %2d  %8.3f %7.3f %10.4f  (%.2f, %.2f, %.2f)%n",
                    range, sol.flight(), sol.pitch(), miss, end.x, end.y, end.z);
        }
        System.out.printf("[table] 最大落点残差 %.4f 格%n", worst);
        if (worst > 0.05D) {
            throw new IllegalStateException("落点残差超标");
        }
    }

    /** 高空目标：抬高后的包线必须真的能命中，而不只是"能索敌"。 */
    private static void highAltitude() {
        System.out.println("[alt] 水平 高度 抬角° 飞行tick 落点残差 可开火");
        Vec3 pivot = new Vec3(0.0D, PIVOT_Y, 0.0D);
        double worst = 0.0D;
        for (double horiz : new double[]{0.0D, 8.0D, 20.0D, 40.0D}) {
            for (double alt : new double[]{20.0D, 40.0D, 60.0D, 72.0D}) {
                Vec3 aim = new Vec3(0.0D, PIVOT_Y + alt, horiz);
                BallisticSolver.Solution sol = BallisticSolver.solveAim(mount(pivot), 0.0F,
                        aim, Vec3.ZERO, BP);
                Vec3 muzzle = BallisticSolver.muzzleOf(mount(pivot), sol.yaw(), sol.pitch());
                BallisticSolver.Path path = BallisticSolver.simulate(muzzle,
                        BallisticSolver.launchDir(sol.yaw(), sol.pitch()), BP);
                double miss = closestApproach(path, aim);
                boolean limited = sol.pitch() >= PITCH_MAX - 1.0E-6D;
                if (!limited && sol.feasible()) {
                    worst = Math.max(worst, miss);
                }
                System.out.printf("  %5.0f %4.0f %7.2f %8.3f %9.4f %6s%s%n",
                        horiz, alt, sol.pitch(), sol.flight(), miss,
                        sol.feasible() ? "yes" : "no", limited ? " (限位)" : "");
            }
        }
        System.out.printf("[alt] 非限位工况最大落点残差 %.4f 格%n", worst);
        if (worst > 1.2D) {
            throw new IllegalStateException("高空弹道残差超标");
        }
    }

    /** 与 Python 表 3 对照：横穿目标的提前量解算。 */
    private static void movingTargets() {
        System.out.println("[lead] 射程 目标速 解算tick 拦截距离 最近距误差 可开火");
        Vec3 pivot = new Vec3(0.0D, PIVOT_Y, 0.0D);
        double worst = 0.0D;
        for (int range : new int[]{16, 30, 46}) {
            for (double speed : new double[]{0.5D, 1.5D}) {
                Vec3 target = new Vec3(0.0D, PIVOT_Y, range);
                Vec3 vel = new Vec3(speed, 0.0D, 0.0D);
                BallisticSolver.Solution sol = BallisticSolver.solveAim(mount(pivot), 0.0F,
                        target, vel, BP);
                Vec3 muzzle = BallisticSolver.muzzleOf(mount(pivot), sol.yaw(), sol.pitch());
                BallisticSolver.Path path = BallisticSolver.simulate(muzzle,
                        BallisticSolver.launchDir(sol.yaw(), sol.pitch()), BP,
                        sol.flight() + 8.0D);
                double best = Double.MAX_VALUE;
                for (double t = 0.0D; t <= path.flightTicks(); t += 0.01D) {
                    Vec3 q = target.add(vel.scale(t));
                    best = Math.min(best, path.at(t).distanceTo(q));
                }
                if (sol.feasible()) {
                    worst = Math.max(worst, best);
                }
                System.out.printf("  %2d  %5.1f %9.3f %9.2f %10.4f  %s%n",
                        range, speed, sol.flight(), sol.range(), best,
                        sol.feasible() ? "yes" : "no(超窗)");
            }
        }
        System.out.printf("[lead] 可开火工况最大最近距误差 %.4f 格%n", worst);
        if (worst > 0.25D) {
            throw new IllegalStateException("提前量残差超标");
        }
    }

    /** 同一输入必须得到逐位相同的输出（服务端解算 / 客户端重建的前提）。 */
    private static void determinism() {
        Vec3 pivot = new Vec3(3.0D, 64.0D, -7.0D);
        BallisticSolver.Solution a = BallisticSolver.solveAim(mount(pivot), 12.0F,
                new Vec3(20.0D, 66.0D, 24.0D), new Vec3(-0.2D, 0.0D, 0.15D), BP);
        BallisticSolver.Solution b = BallisticSolver.solveAim(mount(pivot), 12.0F,
                new Vec3(20.0D, 66.0D, 24.0D), new Vec3(-0.2D, 0.0D, 0.15D), BP);
        BallisticSolver.Path pa = BallisticSolver.simulate(
                BallisticSolver.muzzleOf(mount(pivot), a.yaw(), a.pitch()),
                BallisticSolver.launchDir(a.yaw(), a.pitch()), BP);
        BallisticSolver.Path pb = BallisticSolver.simulate(
                BallisticSolver.muzzleOf(mount(pivot), b.yaw(), b.pitch()),
                BallisticSolver.launchDir(b.yaw(), b.pitch()), BP);
        boolean same = a.yaw() == b.yaw() && a.pitch() == b.pitch()
                && a.flight() == b.flight() && pa.size() == pb.size();
        for (int i = 0; same && i < pa.size(); i++) {
            same = pa.points[i].equals(pb.points[i]) && pa.times[i] == pb.times[i];
        }
        System.out.printf("[determinism] yaw=%.4f pitch=%.4f flight=%.4f samples=%d same=%s%n",
                a.yaw(), a.pitch(), a.flight(), pa.size(), same);
        if (!same) {
            throw new IllegalStateException("解算不确定");
        }
    }

    /**
     * 独立复算：弹道与瞄准点的最小三维距离（不复用解算器内部的 probe，
     * 只走公开的 {@code simulate} + {@code Path.at}，避免「同一段代码自证」）。
     */
    private static double closestApproach(BallisticSolver.Path path, Vec3 aim) {
        double best = Double.MAX_VALUE;
        for (double t = 0.0D; t <= path.flightTicks(); t += 0.005D) {
            best = Math.min(best, path.at(t).distanceTo(aim));
        }
        return best;
    }

    private CiwsBallisticProbe() {
    }
}
