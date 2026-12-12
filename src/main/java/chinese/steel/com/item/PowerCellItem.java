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
 * 储能电池：10 000 FE / 节。damage = 已放出的电量，满电 = damage 0。
 */
public class PowerCellItem extends Item {

    public static final int CAPACITY = 10_000;

    public PowerCellItem(Properties properties) {
        super(properties.durability(CAPACITY));
    }

    public static int getEnergy(ItemStack stack) {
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
        int moved = Math.min(Math.max(amount, 0), getEnergy(stack));
        if (moved > 0) {
            stack.setDamageValue(stack.getDamageValue() + moved);
        }
        return moved;
    }

    @Override
    public boolean isBarVisible(ItemStack stack) {
        return getEnergy(stack) < CAPACITY;
    }

    @Override
    public int getBarColor(ItemStack stack) {
        return 0x6FD7E6;
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip,
                                TooltipFlag flag) {
        tooltip.add(Component.translatable("item.chinas-heavy-duty-steel-vehicles.power_cell.desc",
                getEnergy(stack), CAPACITY).withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable("item.chinas-heavy-duty-steel-vehicles.power_cell.hint")
                .withStyle(ChatFormatting.DARK_GRAY));
    }
}
