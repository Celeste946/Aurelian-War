package chinese.steel.com.entity;

import chinese.steel.com.registry.IcbmRegistry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * 助推器残骸：分离后自由落体、翻滚，5 秒后消失（纯表现，不造成伤害）。
 *
 * <p>独立实体而不是「导弹的一个渲染阶段」，原因：导弹本体分离后还要继续飞几千格，
 * 残骸必须原地掉落；两者的生命周期完全解耦。
 */
public class IcbmBoosterEntity extends Entity {

    private int life;

    public IcbmBoosterEntity(EntityType<? extends IcbmBoosterEntity> type, Level level) {
        super(type, level);
        this.noCulling = true;
    }

    public IcbmBoosterEntity(Level level) {
        this(IcbmRegistry.BOOSTER, level);
    }

    public IcbmBoosterEntity(Level level, Vec3 pos, Vec3 velocity, float yaw, float pitch) {
        this(level);
        this.setPos(pos.x, pos.y, pos.z);
        this.setDeltaMovement(velocity);
        this.setYRot(yaw);
        this.setXRot(pitch);
        this.yRotO = yaw;
        this.xRotO = pitch;
    }

    @Override
    public void tick() {
        super.tick();
        this.life++;
        if (this.level().isClientSide) {
            return;
        }
        if (this.life > 100) {
            this.discard();
            return;
        }
        Vec3 d = this.getDeltaMovement();
        d = d.add(0.0D, -0.055D, 0.0D).scale(0.985D);
        this.setDeltaMovement(d);
        this.move(MoverType.SELF, d);
        if (this.onGround()) {
            this.setDeltaMovement(d.x * 0.55D, 0.0D, d.z * 0.55D);
        }
        // 翻滚：三轴缓慢旋转，落地后逐渐停住
        this.setYRot(this.getYRot() + 2.4F);
        this.setXRot(this.getXRot() + 1.1F);
    }

    public int life() {
        return this.life;
    }

    @Override
    protected void defineSynchedData() {
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        this.life = tag.getInt("Life");
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        tag.putInt("Life", this.life);
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean isPushable() {
        return false;
    }
}
