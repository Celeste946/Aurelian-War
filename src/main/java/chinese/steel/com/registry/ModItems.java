package chinese.steel.com.registry;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.item.FuelCanisterItem;
import chinese.steel.com.item.PowerCellItem;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;

/** 新增物品：2 种原矿、1 种锭、燃油罐与电池。 */
public final class ModItems {

    /** 钛原矿：高炉 → 钛合金锭，也可与钢/石英配成钛合金配料。 */
    public static final Item RAW_TITANIUM = register("raw_titanium", new Item.Properties());
    /** 钨原矿：高炉 → 钨锭。 */
    public static final Item RAW_TUNGSTEN = register("raw_tungsten", new Item.Properties());
    /** 钨锭：供电方块的电极与高射速炮管。 */
    public static final Item TUNGSTEN_INGOT = register("tungsten_ingot", new Item.Properties());
    /** 航空燃油罐：1000 mB，耐久条即油量。 */
    public static final Item FUEL_CANISTER = register("aviation_fuel_canister",
            new FuelCanisterItem(new Item.Properties()));
    /** 储能电池：10 000 FE，耐久条即电量。 */
    public static final Item POWER_CELL = register("power_cell",
            new PowerCellItem(new Item.Properties()));
    /** RAM 防空导弹：RAM Mk 49 发射装置的弹药，每槽一发。 */
    public static final Item RAM_MISSILE = register("ram_missile",
            new Item(new Item.Properties().stacksTo(1)));

    private static Item register(String name, Item.Properties properties) {
        return Registry.register(BuiltInRegistries.ITEM, IcbmMod.id(name), new Item(properties));
    }

    private static Item register(String name, Item item) {
        return Registry.register(BuiltInRegistries.ITEM, IcbmMod.id(name), item);
    }

    public static void register() {
    }

    private ModItems() {
    }
}
