package chinese.steel.com.item;

import chinese.steel.com.entity.IcbmMissileEntity;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 洲际导弹弹体物品（装填进发射车的那一发）。
 *
 * <h2>为什么用「物品」表达型号</h2>
 * 发射车不再内置固定型号：玩家把<b>哪一种导弹物品</b>放进弹位，车就打哪一种。
 * 型号识别完全靠物品本身（{@link Kind}），不依赖 NBT、不需要玩家在菜单里选，
 * 也不会出现「界面选了什么 / 实际打出什么」不一致的问题 —— 弹位上摆的就是要打的那发。
 *
 * <p>同一发物品只对应一发导弹：发射时 {@code shrink(1)}，弹位空了就不能发射。
 */
public class MissileItem extends Item {

    /** 支持的弹体型号。{@code modelId} 直接映射到 {@link IcbmMissileEntity} 的同步字段。 */
    public enum Kind {
        /** 现役两级洲际导弹（带可分离助推器）。 */
        ICBM("icbm", IcbmMissileEntity.MODEL_ICBM, false),
        /** 法塔赫高超音速导弹（单级、无助推器）。 */
        FATTAH("fattah", IcbmMissileEntity.MODEL_FATTAH, true);

        private final String id;
        private final int modelId;
        private final boolean hypersonic;

        Kind(String id, int modelId, boolean hypersonic) {
            this.id = id;
            this.modelId = modelId;
            this.hypersonic = hypersonic;
        }

        public String id() {
            return this.id;
        }

        public int modelId() {
            return this.modelId;
        }

        public boolean hypersonic() {
            return this.hypersonic;
        }
    }

    private final Kind kind;

    public MissileItem(Properties properties, Kind kind) {
        super(properties);
        this.kind = kind;
    }

    public Kind kind() {
        return this.kind;
    }

    /** 反查：任意物品栈 → 型号；不是导弹物品则返回 null（弹位据此判断「放不进去」）。 */
    @Nullable
    public static Kind kindOf(ItemStack stack) {
        return stack.getItem() instanceof MissileItem missile ? missile.kind() : null;
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level,
                                List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("item.chinas-heavy-duty-steel-vehicles.missile."
                + this.kind.id() + ".desc").withStyle(ChatFormatting.GRAY));
        tooltip.add(Component.translatable("item.chinas-heavy-duty-steel-vehicles.missile.hint")
                .withStyle(ChatFormatting.DARK_GRAY));
    }
}
