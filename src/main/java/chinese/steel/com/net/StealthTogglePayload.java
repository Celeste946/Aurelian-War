package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：请求切换主动隐身。
 *
 * <p>只上报「哪架飞机」，不带任何期望结果：是否真的开启由服务端按能量、冷却、
 * 机型能力判定（{@link chinese.steel.com.entity.StealthState#toggle()}）。
 */
public record StealthTogglePayload(int entityId) implements FabricPacket {

    public static final PacketType<StealthTogglePayload> TYPE =
            PacketType.create(IcbmMod.id("stealth_toggle"), StealthTogglePayload::read);

    public static StealthTogglePayload read(FriendlyByteBuf buf) {
        return new StealthTogglePayload(buf.readVarInt());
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
