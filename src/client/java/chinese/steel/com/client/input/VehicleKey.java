package chinese.steel.com.client.input;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import org.lwjgl.glfw.GLFW;

import java.util.function.Function;

/**
 * 载具模态按键表的动作清单（不注册进原版 KeyMapping 池）。
 *
 * 两套键位为什么分开
 * - 基础操纵（前后左右 / 上升 / 下降 / 三个武器 / 离开载具）默认跟随原版 KeyMapping（{@link #FORWARD} 等构造器传 {@code Options::keyUp}）：玩家在「选项 → 控制」里改 W/A/S/D、
 * 空格、Shift，这里会自动跟随，普通模式的改键语义原样保留；
 * - 载具专属动作（起竖、弹舱、热诱、雷达…）只存在于本表，默认值是硬编码 GLFW 键码，玩家在 {@code VehicleKeysScreen} 里单独改，允许与任何模组的绑定重键，冲突池完全隔离。
 * 绑定解析顺序见 {@link VehicleInputMode#binding(VehicleKey)}：玩家在本模组面板里的覆盖 &gt; 原版 KeyMapping 当前键 &gt; 枚举默认键。
 *
 * 新增动作的完整步骤见 {@code docs/载具输入模态架构/02-新增快捷键指南.md}。
 */
public enum VehicleKey {

    // ---------------------------------------------------------------- 基础操纵（跟随原版绑定）
    FORWARD("vehicle_forward", o -> o.keyUp),
    BACK("vehicle_back", o -> o.keyDown),
    LEFT("vehicle_left", o -> o.keyLeft),
    RIGHT("vehicle_right", o -> o.keyRight),
    ASCEND("vehicle_ascend", o -> o.keyJump),
    DESCEND("aircraft_descend", o -> o.keySprint),
    PRIMARY("vehicle_primary", o -> o.keyAttack),
    SECONDARY("vehicle_secondary", o -> o.keyUse),
    TERTIARY("vehicle_tertiary", o -> o.keyPickItem),
    DISMOUNT("vehicle_dismount", o -> o.keyShift),

    // ---------------------------------------------------------------- 载具专属（仅本表）
    ERECT("icbm_erect", GLFW.GLFW_KEY_V),
    LOCK("icbm_lock", GLFW.GLFW_KEY_B),
    GEAR("aircraft_gear", GLFW.GLFW_KEY_G),
    BAY("aircraft_bay", GLFW.GLFW_KEY_H),
    EM_SILENT("aircraft_em_silent", GLFW.GLFW_KEY_N),
    JET_GEAR("j20_gear", GLFW.GLFW_KEY_R),
    BRAKE("j20_brake", GLFW.GLFW_KEY_X),
    FLARE("j20_flare", GLFW.GLFW_KEY_J),
    SEEK("aircraft_seek", GLFW.GLFW_KEY_Z),
    STEALTH("j20_stealth", GLFW.GLFW_KEY_C),
    RADAR_BAND("j20_radar_band", GLFW.GLFW_KEY_M),
    SWEEP_IN("f14_sweep_in", GLFW.GLFW_KEY_RIGHT_BRACKET),
    SWEEP_OUT("f14_sweep_out", GLFW.GLFW_KEY_LEFT_BRACKET),

    /**
     * 自由视角（按住环视）：按住期间视角脱离机头方向、鼠标可 360° 环视，松开后视线快速回中。默认左 Alt，原版无绑定，且不与本表其他动作重键。
     *
     * 只影响视角，不改变机体航向：飞行操纵仍是 W/S/A/D。实现见 {@code JetCameraFollower.onFrame} 的第一人称分支。
     */
    FREE_LOOK("aircraft_free_look", GLFW.GLFW_KEY_LEFT_ALT),

    /**
     * 换座（AH-64 前后座 / F-14 驾驶位 ↔ RIO）。
     *
     * F-14 的滚轮已让位给武器切换（{@link chinese.steel.com.client.weapon.F14WeaponMode}），换座改绑单击键；AH-64 的滚轮换座保留不变。默认 Tab：原版是玩家列表，在载具模态内
     * 本来就被吞掉，不存在双重触发。
     */
    SEAT_SWITCH("vehicle_seat_switch", GLFW.GLFW_KEY_TAB),

    /** 坦克弹种切换（APFSDS ↔ HEAT）。默认 T：原版无绑定，且不与本表其他动作重键。 */
    TANK_SHELL_KIND("tank_shell_kind", GLFW.GLFW_KEY_T),

    /**
     * 打开坦克弹药架（补给容器）。默认 O。
     *
     * 只发「打开意图」，服务端校验驾驶员本人后 {@code openMenu}。
     */
    TANK_AMMO("tank_ammo", GLFW.GLFW_KEY_O),

    // ---------------------------------------------------------------- MH-60M（运输直升机）
    /** 左舱门开合（仅驾驶员）。默认 U。 */
    MH60_DOOR_L("mh60_door_left", GLFW.GLFW_KEY_U),
    /** 右舱门开合（仅驾驶员）。默认 Y。 */
    MH60_DOOR_R("mh60_door_right", GLFW.GLFW_KEY_Y),
    /** 左舷索降：放绳 + 本侧乘员依次下滑（仅驾驶员）。默认 I。 */
    MH60_ROPE_L("mh60_rope_left", GLFW.GLFW_KEY_I),
    /** 右舷索降（仅驾驶员）。默认 P。 */
    MH60_ROPE_R("mh60_rope_right", GLFW.GLFW_KEY_P),
    /** 悬停定高定点开关（仅驾驶员）。默认 K。 */
    MH60_HOVER("mh60_hover", GLFW.GLFW_KEY_K);

    /** 动作总数（本地键表用定长数组按 ordinal 索引）。 */
    public static final int COUNT = values().length;

    private final String labelKey;
    private final Function<Options, KeyMapping> vanillaSource;
    private final InputConstants.Key defaultKey;

    /** 跟随原版 KeyMapping 的基础操纵键。 */
    VehicleKey(String labelKey, Function<Options, KeyMapping> vanillaSource) {
        this.labelKey = labelKey;
        this.vanillaSource = vanillaSource;
        this.defaultKey = null;
    }

    /** 独立默认键（只在玩家未覆盖、且没有原版来源时使用）。 */
    VehicleKey(String labelKey, int glfwKey) {
        this.labelKey = labelKey;
        this.vanillaSource = null;
        this.defaultKey = InputConstants.Type.KEYSYM.getOrCreate(glfwKey);
    }

    /** 面板显示用的本地化键。 */
    public String labelKey() {
        return "key.chinas-heavy-duty-steel-vehicles." + labelKey;
    }

    /** 原版 KeyMapping 来源；专属动作为 null。 */
    public KeyMapping vanillaSource(Options options) {
        return options == null || vanillaSource == null ? null : vanillaSource.apply(options);
    }

    /** 硬编码默认键；跟随原版的动作返回 null。 */
    public InputConstants.Key defaultKey() {
        return defaultKey;
    }
}
