package chinese.steel.com.registry;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.block.entity.PowerSupplyBlockEntity;
import chinese.steel.com.block.entity.RamMk49BlockEntity;
import chinese.steel.com.block.entity.RefineryBlockEntity;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder;
import net.minecraft.world.level.block.entity.BlockEntityType;

/** 方块实体类型注册。方块本身在 {@link ModBlocks} 里先注册。 */
public final class ModBlockEntities {

    public static final BlockEntityType<PowerSupplyBlockEntity> POWER_SUPPLY = Registry.register(
            BuiltInRegistries.BLOCK_ENTITY_TYPE,
            IcbmMod.id("power_supply"),
            FabricBlockEntityTypeBuilder.create(PowerSupplyBlockEntity::new, ModBlocks.POWER_SUPPLY).build());

    public static final BlockEntityType<RefineryBlockEntity> REFINERY = Registry.register(
            BuiltInRegistries.BLOCK_ENTITY_TYPE,
            IcbmMod.id("refinery"),
            FabricBlockEntityTypeBuilder.create(RefineryBlockEntity::new, ModBlocks.REFINERY).build());

    /** RAM Mk 49：21 槽弹药容器 + 索敌/发射（渲染走 IcbmMesh，无 GeckoLib 依赖）。 */
    public static final BlockEntityType<RamMk49BlockEntity> RAM_MK49 = Registry.register(
            BuiltInRegistries.BLOCK_ENTITY_TYPE,
            IcbmMod.id("ram_mk49"),
            FabricBlockEntityTypeBuilder.create(RamMk49BlockEntity::new, ModBlocks.RAM_MK49).build());

    public static void register() {
    }

    private ModBlockEntities() {
    }
}
