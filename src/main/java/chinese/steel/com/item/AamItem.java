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
 * <b>空空导弹弹体物品</b>：J-20 / F-14 的机载弹药舱装填物。
 *
 * <p>一发物品 = 一发导弹。装进弹药舱后由机型的发射逻辑决定性能常数
 * （速度 / 转率 / 寿命仍由各机型的发射方法持有），物品只负责「型号」——
 * 与 {@link MissileItem}（发射车用的洲际弹体）同一设计：弹位上摆的是什么，
 * 打出去的就是什么，不存在「界面选了什么 / 实际打了什么」不一致。
 */
public class AamItem extends Item {

    private final AmmoKind kind;

    public AamItem(Properties properties, AmmoKind kind) {
        super(properties);
        this.kind = kind;
    }

    public AmmoKind kind() {
        return this.kind;
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level,
                                List<Component> tooltip, TooltipFlag flag) {
        AmmoKind k = this.kind;
        tooltip.add(Component.translatable(
                        "item.chinas-heavy-duty-steel-vehicles.aam."
                                + k.name().toLowerCase(java.util.Locale.ROOT) + ".desc")
                .withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable(
                        "item.chinas-heavy-duty-steel-vehicles.ammo.hint")
                .withStyle(ChatFormatting.DARK_GRAY));
    }
}
