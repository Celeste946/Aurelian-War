package chinese.steel.com.entity;

import net.minecraft.world.entity.player.Player;

/**
 * <b>可驻机载具</b>：下机瞬间把「玩家看到的末态」交接给服务端的统一契约。
 *
 * <h2>为什么需要这个接口</h2>
 * 航空器与 TEL 都是<b>客户端权威位置</b>：本地驾驶员逐 tick 预测，位置经原版
 * {@code ServerboundMoveVehiclePacket} 回传。服务端副本天然落后 1~2 tick
 * （TEL 满速 0.35 格/tick，空中巡航 1~3 格）。玩家按下离机键后：
 * <ol>
 *   <li>服务端副本还停在它的滞后位置；</li>
 *   <li>在途的位置包继续把载具往「玩家身后」拽；</li>
 *   <li>随后服务端从这份滞后状态开始无人物理。</li>
 * </ol>
 * 结果就是「下车后车在客户端和服务端各站一个地方」——本轮修复的正是这个。
 *
 * <p>修复方式是「驻机交接」：离机前后客户端把末态（位置/朝向/姿态/速度）经
 * {@code VehicleParkPayload} 回传，服务端先采纳、回执、再开始无人物理。
 *
 * <h2>为什么抽接口而不是各写一套</h2>
 * 同一套协议原本只对 {@code AbstractAircraftEntity} 生效——TEL 的数据包在服务端
 * 被 {@code instanceof} 直接丢弃，而且<b>连回执都不发</b>，客户端于是永久等一个不会
 * 到来的 ack，机体就冻在客户端那一侧。把契约抽成接口后，协议、回执、客户端驻机保护
 * 全部按接口走，新增载具只要实现这五个方法即可，不会再出现「某类载具漏掉」。
 */
public interface ParkableVehicle {

    /** 服务端：该玩家是否有权为这台载具提交末态（仍是驾驶员，或刚下机且在接收窗口内）。 */
    boolean canAdoptParkFrom(Player player);

    /**
     * 服务端：采纳客户端末态。
     *
     * @param finalState true = 本轮离机的最终帧（采纳后立即解冻无人物理）
     */
    void adoptParkState(double x, double y, double z,
                        float yaw, float pitch, float roll,
                        double vx, double vy, double vz,
                        boolean finalState);

    /** 服务端：放弃「等待最终末态」的冻结，立即开始无人物理。 */
    void endParkHold();

    /** 客户端：登记一条待回执的驻机报文序号（旧序号 ack 直接丢弃）。 */
    void expectParkAck(int seq);

    /** 客户端：解除驻机保护（换乘/断线/无最终帧可发时调用，不改变位置）。 */
    void clearParkGuard();

    /** 客户端：收到服务端回执——解除保护，并按服务端采纳的位置钉住机体。 */
    void confirmPark(int seq, boolean accepted, double x, double y, double z);
}
