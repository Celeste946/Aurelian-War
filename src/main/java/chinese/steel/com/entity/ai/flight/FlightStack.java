package chinese.steel.com.entity.ai.flight;

import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.FlightSpec;
import net.minecraft.util.Mth;

/**
 * <b>人机飞行控制栈（重写版）</b> —— 状态机 + 技能库 + 单控制器的门面。
 *
 * <h2>三层结构</h2>
 * <ol>
 *   <li><b>状态机</b>（本类）：{@link State#TAKEOFF}（滑跑→抬轮→爬升，低空复飞也回这里）/
 *       {@link State#CRUISE}（巡逻或执行外部意图）/ {@link State#MANEUVER}（技能占用）；</li>
 *   <li><b>技能库</b>（{@link FlightSkills}）：闭环机动（完成/中止/超时）、追击几何、规避；</li>
 *   <li><b>控制器</b>（{@link FlightController}）：把目标变成杆量 —— 沿用离线台已验证的内环骨架。</li>
 * </ol>
 *
 * <h2>对外只暴露原子意图</h2>
 * {@link #gotoHeading} / {@link #gotoAltitude} / {@link #holdSpeed} / {@link #runManeuver} /
 * {@link #evade} / {@link #pursue} / {@link #clearPursue}。实体层（BotPilot / BotCombat）
 * <b>不得</b>直接写杆量 —— 所有杆量只由本栈的控制器产出。
 *
 * <h2>确定性</h2>
 * 无随机数、无微摆噪声：相同初始条件 + 相同传感器序列 ⇒ 逐 tick 完全相同的输出。
 * 巡逻 = 直飞 + 定时掉头（每 {@value #LEG_TICKS} tick 或离基地超过 {@value #BASE_RADIUS} 格）。
 *
 * <h2>地形</h2>
 * 守卫在控制器内（滞回 + 最短驻留 + ≤30° 受限转向）；巡逻高度参考取「脚下」与
 * 「前方 3 秒航程」的较大者并限速跟随，坡地提前爬升。
 */
public final class FlightStack {

    /** 飞行状态。 */
    public enum State {
        /** 滑跑 → 抬轮 → 爬升（低空复飞也回这里）。 */
        TAKEOFF,
        /** 巡航：巡逻，或执行外部原子意图（gotoHeading / gotoAltitude / holdSpeed / pursue）。 */
        CRUISE,
        /** 技能占用（机动进行中或改出中）。 */
        MANEUVER
    }

    /** 机动技能（与 {@code /j20 maneuver} 的动作一一对应）。 */
    public enum Maneuver {
        NONE, ROLL, BREAK, ORBIT, CLIMB, DIVE, ZOOM, LOOP, IMMELMANN, COBRA
    }

    /** 传感器快照（由 BotPilot 从实体采集；离线台直接填）。 */
    public static final class Sensors {
        public boolean onGround;
        /** 空速（格/tick，|v|）。 */
        public float speed;
        /** 垂直速度（格/tick）。 */
        public float vy;
        public double y;
        /** 脚下地表高度（格）。 */
        public double groundY;
        /** 前方约 3 秒航程处的地表高度（格）：高度参考的预瞄值。 */
        public double groundAhead;
        /** 沿速度方向的前视净空（格）；无遮挡 = 探测长度。 */
        public double terrainAhead;
        /** 前视探测长度（格）。 */
        public double probe;
        /** 机头航向（MC 度：0 = +Z，90 = −X）。 */
        public float heading;
        /** 机头俯仰（度，抬头为正）。 */
        public float pitchDeg;
        /** 坡度（度，右翼下沉为正）。 */
        public float bankDeg;
        /** 机体上方向的世界 Y 分量（倒飞为负）。 */
        public float upY;
        public double x;
        public double z;
        public boolean gearDown;
    }

    /** 本 tick 的输出：俯仰/滚转杆量 + 动作位。 */
    public static final class Command {
        public float pitch;
        public float turn;
        public int actions;
    }

    /** 巡逻定时掉头周期（tick）。 */
    private static final int LEG_TICKS = 900;
    /** 离基地超过此距离就掉头回基地（格）。 */
    private static final double BASE_RADIUS = 260.0D;
    /** 巡逻高度参考的最大跟随速率（格/tick）：与爬升权限（9°@1.9≈0.30）匹配。 */
    private static final float TERRAIN_TRACK_RATE = 0.30F;
    /** 追击坡度上限（度）。 */
    private static final float PURSUE_BANK_MAX_DEG = 72.0F;
    /** 低空复飞门槛（格）。 */
    private static final double GO_AROUND_AGL = 26.0D;

    private final FlightController ctl;
    private final FlightSkills skills = new FlightSkills();
    private final float bankLimitDeg;
    private final float cruiseAlt;
    private final double baseX;
    private final double baseZ;

    private State state = State.TAKEOFF;
    private boolean airborne;
    private int rollTicks;
    private int gearCooldown;

    // ---- 巡逻 ----
    private float patrolHdg;
    private double patrolAlt;
    private int legTicks = LEG_TICKS;

    // ---- 原子意图 ----
    private boolean hasHdg;
    private float intentHdg;
    private boolean hasAlt;
    private double intentAlt;
    private boolean hasSpd;
    private float intentSpd;
    private boolean pursuing;
    private double tx;
    private double ty;
    private double tz;
    private double tvx;
    private double tvy;
    private double tvz;
    private double tGroundY;
    private boolean evadeRequested;
    private Maneuver pendingManeuver = Maneuver.NONE;
    private int pendingA;
    private int pendingB;
    private boolean pendingRight;

    /**
     * @param bankLimitDeg  巡航坡度上限（度）
     * @param pitchLimitDeg 俯仰上限（度）
     * @param cruiseAlt     相对地面的巡航高度（格）
     * @param x,z           基地坐标（巡逻掉头参考）
     * @param heading       初始航向（MC 度）
     * @param y,groundY     当前高度 / 脚下地面高度
     */
    public FlightStack(float bankLimitDeg, float pitchLimitDeg, float cruiseAlt,
                       double x, double z, float heading, double y, double groundY) {
        this.bankLimitDeg = bankLimitDeg;
        this.cruiseAlt = cruiseAlt;
        this.baseX = x;
        this.baseZ = z;
        this.patrolHdg = heading;
        this.patrolAlt = Math.max(y, groundY + cruiseAlt);
        this.ctl = new FlightController(pitchLimitDeg, heading, this.patrolAlt);
    }

    // ---------------------------------------------------------------- 原子意图

    /** 意图：飞到指定航向（MC 度）。 */
    public void gotoHeading(float headingDeg) {
        this.hasHdg = true;
        this.intentHdg = Mth.wrapDegrees(headingDeg);
    }

    /** 意图：飞到指定高度（格）。 */
    public void gotoAltitude(double altitude) {
        this.hasAlt = true;
        this.intentAlt = altitude;
    }

    /** 意图：保持指定速度（格/tick）。 */
    public void holdSpeed(float speed) {
        this.hasSpd = true;
        this.intentSpd = speed;
    }

    /** 清除航向 / 高度 / 速度意图，回到巡逻。 */
    public void clearIntents() {
        this.hasHdg = false;
        this.hasAlt = false;
        this.hasSpd = false;
    }

    /** 意图：执行一次机动技能（仅在 CRUISE 状态生效，地面 / 爬升段排队到进入巡航）。 */
    public void runManeuver(Maneuver m, int paramA, int paramB, boolean right) {
        if (m == null || m == Maneuver.NONE) {
            return;
        }
        this.pendingManeuver = m;
        this.pendingA = paramA;
        this.pendingB = paramB;
        this.pendingRight = right;
    }

    /** 意图：规避（威胁持续时每 tick 调用；栈内自管方向与高度策略）。 */
    public void evade() {
        this.evadeRequested = true;
    }

    /** 意图：追击目标快照（位置 + 速度 + 目标处地面高度）。 */
    public void pursue(double x, double y, double z, double vx, double vy, double vz, double groundY) {
        this.pursuing = true;
        this.tx = x;
        this.ty = y;
        this.tz = z;
        this.tvx = vx;
        this.tvy = vy;
        this.tvz = vz;
        this.tGroundY = groundY;
    }

    /** 清除追击意图。 */
    public void clearPursue() {
        this.pursuing = false;
    }

    /** 指令侧入口：中止当前机动（排队中的也一并丢弃）。 */
    public void abortManeuver() {
        this.pendingManeuver = Maneuver.NONE;
        this.skills.abort("指令中断");
    }

    // ---------------------------------------------------------------- 查询

    public State state() {
        return this.state;
    }

    public Maneuver maneuver() {
        return this.skills.current();
    }

    public boolean evading() {
        return this.skills.evading();
    }

    /** 是否处于机动改出中（诊断用）。 */
    public boolean recovering() {
        return this.skills.recovering();
    }

    /** 最近一次机动结果（完成 / 中止原因）。 */
    public String lastManeuverResult() {
        return this.skills.lastResult();
    }

    public float cruiseSpeed() {
        return this.ctl.cruiseSpeed();
    }

    public float vSafe() {
        return this.ctl.vSafe();
    }

    // ---------------------------------------------------------------- 主循环

    /**
     * 推进一个 tick。
     *
     * @param model 本机飞控（只读角速度 / 油门 / 阻力读数）
     * @param spec  本机当前参数表（F-14 随后掠角换表，故每 tick 传）
     * @param s     传感器快照
     * @param out   本 tick 的杆量与动作位（先被清零）
     */
    public void tick(FlightModel model, FlightSpec spec, Sensors s, Command out) {
        out.pitch = 0.0F;
        out.turn = 0.0F;
        out.actions = 0;
        this.ctl.refreshEnvelope(spec);
        this.gearCooldown--;
        double agl = s.y - s.groundY;

        // ---- 起落架：地面必须放下；离地 6 格后收起减阻 ----
        if (this.gearCooldown <= 0) {
            if (s.onGround && !s.gearDown) {
                out.actions |= FlightInput.ACT_GEAR_TOGGLE;
                this.gearCooldown = 60;
            } else if (!s.onGround && s.gearDown && agl > 6.0D) {
                out.actions |= FlightInput.ACT_GEAR_TOGGLE;
                this.gearCooldown = 200;
            }
        }

        if (s.onGround) {
            ground(s, out);
            return;
        }
        if (!this.airborne) {
            this.airborne = true;
            this.rollTicks = 0;
        }

        // ---- 状态推进 ----
        if (this.state == State.TAKEOFF
                && agl > this.cruiseAlt * 0.88D && s.speed > this.ctl.cruiseSpeed() * 0.9F) {
            this.state = State.CRUISE;
        }
        if (this.state == State.CRUISE && agl < GO_AROUND_AGL && s.vy < -0.02F) {
            this.state = State.TAKEOFF;     // 低空复飞：回爬升段重新攒高度
        }
        if (this.pendingManeuver != Maneuver.NONE) {
            if (this.state == State.CRUISE) {
                this.skills.start(this.pendingManeuver, this.pendingA, this.pendingB,
                        this.pendingRight, s);
                this.state = State.MANEUVER;
            }
            this.pendingManeuver = Maneuver.NONE;
        }
        if (this.state == State.MANEUVER && !this.skills.busy()) {
            this.state = State.CRUISE;
        }

        // ---- 目标合成 ----
        float hdgTarget;
        double altTarget;
        float speedTarget;
        float bankCap;
        if (this.state == State.MANEUVER) {
            hdgTarget = s.heading;                       // 机翼保持水平，滚转由技能接管
            altTarget = this.patrolAltitude(s);
            speedTarget = this.skills.speedTarget(this.ctl);
            bankCap = this.bankLimitDeg;
        } else if (this.pursuing) {
            hdgTarget = FlightSkills.pursueHeading(s, this.tx, this.tz, this.tvx, this.tvz);
            altTarget = FlightSkills.pursueAltitude(s, this.ty, this.tGroundY, this.cruiseAlt);
            speedTarget = FlightSkills.pursueSpeed(s, this.tx, this.tz, this.tvx, this.tvz,
                    this.ctl.vSafe(), this.ctl.combatSpeed());
            bankCap = Math.min(this.bankLimitDeg * 1.3F, PURSUE_BANK_MAX_DEG);
        } else {
            hdgTarget = this.hasHdg ? this.intentHdg : this.patrolHeading(s);
            altTarget = this.hasAlt ? this.intentAlt : this.patrolAltitude(s);
            speedTarget = this.hasSpd ? this.intentSpd
                    : this.state == State.TAKEOFF ? this.ctl.climbSpeed() : this.ctl.cruiseSpeed();
            bankCap = this.bankLimitDeg;
        }

        // ---- 坡度包线：低速 / 低空不许大坡度 ----
        // 72° 急转在 1.45 格/t（≈vSafe）下升力竖直分量不足，会一路掉高度：
        // 离线台轨迹实测 25 格高度 50 tick 掉光、最终坠毁。稳定优先于咬合。
        float lowSpeedCap = s.speed < this.ctl.vSafe() * 1.15F ? 30.0F : PURSUE_BANK_MAX_DEG;
        float lowAglCap = agl < 60.0D ? 30.0F : (agl < 90.0D ? 45.0F : PURSUE_BANK_MAX_DEG);
        bankCap = Math.min(bankCap, Math.min(lowSpeedCap, lowAglCap));

        this.ctl.control(model, spec, s, out, hdgTarget, altTarget, speedTarget,bankCap);

        // ---- 规避优先于机动 ----
        if (this.evadeRequested) {
            this.skills.abort("规避接管");
        }
        this.skills.evade(model, spec, s, this.ctl, out, this.evadeRequested);
        this.evadeRequested = false;
        if (!this.skills.evading() && this.state == State.MANEUVER) {
            this.skills.tick(model, spec, s, this.ctl, out);
        }
    }

    // ---------------------------------------------------------------- 地面

    private void ground(Sensors s, Command out) {
        this.state = State.TAKEOFF;
        this.skills.reset();
        this.airborne = false;
        this.rollTicks++;
        // 抬轮：离地之前一直按住 S（地面上松杆会被「地面自动改平」压回去）
        boolean rotate = s.speed >= this.ctl.rotateSpeed() || this.rollTicks > 400;
        out.pitch = rotate ? 1.0F : 0.0F;
        float hdg = this.hasHdg ? this.intentHdg : this.patrolHdg;
        float err = Mth.wrapDegrees(hdg - s.heading);
        out.turn = Math.abs(err) > 1.0F ? Math.signum(err) : 0.0F;
        out.actions |= FlightInput.ACT_THROTTLE_UP | FlightInput.ACT_AFTERBURNER;
        this.ctl.resetIntegrals();
    }

    // ---------------------------------------------------------------- 巡逻

    /** 直飞 + 定时掉头（确定性；离基地太远则直接朝基地飞）。 */
    private float patrolHeading(Sensors s) {
        if (--this.legTicks <= 0) {
            this.legTicks = LEG_TICKS;
            double fromBase = Math.hypot(s.x - this.baseX, s.z - this.baseZ);
            if (fromBase > BASE_RADIUS) {
                this.patrolHdg = Mth.wrapDegrees((float) Math.toDegrees(
                        Math.atan2(-(this.baseX - s.x), this.baseZ - s.z)));
            } else {
                this.patrolHdg = Mth.wrapDegrees(this.patrolHdg + 180.0F);
            }
        }
        return this.patrolHdg;
    }

    /** 巡逻高度：取「脚下」与「前方预瞄」的较大者 + 巡航高度，限速跟随。 */
    private double patrolAltitude(Sensors s) {
        double want = Math.max(s.groundY, s.groundAhead) + this.cruiseAlt;
        this.patrolAlt += Mth.clamp(want - this.patrolAlt,
                -TERRAIN_TRACK_RATE, TERRAIN_TRACK_RATE);
        return this.patrolAlt;
    }
}
