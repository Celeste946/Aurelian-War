package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 服务端 → 客户端：请求打开 B-2 弹舱挂载界面。
 *
 * <p>为什么不直接在 {@code B2BomberEntity.interact} 里 {@code Minecraft.setScreen}：
 * 实体类在主源集，不能引用客户端类（split source sets）。让服务端校验完「右键的是
 * 谁、有没有权限」再发这个轻量包，客户端收到才开界面 —— 既守住了服务端权威，
 * 也不会在纯服务端环境里加载客户端类。
 */
public record B2LoadoutOpenPayload(int entityId) implements FabricPacket {

    public static final PacketType<B2LoadoutOpenPayload> TYPE =
            PacketType.create(IcbmMod.id("b2_loadout_open"), B2LoadoutOpenPayload::read);

    public static B2LoadoutOpenPayload read(FriendlyByteBuf buf) {
        return new B2LoadoutOpenPayload(buf.readVarInt());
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
