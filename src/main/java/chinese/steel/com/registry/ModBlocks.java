package chinese.steel.com.registry;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.block.MachineBlock;
import chinese.steel.com.block.PowerSupplyBlock;
import chinese.steel.com.block.RamMk49Block;
import chinese.steel.com.block.RefineryBlock;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;

import java.util.function.Supplier;

/**
 * 方块注册：2 种矿物 × 石头/深板岩 + 功能方块（供电 / 提炼 / 防空发射装置）。
 *
 * 注册顺序必须是「先 BLOCK 后 ITEM」：BlockItem 构造时要拿 block 的注册名。所有方块同时注册 BlockItem，创造栏直接接受 Block（ItemLike）。
 */
public final class ModBlocks {

    // ---- 矿物 ----
    public static final Block TITANIUM_ORE = register("titanium_ore",
            () -> new Block(oreProperties(MapColor.STONE, 3.0F, 3.0F, SoundType.STONE)));
    public static final Block DEEPSLATE_TITANIUM_ORE = register("deepslate_titanium_ore",
            () -> new Block(oreProperties(MapColor.DEEPSLATE, 4.5F, 3.0F, SoundType.DEEPSLATE)));
    public static final Block TUNGSTEN_ORE = register("tungsten_ore",
            () -> new Block(oreProperties(MapColor.STONE, 4.0F, 3.0F, SoundType.STONE)));
    public static final Block DEEPSLATE_TUNGSTEN_ORE = register("deepslate_tungsten_ore",
            () -> new Block(oreProperties(MapColor.DEEPSLATE, 5.5F, 3.0F, SoundType.DEEPSLATE)));

    // ---- 功能方块 ----
    /** 电力供应方块：100 000 FE，可给电池充/放电，并向相邻储能推送。 */
    public static final Block POWER_SUPPLY = register("power_supply",
            () -> new PowerSupplyBlock(machineProperties(true)));
    /** 航空燃油提炼机：煤 + 岩浆桶 → 满罐燃油。 */
    public static final Block REFINERY = register("refinery",
            () -> new RefineryBlock(machineProperties(false)));

    /**
     * RAM Mk 49 二十一联装防空导弹发射装置。
     *
     * 渲染走 {@code RamMk49Renderer}（IcbmMesh 网格直绘，2026-12-13 起项目已完全剥离 GeckoLib）；右键打开 21 槽弹药 / 模式界面。
     */
    public static final Block RAM_MK49 = register("ram_mk49",
            () -> new RamMk49Block(BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL)
                    .strength(4.0F, 8.0F)
                    .requiresCorrectToolForDrops()
                    .sound(SoundType.METAL)
                    // 模型（含 21 管与抬起的炮口）超出 1 格：不允许相邻方块按整格剔除面
                    .noOcclusion()));

    private static BlockBehaviour.Properties oreProperties(MapColor color, float hardness,
                                                           float resistance, SoundType sound) {
        return BlockBehaviour.Properties.of()
                .mapColor(color)
                .strength(hardness, resistance)
                .requiresCorrectToolForDrops()
                .sound(sound);
    }

    private static BlockBehaviour.Properties machineProperties(boolean lit) {
        BlockBehaviour.Properties properties = BlockBehaviour.Properties.of()
                .mapColor(MapColor.METAL)
                .strength(4.0F, 6.0F)
                .requiresCorrectToolForDrops()
                .sound(SoundType.METAL)
                // 模型只占 2..14，不能让相邻方块按整格实心剔除面
                .noOcclusion();
        if (lit) {
            properties = properties.lightLevel(state -> state.getValue(MachineBlock.LEVEL) > 0 ? 6 : 0);
        }
        return properties;
    }

    private static <T extends Block> T register(String name, Supplier<T> factory) {
        T block = Registry.register(BuiltInRegistries.BLOCK, IcbmMod.id(name), factory.get());
        Registry.register(BuiltInRegistries.ITEM, IcbmMod.id(name),
                new BlockItem(block, new Item.Properties()));
        return block;
    }

    /** 显式触发类初始化（静态字段在类加载时完成注册）。 */
    public static void register() {
    }

    private ModBlocks() {
    }
}
