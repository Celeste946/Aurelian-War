package chinese.steel.com.block.entity;

import chinese.steel.com.block.RamMk49Block;
import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.AircraftMissileEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.TelLauncherEntity;
import chinese.steel.com.entity.Type1130Entity;
import chinese.steel.com.entity.WreckFx;
import chinese.steel.com.registry.ModBlockEntities;
import chinese.steel.com.registry.ModItems;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.animatable.GeoBlockEntity;
import software.bernie.geckolib.core.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.core.animation.AnimatableManager;
import software.bernie.geckolib.core.animation.AnimationController;
import software.bernie.geckolib.core.animation.RawAnimation;
import software.bernie.geckolib.core.object.PlayState;
import software.bernie.geckolib.util.GeckoLibUtil;

/**
 * <b>RAM Mk 49 二十一联装发射装置</b> —— 方块实体：弹药容器 + 敌我识别 + 两种发射模式。
 *
 * <h2>发射模式</h2>
 * <ul>
 *   <li>{@link #MODE_AUTO}：识别到敌目标且弹仓有弹，按<b>轮次齐射</b>——每轮 16 发
 *       （轮内 0.4 秒/发），打完进入 3 秒轮间冷却，然后自动开始下一轮；</li>
 *   <li>{@link #MODE_MANUAL}：识别到敌目标只在聊天栏提示（带可点击的「允许发射」），
 *       玩家授权后 {@link #CONFIRM_TICKS} 内有效，过期需重新授权（授权后同样按轮齐射）。</li>
 * </ul>
 *
 * <h2>弹药</h2>
 * 60 个弹槽（界面 10 列 × 6 行），每槽只接受 {@link ModItems#RAM_MISSILE} 且只能放 1 发
 * （物品本身 {@code stacksTo(1)}）。模型仍是 21 根发射管，弹药储量与管数解耦：
 * 每次发射消耗 1 发，可从任意已装填的槽位取弹。
 *
 * <h2>炮塔瞄准</h2>
 * 有目标时：{@code targetId} 同步到客户端，渲染器每帧按目标实时位置驱动
 * {@code Traverse}（偏航）与 {@code Elevation}（俯仰）两根骨骼，炮口始终指向目标。
 * 目标被摧毁或消失后：不再覆盖骨骼，恢复 {@code traverse} 循环扫描动画。
 */
public class RamMk49BlockEntity extends BlockEntity implements GeoBlockEntity, Container {

    /** 弹槽数量（储量，与模型的 21 根发射管解耦）。 */
    public static final int BAYS = 60;
    /** 索敌半径（格）：球形范围（含高度，高空目标也覆盖）。巡航 2.60 格/tick、
     * 追击加力上限 4.20，寿命 240 tick，450 格内目标均在包线内。 */
    public static final double RANGE = 450.0D;
    public static final int MODE_AUTO = 0;
    public static final int MODE_MANUAL = 1;
    /** 轮内两发之间的间隔（tick）：8 tick ≈ 0.4 s。 */
    private static final int FIRE_INTERVAL = 8;
    /** 单轮齐射数量：一轮打完（16 发）后进入轮间冷却。 */
    private static final int VOLLEY_SIZE = 16;
    /** 轮间冷却（tick）：3 秒后可开始下一轮。 */
    private static final int VOLLEY_COOLDOWN = 60;

    // ---- 弹道平衡（2026-11-28 用户确认）：只在 RAM 上生效 ----
    /** 冷发射初速（格/tick）：出筒有明显助推段，不再瞬间高速。 */
    private static final double MISSILE_LAUNCH_SPEED = 0.60D;
    /** 每 tick 加速度（格/tick²）：0.60 → 2.60 约需 34 tick（1.7 s）。 */
    private static final double MISSILE_ACCEL = 0.06D;
    /** 巡航极速（格/tick，52 格/秒）：比旧 3.2 慢约 19%，留出规避窗口。 */
    private static final double MISSILE_MAX_SPEED = 2.60D;
    /** 每 tick 最大转向角（度）：随巡速下调，避免末端拐弯过于凌厉。 */
    private static final float MISSILE_TURN_DEG = 18.0F;
    /** 寿命（tick）：2.6 巡速下 450 格约需 180 tick，仍有余量。 */
    private static final int MISSILE_MAX_LIFE = 240;
    /**
     * 热诱弹导引头敏感度（每 tick 改锁概率）：RIM-116A 是红外制导点防空弹，
     * 与 PL-10 格斗弹同级（0.25，见 {@code J20Entity#spawnMissile}）。
     * ⚠️ 必须显式注入 —— {@code AircraftMissileEntity.decoyChance} 默认 0 = 完全免疫，
     * 不注入时目标抛的热诱弹对 RAM 导弹毫无作用（2026-11-29 用户报告根因）。
     */
    private static final float MISSILE_DECOY_CHANCE = 0.25F;
    /** 手动模式授权有效期（tick）。 */
    public static final int CONFIRM_TICKS = 20 * 20;
    /** 手动模式下重复提示的间隔（tick）。 */
    private static final int NOTICE_INTERVAL = 20 * 8;

    /** 无目标时的循环扫描动画（Blockbench 完整键名）。 */
    private static final RawAnimation TRAVERSE =
            RawAnimation.begin().thenLoop("animation.ram_mk49.traverse");
    /**
     * 发射动画：21 根发射管按行列顺序依次出管（7.6 s 单次）。
     *
     * <p>此前只注册了 {@link #TRAVERSE}，模型自带的 {@code fire} 动画从未播放 ——
     * 实机表现为「弹打出去了、发射架完全没有开火动作」。现在每发导弹触发一次：
     * GeckoLib 的触发式动画在播放期间重复触发<b>不会重新开始</b>，所以一轮 16 发
     * 只会从头播一次，形成连续的出管波浪。
     */
    private static final RawAnimation FIRE =
            RawAnimation.begin().thenPlay("animation.ram_mk49.fire");
    /** 触发式动画的控制器名 / 动画名。 */
    private static final String FIRE_CONTROLLER = "fire";
    private static final String FIRE_ANIM = "fire";

    private final NonNullList<ItemStack> items = NonNullList.withSize(BAYS, ItemStack.EMPTY);
    private final AnimatableInstanceCache cache = GeckoLibUtil.createInstanceCache(this);

    private int mode = MODE_AUTO;
    private int cooldown;
    /** 当前轮还剩几发未打（0 = 不在齐射中；轮间冷却结束后自动装填下一轮）。 */
    private int volleyRemaining;
    private int confirmTicks;
    private int noticeCooldown;
    private int targetId = -1;
    /** 客户端渲染用：平滑后的炮塔偏航/俯仰（弧度）。 */
    private float renderYaw;
    private float renderPitch;

    public RamMk49BlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.RAM_MK49, pos, state);
    }

    // ================================================================ GeckoLib

    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        // 常驻扫描动画：有目标时渲染器覆盖 Traverse 骨骼做实时瞄准；
        // 目标消失后不再覆盖，动画自然恢复循环扫描。
        controllers.add(new AnimationController<>(this, "main", 2,
                state -> state.setAndContinue(TRAVERSE)));
        // 发射动画：默认 STOP，只由服务端 triggerAnim 触发（见 fire()）。
        controllers.add(new AnimationController<>(this, "fire", 0,
                state -> PlayState.STOP)
                .triggerableAnim(FIRE_ANIM, FIRE));
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return this.cache;
    }

    // ================================================================ tick

    public static void serverTick(Level level, BlockPos pos, BlockState state, RamMk49BlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }
        if (be.cooldown > 0) {
            be.cooldown--;
        }
        if (be.confirmTicks > 0) {
            be.confirmTicks--;
        }
        if (be.noticeCooldown > 0) {
            be.noticeCooldown--;
        }

        // 每 10 tick 重扫一次目标（20Hz 下不必每 tick 全量扫描）。
        // 弹仓空时不再扫：450 格实体表遍历是本方块唯一的大开销，
        // 没弹时（自动/手动）既不能发射也无需提示；清掉残留目标让炮塔回扫描动画。
        // ⚠️ 原来是 `& 9L`（只清除 bit0/bit3，命中 1/4 的 tick），与注释的「每 10 tick」
        //    不符 —— findTarget 会多跑 2.5 倍。这里统一成 % 10。
        if ((serverLevel.getGameTime() + pos.asLong()) % 10L == 0L) {
            be.setTarget(serverLevel, pos, state,
                    be.ammoCount() > 0 ? be.findTarget(serverLevel) : -1);
        }

        Entity target = be.targetId >= 0 ? serverLevel.getEntity(be.targetId) : null;
        if (target == null || !be.isEnemy(target) || target.isRemoved()) {
            be.setTarget(serverLevel, pos, state, -1);
            return;
        }

        if (be.mode == MODE_MANUAL && be.confirmTicks <= 0) {
            // 手动模式：只提示，不发射
            if (be.noticeCooldown <= 0) {
                be.noticePlayers(serverLevel, target);
                be.noticeCooldown = NOTICE_INTERVAL;
            }
            return;
        }

        // ---- 齐射轮次：一轮 16 发，打完进入 3 秒轮间冷却 ----
        // cooldown 同时承担「轮内 8 tick 间隔」与「轮间 60 tick 冷却」两种语义，
        // 非零时两种状态都按节奏等待，逻辑上不需要再区分。
        if (be.cooldown > 0) {
            return;
        }
        if (be.volleyRemaining <= 0) {
            // 新一轮装填：取 16 发与本轮剩余弹量中的较小值（最后不足一轮按余量打）
            be.volleyRemaining = Math.min(VOLLEY_SIZE, be.ammoCount());
            if (be.volleyRemaining <= 0) {
                return;
            }
        }
        if (be.fire(serverLevel, target)) {
            be.volleyRemaining--;
            // 本轮最后一发打完 → 轮间冷却；否则按轮内间隔继续
            be.cooldown = be.volleyRemaining > 0 ? FIRE_INTERVAL : VOLLEY_COOLDOWN;
        } else {
            // 弹仓已空：中止本轮，等补弹后从新的一轮开始
            be.volleyRemaining = 0;
        }
    }

    /** 目标变化时同步给客户端（客户端按目标实体实时计算炮塔瞄准角）。 */
    private void setTarget(ServerLevel level, BlockPos pos, BlockState state, int newTarget) {
        if (this.targetId == newTarget) {
            return;
        }
        this.targetId = newTarget;
        level.sendBlockUpdated(pos, state, state, Block.UPDATE_ALL);
    }

    /** 索敌中心（懒缓存：只依赖固定的方块坐标）。 */
    private double scanX;
    private double scanY;
    private double scanZ;
    private boolean scanCached;

    /**
     * 最近的有效目标（仅本模组载具，见 {@link #isEnemy(Entity)}）。
     *
     * <p><b>遍历服务端实体表而不是分区盒查询</b>：450 格半径的
     * {@code getEntitiesOfClass} 要遍历数万个实体分区（~75k 次分区查表），
     * 而实体表只有百级数量——大范围索敌必须走实体表 + 逐个距离判定
     * （{@link ServerLevel#getAllEntities()} 只含正在 tick 的实体，
     * 区块必然已加载，原 hasChunkAt 检查可省）。
     */
    private int findTarget(ServerLevel level) {
        if (!this.scanCached) {
            this.scanCached = true;
            this.scanX = this.worldPosition.getX() + 0.5D;
            this.scanY = this.worldPosition.getY() + 0.5D;
            this.scanZ = this.worldPosition.getZ() + 0.5D;
        }
        double rangeSqr = RANGE * RANGE;
        Entity best = null;
        double bestDist = rangeSqr + 1.0D;
        for (Entity e : level.getAllEntities()) {
            if (e.isRemoved() || !e.isAlive() || !this.isEnemy(e)) {
                continue;
            }
            double dx = e.getX() - this.scanX;
            double dy = e.getY() - this.scanY;
            double dz = e.getZ() - this.scanZ;
            double d = dx * dx + dy * dy + dz * dz;
            if (d < bestDist) {
                best = e;
                bestDist = d;
            }
        }
        return best != null ? best.getId() : -1;
    }

    /**
     * 目标判定：<b>只识别本模组的载具/装备</b>（J-20、F-14、AH-64、B-2、TEL 发射车、
     * Type 1130 近防炮），不再把原版怪物、玩家或其他实体当作目标。
     *
     * <p><b>残骸不算目标</b>：载具被击毁后不立即移除，而是进入 WreckFx 残骸燃烧
     * 15 s 后才爆炸移除——期间实体仍然存活（{@code isRemoved()} 为 false），
     * 不在此排除的话 RAM 会对着燃烧残骸继续开火（2026-11-28 用户反馈）。
     *
     * <p>注意 {@link J20Entity} / {@link F14Entity} 直接继承 {@code Entity}，
     * 不是 {@link AbstractAircraftEntity} 的子类，必须单独列出。
     */
    private boolean isEnemy(Entity e) {
        // ⚠️ F-22 与 J-20 / F-14 一样是纯 Entity（不是 AbstractAircraftEntity 子类）。
        //    2026-11-28 补过 J-20 / F-14，2026-12-11 补上 F-22 —— 这类清单已收进
        //    CombatTargets，以后加机型只改那一处。
        if (!(e instanceof J20Entity || e instanceof F14Entity || e instanceof F22Entity
                || e instanceof AbstractAircraftEntity
                || e instanceof TelLauncherEntity || e instanceof Type1130Entity)) {
            return false;
        }
        return !WreckFx.isWrecked(e);
    }

    /** 手动模式：向附近玩家发可点击的授权提示。 */
    private void noticePlayers(ServerLevel level, Entity target) {
        BlockPos pos = this.worldPosition;
        // ⛔ 必须传三个整数坐标，不能传 BlockPos.asLong()：/ram confirm 的参数是
        //    BlockPosArgument（x y z），打包后的 long 会被当成单个非法整数。
        String command = "/ram confirm " + pos.getX() + " " + pos.getY() + " " + pos.getZ();
        Component message = Component.literal("[RAM Mk 49] 发现敌目标：")
                .append(target.getDisplayName())
                .append(Component.literal("，点击 "))
                .append(Component.literal("[允许发射]")
                        .withStyle(Style.EMPTY
                                .withColor(0x55FF55)
                                .withUnderlined(true)
                                .withClickEvent(new ClickEvent(
                                        ClickEvent.Action.RUN_COMMAND, command))))
                .append(Component.literal(" 授权（" + (CONFIRM_TICKS / 20) + " 秒内有效）"));
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(Vec3.atCenterOf(this.worldPosition)) <= RANGE * RANGE) {
                player.sendSystemMessage(message);
            }
        }
    }

    /** 发射一发：消耗一个弹槽，生成带制导的机载导弹实体。
     *  @return {@code false} = 弹仓已空（调用方据此中止当前齐射轮次） */
    private boolean fire(ServerLevel level, Entity target) {
        int slot = firstAmmoSlot();
        if (slot < 0) {
            return false;
        }
        this.items.get(slot).shrink(1);
        this.setChanged();

        Vec3 origin = Vec3.atCenterOf(this.worldPosition).add(0.0D, 1.15D, 0.0D);
        Vec3 aim = target.getBoundingBox().getCenter().subtract(origin);
        AircraftMissileEntity missile = new AircraftMissileEntity(
                level, null, origin, aim, Vec3.ZERO, target,
                MISSILE_MAX_SPEED, MISSILE_TURN_DEG, MISSILE_MAX_LIFE,
                AircraftMissileEntity.MODEL_RAM,
                MISSILE_LAUNCH_SPEED, MISSILE_ACCEL);
        // 红外导引头对热诱弹的改锁判定只在 decoyChance > 0 时运行（服务端每 tick
        // 在弹道前 32 格 + 60° 视场锥内掷概率）；J-20 / F-14 经各自 spawnMissile
        // 注入，RAM 走的是本构造，不注入就等于「免疫热诱弹」。
        missile.setDecoyChance(MISSILE_DECOY_CHANCE);
        level.addFreshEntity(missile);
        // 发射架动作：21 管出管动画（客户端按触发包播放，播放中重复触发不重启）。
        this.triggerAnim(FIRE_CONTROLLER, FIRE_ANIM);
        // 筒口燃气：每发只给一小团，齐射时会连成短促的烟柱（与 AH-64 火箭同一量级）。
        level.sendParticles(ParticleTypes.CAMPFIRE_COSY_SMOKE,
                origin.x, origin.y, origin.z, 6, 0.22D, 0.18D, 0.22D, 0.015D);
        return true;
    }

    private int firstAmmoSlot() {
        for (int i = 0; i < BAYS; i++) {
            if (!this.items.get(i).isEmpty()) {
                return i;
            }
        }
        return -1;
    }

    // ================================================================ 状态查询（GUI）

    public int ammoCount() {
        int n = 0;
        for (ItemStack stack : this.items) {
            if (!stack.isEmpty()) {
                n++;
            }
        }
        return n;
    }

    public int mode() {
        return this.mode;
    }

    public int cooldown() {
        return this.cooldown;
    }

    public int confirmTicks() {
        return this.confirmTicks;
    }

    public int targetId() {
        return this.targetId;
    }

    // ================================================================ 实时瞄准（客户端渲染）

    /**
     * 每渲染帧按当前目标的实时位置更新炮塔瞄准角（弧度）。
     *
     * @return {@code true} = 正在瞄准目标（渲染器应覆盖 {@code Traverse} 骨骼）；
     *         {@code false} = 没有目标（渲染器不覆盖，让 {@code traverse} 动画继续扫描）
     */
    public boolean updateRenderAim(float partialTick) {
        Entity target = this.level != null && this.targetId >= 0
                ? this.level.getEntity(this.targetId) : null;
        if (target == null || !target.isAlive()) {
            // 无目标：俯仰平滑回平；偏航由渲染器用动画当前角度回填
            this.renderPitch = Mth.lerp(0.20F, this.renderPitch, 0.0F);
            return false;
        }
        double px = this.worldPosition.getX() + 0.5D;
        double py = this.worldPosition.getY() + 0.80D;
        double pz = this.worldPosition.getZ() + 0.5D;
        // 不取 getBoundingBox()：它每次调用都新建 AABB（渲染线程每帧一次/座），
        // 用实体缓存尺寸 getBbHeight() 等价取半高，零分配。
        double tx = Mth.lerp(partialTick, target.xo, target.getX());
        double ty = Mth.lerp(partialTick, target.yo, target.getY())
                + target.getBbHeight() * 0.5D;
        double tz = Mth.lerp(partialTick, target.zo, target.getZ());
        double dx = tx - px;
        double dy = ty - py;
        double dz = tz - pz;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        // 模型炮口朝 −Z：世界偏航 = atan2(−dx, −dz)，再扣除方块朝向
        float wantYaw = (float) (Math.atan2(-dx, -dz) - blockFacingYaw());
        // 俯仰限位约 −11°..77°，避免穿进基座或朝天
        float wantPitch = Mth.clamp(
                (float) Math.atan2(dy, Math.max(horiz, 1.0E-3D)), -0.20F, 1.35F);
        this.renderYaw = approachAngle(this.renderYaw, wantYaw, 0.35F);
        this.renderPitch = Mth.lerp(0.35F, this.renderPitch, wantPitch);
        return true;
    }

    /** 无目标时由渲染器回填：把循环动画的当前角度作为下次瞄准的平滑起点。 */
    public void syncRenderYaw(float animationYaw) {
        this.renderYaw = animationYaw;
    }

    /** 渲染器读取：偏航（弧度，已含方块朝向补偿）。 */
    public float renderYawRad() {
        return this.renderYaw;
    }

    /** 渲染器读取：俯仰（弧度，正值抬头）。 */
    public float renderPitchRad() {
        return this.renderPitch;
    }

    /** 方块朝向对应的模型偏航（必须与 {@code RamMk49Renderer#rotateBlock} 一致）。 */
    private float blockFacingYaw() {
        return switch (this.getBlockState().getValue(RamMk49Block.FACING)) {
            case SOUTH -> (float) Math.PI;
            case WEST -> (float) (Math.PI / 2.0D);
            case EAST -> (float) (-Math.PI / 2.0D);
            default -> 0.0F;
        };
    }

    /** 最短路径角度插值（弧度），避免 ±180° 附近绕远路。 */
    private static float approachAngle(float current, float target, float factor) {
        float deltaDeg = Mth.wrapDegrees((float) Math.toDegrees(target - current));
        return current + (float) Math.toRadians(deltaDeg) * factor;
    }

    public void toggleMode() {
        this.mode = this.mode == MODE_AUTO ? MODE_MANUAL : MODE_AUTO;
        this.confirmTicks = 0;
        this.setChanged();
    }

    /** 玩家点击聊天里的「允许发射」后调用（命令 {@code /ram confirm}）。 */
    public void grantConfirm() {
        this.confirmTicks = CONFIRM_TICKS;
        this.setChanged();
    }

    // ================================================================ Container

    @Override
    public int getContainerSize() {
        return BAYS;
    }

    @Override
    public boolean isEmpty() {
        return this.ammoCount() == 0;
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
        return stack.is(ModItems.RAM_MISSILE);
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

    // ================================================================ NBT

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        ContainerHelper.saveAllItems(tag, this.items);
        tag.putInt("Mode", this.mode);
        tag.putInt("Confirm", this.confirmTicks);
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        // 瞄准目标只在“方块更新包”里下发（不落盘）：客户端渲染器按它实时计算炮塔角度。
        if (tag.contains("Target")) {
            this.targetId = tag.getInt("Target");
        }
        // ⚠️ 以下三项只在**落盘标签**里出现（{@link #getUpdateTag()} 只写 Target）。
        // 无条件执行会把客户端状态清掉：
        //   · items：方块更新包每来一次就把界面上 60 个弹槽清空，且 menu 的
        //     broadcastChanges 认为「服务端没变」不会补发 → 开着界面索敌成功后
        //     弹仓全空、只有关掉重开才恢复（2026-12-06 复查）；
        //   · mode / confirmTicks：同理被重置成自动模式。
        if (tag.contains("Items")) {
            this.items.clear();
            ContainerHelper.loadAllItems(tag, this.items);
        }
        if (tag.contains("Mode")) {
            this.mode = tag.getInt("Mode");
        }
        if (tag.contains("Confirm")) {
            this.confirmTicks = tag.getInt("Confirm");
        }
    }

    @Nullable
    @Override
    public net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket getUpdatePacket() {
        return net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket.create(this);
    }

    @Override
    public CompoundTag getUpdateTag() {
        // 只同步渲染瞄准所需的目标 id；物品/模式由菜单的 ContainerData 负责，
        // 避免每次目标变化都把 21 格弹药塞进方块更新包。
        CompoundTag tag = new CompoundTag();
        tag.putInt("Target", this.targetId);
        return tag;
    }
}
