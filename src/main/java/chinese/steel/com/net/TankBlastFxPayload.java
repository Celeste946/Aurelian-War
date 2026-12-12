package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * 服务端 → 客户端：<b>坦克主炮命中爆炸</b>（单发一条，不复用 {@link WeaponFxPayload}）。
 *
 * <h2>为什么不塞进 {@link WeaponFxPayload}</h2>
 * 那个包的一条记录只有 {@code 位置(3) + 单向(3) + 表面 + 力度}，而本特效<b>同时需要
 * 两组方向</b>：
 * <ul>
 *   <li><b>命中面法线 n</b> —— 冲击波环要躺在命中面里，火光/碎屑/烟要沿 n 甩出去；</li>
 *   <li><b>来袭方向 d</b> —— 掠射命中（擦地、斜穿装甲）时，火花与火球要沿面内的
 *       下游分量拖尾，否则所有命中看起来都像垂直入射。</li>
 * </ul>
 * 硬塞只能把两组方向压成一组，或者改 {@code WeaponFxPayload} 的记录格式（那个包
 * 被机炮/近防炮/导弹共用，改格式会连带动到整条表现管线）。{@code WeaponFxPayload}
 * 的注释也明确写了「记录格式刻意固定」，所以这里单独开一条通道。
 *
 * <h2>为什么不用 WeaponFxBus 的批量队列</h2>
 * 那个队列是为「机炮 20 发/秒」设计的合并器。主炮 3 秒一发、命中即毁，<b>一次命中
 * 最多一条事件</b>，逐发直发反而更简单、延迟更低（不用等 {@code END_WORLD_TICK}）。
 * 发包量 = 每次命中 1 包，可忽略。
 *
 * @param x,y,z    命中点世界坐标
 * @param nx,ny,nz 命中面法线（单位向量，指向表面外侧）
 * @param dx,dy,dz 来袭方向（单位向量，指向表面）
 * @param surface  {@code ImpactSurface} 的 byte 值（实体命中给 METAL / SOFT）
 * @param power    威力系数（2.2 = 120mm 穿甲弹，3.0 = 破甲弹）
 */
public record TankBlastFxPayload(double x, double y, double z,
                                 float nx, float ny, float nz,
                                 float dx, float dy, float dz,
                                 byte surface, float power) implements FabricPacket {

    /** 广播半径（格）：与 {@code TankShellEntity} 的 256 格渲染半径一致。 */
    public static final double RANGE = 256.0D;

    public static final PacketType<TankBlastFxPayload> TYPE =
            PacketType.create(IcbmMod.id("tank_blast_fx"), TankBlastFxPayload::read);

    public static TankBlastFxPayload read(FriendlyByteBuf buf) {
        return new TankBlastFxPayload(buf.readDouble(), buf.readDouble(), buf.readDouble(),
                buf.readFloat(), buf.readFloat(), buf.readFloat(),
                buf.readFloat(), buf.readFloat(), buf.readFloat(),
                buf.readByte(), buf.readFloat());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeDouble(this.x);
        buf.writeDouble(this.y);
        buf.writeDouble(this.z);
        buf.writeFloat(this.nx);
        buf.writeFloat(this.ny);
        buf.writeFloat(this.nz);
        buf.writeFloat(this.dx);
        buf.writeFloat(this.dy);
        buf.writeFloat(this.dz);
        buf.writeByte(this.surface);
        buf.writeFloat(this.power);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }

    /**
     * <b>唯一的服务端入口</b>：把一次主炮命中广播给附近的玩家。
     *
     * <p>非单位 / 零长度向量在这里兜底归一化：炮弹在斜面上可能算出接近 0 的法线分量，
     * 客户端拿到退化向量会画出畸形的环。
     *
     * <p>⛔ 只在服务端主线程调用。
     */
    public static void broadcast(ServerLevel level, Vec3 at, Vec3 normal, Vec3 incoming,
                                 byte surface, float power) {
        if (level == null || at == null) {
            return;
        }
        if (level.players().isEmpty()) {
            return;
        }
        Vec3 n = safeUnit(normal, new Vec3(0.0D, 1.0D, 0.0D));
        Vec3 d = safeUnit(incoming, n.scale(-1.0D));
        double r2 = RANGE * RANGE;
        TankBlastFxPayload packet = null;
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(at.x, at.y, at.z) > r2) {
                continue;
            }
            if (packet == null) {
                packet = new TankBlastFxPayload(at.x, at.y, at.z,
                        (float) n.x, (float) n.y, (float) n.z,
                        (float) d.x, (float) d.y, (float) d.z,
                        surface, power);
            }
            ServerPlayNetworking.send(player, packet);
        }
    }

    private static Vec3 safeUnit(Vec3 v, Vec3 fallback) {
        if (v == null) {
            return fallback;
        }
        double len = v.length();
        if (len < 1.0E-4D) {
            return fallback;
        }
        return v.scale(1.0D / len);
    }
}
