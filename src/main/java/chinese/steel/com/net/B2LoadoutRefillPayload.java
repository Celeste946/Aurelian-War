package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：请求把 B-2 弹舱装满（地勤补给）。
 *
 * <p>服务端会校验「玩家在机体 8 格内 + 载具停在地面」，不满足直接忽略。
 */
public record B2LoadoutRefillPayload(int entityId) implements FabricPacket {

    public static final PacketType<B2LoadoutRefillPayload> TYPE =
            PacketType.create(IcbmMod.id("b2_loadout_refill"), B2LoadoutRefillPayload::read);

    public static B2LoadoutRefillPayload read(FriendlyByteBuf buf) {
        return new B2LoadoutRefillPayload(buf.readVarInt());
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
