package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：J-20 挂载界面的地勤补给按钮（补弹 + 机体维修）。
 *
 * <p>服务端校验距离与「停在地面」；客户端界面只是入口。
 */
public record J20LoadoutRefillPayload(int entityId) implements FabricPacket {

    public static final PacketType<J20LoadoutRefillPayload> TYPE =
            PacketType.create(IcbmMod.id("j20_loadout_refill"), J20LoadoutRefillPayload::read);

    public static J20LoadoutRefillPayload read(FriendlyByteBuf buf) {
        return new J20LoadoutRefillPayload(buf.readVarInt());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
