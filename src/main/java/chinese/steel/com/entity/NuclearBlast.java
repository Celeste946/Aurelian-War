package chinese.steel.com.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.HitResult;import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 核爆结算（深模块）：一处实现，洲际导弹空爆与 B-2 核航弹地爆共用。
 *
 * <h2>为什么单独抽出来</h2>
 * 旧实现是两段几乎相同的内联循环，且存在三个实质缺陷：
 * <ol>
 *   <li><b>只打 {@link LivingEntity}</b>：{@code if (!(e instanceof LivingEntity)) continue}
 *       让本模组的航空器 / 发射车 / 近防炮在核爆中心<b>毫发无伤</b>——蘑菇云升起，
 *       停在爆心的 B-2 完好无损；</li>
 *   <li><b>原版爆炸已经把范围内生物打成无敌帧</b>（{@code invulnerableTime = 20}），
 *       紧随其后的「额外冲击波」用 {@code hurt} 会被无敌帧吞掉，30 格杀伤半径
 *       实际只在 12 格外生效；</li>
 *   <li><b>无遮挡、无归属</b>：山体后面的目标与空旷地一样吃满伤害；击杀记不到
 *       发射者头上（{@code explosion(this, null)}）。</li>
 * </ol>
 *
 * <h2>结算模型</h2>
 * <pre>
 *   t      = 1 − d / R
 *   dmg    = DAMAGE × t^1.6            （比线性更陡：近爆心致命、边缘擦伤）
 *   dmg   ×= 0.35                      （爆心与目标之间被方块挡住）
 *   dmg   ×= 载具系数                   （航空器 ×1.25：蒙皮薄、冲击波投影面积大）
 * </pre>
 * 所有实体统一走 {@code hurt}，因此护甲 / 抗性 / 各自的伤害过滤链（含载具的
 * 自家弹药豁免）依然生效——核爆不应该绕过游戏既有的减伤规则。
 */
public final class NuclearBlast {

    /** 已结算过的实体在同 tick 内的去重标记，避免一次核爆被多次回调重复结算。 */
    private static final int MAX_IGNITE = 48;

    /**
     * 核爆参数。
     *
     * @param power       原版爆炸威力（决定挖坑半径：TNT = 4，ICBM 用 12）
     * @param radius      冲击波杀伤半径（格）
     * @param damage      爆心伤害（线性衰减前）
     * @param ignite      是否点燃地表
     * @param knockback   击退强度（格/tick 量级）
     * @param fxRadius    客户端演出半径（蘑菇云 / 白闪）
     */
    public record Profile(float power, double radius, float damage,
                          boolean ignite, double knockback, float fxRadius) {

        /** 洲际导弹：高空空爆，冷色蘑菇云，火球半径更大。 */
        public static final Profile ICBM = new Profile(12.0F, 30.0D, 90.0F, true, 1.5D, 12.0F);
        /** B-2 核航弹：贴地地爆，暖色蘑菇云。 */
        public static final Profile GRAVITY_NUKE = new Profile(14.0F, 24.0D, 90.0F, true, 1.2D, 12.0F);
    }

    /**
     * 执行一次核爆。
     *
     * @param level   服务端世界（调用方保证）
     * @param source  爆炸源实体（弹体本身，用于伤害类型与「自家弹药豁免」判定）
     * @param attacker 归属者（发射者 / 投放载机），可为 null
     * @param at      爆心
     * @param profile 参数
     */
    public static void detonate(ServerLevel level, Entity source, @Nullable Entity attacker,
                                Vec3 at, Profile profile) {
        MunitionRules rules = MunitionRules.get(level.getServer());
        level.explode(source, at.x, at.y, at.z, profile.power(),
                rules.explosionInteraction());

        DamageSource dmgSrc = level.damageSources().explosion(source, attacker);
        double r = profile.radius();
        for (Entity e : level.getEntities(source, new net.minecraft.world.phys.AABB(at, at).inflate(r))) {
            if (e == source || e.isRemoved() || !e.isAlive()) {
                continue;
            }
            // 投放者本身豁免：低空投核弹是合法战术动作，不该炸掉自己的载机。
            if (attacker != null && (e == attacker || e.getVehicle() == attacker)) {
                continue;
            }
            Vec3 center = e.getBoundingBox().getCenter();
            double d = center.distanceTo(at);
            if (d >= r) {
                continue;
            }
            double t = 1.0D - d / r;
            double dmg = profile.damage() * Math.pow(t, 1.6D);
            if (isOccluded(level, at, center, source)) {
                dmg *= 0.35D;
            }
            if (isArmored(e)) {
                dmg *= 1.25D;   // 载具蒙皮薄、迎风面积大
            }
            if (dmg < 1.0D) {
                continue;
            }
            // 原版爆炸刚刚给生物打了 20 tick 无敌帧；不清零的话这一发会被吞掉。
            if (e instanceof LivingEntity living) {
                living.invulnerableTime = 0;
            }
            e.hurt(dmgSrc, (float) dmg);
            applyKnockback(e, at, center, t, profile.knockback());
        }

        if (profile.ignite() && rules.terrainDestruction()) {
            igniteGround(level, at, r);
        }

        level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, at.x, at.y, at.z,
                3, r * 0.05D, 0.0D, r * 0.05D, 0.0D);
        level.playSound(null, at.x, at.y, at.z, SoundEvents.GENERIC_EXPLODE,
                SoundSource.NEUTRAL, 8.0F, 0.55F);
    }

    /** 爆心 → 目标之间是否被方块挡住（只看碰撞形状，忽略液体）。 */
    private static boolean isOccluded(ServerLevel level, Vec3 at, Vec3 target, Entity source) {
        return level.clip(new ClipContext(at, target,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, source))
                .getType() == HitResult.Type.BLOCK;
    }

    /** 本模组的载具/航空器：走的不是 LivingEntity，但同样该被冲击波撕开。 */
    private static boolean isArmored(Entity e) {
        return e instanceof AbstractAircraftEntity
                || e instanceof J20Entity
                || e instanceof TelLauncherEntity
                || e instanceof Type1130Entity;
    }

    private static void applyKnockback(Entity e, Vec3 at, Vec3 center, double t, double strength) {
        if (strength <= 0.0D || e instanceof AbstractAircraftEntity || e instanceof J20Entity) {
            return;   // 重型航空器不被冲击波平移（会被当成瞬移）
        }
        Vec3 dir = center.subtract(at);
        double len = dir.length();
        if (len < 1.0E-4D) {
            return;
        }
        double k = strength * t;
        e.push(dir.x / len * k, 0.35D * k, dir.z / len * k);
        e.hurtMarked = true;
    }

    /** 地表点燃：内圈 60% 半径随机撒火，上限 {@link #MAX_IGNITE} 处。 */
    private static void igniteGround(ServerLevel level, Vec3 at, double radius) {
        double inner = radius * 0.6D;
        for (int i = 0; i < MAX_IGNITE; i++) {
            double a = level.random.nextDouble() * Math.PI * 2.0D;
            double rr = Math.sqrt(level.random.nextDouble()) * inner;
            int x = (int) Math.floor(at.x + Math.cos(a) * rr);
            int z = (int) Math.floor(at.z + Math.sin(a) * rr);
            int y = (int) Math.floor(at.y + (level.random.nextDouble() - 0.5D) * 8.0D);
            BlockPos pos = new BlockPos(x, y, z);
            if (!level.isLoaded(pos) || !level.isEmptyBlock(pos)) {
                continue;
            }
            BlockPos below = pos.below();
            if (level.getBlockState(below).isSolidRender(level, below)) {
                // getState 会按维度选火/灵魂火，且不做方向推断（不会 NPE）
                level.setBlockAndUpdate(pos, BaseFireBlock.getState(level, pos));
            }
        }
    }

    private NuclearBlast() {
    }
}
