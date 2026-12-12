package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * <b>F-14 副驾驶（RIO）→ 服务端：武器动作</b>（逐 tick 上报）。
 *
 * <h2>为什么不复用 {@link J20FlightInputPayload}</h2>
 * 那个通道的语义是「驾驶员飞行输入」，服务端接收点也只认
 * {@code getControllingPassenger() == player}。把后座的武器动作塞进去，
 * 要么放宽整个通道（后座能碰飞控），要么在三轴字段里写哑值（读的人迟早误用）。
 * 武器动作与飞行输入是两条独立权限链，因此单开一条通道：
 * <pre>
 *   varint entityId
 *   short  actions   // 只允许 FlightInput.ACT_FIRE_* 四位
 * </pre>
 *
 * <p>服务端 {@code F14Entity.applyRioInput(int)} 会再按武器位掩码筛一次：
 * 客户端即使伪造起落架/后掠翼/热诱弹位，也不会落到飞控与机构上。
 *
 * <p>发送节奏与驾驶员输入一致：<b>每 tick 整帧</b>（含全 0）。
 * 服务端按「当前帧」消费，不累积边沿；停发时下一 tick 的 0 帧就会让机炮停火。
 */
public record F14WeaponControlPayload(int entityId, int actions) implements FabricPacket {

    public static final PacketType<F14WeaponControlPayload> TYPE =
            PacketType.create(IcbmMod.id("f14_weapon_control"), F14WeaponControlPayload::read);

    public static F14WeaponControlPayload read(FriendlyByteBuf buf) {
        return new F14WeaponControlPayload(buf.readVarInt(), buf.readShort() & 0xFFFF);
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
        buf.writeShort((short) this.actions);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
