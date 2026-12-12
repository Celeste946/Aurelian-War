package chinese.steel.com.item;

import chinese.steel.com.entity.Type1130Entity;
import chinese.steel.com.registry.IcbmRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * Type 1130 近防炮的放置物品。
 *
 * <p>右键方块生成一台 {@link Type1130Entity}，炮塔朝向 = 玩家朝向
 * （模型 −Z 是炮口方向，与实体 yaw 的原版约定一致）。
 * 放置后自动索敌开火，无需额外操作。
 */
public class Type1130Item extends Item {

    public Type1130Item(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        Player player = context.getPlayer();
        BlockPos pos = context.getClickedPos().relative(context.getClickedFace());

        Type1130Entity gun = IcbmRegistry.TYPE1130.create(level);
        if (gun == null) {
            return InteractionResult.FAIL;
        }
        float yaw = player != null ? player.getYRot() : 0.0F;
        // 生成高度 +0.05 格（与 AircraftSpawnItem / TelSpawnItem 一致）：
        // 避免与地面方块共面导致首 tick 卡进地里
        gun.moveTo(pos.getX() + 0.5D, pos.getY() + 0.05D, pos.getZ() + 0.5D, yaw, 0.0F);
        level.addFreshEntity(gun);
        level.playSound(null, pos, SoundEvents.IRON_TRAPDOOR_CLOSE,
                SoundSource.BLOCKS, 1.0F, 0.75F);

        if (player != null && !player.getAbilities().instabuild) {
            context.getItemInHand().shrink(1);
        }
        return InteractionResult.CONSUME;
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip,
                                TooltipFlag flag) {
        tooltip.add(Component.literal("右键方块放置 · 自动索敌开火"));
        tooltip.add(Component.literal("射程 48 格 · 11 管 30mm · 会过热"));
        tooltip.add(Component.literal("只打敌对生物（僵尸/骷髅/幻翼/恶魂）"));
    }
}
