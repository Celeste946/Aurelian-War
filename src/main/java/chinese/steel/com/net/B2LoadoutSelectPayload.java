package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：在 B-2 挂载界面里选定弹种。
 *
 * <p>服务端会校验「玩家确实在机体附近」再写入同步字段，客户端不能凭空改别人的挂载。
 */
public record B2LoadoutSelectPayload(int entityId, int bombType) implements FabricPacket {

    public static final PacketType<B2LoadoutSelectPayload> TYPE =
            PacketType.create(IcbmMod.id("b2_loadout_select"), B2LoadoutSelectPayload::read);

    public static B2LoadoutSelectPayload read(FriendlyByteBuf buf) {
        return new B2LoadoutSelectPayload(buf.readVarInt(), buf.readVarInt());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
        buf.writeVarInt(this.bombType);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
