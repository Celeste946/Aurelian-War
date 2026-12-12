package chinese.steel.com.entity.hitbox;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * <b>实体命中判定入口</b>：OBB 目标走有向盒，其它目标继续走原版 AABB。
 *
 * <p>所有本模组的弹丸（机炮实体弹、近防炮实体弹、空空导弹、航空火箭弹、
 * AH-64 机炮）都调这里，保证「打飞机用 OBB、打生物/导弹用 AABB」只有一套实现。
 *
 * <h2>查询盒为什么必须外扩 {@link #QUERY_MARGIN}</h2>
 * 飞机实体的原版 AABB 只有 5×2.8×5，而 OBB 的翼尖/机头在原点 7 格外。
 * 如果弹丸只用 {@code new AABB(from,to).inflate(0.5)} 去 {@code getEntities}，
 * 从翼尖旁边擦过的弹丸根本不会把飞机列进候选 —— OBB 再准也没机会参与判定。
 * 8 格 = F-14 翼尖/机尾到实体原点的最大半径（≈7.6）+ 余量。
 */
public final class ObbHitbox {

    /** 候选实体查询的额外外扩（格）：覆盖飞机 OBB 相对实体原点的最大半径。 */
    public static final double QUERY_MARGIN = 8.0D;

    /**
     * 线段 {@code [from, to]} 是否命中目标，返回最近命中点。
     *
     * @param inflate 命中面外扩（格）：弹径/引信余量；对 OBB 与 AABB 一致处理
     * @return 世界命中点；未命中返回 {@code null}
     */
    @Nullable
    public static Vec3 clip(Entity target, Vec3 from, Vec3 to, double inflate) {
        if (target instanceof ObbEntity obbEntity) {
            List<OBB> boxes = obbEntity.getOBBs();
            if (!boxes.isEmpty()) {
                Vec3 best = null;
                double bestDistSqr = Double.MAX_VALUE;
                for (OBB box : boxes) {
                    Vec3 hit = box.clip(from, to, inflate);
                    if (hit == null) {
                        continue;
                    }
                    double d = from.distanceToSqr(hit);
                    if (d < bestDistSqr) {
                        bestDistSqr = d;
                        best = hit;
                    }
                }
                return best;
            }
        }
        return target.getBoundingBox().inflate(inflate).clip(from, to).orElse(null);
    }

    /** 点是否落在目标的命中箱内（近炸引信/贴脸判定）。 */
    public static boolean contains(Entity target, Vec3 point, double inflate) {
        if (target instanceof ObbEntity obbEntity) {
            List<OBB> boxes = obbEntity.getOBBs();
            if (!boxes.isEmpty()) {
                for (OBB box : boxes) {
                    if (box.contains(point, inflate)) {
                        return true;
                    }
                }
                return false;
            }
        }
        return target.getBoundingBox().inflate(inflate).contains(point);
    }

    private ObbHitbox() {
    }
}
