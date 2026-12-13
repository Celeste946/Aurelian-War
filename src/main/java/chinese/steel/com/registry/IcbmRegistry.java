package chinese.steel.com.registry;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.entity.AircraftMissileEntity;
import chinese.steel.com.entity.AircraftRocketEntity;
import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.CiwsBulletEntity;
import chinese.steel.com.entity.FlareDecoyEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F14GunBulletEntity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.GravityBombEntity;
import chinese.steel.com.entity.IcbmBoosterEntity;
import chinese.steel.com.entity.IcbmMissileEntity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.Mh60Entity;
import chinese.steel.com.entity.ParachuteEntity;
import chinese.steel.com.entity.TelLauncherEntity;
import chinese.steel.com.entity.Type1130Entity;
import chinese.steel.com.entity.tank.M1A2Entity;
import chinese.steel.com.entity.tank.TankShellEntity;
import chinese.steel.com.item.AircraftSpawnItem;
import chinese.steel.com.item.AmmoKind;
import chinese.steel.com.item.BombItem;
import chinese.steel.com.item.CannonAmmoItem;
import chinese.steel.com.item.ParachuteItem;
import chinese.steel.com.item.TelSpawnItem;
import chinese.steel.com.item.M1A2SpawnItem;
import chinese.steel.com.item.Type1130Item;
import chinese.steel.com.menu.AircraftAmmoMenu;
import net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerType;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * 扩展包实体 / 物品注册。
 *
 * 三类实体：
 * - {@link TelLauncherEntity}：8×8 轮式 TEL 发射车（可驾驶、可起竖、单发装填）；
 * - {@link IcbmMissileEntity}：独立洲际导弹实体（发射后与载具解耦，载具被毁不影响飞行）；
 * - {@link IcbmBoosterEntity}：助推段分离后的残骸（自由落体 + 冒烟，纯表现）。
 *
 * 同步参数：载具 {@code updateInterval(1)}（起竖角/状态需要逐 tick 平滑）；导弹同样逐 tick（3.5 格/tick 下间隔大于 1 会明显拖影）；残骸 2 tick 足够。
 */
public final class IcbmRegistry {

    /** 洲际导弹车（TEL）。碰撞箱按底盘取，竖起后的筒体由实体剔除盒补偿。 */
    public static final EntityType<TelLauncherEntity> TEL = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("icbm_tel"),
            EntityType.Builder.<TelLauncherEntity>of(TelLauncherEntity::new, MobCategory.MISC)
                    .sized(TelLauncherEntity.WIDTH, TelLauncherEntity.HEIGHT)
                    // 极速提到 23 格/s 后，10 区块（160 格）视距只有 7 秒就开出去了；
                    // 放宽到 12 区块，旁观者视野里的「突然消失/凭空出现」明显减少。
                    .clientTrackingRange(12)
                    .updateInterval(1)
                    .fireImmune()
                    .build("icbm_tel"));

    /**
     * M1A2 艾布拉姆斯主战坦克（履带差速 + 14 悬挂刚体物理 + 炮塔随视线 + 120mm 主炮）。
     *
     * 碰撞箱由实体覆写的 {@code makeBoundingBox()} 按物理盒现算（3.74 × 2.0 × 7.45），这里的 sized 只是实体尺寸的兜底值。
     */
    public static final EntityType<M1A2Entity> M1A2 = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("m1a2"),
            EntityType.Builder.<M1A2Entity>of(M1A2Entity::new, MobCategory.MISC)
                    .sized(M1A2Entity.WIDTH, M1A2Entity.HEIGHT)
                    .clientTrackingRange(12)
                    .updateInterval(1)
                    .fireImmune()
                    .build("m1a2"));

    /**
     * 120mm 主炮炮弹（APFSDS / HEAT）。
     *
     * clientTrackingRange(16) = 256 格必须与 {@code TankShellEntity.RENDER_DIST_SQR} 保持一致，否则远距离炮弹会在半空集体消失。
     */
    public static final EntityType<TankShellEntity> TANK_SHELL = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("tank_shell"),
            EntityType.Builder.<TankShellEntity>of(TankShellEntity::new, MobCategory.MISC)
                    .sized(0.25F, 0.25F)
                    .clientTrackingRange(16)
                    .updateInterval(2)
                    .fireImmune()
                    .build("tank_shell"));

    /** 洲际导弹本体。追踪 32 区块：中段常飞出视距，但近距离再入时仍能收到位置包。 */
    public static final EntityType<IcbmMissileEntity> MISSILE = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("icbm_missile"),
            EntityType.Builder.<IcbmMissileEntity>of(IcbmMissileEntity::new, MobCategory.MISC)
                    .sized(1.0F, 1.0F)
                    .clientTrackingRange(32)
                    .updateInterval(1)
                    .fireImmune()
                    .build("icbm_missile"));

    /** Type 1130 近防炮：可放置的自动防空炮，炮塔回旋 + 炮管自转。 */
    public static final EntityType<Type1130Entity> TYPE1130 = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("type_1130"),
            EntityType.Builder.<Type1130Entity>of(Type1130Entity::new, MobCategory.MISC)
                    .sized(Type1130Entity.WIDTH, Type1130Entity.HEIGHT)
                    .clientTrackingRange(10)
                    .updateInterval(1)
                    .fireImmune()
                    .build("type_1130"));

    /** 助推器残骸。 */
    public static final EntityType<IcbmBoosterEntity> BOOSTER = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("icbm_booster"),
            EntityType.Builder.<IcbmBoosterEntity>of(IcbmBoosterEntity::new, MobCategory.MISC)
                    .sized(1.2F, 1.2F)
                    .clientTrackingRange(16)
                    .updateInterval(2)
                    .fireImmune()
                    .build("icbm_booster"));

    /** AH-64 武装直升机。20 格/s 下 16 区块视距 ≈ 12 秒，够旁观者看清。 */
    public static final EntityType<Ah64Entity> AH64 = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("ah64"),
            EntityType.Builder.<Ah64Entity>of(Ah64Entity::new, MobCategory.MISC)
                    .sized(Ah64Entity.WIDTH, Ah64Entity.HEIGHT)
                    .clientTrackingRange(16)
                    .updateInterval(1)
                    .fireImmune()
                    .build("ah64"));

    /** MH-60M 运输直升机（12 座 / 舱门 / 索降 / 悬停定高）。飞行速度与 AH-64 同级，追踪范围相同。 */
    public static final EntityType<Mh60Entity> MH60 = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("mh60m"),
            EntityType.Builder.<Mh60Entity>of(Mh60Entity::new, MobCategory.MISC)
                    .sized(Mh60Entity.WIDTH, Mh60Entity.HEIGHT)
                    .clientTrackingRange(16)
                    .updateInterval(1)
                    .fireImmune()
                    .build("mh60m"));

    /** B-2 隐身轰炸机：35 格/s，追踪范围放到 20 区块。 */
    public static final EntityType<B2BomberEntity> B2 = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("b2"),
            EntityType.Builder.<B2BomberEntity>of(B2BomberEntity::new, MobCategory.MISC)
                    .sized(B2BomberEntity.WIDTH, B2BomberEntity.HEIGHT)
                    .clientTrackingRange(20)
                    .updateInterval(1)
                    .fireImmune()
                    .build("b2"));

    /** J-20 战斗机：军推约 37 格/s、加力约 50 格/s，与 B-2 同级追踪范围。 */
    public static final EntityType<J20Entity> J20 = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("j20"),
            EntityType.Builder.<J20Entity>of(J20Entity::new, MobCategory.MISC)
                    .sized(J20Entity.WIDTH, J20Entity.HEIGHT)
                    .clientTrackingRange(20)
                    .updateInterval(1)
                    .fireImmune()
                    .build("j20"));

    /**
     * F-14A 雄猫：可变后掠翼舰载截击机。
     *
     * 追踪范围 20 区块（与 J-20 同级）：加力 2.95 格/tick ≈ 59 格/秒，20 区块（320 格）留给旁观者约 5.4 秒的可见窗口。
     */
    public static final EntityType<F14Entity> F14 = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("f14"),
            EntityType.Builder.<F14Entity>of(F14Entity::new, MobCategory.MISC)
                    .sized(F14Entity.WIDTH, F14Entity.HEIGHT)
                    .clientTrackingRange(20)
                    .updateInterval(1)
                    .fireImmune()
                    .build("f14"));

    /**
     * F-22「猛禽」：内埋武器舱（1 主舱 + 2 侧舱）、主动隐身、双发。
     *
     * 追踪范围 20 区块（与 J-20 / F-14 同级）：加力 3.50 格/tick ≈ 70 格/秒。
     */
    public static final EntityType<F22Entity> F22 = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("f22"),
            EntityType.Builder.<F22Entity>of(F22Entity::new, MobCategory.MISC)
                    .sized(F22Entity.WIDTH, F22Entity.HEIGHT)
                    .clientTrackingRange(20)
                    .updateInterval(1)
                    .fireImmune()
                    .build("f22"));

    /**
     * 热诱弹：小实体、无碰撞，只为「位置 + 年龄」存在。
     *
     * updateInterval=1：烟团/火星由客户端按帧采样实体位置，10Hz 位置包会让高速投放的尾迹出现台阶；一枚实体只有几个字节，20Hz 的代价可以接受。追踪范围 8 区块（128 格）足够覆盖投
     * 放后到消失的可见范围。
     */
    public static final EntityType<FlareDecoyEntity> FLARE = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("flare_decoy"),
            EntityType.Builder.<FlareDecoyEntity>of(FlareDecoyEntity::new, MobCategory.MISC)
                    .sized(0.30F, 0.30F)
                    .clientTrackingRange(8)
                    .updateInterval(1)
                    .fireImmune()
                    .build("flare_decoy"));

    /**
     * 航空导弹（J-20 的 PL-10 / PL-15 共用实体）。
     *
     * clientTrackingRange 必须覆盖导弹的可视飞行段：3.2~3.4 格/tick 下，旧值 10 区块（160 格）只能看 2.4 秒，导弹飞出发送范围后客户端直接消失（服务端仍在飞），体感「几秒后导弹
     * 不见了」。32 区块（512 格）覆盖 PL-15 全程 224 格锁定射程。
     */
    public static final EntityType<AircraftMissileEntity> AAM = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("aircraft_missile"),
            EntityType.Builder.<AircraftMissileEntity>of(AircraftMissileEntity::new, MobCategory.MISC)
                    .sized(0.4F, 0.4F)
                    .clientTrackingRange(32)
                    .updateInterval(1)
                    .fireImmune()
                    .build("aircraft_missile"));

    /** AH-64 火箭巢火箭弹。 */
    public static final EntityType<AircraftRocketEntity> ROCKET = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("aircraft_rocket"),
            EntityType.Builder.<AircraftRocketEntity>of(AircraftRocketEntity::new, MobCategory.MISC)
                    .sized(0.4F, 0.4F)
                    .clientTrackingRange(8)
                    .updateInterval(1)
                    .fireImmune()
                    .build("aircraft_rocket"));

    /**
     * 近防炮 30mm 实体弹（Type-1130，物理弹道 + 服务端弹着结算）。
     *
     * sized 0.12：30mm 弹的视觉量级；命中判定走线段扫掠，与 AABB 无关。updateInterval=20：弹丸物理两端各算一份（初速由生成包携带），位置同步只兜底，20 tick 一次足够。
     *
     * clientTrackingRange(16) = 256 格必须 ≥ 交战半径 180 格 + 弹道余量：旧值 8 区块（128 格）时远距离交火的弹丸根本不同步到客户端，曳光在半空集体消失。与
     * {@code CiwsBulletEntity.RENDER_DIST_SQR} 保持一致。
     */
    public static final EntityType<CiwsBulletEntity> CIWS_BULLET = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("ciws_bullet"),
            EntityType.Builder.<CiwsBulletEntity>of(CiwsBulletEntity::new, MobCategory.MISC)
                    .sized(0.12F, 0.12F)
                    .clientTrackingRange(16)
                    .updateInterval(20)
                    .fireImmune()
                    .build("ciws_bullet"));

    /**
     * F-14 的 M61A1 20mm 机炮弹（实体弹丸，弹道见 {@link F14GunBulletEntity}）。
     *
     * sized 0.10：20mm 弹的视觉量级；命中判定走线段扫掠，与 AABB 无关。updateInterval=2：弹速 24 格/tick，任何位置同步都是绝对传送包，客户端自积分的位置每 2 tick 会被拽回最多
     * 48 格，这正是 2026-11-15 「曳光在空中持续颠簸」的根因（本值只能减小、不能消除）。现在客户端一颗同步弹都不画：驾驶员看本地预测弹，附近玩家看 {@code F14GunFirePayload} 开
     * 火事件复制出的视觉弹（见 {@code F14GunBulletFx}），服务端这颗只负责权威结算。clientTrackingRange 与 {@code F14GunBulletEntity.RENDER_DIST_SQR} 保持一致（256 格），
     * 近防炮的「曳光在半空集体消失」就是这两个值不同步导致的。
     */
    public static final EntityType<F14GunBulletEntity> F14_GUN_BULLET = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("f14_gun_bullet"),
            EntityType.Builder.<F14GunBulletEntity>of(F14GunBulletEntity::new, MobCategory.MISC)
                    .sized(0.10F, 0.10F)
                    .clientTrackingRange(16)
                    .updateInterval(2)
                    .fireImmune()
                    .build("f14_gun_bullet"));

    /**
     * 降落伞：跳机后挂在玩家头顶的表现实体，同时是伞降限速的登记源。
     *
     * updateInterval=1：伞必须逐 tick 跟住伞降者，否则高速离机的第一秒会脱节。
     */
    public static final EntityType<ParachuteEntity> PARACHUTE = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("parachute"),
            EntityType.Builder.<ParachuteEntity>of(ParachuteEntity::new, MobCategory.MISC)
                    .sized(2.8F, 2.0F)
                    .clientTrackingRange(16)
                    .updateInterval(1)
                    .fireImmune()
                    .build("parachute"));

    /** B-2 航空炸弹。 */
    public static final EntityType<GravityBombEntity> BOMB = Registry.register(
            BuiltInRegistries.ENTITY_TYPE,
            IcbmMod.id("gravity_bomb"),
            EntityType.Builder.<GravityBombEntity>of(GravityBombEntity::new, MobCategory.MISC)
                    .sized(0.5F, 0.5F)
                    .clientTrackingRange(8)
                    .updateInterval(1)
                    .fireImmune()
                    .build("gravity_bomb"));

    /**
     * 12.7mm 并列机枪弹（实体弹丸，服务端结算命中）。
     *
     * updateInterval=2：弹丸物理两端各算一份（客户端按生成包初速自行积分画曳光），位置同步只兜底。clientTrackingRange(16) = 256 格必须与
     * {@code TankMgBulletEntity.RENDER_DIST_SQR} 保持一致。
     */
    public static final EntityType<chinese.steel.com.entity.tank.TankMgBulletEntity> TANK_MG_BULLET =
            Registry.register(
                    BuiltInRegistries.ENTITY_TYPE,
                    IcbmMod.id("tank_mg_bullet"),
                    EntityType.Builder
                            .<chinese.steel.com.entity.tank.TankMgBulletEntity>of(
                                    chinese.steel.com.entity.tank.TankMgBulletEntity::new,
                                    MobCategory.MISC)
                            .sized(0.10F, 0.10F)
                            .clientTrackingRange(16)
                            .updateInterval(2)
                            .fireImmune()
                            .build("tank_mg_bullet"));

    // ---- 坦克弹药（弹药架装填物）----

    /** 坦克主炮炮弹：所有坦克通用的主炮消耗品，一发一个物品，堆叠 16。 */
    public static final Item TANK_SHELL_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("tank_shell"),
            new chinese.steel.com.item.TankShellItem(new Item.Properties().stacksTo(16)));

    /** 12.7mm 机枪弹链：一条 200 发，用原版耐久值记录剩余发数。 */
    public static final Item TANK_MG_BELT_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("tank_mg_belt"),
            new chinese.steel.com.item.TankMgBeltItem(new Item.Properties()
                    .durability(chinese.steel.com.item.TankMgBeltItem.ROUNDS_PER_BELT)));

    /** 坦克弹药架菜单（27 格 + 玩家背包，原版箱子版式）。打开数据只带实体 id，客户端据此从本地世界取回同一台坦克。 */
    public static final MenuType<chinese.steel.com.menu.TankAmmoMenu> TANK_AMMO_MENU =
            Registry.register(
                    BuiltInRegistries.MENU,
                    IcbmMod.id("tank_ammo"),
                    new ExtendedScreenHandlerType<>(chinese.steel.com.menu.TankAmmoMenu::new));

    /** GBU-57 钻地弹（可投掷物品）。 */
    public static final Item GBU57_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("gbu57"),
            new BombItem(new Item.Properties().stacksTo(8),
                    GravityBombEntity.TYPE_CONVENTIONAL, 10,
                    List.of("右键朝视线方向投掷",
                            "触地即爆，威力 5（TNT=4）",
                            "B-2 弹舱同样使用此弹")));

    /** 核航弹（可投掷物品）。 */
    public static final Item NUKEBOMB_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("nuclearbomb"),
            new BombItem(new Item.Properties().stacksTo(4),
                    GravityBombEntity.TYPE_NUKE, 30,
                    List.of("右键朝视线方向投掷",
                            "威力 14 + 24 格冲击波",
                            "落地即起蘑菇云")));

    /** 现役洲际导弹弹体（装填物）。堆叠 16，一发一物品，齐射两发消耗两发。 */
    public static final Item MISSILE_ICBM_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("icbm_missile"),
            new chinese.steel.com.item.MissileItem(
                    new Item.Properties().stacksTo(16),
                    chinese.steel.com.item.MissileItem.Kind.ICBM));

    /** 法塔赫高超音速导弹弹体（装填物）。 */
    public static final Item MISSILE_FATTAH_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("fattah_missile"),
            new chinese.steel.com.item.MissileItem(
                    new Item.Properties().stacksTo(16),
                    chinese.steel.com.item.MissileItem.Kind.FATTAH));

    // ---- 机载弹药（J-20 / F-14 的弹药舱装填物）----

    /**
     * 20mm 机炮弹箱：一个箱子 110 发，F-14 的 660 发 = 6 箱。
     *
     * 用原版耐久值记录剩余发数（{@code damage = 已打出}），GUI 里直接显示弹药条。
     */
    public static final Item CANNON_AMMO_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("cannon_ammo"),
            new CannonAmmoItem(new Item.Properties()
                    .durability(CannonAmmoItem.ROUNDS_PER_BOX)));

    public static final Item AIM9_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("aim9_missile"),
            new chinese.steel.com.item.AamItem(
                    new Item.Properties().stacksTo(16), AmmoKind.AIM9));

    /** AIM-120 AMRAAM：J-20 中距弹槽可选弹种（8 个挂位）。 */
    public static final Item AIM120_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("aim120_missile"),
            new chinese.steel.com.item.AamItem(
                    new Item.Properties().stacksTo(16), AmmoKind.AIM120));

    /** PL-10 格斗弹：J-20 格斗弹槽可选弹种（与 AIM-9 共用 4 个挂位）。 */
    public static final Item PL10_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("pl10_missile"),
            new chinese.steel.com.item.AamItem(
                    new Item.Properties().stacksTo(16), AmmoKind.PL10));

    /** PL-11 中距弹：J-20 中距弹槽可选弹种。 */
    public static final Item PL11_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("pl11_missile"),
            new chinese.steel.com.item.AamItem(
                    new Item.Properties().stacksTo(16), AmmoKind.PL11));

    /** PL-12 中距弹：J-20 中距弹槽可选弹种。 */
    public static final Item PL12_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("pl12_missile"),
            new chinese.steel.com.item.AamItem(
                    new Item.Properties().stacksTo(16), AmmoKind.PL12));

    /** PL-15 中距弹：J-20 中距弹槽可选弹种。 */
    public static final Item PL15_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("pl15_missile"),
            new chinese.steel.com.item.AamItem(
                    new Item.Properties().stacksTo(16), AmmoKind.PL15));

    /**
     * 机载弹药舱菜单（J-20 / F-14 共用）。
     *
     * 打开数据只带实体 id（Fabric {@code ExtendedScreenHandlerType}），客户端据此从本地世界取回同一台飞机；容器内容走原版槽同步。
     */
    public static final MenuType<AircraftAmmoMenu> AIRCRAFT_AMMO_MENU = Registry.register(
            BuiltInRegistries.MENU,
            IcbmMod.id("aircraft_ammo"),
            new ExtendedScreenHandlerType<>(AircraftAmmoMenu::new));

    /** 发射车弹位装填菜单（4 格弹位 + 玩家背包，箱子版式）。与 J-20 弹药舱同一套「蹲下右键打开容器」的做法。 */
    public static final MenuType<chinese.steel.com.menu.TelMissileMenu> TEL_MISSILE_MENU =
            Registry.register(
                    BuiltInRegistries.MENU,
                    IcbmMod.id("tel_missile"),
                    new ExtendedScreenHandlerType<>(chinese.steel.com.menu.TelMissileMenu::new));

    /** Type 1130 放置物品。 */
    public static final Item TYPE1130_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("type_1130"),
            new Type1130Item(new Item.Properties().stacksTo(1)));

    /** 发射车召唤物品。 */
    public static final Item TEL_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("icbm_tel"),
            new TelSpawnItem(new Item.Properties().stacksTo(1)));

    /** M1A2 坦克召唤物品。 */
    public static final Item M1A2_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("m1a2"),
            new M1A2SpawnItem(new Item.Properties().stacksTo(1)));

    /** AH-64 召唤物品。 */
    public static final Item AH64_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("ah64"),
            new AircraftSpawnItem(new Item.Properties().stacksTo(1), AH64,
                    (type, level) -> type.create(level),
                    List.of("右键方块放置，右键载具上车",
                            "W 前进（定高）  S 减速  A/D 尾桨转向",
                            "Space 上升  左 Ctrl 下降（松杆自动定高悬停）",
                            "左键 机炮点射  右键 火箭齐射  Shift 下车")));

    /** MH-60M 召唤物品。 */
    public static final Item MH60_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("mh60m"),
            new AircraftSpawnItem(new Item.Properties().stacksTo(1), MH60,
                    (type, level) -> type.create(level),
                    List.of("右键方块放置，右键载具上车（12 座，Tab 换座）",
                            "W 前进（定高）  S 减速  A/D 尾桨转向",
                            "Space 上升  左 Ctrl 下降（松杆自动定高悬停）",
                            "U / Y 左右舱门  I / P 左右舷索降  K 悬停定高",
                            "Shift 下车")));

    /** B-2 召唤物品。 */
    public static final Item B2_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("b2"),
            new AircraftSpawnItem(new Item.Properties().stacksTo(1), B2,
                    (type, level) -> type.create(level),
                    List.of("右键方块放置 · 右键机体 上机",
                            "W/S 油门  A/D 方向舵",
                            "Space 拉杆爬升  左 Ctrl 俯冲",
                            "蹲下 + 右键机体 打开弹舱挂载",
                            "R 起落架  H 弹舱  左键 投弹  右键 连投",
                            "驾驶时强制第三人称（不支持第一人称）")));

    /** J-20 召唤物品。 */
    public static final Item J20_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("j20"),
            new AircraftSpawnItem(new Item.Properties().stacksTo(1), J20,
                    (type, level) -> type.create(level),
                    List.of("右键方块放置 · 右键机体 上机（架构对齐主包）",
                            "S 拉杆抬头  W 推杆低头  A/D 副翼滚转（地面为前轮转向）",
                            "空格 油门+加力  G 减速刹车",
                            "R 起落架  滑跑加速后 S 抬轮离地",
                            "左键 AIM-9 格斗弹  右键 AIM-120 中距弹",
                            "蹲下+右键机体 打开弹药舱（手动装填导弹）",
                            "Shift 下机")));

    /** F-14 召唤物品。 */
    public static final Item F14_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("f14"),
            new AircraftSpawnItem(new Item.Properties().stacksTo(1), F14,
                    (type, level) -> type.create(level),
                    List.of("右键方块放置 · 右键机体 上机",
                            "W/S 低头/抬头  A/D 坡度指令（地面为前轮转向）",
                            "空格 油门+加力  X 减速板  R 起落架",
                            "Z 收翼（后掠增大）  C 展翼（后掠减小）",
                            "左键 AIM-9  右键 AIM-54  蹲下+右键 打开弹药舱")));

    /** F-22 召唤物品。 */
    public static final Item F22_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("f22"),
            new AircraftSpawnItem(new Item.Properties().stacksTo(1), F22,
                    (type, level) -> type.create(level),
                    List.of("右键方块放置 · 右键机体 上机",
                            "S 拉杆抬头  W 推杆低头  A/D 副翼滚转（地面为前轮转向）",
                            "空格 油门+加力  G 减速刹车",
                            "R 起落架  滑跑加速后 S 抬轮离地",
                            "左键 AIM-9（侧舱）  右键 AIM-120（主舱）",
                            "武器舱门自动开合：发射后自动关闭，减少雷达反射",
                            "蹲下+右键机体 打开弹药舱（手动装填导弹）",
                            "Shift 下机")));

    /**
     * 降落伞（应急装备）。
     *
     * 装入 J-20 / F-14 的弹药舱最后一格，或直接放在玩家背包里；空中跳机（Shift）时自动开伞并缓慢降落，开伞不消耗物品。
     */
    public static final Item PARACHUTE_ITEM = Registry.register(
            BuiltInRegistries.ITEM,
            IcbmMod.id("parachute"),
            new ParachuteItem(new Item.Properties().stacksTo(1)));

    // ---- 合成链中间件（详见 docs/合成与制作链路设计.md）----
    // 设计约束：原版有序配方每格只吃 1 个物品，批量材料由这些中间件承载；
    // 全部为普通 Item，不写自定义类，保证服务端/客户端行为一致。

    /** 钢锭：高炉 1 铁锭 → 1 钢锭。 */
    public static final Item STEEL_INGOT = registerPart("steel_ingot", 64);
    /** 钢板：2 钢锭 → 1 钢板。 */
    public static final Item STEEL_PLATE = registerPart("steel_plate", 64);
    /** 钢结构框架：4 钢板 + 1 钢锭。 */
    public static final Item STEEL_FRAME = registerPart("steel_frame", 16);
    /** 钛合金配料：钢锭 + 下界合金碎片 + 石英，高炉前的混合料。 */
    public static final Item TITANIUM_MIX = registerPart("titanium_mix", 64);
    /** 钛合金锭：钛合金配料经高炉二次熔炼。 */
    public static final Item TITANIUM_ALLOY = registerPart("titanium_alloy", 64);
    /** 复合装甲板：钛合金 + 钢板 + 蜜脾热压。 */
    public static final Item COMPOSITE_PANEL = registerPart("composite_panel", 16);
    /** 雷达吸波涂层：幻翼膜 + 木炭 + 黑色染料 + 粘液球。 */
    public static final Item RAM_COATING = registerPart("ram_coating", 16);
    /** 航电电路板：铜 + 金 + 红石 + 石英。 */
    public static final Item CIRCUIT_BOARD = registerPart("circuit_board", 64);
    /** 伺服电机：舵机、作动筒、炮塔随动。 */
    public static final Item SERVO_MOTOR = registerPart("servo_motor", 16);
    /** 机载雷达组件：火控雷达与主动雷达引头。 */
    public static final Item RADAR_MODULE = registerPart("radar_module", 8);
    /** 涡扇发动机：所有喷气机与发射车的动力包。 */
    public static final Item JET_ENGINE = registerPart("jet_engine", 4);
    /** 固体火箭发动机：导弹主推进。 */
    public static final Item ROCKET_MOTOR = registerPart("rocket_motor", 16);
    /** 常规战斗部。 */
    public static final Item WARHEAD_CONVENTIONAL = registerPart("warhead_conventional", 16);
    /** 核战斗部：下界之星为唯一稀有闸门，堆叠 1。 */
    public static final Item WARHEAD_NUCLEAR = registerPart("warhead_nuclear", 1);
    /** 轻型机体套件：AH-64 / F-14 的机体总成。 */
    public static final Item AIRFRAME_KIT_LIGHT = registerPart("airframe_kit_light", 4);
    /** 重型机体套件：J-20 / B-2 的大型隐身机体。 */
    public static final Item AIRFRAME_KIT_HEAVY = registerPart("airframe_kit_heavy", 2);
    /** 发射车底盘：TEL 与 1130 共用。 */
    public static final Item LAUNCH_CHASSIS = registerPart("launch_chassis", 2);
    /** 旋翼总成：AH-64 主旋翼 + 尾桨 + 传动。 */
    public static final Item ROTOR_ASSEMBLY = registerPart("rotor_assembly", 4);
    /** 可变后掠翼总成：F-14 翼盒 + 铰链 + 襟翼。 */
    public static final Item SWING_WING_ASSEMBLY = registerPart("swing_wing_assembly", 4);
    /** 十一管转管炮总成：1130 炮管束 + 供弹机。 */
    public static final Item GATLING_ASSEMBLY = registerPart("gatling_assembly", 4);
    /** 导弹总装段：ICBM / 法塔赫共用弹体段。 */
    public static final Item MISSILE_BUS = registerPart("missile_bus", 4);

    // ---- 自定义发射音效（assets/<modid>/sounds/fire_1.ogg / fire_2.ogg）---- / 首发出筒音效。*/
    public static final SoundEvent TEL_LAUNCH_1 = registerSound("fire_1");
    /** 第二发出筒音效。 */
    public static final SoundEvent TEL_LAUNCH_2 = registerSound("fire_2");

    // ---- 雷达 / RWR 告警（assets/<modid>/sounds/warn/）----

    /**
     * 本机火控锁定确认（一次性）。
     *
     * 由 {@code MissileSeek} 在"视线锥内持续 1 s"达成时播放，随后接 {@link #RADAR_LOCK_HOLD} 循环音，两段参数刻意对齐（1300 Hz + 颤音），接上时听不出接缝。
     */
    public static final SoundEvent RADAR_LOCK = registerSound("warn/radar/radar_lock");

    /** 锁定保持（循环）：音调稳住 = 锁还在；脱离跟踪门即停。 */
    public static final SoundEvent RADAR_LOCK_HOLD =
            registerSound("warn/radar/radar_lock_hold");

    /**
     * 威胁解除（一次性）。
     *
     * 由 {@code RwrModel} 在"全部照射中断满 {@code RwrTracker.CLEAR_DWELL}" 后播放一次。软起音、峰值比告警低 4 dB：降级提示不该和告警一样抓注意力。
     */
    public static final SoundEvent RWR_CLEAR = registerSound("warn/rwr/rwr_clear");

    // ---- RWR 威胁分级音（F-14 实机录音，机型无关）----
    //
    // 四段都是循环件：等级持续期间反复播放，等级变化时由 RwrToneController 换文件。
    // 之所以不做成"每 tick 触发一次的单发"，是因为真实 RWR 的节奏（哔声间隔、
    // 颤音周期）就录在素材里，循环播放即可原样复现，不需要运行时定时器。

    /** L1 搜索照射：460 Hz 单短哔 + 静音，0.75 s 循环。 */
    public static final SoundEvent RWR_SEARCH = registerSound("warn/rwr/rwr_search");
    /** L2 被跟踪：580→480 Hz 下行双音，0.57 s 循环。 */
    public static final SoundEvent RWR_TRACK = registerSound("warn/rwr/rwr_track");
    /** L3 被锁定：375/575 Hz 双音颤音，2.78 s 循环。 */
    public static final SoundEvent RWR_LOCK = registerSound("warn/rwr/rwr_lock");
    /** L4 导弹来袭：100/550 Hz 快速交替，1.53 s 循环。 */
    public static final SoundEvent RWR_LAUNCH = registerSound("warn/rwr/rwr_launch");

    // ---- 机载语音告警（assets/<modid>/sounds/warn/aircraft/voice/）----
    //
    // 19 段「座舱电台」人声，全部是原创合成（TTS + 300-3500 Hz 带通 / tanh 饱和 /
    // 10-bit 量化 / 梳状喇叭共鸣），不含任何第三方游戏音频素材。
    //
    // 与雷达、RWR 的纯音告警分工不同：纯音回答「有没有威胁」，人声回答
    // 「是什么威胁」。两者可以同时响，纯音是节奏信息，人声是语义信息。
    //
    // 目录刻意下沉一级到 voice/：warn/aircraft/ 下已有一个 stall.ogg（0.6 s 提示音，
    // 谱平坦度 0.12，不是人声），同名会互相覆盖，且语义上一个是音调一个是播报。
    //
    // 电平：全套按门控 RMS 对齐到 -13.5 dBFS（相互差 <= 1.2 dB），真峰值 <= -0.7 dBFS，
    // 所以不需要在 playSound 里逐条补偿音量，混音时不会一条盖过另一条。

    /** GPWS「拉起」：{@code AircraftHud} 的 PULL UP 闪烁与其同源触发，2.51 s。 */
    public static final SoundEvent AIRCRAFT_PULL_UP =
            registerSound("warn/aircraft/voice/pull_up");
    /** GPWS「地形」：近地告警，2.53 s。 */
    public static final SoundEvent AIRCRAFT_TERRAIN =
            registerSound("warn/aircraft/voice/terrain");
    /** 失速播报。注意与 {@code warn/aircraft/stall.ogg}（纯音）不是同一件东西。 */
    public static final SoundEvent AIRCRAFT_STALL =
            registerSound("warn/aircraft/voice/stall");
    /** 导弹发射告警（被锁定后听到发射）：与 RWR L4 纯音叠加使用。 */
    public static final SoundEvent AIRCRAFT_MISSILE =
            registerSound("warn/aircraft/voice/missile");
    /** 本机被雷达锁定（人声版，区别于 {@link #RADAR_LOCK} 的纯音）。 */
    public static final SoundEvent AIRCRAFT_LOCK =
            registerSound("warn/aircraft/voice/radar_lock");
    /** 发动机起火。 */
    public static final SoundEvent AIRCRAFT_FIRE =
            registerSound("warn/aircraft/voice/fire");
    /** 超速（襟翼/结构超速）。 */
    public static final SoundEvent AIRCRAFT_OVERSPEED =
            registerSound("warn/aircraft/voice/overspeed");
    /** 低高度。 */
    public static final SoundEvent AIRCRAFT_ALTITUDE =
            registerSound("warn/aircraft/voice/altitude");
    /** 弹射提示（前置 2 声蜂鸣，比其余紧急告警少一声，留给操作时间）。 */
    public static final SoundEvent AIRCRAFT_EJECT =
            registerSound("warn/aircraft/voice/eject");

    /** 起落架状态播报。 */
    public static final SoundEvent AIRCRAFT_GEAR =
            registerSound("warn/aircraft/voice/gear");
    /** 襟翼状态播报。 */
    public static final SoundEvent AIRCRAFT_FLAPS =
            registerSound("warn/aircraft/voice/flaps");
    /** 弹药耗尽。 */
    public static final SoundEvent AIRCRAFT_AMMO_OUT =
            registerSound("warn/aircraft/voice/ammo_out");
    /** 装填完成。 */
    public static final SoundEvent AIRCRAFT_RELOADING =
            registerSound("warn/aircraft/voice/reloading");
    /** 燃油不足。 */
    public static final SoundEvent AIRCRAFT_FUEL_LOW =
            registerSound("warn/aircraft/voice/fuel_low");
    /** Bingo fuel（返场油量，比 FUEL_LOW 更紧急）。 */
    public static final SoundEvent AIRCRAFT_BINGO =
            registerSound("warn/aircraft/voice/bingo");
    /** 发动机过热。 */
    public static final SoundEvent AIRCRAFT_OVERHEAT =
            registerSound("warn/aircraft/voice/overheat");
    /** 敌机咬尾（六点方向）。 */
    public static final SoundEvent AIRCRAFT_ENEMY_SIX =
            registerSound("warn/aircraft/voice/enemy_six");
    /** 击落确认。 */
    public static final SoundEvent AIRCRAFT_KILL =
            registerSound("warn/aircraft/voice/target_destroyed");
    /** 彩蛋：左翼中弹（战雷梗），不参与任何告警逻辑。 */
    public static final SoundEvent AIRCRAFT_WING_HOLE =
            registerSound("warn/aircraft/voice/wing_hole");

    // ---- 机炮 ----

    /**
     * 机炮连发音（F-14 的 M61 / AH-64 的 M230 共用）。
     *
     * 素材是整段连发（1.167 s），不是单发采样：AH-64 的点射是 12 发 × 2 tick = 1.2 s，F-14 的一次点射是 24 发 × 1 tick = 1.2 s，两者都与素材几乎等长。因此在点射开始时播一次
     * ，而不是每发播一次，后者会让 30 发/秒的采样互相叠加成噪音墙。
     */
    public static final SoundEvent CANNON_FIRE = registerSound("weapon/cannon_fire");

    /**
     * 近防炮（Type-1130）的整段点射声。
     *
     * 1130 是 1 发/tick = 20 发/秒，逐发播会有 20 个采样同时叠加成噪音墙；而它的射速逻辑本来就是「24 发点射 + 16 tick 停顿」，素材长度（1.30 s）与一轮点射（24 tick = 1.2 s）
     * 几乎相等，每轮播一次即可。
     */
    public static final SoundEvent CIWS_FIRE = registerSound("weapon/ciws_fire");

    /**
     * AH-64 旋翼循环音。
     *
     * 由 {@code HeliRotorSound} 以 {@code TickableSoundInstance} 常驻播放，音量与音高随旋翼转速实时变化，不是一次性音效，不要用 playSound 反复触发。
     */
    public static final SoundEvent HELI_ROTOR = registerSound("vehicle/heli_rotor");

    /**
     * J-20 发动机循环音（素材 94 s，整段循环）。
     *
     * 由 {@code J20EngineSound} 以 {@code TickableSoundInstance} 常驻播放：音量与音高随油门/加力实时变化。不要用 {@code playSound} 反复触发，94 s 的素材每次重播都会从素材的
     * 任意相位重新开始，叠起来就是一团相位噪声。
     */
    public static final SoundEvent J20_ENGINE = registerSound("vehicle/j20_engine");

    /**
     * 所有飞机导弹的发射声（PL-10 / PL-15 / AIM-9 / AIM-54 共用）。
     *
     * 在 {@code AircraftMissileEntity} 的服务端构造里播一次，那是唯一知道「真的生成了一枚弹」的地方；放在各机型的 {@code spawnMissile} 里就必须改 J-20 与 F-14 两处，加机型必
     * 漏。
     */
    public static final SoundEvent MISSILE_SHOT = registerSound("weapon/missile_shot");

    // ---------------------------------------------------------------- 坦克音频
    //
    // 规格表：chinese.steel.com.audio.TankAudioSpec（循环方式 / 触发 / 音量层级 / 衰减）。
    // 客户端播放器：chinese.steel.com.client.sound.tank.TankAudioDirector。
    // 这里的字符串必须与 sounds.json 的键、assets 下的 ogg 路径逐字一致；
    // `TankAudioTuning.ALL` 与 sounds.json 的对齐由 tools/tank_audio_probe.py 校验。

    /** 坦克燃气轮机怠速（6 s 循环）：有驾驶员 + 有油时常驻。 */
    public static final SoundEvent TANK_ENGINE_IDLE = registerSound("tank/engine_idle", 24.0F);
    /** 坦克燃气轮机加速层（6 s 循环）：与怠速层交叉淡化。 */
    public static final SoundEvent TANK_ENGINE_REV = registerSound("tank/engine_rev", 24.0F);
    /** 履带行驶（3 s 循环，7.33 Hz 节拍）。 */
    public static final SoundEvent TANK_TRACK_ROLL = registerSound("tank/track_roll", 20.0F);
    /** 炮塔电液伺服（3 s 循环）：仅在回转/俯仰时出声。 */
    public static final SoundEvent TANK_TURRET_SLEW = registerSound("tank/turret_slew", 12.0F);
    /** 120 mm 主炮开火（服务端一次性）。 */
    public static final SoundEvent TANK_CANNON_FIRE = registerSound("tank/cannon_fire", 168.0F);
    /** 命中爆炸（服务端一次性，命中点起播）。 */
    public static final SoundEvent TANK_IMPACT_EXPLODE =
            registerSound("tank/impact_explode", 104.0F);
    /** 刹车抱死 + 液压泄压（服务端一次性）。 */
    public static final SoundEvent TANK_BRAKE = registerSound("tank/brake_stop", 26.4F);
    /** 发动机启动（服务端一次性）。 */
    public static final SoundEvent TANK_ENGINE_START = registerSound("tank/engine_start", 28.0F);
    /** 发动机关闭（服务端一次性）。 */
    public static final SoundEvent TANK_ENGINE_STOP = registerSound("tank/engine_stop", 28.0F);

    // ---------------------------------------------------------------- 创造模式物品栏

    /**
     * 本扩展包的专属创造栏（与主包的 {@code chinese-steel:main} 各占一页）。
     *
     * 原先物品是挂进原版「战斗用品」页的，和原版剑/弓/盾混在一起，载具与弹药也难找；现在独立成页，按「载具 → 弹药」的使用顺序排列。图标用 J-20 物品自身的模型，不额外造 tab_icon
     * 物品。
     */
    public static final ResourceKey<CreativeModeTab> TAB_KEY =
            ResourceKey.create(Registries.CREATIVE_MODE_TAB, IcbmMod.id("main"));

    /** 合成链中间件：统一注册为普通物品，堆叠数由配方规模决定。 */
    private static Item registerPart(String name, int stackSize) {
        return Registry.register(BuiltInRegistries.ITEM, IcbmMod.id(name),
                new Item(new Item.Properties().stacksTo(stackSize)));
    }

    private static SoundEvent registerSound(String name) {
        ResourceLocation id = IcbmMod.id(name);
        return Registry.register(BuiltInRegistries.SOUND_EVENT, id,
                SoundEvent.createVariableRangeEvent(id));
    }

    /**
     * 固定广播半径的音效注册。
     *
     * 反查 1.20.1 字节码：{@code SoundEvent.getRange(volume)} 对 variable-range 事件返回
     *
     *   volume > 1.0F ? 16.0F * volume : 16.0F
     *
     * 这个值被 {@code ServerLevel.playSound} 用来决定把包发给多远内的玩家。炮声的 volume 是 3.0 ⇒ 广播半径只有 48 格，而客户端按 {@code attenuation_distance=56} 算出来的
     * 可听半径是 168 格，56~168 格之间的玩家根本收不到那个包，听不到炮声。
     *
     * 把 volume 抬到 10.5 去凑 168 格会同时把近场增益抬到 10.5 倍（削顶爆音）。正确做法是用 {@link SoundEvent#createFixedRangeEvent}：广播半径与音量解耦，距离按标称值走、音
     * 量按层级走。
     * @param name 音效 id（与 sounds.json 的键一致）
     * @param range 广播半径（格）。这个数才是"服务端愿意发给多远"，客户端的 衰减仍由 sounds.json 的 {@code attenuation_distance} 决定， 两者必须一起看（见 {@code audio/TankAudioSpec}）。
     */
    private static SoundEvent registerSound(String name, float range) {
        ResourceLocation id = IcbmMod.id(name);
        return Registry.register(BuiltInRegistries.SOUND_EVENT, id,
                SoundEvent.createFixedRangeEvent(id, range));
    }

    public static void register() {
        // 方块 / 方块实体：必须在创造栏 lambda 执行前完成注册
        ModBlocks.register();
        ModItems.register();
        ModBlockEntities.register();
        ModMenus.register();
        // 创造模式物品栏：独立页面，载具在前、弹药在后（与发射/装填的操作顺序一致）。
        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, TAB_KEY,
                FabricItemGroup.builder()
                        .title(Component.translatable(
                                "itemGroup.chinas-heavy-duty-steel-vehicles"))
                        .icon(() -> new ItemStack(J20_ITEM))
                        .displayItems((params, output) -> {
                            // 矿物 / 功能方块 / 能源
                            output.accept(ModBlocks.TITANIUM_ORE);
                            output.accept(ModBlocks.DEEPSLATE_TITANIUM_ORE);
                            output.accept(ModBlocks.TUNGSTEN_ORE);
                            output.accept(ModBlocks.DEEPSLATE_TUNGSTEN_ORE);
                            output.accept(ModItems.RAW_TITANIUM);
                            output.accept(ModItems.RAW_TUNGSTEN);
                            output.accept(ModItems.TUNGSTEN_INGOT);
                            output.accept(ModBlocks.POWER_SUPPLY);
                            output.accept(ModBlocks.REFINERY);
                            output.accept(ModBlocks.RAM_MK49);
                            output.accept(ModItems.FUEL_CANISTER);
                            output.accept(ModItems.POWER_CELL);
                            output.accept(ModItems.RAM_MISSILE);
                            // 材料 / 零部件（合成链在前，与配方书顺序一致）
                            output.accept(STEEL_INGOT);
                            output.accept(STEEL_PLATE);
                            output.accept(STEEL_FRAME);
                            output.accept(TITANIUM_MIX);
                            output.accept(TITANIUM_ALLOY);
                            output.accept(COMPOSITE_PANEL);
                            output.accept(RAM_COATING);
                            output.accept(CIRCUIT_BOARD);
                            output.accept(SERVO_MOTOR);
                            output.accept(RADAR_MODULE);
                            output.accept(JET_ENGINE);
                            output.accept(ROCKET_MOTOR);
                            output.accept(WARHEAD_CONVENTIONAL);
                            output.accept(WARHEAD_NUCLEAR);
                            output.accept(AIRFRAME_KIT_LIGHT);
                            output.accept(AIRFRAME_KIT_HEAVY);
                            output.accept(LAUNCH_CHASSIS);
                            output.accept(ROTOR_ASSEMBLY);
                            output.accept(SWING_WING_ASSEMBLY);
                            output.accept(GATLING_ASSEMBLY);
                            output.accept(MISSILE_BUS);
                            // 载具
                            output.accept(TEL_ITEM);
                            output.accept(M1A2_ITEM);
                            output.accept(TYPE1130_ITEM);
                            output.accept(AH64_ITEM);
                            output.accept(MH60_ITEM);
                            output.accept(B2_ITEM);
                            output.accept(J20_ITEM);
                            output.accept(F14_ITEM);
                            output.accept(F22_ITEM);
                            output.accept(PARACHUTE_ITEM);
                            // 弹药 / 挂载
                            output.accept(CANNON_AMMO_ITEM);
                            output.accept(TANK_SHELL_ITEM);
                            output.accept(TANK_MG_BELT_ITEM);
                            output.accept(AIM9_ITEM);
                            output.accept(AIM120_ITEM);
                            output.accept(PL10_ITEM);
                            output.accept(PL11_ITEM);
                            output.accept(PL12_ITEM);
                            output.accept(PL15_ITEM);
                            output.accept(MISSILE_ICBM_ITEM);
                            output.accept(MISSILE_FATTAH_ITEM);
                            output.accept(GBU57_ITEM);
                            output.accept(NUKEBOMB_ITEM);
                        })
                        .build());
        IcbmMod.LOGGER.info(
                "[IcbmRegistry] 已注册 {} / {} / {} / item {}",
                IcbmMod.id("icbm_tel"),
                IcbmMod.id("icbm_missile"),
                IcbmMod.id("icbm_booster"),
                IcbmMod.id("icbm_tel"));
        IcbmMod.LOGGER.info("[IcbmRegistry] 已注册 {}", IcbmMod.id("type_1130"));
        IcbmMod.LOGGER.info("[IcbmRegistry] 已注册航空器 {} / {} / {} 与弹药 {} / {} / {}",
                IcbmMod.id("ah64"), IcbmMod.id("b2"), IcbmMod.id("j20"),
                IcbmMod.id("aircraft_rocket"), IcbmMod.id("gravity_bomb"),
                IcbmMod.id("aircraft_missile"));
    }

    private IcbmRegistry() {
    }
}
