package chinese.steel.com.menu;

import chinese.steel.com.entity.AircraftAmmoBay;
import chinese.steel.com.entity.AmmoBayHost;
import chinese.steel.com.registry.IcbmRegistry;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerFactory;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * <b>机载弹药舱菜单</b>：3×9 槽容器 + 玩家背包，版式与箱子完全一致。
 *
 * <p>容器本体挂在实体上（{@link AircraftAmmoBay}），本菜单只负责：
 * 把 27 个槽位与玩家背包接进原版槽同步管线、实现 Shift 快速移动。
 * 打开数据只带实体 id —— 客户端据此从本地世界取回同一台飞机。
 *
 * <p>⚠️ 客户端在极少数情况下可能取不到实体（打开包与实体移除竞态）：
 * 此时退回一个空容器而不是抛异常，菜单在下一 tick 因 {@link #stillValid} 为假
 * 自动关闭，不会崩客户端。
 */
public class AircraftAmmoMenu extends AbstractContainerMenu {

    private static final int BAY_SLOTS = AircraftAmmoBay.SIZE;
    private static final int PLAYER_INV_START = BAY_SLOTS;
    private static final int PLAYER_INV_END = BAY_SLOTS + 36;

    private final @Nullable AmmoBayHost host;

    /** 客户端构造入口：从打开数据里取实体 id。 */
    public AircraftAmmoMenu(int syncId, Inventory inventory, FriendlyByteBuf buf) {
        this(syncId, inventory, resolve(inventory, buf.readVarInt()));
    }

    public AircraftAmmoMenu(int syncId, Inventory inventory, @Nullable AmmoBayHost host) {
        super(IcbmRegistry.AIRCRAFT_AMMO_MENU, syncId);
        this.host = host;
        Container bay = host != null ? host.ammoBay() : new SimpleContainer(BAY_SLOTS);

        // 弹药舱：3×9，与箱子/潜影盒版式相同
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new AmmoSlot(bay, col + row * 9, 8 + col * 18, 18 + row * 18));
            }
        }
        // 玩家背包 3×9 + 快捷栏
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new Slot(inventory, col + row * 9 + 9,
                        8 + col * 18, 84 + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) {
            this.addSlot(new Slot(inventory, col, 8 + col * 18, 142));
        }
    }

    @Nullable
    public AmmoBayHost host() {
        return this.host;
    }

    @Override
    public boolean stillValid(Player player) {
        return this.host != null && this.host.ammoBay().stillValid(player);
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        Slot slot = this.slots.get(index);
        if (slot == null || !slot.hasItem()) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = slot.getItem();
        ItemStack result = stack.copy();
        if (index < BAY_SLOTS) {
            // 弹药舱 → 玩家背包
            if (!this.moveItemStackTo(stack, PLAYER_INV_START, PLAYER_INV_END, true)) {
                return ItemStack.EMPTY;
            }
        } else {
            // 玩家背包 → 弹药舱（只进分区匹配的空槽，一格一件）
            if (!this.moveItemStackTo(stack, 0, BAY_SLOTS, false)) {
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
    private static AmmoBayHost resolve(Inventory inventory, int entityId) {
        Entity entity = inventory.player.level().getEntity(entityId);
        if (!(entity instanceof AmmoBayHost host)) {
            return null;
        }
        // 客户端：清掉上一次打开残留的容器快照，等服务端的开屏内容包重填。
        // 服务端不清理（它是权威内容）。
        if (inventory.player.level().isClientSide) {
            host.ammoBay().load(new net.minecraft.nbt.CompoundTag());
        }
        return host;
    }

    /** 弹药舱槽位：一格一件（导弹按发、炮弹按箱）。 */
    private static final class AmmoSlot extends Slot {

        AmmoSlot(Container container, int slot, int x, int y) {
            super(container, slot, x, y);
        }

        @Override
        public int getMaxStackSize() {
            return 1;
        }
    }

    /** 服务端打开入口：只带实体 id，客户端据此找回同一台飞机。 */
    public static final class Provider implements ExtendedScreenHandlerFactory {

        private final Entity entity;

        public Provider(Entity entity) {
            this.entity = entity;
        }

        @Override
        public Component getDisplayName() {
            return Component.translatable(
                    "container.chinas-heavy-duty-steel-vehicles.aircraft_ammo");
        }

        @Override
        public AbstractContainerMenu createMenu(int syncId, Inventory inventory, Player player) {
            return new AircraftAmmoMenu(syncId, inventory,
                    this.entity instanceof AmmoBayHost host ? host : null);
        }

        @Override
        public void writeScreenOpeningData(ServerPlayer player, FriendlyByteBuf buf) {
            buf.writeVarInt(this.entity.getId());
        }
    }
}
