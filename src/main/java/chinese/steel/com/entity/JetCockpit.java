package chinese.steel.com.entity;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/**
 * <b>驾驶视角端口</b>：相机子系统对「一架可驾驶的喷气机」的最小依赖面。
 *
 * <h2>为什么要抽这一层</h2>
 * 相机链（{@code CameraMixin} / {@code JetCameraFollower} / {@code JetCameraController}
 * / {@code JetCockpitView}）原本把 {@link J20Entity} 写死在签名与 {@code instanceof}
 * 判断里，F-14 接入时只剩两条路：复制整套视角代码（两份数学必然漂移），或者让
 * F-14 继承 J-20（连带 PL-10/PL-15、主动隐身、机动脚本一起拖进来）。
 * 抽成端口后，新增机型只需实现 6 个成员，视角数学仍<b>只有一份</b> —— 与
 * {@link FlightBody} 对 {@code FlightModel} 的意义完全相同。
 *
 * <h2>⚠️ 方法名不得与 {@code Entity} 同名</h2>
 * 这是 2026-11-07 服务器 {@code AbstractMethodError} 的同一条纪律（详见
 * {@link FlightBody} 类注释）：Loom 会把 {@code Entity} 的方法重映射成 intermediary
 * 名，而自定义接口不映射。因此位置 / 速度 / 实体 id 一律<b>不进本接口</b> ——
 * 调用方直接用传入的 {@code Entity} 参数读，接口只声明机型自有的姿态与机位。
 *
 * <h2>{@link ThirdPersonCamera} 为什么放在接口里</h2>
 * 机位档案（基准距离 / 高度 / 距离系数 / 最小距离）是<b>机型数据</b>：F-14 的机身
 * 13.79 格、J-20 的 13.67 格，两者的第三人称距离与抬高量不同。record 定义在接口
 * 内部，两个实现类共用一个类型，避免「J20Entity.ThirdPersonCamera 与
 * F14Entity.ThirdPersonCamera 互不相识」的签名分裂。
 */
public interface JetCockpit {

    /**
     * 第三人称机位档案（ywzj 对齐几何，2026-11-29 起语义见 {@code JetCameraController}）。
     *
     * @param backBase      沿视线后撤的基准距离（方块，不含设置滑块部分）
     * @param upBase        锚点在机体中心上方的基准高度（方块）
     * @param distanceScale 设置滑块的每格距离在后撤方向上的系数
     * @param minDistance   防穿墙允许的最小距离（方块）
     */
    record ThirdPersonCamera(float backBase, float upBase,
                             float distanceScale, float minDistance) {
    }

    /** 第一人称座舱眼位（世界坐标，已含姿态旋转与帧间插值）。 */
    Vec3 cockpitEyePos(float partialTicks);

    /** 本机型的第三人称机位档案。 */
    ThirdPersonCamera thirdPersonCamera();

    /**
     * 渲染插值姿态（机体参考系 → 世界）。
     *
     * <p>契约：{@code t=0} 返回上一 tick 姿态、{@code t=1} 精确返回当前姿态；
     * 20Hz 采样段之间恒速无纹波、边界斜率突变量减半（实现可为三样本因果
     * Hermite，见 {@code OrientationInterp}；关闭开关时退回 nlerp，契约不变）。
     * 相机、机体模型、特效、HUD 必须共用本方法 —— 消费侧各自插值必然漂移。
     */
    Quaternionf orientationAt(float partialTicks, Quaternionf dest);

    /**
     * 当前滚转输入（-1..1）：相机据此判断「驾驶员正在主动滚转」，把机位滚转
     * 跟随系数从配置值升到 1.0（机动必须能从第三人称里看出来）。
     */
    float rollInput();

    /** 当前纵向过载（|升力|/重力）：镜头下沉与暗角用。 */
    float loadFactor();

    /**
     * 本机飞行模型（只读）：座舱动态层读取迎角/侧滑/推力/阻力/升力/失速等
     * 实时气动快照。两个机型均已实现同名 public 方法，不新增行为。
     */
    FlightModel flightModel();

    /** 加力燃烧室是否点燃：FOV 压缩与尾焰用。 */
    boolean camAfterburner();

    // ---------------------------------------------------------------- 端口查找
    //
    // ⛔ 客户端所有「这架飞机该怎么看」的判定都必须走这两个静态方法，
    //    不要在 mixin 里写 `instanceof LivingEntity` / `instanceof J20Entity`。
    //
    //    2026-11-08 第八轮实机事故：F-14 是**纯 Entity**（不是 LivingEntity），
    //    `CameraMixin` / `GameRendererMixin` / `MouseHandlerMixin` / `IcbmClient`
    //    里四处 `instanceof LivingEntity` 判断把它静默排除了 ⇒
    //      · 视角不跟随机头（转向时机体从画面中心滑出去，松手/动鼠标时又「跳」回来）；
    //      · 第三人称「鼠标静止后回中」失效；
    //      · 第一人称座舱横滚 / 取消走路摇晃 / 速度 FOV 全部不生效；
    //      · 最致命的是 `IcbmClient` 的复位条件每 tick 成立 ⇒
    //        `JetCameraFollower.reset()` + `JetCameraController.reset()` **每 tick 跑一次**，
    //        机位平滑器永远处于「刚初始化」状态。
    //    J-20 因为继承 LivingEntity 而全部正常 —— 用户反馈「参考 J-20 的做法」指的就是这条。

    /** 取出「可驾驶喷气机」的视角端口；不是喷气机或已被移除时返回 {@code null}。 */
    static JetCockpit of(Entity root) {
        if (root instanceof J20Entity jet && !jet.isRemoved()) {
            return jet;
        }
        if (root instanceof F14Entity tomcat && !tomcat.isRemoved()) {
            return tomcat;
        }
        if (root instanceof F22Entity raptor && !raptor.isRemoved()) {
            return raptor;
        }
        return null;
    }

    /**
     * 根载具是否正是 {@code cameraEntity} 在驾驶的喷气机；是则返回端口，否则 {@code null}。
     *
     * <p>用 {@link Entity#getControllingPassenger()}（{@code Entity} 上的原版方法）而不是
     * {@code (LivingEntity) root}.getControllingPassenger() —— 后者把 F-14 排除在外，
     * 正是上一轮的根因。
     */
    static JetCockpit pilotedBy(Entity root, Entity cameraEntity) {
        if (root == null || cameraEntity == null || of(root) == null) {
            return null;
        }
        return root.getControllingPassenger() == cameraEntity ? of(root) : null;
    }
}
