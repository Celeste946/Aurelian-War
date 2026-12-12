package chinese.steel.com.entity;

import net.minecraft.network.syncher.EntityDataAccessor;

/**
 * <b>有燃油/电力储量的载具</b>：AH-64 / B-2 / J-20 / F-14 / TEL 共用。
 *
 * <p>同步槽必须由<b>每个实体类自己</b>用 {@code SynchedEntityData.defineId(自己的类, ...)}
 * 分配：1.20.1 的访问器 id 是按实体类递增的，跨类共用同一个访问器会在
 * {@code EntityDataAccessor} 注册时撞 id（"Duplicate id value"）。
 * 因此本接口交出两个访问器，具体储量读写统一走 {@link VehicleResources}。
 */
public interface PoweredVehicle {

    /** 燃油同步槽（mB）。 */
    EntityDataAccessor<Integer> fuelData();

    /** 电力同步槽（FE）。 */
    EntityDataAccessor<Integer> energyData();

    /** 燃油容量（mB）。 */
    int fuelCapacity();

    /** 电力容量（FE）。 */
    int energyCapacity();
}
