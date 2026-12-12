package chinese.steel.com.client.input;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.TelLauncherEntity;
import chinese.steel.com.entity.Type1130Entity;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * <b>自定义模态上下文</b>：坐在本模组的载具上时，把整个输入切到一个独立模式。
 *
 * <h2>为什么不再用全局 KeyMapping 驱动载具</h2>
 * 原实现把所有载具动作注册成 {@link KeyMapping}，靠 {@code consumeClick()} 轮询：
 * <ul>
 *   <li>按键设置里出现一堆属于载具的条目，与主包 / 其他模组争抢同一个冲突池；</li>
 *   <li>点击是<b>计数式积压</b>的，换乘后会把别的载具上按过的键一次性回放；</li>
 *   <li>与主包同语义的 Q/E/R/X/J 需要反射合并实例，仍然是「改别人的绑定」。</li>
 * </ul>
 *
 * <h2>新架构</h2>
 * <ul>
 *   <li><b>普通模式</b>：一个都不额外拦截，原版与其他模组的 KeyMapping 完全不动；</li>
 *   <li><b>载具模态</b>（{@link #isActive()}）：由 {@code KeyboardHandlerMixin} /
 *       {@code MouseHandlerMixin} 挂在 GLFW 原始事件上，<b>早于</b>原版
 *       {@code KeyMapping.set/click}：</li>
 *   <li>属于载具键表的键 → 只喂给本表（{@link VehicleKey}），原版回调不再触发；</li>
 *   <li>不在键表里的键 → 按 {@link #passthrough} 的选择性屏蔽策略处理
 *       （放行聊天/指令/ESC/F1-F3/F11/第三人称，其余移动、物品栏、攻击全部吞掉）；</li>
 *   <li><b>退出载具</b>：标记关闭、原始输入不再拦截，原版/其他模组按键逐位复原。</li>
 * </ul>
 *
 * <h2>按住 / 连按 / 消抖</h2>
 * 本表自己维护每个动作的 down 与 clickCount：按下沿 +1（不吃 GLFW_REPEAT），
 * {@link #consumeClick} 递减。模态开启/关闭时整表清零，因此不存在跨载具积压。
 *
 * <p>架构与新增加键步骤见 {@code docs/载具输入模态架构/}。
 */
public final class VehicleInputMode {

    // ---------------------------------------------------------------- 配置

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_FILE = FabricLoader.getInstance().getConfigDir()
            .resolve("chinas-heavy-duty-steel-vehicles-keys.json");
    /** 玩家在独立面板里的覆盖（只存显式改过的动作）。 */
    private static final Map<VehicleKey, InputConstants.Key> OVERRIDES =
            new EnumMap<>(VehicleKey.class);

    // ---------------------------------------------------------------- 本地键表状态

    private static final boolean[] DOWN = new boolean[VehicleKey.COUNT];
    private static final int[] CLICKS = new int[VehicleKey.COUNT];
    /** 物理键 → 绑定到它的动作（允许一个物理键绑多个动作）。 */
    private static final Map<InputConstants.Key, List<VehicleKey>> BOUND = new HashMap<>();

    /** 模态标记：{@code true} 表示当前输入整体归载具所有。 */
    private static boolean active;
    /**
     * 原版 Shift 下机通道的镜像状态。
     *
     * <p>服务端每 tick 用 {@code ServerboundPlayerInputPacket} 覆盖 shiftKeyDown，
     * 单独发 Shift 状态包会被冲掉；因此模态的离机键直接镜像到
     * {@code options.keyShift.isDown()}，由原版链路完成下机（详见
     * {@link #syncVanillaShiftDismount}）。
     */
    private static boolean shiftForwarded;
    /** 打开独立按键面板的原版 KeyMapping（属于「普通模式」那一套，不参与载具键表）。 */
    private static KeyMapping openKey;

    // ---------------------------------------------------------------- 生命周期

    public static void init() {
        loadConfig();
        openKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.chinas-heavy-duty-steel-vehicles.vehicle_keys",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_F9,
                "category.chinas-heavy-duty-steel-vehicles"));
        rebuildIndex();
    }

    /** 面板打开请求：由 {@code IcbmClient} 在 START_CLIENT_TICK 消费。 */
    public static boolean consumeOpenRequest() {
        return openKey != null && openKey.consumeClick();
    }

    /**
     * 当前是否处于载具模态。
     *
     * <p>每次查询都顺手校验一次状态机：上/下载具、开/关界面都会在这里推进，
     * 因此输入钩子不需要依赖 tick 的先后顺序。
     */
    public static boolean isActive() {
        refresh();
        return active;
    }

    private static void refresh() {
        Minecraft mc = Minecraft.getInstance();
        boolean want = mc.screen == null
                && mc.player != null
                && isOurVehicle(mc.player.getVehicle());
        if (want == active) {
            return;
        }
        active = want;
        clearStates();
        // 进出模态时清空所有原版 KeyMapping 的按下态：
        // 进入时防止「上机前按住的键」卡住；退出时防止被吞掉的松手事件留下悬挂状态。
        KeyMapping.releaseAll();
        if (want) {
            rebuildIndex();
        }
    }

    private static boolean isOurVehicle(Entity vehicle) {
        return vehicle instanceof TelLauncherEntity
                || vehicle instanceof AbstractAircraftEntity   // AH-64 / B-2
                || vehicle instanceof J20Entity
                || vehicle instanceof F14Entity
                || vehicle instanceof F22Entity
                || vehicle instanceof Type1130Entity
                || vehicle instanceof chinese.steel.com.entity.tank.M1A2Entity;
    }

    // ---------------------------------------------------------------- 原始输入钩子

    /**
     * GLFW 原始键盘事件（{@code KeyboardHandler.keyPress} 的 HEAD）。
     *
     * @return {@code true} 表示事件已被模态消费，调用方应取消原版处理
     */
    public static boolean onRawKey(int key, int scanCode, int action) {
        refresh();
        if (!active) {
            return false;
        }
        if (action == GLFW.GLFW_PRESS || action == GLFW.GLFW_RELEASE) {
            apply(InputConstants.getKey(key, scanCode), action == GLFW.GLFW_PRESS);
        }
        return !passthrough(key, scanCode);
    }

    /**
     * GLFW 原始鼠标按键事件（{@code MouseHandler.onPress} 的 HEAD）。
     *
     * @return {@code true} 表示事件已被模态消费
     */
    public static boolean onRawMouse(int button, int action) {
        refresh();
        if (!active) {
            return false;
        }
        if (action == GLFW.GLFW_PRESS || action == GLFW.GLFW_RELEASE) {
            apply(InputConstants.Type.MOUSE.getOrCreate(button), action == GLFW.GLFW_PRESS);
        }
        // 鼠标全部吞掉：否则原版会把左键当攻击、右键当使用、滚轮当快捷栏。
        return true;
    }

    /**
     * 模态内的选择性放行：只保留「无法在载具逻辑里重建」的原版交互。
     *
     * <ul>
     *   <li>ESC / F1 / F2 / F3 / F11：暂停、隐藏 HUD、截图、调试屏、全屏；</li>
     *   <li>聊天 / 指令：按玩家当前绑定放行（进去后界面打开，模态自动让位）；</li>
     *   <li>第三人称切换：J-20 / F-14 等仍可 F5；B-2 座舱不透明，必须吞掉；</li>
     *   <li>独立按键面板的打开键。</li>
     * </ul>
     * 其余（WASD、空格、Shift、数字栏、E、Q、F、Tab、其他模组的技能键…）一律吞掉。
     */
    private static boolean passthrough(int key, int scanCode) {
        if (key == GLFW.GLFW_KEY_ESCAPE || key == GLFW.GLFW_KEY_F1
                || key == GLFW.GLFW_KEY_F2 || key == GLFW.GLFW_KEY_F3
                || key == GLFW.GLFW_KEY_F11) {
            return true;
        }
        Minecraft mc = Minecraft.getInstance();
        Options o = mc.options;
        if (o == null) {
            return false;
        }
        if (openKey != null && openKey.matches(key, scanCode)) {
            return true;
        }
        if (o.keyChat.matches(key, scanCode) || o.keyCommand.matches(key, scanCode)) {
            return true;
        }
        if (o.keyFullscreen.matches(key, scanCode) || o.keyScreenshot.matches(key, scanCode)) {
            return true;
        }
        if (o.keyTogglePerspective.matches(key, scanCode)) {
            // B-2：整块不透明蒙皮，第一人称不可用，F5 必须由模态吃掉并钉在第三人称背面。
            return !(mc.player != null && mc.player.getVehicle() instanceof B2BomberEntity);
        }
        return false;
    }

    private static void apply(InputConstants.Key key, boolean down) {
        List<VehicleKey> bound = BOUND.get(key);
        if (bound == null) {
            return;
        }
        for (VehicleKey action : bound) {
            int i = action.ordinal();
            if (down) {
                if (!DOWN[i]) {
                    CLICKS[i]++;
                }
                DOWN[i] = true;
            } else {
                DOWN[i] = false;
            }
        }
    }

    private static void clearStates() {
        Arrays.fill(DOWN, false);
        Arrays.fill(CLICKS, 0);
    }

    // ---------------------------------------------------------------- 查询

    /** 按住查询（等价于 KeyMapping#isDown，但读的是模态原始事件状态）。 */
    public static boolean isDown(VehicleKey key) {
        refresh();
        return active && DOWN[key.ordinal()];
    }

    /** 按下沿查询（等价于 KeyMapping#consumeClick，模态关闭时恒为 false）。 */
    public static boolean consumeClick(VehicleKey key) {
        refresh();
        if (!active) {
            return false;
        }
        int i = key.ordinal();
        if (CLICKS[i] <= 0) {
            return false;
        }
        CLICKS[i]--;
        return true;
    }

    /**
     * 把模态的「离开载具」镜像到原版 {@code keyShift}（仅地面载具如 TEL 使用）。
     *
     * <h2>为什么不能直接发 PRESS_SHIFT_KEY</h2>
     * 玩家骑乘时 {@code LocalPlayer.tick()} 每 tick 都会发送
     * {@code ServerboundPlayerInputPacket}，其中携带 {@code input.shiftKeyDown}；
     * 服务端 {@code handlePlayerInput} 会用它<b>覆盖</b> shiftKeyDown。单独补发
     * {@code PRESS_SHIFT_KEY} 会被下一帧的输入包立刻冲成 false，服务端的
     * {@code Player.rideTick()} 根本看不到按下 —— 表现就是「按 Shift 没反应」。
     *
     * <p>正确做法是把模态的离机键<b>镜像</b>到 {@code options.keyShift}：
     * {@code KeyboardInput.tick()} 读 {@code keyShift.isDown()} 写入
     * {@code input.shiftKeyDown}，原版输入包、服务端下机链路、玩家自己改键全部照旧生效。
     * 这样也支持在独立面板里把「离开载具」改成别的键。
     */
    public static void syncVanillaShiftDismount(Minecraft mc) {
        LocalPlayer player = mc.player;
        Entity vehicle = player == null ? null : player.getVehicle();
        boolean want = player != null && mc.screen == null && vehicle != null
                && !hasOwnDismount(vehicle, player)
                && isDown(VehicleKey.DISMOUNT);
        if (want == shiftForwarded) {
            return;
        }
        shiftForwarded = want;
        if (mc.options != null) {
            // 只改按下态，不点 click：下机由服务端 Player.rideTick 完成。
            mc.options.keyShift.setDown(want);
        }
    }

    /** 该座位是否有「服务端会接受的离机通道」。 */
    private static boolean hasOwnDismount(Entity vehicle, LocalPlayer player) {
        if (vehicle instanceof TelLauncherEntity tel) {
            return tel.getControllingPassenger() == player;
        }
        // 所有飞机（含副驾驶/RIO）统一走 DismountIntentPayload：
        // 客户端只发意图，服务端计算落点/速度。这里返回 true 是为了
        // 阻止原版 Shift 链路在客户端本地直接 stopRiding。
        if (vehicle instanceof AbstractAircraftEntity
                || vehicle instanceof J20Entity
                || vehicle instanceof F14Entity
                || vehicle instanceof F22Entity) {
            return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- 绑定解析 / 配置

    /** 当前生效键：面板覆盖 &gt; 原版 KeyMapping &gt; 枚举默认。 */
    public static InputConstants.Key binding(VehicleKey key) {
        InputConstants.Key override = OVERRIDES.get(key);
        if (override != null) {
            return override;
        }
        Minecraft mc = Minecraft.getInstance();
        Options options = mc != null ? mc.options : null;
        KeyMapping vanilla = key.vanillaSource(options);
        if (vanilla != null) {
            // 1.20.1 的 KeyMapping#key 是 private，且没有公开 getter。
            // 用公开的 saveString()（返回 "key.keyboard.w" / "key.mouse.left" 这类
            // 序列化名）再交给 InputConstants.getKey(String) 还原，语义与直接读
            // key 字段完全一致，且不依赖 accesswidener —— IDE / 独立 javac 编译
            // 也不会再报「'key' 具有 private 访问权限」。
            InputConstants.Key resolved = InputConstants.getKey(vanilla.saveString());
            if (resolved != null && resolved != InputConstants.UNKNOWN) {
                return resolved;
            }
        }
        InputConstants.Key fallback = key.defaultKey();
        return fallback != null ? fallback : InputConstants.UNKNOWN;
    }

    /** 是否被玩家在本面板改过（面板用来提示「已覆盖」）。 */
    public static boolean isOverridden(VehicleKey key) {
        return OVERRIDES.containsKey(key);
    }

    public static void setBinding(VehicleKey key, InputConstants.Key newKey) {
        if (newKey == null || newKey == InputConstants.UNKNOWN) {
            clearBinding(key);
            return;
        }
        OVERRIDES.put(key, newKey);
        rebuildIndex();
        saveConfig();
    }

    /** 移除覆盖，回到「跟随原版 / 默认键」。 */
    public static void clearBinding(VehicleKey key) {
        if (OVERRIDES.remove(key) != null) {
            rebuildIndex();
            saveConfig();
        }
    }

    public static void resetAll() {
        if (OVERRIDES.isEmpty()) {
            return;
        }
        OVERRIDES.clear();
        rebuildIndex();
        saveConfig();
    }

    private static void rebuildIndex() {
        BOUND.clear();
        for (VehicleKey key : VehicleKey.values()) {
            InputConstants.Key bound = binding(key);
            if (bound == null || bound == InputConstants.UNKNOWN) {
                continue;
            }
            BOUND.computeIfAbsent(bound, k -> new ArrayList<>(1)).add(key);
        }
    }

    private static void loadConfig() {
        if (!Files.exists(CONFIG_FILE)) {
            return;
        }
        try (Reader reader = Files.newBufferedReader(CONFIG_FILE)) {
            JsonObject root = GSON.fromJson(reader, JsonObject.class);
            if (root == null || !root.has("bindings")) {
                return;
            }
            JsonObject bindings = root.getAsJsonObject("bindings");
            for (String name : bindings.keySet()) {
                VehicleKey key = byName(name);
                if (key == null) {
                    continue;
                }
                InputConstants.Key bound = InputConstants.getKey(bindings.get(name).getAsString());
                if (bound != null && bound != InputConstants.UNKNOWN) {
                    OVERRIDES.put(key, bound);
                }
            }
        } catch (IOException | RuntimeException e) {
            IcbmMod.LOGGER.warn("[VehicleInputMode] 载具按键配置读取失败，使用默认值", e);
        }
    }

    private static void saveConfig() {
        JsonObject bindings = new JsonObject();
        for (Map.Entry<VehicleKey, InputConstants.Key> entry : OVERRIDES.entrySet()) {
            bindings.addProperty(entry.getKey().name(), entry.getValue().getName());
        }
        JsonObject root = new JsonObject();
        root.addProperty("version", 1);
        root.add("bindings", bindings);
        try {
            Files.createDirectories(CONFIG_FILE.getParent());
            try (Writer writer = Files.newBufferedWriter(CONFIG_FILE)) {
                GSON.toJson(root, writer);
            }
        } catch (IOException e) {
            IcbmMod.LOGGER.warn("[VehicleInputMode] 载具按键配置保存失败", e);
        }
    }

    private static VehicleKey byName(String name) {
        for (VehicleKey key : VehicleKey.values()) {
            if (key.name().equals(name)) {
                return key;
            }
        }
        return null;
    }

    private VehicleInputMode() {
    }
}
