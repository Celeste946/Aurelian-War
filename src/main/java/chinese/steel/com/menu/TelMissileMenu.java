package chinese.steel.com.menu;

import chinese.steel.com.entity.TelLauncherEntity;
import chinese.steel.com.item.MissileItem;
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
 * <b>TEL 弹位装填菜单</b>：与 J-20 弹药舱同一套做法 —— 蹲下右键打开箱子式
 * 容器（4 个弹位 + 玩家背包），直接把导弹从背包拖进弹位，不再使用旧的自绘
 * 「背包点击装填」窗口。
 *
 * <p>容器本体直接读写 {@link TelLauncherEntity} 的四个同步弹位（每格上限
 * {@link TelLauncherEntity#MISSILE_SLOT_CAPACITY} 发），因此 HUD、发射、
 * 存档仍共用同一份数据，不会出现「GUI 里一套、实际打另一套」。
 *
 * <p>选中弹位仍沿用原来的编号语义：界面里按 1~4 选择要发射的弹位，
 * 打空后实体侧自动落到下一格有弹的弹位（{@code selectNextLoaded}）。
 */
public class TelMissileMenu extends AbstractContainerMenu {

    private static final int BAY_SLOTS = TelLauncherEntity.MISSILE_SLOTS;
    private static final int PLAYER_INV_START = BAY_SLOTS;
    private static final int PLAYER_INV_END = BAY_SLOTS + 36;

    private final @Nullable TelLauncherEntity tel;

    /** 客户端构造入口：从打开数据里取实体 id。 */
    public TelMissileMenu(int syncId, Inventory inventory, FriendlyByteBuf buf) {
        this(syncId, inventory, resolve(inventory, buf.readVarInt()));
    }

    public TelMissileMenu(int syncId, Inventory inventory, @Nullable TelLauncherEntity tel) {
        super(IcbmRegistry.TEL_MISSILE_MENU, syncId);
        this.tel = tel;
        Container bay = tel != null ? new TelMissileContainer(tel) : new SimpleContainer(BAY_SLOTS);
        // 4 个弹位居中排在箱子面板第一行；与 Screen 里的底格坐标保持一致。
        for (int i = 0; i < BAY_SLOTS; i++) {
            this.addSlot(new TelMissileSlot(bay, tel, i, 44 + i * 18, 20));
        }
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
    public TelLauncherEntity tel() {
        return this.tel;
    }

    @Override
    public boolean stillValid(Player player) {
        return this.tel != null && this.tel.isAlive()
                && player.distanceToSqr(this.tel) <= 64.0D;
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
            // 弹位 → 玩家背包
            if (!this.moveItemStackTo(stack, PLAYER_INV_START, PLAYER_INV_END, true)) {
                return ItemStack.EMPTY;
            }
        } else {
            // 玩家背包 → 弹位（只进导弹格，自动合并/找空位）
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
    private static TelLauncherEntity resolve(Inventory inventory, int entityId) {
        Entity entity = inventory.player.level().getEntity(entityId);
        return entity instanceof TelLauncherEntity tel ? tel : null;
    }

    /**
     * 4 格弹位容器：直接读写实体同步字段。
     *
     * <p>客户端也走同一份实体数据；槽位点击仍由原版菜单同步包送到服务端，
     * 服务端写回后经 {@code SynchedEntityData} 再同步给所有客户端。
     */
    private static final class TelMissileContainer implements Container {

        private final TelLauncherEntity tel;

        TelMissileContainer(TelLauncherEntity tel) {
            this.tel = tel;
        }

        @Override
        public int getContainerSize() {
            return BAY_SLOTS;
        }

        @Override
        public boolean isEmpty() {
            for (int i = 0; i < BAY_SLOTS; i++) {
                if (!this.getItem(i).isEmpty()) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public ItemStack getItem(int slot) {
            return this.tel.missileSlot(slot);
        }

        @Override
        public ItemStack removeItem(int slot, int amount) {
            ItemStack cur = this.getItem(slot);
            if (cur.isEmpty() || amount <= 0) {
                return ItemStack.EMPTY;
            }
            ItemStack out = cur.split(amount);
            this.setItem(slot, cur);
            return out;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            ItemStack cur = this.getItem(slot);
            this.setItem(slot, ItemStack.EMPTY);
            return cur;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            this.tel.setMissileSlot(slot, stack);
        }

        @Override
        public void setChanged() {
            this.tel.onAmmoSlotsChanged();
        }

        @Override
        public boolean stillValid(Player player) {
            return this.tel.isAlive() && player.distanceToSqr(this.tel) <= 64.0D;
        }

        @Override
        public boolean canPlaceItem(int slot, ItemStack stack) {
            return stack.getItem() instanceof MissileItem && this.tel.canSwapMissile();
        }

        @Override
        public void clearContent() {
            for (int i = 0; i < BAY_SLOTS; i++) {
                this.setItem(i, ItemStack.EMPTY);
            }
        }
    }

    /** 弹位槽：只收导弹、单格上限 16；发射时序中禁止取放。 */
    private static final class TelMissileSlot extends Slot {

        private final @Nullable TelLauncherEntity tel;

        TelMissileSlot(Container container, @Nullable TelLauncherEntity tel,
                       int slot, int x, int y) {
            super(container, slot, x, y);
            this.tel = tel;
        }

        @Override
        public int getMaxStackSize() {
            return TelLauncherEntity.MISSILE_SLOT_CAPACITY;
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return stack.getItem() instanceof MissileItem
                    && (this.tel == null || this.tel.canSwapMissile());
        }

        @Override
        public boolean mayPickup(Player player) {
            return this.tel == null || this.tel.canSwapMissile();
        }
    }

    /** 服务端打开入口：只带实体 id，客户端据此找回同一台发射车。 */
    public static final class Provider implements ExtendedScreenHandlerFactory {

        private final TelLauncherEntity tel;

        public Provider(TelLauncherEntity tel) {
            this.tel = tel;
        }

        @Override
        public Component getDisplayName() {
            return Component.literal("洲际导弹车 · 弹位装填");
        }

        @Override
        public AbstractContainerMenu createMenu(int syncId, Inventory inventory, Player player) {
            return new TelMissileMenu(syncId, inventory, this.tel);
        }

        @Override
        public void writeScreenOpeningData(ServerPlayer player, FriendlyByteBuf buf) {
            buf.writeVarInt(this.tel.getId());
        }
    }
}
