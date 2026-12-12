package chinese.steel.com.command;

import chinese.steel.com.entity.ai.BotPilot;
import chinese.steel.com.entity.ai.BotProfile;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

import java.util.Locale;

/**
 * {@code /icbm bot <机型>}，召唤一架由 AI 驾驶的飞机。
 *
 * 用法
 *
 *   /icbm bot f22        召唤 F-22，人机立刻开始滑跑起飞
 *   /icbm bot 猛禽        别名同样可用（f-22 / raptor / 猛禽）
 *   /icbm bot            查看当前有几架人机在飞
 * Brigadier 对同名根节点只允许注册一次，另开 {@code dispatcher.register(Commands.literal("icbm"))} 会直接抛 {@code Command node icbm already exists}。所以这里返回一个子节点
 * ，由 {@link IcbmCommand} 在既有树里挂上去。
 *
 * 生成规则
 * 在命令执行者视线前方 8 格的地表生成，机头朝执行者朝向（与原版 yaw 一致），高度取 {@code MOTION_BLOCKING_NO_LEAVES} 地表 +0.05 格，与 {@code AircraftSpawnItem} 同一套规则，避
 * 免首 tick 卡进方块。
 */
public final class BotCommand {

    /** 生成距离（格）。 */
    private static final double SPAWN_DISTANCE = 8.0D;

    private BotCommand() {
    }

    /** 构造 {@code bot} 子节点（由 {@link IcbmCommand} 挂到 {@code /icbm} 下）。 */
    public static LiteralArgumentBuilder<CommandSourceStack> node() {
        return Commands.literal("bot")
                .requires(src -> src.hasPermission(2))
                .executes(ctx -> status(ctx.getSource()))
                .then(Commands.literal("status")
                        .executes(ctx -> diagnose(ctx.getSource())))
                .then(Commands.argument("model", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            String rest = builder.getRemaining().toLowerCase(Locale.ROOT);
                            for (String s : BotProfile.suggestions()) {
                                if (s.startsWith(rest)) {
                                    builder.suggest(s);
                                }
                            }
                            return builder.buildFuture();
                        })
                        .executes(ctx -> spawn(ctx.getSource(),
                                StringArgumentType.getString(ctx, "model"))));
    }

    private static int status(CommandSourceStack src) {
        int n = BotPilot.activeCount();
        src.sendSuccess(() -> Component.literal(
                "当前人机 " + n + " 架。用法：/icbm bot <机型>（可用："
                        + BotProfile.keyList() + "）· /icbm bot status 查看逐架状态"), false);
        return 1;
    }

    /** {@code /icbm bot status}：逐架打印状态机 / 目标 / 威胁 / 规避 / PVP 开关。 */
    private static int diagnose(CommandSourceStack src) {
        java.util.List<String> lines = BotPilot.describe();
        if (lines.isEmpty()) {
            src.sendSuccess(() -> Component.literal("当前没有人机"), false);
            return 0;
        }
        for (String line : lines) {
            src.sendSuccess(() -> Component.literal(line), false);
        }
        return lines.size();
    }

    private static int spawn(CommandSourceStack src, String model) {
        BotProfile profile = BotProfile.byKey(model);
        if (profile == null) {
            src.sendFailure(Component.literal(
                    "未知机型 '" + model + "'。可用：" + BotProfile.keyList()));
            return 0;
        }
        ServerLevel level = src.getLevel();
        Vec3 look = src.getEntity() != null
                ? src.getEntity().getLookAngle() : new Vec3(0.0D, 0.0D, 1.0D);
        Vec3 base = src.getPosition().add(look.scale(SPAWN_DISTANCE));
        BlockPos pos = BlockPos.containing(base.x, base.y, base.z);
        int gy = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, pos.getX(), pos.getZ());
        float yaw = src.getEntity() != null ? src.getEntity().getYRot() : 0.0F;

        Entity craft = profile.type.create(level);
        if (craft == null) {
            src.sendFailure(Component.literal("机型 '" + profile.key + "' 创建失败（实体类型不可用）"));
            return 0;
        }
        craft.moveTo(pos.getX() + 0.5D, gy + 0.05D, pos.getZ() + 0.5D, yaw, 0.0F);
        // 三型喷气机的姿态是四元数，`moveTo` 只写 yRot 不写四元数，放任不管的话
        // 机头会固定朝北（模型 −Z），AI 的「跑道方向 = 出生朝向」就会对不上，
        // 起飞第一秒先来一次 180° 掉头。这里用离机末态入口把姿态一次性摆正。
        orientFromYaw(craft, yaw);
        level.addFreshEntity(craft);
        BotPilot.attach(craft);

        // 复杂指令的默认语义：让服务器把结果同步给其它 OP
        src.sendSuccess(() -> Component.literal(
                "人机已接管 " + profile.key.toUpperCase(Locale.ROOT)
                        + "（" + craft.getX() + ", " + craft.getY() + ", " + craft.getZ()
                        + "）· 滑跑中，玩家右键可随时接管"), true);
        return 1;
    }

    /**
     * 把生成朝向写进喷气机的姿态四元数（AH-64 / B-2 用 yRot 即可，跳过）。
     *
     * 四元数 = {@code Y(180 − yaw)}：与三个渲染器 {@code pose.mulPose} 的叫法一致，也让 {@code computeNoseYaw} 反解出与传入 yaw 相同的值。
     */
    private static void orientFromYaw(Entity craft, float yaw) {
        Quaternionf q = new Quaternionf().rotationY((float) Math.toRadians(180.0F - yaw));
        if (craft instanceof chinese.steel.com.entity.F22Entity jet) {
            jet.adoptDismountState(craft.position(), Vec3.ZERO, q);
        } else if (craft instanceof chinese.steel.com.entity.J20Entity jet) {
            jet.adoptDismountState(craft.position(), Vec3.ZERO, q);
        } else if (craft instanceof chinese.steel.com.entity.F14Entity jet) {
            jet.adoptDismountState(craft.position(), Vec3.ZERO, q);
        }
    }
}
