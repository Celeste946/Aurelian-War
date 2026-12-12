package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.Mth;

/**
 * 服务端 → 客户端：洲际导弹车当前可打击的区块范围。
 *
 * <h2>为什么要服务端给范围</h2>
 * 打击地图的地形采样只能读<b>客户端已加载</b>的区块，多人服务器上驾驶员的视距往往
 * 小于服务端视距，其余玩家周围的区块在地图上是一片“未加载”深蓝格 —— 明明那边有人、
 * 有地形，却不能选点。这个报文把「服务器上所有玩家已加载的区块」以<b>方形区块块</b>
 * 的形式下发，客户端据此把打击范围扩展到全体队友的视野。
 *
 * <h2>为什么传方形而不是区块列表</h2>
 * 一个玩家视距 12 区块 = 625 个区块坐标 × 8 字节 ≈ 5 KB，每开一次地图就 5 KB；
 * 而玩家已加载区域天然是<b>以自己为中心的方形</b>，用 (中心区块 + 半径) 三个整数
 * 就能无损表达，报文从 5 KB 压到 9 字节/人。
 *
 * <p>半径由服务端逐圈收缩到「整圈都已加载」为止，所以客户端拿到的方形里不会有空洞。
 */
public record TelStrikeAreaPayload(int telId, int[] chunkX, int[] chunkZ, int[] radius)
        implements FabricPacket {

    public static final PacketType<TelStrikeAreaPayload> TYPE =
            PacketType.create(IcbmMod.id("tel_strike_area"), TelStrikeAreaPayload::read);

    /** 空范围（服务端还没回包 / 单人无队友时）。 */
    public static TelStrikeAreaPayload empty(int telId) {
        return new TelStrikeAreaPayload(telId, new int[0], new int[0], new int[0]);
    }

    /**
     * 单包方块块上限：写入端 {@code TelLauncherEntity.MAX_AREA_PLAYERS = 32}，这里留 2 倍余量。
     * 读端按此数分配 3 个数组，畸形 count 必须在分配前夹紧（见 {@link PayloadCodec}）。
     */
    private static final int MAX_SQUARES = 64;

    public static TelStrikeAreaPayload read(FriendlyByteBuf buf) {
        int telId = buf.readVarInt();
        int n = PayloadCodec.count(buf, MAX_SQUARES);
        int[] cx = new int[n];
        int[] cz = new int[n];
        int[] r = new int[n];
        for (int i = 0; i < n; i++) {
            cx[i] = buf.readInt();
            cz[i] = buf.readInt();
            r[i] = buf.readVarInt();
        }
        return new TelStrikeAreaPayload(telId, cx, cz, r);
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.telId);
        buf.writeVarInt(this.chunkX.length);
        for (int i = 0; i < this.chunkX.length; i++) {
            buf.writeInt(this.chunkX[i]);
            buf.writeInt(this.chunkZ[i]);
            buf.writeVarInt(this.radius[i]);
        }
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }

    public int count() {
        return this.chunkX.length;
    }

    public boolean isEmpty() {
        return this.chunkX.length == 0;
    }

    /**
     * 世界坐标是否落在可打击范围内。
     *
     * <p>与客户端地图「已加载」判定同一口径（区块粒度），所以「地图上亮着的格子」
     * 与「能确认打击的点」永远一致，不会出现点得下去却打不了的情况。
     */
    public boolean contains(double x, double z) {
        int cx = Mth.floor(x) >> 4;
        int cz = Mth.floor(z) >> 4;
        for (int i = 0; i < this.chunkX.length; i++) {
            if (Math.abs(cx - this.chunkX[i]) <= this.radius[i]
                    && Math.abs(cz - this.chunkZ[i]) <= this.radius[i]) {
                return true;
            }
        }
        return false;
    }

    /** 覆盖面积（区块数），用于 HUD 显示“打击范围 xx 区块²”。 */
    public int chunkArea() {
        int sum = 0;
        for (int r : this.radius) {
            int side = r * 2 + 1;
            sum += side * side;
        }
        return sum;
    }
}
