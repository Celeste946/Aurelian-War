package chinese.steel.com.entity;

import chinese.steel.com.item.AmmoKind;
import org.jetbrains.annotations.Nullable;

/**
 * <b>机载弹药舱宿主</b>：J-20 / F-14 的弹药分区契约。
 *
 * <h2>为什么用「槽位分区」而不是「总量上限」</h2>
 * 容器只做一件简单的事：<b>每个槽位只接收某一类弹药，且一格只放一件</b>。
 * 这样容量天然等于槽位数，不需要在每次点击时统计「全容器同类数量」——
 * 后者会把「在容器内把一发弹从一个格挪到另一个格」误判成超载而拒绝，
 * 是箱子类容器最容易出现的交互 bug。
 *
 * <p>容量因此写死在布局里：
 * <ul>
 *   <li>F-14：机炮 6 箱 / 格斗弹 4 / 降落伞 1；</li>
 *   <li>J-20：格斗弹 4 / 中距弹 8（无机炮）。</li>
 * </ul>
 */
public interface AmmoBayHost {

    /** 弹药分区（同一分区内的物品共享槽位容量）。 */
    enum Group {
        /** 20mm 机炮炮弹箱。 */
        CANNON,
        /** 近距格斗弹通道（左键）。 */
        SRAM,
        /** 中距弹通道（右键）。 */
        MRAAM,
        /** 降落伞：应急装备，独立一格，开伞不消耗。 */
        PARACHUTE
    }

    /** 本机的弹药舱（实体字段，单一实例）。 */
    AircraftAmmoBay ammoBay();

    /**
     * 该弹种在本机属于哪个分区；本机不支持时返回 {@code null}。
     *
     * <p>⚠️ <b>导弹不再走这里</b>：导弹格（{@link Group#SRAM} / {@link Group#MRAAM}）
     * 接收任意导弹，校验只看 {@code AmmoKind#isMissile()}。本方法只服务机炮弹箱
     * 与降落伞这类「一格只收一种」的分区。
     */
    @Nullable
    Group ammoGroup(AmmoKind kind);

    /** 容器内容变化（服务端据此重建 HUD 计数）。 */
    void onAmmoBayChanged();
}
