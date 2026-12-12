package chinese.steel.com.entity;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * F-14 机炮的<b>服务端弹道列表</b>：不再为每发炮弹生成实体。
 *
 * <h2>为什么不是 hitscan</h2>
 * 机炮满射程 960 格 / 24 格每 tick = <b>2 秒飞行时间</b>，提前量是玩法的一部分，
 * 且 {@code isBulletTarget} 允许机炮反导。hitscan 会同时删掉这两点。
 * 这里保留「位置 + 速度 + 重力」的逐 tick 积分与扫掠碰撞，只是把状态从
 * {@code Entity} 挪到本列表：不再有实体 spawn/metadata/位置同步包，
 * 也不再依赖 entity-ticking 区块。
 *
 * <h2>与实体版的物理一致性</h2>
 * 常量直接引用 {@link F14GunBulletEntity#GRAVITY} / {@link F14GunBulletEntity#MAX_LIFE}，
 * 碰撞/弹着逻辑复用它的静态方法 —— 不存在第二份公式。
 *
 * <p>只在服务端主线程调用；{@code level} 只用于同维度推进。
 */
public final class F14GunBallistics {

    /** 同时存在的弹丸上限（20 发/s × 40 tick = 单机 800 发；留出多机余量）。 */
    private static final int MAX_ROUNDS = 4096;

    private static final List<Round> ACTIVE = new ArrayList<>();

    public static void register() {
        ServerTickEvents.END_WORLD_TICK.register(F14GunBallistics::tickLevel);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> ACTIVE.clear());
    }

    /** 服务端开火：把一发炮弹加入弹道列表（方向已含散布）。 */
    public static void fire(ServerLevel level, Entity owner, Vec3 from, Vec3 dir,
                            double muzzleSpeed, float damage) {
        if (ACTIVE.size() >= MAX_ROUNDS) {
            ACTIVE.remove(0);
        }
        Vec3 v = dir.normalize().scale(muzzleSpeed);
        Round r = new Round();
        r.level = level;
        r.owner = owner;
        r.x = from.x;
        r.y = from.y;
        r.z = from.z;
        r.vx = v.x;
        r.vy = v.y;
        r.vz = v.z;
        r.damage = damage;
        ACTIVE.add(r);
    }

    private static void tickLevel(ServerLevel level) {
        for (int i = ACTIVE.size() - 1; i >= 0; i--) {
            Round r = ACTIVE.get(i);
            if (r.level != level) {
                continue;
            }
            if (r.tick(level)) {
                ACTIVE.remove(i);
            }
        }
    }

    private static final class Round {
        ServerLevel level;
        @Nullable
        Entity owner;
        double x;
        double y;
        double z;
        double vx;
        double vy;
        double vz;
        float damage;
        int life;

        /** @return true = 本 tick 结束（命中/入水/寿命到） */
        boolean tick(ServerLevel sl) {
            if (this.life++ > F14GunBulletEntity.MAX_LIFE) {
                sl.sendParticles(ParticleTypes.SMOKE, this.x, this.y, this.z, 2,
                        0.06D, 0.06D, 0.06D, 0.004D);
                return true;
            }
            Vec3 from = new Vec3(this.x, this.y, this.z);
            Vec3 to = from.add(this.vx, this.vy, this.vz);

            // ⛔ ClipContext 的 entity 参数不能为 null：1.20.1 的
            // CollisionContext.of(null) 会直接 new EntityCollisionContext(null)
            // 并在构造里调 entity.isDescending() → NPE（服务端 tick 崩溃）。
            // 用开火载具作为碰撞上下文；它即使已移除也是合法对象。
            Entity contextEntity = this.owner;
            if (contextEntity == null) {
                return true;
            }
            BlockHitResult blockHit = sl.clip(new ClipContext(from, to,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, contextEntity));
            if (blockHit.getType() != HitResult.Type.MISS) {
                if (sl.getBlockState(blockHit.getBlockPos()).liquid()) {
                    // 入水水花走事件总线（旧实现是 sendParticles，32 格外看不到）
                    chinese.steel.com.net.WeaponFxBus.queueImpact(sl, blockHit.getLocation(),
                            new Vec3(0.0D, 1.0D, 0.0D), ImpactSurface.WATER, 1.0F);
                } else {
                    F14GunBulletEntity.impactBlock(sl, blockHit, sl.random);
                }
                return true;
            }

            Entity source = this.owner != null && !this.owner.isRemoved() ? this.owner : null;
            Entity hit = F14GunBulletEntity.sweepEntity(sl, this.owner, source, from, to);
            if (hit != null) {
                F14GunBulletEntity.impactEntity(sl, hit, to, this.damage,
                        F14GunBulletEntity.backOf(new Vec3(this.vx, this.vy, this.vz)));
                return true;
            }

            this.x = to.x;
            this.y = to.y;
            this.z = to.z;
            this.vy -= F14GunBulletEntity.GRAVITY;
            return false;
        }
    }

    private F14GunBallistics() {
    }
}
