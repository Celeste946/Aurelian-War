package chinese.steel.com.client;

import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.client.input.VehicleInputMode;
import chinese.steel.com.client.input.VehicleKey;
import chinese.steel.com.net.SeatSwitchPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;

/**
 * 双座载具换座输入：坐在 AH-64 / F-14 上滚动鼠标滚轮 → 在驾驶位 / 副驾驶位之间切换。
 *
 * 服务端有权威冷却（{@code Ah64Entity.F14Entity.SEAT_SWITCH_COOLDOWN}），但只靠服务端的话，滚一下滚轮就会连发几个包、每个都被拒；更糟的是冷却期间的滚轮会漏回原版，变成「换座失败但
 * 快捷栏跳了格」。这里在客户端就吞掉冷却期的滚轮，并压掉重复发包。
 *
 * 放行会让「换座冷却中」的滚轮静默改变选中物品，玩家无法理解为什么手上东西变了。驾驶时快捷栏本来也用不上，吞掉更干净。
 */
public final class HelicopterSeatSwitch {

    /** 与服务端一致的 2 秒冷却。 */
    private static final long COOLDOWN_NS = 2_000_000_000L;

    private static long lastSendNanos;

    /**
     * @param yOffset 滚轮增量（正 = 上滚）
     * @return true 表示这次滚轮已被换座消费（调用方应取消原版快捷栏滚动）
     */
    public static boolean onScroll(double yOffset) {
        if (yOffset == 0.0D) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.screen != null) {
            return false;
        }
        Entity vehicle = player.getVehicle();
        // 只处理 AH-64。F-14 的滚轮已改给武器切换（F14WeaponMode），
        // 它的换座改由 F14ControlHandler 消费 VehicleKey.SEAT_SWITCH（默认 Tab）。
        if (!(vehicle instanceof Ah64Entity)) {
            return false;
        }
        if (vehicle.isRemoved()) {
            return false;
        }
        long now = System.nanoTime();
        if (now - lastSendNanos < COOLDOWN_NS) {
            return true;
        }
        lastSendNanos = now;
        ClientPlayNetworking.send(new SeatSwitchPayload(vehicle.getId()));
        return true;
    }

    /**
     * 客户端每 tick 调用：AH-64 上按 {@link VehicleKey#SEAT_SWITCH}（默认 Tab）换座。
     *
     * <p>此前 AH-64 只接了滚轮（{@link #onScroll}），Tab 完全没消费 —— F-14 的 Tab 换座
     * 由 {@code F14ControlHandler} 处理，AH-64 被漏掉了。与滚轮共用同一个 2 秒客户端冷却。
     *
     * <p>⛔ 只有坐在 AH-64 上才 {@code consumeClick}：否则会把 F-14 等其它机型的那次
     * Tab 点击偷走（{@code consumeClick} 是一次性消费）。
     */
    public static void tick(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null || mc.screen != null) {
            return;
        }
        Entity vehicle = player.getVehicle();
        if (!(vehicle instanceof Ah64Entity) || vehicle.isRemoved()) {
            return;
        }
        if (!VehicleInputMode.consumeClick(VehicleKey.SEAT_SWITCH)) {
            return;
        }
        long now = System.nanoTime();
        if (now - lastSendNanos < COOLDOWN_NS) {
            return;
        }
        lastSendNanos = now;
        ClientPlayNetworking.send(new SeatSwitchPayload(vehicle.getId()));
    }

    private HelicopterSeatSwitch() {
    }
}
