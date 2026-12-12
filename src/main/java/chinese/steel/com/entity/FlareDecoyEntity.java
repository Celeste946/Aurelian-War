package chinese.steel.com.entity;

import chinese.steel.com.registry.IcbmRegistry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * <b>热诱弹（flare decoy）</b>——对齐主包 {@code FlareDecoyEntity} 的运动与干扰语义，
 * 视觉改为 {@code FlareDecoyRenderer}（三层加色光晕）+ {@code FlareDecoyFx}
 * （火星与体积烟团），不再使用原版 FLAME/SMOKE 粒子。
 *
 * <h2>运动</h2>
 * 每 tick 重力 {@value #GRAVITY} 格/t²，自由移动；{@value #LIFE} tick / 入水 / 着地消失。
 * 出筒初速 = 载具速度 × 0.75 + 抛射方向 × speed，带三角分布散布（主包/SW 同款）。
 *
 * <h2>作用</h2>
 * 被动诱饵：{@link AircraftMissileEntity} 每 tick 在 32 格 + 60° 视场锥内按概率改锁；
 * 诱饵烧完消失后导弹的目标失效 → 按当前弹道直飞。
 *
 * <h2>为什么实体本身不画粒子</h2>
 * 原版粒子是 2D 方片、寿命短、不随气流膨胀，高速投放时只是一串离散小方块。
 * 这里把视觉全部交给客户端 FX：加色光晕 + 火星 + 会膨胀的烟团，且不产生任何
 * 网络/实体开销（只读实体位置）。
 */
public class FlareDecoyEntity extends Entity {

    /** 寿命（tick），主包/SW 同值。 */
    public static final int LIFE = 200;
    /** 每 tick 重力（方块/tick²），主包/SW 同值。 */
    public static final double GRAVITY = 0.02D;

    /**
     * 各维度最近一次热诱弹存活 tick（服务端）。
     *
     * <p>导弹导引头每 tick 都要在 32 格内找诱饵；场上没有诱饵时那次
     * {@code getEntities} 是纯浪费。这里只记「最近一次可能还活着的诱饵」，
     * 窗口 = {@link #LIFE} + 20 tick 余量。按维度分桶，避免跨维度误判。
     */
    private static final Map<net.minecraft.resources.ResourceKey<Level>, Long> LAST_ACTIVE =
            new ConcurrentHashMap<>();

    public static void noteActive(Level level) {
        LAST_ACTIVE.put(level.dimension(), level.getGameTime());
    }

    /** 该维度最近是否有诱饵可能还活着（0 成本早退判据）。 */
    public static boolean mayExist(Level level, long now) {
        Long last = LAST_ACTIVE.get(level.dimension());
        return last != null && now - last <= LIFE + 20L;
    }

    public FlareDecoyEntity(EntityType<? extends FlareDecoyEntity> type, Level level) {
        super(type, level);
        // 光晕/烟团在实体框之外，必须关闭视锥剔除，否则贴边时会整团消失
        this.noCulling = true;
    }

    public FlareDecoyEntity(Level level) {
        this(IcbmRegistry.FLARE, level);
    }

    /**
     * 发射（对齐主包 {@code launchFrom} / SW {@code decoyShoot}）：
     * {@code 速度 = 载具速度 × 0.75 + (抛向 + 三角散布) × speed}。
     */
    public void launchFrom(Entity vehicle, Vec3 dir, double speed, double inaccuracy) {
        this.launchFrom(vehicle.getDeltaMovement(), dir, speed, inaccuracy);
    }

    /**
     * 同上，但载体速度由调用方显式给出。
     *
     * <p>航空器的速度保存在实体自己的 {@code velocity} 字段里（有人驾驶时服务端不做
     * {@code move()}，{@code getDeltaMovement()} 可能停在上一 tick 的旧值），
     * 因此不能一律读 deltaMovement，否则高速投放的诱饵会「原地掉下去」。
     */
    public void launchFrom(Vec3 carrierVelocity, Vec3 dir, double speed, double inaccuracy) {
        Vec3 shoot = dir.normalize().add(
                this.random.triangle(0.0D, 0.0172275D * inaccuracy),
                this.random.triangle(0.0D, 0.0172275D * inaccuracy),
                this.random.triangle(0.0D, 0.0172275D * inaccuracy));
        this.setDeltaMovement(carrierVelocity.scale(0.75D).add(shoot.scale(speed)));
        this.hasImpulse = true;
    }

    @Override
    public void tick() {
        super.tick();
        if (!this.level().isClientSide) {
            noteActive(this.level());
        }
        this.setDeltaMovement(this.getDeltaMovement().add(0.0D, -GRAVITY, 0.0D));
        this.move(MoverType.SELF, this.getDeltaMovement());

        if (this.tickCount > LIFE || this.isInWater() || this.onGround()) {
            this.discard();
        }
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

    /** 朝向与速度一致（无消费方，便于调试/旁观者读视线）。 */
    @Override
    public void lerpMotion(double x, double y, double z) {
        super.lerpMotion(x, y, z);
        double h = Math.sqrt(x * x + z * z);
        this.setYRot((float) (Mth.atan2(x, z) * (180.0D / Math.PI)));
        this.setXRot((float) (Mth.atan2(y, h) * (180.0D / Math.PI)));
        this.yRotO = this.getYRot();
        this.xRotO = this.getXRot();
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;
    }
}
