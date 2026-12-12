package chinese.steel.com.entity;

import chinese.steel.com.item.AmmoKind;
import chinese.steel.com.item.CannonAmmoItem;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * <b>机载弹药舱</b>：挂在 J-20 / F-14 实体上的 27 格容器（3×9，箱子版式）。
 *
 * <h2>唯一弹药真源</h2>
 * 实体上的「剩余弹数」不再是可独立读写的字段，而是由本容器内容派生的缓存
 * （见各实体的 {@code refreshAmmoCounts()}）。发射时从容器扣物品，HUD 计数
 * 随之下发 —— 不会出现「GUI 里没弹、HUD 里还有」的分叉。
 *
 * <h2>槽位分区</h2>
 * {@code layout[slot]} 决定该格属于哪个分区（见 {@link AmmoBayHost.Group}）。
 * 每格只放一件：导弹按发、炮弹按箱。容量 = 槽位数，天然拒绝超载，
 * 也不会把「容器内挪位」误判成超载。
 *
 * <p><b>导弹格不按弹种分家</b>：格斗弹槽与中距弹槽都接收任意导弹（6 种全收），
 * 且允许混装 —— 分区只决定「由哪个开火键打出去」。挂什么模型、打什么型号完全
 * 由该槽里的物品决定（{@link #kindAt(int)} → {@link #packKinds()} 同步 →
 * 渲染器逐槽取网格），因此「看得见的弹」与「打出去的弹」永远同源。
 *
 * <p>容器内容由服务端权威：GUI 打开时走原版 {@code AbstractContainerMenu}
 * 的槽位同步；关闭后只通过实体同步槽下发计数与弹种打包值（HUD / 渲染用）。
 */
public final class AircraftAmmoBay implements Container {

    /** 槽位总数：与箱子 3×9 版式一致。 */
    public static final int SIZE = 27;

    /**
     * 一个 {@code long} 打包值能装的导弹槽数（21 × 3 bit = 63 bit ≤ 64）。
     *
     * <p>F-22 的 26 个导弹槽需要两段（{@code DATA_SLOT_KINDS} + {@code DATA_SLOT_KINDS_HI}）。
     */
    public static final int SLOTS_PER_WORD = 21;

    private final AmmoBayHost host;
    /** 容器所属实体（距离校验 / 移除判定）。 */
    private final Entity owner;
    /** 槽位分区（长度必须为 {@link #SIZE}，{@code null} = 该格禁用）。 */
    private final AmmoBayHost.Group[] layout;
    private final NonNullList<ItemStack> items = NonNullList.withSize(SIZE, ItemStack.EMPTY);

    public AircraftAmmoBay(AmmoBayHost host, Entity owner, AmmoBayHost.Group[] layout) {
        if (layout == null || layout.length != SIZE) {
            throw new IllegalArgumentException("AmmoBay layout must have " + SIZE + " slots");
        }
        this.host = host;
        this.owner = owner;
        this.layout = layout.clone();
    }

    // ---------------------------------------------------------------- 查询 / 消耗

    /** 该槽位的分区；{@code null} = 禁用格。 */
    @Nullable
    public AmmoBayHost.Group groupAt(int slot) {
        return slot >= 0 && slot < SIZE ? this.layout[slot] : null;
    }

    /** 当前已装填的某类弹药数量（每格一件，等价于占用格数）。 */
    public int count(AmmoKind kind) {
        int n = 0;
        for (ItemStack stack : this.items) {
            if (!stack.isEmpty() && AmmoKind.of(stack) == kind) {
                n++;
            }
        }
        return n;
    }

    /**
     * 某分区当前已装填的件数（不区分弹种）。
     *
     * <p>挂架容量按分区算：J-20 的中距弹槽 8 格可以装 AIM-120 也可以装 PL-15，
     * HUD 计数与挂点渲染要的是「这一架还剩几发」，不是「某一型号还剩几发」。
     */
    public int countGroup(AmmoBayHost.Group group) {
        int n = 0;
        for (int i = 0; i < SIZE; i++) {
            if (this.layout[i] == group && !this.items.get(i).isEmpty()) {
                n++;
            }
        }
        return n;
    }

    /**
     * 某分区里第一个已装填弹种；空分区返回 {@code null}。
     *
     * <p>导弹格已允许混装，本方法只给「HUD 显示一个代表型号」用；
     * 发射与渲染都走 {@link #kindAt(int)} 按槽位取，两边不会分叉。
     */
    @Nullable
    public AmmoKind firstKind(AmmoBayHost.Group group) {
        for (int i = 0; i < SIZE; i++) {
            if (this.layout[i] != group) {
                continue;
            }
            ItemStack stack = this.items.get(i);
            if (!stack.isEmpty()) {
                AmmoKind kind = AmmoKind.of(stack);
                if (kind != null) {
                    return kind;
                }
            }
        }
        return null;
    }

    /** 该槽当前装填的弹种；空槽 / 非弹药物品返回 {@code null}。 */
    @Nullable
    public AmmoKind kindAt(int slot) {
        if (slot < 0 || slot >= SIZE) {
            return null;
        }
        ItemStack stack = this.items.get(slot);
        return stack.isEmpty() ? null : AmmoKind.of(stack);
    }

    /** 某分区里第一个有弹的槽号；全空返回 {@code -1}。 */
    public int firstLoadedSlot(AmmoBayHost.Group group) {
        for (int i = 0; i < SIZE; i++) {
            if (this.layout[i] == group && !this.items.get(i).isEmpty()) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 扣掉指定槽里的一件弹药（发射时用：打出去的就是这一格里的那一发）。
     *
     * @return 该槽确实有弹并被清空
     */
    public boolean consumeSlot(int slot) {
        if (slot < 0 || slot >= SIZE || this.items.get(slot).isEmpty()) {
            return false;
        }
        this.items.set(slot, ItemStack.EMPTY);
        this.setChanged();
        return true;
    }

    /**
     * 把全部导弹槽的弹种按段打包（每槽 3 bit，0 = 空）。
     *
     * <p>一个 {@code long} 只装得下 {@value #SLOTS_PER_WORD} 个槽（21 × 3 = 63 bit），
     * F-22 有 26 个导弹槽 ⇒ 需要两段，同步槽相应有两个。
     *
     * <p>同步槽 {@code DATA_SLOT_KINDS} / {@code DATA_SLOT_KINDS_HI} 的唯一写入源：
     * 渲染器据此逐槽选网格，不再需要「每分区一个型号」这种会与混装冲突的中间态。
     *
     * @param word 段号（0 起），越界返回 0
     */
    public long packKinds(int word) {
        if (word < 0) {
            return 0L;
        }
        long packed = 0L;
        int index = 0;
        int base = word * SLOTS_PER_WORD;
        for (int i = 0; i < SIZE; i++) {
            if (!isMissileGroup(this.layout[i])) {
                continue;
            }
            if (index >= base && index < base + SLOTS_PER_WORD) {
                AmmoKind kind = kindAt(i);
                if (kind != null) {
                    packed |= (long) kind.code() << ((index - base) * 3);
                }
            }
            index++;
        }
        return packed;
    }

    /** 打包所需的段数（导弹槽数按 {@value #SLOTS_PER_WORD} 向上取整）。 */
    public int wordCount() {
        return (missileSlotCount() + SLOTS_PER_WORD - 1) / SLOTS_PER_WORD;
    }

    /**
     * 解出某一段打包值里第 {@code index} 个导弹槽的弹种（静态：客户端没有服务端容器内容）。
     *
     * @param index <b>段内</b>序号（0..{@value #SLOTS_PER_WORD}-1）
     */
    @Nullable
    public static AmmoKind unpackKind(long packed, int index) {
        return AmmoKind.byCode((int) ((packed >>> (index * 3)) & 0x7L));
    }

    /** 导弹槽总数（打包值的 3 bit 段数）。 */
    public int missileSlotCount() {
        int n = 0;
        for (int i = 0; i < SIZE; i++) {
            if (isMissileGroup(this.layout[i])) {
                n++;
            }
        }
        return n;
    }

    /** 槽号 → 导弹槽序号（非导弹格返回 {@code -1}）。 */
    public int missileIndexOf(int slot) {
        if (slot < 0 || slot >= SIZE || !isMissileGroup(this.layout[slot])) {
            return -1;
        }
        int index = 0;
        for (int i = 0; i < slot; i++) {
            if (isMissileGroup(this.layout[i])) {
                index++;
            }
        }
        return index;
    }

    /** 该分区是否为导弹格（格斗弹 / 中距弹槽都收任意导弹）。 */
    public static boolean isMissileGroup(@Nullable AmmoBayHost.Group group) {
        return group == AmmoBayHost.Group.SRAM || group == AmmoBayHost.Group.MRAAM;
    }

    /** 机炮可用总弹数（各炮弹箱剩余发数之和）。 */
    public int cannonRounds() {
        int rounds = 0;
        for (ItemStack stack : this.items) {
            rounds += CannonAmmoItem.roundsLeft(stack);
        }
        return rounds;
    }

    /**
     * 扣掉 {@code amount} 件某类弹药（整格清除；弹药舱一格 = 一件）。
     *
     * @return 是否足额扣除
     */
    public boolean consume(AmmoKind kind, int amount) {
        if (amount <= 0) {
            return true;
        }
        int left = amount;
        for (int i = 0; i < SIZE && left > 0; i++) {
            ItemStack stack = this.items.get(i);
            if (!stack.isEmpty() && AmmoKind.of(stack) == kind) {
                this.items.set(i, ItemStack.EMPTY);
                left--;
            }
        }
        if (left != amount) {
            this.setChanged();
        }
        return left == 0;
    }

    /**
     * 打出一发机炮炮弹：从第一个仍有余量的炮弹箱扣 1 发（耐久 +1）。
     *
     * @return 是否扣到了弹药
     */
    public boolean consumeCannonRound() {
        for (int i = 0; i < SIZE; i++) {
            ItemStack stack = this.items.get(i);
            if (!(stack.getItem() instanceof CannonAmmoItem)) {
                continue;
            }
            if (CannonAmmoItem.roundsLeft(stack) <= 0) {
                this.items.set(i, ItemStack.EMPTY);
                continue;
            }
            stack.setDamageValue(stack.getDamageValue() + 1);
            if (CannonAmmoItem.roundsLeft(stack) <= 0) {
                this.items.set(i, ItemStack.EMPTY);
            }
            this.setChanged();
            return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- 内部装填（NBT 迁移）

    /**
     * 静默放入一件弹药（NBT 旧档迁移用，不触发 {@code setChanged}）。
     *
     * @return 是否找到匹配分区的空槽
     */
    public boolean insert(ItemStack stack) {
        AmmoKind kind = AmmoKind.of(stack);
        if (kind == null) {
            return false;
        }
        for (int i = 0; i < SIZE; i++) {
            if (this.accepts(i, kind) && this.items.get(i).isEmpty()) {
                ItemStack one = stack.copy();
                one.setCount(1);
                this.items.set(i, one);
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- 存档

    public void save(CompoundTag tag) {
        ListTag list = new ListTag();
        for (int i = 0; i < SIZE; i++) {
            ItemStack stack = this.items.get(i);
            if (!stack.isEmpty()) {
                CompoundTag entry = new CompoundTag();
                entry.putByte("Slot", (byte) i);
                stack.save(entry);
                list.add(entry);
            }
        }
        tag.put("Items", list);
    }

    public void load(CompoundTag tag) {
        for (int i = 0; i < SIZE; i++) {
            this.items.set(i, ItemStack.EMPTY);
        }
        ListTag list = tag.getList("Items", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            int slot = entry.getByte("Slot") & 0xFF;
            if (slot < SIZE) {
                this.items.set(slot, ItemStack.of(entry));
            }
        }
    }

    // ---------------------------------------------------------------- Container

    @Override
    public int getContainerSize() {
        return SIZE;
    }

    @Override
    public boolean isEmpty() {
        for (ItemStack stack : this.items) {
            if (!stack.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    @Override
    public ItemStack getItem(int slot) {
        return this.items.get(slot);
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        ItemStack stack = this.items.get(slot);
        if (stack.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack out;
        if (stack.getCount() <= amount) {
            this.items.set(slot, ItemStack.EMPTY);
            out = stack;
        } else {
            out = stack.split(amount);
        }
        this.setChanged();
        return out;
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        ItemStack stack = this.items.get(slot);
        this.items.set(slot, ItemStack.EMPTY);
        return stack;
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        this.items.set(slot, stack);
        this.setChanged();
    }

    @Override
    public void setChanged() {
        this.host.onAmmoBayChanged();
    }

    @Override
    public boolean stillValid(Player player) {
        return !this.owner.isRemoved()
                && this.owner.level() == player.level()
                && player.distanceToSqr(this.owner) <= 64.0D;
    }

    /**
     * 该槽是否接收这种弹药。
     *
     * <p>导弹格（格斗弹 / 中距弹）<b>不再按弹种分家</b>：任意导弹都能放进任意
     * 导弹格，同一挂架可以混装。分区只决定<b>由哪个开火键打出去</b>，不决定
     * 能装什么。机炮格 / 降落伞格仍按 {@link AmmoBayHost#ammoGroup} 严格分区。
     */
    private boolean accepts(int slot, AmmoKind kind) {
        if (slot < 0 || slot >= SIZE) {
            return false;
        }
        AmmoBayHost.Group group = this.layout[slot];
        if (group == null) {
            return false;
        }
        if (isMissileGroup(group)) {
            return kind.isMissile();
        }
        return this.host.ammoGroup(kind) == group;
    }

    @Override
    public boolean canPlaceItem(int slot, ItemStack stack) {
        if (stack.isEmpty()) {
            return true;
        }
        AmmoKind kind = AmmoKind.of(stack);
        return kind != null && this.accepts(slot, kind);
    }

    @Override
    public void clearContent() {
        for (int i = 0; i < SIZE; i++) {
            this.items.set(i, ItemStack.EMPTY);
        }
        this.setChanged();
    }
}
