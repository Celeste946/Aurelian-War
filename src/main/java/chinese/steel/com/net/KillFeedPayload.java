package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 服务端 → 客户端：击杀播报（右上角击杀信息条）。
 *
 * 两种来源共用一条通道：
 * - 玩家击杀玩家：{@code victim} 是玩家名，{@code victimIsVehicle = false}；
 * - 玩家摧毁本模组载具：{@code victim} 是实体的**翻译键**（{@code entity.chinas-heavy-duty-steel-vehicles.ah64}），
 *   {@code victimIsVehicle = true}，客户端自行本地化，所以中文/英文客户端各显示各的语言。
 */
public record KillFeedPayload(String killer, String victim, boolean victimIsVehicle)
        implements FabricPacket {

    /** 名字最大长度（与 {@code GameProfile} 的 16 字符上限留足余量，昵称插件也够用）。 */
    private static final int MAX_NAME = 64;

    public static final PacketType<KillFeedPayload> TYPE =
            PacketType.create(IcbmMod.id("kill_feed"), KillFeedPayload::read);

    public static KillFeedPayload read(FriendlyByteBuf buf) {
        return new KillFeedPayload(buf.readUtf(MAX_NAME), buf.readUtf(MAX_NAME), buf.readBoolean());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeUtf(this.killer, MAX_NAME);
        buf.writeUtf(this.victim, MAX_NAME);
        buf.writeBoolean(this.victimIsVehicle);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
