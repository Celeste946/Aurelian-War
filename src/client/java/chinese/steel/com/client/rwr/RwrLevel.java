package chinese.steel.com.client.rwr;

/**
 * RWR 威胁等级。
 *
 * <p>顺序即严重度，{@link #ordinal()} 可直接比较。等级语义对齐真实 RWR 的
 * 四种可听状态（search / track / lock / launch）：
 * <ul>
 *   <li>{@link #SEARCH} —— 被搜索雷达扫描到。照射是<b>间断</b>的（扫描栅格周期性
 *       扫过本机），所以占空比低、可以长时间持续也不代表危险。</li>
 *   <li>{@link #TRACK} —— 被单目标跟踪（STT）。雷达放弃扫描、把波束<b>钉在</b>本机，
 *       照射变成连续。这一步代表"对方已经把你选为目标"，但还没有射击解算。</li>
 *   <li>{@link #LOCK} —— 进入火控解算 / 收到制导照射。真实系统里 LOCK 不是
 *       "被跟踪得更久"，而是<b>照射模式发生质变</b>（CW 制导或发射包线内的高重频），
 *       因此本项目要求强度同时越过更高的门槛。</li>
 *   <li>{@link #LAUNCH} —— 检测到导弹导引头或助推段。这是唯一"已经在飞过来"的
 *       状态，优先级高于一切。</li>
 * </ul>
 */
public enum RwrLevel {

    /** 无威胁。 */
    CLEAR,
    /** 被搜索照射。 */
    SEARCH,
    /** 被跟踪。 */
    TRACK,
    /** 被锁定 / 制导照射。 */
    LOCK,
    /** 导弹来袭。 */
    LAUNCH;

    public boolean atLeast(RwrLevel other) {
        return this.ordinal() >= other.ordinal();
    }

    /** HUD 与音效共用的短标签。 */
    public String label() {
        return switch (this) {
            case CLEAR -> "";
            case SEARCH -> "SEARCH";
            case TRACK -> "TRACK";
            case LOCK -> "LOCK";
            case LAUNCH -> "MISSILE";
        };
    }
}
