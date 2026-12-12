package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * J-20 客户端 → 服务端：座舱视角的导弹锁定结果。
 *
 * <p>只在<b>锁定状态发生变化</b>时发送（以及 10 tick 一次的保活），不是逐 tick 流量：
 * 锁定是「持续按 [Z] 把目标压在视线锥里 1 秒」的交互结果，服务端只需要最终结论。
 *
 * <p>{@code targetId = -1} 表示解除锁定（松键 / 目标超出视线锥 / 目标死亡 / 遮挡）。
 * 服务端把它当作「下一发导弹的制导目标首选」，仍然会做一次合法性校验
 * （存活、距离、视线夹角、遮挡），不信任客户端给的任意实体。
 */
public record J20SeekPayload(int entityId, int targetId) implements FabricPacket {

    public static final int NO_TARGET = -1;

    public static final PacketType<J20SeekPayload> TYPE =
            PacketType.create(IcbmMod.id("j20_seek"), J20SeekPayload::read);

    public static J20SeekPayload read(FriendlyByteBuf buf) {
        return new J20SeekPayload(buf.readVarInt(), buf.readVarInt());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
        buf.writeVarInt(this.targetId);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
