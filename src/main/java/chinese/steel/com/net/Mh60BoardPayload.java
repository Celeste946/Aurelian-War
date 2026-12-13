package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：请求对 MH-60M 执行「准星指向入座」（右键点击机体任一部位）。
 *
 * 为什么需要这条报文：MH-60 的碰撞箱只有 6×6×4.4，而机身长 18.7 —— 原版右键只在碰撞箱内才发得出
 * {@code ServerboundInteractPacket}，点座舱、A/B 排这些碰撞箱之外的部分客户端根本不会产生交互。
 * 客户端按整机包围盒重新投射线后改发本包；只报实体 id，座位仍由服务端用同一条视线在模型坐标里判定
 * （见 {@code Mh60Entity#seatUnderCrosshair}），客户端不掌握权威座位状态。
 */
public record Mh60BoardPayload(int entityId) implements FabricPacket {

    public static final PacketType<Mh60BoardPayload> TYPE =
            PacketType.create(IcbmMod.id("mh60_board"), Mh60BoardPayload::read);

    public static Mh60BoardPayload read(FriendlyByteBuf buf) {
        return new Mh60BoardPayload(buf.readVarInt());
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
