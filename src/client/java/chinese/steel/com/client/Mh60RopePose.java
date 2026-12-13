package chinese.steel.com.client;

import chinese.steel.com.entity.Mh60Entity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * 「这个玩家是不是正抓着 MH-60M 的索降绳」的客户端判定。
 *
 * 索降中玩家的位置由服务端每 tick 摆在绳索外侧 0.6 格的垂线上，客户端按几何反推即可，
 * 不需要为姿势再开一个同步槽（与 {@code RwrModel} 的「可观测外显推断」同一口径）。
 */
public final class Mh60RopePose {

    /** 判定半径（格）：玩家与「绳索外侧下滑线」的水平距离。 */
    private static final double RADIUS = 0.8D;

    private Mh60RopePose() {
    }

    /** 该玩家是否正抓着某架 MH-60M 已放下的绳。 */
    public static boolean isOnRope(Player player) {
        for (Entity e : ClientEntityIndex.all()) {
            if (!(e instanceof Mh60Entity heli) || heli.isRemoved()) {
                continue;
            }
            for (int side = 0; side < 2; side++) {
                float len = heli.ropeLength(side);
                if (len <= 0.05F) {
                    continue;
                }
                Vec3 anchor = heli.ropeAnchor(side);
                Vec3 off = heli.ropeBodyOffset(side);
                double dx = player.getX() - (anchor.x + off.x);
                double dz = player.getZ() - (anchor.z + off.z);
                if (dx * dx + dz * dz > RADIUS * RADIUS) {
                    continue;
                }
                if (player.getY() > anchor.y + 0.5D || player.getY() < anchor.y - len - 0.5D) {
                    continue;
                }
                return true;
            }
        }
        return false;
    }
}
