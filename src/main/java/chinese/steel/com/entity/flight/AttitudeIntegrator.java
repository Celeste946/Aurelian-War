package chinese.steel.com.entity.flight;

import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * <b>姿态积分阶段</b>：把体轴角速度、世界航向角速度、航迹补差三件事分开实现。
 *
 * <h2>为什么值得单独成类</h2>
 * 这三件事的<b>参考系</b>完全不同，混在一起是这个项目历史上最贵的一类 bug：
 * <ul>
 *   <li>{@link #applyBodyRates} —— 绕<b>机体轴</b>积分俯仰/偏航/滚转；</li>
 *   <li>{@link #applyHeading} —— 绕<b>世界 Y 轴</b>施加协调转弯的航向角速度；</li>
 *   <li>{@link #yawVelocityAroundWorldY} —— 把速度矢量按世界 Y 轴转，补上
 *       「机头转了但航迹没转」的差额。</li>
 * </ul>
 * 2026-10 之前协调转弯被加到机体偏航轴上，在 55° 坡度处产生
 * {@code ω·sinφ} 的俯仰耦合（约 80% 的转弯角速度变成低头），表现为
 * 「一压坡就掉高、进入俯冲并左右摇摆」。把三者拆成三个有名字的函数后，
 * 「谁在哪个参考系」变成签名的一部分，而不是注释里的口头约定。
 *
 * <h2>本类不做策略，只做数学</h2>
 * 上限夹紧、NaN 兜底、{@code resetMotion()} 的调用时机都是<b>调用方的策略</b>，
 * 留在 {@code FlightModel} 里。这样拆分是<b>行为中性</b>的：同样的输入、
 * 同样的运算顺序，输出逐位相同（由 {@code tools/F14StepEquivalence} 的
 * {@code TRACE HASH} 验证）。
 *
 * <h2>零 MC 依赖</h2>
 * 只吃 JOML 与 {@link Vec3}（后者仅为入参类型）。可在等价性台的桩体下原样跑。
 */
public final class AttitudeIntegrator {

    private AttitudeIntegrator() {
    }

    /**
     * 按体轴角速度积分姿态：{@code orient ⊗ quat(axis, |axis|)}。
     *
     * <p>合成轴向量为 {@code (ratePitch, −rateYaw, −rateRoll)}：
     * <ul>
     *   <li>{@code ratePitch} 绕 R 的 {@code +X}，正 = 抬头；</li>
     *   <li>{@code rateRoll} 绕 R 的 {@code −Z}，正 = 右翼下沉；</li>
     *   <li>{@code rateYaw} 绕 R 的 {@code −Y}，正 = 机头右偏。</li>
     * </ul>
     *
     * @param orient  就地修改
     * @param scratch 调用方复用的临时四元数（避免每 tick 分配）
     * @return 是否真的施加了旋转（角速度接近 0 时返回 {@code false}）。
     *         调用方据此决定是否做 NaN 兜底 —— 保持与原实现完全相同的判定时机。
     */
    public static boolean applyBodyRates(Quaternionf orient, float ratePitch, float rateRoll,
                                         float rateYaw, float degToRad, Quaternionf scratch) {
        float wx = ratePitch * degToRad;
        float wy = -rateYaw * degToRad;
        float wz = -rateRoll * degToRad;
        float mag = (float) Math.sqrt(wx * wx + wy * wy + wz * wz);
        if (mag <= 1.0E-6F) {
            return false;
        }
        scratch.identity().fromAxisAngleRad(wx / mag, wy / mag, wz / mag, mag);
        orient.mul(scratch).normalize();
        return true;
    }

    /**
     * 绕<b>世界 Y 轴</b>施加航向角速度（协调转弯）。
     *
     * <p>{@code premul} = 世界系左乘。它只改变航向，不把 ω 分解成机体俯仰/偏航，
     * 因此压坡转弯时不会出现「机头越转越低头」的耦合。
     *
     * @param coordTurnDeg 本 tick 的航向增量（度，正 = 右转）
     * @return 是否施加（角度过小时返回 {@code false}）
     */
    public static boolean applyHeading(Quaternionf orient, float coordTurnDeg,
                                       Quaternionf scratch) {
        if (Math.abs(coordTurnDeg) <= 1.0E-5F) {
            return false;
        }
        scratch.identity().fromAxisAngleDeg(0.0F, 1.0F, 0.0F, -coordTurnDeg);
        orient.premul(scratch).normalize();
        return true;
    }

    /**
     * 把速度矢量绕世界 Y 轴偏转（航迹补差）。
     *
     * <p>机头按 ω 转了，但航迹只由气动掰了 {@code pathTurnDeg}。差额
     * {@code ω − pathTurn} 必须补到速度上，否则机头越转越偏、飞机沿切线飞出去 ——
     * 玩家看到的是「模型转了、飞机没转」（90° 转向时最明显，此时机头与航迹几乎垂直）。
     *
     * <p>只补差值而不是把整个 ω 都加到速度上：气动本来就该转多少就转多少，
     * 全额叠加会把转弯速率翻倍（机头反而落在航迹外侧）。气动已经转够时差值≈0，
     * 物理完全不受影响。
     *
     * @param velocity  原速度
     * @param turnDeg   需要补的角度（度）
     * @param scratch   复用四元数
     * @param scratchV3 复用三向量
     * @return 新速度（{@code turnDeg} 过小时原样返回同一实例，不分配）
     */
    public static Vec3 yawVelocityAroundWorldY(Vec3 velocity, float turnDeg,
                                               Quaternionf scratch, Vector3f scratchV3) {
        if (Math.abs(turnDeg) <= 0.02F) {
            return velocity;
        }
        scratch.identity().fromAxisAngleDeg(0.0F, 1.0F, 0.0F, -turnDeg);
        scratchV3.set((float) velocity.x, (float) velocity.y, (float) velocity.z);
        scratch.transform(scratchV3);
        return new Vec3(scratchV3.x, scratchV3.y, scratchV3.z);
    }
}
