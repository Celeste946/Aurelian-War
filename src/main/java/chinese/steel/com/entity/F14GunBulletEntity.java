package chinese.steel.com.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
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
 * <b>F-14 的 M61A1 20mm 实体弹丸</b> —— 弹道与命中参照卓越前线
 * {@code SmallCannonShellEntity}（{@code FastThrowableProjectile} /
 * {@code ProjectileEntity} 家族）。
 *
 * <h2>为什么从 hitscan 改成实体弹</h2>
 * 旧实现每 tick 打一条瞬时射线：伤害立即到账，但空中<b>什么都没有</b> ——
 * 玩家看不到曳光、读不出提前量，脱靶和命中在画面上没有区别。实体弹让弹道
 * 可见（{@code F14GunBulletFx} 画曳光），也让「打提前量」成为真实操作要求。
 *
 * <h2>物理（与卓越前线同式，刻意不带空气阻力）</h2>
 * 参考实现的 {@code ProjectileEntity.tick()} 只有两行运动学：
 * <pre>
 *   pos += v;          // 每 tick 直线位移一步
 *   v.y -= 0.05        // tick 末尾统一施加重力（格/tick²）
 * </pre>
 * ⚠️ 下坠是<b>累计</b>的：{@code y = -g·n(n-1)/2}。40 tick 共掉 39 格、飞 960 格，
 * 等效 2.3° 下坠角 —— 这就是「激光加一点下坠」的手感（近距 100 格只掉 0.3 格）。
 * 不要按「每 tick 掉 g」的直觉估小一个量级。
 * ⛔ 也不要照搬 {@link CiwsBulletEntity} 的二次阻力（{@code -k|v|v}）：那是 30mm
 * 近防炮短距高抛的模型，与本类要复现的参考弹道不是同一条曲线。
 *
 * <h2>命中（扫掠碰撞）</h2>
 * 24 格/tick 的步长下逐 tick 点检必然穿过 0.7 格宽的目标，所以用「上一位置 →
 * 本位置」整 tick 线段对候选包围盒做 {@code AABB.clip} 求交（与
 * {@link CiwsBulletEntity} 同一条管线）。结算分四类：
 * <ul>
 *   <li><b>活体</b>：{@code hurt(damage)} + 会心火花；</li>
 *   <li><b>导弹</b>：{@code hitByInterceptor}（结构削减，不打爆、不触发核爆）；</li>
 *   <li><b>航空器</b>（{@link AbstractAircraftEntity}，含 F-14 / J-20 / AH-64 / B-2）：
 *       {@code hurt(damage)} —— 空战里机炮要能真的打伤对方飞机；</li>
 *   <li><b>方块</b>：碎屑沿命中面法向喷出 + 烟团，金属面加火花与金属声
 *       （20 发/秒的射速下音效按概率节流，否则糊成噪音墙 —— 与近防炮同一教训）。</li>
 * </ul>
 *
 * <p>物理两端各算一份，但只有<b>服务端那份参与结算</b>。客户端的曳光既不走本实体的
 * 位置同步（24 格/tick 下每 2 tick 会被传送包拽回 48 格），也不生成本地实体
 * （飞出发射区块的 ticking 范围后就不再 tick，会永久钉在天空里）——
 * 曳光状态全部放在 {@code F14GunBulletFx} 的客户端列表里，本类只负责权威弹道。
 */
public class F14GunBulletEntity extends Entity {

    /** 重力（格/tick²）：卓越前线 {@code ProjectileEntity.gravity = 0.05f} 的原值。 */
    public static final double GRAVITY = 0.05D;
    /** 飞行寿命（tick）：40 tick × 24 格/tick = 960 格，覆盖机炮全射程。 */
    public static final int MAX_LIFE = 40;
    /** 命中判定外扩（格）：补偿 20mm 弹径 + 引信余量。 */
    private static final double HIT_INFLATE = 0.12D;
    /** 命中接受半径下限（格）：再小的目标（弹丸级）也按这个宽度算。 */
    private static final double MIN_ACCEPT_RADIUS = 0.25D;
    /**
     * 渲染半径（格）²：与注册处 {@code clientTrackingRange(16)} = 256 格一致。
     *
     * <p>客户端不再渲染本实体（曳光在 {@code F14GunBulletFx}），这里只影响
     * 网络追踪范围；保留该重写是为了与 {@code F14GunBulletFx.RENDER_DIST} 保持一致。
     */
    private static final double RENDER_DIST_SQR = 256.0D * 256.0D;

    @Nullable
    private Entity owner;
    private int life;
    private float damage;

    public F14GunBulletEntity(EntityType<? extends F14GunBulletEntity> type, Level level) {
        super(type, level);
        // 小 AABB 弹射物一律关视锥剔除（项目教训 2026-11-14：贴边会整颗闪失）
        this.noCulling = true;
    }

    /** 发射者（F-14）。弹扫掠碰撞时豁免本机与其乘客。 */
    @Nullable
    public Entity ownerEntity() {
        return this.owner;
    }

    /**
     * 出膛：位置 = 炮口，速度 = 方向 × 初速（方向已含散布）。
     *
     * @param muzzleSpeed 出膛初速（格/tick），由 {@code F14Entity} 注入 ——
     *                    与卓越前线 GAU-8 的 {@code Velocity: 24} 同量级
     */
    public F14GunBulletEntity(Level level, Entity owner, Vec3 origin, Vec3 dirArg,
                              double muzzleSpeed, float damage) {
        this(chinese.steel.com.registry.IcbmRegistry.F14_GUN_BULLET, level);
        this.owner = owner;
        this.damage = damage;
        Vec3 dir = dirArg.normalize();
        this.setPos(origin.x, origin.y, origin.z);
        this.setDeltaMovement(dir.scale(muzzleSpeed));
        // 出生帧插值基准：Entity 的 xo/yo/zo 构造默认是 (0,0,0)，baseTick 要到第一次
        // tick 才回填 —— 不设的话出生帧 lerp(partial, xo, pos) 会把弹头从「世界原点」
        // 插到炮口（服务端弹经 spawn 包构造的路径同样中招）。
        this.xo = origin.x;
        this.yo = origin.y;
        this.zo = origin.z;
        this.setYRot((float) (Math.atan2(-dir.x, dir.z) * (180.0D / Math.PI)));
        this.setXRot((float) (Math.atan2(dir.y, Math.hypot(dir.x, dir.z)) * (180.0D / Math.PI)));
        this.yRotO = this.getYRot();
        this.xRotO = this.getXRot();
    }

    @Override
    public void tick() {
        super.tick();
        if (this.life++ > MAX_LIFE) {
            // 打空（无目标）时的收尾：服务端在弹道末端撒一缕淡烟再消失，
            // 避免 960 格外的弹丸「凭空蒸发」看不出耗尽点。
            if (!this.level().isClientSide) {
                ((ServerLevel) this.level()).sendParticles(ParticleTypes.SMOKE,
                        this.getX(), this.getY(), this.getZ(), 2,
                        0.06D, 0.06D, 0.06D, 0.004D);
            }
            this.discard();
            return;
        }

        Vec3 v = this.getDeltaMovement();
        Vec3 from = this.position();
        Vec3 to = from.add(v);

        // ---- 方块 / 水面：两端都判定 ----
        // 客户端必须自己判：24 格/tick 的弹速下，等服务端 discard 包往返
        // （~100 ms）弹迹已经又飞了 ~50 格，视觉上是「曳光穿进地里还在跑」。
        // 两端用同一条 clip、同一几何 → 几乎同 tick 消失；结算（粒子/音效）
        // 仍只在服务端做。
        //
        // 只做一次 Fluid.ANY 的 clip：命中液体即入水熄火，命中实体方块按弹着处理。
        // 旧写法（NONE + ANY 各一次）在 1200 发/分下每 tick 多跑 40-80 条多余的射线。
        boolean server = !this.level().isClientSide;
        BlockHitResult blockHit = this.level().clip(new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, this));
        if (blockHit.getType() != HitResult.Type.MISS) {
            if (server) {
                if (this.level().getBlockState(blockHit.getBlockPos()).liquid()) {
                    // 入水水花同样走事件总线（旧实现是 sendParticles，32 格外看不到）
                    chinese.steel.com.net.WeaponFxBus.queueImpact((ServerLevel) this.level(),
                            blockHit.getLocation(), new Vec3(0.0D, 1.0D, 0.0D),
                            ImpactSurface.WATER, 1.0F);
                } else {
                    impactBlock((ServerLevel) this.level(), blockHit, this.random);
                }
            }
            this.discard();
            return;
        }

        if (server) {
            // ---- 实体（扫掠线段求交，防止高速穿过薄目标；结算只在服务端）----
            Entity hit = sweepEntity(this.level(), this.owner, this, from, to);
            if (hit != null) {
                impactEntity((ServerLevel) this.level(), hit, to, this.damage, backOf(v));
                this.discard();
                return;
            }
        }

        this.setPos(to.x, to.y, to.z);
        // 重力：参考实现在 tick 末尾统一施加（下一 tick 的位移才带下坠）
        this.setDeltaMovement(v.x, v.y - GRAVITY, v.z);
    }

    /** 目标的命中接受半径（格）= 包围盒半宽（下限 0.25）+ 弹径/引信余量。 */
    public static double acceptanceRadius(Entity target) {
        return Math.max(MIN_ACCEPT_RADIUS, target.getBbWidth() * 0.5D) + HIT_INFLATE;
    }

    /**
     * 机炮弹可命中的目标：活体 / 导弹 / 航空器 / 地面载具；排除自己、发射者、
     * 同机乘客与其他弹丸。
     *
     * <p>⛔ 地面载具（{@link TelLauncherEntity}、{@link Type1130Entity}）不是
     * {@link AbstractAircraftEntity} 子类：只写航空器判据时，机炮扫射 TEL / 近防炮
     * 会<b>直接穿过去</b>（无伤害、无弹着），表现为「命中目标处理不完善」。
     * 它们各自实现了 {@code hurt}，与航空器用同一条结算路径。
     */
    public static boolean isBulletTarget(Entity e, @Nullable Entity owner) {
        if (e == null || e == owner || !e.isAlive() || e.isSpectator()) {
            return false;
        }
        if (e instanceof F14GunBulletEntity || e instanceof CiwsBulletEntity) {
            return false;
        }
        if (owner != null && e.getVehicle() == owner) {
            return false;
        }
        return e instanceof LivingEntity
                || e instanceof IcbmMissileEntity
                || e instanceof AbstractAircraftEntity
                || e instanceof TelLauncherEntity
                || e instanceof Type1130Entity;
    }

    /** 线段扫掠命中：OBB 目标按有向盒求交，其它目标走 AABB，取最近者。 */
    @Nullable
    public static Entity sweepEntity(Level level, @Nullable Entity owner, Entity source,
                                     Vec3 from, Vec3 to) {
        // 查询盒必须外扩 ObbHitbox.QUERY_MARGIN：飞机的原版 AABB 只有 5×5，
        // 从翼尖/机头旁边擦过的弹丸否则根本不会把飞机列进候选。
        AABB sweep = new AABB(from, to).inflate(chinese.steel.com.entity.hitbox.ObbHitbox.QUERY_MARGIN);
        List<Entity> candidates = level.getEntities(source, sweep,
                e -> isBulletTarget(e, owner));
        Entity best = null;
        double bestDist = Double.MAX_VALUE;
        for (Entity e : candidates) {
            // OBB 目标（J-20 / F-14）的盒子已经是机体真实形状，只留弹径余量；
            // 生物/导弹等仍用「包围盒半宽 + 弹径」的粗接受半径（保持原手感）。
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

    /**
     * 弹着实体：命中火花改走事件总线（载具/导弹按金属面出火花雨，生物按未知表面）+ 扣血；
     * 导弹走结构削减。
     *
     * <p>扣血统一走 {@code Entity#hurt}（{@link LivingEntity} / 航空器 / TEL / 1130
     * 各自覆写了伤害规则：护盾、去重、撞击坠毁等），不再按类型分叉 ——
     * 否则新增载具类型时要记得同时改这里，漏了就是「打上去没反应」。
     *
     * @param back 弹道反方向（命中实体时当作「法线」，让火花朝来弹一侧反弹）
     */
    public static void impactEntity(ServerLevel sl, Entity target, Vec3 at, float damage,
                                    Vec3 back) {
        byte surface = target instanceof IcbmMissileEntity
                || target instanceof AbstractAircraftEntity
                || target instanceof TelLauncherEntity
                || target instanceof Type1130Entity
                ? ImpactSurface.METAL : ImpactSurface.UNKNOWN;
        chinese.steel.com.net.WeaponFxBus.queueImpact(sl, at, back, surface, 1.0F);
        if (target instanceof IcbmMissileEntity missile) {
            missile.hitByInterceptor(damage);
        } else {
            target.hurt(target.damageSources().generic(), damage);
        }
    }

    /** 弹道反方向（单位向量）；静止时退回 +Y。 */
    public static Vec3 backOf(Vec3 velocity) {
        double len = velocity.length();
        return len > 1.0E-4D ? velocity.scale(-1.0D / len) : new Vec3(0.0D, 1.0D, 0.0D);
    }

    /**
     * 弹着方块：<b>表现改走事件总线</b>（碎屑 / 尘土 / 火花 / 焦痕由客户端按表面分档生成），
     * 服务端只保留金属弹着音（20 发/s 下按概率节流）。
     *
     * <p>旧实现是 3 个 BLOCK 碎屑 + 1 缕 SMOKE + 金属面 2 个 CRIT，全部走
     * {@code sendParticles} —— 它只发给 32 格内的玩家，而机炮交战 100~960 格，
     * 所以弹着点在画面上几乎不存在。
     */
    public static void impactBlock(ServerLevel sl, BlockHitResult hit,
                                   net.minecraft.util.RandomSource random) {
        BlockPos pos = hit.getBlockPos();
        BlockState state = sl.getBlockState(pos);
        Vec3 at = hit.getLocation();
        Vec3 normal = new Vec3(hit.getDirection().getStepX(),
                hit.getDirection().getStepY(), hit.getDirection().getStepZ());

        chinese.steel.com.net.WeaponFxBus.queueImpact(sl, at, normal,
                ImpactSurface.of(state), 1.0F);

        SoundType sound = state.getSoundType();
        if (sound == SoundType.METAL || sound == SoundType.ANVIL
                || sound == SoundType.CHAIN || sound == SoundType.COPPER) {
            if (random.nextFloat() < 0.2F) {
                sl.playSound(null, at.x, at.y, at.z, sound.getHitSound(),
                        SoundSource.BLOCKS, 0.5F, 1.5F);
            }
        }
    }

    /**
     * 渲染半径放宽到与实体追踪范围一致（16 区块 = 256 格）。
     *
     * <p>0.10³ 的 AABB 按原版「包围盒 × 64」只有 ~7 格渲染半径，追踪范围也必须
     * 覆盖机炮交战距离 —— 与注册处 {@code clientTrackingRange(16)} 保持一致，
     * 改一处记得同步另一处（近防炮同款教训）。
     */
    @Override
    public boolean shouldRenderAtSqrDistance(double distance) {
        return distance < RENDER_DIST_SQR;
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    /**
     * 始终 tick —— 机炮射程 960 格远大于服务端的实体 tick 半径（约 10 区块）。
     *
     * <p>⛔ 不覆写的话，弹丸飞出 entity-ticking 边界后就不再 {@code tick()}：
     * 寿命不再走、命中不再判，弹丸会<b>永远停在半空</b>（要等所在区块卸载才被
     * 清掉），160 格外的目标也永远打不中 —— 与 {@link #MAX_LIFE} 的全射程设计
     * 直接冲突。客户端那个不可见的同步副本同样适用（不影响曳光：曳光在
     * {@code F14GunBulletFx} 的本地列表里）。
     */
    @Override
    public boolean isAlwaysTicking() {
        return true;
    }

    // 弹丸寿命 ≤ 2 s：不持久化
    @Override
    protected void readAdditionalSaveData(net.minecraft.nbt.CompoundTag tag) {
    }

    @Override
    protected void addAdditionalSaveData(net.minecraft.nbt.CompoundTag tag) {
    }

    @Override
    protected void defineSynchedData() {
        // 无同步字段：客户端不渲染本实体（曳光走 F14GunBulletFx 的本地列表）
    }
}
