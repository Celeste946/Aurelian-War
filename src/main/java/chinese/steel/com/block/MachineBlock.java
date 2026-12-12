package chinese.steel.com.block;

import chinese.steel.com.block.entity.FuelPumpBlockEntity;
import chinese.steel.com.block.entity.PowerSupplyBlockEntity;
import chinese.steel.com.menu.MachineMenu;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.Container;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.BlockHitResult;

/**
 * 功能方块基类：水平朝向 + 0–4 档储量状态。
 *
 * <p>为什么用 {@code level} 而不是把储量写进模型：blockstate 是原版同步的一部分，
 * 客户端换档时只收一个 5 bit 的状态，不需要每 tick 发 BlockEntity 包；
 * 储量数值仍走 {@link BlockEntity#getUpdateTag()}，用于 tooltip / 比较器读数。
 */
public abstract class MachineBlock extends Block implements EntityBlock {

    public static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;
    public static final IntegerProperty LEVEL = IntegerProperty.create("level", 0, 4);

    protected MachineBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any()
                .setValue(FACING, Direction.NORTH)
                .setValue(LEVEL, 0));
    }

    /** 0 = 空，1–4 = 25% 一档（>0 至少为 1）。 */
    public static int levelFor(int value, int capacity) {
        if (value <= 0 || capacity <= 0) {
            return 0;
        }
        int level = (int) Math.ceil(4.0 * value / capacity);
        return Math.max(1, Math.min(4, level));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, LEVEL);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return this.defaultBlockState()
                .setValue(FACING, context.getHorizontalDirection().getOpposite());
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
    public boolean hasAnalogOutputSignal(BlockState state) {
        return true;
    }

    @Override
    public int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof FuelPumpBlockEntity pump) {
            return Math.round(15.0F * pump.getFuel() / pump.getCapacity());
        }
        if (be instanceof PowerSupplyBlockEntity power) {
            return Math.round(15.0F * power.getEnergy() / power.getCapacity());
        }
        return 0;
    }

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player,
                                 InteractionHand hand, BlockHitResult hit) {
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) {
            return InteractionResult.PASS;
        }
        // 潜行右键保留“手持物品快速加注/回抽”，普通右键打开补给界面
        if (player.isShiftKeyDown()) {
            if (be instanceof FuelPumpBlockEntity pump) {
                return pump.interact(player, hand);
            }
            if (be instanceof PowerSupplyBlockEntity power) {
                return power.interact(player, hand);
            }
            return InteractionResult.PASS;
        }
        if (be instanceof FuelPumpBlockEntity || be instanceof PowerSupplyBlockEntity) {
            player.openMenu(new MachineMenu.Provider(pos, be instanceof FuelPumpBlockEntity));
            return InteractionResult.CONSUME;
        }
        return InteractionResult.PASS;
    }

    /**
     * <b>破块掉落容器内容</b>：燃油泵里的燃油罐、供电方块里的储能电池原先会随方块
     * 一起蒸发（战利品表只管方块本体，不管 {@code Container} 里的东西）。
     *
     * <p>客户端判断是防御性写法：1.20.1 的 {@code LevelChunk#setBlockState} 只在
     * 服务端调 {@code onRemove}（客户端分支只做 {@code removeBlockEntity}），所以这里
     * 本就不会被客户端走到；保留它是因为 {@code Containers.dropContents} 内部没有
     * 端判断，任何未来从客户端路径调用都会生成永不消失的幽灵掉落物。
     */
    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState,
                         boolean moved) {
        if (!level.isClientSide && !state.is(newState.getBlock())
                && level.getBlockEntity(pos) instanceof Container container) {
            Containers.dropContents(level, pos, container);
        }
        super.onRemove(state, level, pos, newState, moved);
    }
}
