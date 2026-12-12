package chinese.steel.com.entity;

import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * <b>弹着表面分类</b>（服务端算好随 {@code WeaponFxPayload} 下发，客户端只读 byte）。
 *
 * <h2>为什么在服务端分类</h2>
 * 命中点所在的区块在客户端<b>不一定已加载</b>（弹着事件会发给 256 格内的玩家，
 * 远处玩家的视距可能覆盖不到命中点）。服务端分类后下发，客户端演出不依赖本地区块，
 * 只有「取真实方块状态的碎块」才需要本地有区块（取不到时退泥土）。
 *
 * <h2>分类依据</h2>
 * 用 {@link SoundType}（方块自己声明的材质声学分类）而不是硬编码方块 id：
 * 模组方块同样会声明 SoundType，新材质不需要改这里。
 *
 * <p>⚠️ 未列出的 SoundType（深板岩、下界岩、凝灰岩等模组/新版本材质）一律归
 * {@link #DIRT} —— 尘土颜色会偏棕，但不会出错（不会把金属当木头）。
 */
public final class ImpactSurface {

    /** 未知（包缺字段 / 实体命中）。 */
    public static final byte UNKNOWN = 0;
    /** 泥土 / 草方块 / 灰化土等松软地表。 */
    public static final byte DIRT = 1;
    /** 沙 / 砾石 / 沙土。 */
    public static final byte SAND = 2;
    /** 石头 / 混凝土 / 砖 / 矿石。 */
    public static final byte STONE = 3;
    /** 金属（铁块 / 铁轨 / 铜 / 铁砧 / 锁链）。 */
    public static final byte METAL = 4;
    /** 木头 / 竹 / 梯子 / 告示牌。 */
    public static final byte WOOD = 5;
    /** 水（入水即熄，只溅水花）。 */
    public static final byte WATER = 6;
    /** 玻璃 / 冰。 */
    public static final byte GLASS = 7;
    /** 雪。 */
    public static final byte SNOW = 8;
    /** 软质（羊毛 / 黏液 / 蜂蜜）：只有碎屑，无尘无火花。 */
    public static final byte SOFT = 9;
    /**
     * <b>载具实体</b>（不是方块）：装甲板 + 金属火花，<b>不留焦痕、不出方块碎屑</b>。
     *
     * <p>与 {@link #METAL} 的区别只在「有没有真实方块」：铁块命中要留焦痕、要掉铁屑，
     * 而打在坦克/飞机蒙皮上没有方块可掉。{@code of(BlockState)} 永远不会返回本值，
     * 只有命中结算（{@code TankShellEntity}）会对非生物实体显式指定。
     */
    public static final byte VEHICLE = 10;
    /** <b>生物实体</b>：无碎屑、无焦痕、无尘环（只有火光与血雾）。 */
    public static final byte FLESH = 11;

    /** 方块状态 → 表面类。 */
    public static byte of(BlockState state) {
        if (state == null) {
            return UNKNOWN;
        }
        if (state.liquid()) {
            return WATER;
        }
        SoundType s = state.getSoundType();
        if (s == SoundType.METAL || s == SoundType.ANVIL
                || s == SoundType.CHAIN || s == SoundType.COPPER) {
            return METAL;
        }
        if (s == SoundType.WOOD || s == SoundType.NETHER_WOOD || s == SoundType.BAMBOO) {
            return WOOD;
        }
        if (s == SoundType.STONE) {
            return STONE;
        }
        if (s == SoundType.SAND || s == SoundType.GRAVEL) {
            return SAND;
        }
        if (s == SoundType.GLASS) {
            return GLASS;
        }
        if (s == SoundType.SNOW) {
            return SNOW;
        }
        if (s == SoundType.WOOL || s == SoundType.SLIME_BLOCK || s == SoundType.HONEY_BLOCK) {
            return SOFT;
        }
        if (s == SoundType.GRASS) {
            return DIRT;
        }
        return DIRT;
    }

    /** 该表面扬起的尘土颜色（0xRRGGBB）。 */
    public static int dustRgb(byte surface) {
        return switch (surface) {
            case SAND -> 0xC9B98E;
            case STONE -> 0x8E8D89;
            case METAL -> 0x9AA1A8;
            case VEHICLE -> 0x8A9098;
            case FLESH -> 0x6E2A26;
            case WOOD -> 0x9C7C52;
            case GLASS -> 0xD6E6EE;
            case SNOW -> 0xF2F6FA;
            case SOFT -> 0xB8B0A8;
            case WATER -> 0xBFD8E6;
            default -> 0x7B6B56;
        };
    }

    /** 该表面是否溅火花（金属/石头少量）。 */
    public static boolean sparks(byte surface) {
        return surface == METAL || surface == STONE || surface == VEHICLE;
    }

    /** 是否有真实方块可供「掉落碎屑」——{@link #VEHICLE} / {@link #FLESH} 没有。 */
    public static boolean hasDebris(byte surface) {
        return surface != UNKNOWN && surface != VEHICLE && surface != FLESH;
    }

    private ImpactSurface() {
    }
}
