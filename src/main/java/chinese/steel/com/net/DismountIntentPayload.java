package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：<b>飞机离机意图</b>（DismountIntent）。
 *
 * <p>客户端只表达「我要离机 / 我要弹射」以及自己看到的机体末态，
 * <b>不计算也不提交下机落点</b>。落点由服务端 {@code AircraftDismount}
 * 按机体四元数姿态搜索、做碰撞与安全性检查后决定。
 *
 * <p>携带机体位置/速度/姿态是为了消除「服务端副本慢 1 tick」：
 * 服务端先按校验距离采纳这份末态，再从玩家看到的最后一帧与同一姿态开始无人物理，
 * 避免下机瞬间机体回弹或带着旧姿态翻筋斗。
 *
 * <p>报文体：
 * <pre>
 *   varint entityId
 *   boolean eject       true = 弹射（沿机体局部 UP 抛出）
 *   double x, y, z      客户端看到的机体当前位置
 *   double vx, vy, vz   客户端看到的机体当前速度
 *   float qx, qy, qz, qw 客户端看到的机体姿态四元数
 * </pre>
 */
public record DismountIntentPayload(int entityId, boolean eject,
                                    double x, double y, double z,
                                    double vx, double vy, double vz,
                                    float qx, float qy, float qz, float qw)
        implements FabricPacket {

    public static final PacketType<DismountIntentPayload> TYPE =
            PacketType.create(IcbmMod.id("aircraft_dismount_intent"), DismountIntentPayload::read);

    public static DismountIntentPayload read(FriendlyByteBuf buf) {
        return new DismountIntentPayload(buf.readVarInt(), buf.readBoolean(),
                buf.readDouble(), buf.readDouble(), buf.readDouble(),
                buf.readDouble(), buf.readDouble(), buf.readDouble(),
                buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
        buf.writeBoolean(this.eject);
        buf.writeDouble(this.x);
        buf.writeDouble(this.y);
        buf.writeDouble(this.z);
        buf.writeDouble(this.vx);
        buf.writeDouble(this.vy);
        buf.writeDouble(this.vz);
        buf.writeFloat(this.qx);
        buf.writeFloat(this.qy);
        buf.writeFloat(this.qz);
        buf.writeFloat(this.qw);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
