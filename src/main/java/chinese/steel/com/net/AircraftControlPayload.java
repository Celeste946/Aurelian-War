package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：航空器操控报文（逐 tick 发送）。
 *
 * 与 {@link TelControlPayload} 同一设计：客户端只上报意图，飞行标量状态、武器、伤害结算都在服务端。位置本身走原版载具包（{@code ServerboundMoveVehiclePacket}），与原版船/矿车同
 * 一条链路，因此不在这里重复发送坐标。
 *
 *   throttle   W/S      −1..1  前向油门（直升机 = 周期变距，固定翼 = 油门）
 *   steer      A/D      −1..1  航向（A 为正 = 左转，与原版 yaw 增大方向一致）
 *   collective Space/Ctrl −1..1 总距（正 = 上升 / 负 = 下降），固定翼用作俯仰配平
 *   action     见下方常量
 *   aimYaw     驾驶员视线世界偏航（机炮解算用）
 *   aimPitch   驾驶员视线世界俯仰
 *
 * IMPACT 动作：客户端在本地预测里撞到地形时上报（{@code collective} 字段复用为撞击速度，格/tick）。位置是客户端权威的，服务端无法从载具包反推「是被地形挡住还是正常滑行」，因此把「
 * 撞了」这一事实交给客户端上报，服务端只做数值钳制与伤害结算，与基础模组 F-16B 的 input-relay 约定一致。
 */
public record AircraftControlPayload(int entityId, float throttle, float steer,
                                     float collective, byte action,
                                     float aimYaw, float aimPitch)
        implements FabricPacket {

    public static final byte ACT_NONE = 0;
    public static final byte ACT_FIRE_PRIMARY = 1;
    public static final byte ACT_FIRE_SECONDARY = 2;
    public static final byte ACT_TOGGLE_GEAR = 3;
    public static final byte ACT_DISMOUNT = 4;
    public static final byte ACT_IMPACT = 5;
    /** 弹舱开合（B-2）。 */
    public static final byte ACT_TOGGLE_BAY = 6;
    /** 电磁静默开关（B-2）。 */
    public static final byte ACT_TOGGLE_EM_SILENT = 7;
    /**
     * 热诱弹投放（AH-64）。驾驶员走 {@code applyControl}、武器官走 {@code applyGunControl}，两条入口都接受这一个动作，双座机谁按都能放。
     */
    public static final byte ACT_FLARE = 8;

    // ---- MH-60M（运输直升机，只有驾驶员能发；乘员一律不接收本报文）----
    /** 左舱门开合。 */
    public static final byte ACT_MH60_DOOR_L = 9;
    /** 右舱门开合。 */
    public static final byte ACT_MH60_DOOR_R = 10;
    /** 左舷索降：放绳 + 本侧乘员依次下滑。 */
    public static final byte ACT_MH60_ROPE_L = 11;
    /** 右舷索降。 */
    public static final byte ACT_MH60_ROPE_R = 12;
    /** 悬停定高定点开关。 */
    public static final byte ACT_MH60_HOVER = 13;

    public static final PacketType<AircraftControlPayload> TYPE =
            PacketType.create(IcbmMod.id("aircraft_control"), AircraftControlPayload::read);

    public static AircraftControlPayload read(FriendlyByteBuf buf) {
        return new AircraftControlPayload(
                buf.readVarInt(),
                buf.readByte() / 100.0F,
                buf.readByte() / 100.0F,
                buf.readByte() / 100.0F,
                buf.readByte(),
                buf.readShort() / 10.0F,
                buf.readShort() / 10.0F);
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
        buf.writeByte(Math.round(this.throttle * 100.0F));
        buf.writeByte(Math.round(this.steer * 100.0F));
        buf.writeByte(Math.round(this.collective * 100.0F));
        buf.writeByte(this.action);
        buf.writeShort(Math.round(this.aimYaw * 10.0F));
        buf.writeShort(Math.round(this.aimPitch * 10.0F));
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
