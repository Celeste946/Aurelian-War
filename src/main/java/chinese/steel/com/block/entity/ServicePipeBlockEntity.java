package chinese.steel.com.block.entity;

import chinese.steel.com.block.ServicePipeBlock;
import chinese.steel.com.block.ServicePipeBranch;
import chinese.steel.com.block.ServicePipeDock;
import chinese.steel.com.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 服务管道方块实体：不存游戏数据，只干两件事。
 *
 * <ol>
 *   <li><b>每秒重算朝向</b>（服务端）：飞机滑行到另一侧时把 {@code FACING} 转过去。
 *       只有真的变了才 {@code setBlock}，否则会每秒刷一次方块更新。</li>
 *   <li><b>缓存对接目标</b>（双端）：最近的功能方块与飞机，每 20 tick 刷新一次，
 *       {@code ServicePipeRenderer} 每帧直接读，避免在渲染线程里扫方块 / 实体。</li>
 * </ol>
 *
 * <p>为什么缓存放在方块实体而不是渲染器：BER 每帧都跑，而找目标要遍历 9³ 方块和半径 9 的实体；
 * 一秒一次足够 —— 接管端点仍按实时 AABB 计算，所以飞机平滑移动时管口还是逐帧跟手的。
 */
public class ServicePipeBlockEntity extends BlockEntity {

    /** 缓存刷新间隔（tick）。 */
    private static final long REFRESH_TICKS = 20L;

    @Nullable
    private BlockPos dockMachine;
    /** 所在网络接的那台功能方块；渲染端据此判断要不要播油流动画。 */
    @Nullable
    private BlockPos dockSource;
    /**
     * 「管道该朝过去」的目标点，与 {@link ServicePipeDock#targetPoint} 同一套规则，
     * 但<b>复用 {@link #refreshDock()} 已经解析好的最近飞机/功能方块</b>。
     *
     * <p>原先 {@code tick()} 依次调 {@code refreshDock()} → {@code facingTo()} →
     * {@code targetPoint()}，其中 {@code facingTo} 内部又调一次 {@code targetPoint}：
     * 每 20 tick 要做 3 次 {@code nearestAircraft} + 2 次 {@code nearestMachine}
     * （7³ 方块查表）+ 1 次网络 BFS。一段 64 根管道每秒就是 ~190 次实体扫描、
     * ~130 次区块查表 —— 纯属重复劳动，这里算一次就够。
     */
    @Nullable
    private Vec3 dockTarget;
    private int dockAircraftId = -1;
    /** 初始给一个足够旧的值；用 {@code Long.MIN_VALUE} 相减会溢出成负数，导致永远不刷新。 */
    private long dockStamp = -1000L;

    public ServicePipeBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.SERVICE_PIPE, pos, state);
    }

    /** 由 {@code ServicePipeBlock#getTicker} 驱动，客户端与服务端都会跑。 */
    public void tick() {
        Level level = this.level;
        if (level == null) {
            return;
        }
        // 按坐标错峰：避免所有管道在同一 tick 里一起扫方块
        if ((level.getGameTime() + this.worldPosition.asLong()) % REFRESH_TICKS != 0L) {
            return;
        }
        refreshDock();
        if (level.isClientSide) {
            return;
        }

        Vec3 target = this.dockTarget;
        if (target == null) {
            return;
        }
        BlockState state = this.getBlockState();
        if (!state.hasProperty(ServicePipeBlock.FACING)) {
            return;
        }
        Vec3 delta = target.subtract(Vec3.atCenterOf(this.worldPosition));
        Direction current = state.getValue(ServicePipeBlock.FACING);
        Direction want = ServicePipeDock.horizontalDir(delta);
        if (want == current) {
            return;
        }

        // 迟滞：目标在斜 45° 附近轻微漂移时不该让管道左右横跳，
        // 只有新轴上的投影分量明显更大（1.2 倍）才转向。
        double newAxis = Math.abs(delta.dot(new Vec3(want.getStepX(), 0.0D, want.getStepZ())));
        double oldAxis = Math.abs(delta.dot(new Vec3(current.getStepX(), 0.0D, current.getStepZ())));
        if (newAxis < oldAxis * 1.2D) {
            return;
        }

        // 只有主导轴真的变了才写方块，避免每秒无意义地通知邻居
        level.setBlock(this.worldPosition, state.setValue(ServicePipeBlock.FACING, want), Block.UPDATE_ALL);
    }

    /**
     * 重新解析最近的功能方块 / 飞机 / 目标点；渲染端发现过期也会主动调一次。
     *
     * <p>一次扫描出全部三个结果：{@code nearestAircraft} 与 {@code nearestMachine}
     * 的结果既用于缓存，也直接拼出 {@link #dockTarget}，不再让
     * {@code ServicePipeDock.targetPoint} 重扫一遍。
     */
    public void refreshDock() {
        Level level = this.level;
        if (level == null) {
            return;
        }
        Vec3 center = Vec3.atCenterOf(this.worldPosition);
        Entity aircraft = ServicePipeDock.nearestAircraft(level, center);
        this.dockAircraftId = aircraft == null ? -1 : aircraft.getId();
        this.dockMachine = ServicePipeDock.nearestMachine(level, this.worldPosition);
        this.dockSource = ServicePipeBranch.source(level, this.worldPosition);
        this.dockTarget = aircraft != null
                ? aircraft.getBoundingBox().getCenter()
                : (this.dockMachine == null ? null
                        : center.add(center.subtract(Vec3.atCenterOf(this.dockMachine))));
        this.dockStamp = level.getGameTime();
    }

    /** 缓存是否超过 {@link #REFRESH_TICKS}；渲染端每帧查，保证放置后的第一帧也有接管。 */
    public boolean dockStale() {
        return this.level != null && this.level.getGameTime() - this.dockStamp >= REFRESH_TICKS;
    }

    @Nullable
    public BlockPos dockMachine() {
        return this.dockMachine;
    }

    /** 网络接的功能方块位置；{@code null} 表示这条管道没接到任何机器。 */
    @Nullable
    public BlockPos dockSource() {
        return this.dockSource;
    }

    @Nullable
    public Entity dockAircraft() {
        return this.level != null && this.dockAircraftId >= 0
                ? this.level.getEntity(this.dockAircraftId) : null;
    }
}
