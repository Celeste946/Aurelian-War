package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：装填窗口里的操作。
 *
 * <pre>
 *   INSERT  invSlot 背包槽位号 → 把该槽的导弹按背包规则自动排入四个弹位
 *   EJECT   slot    把该弹位的导弹退回背包（slot &lt; 0 = 当前选中格；背包满则掉在车旁）
 *   SELECT  slot    选中弹位（发射取这一格，HUD 显示这一格）
 * </pre>
 *
 * <p>服务端校验三件事：发送者在这台车 8 格内（或就是驾驶员）、槽位里的物品确实是
 * {@code MissileItem}、弹位交换后不复制物品（先扣背包再放弹位）。客户端不参与判定。
 */
public record TelMissileSlotPayload(int telId, byte action, int invSlot, int slot)
        implements FabricPacket {

    public static final byte ACTION_INSERT = 0;
    public static final byte ACTION_EJECT = 1;
    public static final byte ACTION_SELECT = 2;

    public static final PacketType<TelMissileSlotPayload> TYPE =
            PacketType.create(IcbmMod.id("tel_missile_slot"), TelMissileSlotPayload::read);

    public static TelMissileSlotPayload read(FriendlyByteBuf buf) {
        return new TelMissileSlotPayload(buf.readVarInt(), buf.readByte(),
                buf.readVarInt(), buf.readVarInt());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.telId);
        buf.writeByte(this.action);
        buf.writeVarInt(this.invSlot);
        buf.writeVarInt(this.slot);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
