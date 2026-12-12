package chinese.steel.com.menu;

import chinese.steel.com.block.entity.RamMk49BlockEntity;
import chinese.steel.com.registry.ModItems;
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
 * RAM Mk 49 的弹药 / 模式界面。
 *
 * <p>60 个弹药槽（10 列 × 6 行，容量见 {@link RamMk49BlockEntity#BAYS}），
 * 只接受 {@link ModItems#RAM_MISSILE}。
 * 数据槽：0 模式、1 剩余弹药、2 目标 id+1、3 授权剩余 tick、4 发射冷却。
 */
public class RamMk49Menu extends AbstractContainerMenu {

    public static final int BUTTON_MODE = 0;
    public static final int DATA_MODE = 0;
    public static final int DATA_AMMO = 1;
    public static final int DATA_TARGET = 2;
    public static final int DATA_CONFIRM = 3;
    public static final int DATA_COOLDOWN = 4;

    private static final int BAYS = RamMk49BlockEntity.BAYS;
    private static final int COLUMNS = 10;
    private static final int BAY_START_X = 8;
    private static final int BAY_START_Y = 20;
    /** 玩家主背包首槽 Y（3 行 × 9 列），快捷栏在其下 58 px（与界面绘制保持一致）。 */
    private static final int PLAYER_START_Y = 156;
    private static final int HOTBAR_Y = 214;
    private static final int PLAYER_START = BAYS;
    private static final int PLAYER_END = BAYS + 36;

    private final @Nullable BlockEntity blockEntity;
    private final ContainerData data;

    public RamMk49Menu(int syncId, Inventory inventory, FriendlyByteBuf buf) {
        this(syncId, inventory, resolve(inventory, buf.readBlockPos()));
    }

    public RamMk49Menu(int syncId, Inventory inventory, @Nullable BlockEntity blockEntity) {
        super(ModMenus.RAM_MK49, syncId);
        this.blockEntity = blockEntity;
        Container container = blockEntity instanceof Container c ? c : new SimpleContainer(BAYS);
        RamMk49BlockEntity launcher = blockEntity instanceof RamMk49BlockEntity l ? l : null;
        // ⚠️ 数据槽必须区分端：服务端读实时状态，客户端<b>只能</b>读服务端网络包下发的
        // 缓存值。客户端 BlockEntity 的 mode/target 不会随方块更新包同步（getUpdateTag
        // 只带 Target），旧实现 set() 是空实现，于是服务端切换模式后客户端 get() 仍
        // 读本地旧字段 —— 表现就是「点按钮没反应」（2026-11-28 实锤）。
        final boolean clientSide = inventory.player.level().isClientSide;
        final int[] clientCache = clientSide ? new int[5] : null;
        this.data = launcher == null ? new SimpleContainerData(5) : new ContainerData() {
            @Override
            public int get(int index) {
                if (clientSide) {
                    return index >= 0 && index < 5 ? clientCache[index] : 0;
                }
                return switch (index) {
                    case DATA_MODE -> launcher.mode();
                    case DATA_AMMO -> launcher.ammoCount();
                    case DATA_TARGET -> launcher.targetId() + 1;
                    case DATA_CONFIRM -> launcher.confirmTicks();
                    case DATA_COOLDOWN -> launcher.cooldown();
                    default -> 0;
                };
            }

            @Override
            public void set(int index, int value) {
                // 仅客户端缓存网络包；服务端不会收到写回。
                if (clientCache != null && index >= 0 && index < 5) {
                    clientCache[index] = value;
                }
            }

            @Override
            public int getCount() {
                return 5;
            }
        };

        for (int i = 0; i < BAYS; i++) {
            int col = i % COLUMNS;
            int row = i / COLUMNS;
            this.addSlot(new Slot(container, i,
                    BAY_START_X + col * 18, BAY_START_Y + row * 18) {
                @Override
                public boolean mayPlace(ItemStack stack) {
                    return stack.is(ModItems.RAM_MISSILE);
                }
            });
        }

        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new Slot(inventory, col + row * 9 + 9,
                        8 + col * 18, PLAYER_START_Y + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) {
            this.addSlot(new Slot(inventory, col, 8 + col * 18, HOTBAR_Y));
        }

        this.addDataSlots(this.data);
    }

    private static @Nullable BlockEntity resolve(Inventory inventory, BlockPos pos) {
        return inventory.player.level().getBlockEntity(pos);
    }

    @Override
    public boolean clickMenuButton(Player player, int id) {
        if (id == BUTTON_MODE && this.blockEntity instanceof RamMk49BlockEntity launcher
                && !player.level().isClientSide) {
            launcher.toggleMode();
            return true;
        }
        return false;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        ItemStack result = ItemStack.EMPTY;
        Slot slot = this.slots.get(index);
        if (slot != null && slot.hasItem()) {
            ItemStack stack = slot.getItem();
            result = stack.copy();
            if (index < BAYS) {
                if (!this.moveItemStackTo(stack, PLAYER_START, PLAYER_END, true)) {
                    return ItemStack.EMPTY;
                }
            } else if (!this.moveItemStackTo(stack, 0, BAYS, false)) {
                return ItemStack.EMPTY;
            }
            if (stack.isEmpty()) {
                slot.setByPlayer(ItemStack.EMPTY);
            } else {
                slot.setChanged();
            }
        }
        return result;
    }

    @Override
    public boolean stillValid(Player player) {
        return this.blockEntity instanceof Container c && c.stillValid(player);
    }

    public int mode() {
        return this.data.get(DATA_MODE);
    }

    public int ammo() {
        return this.data.get(DATA_AMMO);
    }

    public int target() {
        return this.data.get(DATA_TARGET);
    }

    public int confirmTicks() {
        return this.data.get(DATA_CONFIRM);
    }

    public int cooldown() {
        return this.data.get(DATA_COOLDOWN);
    }

    /** 打开界面的工厂（带方块坐标）。 */
    public static final class Provider implements ExtendedScreenHandlerFactory {

        private final BlockPos pos;

        public Provider(BlockPos pos) {
            this.pos = pos;
        }

        @Override
        public Component getDisplayName() {
            return Component.translatable("container.chinas-heavy-duty-steel-vehicles.ram_mk49");
        }

        @Override
        public AbstractContainerMenu createMenu(int syncId, Inventory inventory, Player player) {
            BlockEntity be = player.level().getBlockEntity(this.pos);
            return new RamMk49Menu(syncId, inventory, be);
        }

        @Override
        public void writeScreenOpeningData(ServerPlayer player, FriendlyByteBuf buf) {
            buf.writeBlockPos(this.pos);
        }
    }
}
