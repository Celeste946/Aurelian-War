package chinese.steel.com.entity.hitbox;

import java.util.List;

/**
 * 使用有向包围盒（OBB）作为命中箱的实体，参考卓越前线 {@code com.atsuishio.superbwarfare.entity.OBBEntity}。
 *
 * 原版 {@code Entity#getBoundingBox()} 仍然保留原样（移动、相机、区块同步都用它）；本接口只给弹道命中判定提供一组跟着机体姿态转的盒子。两者互不替代：
 * - AABB 负责物理/交互（保持现有飞行手感与推送行为不变）；
 * - OBB 负责「子弹/导弹到底打没打中机体」，由 {@link ObbHitbox} 统一消费。
 *
 * {@link #getOBBs()} 返回的是可复用的内部列表（每次调用重建内容），调用方必须立即消费、不要跨调用保存；这是为了避免每发子弹每 tick 都新建 List。
 */
public interface ObbEntity {

    /**
     * 当前 tick 世界空间的有向命中盒（多段：机身 / 机翼 / 平尾…）。
     *
     * 实现方按自身姿态重建每个盒的中心与旋转；列表长度可以随构型变化（例如 F-14 的机翼盒随后掠角绕翼根旋转）。
     */
    List<OBB> getOBBs();
}
