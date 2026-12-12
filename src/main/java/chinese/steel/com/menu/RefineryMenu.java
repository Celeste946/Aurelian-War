package chinese.steel.com.menu;

import chinese.steel.com.block.entity.RefineryBlockEntity;
import chinese.steel.com.registry.ModMenus;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerFactory;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

/**
 * 提炼机界面（熔炉版式）：槽 0 煤、槽 1 岩浆桶、槽 2 输出。
 * 数据槽：0 进度、1 总时长、2 状态码。
 */
public class RefineryMenu extends AbstractContainerMenu {

    private static final int MACHINE_SLOTS = 3;
    private static final int PLAYER_START = MACHINE_SLOTS;
    private static final int PLAYER_END = MACHINE_SLOTS + 36;

    private final @Nullable BlockEntity blockEntity;
    private final ContainerData data;

    public RefineryMenu(int syncId, Inventory inventory, FriendlyByteBuf buf) {
        this(syncId, inventory, resolve(inventory, buf.readBlockPos()));
    }

    public RefineryMenu(int syncId, Inventory inventory, @Nullable BlockEntity blockEntity) {
        super(ModMenus.REFINERY, syncId);
        this.blockEntity = blockEntity;
        Container container = blockEntity instanceof Container c ? c : new SimpleContainer(MACHINE_SLOTS);
        RefineryBlockEntity refinery = blockEntity instanceof RefineryBlockEntity r ? r : null;
        this.data = refinery == null ? new SimpleContainerData(3) : new ContainerData() {
            @Override
            public int get(int index) {
                return refinery.data(index);
            }

            @Override
            public void set(int index, int value) {
                refinery.setClientData(index, value);
            }

            @Override
            public int getCount() {
                return refinery.dataCount();
            }
        };

        this.addSlot(new Slot(container, 0, 56, 17) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return stack.is(Items.COAL) || stack.is(Items.CHARCOAL);
            }
        });
        this.addSlot(new Slot(container, 1, 56, 53) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return stack.is(Items.LAVA_BUCKET);
            }
        });
        this.addSlot(new Slot(container, 2, 116, 35) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return false;
            }
        });

        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new Slot(inventory, col + row * 9 + 9,
                        8 + col * 18, 84 + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) {
            this.addSlot(new Slot(inventory, col, 8 + col * 18, 142));
        }
        this.addDataSlots(this.data);
    }

    public int data(int index) {
        return this.data.get(index);
    }

    public @Nullable BlockEntity blockEntity() {
        return this.blockEntity;
    }

    @Override
    public boolean stillValid(Player player) {
        return this.blockEntity instanceof Container c && c.stillValid(player);
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        ItemStack result = ItemStack.EMPTY;
        Slot slot = this.slots.get(index);
        if (slot == null || !slot.hasItem()) {
            return result;
        }
        ItemStack stack = slot.getItem();
        result = stack.copy();
        if (index < MACHINE_SLOTS) {
            if (!this.moveItemStackTo(stack, PLAYER_START, PLAYER_END, true)) {
                return ItemStack.EMPTY;
            }
        } else {
            if (stack.is(Items.COAL) || stack.is(Items.CHARCOAL)) {
                if (!this.moveItemStackTo(stack, 0, 1, false)) {
                    return ItemStack.EMPTY;
                }
            } else if (stack.is(Items.LAVA_BUCKET)) {
                if (!this.moveItemStackTo(stack, 1, 2, false)) {
                    return ItemStack.EMPTY;
                }
            } else {
                return ItemStack.EMPTY;
            }
        }
        if (stack.isEmpty()) {
            slot.setByPlayer(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }
        return result;
    }

    @Nullable
    private static BlockEntity resolve(Inventory inventory, BlockPos pos) {
        return inventory.player.level().getBlockEntity(pos);
    }

    public static final class Provider implements ExtendedScreenHandlerFactory {

        private final BlockPos pos;

        public Provider(BlockPos pos) {
            this.pos = pos;
        }

        @Override
        public Component getDisplayName() {
            return Component.translatable(
                    "container.chinas-heavy-duty-steel-vehicles.refinery");
        }

        @Override
        public AbstractContainerMenu createMenu(int syncId, Inventory inventory, Player player) {
            return new RefineryMenu(syncId, inventory, player.level().getBlockEntity(this.pos));
        }

        @Override
        public void writeScreenOpeningData(ServerPlayer player, FriendlyByteBuf buf) {
            buf.writeBlockPos(this.pos);
        }
    }
}
