package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：请求切换机载雷达频段。
 *
 * <p>只上报「哪架飞机」，不带目标频段 —— 与 {@link StealthTogglePayload} 同一约定：
 * 真实切换由服务端在 {@code requestBandToggle()} 里做（现在是简单取反，将来若加
 * 「换频段要 3 秒预热 / 消耗冷却」之类的限制，客户端不需要改）。
 */
public record RadarBandTogglePayload(int entityId) implements FabricPacket {

    public static final PacketType<RadarBandTogglePayload> TYPE =
            PacketType.create(IcbmMod.id("radar_band_toggle"), RadarBandTogglePayload::read);

    public static RadarBandTogglePayload read(FriendlyByteBuf buf) {
        return new RadarBandTogglePayload(buf.readVarInt());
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
