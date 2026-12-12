package chinese.steel.com.item;

import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * <b>机载弹药种类</b>：机载弹药舱唯一的分类键。
 *
 * <p>物品 → 种类的反查集中在 {@link #of(ItemStack)}：容器的分区校验、实体侧的
 * 计数与发射扣弹都只认这一个入口，避免「GUI 认一种、发射认另一种」。
 */
public enum AmmoKind {
    /** 20mm 机炮炮弹箱（F-14 的 M61 用）。 */
    CANNON,
    AIM9,
    /** AIM-120 AMRAAM 主动雷达中距弹（J-20 中距弹槽可选弹种，8 个挂位）。 */
    AIM120,
    /** PL-10 红外格斗弹（J-20 格斗弹槽可选弹种，与 AIM-9 共用 4 个挂位）。 */
    PL10,
    /** PL-11 中距弹（J-20 中距弹槽可选弹种）。 */
    PL11,
    /** PL-12 中距弹（J-20 中距弹槽可选弹种）。 */
    PL12,
    /** PL-15 中距弹（J-20 中距弹槽可选弹种）。 */
    PL15,
    /** 降落伞（应急装备，不是弹药；占用独立槽位，开伞不消耗）。 */
    PARACHUTE;

    /**
     * 是否为空空导弹弹种。
     *
     * <p>弹药舱的导弹格不再按弹种分家：任意导弹都能放进任意导弹格（见
     * {@code AircraftAmmoBay#canPlaceItem}），「是不是导弹」才是槽位校验的唯一判据。
     */
    public boolean isMissile() {
        return this == AIM9 || this == AIM120 || this == PL10
                || this == PL11 || this == PL12 || this == PL15;
    }

    /**
     * 导弹弹种 → 同步槽里的 3 bit 编码（1..6）；非导弹返回 0。
     *
     * <p>编码值与 {@link #byCode(int)} 互逆，<b>不要改动顺序</b>：它随
     * {@code DATA_SLOT_KINDS} 同步槽一起构成双端约定，改了会让旧客户端读错弹种。
     */
    public int code() {
        return switch (this) {
            case AIM9 -> 1;
            case AIM120 -> 2;
            case PL10 -> 3;
            case PL11 -> 4;
            case PL12 -> 5;
            case PL15 -> 6;
            default -> 0;
        };
    }

    /** {@link #code()} 的逆查；0 / 越界值返回 {@code null}（空槽）。 */
    @Nullable
    public static AmmoKind byCode(int code) {
        return switch (code) {
            case 1 -> AIM9;
            case 2 -> AIM120;
            case 3 -> PL10;
            case 4 -> PL11;
            case 5 -> PL12;
            case 6 -> PL15;
            default -> null;
        };
    }

    /** 任意物品栈 → 弹药种类；不是本模组的弹药物品则返回 {@code null}。 */
    @Nullable
    public static AmmoKind of(ItemStack stack) {
        if (stack.isEmpty()) {
            return null;
        }
        if (stack.getItem() instanceof CannonAmmoItem) {
            return CANNON;
        }
        if (stack.getItem() instanceof AamItem aam) {
            return aam.kind();
        }
        if (stack.getItem() instanceof ParachuteItem) {
            return PARACHUTE;
        }
        return null;
    }
}
