package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * J-20 客户端 → 服务端 的飞行输入报文（对齐主包 {@code FlightInputPayload} 架构）。
 *
 * <p>报文体：
 * <pre>
 *   varint entityId
 *   byte   pitch  (-100..100；按住 W/S 的原始状态，FlightModel 内累加为杆量)
 *   byte   turn   (-100..100；按住 A/D 的原始状态，FlightModel 内累加为目标坡度)
 *   byte   yaw    (-100..100；按住 Q/E 的原始状态，FlightModel 内累加为方向舵)
 *   short  actions（位掩码，见 FlightInput.ACT_*；bit 9/10 = 武器开火）
 *   short  aimPitch（鼠标视线俯仰 ×100，1/100 度）
 *   short  aimYaw  （鼠标视线偏航 ×100，1/100 度）
 * </pre>
 *
 * <p>⚠️ aim 两字段是 2026-11-29 追加在<b>末尾</b>的：协议只允许末尾追加，
 * 旧字段序保持不变。
 *
 * <p>⚠️ actions 是 short 而非 byte：本扩展包的武器开火位占用 bit 9/10，
 * 按 byte 收发会被截断。
 */
public record J20FlightInputPayload(int entityId, float pitch, float turn, float yaw, int actions,
                                    float aimPitch, float aimYaw)
        implements FabricPacket {

    public static final PacketType<J20FlightInputPayload> TYPE =
            PacketType.create(IcbmMod.id("j20_input"), J20FlightInputPayload::read);

    public J20FlightInputPayload {
    }

    public static J20FlightInputPayload read(FriendlyByteBuf buf) {
        return new J20FlightInputPayload(
                buf.readVarInt(),
                buf.readByte() / 100.0F,
                buf.readByte() / 100.0F,
                buf.readByte() / 100.0F,
                buf.readShort() & 0xFFFF,
                buf.readShort() / 100.0F,
                buf.readShort() / 100.0F);
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
        buf.writeByte((byte) Math.round(this.pitch * 100.0F));
        buf.writeByte((byte) Math.round(this.turn * 100.0F));
        buf.writeByte((byte) Math.round(this.yaw * 100.0F));
        buf.writeShort((short) this.actions);
        buf.writeShort((short) Math.round(this.aimPitch * 100.0F));
        buf.writeShort((short) Math.round(this.aimYaw * 100.0F));
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
