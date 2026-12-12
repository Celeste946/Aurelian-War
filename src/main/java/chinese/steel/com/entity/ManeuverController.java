package chinese.steel.com.entity;

import net.minecraft.util.Mth;

/**
 * <b>J-20 机动动作系统</b>：把现实战斗机的典型机动做成可触发的参数化脚本。
 *
 * <h2>设计原则（为什么不直接改姿态）</h2>
 * 机动不是瞬移姿态，而是<b>服务端每 tick 生成一份 {@link FlightInput}</b> 注入
 * 现有电传增稳层（FBW），物理/轨迹仍由 {@link FlightModel} 的升力、阻力、风标、
 * 协调转弯真实积分——所以姿态与轨迹天然符合气动特征（筋斗顶点掉速、盘旋的
 * 协调转弯、失速的风标前倒都由物理自己发生，脚本只给杆量）。
 *
 * <p>客户端零改动：J-20 走「输入中转」架构，服务端把机动输入经 {@code DATA_IN_*}
 * 广播，客户端用同一份输入 + 同一份 {@code DATA_MANEUVER} 覆写位跑同一份物理，
 * 轨迹构造上一致。
 *
 * <h2>触发与切换</h2>
 * <ul>
 *   <li>触发：{@code /j20 maneuver <动作> [参数...]}（仅当前驾驶员；聊天命令，
 *       不新增任何按键）；动作在飞行中启动，地面/参数越界/速度或高度不足
 *       一律拒绝并给出具体原因；</li>
 *   <li>切换：一次只执行一个动作。运行中新请求被拒绝（提示用
 *       {@code /j20 maneuver abort} 先中断）；</li>
 *   <li>衔接：动作结束交还手动操控（{@link FlightModel#maneuverMode} 复位为 0）；玩家任一显著杆量（|pitch|/|turn|&gt;0.35 或
 *       |yaw|&gt;0.6）即刻打断，提示「手动接管」；</li>
 *   <li>健壮性：每个动作有 600 tick（30 s）超时保护，超时自动中断；无驾驶员 /
 *       机体坠毁时 {@code J20Entity} 会主动 abort。</li>
 * </ul>
 *
 * <h2>动作与参数</h2>
 * <pre>
 *   climb  &lt;angle 5~60&gt; [ticks 20~600]   爬升并保持俯仰角
 *   dive   &lt;angle 5~60&gt; [ticks]           俯冲并保持
 *   roll   &lt;count 1~10&gt;                   横滚 N 圈（速率通道，滚够角度自停）
 *   loop                                 筋斗（满拉过顶，要求进入速度 ≥1.5、高度 ≥100）
 *   immelmann                            殷麦曼（半筋斗 + 半滚 + 改平，≥1.6）
 *   break  &lt;left|right&gt;                   急转弯 180°（满坡 + 高度保持 + 改平）
 *   orbit  &lt;bank 15~60&gt; [turns 1~20]      盘旋 N 圈（坡度 + 高度保持 + 改平）
 *   cobra                                眼镜蛇（拉到 85°+ → 能量耗尽尾冲 → 改出）
 *   abort                                中断当前机动
 * </pre>
 *
 * <h2>三处结构性修正（2026-11-06 复审，均有离线验证台的数值证据）</h2>
 * <ol>
 *   <li><b>过顶类动作必须走机体俯仰</b>（{@link FlightModel#MANEUVER_BODY_PITCH}）：
 *       FBW 的倒飞俯仰语义（倒扣时 W/S 反转成世界语义）会把筋斗在顶点处的满拉杆
 *       按 {@code levelness} 抵消——实测筋斗在机头 85° 后开始反向低头，最终以
 *       「倒扣 25° 抬头」姿态巡航爬升 437 格、600 tick 超时。<b>不解除这条语义，
 *       筋斗/殷麦曼在物理上做不出来</b>；</li>
 *   <li><b>坡度参数按当前 bankLimit 换算</b>：A/D 通道的归一化输入会被
 *       {@code bankLimit = clamp(v·bankPerSpeed, 40, 68)} 缩放，脚本若写死
 *       「/55」的换算，高速段实际坡度超出命令值 24%（实测 orbit 45 → 55.6°、
 *       orbit 30 → 37.1°）；</li>
 *   <li><b>结束必须改平、且保持高度</b>：break/orbit 的终止条件只数航向，达标时
 *       机翼仍压在 60° 坡里，「完成」之后飞机继续自己转（实测交还后 40 tick
 *       又转了 105°）；高度保持原来只是固定 2°/3° 姿态，实测每圈爬升 10~26 格。
 *       现在多一个改平阶段（坡度→0、俯仰→平飞配平），高度用外环修正。</li>
 * </ol>
 *
 * <h2>过顶/大迎角动作的包线保护（2026-11-06 第二批）</h2>
 * <ul>
 *   <li><b>筋斗高度门槛 70 → 100</b>：收杆时机头已下探 45~63 格（对进入速度
 *       不敏感；油门 60% 时最坏 63.2），旧门槛只剩 7 格余量；</li>
 *   <li><b>越顶能量保护</b>：空速在顶点前掉到 0.85 以下立即中止——继续满拉会
 *       进入尾冲翻滚（实测 0.35 油门进入筋斗：机头 89° 时 v=0.59，随后迎角在
 *       ±180° 之间翻滚 30 s、掉 300 格且无法自行改出）；</li>
 *   <li><b>眼镜蛇不再「顶着推力竖直爬升」</b>：保持段启用
 *       {@link FlightModel#MANEUVER_THRUST_FADE}（近垂直推力失效），并由机动的
 *       低头辅助接管。修复前保持段被推力托着净增 225 格；修复后速度在 3 s 内
 *       从 2.16 掉到 0.03、尾冲后机头前倒，全程净增 8 格、5.6 s 完成。</li>
 * </ul>
 */
public final class ManeuverController {

    /** 动作类型（id 与命令字面量一致）。 */
    public enum Action {
        CLIMB("climb", "爬升"),
        DIVE("dive", "俯冲"),
        ROLL("roll", "横滚"),
        LOOP("loop", "筋斗"),
        IMMELMANN("immelmann", "殷麦曼转弯"),
        BREAK("break", "急转弯"),
        ORBIT("orbit", "盘旋"),
        COBRA("cobra", "眼镜蛇机动");

        final String id;
        final String cn;

        Action(String id, String cn) {
            this.id = id;
            this.cn = cn;
        }

        public String id() {
            return this.id;
        }

        public String cn() {
            return this.cn;
        }
    }

    // ---- 控制参数 ----
    /** 俯仰 P 控制增益：俯仰误差 11° 时满舵（FBW 内部按速度给权限，无需额外归一）。 */
    private static final float PITCH_GAIN = 0.09F;
    /** 改平外环：坡度比例增益（目标滚转率 = 增益 × 坡度，度/tick per 度）。 */
    private static final float LEVEL_BANK_GAIN = 1.0F;
    /** 改平外环：滚转率阻尼增益。⚠️ 必须 &lt;0.5，见 {@link #levelTurn} 的离散稳定性推导。 */
    private static final float LEVEL_RATE_DAMP = 0.35F;
    /** 默认保持时长（tick）。 */
    private static final int DEFAULT_HOLD_TICKS = 120;
    /** 动作总超时（tick）：30 s，任何动作都不会无限跑。 */
    private static final int MAX_TICKS = 600;
    /** 玩家杆量打断阈值。 */
    private static final float INTERRUPT_STICK = 0.35F;
    /**
     * 过顶类动作的能量保护区（格/tick）：筋斗/殷麦曼在顶点前空速掉到这里以下，
     * 说明能量不足以完成越顶，继续满拉会进入尾冲翻滚（实测 0.35 油门进入筋斗：
     * v 在机头 89° 时掉到 0.59，随后迎角在 ±180° 之间翻滚、30 s 内掉 300 格）。
     * 此时立即中止并交还手动，让飞机保持「机头向上、还有速度」的可改出姿态。
     */
    private static final float OVER_TOP_MIN_SPEED = 0.85F;
    /**
     * 筋斗最低进入高度（格）。
     *
     * <p>标定（离线验证台）：收杆时机头已下探 **45~63 格**——v=1.5→52.5、v=2.0→61.0、
     * v=2.8→49.5（对进入速度不敏感），油门 60%~100% → 63.2/61.0/51.2/45.2（能量
     * 越低掉得越深）。下探量由「收杆姿态 + 已建立的下降率」决定，不由转弯半径决定。
     * 门槛取 100 对最坏实测 63.2 留 ≈37 格余量；旧值 70 只剩 7 格，低空进入时
     * 一次筋斗就可能把机头送进地面。低于 60% 油门的进入由
     * {@link #OVER_TOP_MIN_SPEED} 提前中止，不会把下探量继续放大。
     */
    private static final float LOOP_MIN_ALT = 100.0F;
    /** 入口改平判据（度）：|坡度| 大于它就先滚平再开始动作（筋斗/殷麦曼是铅垂面动作）。 */
    private static final float ENTRY_LEVEL_BANK = 12.0F;
    /** 改平阶段的最长时间（tick）：滚不回来也不会卡住整个动作。 */
    private static final int LEVEL_OUT_TICKS = 80;
    /** 高度保持外环：高度误差 → 俯仰偏置（度/格）。0.12 ⇒ 10 格偏差给 1.2°。 */
    private static final float ALT_GAIN = 0.12F;
    /** 高度保持外环：垂直速度阻尼（度 / (格/tick)）。压住「爬升率」而不只是「高度差」。 */
    private static final float ALT_DAMP = 2.0F;
    /** 高度保持外环的输出限幅（度）：只做配平修正，不替代动作本身的姿态。 */
    private static final float ALT_BIAS_MIN = -6.0F;
    private static final float ALT_BIAS_MAX = 8.0F;

    // ---- 状态 ----
    private Action action;
    private int phase;
    /** 动作总计时（超时判定 + 对外 remainTicks）。 */
    private int ticks;
    /**
     * 当前阶段计时（阶段切换清零）。
     *
     * <p>⛔ 不复用 {@link #ticks}：旧实现把总计时当阶段计时用，进入阶段耗时
     * 会直接改变「保持 120 tick」的实际长度（失速/眼镜蛇甚至要
     * {@code ticks -= 40/30} 去凑），同时偷偷延长超时预算。
     */
    private int phaseTicks;
    private float accum;      // 累积角（俯仰/滚转/航向，度）
    private float paramA;     // 主参数（角度 / 圈数 / 坡度）
    private int paramB;       // 次参数（保持 tick 数 / 圈数）
    private boolean dirRight; // 方向（break/orbit）
    /** 动作起始海拔：盘旋/急转弯的高度保持目标。 */
    private float startAlt;
    /** 盘旋坡度实测均值（回执报告实际坡度，而不是命令参数）。 */
    private float bankSum;
    private int bankSamples;

    // ---- 姿态差分 ----
    private float prevYaw;

    public boolean isRunning() {
        return this.action != null;
    }

    public Action action() {
        return this.action;
    }

    public String actionName() {
        return this.action == null ? "无" : this.action.cn;
    }

    /** 剩余超时余量（tick），供 HUD/命令查看。 */
    public int remainTicks() {
        return this.isRunning() ? Math.max(0, MAX_TICKS - this.ticks) : 0;
    }

    // ---------------------------------------------------------------- 启动

    /**
     * 启动一个机动（服务端，仅驾驶员会走到这里）。
     *
     * <p>校验顺序：运行中 → 地面 → 动作专属门槛（速度/高度/参数）。任何一条
     * 不满足都把具体原因写入 {@code fail}，实体侧同时 status 给驾驶员。
     */
    public boolean start(ManeuverHost jet, Action a, float paramA, int paramB,
                         boolean dirRight, java.util.function.Consumer<String> fail) {
        if (this.action != null) {
            fail.accept("机动进行中（" + this.action.cn + "，剩余 "
                    + (this.remainTicks() / 20 + 1) + "s）· 先 /j20 maneuver abort");
            return false;
        }
        if (jet.hostOnGround()) {
            fail.accept("地面上无法启动机动 · 先起飞");
            return false;
        }
        float v = jet.airspeed();
        float alt = (float) jet.hostY();
        switch (a) {
            case LOOP -> {
                if (v < 1.5F) {
                    fail.accept("筋斗需要进入速度 ≥ 1.5 格/t（当前 " + fmt(v) + "）");
                    return false;
                }
                if (alt < LOOP_MIN_ALT) {
                    fail.accept("筋斗需要高度 ≥ " + (int) LOOP_MIN_ALT
                            + " 格（当前 " + fmt(alt) + "）· 收杆时机头已在入口高度以下");
                    return false;
                }
            }
            case IMMELMANN -> {
                if (v < 1.6F) {
                    fail.accept("殷麦曼需要进入速度 ≥ 1.6 格/t（当前 " + fmt(v) + "）");
                    return false;
                }
                if (alt < 80.0F) {
                    fail.accept("殷麦曼需要高度 ≥ 80 格（当前 " + fmt(alt) + "）");
                    return false;
                }
            }
            case COBRA -> {
                if (v < 1.2F) {
                    fail.accept("眼镜蛇需要进入速度 ≥ 1.2 格/t（当前 " + fmt(v) + "）");
                    return false;
                }
                if (alt < 80.0F) {
                    fail.accept("眼镜蛇需要高度 ≥ 80 格（当前 " + fmt(alt) + "）");
                    return false;
                }
            }
            case ROLL -> {
                if (paramA < 1 || paramA > 10) {
                    fail.accept("横滚圈数需在 1~10（当前 " + (int) paramA + "）");
                    return false;
                }
            }
            case ORBIT -> {
                if (paramA < 15 || paramA > 60) {
                    fail.accept("盘旋坡度需在 15~60°（当前 " + (int) paramA + "）");
                    return false;
                }
                if (paramB < 1 || paramB > 20) {
                    fail.accept("盘旋圈数需在 1~20（当前 " + paramB + "）");
                    return false;
                }
                // 时长可行性：ω = g·tanφ/v 是航向角速度（度/tick），一圈 360/ω。
                // ⚠️ 参数域本身是自洽的，但「15° 坡 × 20 圈」需要 17000 tick，
                // 600 tick 的超时保护必然先到 —— 静默超时会被当成「功能坏了」。
                // 启动时按当前空速估算，超预算直接拒绝并给出可执行的替代。
                float omega = FlightModel.GRAVITY * (float) Math.tan(paramA * Mth.DEG_TO_RAD)
                        / Math.max(0.80F, v) * Mth.RAD_TO_DEG;
                float estimate = 360.0F * paramB / Math.max(0.05F, omega);
                if (estimate + LEVEL_OUT_TICKS > MAX_TICKS) {
                    fail.accept(String.format(java.util.Locale.ROOT,
                            "盘旋 %d°/%.0f 圈预计 %.0f tick，超出 %d tick 上限 · 减小圈数或加大坡度",
                            (int) paramA, (float) paramB, estimate, MAX_TICKS));
                    return false;
                }
            }
            case CLIMB, DIVE -> {
                if (paramA < 5 || paramA > 60) {
                    fail.accept("角度需在 5~60°（当前 " + (int) paramA + "）");
                    return false;
                }
                if (paramB <= 0) {
                    paramB = DEFAULT_HOLD_TICKS;
                }
            }
            default -> {
            }
        }
        this.action = a;
        this.phase = 0;
        this.ticks = 0;
        this.phaseTicks = 0;
        this.accum = 0.0F;
        this.paramA = paramA;
        this.paramB = paramB;
        this.dirRight = dirRight;
        this.startAlt = alt;
        this.bankSum = 0.0F;
        this.bankSamples = 0;
        this.prevYaw = jet.hostYaw();
        return true;
    }

    /** 玩家杆量打断：任一显著输入即视为「我要自己飞」。 */
    public boolean playerInterrupted(FlightInput playerInput) {
        return Math.abs(playerInput.pitch) > INTERRUPT_STICK
                || Math.abs(playerInput.turn) > INTERRUPT_STICK
                || Math.abs(playerInput.yaw) > 0.6F;
    }

    /** 中断并复位（不改变实体状态，仅丢弃脚本）。 */
    public void abort(ManeuverHost jet, String reason) {
        if (this.action != null) {
            this.action = null;
            if (jet != null) {
                jet.status(reason);
            }
        }
    }

    /** 供 FlightModel 的包线覆写位（0 = 无机动，恢复默认包线）。 */
    public int flightFlags() {
        if (this.action == null) {
            return 0;
        }
        int flags = 0;
        switch (this.action) {
            case LOOP, IMMELMANN -> {
                // 连续越顶：关掉倒飞俯仰语义（否则顶点满拉杆被抵消，
                // 筋斗根本转不过顶——见类注释）。
                flags |= FlightModel.MANEUVER_BODY_PITCH;
            }
            default -> {
            }
        }
        if (this.action == Action.COBRA) {
            // 眼镜蛇：保持段机头 85°，必须让「近垂直推力失效」生效，否则推力把
            // 飞机顶着做竖直爬升（实测 +225 格/6 s），既不真实也吃不掉速度。
            // ⚠️ 速度掉到 1.2 以下、迎角 &gt;60° 时正需要低头辅助
            //    力矩把机头从尾冲里拽回来——「保持后仰」由脚本的 phase 控制，
            //    力矩只在速度已经耗尽后才淡入，两者不冲突。
            flags |= FlightModel.MANEUVER_BODY_PITCH;
            flags |= FlightModel.MANEUVER_THRUST_FADE;
        }
        // 滚转通道归属：动作需要「持续滚转 / 主动改平」时必须走速率通道。
        //   · 正半区坡度指令把输入解释为「上限的比例」，表达不了「滚回 0」，
        //     也表达不了「一圈接一圈」——这两件事只有速率通道能做到；
        //   · break/orbit 的<b>第一阶段</b>仍用坡度指令（它需要一个稳定的坡度），
        //     改平阶段才切速率通道，所以按 phase 判定。
        boolean rateRoll = this.action == Action.ROLL
                || this.action == Action.CLIMB
                || this.action == Action.DIVE
                || this.action == Action.LOOP        // 入口改平；拉起段 turn=0（速率为 0）
                || this.action == Action.IMMELMANN   // 入口改平 + 半滚 + 改出
                || (this.action == Action.BREAK && this.phase >= 1)
                || (this.action == Action.ORBIT && this.phase >= 1);
        if (rateRoll) {
            flags |= FlightModel.MANEUVER_FORCE_RATE_ROLL;
        }
        return flags;
    }

    // ---------------------------------------------------------------- 每 tick

    /**
     * 生成本 tick 的机动输入（覆盖 {@code out} 的 pitch/turn；yaw 保持玩家值）。
     * 由 {@code J20Entity.tickServer} 在 {@code flight.step} 之前调用。
     */
    public void tick(ManeuverHost jet, FlightInput out) {
        if (this.action == null) {
            return;
        }
        if (++this.ticks > MAX_TICKS) {
            this.abort(jet, "机动超时 · 自动中断（" + this.action.cn + "）");
            return;
        }
        this.phaseTicks++;
        out.pitch = 0.0F;
        out.turn = 0.0F;

        float pitch = FlightModel.pitchDegrees(jet.orientation());
        float bank = FlightModel.bankAngle(jet.orientation()) * Mth.RAD_TO_DEG;
        float v = jet.airspeed();
        float rPitch = jet.flightModel().ratePitchDeg();
        float rRoll = jet.flightModel().rateRollDeg();

        switch (this.action) {
            case CLIMB -> {
                out.pitch = pitchHold(this.paramA, pitch);
                out.turn = this.levelTurn(bank, rRoll, jet.flightModel());
                if (this.ticks >= this.paramB) {
                    this.finish(jet, "爬升完成 · 高度保持交还手动（俯仰 " + (int) pitch + "°）");
                }
            }
            case DIVE -> {
                out.pitch = pitchHold(-this.paramA, pitch);
                out.turn = this.levelTurn(bank, rRoll, jet.flightModel());
                if (this.ticks >= this.paramB) {
                    this.finish(jet, "俯冲完成 · 交还手动（俯仰 " + (int) pitch + "°）");
                }
            }
            case ROLL -> this.tickRoll(jet, out, rRoll);
            case LOOP -> this.tickLoop(jet, out, pitch, bank, v);
            case IMMELMANN -> {
                switch (this.phase) {
                    case 0 -> {
                        // 入口改平：带坡度进入会把半筋斗飞成斜螺旋，改出航向就不再是
                        // 干净的 180° 反向（与筋斗同一条理由，见 tickLoop）。
                        if (Math.abs(bank) > ENTRY_LEVEL_BANK && this.phaseTicks <= LEVEL_OUT_TICKS) {
                            out.pitch = 0.0F;
                            out.turn = this.levelTurn(bank, rRoll, jet.flightModel());
                        } else {
                            this.nextPhase();
                        }
                    }
                    case 1 -> {
                        // 半筋斗：满拉至累积俯仰 155°（此时机头 25° 上仰、倒扣）
                        if (v < OVER_TOP_MIN_SPEED) {
                            this.abort(jet, "殷麦曼能量不足 · 中断（v=" + fmt(v) + "）");
                        } else {
                            out.pitch = 1.0F;
                            this.accum += Math.abs(rPitch);
                            if (this.accum >= 155.0F) {
                                this.accum = 0.0F;      // 半滚阶段改记滚转角
                                this.nextPhase();
                            }
                        }
                    }
                    case 2 -> {
                        // 顶点半滚：倒飞半区速率通道，滚 180°
                        out.turn = 1.0F;
                        this.accum += Math.abs(rRoll);
                        if (this.accum >= 175.0F) {
                            this.nextPhase();
                        }
                    }
                    default -> {
                        // 改平：俯仰保持平飞配平，坡度走速率通道滚回 0
                        out.pitch = pitchHold(this.levelPitch(jet, v), pitch);
                        out.turn = this.levelTurn(bank, jet.flightModel().rateRollDeg(), jet.flightModel());
                        if (Math.abs(pitch) < 10.0F && Math.abs(bank) < 3.5F && this.rolledOut(jet)) {
                            this.finish(jet, "殷麦曼完成 · 航向反向改平");
                        } else if (this.phaseTicks > LEVEL_OUT_TICKS) {
                            this.finish(jet, "殷麦曼完成 · 改平未收敛（俯仰 "
                                    + (int) pitch + "° / 坡度 " + (int) bank + "°）");
                        }
                    }
                }
            }
            case BREAK -> this.tickBreak(jet, out, pitch, bank, v);
            case ORBIT -> this.tickOrbit(jet, out, pitch, bank, v);
            case COBRA -> this.tickCobra(jet, out, pitch);
        }
        this.prevYaw = jet.hostYaw();
    }

    /**
     * 筋斗：入口改平 → 满拉过顶 → 收杆。
     *
     * <p>⛔ <b>必须先改平</b>：筋斗是铅垂面内的动作，带坡度进入会飞成螺旋——
     * 实测 60° 坡进入时，拉杆立刻把速度转成转弯（航迹几乎不上升），14 tick 就
     * 触发越顶能量保护而中止（玩家体感「发了命令没反应」）；倒扣进入则是外筋斗，
     * 实测下探 144 格（门槛只有 100）。改平用 40 tick 上限，滚不回来也照常拉。
     */
    private void tickLoop(ManeuverHost jet, FlightInput out, float pitch, float bank, float v) {
        if (this.phase == 0) {
            if (Math.abs(bank) > ENTRY_LEVEL_BANK && this.phaseTicks <= LEVEL_OUT_TICKS) {
                out.pitch = 0.0F;
                out.turn = this.levelTurn(bank, jet.flightModel().rateRollDeg(), jet.flightModel());
                return;
            }
            this.nextPhase();
        }
        if (v < OVER_TOP_MIN_SPEED) {
            this.abort(jet, "筋斗能量不足 · 中断（v=" + fmt(v) + "，保持机头向上改出）");
            return;
        }
        out.pitch = 1.0F;
        // 拉杆段强制满军推（2026-11-28 筋斗回归修复）：筋斗是能量动作，真实战斗机
        // 满油门进入；玩家若以巡航油门（~60%）触发，今天新增的操控面/迎角阻力会把
        // 越顶速度压破 0.85 保护阈值（实测「筋斗能量不足 · 中断」）。脚本自己顶油门，
        // 动作能量与玩家油门解耦；结束交还后油门留在高位由玩家自行收（与 break/orbit
        // 的油门语义一致——脚本只推不收）。
        out.set(FlightInput.ACT_THROTTLE_UP, true);
        this.accum += Math.abs(jet.flightModel().ratePitchDeg());
        // 350° + |俯仰|<15：要求「几乎整整一圈」再收。旧值 330/20 从爬升
        // 进入时会在机头恰好过水平处提前收杆，少转 20~30°。
        if (this.accum >= 350.0F && Math.abs(pitch) < 15.0F) {
            this.finish(jet, "筋斗完成 · 机头回到水平");
        }
    }

    /**
     * 横滚：强制速率通道，按剩余角度收杆。
     *
     * <p>旧实现全程满舵、累积到 360° 就收——最后半个 tick 的角速度（12.5°/t）
     * 无法「部分施加」，实测 1 圈收在 23°、3 圈收在 15.5° 坡度上，交还手动后
     * 飞机带着残余坡度继续偏航。现在把剩余角度换算成归一化指令（末段减速），
     * 收杆时坡度误差 &lt;2°。
     */
    private void tickRoll(ManeuverHost jet, FlightInput out, float rRoll) {
        this.accum += Math.abs(rRoll);
        float remain = 360.0F * this.paramA - this.accum;
        if (remain <= 0.5F) {
            this.finish(jet, "横滚完成 · " + (int) this.paramA + " 圈");
            return;
        }
        float rateMax = Math.max(1.0F,
                jet.flightModel().spec().wing().zTurnRate());
        float cmd = Mth.clamp(remain / rateMax, 0.20F, 1.0F);
        out.turn = this.dirRight ? cmd : -cmd;
    }

    /**
     * 急转弯：满坡 180° → 改平。
     *
     * <p>终止条件仍是航向累积（170°），但达标后进入改平阶段：旧实现收杆时
     * 机翼仍压在 61° 坡、「完成」之后航向又漂了 105°（实测 40 tick），
     * 玩家看到的是「说完成了却停不下来」。
     */
    private void tickBreak(ManeuverHost jet, FlightInput out, float pitch, float bank, float v) {
        if (this.phase == 0) {
            // 永无止境式角速率直控：目标不再是「满舵比例」，而是保持约 60° 坡度。
            // 旧写法 out.turn=0.9 在 rate 模型里等于持续满速滚转，会一路滚成桶滚。
            float target = this.dirRight ? 60.0F : -60.0F;
            out.turn = this.holdBank(target, bank, jet.flightModel().rateRollDeg(), jet.flightModel());
            out.pitch = pitchHold(this.levelPitch(jet, v), pitch);   // 高度保持外环
            this.accum += Math.abs(Mth.wrapDegrees(jet.hostYaw() - this.prevYaw));
            if (this.accum >= 170.0F) {
                this.nextPhase();
            }
        } else {
            out.pitch = pitchHold(this.levelPitch(jet, v), pitch);
            out.turn = this.levelTurn(bank, jet.flightModel().rateRollDeg(), jet.flightModel());
            if ((Math.abs(bank) < 3.5F && Math.abs(pitch) < 10.0F && this.rolledOut(jet))
                    || this.phaseTicks > LEVEL_OUT_TICKS) {
                this.finish(jet, "急转弯完成 · 航向变化约 " + (int) this.accum + "°");
            }
        }
    }

    /**
     * 盘旋：目标坡度 → N 圈 → 改平。
     *
     * <p>坡度指令按 <b>当前 bankLimit</b> 归一化（{@code turn = 目标坡度 / bankLimit}）：
     * A/D 通道把归一化输入乘回 bankLimit，写死除数会让实际坡度随空速漂
     * （旧实现 /55，实测 orbit 30 → 37.1°、orbit 45 → 55.6°）。
     */
    private void tickOrbit(ManeuverHost jet, FlightInput out, float pitch, float bank, float v) {
        if (this.phase == 0) {
            // 角速率直控：目标坡度用 PD 保持，不再用「目标坡度 / bankLimit」的
            // FBW 比例指令（在 rate 模型里那等于持续滚转）。
            float target = this.dirRight ? this.paramA : -this.paramA;
            out.turn = this.holdBank(target, bank, jet.flightModel().rateRollDeg(), jet.flightModel());
            out.pitch = pitchHold(this.levelPitch(jet, v), pitch);
            this.accum += Math.abs(Mth.wrapDegrees(jet.hostYaw() - this.prevYaw));
            if (this.accum > 90.0F) {           // 坡度建立后开始统计实测坡度
                this.bankSum += Math.abs(bank);
                this.bankSamples++;
            }
            if (this.accum >= 360.0F * this.paramB) {
                this.nextPhase();
            }
        } else {
            out.pitch = pitchHold(this.levelPitch(jet, v), pitch);
            out.turn = this.levelTurn(bank, jet.flightModel().rateRollDeg(), jet.flightModel());
            if ((Math.abs(bank) < 3.5F && Math.abs(pitch) < 12.0F && this.rolledOut(jet))
                    || this.phaseTicks > LEVEL_OUT_TICKS) {
                int measured = this.bankSamples > 0
                        ? Math.round(this.bankSum / this.bankSamples) : (int) this.paramA;
                this.finish(jet, "盘旋完成 · " + this.paramB + " 圈（坡度 "
                        + measured + "° / 指令 " + (int) this.paramA + "°）");
            }
        }
    }

    /** 眼镜蛇：拉至 85°+ → 松杆保持后仰 → 推杆恢复。 */
    private void tickCobra(ManeuverHost jet, FlightInput out, float pitch) {
        switch (this.phase) {
            case 0 -> {
                out.pitch = 1.0F;
                if (pitch >= 85.0F) {
                    this.nextPhase();
                } else if (this.phaseTicks > 80) {
                    this.finish(jet, "眼镜蛇未能拉起机头 · 检查速度/高度");
                }
            }
            case 1 -> {
                out.pitch = 0.0F;   // 松杆保持后仰（FBW 松杆保持俯仰）
                // 60 tick（3 s）足够走完「速度耗尽 → 尾冲 → 钟锤前倒」，再拖只是
                // 让飞机以 0.5 格/t 倒着掉高度（旧 120 tick 实测多掉 65 格）。
                if (this.phaseTicks > 60) {
                    this.nextPhase();
                }
            }
            default -> {
                // 两段式改出：机头还在深仰角时推杆；接近水平后松杆收住，
                // 最后用配平拉杆贴回水平。旧实现一路 -0.30 推到 pitch<20 才收，
                // 钟锤力矩已经攒到 -2.4°/t，交还时是 -28° 的俯冲姿态。
                if (pitch > 30.0F) {
                    out.pitch = -0.30F;
                } else if (pitch > 6.0F) {
                    out.pitch = 0.0F;            // 松杆：速率为 0，等机头自然停住
                } else {
                    out.pitch = pitchHold(2.0F, pitch);
                }
                if (Math.abs(pitch) < 12.0F || this.phaseTicks > 200) {
                    this.finish(jet, "眼镜蛇完成 · 机头恢复 " + (int) pitch + "°");
                }
            }
        }
    }

    /** 进入下一阶段：清零阶段计时（累积量由各动作自己决定是否清零）。 */
    private void nextPhase() {
        this.phase++;
        this.phaseTicks = 0;
    }

    private void finish(ManeuverHost jet, String msg) {
        this.action = null;
        this.accum = 0.0F;
        jet.status(msg);
    }

    // ---------------------------------------------------------------- 工具

    /** 俯仰保持：目标俯仰角的 P 控制（FBW 把输入解释为角速度指令）。 */
    private static float pitchHold(float targetDeg, float currDeg) {
        return Mth.clamp((targetDeg - currDeg) * PITCH_GAIN, -1.0F, 1.0F);
    }

    /**
     * 改平是否真的停住了：坡度小还不够，滚转率也必须衰减到 2°/t 以内。
     *
     * <p>只判坡度会在「正以 6°/t 滚穿 0°」的瞬间收杆，交还手动后残余滚转率
     * 再把机身带出 3~6° 坡度（实测 orbit 30 收在 6.2°、交还后还在慢慢偏航）。
     */
    private boolean rolledOut(ManeuverHost jet) {
        return Math.abs(jet.flightModel().rateRollDeg()) < 2.0F;
    }

    /**
     * 改平/保持机翼水平的滚转指令（<b>速率通道</b>，需 {@code MANEUVER_FORCE_RATE_ROLL}）。
     *
     * <p>⛔ 不能把「目标坡度 0°」交给 A/D 通道：FBW 的正半区把输入解释成
     * <b>坡度上限的比例</b>（{@code target = turn · bankLimit}），旧实现用
     * {@code (0 − bank) × 0.05} 当指令，bank=30° 时输出 −1，实际下达的是
     * 「滚到 −68°」——于是改平变成左右满坡来回摆（实测 break 的改平阶段
     * 80 tick 都没收敛）。速率通道里输入是「占 rateRollMax 的比例」，
     * 可以直接给目标滚转率。
     *
     * <p>控制律用 <b>坡度 P + 滚转率 D</b>：只给 P 会在接近 0° 时来不及减速
     * （滚转率 12.5°/t、逼近步长 8°/t²，反舵后还要滑 10° 以上），实测在 ±15°
     * 之间打转直到改平超时；加上 D 项后提前反舵，收敛到 &lt;2°。
     *
     * @return 归一化滚转指令（-1..1），0 = 松杆（阻尼保持）
     */
    private float levelTurn(float bank, float rateRoll, FlightModel model) {
        if (Math.abs(bank) < 1.5F && Math.abs(rateRoll) < 1.0F) {
            return 0.0F;
        }
        float rateMax = Math.max(1.0F, model.spec().wing().zTurnRate());
        // 目标滚转率（度/tick）：把坡度拉回 0，并按当前滚转率提前刹车。
        // ⚠️ D 增益不能大：速率通道的逼近步长是 8°/t，小角度下「一步到位」，
        //    离散闭环 bank_{n+1}=(1-kp-kd)bank_n+kd·bank_{n-1} 的根为
        //    z²-(1-kp-kd)z-kd=0；kd≥0.5 时一个根到 -1 以外 → 坡度在 0 附近
        //    等幅振荡、改平永远判不收敛（实测 kd=1.4 时 80 tick 仍在 ±4° 打转）。
        float rateCmd = -(bank * LEVEL_BANK_GAIN + rateRoll * LEVEL_RATE_DAMP);
        return Mth.clamp(rateCmd / rateMax, -1.0F, 1.0F);
    }

    /**
     * 保持指定坡度的滚转指令（角速率直控）。
     *
     * <p>与 {@link #levelTurn} 同一套 P+D，只是目标坡度不为 0。ywzj 的 rate 模型里
     * A/D 直接给滚转角速率，因此「保持坡度」必须由脚本闭环给出，不能再像 FBW 那样
     * 用一个固定比例杆量。
     */
    private float holdBank(float target, float bank, float rateRoll, FlightModel model) {
        float rateMax = Math.max(1.0F, model.spec().wing().zTurnRate());
        float err = Mth.wrapDegrees(target - bank);
        float rateCmd = err * LEVEL_BANK_GAIN - rateRoll * LEVEL_RATE_DAMP;
        return Mth.clamp(rateCmd / rateMax, -1.0F, 1.0F);
    }

    /**
     * 平飞配平俯仰（度）：按永无止境式升力公式反解「维持 1 g 所需迎角」。
     *
     * <p>新模型没有 {@code liftK/liftSlope}，升力 = {@code v²·k·(L/D + 2α/αMax)}；
     * 这里在 [-10°, 25°] 内步进搜索使升力最接近重力的迎角。坡度由 holdBank 保持，
     * 因此目标就是平飞迎角本身。
     */
    private float levelPitch(ManeuverHost jet, float airspeed) {
        FlightSpec.Wing wing = jet.flightModel().spec().wing();
        float ceiling = wing.ceiling();
        double alt = jet.hostY();
        double scaleAir = alt > 64.0D && ceiling > 64.0F
                ? Math.sqrt(Math.max(0.0D, ceiling - alt) / (ceiling - 64.0D)) : 1.0D;
        scaleAir = Mth.clamp((float) scaleAir, 0.001F, 1.0F);
        float v2 = Math.max(1.0E-3F, airspeed * airspeed);
        float bestAlpha = 2.0F;
        float bestErr = Float.MAX_VALUE;
        for (float a = wing.angleOfAttackMin(); a <= wing.angleOfAttackMax(); a += 0.5F) {
            double sin = Math.abs(Math.sin(Math.toRadians(a)));
            double k = (wing.airDragKMax() - wing.airDragKMin()) * sin + wing.airDragKMin();
            double lift = v2 * k * (wing.liftToDragK() * scaleAir
                    + 2.0D * scaleAir * a / wing.angleOfAttackMax());
            float err = (float) Math.abs(lift - FlightModel.GRAVITY);
            if (err < bestErr) {
                bestErr = err;
                bestAlpha = a;
            }
        }
        float trim = Mth.clamp(bestAlpha, -6.0F, 16.0F);
        // 高度保持外环：偏差 → 俯仰偏置，垂直速度做阻尼（压爬升率，不只压高度差）
        float bias = Mth.clamp((this.startAlt - (float) jet.hostY()) * ALT_GAIN
                        - (float) jet.hostVelocity().y * ALT_DAMP,
                ALT_BIAS_MIN, ALT_BIAS_MAX);
        return trim + bias;
    }

    private static String fmt(float v) {
        return String.format("%.2f", v);
    }
}
