package chinese.steel.com.entity;

import chinese.steel.com.net.IcbmEventPayload;
import chinese.steel.com.net.IcbmNetwork;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

/**
 * <b>航空炸弹</b>（B-2 弹舱投放，自由落体 + 落地爆炸）。
 *
 * <p>投放时继承载机 65% 的前向速度，之后只受重力与空气阻力：从高空投下会画出
 * 一条前伸的抛物线，正好落在投弹点前方——这是轰炸机需要「提前量」的来源。
 * 落地/撞方块立即引爆（普通航弹按 {@link MunitionRules} 的开关决定
 * {@link Level.ExplosionInteraction#BLOCK} 还是 {@code NONE}）。
 *
 * <p>生成后前 8 tick 不与投放者碰撞：否则载机俯冲投弹时会打到自己。
 *
 * <h2>弹种</h2>
 * {@link #TYPE_CONVENTIONAL} 常规航弹（威力 5）；{@link #TYPE_NUKE} 核航弹
 * （威力 20 + 24 格冲击波伤害 + B-2 核航弹专属的 {@code EV_DETONATE} 地爆蘑菇云演出）。
 * 弹种写在同步字段里，渲染器据此换 {@code bomb_mesh} / {@code nukebomb_mesh}。
 */
public class GravityBombEntity extends Entity {

    public static final int TYPE_CONVENTIONAL = 0;
    public static final int TYPE_NUKE = 1;

    /** 重力（格/tick²）：比实体默认 0.08 略小，炸弹的弹道更平。 */
    private static final double GRAVITY = 0.055D;
    /** 空气阻力（每 tick 保留比例）。 */
    private static final double DRAG = 0.995D;
    /** 爆炸威力（TNT = 4）。 */
    private static final float POWER = 5.0F;
    // 核航弹的威力/冲击波半径/伤害统一在 NuclearBlast.Profile.GRAVITY_NUKE 定义
    /** 核爆演出半径（喂给客户端蘑菇云/闪光，与洲际导弹一致用 12）。 */
    private static final float NUKE_FX_RADIUS = 12.0F;
    private static final int MAX_LIFE = 600;
    /** 出生后忽略投放者的 tick 数。 */
    private static final int ARM_DELAY = 8;

    private static final EntityDataAccessor<Integer> DATA_TYPE =
            SynchedEntityData.defineId(GravityBombEntity.class, EntityDataSerializers.INT);

    private Entity owner;
    private int life;

    public int bombType() {
        return this.entityData.get(DATA_TYPE);
    }

    public GravityBombEntity(EntityType<? extends GravityBombEntity> type, Level level) {
        super(type, level);
    }

    /** 投弹者（载机）。载具 {@code hurt()} 用它识别「自家弹药」的爆炸并豁免。 */
    @Nullable
    public Entity ownerEntity() {
        return this.owner;
    }

    public GravityBombEntity(Level level, Entity owner, Vec3 origin, Vec3 inherited, int type) {
        this(chinese.steel.com.registry.IcbmRegistry.BOMB, level);
        this.owner = owner;
        this.setPos(origin.x, origin.y, origin.z);
        this.setDeltaMovement(inherited);
        this.entityData.set(DATA_TYPE, type);
    }

    @Override
    public void tick() {
        super.tick();
        if (this.life++ > MAX_LIFE) {
            this.discard();
            return;
        }
        Vec3 from = this.position();
        Vec3 motion = this.getDeltaMovement();
        motion = new Vec3(motion.x * DRAG, motion.y - GRAVITY, motion.z * DRAG);
        Vec3 to = from.add(motion);

        BlockHitResult hit = this.level().clip(new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
        if (hit.getType() != HitResult.Type.MISS) {
            this.detonate(hit.getLocation(), true);
            return;
        }

        // 压到实体也算命中（直接砸在生物/载具头上；含 owner 乘员排除——
        // 低空开舱投弹不会砸中自己驾驶的载具，与 AircraftMissileEntity 约定一致）
        if (this.life > ARM_DELAY) {
            AABB sweep = new AABB(from, to).inflate(0.5D);
            for (Entity e : this.level().getEntities(this, sweep,
                    e -> e != this && e != this.owner && e.isAlive()
                            && e.getVehicle() != this.owner)) {
                if (e.getBoundingBox().inflate(0.2D).contains(to)) {
                    // 砸中实体：空爆（没有地表，不出尘环与土柱）
                    this.detonate(to, false);
                    return;
                }
            }
        }

        this.setPos(to.x, to.y, to.z);
        this.setDeltaMovement(motion);
        this.faceMotion(motion);

        if (this.level().isClientSide && (this.tickCount & 1) == 0) {
            this.level().addParticle(ParticleTypes.CLOUD, to.x, to.y, to.z, 0.0D, 0.0D, 0.0D);
        }
    }

    /**
     * 让弹体朝向速度方向（弹头朝前/朝下）。
     *
     * <p>之前完全没有写 yaw/xRot，渲染器按 {@code Y(180°−0)} 画出来就是<b>横躺</b>在
     * 空中。约定与载具一致：yaw 0 = 模型 −Z 朝 +Z，pitch 正 = 抬头，所以：
     * <ul>
     *   <li>yaw = atan2(−vx, vz)：水平速度几乎为 0 时保留上一帧朝向，避免竖直下落时乱转；</li>
     *   <li>pitch = atan2(vy, 水平速度)：自由落体时会自然转到 −90°（弹头朝下）。</li>
     * </ul>
     */
    private void faceMotion(Vec3 motion) {
        double horizontal = Math.hypot(motion.x, motion.z);
        if (horizontal > 1.0E-4D) {
            this.setYRot((float) (Math.atan2(-motion.x, motion.z) * (180.0D / Math.PI)));
        }
        this.setXRot((float) (Math.atan2(motion.y, horizontal) * (180.0D / Math.PI)));
    }

    /**
     * 引爆。
     *
     * @param ground true = 撞方块/地面（地爆），false = 砸中实体（空爆）
     */
    private void detonate(Vec3 at, boolean ground) {
        if (!this.level().isClientSide) {
            boolean nuke = this.bombType() == TYPE_NUKE;
            if (nuke && this.level() instanceof ServerLevel sl) {
                // 核航弹：冲击波/点燃/归属统一由 NuclearBlast 结算（旧实现只打
                // LivingEntity，爆心内的航空器毫发无伤）。
                NuclearBlast.detonate(sl, this, this.owner, at, NuclearBlast.Profile.GRAVITY_NUKE);
                // B-2 核航弹专属：贴地蘑菇云 + 暖色白闪。
                // 洲际导弹走 EV_DETONATE_ICBM 的冷色空爆，两者不再共用演出。
                IcbmNetwork.broadcast(sl, at, IcbmEventPayload.EV_DETONATE, NUKE_FX_RADIUS);
            } else if (this.level() instanceof ServerLevel sl) {
                // 地形破坏由 /icbm terrain 控制：关闭时只保留伤害与粒子。
                sl.explode(this, at.x, at.y, at.z, POWER,
                        MunitionRules.get(sl.getServer()).explosionInteraction());
                // 常规航弹的表现改走事件总线：旧的 EXPLOSION_EMITTER 粒子只到 32 格内的玩家
                // （sendParticles 硬限），高空投弹落在几百格外时画面上什么都没有。
                Vec3 v = this.getDeltaMovement();
                double len = v.length();
                chinese.steel.com.net.WeaponFxBus.queueDetonation(sl, at,
                        len > 1.0E-4D ? v.scale(1.0D / len) : new Vec3(0.0D, 1.0D, 0.0D),
                        ground, POWER);
                sl.playSound(null, at.x, at.y, at.z, SoundEvents.GENERIC_EXPLODE,
                        SoundSource.NEUTRAL, 4.0F, 0.75F);
            }
        }
        this.discard();
    }

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_TYPE, TYPE_CONVENTIONAL);
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        // 弹种要能随存档/命令（summon NBT）恢复，否则 /summon 只能投常规弹
        this.entityData.set(DATA_TYPE, tag.contains("BombType") ? tag.getInt("BombType") : TYPE_CONVENTIONAL);
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putInt("BombType", this.bombType());
    }

    @Override
    public boolean isPickable() {
        return false;
    }
}
