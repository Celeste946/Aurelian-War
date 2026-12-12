package chinese.steel.com.block;

import chinese.steel.com.block.entity.ServiceMachine;
import chinese.steel.com.entity.AircraftService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 服务管道的自动对接计算：找最近的功能方块 / 飞机，算管道朝向，算两端精确落点。
 *
 * <h2>为什么用「轴向射线 ∩ AABB」而不是常量偏移</h2>
 * 原来的 {@code ServiceRenderer} 用 {@code HULL_OFFSET = 0.95} 这个常量把软管末端挪到机身外面，
 * 那是按战斗机机身半宽估的：换机型、换停靠角度、或者泵离机身不足一格时就对不准
 * （要么端口悬空，要么插进机身）。这里改成把管道轴线当射线打出去，和目标的
 * {@link AABB} 求交，交点就是精确的对接点：
 * <ul>
 *   <li>命中面天然与轴线垂直 → 法兰端面与机身/方块表面<b>平行</b>，不会斜切；</li>
 *   <li>交点距离就是真实间隙 → 管段长度按它算，不会多伸一截穿模；</li>
 *   <li>打不到就是没接上 → 自然退化成「不画接管」，不需要额外判空。</li>
 * </ul>
 *
 * <h2>边界情况</h2>
 * <ul>
 *   <li><b>无目标</b>：{@link #facingTo} 返回 {@code null}，调用方保留玩家朝向；渲染端不画接管。</li>
 *   <li><b>多个等距目标</b>：距离相同按实体 id / 方块坐标排序取最小 → 结果稳定可复现，
 *       不会因为遍历顺序变化导致管道来回跳。</li>
 *   <li><b>目标移动</b>：朝向每秒重算（{@code ServicePipeBlockEntity#tick}），
 *       接管每帧按实时 AABB 重算 → 飞机滑行时管口跟着走。</li>
 * </ul>
 */
public final class ServicePipeDock {

    /** 找功能方块（燃油泵 / 供电方块）的半径。 */
    public static final double MACHINE_RADIUS = 3.0D;
    /** 找飞机的半径（机身很长，给大一点）。 */
    public static final double AIRCRAFT_RADIUS = 9.0D;
    /** 接管最远补到多长；再远就不画，避免拉出一根违反直觉的长杆。 */
    public static final double MAX_SPAN = 4.0D;
    /**
     * 机身半径<b>默认值</b>：{@code servicePort()} 给的是机身中心线，要沿水平方向再挪这么多才落到机身上。
     *
     * <p>战斗机机身半宽约 0.9~1.0，取 0.95 略埋进蒙皮，端面法兰埋一半正好。
     * 实际取值走 {@link AircraftService#serviceHullRadius()}（地面载具覆盖），
     * 这里只作为接口默认值与文档锚点；软管（{@code ServiceRenderer}）与接管读的是同一个方法，
     * 两条管线因此接到同一个点。
     */
    public static final double HULL_RADIUS = 0.95D;
    /** 小于这个距离说明两端口本来就贴在一起（相邻方块），不用补管。 */
    private static final double MIN_SPAN = 0.03D;

    /** 一次射线命中的结果。 */
    public record Hit(Vec3 point, double distance) {
    }

    /**
     * 找离 {@code pos} 最近的功能方块（方块实体实现 {@link ServiceMachine}）。
     * 距离相同时取坐标最小者，保证结果与遍历顺序无关。
     */
    @Nullable
    public static BlockPos nearestMachine(Level level, BlockPos pos) {
        int r = (int) Math.ceil(MACHINE_RADIUS);
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(pos.offset(-r, -r, -r), pos.offset(r, r, r))) {
            if (!(level.getBlockEntity(p) instanceof ServiceMachine)) {
                continue;
            }
            double d = p.distSqr(pos);
            if (d > MACHINE_RADIUS * MACHINE_RADIUS) {
                continue;
            }
            if (d < bestDist || (d == bestDist && best != null && p.asLong() < best.asLong())) {
                bestDist = d;
                best = p.immutable();
            }
        }
        return best;
    }

    /**
     * 找离 {@code center} 最近的飞机（实体实现 {@link AircraftService}）。
     * 距离相同按实体 id 升序，避免两只飞机并排时每帧抖动。
     *
     * <p>⚠️ 距离按<b>实体包围盒</b>算，不是 {@code position()}：M1A2 车体 7.45 格长、
     * 炮管伸到 z=−5.8，管道在炮口时离车体中心 6.5~8 格，按中心算会把地面载具整台判成「太远」。
     */
    @Nullable
    public static Entity nearestAircraft(Level level, Vec3 center) {
        AABB box = AABB.ofSize(center, AIRCRAFT_RADIUS * 2, AIRCRAFT_RADIUS * 2, AIRCRAFT_RADIUS * 2);
        Entity best = null;
        double bestDist = Double.MAX_VALUE;
        for (Entity e : level.getEntitiesOfClass(Entity.class, box, e -> e instanceof AircraftService && e.isAlive())) {
            double d = distanceToBox(e.getBoundingBox(), center);
            if (d > AIRCRAFT_RADIUS) {
                continue;
            }
            if (d < bestDist || (d == bestDist && best != null && e.getId() < best.getId())) {
                bestDist = d;
                best = e;
            }
        }
        return best;
    }

    /** 点到包围盒的距离（点在盒内返回 0）。 */
    public static double distanceToBox(AABB box, Vec3 point) {
        double dx = Math.max(Math.max(box.minX - point.x, 0.0D), point.x - box.maxX);
        double dy = Math.max(Math.max(box.minY - point.y, 0.0D), point.y - box.maxY);
        double dz = Math.max(Math.max(box.minZ - point.z, 0.0D), point.z - box.maxZ);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * 算管道应有的朝向：<b>+Z 端指向飞机，-Z 端朝功能方块</b>。
     *
     * <p>优先用飞机方向（这样管口射线一定打得到机身）；没有飞机时朝「背离功能方块」的方向，
     * 让两头分别对着两个目标；两者都没有返回 {@code null}，由调用方回落到玩家朝向。
     */
    @Nullable
    public static Direction facingTo(Level level, BlockPos pos) {
        Vec3 target = targetPoint(level, pos);
        return target == null ? null : horizontalDir(target.subtract(Vec3.atCenterOf(pos)));
    }

    /**
     * 管道「应该朝过去」的目标点。
     *
     * <p>有飞机就用飞机包围盒中心（比 {@code position()} 更贴近机体几何中心，
     * 大尺寸地面载具尤其明显）；只剩功能方块时用「以管道为镜像点把方块翻过去」的位置，
     * 效果就是 +Z 端背离方块、-Z 端对着方块，两头都不对着空气。
     */
    @Nullable
    public static Vec3 targetPoint(Level level, BlockPos pos) {
        Vec3 center = Vec3.atCenterOf(pos);
        Entity aircraft = nearestAircraft(level, center);
        if (aircraft != null) {
            return aircraft.getBoundingBox().getCenter();
        }
        BlockPos machine = nearestMachine(level, pos);
        if (machine != null) {
            return center.add(center.subtract(Vec3.atCenterOf(machine)));
        }
        return null;
    }

    /**
     * 飞机端的对接点。
     *
     * <p><b>不能用 {@code entity.getBoundingBox()}</b>：飞机的碰撞箱把机翼、起落架、机腹下方的
     * 空腔全包进去了，比可见模型大一圈。拿它当靶子会出现「管道口已经进了箱子内部 →
     * 判定为贴合 → 但离蒙皮还有一两格」，表现就是管子凭空停在机腹下面。
     *
     * <p>这里改用机型自己给出的 {@link AircraftService#servicePort()}（机身中心、55% 机高），
     * 再沿「机身 → 管道」的水平方向推出 {@link AircraftService#serviceHullRadius()}，
     * 落点就在蒙皮表面附近；端面法兰再埋进一半，接缝就看不出来了。
     *
     * @param aircraft 目标飞机
     * @param from     管道中心（决定从机身哪一侧接入）
     */
    public static Vec3 aircraftDock(Entity aircraft, Vec3 from) {
        AircraftService service = (AircraftService) aircraft;
        Vec3 port = service.servicePort();
        Direction dir = horizontalDir(port.subtract(from));
        return port.add(new Vec3(dir.getStepX(), 0.0D, dir.getStepZ())
                .scale(service.serviceHullRadius()));
    }

    /** 水平方向的四选一：比 |x| 与 |z| 谁大；相等取 X，保证确定性。 */
    public static Direction horizontalDir(Vec3 delta) {
        if (Math.abs(delta.x) >= Math.abs(delta.z)) {
            return delta.x >= 0.0D ? Direction.EAST : Direction.WEST;
        }
        return delta.z >= 0.0D ? Direction.SOUTH : Direction.NORTH;
    }

    /**
     * 轴线（只支持水平 ±X / ±Z）与 AABB 的入射点。
     *
     * <p>先按轴向求出入射平面上的距离，再检查正交方向是否落在盒子范围内 ——
     * 落在范围外就是「射线从旁边擦过去」，返回 {@code null}。
     */
    @Nullable
    public static Hit entry(AABB box, Vec3 origin, Vec3 dir) {
        double t;
        boolean alongZ;
        if (dir.z > 0.5D) {
            // 正向射线打的是盒子的 minZ 面；距离 = 该面到射线起点的正向距离
            t = box.minZ - origin.z;
            alongZ = true;
        } else if (dir.z < -0.5D) {
            t = origin.z - box.maxZ;
            alongZ = true;
        } else if (dir.x > 0.5D) {
            t = box.minX - origin.x;
            alongZ = false;
        } else if (dir.x < -0.5D) {
            t = origin.x - box.maxX;
            alongZ = false;
        } else {
            return null;
        }

        if (t < MIN_SPAN || t > MAX_SPAN) {
            return null;
        }
        Vec3 point = origin.add(dir.scale(t));
        // 正交方向必须在盒子截面内，否则是「从旁边掠过」
        boolean lateral = alongZ
                ? point.x >= box.minX && point.x <= box.maxX && point.y >= box.minY && point.y <= box.maxY
                : point.z >= box.minZ && point.z <= box.maxZ && point.y >= box.minY && point.y <= box.maxY;
        return lateral ? new Hit(point, t) : null;
    }

    private ServicePipeDock() {
    }
}
