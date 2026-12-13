package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：1130 近防炮手动操控（骑乘操作员逐 tick 上报）。
 *
 * 与 {@link M1A2ControlPayload} 同一语义：视角与扳机全部客户端上报、服务端权威执行——
 * 炮塔按回旋/俯仰速度限速转向，扳机受热量与点射节奏约束。服务端按「本包维持 4 tick」
 * 做松扳机超时：界面打开、切窗口或掉线时不再续包，炮塔自动停火。
 */
public record CiwsManualControlPayload(int entityId, float yaw, float pitch,
                                       boolean fire) implements FabricPacket {

    public static final PacketType<CiwsManualControlPayload> TYPE =
            PacketType.create(IcbmMod.id("ciws_manual_control"), CiwsManualControlPayload::read);

    public static CiwsManualControlPayload read(FriendlyByteBuf buf) {
        return new CiwsManualControlPayload(buf.readVarInt(), buf.readFloat(), buf.readFloat(),
                buf.readBoolean());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
        buf.writeFloat(this.yaw);
        buf.writeFloat(this.pitch);
        buf.writeBoolean(this.fire);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
