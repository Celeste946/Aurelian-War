package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：<b>下机末态同步（驻机）报文</b>。
 *
 * <h2>为什么需要它</h2>
 * 航空器与 TEL 都是客户端权威位置：本地驾驶员逐 tick 预测，位置经原版
 * {@code ServerboundMoveVehiclePacket} 回传。服务端副本天然落后 1~2 tick
 * （巡航时 1~3 格）。玩家按下离机键后：
 * <ol>
 *   <li>服务端副本还停在它的滞后位置；</li>
 *   <li>在途的位置包继续把载具往「玩家身后」拽；</li>
 *   <li>随后服务端从这份滞后状态开始无人物理 —— 但玩家看到的是机体先瞬移回旧位置，
 *       再重新加速/坠落。</li>
 * </ol>
 *
 * <p>修复：离机瞬间（本 tick 的 {@code DismountIntentPayload} 之前）客户端
 * 把<b>玩家看到的末态</b>（位置 + 朝向 + 姿态 + 速度）一次性回传；服务端先采纳末态，
 * 再执行离机落点与后续无人物理。因此机体从「玩家离开的那一帧」继续，而不是从服务端的
 * 滞后副本继续。
 *
 * <p><b>序号</b>：离机前可能连发多帧（按住 Shift 时逐 tick 覆盖，处理网络抖动），
 * 服务端原样回显到 {@link VehicleParkAckPayload}；客户端只认最后一条的 ack，旧 ack 丢弃。
 *
 * <p>报文体：
 * <pre>
 *   varint entityId
 *   varint seq         客户端自增序号（ack 原样回显）
 *   boolean finalState true = 本轮离机的最终末态（服务端收到后立即解冻无人物理）
 *   double x, y, z     末态位置
 *   float  yaw         机体偏航（MC 约定）
 *   float  pitch       本地姿态俯仰（度，正 = 抬头）
 *   float  roll        本地姿态滚转（度，正 = 右翼抬起）
 *   double vx, vy, vz  末态速度（空中离机时服务端以此继续物理；地面离机按驻机处理）
 * </pre>
 *
 * <p><b>为什么需要 finalState</b>：高延迟下，离机前连续回传的「中间帧」可能在服务端
 * 已经跑了一段无人物理之后才到达；如果直接采纳，会把机体拽回旧位置，出现
 * 「前飞—回弹—再前飞」的延迟回响。服务端在离机后先冻结物理，中间帧只更新末态，
 * 收到 finalState 才解冻 —— 最终起点永远是玩家看到的最后一帧。超时未收到则自动解冻。
 */
public record VehicleParkPayload(int entityId, int seq, boolean finalState,
                                 double x, double y, double z,
                                 float yaw, float pitch, float roll,
                                 double vx, double vy, double vz)
        implements FabricPacket {

    public static final PacketType<VehicleParkPayload> TYPE =
            PacketType.create(IcbmMod.id("vehicle_park"), VehicleParkPayload::read);

    public static VehicleParkPayload read(FriendlyByteBuf buf) {
        return new VehicleParkPayload(buf.readVarInt(), buf.readVarInt(), buf.readBoolean(),
                buf.readDouble(), buf.readDouble(), buf.readDouble(),
                buf.readFloat(), buf.readFloat(), buf.readFloat(),
                buf.readDouble(), buf.readDouble(), buf.readDouble());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
        buf.writeVarInt(this.seq);
        buf.writeBoolean(this.finalState);
        buf.writeDouble(this.x);
        buf.writeDouble(this.y);
        buf.writeDouble(this.z);
        buf.writeFloat(this.yaw);
        buf.writeFloat(this.pitch);
        buf.writeFloat(this.roll);
        buf.writeDouble(this.vx);
        buf.writeDouble(this.vy);
        buf.writeDouble(this.vz);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
