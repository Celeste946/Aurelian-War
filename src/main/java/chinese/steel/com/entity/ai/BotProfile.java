package chinese.steel.com.entity.ai;

import chinese.steel.com.registry.IcbmRegistry;
import net.minecraft.world.entity.EntityType;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * <b>人机机型表</b> —— 命令输入的机型名 → 实体类型 + 飞行包线参数。
 *
 * <h2>为什么参数写死在这张表里</h2>
 * AI 需要的不是完整气动数据（{@code FlightSpec} 已经有了），而是「人怎么飞」的
 * 几个粗量程：巡航高度、坡度/俯仰上限，以及 AH-64 / B-2 的抬轮/爬升/巡航速度。
 * 三型喷气机的速度包线<b>不在这里</b>：它们的抬轮速度、最小安全速度、配平速度都由
 * {@code FlightSpec} 的升力公式反解（见 {@code FlightStack}）—— 猜的速度会让 AI
 * 起不来或飞不稳。
 *
 * <h2>速度单位</h2>
 * 与 {@code FlightSpec} 一致：<b>格/tick</b>（1 格/t = 72 km/h，HUD 口径）。
 * maxSpeed 3.40~3.50，巡航取 1.2~1.4 是「军推中速」，留出加力余量。
 */
public final class BotProfile {

    /** 机型名字典（别名全部小写匹配）。 */
    private static final List<BotProfile> ALL = new ArrayList<>();

    public static final BotProfile F22 = add(new BotProfile(
            "f22", IcbmRegistry.F22, false,
            0.58F, 0.95F, 1.30F, 62.0F, 28.0F, 70.0F,
            "f-22", "raptor", "猛禽", "f22a"));

    public static final BotProfile J20 = add(new BotProfile(
            "j20", IcbmRegistry.J20, false,
            0.56F, 0.92F, 1.26F, 60.0F, 28.0F, 70.0F,
            "j-20", "威龙", "j20a"));

    public static final BotProfile F14 = add(new BotProfile(
            "f14", IcbmRegistry.F14, false,
            0.54F, 0.90F, 1.22F, 58.0F, 26.0F, 66.0F,
            "f-14", "tomcat", "雄猫"));

    public static final BotProfile B2 = add(new BotProfile(
            "b2", IcbmRegistry.B2, false,
            // B-2 的升力 = LIFT_COEFF·clamp(v/0.72)：0.72 以下升力不足，
            // 抬轮放到 0.80、爬升 1.05，否则离地后一直「贴地蹭」
            0.80F, 1.05F, 1.38F, 32.0F, 16.0F, 90.0F,
            "b-2", "spirit", "幽灵"));

    public static final BotProfile AH64 = add(new BotProfile(
            "ah64", IcbmRegistry.AH64, true,
            0.0F, 0.26F, 0.34F, 26.0F, 18.0F, 28.0F,
            "ah-64", "apache", "阿帕奇", "ah64d"));

    public final String key;
    public final EntityType<?> type;
    /** 旋翼机：没有抬轮速度，起飞靠总距。 */
    public final boolean helo;
    /** 抬轮速度（格/t）。helo 忽略。 */
    public final float rotateSpeed;
    /** 爬升段目标速度（格/t）。 */
    public final float climbSpeed;
    /** 巡航目标速度（格/t）。 */
    public final float cruiseSpeed;
    /** 坡度上限（度）。 */
    public final float bankLimitDeg;
    /** 俯仰上限（度）：爬升与地形拉起都不越过它。 */
    public final float pitchLimitDeg;
    /** 相对地面的巡航高度（格）。 */
    public final float cruiseAlt;
    /** 别名（含中文名），全部小写。 */
    public final Set<String> aliases;

    private BotProfile(String key, EntityType<?> type, boolean helo,
                       float rotateSpeed, float climbSpeed, float cruiseSpeed,
                       float bankLimitDeg, float pitchLimitDeg, float cruiseAlt,
                       String... aliases) {
        this.key = key;
        this.type = type;
        this.helo = helo;
        this.rotateSpeed = rotateSpeed;
        this.climbSpeed = climbSpeed;
        this.cruiseSpeed = cruiseSpeed;
        this.bankLimitDeg = bankLimitDeg;
        this.pitchLimitDeg = pitchLimitDeg;
        this.cruiseAlt = cruiseAlt;
        Set<String> set = new LinkedHashSet<>();
        set.add(key);
        for (String a : aliases) {
            set.add(a.toLowerCase(Locale.ROOT));
        }
        this.aliases = set;
    }

    private static BotProfile add(BotProfile p) {
        ALL.add(p);
        return p;
    }

    /** 按机型名 / 别名解析；未知名返回 null。 */
    public static BotProfile byKey(String input) {
        if (input == null || input.isBlank()) {
            return null;
        }
        String s = input.trim().toLowerCase(Locale.ROOT);
        for (BotProfile p : ALL) {
            if (p.aliases.contains(s)) {
                return p;
            }
        }
        return null;
    }

    /** tab 补全候选（全部别名，去重后排序）。 */
    public static List<String> suggestions() {
        Set<String> out = new LinkedHashSet<>();
        for (BotProfile p : ALL) {
            out.add(p.key);
            out.addAll(p.aliases);
        }
        List<String> list = new ArrayList<>(out);
        list.sort(String::compareTo);
        return list;
    }

    /** 全部机型 key（报错时提示用）。 */
    public static String keyList() {
        StringBuilder sb = new StringBuilder();
        for (BotProfile p : ALL) {
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(p.key);
        }
        return sb.toString();
    }
}
