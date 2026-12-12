package chinese.steel.com.client.rwr;

import java.util.List;

/**
 * RWR 的对外输出（一 tick 一份）：当前等级、存活辐射源、解除状态。
 *
 * <p>纯数据，无 Minecraft 依赖，便于离线断言。
 *
 * @param level         当前威胁等级
 * @param contacts      仍在保持期内的辐射源（可能包含已失去照射、尚未过期的源）
 * @param justCleared   本 tick 是否刚刚判定"威胁解除"（一次性，用于播放解除音）
 * @param clearAgeTicks 解除后的经过 tick 数；{@code -1} 表示未处于解除淡出中
 */
public record RwrState(RwrLevel level, List<RwrContact> contacts,
                       boolean justCleared, int clearAgeTicks) {

    /** 解除淡出时长（tick）：符号在这一时间内淡到不可见。 */
    public static final int FADE_TICKS = 12;

    public static final RwrState EMPTY =
            new RwrState(RwrLevel.CLEAR, List.of(), false, -1);

    /** 淡出系数 0..1；未在解除中时恒为 1。 */
    public float fade() {
        if (this.clearAgeTicks < 0) {
            return 1.0F;
        }
        float f = 1.0F - this.clearAgeTicks / (float) FADE_TICKS;
        return Math.max(0.0F, Math.min(1.0F, f));
    }

    /** 最高等级 + 最强的那一个源（HUD 用它决定主符号的亮度）。 */
    public RwrContact primary() {
        RwrContact best = null;
        for (RwrContact c : this.contacts) {
            if (best == null || c.strength() > best.strength()) {
                best = c;
            }
        }
        return best;
    }
}
