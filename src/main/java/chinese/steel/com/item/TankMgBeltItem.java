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
 * <b>12.7mm 机枪弹链</b>：一条弹链 {@value #ROUNDS_PER_BELT} 发。
 *
 * <h2>为什么用耐久值表示剩余发数</h2>
 * 与 {@link CannonAmmoItem} 同一做法：机枪弹按发连续消耗，弹链必须能部分使用、
 * 能在容器里直接看到进度 —— 原版耐久条就是余量条，不需要自定义 NBT，
 * 也不需要自绘进度条。
 *
 * <p>坦克的机枪备弹 = 弹药架里所有弹链的剩余发数之和（一条打空后自动换下一条）。
 */
public class TankMgBeltItem extends Item {

    /** 单条弹链的发数：1200 发 = 6 条。 */
    public static final int ROUNDS_PER_BELT = 200;

    public TankMgBeltItem(Properties properties) {
        super(properties);
    }

    /** 这条弹链还剩几发（非本物品返回 0）。 */
    public static int roundsLeft(ItemStack stack) {
        if (!(stack.getItem() instanceof TankMgBeltItem)) {
            return 0;
        }
        return Math.max(0, stack.getMaxDamage() - stack.getDamageValue());
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level,
                                List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable(
                        "item.chinas-heavy-duty-steel-vehicles.tank_mg_belt.desc",
                        roundsLeft(stack))
                .withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable(
                        "item.chinas-heavy-duty-steel-vehicles.tank_mg_belt.hint")
                .withStyle(ChatFormatting.DARK_GRAY));
    }
}
