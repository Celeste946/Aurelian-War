package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 服务端 → 客户端：打开 1130 近防炮火控面板。
 *
 * 与 {@link B2LoadoutOpenPayload} 同一条管线：实体类在主源集不能直接 new Screen，
 * 服务端在 {@code interact} 里只发「打开意图」，客户端找到实体后自行 setScreen。
 */
public record CiwsOpenScreenPayload(int entityId) implements FabricPacket {

    public static final PacketType<CiwsOpenScreenPayload> TYPE =
            PacketType.create(IcbmMod.id("ciws_open_screen"), CiwsOpenScreenPayload::read);

    public static CiwsOpenScreenPayload read(FriendlyByteBuf buf) {
        return new CiwsOpenScreenPayload(buf.readVarInt());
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
