package chinese.steel.com.command;

import chinese.steel.com.entity.Mh60Entity;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Locale;

/**
 * {@code /mh60 rope <L|R>}：确认自己沿该舷绳索下滑。
 *
 * 绳索放好后不会自动下人 —— 放绳那一刻服务端会给驾驶员与乘员各发一条聊天栏提示，
 * 点击其中的 {@code [索降]} 即执行本命令（{@code ClickEvent.Action.RUN_COMMAND}），无需手动打字。
 *
 * 不做 OP 限制：这是乘员对自己座位的操作。真正的约束全部在 {@code Mh60Entity#requestRope} 里
 * （必须在机上、舱内乘员只能走本舷、绳必须已放出、不重复入队），这里只负责把「我在哪台机上」定位出来。
 */
public final class Mh60Command {

    private Mh60Command() {
    }

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) ->
                dispatcher.register(Commands.literal("mh60")
                        .then(Commands.literal("rope")
                                .then(Commands.argument("side", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                List.of("L", "R"), builder))
                                        .executes(ctx -> rope(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "side")))))));
    }

    private static int rope(CommandSourceStack source, String sideText) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        if (!(player.getVehicle() instanceof Mh60Entity heli)) {
            source.sendFailure(Component.literal("你不在 MH-60M 机上"));
            return 0;
        }
        int side = switch (sideText.toUpperCase(Locale.ROOT)) {
            case "L", "LEFT", "左" -> Mh60Entity.SIDE_L;
            case "R", "RIGHT", "右" -> Mh60Entity.SIDE_R;
            default -> -1;
        };
        if (side < 0) {
            source.sendFailure(Component.literal("舷别只能是 L（左）或 R（右）"));
            return 0;
        }
        heli.requestRope(player, side);
        return 1;
    }
}
