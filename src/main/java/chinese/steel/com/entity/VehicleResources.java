package chinese.steel.com.entity;

import chinese.steel.com.item.FuelCanisterItem;
import chinese.steel.com.item.PowerCellItem;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * <b>载具燃油 / 电力储量</b>：同步字段 + 补给/消耗/存档的唯一入口。
 *
 * <h2>为什么是静态工具而不是实体字段组件</h2>
 * {@code Entity} 的构造函数会在子类字段初始化之前调用 {@code defineSynchedData()}，
 * 此时实例组件还不存在。把访问器与读写方法做成静态工具，
 * 各实体只要在 {@code defineSynchedData} 里调一次 {@link #define} 即可，
 * 不需要共享基类，也不会踩到 super 构造期的空指针。
 *
 * <h2>同步</h2>
 * 两个 INT 槽（mB / FE）走原版 DataTracker：服务端 {@code entityData.set} 后，
 * 追踪该实体的客户端每 tick 收到变化。HUD、断供判定、补给方块读的都是同一份值，
 * 不存在「界面有油、物理没油」的分叉。
 *
 * <h2>默认值</h2>
 * 新生成/旧存档读档时默认<b>满油满电</b>，避免升级旧世界后所有载具直接趴窝。
 */
public final class VehicleResources {

    /*
     * 不再在工具类里定义共享访问器：1.20.1 的访问器 id 按实体类递增，
     * 跨类共用会在 define 时撞 id。访问器由各实体类自己声明，经
     * PoweredVehicle#fuelData / #energyData 取用。
     */

    /** 在实体的 {@code defineSynchedData} 中注册两个储量槽（初始满值）。 */
    public static void define(SynchedEntityData data, PoweredVehicle vehicle) {
        data.define(vehicle.fuelData(), Math.max(0, vehicle.fuelCapacity()));
        data.define(vehicle.energyData(), Math.max(0, vehicle.energyCapacity()));
    }

    // ---------------------------------------------------------------- 读取

    public static int fuel(Entity entity) {
        return entity instanceof PoweredVehicle vehicle
                ? entity.getEntityData().get(vehicle.fuelData()) : 0;
    }

    public static int energy(Entity entity) {
        return entity instanceof PoweredVehicle vehicle
                ? entity.getEntityData().get(vehicle.energyData()) : 0;
    }

    public static int fuelCapacity(Entity entity) {
        return entity instanceof PoweredVehicle vehicle ? vehicle.fuelCapacity() : 0;
    }

    public static int energyCapacity(Entity entity) {
        return entity instanceof PoweredVehicle vehicle ? vehicle.energyCapacity() : 0;
    }

    public static float fuelFraction(Entity entity) {
        int cap = fuelCapacity(entity);
        return cap <= 0 ? 0.0F : Mth.clamp(fuel(entity) / (float) cap, 0.0F, 1.0F);
    }

    public static float energyFraction(Entity entity) {
        int cap = energyCapacity(entity);
        return cap <= 0 ? 0.0F : Mth.clamp(energy(entity) / (float) cap, 0.0F, 1.0F);
    }

    public static boolean hasFuel(Entity entity) {
        return fuel(entity) > 0;
    }

    public static boolean hasEnergy(Entity entity) {
        return energy(entity) > 0;
    }

    // ---------------------------------------------------------------- 写入

    public static int addFuel(Entity entity, int amount, boolean simulate) {
        int moved = Math.min(Math.max(amount, 0), Math.max(0, fuelCapacity(entity) - fuel(entity)));
        if (moved > 0 && !simulate) {
            entity.getEntityData().set(((PoweredVehicle) entity).fuelData(), fuel(entity) + moved);
        }
        return moved;
    }

    public static int addEnergy(Entity entity, int amount, boolean simulate) {
        int moved = Math.min(Math.max(amount, 0), Math.max(0, energyCapacity(entity) - energy(entity)));
        if (moved > 0 && !simulate) {
            entity.getEntityData().set(((PoweredVehicle) entity).energyData(), energy(entity) + moved);
        }
        return moved;
    }

    public static int consumeFuel(Entity entity, int amount) {
        int moved = Math.min(Math.max(amount, 0), fuel(entity));
        if (moved > 0) {
            entity.getEntityData().set(((PoweredVehicle) entity).fuelData(), fuel(entity) - moved);
        }
        return moved;
    }

    public static int consumeEnergy(Entity entity, int amount) {
        int moved = Math.min(Math.max(amount, 0), energy(entity));
        if (moved > 0) {
            entity.getEntityData().set(((PoweredVehicle) entity).energyData(), energy(entity) - moved);
        }
        return moved;
    }

    /** 每秒结算一次的资源消耗（服务端在 {@code gameTime % 20 == 0} 调用）。 */
    public static void burn(Entity entity, int fuelPerSecond, int energyPerSecond) {
        if (fuelPerSecond > 0) {
            consumeFuel(entity, fuelPerSecond);
        }
        if (energyPerSecond > 0) {
            consumeEnergy(entity, energyPerSecond);
        }
    }

    // ---------------------------------------------------------------- 存档

    public static void save(Entity entity, CompoundTag tag) {
        tag.putInt("Fuel", fuel(entity));
        tag.putInt("Energy", energy(entity));
    }

    public static void load(Entity entity, CompoundTag tag) {
        int fuel = tag.contains("Fuel") ? tag.getInt("Fuel") : fuelCapacity(entity);
        int energy = tag.contains("Energy") ? tag.getInt("Energy") : energyCapacity(entity);
        entity.getEntityData().set(((PoweredVehicle) entity).fuelData(),
                Mth.clamp(fuel, 0, Math.max(0, fuelCapacity(entity))));
        entity.getEntityData().set(((PoweredVehicle) entity).energyData(),
                Mth.clamp(energy, 0, Math.max(0, energyCapacity(entity))));
    }

    // ---------------------------------------------------------------- 手持补给

    /**
     * 手持航空燃油罐 / 储能电池右键载具：把物品里的油/电直接灌进载具。
     *
     * @return 手持物是否属于可加注物品（返回 true 时调用方应吞掉这次右键，
     *         避免同一次右键又触发上机/打开弹药舱）
     */
    public static boolean tryHandRefuel(Entity vehicle, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        boolean fuelItem = stack.getItem() instanceof FuelCanisterItem;
        boolean energyItem = stack.getItem() instanceof PowerCellItem;
        if (!fuelItem && !energyItem) {
            return false;
        }
        if (vehicle.level().isClientSide) {
            return true;
        }
        if (fuelItem) {
            int capacity = fuelCapacity(vehicle);
            int space = Math.max(0, capacity - fuel(vehicle));
            int stored = FuelCanisterItem.getFuel(stack);
            if (space <= 0) {
                player.displayClientMessage(Component.translatable(
                        "message.chinas-heavy-duty-steel-vehicles.fuel_full"), true);
                return true;
            }
            int moved = Math.min(space, stored);
            if (moved > 0) {
                FuelCanisterItem.extract(stack, moved);
                addFuel(vehicle, moved, false);
                vehicle.level().playSound(null, vehicle.getX(), vehicle.getY(), vehicle.getZ(),
                        SoundEvents.BUCKET_EMPTY, SoundSource.NEUTRAL, 0.8F, 1.15F);
                player.displayClientMessage(Component.translatable(
                        "message.chinas-heavy-duty-steel-vehicles.fuel_added",
                        moved, fuel(vehicle), capacity), true);
            }
            return true;
        }
        int capacity = energyCapacity(vehicle);
        int space = Math.max(0, capacity - energy(vehicle));
        int stored = PowerCellItem.getEnergy(stack);
        if (space <= 0) {
            player.displayClientMessage(Component.translatable(
                    "message.chinas-heavy-duty-steel-vehicles.energy_full"), true);
            return true;
        }
        int moved = Math.min(space, stored);
        if (moved > 0) {
            PowerCellItem.extract(stack, moved);
            addEnergy(vehicle, moved, false);
            vehicle.level().playSound(null, vehicle.getX(), vehicle.getY(), vehicle.getZ(),
                    SoundEvents.BEACON_POWER_SELECT, SoundSource.NEUTRAL, 0.7F, 1.4F);
            player.displayClientMessage(Component.translatable(
                    "message.chinas-heavy-duty-steel-vehicles.energy_added",
                    moved, energy(vehicle), capacity), true);
        }
        return true;
    }

    private VehicleResources() {
    }
}
