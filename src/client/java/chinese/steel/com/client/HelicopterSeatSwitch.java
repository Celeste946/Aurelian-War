package chinese.steel.com.client;

import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.net.SeatSwitchPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;

/**
 * <b>双座载具换座输入</b>：坐在 AH-64 / F-14 上滚动鼠标滚轮 → 在驾驶位 / 副驾驶位之间切换。
 *
 * <h2>为什么在客户端也做一次冷却</h2>
 * 服务端有权威冷却（{@code Ah64Entity.F14Entity.SEAT_SWITCH_COOLDOWN}），但只靠服务端的话，
 * 滚一下滚轮就会连发几个包、每个都被拒；更糟的是冷却期间的滚轮会漏回原版，
 * 变成「换座失败但快捷栏跳了格」。这里在客户端就吞掉冷却期的滚轮，并压掉重复发包。
 *
 * <h2>为什么吞掉滚轮而不是放行</h2>
 * 放行会让「换座冷却中」的滚轮静默改变选中物品，玩家无法理解为什么手上东西变了。
 * 驾驶时快捷栏本来也用不上，吞掉更干净。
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

    private HelicopterSeatSwitch() {
    }
}
