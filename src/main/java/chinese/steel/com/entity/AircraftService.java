package chinese.steel.com.entity;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * 地面保障接口：燃油泵 / 供电方块通过它对接任意机型。
 *
 * <p>为什么不用 {@code AbstractAircraftEntity}：J-20 与 F-14 直接继承 {@code Entity}，
 * 只有 AH-64 / B-2 走飞机基类；用接口才能让四种机型共用管道与驾驶锁定。
 *
 * <p>自 2026-11-21 起接口同时覆盖<b>燃油/电力储量</b>：TEL 发射车也实现本接口，
 * 因此地面保障方块可以用同一套「找目标 → 加注/充电 → 维修」逻辑服务所有载具。
 */
public interface AircraftService extends PoweredVehicle {

    float serviceHealth();

    float serviceMaxHealth();

    void serviceRepair(float amount);

    void setServiceLock(int ticks);

    boolean isServiceLocked();

    /** 机身连接口（世界坐标），管道末端对接这里。 */
    Vec3 servicePort();

    /**
     * 机身半径（格）：{@link #servicePort()} 沿水平方向再推出这么远才落到蒙皮表面。
     *
     * <p>默认 0.95 是战斗机机身半宽。地面载具必须覆盖 —— M1A2 车体半宽 1.87，
     * 用 0.95 会让接管/软管末端插进装甲里近一格。
     */
    default double serviceHullRadius() {
        return 0.95D;
    }

    // ---------------------------------------------------------------- 燃油 / 电力

    /*
     * 默认实现直接把 this 当作 Entity 读取 VehicleResources 的同步字段。
     * 本接口的所有实现方都是 Entity 子类（四型飞机 + TEL），所以转换是安全的。
     */

    default int serviceFuel() {
        return VehicleResources.fuel((Entity) this);
    }

    default int serviceMaxFuel() {
        return this.fuelCapacity();
    }

    default int serviceRefuel(int amount) {
        return VehicleResources.addFuel((Entity) this, amount, false);
    }

    default int serviceEnergy() {
        return VehicleResources.energy((Entity) this);
    }

    default int serviceMaxEnergy() {
        return this.energyCapacity();
    }

    default int serviceRecharge(int amount) {
        return VehicleResources.addEnergy((Entity) this, amount, false);
    }
}
