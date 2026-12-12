package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：M1A2 坦克操控报文（逐 tick 发送）。
 *
 * <p>与 {@link TelControlPayload} 同一设计：客户端只上报意图（油门 / 转向 / 瞄准方向 /
 * 动作），行驶物理、炮塔转速、装填与弹丸全部由服务端权威推进。
 *
 * <p>动作语义：
 * <pre>
 *   0 NONE    仅驾驶与瞄准输入
 *   1 FIRE    主炮开火（服务端判装填与备弹）
 *   2 HATCH   舱盖开 / 合
 * </pre>
 *
 * <p>武器模式 / 弹种 / 机枪扳机是<b>持有型</b>字段（服务端每 tick 读当前值），
 * 与油门同一语义：停发不会复位，所以只在变化时发送即可。
 *
 * <p>⚠️ 字段顺序即协议（无版本协商），只在末尾追加。
 */
public record M1A2ControlPayload(int entityId, float throttle, float steer,
                                 float aimYaw, float aimPitch, byte action,
                                 byte weaponMode, byte shellKind, boolean mgTrigger)
        implements FabricPacket {

    public static final byte ACT_NONE = 0;
    public static final byte ACT_FIRE = 1;
    public static final byte ACT_HATCH = 2;

    public static final PacketType<M1A2ControlPayload> TYPE =
            PacketType.create(IcbmMod.id("m1a2_control"), M1A2ControlPayload::read);

    public static M1A2ControlPayload read(FriendlyByteBuf buf) {
        return new M1A2ControlPayload(
                buf.readVarInt(),
                buf.readByte() / 100.0F,
                buf.readByte() / 100.0F,
                buf.readFloat(),
                buf.readFloat(),
                buf.readByte(),
                buf.readByte(),
                buf.readByte(),
                buf.readBoolean());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
        buf.writeByte(Math.round(this.throttle * 100.0F));
        buf.writeByte(Math.round(this.steer * 100.0F));
        buf.writeFloat(this.aimYaw);
        buf.writeFloat(this.aimPitch);
        buf.writeByte(this.action);
        buf.writeByte(this.weaponMode);
        buf.writeByte(this.shellKind);
        buf.writeBoolean(this.mgTrigger);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
