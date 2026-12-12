package chinese.steel.com.client.command;

import chinese.steel.com.client.fx.IcbmShaderCompat;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import java.util.Map;

/**
 * {@code /icbmfx} —— 特效渲染路径诊断（客户端命令）。
 *
 * <p>光影兼容的状态在运行期会变化（游戏内开关光影包、资源重载失败、程序编译被拒），
 * 单看日志容易漏。这条命令把三件事一次说清：
 * <ol>
 *   <li>Iris / OptiFine 是否存在，光影包当前是否生效；</li>
 *   <li>每个特效本帧解析出的路径（{@code custom} 自研程序 / {@code compat} 原版层）与原因；</li>
 *   <li>哪些特效接入了阴影代理、哪些属于已知不投影的边界。</li>
 * </ol>
 * 条目只在特效渲染过至少一帧后才出现：路径是按需解析的，没渲染就没有判定。
 */
public final class FxDiagCommand {

    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) ->
                dispatcher.register(ClientCommandManager.literal("icbmfx").executes(ctx -> {
                    report(ctx.getSource());
                    return 1;
                })));
    }

    private static void report(FabricClientCommandSource src) {
        boolean pack = IcbmShaderCompat.shaderPackActive();
        src.sendFeedback(line("特效渲染路径诊断", ChatFormatting.GOLD, ChatFormatting.BOLD));
        src.sendFeedback(line("  Iris: " + (IcbmShaderCompat.irisLoaded() ? "已安装" : "未安装")
                + "｜光影包: " + (pack ? "启用" : "关闭")
                + "｜OptiFine: " + (IcbmShaderCompat.optifinePresent() ? "已安装" : "未安装"),
                pack ? ChatFormatting.YELLOW : ChatFormatting.GRAY));
        String forced = IcbmShaderCompat.forcedGlobalPath();
        src.sendFeedback(line("  全局强制: " + (forced == null ? "未设置（-Dicbm.fx.path=compat|custom）"
                : forced), ChatFormatting.GRAY));

        Map<String, String> snapshot = IcbmShaderCompat.snapshot();
        if (snapshot.isEmpty()) {
            src.sendFeedback(line("  尚无判定：本帧还没有任何特效提交渲染", ChatFormatting.DARK_GRAY));
        } else {
            snapshot.forEach((id, state) -> src.sendFeedback(line("  " + id + " → " + state,
                    state.startsWith("compat") ? ChatFormatting.AQUA : ChatFormatting.GREEN)));
        }

        // ⛔ 不要在这里读 isRenderingShadowPass()：命令执行时永远不在 shadow pass 内，
        //    打印出来的 false 没有信息量。这里只报「谁接入了投影」。
        src.sendFeedback(line("  阴影代理: J-20 / F-14 加力羽流（仅在 shadow pass 提交）",
                ChatFormatting.GRAY));
        src.sendFeedback(line("  已知边界: 蘑菇云 / 导弹烟柱无实体锚点，不投影",
                ChatFormatting.DARK_GRAY));
    }

    private static Component line(String text, ChatFormatting... styles) {
        return Component.literal(text).withStyle(styles);
    }

    private FxDiagCommand() {
    }
}
