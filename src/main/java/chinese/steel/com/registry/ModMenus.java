package chinese.steel.com.registry;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.menu.MachineMenu;
import chinese.steel.com.menu.RamMk49Menu;
import chinese.steel.com.menu.RefineryMenu;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerType;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.MenuType;

/** 容器菜单类型：燃油/电力补给共用 {@link MachineMenu}，提炼机单独一个。 */
public final class ModMenus {

    public static final MenuType<MachineMenu> MACHINE = Registry.register(
            BuiltInRegistries.MENU,
            IcbmMod.id("machine"),
            new ExtendedScreenHandlerType<>(MachineMenu::new));

    public static final MenuType<RefineryMenu> REFINERY = Registry.register(
            BuiltInRegistries.MENU,
            IcbmMod.id("refinery"),
            new ExtendedScreenHandlerType<>(RefineryMenu::new));

    /** RAM Mk 49 弹药 / 模式界面。 */
    public static final MenuType<RamMk49Menu> RAM_MK49 = Registry.register(
            BuiltInRegistries.MENU,
            IcbmMod.id("ram_mk49"),
            new ExtendedScreenHandlerType<>(RamMk49Menu::new));

    public static void register() {
    }

    private ModMenus() {
    }
}
