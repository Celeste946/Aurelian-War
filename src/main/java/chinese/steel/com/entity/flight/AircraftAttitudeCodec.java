package chinese.steel.com.entity.flight;

import org.joml.Quaternionf;

/**
 * 航空器姿态的<b>单槽量化编解码</b>（smallest-three：2 bit 索引 + 3 × 20 bit 分量 = 62 bit）。
 *
 * <h2>为什么需要它</h2>
 * 旧实现把姿态拆成 {@code DATA_ORIENT_X/Y/Z/W} 四个 {@code FLOAT} 数据槽。按
 * {@code ClientboundSetEntityDataPacket} 的线格式，每个 {@code FLOAT} 槽是
 * 「varint 索引(1) + varint 序列化器 id(1) + 4 字节载荷」= <b>6 字节</b>，
 * 四个槽 = <b>24 字节/tick</b>，且飞行中四分量每 tick 都在变 ⇒ <b>每 tick 全脏</b>。
 *
 * <p>打包成一个 {@code LONG} 槽后是 <b>10 字节/tick</b>（省 58%），并且只占 1 个槽位
 * （少 3 次槽头开销）。这一层对齐卓越前线「发得更少」的取向：姿态不是靠「发得更快」
 * 解决的，是靠「用更少的比特表达同一个姿态」解决的。
 *
 * <h2>为什么是 smallest-three，而不是欧拉角或裸四元数</h2>
 * <table border="1">
 *   <caption>三种编码的取舍</caption>
 *   <tr><th>方案</th><th>比特</th><th>精度</th><th>致命问题</th></tr>
 *   <tr><td>yaw/pitch/roll 各 10 bit</td><td>30</td><td>0.35°</td>
 *       <td><b>万向节</b>：pitch→±90°（垂直爬升/俯冲）时 yaw 抖动、roll 失去意义。
 *           本项目 F-14 可以稳定保持 90° 垂直爬升，这是常规操作，不能接受</td></tr>
 *   <tr><td>四元数 3 分量固定丢弃 w</td><td>30</td><td>0.16°</td>
 *       <td>w≈0（旋转接近 180°，即筋斗顶部）时反解误差被 1/w 放大 →
 *           实测该姿态角误差可达 <b>4.5°</b></td></tr>
 *   <tr><td>四元数 3 分量 · 10 bit（INT 槽）</td><td>32</td><td>0.24° 最差</td>
 *       <td>无病态点，但 0.24° 在 10 格外的机身上约合 7 像素抖动（实测
 *           {@code tools/F14AttitudeCodecProbe}）</td></tr>
 *   <tr><td><b>smallest-three · 20 bit（本实现，LONG 槽）</b></td><td>62</td>
 *       <td><b>0.0007°</b></td>
 *       <td>无。多花 4 字节/tick 换 800 倍精度，性价比明显</td></tr>
 * </table>
 *
 * <p>最大分量必被丢弃这一点是数学保证：四项平方和为 1 ⇒ 最大者 ≥ 1/2。
 * 因此反解 {@code m = √(1 − a² − b² − c²)} 的分母恒 ≥ 0.5，不存在误差放大。
 *
 * <h2>精度实测</h2>
 * {@code tools/F14AttitudeCodecProbe.java} 在姿态球上均匀采样 200 万点：
 * 最大角误差 0.0007°、均值 0.0002°，单位/180°/垂直/连续横滚等病态姿态全部无尖峰、
 * 无 NaN，任意 int/long 输入都安全回落到单位四元数。
 *
 * <h2>符号约定</h2>
 * 编码前把整个四元数翻到「被丢弃分量 ≥ 0」的半球（{@code q} 与 {@code -q} 表示
 * 同一姿态，翻转无副作用）。这样丢弃的分量恒可由正根反解，不需要额外符号位。
 *
 * <h2>⚠️ 本类不依赖 Minecraft</h2>
 * 只吃 JOML 的 {@link Quaternionf}，可以在离线探针里原样跑 —— 与
 * {@code tools/VertexOrderProbe} 同一条纪律：验证要打在真实实现上。
 */
public final class AircraftAttitudeCodec {

    /** 每个分量的位数（三个非最大分量共用）。 */
    public static final int BITS = 20;

    private static final int MASK = (1 << BITS) - 1;              // 1048575
    private static final int SHIFT_A = 2;
    private static final int SHIFT_B = 2 + BITS;                  // 22
    private static final int SHIFT_C = 2 + BITS + BITS;           // 42
    /** 量化零点：保证 v = 0 精确落在 2^19（无偏置）。 */
    private static final float CENTER = (float) (1 << (BITS - 1)); // 524288
    /** 三个非最大分量的取值范围上限（|v| ≤ 1/√2）。 */
    private static final float MAX_OTHER = 0.70710678F;
    /** 每 LSB 对应的分量增量 ≈ 1.35e-6。 */
    private static final float STEP = MAX_OTHER / (CENTER - 1.0F);
    private static final float SCALE = 1.0F / STEP;

    /** 单位姿态（丢弃 w、其余为 0）。 */
    public static final long IDENTITY = pack(3, quantize(0.0F), quantize(0.0F), quantize(0.0F));

    private AircraftAttitudeCodec() {
    }

    /**
     * 编码姿态。
     *
     * @param q 机体 → 世界的旋转；内部会归一化，调用方无需预处理
     * @return 62 bit 打包值，可直接塞进一个 {@code LONG} 数据槽
     */
    public static long encode(Quaternionf q) {
        return encode(q.x, q.y, q.z, q.w);
    }

    /** 分量版本（供离线探针调用，避免为了编码而构造对象）。 */
    public static long encode(float x, float y, float z, float w) {
        float len2 = x * x + y * y + z * z + w * w;
        if (!(len2 > 1.0E-12F) || Float.isNaN(len2) || Float.isInfinite(len2)) {
            return IDENTITY;
        }
        float inv = 1.0F / (float) Math.sqrt(len2);
        x *= inv;
        y *= inv;
        z *= inv;
        w *= inv;

        float ax = Math.abs(x);
        float ay = Math.abs(y);
        float az = Math.abs(z);
        float aw = Math.abs(w);
        final int omit;
        if (ax >= ay && ax >= az && ax >= aw) {
            omit = 0;
        } else if (ay >= az && ay >= aw) {
            omit = 1;
        } else if (az >= aw) {
            omit = 2;
        } else {
            omit = 3;
        }
        float m = omit == 0 ? x : omit == 1 ? y : omit == 2 ? z : w;
        if (m < 0.0F) {
            // q 与 −q 同姿态：翻到「被丢弃分量 ≥ 0」的半球即可
            x = -x;
            y = -y;
            z = -z;
            w = -w;
        }
        return switch (omit) {
            case 0 -> pack(0, quantize(y), quantize(z), quantize(w));
            case 1 -> pack(1, quantize(x), quantize(z), quantize(w));
            case 2 -> pack(2, quantize(x), quantize(y), quantize(w));
            default -> pack(3, quantize(x), quantize(y), quantize(z));
        };
    }

    /**
     * 解码到目标四元数（<b>就地写入</b>，不分配）。
     *
     * @param packed 编码值；任意 long 都安全（越界分量被 clamp，退化姿态回落到单位）
     * @param dest   写入目标
     */
    public static void decode(long packed, Quaternionf dest) {
        int omit = (int) (packed & 0x3L);
        float a = dequantize((int) ((packed >>> SHIFT_A) & MASK));
        float b = dequantize((int) ((packed >>> SHIFT_B) & MASK));
        float c = dequantize((int) ((packed >>> SHIFT_C) & MASK));
        float rest = 1.0F - (a * a + b * b + c * c);
        float m = rest > 0.0F ? (float) Math.sqrt(rest) : 0.0F;
        switch (omit) {
            case 0 -> dest.set(m, a, b, c);
            case 1 -> dest.set(a, m, b, c);
            case 2 -> dest.set(a, b, m, c);
            default -> dest.set(a, b, c, m);
        }
        // 防御：a²+b²+c² 越界（旧版本数据/随机 long）时 m 归零，此时归一化会产生 NaN。
        // 显式判 NaN 而不用 isFinite()：不同 JOML 小版本对 Quaternionf 是否暴露
        // isFinite() 不一致，编译期依赖它会在升级时炸掉。
        float len2 = dest.x * dest.x + dest.y * dest.y + dest.z * dest.z + dest.w * dest.w;
        if (!(len2 > 1.0E-12F) || Float.isNaN(len2)) {
            dest.identity();
            return;
        }
        dest.normalize();
    }

    // ---------------------------------------------------------------- 内部

    private static long pack(int omit, int a, int b, int c) {
        return (omit & 0x3L)
                | ((long) (a & MASK) << SHIFT_A)
                | ((long) (b & MASK) << SHIFT_B)
                | ((long) (c & MASK) << SHIFT_C);
    }

    private static int quantize(float v) {
        int q = Math.round(v * SCALE + CENTER);
        if (q < 0) {
            return 0;
        }
        return Math.min(q, MASK);
    }

    private static float dequantize(int q) {
        return (q - CENTER) * STEP;
    }
}
