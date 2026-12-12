package chinese.steel.com.item;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.function.BiFunction;

/**
 * 航空器召唤物品（AH-64 / B-2 共用）：右键方块生成一台载具。
 *
 * <p>机头朝向 = 玩家朝向（模型 −Z 为机头，与原版 yaw 约定一致）。
 * 生成高度 +0.05 格，避免与地面方块共面导致首 tick 卡进地里。
 */
public class AircraftSpawnItem extends Item {

    private final EntityType<?> type;
    private final BiFunction<EntityType<?>, Level, Entity> factory;
    private final List<String> lines;

    public AircraftSpawnItem(Properties properties, EntityType<?> type,
                             BiFunction<EntityType<?>, Level, Entity> factory,
                             List<String> lines) {
        super(properties);
        this.type = type;
        this.factory = factory;
        this.lines = lines;
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        Player player = context.getPlayer();
        BlockPos pos = context.getClickedPos().relative(context.getClickedFace());
        Entity entity = this.factory.apply(this.type, level);
        if (entity == null) {
            return InteractionResult.FAIL;
        }
        float yaw = player != null ? player.getYRot() : 0.0F;
        entity.moveTo(pos.getX() + 0.5D, pos.getY() + 0.05D, pos.getZ() + 0.5D, yaw, 0.0F);
        level.addFreshEntity(entity);
        level.playSound(null, pos, SoundEvents.IRON_TRAPDOOR_CLOSE,
                SoundSource.BLOCKS, 1.0F, 0.6F);
        if (player != null && !player.getAbilities().instabuild) {
            context.getItemInHand().shrink(1);
        }
        return InteractionResult.CONSUME;
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip,
                                TooltipFlag flag) {
        for (String line : this.lines) {
            tooltip.add(Component.literal(line));
        }
    }
}
