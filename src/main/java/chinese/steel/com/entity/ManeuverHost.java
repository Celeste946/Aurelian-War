package chinese.steel.com.entity;

import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/**
 * <b>机动脚本宿主端口</b>：{@link ManeuverController} 对载体的最小依赖面。
 *
 * <h2>为什么要抽这一层</h2>
 * 机动脚本是纯策略（「这一 tick 给多少杆、什么时候换阶段」），却因为签名写成
 * {@code J20Entity} 而无法脱离 Minecraft 运行时实例化——于是它的阶段机、
 * 终止条件、参数换算只能靠开游戏手测。抽端口后，
 * {@code tools/J20ManeuverHarness} 可以用桩体把 9 个动作各跑一遍，
 * 输出「耗用 tick / 终态姿态 / 高度漂移 / 坡度跟踪误差」等可对比指标。
 *
 * <p>与 {@link FlightBody} 分开而不是合并：一个管「物理怎么积分」，一个管
 * 「脚本读到什么」。合并会把 {@code setDeltaMovement} / {@code move} 这类
 * 写口暴露给脚本层，脚本就能绕开飞控直接改速度——那正是机动系统设计上
 * 要避免的（脚本只给杆量）。
 *
 * <h2>⚠️ 方法名绝不能与 {@code Entity} 同名</h2>
 * 与 {@link FlightBody} 同一个 remap 陷阱：{@code onGround/getY/getYRot/
 * getDeltaMovement} 若直接作为接口方法名，源码编译通过、remap 后
 * {@code J20Entity} 继承的是 intermediary 名，运行期 {@code AbstractMethodError}。
 * 这里统一加 {@code host} 前缀，由 {@link J20Entity} 显式转发。
 */
public interface ManeuverHost {

    /** 是否贴地（地面上不允许启动机动）。 */
    boolean hostOnGround();

    /** 上一 tick 的空速（方块/tick）。 */
    float airspeed();

    /** 海拔（方块）。 */
    double hostY();

    /** 当前航向（度，原版约定：0 = +Z，180 = −Z）。 */
    float hostYaw();

    /** 当前速度矢量（高度保持的外环读垂直速度）。 */
    Vec3 hostVelocity();

    /** 姿态四元数（俯仰/坡度/累积量全部由它反解）。 */
    Quaternionf orientation();

    /** 本机飞控（读角速度上限、失速速度、坡度上限）。 */
    FlightModel flightModel();

    /** 向驾驶员回报一条状态（服务端写入 action bar）。 */
    void status(String message);
}
