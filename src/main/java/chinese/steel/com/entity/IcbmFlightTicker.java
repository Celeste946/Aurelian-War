package chinese.steel.com.entity;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 洲际导弹的<b>全局飞行控制器</b>。
 *
 * <p><b>为什么需要</b>：原版只对「实体 tick 区块」里的实体调用 {@code tick()}。
 * 单人中模拟距离默认 10 区块（160 格），一枚打向 1000~20000 格的洲际导弹会很快
 * 飞出加载区 —— 实体不再 tick，弹道直接停在半空。
 *
 * <p>本控制器在服务端每个 tick 末尾遍历所有在飞的导弹，调用
 * {@link IcbmMissileEntity#globalAdvance()}；后者用 gameTime 去重，因此导弹在
 * 加载区内时不会一 tick 走两步、在区外时也能继续积分。
 *
 * <h2>为什么必须用强引用集合</h2>
 * 旧实现用「以弱引用 Map 为底的 Set」：
 * 导弹飞出玩家加载区后，若区块管理器把实体对象从自己的容器里摘掉，
 * 这份弱引用就是<b>唯一</b>的引用，随时可能被 GC 回收 —— 弹道与 5Hz 状态包
 * 一起消失，客户端跟拍相机在 40 tick 后判定「状态断流」自动退出。
 * 现在改为强引用的并发 Set，并在以下三个出口显式移除，不会泄漏：
 * {@link IcbmMissileEntity#detonate}、{@link IcbmMissileEntity#intercept}、
 * 以及本类每 tick 对 {@code isRemoved()} 实体的兜底清理。
 */
public final class IcbmFlightTicker {

    private static final Set<IcbmMissileEntity> ACTIVE = ConcurrentHashMap.newKeySet();

    public static void register() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (ACTIVE.isEmpty()) {
                return;
            }
            List<IcbmMissileEntity> snapshot = new ArrayList<>(ACTIVE);
            for (IcbmMissileEntity missile : snapshot) {
                if (missile.isRemoved()) {
                    ACTIVE.remove(missile);
                    continue;
                }
                missile.globalAdvance();
            }
        });
    }

    public static void track(IcbmMissileEntity missile) {
        ACTIVE.add(missile);
    }

    public static void untrack(IcbmMissileEntity missile) {
        ACTIVE.remove(missile);
    }

    /** 诊断：当前在飞数量。 */
    public static int activeCount() {
        return ACTIVE.size();
    }

    private IcbmFlightTicker() {
    }
}
