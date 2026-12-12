package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：请求打开发射车的弹位装填菜单。
 *
 * <p>驾驶员在车内是右键不到车体的，因此「蹲下 + 右键」只能发一条打开意图；
 * 服务端校验「确实是这台车的驾驶员，或站在 8 格内」后再 {@code openMenu}。
 * 站在车外直接蹲右键车体则由实体 {@code interact} 在服务端直接打开。
 */
public record TelAmmoOpenRequestPayload(int telId) implements FabricPacket {

    public static final PacketType<TelAmmoOpenRequestPayload> TYPE =
            PacketType.create(IcbmMod.id("tel_ammo_open"), TelAmmoOpenRequestPayload::read);

    public static TelAmmoOpenRequestPayload read(FriendlyByteBuf buf) {
        return new TelAmmoOpenRequestPayload(buf.readVarInt());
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
