package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 服务端 → 客户端：请求打开 J-20 挂载界面（对齐 {@link B2LoadoutOpenPayload}）。
 *
 * <p>实体类在主源集不能引用客户端 Screen 类：服务端校验「蹲下右键的是谁」后
 * 下发本包，客户端收到才开界面 —— 服务端权威 + split source sets 两头兼顾。
 */
public record J20LoadoutOpenPayload(int entityId) implements FabricPacket {

    public static final PacketType<J20LoadoutOpenPayload> TYPE =
            PacketType.create(IcbmMod.id("j20_loadout_open"), J20LoadoutOpenPayload::read);

    public static J20LoadoutOpenPayload read(FriendlyByteBuf buf) {
        return new J20LoadoutOpenPayload(buf.readVarInt());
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
