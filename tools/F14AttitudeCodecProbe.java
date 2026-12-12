import chinese.steel.com.entity.flight.AircraftAttitudeCodec;

import org.joml.Quaternionf;

import java.util.Random;

/**
 * 姿态量化编解码的离线验证（打在<b>真实实现</b>上，不是它的复述）。
 *
 * <h2>为什么必须有这个探针</h2>
 * {@link AircraftAttitudeCodec} 把四元数压到 30 bit，属于「有损但要求可忽略」的
 * 变换。这类变换的错误分布不是均匀的：
 * <ul>
 *   <li><b>固定丢弃 w</b> 的方案在 w→0（旋转接近 180°，即筋斗顶部）时误差放大到 4.5°；
 *   <li>欧拉角方案在 pitch→±90°（垂直爬升）时抖动；
 *   <li>smallest-three 理论上无病态点，但「理论上」不算证据 —— 量化边界、
 *       半球翻转的边界行为、退化输入的回落都必须实测。
 * </ul>
 * 因此本探针在<b>整个姿态球</b>上均匀采样，并额外打点所有已知病态姿态。
 *
 * <h2>通过判据</h2>
 * 最大角误差 &lt; 0.25°（对应 19 格翼展的翼尖位移 &lt; 2 cm，即 1 像素以内），
 * 且病态姿态（单位、180°、垂直、连续 360° 横滚）全部无尖峰、无 NaN。
 *
 * <h2>运行</h2>
 * <pre>
 *   javac -cp &lt;joml.jar&gt; -d /tmp/probe \\
 *       src/main/java/chinese/steel/com/entity/flight/AircraftAttitudeCodec.java \\
 *       tools/F14AttitudeCodecProbe.java
 *   java  -cp &lt;joml.jar&gt;:/tmp/probe F14AttitudeCodecProbe
 * </pre>
 */
public final class F14AttitudeCodecProbe {

    /** 采样数：200 万点，姿态球上的最大误差已稳定（再多只降方差，不改上界）。 */
    private static final int SAMPLES = 2_000_000;

    /** 通过判据：最大角误差（度）。20 bit/分量应远低于此值。 */
    private static final double MAX_ERR_DEG = 0.01D;

    private final Quaternionf q = new Quaternionf();
    private final Quaternionf out = new Quaternionf();

    public static void main(String[] args) {
        F14AttitudeCodecProbe probe = new F14AttitudeCodecProbe();
        boolean ok = true;
        ok &= probe.sweepRandom();
        ok &= probe.pathological();
        ok &= probe.degenerate();
        System.out.println();
        System.out.println(ok ? "RESULT: PASS" : "RESULT: FAIL");
        if (!ok) {
            System.exit(1);
        }
    }

    // ---------------------------------------------------------------- 全姿态球

    private boolean sweepRandom() {
        Random rnd = new Random(0x5EEDL);
        double max = 0.0D;
        double sum = 0.0D;
        double p999 = 0.0D;
        int nanCount = 0;
        // 直方图：0.0005° 一档，用来看误差分布，不只看上界
        final double bin = 0.0005D;
        int[] hist = new int[64];

        for (int i = 0; i < SAMPLES; i++) {
            // Shoemake 均匀四元数
            double u1 = rnd.nextDouble();
            double u2 = rnd.nextDouble() * Math.PI * 2.0D;
            double u3 = rnd.nextDouble() * Math.PI * 2.0D;
            double s1 = Math.sqrt(1.0D - u1);
            double s2 = Math.sqrt(u1);
            this.q.set(
                    (float) (s1 * Math.sin(u2)),
                    (float) (s1 * Math.cos(u2)),
                    (float) (s2 * Math.sin(u3)),
                    (float) (s2 * Math.cos(u3)));

            double err = roundTrip(this.q);
            if (Double.isNaN(err)) {
                nanCount++;
                continue;
            }
            max = Math.max(max, err);
            sum += err;
            hist[Math.min(hist.length - 1, (int) (err / bin))]++;
        }

        // p99.9
        long target = (long) (SAMPLES * 0.999D);
        long acc = 0;
        for (int i = 0; i < hist.length; i++) {
            acc += hist[i];
            if (acc >= target) {
                p999 = i * bin;
                break;
            }
        }

        System.out.println("== 全姿态球均匀采样 ==");
        System.out.printf("  样本        : %,d%n", SAMPLES);
        System.out.printf("  最大角误差  : %.6f°%n", max);
        System.out.printf("  平均角误差  : %.6f°%n", sum / SAMPLES);
        System.out.printf("  p99.9       : %.5f°（直方图上界，档宽 %.4f°）%n", p999, bin);
        System.out.printf("  NaN 次数    : %d%n", nanCount);

        boolean ok = max < MAX_ERR_DEG && nanCount == 0;
        System.out.printf("  判据 <%.4f°: %s%n", MAX_ERR_DEG, ok ? "OK" : "FAIL");
        return ok;
    }

    // ---------------------------------------------------------------- 病态姿态

    private boolean pathological() {
        System.out.println();
        System.out.println("== 病态姿态定点检查 ==");
        boolean ok = true;

        // 单位
        ok &= check("identity", new Quaternionf().identity());
        // 180° 旋转（w = 0，正是「固定丢弃 w」方案的死点）
        ok &= check("180° about X", new Quaternionf().rotationX((float) Math.PI));
        ok &= check("180° about Y", new Quaternionf().rotationY((float) Math.PI));
        ok &= check("180° about Z", new Quaternionf().rotationZ((float) Math.PI));
        ok &= check("180° about (1,1,1)", new Quaternionf()
                .fromAxisAngleRad(0.5773503F, 0.5773503F, 0.5773503F, (float) Math.PI));
        // 垂直爬升 / 俯冲（欧拉角方案的死点）
        ok &= check("pitch +90°", new Quaternionf().rotationX((float) (-Math.PI / 2.0D)));
        ok &= check("pitch -90°", new Quaternionf().rotationX((float) (Math.PI / 2.0D)));
        // 初始姿态（F-14 出生：机头朝世界 -Z）
        ok &= check("spawn 180°Y", new Quaternionf().rotateY((float) Math.PI));
        // 连续 360° 横滚：扫过整个球面大圆，检查有无跳变
        return ok & sweepRollCircle();
    }

    /** 连续横滚 360°：每 0.05° 一点，检查误差曲线无尖峰。 */
    private boolean sweepRollCircle() {
        double max = 0.0D;
        int worstDeg = -1;
        for (int i = 0; i <= 7200; i++) {
            double deg = i * 0.05D;
            this.q.identity().rotateZ((float) Math.toRadians(deg));
            double err = roundTrip(this.q);
            if (err > max) {
                max = err;
                worstDeg = i;
            }
        }
        boolean ok = max < MAX_ERR_DEG;
        System.out.printf("  roll 0..360°: max %.4f° @ %.2f°  %s%n",
                max, worstDeg * 0.05D, ok ? "OK" : "FAIL");
        return ok;
    }

    private boolean check(String name, Quaternionf src) {
        double err = roundTrip(src);
        boolean ok = !Double.isNaN(err) && err < MAX_ERR_DEG;
        System.out.printf("  %-20s: %.4f°  %s%n", name, err, ok ? "OK" : "FAIL");
        return ok;
    }

    // ---------------------------------------------------------------- 退化输入

    private boolean degenerate() {
        System.out.println();
        System.out.println("== 退化输入 ==");
        boolean ok = true;
        ok &= checkNonFinite("NaN 四元数", Float.NaN, 0.0F, 0.0F, 1.0F);
        ok &= checkNonFinite("全零四元数", 0.0F, 0.0F, 0.0F, 0.0F);
        ok &= checkNonFinite("Inf 四元数", Float.POSITIVE_INFINITY, 0.0F, 0.0F, 1.0F);
        ok &= checkNonFinite("未归一化 (2,0,0,2)", 2.0F, 0.0F, 0.0F, 2.0F);
        // 任意 long 都必须能安全解码（旧存档/版本漂移）
        boolean safe = true;
        Random rnd = new Random(7L);
        for (int i = 0; i < 200_000; i++) {
            long packed = rnd.nextLong();
            AircraftAttitudeCodec.decode(packed, this.out);
            float len2 = this.out.x * this.out.x + this.out.y * this.out.y
                    + this.out.z * this.out.z + this.out.w * this.out.w;
            if (Float.isNaN(len2) || Math.abs(len2 - 1.0F) > 1.0E-3F) {
                safe = false;
                System.out.printf("  ! 随机 long %d 解码出单位长度 %.4f%n", packed, len2);
                break;
            }
        }
        System.out.printf("  任意 long 解码: %s%n", safe ? "OK（恒为单位四元数）" : "FAIL");
        return ok && safe;
    }

    private boolean checkNonFinite(String name, float x, float y, float z, float w) {
        long packed = AircraftAttitudeCodec.encode(x, y, z, w);
        AircraftAttitudeCodec.decode(packed, this.out);
        float len2 = this.out.x * this.out.x + this.out.y * this.out.y
                + this.out.z * this.out.z + this.out.w * this.out.w;
        boolean ok = !Float.isNaN(len2) && Math.abs(len2 - 1.0F) < 1.0E-3F;
        System.out.printf("  %-20s: 回落后 |q|² = %.6f  %s%n", name, len2, ok ? "OK" : "FAIL");
        return ok;
    }

    // ---------------------------------------------------------------- 核心

    /**
     * 编码 → 解码 → 返回角误差（度）。
     *
     * <h2>⛔ 不要用 {@code 2·acos(|dot|)} 度量</h2>
     * 那是教科书公式，但在 {@code |dot|→1} 处是<b>病态</b>的：{@code acos(1−ε) ≈ √(2ε)}，
     * 会把误差放大成平方根量级。float 分量本身只有 2⁻²⁴ ≈ 6e-8 的表示误差，
     * 经 acos 放大后变成 <b>0.056°</b> —— 本探针第一版因此在 20 bit 编码上报出
     * 「0.047° 最大误差」，把被测实现判成 FAIL，而实际分量误差只有 4.5e-7。
     *
     * <p>改用误差四元数 {@code qe = q ⊗ conj(q')}：小角度下
     * {@code θ = 2·atan2(‖v‖, |w|)}，其中 {@code ‖v‖} 直接由分量算出，
     * 不经过任何「接近 1 的减法」，条件数良好。
     */
    private double roundTrip(Quaternionf src) {
        long packed = AircraftAttitudeCodec.encode(src);
        AircraftAttitudeCodec.decode(packed, this.out);

        double x1 = src.x;
        double y1 = src.y;
        double z1 = src.z;
        double w1 = src.w;
        double x2 = this.out.x;
        double y2 = this.out.y;
        double z2 = this.out.z;
        double w2 = this.out.w;

        // qe = q1 ⊗ conj(q2)
        double ex = -w1 * x2 + x1 * w2 - y1 * z2 + z1 * y2;
        double ey = -w1 * y2 + y1 * w2 - z1 * x2 + x1 * z2;
        double ez = -w1 * z2 + z1 * w2 - x1 * y2 + y1 * x2;
        double ew = w1 * w2 + x1 * x2 + y1 * y2 + z1 * z2;

        double vNorm = Math.sqrt(ex * ex + ey * ey + ez * ez);
        double angle = 2.0D * Math.atan2(vNorm, Math.abs(ew));
        return Math.toDegrees(angle);
    }
}
