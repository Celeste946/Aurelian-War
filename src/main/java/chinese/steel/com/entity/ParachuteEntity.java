package chinese.steel.com.entity;

import chinese.steel.com.item.AmmoKind;
import chinese.steel.com.item.ParachuteItem;
import chinese.steel.com.registry.IcbmRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * <b>降落伞实体</b>：挂在跳伞玩家头顶的纯表现实体 + 伞降物理限速源。
 *
 * <h2>为什么是实体而不是玩家渲染层</h2>
 * 玩家模型渲染层只能在客户端画图，服务端无从知道「这个人正在伞降」，
 * 也就无法可靠地做落点/摔伤判定。实体方案让服务端持有唯一真源：
 * 每 tick 跟随伞降者、落地/入水/上载具即销毁，客户端由原版 spawn 包看到同一把伞。
 *
 * <h2>下降是怎么实现的</h2>
 * 不直接写玩家的 {@code deltaMovement}（玩家移动是客户端权威的，服务端硬拽
 * 会表现为橡皮筋），而是在 {@code LivingEntity.travel} 的 HEAD 注入
 * {@link #applyDescent}：<b>双端各算一份</b>，用同一个实体登记表判断
 * 「这个人是否在伞降」。垂直速度被钳到 {@link #DESCENT_SPEED}（约 4 格/秒），
 * 水平速度按 {@link #HORIZONTAL_DECAY} 逐 tick 收敛到 {@link #HORIZONTAL_CAP}，
 * 继承自飞机的高速不会让玩家像炮弹一样横飞。
 *
 * <h2>开伞条件</h2>
 * 由 {@code AircraftDismount#dismount} 在服务端离机成功后调用 {@link #deploy}：
 * 飞机弹药舱里（或玩家背包里）有 {@link ParachuteItem}、离机点离地超过
 * {@link #MIN_ALTITUDE} 格、且当前没有已经打开的伞。
 * 伞是重复使用的装备，开伞<b>不消耗</b>物品。
 */
public class ParachuteEntity extends Entity {

    /**
     * 伞降垂直速度（格/tick）：{@code -0.16} ≈ 3.2 格/秒。
     *
     * <p>原 {@code -0.12}（≈2.4 格/秒）下降偏慢，按要求略微加快约 33%；
     * 仍远低于自由落体，落地不结算摔伤。
     */
    public static final double DESCENT_SPEED = -0.16D;
    /** 伞降水平速度上限（格/tick）：约 6 格/秒。 */
    private static final double HORIZONTAL_CAP = 0.30D;
    /** 超出上限后每 tick 保留的水平速度比例（1 秒内收敛到上限附近）。 */
    private static final double HORIZONTAL_DECAY = 0.90D;
    /** 开伞最小离地高度（格）：贴地/低空离机不需要开伞。 */
    private static final double MIN_ALTITUDE = 4.0D;
    /**
     * 伞模型挂点相对玩家脚底的偏移（格）。
     *
     * <p>上调到 1.75 后，挂具落在头顶上方，伞衣与头盔之间留出更明显的间距；
     * 玩家上举的手端（y≈1.9）仍然落在挂点与伞沿之间的伞绳段内。
     * 渲染器也读这个常量，保证服务端跟随与客户端绘制用同一个高度。
     */
    public static final double HANG_OFFSET_Y = 1.75D;
    /** 最长存在时间（tick）：防止玩家卡在虚空/未加载区块时伞永久跟随。 */
    private static final int MAX_LIFE = 20 * 60 * 5;

    private static final EntityDataAccessor<Integer> DATA_OWNER_ID =
            SynchedEntityData.defineId(ParachuteEntity.class, EntityDataSerializers.INT);

    /**
     * 「谁正在伞降」登记表。
     *
     * <p>键是实体实例而不是 UUID：单人存档里客户端/服务端各有一份玩家实体，
     * 实例键天然隔离两端状态，不会出现「服务端的伞让客户端也限速」这种串台。
     * 弱键在实体被回收后自动清理。
     */
    private static final Map<LivingEntity, ParachuteEntity> ACTIVE =
            Collections.synchronizedMap(new WeakHashMap<>());

    public ParachuteEntity(EntityType<? extends ParachuteEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setNoGravity(true);
    }

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_OWNER_ID, -1);
    }

    /** 伞降者实体 id（同步字段，客户端据此把伞与玩家对上）。 */
    public int ownerId() {
        return this.entityData.get(DATA_OWNER_ID);
    }

    @Nullable
    public LivingEntity ownerEntity() {
        Entity entity = this.level().getEntity(this.ownerId());
        return entity instanceof LivingEntity living ? living : null;
    }

    /** 该实体当前是否处于伞降状态（双端通用）。 */
    public static boolean isDeployed(LivingEntity entity) {
        ParachuteEntity chute = ACTIVE.get(entity);
        return chute != null && !chute.isRemoved();
    }

    /**
     * 服务端：尝试为刚离机的乘客开伞。
     *
     * @param aircraft  离机的飞机（用于读取弹药舱）
     * @param passenger 离机乘客
     * @return 是否真的打开了伞
     */
    public static boolean deploy(Entity aircraft, LivingEntity passenger) {
        if (!(passenger.level() instanceof ServerLevel level)) {
            return false;
        }
        if (passenger.onGround() || isDeployed(passenger)) {
            return false;
        }
        if (!isHighEnough(level, passenger) || !hasParachute(aircraft, passenger)) {
            return false;
        }
        ParachuteEntity chute = new ParachuteEntity(IcbmRegistry.PARACHUTE, level);
        chute.entityData.set(DATA_OWNER_ID, passenger.getId());
        chute.moveTo(passenger.getX(), passenger.getY() + HANG_OFFSET_Y, passenger.getZ(),
                passenger.getYRot(), 0.0F);
        level.addFreshEntity(chute);
        ACTIVE.put(passenger, chute);
        if (passenger instanceof Player player) {
            player.displayClientMessage(Component.translatable(
                    "message.chinas-heavy-duty-steel-vehicles.parachute_open"), true);
        }
        return true;
    }

    /** 飞机弹药舱优先、玩家背包兜底（AH-64 / B-2 没有弹药舱）。 */
    private static boolean hasParachute(Entity aircraft, LivingEntity passenger) {
        if (aircraft instanceof AmmoBayHost host
                && host.ammoBay().count(AmmoKind.PARACHUTE) > 0) {
            return true;
        }
        if (passenger instanceof Player player) {
            Inventory inventory = player.getInventory();
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                ItemStack stack = inventory.getItem(i);
                if (stack.getItem() instanceof ParachuteItem) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 离机点必须离地足够高，避免地面/低空离机误开伞。 */
    private static boolean isHighEnough(ServerLevel level, LivingEntity passenger) {
        BlockPos pos = passenger.blockPosition();
        int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                pos.getX(), pos.getZ());
        return passenger.getY() - ground > MIN_ALTITUDE;
    }

    /**
     * 伞降物理：由 {@code LivingEntity.travel} HEAD 每 tick 调用（双端）。
     *
     * <p>垂直速度钳制在下限，水平速度向 {@link #HORIZONTAL_CAP} 收敛；
     * {@code fallDistance} 清零保证落地不结算摔伤。未开伞时是空操作。
     */
    public static void applyDescent(LivingEntity entity) {
        ParachuteEntity chute = ACTIVE.get(entity);
        if (chute == null || chute.isRemoved() || entity.isFallFlying() || entity.isInWater()) {
            return;
        }
        if (entity instanceof Player player
                && (player.isSpectator() || player.getAbilities().flying)) {
            return;
        }
        Vec3 velocity = entity.getDeltaMovement();
        double vx = velocity.x;
        double vz = velocity.z;
        double horizontal = Math.hypot(vx, vz);
        if (horizontal > HORIZONTAL_CAP) {
            double target = Math.max(HORIZONTAL_CAP, horizontal * HORIZONTAL_DECAY);
            double k = target / horizontal;
            vx *= k;
            vz *= k;
        }
        double vy = Math.max(velocity.y, DESCENT_SPEED);
        if (vx != velocity.x || vy != velocity.y || vz != velocity.z) {
            entity.setDeltaMovement(vx, vy, vz);
        }
        entity.fallDistance = 0.0F;
    }

    @Override
    public void tick() {
        super.tick();
        LivingEntity owner = this.ownerEntity();
        if (owner != null) {
            ACTIVE.put(owner, this);
        }
        if (this.level().isClientSide) {
            return;
        }
        if (owner == null || owner.isRemoved() || !owner.isAlive()
                || owner.onGround() || owner.isInWater() || owner.isPassenger()
                || owner.isFallFlying() || this.tickCount > MAX_LIFE
                || (owner instanceof Player player
                    && (player.isSpectator() || player.getAbilities().flying))) {
            this.discard();
            return;
        }
        // 跟随伞降者：位置同步走原版相对移动包，客户端插值出平滑跟随
        this.setPos(owner.getX(), owner.getY() + HANG_OFFSET_Y, owner.getZ());
        this.setYRot(owner.getYRot());
        owner.fallDistance = 0.0F;
    }

    @Override
    public void remove(RemovalReason reason) {
        super.remove(reason);
        synchronized (ACTIVE) {
            ACTIVE.values().removeIf(chute -> chute == this);
        }
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    /** 纯表现实体：不写存档，服务器重开时人物所在位置由玩家自身状态决定。 */
    @Override
    public boolean shouldBeSaved() {
        return false;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
    }
}
