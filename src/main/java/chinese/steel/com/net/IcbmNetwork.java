package chinese.steel.com.net;

import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.ParkableVehicle;
import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.Mh60Entity;
import chinese.steel.com.entity.TelLauncherEntity;
import chinese.steel.com.entity.flight.AircraftDismount;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;

/**
 * 网络通道注册与工具方法。
 *
 * 客户端 → 服务端两条：{@link TelControlPayload}（发射车）与 {@link AircraftControlPayload}（航空器）；服务端 → 客户端一条 {@link IcbmEventPayload}。不使用旧式
 * ResourceLocation 通道。
 */
public final class IcbmNetwork {

    /** 事件广播半径（方块）。核爆闪光/烟云在 512 格外已不可辨认，超出不发送。 */
    private static final double EVENT_RANGE = 512.0D;

    /** 机炮曳光广播半径（方块）：与 {@code F14GunBulletEntity} 的 256 格渲染半径一致。 */
    private static final double GUN_TRACER_RANGE = 256.0D;

    public static void registerServer() {
        ServerPlayNetworking.registerGlobalReceiver(TelControlPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    // 安全校验：必须是这台车的当前驾驶员，防止远程操纵别人的车
                    if (e instanceof TelLauncherEntity tel
                            && tel.isAlive()
                            && tel.getControllingPassenger() == player) {
                        tel.applyControl(payload.throttle(), payload.steer(),
                                payload.action(), payload.tx(), payload.ty(), payload.tz(),
                                payload.autoHeight());
                    }
                });

        // ---- M1A2 坦克操控：只接受驾驶员本人（物理 / 炮塔 / 装填全部服务端权威）----
        ServerPlayNetworking.registerGlobalReceiver(M1A2ControlPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e instanceof chinese.steel.com.entity.tank.M1A2Entity tank
                            && tank.isAlive()
                            && tank.getControllingPassenger() == player) {
                        tank.applyControl(payload);
                    }
                });

        // ---- 主动隐身开关：只接受驾驶员本人（服务端再做能量/冷却校验）----
        ServerPlayNetworking.registerGlobalReceiver(StealthTogglePayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e instanceof J20Entity jet
                            && jet.isAlive()
                            && jet.getControllingPassenger() == player) {
                        jet.requestStealthToggle();
                    } else if (e instanceof chinese.steel.com.entity.F22Entity raptor
                            && raptor.isAlive()
                            && raptor.getControllingPassenger() == player) {
                        raptor.requestStealthToggle();
                    }
                });

        // ---- 机载雷达频段切换：同样只接受驾驶员本人 ----
        ServerPlayNetworking.registerGlobalReceiver(RadarBandTogglePayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e instanceof J20Entity jet
                            && jet.isAlive()
                            && jet.getControllingPassenger() == player) {
                        jet.requestRadarBandToggle();
                    } else if (e instanceof chinese.steel.com.entity.F22Entity raptor
                            && raptor.isAlive()
                            && raptor.getControllingPassenger() == player) {
                        raptor.requestRadarBandToggle();
                    }
                });

        // ---- 换座：只接受机上乘员本人（座位/冷却/飞行状态由实体判定）----
        // AH-64 与 F-14 共用同一报文：都是「机上滚轮切驾驶位 / 副驾驶位」。
        ServerPlayNetworking.registerGlobalReceiver(SeatSwitchPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e instanceof Ah64Entity heli && heli.isAlive()
                            && heli.hasPassenger(player)) {
                        heli.requestSeatSwitch(player);
                    } else if (e instanceof chinese.steel.com.entity.F14Entity tomcat
                            && tomcat.isAlive() && tomcat.hasPassenger(player)) {
                        tomcat.requestSeatSwitch(player);
                    }
                });

        // ---- MH-60M 准星指向入座：机体比碰撞箱长，客户端按整机包围盒投射线后请求上机 ----
        // 服务端在 boardFromClient 里重新投射线并做方块遮挡校验，座位由实体按同一条视线判定。
        ServerPlayNetworking.registerGlobalReceiver(Mh60BoardPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e instanceof Mh60Entity heli && !heli.isRemoved() && heli.isAlive()) {
                        heli.boardFromClient(player);
                    }
                });

        // ---- 飞机离机意图（所有机型共用）：落点/速度由服务端权威计算 ----
        ServerPlayNetworking.registerGlobalReceiver(DismountIntentPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e == null || !e.isAlive() || player.getVehicle() != e
                            || !AircraftDismount.isSupported(e)) {
                        return;
                    }
                    // 末态必须就在玩家附近：防旧包回放，也容忍弱网 1~2 tick 的滞后。
                    if (player.distanceToSqr(payload.x(), payload.y(), payload.z()) > 1024.0D
                            || e.distanceToSqr(payload.x(), payload.y(), payload.z()) > 4096.0D) {
                        return;
                    }
                    AircraftDismount.dismount(e, player,
                            new Vec3(payload.x(), payload.y(), payload.z()),
                            new Vec3(payload.vx(), payload.vy(), payload.vz()),
                            new Quaternionf(payload.qx(), payload.qy(), payload.qz(), payload.qw()),
                            payload.eject());
                });

        // ---- 装填窗口：放入 / 取出导弹 ----
        // 服务端复核「8 格内」与「物品确实是 MissileItem」，客户端只报槽位号。
        ServerPlayNetworking.registerGlobalReceiver(TelMissileSlotPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.telId());
                    if (!(e instanceof TelLauncherEntity tel) || !tel.isAlive()) {
                        return;
                    }
                    if (player.distanceToSqr(tel) > 64.0D) {
                        return;
                    }
                    if (payload.action() == TelMissileSlotPayload.ACTION_INSERT) {
                        tel.insertMissile(player, payload.invSlot());
                    } else if (payload.action() == TelMissileSlotPayload.ACTION_EJECT) {
                        tel.ejectMissile(player, payload.slot());
                    } else if (payload.action() == TelMissileSlotPayload.ACTION_SELECT) {
                        tel.selectSlot(player, payload.slot());
                    }
                });

        // ---- 车内开弹位装填菜单 ----
        // 驾驶员右键不到车体：客户端只发「打开意图」，服务端校验驾驶员/8 格内后
        // 走与 J-20 弹药舱相同的 openMenu 管线。
        ServerPlayNetworking.registerGlobalReceiver(TelAmmoOpenRequestPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.telId());
                    if (e instanceof TelLauncherEntity tel && tel.isAlive()
                            && (tel.getControllingPassenger() == player
                            || player.distanceToSqr(tel) <= 64.0D)) {
                        player.openMenu(new chinese.steel.com.menu.TelMissileMenu.Provider(tel));
                    }
                });

        // ---- 坦克弹药架：只接受驾驶员本人（站在车外不能远程开别人的弹药架）----
        ServerPlayNetworking.registerGlobalReceiver(TankAmmoOpenRequestPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.tankId());
                    if (e instanceof chinese.steel.com.entity.tank.M1A2Entity tank
                            && tank.isAlive()
                            && tank.getControllingPassenger() == player) {
                        player.openMenu(
                                new chinese.steel.com.menu.TankAmmoMenu.Provider(tank));
                    }
                });

        // ---- 打击范围刷新（打开打击地图时请求一次）----
        // 只回给这台车的驾驶员：范围数据本质是「服务器上谁在哪儿」，不该被旁观者拉取。
        ServerPlayNetworking.registerGlobalReceiver(TelStrikeAreaRequestPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.telId());
                    if (e instanceof TelLauncherEntity tel
                            && tel.isAlive()
                            && tel.getControllingPassenger() == player) {
                        ServerPlayNetworking.send(player, tel.buildStrikeArea());
                    }
                });

        // B-2 挂载界面选弹：只接受「站在机体 8 格内」的玩家
        ServerPlayNetworking.registerGlobalReceiver(B2LoadoutSelectPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e instanceof B2BomberEntity bomber && bomber.isAlive()
                            && player.distanceToSqr(bomber) < 64.0D) {
                        bomber.setBombType(payload.bombType());
                    }
                });

        // B-2 地勤补给：服务端校验距离与「停在地面」，客户端界面只是入口
        ServerPlayNetworking.registerGlobalReceiver(B2LoadoutRefillPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e instanceof B2BomberEntity bomber && bomber.isAlive()
                            && player.distanceToSqr(bomber) < 64.0D) {
                        bomber.refillAmmo();
                    }
                });

        // J-20 挂载界面选弹：站在机体 8 格内 + 机体在地面（换装是地勤动作，
        // 空中切换等于无限弹药），通过后才写入格斗弹 / 中距弹型号
        ServerPlayNetworking.registerGlobalReceiver(J20LoadoutSelectPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e instanceof J20Entity jet && jet.isAlive()
                            && player.distanceToSqr(jet) < 64.0D && jet.onGround()) {
                        jet.setSramModel(payload.sramModel());
                        jet.setAamModel(payload.aamModel());
                    } else if (e instanceof chinese.steel.com.entity.F22Entity raptor
                            && raptor.isAlive()
                            && player.distanceToSqr(raptor) < 64.0D && raptor.onGround()) {
                        raptor.setSramModel(payload.sramModel());
                        raptor.setAamModel(payload.aamModel());
                    }
                });

        // J-20 地勤补给（补弹 + 机体维修）：同 B-2，只校验距离；地面校验在
        // refillAmmo() 内部做（无人物理的停机判定与有人驾驶不同）
        ServerPlayNetworking.registerGlobalReceiver(J20LoadoutRefillPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e instanceof J20Entity jet && jet.isAlive()
                            && player.distanceToSqr(jet) < 64.0D) {
                        jet.refillAmmo();
                    } else if (e instanceof chinese.steel.com.entity.F22Entity raptor
                            && raptor.isAlive()
                            && player.distanceToSqr(raptor) < 64.0D) {
                        raptor.refillAmmo();
                    }
                });

        // ---- 1130 近防炮：模式切换（登炮操作 / 停机）----
        // 距离复核 8 格；登炮前置（无人骑乘/未损毁）在 boardFromClient 里，
        // 停机不能把正在操作的玩家踢下来（shutdown 内判定）。
        ServerPlayNetworking.registerGlobalReceiver(CiwsModePayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (!(e instanceof chinese.steel.com.entity.Type1130Entity turret)
                            || !turret.isAlive()
                            || player.distanceToSqr(turret) > 64.0D) {
                        return;
                    }
                    if (payload.mode() == chinese.steel.com.entity.Type1130Entity.MODE_MANUAL) {
                        turret.boardFromClient((ServerPlayer) player);
                    } else if (payload.mode() == chinese.steel.com.entity.Type1130Entity.MODE_IDLE) {
                        turret.shutdown(player);
                    }
                });

        // ---- 1130 近防炮：保存自动配置并启用 ----
        // 8 格内 + 无人骑乘（配置是地勤动作，操作员在炮上时不许改）；
        // mask == 0 的包直接丢弃：自动模式必须至少选一类目标才能工作。
        ServerPlayNetworking.registerGlobalReceiver(CiwsAutoConfigPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e instanceof chinese.steel.com.entity.Type1130Entity turret
                            && turret.isAlive()
                            && player.distanceToSqr(turret) <= 64.0D
                            && turret.getFirstPassenger() == null
                            && payload.mask() != 0) {
                        turret.applyAutoConfig(payload.mask(), payload.range());
                    }
                });

        // ---- 1130 近防炮：手动操控（骑乘操作员逐 tick 上报视角/扳机）----
        // 只接受当前操作员本人；模式与扳机时效（4 tick 超时）由实体侧维持。
        ServerPlayNetworking.registerGlobalReceiver(CiwsManualControlPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e instanceof chinese.steel.com.entity.Type1130Entity turret
                            && turret.isAlive()
                            && turret.mode() == chinese.steel.com.entity.Type1130Entity.MODE_MANUAL
                            && turret.getFirstPassenger() == player) {
                        turret.applyManualControl(payload.yaw(), payload.pitch(),
                                payload.fire());
                    }
                });

        ServerPlayNetworking.registerGlobalReceiver(AircraftControlPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e instanceof AbstractAircraftEntity aircraft
                            && aircraft.isAlive()
                            && aircraft.getControllingPassenger() == player) {
                        aircraft.applyControl(payload.throttle(), payload.steer(),
                                payload.collective(), payload.action(),
                                payload.aimYaw(), payload.aimPitch());
                    } else if (e instanceof Ah64Entity heli && heli.isAlive()
                            && heli.isGunner(player)) {
                        // 武器官：只接受瞄准与开火，飞行输入一律丢弃
                        heli.applyGunControl(payload.aimYaw(), payload.aimPitch(),
                                payload.action());
                    }
                });

        // ---- 喷气机飞行输入（J-20 / F-14 共用同一报文：按 entityId 分派）----
        ServerPlayNetworking.registerGlobalReceiver(J20FlightInputPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e instanceof J20Entity jet
                            && jet.isAlive()
                            && jet.getControllingPassenger() == player) {
                        jet.applyClientInput(payload.pitch(), payload.turn(),
                                payload.yaw(), payload.actions(),
                                payload.aimPitch(), payload.aimYaw());
                    } else if (e instanceof chinese.steel.com.entity.F14Entity tomcat
                            && tomcat.isAlive()
                            && tomcat.getControllingPassenger() == player) {
                        tomcat.applyClientInput(payload.pitch(), payload.turn(),
                                payload.yaw(), payload.actions(),
                                payload.aimPitch(), payload.aimYaw());
                    } else if (e instanceof chinese.steel.com.entity.F22Entity raptor
                            && raptor.isAlive()
                            && raptor.getControllingPassenger() == player) {
                        raptor.applyClientInput(payload.pitch(), payload.turn(),
                                payload.yaw(), payload.actions(),
                                payload.aimPitch(), payload.aimYaw());
                    }
                });

        // ---- F-14 副驾驶（RIO）武器动作：只有当前武器操作者能上报 ----
        // 有 RIO 时武器权归后座，驾驶员发来的武器位会在服务端被丢弃。
        ServerPlayNetworking.registerGlobalReceiver(F14WeaponControlPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    if (e instanceof chinese.steel.com.entity.F14Entity tomcat
                            && tomcat.isAlive()
                            && tomcat.operatesWeapons(player)) {
                        tomcat.applyRioInput(payload.actions());
                    }
                });

        // ---- J-20 座舱锁定结果（第一人称导弹锁定交互的产物）----
        ServerPlayNetworking.registerGlobalReceiver(J20SeekPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    // F-14 的锁定属于武器系统：有 RIO 时只认后座，其余机型仍认驾驶员。
                    // 按 SeekLockable 判定，不认具体机型，F-14 与 J-20 共用同一条锁定链路
                    boolean accepted = e instanceof chinese.steel.com.entity.F14Entity tomcat
                            ? tomcat.operatesWeapons(player)
                            : e != null && e.getControllingPassenger() == player;
                    if (e instanceof chinese.steel.com.entity.SeekLockable host
                            && e.isAlive()
                            && accepted) {
                        host.applySeekLock(payload.targetId());
                    }
                });

        // ---- 下机末态同步（驻机）----
        // 离机报文先于 ACT_DISMOUNT 到达：先采纳客户端末态，再执行 stopRiding /
        // placeBeside / 无人物理，机体就从玩家看到的最后一帧继续。
        // 按住 Shift 时客户端会逐 tick 覆盖发送，服务端逐条采纳；旧序号由客户端按 ack 过滤。
        ServerPlayNetworking.registerGlobalReceiver(VehicleParkPayload.TYPE,
                (payload, player, sender) -> {
                    Entity e = player.level().getEntity(payload.entityId());
                    // 这里必须按 ParkableVehicle 判断，不能只认航空器：
                    // 旧实现写成 `instanceof AbstractAircraftEntity`，TEL 的末态包
                    // 在这里被直接 return，连回执都不发，客户端永远等不到 ack，
                    // 服务端则从它落后 1~2 tick 的副本开始无人物理，
                    // 表现就是「下车后车在客户端和服务端各站一个位置」。
                    if (!(e instanceof ParkableVehicle vehicle) || !e.isAlive()) {
                        return;
                    }
                    boolean accepted = vehicle.canAdoptParkFrom(player)
                            // 末态必须就在玩家附近：既是合法性校验，也防止旧报文回放。
                            // 放宽到 32 格：高延迟下最终帧到达前玩家已经从机背往下掉了几格，
                            // 按 8 格会把合法的最终帧误拒，服务端就会冻结超时后自行物理。
                            && player.distanceToSqr(payload.x(), payload.y(), payload.z()) < 1024.0D
                            // 服务端副本本身也应离末态不远（冻结期间它停在最后一次采纳的位置）
                            && e.distanceToSqr(payload.x(), payload.y(), payload.z()) < 4096.0D;
                    if (accepted) {
                        vehicle.adoptParkState(payload.x(), payload.y(), payload.z(),
                                payload.yaw(), payload.pitch(), payload.roll(),
                                payload.vx(), payload.vy(), payload.vz(),
                                payload.finalState());
                    } else if (payload.finalState()) {
                        // 最终帧校验失败（例如玩家已坠落太远）：不要再冻结到超时，
                        // 立即从服务端最后采纳的末态开始无人物理。
                        vehicle.endParkHold();
                    }
                    // 无论采纳与否都回执：客户端据此解除驻机保护（失败时接受服务端真实位置）
                    ServerPlayNetworking.send(player, new VehicleParkAckPayload(
                            e.getId(), payload.seq(), accepted,
                            accepted ? payload.x() : e.getX(),
                            accepted ? payload.y() : e.getY(),
                            accepted ? payload.z() : e.getZ()));
                });
    }

    /** 向附近玩家广播一次性表现事件。 */
    public static void broadcast(ServerLevel level, Vec3 at, byte type, float radius) {
        IcbmEventPayload payload = new IcbmEventPayload(type, at.x, at.y, at.z, radius);
        double r2 = EVENT_RANGE * EVENT_RANGE;
        for (ServerPlayer p : level.players()) {
            if (p.distanceToSqr(at) <= r2) {
                ServerPlayNetworking.send(p, payload);
            }
        }
    }

    /**
     * 向附近玩家广播一发机炮曳光（{@link F14GunFirePayload}）。
     *
     * 半径与机炮的渲染/追踪半径一致（256 格）：更远处的曳光本来也不可见。驾驶员本人不发给：他的客户端已有零延迟的本地预测弹，再收一份就是双份曳光。
     */
    public static void broadcastGunFire(ServerLevel level, Vec3 origin, Vec3 dir,
                                        @Nullable Player except) {
        F14GunFirePayload payload = new F14GunFirePayload(origin.x, origin.y, origin.z,
                dir.x, dir.y, dir.z);
        double r2 = GUN_TRACER_RANGE * GUN_TRACER_RANGE;
        for (ServerPlayer p : level.players()) {
            if (p != except && p.distanceToSqr(origin) <= r2) {
                ServerPlayNetworking.send(p, payload);
            }
        }
    }

    /**
     * 向本维度所有在线玩家广播一次性表现事件。
     *
     * 专供洲际导弹命中：发射点距落点常有几千格，旧的 512 格半径广播会让发射者一个事件包都收不到，看到的就是「状态条走完然后凭空消失」。客户端按距离决定演出等级（近处放蘑菇云、远处
     * 只出命中横幅与远距闷响）。
     */
    public static void broadcastGlobal(ServerLevel level, Vec3 at, byte type, float radius) {
        IcbmEventPayload payload = new IcbmEventPayload(type, at.x, at.y, at.z, radius);
        for (ServerPlayer p : level.players()) {
            ServerPlayNetworking.send(p, payload);
        }
    }

    /**
     * 向本维度所有在线玩家广播一条击杀播报。
     *
     * 播报范围取整个维度而不是附近玩家：击杀信息是服务器内的公共事件，卓越前线也是全服可见；
     * 每包只有两个短字符串，几十人规模下的带宽可以忽略。
     * @param victim 玩家名，或载具实体的翻译键（见 {@link KillFeedPayload}）
     * @param victimIsVehicle {@code true} 时客户端把 {@code victim} 当翻译键本地化
     */
    public static void broadcastKill(ServerLevel level, String killer, String victim,
                                     boolean victimIsVehicle) {
        KillFeedPayload payload = new KillFeedPayload(killer, victim, victimIsVehicle);
        for (ServerPlayer p : level.players()) {
            ServerPlayNetworking.send(p, payload);
        }
    }

    /** 玩家击杀玩家。 */
    public static void broadcastKill(ServerLevel level, String killer, String victim) {
        broadcastKill(level, killer, victim, false);
    }

    private IcbmNetwork() {
    }
}
