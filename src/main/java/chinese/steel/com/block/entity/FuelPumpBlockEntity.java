package chinese.steel.com.block.entity;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.api.FuelStorage;
import chinese.steel.com.api.StorageLookup;
import chinese.steel.com.block.MachineBlock;
import chinese.steel.com.block.ServicePipeBranch;
import chinese.steel.com.entity.AircraftService;
import chinese.steel.com.item.FuelCanisterItem;
import chinese.steel.com.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.List;

/**
 * 航空燃油泵：16 000 mB 缓冲 + 2 个物品槽 + 地面保障。
 *
 * <ul>
 *   <li>槽 0（输入）：满罐放进来自动回抽到泵；</li>
 *   <li>槽 1（输出）：空罐放进来自动加注；</li>
 *   <li>保障：6 格内最近的飞机会被管道对接，按 100 mB → 2 HP 修复并锁定驾驶；</li>
 *   <li>推送：每 20 tick 向比例更低的相邻 {@link FuelStorage} 送 200 mB。</li>
 * </ul>
 */
public class FuelPumpBlockEntity extends BlockEntity
        implements FuelStorage, Container, MachineData, ServiceMachine {

    public static final int CAPACITY = 16_000;
    public static final int CANISTER = 1_000;
    private static final int PUSH_PER_SECOND = 200;
    private static final int SERVICE_FUEL = 100;
    /** 每个服务周期向载具油箱输送的燃油（mB）：10 tick 一次 = 2 000 mB/s。 */
    private static final int SERVICE_TRANSFER = 1_000;
    private static final float SERVICE_REPAIR = 2.0F;

    private final NonNullList<ItemStack> items = NonNullList.withSize(2, ItemStack.EMPTY);
    private final int[] clientData = new int[9];
    /** 输送开关：默认关闭 —— 管道不播油流动画，也不做飞机保障。 */
    private boolean dispatch;

    private int fuel;
    private int workingTicks;
    private boolean clientWorking;
    private int targetId;
    private int targetHealth;
    private int targetMaxHealth;
    private int distanceTenths;
    private boolean locked;

    public FuelPumpBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.FUEL_PUMP, pos, state);
    }

    // ---------------------------------------------------------------- FuelStorage

    @Override
    public int getFuel() {
        return this.fuel;
    }

    @Override
    public int getCapacity() {
        return CAPACITY;
    }

    @Override
    public int insertFuel(int amount, boolean simulate) {
        int moved = Math.min(Math.max(amount, 0), CAPACITY - this.fuel);
        if (moved > 0 && !simulate) {
            this.fuel += moved;
            this.sync();
        }
        return moved;
    }

    @Override
    public int extractFuel(int amount, boolean simulate) {
        int moved = Math.min(Math.max(amount, 0), this.fuel);
        if (moved > 0 && !simulate) {
            this.fuel -= moved;
            this.sync();
        }
        return moved;
    }

    // ---------------------------------------------------------------- tick

    public void serverTick() {
        if (this.level == null || this.level.isClientSide) {
            return;
        }
        boolean wasWorking = this.workingTicks > 0;
        if (this.workingTicks > 0) {
            this.workingTicks--;
        }
        if (this.level.getGameTime() % 10L == 0L) {
            this.processSlots();
            this.serviceAircraft();
        }
        if (this.level.getGameTime() % 20L == 0L) {
            this.pushToNeighbours();
        }
        if (this.workingTicks > 0 && this.level.getGameTime() % 5L == 0L) {
            this.effects();
        }
        if (wasWorking && this.workingTicks == 0) {
            this.sync();
        }
    }

    private void processSlots() {
        ItemStack input = this.items.get(0);
        if (input.getItem() instanceof FuelCanisterItem) {
            int stored = FuelCanisterItem.getFuel(input);
            int space = CAPACITY - this.fuel;
            int moved = Math.min(Math.min(stored, space), CANISTER);
            if (moved > 0) {
                FuelCanisterItem.extract(input, moved);
                this.fuel += moved;
                this.workingTicks = 20;
                this.sync();
            }
        }
        ItemStack output = this.items.get(1);
        if (output.getItem() instanceof FuelCanisterItem) {
            int space = FuelCanisterItem.CAPACITY - FuelCanisterItem.getFuel(output);
            int moved = Math.min(Math.min(space, this.fuel), CANISTER);
            if (moved > 0) {
                FuelCanisterItem.insert(output, moved);
                this.fuel -= moved;
                this.workingTicks = 20;
                this.sync();
            }
        }
    }

    private void pushToNeighbours() {
        if (this.fuel <= 0) {
            return;
        }
        for (Direction direction : Direction.values()) {
            FuelStorage other = StorageLookup.fuel(this.level, this.worldPosition, direction);
            if (other == null || other == this) {
                continue;
            }
            if (other.fuelFraction() + 0.05F >= this.fuelFraction()) {
                continue;
            }
            int moved = other.insertFuel(Math.min(PUSH_PER_SECOND, this.fuel), true);
            if (moved > 0) {
                other.insertFuel(moved, false);
                this.fuel -= moved;
                this.workingTicks = 20;
                this.sync();
            }
        }
    }

    private void serviceAircraft() {
        // 输送开关关闭：清掉锁定目标、不消耗资源，管道那边也会因为 isFeeding() 为 false 而静止
        if (!this.dispatch) {
            this.clearTarget();
            return;
        }
        Entity target = this.findAircraft();
        if (target == null) {
            this.clearTarget();
            return;
        }
        AircraftService service = (AircraftService) target;
        // 1) 优先补油：让载具重新有动力是第一职责（不弹出驾驶员，可在座舱里看着加注）
        int fuelSpace = service.serviceMaxFuel() - service.serviceFuel();
        if (fuelSpace > 0) {
            int want = Math.min(fuelSpace, Math.min(this.fuel, SERVICE_TRANSFER));
            if (want > 0) {
                // ⚠️ 按目标**实际接收量**扣料，不按请求量：serviceRefuel 内部还会按
                // 真实油箱上限再 clamp 一次（serviceMaxFuel() 是接口口径，不保证等于
                // 每个机型的实际容量），用请求量扣会把差额白白烧掉。
                int moved = service.serviceRefuel(want);
                this.fuel -= moved;
                if (moved > 0) {
                    this.markServiced(target, service, false);
                    return;
                }
            }
            // 泵里没有油（或目标一滴都收不下），连维修也无从谈起
            this.clearTarget();
            return;
        }
        // 2) 油满后再维修
        if (service.serviceHealth() >= service.serviceMaxHealth() - 0.01F
                || this.fuel < SERVICE_FUEL) {
            this.clearTarget();
            return;
        }
        this.fuel -= SERVICE_FUEL;
        service.serviceRepair(SERVICE_REPAIR);
        this.markServiced(target, service, true);
    }

    /**
     * 记录本次服务的目标与状态（供 GUI / 管道渲染读取）。
     *
     * @param eject true = 维修时把驾驶员弹出；纯加油时不弹，避免坐在座舱里被踢下车
     */
    private void markServiced(Entity target, AircraftService service, boolean eject) {
        service.setServiceLock(40);
        if (eject && !target.getPassengers().isEmpty()) {
            target.ejectPassengers();
        }
        this.targetId = target.getId();
        this.targetHealth = Mth.ceil(service.serviceHealth());
        this.targetMaxHealth = Mth.ceil(service.serviceMaxHealth());
        this.distanceTenths = (int) Math.round(
                Math.sqrt(target.distanceToSqr(Vec3.atCenterOf(this.worldPosition))) * 10.0D);
        this.locked = true;
        this.workingTicks = 20;
        this.sync();
    }

    private Entity findAircraft() {
        if (this.level == null) {
            return null;
        }
        // 分支路由：接了管道就按「缺口大 → 距离近 → id 小」挑目标；
        // 没接管道 / 管道不通向飞机时返回 null，继续走下面的直连逻辑（与原行为一致）。
        Entity routed = ServicePipeBranch.findServiced(this.level, this.worldPosition,
                ServicePipeBranch.ServiceKind.FUEL);
        if (routed != null) {
            return routed;
        }
        List<Entity> list = this.level.getEntitiesOfClass(
                Entity.class,
                new AABB(this.worldPosition).inflate(6.0D),
                e -> e.isAlive() && e instanceof AircraftService service
                        && (service.serviceHealth() < service.serviceMaxHealth() - 0.01F
                        || service.serviceFuel() < service.serviceMaxFuel()));
        return list.stream()
                .min(Comparator.comparingDouble(
                        e -> e.distanceToSqr(Vec3.atCenterOf(this.worldPosition))))
                .orElse(null);
    }

    @Override
    public boolean dispatchEnabled() {
        return this.dispatch;
    }

    @Override
    public void toggleDispatch() {
        this.dispatch = !this.dispatch;
        if (!this.dispatch) {
            this.clearTarget();
        }
        this.setChanged();
        this.sync();
    }

    @Override
    public boolean isFeeding() {
        return this.dispatch && this.targetId != 0;
    }

    private void clearTarget() {
        if (this.targetId == 0 && !this.locked) {
            return;
        }
        this.targetId = 0;
        this.targetHealth = 0;
        this.targetMaxHealth = 0;
        this.distanceTenths = 0;
        this.locked = false;
        if (this.workingTicks > 0) {
            this.workingTicks = 0;
        }
        this.sync();
    }

    private void effects() {
        if (!(this.level instanceof ServerLevel server)) {
            return;
        }
        server.sendParticles(ParticleTypes.SMOKE,
                this.worldPosition.getX() + 0.5D, this.worldPosition.getY() + 1.05D,
                this.worldPosition.getZ() + 0.5D, 2, 0.12D, 0.08D, 0.12D, 0.01D);
        if (this.level.getGameTime() % 20L == 0L) {
            server.playSound(null, this.worldPosition, SoundEvents.FURNACE_FIRE_CRACKLE,
                    SoundSource.BLOCKS, 0.45F, 1.0F);
        }
    }

    // ---------------------------------------------------------------- Container

    @Override
    public int getContainerSize() {
        return this.items.size();
    }

    @Override
    public boolean isEmpty() {
        return this.items.stream().allMatch(ItemStack::isEmpty);
    }

    @Override
    public ItemStack getItem(int slot) {
        return this.items.get(slot);
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        ItemStack stack = ContainerHelper.removeItem(this.items, slot, amount);
        if (!stack.isEmpty()) {
            this.setChanged();
        }
        return stack;
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        return ContainerHelper.takeItem(this.items, slot);
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        this.items.set(slot, stack);
        this.setChanged();
    }

    @Override
    public boolean stillValid(Player player) {
        return Container.stillValidBlockEntity(this, player);
    }

    @Override
    public void clearContent() {
        this.items.clear();
        this.setChanged();
    }

    // ---------------------------------------------------------------- data

    @Override
    public int data(int index) {
        if (this.level != null && this.level.isClientSide) {
            return this.clientData[index];
        }
        return switch (index) {
            case 0 -> this.fuel;
            case 1 -> CAPACITY;
            case 2 -> this.targetId + 1;
            case 3 -> this.targetHealth;
            case 4 -> this.targetMaxHealth;
            case 5 -> this.locked ? 1 : 0;
            case 6 -> this.distanceTenths;
            case 7 -> this.workingTicks > 0 ? 1 : 0;
            case 8 -> this.dispatch ? 1 : 0;
            default -> 0;
        };
    }

    @Override
    public void setClientData(int index, int value) {
        if (index >= 0 && index < this.clientData.length) {
            this.clientData[index] = value;
        }
    }

    @Override
    public int dataCount() {
        return this.clientData.length;
    }

    // ---------------------------------------------------------------- ServiceMachine

    @Override
    public boolean isClientWorking() {
        return this.level != null && this.level.isClientSide
                ? this.clientWorking : this.workingTicks > 0;
    }

    @Override
    public int clientTargetId() {
        return this.targetId;
    }

    @Override
    public ResourceLocation pipeTexture() {
        return IcbmMod.id("textures/block/pipe.png");
    }

    @Override
    public ResourceLocation rotorTexture() {
        return IcbmMod.id("textures/block/fuel_pump_side.png");
    }

    // ---------------------------------------------------------------- interaction

    public InteractionResult interact(Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);

        if (stack.getItem() instanceof FuelCanisterItem) {
            if (player.isShiftKeyDown()) {
                int available = FuelCanisterItem.getFuel(stack);
                if (available <= 0) {
                    this.message(player, "aviation_fuel_pump.canister_empty");
                    return InteractionResult.CONSUME;
                }
                int moved = this.insertFuel(Math.min(available, CANISTER), false);
                FuelCanisterItem.extract(stack, moved);
                if (moved > 0) {
                    this.play(SoundEvents.BUCKET_EMPTY, 0.8F, 0.9F);
                    this.message(player, "aviation_fuel_pump.drained", moved);
                } else {
                    this.message(player, "aviation_fuel_pump.no_space");
                }
            } else {
                int space = FuelCanisterItem.CAPACITY - FuelCanisterItem.getFuel(stack);
                if (space <= 0) {
                    this.message(player, "aviation_fuel_pump.canister_full");
                    return InteractionResult.CONSUME;
                }
                int moved = this.extractFuel(Math.min(space, CANISTER), false);
                FuelCanisterItem.insert(stack, moved);
                if (moved > 0) {
                    this.play(SoundEvents.BUCKET_FILL, 0.8F, 1.1F);
                    this.message(player, "aviation_fuel_pump.filled", moved);
                } else {
                    this.message(player, "aviation_fuel_pump.empty");
                }
            }
            return InteractionResult.CONSUME;
        }

        if (stack.is(Items.BLAZE_POWDER)) {
            this.feed(player, stack, 1_000);
            return InteractionResult.CONSUME;
        }
        if (stack.is(Items.COAL) || stack.is(Items.CHARCOAL)) {
            this.feed(player, stack, 200);
            return InteractionResult.CONSUME;
        }
        return InteractionResult.PASS;
    }

    private void feed(Player player, ItemStack stack, int amount) {
        if (this.insertFuel(amount, true) < amount) {
            this.message(player, "aviation_fuel_pump.no_space");
            return;
        }
        this.insertFuel(amount, false);
        if (!player.getAbilities().instabuild) {
            stack.shrink(1);
        }
        this.workingTicks = 20;
        this.play(SoundEvents.FIRECHARGE_USE, 0.6F, 0.8F);
        this.message(player, "aviation_fuel_pump.feed", amount);
    }

    private void message(Player player, String key, Object... args) {
        player.displayClientMessage(Component.translatable(
                "block.chinas-heavy-duty-steel-vehicles." + key, args), true);
    }

    private void play(net.minecraft.sounds.SoundEvent event, float volume, float pitch) {
        if (this.level != null) {
            this.level.playSound(null, this.worldPosition, event, SoundSource.BLOCKS, volume, pitch);
        }
    }

    private void sync() {
        this.setChanged();
        if (this.level == null || this.level.isClientSide) {
            return;
        }
        BlockState state = this.getBlockState();
        int level = MachineBlock.levelFor(this.fuel, CAPACITY);
        if (state.getValue(MachineBlock.LEVEL) != level) {
            this.level.setBlock(this.worldPosition, state.setValue(MachineBlock.LEVEL, level),
                    Block.UPDATE_CLIENTS);
        }
        this.level.sendBlockUpdated(this.worldPosition, this.getBlockState(), this.getBlockState(),
                Block.UPDATE_CLIENTS);
        this.level.updateNeighbourForOutputSignal(this.worldPosition, this.getBlockState().getBlock());
    }

    // ---------------------------------------------------------------- save / sync

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        tag.putInt("Fuel", Mth.clamp(this.fuel, 0, CAPACITY));
        ContainerHelper.saveAllItems(tag, this.items);
        tag.putInt("TargetId", this.targetId);
        tag.putInt("TargetHealth", this.targetHealth);
        tag.putInt("TargetMaxHealth", this.targetMaxHealth);
        tag.putInt("DistanceTenths", this.distanceTenths);
        tag.putBoolean("Locked", this.locked);
        tag.putBoolean("Working", this.workingTicks > 0);
        tag.putBoolean("Dispatch", this.dispatch);
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        this.fuel = Mth.clamp(tag.getInt("Fuel"), 0, CAPACITY);
        this.items.clear();
        ContainerHelper.loadAllItems(tag, this.items);
        this.targetId = tag.getInt("TargetId");
        this.targetHealth = tag.getInt("TargetHealth");
        this.targetMaxHealth = tag.getInt("TargetMaxHealth");
        this.distanceTenths = tag.getInt("DistanceTenths");
        this.locked = tag.getBoolean("Locked");
        this.clientWorking = tag.getBoolean("Working");
        this.dispatch = tag.getBoolean("Dispatch");
    }

    @Override
    public CompoundTag getUpdateTag() {
        return this.saveWithoutMetadata();
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
