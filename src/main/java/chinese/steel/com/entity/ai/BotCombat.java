package chinese.steel.com.entity.ai;

import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.CombatTargets;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.FlightBody;
import chinese.steel.com.entity.GravityBombEntity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.TelLauncherEntity;
import chinese.steel.com.entity.Type1130Entity;
import chinese.steel.com.entity.WreckFx;
import chinese.steel.com.entity.AircraftMissileEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * 人机战斗大脑（服务端），索敌、开火窗口判定、防御反应、自动补弹。
 *
 * 与 FlightStack 的分工
 * - 本类：打谁、什么时候打、什么时候跑，实体级决策（要扫描世界、调实体武器端口）；
 * - FlightStack：怎么飞到能打的位置，纯控制律（追击航向 / 规避机动由它执行）。
 *
 * 目标集（按机型分，用户裁决）
 * - 四型空战机（J-20 / F-14 / F-22 / AH-64）只打驾驶飞行载具的敌方玩家；
 * - B-2 专打驾驶地面载具（M1A2 / TEL / 1130）的敌方玩家，空地各司其职。
 * 机型判定只用具体实体类 / {@link CombatTargets}，不写 {@code instanceof LivingEntity} 机型判据（F-14 是纯 {@code Entity}，会被静默排除，2026-11-08 事故根因）。
 *
 * 敌我判定
 * 全部走 {@link PvpRules}：PVP 关 = 绝不打玩家；开 = 驾驶敌方载具的玩家即目标，同记分板队伍豁免，无队玩家也算敌对。
 *
 * 索敌纪律（RAM Mk 49 教训）
 * 512 格球形索敌必须遍历 {@code ServerLevel.getAllEntities()} 实体表逐个距离判定，禁止 {@code getEntitiesOfClass} 分区盒查询（大 AABB 要遍历 ~75k 实体分区）；必须叠加
 * {@link WreckFx#isWrecked} 过滤（残骸不是目标）；扫描按 tick 节流。
 *
 * 交战风格（用户裁决：BVR→WVR 平衡）
 * 远距优先导弹（有锁定窗口就射），逼近后格斗弹 / 机炮收尾；弹药按射程分层使用。被锁定 / 导弹来袭时：热诱弹 + 规避机动（急转 / 俯冲交替），规避期间停火专心活命。
 */
final class BotCombat {

    /** 索敌扫描节流（tick）。 */
    private static final int SCAN_INTERVAL_TICKS = 20;
    /** 来袭导弹扫描节流（tick）。 */
    private static final int THREAT_INTERVAL_TICKS = 10;
    /** 空中索敌半径（格）：中距弹射程 + 余量。 */
    private static final double ACQUIRE_RANGE_AIR = 512.0D;
    /** B-2 对地索敌半径（格）。 */
    private static final double ACQUIRE_RANGE_GROUND = 320.0D;
    /** 目标丢失复核半径倍率（超出索敌半径 ×1.3 才算脱靶）。 */
    private static final double LOSE_RANGE_FACTOR = 1.3D;
    /** 来袭导弹威胁判定半径（格）：进入即开始规避 + 撒热诱弹。 */
    private static final double THREAT_RANGE = 200.0D;
    /** 弹尽后自动补弹延迟（tick），「打空后隔一段时间补满」。 */
    private static final int REARM_TICKS = 200;
    /** 规避期间热诱弹投放节拍（tick）：比单波 60t 长，让每波投完再开下一波。 */
    private static final int FLARE_INTERVAL_TICKS = 70;

    /** 中距弹（BVR）开火窗：距离下限（格，太近近炸风险大）。 */
    private static final double BVR_MIN_RANGE = 90.0D;
    /** 中距弹开火窗：距离上限（格）。 */
    private static final double BVR_MAX_RANGE = 470.0D;
    /** 中距弹开火窗：机头偏角上限（度）。 */
    private static final double BVR_BEARING_DEG = 40.0D;
    /** 中距弹发射间隔（tick，bot 级节拍，比实体冷却长，避免齐射清空弹舱）。 */
    private static final int BVR_INTERVAL_TICKS = 140;
    /** 格斗弹（WVR）开火窗：距离上限（格）。 */
    private static final double WVR_MAX_RANGE = 140.0D;
    /** 格斗弹开火窗：机头偏角上限（度）。 */
    private static final double WVR_BEARING_DEG = 60.0D;
    /** 格斗弹发射间隔（tick）。 */
    private static final int WVR_INTERVAL_TICKS = 90;
    /** 机炮开火窗：距离上限（格）。 */
    private static final double GUN_MAX_RANGE = 45.0D;
    /** 机炮开火窗：机头偏角上限（度）。 */
    private static final double GUN_BEARING_DEG = 12.0D;

    /** AH-64 导弹射程上限（格，弹体极速 2.4 × 寿命 200 的有效值）。 */
    private static final double AH64_MISSILE_RANGE = 280.0D;
    /** AH-64 机炮有效射程（格）。 */
    private static final double AH64_GUN_RANGE = 35.0D;
    /** AH-64 齐射间隔（tick）。 */
    private static final int AH64_SALVO_INTERVAL_TICKS = 100;

    /** B-2 投弹：离地高度下限（格）。 */
    private static final double B2_RELEASE_ALT_MIN = 40.0D;
    /** B-2 投弹：离地高度上限（格）。 */
    private static final double B2_RELEASE_ALT_MAX = 200.0D;
    /** B-2 核弹集群规则：目标周围该半径内还有 ≥1 个敌方地面载具才切核弹（格）。 */
    private static final double B2_NUKE_CLUSTER_RANGE = 48.0D;
    /** B-2 每次通过投弹枚数。 */
    private static final int B2_BOMBS_PER_PASS = 2;
    /**
     * 核弹集群判定的扫描节流（tick）。
     *
     * 「目标周围 48 格内另有敌方地面载具」是慢变事实，与 {@link #SCAN_INTERVAL_TICKS} 同周期足够；投弹窗口内每 tick 扫一遍全实体表是纯开销。
     */
    private static final int NUKE_CLUSTER_INTERVAL_TICKS = 20;

    /** 重力弹近似下落加速度（格/tick²，含阻力折减）。 */
    private static final double BOMB_GRAVITY = 0.078D;

    // ---- 状态 ----
    /** 当前交战目标（敌方玩家驾驶的载具）。 */
    private Entity target;
    /** 当前威胁（正朝本机制导的导弹）。 */
    private Entity threat;
    private int scanCooldown;
    private int threatCooldown;
    /** 弹尽后补弹倒计时；-1 = 弹药充足。 */
    private int rearmTimer = -1;
    private int bvrCooldown;
    private int wvrCooldown;
    private int flareCooldown;
    /** 规避机动剩余 tick（>0 时喷气机飞控走规避分支）。 */
    private int evadeTicks;
    /** 规避方向（BotCombat 侧驱动 AH-64 / B-2 的规避；喷气机由 FlightStack 自管）。 */
    private float evadeHeading;
    /** 上次规避的威胁方位（度）：规避朝垂直于威胁方向转。 */
    private float lastThreatBearing;
    /** 上次集群判定的游戏时间；-1 = 尚未扫过。 */
    private long nukeClusterScanTick = -1L;
    /** 上次集群判定对应的目标：换目标后旧结论对应另一个空间位置，必须重扫。 */
    private Entity nukeClusterTarget;
    /** 上一次集群判定的结论；冷却期内直接复用，避免重复遍历 {@code getAllEntities()}。 */
    private boolean nukeClusterCached;

    // ---------------------------------------------------------------- 查询（BotPilot / FlightStack 读）

    Entity target() {
        return this.target;
    }

    /** 是否正处于规避（Brain 把它喂给 FlightStack / 三轴杆量分支）。 */
    boolean evading() {
        return this.evadeTicks > 0;
    }

    /** 是否有导弹正朝本机制导（诊断用）。 */
    boolean hasThreat() {
        return this.threat != null;
    }

    /** 规避航向（垂直于威胁来向，左右交替由调用方 / 规避分支决定）。 */
    float evadeHeading() {
        return this.evadeHeading;
    }

    // ---------------------------------------------------------------- 主循环

    /**
     * 每 tick 推进。
     *
     * <p><b>防御与 PVP 开关无关</b>：玩家随时可以锁人机并发射导弹，人机必须能自保
     * （威胁扫描 → 规避 → 干扰弹）。PVP 开关只管<b>进攻侧</b>（索敌 / 追击 / 开火 / 补弹）。
     *
     * @param airTargets true = 四型空战机（打飞行载具玩家）；false = B-2（打地面载具玩家）
     */
    void tick(ServerLevel level, Entity craft, BotProfile profile, BotFlyable host, boolean airTargets) {
        // ---- 防御：威胁扫描（节流）+ 复核 ----
        if (--this.threatCooldown <= 0) {
            this.threatCooldown = THREAT_INTERVAL_TICKS;
            this.scanThreat(level, craft);
        }
        if (this.threat != null && (this.threat.isRemoved()
                || ((AircraftMissileEntity) this.threat).currentTarget() != craft)) {
            this.threat = null;
        }

        // ---- 防御优先于进攻 ----
        if (this.threat != null) {
            Vec3 rel = craft.position().vectorTo(this.threat.position());
            this.lastThreatBearing = (float) Math.toDegrees(
                    Math.atan2(-rel.x, rel.z));   // 威胁方位（MC 度）
            // 规避航向 = 威胁方位 ±90°（左右交替，按威胁位置奇偶翻面）
            this.evadeHeading = Mth.wrapDegrees(this.lastThreatBearing
                    + ((((int) this.threat.getId() & 1) == 0) ? 90.0F : -90.0F));
            this.evadeTicks = 45;
            if (--this.flareCooldown <= 0) {
                this.flareCooldown = FLARE_INTERVAL_TICKS;
                host.botReleaseFlare();
            }
        } else if (this.evadeTicks > 0) {
            this.evadeTicks--;

        }

        // ---- 进攻侧：PVP 关闭时不索敌、不追击、不开火、不补弹 ----
        if (!PvpRules.enabled()) {
            this.target = null;
            return;
        }
        double acquireRange = airTargets ? ACQUIRE_RANGE_AIR : ACQUIRE_RANGE_GROUND;
        if (--this.scanCooldown <= 0) {
            this.scanCooldown = SCAN_INTERVAL_TICKS;
            this.scan(level, craft, airTargets, acquireRange);
        }
        if (this.target != null
                && (!validTarget(craft, this.target, airTargets)
                || this.target.position().distanceToSqr(craft.position())
                > acquireRange * acquireRange * LOSE_RANGE_FACTOR * LOSE_RANGE_FACTOR)) {
            this.target = null;
        }

        // ---- 自动补弹 ----
        if (host.botHasAmmo()) {
            this.rearmTimer = -1;
        } else if (this.rearmTimer < 0) {
            this.rearmTimer = REARM_TICKS;
        } else if (--this.rearmTimer <= 0) {
            host.botRearm();
        }

        // ---- 开火 ----
        if (this.target == null || this.evadeTicks > 0) {
            return;
        }
        if (this.bvrCooldown > 0) {
            this.bvrCooldown--;
        }
        if (this.wvrCooldown > 0) {
            this.wvrCooldown--;
        }
        if (airTargets) {
            tickAirCombat(craft, host);
        } else {
            tickGroundAttack(level, craft, profile, host);
        }
    }

    // ---------------------------------------------------------------- 空战（喷气机 / AH-64）

    private void tickAirCombat(Entity craft, BotFlyable host) {
        Vec3 from = craft.position();
        Vec3 to = this.target.position();
        double dist = from.distanceTo(to);
        double bearing = bearingDeg(craft, to);
        boolean jet = !(craft instanceof AbstractAircraftEntity);

        if (jet) {
            // BVR→WVR 平衡：远距有窗先中距弹，逼近后格斗弹；F-14 加机炮收尾
            if (dist >= BVR_MIN_RANGE && dist <= BVR_MAX_RANGE && bearing <= BVR_BEARING_DEG
                    && this.bvrCooldown <= 0
                    && host.botFireAam(this.target, false)) {
                this.bvrCooldown = BVR_INTERVAL_TICKS;
            }
            if (dist <= WVR_MAX_RANGE && bearing <= WVR_BEARING_DEG
                    && this.wvrCooldown <= 0
                    && host.botFireAam(this.target, true)) {
                this.wvrCooldown = WVR_INTERVAL_TICKS;
            }
            if (dist <= GUN_MAX_RANGE && bearing <= GUN_BEARING_DEG) {
                host.botFireGun();
            }
        } else {
            // AH-64：制导导弹为主，机炮贴脸
            if (dist <= AH64_MISSILE_RANGE && bearing <= 35.0D
                    && this.wvrCooldown <= 0
                    && host.botFireAam(this.target, true)) {
                this.wvrCooldown = AH64_SALVO_INTERVAL_TICKS;
            }
            if (dist <= AH64_GUN_RANGE && bearing <= 15.0D) {
                host.botFireGun();
            }
        }
    }

    // ---------------------------------------------------------------- 对地压制（B-2）

    private void tickGroundAttack(ServerLevel level, Entity craft, BotProfile profile, BotFlyable host) {
        Vec3 from = craft.position();
        Vec3 to = this.target.position();
        double horiz = Math.hypot(to.x - from.x, to.z - from.z);
        double alt = from.y - to.y;
        if (alt < B2_RELEASE_ALT_MIN || alt > B2_RELEASE_ALT_MAX) {
            return;
        }
        // 投弹解算：水平飞行速度 × 下落时间 = 提前量。B-2 的真实速度在实体
        // velocity 字段里（getDeltaMovement 对它不可靠），巡航段速度 ≈ profile.cruiseSpeed。
        double speed = Math.max(0.35D, profile.cruiseSpeed);
        double tFall = Math.sqrt(2.0D * alt / BOMB_GRAVITY);
        if (horiz > speed * tFall * 1.10D) {
            return;                       // 还没到释放线
        }
        boolean nuke = useNuke(level, craft);
        host.botDropBombs(B2_BOMBS_PER_PASS, nuke);
    }

    /**
     * 核弹条件（用户允许核弹）：① 目标周围 {@value #B2_NUKE_CLUSTER_RANGE} 格内还有 ≥1 个敌方地面载具（集群打击）；② 常规弹已耗尽（弹尽换核）。
     */
    private boolean useNuke(ServerLevel level, Entity craft) {
        // 弹尽换核：O(1) 弹舱查询，不遍历实体表，保持每 tick 判（换核要即时生效）。
        if (craft instanceof B2BomberEntity b2
                && b2.ammoLeft(GravityBombEntity.TYPE_CONVENTIONAL) <= 0) {
            return b2.ammoLeft(GravityBombEntity.TYPE_NUKE) > 0;
        }
        // 集群判定要遍历全实体表，按 tick 节流（见 NUKE_CLUSTER_INTERVAL_TICKS）。
        long now = level.getGameTime();
        if (this.target != this.nukeClusterTarget) {
            // 换了目标：旧结论对应另一个空间位置，立即重扫。
            this.nukeClusterTarget = this.target;
            this.nukeClusterScanTick = -1L;
        }
        if (this.nukeClusterScanTick < 0L
                || now - this.nukeClusterScanTick >= NUKE_CLUSTER_INTERVAL_TICKS) {
            this.nukeClusterScanTick = now;
            this.nukeClusterCached = scanNukeCluster(level, craft);
        }
        return this.nukeClusterCached;
    }

    /** 目标周围 {@value #B2_NUKE_CLUSTER_RANGE} 格内是否还有 ≥1 个其它敌方地面载具。 */
    private boolean scanNukeCluster(ServerLevel level, Entity craft) {
        double r2 = B2_NUKE_CLUSTER_RANGE * B2_NUKE_CLUSTER_RANGE;
        for (Entity e : level.getAllEntities()) {
            if (e == this.target || !validTarget(craft, e, false)) {
                continue;
            }
            if (e.position().distanceToSqr(this.target.position()) < r2) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- 索敌 / 威胁扫描

    /** 最近的有效目标。{@code ServerLevel#getAllEntities()} 只含正在 tick 的实体，与 RAM Mk 49 同一纪律。 */
    private void scan(ServerLevel level, Entity craft, boolean airTargets, double range) {
        Entity best = null;
        double bestD = range * range;
        Vec3 c = craft.position();
        for (Entity e : level.getAllEntities()) {
            if (!validTarget(craft, e, airTargets)) {
                continue;
            }
            double d = e.position().distanceToSqr(c);
            if (d < bestD) {
                bestD = d;
                best = e;
            }
        }
        this.target = best;
    }

    /** 正朝本机制导的最近导弹（自家弹不算）。 */
    private void scanThreat(ServerLevel level, Entity craft) {
        Entity best = null;
        double bestD = THREAT_RANGE * THREAT_RANGE;
        Vec3 c = craft.position();
        for (Entity e : level.getAllEntities()) {
            if (!(e instanceof AircraftMissileEntity m) || m.ownerEntity() == craft) {
                continue;
            }
            if (m.currentTarget() != craft) {
                continue;
            }
            double d = e.position().distanceToSqr(c);
            if (d < bestD) {
                bestD = d;
                best = e;
            }
        }
        this.threat = best;
    }

    // ---------------------------------------------------------------- 判定

    /** 飞行载具（四型空战机的目标集）。 */
    private static boolean isAirVehicle(Entity e) {
        return e instanceof J20Entity || e instanceof F14Entity || e instanceof F22Entity
                || e instanceof Ah64Entity || e instanceof B2BomberEntity;
    }

    /** 地面载具（B-2 的目标集）。 */
    private static boolean isGroundVehicle(Entity e) {
        return e instanceof TelLauncherEntity || e instanceof Type1130Entity
                || e instanceof chinese.steel.com.entity.tank.M1A2Entity;
    }

    private static boolean validTarget(Entity craft, Entity e, boolean airTargets) {
        if (e == null || e == craft || e.isRemoved() || !e.isAlive() || WreckFx.isWrecked(e)) {
            return false;
        }
        if (!(airTargets ? isAirVehicle(e) : isGroundVehicle(e))) {
            return false;
        }
        return PvpRules.hostilePilot(craft, e);
    }

    // ---------------------------------------------------------------- 几何工具

    /** 机头方向（世界系）：喷气机取姿态四元数，AH-64 / B-2 用 yaw+pitch 近似。 */
    private static Vec3 noseDirection(Entity craft) {
        if (craft instanceof FlightBody body) {
            Vector3f n = body.orientation().transform(new Vector3f(0.0F, 0.0F, -1.0F));
            return new Vec3(n.x, n.y, n.z);
        }
        if (craft instanceof AbstractAircraftEntity air) {
            double yaw = Math.toRadians(air.getYRot());
            double pitch = Math.toRadians(air.localPitch());
            return new Vec3(-Math.sin(yaw) * Math.cos(pitch), Math.sin(pitch),
                    Math.cos(yaw) * Math.cos(pitch));
        }
        return new Vec3(0.0D, 0.0D, 1.0D);
    }

    /** 机头到目标连线的偏角（度）。 */
    private static double bearingDeg(Entity craft, Vec3 to) {
        Vec3 los = to.subtract(craft.position());
        if (los.lengthSqr() < 1.0E-6D) {
            return 0.0D;
        }
        Vec3 nose = noseDirection(craft);
        double dot = nose.dot(los.normalize());
        return Math.toDegrees(Math.acos(Mth.clamp(dot, -1.0D, 1.0D)));
    }

    /**
     * 前置追踪航向（MC 度）：朝「目标未来位置」飞，导弹发射后需要机头继续咬住目标保持制导窗口，纯追尾（pure pursuit）在目标横移时会掉进追迹曲线的滞后区。
     */
    float pursueHeading(Entity craft, double weaponSpeed) {
        if (this.target == null) {
            return craft.getYRot();
        }
        Vec3 from = craft.position();
        Vec3 tp = this.target.position();
        Vec3 tv = this.target.getDeltaMovement();
        double dist = from.distanceTo(tp);
        double tGo = Math.min(160.0D, dist / Math.max(0.5D, weaponSpeed));
        double lx = tp.x + tv.x * tGo - from.x;
        double lz = tp.z + tv.z * tGo - from.z;
        return Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-lx, lz)));
    }
}
