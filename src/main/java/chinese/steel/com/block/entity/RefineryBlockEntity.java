package chinese.steel.com.block.entity;

import chinese.steel.com.registry.ModBlockEntities;
import chinese.steel.com.registry.ModItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 航空燃油提炼机：1 煤 + 1 岩浆桶 → 1 满罐航空燃油（200 tick）。
 *
 * <p>槽位：0 煤、1 岩浆桶、2 输出。岩浆桶整桶消耗（不返还空桶），
 * 换取「煤液化」的仪式感；输出槽只出不进，避免玩家把成品塞回去。
 */
public class RefineryBlockEntity extends BlockEntity implements Container, MachineData {

    public static final int MAX_PROGRESS = 200;
    public static final int STATUS_IDLE = 0;
    public static final int STATUS_RUNNING = 1;
    public static final int STATUS_NO_COAL = 2;
    public static final int STATUS_NO_LAVA = 3;
    public static final int STATUS_OUTPUT_FULL = 4;

    private final NonNullList<ItemStack> items = NonNullList.withSize(3, ItemStack.EMPTY);
    private final int[] clientData = new int[3];

    private int progress;
    private int status;

    public RefineryBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.REFINERY, pos, state);
    }

    public void serverTick() {
        if (this.level == null || this.level.isClientSide) {
            return;
        }
        int oldProgress = this.progress;
        int oldStatus = this.status;
        boolean canProcess = this.canProcess();
        if (canProcess) {
            this.status = STATUS_RUNNING;
            this.progress++;
            if (this.progress >= MAX_PROGRESS) {
                this.progress = 0;
                this.process();
            }
            if (this.level.getGameTime() % 10L == 0L) {
                this.effects();
            }
        } else {
            this.progress = 0;
            this.status = this.blockedStatus();
        }
        if (this.progress != oldProgress || this.status != oldStatus) {
            this.setChanged();
        }
    }

    private boolean canProcess() {
        return this.isCoal(this.items.get(0))
                && this.items.get(1).is(Items.LAVA_BUCKET)
                && this.items.get(2).isEmpty();
    }

    private int blockedStatus() {
        if (!this.isCoal(this.items.get(0))) {
            return STATUS_NO_COAL;
        }
        if (!this.items.get(1).is(Items.LAVA_BUCKET)) {
            return STATUS_NO_LAVA;
        }
        return STATUS_OUTPUT_FULL;
    }

    private boolean isCoal(ItemStack stack) {
        return stack.is(Items.COAL) || stack.is(Items.CHARCOAL);
    }

    private void process() {
        this.items.get(0).shrink(1);
        this.items.get(1).shrink(1);
        this.items.set(2, new ItemStack(ModItems.FUEL_CANISTER));
    }

    private void effects() {
        if (!(this.level instanceof ServerLevel server)) {
            return;
        }
        double x = this.worldPosition.getX() + 0.5D;
        double y = this.worldPosition.getY() + 1.05D;
        double z = this.worldPosition.getZ() + 0.5D;
        server.sendParticles(ParticleTypes.FLAME, x, y, z, 1, 0.1D, 0.02D, 0.1D, 0.0D);
        server.sendParticles(ParticleTypes.SMOKE, x, y + 0.2D, z, 2, 0.12D, 0.1D, 0.12D, 0.01D);
        if (this.level.getGameTime() % 40L == 0L) {
            server.playSound(null, this.worldPosition, SoundEvents.FURNACE_FIRE_CRACKLE,
                    SoundSource.BLOCKS, 0.5F, 0.9F);
        }
    }

    // ---------------------------------------------------------------- Container

    @Override
    public int getContainerSize() {
        return 3;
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
    public boolean canPlaceItem(int slot, ItemStack stack) {
        return switch (slot) {
            case 0 -> this.isCoal(stack);
            case 1 -> stack.is(Items.LAVA_BUCKET);
            default -> false;
        };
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
            case 0 -> this.progress;
            case 1 -> MAX_PROGRESS;
            case 2 -> this.status;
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

    // ---------------------------------------------------------------- save

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        ContainerHelper.saveAllItems(tag, this.items);
        tag.putInt("Progress", Mth.clamp(this.progress, 0, MAX_PROGRESS));
        tag.putInt("Status", this.status);
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        this.items.clear();
        ContainerHelper.loadAllItems(tag, this.items);
        this.progress = Mth.clamp(tag.getInt("Progress"), 0, MAX_PROGRESS);
        this.status = tag.getInt("Status");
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
