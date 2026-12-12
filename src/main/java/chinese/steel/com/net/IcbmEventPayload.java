package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 服务端 → 客户端：一次性事件（点火 / 助推分离 / 核爆）。
 *
 * <p>与逐 tick 的位置同步分离：位置走原版实体包，<b>表现</b>走本事件包。
 * 服务端不生成任何粒子，客户端收到事件后自行生成特效 —— 这样在多人环境下
 * 每个客户端都能拿到完整演出，同时服务端 tick 不被粒子拖慢。
 */
public record IcbmEventPayload(byte type, double x, double y, double z, float radius)
        implements FabricPacket {

    /** 筒口点火（发射车位置）。 */
    public static final byte EV_LAUNCH = 0;
    /** 助推器分离（导弹当前位置）。 */
    public static final byte EV_STAGE = 1;
    /** B-2 核航弹核爆（地爆：蘑菇云 + 基浪）。 */
    public static final byte EV_DETONATE = 2;
    /**
     * 洲际导弹核爆（低空爆：浓烟粒子堆出的灰褐蘑菇云，与 B-2 的体积云分开）。
     *
     * <p>单独一个类型而不是给 {@link #EV_DETONATE} 加字段：两种弹头的演出完全不同，
     * 客户端可以各自维护生命周期，旧客户端收到未知 type 会安全忽略。
     */
    public static final byte EV_DETONATE_ICBM = 3;

    public static final PacketType<IcbmEventPayload> TYPE =
            PacketType.create(IcbmMod.id("icbm_event"), IcbmEventPayload::read);

    public static IcbmEventPayload read(FriendlyByteBuf buf) {
        return new IcbmEventPayload(buf.readByte(),
                buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readFloat());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeByte(this.type);
        buf.writeDouble(this.x);
        buf.writeDouble(this.y);
        buf.writeDouble(this.z);
        buf.writeFloat(this.radius);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
