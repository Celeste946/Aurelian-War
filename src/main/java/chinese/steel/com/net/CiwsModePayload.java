package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：切换 1130 近防炮的工作模式（火控面板按钮）。
 *
 * - {@code MODE_MANUAL}：请求登炮操作。服务端复核「8 格内 + 无人骑乘 + 未损毁」后让玩家
 *   startRiding 并切手动模式；
 * - {@code MODE_IDLE}：停机。有人骑乘时只接受操作员本人（不能把别人从炮位上踢下来）。
 */
public record CiwsModePayload(int entityId, byte mode) implements FabricPacket {

    public static final PacketType<CiwsModePayload> TYPE =
            PacketType.create(IcbmMod.id("ciws_mode"), CiwsModePayload::read);

    public static CiwsModePayload read(FriendlyByteBuf buf) {
        return new CiwsModePayload(buf.readVarInt(), buf.readByte());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
        buf.writeByte(this.mode);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
