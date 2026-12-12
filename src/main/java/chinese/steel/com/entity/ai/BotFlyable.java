package chinese.steel.com.entity.ai;

import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.FlightSpec;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;

/**
 * <b>可被 AI 驾驶的载具</b> —— 五型飞机实现这个接口，给 {@link BotPilot} 一个统一的写入面。
 *
 * <h2>为什么需要两套写入方法</h2>
 * 本模组有两套互不复用的输入方言（不是历史包袱，是两种气动骨架）：
 * <ul>
 *   <li><b>喷气机</b>（F-22 / J-20 / F-14）：吃 {@link FlightInput}，
 *       空中靠三轴杆量驱动体轴角速度（AI 走 {@code MANEUVER_BOT_PILOT} 直控通道），
 *       地面靠 {@code pitch/turn} 键轴抬轮与前轮转向；</li>
 *   <li><b>AH-64 / B-2</b>：吃三轴杆量 {@code throttle(W/S) / steer(A/D) /
 *       collective(Space/Ctrl)}，由各自的 {@code flightStep} 解释成姿态目标。</li>
 * </ul>
 * 把两套强行统一成一套，等于给其中一族加一层假映射，手感会变成无人机。
 * 这里保持两套，AI 在上层只输出「我想去哪」，由适配器翻译。
 *
 * <h2>为什么写的是输入而不是速度</h2>
 * 任何直接写位置/速度的方案都会绕开 {@code FlightModel} 的迎角限制、协调转弯、
 * 推力/阻力平衡 —— 那是「无人机」，不是「人机」。
 */
public interface BotFlyable {

    /** AI 当前是否在驾驶（服务端权威判据；与「有没有玩家乘客」并列）。 */
    boolean botAiPiloted();

    /** 设置 AI 驾驶标志。关闭后载具回到「无人物理」分支。 */
    void botSetAiPiloted(boolean on);

    /**
     * 喷气机专用：写入本 tick 的输入快照。
     *
     * <p>同一个字段在两种状态下的语义不同（与玩家的键盘/鼠标分工一致）：
     * 地面是<b>按键</b>（{@code ±1/0}：S 抬轮、A/D 前轮转向，走键盘累加通道）；
     * 空中是<b>模拟杆量</b>（体轴角速度指令，载具在 {@code tickServer} 里置
     * {@link FlightModel#MANEUVER_BOT_PILOT} 后生效）。
     *
     * @param pitch   俯仰：地面 +1 = 抬轮；空中 +1 = 抬头角速度
     * @param turn    滚转/前轮：地面 +1 = 右转；空中 +1 = 右滚角速度
     * @param actions 动作位掩码（见 {@link FlightInput}）
     */
    default void botWriteJetInput(float pitch, float turn, int actions) {
    }

    /**
     * 本机飞控（喷气机）。AI 只读它的角速度/油门/阻力读数，不写。
     *
     * @return 喷气机的 {@link FlightModel}；AH-64 / B-2 返回 null（它们不走 FlightModel）
     */
    @Nullable
    default FlightModel botFlightModel() {
        return null;
    }

    /**
     * 飞控参数表（只有走 {@code FlightModel} 的三型喷气机有）。
     *
     * <p>AI <b>不能</b>用猜的速度：抬轮速度、最小平飞速度、配平速度都由 {@code FlightSpec}
     * 唯一决定。
     *
     * @return 喷气机的 {@link FlightSpec}；AH-64 / B-2 返回 null
     */
    @Nullable
    default FlightSpec botSpec() {
        return null;
    }

    /**
     * AH-64 / B-2 专用：写入三轴杆量。
     *
     * @param throttle   W/S 轴（+1 = 前推 = 压机头，-1 = 后拉 = 抬头）
     * @param steer      A/D 轴（<b>+1 = A = 左转</b>，与 {@code IcbmClient.axis(LEFT, RIGHT)} 一致）
     * @param collective Space/Ctrl 轴（+1 = 增功率/爬升，-1 = 降功率/下降）
     */
    default void botWriteAxes(float throttle, float steer, float collective) {
    }

    // ---------------------------------------------------------------- PVP 战斗端口（BotCombat 服务端调用）

    /**
     * 发射一枚空空导弹：目标显式注入（绕过玩家座舱锁定），发射方向 = 机头。
     *
     * <p>冷却 / 弹舱扣弹 / 挂点 / 弹种性能 / 诱弹敏感度全部复用玩家同一条发射链，
     * 保证「人机打出的弹」与「玩家打出的弹」同源同伤害。
     *
     * @param target    BotCombat 选好并校验过发射窗口的目标（载具实体）
     * @param dogfight true = 近距格斗弹通道；false = 中距弹通道（B-2 无此通道，返回 false）
     * @return 是否真的发射了（冷却中 / 弹尽 / 舱门未到位返回 false，稍后重试）
     */
    default boolean botFireAam(Entity target, boolean dogfight) {
        return false;
    }

    /**
     * 机炮开火（按住语义：BotCombat 在射击窗口内每 tick 调用，内部自带
     * 节拍 / 弹药 / 能量闸门，与玩家扳机同一套）。
     */
    default boolean botFireGun() {
        return false;
    }

    /**
     * 投放炸弹（B-2 专用）：确保弹舱打开后进入连投队列。
     *
     * @param count 连投枚数
     * @param nuke  true = 投核航弹（受集群规则与库存约束，由 BotCombat 决定）
     * @return false = 舱门动画中 / 冷却中 / 弹尽，稍后重试
     */
    default boolean botDropBombs(int count, boolean nuke) {
        return false;
    }

    /** 触发一轮热诱弹投放（B-2 无热诱弹，保持默认空实现）。 */
    default void botReleaseFlare() {
    }

    /**
     * 补满战斗载荷（导弹 / 炮弹 / 航弹）。
     *
     * <p>人机「自动补弹」语义：<b>不设地面条件</b>（玩家侧的补给闸门
     * {@code onSolidGround} 不适用 —— 那会让空战 bot 永远打不响）。
     * 热诱弹不需要：三型喷气机与 AH-64 自带「弹尽 5 秒后自动补满」。
     */
    default void botRearm() {
    }

    /** 当前是否还有可用于 PVP 的弹药（导弹 / 炮弹 / 航弹任一）。 */
    default boolean botHasAmmo() {
        return false;
    }
}
