package chinese.steel.com.entity.ai.flight;

import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.FlightSpec;
import net.minecraft.util.Mth;

/**
 * <b>技能库</b> —— 闭环机动技能（完成判据 + 中止判据 + 超时）、追击几何、规避。
 *
 * <h2>纪律</h2>
 * <ul>
 *   <li>技能<b>只覆盖</b>控制器已填好的 {@code out.turn / out.pitch}（控制器先跑，技能后盖），
 *       状态机通过 {@link #busy()} 得知技能占用；</li>
 *   <li>每个技能三件套：<b>完成</b>（累积角达标 / 时长到）、<b>中止</b>（地形守卫激活 /
 *       能量不足 / 离地过低）、<b>超时</b>；中止后统一进改出（回平）再回巡航；</li>
 *   <li>⛔ 不用固定 tick 开环脚本 —— 旧特技就是脚本，时长与实际能量解耦。</li>
 * </ul>
 *
 * <h2>关于 loop / immelmann / cobra</h2>
 * 当前飞控物理上做不到（俯仰率上限 ≈3°/t）。按用户裁决「尝试执行」：技能按物理可用
 * 权限去拉，<b>能量 / 高度门槛触发即安全中止并改出</b> —— 不假装能做，也不硬撑到失速。
 */
final class FlightSkills {

    /** 改出最长时长（tick）。 */
    private static final int RECOVER_TICKS = 480;
    /** climb / dive 未指定时长时的默认保持（tick）。 */
    private static final int CLIMB_DEFAULT_TICKS = 200;
    private static final int DIVE_DEFAULT_TICKS = 200;
    private static final int ZOOM_MAX_TICKS = 90;
    private static final int LOOP_MAX_TICKS = 400;
    private static final int COBRA_HOLD_TICKS = 60;
    private static final int COBRA_MAX_TICKS = 240;
    /** 能量中止门槛：速度低于 vSafe × 0.90。 */
    private static final float ENERGY_FLOOR = 0.90F;
    /**
     * 高能量动作（loop / immelmann / cobra）的中止门槛：vSafe × 1.08。
     *
     * <p>必须比通用门槛早：等速度跌到 0.90·vSafe 时机头已拉到 50~60°、几乎没有能量，
     * 改出要几百 tick 才拉得回平飞（离线台 F-22/F-14 实测 240 tick 内回不平）。
     */
    private static final float ATTEMPT_ENERGY = 1.08F;
    /** 机动中止的最低离地高度（格）。 */
    private static final double MANEUVER_MIN_AGL = 40.0D;
    /** 横滚离地门槛（格）：滚一圈约掉 40~50 格。 */
    private static final double ROLL_MIN_AGL = 110.0D;
    /** 急转 / 盘旋离地门槛（格）。 */
    private static final double TURN_MIN_AGL = 95.0D;
    private static final float BREAK_BANK_DEG = 60.0F;
    private static final float ZOOM_PITCH_DEG = 40.0F;
    private static final float COBRA_PITCH_DEG = 85.0F;

    /** 规避坡度（度）：一次规避压住一个方向。 */
    private static final float EVADE_BANK_DEG = 60.0F;
    /** 同一规避方向最多保持（tick）：到点换向，避免绕出战场。 */
    private static final int EVADE_MAX_HOLD_TICKS = 80;
    private static final double EVADE_DIVE_AGL = 130.0D;
    private static final double EVADE_HOLD_AGL = 60.0D;

    // ---- 机动状态 ----
    private FlightStack.Maneuver active = FlightStack.Maneuver.NONE;
    private int paramA;
    private int paramB;
    private boolean right;
    private int ticks;
    private int subPhase;
    private float accum;
    private float prevHeading;
    private boolean recovering;
    private int recoverTicks;
    /** 改出稳定判据连续成立的 tick 数。 */
    private int settleTicks;
    private String lastResult = "";

    // ---- 规避状态 ----
    private boolean evading;
    private float evadeSign = 1.0F;
    private int evadeHeld;

    boolean busy() {
        return this.active != FlightStack.Maneuver.NONE || this.recovering;
    }

    FlightStack.Maneuver current() {
        return this.active;
    }

    boolean recovering() {
        return this.recovering;
    }

    boolean evading() {
        return this.evading;
    }

    /** 最近一次机动结果（完成 / 中止原因），离线台断言用。 */
    String lastResult() {
        return this.lastResult;
    }

    /** 回到初始态（地面 / 被接管时调用）。 */
    void reset() {
        this.active = FlightStack.Maneuver.NONE;
        this.recovering = false;
        this.evading = false;
        this.ticks = 0;
        this.subPhase = 0;
        this.accum = 0.0F;
        this.evadeHeld = 0;
    }

    void start(FlightStack.Maneuver m, int a, int b, boolean r, FlightStack.Sensors s) {
        // 离地高度是**起飞前门槛**（动作要掉的高度 + 余量），不是每 tick 的中止条件 ——
        // 旧实现每 tick 查 110 格，横滚滚到一半就因掉高被中止。
        double agl = s.y - s.groundY;
        double need = switch (m) {
            case ROLL -> ROLL_MIN_AGL;
            case BREAK, ORBIT -> TURN_MIN_AGL;
            default -> MANEUVER_MIN_AGL;
        };
        if (agl < need) {
            this.lastResult = "高度不足";
            this.active = FlightStack.Maneuver.NONE;
            this.recovering = false;
            return;
        }
        this.active = m;
        this.paramA = a;
        this.paramB = b;
        this.right = r;
        this.ticks = 0;
        this.subPhase = 0;
        this.accum = 0.0F;
        this.prevHeading = s.heading;
        this.recovering = false;
        this.recoverTicks = 0;
        this.settleTicks = 0;
        this.lastResult = "";
    }

    /** 中止当前机动并转入改出。 */
    void abort(String reason) {
        if (this.active != FlightStack.Maneuver.NONE) {
            this.lastResult = reason;
            this.active = FlightStack.Maneuver.NONE;
            this.recovering = true;
            this.recoverTicks = 0;
            this.settleTicks = 0;
            this.subPhase = 0;
        }
    }

    private void finish(String reason) {
        this.lastResult = reason;
        this.active = FlightStack.Maneuver.NONE;
        this.recovering = true;
        this.recoverTicks = 0;
        this.settleTicks = 0;
        this.subPhase = 0;
    }

    /** 机动期间的速度目标（跃升收油换高度，其余保持巡航）。 */
    float speedTarget(FlightController ctl) {
        return this.active == FlightStack.Maneuver.ZOOM ? ctl.vSafe() * 0.95F : ctl.cruiseSpeed();
    }

    /** 推进机动 / 改出：直接覆盖 {@code out.turn / out.pitch}（控制器已先填好）。 */
    void tick(FlightModel model, FlightSpec spec, FlightStack.Sensors s, FlightController ctl,
              FlightStack.Command out) {
        if (this.active == FlightStack.Maneuver.NONE && !this.recovering) {
            return;
        }
        float rateRoll = model.rateRollDeg();
        float rollRateMax = Math.max(1.0F, spec.wing().zTurnRate());
        double agl = s.y - s.groundY;
        this.ticks++;

        if (this.recovering) {
            out.turn = FlightController.levelTurn(s.bankDeg, rateRoll, rollRateMax);
            // 改出也要管俯仰：筋斗 / 眼镜蛇中止时机头可能还在 60~80°，只回平机翼
            // 的话俯仰由高度环慢慢收，回不到平飞（离线台实测 F-22/F-14 回平失败）。
            if (Math.abs(s.pitchDeg) > 10.0F) {
                out.pitch = FlightController.pitchToward(0.0F, s.pitchDeg, s.upY);
                ctl.resetIntegrals();
            }
            this.recoverTicks++;
            // 完成判据要「稳定」而不是「路过」：俯仰角速度也要收敛，且连续 10 tick 成立。
            // 否则俯仰下穿 10° 的瞬间就交回高度环，姿态会来回拉。
            boolean settled = Math.abs(s.bankDeg) < 3.5F && Math.abs(s.pitchDeg) < 10.0F
                    && Math.abs(rateRoll) < 2.0F && Math.abs(model.ratePitchDeg()) < 1.0F;
            this.settleTicks = settled ? this.settleTicks + 1 : 0;
            if (this.settleTicks >= 10 || this.recoverTicks > RECOVER_TICKS) {
                this.recovering = false;
            }
            return;
        }

        // ---- 通用中止判据：地形守卫 / 离地过低 ----
        if (ctl.terrainActive() || agl < FlightController.PULL_UP_AGL) {
            abort("地形中止");
            return;
        }
        if (agl < MANEUVER_MIN_AGL) {
            abort("离地过低");
            return;
        }
        boolean energyLow = s.speed < ctl.vSafe() * ENERGY_FLOOR;
        boolean attemptLow = s.speed < ctl.vSafe() * ATTEMPT_ENERGY;

        switch (this.active) {
            case ROLL -> {
                int count = Math.max(1, this.paramA);
                this.accum += Math.abs(rateRoll);
                float remain = 360.0F * count - this.accum;
                if (remain <= 0.5F) {
                    finish("完成");
                    break;
                }
                if (this.ticks > 120 * count) {
                    abort("超时");
                    break;
                }
                float cmd = Mth.clamp(remain / rollRateMax, 0.20F, 1.0F);
                out.turn = this.right ? cmd : -cmd;
                ctl.resetIntegrals();
            }
            case BREAK -> {
                float target = this.right ? BREAK_BANK_DEG : -BREAK_BANK_DEG;
                out.turn = FlightController.holdBank(target, s.bankDeg, rateRoll, rollRateMax);
                this.accum += Math.abs(Mth.wrapDegrees(s.heading - this.prevHeading));
                this.prevHeading = s.heading;
                if (this.accum >= 180.0F) {
                    finish("完成");
                } else if (this.ticks > 600) {
                    abort("超时");
                }
            }
            case ORBIT -> {
                float bank = Mth.clamp(this.paramA, 15.0F, 60.0F);
                float target = this.right ? bank : -bank;
                out.turn = FlightController.holdBank(target, s.bankDeg, rateRoll, rollRateMax);
                this.accum += Math.abs(Mth.wrapDegrees(s.heading - this.prevHeading));
                this.prevHeading = s.heading;
                int turns = Math.max(1, this.paramB);
                if (this.accum >= 360.0F * turns) {
                    finish("完成");
                } else if (this.ticks > 2000 * turns) {
                    abort("超时");
                }
            }
            case CLIMB -> {
                float angle = Mth.clamp(this.paramA, 5.0F, 60.0F);
                out.pitch = FlightController.pitchToward(angle, s.pitchDeg, s.upY);
                ctl.resetIntegrals();
                if (energyLow || s.speed < ctl.vSafe() * 1.05F) {
                    abort("能量不足");
                    break;
                }
                if (this.ticks >= (this.paramB > 0 ? this.paramB : CLIMB_DEFAULT_TICKS)) {
                    finish("完成");
                }
            }
            case DIVE -> {
                float angle = Mth.clamp(this.paramA, 5.0F, 60.0F);
                out.pitch = FlightController.pitchToward(-angle, s.pitchDeg, s.upY);
                ctl.resetIntegrals();
                if (agl < 60.0D) {
                    abort("离地过低");
                    break;
                }
                if (this.ticks >= (this.paramB > 0 ? this.paramB : DIVE_DEFAULT_TICKS)) {
                    finish("完成");
                }
            }
            case ZOOM -> {
                out.pitch = FlightController.pitchToward(ZOOM_PITCH_DEG, s.pitchDeg, s.upY);
                ctl.resetIntegrals();
                if (s.speed < ctl.vSafe() * 1.12F || this.ticks > ZOOM_MAX_TICKS) {
                    finish("完成");
                }
            }
            case LOOP -> {
                // 尝试：全程拉杆累积俯仰 360°。物理做不到时由能量 / 高度门槛安全中止。
                out.pitch = 1.0F;
                this.accum += Math.abs(model.ratePitchDeg());
                ctl.resetIntegrals();
                if (attemptLow || agl < MANEUVER_MIN_AGL || this.ticks > LOOP_MAX_TICKS) {
                    abort("能量/高度不足");
                } else if (this.accum >= 360.0F) {
                    finish("完成");
                }
            }
            case IMMELMANN -> {
                if (this.subPhase == 0) {
                    out.pitch = 1.0F;
                    this.accum += Math.abs(model.ratePitchDeg());
                    ctl.resetIntegrals();
                    if (attemptLow || agl < MANEUVER_MIN_AGL || this.ticks > LOOP_MAX_TICKS) {
                        abort("能量/高度不足");
                    } else if (this.accum >= 180.0F) {
                        this.subPhase = 1;
                        this.accum = 0.0F;
                    }
                } else {
                    out.pitch = FlightController.pitchToward(0.0F, s.pitchDeg, s.upY);
                    out.turn = this.right ? 1.0F : -1.0F;
                    this.accum += Math.abs(rateRoll);
                    if (this.accum >= 180.0F) {
                        finish("完成");
                    } else if (this.ticks > LOOP_MAX_TICKS + 200 || attemptLow) {
                        abort("超时");
                    }
                }
            }
            case COBRA -> {
                out.pitch = FlightController.pitchToward(COBRA_PITCH_DEG, s.pitchDeg, s.upY);
                ctl.resetIntegrals();
                if (attemptLow || agl < MANEUVER_MIN_AGL || this.ticks > COBRA_MAX_TICKS) {
                    abort("能量/高度不足");
                    break;
                }
                if (this.subPhase == 0) {
                    if (s.pitchDeg >= COBRA_PITCH_DEG - 3.0F) {
                        this.subPhase = 1;
                        this.accum = 0.0F;
                    }
                } else {
                    this.accum += 1.0F;
                    if (this.accum >= COBRA_HOLD_TICKS) {
                        finish("完成");
                    }
                }
            }
            default -> {
            }
        }
    }

    // ---------------------------------------------------------------- 规避

    /**
     * 规避：单方向急转 + 分层高度策略（高于 130 压 8° 换速度 / 低于 60 抬头 / 其余保持）。
     *
     * <p>⛔ 不在一波之内中途翻面（旧实现每 22 tick 翻面 = 持续来袭时 300 tick 翻转 13 次，
     * 实机表现「极其不稳定」）。方向只在「新一轮规避」或「同向已保持 80 tick」时换。
     */
    void evade(FlightModel model, FlightSpec spec, FlightStack.Sensors s, FlightController ctl,
               FlightStack.Command out, boolean requested) {
        if (!requested) {
            this.evading = false;
            return;
        }
        if (!this.evading || ++this.evadeHeld >= EVADE_MAX_HOLD_TICKS) {
            this.evading = true;
            this.evadeHeld = 0;
            this.evadeSign = -this.evadeSign;
        }
        float rateRoll = model.rateRollDeg();
        float rollRateMax = Math.max(1.0F, spec.wing().zTurnRate());
        double agl = s.y - s.groundY;
        // 坡度包线：低速 / 低空降坡（与 FlightStack 同口径）—— 规避是生存动作，
        // 更不能因为坡度太大把自己转到掉高度
        float cap = s.speed < ctl.vSafe() * 1.15F ? 30.0F : EVADE_BANK_DEG;
        if (agl < 60.0D) {
            cap = Math.min(cap, 30.0F);
        }
        out.turn = FlightController.holdBank(Math.min(EVADE_BANK_DEG, cap) * this.evadeSign,
                s.bankDeg, rateRoll, rollRateMax);
        float pitchTarget = agl > EVADE_DIVE_AGL ? -8.0F : (agl < EVADE_HOLD_AGL ? 6.0F : 0.0F);
        out.pitch = FlightController.pitchToward(pitchTarget, s.pitchDeg, s.upY);
        ctl.resetIntegrals();
        out.actions |= FlightInput.ACT_THROTTLE_UP | FlightInput.ACT_AFTERBURNER;
    }

    // ---------------------------------------------------------------- 追击几何（纯函数）

    /**
     * 前置追踪航向：0.7 倍部分前置 + 近距（&lt;120 格）瞄准点沿目标速度反向后移 15 格
     * —— 追「尾巴」不追「机身」，配合速度匹配让 bot 稳定滑入尾后跟踪位。
     */
    static float pursueHeading(FlightStack.Sensors s, double tx, double tz, double tvx, double tvz) {
        double dx = tx - s.x;
        double dz = tz - s.z;
        double dist = Math.max(1.0D, Math.hypot(dx, dz));
        double tGo = Math.min(160.0D, dist / Math.max(0.75D, s.speed));
        double lx = tx + tvx * tGo * 0.7D;
        double lz = tz + tvz * tGo * 0.7D;
        double tSpdH = Math.hypot(tvx, tvz);
        if (dist < 120.0D && tSpdH > 0.1D) {
            lx -= tvx / tSpdH * 15.0D;
            lz -= tvz / tSpdH * 15.0D;
        }
        return Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-(lx - s.x), lz - s.z)));
    }

    /** 追击高度：咬目标高度，但下限 = 本机巡逻离地高度（两侧地面取大）。 */
    static double pursueAltitude(FlightStack.Sensors s, double ty, double tGroundY, double cruiseAlt) {
        return Math.max(ty, Math.max(Math.max(s.groundY, s.groundAhead), tGroundY) + cruiseAlt);
    }

    /** 追击速度：150 格外用战斗包线；近距与目标速度匹配 + 闭合速度阻尼。 */
    static float pursueSpeed(FlightStack.Sensors s, double tx, double tz, double tvx, double tvz,
                             float vSafe, float combatSpeed) {
        double hd2 = (tx - s.x) * (tx - s.x) + (tz - s.z) * (tz - s.z);
        if (hd2 >= 150.0D * 150.0D) {
            return combatSpeed;
        }
        float tgt = (float) Math.hypot(tvx, tvz);
        float closure = Math.max(0.0F, s.speed - tgt);
        return Mth.clamp(tgt + (hd2 > 60.0D * 60.0D ? 0.15F : 0.0F) - closure * 0.4F,
                vSafe * 1.05F, combatSpeed);
    }
}
