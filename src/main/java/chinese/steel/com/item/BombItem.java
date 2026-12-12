package chinese.steel.com.item;

import chinese.steel.com.entity.GravityBombEntity;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * 航弹物品（GBU-57 / 核航弹）：右键朝视线方向抛出，落地即按弹种引爆。
 *
 * <p>抛出点是眼位 + 视线 1.4 格，初速只有 0.30 格/tick —— 近距离投掷不会立刻炸到脚边，
 * 但也不会像雪球一样飞很远：它本质上是一颗<b>自由落体炸弹</b>，
 * {@link GravityBombEntity} 会在出生后 8 tick 内忽略投放者，避免自伤判定过早。
 *
 * <p>物品与实体是两层：物品负责「手里那一颗」，实体负责弹道与爆炸；
 * 弹种（常规 / 核）在创建实体时写入同步字段，渲染与威力都由它决定。
 */
public class BombItem extends Item {

    private final int bombType;
    private final List<String> lines;
    private final int cooldown;

    public BombItem(Properties properties, int bombType, int cooldown, List<String> lines) {
        super(properties);
        this.bombType = bombType;
        this.cooldown = cooldown;
        this.lines = lines;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!level.isClientSide) {
            Vec3 look = player.getLookAngle();
            Vec3 spawn = player.getEyePosition().add(look.scale(1.4D)).add(0.0D, -0.15D, 0.0D);
            GravityBombEntity bomb = new GravityBombEntity(level, player, spawn,
                    look.scale(0.30D), this.bombType);
            level.addFreshEntity(bomb);
            level.playSound(null, player.getX(), player.getY(), player.getZ(),
                    SoundEvents.SNOWBALL_THROW, SoundSource.NEUTRAL, 0.9F,
                    this.bombType == GravityBombEntity.TYPE_NUKE ? 0.45F : 0.65F);
            if (!player.getAbilities().instabuild) {
                stack.shrink(1);
            }
            player.getCooldowns().addCooldown(this, this.cooldown);
            // 统计只在服务端记，客户端调用会多打一条无意义的包
            player.awardStat(Stats.ITEM_USED.get(this));
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> tooltip,
                                TooltipFlag flag) {
        for (String line : this.lines) {
            tooltip.add(Component.literal(line));
        }
    }
}
