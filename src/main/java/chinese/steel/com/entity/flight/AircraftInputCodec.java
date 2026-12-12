package chinese.steel.com.entity.flight;

/**
 * 航空器三轴操纵输入的<b>单槽打包</b>（3 × 8 bit = 24 bit，装进一个 {@code INT}）。
 *
 * <h2>为什么打包</h2>
 * 旧实现用三个 {@code BYTE} 数据槽（{@code DATA_IN_PITCH/TURN/YAW}）。按线格式
 * 每槽「索引(1) + 序列化器 id(1) + 载荷(1)」= 3 字节，三槽 = <b>9 字节/tick</b>，
 * 且飞行中三轴每 tick 都在变 ⇒ 每 tick 全脏。
 *
 * <p>打包成一个 {@code INT} 槽：载荷 4 字节 + 头 2 字节 = <b>6 字节</b>，
 * 并且少发两次槽头 ⇒ 实际省 <b>11 字节/tick</b>（9 − 6 加上 2 个槽头）。
 *
 * <h2>为什么精度只留 1/100</h2>
 * 与旧的 C2S 报文 {@code J20FlightInputPayload} 完全一致（也是 /100 的 byte）。
 * 输入本身在客户端已被 0.45 的一阶低通平滑过，1/100 的量化台阶（0.01）远小于
 * 每 tick 的输入变化量。⛔ 不要为了「更精确」改成 16 bit：这会让 INT 装不下，
 * 退回 LONG 槽（载荷 8 字节）反而比原来的三字节更大。
 *
 * <h2>与 {@link AircraftAttitudeCodec} 的分工</h2>
 * 姿态是<b>表现</b>（远端观察者插值渲染），输入是<b>确定性重演的燃料</b>
 * （客户端按同一串输入跑同一份 {@code step()}）。两者都必须双端逐位一致，
 * 因此都走定点量化 —— 浮点原值在两侧经过不同的运算顺序会漂移。
 */
public final class AircraftInputCodec {

    private static final int MASK8 = 0xFF;
    private static final int SHIFT_TURN = 8;
    private static final int SHIFT_YAW = 16;

    private AircraftInputCodec() {
    }

    /**
     * 打包三轴输入。
     *
     * @param pitch 俯仰（正 = 抬头），夹紧到 {@code [-1, 1]}
     * @param turn  坡度/滚转（正 = 右压杆），夹紧到 {@code [-1, 1]}
     * @param yaw   方向舵（正 = 右偏航），夹紧到 {@code [-1, 1]}
     */
    public static int encode(float pitch, float turn, float yaw) {
        return (quantize(pitch) & MASK8)
                | ((quantize(turn) & MASK8) << SHIFT_TURN)
                | ((quantize(yaw) & MASK8) << SHIFT_YAW);
    }

    public static float pitch(int packed) {
        return (byte) (packed & MASK8) / 100.0F;
    }

    public static float turn(int packed) {
        return (byte) ((packed >>> SHIFT_TURN) & MASK8) / 100.0F;
    }

    public static float yaw(int packed) {
        return (byte) ((packed >>> SHIFT_YAW) & MASK8) / 100.0F;
    }

    private static byte quantize(float v) {
        float c = v < -1.0F ? -1.0F : (v > 1.0F ? 1.0F : v);
        return (byte) Math.round(c * 100.0F);
    }
}
