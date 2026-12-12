package chinese.steel.com.block;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.block.entity.ServiceMachine;
import chinese.steel.com.entity.AircraftService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 服务管道的<b>分支路由</b>：把「一台机器 + 一串管道」解析成若干条「管口 → 飞机」的分支，
 * 再按确定的条件挑出本次该服务的那一条。
 *
 * <h2>一、网络怎么连（拓扑）</h2>
 * 管道只有两个口（模型沿 +Z / -Z），所以连接判定是「两个方块沿同一根轴贴合」：
 * {@code mouth.getAxis() == neighbourFacing.getAxis()}。这样
 * <ul>
 *   <li>同向接龙（两根都朝南）算连通 —— 它们的口互相对着；</li>
 *   <li>反向对接（一南一北）算连通；</li>
 *   <li><b>拐角不算连通</b>（一根朝南、下一根朝东，贴合面上没有开口），和外观一致。</li>
 * </ul>
 * BFS 从机器四周的管道起步，带 visited 集合（防环）与 {@link #MAX_NODES} 上限（防爆）。
 *
 * <h2>二、分支条件（谁能成为一条分支）</h2>
 * 一个「开口」指：某个管道口朝向的相邻方块<b>不是</b>管道、<b>不是</b>发出请求的那台机器、
 * 也<b>不是</b>别的功能方块。开口要成为分支还须同时满足：
 * <ol>
 *   <li>管口前方 {@link #MAX_PORT_REACH} 格内有飞机（{@code AircraftService} 且存活）——
 *       距离按<b>包围盒最近点</b>算（不是实体中心，否则 M1A2 这类 7.45 格长的地面载具会被整台判成「太远」）；</li>
 *   <li>飞机在管口的<b>前半平面</b>（{@code delta · mouthDir ≥ 0}，按实体中心判）—— 身后的飞机不算这条口的分支；</li>
 *   <li>飞机当前<b>没满血</b>（{@code serviceHealth < serviceMaxHealth}）才会被最终选中，
 *       满血的在排序里自然沉底，见 {@link #pick}。</li>
 * </ol>
 *
 * <h2>三、执行顺序（确定性排序）</h2>
 * 分支按三元组升序排：<b>缺口比例降序 → 距离升序 → 实体 id 升序</b>。
 * <ul>
 *   <li>缺口大的先修：避免「就近修满血飞机」把预算耗在不需要的地方；</li>
 *   <li>距离近的先修：同样缺口时响应更快；</li>
 *   <li>实体 id 兜底：两架完全等价时也永远选同一架，不会两边抖。</li>
 * </ul>
 * 预算有限时不需要额外轮询：一架被修满后缺口变 0 自动沉底，下一次就轮到下一条分支 ——
 * 这是「多分支依次得到服务」的实现方式。
 *
 * <h2>四、结果合并</h2>
 * 多根管口可能指向同一架飞机（网络上多个开口朝向同一目标）。这类重复分支按<b>实体 id</b> 合并成一条，
 * 保留距离更近的那个管口 —— 否则同一架飞机会在排序里占多个名额，把预算重复算到它头上。
 *
 * <h2>五、边界与异常</h2>
 * <ul>
 *   <li><b>没接管道</b>：{@link #resolve} 直接返回空路由（连 BFS 都不跑），调用方回落到原有逻辑；</li>
 *   <li><b>管道成环</b>：visited 集合截断，不会死循环；</li>
 *   <li><b>网络过大</b>：超过 {@link #MAX_NODES} 停止扩张并置 {@code truncated}；</li>
 *   <li><b>区块未加载</b>：{@code isLoaded} 先行判断，未加载的口直接跳过（不触发强加载）；</li>
 *   <li><b>目标中途消失</b>：选完目标后调用方仍会走自己的 {@code isAlive} / 血量判断；</li>
 *   <li><b>意外异常</b>：整个解析包在 try/catch 里，只记一次警告并返回空路由 ——
 *       一次路由失败不应该让方块实体的 tick 把服务端打崩。</li>
 * </ul>
 *
 * <h2>六、兼容性</h2>
 * 本类只<b>新增</b>一条「有管道时优先走管道」的路径。没有管道 / 管道不通向任何飞机时
 * {@link #findServiced} 返回 {@code null}，燃油泵与供电方块继续走原来的「6 格内最近一架」，
 * 行为与改动前完全一致。
 */
public final class ServicePipeBranch {

    /** 服务类型：燃油泵只送油，供电方块只送电；维修两者都做。 */
    public enum ServiceKind {
        FUEL,
        ENERGY
    }

    /** 一个网络最多解析多少个管道方块；超过就截断，防止玩家拿几万根管道拖死服务端。 */
    public static final int MAX_NODES = 64;
    /** 管口能"看到"飞机的最大距离（格）。 */
    public static final double MAX_PORT_REACH = 6.0D;
    /** 血量差小于这个值视为满血（与机器自身的判定阈值一致）。 */
    private static final float FULL_HEALTH_EPSILON = 0.01F;

    /** 一条分支：某个管口 + 它前方的一架飞机。 */
    public record Branch(Entity aircraft, BlockPos port, Direction face, double distance, float deficit) {
    }

    /**
     * 一次解析的结果。
     *
     * @param branches  已合并、已排序的分支（可能为空）
     * @param nodes     实际遍历到的管道数
     * @param ports     被判定为「开口」的口数（含没有飞机的）
     * @param truncated 是否因为超过 {@link #MAX_NODES} 被截断
     */
    public record Route(List<Branch> branches, int nodes, int ports, boolean truncated) {

        public static Route empty() {
            return new Route(List.of(), 0, 0, false);
        }

        public boolean isEmpty() {
            return this.branches.isEmpty();
        }
    }

    /** 只警告一次，避免网络异常时每个 tick 刷屏。 */
    private static boolean loggedFailure;

    /**
     * 机器入口：从机器位置出发解析管道网络，返回<b>本次该服务</b>的飞机。
     *
     * @return 没有管道、管道不通向飞机、或所有分支的飞机都满血时返回 {@code null}
     */
    @Nullable
    public static Entity findServiced(Level level, BlockPos machinePos, ServiceKind kind) {
        Route route = resolve(level, machinePos);
        return pick(route, kind);
    }

    /**
     * 按执行顺序取第一条「本机器还能帮上忙」的分支。
     *
     * <p>燃油泵只认「缺血 / 缺油」，供电方块只认「缺血 / 缺电」；否则
     * 一台油泵会被「满油但缺电」的飞机挡住，永远轮不到真正缺油的下一架。
     */
    @Nullable
    public static Entity pick(Route route, ServiceKind kind) {
        for (Branch branch : route.branches()) {
            if (!(branch.aircraft() instanceof AircraftService service) || !branch.aircraft().isAlive()) {
                continue;
            }
            boolean needsHealth = service.serviceHealth() < service.serviceMaxHealth() - FULL_HEALTH_EPSILON;
            boolean needsResource = kind == ServiceKind.FUEL
                    ? service.serviceFuel() < service.serviceMaxFuel()
                    : service.serviceEnergy() < service.serviceMaxEnergy();
            if (needsHealth || needsResource) {
                return branch.aircraft();
            }
        }
        return null;
    }

    /**
     * 解析机器所接管道网络的全部分支。
     *
     * <p>机器四周没有任何管道时直接返回 {@link Route#empty()}（开销只是一次 6 邻居检查），
     * 这样没铺管道的存档完全不受影响。
     */
    public static Route resolve(Level level, BlockPos machinePos) {
        try {
            return resolveUnsafe(level, machinePos);
        } catch (RuntimeException e) {
            if (!loggedFailure) {
                loggedFailure = true;
                IcbmMod.LOGGER.warn("服务管道分支解析失败，已回退为直连模式（本条只记一次）", e);
            }
            return Route.empty();
        }
    }

    private static Route resolveUnsafe(Level level, BlockPos machinePos) {
        // 1) 种子：机器四周的管道口
        List<BlockPos> seeds = new ArrayList<>(6);
        for (Direction side : Direction.values()) {
            BlockPos next = machinePos.relative(side);
            if (level.isLoaded(next) && level.getBlockState(next).getBlock() instanceof ServicePipeBlock) {
                seeds.add(next.immutable());
            }
        }
        if (seeds.isEmpty()) {
            return Route.empty();
        }

        // 2) BFS 遍历整条/整张管道网络，收集开口
        Deque<BlockPos> queue = new ArrayDeque<>(seeds);
        Set<BlockPos> visited = new HashSet<>();
        List<Port> ports = new ArrayList<>();
        boolean truncated = false;

        while (!queue.isEmpty()) {
            BlockPos pos = queue.poll();
            if (!visited.add(pos)) {
                continue;
            }
            if (visited.size() > MAX_NODES) {
                truncated = true;
                break;
            }

            BlockState state = level.getBlockState(pos);
            if (!(state.getBlock() instanceof ServicePipeBlock)
                    || !state.hasProperty(ServicePipeBlock.FACING)) {
                continue;
            }
            Direction facing = state.getValue(ServicePipeBlock.FACING);
            for (Direction mouth : new Direction[]{facing, facing.getOpposite()}) {
                BlockPos next = pos.relative(mouth);
                if (!level.isLoaded(next)) {
                    continue;
                }
                BlockState nextState = level.getBlockState(next);

                // 同轴 = 两口贴合，继续遍历
                if (nextState.getBlock() instanceof ServicePipeBlock
                        && nextState.hasProperty(ServicePipeBlock.FACING)
                        && nextState.getValue(ServicePipeBlock.FACING).getAxis() == mouth.getAxis()) {
                    queue.add(next.immutable());
                    continue;
                }

                // 侧向顶在口上的管道 = 把这个口堵死了：既不算连通，也不算开口
                if (nextState.getBlock() instanceof ServicePipeBlock) {
                    continue;
                }

                // 朝机器自己的口是「进料端」；朝别的功能方块的口也不当出料
                if (next.equals(machinePos) || level.getBlockEntity(next) instanceof ServiceMachine) {
                    continue;
                }
                ports.add(new Port(pos.immutable(), mouth));
            }
        }

        // 3) 每个开口找飞机，合并重复目标
        if (ports.isEmpty()) {
            return new Route(List.of(), visited.size(), 0, truncated);
        }

        Map<Integer, Branch> merged = new LinkedHashMap<>();
        for (Port port : ports) {
            for (Branch branch : branchesAt(level, port)) {
                merged.merge(branch.aircraft().getId(), branch,
                        (left, right) -> left.distance() <= right.distance() ? left : right);
            }
        }

        // 4) 确定性排序：缺口大 → 距离近 → id 小
        List<Branch> branches = new ArrayList<>(merged.values());
        branches.sort(Comparator
                .comparingDouble(Branch::deficit).reversed()
                .thenComparingDouble(Branch::distance)
                .thenComparingInt(branch -> branch.aircraft().getId()));

        return new Route(List.copyOf(branches), visited.size(), ports.size(), truncated);
    }

    /**
     * 从一根管道出发，找它所在网络接的那台功能方块（沿口 BFS；每根管道另外看 6 个面，
     * 兼容「机器贴在管道侧面」的摆法，与 {@link #resolve} 的种子判定保持一致）。
     *
     * @return 没接机器时返回 {@code null}
     */
    @Nullable
    public static BlockPos source(Level level, BlockPos pipePos) {
        Deque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> visited = new HashSet<>();
        queue.add(pipePos);
        while (!queue.isEmpty()) {
            BlockPos pos = queue.poll();
            if (!visited.add(pos) || visited.size() > MAX_NODES) {
                continue;
            }
            for (Direction side : Direction.values()) {
                BlockPos next = pos.relative(side);
                if (!level.isLoaded(next)) {
                    continue;
                }
                if (level.getBlockEntity(next) instanceof ServiceMachine) {
                    return next.immutable();
                }
            }
            BlockState state = level.getBlockState(pos);
            if (!(state.getBlock() instanceof ServicePipeBlock) || !state.hasProperty(ServicePipeBlock.FACING)) {
                continue;
            }
            Direction facing = state.getValue(ServicePipeBlock.FACING);
            for (Direction mouth : new Direction[]{facing, facing.getOpposite()}) {
                BlockPos next = pos.relative(mouth);
                if (!level.isLoaded(next)) {
                    continue;
                }
                BlockState nextState = level.getBlockState(next);
                if (nextState.getBlock() instanceof ServicePipeBlock
                        && nextState.hasProperty(ServicePipeBlock.FACING)
                        && nextState.getValue(ServicePipeBlock.FACING).getAxis() == mouth.getAxis()) {
                    queue.add(next.immutable());
                }
            }
        }
        return null;
    }

    /** 单个管口前方（前半平面、{@link #MAX_PORT_REACH} 内）的所有飞机。 */
    private static List<Branch> branchesAt(Level level, Port port) {
        Vec3 mouthCenter = Vec3.atCenterOf(port.pos())
                .add(port.face().getStepX() * 0.5D, 0.0D, port.face().getStepZ() * 0.5D);
        Vec3 forward = new Vec3(port.face().getStepX(), 0.0D, port.face().getStepZ());
        AABB box = AABB.ofSize(mouthCenter, (MAX_PORT_REACH + 1.0D) * 2.0D,
                MAX_PORT_REACH, (MAX_PORT_REACH + 1.0D) * 2.0D);

        List<Entity> found = level.getEntitiesOfClass(Entity.class, box,
                entity -> entity.isAlive() && entity instanceof AircraftService);
        if (found.isEmpty()) {
            return List.of();
        }

        List<Branch> branches = new ArrayList<>(found.size());
        for (Entity aircraft : found) {
            // 「前半平面」按实体中心判（管口对着的是机头/车体那一侧，中心最能代表朝向）；
            // 距离则必须按**包围盒最近点**算 —— M1A2 车体 7.45 格长、炮管伸到 z=−5.8，
            // 管口在炮口时离车体中心 6.5~8 格 > MAX_PORT_REACH=6，按中心算整台坦克会被判成「太远」。
            Vec3 center = aircraft.position();
            if ((center.x - mouthCenter.x) * forward.x + (center.z - mouthCenter.z) * forward.z < 0.0D) {
                continue;
            }
            double distance = ServicePipeDock.distanceToBox(aircraft.getBoundingBox(), mouthCenter);
            if (distance > MAX_PORT_REACH) {
                continue;
            }
            AircraftService service = (AircraftService) aircraft;
            float max = Math.max(1.0F, service.serviceMaxHealth());
            float healthDeficit = Math.max(0.0F, 1.0F - service.serviceHealth() / max);
            float fuelMax = service.serviceMaxFuel();
            float fuelDeficit = fuelMax <= 0 ? 0.0F
                    : Math.max(0.0F, 1.0F - service.serviceFuel() / fuelMax);
            float energyMax = service.serviceMaxEnergy();
            float energyDeficit = energyMax <= 0 ? 0.0F
                    : Math.max(0.0F, 1.0F - service.serviceEnergy() / energyMax);
            // 取三项里最大的缺口：油尽/电尽的飞机不应该排在「只掉了一点血」的后面
            float deficit = Math.max(healthDeficit, Math.max(fuelDeficit, energyDeficit));
            branches.add(new Branch(aircraft, port.pos(), port.face(), distance, deficit));
        }
        return branches;
    }

    /** 网络上的一个开口：从哪个管道、朝哪个方向。 */
    private record Port(BlockPos pos, Direction face) {
    }

    private ServicePipeBranch() {
    }
}
