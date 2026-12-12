package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 服务端 → 客户端：一次雷达扫描的结果（只发给雷达持有者）。
 *
 * <p>每条接触：实体 id、世界坐标、距离、稳定度（0..100）、目标类型。
 * 稳定度是「距离 / 有效探测距离」的映射：越接近临界值越不稳定，
 * 客户端据此画闪烁光点（现实里的「接触断续」）。
 *
 * <p>目标类型的用处不是「贴标签」，而是<b>让玩家从回波形态读出威胁</b>：
 * 低可探测目标（轰炸机）只会在很近的距离上以高稳定度突然出现，画成空心标记；
 * 强反射的直升机是实心大点。三类目标在雷达上的行为差异本身就是信息。
 *
 * <p>不逐 tick 发送：扫描周期 {@code RadarService.SCAN_INTERVAL}（20 tick）一次，
 * 一帧内批量发包，流量与玩家数 × 目标数成正比。
 */
public record RadarContactsPayload(int sourceId, int count,
                                   int[] ids, float[] xs, float[] ys, float[] zs,
                                   int[] dists, int[] stabilities, byte[] kinds)
        implements FabricPacket {

    public static final PacketType<RadarContactsPayload> TYPE =
            PacketType.create(IcbmMod.id("radar_contacts"), RadarContactsPayload::read);

    /**
     * 单包条数上限：写入端 {@code RadarService.MAX_CONTACTS = 32}，这里留 8 倍余量。
     * 读端要按这个数分配 7 个数组，不夹紧的话一个畸形 count 就是 OOM（见 {@link PayloadCodec}）。
     */
    private static final int MAX_CONTACTS = 256;

    public static RadarContactsPayload read(FriendlyByteBuf buf) {
        int sourceId = buf.readVarInt();
        int n = PayloadCodec.count(buf, MAX_CONTACTS);
        int[] ids = new int[n];
        float[] xs = new float[n];
        float[] ys = new float[n];
        float[] zs = new float[n];
        int[] dists = new int[n];
        int[] stabs = new int[n];
        byte[] kinds = new byte[n];
        for (int i = 0; i < n; i++) {
            ids[i] = buf.readVarInt();
            xs[i] = buf.readFloat();
            ys[i] = buf.readFloat();
            zs[i] = buf.readFloat();
            dists[i] = buf.readVarInt();
            stabs[i] = buf.readUnsignedByte();
            kinds[i] = buf.readByte();
        }
        return new RadarContactsPayload(sourceId, n, ids, xs, ys, zs, dists, stabs, kinds);
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.sourceId);
        buf.writeVarInt(this.count);
        for (int i = 0; i < this.count; i++) {
            buf.writeVarInt(this.ids[i]);
            buf.writeFloat(this.xs[i]);
            buf.writeFloat(this.ys[i]);
            buf.writeFloat(this.zs[i]);
            buf.writeVarInt(this.dists[i]);
            buf.writeByte(this.stabilities[i]);
            buf.writeByte(this.kinds[i]);
        }
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
