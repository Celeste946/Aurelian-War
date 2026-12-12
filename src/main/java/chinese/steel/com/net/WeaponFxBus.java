package chinese.steel.com.net;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * <b>武器表现事件总线</b>（服务端）：弹着 / 常规弹爆炸 / 炮口焰统一从这里入队，
 * 每 tick 末按玩家距离过滤后<b>合成一个</b> {@link WeaponFxPayload} 发出。
 *
 * <h2>为什么需要它</h2>
 * 服务端粒子有两个硬限：{@code sendParticles} 只发给 32 格内的玩家，
 * {@code explode} 的爆炸包只发给 64 格内的玩家。机炮射程 960 格、近防炮 180 格、
 * 空空弹常在几百格外命中 —— 旧实现里这些事件在画面上根本不存在。
 * 事件包不受这两个半径限制（范围由本类按特效类型自行门控），且每 tick 只发一个包。
 *
 * <h2>为什么按玩家过滤而不是全局广播</h2>
 * 机炮 20 发/秒 × 40 tick 寿命 = 同时 800 发在飞，全局广播会把包量放大到每个玩家。
 * 这里对每条事件只发给「在该类型可见范围内」的玩家，客户端再按距离做 LOD。
 *
 * <p>⛔ 只在服务端主线程调用（{@code queue*} 由实体 tick / 弹道列表调用，
 * {@code flush} 由 {@code END_WORLD_TICK} 调用）。
 */
public final class WeaponFxBus {

    /** 弹着 / 炮口焰的广播半径（格）：与机炮曳光的追踪半径一致。 */
    public static final double IMPACT_RANGE = 256.0D;
    /** 常规弹爆炸的广播半径（格）：与核爆事件一致，512 格外已不可辨认。 */
    public static final double DETONATION_RANGE = 512.0D;
    /** 载具残骸事件的广播半径（格）：坠机可能在几百格外目击。 */
    public static final double WRECK_RANGE = 512.0D;

    /** 载具被击毁瞬间。 */
    public static final byte WRECK_BURST = 0;
    /** 残骸燃烧中的二次爆燃。 */
    public static final byte WRECK_POP = 1;
    /** 残骸收尾爆炸。 */
    public static final byte WRECK_FINALE = 2;
    /** 单个包最多带多少条：超出部分本 tick 丢弃（下一 tick 的新事件会补上）。 */
    private static final int MAX_PER_PACKET = 128;
    /** 队列硬上限：没有任何玩家在线时仍会入队，超出后丢最旧的。 */
    private static final int MAX_QUEUE = 4096;

    private static final List<Pending> QUEUE = new ArrayList<>();

    private record Pending(ServerLevel level, WeaponFxPayload.Entry entry, double range) {
    }

    public static void register() {
        ServerTickEvents.END_WORLD_TICK.register(WeaponFxBus::flush);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> QUEUE.clear());
    }

    /**
     * 子弹弹着。
     *
     * @param at      命中点（世界坐标）
     * @param normal  命中面法线（单位向量）
     * @param surface 表面类 id（{@code ImpactSurface} 的 byte 值）
     * @param caliber 口径系数（1.0 = 20mm，1.5 = 30mm）
     */
    public static void queueImpact(ServerLevel level, Vec3 at, Vec3 normal,
                                   byte surface, float caliber) {
        enqueue(level, new WeaponFxPayload.Entry(WeaponFxPayload.KIND_IMPACT,
                at.x, at.y, at.z,
                (float) normal.x, (float) normal.y, (float) normal.z,
                surface, caliber), IMPACT_RANGE);
    }

    /**
     * 常规弹爆炸。
     *
     * @param at     爆心
     * @param dir    弹道来向（单位向量；未知时传 {@link Vec3#UP}）
     * @param ground true = 地爆（撞方块/地面），false = 空爆（命中实体 / 近炸）
     * @param power  爆炸威力（与 {@code sl.explode} 的 power 同值）
     */
    public static void queueDetonation(ServerLevel level, Vec3 at, Vec3 dir,
                                       boolean ground, float power) {
        enqueue(level, new WeaponFxPayload.Entry(
                ground ? WeaponFxPayload.KIND_DETONATION_GROUND
                        : WeaponFxPayload.KIND_DETONATION_AIR,
                at.x, at.y, at.z,
                (float) dir.x, (float) dir.y, (float) dir.z,
                (byte) 0, power), DETONATION_RANGE);
    }

    /**
     * 炮口焰。
     *
     * @param muzzle  炮口世界坐标
     * @param dir     炮管指向（单位向量）
     * @param caliber 口径系数（1.0 = 20mm，1.5 = 30mm）
     */
    public static void queueMuzzle(ServerLevel level, Vec3 muzzle, Vec3 dir, float caliber) {
        enqueue(level, new WeaponFxPayload.Entry(WeaponFxPayload.KIND_MUZZLE,
                muzzle.x, muzzle.y, muzzle.z,
                (float) dir.x, (float) dir.y, (float) dir.z,
                (byte) 0, caliber), IMPACT_RANGE);
    }

    /**
     * 载具残骸事件（击毁瞬间 / 二次爆燃 / 收尾爆炸）。
     *
     * @param at    爆心（世界坐标）
     * @param dir   撞击来向（单位向量；{@link Vec3#ZERO} 表示无方向，客户端自行兜底）
     * @param phase {@link #WRECK_BURST} / {@link #WRECK_POP} / {@link #WRECK_FINALE}
     * @param scale 机体半翼展（格）：客户端按它缩放火球、冲击环与焦痕
     */
    public static void queueWreckFx(ServerLevel level, Vec3 at, Vec3 dir,
                                    byte phase, float scale) {
        byte kind = switch (phase) {
            case WRECK_POP -> WeaponFxPayload.KIND_WRECK_POP;
            case WRECK_FINALE -> WeaponFxPayload.KIND_WRECK_FINALE;
            default -> WeaponFxPayload.KIND_WRECK_BURST;
        };
        float nx = (float) dir.x;
        float ny = (float) dir.y;
        float nz = (float) dir.z;
        if (nx == 0.0F && ny == 0.0F && nz == 0.0F) {
            ny = 1.0F;
        }
        enqueue(level, new WeaponFxPayload.Entry(kind, at.x, at.y, at.z,
                nx, ny, nz, (byte) 0, scale), WRECK_RANGE);
    }

    private static void enqueue(ServerLevel level, WeaponFxPayload.Entry entry, double range) {        if (QUEUE.size() >= MAX_QUEUE) {
            QUEUE.remove(0);
        }
        QUEUE.add(new Pending(level, entry, range));
    }

    /** 每世界每 tick 一次：取出本世界的事件，按玩家距离过滤后各发一个包。 */
    private static void flush(ServerLevel level) {
        if (QUEUE.isEmpty()) {
            return;
        }
        List<Pending> mine = null;
        Iterator<Pending> it = QUEUE.iterator();
        while (it.hasNext()) {
            Pending p = it.next();
            if (p.level == level) {
                if (mine == null) {
                    mine = new ArrayList<>();
                }
                mine.add(p);
                it.remove();
            }
        }
        if (mine == null || level.players().isEmpty()) {
            return;
        }
        for (ServerPlayer player : level.players()) {
            List<WeaponFxPayload.Entry> out = new ArrayList<>(Math.min(mine.size(), 16));
            for (Pending p : mine) {
                WeaponFxPayload.Entry e = p.entry;
                double r2 = p.range * p.range;
                if (player.distanceToSqr(e.x(), e.y(), e.z()) <= r2) {
                    out.add(e);
                    if (out.size() >= MAX_PER_PACKET) {
                        break;
                    }
                }
            }
            if (!out.isEmpty()) {
                ServerPlayNetworking.send(player, new WeaponFxPayload(out));
            }
        }
    }

    private WeaponFxBus() {
    }
}
