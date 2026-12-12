import chinese.steel.com.entity.F14Stations;

import java.util.Locale;

/**
 * F-14 挂点<b>重心与对称性</b>的离线核算（当前仅 AIM-9 ×4）。
 *
 * <h2>为什么需要它</h2>
 * 挂点表是纯数据，改一个 x/z 不会有任何编译期或运行期报错，但会静默改变两件事：
 * <ol>
 *   <li><b>横滚力矩</b>：左右不对称 ⇒ 每打一枚弹机体就被推一下；</li>
 *   <li><b>纵向质心</b>：全挂载质心离机体原点越远，起飞/着陆时的配平越偏。</li>
 * </ol>
 *
 * <h2>判据</h2>
 * <ul>
 *   <li>任意剩余弹数下，横向力矩 |Σ m·x| &lt; 1 kg·格；</li>
 *   <li>打空过半后，纵向质心相对全挂载的漂移 &lt; 0.75 格；</li>
 *   <li>全挂载纵向质心只作信息输出：AIM-9 全部位于翼根侧轨，机体原点不是设计质心，
 *       原先面向腹部弹簇的 2% 硬判据已不适用。</li>
 * </ul>
 *
 * <h2>用法</h2>
 * <pre>
 *   javac -encoding UTF-8 -cp build/classes/java/main -d build/stations \
 *         tools/F14StationBalance.java
 *   java -cp "build/stations;build/classes/java/main" F14StationBalance
 * </pre>
 * 本工具零 MC / 零 JOML 依赖（F14Stations 是纯数据类）。
 */
public final class F14StationBalance {

    /** 真实弹重（kg）：AIM-9M。 */
    private static final double W_AIM9 = 85.0D;

    /** 横向力矩判据（kg·格）。 */
    private static final double LAT_TOL = 1.0D;
    /** 旧的全挂载纵向质心判据：只作信息输出，不再作为失败条件。 */
    private static final double FULL_CG_TOL_REL = 0.02D;
    /** 机身长度（{@code f14_mesh.json} 的 bbox z 跨度）。 */
    private static final double FUSELAGE_LENGTH = 13.7924D;
    /** 过半后纵向质心漂移判据（格，相对全挂载质心）。 */
    private static final double HALF_CG_TOL = 0.75D;

    public static void main(String[] args) {
        System.out.println("=== 挂点几何核对（模型空间，机头 −Z）===");
        System.out.printf(Locale.ROOT, "翼根侧轨 GLOVE_RAIL_Y = %.2f, x = ±%.2f%n",
                F14Stations.GLOVE_RAIL_Y, F14Stations.GLOVE_RAIL_X);
        System.out.println();

        System.out.printf(Locale.ROOT, "=== 全挂载（%d Sidewinder）===%n",
                F14Stations.AIM9.length);
        System.out.println("  弹种      质量kg   x̄       z̄       横向力矩");
        report("AIM-9", F14Stations.AIM9, W_AIM9);
        System.out.println();

        boolean ok = true;

        // ---- 1. 全挂载合成质心 ----
        double m = sum(F14Stations.AIM9, W_AIM9);
        double mx = sumX(F14Stations.AIM9, W_AIM9);
        double mz = sumZ(F14Stations.AIM9, W_AIM9);
        double cgZ = mz / m;
        double cgX = mx / m;
        double cgRel = Math.abs(cgZ) / FUSELAGE_LENGTH;
        System.out.println("=== 全挂载质心 ===");
        System.out.printf(Locale.ROOT, "  总质量      : %.0f kg%n", m);
        System.out.printf(Locale.ROOT, "  横向 x̄      : %+.4f 格  → 力矩 %.2f kg·格%n", cgX, mx);
        System.out.printf(Locale.ROOT, "  纵向 z̄      : %+.4f 格  = 机身长的 %.2f%%（信息项，旧判据 < %.0f%%）%n",
                cgZ, cgRel * 100.0D, FULL_CG_TOL_REL * 100.0D);
        boolean cgOk = Math.abs(mx) < LAT_TOL;
        System.out.println("  判定        : " + (cgOk ? "OK" : "FAIL"));
        ok &= cgOk;
        System.out.println();

        // ---- 2. 逐枚发射后的不平衡（关键：中途状态） ----
        System.out.println("=== 逐枚发射序列（每次左右成对，检查中途不平衡）===");
        System.out.println("  已发  剩余9   横向力矩    纵向质心");
        for (int step = 0; step <= 2; step++) {
            // 弹数从表长推导，⛔ 不要写死 —— 加挂点后写死的循环会漏算新站位
            int left9 = Math.max(0, F14Stations.AIM9.length - step * 2);
            if (left9 == 0) {
                break;
            }
            double mm = sumTail(F14Stations.AIM9, W_AIM9, left9);
            double mmx = sumTailX(F14Stations.AIM9, W_AIM9, left9);
            double mmz = sumTailZ(F14Stations.AIM9, W_AIM9, left9);
            double z = mmz / mm;
            System.out.printf(Locale.ROOT, "  %2d     %2d    %+8.2f    %+7.3f%n",
                    step * 2, left9, mmx, z);
            if (Math.abs(mmx) >= LAT_TOL) {
                System.out.println("       ✗ 横向不平衡超限");
                ok = false;
            }
            if (step >= 1 && Math.abs(z - cgZ) > HALF_CG_TOL) {
                System.out.println("       ✗ 过半后纵向质心漂移超限");
                ok = false;
            }
        }
        System.out.println();

        System.out.println(ok ? "RESULT: PASS" : "RESULT: FAIL");
        if (!ok) {
            System.exit(1);
        }
    }

    // ---------------------------------------------------------------- 计算

    private static void report(String name, float[][] t, double w) {
        double n = t.length;
        double sx = 0.0D;
        double sz = 0.0D;
        for (float[] p : t) {
            sx += p[0];
            sz += p[2];
        }
        System.out.printf(Locale.ROOT, "  %-9s %6.0f  %+6.3f  %+6.3f   %+8.1f%n",
                name, w, sx / n, sz / n, sx * w);
    }

    private static double sum(float[][] t, double w) {
        return t.length * w;
    }

    private static double sumX(float[][] t, double w) {
        double s = 0.0D;
        for (float[] p : t) {
            s += p[0] * w;
        }
        return s;
    }

    private static double sumZ(float[][] t, double w) {
        double s = 0.0D;
        for (float[] p : t) {
            s += p[2] * w;
        }
        return s;
    }

    // 剩余 left 枚 = 表尾 left 个（与 F14Stations.firstRemaining 同一语义）
    private static int from(float[][] t, int left) {
        return Math.max(0, t.length - left);
    }

    private static double sumTail(float[][] t, double w, int left) {
        return (t.length - from(t, left)) * w;
    }

    private static double sumTailX(float[][] t, double w, int left) {
        double s = 0.0D;
        for (int i = from(t, left); i < t.length; i++) {
            s += t[i][0] * w;
        }
        return s;
    }

    private static double sumTailZ(float[][] t, double w, int left) {
        double s = 0.0D;
        for (int i = from(t, left); i < t.length; i++) {
            s += t[i][2] * w;
        }
        return s;
    }

    private F14StationBalance() {
    }
}
