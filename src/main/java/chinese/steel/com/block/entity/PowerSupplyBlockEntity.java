package chinese.steel.com.block.entity;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.api.EnergyStorage;
import chinese.steel.com.api.StorageLookup;
import chinese.steel.com.block.MachineBlock;
import chinese.steel.com.block.ServicePipeBranch;
import chinese.steel.com.entity.AircraftService;
import chinese.steel.com.item.PowerCellItem;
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
import net.minecraft.sounds.SoundEvent;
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
 * 电力供应方块：100 000 FE + 2 个物品槽 + 地面保障。
 *
 * <p>保障逻辑与燃油泵同构：6 格内最近的飞机按 500 FE → 2 HP 修复，
 * 期间 {@code setServiceLock(40)} 锁定驾驶并弹出乘客。
 */
public class PowerSupplyBlockEntity extends BlockEntity
        implements EnergyStorage, Container, MachineData, ServiceMachine {

    public static final int CAPACITY = 100_000;
    public static final int CELL = 10_000;
    private static final int PUSH_PER_SECOND = 2_000;
    private static final int SERVICE_ENERGY = 500;
    /** 每个服务周期向载具电池输送的电量（FE）：10 tick 一次 = 10 000 FE/s。 */
    private static final int SERVICE_TRANSFER = 5_000;
    private static final float SERVICE_REPAIR = 2.0F;

    private final NonNullList<ItemStack> items = NonNullList.withSize(2, ItemStack.EMPTY);
    private final int[] clientData = new int[9];
    /** 输送开关：默认关闭 —— 管道不播油流动画，也不做飞机保障。 */
    private boolean dispatch;

    private int energy;
    private int workingTicks;
    private boolean clientWorking;
    private int targetId;
    private int targetHealth;
    private int targetMaxHealth;
    private int distanceTenths;
    private boolean locked;

    public PowerSupplyBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.POWER_SUPPLY, pos, state);
    }

    // ---------------------------------------------------------------- EnergyStorage

    @Override
    public int getEnergy() {
        return this.energy;
    }

    @Override
    public int getCapacity() {
        return CAPACITY;
    }

    @Override
    public int insertEnergy(int amount, boolean simulate) {
        int moved = Math.min(Math.max(amount, 0), CAPACITY - this.energy);
        if (moved > 0 && !simulate) {
            this.energy += moved;
            this.sync();
        }
        return moved;
    }

    @Override
    public int extractEnergy(int amount, boolean simulate) {
        int moved = Math.min(Math.max(amount, 0), this.energy);
        if (moved > 0 && !simulate) {
            this.energy -= moved;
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
        if (input.getItem() instanceof PowerCellItem) {
            int stored = PowerCellItem.getEnergy(input);
            int space = CAPACITY - this.energy;
            int moved = Math.min(Math.min(stored, space), CELL);
            if (moved > 0) {
                PowerCellItem.extract(input, moved);
                this.energy += moved;
                this.workingTicks = 20;
                this.sync();
            }
        }
        ItemStack output = this.items.get(1);
        if (output.getItem() instanceof PowerCellItem) {
            int space = PowerCellItem.CAPACITY - PowerCellItem.getEnergy(output);
            int moved = Math.min(Math.min(space, this.energy), CELL);
            if (moved > 0) {
                PowerCellItem.insert(output, moved);
                this.energy -= moved;
                this.workingTicks = 20;
                this.sync();
            }
        }
    }

    private void pushToNeighbours() {
        if (this.energy <= 0) {
            return;
        }
        for (Direction direction : Direction.values()) {
            EnergyStorage other = StorageLookup.energy(this.level, this.worldPosition, direction);
            if (other == null || other == this) {
                continue;
            }
            if (other.energyFraction() + 0.05F >= this.energyFraction()) {
                continue;
            }
            int moved = other.insertEnergy(Math.min(PUSH_PER_SECOND, this.energy), true);
            if (moved > 0) {
                other.insertEnergy(moved, false);
                this.energy -= moved;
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
        // 1) 优先充电：让载具重新有电是第一职责（充电不弹出驾驶员）
        int space = service.serviceMaxEnergy() - service.serviceEnergy();
        if (space > 0) {
            int want = Math.min(space, Math.min(this.energy, SERVICE_TRANSFER));
            if (want > 0) {
                // ⚠️ 按目标**实际接收量**扣料：serviceRecharge 内部会按真实电池上限
                // 再 clamp 一次，用请求量扣会把差额白白烧掉。
                int moved = service.serviceRecharge(want);
                this.energy -= moved;
                if (moved > 0) {
                    this.markServiced(target, service, false);
                    return;
                }
            }
            this.clearTarget();
            return;
        }
        // 2) 电满后再维修
        if (service.serviceHealth() >= service.serviceMaxHealth() - 0.01F
                || this.energy < SERVICE_ENERGY) {
            this.clearTarget();
            return;
        }
        this.energy -= SERVICE_ENERGY;
        service.serviceRepair(SERVICE_REPAIR);
        this.markServiced(target, service, true);
    }

    /**
     * 记录本次服务的目标与状态（供 GUI / 管道渲染读取）。
     *
     * @param eject true = 维修时把驾驶员弹出；纯充电时不弹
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
                ServicePipeBranch.ServiceKind.ENERGY);
        if (routed != null) {
            return routed;
        }
        List<Entity> list = this.level.getEntitiesOfClass(
                Entity.class,
                new AABB(this.worldPosition).inflate(6.0D),
                e -> e.isAlive() && e instanceof AircraftService service
                        && (service.serviceHealth() < service.serviceMaxHealth() - 0.01F
                        || service.serviceEnergy() < service.serviceMaxEnergy()));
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
        server.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                this.worldPosition.getX() + 0.5D, this.worldPosition.getY() + 1.1D,
                this.worldPosition.getZ() + 0.5D, 3, 0.18D, 0.1D, 0.18D, 0.02D);
        if (this.level.getGameTime() % 20L == 0L) {
            server.playSound(null, this.worldPosition, SoundEvents.RESPAWN_ANCHOR_CHARGE,
                    SoundSource.BLOCKS, 0.35F, 1.6F);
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
            case 0 -> this.energy;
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
        return IcbmMod.id("textures/block/power_supply_side.png");
    }

    // ---------------------------------------------------------------- interaction

    public InteractionResult interact(Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);

        if (stack.getItem() instanceof PowerCellItem) {
            if (player.isShiftKeyDown()) {
                int available = PowerCellItem.getEnergy(stack);
                if (available <= 0) {
                    this.message(player, "power_supply.cell_empty");
                    return InteractionResult.CONSUME;
                }
                int moved = this.insertEnergy(Math.min(available, CELL), false);
                PowerCellItem.extract(stack, moved);
                if (moved > 0) {
                    this.play(SoundEvents.RESPAWN_ANCHOR_DEPLETE.value(), 0.7F, 1.2F);
                    this.message(player, "power_supply.discharged", moved);
                } else {
                    this.message(player, "power_supply.full");
                }
            } else {
                int space = PowerCellItem.CAPACITY - PowerCellItem.getEnergy(stack);
                if (space <= 0) {
                    this.message(player, "power_supply.cell_full");
                    return InteractionResult.CONSUME;
                }
                int moved = this.extractEnergy(Math.min(space, CELL), false);
                PowerCellItem.insert(stack, moved);
                if (moved > 0) {
                    this.play(SoundEvents.RESPAWN_ANCHOR_CHARGE, 0.7F, 1.3F);
                    this.message(player, "power_supply.charged", moved);
                } else {
                    this.message(player, "power_supply.empty");
                }
            }
            return InteractionResult.CONSUME;
        }

        if (stack.is(Items.REDSTONE_BLOCK)) {
            this.feed(player, stack, 4_500);
            return InteractionResult.CONSUME;
        }
        if (stack.is(Items.REDSTONE)) {
            this.feed(player, stack, 500);
            return InteractionResult.CONSUME;
        }
        return InteractionResult.PASS;
    }

    private void feed(Player player, ItemStack stack, int amount) {
        if (this.insertEnergy(amount, true) < amount) {
            this.message(player, "power_supply.full");
            return;
        }
        this.insertEnergy(amount, false);
        if (!player.getAbilities().instabuild) {
            stack.shrink(1);
        }
        this.workingTicks = 20;
        this.play(SoundEvents.RESPAWN_ANCHOR_CHARGE, 0.5F, 1.6F);
        this.message(player, "power_supply.feed", amount);
    }

    private void message(Player player, String key, Object... args) {
        player.displayClientMessage(Component.translatable(
                "block.chinas-heavy-duty-steel-vehicles." + key, args), true);
    }

    private void play(SoundEvent event, float volume, float pitch) {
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
        int level = MachineBlock.levelFor(this.energy, CAPACITY);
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
        tag.putInt("Energy", Mth.clamp(this.energy, 0, CAPACITY));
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
        this.energy = Mth.clamp(tag.getInt("Energy"), 0, CAPACITY);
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
