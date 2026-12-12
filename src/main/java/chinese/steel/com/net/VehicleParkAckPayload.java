package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 服务端 → 客户端：下机末态（驻机）回执。
 *
 * <p>这是客户端「驻机保护窗口」的解除信号：在收到本条回执之前，客户端会丢弃机体上
 * 那些<b>在服务端采纳末态之前发出</b>的滞后位置包，避免「先被拽回、再弹回」的双跳。
 *
 * <p>服务端按 {@code seq} 原样回显，客户端只处理最新序号，旧回执直接丢弃。
 * 若服务端校验失败（玩家不是刚下机的驾驶员、距离过远、数值非法等），
 * {@code accepted = false}：客户端仅解除保护，接受服务端的真实位置。
 */
public record VehicleParkAckPayload(int entityId, int seq, boolean accepted,
                                    double x, double y, double z)
        implements FabricPacket {

    public static final PacketType<VehicleParkAckPayload> TYPE =
            PacketType.create(IcbmMod.id("vehicle_park_ack"), VehicleParkAckPayload::read);

    public static VehicleParkAckPayload read(FriendlyByteBuf buf) {
        return new VehicleParkAckPayload(buf.readVarInt(), buf.readVarInt(),
                buf.readBoolean(), buf.readDouble(), buf.readDouble(), buf.readDouble());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
        buf.writeVarInt(this.seq);
        buf.writeBoolean(this.accepted);
        buf.writeDouble(this.x);
        buf.writeDouble(this.y);
        buf.writeDouble(this.z);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
