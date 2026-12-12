package chinese.steel.com.client.rwr;

import chinese.steel.com.client.hud.RadarHud;
import chinese.steel.com.entity.AircraftMissileEntity;
import chinese.steel.com.entity.JetCockpit;
import chinese.steel.com.entity.RadarSignature;
import chinese.steel.com.entity.Type1130Entity;
import chinese.steel.com.registry.IcbmRegistry;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * RWR 的客户端门面：扫描实体 → 组装 {@link RwrContact} → 喂给 {@link RwrTracker} → 对外暴露 {@link RwrState}，并在"威胁解除"那一 tick 播一次解除音。
 *
 * 辐射源信息（谁在照射、什么类型、多远）全部来自客户端已经同步的实体状态，服务端再发一遍只是重复带宽。
 *
 * 2026-11-14：原先并存的「服务端推送 {@code RadarWarningPayload} → RadarWarningHud」那条链已整体退役（只服务 J-20、且不含等级判定）。现在 RWR 只有这一条链路，显示与声音同源，避
 * 免两套系统各说一套。
 *
 * 每 tick 更新一次，HUD 每帧只读
 * HUD 每秒渲染 60~150 帧，但威胁等级是 tick 级状态。若在渲染回调里推进状态机，帧率越高去抖计时越快，同一个雷达在不同机器上会有不同的告警节奏。因此这里挂在 {@code END_CLIENT_TICK}
 * （实体位置已更新完），HUD 只读快照。
 */
public final class RwrModel {

    /** 被动接收口径半径（方块），与 {@code RwrHud.RANGE} 必须一致。 */
    public static final float RANGE = 240.0F;

    /**
     * 各类源的等效发射功率（不是目标 RCS）。
     *
     * 地面火控雷达 > 机载雷达 > 导弹导引头，这个排序决定了同一距离下谁先越过 LOCK 门槛。
     */
    private static final float SIG_AIRCRAFT_RADAR = 0.85F;
    private static final float SIG_GROUND_FIRE_CONTROL = 1.00F;
    private static final float SIG_MISSILE_SEEKER = 0.55F;

    private static final double GUIDANCE_CONE_COS = 0.94D;

    private static final RwrTracker TRACKER = new RwrTracker();
    private static RwrState state = RwrState.EMPTY;

    private RwrModel() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(RwrModel::tick);
    }

    /** HUD 用的只读快照（同一 tick 内多次调用返回同一份）。 */
    public static RwrState state() {
        return state;
    }

    private static void tick(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            reset();
            return;
        }
        Entity ship = player.getVehicle();
        if (ship == null || JetCockpit.pilotedBy(ship, player) == null) {
            reset();
            return;
        }

        float yawRad = (float) Math.toRadians(RadarHud.noseYaw(ship));
        float fx = -Mth.sin(yawRad);
        float fz = Mth.cos(yawRad);
        float rx = -Mth.cos(yawRad);
        float rz = -Mth.sin(yawRad);

        java.util.List<RwrContact> contacts = new java.util.ArrayList<>();
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (e == ship || e == player || e.isRemoved()) {
                continue;
            }
            RwrContact.Kind kind = kindOf(e, player, ship);
            if (kind == null) {
                continue;
            }
            double dx = e.getX() - player.getX();
            double dz = e.getZ() - player.getZ();
            double dist = Math.sqrt(dx * dx + dz * dz);
            if (dist > RANGE || dist < 0.5D) {
                continue;
            }
            double fwd = dx * fx + dz * fz;
            double right = dx * rx + dz * rz;
            float bearing = (float) Math.toDegrees(Math.atan2(right, fwd));
            float sig = switch (kind) {
                case MISSILE -> SIG_MISSILE_SEEKER;
                case TRACK -> SIG_GROUND_FIRE_CONTROL;
                case SEARCH -> SIG_AIRCRAFT_RADAR;
            };
            contacts.add(new RwrContact(e.getId(), kind, bearing, dist, sig));
        }

        state = TRACKER.tick(contacts);
        // 分级循环音：等级不变时是空操作，变化时换文件
        RwrToneController.update(state.level());
        if (state.justCleared()) {
            // 解除音在驾驶员位置播：它属于本机座舱，不是世界事件
            mc.level.playLocalSound(player.getX(), player.getY(), player.getZ(),
                    IcbmRegistry.RWR_CLEAR, SoundSource.PLAYERS, 0.60F, 1.0F, false);
        }
    }

    /** 目标相对「辐射源机头」的偏角（度）。与 HUD 方位用同一套基向量。 */
    private static double noseOffAxisDeg(Entity emitter, LocalPlayer target) {
        float yawRad = (float) Math.toRadians(RadarHud.noseYaw(emitter));
        double fx = -Mth.sin(yawRad);
        double fz = Mth.cos(yawRad);
        double dx = target.getX() - emitter.getX();
        double dz = target.getZ() - emitter.getZ();
        double d = Math.sqrt(dx * dx + dz * dz);
        if (d < 1.0E-3D) {
            return 0.0D;
        }
        double dot = (dx * fx + dz * fz) / d;
        return Math.toDegrees(Math.acos(Mth.clamp(dot, -1.0D, 1.0D)));
    }

    private static void reset() {
        TRACKER.reset();
        RwrToneController.reset();
        state = RwrState.EMPTY;
    }

    /**
     * 判级：这个实体对本机是否构成照射，以及属于哪一类。
     * @return {@code null} 表示不构成威胁（自己打出去的弹、本机、停放/残骸的无人载具等）
     */
    private static RwrContact.Kind kindOf(Entity e, LocalPlayer player, Entity ship) {
        if (e instanceof AircraftMissileEntity missile) {
            Entity owner = missile.ownerEntity();
            if (owner == player || owner == ship) {
                return null;                    // 自己打出去的弹
            }
            return guidingOn(missile, player) ? RwrContact.Kind.MISSILE : null;
        }
        if (e instanceof Type1130Entity) {
            // 本项目该实体无归属字段，自家炮也会上符号（见 RwrHud 说明）
            return RwrContact.Kind.TRACK;
        }
        if (RadarHud.isAircraft(e)) {
            Entity ctrl = e.getControllingPassenger();
            if (ctrl == player) {
                return null;                    // 本机
            }
            // 人机（AI 驾驶）没有玩家乘客：旧判据 `ctrl == null → 无人驾驶` 把人机整条排除，
            // 于是人机既不会作为雷达辐射源上报，RWR 也就「识别不到人机」。
            // `aiPiloted` 是服务端私有字段、不同步到客户端（同步它要走同步槽，且两侧制导
            // 不该分叉），这里沿用本文件既有的「可观测外显推断」口径：
            // 「离地 + 无驾驶员」视为 AI 驾驶的辐射源；停在地面的无人载具（停放 / 弃机）
            // 与残骸不算。
            if (ctrl == null && (e.onGround() || chinese.steel.com.entity.WreckFx.isWrecked(e))) {
                return null;
            }
            // 电磁静默的飞机不辐射，本机也收不到它的照射（EMCON 是双向代价）
            if (e instanceof RadarSignature sig && sig.silentRunning()) {
                return null;
            }
            // 机载雷达只照机头前方：偏出 ±30° 照不到本机，不该上报。
            // 在锥内且波束钉得很紧（±8°）时视为火控跟踪，能否进一步升到 LOCK
            // 交给 RwrTracker 的强度门槛（0.40 ≈ 190 格）+ dwell，不在这里判。
            //
            // 为什么用几何推断而不是读对方的锁定目标：对方的 lock 状态在服务端，
            // 没有同步到本机（同步它会让两侧制导分叉）。这与「导弹是否朝我来」
            // 用的是同一套可观测外显推断。
            double off = noseOffAxisDeg(e, player);
            if (off > 30.0D) {
                return null;
            }
            return off <= 8.0D ? RwrContact.Kind.TRACK : RwrContact.Kind.SEARCH;
        }
        return null;
    }

    /**
     * 该弹是否正在朝 {@code player} 导引。
     *
     * 客户端看不到 {@code targetId}（服务端专用，避免两侧制导分叉），因此用弹速方向与"弹→本机"视线的夹角判定。夹角 &lt; 20° 认为已进入比例导引。
     */
    private static boolean guidingOn(AircraftMissileEntity missile, LocalPlayer player) {
        Vec3 to = player.position().subtract(missile.position());
        double dist = to.length();
        if (dist < 1.0E-3D) {
            return true;
        }
        Vec3 vel = missile.getDeltaMovement();
        double speed = vel.length();
        if (speed < 0.05D) {
            return false;       // 未离轨 / 已经停转
        }
        return vel.scale(1.0D / speed).dot(to.scale(1.0D / dist)) > GUIDANCE_CONE_COS;
    }
}
