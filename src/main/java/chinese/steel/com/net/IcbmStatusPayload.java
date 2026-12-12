package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 服务端 → 客户端：<b>导弹实时状态</b>（每 4 tick 一次，5Hz）。
 *
 * <h2>为什么不直接读客户端实体</h2>
 * 实体的位置同步受 {@code clientTrackingRange} 限制（本包设 32 区块 = 512 格）。
 * 洲际导弹 4.5 格/tick（90 格/s），出追踪范围后客户端实体被移除，
 * 跟拍面板就会「导弹凭空消失」。这里由服务端主动推一份轻量状态给同一世界的所有玩家，
 * 飞多远都能看到坐标/阶段/速度/距目标，与实体渲染解耦。
 *
 * <h2>超远跟拍为什么需要精确速度 / 飞行 tick</h2>
 * 旧版只推位置，客户端用相邻两包的差分估速度、且最多外推 6 tick。导弹飞出
 * 加载区后一有丢包/服务端 tick 抖动，跟拍机位就停在半空，画面表现为「卡住」。
 * 现在额外携带服务端真实速度 {@code vx/vy/vz} 与飞行 {@code age}，客户端可做
 * 「位置 + 速度 + 加速度」二阶外推（上限 20 tick），并用 age 检测丢包。
 *
 * <p>坐标用 float：MC 世界坐标 ±3e7 内 float 精度约 2 米，面板只显示整数格，够用；
 * 一个包 56 字节，5Hz 下每发导弹 280 B/s。
 */
public record IcbmStatusPayload(int id, float x, float y, float z,
                                float tx, float ty, float tz,
                                float speed, float totalRange, int phase,
                                float vx, float vy, float vz, int age)
        implements FabricPacket {

    /** phase = -1：被拦截 / 消失（面板自行移除）。 */
    public static final int PHASE_GONE = -1;
    /**
     * phase = -2：命中确认。
     *
     * <p>此时 {@code x/y/z} 是实际爆点，{@code speed} 字段复用为飞行 tick 数，
     * {@code totalRange} 是发射点到目标的距离。客户端据此在聊天栏提示命中，
     * 让几千格外的发射者也能明确看到「打到了、打了多远、飞了多久」。
     */
    public static final int PHASE_IMPACT = -2;

    public static final PacketType<IcbmStatusPayload> TYPE =
            PacketType.create(IcbmMod.id("icbm_status"), IcbmStatusPayload::read);

    public static IcbmStatusPayload read(FriendlyByteBuf buf) {
        return new IcbmStatusPayload(buf.readVarInt(),
                buf.readFloat(), buf.readFloat(), buf.readFloat(),
                buf.readFloat(), buf.readFloat(), buf.readFloat(),
                buf.readFloat(), buf.readFloat(), buf.readByte(),
                buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readVarInt());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.id);
        buf.writeFloat(this.x);
        buf.writeFloat(this.y);
        buf.writeFloat(this.z);
        buf.writeFloat(this.tx);
        buf.writeFloat(this.ty);
        buf.writeFloat(this.tz);
        buf.writeFloat(this.speed);
        buf.writeFloat(this.totalRange);
        buf.writeByte(this.phase);
        buf.writeFloat(this.vx);
        buf.writeFloat(this.vy);
        buf.writeFloat(this.vz);
        buf.writeVarInt(this.age);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
