package chinese.steel.com.radar;

import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.RadarSignature;
import chinese.steel.com.entity.VehicleResources;
import chinese.steel.com.net.RadarContactsPayload;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * 服务端雷达扫描（20 tick 一次，批量处理）。
 *
 * <h2>本类只做三件事</h2>
 * <ol>
 *   <li><b>遍历</b>：以雷达载机为中心取宽相位包围盒，粗筛出可探测的航空器；</li>
 *   <li><b>发包</b>：把「看到的目标」与「被照射的告警」分别发给对应的驾驶员；</li>
 *   <li><b>记账</b>：记住上一轮被照射的玩家，失去照射时补发一次「告警解除」。</li>
 * </ol>
 * 任何数值判定（RCS 合成、距离律、稳定度）都在 {@link RadarModel} 里，
 * 任何机型数据都在 {@link RadarSignature} 的实现方。这里不出现常数调参。
 *
 * <h2>为什么用 ServerTickEvents 而不是 Mixin</h2>
 * 扫描是纯服务端逻辑，不需要改任何原版方法。按 {@code END_WORLD_TICK} 走
 * {@code level.getGameTime() % SCAN_INTERVAL}，天然按维度分开计时，
 * 也不需要自己维护全局 tick 计数。
 *
 * <h2>「看到」与「被照射」是两条独立判定</h2>
 * 雷达能不能<b>跟踪</b>一个目标，取决于对方 RCS（两程回波）；而目标的告警接收机
 * 能不能<b>听到</b>自己被照射，只取决于雷达的发射功率与自己的接收灵敏度（单程）。
 * 所以低可探测目标会出现「还没被锁定就先知道自己被照了」—— 这正是隐身机 RWR
 * 的现实优势，也是 B-2 在游戏里最重要的生存信息来源。
 */
public final class RadarService {

    /** 扫描周期（tick）：1 秒一次，兼顾手感与开销。 */
    public static final int SCAN_INTERVAL = 20;

    /** 机载雷达基础探测距离（格）：σ = 1.0 的目标在迎头方向的标称值。 */
    public static final double BASE_RANGE = 226.0D;

    /**
     * 宽相位包围盒余量。
     *
     * <p>最坏情况：AH-64 旋翼 RCS 8.0 × 超音速系数 2.5 = 20 → 距离律 ⁴√20 ≈ 2.1 倍；
     * 再叠上米波硬件增益（0.6 × 3.0 = 1.8）与 RWR 增益（2.0）中的较大者，取 4 倍。
     * 旧实现按 √ 律取 5 倍（1130 格），换律后收紧到 904 格，实体查询体积反而更小。
     */
    private static final double WIDE_PHASE_MARGIN = 4.0D;

    /** RWR 增益：低可探测机型（B-2）的告警接收机灵敏度高，能在被跟踪前听到照射。 */
    private static final float RWR_GAIN_STEALTHY = 2.0F;
    /** 常规机型的 RWR 增益。 */
    private static final float RWR_GAIN_DEFAULT = 1.0F;

    /** 目标类型：战斗机。 */
    public static final byte KIND_FIGHTER = 1;
    /** 目标类型：轰炸机（低可探测、低红外）。 */
    public static final byte KIND_BOMBER = 2;
    /** 目标类型：直升机（强反射、慢速）。 */
    public static final byte KIND_HELICOPTER = 3;

    public static void register() {
        ServerTickEvents.END_WORLD_TICK.register(RadarService::onWorldTick);
    }

    private static void onWorldTick(ServerLevel level) {
        if (level.getGameTime() % SCAN_INTERVAL != 0L) {
            return;
        }
        for (ServerPlayer player : level.players()) {
            // 雷达持有者：J-20 与 F-22（两者的雷达频段/能量判据同一套）
            Entity carrier = player.getVehicle();
            if (!(carrier instanceof J20Entity) && !(carrier instanceof F22Entity)) {
                continue;
            }
            if (carrier.getControllingPassenger() != player
                    || !carrier.isAlive()
                    || !VehicleResources.hasEnergy(carrier)) {
                continue;
            }
            scan(level, carrier, player);
        }
    }

    /** 单次扫描最多上报的目标数：固定上限，扫描时直接写进预分配数组，避免装箱。 */
    private static final int MAX_CONTACTS = 32;

    /** 一部机载雷达扫一次。 */
    private static void scan(ServerLevel level, Entity jet, ServerPlayer pilot) {
        Vec3 from = jet.position();
        RadarBand band = bandOf(jet);

        // 预分配定长数组：旧实现用 5 个 ArrayList + Integer/Byte 装箱 + 每个目标
        // 一个 new float[3]，最后再拆包成 7 个数组 —— 每秒每部雷达几十次装箱/回收。
        int[] ids = new int[MAX_CONTACTS];
        float[] xs = new float[MAX_CONTACTS];
        float[] ys = new float[MAX_CONTACTS];
        float[] zs = new float[MAX_CONTACTS];
        int[] dists = new int[MAX_CONTACTS];
        int[] stabs = new int[MAX_CONTACTS];
        byte[] kinds = new byte[MAX_CONTACTS];
        int n = 0;

        double box = BASE_RANGE * WIDE_PHASE_MARGIN;
        for (Entity e : level.getEntities(jet, jet.getBoundingBox().inflate(box),
                ent -> ent != jet && ent.isAlive() && isAircraft(ent))) {
            if (n >= MAX_CONTACTS) {
                break;
            }
            if (!(e instanceof RadarSignature sig)) {
                continue;
            }
            double dist = e.position().distanceTo(from);
            if (dist > box) {
                continue;
            }
            Vec3 toRadar = from.subtract(e.position());
            if (toRadar.lengthSqr() < 1.0E-4D) {
                continue;
            }
            // 姿态在扫描时按「目标 → 雷达」方向单独算：同一架飞机对正面雷达隐身、
            // 对侧面雷达不隐身，做成实体属性会让多部雷达互相污染。
            float aspect = RadarModel.aspectDeg(sig.noseHorizontal(), toRadar);
            float rcs = RadarModel.rcs(sig, aspect);
            double effective = RadarModel.effectiveRange(BASE_RANGE, band, rcs,
                    sig.emSilenceFactor(band));

            if (dist <= effective) {
                ids[n] = e.getId();
                xs[n] = (float) e.getX();
                ys[n] = (float) e.getY();
                zs[n] = (float) e.getZ();
                dists[n] = (int) Math.round(dist);
                stabs[n] = RadarModel.stability(dist, effective);
                kinds[n] = kindOf(e);
                n++;
            }
        }

        // Payload 只写 count 条，数组可以保持定长，不需要 copyOf。
        ServerPlayNetworking.send(pilot,
                new RadarContactsPayload(jet.getId(), n, ids, xs, ys, zs, dists, stabs, kinds));
    }

    // ---------------------------------------------------------------- 目标属性

    /** 目标类型：供客户端区分显示样式（低可探测目标用空心标记）。 */
    private static byte kindOf(Entity e) {
        if (e instanceof B2BomberEntity) {
            return KIND_BOMBER;
        }
        if (e instanceof Ah64Entity) {
            return KIND_HELICOPTER;
        }
        return KIND_FIGHTER;
    }

    /** 告警接收机灵敏度：低可探测机型更高。 */
    private static float rwrGainOf(Entity e) {
        return e instanceof B2BomberEntity ? RWR_GAIN_STEALTHY : RWR_GAIN_DEFAULT;
    }

    /** 雷达相对目标机头的方位角（度，右为正）。 */
    private static float bearingDeg(ServerPlayer target, Vec3 radar) {
        Vec3 rel = radar.subtract(target.position());
        double yawRad = Math.toRadians(target.getYRot());
        double fx = -Math.sin(yawRad);
        double fz = Math.cos(yawRad);
        double rx = rel.x;
        double rz = rel.z;
        double len = Math.hypot(rx, rz);
        if (len < 1.0E-4D) {
            return 0.0F;
        }
        double dot = (fx * rx + fz * rz) / len;
        double cross = fx * rz - fz * rx;
        double ang = Math.toDegrees(Math.atan2(cross, dot));
        return (float) ang;
    }

    /** 雷达载具当前频段（未知机型回落厘米波）。 */
    private static RadarBand bandOf(Entity e) {
        if (e instanceof J20Entity jet) {
            return jet.radarBand();
        }
        if (e instanceof F22Entity raptor) {
            return raptor.radarBand();
        }
        return RadarBand.CENTIMETER;
    }

    /** 取载具的驾驶员（RWR 的接收者）。 */
    private static ServerPlayer pilotOf(Entity e) {
        if (e instanceof J20Entity jet
                && jet.getControllingPassenger() instanceof ServerPlayer sp) {
            return sp;
        }
        if (e instanceof F22Entity raptor
                && raptor.getControllingPassenger() instanceof ServerPlayer sp) {
            return sp;
        }
        if (e instanceof AbstractAircraftEntity air
                && air.getControllingPassenger() instanceof ServerPlayer sp) {
            return sp;
        }
        return null;
    }

    private static boolean isAircraft(Entity e) {
        return e instanceof J20Entity || e instanceof F22Entity
                || e instanceof AbstractAircraftEntity;
    }

    private RadarService() {
    }
}
