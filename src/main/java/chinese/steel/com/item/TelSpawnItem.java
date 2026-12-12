package chinese.steel.com.item;

import chinese.steel.com.entity.TelLauncherEntity;
import chinese.steel.com.registry.IcbmRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * 洲际导弹发射车召唤物品：右键方块生成一台 {@link TelLauncherEntity}。
 *
 * <p>车头朝向 = 玩家朝向（模型 −Z 为车头，与实体 yaw 的原版约定一致）。
 * 生成位置抬升 0.05 格，避免与地面方块共面导致首 tick 卡进地里。
 */
public class TelSpawnItem extends Item {

    public TelSpawnItem(Properties properties) {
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

        TelLauncherEntity tel = IcbmRegistry.TEL.create(level);
        if (tel == null) {
            return InteractionResult.FAIL;
        }
        float yaw = player != null ? player.getYRot() : 0.0F;
        tel.moveTo(pos.getX() + 0.5D, pos.getY() + 0.05D, pos.getZ() + 0.5D, yaw, 0.0F);
        if (player != null) {
            tel.setOwnerUuid(player.getUUID());
        }
        level.addFreshEntity(tel);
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
        tooltip.add(Component.literal("W/S 油门  A/D 转向  Shift 下车"));
        tooltip.add(Component.literal("V 起竖  B 锁定目标  左键 发射"));
        tooltip.add(Component.literal("右键 跟随导弹镜头（再按退出）"));
    }
}
