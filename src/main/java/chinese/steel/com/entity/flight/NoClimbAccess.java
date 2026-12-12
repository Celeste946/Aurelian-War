package chinese.steel.com.entity.flight;

/**
 * {@code LivingEntityMixin} 暴露的「离机禁攀爬」计时字段。
 *
 * <p>旧实现用 {@code Collections.synchronizedMap(new WeakHashMap<>())}，每个
 * {@code LivingEntity} 每次 tick 都要加锁查一次；500 只怪就是每 tick 500 次
 * 监视器进出。改成 mixin 的 {@code @Unique int} 字段后成本归零，且不需要
 * 额外的清理（实体被回收时字段随对象一起消失）。
 *
 * <p>只有本模组的 mixin 会实现这个接口；读方必须用 {@code instanceof} 兜底，
 * 避免在非 LivingEntity 上误用。
 */
public interface NoClimbAccess {

    /** 剩余禁攀爬 tick（0 = 不禁）。 */
    int icbm$noClimbTicks();

    void icbm$setNoClimbTicks(int ticks);
}
