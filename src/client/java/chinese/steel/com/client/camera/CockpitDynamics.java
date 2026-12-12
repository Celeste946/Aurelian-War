package chinese.steel.com.client.camera;

import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.JetCockpit;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * <b>第一人称座舱动态</b>的 Minecraft 侧胶水层。
 *
 * <p>每渲染帧由 {@link JetCameraFollower#onFrame} 调用：从本机飞行模型读取
 * 过载 / 侧滑 / 推力 / 阻力 / 坡度，交给零依赖的 {@link CockpitMotionSolver}，
 * 再把机体局部偏移按渲染插值姿态变换到世界，供 {@code CameraMixin} 叠加到
 * 座舱眼位。
 *
 * <h2>边界</h2>
 * <ul>
 *   <li><b>位置 + 纯渲染朝向</b>：眼位偏移供 {@code CameraMixin} 叠加到座舱眼位；
 *       朝向提示（{@link #cuePitchDeg()} / {@link #cueYawDeg()} / {@link #cueRollDeg()}）
 *       供 {@code JetCockpitView} 叠加到世界渲染矩阵。<b>不写回</b>
 *       {@code Camera#setRotation} / 玩家 yaw/pitch —— 鼠标视角记账、导弹出膛方向、
 *       机炮弹道、锁定基准（{@code getLookVector()}）全部保持原样；</li>
 *   <li><b>只服务本机驾驶员</b>：数据源是本机客户端预测的 {@link FlightModel}；
 *       他人飞机不跑本地物理，不读取、不猜测；</li>
 *   <li><b>无抖振</b>：求解器只做低频、平滑的静态位移；失速/接地/高速抖振已移除，
 *       避免与逐帧姿态跟随叠加成「不平滑」；</li>
 *   <li><b>第三人称不消费</b>：偏移只在 {@code CameraMixin} 的
 *       {@code !detached} 分支叠加。</li>
 * </ul>
 */
public final class CockpitDynamics {

    private static final CockpitMotionSolver SOLVER = new CockpitMotionSolver();
    private static final CockpitMotionSolver.Input IN = new CockpitMotionSolver.Input();
    private static final CockpitMotionSolver.Offset OUT = new CockpitMotionSolver.Offset();
    private static final CockpitMotionSolver.Cue CUE = new CockpitMotionSolver.Cue();
    private static final Quaternionf Q = new Quaternionf();
    private static final Vector3f V = new Vector3f();

    /** 本帧世界空间眼位偏移（方块）。仅渲染线程读写。 */
    private static Vec3 offset = Vec3.ZERO;
    /** 本帧相机系朝向提示（度）。仅渲染线程读写；未更新/无效时为 0。 */
    private static float cuePitch;
    private static float cueYaw;
    private static float cueRoll;

    private CockpitDynamics() {
    }

    /**
     * 推进一帧座舱动态。由 {@link JetCameraFollower#onFrame} 在 HEAD 每帧调用一次。
     *
     * @param jet         视角端口（姿态 + 飞行模型）
     * @param partialTick 渲染插值系数
     * @param dt          距上一帧的秒数（&le;0 时求解器退回 1/60）
     */
    public static void update(JetCockpit jet, float partialTick, float dt) {
        FlightModel fm = jet == null ? null : jet.flightModel();
        if (fm == null) {
            offset = Vec3.ZERO;
            cuePitch = 0.0F;
            cueYaw = 0.0F;
            cueRoll = 0.0F;
            return;
        }

        IN.loadFactor = fm.lastLoadFactor();
        IN.sideslipDeg = fm.sideslipDeg();
        IN.thrust = fm.lastThrust();
        IN.drag = fm.lastDrag();
        IN.maxThrust = fm.spec().aero().maxThrust();
        // 角速度：FlightModel 以「度/tick」存储，×20 换算为度/秒（与求解器归一化基准一致）。
        IN.rollRateDegPerSec = fm.rateRollDeg() * 20.0F;
        IN.pitchRateDegPerSec = fm.ratePitchDeg() * 20.0F;

        jet.orientationAt(partialTick, Q);
        IN.bankRad = FlightModel.bankAngle(Q);

        SOLVER.step(IN, dt, OUT, CUE);
        V.set(OUT.x, OUT.y, OUT.z);
        Q.transform(V);
        offset = new Vec3(V.x, V.y, V.z);
        cuePitch = CUE.pitchDeg;
        cueYaw = CUE.yawDeg;
        cueRoll = CUE.rollDeg;
    }

    /** 本帧眼位偏移（世界坐标）；未更新/无效时为 {@link Vec3#ZERO}。 */
    public static Vec3 offset() {
        return offset;
    }

    /** 本帧俯仰朝向提示（度，视线上抬为正）；供 {@code JetCockpitView} 纯渲染叠加。 */
    public static float cuePitchDeg() {
        return cuePitch;
    }

    /** 本帧偏航朝向提示（度，视线右转为正）。 */
    public static float cueYawDeg() {
        return cueYaw;
    }

    /** 本帧横滚朝向提示（度，与地平线横滚同向，绕视线轴 aim-safe）。 */
    public static float cueRollDeg() {
        return cueRoll;
    }

    /** 下机 / 换机 / 切视角时清空平滑状态。 */
    public static void reset() {
        SOLVER.reset();
        IN.reset();
        offset = Vec3.ZERO;
        cuePitch = 0.0F;
        cueYaw = 0.0F;
        cueRoll = 0.0F;
    }
}
