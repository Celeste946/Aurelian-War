package chinese.steel.com.api;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * 相邻存储查找：把「燃料/电力传输接口」落到方块实体上。
 *
 * <p>示例：燃油泵每 20 tick 调 {@link #fuel} 扫描六向邻居，
 * 只向储量比例更低的相邻油箱推送，避免两台泵互相来回抽。
 */
public final class StorageLookup {

    public static FuelStorage fuel(Level level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        return be instanceof FuelStorage storage ? storage : null;
    }

    public static FuelStorage fuel(Level level, BlockPos pos, Direction side) {
        return fuel(level, pos.relative(side));
    }

    public static EnergyStorage energy(Level level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        return be instanceof EnergyStorage storage ? storage : null;
    }

    public static EnergyStorage energy(Level level, BlockPos pos, Direction side) {
        return energy(level, pos.relative(side));
    }

    private StorageLookup() {
    }
}
