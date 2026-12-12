package chinese.steel.com.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户端实体索引：<b>每 tick 只遍历一次</b> {@code level.entitiesForRendering()}，
 * 所有特效/HUD/告警/索敌读同一份快照。
 *
 * <p>旧实现有 9 处每帧遍历 + 5 处每 tick 遍历（5 个特效、4 个 HUD、
 * 索敌、RWR、3 个循环音），每次还要各自 {@code new ArrayList/HashSet}。
 * 3000 个实体时就是每帧 2.7 万次 {@code instanceof} 与 9 个集合分配。
 *
 * <h2>为什么不做按类型分桶</h2>
 * 机型判定必须走 {@code JetCockpit} / {@code instanceof} 的集中白名单（C9/R1）。
 * 如果索引按 {@code J20Entity}/{@code F14Entity} 精确分桶，新增机型时漏加一项
 * 就会让它在所有 HUD/告警里静默消失。这里只消除“遍历成本”，不改变类型判定。
 *
 * <h2>快照语义</h2>
 * 在 {@code END_CLIENT_TICK} 重建（早于所有注册在本 tick 之后的音效/RWR 消费方）。
 * 列表成员最多滞后 1 tick；实体对象本身是实时的，位置/状态不受影响。
 * 客户端 tick 与渲染同线程，不需要同步。
 */
public final class ClientEntityIndex {

    private static List<Entity> snapshot = List.of();

    /** 每 tick 重建一次快照；level 为空时清空。 */
    public static void tick(Minecraft mc) {
        ClientLevel level = mc.level;
        if (level == null) {
            snapshot = List.of();
            return;
        }
        List<Entity> list = new ArrayList<>();
        for (Entity e : level.entitiesForRendering()) {
            list.add(e);
        }
        snapshot = list;
    }

    /** 只读快照；调用方不得修改。 */
    public static List<Entity> all() {
        return snapshot;
    }

    private ClientEntityIndex() {
    }
}
