package chinese.steel.com.entity;

import net.minecraft.world.entity.Entity;

/**
 * 「座舱锁定」宿主：支持第一人称视线锁定（{@code MissileSeek}）的载具。
 *
 * <h2>为什么要有这个接口</h2>
 * 锁定交互（按住索敌键 → 视线锥内目标收拢 → 1 秒达成 → 后续导弹优先打这个目标）
 * 原本只写在 {@link J20Entity} 里，客户端 {@code MissileSeek} 用
 * {@code instanceof J20Entity} 判定。F-14 要复用同一套交互时，如果照抄一份，
 * 就是第三处「同一语义写两遍」—— 改灵敏度、改锁定锥，必然漏改一处。
 *
 * <p>因此把「能不能锁」和「锥角/距离是多少」抽成接口，客户端只认接口。
 * 这与 {@link JetCockpit}、{@link ParkableVehicle} 是同一套做法：
 * <b>机型差异走数据，跨机型行为走接口</b>。
 */
public interface SeekLockable {

    /**
     * 采纳客户端的锁定结果。
     *
     * @param targetId 目标实体 id；{@code -1} 表示解除
     */
    void applySeekLock(int targetId);

    /** 当前锁定目标 id；{@code -1} 表示无。 */
    int seekTargetId();

    /** 视线锥半角（度）。 */
    double seekConeDeg();

    /** 最大锁定距离（格）。 */
    double seekRange();

    /** 锁定目标的实体（客户端/HUD 用）；无效时返回 {@code null}。 */
    default Entity seekTarget() {
        return null;
    }
}
