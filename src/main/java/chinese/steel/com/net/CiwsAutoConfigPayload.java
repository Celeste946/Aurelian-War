package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：保存 1130 近防炮自动模式配置并启用。
 *
 * 界面只是「读同步字段 + 发包」的薄壳；服务端复核距离、掩码与半径后写同步槽
 * （bit0 拦截导弹 / bit1 攻击敌对生物）。{@code mask == 0} 直接忽略——
 * 「自动模式必须先配置目标类型才能工作」在服务端强制，客户端按钮禁用只是提示。
 */
public record CiwsAutoConfigPayload(int entityId, int mask, int range) implements FabricPacket {

    public static final PacketType<CiwsAutoConfigPayload> TYPE =
            PacketType.create(IcbmMod.id("ciws_auto_config"), CiwsAutoConfigPayload::read);

    public static CiwsAutoConfigPayload read(FriendlyByteBuf buf) {
        return new CiwsAutoConfigPayload(buf.readVarInt(), buf.readByte(), buf.readVarInt());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
        buf.writeByte(this.mask);
        buf.writeVarInt(this.range);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
