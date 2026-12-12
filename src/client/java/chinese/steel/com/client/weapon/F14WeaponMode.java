package chinese.steel.com.client.weapon;

/**
 * <b>F-14 当前武器模式</b>（纯客户端状态）—— 区分「机炮」与「导弹」两套开火语义。
 *
 * <h2>为什么是客户端状态而不是同步字段</h2>
 * 模式只决定<b>本地按键映射</b>（机炮模式：左键 = 机炮、右键 = 缩放；
 * 导弹模式：左/右/中键 = AIM-9/AIM-54/AIM-7）。真正打出去的永远是服务端
 * 已经认识的 {@code FlightInput.ACT_FIRE_*} 通道，模式本身对服务端无意义，
 * 因此不上 {@code EntityDataAccessor}、不发包：
 * <ul>
 *   <li>多人游戏里其他玩家看到的只有「他在开火」，与模式无关；</li>
 *   <li>重连/下机默认回到机炮模式（{@link #reset()}），不会残留上一局的选择。</li>
 * </ul>
 *
 * <h2>切换来源</h2>
 * 鼠标滚轮（{@code MouseHandlerMixin.onScroll}，F-14 专属）。F-14 原来的
 * 「滚轮换座」已让位给武器切换，换座改绑 {@code VehicleKey.SEAT_SWITCH}（Tab）。
 *
 * <p>过渡动画不在这里：这里只存「目标模式」与「切换时刻」，
 * 视觉插值由 {@code F14WeaponPanel} 按帧推进（面板是唯一的视觉消费方）。
 */
public final class F14WeaponMode {

    /** 两套开火语义。 */
    public enum Mode {
        /** 机炮：左键连射、右键缩放。 */
        GUN,
        /** 导弹：左 = AIM-9、右 = AIM-54、中 = AIM-7。 */
        MISSILE
    }

    private static Mode mode = Mode.GUN;
    /** 最近一次切换的时刻（纳秒），面板用它对过渡动画做边沿判定。 */
    private static long lastSwitchNanos;

    private F14WeaponMode() {
    }

    public static Mode mode() {
        return mode;
    }

    public static boolean isGun() {
        return mode == Mode.GUN;
    }

    public static boolean isMissile() {
        return mode == Mode.MISSILE;
    }

    public static long lastSwitchNanos() {
        return lastSwitchNanos;
    }

    /**
     * 滚轮切换：{@code dir < 0} = 上滚（机炮方向），{@code dir > 0} = 下滚（导弹方向）。
     *
     * <p>只有两档，等价于「来回切」；方向参数保留是为了将来加第三档
     * （例如机炮 → 导弹 → 炸弹）时语义自然扩展。
     *
     * @return 是否真的发生了切换（调用方据此决定是否吞掉滚轮）
     */
    public static boolean cycle(int dir) {
        Mode next = dir < 0 ? Mode.GUN : Mode.MISSILE;
        if (next == mode) {
            return false;
        }
        mode = next;
        lastSwitchNanos = System.nanoTime();
        return true;
    }

    public static void set(Mode next) {
        if (next != null && next != mode) {
            mode = next;
            lastSwitchNanos = System.nanoTime();
        }
    }

    /**
     * 回到默认（机炮）。
     *
     * <p>下机 / 切到别的载具时调用：模式是「这一架飞机、这一次驾驶」的状态，
     * 不该跨载具继承（否则上 AH-64 时残留 MISSILE 会让人困惑）。
     */
    public static void reset() {
        mode = Mode.GUN;
        lastSwitchNanos = 0L;
    }
}
