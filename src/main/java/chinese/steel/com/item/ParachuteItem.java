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
 * <b>降落伞物品</b>：飞机的机载应急装备。
 *
 * <p>本身没有右键功能 —— 它只作为「飞机里有伞」的凭证存在：
 * 装入 J-20 / F-14 的弹药舱（或带在身上），空中离机时由
 * {@code ParachuteEntity#deploy} 检查并自动开伞。
 *
 * <p>与弹药不同，<b>开伞不消耗物品</b>：伞是重复使用的装备，
 * 一架飞机装一格伞就能让飞行员反复跳伞，不需要每次跳前重新装填。
 */
public class ParachuteItem extends Item {

    public ParachuteItem(Properties properties) {
        super(properties);
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level,
                                List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable(
                        "item.chinas-heavy-duty-steel-vehicles.parachute.desc")
                .withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable(
                        "item.chinas-heavy-duty-steel-vehicles.parachute.hint")
                .withStyle(ChatFormatting.DARK_GRAY));
    }
}
