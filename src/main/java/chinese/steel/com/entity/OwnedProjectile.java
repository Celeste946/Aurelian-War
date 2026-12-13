package chinese.steel.com.entity;

import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;

/**
 * 「由某个实体发射」的弹药（导弹 / 火箭 / 航弹 / 机炮与坦克炮弹）。
 *
 * 击杀播报必须知道是谁扣的扳机，但弹丸伤害源里的实体是**弹丸本身**（导弹的爆炸伤害甚至连
 * {@code getEntity()} 都可能是空的）。实现本接口后，{@link KillFeedEvents#playerKiller} 会沿
 * {@link #ownerEntity()} 逐级回溯到载具，再从载具取驾驶员；人机驾驶（没有玩家乘客）或环境伤害
 * 回溯不到玩家时就不播报，不会误记给旁观者。
 */
public interface OwnedProjectile {

    /** 发射者（载机 / 载具）；由数据包反序列化出来的弹丸可能为 {@code null}。 */
    @Nullable
    Entity ownerEntity();
}
