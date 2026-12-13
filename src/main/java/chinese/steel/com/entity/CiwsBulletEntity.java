package chinese.steel.com.entity;

import chinese.steel.com.ballistics.BallisticParams;
import chinese.steel.com.ballistics.BallisticSolver;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 近防炮 30mm 曳光弹（Type-1130 实体弹丸，参考 SuperbWarfare 卓越前线 {@code FastThrowableProjectile} 家族的实体弹做法）。
 *
 * 旧实现是「统计命中」：服务端按 {@code HIT_CHANCE} 掷骰直接扣血，客户端用 {@code BallisticSolver} 重建一条假的抛物线当曳光，曳光永远打在弹道上，看不出脱靶，命中与画面无关。现在换
 * 成真实弹丸：
 * - 物理积分与解算器严格同式：半隐式欧拉 {@code dt = 1/8 tick}、二次阻力 {@code a = -k·|v|·v}、重力 {@code g}，全部直接引用 {@link BallisticSolver#SUBSTEPS}/{@code DT} 与
 * {@link Type1130Entity#BALLISTICS}，炮塔瞄哪，弹就真飞哪；
 * - 命中率从物理里长出来：出膛带小锥散布（±0.6°），命中概率 = 散布 × 目标尺寸 × 距离的自然函数（近处稳、远处散），不再有写死的 0.88 / 0.18，打导弹看运气、打近处怪很稳，这正是近
 * 防炮该有的手感；
 * - 扫掠碰撞：4.4 格/tick 的弹速下逐 tick 点检会穿过 0.6 格宽的弹体，所以用「上一位置 → 本位置」线段对目标包围盒做 {@code AABB.clip} 求交（与解算器同源的外弹道保证提前点一致）；
 * - 弹着特效服务端播（SW Grapeshot 同款）：方块碎屑沿命中面法向喷出 + 烟团，金属面带火花与金属声；命中实体喷会心火花；入水即熄（溅水花）。音效按概率节流，20 发/s 的射速下逐发播会糊
 * 成噪音墙（与机炮同一教训）。
 *
 * 物理两端各算一份（与 {@link AircraftRocketEntity} 同约定）：客户端拿原版生成包里的初速自行复算轨迹画曳光（见 {@code CiwsBulletFx}），命中结算只在服务端。
 */
public class CiwsBulletEntity extends Entity implements OwnedProjectile {

    /** 最长飞行寿命（tick）：交战窗口 120 + 高抛余量（340 格极限射程 121 tick），超时自然消散。 */
    private static final int MAX_LIFE = 220;
    /** 目标包围盒命中判定外扩（格）：补偿 30mm 弹径 + 引信余量。 */
    public static final double HIT_INFLATE = 0.2D;
    /** 命中判定接受半径的下限（格）：再小的目标（弹丸级）也按这个宽度算。 */
    private static final double MIN_ACCEPT_RADIUS = 0.3D;
    /** 渲染半径（格）²：与注册处 {@code clientTrackingRange(16)} = 256 格一致。 */
    private static final double RENDER_DIST_SQR = 256.0D * 256.0D;

    @Nullable
    private Entity owner;
    private int life;
    private float damage;

    public CiwsBulletEntity(EntityType<? extends CiwsBulletEntity> type, Level level) {
        super(type, level);
        // 2 格长曳光贴边会闪失：小 AABB 弹射物一律关视锥剔除（项目教训 2026-11-14）
        this.noCulling = true;
    }

    /** 发射者（炮塔）。弹扫掠碰撞时豁免自家炮塔与其乘客。 */
    @Nullable
    public Entity ownerEntity() {
        return this.owner;
    }

    /**
     * 出膛：位置 = 炮口，速度 = 方向 × 初速（方向已含散布）。
     *
     * 物理参数从 {@code Type1130Entity.BALLISTICS} 注入而不是写死，弹丸永远和炮塔解算用的是同一份 {@link BallisticParams}。
     */
    public CiwsBulletEntity(Level level, Entity owner, Vec3 origin, Vec3 dirArg,
                            BallisticParams ballistics, float damage) {
        this(chinese.steel.com.registry.IcbmRegistry.CIWS_BULLET, level);
        this.owner = owner;
        this.damage = damage;
        Vec3 dir = dirArg.normalize();
        this.setPos(origin.x, origin.y, origin.z);
        this.setDeltaMovement(dir.scale(ballistics.muzzleSpeed()));
        this.setYRot((float) (Math.atan2(-dir.x, dir.z) * (180.0D / Math.PI)));
        this.setXRot((float) (Math.atan2(dir.y, Math.hypot(dir.x, dir.z)) * (180.0D / Math.PI)));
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

        // ---- 外弹道积分：与 BallisticSolver 同式（半隐式欧拉 dt=1/8）----
        // 积分用子步（保证与解算器的落点一致），碰撞用整 tick 线段（一次裁剪就够：
        // 线段裁剪对 4.4 格长的整段同样无隧穿，比分 8 段省 8 倍射线）。
        BallisticParams bp = Type1130Entity.BALLISTICS;
        Vec3 v = this.getDeltaMovement();
        double px = this.getX();
        double py = this.getY();
        double pz = this.getZ();
        Vec3 from = new Vec3(px, py, pz);
        for (int i = 0; i < BallisticSolver.SUBSTEPS; i++) {
            double speed = v.length();
            double k = bp.drag() * speed;
            v = new Vec3(
                    v.x - k * v.x * BallisticSolver.DT,
                    v.y - (k * v.y + bp.gravity()) * BallisticSolver.DT,
                    v.z - k * v.z * BallisticSolver.DT);
            px += v.x * BallisticSolver.DT;
            py += v.y * BallisticSolver.DT;
            pz += v.z * BallisticSolver.DT;
        }
        Vec3 to = new Vec3(px, py, pz);
        Vec3 motion = to.subtract(from);

        boolean server = !this.level().isClientSide;
        if (server) {
            // ---- 方块 ----
            BlockHitResult blockHit = this.level().clip(new ClipContext(from, to,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
            if (blockHit.getType() != HitResult.Type.MISS) {
                this.impactBlock((ServerLevel) this.level(), blockHit);
                this.discard();
                return;
            }
            // ---- 水：入水即熄（SW discardOnWater 同语义）----
            BlockHitResult fluidHit = this.level().clip(new ClipContext(from, to,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, this));
            if (fluidHit.getType() != HitResult.Type.MISS) {
                BlockState state = this.level().getBlockState(fluidHit.getBlockPos());
                if (!state.liquid()) {
                    // 是方块而不是水（流体形状保守命中）：按方块弹着处理
                    this.impactBlock((ServerLevel) this.level(), fluidHit);
                } else {
                    // 入水水花同样走事件总线（旧实现是 sendParticles，32 格外看不到）
                    chinese.steel.com.net.WeaponFxBus.queueImpact((ServerLevel) this.level(),
                            fluidHit.getLocation(), new Vec3(0.0D, 1.0D, 0.0D),
                            ImpactSurface.WATER, 1.5F);
                }
                this.discard();
                return;
            }
            // ---- 实体（扫掠线段求交，防止高速穿过薄目标）----
            Entity hit = this.sweepEntity(from, to);
            if (hit != null) {
                this.impactEntity((ServerLevel) this.level(), hit, to);
                this.discard();
                return;
            }
        }

        this.setPos(px, py, pz);
        this.setDeltaMovement(v);
        this.applyOrientation(v);
    }

    /**
     * 目标的命中接受半径（格）= 包围盒半宽（下限 0.3）+ 弹径/引信余量。
     *
     * 扫掠碰撞与炮塔的「命中可行性门控」共用这一个定义，保证「炮塔认为打得到」和「弹真打得中」是同一套几何。
     */
    public static double acceptanceRadius(Entity target) {
        return Math.max(MIN_ACCEPT_RADIUS, target.getBbWidth() * 0.5D) + HIT_INFLATE;
    }

    /** 线段扫掠命中：OBB 目标按有向盒求交，其它目标走 AABB，取最近者。 */
    @Nullable
    private Entity sweepEntity(Vec3 from, Vec3 to) {
        // 与 F14GunBulletEntity 同一条约定：外扩到飞机的 OBB 半径，否则擦翼弹丸
        // 连候选都进不了（近防炮打高速掠过的战斗机时尤其明显）。
        AABB sweep = new AABB(from, to).inflate(chinese.steel.com.entity.hitbox.ObbHitbox.QUERY_MARGIN);
        List<Entity> candidates = this.level().getEntities(this, sweep,
                e -> e != this && e != this.owner && e.isAlive() && !e.isSpectator()
                        && !(e instanceof CiwsBulletEntity)
                        && e.getVehicle() != this.owner);
        Entity best = null;
        double bestDist = Double.MAX_VALUE;
        for (Entity e : candidates) {
            double inflate = e instanceof chinese.steel.com.entity.hitbox.ObbEntity
                    ? HIT_INFLATE + 0.08D
                    : acceptanceRadius(e);
            Vec3 hit = chinese.steel.com.entity.hitbox.ObbHitbox.clip(e, from, to, inflate);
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

    /** 弹着实体：命中火花改走事件总线（载具/导弹按金属面出火花雨，生物按未知表面）；导弹目标走结构削减（不打爆、不触发核爆）。 */
    private void impactEntity(ServerLevel sl, Entity target, Vec3 at) {
        byte surface = target instanceof IcbmMissileEntity
                || target instanceof AbstractAircraftEntity
                || target instanceof TelLauncherEntity
                || target instanceof Type1130Entity
                ? ImpactSurface.METAL : ImpactSurface.UNKNOWN;
        chinese.steel.com.net.WeaponFxBus.queueImpact(sl, at, this.backDirection(),
                surface, 1.5F);
        if (target instanceof IcbmMissileEntity missile) {
            missile.hitByInterceptor(this.damage);
        } else if (target instanceof LivingEntity living) {
            living.hurt(KillFeedEvents.attributed(this.damageSources().generic(), this, this.owner),
                    this.damage);
        }
    }

    /** 弹道反方向（命中实体时当作「法线」，让火花朝来弹一侧反弹）。 */
    private Vec3 backDirection() {
        Vec3 v = this.getDeltaMovement();
        double len = v.length();
        return len > 1.0E-4D ? v.scale(-1.0D / len) : new Vec3(0.0D, 1.0D, 0.0D);
    }

    /**
     * 弹着方块：表现改走事件总线（碎屑 / 尘土 / 火花 / 焦痕全部由客户端按表面分档生成），服务端只保留金属弹着音。
     *
     * 旧实现是 4 组 BLOCK 碎屑 + 1 缕 SMOKE + 金属面 3 个 CRIT，全部走 {@code sendParticles}，它只发给 32 格内的玩家，而近防炮交战半径 180 格，所以弹着点在画面上几乎不存在（
     * 只有曳光飞进地里消失）。
     */
    private void impactBlock(ServerLevel sl, BlockHitResult hit) {
        BlockPos pos = hit.getBlockPos();
        BlockState state = this.level().getBlockState(pos);
        Vec3 at = hit.getLocation();
        Vec3 normal = new Vec3(hit.getDirection().getStepX(),
                hit.getDirection().getStepY(), hit.getDirection().getStepZ());

        chinese.steel.com.net.WeaponFxBus.queueImpact(sl, at, normal,
                ImpactSurface.of(state), 1.5F);

        // 金属弹着音按概率节流（20 发/s 逐发播会成噪音墙）；音效本身就是近距，无需改。
        SoundType sound = state.getSoundType();
        if (sound == SoundType.METAL || sound == SoundType.ANVIL
                || sound == SoundType.CHAIN || sound == SoundType.COPPER) {
            if (this.random.nextFloat() < 0.3F) {
                double impactSpeed = this.getDeltaMovement().length();
                float vol = (float) Math.min(0.9D, 0.45D + impactSpeed * 0.06D);
                sl.playSound(null, at.x, at.y, at.z, sound.getHitSound(),
                        SoundSource.BLOCKS, vol, 1.4F);
            }
        }
    }

    private void applyOrientation(Vec3 motion) {
        this.setYRot((float) (Math.atan2(-motion.x, motion.z) * (180.0D / Math.PI)));
        this.setXRot((float) (Math.atan2(motion.y, Math.hypot(motion.x, motion.z))
                * (180.0D / Math.PI)));
        this.yRotO = this.getYRot();
        this.xRotO = this.getXRot();
    }

    /**
     * 丢弃服务端位置同步（{@code ClientboundTeleportEntityPacket} 的落点）。
     *
     * 1.20.1 的基类 {@code Entity.lerpTo} 就是 {@code setPos + setRot}：弹速 6 格/tick，
     * 客户端因网络延迟恒定落后服务端 1~3 tick，每 20 tick 一次的「兜底位置同步」一到达
     * 就是 6~18 格的可见瞬移——这正是曳光「异常瞬移」的根源。弹道是两端同式积分的
     * 纯确定性外弹道（同一初速、同一 {@code SUBSTEPS/DT}），客户端视觉不需要服务端
     * 位置纠偏；生成包的初速度量化误差（/8000）在百 tick 积分下发散不到厘米级。
     * 命中结算只在服务端，丢这条包不影响任何 gameplay。
     */
    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot,
                       int posRotationIncrements, boolean teleport) {
    }

    /**
     * 渲染半径放宽到与实体追踪范围一致（16 区块 = 256 格）。
     *
     * 0.12³ 的 AABB 按原版「包围盒 × 64」只有 ~8 格渲染半径；且追踪范围必须覆盖交战半径（180 格）之外的一段弹道余量，旧值 8 区块（128 格）会让远距离交火的曳光在半空中集体消失
     * 。与注册处 {@code clientTrackingRange(16)} 保持一致，改一处记得同步另一处。
     */
    @Override
    public boolean shouldRenderAtSqrDistance(double distance) {
        return distance < RENDER_DIST_SQR;
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    // 弹丸寿命 ≤ 7 s：不持久化（区块卸载随弹自毁，读档侧空实现即可）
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
