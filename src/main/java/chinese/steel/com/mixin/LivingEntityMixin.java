package chinese.steel.com.mixin;

import chinese.steel.com.entity.ParachuteEntity;
import chinese.steel.com.entity.flight.AircraftDismount;
import chinese.steel.com.entity.flight.NoClimbAccess;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * <b>离机后的短暂禁攀爬</b>。
 *
 * <p>飞机高速离机时，乘客可能恰好落在梯子/藤蔓上；原版
 * {@code LivingEntity.travel()} 会立刻进入攀爬分支，把「被抛出」的轨迹粘成
 * 垂直爬行。{@code AircraftDismount} 会通过 {@link AircraftDismount#markNoClimb}
 * 打上 20 tick 的禁攀爬窗口，这里在判定入口直接返回 false，
 * 让速度继承/重力先把人抛出，窗口结束后自动恢复。
 */
@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin implements NoClimbAccess {

    /**
     * 离机禁攀爬计时（tick）。
     *
     * <p>逐实例字段，主线程独占（实体 tick / 碰撞判定同线程），不需要任何同步。
     * 旧实现是 {@code synchronizedMap(WeakHashMap)}，每只生物每 tick 都要加锁查表。
     */
    @Unique
    private int icbm$noClimbTicks;

    @Override
    public int icbm$noClimbTicks() {
        return this.icbm$noClimbTicks;
    }

    @Override
    public void icbm$setNoClimbTicks(int ticks) {
        this.icbm$noClimbTicks = ticks;
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void icbm$tickDismountNoClimb(CallbackInfo ci) {
        AircraftDismount.tickNoClimb((LivingEntity) (Object) this);
    }

    /**
     * <b>伞降限速（双端各算一份）</b>：见 {@link ParachuteEntity#applyDescent}。
     *
     * <p>放在 {@code travel} 的 HEAD 而不是玩家 tick 的尾巴：必须在重力/位移
     * 积分之前把速度压到伞降区间，否则每 tick 仍会以未限速的速度先下落一段，
     * 实际下降速度会明显快于设定值。
     */
    @Inject(method = "travel", at = @At("HEAD"))
    private void icbm$parachuteDescent(Vec3 travelVector, CallbackInfo ci) {
        ParachuteEntity.applyDescent((LivingEntity) (Object) this);
    }

    @Inject(method = "onClimbable", at = @At("HEAD"), cancellable = true)
    private void icbm$blockClimbAfterDismount(CallbackInfoReturnable<Boolean> cir) {
        if (AircraftDismount.isNoClimb((LivingEntity) (Object) this)) {
            cir.setReturnValue(false);
        }
    }
}
