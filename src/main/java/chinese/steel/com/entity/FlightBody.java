package chinese.steel.com.entity;

import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/**
 * <b>飞行积分体端口</b>：{@link FlightModel#step} 对载体的最小依赖面。
 *
 * <h2>为什么要抽这一层</h2>
 * {@code step()} 原本直接吃 {@code J20Entity}，于是<b>整条飞控只能在 Minecraft
 * 运行时里验证</b>：想跑一次「筋斗能不能收住」「盘旋掉多少高」，必须开客户端、
 * 起飞、输入命令、肉眼看——既不可重复，也无法在改动前后做数值对照。
 * 抽调端口后，同一份 {@code step()} 字节码可以由 {@code tools/J20ManeuverHarness}
 * 用桩体驱动，离线跑完全部机动动作并输出可对比的指标。
 *
 * <p>这与本项目既有的 {@code tools/VertexOrderProbe.java}（用真实 BufferBuilder
 * 离线复现顶点顺序崩溃）是同一条纪律：<b>验证要打在真实实现上，不要打在它的
 * 复述上</b>。Python 参考模型只能验证「我们对物理的理解」，验证不了「代码里的
 * 物理」——两者一旦漂移，仿真全绿而游戏照崩。
 *
 * <h2>⚠️ 方法名绝不能与 {@code Entity} 同名</h2>
 * 这是 2026-11-07 服务器 {@code AbstractMethodError} 崩溃的根因：
 * 接口若声明 {@code Vec3 getDeltaMovement()}，源码编译期 {@code J20Entity}
 * 继承的 {@code Entity.getDeltaMovement()} 看起来已经实现了它；但 Loom 把
 * {@code Entity} 的方法重映射成 intermediary 名（{@code method_18798}），
 * 而<b>自定义接口不在 MC 映射表里，方法名保持原样</b>。运行期 JVM 在
 * {@code J20Entity} 的方法表里找不到名为 {@code getDeltaMovement} 的实现，
 * 直接抛 {@code AbstractMethodError}（离线 harness 跑未 remap 的 class 文件，
 * 完全发现不了）。
 *
 * <p>因此本接口所有与 {@code Entity} 同签名的方法一律加 {@code body} 前缀，
 * 由 {@link J20Entity} 显式转发。{@code orientation()} / {@code isGearDown()}
 * 是自定义语义，可以保留原名。
 *
 * <h2>边界</h2>
 * 只暴露 {@code step()} 真正读写的成员（姿态、速度、位置、地面/起落架状态）。
 * ⛔ 不要把 {@code J20Entity} 的武器 / 隐身 / 同步字段拉进来：端口越宽，
 * 桩体越难写，最终又退化成「必须开游戏」。
 */
public interface FlightBody {

    /** 机体参考系 → 世界的姿态四元数（机头 −Z / 上 +Y / 右 +X）。 */
    Quaternionf orientation();

    /** 当前速度矢量（方块/tick）。<b>不要</b>命名为 {@code getDeltaMovement}，见类注释。 */
    Vec3 bodyVelocity();

    /** 写回速度矢量（推进/阻力/升力积分的结果）。 */
    void setBodyVelocity(Vec3 movement);

    /** 位移结算（原版 {@code Entity#move}：含碰撞与落地判定）。 */
    void moveBody(MoverType type, Vec3 movement);

    /** 是否贴地（决定地面操纵分支与离地门）。 */
    boolean bodyOnGround();

    /** 起落架是否放下（附加寄生阻力）。 */
    boolean isGearDown();

    double bodyX();

    double bodyY();

    double bodyZ();
}
