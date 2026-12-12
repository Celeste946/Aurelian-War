package chinese.steel.com.command;

import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.ManeuverController;
import chinese.steel.com.entity.ManeuverHost;
import chinese.steel.com.entity.ai.BotPilot;
import chinese.steel.com.entity.ai.flight.FlightStack;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.concurrent.atomic.AtomicReference;

/**
 * {@code /j20 maneuver ...} —— J-20 机动动作触发命令（聊天命令，不占按键）。
 *
 * <p>两级校验，两级反馈：
 * <ol>
 *   <li><b>Brigadier 参数域</b>（{@code IntegerArgumentType.integer(min,max)}）：
 *       负数/文字/超范围由原版给出红字 usage 提示；</li>
 *   <li><b>运行时校验</b>（{@link ManeuverController#start}）：地面、速度不足、
 *       高度不足、动作进行中等，逐条返回具体原因到聊天栏与驾驶员 action bar。</li>
 * </ol>
 *
 * <p>只允许「正在驾驶 J-20 的玩家」触发——服务端校验，防止远程操纵别人的飞机。
 */
public final class J20ManeuverCommand {

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) ->
                dispatcher.register(Commands.literal("j20")
                        .then(Commands.literal("maneuver")
                                .then(Commands.literal("list")
                                        .executes(J20ManeuverCommand::list))
                                .then(Commands.literal("abort")
                                        .executes(J20ManeuverCommand::abort))
                                .then(Commands.literal("climb")
                                        .then(Commands.argument("angle",
                                                        IntegerArgumentType.integer(5, 60))
                                                .executes(ctx -> start(ctx,
                                                        ManeuverController.Action.CLIMB,
                                                        getInt(ctx, "angle"), 0, true))
                                                .then(Commands.argument("ticks",
                                                                IntegerArgumentType.integer(20, 600))
                                                        .executes(ctx -> start(ctx,
                                                                ManeuverController.Action.CLIMB,
                                                                getInt(ctx, "angle"),
                                                                getInt(ctx, "ticks"), true)))))
                                .then(Commands.literal("dive")
                                        .then(Commands.argument("angle",
                                                        IntegerArgumentType.integer(5, 60))
                                                .executes(ctx -> start(ctx,
                                                        ManeuverController.Action.DIVE,
                                                        getInt(ctx, "angle"), 0, true))
                                                .then(Commands.argument("ticks",
                                                                IntegerArgumentType.integer(20, 600))
                                                        .executes(ctx -> start(ctx,
                                                                ManeuverController.Action.DIVE,
                                                                getInt(ctx, "angle"),
                                                                getInt(ctx, "ticks"), true)))))
                                .then(Commands.literal("roll")
                                        .then(Commands.argument("count",
                                                        IntegerArgumentType.integer(1, 10))
                                                .executes(ctx -> start(ctx,
                                                        ManeuverController.Action.ROLL,
                                                        getInt(ctx, "count"), 0, true))))
                                .then(Commands.literal("loop")
                                        .executes(ctx -> start(ctx,
                                                ManeuverController.Action.LOOP, 0, 0, true)))
                                .then(Commands.literal("immelmann")
                                        .executes(ctx -> start(ctx,
                                                ManeuverController.Action.IMMELMANN, 0, 0, true)))
                                .then(Commands.literal("break")
                                        .then(Commands.literal("left")
                                                .executes(ctx -> start(ctx,
                                                        ManeuverController.Action.BREAK, 0, 0, false)))
                                        .then(Commands.literal("right")
                                                .executes(ctx -> start(ctx,
                                                        ManeuverController.Action.BREAK, 0, 0, true))))
                                .then(Commands.literal("orbit")
                                        .then(Commands.argument("bank",
                                                        IntegerArgumentType.integer(15, 60))
                                                .executes(ctx -> start(ctx,
                                                        ManeuverController.Action.ORBIT,
                                                        getInt(ctx, "bank"), 1, true))
                                                .then(Commands.argument("turns",
                                                                IntegerArgumentType.integer(1, 20))
                                                        .executes(ctx -> start(ctx,
                                                                ManeuverController.Action.ORBIT,
                                                                getInt(ctx, "bank"),
                                                                getInt(ctx, "turns"), true)))))
                                .then(Commands.literal("cobra")
                                        .executes(ctx -> start(ctx,
                                                ManeuverController.Action.COBRA, 0, 0, true))))));
    }

    private static int start(CommandContext<CommandSourceStack> ctx,
                             ManeuverController.Action action,
                             float paramA, int paramB, boolean right) {
        CommandSourceStack src = ctx.getSource();
        ServerPlayer player = src.getPlayer();
        if (player == null) {
            src.sendFailure(Component.literal("[/j20] 仅玩家可用"));
            return 0;
        }
        net.minecraft.world.entity.Entity vehicle = player.getVehicle();
        ManeuverController ctl = controllerOf(vehicle, player);
        if (!(vehicle instanceof ManeuverHost host) || ctl == null) {
            // 执行者没有在驾驶 J-20 / F-22 → 视为对「全部人机」下发（走人机控制栈闭环技能）
            return startForBots(src, action, paramA, paramB, right);
        }
        AtomicReference<String> fail = new AtomicReference<>("未知原因");
        if (!ctl.start(host, action, paramA, paramB, right, fail::set)) {
            src.sendFailure(Component.literal("[/j20] " + fail.get()));
            host.status(fail.get());
            return 0;
        }
        String msg = "[机动] " + action.cn() + " 开始 · 任一显著杆量可中断（/j20 maneuver abort）";
        src.sendSuccess(() -> Component.literal(msg), false);
        host.status(action.cn() + " · 执行中");
        return 1;
    }

    /**
     * 取「玩家正在驾驶的喷气机」的机动脚本控制器；不是 J-20 / F-22 的驾驶员时返回 null。
     *
     * <p>脚本本体吃 {@link ManeuverHost} 端口，两机型共用同一份阶段机；
     * 这里只负责按机型取到控制器（控制器是实体字段，不在端口上）。
     */
    private static ManeuverController controllerOf(net.minecraft.world.entity.Entity vehicle,
                                                   ServerPlayer player) {
        if (vehicle instanceof J20Entity jet && jet.getControllingPassenger() == player) {
            return jet.maneuverController();
        }
        if (vehicle instanceof F22Entity raptor && raptor.getControllingPassenger() == player) {
            return raptor.maneuverController();
        }
        return null;
    }
    /**
     * bot 入口：对<b>全部</b>人机驾驶的喷气机下发一次机动（{@link FlightStack} 闭环技能）。
     *
     * <p>与玩家路径完全分离：玩家驾驶仍走 {@link ManeuverController} 开环脚本，
     * 人机走控制栈技能 —— 两套控制源不共存、不抢杆量。
     */
    private static int startForBots(CommandSourceStack src, ManeuverController.Action action,
                                    float paramA, int paramB, boolean right) {
        FlightStack.Maneuver m = switch (action) {
            case CLIMB -> FlightStack.Maneuver.CLIMB;
            case DIVE -> FlightStack.Maneuver.DIVE;
            case ROLL -> FlightStack.Maneuver.ROLL;
            case LOOP -> FlightStack.Maneuver.LOOP;
            case IMMELMANN -> FlightStack.Maneuver.IMMELMANN;
            case BREAK -> FlightStack.Maneuver.BREAK;
            case ORBIT -> FlightStack.Maneuver.ORBIT;
            case COBRA -> FlightStack.Maneuver.COBRA;
        };
        int n = BotPilot.requestManeuver(m, Math.round(paramA), paramB, right);
        if (n == 0) {
            src.sendFailure(Component.literal(
                    "[/j20] 没有可接收指令的人机（先用 /icbm bot <机型> 生成喷气机）"));
            return 0;
        }
        src.sendSuccess(() -> Component.literal(
                "[机动] " + action.cn() + " → " + n + " 架人机（人机控制栈闭环技能）"), true);
        return n;
    }

    private static int abort(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        ServerPlayer player = src.getPlayer();
        if (player == null) {
            src.sendFailure(Component.literal("[/j20] 仅玩家可用"));
            return 0;
        }
        net.minecraft.world.entity.Entity vehicle = player.getVehicle();
        ManeuverController ctl = controllerOf(vehicle, player);
        if (!(vehicle instanceof ManeuverHost host) || ctl == null) {
            int n = BotPilot.requestManeuverAbort();
            src.sendSuccess(() -> Component.literal("[/j20] 已中断 " + n + " 架人机的机动"), false);
            return n;
        }
        if (!ctl.isRunning()) {
            src.sendFailure(Component.literal("[/j20] 当前没有执行中的机动"));
            return 0;
        }
        String name = ctl.actionName();
        ctl.abort(host, "机动中断 · " + name + " 已取消");
        src.sendSuccess(() -> Component.literal("[/j20] 已中断 " + name), false);
        return 1;
    }

    private static int list(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        String[] lines = {
                "§b[j20 机动列表]",
                "§7/j20 maneuver climb <5~60°> [ticks] §f爬升并保持",
                "§7/j20 maneuver dive <5~60°> [ticks] §f俯冲并保持",
                "§7/j20 maneuver roll <1~10 圈> §f横滚",
                "§7/j20 maneuver loop §f筋斗（v≥1.5 高≥100）",
                "§7/j20 maneuver immelmann §f殷麦曼（v≥1.6 高≥80）",
                "§7/j20 maneuver break <left|right> §f急转弯 180°",
                "§7/j20 maneuver orbit <15~60°> [turns] §f盘旋",
                "§7/j20 maneuver cobra §f眼镜蛇（v≥1.2 高≥80）",
                "§7/j20 maneuver abort §f中断当前机动",
                "§7（未在驾驶 J-20/F-22 时执行 = 对全部人机下发，走人机控制栈闭环技能）",
        };
        for (String line : lines) {
            src.sendSuccess(() -> Component.literal(line), false);
        }
        return 1;
    }

    private static int getInt(CommandContext<CommandSourceStack> ctx, String name) {
        return IntegerArgumentType.getInteger(ctx, name);
    }

    private J20ManeuverCommand() {
    }
}
