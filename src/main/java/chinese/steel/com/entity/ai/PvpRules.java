package chinese.steel.com.entity.ai;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.scores.Team;

/**
 * <b>人机 PVP 总开关与敌我判定</b>（服务端权威，纯内存 —— 不持久化，
 * 重启回默认关闭，由 {@code /icbm pvp on|off} 实时切换）。
 *
 * <h2>敌我语义（用户裁决）</h2>
 * <ul>
 *   <li>PVP 关：人机<b>绝不</b>攻击任何玩家；</li>
 *   <li>PVP 开：驾驶本模组载具的敌方玩家即目标；<b>同队伍豁免</b>（记分板
 *       {@code /team}，bot 实体与玩家都可用原版指令拉队），无队伍玩家也算敌对
 *       —— 建队只用于保护友军。</li>
 * </ul>
 *
 * <h2>为什么是静态单例而不是 SavedData</h2>
 * 用户的裁决是「纯指令、不持久化」：测试节奏下每次开服重置为关，比「上次忘了关、
 * 这次一进服就被打」更安全。{@code volatile}：指令线程（主线程）写、实体 tick 读。
 */
public final class PvpRules {

    private static volatile boolean pvpEnabled = false;

    private PvpRules() {
    }

    /** PVP 是否开启。 */
    public static boolean enabled() {
        return pvpEnabled;
    }

    /** {@code /icbm pvp on|off} 写入口。 */
    public static void setEnabled(boolean on) {
        pvpEnabled = on;
    }

    /**
     * 敌我判定：目标载具的驾驶员是不是 bot 的敌对玩家。
     *
     * <p>注意 <b>主体是「驾驶员玩家」而不是载具</b>：无人 / 玩家已弃机的载具不算目标
     * （人机只打「驾驶机体的玩家」，徒步玩家 v1 也不在目标集里 —— 由调用方再按
     * 空中/地面载具分类过滤）。
     *
     * @param bot         人机驾驶的载具（队伍归属按实体记分板队伍读）
     * @param targetCraft 候选目标载具
     */
    public static boolean hostilePilot(Entity bot, Entity targetCraft) {
        if (!pvpEnabled || bot == null || targetCraft == null) {
            return false;
        }
        Entity e = targetCraft.getControllingPassenger();
        if (!(e instanceof Player player)) {
            return false;
        }
        Team a = bot.getTeam();
        Team b = player.getTeam();
        // 同队豁免；无队（任一侧）视为敌对 —— PVP 开启即全局对抗
        return a == null || a != b;
    }
}
