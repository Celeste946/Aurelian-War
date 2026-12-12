package chinese.steel.com.client;

/**
 * 载具控制包的发送闸：<b>只在输入真正变化、存在动作位、或心跳到期时发包</b>。
 *
 * <h2>为什么不能一律按“无变化就不发”</h2>
 * 服务端的动作位语义分两类：
 * <ul>
 *   <li><b>持有型</b>（油门、机炮、后掠翼、刹车）：服务端每 tick 读当前值，
 *       停发不会复位，所以可以只在按下/松开时发；</li>
 *   <li><b>消费后清零型</b>：{@code F14Entity}/{@code J20Entity} 每 tick 清掉
 *       油门位与武器位，{@code rioActions} 也每 tick 归零；{@code TelLauncherEntity}
 *       的 {@code pendingAction} 同理。这类位<b>必须每 tick 重发</b>，否则
 *       “按住加油门”只生效 1 tick，机炮也只响 1 发。</li>
 * </ul>
 * 因此本闸的规则是：<b>只要 actions 非 0 就每 tick 发</b>；actions 为 0 时才走
 * 变化检测 + 10 tick 心跳。这与提案里“松杆、停车、挂机时不再空转”的目标一致，
 * 又不改变任何按键语义。
 *
 * <h2>心跳</h2>
 * 服务端在 20 tick 没收到输入时会 reset（油门位/输入轴回中）。心跳取 10 tick，
 * 留一半余量；网络抖动导致两包连丢时仍不会误触发 reset。
 *
 * <p>量化值与 Payload 的写入精度一致（轴 1/100、瞄准 1/10），避免浮点尾数
 * 让“看起来没动”的输入仍然每 tick 触发发包。
 */
final class NetInputGate {

    /** 无输入时的最长发送间隔（tick）。 */
    static final int HEARTBEAT_TICKS = 10;

    private boolean initialized;
    private int idleTicks;
    private int lastActions;
    private int q0;
    private int q1;
    private int q2;
    private int q3;
    private int q4;

    /** 换乘/下机时调用：下一帧强制发送完整状态。 */
    void reset() {
        this.initialized = false;
        this.idleTicks = 0;
    }

    /**
     * @param actions 动作掩码/动作字节；非 0 表示本 tick 必须发送
     * @param v0..v4  量化后的轴/瞄准值（不用的传 0）
     * @return 本 tick 是否发送
     */
    boolean shouldSend(int actions, int v0, int v1, int v2, int v3, int v4) {
        if (!this.initialized) {
            this.initialized = true;
            this.remember(actions, v0, v1, v2, v3, v4);
            return true;
        }
        boolean changed = actions != this.lastActions
                || v0 != this.q0 || v1 != this.q1 || v2 != this.q2
                || v3 != this.q3 || v4 != this.q4;
        // actions 非 0 一律重发：服务端对油门/武器位是“消费后清零”的。
        if (actions == 0 && !changed && ++this.idleTicks < HEARTBEAT_TICKS) {
            return false;
        }
        this.remember(actions, v0, v1, v2, v3, v4);
        return true;
    }

    private void remember(int actions, int v0, int v1, int v2, int v3, int v4) {
        this.lastActions = actions;
        this.q0 = v0;
        this.q1 = v1;
        this.q2 = v2;
        this.q3 = v3;
        this.q4 = v4;
        this.idleTicks = 0;
    }
}
