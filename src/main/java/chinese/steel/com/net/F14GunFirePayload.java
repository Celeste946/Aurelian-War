package chinese.steel.com.net;

import chinese.steel.com.IcbmMod;
import net.fabricmc.fabric.api.networking.v1.FabricPacket;
import net.fabricmc.fabric.api.networking.v1.PacketType;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 服务端 → 客户端：<b>F-14 机炮开火事件</b>（单发，20 发/秒）。
 *
 * <h2>为什么曳光不走实体位置同步</h2>
 * 机炮弹速 24 格/tick，而实体位置同步是 {@code updateInterval=2} 的<b>绝对传送包</b>
 * —— 客户端每 2 tick 被拽回 48 格，曳光在空中呈锯齿状「颠簸」
 * （2026-11-15 实机反馈）。位置同步只对「每 tick 移动一两格」的实体有意义；
 * 对这种跨区块的高速弹丸，唯一稳定的画法是：<b>把开火事件发出来，各客户端
 * 用同一份运动学本地模拟一颗纯视觉弹</b>。
 *
 * <p>与 {@code F14GunBulletFx} 的关系：驾驶员用本地预测曳光
 * （零延迟、能看到出膛段），附近其他玩家用本包在开火瞬间生成同样的曳光
 * （{@code F14GunBulletFx.spawn}）。两者都不参与结算，服务端那颗实体弹才是权威
 * （伤害/命中全部在服务端）。
 *
 * <p>只带出膛点与方向：初速、重力、散布、寿命都是两端共享的常量
 * （{@code F14Entity.gunMuzzleSpeed()} 等），没有必要上包。
 */
public record F14GunFirePayload(double ox, double oy, double oz,
                                double dx, double dy, double dz) implements FabricPacket {

    public static final PacketType<F14GunFirePayload> TYPE =
            PacketType.create(IcbmMod.id("f14_gun_fire"), F14GunFirePayload::read);

    public static F14GunFirePayload read(FriendlyByteBuf buf) {
        return new F14GunFirePayload(buf.readDouble(), buf.readDouble(), buf.readDouble(),
                buf.readDouble(), buf.readDouble(), buf.readDouble());
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeDouble(this.ox);
        buf.writeDouble(this.oy);
        buf.writeDouble(this.oz);
        buf.writeDouble(this.dx);
        buf.writeDouble(this.dy);
        buf.writeDouble(this.dz);
    }

    @Override
    public PacketType<?> getType() {
        return TYPE;
    }
}
