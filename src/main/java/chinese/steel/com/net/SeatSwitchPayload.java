package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：<b>请求切换驾驶位</b>（鼠标滚轮触发）。
 *
 * <p>只上报「哪台直升机」，不带目标座位：切到哪个位置由服务端按当前座位、
 * 另一座位是否有人、以及是否在飞行中判定（见 {@code Ah64Entity#requestSeatSwitch}）。
 * 客户端不掌握权威状态，也没必要传。
 *
 * <p>2 秒冷却在<b>两端各判一次</b>：客户端拦下多余的滚轮（避免连续发包、也避免
 * 冷却期间误切快捷栏），服务端做权威校验（防作弊与丢包重发）。
 */
public record SeatSwitchPayload(int entityId) implements FabricPacket {

    public static final PacketType<SeatSwitchPayload> TYPE =
            PacketType.create(IcbmMod.id("seat_switch"), SeatSwitchPayload::read);

    public static SeatSwitchPayload read(FriendlyByteBuf buf) {
        return new SeatSwitchPayload(buf.readVarInt());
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
