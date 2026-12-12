package chinese.steel.com.command;

import chinese.steel.com.block.entity.RamMk49BlockEntity;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * {@code /ram confirm <pos>}：手动模式下批准 RAM Mk 49 发射。
 *
 * <p>聊天栏提示里带一个可点击的 {@code [允许发射]}，点击即执行本命令
 * （{@code ClickEvent.Action.RUN_COMMAND}），无需玩家手动打字。
 *
 * <p>不做 OP 限制：装置属于任何玩家，授权只对自己的阵地有意义；
 * 唯一的约束是玩家必须在装置附近（128 格内），避免远程越权点火。
 */
public final class RamMk49Command {

    private static final double MAX_CONFIRM_DISTANCE = 128.0D;

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) ->
                dispatcher.register(Commands.literal("ram")
                        .then(Commands.literal("confirm")
                                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                        .executes(ctx -> confirm(ctx.getSource(),
                                                BlockPosArgument.getLoadedBlockPos(ctx, "pos")))))));
    }

    private static int confirm(CommandSourceStack source, BlockPos pos) {
        if (!(source.getLevel().getBlockEntity(pos) instanceof RamMk49BlockEntity launcher)) {
            source.sendFailure(Component.literal("该位置不是 RAM Mk 49 发射装置"));
            return 0;
        }
        ServerPlayer player = source.getPlayer();
        if (player != null && player.distanceToSqr(
                pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D)
                > MAX_CONFIRM_DISTANCE * MAX_CONFIRM_DISTANCE) {
            source.sendFailure(Component.literal("距离 RAM Mk 49 太远，无法授权"));
            return 0;
        }
        launcher.grantConfirm();
        source.sendSuccess(() -> Component.literal("RAM Mk 49 已授权发射（"
                + (RamMk49BlockEntity.CONFIRM_TICKS / 20) + " 秒内有效）"), false);
        return 1;
    }

    private RamMk49Command() {
    }
}
