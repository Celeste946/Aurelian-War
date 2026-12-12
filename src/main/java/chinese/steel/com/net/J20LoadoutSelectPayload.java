package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：在 J-20 挂载界面 / 弹药舱界面里选定弹种型号。
 *
 * <p>型号已改为由弹药舱内容推导（装什么打什么），本包保留只为兼容旧客户端：
 * 服务端收到后不再接受外部指定型号，只把实体上的型号字段重新对齐到弹舱内容
 * （见 {@code J20Entity#setSramModel} / {@code #setAamModel}）。
 * 两个字段同一包发送：界面是「一次确认整套挂载」，分两个包会在半途失败时留下
 * 格斗弹已换、中距弹没换的中间态。
 *
 * <p>服务端校验「玩家在机体 8 格内且机体在地面」才写入 —— 换装是地勤动作，
 * 空中切换等于无限弹药。
 */
public record J20LoadoutSelectPayload(int entityId, int sramModel, int aamModel)
        implements FabricPacket {

    public static final PacketType<J20LoadoutSelectPayload> TYPE =
            PacketType.create(IcbmMod.id("j20_loadout_select"), J20LoadoutSelectPayload::read);

    public static J20LoadoutSelectPayload read(FriendlyByteBuf buf) {
        return new J20LoadoutSelectPayload(buf.readVarInt(), buf.readVarInt(), buf.readVarInt());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
        buf.writeVarInt(this.sramModel);
        buf.writeVarInt(this.aamModel);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
