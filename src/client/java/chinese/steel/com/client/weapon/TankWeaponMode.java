package chinese.steel.com.client.weapon;

import chinese.steel.com.entity.tank.M1A2Entity;
import chinese.steel.com.entity.tank.TankShellEntity;
import net.minecraft.client.Minecraft;

/**
 * <b>坦克武器模式 / 弹种的客户端意图</b>。
 *
 * <h2>为什么不能「切完就按同步槽上报」</h2>
 * 模式与弹种是<b>绝对值</b>字段：客户端每 tick 上报「我想要哪个模式」。若滚轮切换后
 * 直接读同步槽再上报，而服务端的回写要晚 1~2 tick 到达，客户端就会在第 N+1 tick
 * 把<b>旧模式</b>再发一次 —— 服务端照单全收，切换被当场撤销（表现为「滚轮偶尔没反应」）。
 *
 * <p>因此这里保留一份<b>期望值</b>：切换时写入，之后一直上报期望值，直到服务端同步槽
 * 与之相同（= 已确认）才作废；换乘 / 下车 / 开界面时整份清零。
 *
 * <p>滚轮去抖：触控板 / 高分辨率滚轮一次滚动会连发多格，限制
 * {@value #TOGGLE_COOLDOWN_MS} ms 内只生效一次，否则连滚两格等于切回原模式。
 */
public final class TankWeaponMode {

    /** 两次切换之间的最短间隔（毫秒）。 */
    private static final long TOGGLE_COOLDOWN_MS = 250L;
    /** 未确认（-1 = 跟随服务端）。 */
    private static final byte UNSET = -1;

    private static boolean pendingToggle;
    private static long lastToggleAt;
    private static byte desiredMode = UNSET;
    private static byte desiredKind = UNSET;

    private TankWeaponMode() {
    }

    /** 滚轮事件入口：返回是否消费了这次滚动。 */
    public static boolean onScroll(double yOffset) {
        if (yOffset == 0.0D) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen != null) {
            return false;
        }
        if (!(mc.player.getVehicle() instanceof M1A2Entity)) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastToggleAt < TOGGLE_COOLDOWN_MS) {
            return true;   // 吞掉但不重复切换
        }
        lastToggleAt = now;
        pendingToggle = true;
        return true;
    }

    /** 取走一次「切换武器模式」意图。 */
    public static boolean consumeToggle() {
        if (!pendingToggle) {
            return false;
        }
        pendingToggle = false;
        return true;
    }

    /**
     * 本 tick 该上报的武器模式：未确认的期望值优先，否则跟随服务端同步槽。
     */
    public static byte mode(byte serverMode) {
        if (desiredMode != UNSET && desiredMode == serverMode) {
            desiredMode = UNSET;   // 服务端已确认
        }
        return desiredMode != UNSET ? desiredMode : serverMode;
    }

    /** 在当前生效模式上翻转一次（写入期望值）。 */
    public static void toggleMode(byte serverMode) {
        byte current = mode(serverMode);
        desiredMode = (byte) (current == M1A2Entity.WEAPON_COAX_MG
                ? M1A2Entity.WEAPON_MAIN_GUN : M1A2Entity.WEAPON_COAX_MG);
    }

    /** 本 tick 该上报的弹种（语义同 {@link #mode(byte)}）。 */
    public static byte kind(byte serverKind) {
        if (desiredKind != UNSET && desiredKind == serverKind) {
            desiredKind = UNSET;
        }
        return desiredKind != UNSET ? desiredKind : serverKind;
    }

    /** 在当前生效弹种上翻转一次（写入期望值）。 */
    public static void toggleKind(byte serverKind) {
        byte current = kind(serverKind);
        desiredKind = (byte) (current == TankShellEntity.KIND_HEAT
                ? TankShellEntity.KIND_APFSDS : TankShellEntity.KIND_HEAT);
    }

    /** 换乘 / 下车 / 开界面：丢弃所有未确认的意图，避免把上一台车的期望带过来。 */
    public static void reset() {
        pendingToggle = false;
        desiredMode = UNSET;
        desiredKind = UNSET;
    }
}
