package chinese.steel.com.entity;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * <b>航空火箭弹</b>（AH-64 火箭巢，无制导）。
 *
 * <p>直线飞行 + 极小重力，撞到方块/实体即爆。判定用「上一 tick 位置 → 本 tick 位置」
 * 的线段裁剪，而不是逐 tick 点检测 —— 1.45 格/tick 的速度下点检测会直接穿过薄墙。
 */
public class AircraftRocketEntity extends Entity {

    private static final double SPEED = 1.45D;
    private static final double GRAVITY = 0.006D;
    private static final int MAX_LIFE = 120;
    private static final float POWER = 3.0F;

    private Entity owner;
    private int life;

    public AircraftRocketEntity(EntityType<? extends AircraftRocketEntity> type, Level level) {
        super(type, level);
    }

    /** 发射者（载机）。载具 {@code hurt()} 用它识别「自家弹药」的爆炸并豁免。 */
    @Nullable
    public Entity ownerEntity() {
        return this.owner;
    }

    public AircraftRocketEntity(Level level, Entity owner, Vec3 origin, Vec3 direction,
                                Vec3 inherited, float power) {
        this(chinese.steel.com.registry.IcbmRegistry.ROCKET, level);
        this.owner = owner;
        this.setPos(origin.x, origin.y, origin.z);
        // 载机速度只继承一部分：火箭刚离巢时还要靠自身推力加速
        Vec3 v = direction.normalize().scale(SPEED).add(inherited.scale(0.25D));
        this.setDeltaMovement(v);
        this.setYRot((float) (Math.atan2(-v.x, v.z) * (180.0D / Math.PI)));
        this.setXRot((float) (Math.atan2(v.y, Math.hypot(v.x, v.z)) * (180.0D / Math.PI)));
        this.yRotO = this.getYRot();
        this.xRotO = this.getXRot();
    }

    @Override
    public void tick() {
        super.tick();
        if (this.life++ > MAX_LIFE) {
            this.discard();
            return;
        }
        Vec3 from = this.position();
        Vec3 motion = this.getDeltaMovement().add(0.0D, -GRAVITY, 0.0D);
        Vec3 to = from.add(motion);

        // 方块
        BlockHitResult blockHit = this.level().clip(new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
        if (blockHit.getType() != HitResult.Type.MISS) {
            this.detonate(blockHit.getLocation(), true);
            return;
        }
        // 实体（含 owner 乘员排除：倒射火箭不会命中自己驾驶的载具，与
        // AircraftMissileEntity 的碰撞豁免约定一致）
        AABB sweep = new AABB(from, to).inflate(
                chinese.steel.com.entity.hitbox.ObbHitbox.QUERY_MARGIN);
        List<Entity> hits = this.level().getEntities(this, sweep,
                e -> e != this && e != this.owner && e.isAlive() && !e.isSpectator()
                        && e.getVehicle() != this.owner);
        for (Entity e : hits) {
            // 线段求交（OBB 目标走有向盒）：薄机翼也不会被点判定穿过去
            Vec3 hitPos = chinese.steel.com.entity.hitbox.ObbHitbox.clip(e, from, to, 0.25D);
            if (hitPos != null) {
                // 命中实体：空爆（与撞方块的地爆分开，客户端演出不同）
                this.detonate(hitPos, false);
                return;
            }
        }

        this.setPos(to.x, to.y, to.z);
        this.setDeltaMovement(motion);
        this.setYRot((float) (Math.atan2(-motion.x, motion.z) * (180.0D / Math.PI)));
        this.setXRot((float) (Math.atan2(motion.y, Math.hypot(motion.x, motion.z))
                * (180.0D / Math.PI)));

        if (this.level().isClientSide) {
            this.level().addParticle(ParticleTypes.SMOKE,
                    to.x, to.y, to.z, 0.0D, 0.0D, 0.0D);
            this.level().addParticle(ParticleTypes.FLAME,
                    to.x - motion.x * 0.5D, to.y - motion.y * 0.5D, to.z - motion.z * 0.5D,
                    0.0D, 0.0D, 0.0D);
        }
    }

    /**
     * 引爆：结算留在服务端，<b>表现改走事件总线</b>。
     *
     * <p>旧实现发的 2 个 {@code EXPLOSION} 粒子只到 32 格内的玩家（{@code sendParticles}
     * 的硬限），火箭巢打在 100+ 格外时画面上什么都没有。现在由 {@code WeaponFxBus}
     * 把地爆/空爆作为事件发给 512 格内的玩家，客户端按距离决定演出等级。
     *
     * @param ground true = 撞方块/地面（地爆），false = 命中实体（空爆）
     */
    private void detonate(Vec3 at, boolean ground) {
        if (this.level() instanceof ServerLevel sl) {
            // 地形破坏由 /icbm terrain 控制：关闭时只保留伤害、粒子与音效。
            sl.explode(this, at.x, at.y, at.z, POWER,
                    MunitionRules.get(sl.getServer()).explosionInteraction());
            Vec3 v = this.getDeltaMovement();
            double len = v.length();
            chinese.steel.com.net.WeaponFxBus.queueDetonation(sl, at,
                    len > 1.0E-4D ? v.scale(1.0D / len) : new Vec3(0.0D, 1.0D, 0.0D),
                    ground, POWER);
            sl.playSound(null, at.x, at.y, at.z, SoundEvents.GENERIC_EXPLODE,
                    SoundSource.NEUTRAL, 3.0F, 1.3F);
        }
        this.discard();
    }

    @Override
    protected void defineSynchedData() {
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
    }

    @Override
    public boolean isPickable() {
        return false;
    }
}
