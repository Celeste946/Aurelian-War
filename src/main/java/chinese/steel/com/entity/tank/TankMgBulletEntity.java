package chinese.steel.com.entity.tank;

import chinese.steel.com.entity.ImpactSurface;
import chinese.steel.com.entity.KillFeedEvents;
import chinese.steel.com.entity.OwnedProjectile;
import chinese.steel.com.net.WeaponFxBus;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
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
 * 12.7mm 并列机枪弹（实体弹丸，服务端结算命中）。
 *
 * 与 {@link TankShellEntity} 同一范式：弹速 6 格/tick 下逐 tick 点检会穿过薄目标，因此用「上一位置 → 本位置」线段做方块裁剪 + 目标包围盒扫掠。弹道只有重力（12.7mm 初速约 890 m/s
 * ，游戏内按可读性压到 6 格/tick）。
 *
 * 客户端不结算命中；曳光也不按实体位置画，而是用 {@link #tracerHead(float)} 复刻同一条解析弹道（见 {@code anchorReady} 的说明），位置同步包每 2 tick 才来一次，拿它当渲染位置会让
 * 曳光周期性地被拽回，表现为高频抽搐。
 */
public class TankMgBulletEntity extends Entity implements OwnedProjectile {

    /** 最长寿命（tick）：6 格/tick × 60 tick = 360 格，覆盖机枪的有效交战距离。 */
    private static final int MAX_LIFE = 60;
    /** 目标包围盒命中判定外扩（格）：12.7mm 弹径 + 引信余量。 */
    private static final double HIT_INFLATE = 0.15D;
    /** 渲染半径（格）²：与注册处 {@code clientTrackingRange(16)} = 256 格一致。 */
    private static final double RENDER_DIST_SQR = 256.0D * 256.0D;
    /** 弹道重力（格/tick²）。 */
    private static final double GRAVITY = 0.02D;
    /** 初速（格/tick）。 */
    public static final double SPEED = 6.0D;
    /** 单发伤害：M1A2 满血 3000，一发 12.7mm 打掉 2%。 */
    public static final float DAMAGE = 60.0F;

    @Nullable
    private Entity owner;
    private int life;

    // ------------------------------------------------ 客户端本地弹道基准（仅表现）
    /**
     * 生成时（客户端首个 tick，位置 / 速度仍是生成包原值）记下的起点与初速。
     *
     * 为什么曳光不能用实体位置画：注册时 {@code updateInterval = 2}，服务端每 2 tick 才发一次移动包。客户端每 tick 自己积分 +6 格，第 2 tick 的移动包又把它 setPos 回服务端值
     * ，两条位置源不同相，逐帧抖动在 6 格量级上反复横跳，屏幕上看就是曳光「抽搐」。项目里 F-14 机炮曳光踩过同一个坑（24 格/tick 被传送包拽回 → 锯齿状颠簸），解法同样是本地运动学
     * 复刻。
     *
     * 本弹的弹道是纯解析的（直线 + 恒定重力），所以不缓存路径点也能精确复刻。
     */
    private boolean anchorReady;
    private double anchorX;
    private double anchorY;
    private double anchorZ;
    private double anchorVx;
    private double anchorVy;
    private double anchorVz;

    public TankMgBulletEntity(EntityType<? extends TankMgBulletEntity> type, Level level) {
        super(type, level);
        // 小 AABB 弹射物一律关视锥剔除（项目教训 2026-11-14：2 格长曳光贴边会闪失）
        this.noCulling = true;
    }

    public TankMgBulletEntity(Level level, Entity owner, Vec3 origin, Vec3 direction) {
        this(chinese.steel.com.registry.IcbmRegistry.TANK_MG_BULLET, level);
        this.owner = owner;
        Vec3 dir = direction.normalize();
        this.setPos(origin.x, origin.y, origin.z);
        this.setDeltaMovement(dir.scale(SPEED));
        this.setYRot((float) (Math.atan2(-dir.x, dir.z) * (180.0D / Math.PI)));
        this.setXRot((float) (Math.atan2(dir.y, Math.hypot(dir.x, dir.z)) * (180.0D / Math.PI)));
        this.yRotO = this.getYRot();
        this.xRotO = this.getXRot();
    }

    @Nullable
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
        if (this.level().isClientSide) {
            // 客户端不做本地积分：位置与姿态只由服务端包兜底，曳光走
            // {@link #tracerHead(float)} 的解析弹道，两份位置源同时写位置就是
            // 抽搐的根因，这里只留一份（服务端），表现层另起一份解析解。
            if (!this.anchorReady) {
                this.captureAnchor();
            }
            return;
        }
        Vec3 v = this.getDeltaMovement();
        Vec3 from = this.position();
        Vec3 to = from.add(v).add(0.0D, -GRAVITY, 0.0D);
        v = v.add(0.0D, -GRAVITY, 0.0D);

        BlockHitResult blockHit = this.level().clip(new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
        Entity hit = sweepEntity(from, to);
        if (hit != null) {
            WeaponFxBus.queueImpact((ServerLevel) this.level(), from.add(to).scale(0.5D),
                    this.backDirection(), ImpactSurface.METAL, 1.0F);
            hit.hurt(KillFeedEvents.attributed(this.damageSources().generic(), this, this.owner), DAMAGE);
            this.discard();
            return;
        }
        if (blockHit.getType() != HitResult.Type.MISS) {
            this.impactBlock((ServerLevel) this.level(), blockHit);
            this.discard();
            return;
        }
        this.setPos(to.x, to.y, to.z);
        this.setDeltaMovement(v);
    }

    /** 记下本地弹道基准（客户端首 tick；此时位置与速度还未被任何移动包改写）。 */
    private void captureAnchor() {
        Vec3 p = this.position();
        Vec3 v = this.getDeltaMovement();
        this.anchorX = p.x;
        this.anchorY = p.y;
        this.anchorZ = p.z;
        this.anchorVx = v.x;
        this.anchorVy = v.y;
        this.anchorVz = v.z;
        this.anchorReady = true;
    }

    /** 是否已经拿到本地弹道基准（客户端恒为 false 时表示该弹还没开始画）。 */
    public boolean hasTracerAnchor() {
        return this.anchorReady;
    }

    /**
     * 本地解析弹道在 {@code t = tickCount + partial} 处的位置。
     *
     * 与服务端逐 tick 积分同解。服务端每 tick 是 {@code p' = p + v − G·ŷ}、{@code v' = v − G·ŷ}，展开得
     *
     * p(n) = p0 + n·v0 − G·n(n+1)/2
     *
     * 因此这里不需要保存路径点，任意 {@code partial} 都能算出连续位置，帧率无关、不受移动包影响，也就没有可抖的东西。
     */
    public Vec3 tracerHead(float partial) {
        double t = this.tickCount + partial;
        double drop = GRAVITY * t * (t + 1.0D) * 0.5D;
        return new Vec3(this.anchorX + this.anchorVx * t,
                this.anchorY + this.anchorVy * t - drop,
                this.anchorZ + this.anchorVz * t);
    }

    /** 同一时刻的速度（曳光方向与长度用）。{@code v(t) = v0 − G·t·ŷ}。 */
    public Vec3 tracerVelocity(float partial) {
        double t = this.tickCount + partial;
        return new Vec3(this.anchorVx, this.anchorVy - GRAVITY * t, this.anchorVz);
    }

    /** 线段扫掠命中（最近者）。 */
    @Nullable
    private Entity sweepEntity(Vec3 from, Vec3 to) {
        AABB sweep = new AABB(from, to).inflate(1.0D);
        List<Entity> candidates = this.level().getEntities(this, sweep,
                e -> e != this && e != this.owner && e.isAlive() && !e.isSpectator()
                        && e.getVehicle() != this.owner);
        Entity best = null;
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
            }
        }
        return best;
    }

    private void impactBlock(ServerLevel sl, BlockHitResult hit) {
        BlockPos pos = hit.getBlockPos();
        BlockState state = sl.getBlockState(pos);
        Vec3 at = hit.getLocation();
        Vec3 normal = new Vec3(hit.getDirection().getStepX(), hit.getDirection().getStepY(),
                hit.getDirection().getStepZ());
        WeaponFxBus.queueImpact(sl, at, normal, ImpactSurface.of(state), 1.0F);
    }

    private Vec3 backDirection() {
        Vec3 v = this.getDeltaMovement();
        double len = v.length();
        return len > 1.0E-4D ? v.scale(-1.0D / len) : new Vec3(0.0D, 1.0D, 0.0D);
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
