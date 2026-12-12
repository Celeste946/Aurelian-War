package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：请求打开坦克的弹药架容器。
 *
 * <p>驾驶员坐在车里点不到车体，因此「按补给键」只能发一条打开意图；
 * 服务端校验「确实是这台坦克的驾驶员」后再 {@code openMenu}（与
 * {@link TelAmmoOpenRequestPayload} 同一做法）。
 */
public record TankAmmoOpenRequestPayload(int tankId) implements FabricPacket {

    public static final PacketType<TankAmmoOpenRequestPayload> TYPE =
            PacketType.create(IcbmMod.id("tank_ammo_open"), TankAmmoOpenRequestPayload::read);

    public static TankAmmoOpenRequestPayload read(FriendlyByteBuf buf) {
        return new TankAmmoOpenRequestPayload(buf.readVarInt());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.tankId);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
