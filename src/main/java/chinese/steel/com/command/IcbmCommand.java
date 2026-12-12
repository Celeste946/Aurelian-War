package chinese.steel.com.command;

import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.IcbmMissileEntity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.MunitionRules;
import chinese.steel.com.entity.RcsProfile;
import chinese.steel.com.entity.StealthState;
import chinese.steel.com.radar.RadarBand;
import chinese.steel.com.radar.RadarModel;
import chinese.steel.com.radar.RadarService;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

/**
 * 诊断命令 {@code /icbm selftest}：在服务端同步跑完三条弹道并检查落点。
 *
 * <p>用途：安装后快速确认「实体注册 / 弹道积分 / 引爆判定」链路可用，
 * 不依赖客户端渲染，也不需要真的等 30 秒飞行。需要权限等级 2（管理员）。
 *
 * <p><b>dryRun（纯数值积分）</b>：导弹以 {@link IcbmMissileEntity#enableDryRun()}
 * 模式运行——不破坏地形、不造成伤害、不广播事件/状态、不触发区块加载。
 * 旧版本走真实引爆：三个测试点各炸一个坑，且每 tick 的方块扫掠会同步加载
 * 沿线区块，把服务器 tick 卡停数秒——诊断命令不该有破坏性副作用。
 *
 * <p>测试点取世界出生点周围 300 / 800 / 1500 / 6000 / 12000 格，覆盖
 * 近、中、远、洲际、超远五档；判定标准：实体已引爆 + 落点与目标误差
 * &lt; 40 格（核爆半径 12，允许少量偏差）。循环上限用每发按射程自适应的
 * {@code debugLifeTicks()}，不再被旧版固定 2400 tick 拦腰截断。
 */
public final class IcbmCommand {

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) ->
                dispatcher.register(Commands.literal("icbm")
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("selftest")
                                .executes(ctx -> selftest(ctx.getSource())))
                        .then(Commands.literal("radar")
                                .executes(ctx -> radarProbe(ctx.getSource())))
                        .then(Commands.literal("terrain")
                                // 显式声明：仅 OP 等级 ≥ 2（服务器管理员 / 控制台）可用。
                                // 根节点 /icbm 已有同样的 requires，这里再挂一次是为了
                                // 让 terrain 子树的权限边界自文档化，也防止以后调整根节点时漏掉。
                                .requires(src -> src.hasPermission(2))
                                .executes(ctx -> terrainStatus(ctx.getSource()))
                                .then(Commands.literal("on")
                                        .executes(ctx -> setTerrain(ctx.getSource(), true)))
                                .then(Commands.literal("off")
                                        .executes(ctx -> setTerrain(ctx.getSource(), false))))
                        // 人机 PVP 总开关：/icbm pvp [on|off]（纯内存，重启回默认关）
                        .then(Commands.literal("pvp")
                                .requires(src -> src.hasPermission(2))
                                .executes(ctx -> pvpStatus(ctx.getSource()))
                                .then(Commands.literal("on")
                                        .executes(ctx -> setPvp(ctx.getSource(), true)))
                                .then(Commands.literal("off")
                                        .executes(ctx -> setPvp(ctx.getSource(), false))))
                        // 人机驾驶：/icbm bot <机型>（子节点由 BotCommand 构造，
                        // 不能另开 dispatcher.register("icbm") —— 根节点会撞名）
                        .then(BotCommand.node())));
    }

    /**
     * {@code /icbm radar}：打印探测模型的标定表（纯数值，不依赖任何实体）。
     *
     * <p>为什么需要这条命令：雷达判定是「距离 → 开方 → 乘频段系数」的复合函数，
     * 调参时肉眼无法验证某个 RCS 到底对应多少格。把合成的中间量（σ）和两个频段的
     * 结果并排打出来，任何一次常数改动都能当场读出影响，不需要开飞机去飞。
     *
     * <p>最后一行复现设计文档里的示例（128 格雷达对完好状态迎头的 B-2），
     * 用来防止「改了公式忘了改文档」。
     */
    private static int radarProbe(CommandSourceStack src) {
        RcsProfile b2 = B2BomberEntity.RCS_PROFILE;
        String[] names = {
                "B-2 迎头 完好", "B-2 侧向 完好", "B-2 尾追 完好",
                "B-2 迎头 开弹舱", "B-2 迎头 涂层失效",
                "J-20 迎头 隐身开", "J-20 侧向 隐身开", "AH-64 全向",
        };
        float[] sigmas = {
                b2.atAngle(0.0F), b2.atAngle(90.0F), b2.atAngle(180.0F),
                b2.atAngle(0.0F) * B2BomberEntity.BAY_RCS_GAIN,
                b2.atAngle(0.0F) * 6.0F,
                J20Entity.RCS_PROFILE.atAngle(0.0F) * StealthState.STEALTH_FACTOR,
                J20Entity.RCS_PROFILE.atAngle(90.0F) * StealthState.STEALTH_FACTOR,
                8.0F,
        };
        emit(src, String.format("[ICBM radar] base=%.0fm  距离律 σ^(1/4)  RCS_REF=%.1f",
                RadarService.BASE_RANGE, RadarModel.RCS_REF));
        for (int i = 0; i < names.length; i++) {
            double cm = RadarModel.effectiveRange(RadarService.BASE_RANGE,
                    RadarBand.CENTIMETER, sigmas[i], 1.0F);
            double meter = RadarModel.effectiveRange(RadarService.BASE_RANGE,
                    RadarBand.METER, sigmas[i], 1.0F);
            emit(src, String.format("%-16s σ=%.5f  厘米波 %5.0fm  米波 %5.0fm",
                    names[i], sigmas[i], cm, meter));
        }
        double docCm = RadarModel.effectiveRange(128.0D, RadarBand.CENTIMETER, 0.05F, 1.0F);
        double docOpen = RadarModel.effectiveRange(128.0D, RadarBand.CENTIMETER,
                0.05F * B2BomberEntity.BAY_RCS_GAIN, 1.0F);
        emit(src, String.format("[ICBM radar] 文档示例 128m 雷达：完好迎头 %.0fm / 开弹舱 %.0fm",
                docCm, docOpen));
        emit(src, String.format("[ICBM radar] 电磁静默（米波 ×0.3）：完好迎头 %.0fm",
                RadarModel.effectiveRange(RadarService.BASE_RANGE, RadarBand.METER, 0.05F, 0.3F)));
        return 1;
    }

    /**
     * {@code /icbm terrain [on|off]}：导弹 / 炸弹的地形破坏总开关。
     *
     * <p>只影响弹体爆炸是否挖坑与核爆是否点燃地表；实体伤害、冲击波、粒子、
     * 音效以及载具坠毁爆炸都不受影响。状态按世界持久化，重启后保留。
     */
    private static int terrainStatus(CommandSourceStack src) {
        boolean on = MunitionRules.get(src.getServer()).terrainDestruction();
        src.sendSuccess(() -> Component.literal(
                "[ICBM] 导弹/炸弹地形破坏：" + (on ? "开启" : "关闭")
                        + "（/icbm terrain on|off）"), false);
        return 1;
    }

    private static int setTerrain(CommandSourceStack src, boolean enabled) {
        MunitionRules.get(src.getServer()).setTerrainDestruction(enabled);
        src.sendSuccess(() -> Component.literal(
                "[ICBM] 导弹/炸弹地形破坏已" + (enabled ? "开启" : "关闭")), true);
        return 1;
    }

    private static void emit(CommandSourceStack src, String line) {
        chinese.steel.com.IcbmMod.LOGGER.info(line);
        src.sendSuccess(() -> Component.literal(line), false);
    }

    /**
     * {@code /icbm pvp [on|off]}：人机 PVP 总开关（bot 是否攻击驾驶本模组载具的敌方玩家）。
     *
     * <p>纯内存状态、不持久化 —— 重启后回到默认「关」。敌我按记分板队伍豁免同队，
     * 无队伍玩家在开启状态下即为敌对（详见 {@link chinese.steel.com.entity.ai.PvpRules}）。
     */
    private static int pvpStatus(CommandSourceStack src) {
        boolean on = chinese.steel.com.entity.ai.PvpRules.enabled();
        src.sendSuccess(() -> Component.literal(
                "[ICBM] 人机 PVP：" + (on ? "开启" : "关闭")
                        + "（/icbm pvp on|off，重启后回默认关闭）"), false);
        return 1;
    }

    private static int setPvp(CommandSourceStack src, boolean enabled) {
        chinese.steel.com.entity.ai.PvpRules.setEnabled(enabled);
        src.sendSuccess(() -> Component.literal(
                "[ICBM] 人机 PVP 已" + (enabled ? "开启" : "关闭")
                        + " —— " + (enabled
                        ? "bot 将攻击驾驶本模组载具的敌方玩家（同队豁免）"
                        : "bot 不会攻击任何玩家")), true);
        return 1;
    }

    private static int selftest(CommandSourceStack src) {
        ServerLevel level = src.getLevel();
        BlockPos spawn = level.getSharedSpawnPos();
        Vec3 base = new Vec3(spawn.getX() + 0.5D, spawn.getY() + 1.0D, spawn.getZ() + 0.5D);

        int[][] cases = {{300, 0}, {0, 800}, {-1100, 600}, {6000, 0}, {0, -12000}};
        int passed = 0;
        for (int[] c : cases) {
            try {
                Vec3 target = new Vec3(base.x + c[0], base.y, base.z + c[1]);
                Vec3 start = base.add(0.0D, 140.0D, 0.0D);
                IcbmMissileEntity missile = new IcbmMissileEntity(level, null, start, target, 0);
                missile.enableDryRun();
                level.addFreshEntity(missile);

                int ticks = 0;
                int limit = Math.min(IcbmMissileEntity.MAX_LIFE_TICKS,
                        missile.debugLifeTicks() + 50);
                while (!missile.isRemoved() && ticks < limit) {
                    missile.debugAdvance();
                    ticks++;
                }
                double err = missile.position().distanceTo(target);
                boolean ok = missile.isRemoved() && err < 40.0D;
                if (ok) {
                    passed++;
                }
                final String line = String.format(
                        "[ICBM selftest] target=(%.0f,%.0f,%.0f) ticks=%d detonated=%s err=%.1f %s",
                        target.x, target.y, target.z, ticks, missile.isRemoved(), err,
                        ok ? "PASS" : "FAIL");
                chinese.steel.com.IcbmMod.LOGGER.info(line);
                src.sendSuccess(() -> Component.literal(line), false);
            } catch (Throwable t) {
                chinese.steel.com.IcbmMod.LOGGER.error("[ICBM selftest] case failed", t);
                src.sendFailure(Component.literal("[ICBM selftest] EXCEPTION: " + t));
            }
        }
        final int done = passed;
        final String summary = "[ICBM selftest] " + done + "/" + cases.length + " cases passed";
        chinese.steel.com.IcbmMod.LOGGER.info(summary);
        src.sendSuccess(() -> Component.literal(summary), false);
        return passed == cases.length ? 1 : 0;
    }

    private IcbmCommand() {
    }
}
