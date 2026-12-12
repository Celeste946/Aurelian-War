package chinese.steel.com.entity.flight;

import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.JetCockpit;
import chinese.steel.com.entity.ParachuteEntity;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.DismountHelper;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * <b>飞机离机的服务端权威实现</b>：所有机型（AH-64 / B-2 / J-20 / F-14）共用一条管线。
 *
 * <h2>为什么离机不能只是 {@code stopRiding()}</h2>
 * 在「四元数姿态 + 逐 tick 对账」架构下，离机是一次<b>服务端权威的状态转移</b>：
 * <ol>
 *   <li>先采纳客户端看到的机体末态（位置/速度），让服务端副本从玩家最后一帧继续；</li>
 *   <li>按机体<b>局部 UP 轴</b>（不是世界 {@code Direction.DOWN}）搜索安全落点 ——
 *       倒飞、侧飞、机腹贴地时世界方向会给出完全错误的候选点；</li>
 *   <li>用原版 {@link DismountHelper} 做碰撞/地面/攀爬检查；</li>
 *   <li>全部候选失败时抛到机体上方安全高度，并给短暂无敌帧；</li>
 *   <li>乘客继承机体速度（普通离机衰减 0.55 + 向下分量；弹射沿局部 UP 冲量）；</li>
 *   <li>短暂禁止攀爬，避免乘客落到梯子上被原版「粘住」；</li>
 *   <li>{@code stopRiding()} 由服务端调用，原版会自动广播 set_passengers。</li>
 * </ol>
 *
 * <h2>普通离机与弹射</h2>
 * 两者共用本方法，只有<b>抛射方向/速度和特效</b>不同 —— 不需要维护第二套网络同步。
 */
public final class AircraftDismount {

    /**
     * 离机后的禁攀爬计时（tick）。
     *
     * <p>⛔ 1.20.1 的 {@code Entity} 没有 {@code getPersistentData()}（那是 Forge API），
     * 所以用弱引用表保存，实体被回收时自动清理；客户端/服务端各自一份运行时状态。
     */
    /** 乘客离机后的禁攀爬窗口（tick）。 */
    private static final int NO_CLIMB_TICKS = 20;

    /**
     * 离机后水平速度的衰减窗口（tick）。
     *
     * <p>参考 J-20 的离机效果：速度不被瞬间清零，而是像动画缓动一样平滑衰减，
     * 垂直方向仍由气动/重力自然积分。2 秒内衰减到 15%，之后交给各机型自身的
     * 地面/空气阻力收尾。
     */
    public static final int SPEED_FADE_TICKS = 40;
    /** 衰减终点保留比例（15%）：留一点滑跑/滑翔速度，避免像被“掐停”。 */
    private static final double SPEED_FADE_FLOOR = 0.15D;

    private static final Map<Entity, SpeedFade> SPEED_FADES =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static final class SpeedFade {
        /** 起表时的水平速度（格/tick）；衰减曲线是它的比例，不是当前速度的比例。 */
        final double initialHorizontal;
        int ticksLeft;

        SpeedFade(double initialHorizontal, int ticksLeft) {
            this.initialHorizontal = initialHorizontal;
            this.ticksLeft = ticksLeft;
        }
    }

    /** 开始/重启动画式速度衰减（只作用于水平分量，垂直分量交给物理）。 */
    public static void beginSpeedFade(Entity aircraft, Vec3 velocity) {
        SPEED_FADES.put(aircraft, new SpeedFade(
                Math.hypot(velocity.x, velocity.z), SPEED_FADE_TICKS));
    }

    /**
     * 仅在尚未开始时启动衰减。
     *
     * <p>正常离机已由 {@link #dismount} 用客户端末速度起表；驾驶员离开检测晚一 tick，
     * 不能再用「已经积分过一 tick」的速度覆盖起表点。
     */
    public static void beginSpeedFadeIfAbsent(Entity aircraft, Vec3 velocity) {
        if (!SPEED_FADES.containsKey(aircraft)) {
            beginSpeedFade(aircraft, velocity);
        }
    }

    /** 驾驶员重新上机：立即停止衰减。 */
    public static void clearSpeedFade(Entity aircraft) {
        SPEED_FADES.remove(aircraft);
    }

    /**
     * 每 tick 应用缓动衰减：smoothstep（缓入缓出）把水平速度压向
     * {@code initialHorizontal × 0.15}。
     *
     * <p>⛔ <b>只减速、不加速</b>：旧实现每 tick 直接返回
     * {@code fade.horizontal × scale}，会把已经被地面摩擦/碰撞清零的速度<b>重新写回去</b>
     * —— 飞机着陆后贴着地面继续滑行、撞墙停住又自己“复活”，就是这条公式造成的。
     * 现在以「当前水平速度」为基准按比例压低，且当前速度已经低于目标值时保持原样；
     * 垂直速度完全不动，避免把自然坠落/爬升也一起“抹平”。
     */
    public static Vec3 applySpeedFade(Entity aircraft, Vec3 current) {
        SpeedFade fade = SPEED_FADES.get(aircraft);
        if (fade == null) {
            return current;
        }
        if (fade.ticksLeft <= 0) {
            SPEED_FADES.remove(aircraft);
            return current;
        }
        if (!aircraft.onGround()) {
            // 空中不压速度（2026-12-04 修复「离机瞬间飞机在空中定住 2 秒」）：
            // 这条 smoothstep 缓动是为「地面离机后滑跑缓停」设计的。空中套用时，
            // 离机那一 tick 油门已被 cutThrottle() 归零，水平速度再被强制在
            // SPEED_FADE_TICKS（40 tick = 2 秒）内压到初始值的 15% —— 升力 ∝ v²，
            // 15% 速度只剩约 2% 升力，机体在空中被「刹停」再掉下去，玩家看到的就是
            // 「离机那一瞬间飞机定住约 2 秒」。空中只让气动/阻力自然减速（保留自然
            // 滑翔轨迹），窗口仍按 tick 走完，避免落地后套用一份陈旧起表点。
            if (--fade.ticksLeft <= 0) {
                SPEED_FADES.remove(aircraft);
            }
            return current;
        }
        double t = 1.0D - fade.ticksLeft / (double) SPEED_FADE_TICKS;
        // smoothstep：起步/收尾都平滑，避免第一 tick 速度突然掉一截
        double eased = t * t * (3.0D - 2.0D * t);
        double target = fade.initialHorizontal * (1.0D - (1.0D - SPEED_FADE_FLOOR) * eased);
        fade.ticksLeft--;
        double currentHorizontal = Math.hypot(current.x, current.z);
        if (currentHorizontal <= target || currentHorizontal < 1.0E-4D) {
            return current;
        }
        double k = target / currentHorizontal;
        return new Vec3(current.x * k, current.y, current.z * k);
    }

    /**
     * 服务端：把机体的最终静止位置<b>强制广播</b>给所有追踪中的客户端。
     *
     * <p>着陆停稳后原版只会「有位移才发位置包」，而客户端在离机瞬间可能刚刚
     * 结束本地预测（还有 1~2 帧位置包被丢弃）。只靠原版增量包时，最后这段
     * 微小位移可能永远补不上，旁观者/驾驶员看到的是「停稳前」的坐标。
     * 这里在锁定驻机的瞬间发一条 teleport 包，客户端 `lerpTo` 会把坐标
     * 精确对齐到服务端（1.20.1 的 `Entity.lerpTo` 就是 `setPos + setRot`）。
     */
    public static void forceClientSync(Entity aircraft) {
        if (!(aircraft.level() instanceof ServerLevel sl) || aircraft.isRemoved()) {
            return;
        }
        sl.getChunkSource().broadcast(aircraft, new ClientboundTeleportEntityPacket(aircraft));
    }

    /** 给乘客打上短暂禁攀爬标记（由 {@code LivingEntityMixin} 每 tick 递减）。 */
    public static void markNoClimb(LivingEntity entity, int ticks) {
        if (entity instanceof NoClimbAccess access) {
            access.icbm$setNoClimbTicks(ticks);
        }
    }

    /** 每 tick 递减；由 {@code LivingEntityMixin} 调用。 */
    public static void tickNoClimb(LivingEntity entity) {
        if (entity instanceof NoClimbAccess access) {
            int left = access.icbm$noClimbTicks();
            if (left > 0) {
                access.icbm$setNoClimbTicks(left - 1);
            }
        }
    }

    /** 当前是否处于离机禁攀爬窗口。 */
    public static boolean isNoClimb(LivingEntity entity) {
        return entity instanceof NoClimbAccess access && access.icbm$noClimbTicks() > 0;
    }

    /** 是否为本模组的飞机载具。 */
    public static boolean isSupported(Entity aircraft) {
        return aircraft instanceof AbstractAircraftEntity
                || aircraft instanceof J20Entity
                || aircraft instanceof F14Entity
                || aircraft instanceof F22Entity;
    }

    /**
     * 执行离机（仅服务端）。
     *
     * @param aircraft  飞机
     * @param passenger 要离机的乘客
     * @param reportPos 客户端看到的机体位置（已做距离校验）
     * @param reportVel 客户端看到的机体速度
     * @param eject     true = 弹射（沿机体局部 UP）
     * @return 是否执行了离机
     */
    public static boolean dismount(Entity aircraft, LivingEntity passenger,
                                   Vec3 reportPos, Vec3 reportVel,
                                   Quaternionf reportAttitude, boolean eject) {
        Level level = aircraft.level();
        if (level.isClientSide || passenger.getVehicle() != aircraft || !isSupported(aircraft)) {
            return false;
        }

        // 座位相对机体的刚体偏移（在采纳末态前取，位置无关，只取方向/距离）
        Vec3 seatOffset = passenger.position().subtract(aircraft.position());
        // 只有驾驶员才采纳客户端末态：副驾驶/RIO 不拥有飞机的位置权威，
        // 不能因为自己下机就把机体拉回自己看到的那一帧。
        boolean pilot = passenger == aircraft.getControllingPassenger();
        Vec3 basePos = pilot ? reportPos : aircraft.position();
        Vec3 baseVel = pilot ? reportVel : aircraft.getDeltaMovement();
        if (pilot) {
            if (aircraft instanceof AbstractAircraftEntity air) {
                // AH-64 / B-2 的内部速度存在 velocity 字段：必须走 adoptParkState
                // 才能让无人物理从客户端末速度继续，而不是用旧值。
                air.adoptParkState(basePos.x, basePos.y, basePos.z,
                        air.getYRot(), air.localPitch(), air.localRoll(),
                        baseVel.x, baseVel.y, baseVel.z, false);
            } else if (aircraft instanceof F14Entity tomcat) {
                // 喷气机：连姿态四元数与操纵瞬态一起采纳，防止离机后自己翻筋斗
                tomcat.adoptDismountState(basePos, baseVel, reportAttitude);
            } else if (aircraft instanceof J20Entity jet) {
                jet.adoptDismountState(basePos, baseVel, reportAttitude);
            } else if (aircraft instanceof F22Entity raptor) {
                raptor.adoptDismountState(basePos, baseVel, reportAttitude);
            } else {
                aircraft.setPos(basePos.x, basePos.y, basePos.z);
                aircraft.setDeltaMovement(baseVel);
            }
            beginSpeedFade(aircraft, baseVel);
            // 采纳末态后立刻强同步一次：客户端在「离机冻结 → 停预测 → 服务端
            // 位置包接管」的切换窗口里丢弃了期间的位置包，第一次收包时如果只靠
            // 原版增量包，机体要带着这几 tick 的累积位移跳一次。teleport 包让
            // 已停预测的客户端（含旁观者）在第一帧就精确对齐到无人物理的起点。
            forceClientSync(aircraft);
        }

        Vec3 up = localUp(aircraft);
        Vec3 right = localRight(aircraft);
        Vec3 base = basePos.add(seatOffset);
        Vec3 exit = findExit(aircraft, passenger, base, right, up, basePos);

        Vec3 velocity = eject
                ? baseVel.scale(0.35D).add(up.scale(0.85D))
                : baseVel.scale(0.55D).add(0.0D, -0.08D, 0.0D);

        // 服务端移除骑乘关系：原版随后广播 ClientboundSetPassengersPacket
        passenger.stopRiding();
        if (pilot && aircraft instanceof AbstractAircraftEntity air) {
            // 意图里已经带了最终末态；客户端稍后补发的驻机帧是「离机前」的旧快照，
            // 再采纳会把已经开始的无人物理拽回离机点（空中高速离机表现为向后瞬移）。
            air.invalidateParkReports();
        }
        passenger.teleportTo(exit.x, exit.y, exit.z);
        passenger.setDeltaMovement(velocity);
        passenger.hurtMarked = true;
        // 离机无敌帧：普通 1 s / 弹射 2 s
        passenger.invulnerableTime = Math.max(passenger.invulnerableTime, eject ? 40 : 20);
        markNoClimb(passenger, NO_CLIMB_TICKS);
        if (passenger instanceof ServerPlayer sp) {
            sp.connection.send(new ClientboundSetEntityMotionPacket(sp));
        }
        if (passenger instanceof Player p) {
            p.displayClientMessage(Component.literal(eject ? "弹射离机" : "已离机"), true);
        }
        // 空中离机：飞机弹药舱（或玩家背包）里有降落伞就自动开伞。
        // 必须在 teleportTo / setDeltaMovement 之后 —— 伞实体以最终离机点为初始位置。
        ParachuteEntity.deploy(aircraft, passenger);
        if (eject) {
            ejectFx(level, exit);
        }
        return true;
    }

    // ---------------------------------------------------------------- 落点

    /**
     * 候选落点搜索：优先机体两侧，其次机体局部下方，最后局部上方。
     *
     * <p>⛔ 不要用世界 {@code Direction.DOWN}：倒飞时它会指向天空，侧飞时会指进机身。
     * 这里全部用机体四元数变换后的局部轴。
     */
    private static Vec3 findExit(Entity aircraft, LivingEntity passenger, Vec3 base,
                                 Vec3 right, Vec3 up, Vec3 reportPos) {
        // 侧向距离跟随机体包络：F-14 机身宽 5、B-2 翼展 22，固定 1.7 会把人放进机翼里
        double side = Math.max(1.7D, aircraft.getBbWidth() * 0.5D + 1.0D);
        double[][] offsets = {
                {side, 0.0D, 0.0D}, {-side, 0.0D, 0.0D},
                {0.0D, -1.2D, 0.0D}, {0.0D, -2.2D, 0.0D},
                {0.0D, 1.8D, 0.0D}, {0.0D, 2.8D, 0.0D},
        };
        for (double[] o : offsets) {
            Vec3 candidate = base.add(right.scale(o[0])).add(up.scale(o[1]));
            if (isSafe(aircraft.level(), passenger, candidate)) {
                return candidate;
            }
        }
        // 保底：机体上方（世界竖直方向），确保不会卡进方块/机身
        double top = Math.max(aircraft.getBbHeight(), 2.0D) + 1.2D;
        return new Vec3(reportPos.x, reportPos.y + top, reportPos.z);
    }

    /** 原版 DismountHelper 的碰撞 + 地面 + 非攀爬方块检查。 */
    private static boolean isSafe(Level level, LivingEntity passenger, Vec3 pos) {
        AABB box = passenger.getBoundingBox().move(
                pos.x - passenger.getX(), pos.y - passenger.getY(), pos.z - passenger.getZ());
        if (!level.noCollision(passenger, box)) {
            return false;
        }
        for (Pose pose : passenger.getDismountPoses()) {
            if (DismountHelper.canDismountTo(level, pos, passenger, pose)) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- 机体轴

    /** 机体局部 UP 的世界方向。 */
    private static Vec3 localUp(Entity aircraft) {
        JetCockpit cockpit = JetCockpit.of(aircraft);
        if (cockpit != null) {
            Quaternionf q = cockpit.orientationAt(1.0F, new Quaternionf());
            Vector3f v = q.transform(new Vector3f(0.0F, 1.0F, 0.0F));
            return new Vec3(v.x, v.y, v.z).normalize();
        }
        if (aircraft instanceof AbstractAircraftEntity air) {
            return air.bodyOffset(0.0D, 1.0D, 0.0D).normalize();
        }
        return new Vec3(0.0D, 1.0D, 0.0D);
    }

    /** 机体局部 RIGHT 的世界方向。 */
    private static Vec3 localRight(Entity aircraft) {
        JetCockpit cockpit = JetCockpit.of(aircraft);
        if (cockpit != null) {
            Quaternionf q = cockpit.orientationAt(1.0F, new Quaternionf());
            Vector3f v = q.transform(new Vector3f(1.0F, 0.0F, 0.0F));
            return new Vec3(v.x, v.y, v.z).normalize();
        }
        if (aircraft instanceof AbstractAircraftEntity air) {
            return air.bodyOffset(1.0D, 0.0D, 0.0D).normalize();
        }
        return new Vec3(1.0D, 0.0D, 0.0D);
    }

    private static void ejectFx(Level level, Vec3 exit) {
        if (!(level instanceof ServerLevel sl)) {
            return;
        }
        sl.sendParticles(ParticleTypes.CLOUD, exit.x, exit.y, exit.z,
                18, 0.35D, 0.35D, 0.35D, 0.03D);
        sl.sendParticles(ParticleTypes.FLAME, exit.x, exit.y, exit.z,
                10, 0.25D, 0.25D, 0.25D, 0.02D);
        sl.playSound(null, exit.x, exit.y, exit.z,
                SoundEvents.FIREWORK_ROCKET_LAUNCH, SoundSource.PLAYERS, 2.0F, 0.85F);
    }

    private AircraftDismount() {
    }
}
