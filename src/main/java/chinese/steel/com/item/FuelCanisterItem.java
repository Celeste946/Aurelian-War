package chinese.steel.com.item;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 航空燃油罐：1000 mB / 罐。用耐久条表现油量（damage = 已用掉的油）。
 *
 * <p>新建物品默认 damage=0，即「满油」。这样合成产物直接是可用的满罐，
 * 不需要在配方 JSON 里写 NBT（1.20.1 的配方结果不支持 NBT）。
 */
public class FuelCanisterItem extends Item {

    public static final int CAPACITY = 1000;

    public FuelCanisterItem(Properties properties) {
        super(properties.durability(CAPACITY));
    }

    public static int getFuel(ItemStack stack) {
        return stack.isDamageableItem() ? stack.getMaxDamage() - stack.getDamageValue() : 0;
    }

    public static int insert(ItemStack stack, int amount) {
        int moved = Math.min(Math.max(amount, 0), stack.getDamageValue());
        if (moved > 0) {
            stack.setDamageValue(stack.getDamageValue() - moved);
        }
        return moved;
    }

    public static int extract(ItemStack stack, int amount) {
        int moved = Math.min(Math.max(amount, 0), getFuel(stack));
        if (moved > 0) {
            stack.setDamageValue(stack.getDamageValue() + moved);
        }
        return moved;
    }

    @Override
    public boolean isBarVisible(ItemStack stack) {
        return getFuel(stack) < CAPACITY;
    }

    @Override
    public int getBarColor(ItemStack stack) {
        return 0xC8622A;
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip,
                                TooltipFlag flag) {
        tooltip.add(Component.translatable("item.chinas-heavy-duty-steel-vehicles.aviation_fuel_canister.desc",
                getFuel(stack), CAPACITY).withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable("item.chinas-heavy-duty-steel-vehicles.aviation_fuel_canister.hint")
                .withStyle(ChatFormatting.DARK_GRAY));
    }
}
