package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：请求刷新导弹车的可打击范围。
 *
 * <p>只在<b>打开打击地图时</b>发一次（不是逐 tick）：范围由「在线玩家已加载的区块」
 * 决定，秒级变化对选点没有意义，反而会无谓地推 9 字节/人 × 每次开图的流量。
 * 服务端会校验发送者确实是这台车的驾驶员，避免旁观者拉取地图范围。
 */
public record TelStrikeAreaRequestPayload(int telId) implements FabricPacket {

    public static final PacketType<TelStrikeAreaRequestPayload> TYPE =
            PacketType.create(IcbmMod.id("tel_strike_area_req"),
                    TelStrikeAreaRequestPayload::read);

    public static TelStrikeAreaRequestPayload read(FriendlyByteBuf buf) {
        return new TelStrikeAreaRequestPayload(buf.readVarInt());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.telId);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
