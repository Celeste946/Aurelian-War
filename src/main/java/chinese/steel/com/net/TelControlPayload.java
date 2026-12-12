package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 客户端 → 服务端：洲际导弹车操控报文（逐 tick 发送）。
 *
 * <p>字段刻意压到最小：两个 float 输入 + 一个动作枚举 + 一个可选目标点。
 * 载具移动 / 起竖 / 发射时序全部由服务端计算（服务端权威），客户端只上报意图，
 * 避免「本地飞车、服务端不动」的双端分叉。
 *
 * <p>动作语义见 {@link chinese.steel.com.entity.TelLauncherEntity}：
 * <pre>
 *   0 NONE      仅驾驶输入
 *   1 ERECT     起竖 / 回平（状态机自行判断方向）
 *   2 LOCK      锁定目标（tx/ty/tz 为世界坐标；autoHeight=true 时 ty 被忽略，
 *               由服务端按该点的地表高度解算 —— 打击范围扩展到队友已加载区块后，
 *               客户端没有那些区块的高度图，只有服务端能算）
 *   3 LAUNCH    点火发射
 *   4 DISMOUNT  下车（客户端读 Shift，避免依赖服务端的蹲下同步时机）
 * </pre>
 */
public record TelControlPayload(int entityId, float throttle, float steer,
                                byte action, double tx, double ty, double tz,
                                boolean autoHeight)
        implements FabricPacket {

    public static final byte ACT_NONE = 0;
    public static final byte ACT_ERECT = 1;
    public static final byte ACT_LOCK = 2;
    public static final byte ACT_LAUNCH = 3;
    public static final byte ACT_DISMOUNT = 4;

    public static final PacketType<TelControlPayload> TYPE =
            PacketType.create(IcbmMod.id("icbm_control"), TelControlPayload::read);

    public static TelControlPayload read(FriendlyByteBuf buf) {
        return new TelControlPayload(
                buf.readVarInt(),
                buf.readByte() / 100.0F,
                buf.readByte() / 100.0F,
                buf.readByte(),
                buf.readDouble(), buf.readDouble(), buf.readDouble(),
                buf.readBoolean());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entityId);
        buf.writeByte(Math.round(this.throttle * 100.0F));
        buf.writeByte(Math.round(this.steer * 100.0F));
        buf.writeByte(this.action);
        buf.writeDouble(this.tx);
        buf.writeDouble(this.ty);
        buf.writeDouble(this.tz);
        buf.writeBoolean(this.autoHeight);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
