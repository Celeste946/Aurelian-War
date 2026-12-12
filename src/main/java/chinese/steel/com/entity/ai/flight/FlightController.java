package chinese.steel.com.entity.ai.flight;

import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.FlightSpec;
import net.minecraft.util.Mth;

/**
 * <b>控制器层</b> —— 把（航向 / 高度 / 速度）目标变成三轴杆量与动作位。
 *
 * <h2>定位</h2>
 * 本层是重写中<b>唯一沿用旧实现的部分</b>：内环骨架（升力指令俯仰 PI + 滚转 PD +
 * 能量平衡油门）已被离线台反复验证，改动它的风险远大于收益。重写的是它<b>之上</b>的
 * 状态机、技能库与地形守卫。
 *
 * <h2>控制结构</h2>
 * <pre>
 *   航向目标 ─(4t 延迟 + τ=0.35s)─► 坡度指令 ──► 滚转 PD ──► 滚转杆
 *   高度目标 ─(4t 延迟 + τ=0.35s)─► 航迹角指令 ─┐
 *                                               ├─► 升力指令 ─► 迎角 [0,αMax] ─► 机头俯仰 ─► 俯仰 PI ─► 俯仰杆
 *   速度目标 ─► 能量平衡前馈 ─► 油门按键 ───────┘
 * </pre>
 * ⛔ 平滑只加在目标量上，不加在杆量输出上（加在输出上滚转回路阻尼比会掉到 0.25）。
 *
 * <h2>地形守卫（滞回 + 最短驻留 + 受限转向）</h2>
 * 旧实现在 {@code terrainAhead < probe×0.75} 时每 tick 判定：真实地形下该标志<b>逐 tick
 * 闪烁</b>，转向指令在「转」与 {@code bankCmd=0} 之间跳变 —— 实机表现为「来回摆 +
 * 转了被拉回/改平」。本层改为：进入阈值 0.60、退出阈值 0.85、最短驻留 25 tick；
 * 守卫激活期间<b>允许 ≤30° 的受限转向</b>（边爬边转），不再强制改平。
 */
final class FlightController {

    /** 反应延迟（tick）。 */
    private static final int REACTION_TICKS = 4;
    /** 目标量平滑时间常数（秒）。 */
    private static final float REF_TAU = 0.35F;
    /** 俯仰 P 增益：误差 11° 满杆。 */
    private static final float PITCH_GAIN = 0.09F;
    /** 俯仰积分增益（杆量 / 度·tick）。 */
    private static final float PITCH_I = 0.006F;
    /** 俯仰积分限幅（杆量）。 */
    private static final float PITCH_I_MAX = 0.8F;
    /** 坡度 P 增益（度/tick 每度）。 */
    private static final float ROLL_GAIN = 1.0F;
    /** 滚转率 D 增益（必须 <0.5，否则在目标坡度附近等幅振荡）。 */
    private static final float ROLL_DAMP = 0.35F;
    /** 高度误差 → 航迹角（度/格）。 */
    private static final float ALT_GAIN = 0.5F;
    /** 垂直速度 → 航迹角（度 / (格/tick)）。 */
    private static final float VS_DAMP = 4.0F;
    /** 航迹角回路时间常数（tick）。 */
    private static final float PATH_TAU = 15.0F;
    /** 航向误差 → 坡度（度/度）。 */
    private static final float BANK_PER_DEG = 1.0F;
    /** 航向死区（度）：确定性栈里只用来防抖，不制造可见偏差。 */
    private static final float HDG_DEADBAND = 1.0F;
    /** 速度回路时间常数（tick）。 */
    private static final float SPEED_TAU = 40.0F;
    /** 油门按键死区（油门量）。 */
    private static final float THROTTLE_BAND = 0.06F;
    /** 低于该离地高度且在下沉 → 强制拉起（格）。 */
    static final double PULL_UP_AGL = 14.0D;
    /** 速度保护用的迎角（度）。 */
    private static final float SAFE_ALPHA_DEG = 12.0F;
    /** 巡航速度 = vLevel × 0.90（配平速度以下，α≈+3°）。 */
    private static final float CRUISE_FRACTION = 0.90F;
    /** 爬升速度 = vLevel × 0.88。 */
    private static final float CLIMB_FRACTION = 0.88F;
    /** 追击速度 = vLevel × 0.97。⛔ 不得 ≥1.0：越过配平速度后平飞需负迎角，
     *  而迎角只取 [0, αMax]（升力「减不下来」），高度会失控上飘。 */
    private static final float COMBAT_FRACTION = 0.97F;
    /** 高度积分增益（每度航迹角残差 / tick）。积分源必须是航迹角残差而不是高度误差
     *  —— 下沉权限天生弱于爬升，积高度误差会做慢幅极限环。 */
    private static final float ALT_I = 0.004F;
    /** 高度积分限幅（度航迹角）。 */
    private static final float ALT_I_MAX = 1.5F;
    /** 高度积分只在稳态小误差区工作（格）。 */
    private static final float ALT_I_ERR_MAX = 10.0F;

    /** 地形守卫：进入阈值（terrainAhead / probe）。 */
    private static final double TERRAIN_ENTER = 0.60D;
    /** 地形守卫：退出阈值。 */
    private static final double TERRAIN_EXIT = 0.85D;
    /** 地形守卫：最短驻留（tick）。 */
    private static final int TERRAIN_MIN_DWELL = 25;
    /** 地形守卫激活期间的坡度上限（度）：边爬边转，不再改平。 */
    private static final float TERRAIN_BANK_MAX_DEG = 30.0F;

    private final float pitchLimitDeg;

    // ---- 目标量延迟 + 平滑 ----
    private final float[] hdgQ = new float[REACTION_TICKS];
    private final float[] altQ = new float[REACTION_TICKS];
    private int qi;
    private float hdgRefS;
    private float altRefS;

    // ---- 积分项 ----
    private float pitchInt;
    private float altInt;

    // ---- 速度包线（每 tick 按当前 FlightSpec 刷新：F-14 后掠角会换表）----
    private float vLevel;
    private float vSafe;
    private float cruiseSpeed;
    private float climbSpeed;
    private float combatSpeed;
    private float rotateSpeed;

    // ---- 地形守卫 ----
    private boolean terrainActive;
    private int terrainDwell;

    FlightController(float pitchLimitDeg, float heading, double altTarget) {
        this.pitchLimitDeg = pitchLimitDeg;
        this.hdgRefS = heading;
        this.altRefS = (float) altTarget;
        for (int i = 0; i < REACTION_TICKS; i++) {
            this.hdgQ[i] = heading;
            this.altQ[i] = (float) altTarget;
        }
    }

    float vLevel() {
        return this.vLevel;
    }

    float vSafe() {
        return this.vSafe;
    }

    float cruiseSpeed() {
        return this.cruiseSpeed;
    }

    float climbSpeed() {
        return this.climbSpeed;
    }

    float combatSpeed() {
        return this.combatSpeed;
    }

    float rotateSpeed() {
        return this.rotateSpeed;
    }

    /** 地形守卫当前是否激活（技能库据此中止动作）。 */
    boolean terrainActive() {
        return this.terrainActive;
    }

    /** 地面阶段 / 机动接管时清积分，避免旧偏置带进下一段。 */
    void resetIntegrals() {
        this.pitchInt = 0.0F;
        this.altInt = 0.0F;
    }

    void refreshEnvelope(FlightSpec spec) {
        FlightSpec.Wing wing = spec.wing();
        float kMin = Math.max(1.0E-5F, wing.airDragKMin());
        float ld = Math.max(0.1F, wing.liftToDragK());
        this.vLevel = (float) Math.sqrt(FlightModel.GRAVITY / (kMin * ld));
        float sinSafe = (float) Math.abs(Math.sin(Math.toRadians(SAFE_ALPHA_DEG)));
        float kSafe = (wing.airDragKMax() - wing.airDragKMin()) * sinSafe + wing.airDragKMin();
        float liftSafe = kSafe * (ld + 2.0F * SAFE_ALPHA_DEG / wing.angleOfAttackMax());
        this.vSafe = (float) Math.sqrt(FlightModel.GRAVITY / Math.max(1.0E-5F, liftSafe));
        float vCap = spec.aero().maxSpeed() * 0.86F;
        this.cruiseSpeed = Math.min(vCap, this.vLevel * CRUISE_FRACTION);
        this.climbSpeed = Math.min(vCap, this.vLevel * CLIMB_FRACTION);
        this.combatSpeed = Math.min(vCap, this.vLevel * COMBAT_FRACTION);
        this.rotateSpeed = spec.ground().rotateSpeed();
    }

    /**
     * 外环 + 内环：目标 → 杆量与动作位。
     *
     * @param hdgTarget   航向目标（MC 度）
     * @param altTarget   高度目标（格）
     * @param speedTarget 速度目标（格/tick）
     * @param bankCapDeg  坡度上限（度）
     */
    void control(FlightModel model, FlightSpec spec, FlightStack.Sensors s, FlightStack.Command out,
                 float hdgTarget, double altTarget, float speedTarget, float bankCapDeg) {
        float rateRoll = model.rateRollDeg();
        float rollRateMax = Math.max(1.0F, spec.wing().zTurnRate());
        double agl = s.y - s.groundY;

        // ---- 目标量：反应延迟（4 tick 前的自己）+ 一阶平滑 ----
        float k = 1.0F - (float) Math.exp(-0.05D / REF_TAU);
        int read = (this.qi + 1) % REACTION_TICKS;
        this.hdgRefS += Mth.wrapDegrees(this.hdgQ[read] - this.hdgRefS) * k;
        this.altRefS += (this.altQ[read] - this.altRefS) * k;
        this.hdgQ[this.qi] = hdgTarget;
        this.altQ[this.qi] = (float) altTarget;
        this.qi = (this.qi + 1) % REACTION_TICKS;

        // ---- 外环：航向 → 坡度 ----
        float hdgErr = Mth.wrapDegrees(this.hdgRefS - s.heading);
        float bankCmd = Math.abs(hdgErr) < HDG_DEADBAND ? 0.0F
                : Mth.clamp(hdgErr * BANK_PER_DEG, -bankCapDeg, bankCapDeg);

        // ---- 地形守卫（滞回 + 最短驻留 + 受限转向）----
        boolean terrain = this.guardUpdate(s);
        if (terrain) {
            bankCmd = Mth.clamp(bankCmd, -TERRAIN_BANK_MAX_DEG, TERRAIN_BANK_MAX_DEG);
        }

        // ---- 外环：高度 → 航迹角 ----
        float altErr = this.altRefS - (float) s.y;
        float gammaNow = (float) Math.toDegrees(Math.asin(
                Mth.clamp(s.vy / Math.max(s.speed, 1.0E-3F), -1.0F, 1.0F)));
        float gammaBase = Mth.clamp(altErr * ALT_GAIN - s.vy * VS_DAMP, -6.0F, 9.0F);
        if (!terrain && s.speed >= this.vSafe && Math.abs(altErr) < ALT_I_ERR_MAX) {
            this.altInt = Mth.clamp(
                    this.altInt * 0.998F + (gammaBase - gammaNow) * ALT_I,
                    -ALT_I_MAX, ALT_I_MAX);
        } else {
            this.altInt *= 0.98F;
        }
        float gamma = Mth.clamp(gammaBase + this.altInt, -6.0F, 9.0F);

        if (terrain) {
            float urgency = 1.0F - (float) Mth.clamp(s.terrainAhead / (s.probe * TERRAIN_EXIT), 0.0D, 1.0D);
            gamma = Math.max(gamma, 14.0F + 14.0F * urgency);
            if (agl < PULL_UP_AGL) {
                gamma = Math.max(gamma, Math.min(16.0F, this.pitchLimitDeg * 0.85F));
            }
        } else if (agl < PULL_UP_AGL && s.vy < -0.02F) {
            gamma = Math.max(gamma, 8.0F);
        }

        // ---- 速度保护：太慢时松杆换速度 ----
        if (s.speed < this.vSafe) {
            gamma = Math.min(gamma, 4.0F);
        }
        if (s.speed < this.vSafe * 0.85F) {
            gamma = -5.0F;
            bankCmd = 0.0F;
        }

        // ---- 油门：能量平衡前馈（⛔ 不能「慢了就按住加」：油门是积分器）----
        float target = speedTarget;
        if (terrain || s.speed < this.vSafe * 1.05F) {
            target = 99.0F;
        }
        float thrustReq = model.lastDrag()
                + FlightModel.GRAVITY * Mth.sin(gammaNow * Mth.DEG_TO_RAD)
                + (target - s.speed) / SPEED_TAU;
        boolean afterburner = thrustReq > spec.wing().thrust();
        float thrustMax = spec.wing().thrust() * (afterburner ? spec.wing().thrustK() : 1.0F);
        float thrErr = Mth.clamp(thrustReq / thrustMax, 0.0F, 1.0F) - model.throttle();
        if (thrErr > THROTTLE_BAND) {
            out.actions |= FlightInput.ACT_THROTTLE_UP;
        } else if (thrErr < -THROTTLE_BAND) {
            out.actions |= FlightInput.ACT_THROTTLE_DOWN;
        }
        if (afterburner) {
            out.actions |= FlightInput.ACT_AFTERBURNER;
        }

        // ---- 内环：俯仰 PI（升力指令）、滚转 PD ----
        float alphaCmd = alphaForPath(model, spec, s, gamma, gammaNow, afterburner);
        float pitchCmd = (float) Math.toDegrees(Math.asin(Mth.clamp(
                Math.cos(alphaCmd * Mth.DEG_TO_RAD) * Math.sin(gammaNow * Mth.DEG_TO_RAD)
                        + Math.sin(alphaCmd * Mth.DEG_TO_RAD) * s.upY, -1.0F, 1.0F)));
        float invert = Mth.clamp(s.upY * 4.0F, -1.0F, 1.0F);
        float pitchErr = pitchCmd - s.pitchDeg;
        this.pitchInt = Mth.clamp(this.pitchInt + pitchErr * PITCH_I, -PITCH_I_MAX, PITCH_I_MAX);
        out.pitch = Mth.clamp((pitchErr * PITCH_GAIN + this.pitchInt) * invert, -1.0F, 1.0F);
        out.turn = holdBank(bankCmd, s.bankDeg, rateRoll, rollRateMax);
    }

    /** 地形守卫：进入 0.60 / 退出 0.85 / 最短驻留 25 tick（滞回消掉逐 tick 闪烁）。 */
    private boolean guardUpdate(FlightStack.Sensors s) {
        double ratio = s.probe > 1.0D ? s.terrainAhead / s.probe : 1.0D;
        if (this.terrainActive) {
            this.terrainDwell++;
            if (ratio > TERRAIN_EXIT && this.terrainDwell >= TERRAIN_MIN_DWELL) {
                this.terrainActive = false;
                this.terrainDwell = 0;
            }
        } else if (ratio < TERRAIN_ENTER) {
            this.terrainActive = true;
            this.terrainDwell = 0;
        }
        return this.terrainActive;
    }

    // ---------------------------------------------------------------- 零件（静态，纯函数）

    /** 保持指定坡度的滚转指令（角速率直控，P + D）。 */
    static float holdBank(float target, float bank, float rateRoll, float rateMax) {
        float err = Mth.wrapDegrees(target - bank);
        float rateCmd = err * ROLL_GAIN - rateRoll * ROLL_DAMP;
        return Mth.clamp(rateCmd / rateMax, -1.0F, 1.0F);
    }

    /** 改平（机翼回 0）的滚转指令。 */
    static float levelTurn(float bank, float rateRoll, float rateMax) {
        if (Math.abs(bank) < 1.5F && Math.abs(rateRoll) < 1.0F) {
            return 0.0F;
        }
        float rateCmd = -(bank * ROLL_GAIN + rateRoll * ROLL_DAMP);
        return Mth.clamp(rateCmd / rateMax, -1.0F, 1.0F);
    }

    /** 俯仰 P 杆量（技能库直接压机头用）：误差 → 杆量，带倒飞语义换算。 */
    static float pitchToward(float pitchTargetDeg, float pitchDeg, float upY) {
        float invert = Mth.clamp(upY * 4.0F, -1.0F, 1.0F);
        return Mth.clamp((pitchTargetDeg - pitchDeg) * PITCH_GAIN * invert, -1.0F, 1.0F);
    }

    /**
     * 航迹角指令 → 迎角指令（度，恒在 {@code [0, αMax]} 内）。
     *
     * <p>⛔ 迎角只用正半轴：本模型升力在 α=0 是极小值（负迎角侧 k 随 |sin α| 增长），
     * 同一升力目标常有两个根（正侧稳定、负侧不稳定）；「减升力」一律取 α=0，
     * 下沉靠这个有限能力 + 收油门完成。
     */
    private static float alphaForPath(FlightModel model, FlightSpec spec, FlightStack.Sensors s,
                                      float gammaCmd, float gammaNow, boolean afterburner) {
        if (s.upY < 0.2F) {
            return 0.0F;
        }
        FlightSpec.Wing wing = spec.wing();
        float thrustAccel = wing.thrust() * model.throttle() * (afterburner ? wing.thrustK() : 1.0F);
        float gammaDot = (gammaCmd - gammaNow) / PATH_TAU;
        float liftDes = (float) ((s.speed * Math.toRadians(gammaDot)
                + FlightModel.GRAVITY * Math.cos(Math.toRadians(gammaNow))
                - thrustAccel * Math.sin(Math.toRadians(s.pitchDeg))) / Math.max(s.upY, 0.35F));
        return alphaForLift(spec, s.speed, liftDes, s.y);
    }

    /** 升力指令 → 迎角（度）：{@code [0, αMax]} 上的单调反查（二分）。 */
    private static float alphaForLift(FlightSpec spec, float airspeed, float liftDes, double alt) {
        FlightSpec.Wing wing = spec.wing();
        float ceiling = wing.ceiling();
        double scaleAir = alt > 64.0D && ceiling > 64.0F
                ? Math.sqrt(Math.max(0.0D, ceiling - alt) / (ceiling - 64.0D)) : 1.0D;
        scaleAir = Mth.clamp((float) scaleAir, 0.001F, 1.0F);
        float v2 = Math.max(1.0E-3F, airspeed * airspeed);
        if (liftDes <= liftAt(wing, v2, scaleAir, 0.0F)) {
            return 0.0F;
        }
        float aMax = wing.angleOfAttackMax();
        if (liftDes >= liftAt(wing, v2, scaleAir, aMax)) {
            return aMax;
        }
        float lo = 0.0F;
        float hi = aMax;
        for (int i = 0; i < 12; i++) {
            float mid = (lo + hi) * 0.5F;
            if (liftAt(wing, v2, scaleAir, mid) < liftDes) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return (lo + hi) * 0.5F;
    }

    /** {@code FlightModel} 的升力加速度（方块/tick²），α 单位为度。 */
    private static float liftAt(FlightSpec.Wing wing, float v2, double scaleAir, float alphaDeg) {
        double sin = Math.abs(Math.sin(Math.toRadians(alphaDeg)));
        double k = (wing.airDragKMax() - wing.airDragKMin()) * sin + wing.airDragKMin();
        double liftAlpha = Mth.clamp(alphaDeg, -wing.angleOfAttackMax(), wing.angleOfAttackMax());
        return (float) (v2 * k * (wing.liftToDragK() * scaleAir
                + 2.0D * scaleAir * liftAlpha / wing.angleOfAttackMax()));
    }
}
