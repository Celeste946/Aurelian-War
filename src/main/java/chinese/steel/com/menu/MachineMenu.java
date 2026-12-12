package chinese.steel.com.menu;

import chinese.steel.com.block.entity.FuelPumpBlockEntity;
import chinese.steel.com.block.entity.MachineData;
import chinese.steel.com.block.entity.PowerSupplyBlockEntity;
import chinese.steel.com.item.FuelCanisterItem;
import chinese.steel.com.item.PowerCellItem;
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
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

/**
 * 燃油泵 / 供电方块共用的补给界面（熔炉版式）。
 *
 * <p>槽 0 输入（罐/电池放进来自动回抽）、槽 1 输出（空罐/空电池放进来自动加注/充电）。
 * 数据槽：0 储量、1 容量、2 目标飞机 id+1、3 目标血量、4 目标上限、5 锁定、
 * 6 距离×10、7 运行中。
 */
public class MachineMenu extends AbstractContainerMenu {

    /** GUI 里「输送」开关的按钮 id。 */
    public static final int BUTTON_DISPATCH = 0;

    private static final int MACHINE_SLOTS = 2;
    private static final int PLAYER_START = MACHINE_SLOTS;
    private static final int PLAYER_END = MACHINE_SLOTS + 36;

    private final @Nullable BlockEntity blockEntity;
    private final boolean fuel;
    private final ContainerData data;

    /** 客户端入口：从开屏数据里取方块坐标。 */
    public MachineMenu(int syncId, Inventory inventory, FriendlyByteBuf buf) {
        this(syncId, inventory, resolve(inventory, buf.readBlockPos()));
    }

    public MachineMenu(int syncId, Inventory inventory, @Nullable BlockEntity blockEntity) {
        super(ModMenus.MACHINE, syncId);
        this.blockEntity = blockEntity;
        this.fuel = blockEntity instanceof FuelPumpBlockEntity;
        Container container = blockEntity instanceof Container c ? c : new SimpleContainer(MACHINE_SLOTS);
        MachineData machine = blockEntity instanceof MachineData m ? m : null;
        this.data = machine == null ? new SimpleContainerData(9) : new ContainerData() {
            @Override
            public int get(int index) {
                return machine.data(index);
            }

            @Override
            public void set(int index, int value) {
                machine.setClientData(index, value);
            }

            @Override
            public int getCount() {
                return machine.dataCount();
            }
        };

        this.addSlot(new Slot(container, 0, 56, 17) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return food() ? stack.getItem() instanceof FuelCanisterItem
                        : stack.getItem() instanceof PowerCellItem;
            }

            private boolean food() {
                return MachineMenu.this.fuel;
            }
        });
        this.addSlot(new Slot(container, 1, 116, 35) {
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

    public boolean fuel() {
        return this.fuel;
    }

    public int data(int index) {
        return this.data.get(index);
    }

    public @Nullable BlockEntity blockEntity() {
        return this.blockEntity;
    }

    /**
     * GUI 按钮回调（走原版的 {@code handleInventoryButtonClick} → {@code ServerboundContainerButtonClickPacket}，
     * 不需要自建网络包）。目前只有「输送」开关一个按钮。
     */
    @Override
    public boolean clickMenuButton(Player player, int id) {
        if (id == BUTTON_DISPATCH && this.blockEntity instanceof MachineData machine) {
            machine.toggleDispatch();
            return true;
        }
        return false;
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
            boolean accepted = this.fuel
                    ? stack.getItem() instanceof FuelCanisterItem
                    : stack.getItem() instanceof PowerCellItem;
            if (!accepted || !this.moveItemStackTo(stack, 0, 1, false)) {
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

    /** 服务端打开入口：只写方块坐标。 */
    public static final class Provider implements ExtendedScreenHandlerFactory {

        private final BlockPos pos;
        private final boolean fuel;

        public Provider(BlockPos pos, boolean fuel) {
            this.pos = pos;
            this.fuel = fuel;
        }

        @Override
        public Component getDisplayName() {
            return Component.translatable(this.fuel
                    ? "container.chinas-heavy-duty-steel-vehicles.fuel_pump"
                    : "container.chinas-heavy-duty-steel-vehicles.power_supply");
        }

        @Override
        public AbstractContainerMenu createMenu(int syncId, Inventory inventory, Player player) {
            BlockEntity be = player.level().getBlockEntity(this.pos);
            return new MachineMenu(syncId, inventory, be);
        }

        @Override
        public void writeScreenOpeningData(ServerPlayer player, FriendlyByteBuf buf) {
            buf.writeBlockPos(this.pos);
        }
    }
}
