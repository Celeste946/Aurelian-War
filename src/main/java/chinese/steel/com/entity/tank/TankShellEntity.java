package chinese.steel.com.entity.tank;

import chinese.steel.com.entity.ImpactSurface;
import chinese.steel.com.entity.KillFeedEvents;
import chinese.steel.com.entity.MunitionRules;
import chinese.steel.com.entity.OwnedProjectile;
import chinese.steel.com.net.TankBlastFxPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 120mm 主炮炮弹（APFSDS 尾翼稳定脱壳穿甲弹 / HEAT 破甲弹）。
 *
 * 初速 20 格/tick（400 格/s）下逐 tick 点检必然穿墙，因此用「上一位置 → 本位置」线段做方块裁剪 + 目标包围盒扫掠（与 {@code CiwsBulletEntity} 同一范式）。弹道只有重力（坦克炮初速
 * 极高，弹道近乎平直），命中结算全部在服务端。
 */
public class TankShellEntity extends Entity implements OwnedProjectile {

    public static final byte KIND_APFSDS = 0;
    public static final byte KIND_HEAT = 1;

    /** 最长寿命（tick）：20 格/tick 下 100 tick = 2000 格，足够覆盖交战距离。 */
    private static final int MAX_LIFE = 100;
    /** 目标包围盒命中判定外扩（格）。 */
    private static final double HIT_INFLATE = 0.3D;
    /** 渲染半径（格）²：与注册处 {@code clientTrackingRange(16)} = 256 格一致。 */
    private static final double RENDER_DIST_SQR = 256.0D * 256.0D;
    /** 弹道重力（格/tick²）。 */
    private static final double GRAVITY = 0.03D;

    // ---- 弹种参数（ywzj weapons/cannon_120mm_*.json）----
    private static final double APFSDS_SPEED = 20.0D;
    private static final float APFSDS_DAMAGE = 2000.0F;
    private static final double HEAT_SPEED = 15.0D;
    private static final float HEAT_DAMAGE = 500.0F;
    private static final float HEAT_EXPLOSION_DAMAGE = 1500.0F;
    private static final float HEAT_EXPLOSION_RADIUS = 4.0F;

    @Nullable
    private Entity owner;
    private byte kind = KIND_APFSDS;
    private int life;

    public TankShellEntity(EntityType<? extends TankShellEntity> type, Level level) {
        super(type, level);
        this.noCulling = true;
    }

    public TankShellEntity(Level level, Entity owner, Vec3 origin, Vec3 direction, byte kind) {
        this(chinese.steel.com.registry.IcbmRegistry.TANK_SHELL, level);
        this.owner = owner;
        this.kind = kind;
        double speed = kind == KIND_HEAT ? HEAT_SPEED : APFSDS_SPEED;
        Vec3 dir = direction.normalize();
        this.setPos(origin.x, origin.y, origin.z);
        this.setDeltaMovement(dir.scale(speed));
        this.setYRot((float) (Math.atan2(-dir.x, dir.z) * (180.0D / Math.PI)));
        this.setXRot((float) (Math.atan2(dir.y, Math.hypot(dir.x, dir.z)) * (180.0D / Math.PI)));
        this.yRotO = this.getYRot();
        this.xRotO = this.getXRot();
    }

    public byte kind() {
        return this.kind;
    }

    /** 发射者（坦克）。直击伤害源要带它，击杀播报才能沿「炮弹 → 坦克 → 驾驶员」回溯。 */
    @Nullable
    @Override
    public Entity ownerEntity() {
        return this.owner;
    }

    @Override
    public void tick() {
        super.tick();
        if (this.life++ > MAX_LIFE) {
            this.discard();
            return;
        }
        Vec3 v = this.getDeltaMovement();
        Vec3 from = this.position();
        Vec3 to = from.add(v).add(0.0D, -GRAVITY, 0.0D);
        v = v.add(0.0D, -GRAVITY, 0.0D);

        if (!this.level().isClientSide) {
            BlockHitResult blockHit = this.level().clip(new ClipContext(from, to,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
            SweepHit hit = sweepEntity(from, to);
            if (hit != null) {
                this.impactEntity((ServerLevel) this.level(), hit.entity(), hit.point());
                this.discard();
                return;
            }
            if (blockHit.getType() != HitResult.Type.MISS) {
                this.impactBlock((ServerLevel) this.level(), blockHit);
                this.discard();
                return;
            }
        }
        this.setPos(to.x, to.y, to.z);
        this.setDeltaMovement(v);
    }

    /** 线段扫掠的命中结果：目标 + 真实接触点（不是本 tick 的终点）。 */
    private record SweepHit(Entity entity, Vec3 point) {
    }

    /**
     * 线段扫掠命中（最近者）。
     *
     * 必须连接触点一起返回：本弹初速 20 格/tick，一个 tick 的位移就有 20 格，用 {@code to} 当爆心会让爆炸偏移到目标后方十几格（旧实现就是这个偏差）。
     */
    @Nullable
    private SweepHit sweepEntity(Vec3 from, Vec3 to) {
        AABB sweep = new AABB(from, to).inflate(1.0D);
        List<Entity> candidates = this.level().getEntities(this, sweep,
                e -> e != this && e != this.owner && e.isAlive() && !e.isSpectator()
                        && e.getVehicle() != this.owner);
        Entity best = null;
        Vec3 bestPoint = null;
        double bestDist = Double.MAX_VALUE;
        for (Entity e : candidates) {
            AABB box = e.getBoundingBox().inflate(HIT_INFLATE);
            Vec3 hit = box.clip(from, to).orElse(null);
            if (hit == null) {
                continue;
            }
            double d = from.distanceToSqr(hit);
            if (d < bestDist) {
                bestDist = d;
                best = e;
                bestPoint = hit;
            }
        }
        return best == null ? null : new SweepHit(best, bestPoint);
    }

    private void impactEntity(ServerLevel sl, Entity target, Vec3 at) {
        Vec3 incoming = incomingDirection();
        // 实体命中没有方块面，把「迎弹面」当命中面：法线 = 来弹方向的反向（正对入射）。
        // 掠射角度信息仍然保留在 incoming 里，客户端据此做面内拖尾。
        byte surface = target instanceof LivingEntity
                ? ImpactSurface.FLESH : ImpactSurface.VEHICLE;
        TankBlastFxPayload.broadcast(sl, at, incoming.scale(-1.0D), incoming,
                surface, blastPower());
        playImpactSound(sl, at);
        float damage = this.kind == KIND_HEAT ? HEAT_DAMAGE : APFSDS_DAMAGE;
        // generic() 不带实体：补上「炮弹 → 坦克」，击杀播报与仇恨才能追溯到驾驶员
        var source = KillFeedEvents.attributed(this.damageSources().generic(), this, this.owner);
        if (target instanceof LivingEntity living) {
            living.hurt(source, damage);
        } else {
            target.hurt(source, damage);
        }
        if (this.kind == KIND_HEAT) {
            explode(sl, at);
        }
    }

    private void impactBlock(ServerLevel sl, BlockHitResult hit) {
        BlockPos pos = hit.getBlockPos();
        BlockState state = sl.getBlockState(pos);
        Vec3 at = hit.getLocation();
        Vec3 normal = new Vec3(hit.getDirection().getStepX(), hit.getDirection().getStepY(),
                hit.getDirection().getStepZ());
        // 命中面法线 + 真实入射方向一起下发：客户端据此让冲击波环躺在这一面里、
        // 碎屑沿法线抛出、掠射时火花沿面内下游拖尾。
        TankBlastFxPayload.broadcast(sl, at, normal, incomingDirection(),
                ImpactSurface.of(state), blastPower());
        playImpactSound(sl, at);
        if (this.kind == KIND_HEAT) {
            explode(sl, at);
        }
    }

    /** 表现威力系数：破甲弹的战斗部更大，火光/烟柱整体放大。 */
    private float blastPower() {
        return this.kind == KIND_HEAT ? 3.0F : 2.2F;
    }

    /**
     * 命中爆炸声。
     *
     * 从 {@code explode()} 里提出来：「静音的大火球」是最违和的组合，穿甲弹命中现在也会放满场火光，声音必须两种弹一致。40 格衰减 ⇒ 104 格可听，pitch 微随机避免同一发多目标命中
     * 时完全同相。
     */
    private void playImpactSound(ServerLevel sl, Vec3 at) {
        sl.playSound(null, at.x, at.y, at.z,
                chinese.steel.com.registry.IcbmRegistry.TANK_IMPACT_EXPLODE,
                chinese.steel.com.audio.TankAudioSpec.IMPACT.source,
                chinese.steel.com.audio.TankAudioSpec.IMPACT.volume(),
                0.94F + sl.random.nextFloat() * 0.12F);
    }

    /**
     * HEAT 破甲弹：实体伤害按 ywzj 数值自算（1500 × 距离衰减，半径 4），地形破坏走 {@link MunitionRules} 总开关并自行挖坑，不用原版 {@code explode}，避免原版爆炸伤害与自定义
     * 结算叠加。
     *
     * 本方法不含任何表现：火光/烟/冲击波/碎屑统一由 {@code impactEntity} / {@code impactBlock} 的 {@code TankBlastFxPayload} 负责，这里再 {@code queueDetonation} 就是两套
     * 爆炸叠在同一个点上（双重闪光 + 双倍粒子）。
     */
    private void explode(ServerLevel sl, Vec3 at) {
        double radius = HEAT_EXPLOSION_RADIUS;
        for (Entity target : sl.getEntities(this,
                new AABB(at.x - radius, at.y - radius, at.z - radius,
                        at.x + radius, at.y + radius, at.z + radius),
                e -> e != this && e != this.owner && e.isAlive() && !e.isSpectator())) {
            double dist = target.position().add(0.0D, target.getBbHeight() * 0.5D, 0.0D)
                    .distanceTo(at);
            if (dist > radius) {
                continue;
            }
            float falloff = (float) (1.0D - dist / radius);
            target.hurt(this.damageSources().explosion(this, this.owner),
                    HEAT_EXPLOSION_DAMAGE * falloff);
        }
        if (!MunitionRules.get(sl.getServer()).terrainDestruction()) {
            return;
        }
        int r = 2;
        for (BlockPos pos : BlockPos.betweenClosed(
                BlockPos.containing(at.x - r, at.y - r, at.z - r),
                BlockPos.containing(at.x + r, at.y + r, at.z + r))) {
            double dx = pos.getX() + 0.5D - at.x;
            double dy = pos.getY() + 0.5D - at.y;
            double dz = pos.getZ() + 0.5D - at.z;
            if (dx * dx + dy * dy + dz * dz > (r + 0.5D) * (r + 0.5D)) {
                continue;
            }
            BlockState state = sl.getBlockState(pos);
            float hardness = state.getDestroySpeed(sl, pos);
            if (!state.isAir() && hardness >= 0.0F && hardness < 50.0F) {
                sl.destroyBlock(pos, false, this);
            }
        }
    }

    /** 弹丸当前飞行方向（单位向量，指向表面）；速度退化时退化为垂直向下。 */
    private Vec3 incomingDirection() {
        Vec3 v = this.getDeltaMovement();
        double len = v.length();
        return len > 1.0E-4D ? v.scale(1.0D / len) : new Vec3(0.0D, -1.0D, 0.0D);
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distance) {
        return distance < RENDER_DIST_SQR;
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    protected void readAdditionalSaveData(net.minecraft.nbt.CompoundTag tag) {
    }

    @Override
    protected void addAdditionalSaveData(net.minecraft.nbt.CompoundTag tag) {
    }

    @Override
    protected void defineSynchedData() {
    }
}
