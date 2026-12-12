package chinese.steel.com.block;

import chinese.steel.com.block.entity.ServicePipeBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

/**
 * 服务管道方块：八边形<b>空心</b>直管 + 两端法兰（各 8 颗螺栓）+ 中部视液玻璃段（4 根护杆）。
 *
 * <p>模型来自 Blockbench 工程 {@code service_pipe.bbmodel}（97 个元素 / 562 个面 / 6 张 128×128 贴图），
 * 游戏内拆成四份：
 * <ul>
 *   <li>{@code service_pipe.json}：<b>不透明部分</b>（钢壳 / 法兰 / 内壁 / 贴花），78 元素，
 *       走 {@code RenderType.cutout()} —— 贴花有 alpha 0 的背景，solid 会糊成黑块；</li>
 *   <li>{@code service_pipe_fuel.json}（连续油柱）、{@code service_pipe_pulse.json}（单个脉冲）、
 *       {@code service_pipe_glass.json}（玻璃），共 11 元素，由 {@code ServicePipeRenderer}
 *       每帧按「脉冲 → 油柱 → 玻璃」从内到外画。</li>
 * </ul>
 *
 * <p>拆层的原因：不透明部分要<b>写深度</b>才能挡住管内的油柱（脉冲藏在法兰/钢壳里，
 * 只在视液窗露出）；玻璃与油必须半透明且不写深度，否则先画的油会把后画的脉冲挡掉。
 *
 * <h2>自动对接（放置时）</h2>
 * 放置时用 {@link ServicePipeDock} 找最近的飞机 / 功能方块，把 {@code FACING} 定成
 * 「+Z 端指向飞机、-Z 端朝功能方块」；现场没有目标时回落到玩家朝向，放置手感不变。
 * 之后每秒再评估一次（{@link #getTicker}），飞机滑行换边时管道跟着转向。
 *
 * <p>仅作装饰/走线；真正把泵和飞机连起来的软管由 {@code ServiceRenderer} 画。
 */
public class ServicePipeBlock extends Block implements EntityBlock {

    public static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;

    /**
     * 管体外轮廓：模型 x/y 各占 4.55–11.45（法兰外接八边形，宽 6.9），Z 贯通整格。
     * 截面是正方形且只按 90° 步进旋转，所以一个不旋转的 AABB 对四个朝向都成立。
     */
    private static final VoxelShape SHAPE =
            Block.box(4.55D, 4.55D, 0.0D, 11.45D, 11.45D, 16.0D);

    public ServicePipeBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    /**
     * 自动朝向：优先让 +Z 端对准最近的飞机，其次背离最近的功能方块。
     *
     * <p>永远返回合法状态 —— 目标是 {@code null}（无飞机也无功能方块）时用玩家朝向，
     * 所以「随便找块地方放管道」的老交互完全不变。
     */
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Direction fallback = context.getHorizontalDirection().getOpposite();
        Direction facing = ServicePipeDock.facingTo(context.getLevel(), context.getClickedPos());
        return this.defaultBlockState().setValue(FACING, facing != null ? facing : fallback);
    }

    @Override
    public BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    public BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(FACING)));
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPE;
    }

    @Override
    public VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos,
                                        CollisionContext context) {
        return SHAPE;
    }

    /** 空方块实体：只作为 {@code ServicePipeRenderer} 的渲染载体 + 每秒重算朝向。 */
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new ServicePipeBlockEntity(pos, state);
    }

    /**
     * 每秒评估一次朝向（飞机滑行、功能方块拆除/新建都可能改变主导轴）。
     *
     * <p>这里刻意不比较 {@code BlockEntityType} 而直接 {@code instanceof}：
     * {@code getTicker} 在方块注册阶段就可能被调用，引用 {@code ModBlockEntities}
     * 会提前触发它的类初始化，可能撞上注册表已冻结的窗口。
     */
    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state,
                                                                 BlockEntityType<T> type) {
        return (lvl, pos, st, be) -> {
            if (be instanceof ServicePipeBlockEntity pipe) {
                pipe.tick();
            }
        };
    }
}
