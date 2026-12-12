package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;

/**
 * 服务端 → 客户端：<b>武器表现事件（批量）</b> —— 弹着 / 常规弹爆炸 / 炮口焰。
 *
 * <h2>为什么表现必须走事件包而不是服务端粒子</h2>
 * {@code ServerLevel.sendParticles(...)} 内部是
 * {@code BlockPos.closerToCenterThan(pos, 32.0)}（只有 {@code force=true} 才放宽到 512），
 * {@code ServerLevel.explode} 的 {@code ClientboundExplodePacket} 也只发给
 * {@code distanceToSqr < 4096}（64 格）。而机炮交战 100~960 格、近防炮 180 格、
 * 空空弹常在几百格外命中 —— 结果是<b>绝大多数弹着与爆炸在画面上完全不存在</b>。
 *
 * <p>因此本包只带「发生了什么」（类型 / 位置 / 朝向 / 表面 / 力度），客户端按距离
 * 自行决定演出等级：近处全量，远处降级，超出范围直接丢弃。服务端不再为表现发粒子。
 *
 * <h2>为什么是批量</h2>
 * 机炮 20 发/秒，逐发一个包就是 20 包/秒。{@link WeaponFxBus} 在
 * {@code END_WORLD_TICK} 把本 tick 累积的事件按玩家距离过滤后<b>合成一个包</b>发出。
 *
 * <p>记录格式刻意固定（{@link Entry} 九个字段），新增特效类型只需加 {@code KIND_*} 常量，
 * 旧客户端遇到未知 kind 会安全忽略（{@code default -> {}}）。
 */
public record WeaponFxPayload(List<Entry> entries) implements FabricPacket {

    /** 弹着：子弹命中方块/实体表面。 */
    public static final byte KIND_IMPACT = 0;
    /** 常规弹地爆（撞方块/地面）：贴地火球 + 土柱 + 冲击尘环 + 焦痕。 */
    public static final byte KIND_DETONATION_GROUND = 1;
    /** 常规弹空爆（命中实体 / 近炸）：球形火球 + 球壳冲击 + 碎片。 */
    public static final byte KIND_DETONATION_AIR = 2;
    /** 炮口焰：位置 = 炮口，朝向 = 炮管方向。 */
    public static final byte KIND_MUZZLE = 3;
    /** 载具被击毁瞬间：火球 + 冲击环 + 金属碎块 + 焦痕 + 镜头震动。 */
    public static final byte KIND_WRECK_BURST = 4;
    /** 残骸燃烧中的二次爆燃：小火球 + 火星 + 浓烟。 */
    public static final byte KIND_WRECK_POP = 5;
    /** 残骸收尾爆炸：大号火球 + 冲击环 + 烟柱 + 焦痕，随后模型移除。 */
    public static final byte KIND_WRECK_FINALE = 6;

    /**
     * 一条表现事件。
     *
     * @param kind    {@code KIND_*} 之一
     * @param x,y,z   世界坐标（弹着点 / 爆心 / 炮口）
     * @param nx,ny,nz 单位朝向：弹着 = 命中面法线；爆炸 = 弹道来向；炮口 = 炮管指向
     * @param surface 表面类 id（{@code ImpactSurface} 的 {@code byte} 值，0 = 未知）
     * @param power   力度：弹着/炮口 = 口径系数（1.0 = 20mm，1.5 = 30mm）；爆炸 = 爆炸威力
     */
    public record Entry(byte kind, double x, double y, double z,
                        float nx, float ny, float nz, byte surface, float power) {
    }

    public static final PacketType<WeaponFxPayload> TYPE =
            PacketType.create(IcbmMod.id("weapon_fx"), WeaponFxPayload::read);

    /**
     * 单包事件上限：写入端 {@code WeaponFxBus.MAX_PER_PACKET = 128}，这里留 2 倍余量。
     *
     * <p>旧读法只把「预分配容量」夹到 256、循环上界仍用报文里的 {@code n}：超大 count
     * 会在读到缓冲末尾时抛 {@code IndexOutOfBoundsException}，整包解码失败。
     * 现在循环上界同样夹紧，畸形报文退化成「只处理前 N 条」。
     */
    private static final int MAX_ENTRIES = 256;

    public static WeaponFxPayload read(FriendlyByteBuf buf) {
        int n = PayloadCodec.count(buf, MAX_ENTRIES);
        List<Entry> list = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            list.add(new Entry(buf.readByte(),
                    buf.readDouble(), buf.readDouble(), buf.readDouble(),
                    buf.readFloat(), buf.readFloat(), buf.readFloat(),
                    buf.readByte(), buf.readFloat()));
        }
        return new WeaponFxPayload(list);
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(this.entries.size());
        for (Entry e : this.entries) {
            buf.writeByte(e.kind());
            buf.writeDouble(e.x());
            buf.writeDouble(e.y());
            buf.writeDouble(e.z());
            buf.writeFloat(e.nx());
            buf.writeFloat(e.ny());
            buf.writeFloat(e.nz());
            buf.writeByte(e.surface());
            buf.writeFloat(e.power());
        }
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
