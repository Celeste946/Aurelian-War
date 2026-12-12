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
 * <b>坦克主炮炮弹</b>：<b>所有坦克通用</b>的主炮消耗品（一发 = 一个物品）。
 *
 * <p>刻意做成普通堆叠物品而不是带耐久的一次性弹药箱：主炮是「按发消耗」的，
 * 备弹数 = 弹药架里这类物品的总数量，HUD 与容器读的是同一份数据，
 * 不存在「GUI 一套、实际打另一套」。
 *
 * <p>装填方式：驾驶坦克时按补给键打开弹药架，把炮弹拖进去。
 */
public class TankShellItem extends Item {

    public TankShellItem(Properties properties) {
        super(properties);
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level,
                                List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable(
                        "item.chinas-heavy-duty-steel-vehicles.tank_shell.desc")
                .withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable(
                        "item.chinas-heavy-duty-steel-vehicles.tank_shell.hint")
                .withStyle(ChatFormatting.DARK_GRAY));
    }
}
