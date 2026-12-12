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
 * <b>20mm 机炮炮弹箱</b>：F-14 的 M61A1 弹药，一个箱子装 {@value #ROUNDS_PER_BOX} 发。
 *
 * <h2>为什么用耐久值表示剩余弹数</h2>
 * 机炮弹是按「发」连续消耗的，而箱子必须能部分使用、能在 GUI 里看到进度。
 * 用原版耐久条（{@code damage = 已打出的发数}）不需要自定义 NBT、不需要
 * 自绘进度条，箱子的耐久条就是弹药余量条。
 *
 * <p>F-14 的 660 发 = 6 箱 × 110 发，正好与弹药舱的 6 个机炮槽位对齐。
 */
public class CannonAmmoItem extends Item {

    /** 单个箱子装的发数（660 / 6 = 110）。 */
    public static final int ROUNDS_PER_BOX = 110;

    public CannonAmmoItem(Properties properties) {
        super(properties);
    }

    /** 这箱还剩几发（非本物品返回 0）。 */
    public static int roundsLeft(ItemStack stack) {
        if (!(stack.getItem() instanceof CannonAmmoItem)) {
            return 0;
        }
        return Math.max(0, stack.getMaxDamage() - stack.getDamageValue());
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level,
                                List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable(
                        "item.chinas-heavy-duty-steel-vehicles.cannon_ammo.desc",
                        roundsLeft(stack))
                .withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable(
                        "item.chinas-heavy-duty-steel-vehicles.ammo.hint")
                .withStyle(ChatFormatting.DARK_GRAY));
    }
}
