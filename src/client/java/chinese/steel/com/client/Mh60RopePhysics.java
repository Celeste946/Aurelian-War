package chinese.steel.com.client;

import chinese.steel.com.entity.Mh60Entity;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * MH-60M 索降绳的客户端摆动模拟：每根绳一条 {@value #NODES} 节点的 Verlet 链。
 *
 * 为什么是 Verlet 而不是「按速度加一个正弦偏移」
 * 绳子是被上端拖着走的柔体：机体加速 / 转向时，绳头先动、绳尾因为惯性滞后，随后在重力与阻尼下摆回来。这种滞后无法用
 * 一条解析曲线描述（机体可以任意机动，绳长还在实时变化），但 Verlet 积分的「上端钉在挂点、其余节点惯性下落 + 距离约束」
 * 天然就是这个行为，而且不需要显式维护速度场（速度藏在 {@code prev → cur} 里）。
 *
 * 只在客户端
 * 服务端只管绳长与下滑者的权威位置（见 {@link Mh60Entity}），绳子的形状是纯表现，不需要同步；客户端按同步的绳长重建
 * 段间距即可。每 tick 在 {@link ClientEntityIndex} 重建之后推进一次，渲染端用 {@code partialTick} 在前后两帧之间插值。
 *
 * 节点数固定
 * 绳长从 0 到 {@code ROPE_MAX_LENGTH}（256）格变化，节点数若跟着绳长走，节点表会在放绳过程中不断增删、位置出现跳变。
 * 固定 24 节点让「同一条绳」的身份始终稳定；绳很长时单段变长，但长绳本来就近似一条直线，摆动的曲率集中在靠近挂点的几段。
 */
public final class Mh60RopePhysics {

    /** 每根绳的节点数（含钉在挂点上的第 0 个）。 */
    public static final int NODES = 24;
    /** 重力加速度（格/tick²）：比原版实体重力（0.08）小，绳摆看起来才不像铁链。 */
    private static final double GRAVITY = 0.045D;
    /** 速度保留系数（每 tick）：越小停得越快。 */
    private static final double DAMP = 0.94D;
    /** 距离约束迭代次数：太少绳子像皮筋，太多偏硬。 */
    private static final int ITERATIONS = 8;
    /** 旋翼下洗造成的横向扰动幅度（格/tick²），按转速缩放。 */
    private static final double SWAY = 0.0012D;
    /** 绳长低于此值视为已收完（与渲染端同一阈值）。 */
    private static final float MIN_LENGTH = 0.05F;

    /** 实体 id * 2 + 舷 序号 → 该绳的模拟状态。 */
    private static final Map<Integer, Rope> ROPES = new HashMap<>();

    private Mh60RopePhysics() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(Mh60RopePhysics::tick);
    }

    /**
     * 把一根绳的当前节点位置写进 {@code out}（世界坐标，按 x/y/z 连续排列，最多 {@link #NODES} 个），返回实际节点数。
     *
     * 由渲染端在实体局部空间里画成公告板带；没有模拟状态时返回 0（下一 tick 就会被 tick 建出来）。
     */
    public static int copyPoints(Mh60Entity heli, int side, float partialTick, double[] out) {
        Rope rope = ROPES.get(key(heli, side));
        return rope == null ? 0 : rope.copy(partialTick, out);
    }

    private static int key(Mh60Entity heli, int side) {
        return heli.getId() * 2 + side;
    }

    private static void tick(Minecraft mc) {
        if (mc.level == null) {
            ROPES.clear();
            return;
        }
        Set<Integer> seen = new HashSet<>();
        for (Entity e : ClientEntityIndex.all()) {
            if (!(e instanceof Mh60Entity heli) || heli.isRemoved()
                    || chinese.steel.com.entity.WreckFx.isWrecked(heli)) {
                continue;
            }
            for (int side = 0; side < 2; side++) {
                float len = heli.ropeLength(side);
                if (len <= MIN_LENGTH) {
                    continue;
                }
                int key = key(heli, side);
                seen.add(key);
                ROPES.computeIfAbsent(key, k -> new Rope()).step(heli, side, len);
            }
        }
        // 收绳 / 离机 / 残骸：状态一起丢弃，下次放绳重新从挂点垂下来
        ROPES.keySet().removeIf(k -> !seen.contains(k));
    }

    /** 一根绳的 Verlet 链。 */
    private static final class Rope {

        private final double[] x = new double[NODES];
        private final double[] y = new double[NODES];
        private final double[] z = new double[NODES];
        private final double[] px = new double[NODES];
        private final double[] py = new double[NODES];
        private final double[] pz = new double[NODES];
        private boolean init;

        /** 推进一 tick：重力 + 阻尼 + 下洗扰动 → 钉住挂点 → 距离约束。 */
        void step(Mh60Entity heli, int side, float len) {
            Vec3 anchor = heli.ropeAnchor(side);
            double seg = len / (NODES - 1);
            if (!init) {
                // 第一次见到这根绳：沿挂点向下摊开（放绳刚起步时 seg 很小，之后随绳长被约束拉开）
                for (int i = 0; i < NODES; i++) {
                    x[i] = px[i] = anchor.x;
                    y[i] = py[i] = anchor.y - seg * i;
                    z[i] = pz[i] = anchor.z;
                }
                init = true;
            }
            // 下洗的横向扰动：两个不同频率叠加（避免机械的正弦摆动），左右两舷相位错开
            float rpm = heli.rotorRpmForSound();
            double sway = SWAY * (0.35D + 0.65D * rpm);
            double phase = heli.tickCount * 0.045D + side * 1.7D;
            double ax = (Math.sin(phase) * 0.7D + Math.sin(phase * 2.3D + 1.1D) * 0.3D) * sway;
            double az = (Math.cos(phase * 0.83D) * 0.7D + Math.cos(phase * 1.7D + 2.4D) * 0.3D) * sway;
            for (int i = 1; i < NODES; i++) {
                double vx = (x[i] - px[i]) * DAMP;
                double vy = (y[i] - py[i]) * DAMP;
                double vz = (z[i] - pz[i]) * DAMP;
                px[i] = x[i];
                py[i] = y[i];
                pz[i] = z[i];
                x[i] += vx + ax;
                y[i] += vy - GRAVITY;
                z[i] += vz + az;
            }
            // 绳头钉在挂点上：prev 也一起写，否则下一 tick 会把这一 tick 的位移当成速度
            x[0] = px[0] = anchor.x;
            y[0] = py[0] = anchor.y;
            z[0] = pz[0] = anchor.z;
            for (int iter = 0; iter < ITERATIONS; iter++) {
                for (int i = 0; i < NODES - 1; i++) {
                    double dx = x[i + 1] - x[i];
                    double dy = y[i + 1] - y[i];
                    double dz = z[i + 1] - z[i];
                    double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    if (d < 1.0E-5D) {
                        // 两个节点重合（放绳起步 / 完全收绳）：先给一个向下的微小分离，避免除以 0
                        dy = 1.0E-5D;
                        d = 1.0E-5D;
                    }
                    // 目标距离 = 当前绳长均分；第 0 段只动下端，其余两端各让一半
                    double diff = (d - seg) / d;
                    if (i == 0) {
                        x[i + 1] -= dx * diff;
                        y[i + 1] -= dy * diff;
                        z[i + 1] -= dz * diff;
                    } else {
                        double half = diff * 0.5D;
                        x[i] += dx * half;
                        y[i] += dy * half;
                        z[i] += dz * half;
                        x[i + 1] -= dx * half;
                        y[i + 1] -= dy * half;
                        z[i + 1] -= dz * half;
                    }
                }
            }
        }

        /** 前后 tick 之间插值，交给渲染端逐帧平滑。 */
        int copy(float partialTick, double[] out) {
            if (!init) {
                return 0;
            }
            for (int i = 0; i < NODES; i++) {
                out[i * 3] = Mth.lerp(partialTick, px[i], x[i]);
                out[i * 3 + 1] = Mth.lerp(partialTick, py[i], y[i]);
                out[i * 3 + 2] = Mth.lerp(partialTick, pz[i], z[i]);
            }
            return NODES;
        }
    }
}
