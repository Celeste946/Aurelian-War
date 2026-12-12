package chinese.steel.com.client;

import chinese.steel.com.client.input.VehicleInputMode;
import chinese.steel.com.client.input.VehicleKey;
import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.net.DismountIntentPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/**
 * <b>飞机离机输入（所有机型统一）</b>：客户端只发「离机意图」，不发落点。
 *
 * <h2>按键语义</h2>
 * <ul>
 *   <li><b>地面</b>：按一次 Shift 直接普通离机；</li>
 *   <li><b>空中第一次按 Shift</b>：不立即下机，提示「再按一次确认」；</li>
 *   <li><b>空中 20 tick 内第二次按 Shift</b>：普通离机；</li>
 *   <li><b>空中双击 Shift（间隔 ≤8 tick）</b>：弹射离机（沿机体局部 UP 抛出）。</li>
 * </ul>
 *
 * <p>这样做是为了避免「高速飞行中误触 Shift 直接坠落」，同时把弹射与普通离机
 * 收口到同一条服务端权威管线（{@code AircraftDismount}）。
 *
 * <h2>为什么不在客户端直接 {@code stopRiding()}</h2>
 * 下机落点要考虑机体姿态（倒飞/侧飞）、碰撞、攀爬方块、速度继承与无敌帧；
 * 这些只能由服务端在权威状态下计算。客户端只把「看到的机体末态」一并上报，
 * 供服务端消除 1 tick 副本滞后。
 */
public final class AircraftDismountInput {

    /** 空中确认窗口（tick）。 */
    private static final int CONFIRM_TICKS = 20;
    /** 双击判定窗口（tick）：第二次按下与第一次的间隔小于此值 = 弹射。 */
    private static final int DOUBLE_TAP_TICKS = 8;

    private static int confirmTicks;
    private static int lastPressTick;
    private static int lastVehicleId = -1;

    public static void tick(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null || mc.screen != null) {
            reset();
            return;
        }
        Entity vehicle = player.getVehicle();
        if (!isAircraft(vehicle)) {
            reset();
            return;
        }
        if (vehicle.getId() != lastVehicleId) {
            reset();
            lastVehicleId = vehicle.getId();
        }
        if (confirmTicks > 0) {
            confirmTicks--;
        }
        while (VehicleInputMode.consumeClick(VehicleKey.DISMOUNT)) {
            onPress(player, vehicle);
        }
    }

    private static void onPress(LocalPlayer player, Entity vehicle) {
        // 地面离机不需要确认：单按即走
        if (vehicle.onGround()) {
            sendIntent(vehicle, false);
            confirmTicks = 0;
            return;
        }
        int now = player.tickCount;
        if (confirmTicks > 0) {
            boolean quick = !vehicle.onGround() && now - lastPressTick <= DOUBLE_TAP_TICKS;
            sendIntent(vehicle, quick);
            confirmTicks = 0;
            return;
        }
        confirmTicks = CONFIRM_TICKS;
        lastPressTick = now;
        player.displayClientMessage(
                Component.literal("再按一次 Shift 确认离机 · 双击 Shift 弹射"), true);
    }

    private static void sendIntent(Entity vehicle, boolean eject) {
        Vec3 pos = vehicle.position();
        Vec3 vel = vehicle.getDeltaMovement();
        // 姿态：F-14 / J-20 用四元数精确传递；AH-64 / B-2 由服务端 park 末态
        // 携带本地 pitch/roll，这里给单位四元数即可。
        float qx = 0.0F;
        float qy = 0.0F;
        float qz = 0.0F;
        float qw = 1.0F;
        Quaternionf q = null;
        if (vehicle instanceof F14Entity tomcat) {
            q = tomcat.orientation();
        } else if (vehicle instanceof J20Entity jet) {
            q = jet.orientation();
        } else if (vehicle instanceof F22Entity raptor) {
            q = raptor.orientation();
        }
        if (q != null) {
            qx = q.x;
            qy = q.y;
            qz = q.z;
            qw = q.w;
        }
        // 冻结本地预测：从这一 tick 到真正下机（乘客包到达）之间，客户端不再推进
        // 本地物理。否则高速飞行时客户端会多飞 1~3 tick，而服务端采纳的是**发意图
        // 这一刻**的坐标 —— 停止预测的瞬间机体就会向后拉回（离机瞬移）。
        if (vehicle instanceof F14Entity tomcat) {
            tomcat.markDismountPending();
        } else if (vehicle instanceof J20Entity jet) {
            jet.markDismountPending();
        } else if (vehicle instanceof F22Entity raptor) {
            raptor.markDismountPending();
        } else if (vehicle instanceof AbstractAircraftEntity air) {
            air.markDismountPending();
        }
        ClientPlayNetworking.send(new DismountIntentPayload(
                vehicle.getId(), eject,
                pos.x, pos.y, pos.z,
                vel.x, vel.y, vel.z,
                qx, qy, qz, qw));
    }

    private static boolean isAircraft(Entity vehicle) {
        return vehicle instanceof AbstractAircraftEntity
                || vehicle instanceof J20Entity
                || vehicle instanceof F14Entity
                || vehicle instanceof F22Entity;
    }

    private static void reset() {
        confirmTicks = 0;
        lastPressTick = 0;
        lastVehicleId = -1;
    }

    private AircraftDismountInput() {
    }
}
