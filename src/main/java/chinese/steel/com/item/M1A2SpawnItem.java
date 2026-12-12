package chinese.steel.com.item;

import chinese.steel.com.entity.tank.M1A2Entity;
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
 * M1A2 坦克召唤物品：右键方块生成一台 {@link M1A2Entity}。
 *
 * <p>车头朝向 = 玩家朝向（模型 −Z 为车头，与实体 yaw 的原版约定一致）。
 */
public class M1A2SpawnItem extends Item {

    public M1A2SpawnItem(Properties properties) {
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

        M1A2Entity tank = IcbmRegistry.M1A2.create(level);
        if (tank == null) {
            return InteractionResult.FAIL;
        }
        float yaw = player != null ? player.getYRot() : 0.0F;
        tank.placeAt(pos, yaw);
        if (player != null) {
            tank.setOwnerUuid(player.getUUID());
        }
        level.addFreshEntity(tank);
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
        tooltip.add(Component.literal("右键方块放置，右键载具上车"));
        tooltip.add(Component.literal("W/S 油门  A/D 差速转向  Shift 下车"));
        tooltip.add(Component.literal("鼠标 炮塔/火炮瞄准  左键 主炮开火"));
    }
}
