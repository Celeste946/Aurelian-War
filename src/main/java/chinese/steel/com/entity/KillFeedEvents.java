package chinese.steel.com.entity;

import chinese.steel.com.net.IcbmNetwork;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;

/**
 * 击杀播报的服务端入口（只做判定与广播，不存任何状态）。
 *
 * 两类事件共用一条通道：
 * - {@link #playerKilled}：玩家击杀玩家（由 {@code LivingEntityMixin} 的 {@code die} 调用）；
 * - {@link #vehicleDestroyed}：玩家摧毁本模组载具（由各载具 {@code hurt} / {@code damage} 的
 *   「血量归零」分支调用）。载具用**翻译键**下发，客户端按自己的语言显示。
 *
 * 开火方怎么找
 * 不能只看 {@code source.getEntity()}：导弹 / 火箭 / 航弹的伤害源实体是**弹丸本身**，机炮与坦克机枪更是
 * {@code generic()}（连实体都没有）。{@link #playerKiller} 沿 {@link OwnedProjectile} 的发射者逐级回溯到
 * 载具，再取载具驾驶员；因此「直升机 / 坦克 / 导弹 / 机炮打掉对方载具」都能播报，而人机驾驶的载具
 * 因为没有玩家乘客，不会把战果误记给任何人。
 */
public final class KillFeedEvents {

    /** 回溯链上限：弹丸 → 载具 → 乘客，正常最多 2 层，留余量防止异常数据成环。 */
    private static final int MAX_CHAIN = 6;

    /**
     * 玩家摧毁载具。
     * @param victim 被摧毁的载具实体
     * @param source 致死伤害源（可为 {@code null}，撞击/自爆等无来源的情况直接跳过）
     */
    public static void vehicleDestroyed(Entity victim, DamageSource source) {
        if (source == null || victim.level().isClientSide || victim.isRemoved()) {
            return;
        }
        if (!(victim.level() instanceof ServerLevel level)) {
            return;
        }
        ServerPlayer shooter = playerKiller(source);
        if (shooter == null || shooter == victim) {
            return;
        }
        if (shooter.getVehicle() == victim) {
            return;   // 自己的载具被自己炸了，不算击杀
        }
        IcbmNetwork.broadcastKill(level, shooter.getName().getString(),
                victim.getType().getDescriptionId(), true);
    }

    /**
     * 从伤害源回溯「扣扳机的玩家」。
     *
     * 依次看 {@code getEntity()}（起因实体）与 {@code getDirectEntity()}（直接实体）：导弹的空爆伤害把
     * 起因实体留空、只填了弹丸本身，只看前者会漏掉一半杀伤方式。
     */
    @Nullable
    public static ServerPlayer playerKiller(DamageSource source) {
        ServerPlayer shooter = playerBehind(source.getEntity(), 0);
        return shooter != null ? shooter : playerBehind(source.getDirectEntity(), 0);
    }

    /** 沿「弹丸 → 发射者 → 载具驾驶员」回溯；回溯不到玩家（人机 / 环境）返回 {@code null}。 */
    @Nullable
    private static ServerPlayer playerBehind(@Nullable Entity entity, int depth) {
        if (entity == null || depth > MAX_CHAIN) {
            return null;
        }
        if (entity instanceof ServerPlayer player) {
            return player;
        }
        if (entity instanceof OwnedProjectile projectile) {
            ServerPlayer owner = playerBehind(projectile.ownerEntity(), depth + 1);
            if (owner != null) {
                return owner;
            }
        }
        return entity.getControllingPassenger() instanceof ServerPlayer pilot ? pilot : null;
    }

    /**
     * 给不带实体的伤害源补上弹丸 / 开火方（机炮与坦克机枪的 {@code generic()}）。
     *
     * 只改归属字段，不换伤害类型：伤害数值、护甲/附魔结算与原来完全一致，避免把机炮伤害变成爆炸伤害
     * 引起平衡漂移。
     */
    public static DamageSource attributed(DamageSource base, @Nullable Entity direct,
                                          @Nullable Entity owner) {
        return new DamageSource(base.typeHolder(), direct, owner);
    }

    private KillFeedEvents() {
    }
}
