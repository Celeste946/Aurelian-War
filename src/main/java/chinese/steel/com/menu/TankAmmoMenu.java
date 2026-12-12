package chinese.steel.com.menu;

import chinese.steel.com.entity.tank.M1A2Entity;
import chinese.steel.com.item.TankMgBeltItem;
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
 * <b>坦克弹药架</b>：3 行箱子式容器（27 格）+ 玩家背包。
 *
 * <p>容器内容<b>就是</b>备弹：主炮备弹 = 架内炮弹总数，机枪备弹 = 架内所有弹链的
 * 剩余发数之和。开火时服务端从同一个容器里扣物品，HUD 读的是同一份数据的同步槽，
 * 因此不会出现「界面里一套、实际打另一套」。
 *
 * <p>界面背景用原版箱子纹理（{@code textures/gui/container/generic_54.png}）的
 * 上半 3 行 + 玩家背包两段拼成（见 {@code TankAmmoScreen}），不新增任何 GUI 贴图。
 *
 * <p>槽位只收两种物品：{@link IcbmRegistry#TANK_SHELL_ITEM}（通用主炮炮弹）与
 * {@link IcbmRegistry#TANK_MG_BELT_ITEM}（12.7mm 弹链）。
 */
public class TankAmmoMenu extends AbstractContainerMenu {

    /** 弹药架格数：3 行 × 9 列。 */
    public static final int RACK_SLOTS = M1A2Entity.AMMO_RACK_SLOTS;
    private static final int PLAYER_INV_START = RACK_SLOTS;
    private static final int PLAYER_INV_END = RACK_SLOTS + 36;

    private final @Nullable M1A2Entity tank;

    /** 客户端构造入口：从打开数据里取实体 id。 */
    public TankAmmoMenu(int syncId, Inventory inventory, FriendlyByteBuf buf) {
        this(syncId, inventory, resolve(inventory, buf.readVarInt()));
    }

    public TankAmmoMenu(int syncId, Inventory inventory, @Nullable M1A2Entity tank) {
        super(IcbmRegistry.TANK_AMMO_MENU, syncId);
        this.tank = tank;
        Container rack = tank != null ? tank.ammoRack() : new SimpleContainer(RACK_SLOTS);
        // 坐标与原版 ChestMenu(rows=3) 完全一致：架 18 + row*18，背包 103 + (rows-4)*18
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new RackSlot(rack, col + row * 9, 8 + col * 18, 18 + row * 18));
            }
        }
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new Slot(inventory, col + row * 9 + 9,
                        8 + col * 18, 85 + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) {
            this.addSlot(new Slot(inventory, col, 8 + col * 18, 143));
        }
    }

    @Nullable
    public M1A2Entity tank() {
        return this.tank;
    }

    @Override
    public boolean stillValid(Player player) {
        return this.tank != null && this.tank.isAlive()
                && (this.tank.getControllingPassenger() == player
                || player.distanceToSqr(this.tank) <= 64.0D);
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        Slot slot = this.slots.get(index);
        if (slot == null || !slot.hasItem()) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = slot.getItem();
        ItemStack result = stack.copy();
        if (index < RACK_SLOTS) {
            // 弹药架 → 玩家背包
            if (!this.moveItemStackTo(stack, PLAYER_INV_START, PLAYER_INV_END, true)) {
                return ItemStack.EMPTY;
            }
        } else {
            // 玩家背包 → 弹药架（只进收弹药的那几格，自动合并 / 找空位）
            if (!isAmmo(stack)
                    || !this.moveItemStackTo(stack, 0, RACK_SLOTS, false)) {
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

    /** 是否为本弹药架接受的物品。 */
    public static boolean isAmmo(ItemStack stack) {
        return stack.is(IcbmRegistry.TANK_SHELL_ITEM)
                || stack.getItem() instanceof TankMgBeltItem;
    }

    @Nullable
    private static M1A2Entity resolve(Inventory inventory, int entityId) {
        Entity entity = inventory.player.level().getEntity(entityId);
        return entity instanceof M1A2Entity tank ? tank : null;
    }

    /** 弹药架槽：只收炮弹 / 弹链。 */
    private static final class RackSlot extends Slot {

        RackSlot(Container container, int slot, int x, int y) {
            super(container, slot, x, y);
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return isAmmo(stack);
        }
    }

    /** 服务端打开入口：只带实体 id，客户端据此找回同一台坦克。 */
    public static final class Provider implements ExtendedScreenHandlerFactory {

        private final M1A2Entity tank;

        public Provider(M1A2Entity tank) {
            this.tank = tank;
        }

        @Override
        public Component getDisplayName() {
            return Component.translatable(
                    "container.chinas-heavy-duty-steel-vehicles.tank_ammo");
        }

        @Override
        public AbstractContainerMenu createMenu(int syncId, Inventory inventory, Player player) {
            return new TankAmmoMenu(syncId, inventory, this.tank);
        }

        @Override
        public void writeScreenOpeningData(ServerPlayer player, FriendlyByteBuf buf) {
            buf.writeVarInt(this.tank.getId());
        }
    }
}
