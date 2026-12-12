package chinese.steel.com.client;

import chinese.steel.com.net.IcbmStatusPayload;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.entity.player.Player;

/**
 * <b>洲际打击命中提示（聊天栏）</b>。
 *
 * <p>替代原先屏幕中上方的 7 秒「命中确认」横幅（{@code IcbmImpactHud}）：
 * 面板会遮挡视野、压迫飞行/驾驶时的画面，而这只是一条事后通知 —— 放进聊天栏即可，
 * 翻记录也能回看。
 *
 * <h2>数据来源</h2>
 * 服务端在引爆时对同世界所有玩家广播一次 {@link IcbmStatusPayload#PHASE_IMPACT}
 * （复用状态包：{@code x/y/z} = 实际爆点、{@code speed} = 飞行 tick 数、
 * {@code totalRange} = 发射点到目标的距离）。这里把同样的四项信息拼成一行：
 * 落点、射程、飞行时间、命中偏差。
 *
 * <p>接收者范围与旧横幅完全一致（同世界所有在线玩家），几格外的旁观者与
 * 几千格外的发射者都能看到「打到了、打了多远、飞了多久」。
 *
 * <p>纯表现层，不参与任何弹道/伤害结算。
 */
public final class IcbmImpactNotifier {

    /** 命中偏差阈值（格）：超过则提示核查落点。 */
    private static final double ACCURATE_RANGE = 16.0D;

    /**
     * 在玩家聊天栏打印一行命中提示。
     *
     * @param player  接收者（本地玩家）
     * @param payload PHASE_IMPACT 状态包
     */
    public static void announce(Player player, IcbmStatusPayload payload) {
        if (player == null || payload == null
                || payload.phase() != IcbmStatusPayload.PHASE_IMPACT) {
            return;
        }
        double err = Math.hypot(payload.x() - payload.tx(), payload.z() - payload.tz());
        boolean accurate = err < ACCURATE_RANGE;

        MutableComponent line = Component.empty()
                .append(Component.literal("[洲际打击] ").withStyle(ChatFormatting.DARK_GREEN))
                .append(Component.literal("命中确认").withStyle(ChatFormatting.GREEN))
                .append(Component.literal(" · 落点 ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(String.format("X %.0f Z %.0f",
                        payload.x(), payload.z())).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(" · 射程 ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(String.format("%.0f 格", payload.totalRange()))
                        .withStyle(ChatFormatting.WHITE))
                .append(Component.literal(" · 飞行 ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(String.format("%.1f 秒", payload.speed() / 20.0F))
                        .withStyle(ChatFormatting.WHITE))
                .append(Component.literal(" · 偏差 ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(String.format("%.1f 格", err))
                        .withStyle(accurate ? ChatFormatting.GREEN : ChatFormatting.GOLD));
        if (!accurate) {
            line.append(Component.literal(" · 请核查落点地形")
                    .withStyle(ChatFormatting.GOLD));
        }
        player.displayClientMessage(line, false);
    }

    private IcbmImpactNotifier() {
    }
}
