package chinese.steel.com.client.rwr;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * RWR 威胁状态机（纯逻辑，零 Minecraft 依赖）。
 *
 * <h2>为什么必须有"保持"和"解除延迟"</h2>
 * 直接的实现是"这一帧照到我就报警，没照到就解除"。这在实机上会疯狂闪烁：
 * 雷达是<b>扫描</b>的，波束每转一圈才扫过本机一次（本项目 {@code SCAN_INTERVAL=20}
 * 也是同一量级），两次命中之间有整段空档；导弹在锥边界抖动时导引几何也会逐帧翻转。
 *
 * <p>真实 RWR 用两级时间去抖，本项目照搬：
 * <ol>
 *   <li><b>单源保持 {@link #HOLD_TICKS}</b>：某个源停止照射后，它的等级还要维持
 *       20 tick 才被丢弃。这是"符号不闪"的来源。</li>
 *   <li><b>全局解除延迟 {@link #CLEAR_DWELL}</b>：所有源都掉光之后，再等 30 tick
 *       才判定"威胁解除"并播解除音。这是"解除不早泄"的来源 —— 短时遮挡、
 *       地形屏蔽、雷达换扫描扇区都不应该让飞行员以为安全了。</li>
 * </ol>
 * 两级合计约 2.5 s，与实机 RWR 的 hold/declare 时间同量级。
 *
 * <h2>等级不是"越久越严重"，而是照射性质 + 强度</h2>
 * 每个源按 {@link RwrContact.Kind} 与归一化强度分别过门槛，再取全场最高：
 * 一个远距离的搜索照射不会因为"持续很久"升级成 LOCK —— 那需要对方真的把波束
 * 钉在你身上（{@link Kind 判定见下方常量}）。
 */
public final class RwrTracker {

    // ---------------------------------------------------------------- 时间常数

    /** 单源失去照射后的保持时间（tick）。 */
    public static final int HOLD_TICKS = 20;
    /** 全场无照射后，判定"威胁解除"前的延迟（tick）。 */
    public static final int CLEAR_DWELL = 30;

    // ---------------------------------------------------------------- 判定门槛

    /** 噪声门限：低于此强度视为"没听见"，不参与分级。 */
    public static final float MIN_STRENGTH = 0.06F;
    /** 进入 TRACK 的最低强度（约对应 240 格内、源功率 1.0）。 */
    public static final float TRACK_STRENGTH = 0.12F;
    /** 进入 LOCK 的最低强度：必须明显更近/更强，代表火控级照射。 */
    public static final float LOCK_STRENGTH = 0.40F;
    /** 进入 LAUNCH 的最低强度（导引头功率低，门槛也低）。 */
    public static final float LAUNCH_STRENGTH = 0.20F;

    /** 判定 SEARCH 所需的连续命中 tick。 */
    public static final int DWELL_SEARCH = 4;
    /** 判定 TRACK 所需的连续命中 tick。 */
    public static final int DWELL_TRACK = 8;
    /** 判定 LOCK 所需的连续命中 tick。 */
    public static final int DWELL_LOCK = 20;
    /** 判定 LAUNCH 所需的连续命中 tick。 */
    public static final int DWELL_LAUNCH = 6;

    // ---------------------------------------------------------------- 内部状态

    private static final class Track {
        RwrContact last;
        int seen;
        int missing;
    }

    private final Map<Integer, Track> tracks = new LinkedHashMap<>();
    private RwrLevel lastLevel = RwrLevel.CLEAR;
    /** >=0 表示"已失去全部照射，正在等解除"的计时。 */
    private int clearTimer = -1;
    /** >=0 表示已解除，正在淡出。 */
    private int clearAge = -1;

    /**
     * 推进一 tick。
     *
     * @param observed 本 tick 实际观测到的辐射源（未观测到的由内部保持计数处理）
     */
    public RwrState tick(List<RwrContact> observed) {
        Set<Integer> seenIds = new HashSet<>();
        for (RwrContact c : observed) {
            Track t = this.tracks.computeIfAbsent(c.id(), k -> new Track());
            t.last = c;
            t.seen++;
            t.missing = 0;
            seenIds.add(c.id());
        }
        // 未观测到的源：保持 HOLD_TICKS 后才丢弃
        for (Map.Entry<Integer, Track> e : this.tracks.entrySet()) {
            if (!seenIds.contains(e.getKey())) {
                e.getValue().missing++;
            }
        }
        this.tracks.values().removeIf(t -> t.missing > HOLD_TICKS);

        RwrLevel level = RwrLevel.CLEAR;
        RwrContact primary = null;
        List<RwrContact> live = new ArrayList<>(this.tracks.size());
        for (Track t : this.tracks.values()) {
            RwrContact c = t.last;
            live.add(c);
            RwrLevel l = this.levelOf(c, t.seen);
            if (l.ordinal() > level.ordinal()
                    || (l == level && (primary == null || c.strength() > primary.strength()))) {
                level = l;
                primary = c;
            }
        }

        boolean justCleared = this.advanceClear(level);
        this.lastLevel = level;
        return new RwrState(level, List.copyOf(live), justCleared, this.clearAge);
    }

    /** 单个源能支撑的最高等级。 */
    private RwrLevel levelOf(RwrContact c, int seen) {
        float s = c.strength();
        if (s < MIN_STRENGTH) {
            return RwrLevel.CLEAR;
        }
        if (c.kind() == RwrContact.Kind.MISSILE && seen >= DWELL_LAUNCH) {
            // 制导信号即使很弱也必须上报：导弹是唯一"已经在路上"的威胁。
            // 强信号 → LAUNCH（红环 + 颤音）；弱信号 → 至少 LOCK。
            return s >= LAUNCH_STRENGTH ? RwrLevel.LAUNCH : RwrLevel.LOCK;
        }
        if (c.kind() == RwrContact.Kind.TRACK) {
            if (s >= LOCK_STRENGTH && seen >= DWELL_LOCK) {
                return RwrLevel.LOCK;
            }
            if (s >= TRACK_STRENGTH && seen >= DWELL_TRACK) {
                return RwrLevel.TRACK;
            }
            return RwrLevel.CLEAR;
        }
        if (seen >= DWELL_SEARCH) {
            return RwrLevel.SEARCH;
        }
        return RwrLevel.CLEAR;
    }

    /**
     * 解除计时。
     *
     * @return 本 tick 是否<b>刚刚</b>判定解除（只在跨过 CLEAR_DWELL 的那一 tick 为 true）
     */
    private boolean advanceClear(RwrLevel level) {
        if (level != RwrLevel.CLEAR) {
            this.clearTimer = -1;
            this.clearAge = -1;
            return false;
        }
        if (this.lastLevel != RwrLevel.CLEAR) {
            this.clearTimer = 0;      // 刚刚失去全部照射，开始计时
        }
        if (this.clearTimer >= 0) {
            this.clearTimer++;
            if (this.clearTimer >= CLEAR_DWELL) {
                this.clearTimer = -1;
                this.clearAge = 0;
                return true;
            }
            return false;
        }
        if (this.clearAge >= 0) {
            this.clearAge++;
            if (this.clearAge > RwrState.FADE_TICKS) {
                this.clearAge = -1;
            }
        }
        return false;
    }

    /** 换乘 / 离开座舱时清空，避免把上一架飞机的威胁状态带过去。 */
    public void reset() {
        this.tracks.clear();
        this.lastLevel = RwrLevel.CLEAR;
        this.clearTimer = -1;
        this.clearAge = -1;
    }

    /** 供 HUD 判断"解除淡出是否还在进行"。 */
    public boolean fading() {
        return this.clearAge >= 0;
    }
}
