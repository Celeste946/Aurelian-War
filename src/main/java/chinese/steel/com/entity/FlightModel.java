package chinese.steel.com.entity;

import chinese.steel.com.entity.flight.AttitudeIntegrator;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * J-20 的半真实气动模型（对齐主包 chinese-steel 的 {@code FlightModel} 架构）。
 *
 * <h2>机型参数（架构 §10.2 方案 A：同一份 step()、不同常数）</h2>
 * 全部气动 / 操纵 / 地面常数都在 {@link FlightSpec} 里、构造时注入，{@code step()}
 * 只实现物理本身，<b>不再包含机型魔数</b>：
 * <ul>
 *   <li>{@link FlightSpec.Aero} 推力、升力、阻力；</li>
 *   <li>{@link FlightSpec.Handling} 三个权限系数、三轴角速度上限、坡度回路、风标；</li>
 *   <li>{@link FlightSpec.Limits} 过载上限、加载补偿的滚转率参考；</li>
 *   <li>{@link FlightSpec.Ground} 摩擦三档、抬轮/离地门、地面推力损耗。</li>
 * </ul>
 * 留在本类的是 {@link #GRAVITY}（世界参数）与飞控行为常数（扩展滚转手势、
 * 速度保持、风标门控、机动动作曲线）—— 它们属于「同一套飞控逻辑」，不随机型变。
 * ⛔ 不要退回「每个机型复制一份 step()」：两份物理必然漂移，而双侧确定性要求
 * 客户端与服务端跑同一份字节码。
 *
 * <h2>操纵权限：三轴都要吃空速（§5.1）</h2>
 * <ul>
 *   <li>{@code authority} ∝ 空速，三轴共用的舵面效率基准（地面 ≤0.85）；</li>
 *   <li>{@code liftAuthority} ∝ 空速²，只作用于俯仰 —— 没速度就抬不起头。地面
 *       置 1：滑跑抬轮交给 VR 门控，再压权限就永远抬不起来；</li>
 *   <li>{@code turnAuthority} 指数 0.65，只作用于滚转 —— 低速保留 30% 最小权限。</li>
 * </ul>
 * 2026-11-01 之前这三项只接到方向舵上，俯仰与滚转完全没有空速门控（空速 0.1 格/t
 * 也能以满率旋转机头），是与架构文档最大的物理缺口。
 *
 * <h2>坐标系约定</h2>
 * 实体姿态以四元数 {@code orient} 表示，把「机体参考系 R」映射到世界坐标。
 * R 空间定义为（右手系）：
 * <ul>
 *   <li>机头方向 = {@code -Z}</li>
 *   <li>机体上方 = {@code +Y}</li>
 *   <li>右翼方向 = {@code +X}（= 机头 × 上方）</li>
 * </ul>
 * 该定义与 Minecraft 渲染链完全一致，渲染端可直接使用该四元数，无需欧拉角，
 * 从而天然支持筋斗 / 横滚等全姿态机动。
 *
 * <h2>体轴角速度</h2>
 * <ul>
 *   <li>{@code ratePitch} 绕 R 的 {@code +X}，正 = 抬头</li>
 *   <li>{@code rateRoll} 绕 R 的 {@code -Z}，正 = 右翼下沉</li>
 *   <li>{@code rateYaw} 绕 R 的 {@code -Y}，正 = 机头右偏</li>
 * </ul>
 * 合成轴向量为 {@code (ratePitch, -rateYaw, -rateRoll)}，姿态积分为
 * {@code orient ⊗ quat(axis, |axis|)}。
 *
 * <h2>转弯的因果链（2026-11-28 二次移植，全量对齐永无止境）</h2>
 * <b>航迹只由升力矢量掰弯</b>（力累加段的物理积分），<b>机头由航向风标</b>
 * （体轴 vLat 驱动的 {@code trackYaw}，有限增益、封顶）以一拍滞后追随航迹。
 * 旧的「运动学 ω = g·tanφ/v 施加到机头 + 差额瞬时刻进速度矢量」协调转弯整链
 * 已删除——它把轨迹焊死在机头上：刀刃 90°/倒飞/垂直等姿态全被强制「跟着转头」，
 * 侧滑永远起不来，拉杆也突破不了人为的 5.6°/t 软上限。现在坡度载荷补偿
 * （cl × 1/cosφ）在物理层自然给出 g·tanφ/v 的协同转弯率，拉杆可借
 * {@code maxLoadFactor} 突破旧上限（能量与过载限制取代人为上限）；稳态盘旋
 * 时机尾外甩 β≈6~10°、机动时机尾甩着跟上——左右摆动的手感即来自这条滞后链。
 *
 * <h2>电传增稳操纵层（FBW）</h2>
 * 气动核心保留升力/阻力/风标，但<b>输入不再直接映射成舵面角速度</b>：
 * <ul>
 *   <li>A/D → 目标坡度（{@code maxBankDeg}），松杆<b>保持当前坡度</b>
 *       （2026-10-31 起回正逻辑移除：松杆不再自动改平，改平须按反方向键滚穿 0；
 *       仅地面贴地强制改平）；<b>双击并按住</b>同方向 = 连续滚转速率指令
 *       （2026-11-28，对齐永无止境「按住就滚」：两击间松杆 ≤6 t + 第二击满舵
 *       ≥5 t，锁存 {@code rollExtendLatched}，与既有「满舵松-再按」手势共用）；
 *       转向 = 坡度掰航迹（升力）+ 机头风标追航迹（滞后一拍），见 step()
 *       偏航段的 trackYaw</li>
 *   <li>W/S → 俯仰角速度（松杆保持当前俯仰角，<b>不自动回正</b>）；</li>
 *   <li>Q/E → 方向舵（弱权限），航向主要由「升力掰航迹 + 风标跟随」给出；</li>
 *   <li>倒飞 → 滚转通道切换为<b>速率指令</b>（见下节）；俯仰方向<b>没有姿态包线</b>
 *       （±30°/弹簧软化带 2026-10-31 已移除，那会让机头一到 30° 就被顶住、钟摆做不
 *       出来）。</li>
 * </ul>
 * 原因：键盘只有 0/1 两态。架构 §4.3 的“A/D 副翼直控”适合摇杆，在键盘上按住
 * 0.3~0.5 s 就会滚过 90°。本层相当于真实电传飞机的增稳层，把“能不能飞稳”从
 * 玩家里程碑里拿掉；包线限制曾按平滑因子淡出，但其进入尾巴与退出瞬间的满血
 * 恢复仍会与拉杆对抗（「包线限制抢杆」体感），故整体移除，姿态保持完全交给
 * 指令式 FBW 与风标静稳定。松杆语义与俯仰轴对齐（都是“保持姿态”），坡度保持由
 * 阻尼实现，不存在键盘失控问题（仿真 S8：漂移 ~5° 后停住）。
 *
 * <h2>倒飞（inverted flight）滚转通道</h2>
 * 坡度指令通道（A/D = 目标坡度 ±60°）在数学上<b>无法表达 180° 倒飞姿态</b>；
 * 旧实现还在 |bank|&gt;100° 时强制「倒扣优先改平」，玩家滚到倒飞姿态会被满舵
 * 抢平——倒飞根本无法进入也无法保持。2026-10-31 起滚转通道按横滚角分半
 * （仿真 {@code tools/j20_inverted_sim.py}，9 场景全过）：
 * <ul>
 *   <li><b>正半区（|bank| ≤ 90°）</b>：坡度指令通道（协调转弯、低速坡度限制
 *       不变；2026-10-31 起松杆保持坡度、不再自动改平）；</li>
 *   <li><b>倒飞半区（|bank| &gt; 90°）</b>：A/D = 滚转<b>速率</b>指令
 *       （{@code rateRollMax}），<b>松杆只做滚转阻尼、保持当前姿态、
 *       绝不改平</b>——旧「倒扣优先改平」规则删除，这就是倒飞保持不住的根因；</li>
 *   <li><b>进入路径 ①（横滚）</b>：在满坡度处<b>松开 A/D 后 25 tick 内重新按住
 *       满舵</b>（{@code ROLL_EXTEND_*}）= 玩家请求超出最大坡度的继续滚转
 *       （扩展滚转，速率指令）。一直按住不松（持续转弯）永不触发；从平飞直接
 *       按住（pressTicks 初始 999）也永不触发——手势语义是「顶住上限还要更多」，
 *       不是新按键；</li>
 *   <li><b>进入路径 ②（筋斗）</b>：拉杆越过垂直后自然落在倒飞半区，速率通道
 *       直接接管，无需手势；</li>
 *   <li><b>改出</b>：倒飞半区按住反方向键滚回正半区，坡度指令通道无缝接管
 *       （误差被 ±120° clamp 饱和，速率方向连续滚穿，无踢变）；</li>
 *   <li>bankDeg 在 ±180° 附近因 atan2 符号零抖动会翻转正负号，<b>半区判定与
 *       速率指令全部使用绝对值</b>（与过失速滚转冻结同一条教训）；</li>
 *   <li>俯仰倒飞语义（W 恒为世界「低头」）沿用既有 inverted 因子，倒飞平飞、
 *       倒飞爬升/俯冲均为世界语义（S 恒指向地平线上方）；过失速段不翻转不变。</li>
 * </ul>
 *
 * <h2>失速模型（2026-11-22 整体移除，对齐卓越前线街机模型）</h2>
 * 本项目不再模拟失速：没有失速判定、STALL 告警、失速安全网，也没有升力饱和
 * 平台与大迎角分离阻力。升力系数恢复为纯线性 {@code Cl = liftSlope·(α + 安装角)}，
 * 总升力只受 {@code maxLoadFactor}（结构过载上限）约束；「拉过头」不再有升力
 * 衰减惩罚。眼镜蛇机动仍通过 {@link #MANEUVER_THRUST_FADE} 借用近垂直推力衰减，
 * 并用 {@code MANEUVER_NOSE_DROP_*} 把机头从尾冲里拽回来 —— 这两项只对脚本动作
 * 生效，普通飞行没有该标志，不会触发。
 *
 * <h2>单位</h2>
 * 1 方块 = 1 米，1 tick = 0.05 秒，速度单位为 方块/tick。完整气动结构
 * （升力 ∝ 动压 × 升力线斜率、诱导阻力 ∝ Cl²、操纵效率随空速衰减、
 * 航向风标、协调转弯、载荷补偿、迎角限制器）全部保留，量纲常数缩放到
 * Minecraft 可用速度区间。所有常数集中定义，可自由调参。
 */
public final class FlightModel {

    // ---------------------------------------------------------------- 机型数据与飞控常数

    /**
     * 重力加速度（方块/tick²）。
     *
     * <p>2026-11-29：按永无止境 {@code PhysicsHelper.GRAVITY / 20² = 9.8/400}
     * 对齐为 <b>0.0245</b>。旧值 0.060 是项目街机化时人为加重的（约 2.45 倍），
     * 它让飞机掉高快、必须靠大推力/大升力顶住，和 ywzj 的漂浮感差异巨大。
     * J-20 / F-14 的 Wing 参数也同步按 ywzj 机型 JSON 的「力/质量/400」重标定。
     */
    public static final float GRAVITY = 0.0245F;

    // ---- 地面滑行（W 键）----
    /**
     * 地面滑行推力（方块/tick²）。W 直接给前进力，<b>不经过油门</b>：
     * 地面把 W 当「推杆低头」既没用（机头已被地面挡住）又和「机头不许入地」
     * 的回正互相打架（实测俯仰在 −0.9°/+0.3° 之间持续点头），玩家体感就是
     * 「按住 W 一直低头、飞机不前进」。
     */
    public static final float TAXI_ACCEL = 0.020F;
    /**
     * 地面滑行限速（方块/tick）：0.70 ≈ 50 km/h，明显低于抬轮速度
     * {@code rotateSpeed = 1.45}。⛔ 不能放开：一旦 W 能把飞机加到起飞速度，
     * 离地瞬间同一个 W 会立刻变成「推杆低头」，在跑道上直接砸回去。
     */
    public static final float TAXI_MAX_SPEED = 0.70F;

    /**
     * 本机的机型参数表（架构 §10.2 方案 A：同一份 {@code step()}、不同常数）。
     *
     * <p>全部气动 / 操纵 / 地面常数都从这张表取，{@code step()} 内<b>不得</b>再
     * 出现机型魔数：换机型 = 换一张表，积分体与飞控分支一行不改。
     * 禁止「为每个机型复制一份 {@code step()}」（方案 B）—— 两份物理必然漂移，
     * 而双侧确定性（§9.5）要求客户端与服务端跑<b>同一份</b>字节码。
     */
    private FlightSpec spec;

    /**
     * 诱导阻力口径开关（仅 J-20 开启）。
     *
     * <p>{@code true} = 诱导阻力按<b>限幅后的实际升力</b>反算有效 Cl。
     * 升力被 {@code maxLoadFactor} 限幅时，机体实际只承受表内过载，
     * 诱导阻力也必须按实际过载收；否则拉满杆时按理论 Cl（可等效十几 G）
     * 收阻力，急转弯阻力能达到平飞的 7 倍 —— 即「大角度转向速度暴跌」。
     *
     * <p>{@code false} = 沿用理论 Cl（F-14 / B-2 / AH-64 等保持原有手感不变）。
     */
    private final boolean inducedFromActualLift;

    /** @param spec 机型参数表；{@code null} 按 J-20 处理 */
    public FlightModel(FlightSpec spec) {
        this(spec, false);
    }

    /**
     * @param spec                  机型参数表；{@code null} 按 J-20 处理
     * @param inducedFromActualLift 诱导阻力是否按限幅后的实际升力计算（见字段注释）
     */
    public FlightModel(FlightSpec spec, boolean inducedFromActualLift) {
        this.spec = spec != null ? spec : FlightSpec.J20;
        this.inducedFromActualLift = inducedFromActualLift;
    }

    public FlightModel() {
        this(FlightSpec.J20);
    }

    /**
     * <b>替换参数表</b>：仅供「同一机型、不同构型」使用（F-14 可变后掠翼）。
     *
     * <p>可变后掠翼的升力/阻力/失速边界随后掠角连续变化，但{@code step()} 只接受
     * 一张固定表。把「后掠角 → 参数表」的映射放在 {@link FlightSpec#f14(float)}
     * 里（机型数据），本类只负责在下一次 {@code step()} 用新表 —— 积分体一行不改，
     * 因此仍然满足「全机型共用同一份 {@code step()} 字节码」的确定性前提。
     *
     * <p>⚠️ 调用方必须保证<b>两侧用同一 tick 后的后掠角</b>：后掠角是服务端权威
     * 同步值（{@code DATA_SWEEP}），客户端按同一份规则本地推进一次 —— 否则左右两侧
     * 的气动表会差一 tick 的 0.6°，轨迹缓慢分叉且不会自愈。
     *
     * @param next 新表；{@code null} 保持当前表（防御性，避免构型计算异常时清空）
     */
    public void setSpec(FlightSpec next) {
        if (next != null) {
            this.spec = next;
        }
    }

    /** 本机的机型参数表（HUD / 仿真 / 诊断读数用）。 */
    public FlightSpec spec() {
        return this.spec;
    }

    // ---- 电传增稳（FBW）操纵层 ----
    // 键盘只有 0/1 两态：若直接把 A/D 映射成副翼角速度（架构 §4.3 的“副翼直控”），
    // 按住 0.3~0.5 s 就会滚过 90°，必然失控。这里保留架构的气动核心，但在操纵层
    // 把输入解释为**姿态指令**并加入率限幅：正半区 A/D=坡度指令（松杆阻尼保持，
    // 2026-10-31 起不再自动改平，改平按反方向键）、倒飞半区/扩展滚转=滚转速率指令、
    // W/S=俯仰角速度指令（松杆保持俯仰）；仅地面贴地保留强制改平。
    // 坡度回路的六个常数（maxBankDeg / bankPerSpeed / minBankLimitDeg / bankGain /
    // bankDamp / rateRollApproach）随机型走，见 {@link FlightSpec.Handling}。
    // ⚠️ 它们的标定理由（2026-11-01 那轮迭代，改之前先读）：
    //   · maxBankDeg 60→68：60° 只是「轨迹开始明显弯曲」的下限，而玩家期待的是
    //     目视上明确的大坡度；68° 需 2.67g，仍在 maxLoadFactor（3.2g）之内且未进入
    //     载荷补偿淡出区（COMP_FADE_START_RAD = 75°），因此可长期保持；
    //   · bankPerSpeed 38→55：旧值让巡航空速只能压到 38°~46°，是「压不下去」的根因；
    //   · bankGain 0.28→0.80 配合 rateRollApproach=8 与速度剖面限幅：68° 用时
    //     9 tick（0.45 s）、过冲 <0.2°、无极限环（tools/j20_hard_turn_sim.py）；
    //   · bankDamp 0.50：增益提高后必须同步降阻尼，否则离散采样下会在目标坡度
    //     附近形成 ±3° 的极限环（旧 0.28/0.55 恰在稳定边缘，看不出问题）。

    // ---- 倒飞（inverted flight）滚转通道 ----
    // 坡度指令通道在数学上无法表达 180° 倒飞（目标坡度被 maxBankDeg 顶死），
    // 且旧「倒扣优先改平」会在 |bank|>100° 时满舵抢平——倒飞既进不去也保持不住。
    // 现按横滚角把滚转分成两个半区：正半区沿用坡度指令；倒飞半区改速率指令、
    // 松杆保持姿态。两半区之间用「扩展滚转」手势衔接（满坡度处松杆后重新按住满舵）。
    // 参数全部经 tools/j20_inverted_sim.py 状态机仿真验证（7 场景全过）：
    //   普通转弯回归 / 满坡度松-再按进入 / 倒飞保持 / 反向滚穿改出 /
    //   上机直接满舵不误触发 / 低速安全网 / ±180 wrap 速率连续。
    /** 倒飞半区边界（度）：|bank| 超过此值后 A/D 从坡度指令切换为滚转速率指令。 */
    public static final float INVERTED_HALF_BANK_DEG = 90.0F;
    // 倒飞半区 / 扩展滚转的速率上限直接用 {@code rateRollMax}（同一张表），
    // 跨 90° 边界不降档：旧值 8 比正半区 12 低，在「转弯→倒飞」过渡里会突然掉
    // 20% 滚转率，体感为「滚到一半发涩」（2026-10-31 手持反馈）。一个上限一个来源，
    // 就不会再出现两个通道各调各的、边界处对不上。
    /** 扩展滚转的满舵门限（平滑输入绝对值）：轻杆视为微调坡度，不触发扩展。 */
    public static final float ROLL_EXTEND_INPUT = 0.90F;
    /**
     * 「松过杆」的判定阈值（平滑输入绝对值）。
     * ⚠️ 不能用 &lt;0.10：0.45 输入低通下松 3 tick 只降到 0.17——降到 0.10 需
     * ~4-5 tick，「松一下再按」的自然节奏（2-3 tick）永远等不到重置，扩展手势
     * 完全失效（仿真 S2 初版复现）。2026-10-31 提到 0.60：松 <b>1 tick</b>
     * （1.0→0.55）即重置——旧值 0.35 要松 2 tick，松-按手势本身多出一拍延迟；
     * 满舵转弯时平滑输入恒 ≥0.90，0.60 不会误重置。
     */
    public static final float ROLL_EXTEND_RESET = 0.60F;
    /**
     * 扩展滚转触发窗口（tick）：从「松杆重置」起算，多久内平滑输入重新饱和且
     * 坡度顶到上限仍可触发。⚠️ 窗口必须从重置时刻计、且要足够宽：松杆期间坡度
     * PD 会把 bank 从饱和区拉回（仿真 S2：47°→35°），重新按住后要 ~17 tick 才能
     * 爬回饱和区——旧值 15（从按键起算）永远错过。25 兼顾两端：满覆盖 17 tick
     * 爬坡期；而「上机后从平飞直接满舵」爬到饱和需 ~58 tick，远超窗口，配合
     * pressTicks 初始 999 双保险不误触发。
     */
    public static final int ROLL_EXTEND_WINDOW = 25;
    /** 坡度饱和判定余量（度）：|bank| 达到 bankLimit-此值 即视为顶在坡度上限。 */
    public static final float ROLL_EXTEND_BANK_MARGIN_DEG = 2.0F;
    /**
     * 扩展滚转的坡度门限（bankLimit 的比例）。
     *
     * <p>旧实现用绝对值 {@code bankLimit - ROLL_EXTEND_BANK_MARGIN_DEG}（≈51°）：
     * 重按后输入平滑爬升的 4 tick 里，坡度指令把 target 拉到 {@code sm×bankLimit}
     * （先 25° 再 48°），bank 被从 53° 拽到 ~45° → <b>低于 51° 门限，必须等 bank
     * 重新爬回才能触发</b>（合计 ~13 tick「按了没反应」+ bank 非单调波动，体感
     * 「从转弯到倒飞不流畅」）。改比例门限 0.62×bankLimit（53° 时 ≈33°）：
     * 重按瞬间即满足，零爬回等待；点按微调坡度（bank 10~20°）仍远低于门限，
     * 不会误触发。仿真 tools/j20_inverted_sim.py S2 验证触发延迟 13t → 3t。
     */
    public static final float ROLL_EXTEND_BANK_FRACTION = 0.62F;
    /**
     * 「有效压杆」阈值（平滑输入绝对值）：低于此值 = 松杆 → 滚转阻尼保持当前
     * 姿态（<b>回正逻辑已移除</b>，2026-10-31 用户指令：松杆不再自动改平）。
     * 数值与 {@link #ROLL_EXTEND_RESET} 相同不是巧合：同一个 0.45 输入低通事实
     * （满舵松开 2 tick 即 0.55→0.3025）决定两个阈值——2 tick 内切入保持，
     * 松杆期坡度几乎不漂移（仿真 S8：漂移 5.5° 后停住）；键盘点按压坡的输入
     * 峰值（0.55~0.83）仍在阈值之上，点按累积坡度的操作语法不受影响。
     */
    public static final float ROLL_STICK_ACTIVE_INPUT = 0.35F;

    // ---- 双击按住 = 连续滚转（2026-11-28，对齐永无止境「按住就滚」的机动易用性）----
    /**
     * 双击窗口（tick）：两击之间的<b>松杆时长</b> ≤ 此值即视为同一组「双击并按住」
     * 手势（⚠️ 不能按「上升沿到上升沿」计距离：低通要 ~4 t 才爬到满舵门限，两击
     * 各自的爬坡期会被算进窗口，自然双击永远超窗——仿真 R2 初版复现）。
     * 手势 = 快速双击 A/D 后<b>按住</b>第二击 → 锁存速率通道（与既有「满舵松-再按」
     * 手势共用同一 {@code rollExtendLatched} 与下游速率指令），按住期间持续滚转
     * （J-20 240°/s、F-14 170°/s），松手即停（阻尼保持姿态）。
     * 从平飞到全速率滚转约 0.7 s——永无止境式「按住就滚」的等价手感，且不动
     * 任何已调优语义：单击点按（累积坡度）、长按转弯（坡度指令）、既有松-再按
     * 手势全部原样保留。
     */
    public static final int DOUBLE_ROLL_GAP_TICKS = 6;
    /**
     * 确认按住（tick）：第二击须<b>连续满舵</b>（|turn| ≥ {@link #ROLL_EXTEND_INPUT}）
     * 此时长才锁存——「点按累积坡度」是短按（2~4 t，低通爬不到满舵并保持），永远
     * 不达确认，零误触；已知的固有边界：轻点一下后 ≤0.3 s 内决定「按住不放」正式
     * 转弯会触发滚转（两击节奏上无法区分），松手即恢复。
     */
    public static final int DOUBLE_ROLL_CONFIRM_TICKS = 5;

    // ---- 键盘手感增强（2026-11-28，参考卓越前线 aircraftEngine）----
    /** A/D 按住后滚转率爬坡到满率所需 tick 数（0.4 秒）；轻点仍给初始比例，保持点按微调。 */
    private static final int ROLL_HOLD_RAMP_TICKS = 8;
    /** 爬坡起点比例：按下瞬间给 45% 滚转率（晚调参 35→45%：用户反馈僵硬，压坡起步更快）。 */
    private static final float ROLL_HOLD_MIN = 0.45F;
    /** 方向舵自动压坡：坡度上限 60°、开始淡出 45°、最大附加滚转率（度/tick）。 */
    private static final float AUTO_BANK_MAX_DEG = 60.0F;
    private static final float AUTO_BANK_FULL_DEG = 45.0F;
    private static final float AUTO_BANK_RATE = 2.2F;
    /** 近水平俯仰自动配平：只在小俯仰内生效，每 tick 收敛 2% 当前俯仰角。 */
    private static final float PITCH_TRIM_MAX_DEG = 20.0F;
    private static final float PITCH_TRIM_PER_TICK = 0.02F;

    // ⛔ 不要恢复俯仰姿态包线（±30°/弹簧软化带都算）：参考项目 chinese-steel 的
    //    FlightModel 完全没有姿态包线；正是 ±30° 姿态包线让机头一到 30° 就被顶住，
    //    钟摆/越顶永远做不出来（仿真对照：带包线 16/26，去包线 26/26）。姿态改由
    //    纵向风标静稳定约束（见 step() 的俯仰段）。
    //
    // ⚠️ 运动学协调转弯（ω = g·tanφ/v 世界系施加 + 航迹补差 + 上述
    //    rateYawTurnMax 软饱和）已于 2026-11-28 随「全量对齐永无止境」整链删除：
    //    转向现在只由升力矢量（物理）+ 航向风标（机头追航迹）给出，
    //    FlightSpec 里的 rateYawTurnMax / coordMinSpeed 字段保留为预留位
    //    （record 结构不动，避免无谓的构造点扩散）。

    // 最大载荷系数（maxLoadFactor）随机型走，见 {@link FlightSpec.Limits}。
    // ⛔ 迎角硬限幅（旧 MAX_AOA_DEG = 12°）已整体移除（2026-10-31）；
    //    2026-11-22 起 align 卓越前线街机模型，Cl 饱和平台与大迎角分离阻力也一并删除：
    //    升力只受 maxLoadFactor（结构过载上限）约束，高迎角不再有升力衰减惩罚。

    // ---- 机动动作专用：近垂直推力衰减 + 低头辅助（普通飞行不触发）----
    // 这两组曲线原先由「过失速门控」驱动；2026-11-22 失速模型整体移除后，
    // 只剩眼镜蛇机动（ManeuverController 的 MANEUVER_THRUST_FADE）使用：
    //   · 近垂直姿态下发动机有效推力衰减到 0（油门数值不动，HUD 不跳），
    //     否则推力会把机头 85° 的眼镜蛇顶着做竖直爬升（实测 +225 格/6 s）；
    //   · 速度耗尽后由低头辅助把机头从尾冲里拽回来，动作才能收尾。
    // ⛔ 不要把它们接回普通飞行：没有失速状态可判定，任何无条件生效都会
    //    变成「飞控抢杆」体感（2026-10-31 包线保护移除的同一教训）。
    /** 推力衰减起始（nose.y ≈ 47°）。 */
    public static final float MANEUVER_FADE_START_NY = 0.68F;
    /** 推力衰减满值（nose.y ≈ 79°）。 */
    public static final float MANEUVER_FADE_END_NY = 0.96F;
    /** 顶点残余推力系数：0 = 完全失去推力。 */
    public static final float MANEUVER_FADE_MIN = 0.0F;

    // ---- 眼镜蛇机动的低头辅助 ----
    /** 钟锤低头力矩（度/tick）：速度耗尽后把机头从尾冲里推向前方。 */
    public static final float MANEUVER_NOSE_DROP = 2.40F;
    /** 触发低头力矩的空速上限（方块/tick）：高速筋斗/库尔比特不触发。 */
    public static final float MANEUVER_NOSE_DROP_TRIGGER_SPEED = 1.20F;
    /** 触发低头力矩的迎角（度）：大迎角/尾冲才触发。 */
    public static final float MANEUVER_NOSE_DROP_TRIGGER_ALPHA = 60.0F;
    /** 低头力矩开始生效的迎角（度）。 */
    public static final float MANEUVER_NOSE_DROP_ALPHA_START = 45.0F;
    /** 低头力矩完全生效的迎角（度）。 */
    public static final float MANEUVER_NOSE_DROP_ALPHA_END = 75.0F;

    /** 侧滑阻尼增益：只杀垂直于机头的横向漂移，不损失沿机头的正常速度。 */
    public static final float SIDESLIP_DAMP = 0.05F;
    /** 侧滑阻尼参考速度（方块/tick）：低于此速度不施加侧滑阻尼。 */
    public static final float SIDESLIP_DAMP_MIN_SPEED = 0.35F;

    // ---- 操控面阻力（2026-11-28，ywzj §8.7；全机型共用，非机型参数）----
    // cd 附加量 = |杆量| × 系数：拉杆/踩舵/滚转都掉速，高速段更明显。
    // 标定：满杆俯仰在巡航 2.4 格/t 时 ≈ +0.012 格/t² 阻力（约军推的 12%）——
    // 大杆量机动有可感的能量代价但不得压垮筋斗/殷麦曼的越顶能量预算
    //（2026-11-28 晚调参：初版 0.007 让筋斗在越顶前跌破 0.85 能量保护被中止）；
    // 偏航/滚转按 1/4、1/8 递减（对齐 ywzj 的 1、1/4、1/8 比例）。
    /** 俯仰操控面阻力系数（满杆 cd 附加量）。 */
    public static final float CTL_DRAG_PITCH = 0.0040F;
    /** 偏航操控面阻力系数。 */
    public static final float CTL_DRAG_YAW = 0.0018F;
    /** 滚转操控面阻力系数。 */
    public static final float CTL_DRAG_ROLL = 0.0009F;

    // ---- 航向风标（2026-11-28 二次移植永无止境，用户确认全量架构）----
    /**
     * 机头追航迹的风标增益（度/tick 每单位 sinβ·eff）。标定：巡航 67° 稳态盘旋
     * （升力掰出的航迹转向 ≈ g·tanφ/v ≈ 3.4°/t）时机尾外甩 β ≈ 11°——机头滞后、
     * 机身甩着跟上的 ywzj 观感（对端参照：ywzj 的无输入尾舵回正 ke·−β/5，
     * 平衡侧滑同为 10°+ 量级）。调「咬得更紧/更松」只动这一个旋钮：
     * 调大 = 侧滑更小、转向更利索；调小 = 漂移更夸张、摆动更绵。
     * （2026-11-28 晚调参 15→18：用户反馈僵硬——增益低了机头追航迹太慢，
     * 压坡后飞机「入了弯姿态却不出弯」，转向整体拖沓。）
     */
    public static final float TRACK_YAW_GAIN = 18.0F;
    /** 风标追迹率上限（度/tick）：深侧滑回收封顶，防甩头过冲成翻滚。 */
    public static final float TRACK_YAW_MAX_DEG = 10.0F;

    /** 纵向风标开始介入的迎角（度）：低于此值完全不叠加，保证「松杆保持俯仰」。 */
    public static final float STAB_PITCH_ALPHA_ON = 8.0F;
    /** 纵向风标满值迎角（度）：大迎角/尾冲段由它把机头拽回气流方向。 */
    public static final float STAB_PITCH_ALPHA_FULL = 20.0F;

    // 地面操纵（摩擦三档 / 前轮转向 / 抬轮角 / 松杆回平）随机型走，见
    // {@link FlightSpec.Ground}。三档摩擦的语义（§8.1）：
    //   frictionRoll   有油门滑跑 —— 接近纯滚阻，让加速真实累加（旧 0.97 每秒损耗 54%）；
    //   frictionIdle   收油门滑行 —— 快速停住；
    //   parkingFriction 无人驾驶驻车 —— 强制停下，防「下机后自己滑走」。

    // ---- 真实起飞过程（滑跑 → 抬轮 → 离地）：参数见 {@link FlightSpec.Ground} ----
    // 真实 J-20 起飞：加力滑跑 → 达到抬轮速度 VR 后升降舵才有足够权限抬头
    // （低速舵面无力，抬不起来就离不了地）→ 抬头到限制角后升力超过重力才离地。
    // 旧实现三个门槛全缺：地面满舵 0.35 s 就抬到 15°，15° 抬头在 0.59 格/t
    // （约 42 km/h）升力就超过重力 —— 踩油门 1 秒多就能起飞（「几秒完成」根因）。
    // 参数经 tools/j20_takeoff_sim.py 时序仿真校验，重构后的基线见交付报告。
    //
    // ⚠️ thrustScale 的由来：0.46 时抬轮产生的诱导阻力（cl≈0.4~1.0 使 cd 翻倍）
    //    会把速度按在 1.50，而旧离地门恰好从 1.50 才开始释放 → 升力恒 0 →
    //    「加速后一直抬不起来」（2026-10-31 用户反馈）。0.52 提供越过抬轮阻力的余量。
    // ⚠️ liftOffReleaseSpeed 必须 ≤ 抬轮速度 + 小余量：抬轮后诱导阻力会把速度
    //    压住（约 1.50~1.55），门若从 1.50 起释放就形成「抬轮→掉速→门关→起不来」
    //    的死循环（已实测）。
    // ---- 减速保持（speed hold）：减速板松开后自动油门维持新基准速度 ----
    /** 速度保持死区（格/tick）：误差在此范围内不动油门，防止油门抖动。 */
    public static final float SPEED_HOLD_DEADBAND = 0.06F;
    /** 自动油门的比例增益（err=0.1 时每 tick 调 0.012 油门）。 */
    public static final float SPEED_HOLD_GAIN = 0.12F;
    /** 自动油门单 tick 调节上限（防步长过大）。 */
    public static final float SPEED_HOLD_MAX_RATE = 0.06F;
    /** 速度保持的下限（低于此速退出，防低速锁死）。 */
    public static final float SPEED_HOLD_MIN_SPEED = 0.60F;
    /** 速度保持的上限（高于此速退出；J-20 极速 3.40，保持无意义）。 */
    public static final float SPEED_HOLD_MAX_SPEED = 3.40F;

    /** 载荷补偿开始淡出的坡度（弧度，75°）。 */
    public static final float COMP_FADE_START_RAD = 1.309F;
    /** 载荷补偿完全归零的坡度（弧度，95°）。 */
    public static final float COMP_FADE_END_RAD = 1.658F;
    /** 补偿分母的下限（cos 的最小取值）。 */
    public static final float MIN_COS_BANK = 0.18F;

    public static final float DEG = Mth.DEG_TO_RAD;
    public static final float RAD = Mth.RAD_TO_DEG;

    // ---------------------------------------------------------------- 状态

    private float ratePitch;
    private float rateRoll;
    private float rateYaw;
    private float throttle;
    /** 供 HUD / 尾焰使用的空速缓存。 */
    private float lastAirspeed;
    /** 上一 tick 的手动横滚输入（-1..1）。供相机决定滚转跟随强度。 */
    private float lastRollInput;
    // ---- 减速保持状态（speed hold）----
    /** 减速保持激活：自动油门把速度稳定在 speedHoldTarget。 */
    private boolean speedHoldActive;
    /** 减速保持目标速度（减速板松开瞬间抓取的当前速度 = 新的基准）。 */
    private float speedHoldTarget;
    /** 上一 tick 减速板输入（边沿检测：松开瞬间抓取基准）。 */
    private boolean prevBrakeInput;
    /** 减速保持刚激活（首 tick 前馈配平油门，消除满油门惯性超调）。 */
    private boolean speedHoldJustActivated;
    private float lastAlphaDeg;
    /**
     * 上一 tick 的纵向过载（{@code |升力| / 重力}，1 ≈ 平飞，6 ≈ 大过载盘旋）。
     *
     * <p>只给客户端 HUD / 相机（FOV 压缩、镜头下移、暗角）读取，<b>不参与物理</b>。
     * 用升力而不是加速度差分：升力就是机翼实际承受的气动载荷，含坡度盘旋与
     * 拉杆的合成量；加速度差分还会把重力与推力混进去。地面静止时为 0（机轮承重）。
     */
    private float lastLoadFactor = 1.0F;

    // ---- 只读气动快照（供客户端座舱动态/遥测读取，不参与物理）----
    /** 上一 tick 的有符号侧滑角（度）：速度在机体右轴的分量 / 前向分量。 */
    private float lastSideslipDeg;
    /** 上一 tick 的推力（方块/tick²，沿机头方向）。 */
    private float lastThrust;
    /** 上一 tick 的气动阻力（含减速板，方块/tick²）。 */
    private float lastDrag;
    /** 上一 tick 的升力（有符号，方块/tick²）。 */
    private float lastLift;
    /**
     * 距上次「松杆重置」（平滑输入 &lt;{@code ROLL_EXTEND_RESET}）的按住 tick 数。
     * 初始 999（视为从未松杆），与 {@link #rollExtendArmed} 配合防误触发。
     */
    private int rollExtendPressTicks = 999;
    /**
     * 是否经历过真实的「松杆」（上机后首次按压不置位）。
     * ⚠️ 不能只靠 {@code rollExtendPressTicks} 初始 999 + 触发窗口：窗口是
     * 「重置后 25 tick 内」，上机后前 25 tick 的 pressTicks 天然落进窗口——
     * 旧版靠「bank 爬到 51° 需 &gt;25 tick」的隐含时序侥幸避开；2026-10-31 门限
     * 降到 0.62×bankLimit（≈33°，11 tick 即达）后立即暴露「平飞满舵误触发翻滚」。
     * 显式布尔把「从未松杆」与「松杆后重按」彻底分开。
     */
    private boolean rollExtendArmed;
    /** 是否曾按压到满舵（>=ROLL_EXTEND_INPUT）。上机后 sm 从 0 起步，初值就落在
     *  松杆区——若不加此门，「第一次按压」会被当成「松过杆」，压坡到 33° 即误触发。 */
    private boolean rollExtendWasPressed;
    /** 扩展滚转已触发（速率指令接管正半区），松杆重置时解除。 */
    private boolean rollExtendLatched;
    // ---- 双击按住连续滚转的手势检测（全部瞬态；两个 reset 必须清零，见 F6 结论卡）----
    /** 上一击的方向（0 = 无）。配对只看「两击之间的松杆时长」，不看上升沿距离。 */
    private float dblStrikeSign;
    /** 当前/最近一次松杆已持续的 tick 数（上升沿出现时读它 = 两击间隔）。 */
    private int dblReleaseLen;
    /** 上一 tick 是否松杆（压杆起始沿检测用）。 */
    private boolean dblWasReleased = true;
    /** 候选确认中的方向（0 = 无候选）。第二击须连续满舵 ≥ {@link #DOUBLE_ROLL_CONFIRM_TICKS}。 */
    private float dblHoldSign;
    /** 候选已连续满舵的 tick 数。 */
    private int dblHoldTicks;
    /**
     * 机动动作系统覆写位（{@link ManeuverController} 每 tick 写入，0 = 无机动）。
     * 机动结束（{@code maneuverMode = 0}）后自动恢复默认行为。
     */
    public int maneuverMode;
    /**
     * 滚转强制速率通道：横滚/殷麦曼半滚等动作需要「持续满舵滚转」，而正半区
     * 坡度指令会卡在最大坡度（扩展滚转手势需要松杆-重按，脚本无法模拟）——
     * 置位时跳过坡度指令通道，A/D 直接给滚转速率。
     */
    public static final int MANEUVER_FORCE_RATE_ROLL = 1 << 1;
    /**
     * <b>强制机体俯仰语义</b>：关闭「倒飞时 W/S 反转成世界语义」的翻转。
     *
     * <p>筋斗 / 殷麦曼需要满拉杆连续越过顶点。但倒飞俯仰语义在机头过顶后会把
     * 拉杆按 {@code levelness·inverted} 抵消（机头 25° 上仰时抵消 100%）——
     * 实测筋斗在 85° 后开始反向低头，最后以「倒扣、机头 25° 上仰」的稳态
     * 巡航爬升（+437 格）跑到 600 tick 超时。<b>不是脚本没给杆，是物理层把杆
     * 吃掉了</b>。
     *
     * <p>只对「必须过顶」的动作置位（{@link ManeuverController#flightFlags()}），
     * 手动飞行与其它动作完全不受影响。
     */
    public static final int MANEUVER_BODY_PITCH = 1 << 2;
    /**
     * <b>近垂直推力衰减</b>（眼镜蛇机动专用）。
     *
     * <p>为什么眼镜蛇需要它：脚本把机头拉到 85° 并保持时，飞控会把航迹也拉到 85°
     * （升力足够让航迹跟随，实测迎角始终 &lt;2°），飞机于是变成一架<b>被推力顶着
     * 竖直爬升</b>的火箭——实测 6 秒保持段净增 225 格。真实眼镜蛇靠的是速度迅速
     * 耗尽（推力在近垂直姿态基本不产生有效升力方向的分量），所以这里只借「推力随
     * 仰角衰减」这一条，不借姿态辅助：油门数值不动（HUD 不跳），只是发动机在大
     * 仰角下失去有效推力。
     *
     * <p>衰减曲线用 {@code MANEUVER_FADE_*}：47° 起衰减、79° 以上接近 0。
     */
    public static final int MANEUVER_THRUST_FADE = 1 << 3;
    /**
     * <b>人机驾驶：直控三轴杆量</b>（{@code BotPilot} 专用）。
     *
     * <p>空中的人机没有鼠标与键盘：它要的是「压住 30° 坡度」「保持 9° 俯仰」这类连续量，
     * 而键盘通道只有 0/1 两态的累加、鼠标通道的滚转权限随 {@code cos(坡度)} 衰减且航向
     * 对准后强制改平 —— 两者都表达不了「压住坡度转弯」。置位后走与机动脚本同一条通道
     * （{@code updateStick} 的 {@code maneuverMode != 0} 分支）：{@code in.pitch/turn/yaw}
     * 直接作为体轴角速度指令，跳过键盘累加 / 鼠标瞄准 / 松杆改平这一层键盘适配。
     * 物理（升力、阻力、风标、角速度上限）一行不变。
     *
     * <p>⛔ 只在服务端、AI 驾驶且已离地时置位（地面仍走键盘通道：A/D = 前轮转向、
     * S = 抬轮）；玩家驾驶与客户端预测永不置位。
     */
    public static final int MANEUVER_BOT_PILOT = 1 << 4;

    /** 机体俯仰角速度（度/tick，正 = 抬头）：机动累积量用。 */
    public float ratePitchDeg() {
        return this.ratePitch;
    }

    /** 机体滚转角速度（度/tick，正 = 右滚）：机动累积量用。 */
    public float rateRollDeg() {
        return this.rateRoll;
    }

    /** 诊断：本 tick 气动把航迹实际掰过的角度（度，正 = 右转）。 */
    public float pathTurnDeg() {
        return this.pathTurnDeg;
    }

    /** 减速保持是否激活（HUD/状态提示用）。 */
    /**
     * 扩展滚转是否处于锁存（速率指令通道）状态。
     *
     * <p>仅供测试与 HUD 诊断。正常飞行中它应当在「压满坡度 → 松杆 → 再压同向」这一
     * 手势下才为真；<b>反向压舵（改平）绝不能进入该状态</b>，否则飞机会滚过 0°
     * 继续往反方向滚。
     */
    public boolean rollExtendActive() {
        return this.rollExtendLatched;
    }

    public boolean speedHoldActive() {
        return this.speedHoldActive;
    }

    /** 减速保持的目标速度（格/tick）。 */
    public float speedHoldTarget() {
        return this.speedHoldTarget;
    }
    /**
     * 本 tick <b>气动</b>把航迹实际掰过的角度（度，正 = 右转）。
     *
     * <p>纯诊断读数（2026-11-28 起航迹转向只此一路：升力矢量掰航迹，机头由
     * 偏航段的风标 {@code trackYaw} 追上来——不再有运动学 ω 与补差可供对照）。
     */
    private float pathTurnDeg;
    /**
     * 永无止境式增量杆量（-1..1）。按键按住时每 tick 累加一步，松杆自动改平。
     * 与旧 FBW 的「瞬时指令」不同：它是跨 tick 的状态，必须在离机/换段时清零。
     */
    private float stickPitch;
    private float stickRoll;
    private float stickYaw;
    /**
     * Q/E <b>手动</b>方向舵占比（0..1）。
     *
     * <p>自动协调的侧滑反馈按 {@code (1 - yawManual)} 衰减：Q/E 蹬满舵时反馈归零，
     * 保留「手动制造侧滑」的能力；松手后反馈接管。鼠标瞄准给的方向舵<b>不计入</b>
     * 手动占比 —— 那是自动通道，本来就该与侧滑反馈共存。
     */
    private float yawManual;
    /** 诊断：本 tick 请求的位移与 move() 之后实际产生的位移（方块）。 */
    private float lastRequestedMove;
    private float lastActualMove;
    /**
     * 本 tick 的<b>基础</b>坡度上限（度）＝ clamp(空速 × bankPerSpeed, minBank, maxBank)，
     * 即坡度棘轮与倒飞/扩展通道之前的数值。
     *
     * <p>对外只读。{@link ManeuverController} 需要它把「目标坡度（度）」换算成
     * A/D 通道的归一化指令（{@code turn = 目标坡度 / bankLimit}）——否则脚本里
     * 只能写死一个「典型 bankLimit」，实际坡度会随空速漂（旧实现写死 55，
     * 高速段 68/55 = +24% 超调，与命令行的角度参数对不上）。
     */
    private float bankLimitDeg;

    /** A/D 按住爬坡状态：已按住的 tick 数与按下方向（换向时重新爬坡）。 */
    private int rollHoldTicks;
    private float rollHoldSign;

    // 复用实例，避免逐 tick 分配
    private final Vector3f nose = new Vector3f();
    private final Vector3f up = new Vector3f();
    private final Vector3f right = new Vector3f();
    private final Vector3f tmpVec = new Vector3f();
    private final Quaternionf dq = new Quaternionf();

    public float throttle() {
        return this.throttle;
    }

    /** 上一 tick 的纵向过载（1 ≈ 平飞）。仅供客户端表现层读取。 */
    public float lastLoadFactor() {
        return this.lastLoadFactor;
    }

    /** 上一 tick 的有符号侧滑角（度）。仅供客户端表现层读取。 */
    public float sideslipDeg() {
        return this.lastSideslipDeg;
    }

    /** 上一 tick 的推力（方块/tick²，沿机头）。仅供客户端表现层读取。 */
    public float lastThrust() {
        return this.lastThrust;
    }

    /** 上一 tick 的气动阻力（含减速板，方块/tick²）。仅供客户端表现层读取。 */
    public float lastDrag() {
        return this.lastDrag;
    }

    /** 上一 tick 的升力（有符号，方块/tick²）。仅供客户端表现层读取。 */
    public float lastLift() {
        return this.lastLift;
    }

    /** 切断油门（驾驶员离开时必须调用）。 */
    public void cutThrottle() {
        this.throttle = 0.0F;
    }

    /** 直接设定油门（夹紧到 0..1）。 */
    public void setThrottle(float value) {
        this.throttle = Mth.clamp(value, 0.0F, 1.0F);
    }

    /**
     * 客户端开始本地预测时，把瞬态状态对齐到服务端同步值。
     * 否则带着冻结的陈旧油门重新预测会与服务器分叉。
     *
     * <p>覆盖所有「依赖历史输入/机动模式」的瞬态：机动脚本模式、上一 tick 的
     * 杆量/迎角读数如果不重置，断线重连或瞬移校正后的前几 tick 会带着旧状态
     * 积分，两端短暂发散（表现为校正后机身晃一下）。
     */
    public void alignForPrediction(float serverThrottle) {
        this.setThrottle(serverThrottle);
        this.resetControlTransients();
    }

    /**
     * 丢弃上一段操纵的历史瞬态（速率 / 坡度回路 / 减速保持 / 机动模式）。
     *
     * <p>驾驶员离机时必须调用：否则无人物理会带着最后一 tick 的 {@code ratePitch/
     * rateRoll/rateYaw} 继续积分，飞机在空中自己翻筋斗，然后以异常姿态砸地。
     * 与 {@link #alignForPrediction} 共用同一份清理逻辑，只保留油门由调用方决定。
     */
    public void resetControlTransients() {
        this.ratePitch = 0.0F;
        this.rateRoll = 0.0F;
        this.rateYaw = 0.0F;
        this.speedHoldActive = false;
        this.speedHoldTarget = 0.0F;
        this.prevBrakeInput = false;
        this.speedHoldJustActivated = false;
        this.stickPitch = 0.0F;
        this.stickRoll = 0.0F;
        this.stickYaw = 0.0F;
        this.yawManual = 0.0F;
        this.rollExtendPressTicks = 999;
        this.rollExtendArmed = false;
        this.rollExtendWasPressed = false;
        this.rollExtendLatched = false;
        // 双击手势检测状态：不重置会让重连/瞬移校正后的前几 tick 带旧敲击史积分
        this.dblStrikeSign = 0.0F;
        this.dblReleaseLen = 0;
        this.dblWasReleased = true;
        this.dblHoldSign = 0.0F;
        this.dblHoldTicks = 0;
        // 机动脚本与历史输入读数：换段/无人物理必须从干净状态开始
        this.maneuverMode = 0;
        this.lastRollInput = 0.0F;
        this.lastAlphaDeg = 0.0F;
        this.lastSideslipDeg = 0.0F;
        this.lastThrust = 0.0F;
        this.lastDrag = 0.0F;
        this.lastLift = 0.0F;
    }

    public float airspeed() {
        return this.lastAirspeed;
    }

    /** 上一 tick 的手动横滚输入（-1..1）。供相机/客户端读数使用。 */
    public float rollInput() {
        return this.lastRollInput;
    }

    public float angleOfAttackDeg() {
        return this.lastAlphaDeg;
    }

    public float lastRequestedMove() {
        return this.lastRequestedMove;
    }

    public float lastActualMove() {
        return this.lastActualMove;
    }

    /**
     * 本 tick 的基础坡度上限（度）：{@code clamp(空速 × bankPerSpeed, minBank, maxBank)}。
     *
     * <p>与 {@code step()} 内的 {@code bankLimit} 同源，但<b>不含</b>「坡度保持棘轮」
     * （棘轮会把上限抬到已建立的坡度，用它反算指令会形成正反馈）。机动脚本用它
     * 把目标坡度换算成归一化 A/D 指令。
     */
    public float bankLimitDeg() {
        return this.bankLimitDeg;
    }

    /**
     * 给定空速下的基础坡度上限（度）：{@code clamp(v·bankPerSpeed, minBank, maxBank)}。
     *
     * <p>与 {@code step()} 内使用的是<b>同一个函数</b>——机动脚本要按它把「目标坡度
     * （度）」换算成归一化 A/D 指令。⛔ 不要在脚本里复制这个公式或写死一个
     * 「典型坡度」：前者会与飞控漂移，后者会在高速段系统性超调（旧实现写死 55，
     * v≥1.24 时 bankLimit 已是 68，实际坡度比命令值大 24%）。
     */
    public float bankLimitDegFor(float airspeed) {
        FlightSpec.Handling hand = this.spec.handling();
        return Mth.clamp(airspeed * hand.bankPerSpeed(),
                hand.minBankLimitDeg(), hand.maxBankDeg());
    }

    public void setOrientation(FlightBody e, Quaternionf q) {
        e.orientation().set(q);
        this.ratePitch = this.rateRoll = this.rateYaw = 0;
    }

    public void resetMotion() {
        this.ratePitch = this.rateRoll = this.rateYaw = 0;
        this.speedHoldActive = false;
        this.speedHoldTarget = 0.0F;
        this.prevBrakeInput = false;
        this.speedHoldJustActivated = false;
        this.throttle = 0;
        this.stickPitch = 0.0F;
        this.stickRoll = 0.0F;
        this.stickYaw = 0.0F;
        this.yawManual = 0.0F;
        this.lastAirspeed = 0;
        this.lastSideslipDeg = 0.0F;
        this.lastThrust = 0.0F;
        this.lastDrag = 0.0F;
        this.lastLift = 0.0F;
        this.rollExtendPressTicks = 999;
        this.rollExtendArmed = false;
        this.rollExtendWasPressed = false;
        this.rollExtendLatched = false;
        this.dblStrikeSign = 0.0F;
        this.dblReleaseLen = 0;
        this.dblWasReleased = true;
        this.dblHoldSign = 0.0F;
        this.dblHoldTicks = 0;
    }

    // ---------------------------------------------------------------- 主循环

    /**
     * 推进一个服务端 tick。
     *
     * @param e       飞行积分体（{@link J20Entity} 或离线验证台的桩体）
     * @param in      本 tick 的操控输入（无驾驶员时传入全零输入）
     * @param piloted 是否有驾驶员
     */
    public void step(FlightBody e, FlightInput in, boolean piloted) {
        final Quaternionf orient = e.orientation();
        Vec3 vel = e.bodyVelocity();

        // 机体轴（世界空间）
        orient.transform(new Vector3f(0, 0, -1), this.nose);
        orient.transform(new Vector3f(0, 1, 0), this.up);
        orient.transform(new Vector3f(1, 0, 0), this.right);
        final Vec3 noseVec = new Vec3(this.nose.x, this.nose.y, this.nose.z);
        final Vec3 upVec = new Vec3(this.up.x, this.up.y, this.up.z);
        final Vec3 rightVec = new Vec3(this.right.x, this.right.y, this.right.z);

        final boolean onGround = e.bodyOnGround();
        final FlightSpec.Wing wing = this.spec.wing();
        final FlightSpec.Ground ground = this.spec.ground();
        final FlightSpec.Aero legacyAero = this.spec.aero();

        // ---- 油门：对齐 ywzj 每 tick ±5% ----
        if (piloted) {
            if (in.has(FlightInput.ACT_THROTTLE_UP)) {
                this.throttle = Math.min(1.0F, this.throttle + 0.05F);
            }
            if (in.has(FlightInput.ACT_THROTTLE_DOWN)) {
                this.throttle = Math.max(0.0F, this.throttle - 0.05F);
            }
        }

        final float airspeed = (float) vel.length();
        this.lastAirspeed = airspeed;

        // ---- 空气密度（ywzj §8.3）：64 格以下满效率 ----
        float scaleAir = 1.0F;
        if (wing.ceiling() > 64.0F) {
            double alt = e.bodyY();
            if (alt > 64.0D) {
                scaleAir = Mth.clamp((float) Math.sqrt(
                        Math.max(0.0D, wing.ceiling() - alt) / (wing.ceiling() - 64.0D)), 0.001F, 1.0F);
            }
        }

        // ---- 减速保持：沿用既有自动油门语义，配平量按新阻力模型折算 ----
        final boolean brakingNow = in.has(FlightInput.ACT_BRAKE) && !onGround;
        if (brakingNow && !this.prevBrakeInput) {
            this.speedHoldActive = false;
        } else if (!brakingNow && this.prevBrakeInput && !onGround) {
            if (airspeed >= SPEED_HOLD_MIN_SPEED && airspeed <= SPEED_HOLD_MAX_SPEED) {
                this.speedHoldActive = true;
                this.speedHoldTarget = airspeed;
                this.speedHoldJustActivated = true;
            }
        }
        this.prevBrakeInput = brakingNow;
        if (this.speedHoldActive) {
            boolean playerThrottle = in.has(FlightInput.ACT_THROTTLE_UP)
                    || in.has(FlightInput.ACT_THROTTLE_DOWN)
                    || in.has(FlightInput.ACT_AFTERBURNER);
            if (onGround || playerThrottle
                    || airspeed < SPEED_HOLD_MIN_SPEED
                    || airspeed > SPEED_HOLD_MAX_SPEED) {
                this.speedHoldActive = false;
            } else {
                if (this.speedHoldJustActivated) {
                    this.speedHoldJustActivated = false;
                    float trim = airspeed * airspeed * wing.airDragKMin() / Math.max(1.0E-4F, wing.thrust());
                    this.throttle = Mth.clamp(trim, 0.0F, 1.0F);
                }
                float err = this.speedHoldTarget - airspeed;
                if (Math.abs(err) > SPEED_HOLD_DEADBAND) {
                    float delta = Mth.clamp(err * SPEED_HOLD_GAIN,
                            -SPEED_HOLD_MAX_RATE, SPEED_HOLD_MAX_RATE);
                    this.throttle = Mth.clamp(this.throttle + delta, 0.0F, 1.0F);
                }
            }
        }

        // ---- 派生姿态（自动改平需要）----
        final float bankRad = bankAngle(orient);
        final float bankDeg = bankRad * RAD;
        final float pitchDeg = (float) Math.asin(Mth.clamp(this.nose.y, -1.0F, 1.0F)) * RAD;
        this.bankLimitDeg = bankLimitDegFor(airspeed);

        // ---- 杆量：按住累加、松杆自动改平（机动脚本直接给杆量）----
        updateStick(in, onGround, pitchDeg, bankDeg, piloted, noseVec, upVec, rightVec);

        // ---- 前向/侧滑读数（用于推力方向与风标；迎角在推力+重力之后按 ywzj 口径算）----
        final float vForward = (float) (vel.x * this.nose.x + vel.y * this.nose.y + vel.z * this.nose.z);
        final float vRightBody = (float) (vel.x * this.right.x
                + vel.y * this.right.y + vel.z * this.right.z);
        this.lastSideslipDeg = airspeed > 1.0E-4F
                ? (float) Math.atan2(vRightBody, vForward) * RAD : 0.0F;
        final float forwardFactor = Mth.clamp(vForward / Math.max(airspeed, 1.0E-4F), 0.0F, 1.0F);

        // ---- 力累加（方块/tick²）----
        Vec3 airSpeed = vel;

        // 推力：沿机头（地面取水平投影），加力 = thrustK
        float thrustAccel = this.throttle * wing.thrust();
        if (in.has(FlightInput.ACT_AFTERBURNER)) {
            thrustAccel *= wing.thrustK();
        }
        if (onGround) {
            thrustAccel *= ground.thrustScale();
        }
        thrustAccel *= (0.35F + 0.65F * forwardFactor);
        if ((this.maneuverMode & MANEUVER_THRUST_FADE) != 0) {
            float fade = Mth.clamp((this.nose.y - MANEUVER_FADE_START_NY)
                    / (MANEUVER_FADE_END_NY - MANEUVER_FADE_START_NY), 0.0F, 1.0F);
            thrustAccel *= 1.0F - (1.0F - MANEUVER_FADE_MIN) * fade;
        }
        this.lastThrust = thrustAccel;
        Vec3 thrustDir = noseVec;
        if (onGround) {
            double hlen = Math.hypot(this.nose.x, this.nose.z);
            if (hlen > 1.0E-4D) {
                thrustDir = new Vec3(this.nose.x / hlen, 0.0D, this.nose.z / hlen);
            }
        }
        airSpeed = airSpeed.add(thrustDir.scale(thrustAccel));

        // 重力
        airSpeed = airSpeed.add(0.0D, -GRAVITY, 0.0D);

        // ---- 迎角 / 阻力系数 / 升力（ywzj 顺序：推力+重力之后取当前空速）----
        double alNow = airSpeed.length();
        float alpha = 0.0F;
        if (alNow > 1.0E-4D) {
            double cosA = Mth.clamp((airSpeed.x * this.up.x
                    + airSpeed.y * this.up.y + airSpeed.z * this.up.z) / alNow, -1.0D, 1.0D);
            alpha = (float) (Math.acos(cosA) - Math.PI / 2.0D);
        }
        final float alphaDeg = alpha * RAD;
        this.lastAlphaDeg = alphaDeg;
        final double sinAlpha = Math.abs(Math.sin(alpha));
        final double k = (wing.airDragKMax() - wing.airDragKMin()) * sinAlpha + wing.airDragKMin();
        final double speedSquared = alNow * alNow;

        // 阻力：v²·(k + 操控面 + 起落架/减速板)，沿速度方向
        if (alNow > 1.0E-4D) {
            double controlDrag = (Math.abs(this.stickPitch) * wing.xRotInputDragK()
                    + Math.abs(this.stickYaw) * wing.yRotInputDragK()
                    + Math.abs(this.stickRoll) * wing.zRotInputDragK()) * wing.airDragKMin();
            if (onGround) {
                // 地面升降舵不产生全量气动阻力：保留一点舵面阻力感，但不能让
                // 「按住 S 抬轮」的控制阻力把滑跑速度压到抬轮速度以下（否则永远
                // 到不了 VR，松开 S 才能加速、按住 S 反而减速，起飞逻辑死锁）。
                controlDrag *= 0.25D;
            }
            double cd = k + controlDrag;
            if (onGround) {
                // 机轮/地效阻力：ywzj 原版没有这一项；本项目保留少量（0.005）
                // 既保滑跑有阻感，又不能让地面平衡速度低于抬轮速度。
                cd += 0.005D;
            } else if (e.isGearDown()) {
                cd += legacyAero.cdGear();
            }
            if (in.has(FlightInput.ACT_BRAKE) && !onGround) {
                // 空中减速板：约等于三倍寄生阻力（旧模型 0.10·dragK·v² 的同量级）
                cd += wing.airDragKMin() * 3.0D;
            }
            double dragMag = speedSquared * cd;
            this.lastDrag = (float) dragMag;
            double newSpeed = Math.max(0.0D, alNow - dragMag);
            airSpeed = airSpeed.normalize().scale(newSpeed);
        }

        // 升力：沿机体上方向（ywzj 不做气流平面投影；失速段按项目约束删除）
        // ⛔ ywzj 没有 maxLoadFactor 上限：升力完全由 v²·k·迎角项给出。
        // 但 ywzj 在 ±angleOfAttackMax 之外会进入失速分支（升力衰减）；本项目
        // 硬约束禁止失速，因此这里只把<b>升力用的迎角</b>夹到 ±αMax，避免
        // 垂尾/尾冲姿态下线性项被放大到几十 G；阻力仍用完整 |sinα|。
        float liftAlphaDeg = Mth.clamp(alphaDeg,
                -wing.angleOfAttackMax(), wing.angleOfAttackMax());
        float liftAccel = (float) (speedSquared * k
                * (wing.liftToDragK() * scaleAir
                + 2.0D * scaleAir * liftAlphaDeg / wing.angleOfAttackMax()));
        this.lastLift = liftAccel;
        this.lastLoadFactor = Math.abs(liftAccel) / GRAVITY;
        if (Math.abs(liftAccel) > 1.0E-6F) {
            airSpeed = airSpeed.add(upVec.scale(liftAccel));
        }

        // 尾舵力：ywzj ft = vFwd²·8·k·sin(侧滑角)
        if (alNow > 1.0E-4D) {
            double alAfterLift = airSpeed.length();
            double cosY = Mth.clamp((airSpeed.x * this.right.x
                    + airSpeed.y * this.right.y + airSpeed.z * this.right.z)
                    / alAfterLift, -1.0D, 1.0D);
            double angleY = Math.acos(cosY) - Math.PI / 2.0D;
            double at = airSpeed.dot(noseVec);
            double tailForce = at * at * 8.0D * k * Math.sin(angleY);
            airSpeed = airSpeed.add(rightVec.scale(tailForce));
        }

        // 速度硬上限
        double speed = airSpeed.length();
        if (speed > legacyAero.maxSpeed()) {
            airSpeed = airSpeed.scale(legacyAero.maxSpeed() / speed);
        }

        // 本 tick 气动把航迹掰了多少度（HUD/风标读数）
        this.pathTurnDeg = 0.0F;
        if (Math.hypot(vel.x, vel.z) > 0.10D && Math.hypot(airSpeed.x, airSpeed.z) > 0.10D) {
            double yawBefore = Math.atan2(-vel.x, vel.z);
            double yawAfter = Math.atan2(-airSpeed.x, airSpeed.z);
            double d = Math.toDegrees(yawAfter - yawBefore);
            if (d > 180.0D) {
                d -= 360.0D;
            } else if (d < -180.0D) {
                d += 360.0D;
            }
            this.pathTurnDeg = (float) d;
        }

        // ---- 角速率：杆量 × min(上限, 空气密度·空速·turnRateBySpeed×上限) ----
        final double ke = scaleAir * airspeed * wing.turnRateBySpeed();
        float pitchRate = this.stickPitch * (float) Math.min(wing.xTurnRate(), ke * wing.xTurnRate());
        // ywzj 滚转 = 杆量 × min(zTurnRate, ke×zTurnRate)，直接角速率。
        // 旧 FBW 的「杆量→目标坡度 + 坡度 PD」是键盘补丁，和永无止境
        // 「按住 A/D 就持续滚、鼠标/松杆才回平」的手感差一个量级，已删除。
        float rollRate = this.stickRoll * (float) Math.min(wing.zTurnRate(), ke * wing.zTurnRate());
        // ---- 侧滑反馈（风标）：机头追航迹 ----
        // ywzj 无输入尾舵：yRotDiff = ke × (-d) / 5，d = 速度与机体左轴的夹角 - 90°。
        // 本项目正偏航 = 右，因此等价为 ke × 侧滑角 / 5（弧度→度）。
        // 这比旧 trackYaw 增益 18 温和得多：机头滞后航迹、机尾外甩，是
        // 永无止境那种「机身甩着跟上」的来源。
        final float sideslipRad = this.lastSideslipDeg * DEG;
        final float weathervane = vForward > 0.0F
                ? (float) ke * sideslipRad / 5.0F * RAD : 0.0F;
        // 自动协调：方向舵有输入时**也**叠加侧滑反馈（按 Q/E 手动占比衰减），仅空中生效。
        //   · 松杆 / 鼠标瞄准给舵时 100% 生效 → 压坡度转弯机头自动对准航迹、不甩尾；
        //   · Q/E 蹬满舵时归零 → 保留手动制造侧滑的能力；
        //   · 地面不叠加：地面转向会把水平速度对齐机头，再加反馈只会抖。
        // ⛔ 这不是被删掉的运动学协调转弯（ω = g·tanφ/v 世界系施加）：这里只加偏航角速率，
        //    姿态积分的策略层一行未动。
        final float coordTerm = onGround ? 0.0F : weathervane * (1.0F - this.yawManual);
        float yawRate;
        if (Math.abs(this.stickYaw) > 0.01F) {
            double d = Math.min(wing.yTurnRate(), ke * wing.yTurnRate());
            // ywzj d3 = min(1, 2/|β°|)，没有本项目旧版的 0.35 地板：
            // 侧滑越大方向舵越软，深侧滑时主要靠风标收回，而不是硬踩舵。
            float suppress = Mth.clamp(2.0F / Math.max(Math.abs(this.lastSideslipDeg), 1.0F), 0.0F, 1.0F);
            yawRate = this.stickYaw * (float) d * suppress + coordTerm;
        } else {
            // 无方向舵输入：只剩侧滑反馈（与旧实现逐位相同）
            float eff = Mth.clamp(airspeed / 0.90F, 0.0F, 1.2F);
            yawRate = weathervane;
            // 大迎角纵向风标（防止尾冲永久悬挂；正常迎角不干预）
            float aoaEngage = Mth.clamp((Math.abs(alphaDeg) - STAB_PITCH_ALPHA_ON)
                    / (STAB_PITCH_ALPHA_FULL - STAB_PITCH_ALPHA_ON), 0.0F, 1.0F);
            if (airspeed > 0.08F && !onGround) {
                pitchRate += (float) ((vel.x * this.up.x + vel.y * this.up.y + vel.z * this.up.z)
                        / airspeed * this.spec.handling().stabPitch() * eff * aoaEngage);
            }
        }

        // 眼镜蛇机动的低头辅助（普通飞行不触发）
        if (!onGround && (this.maneuverMode & MANEUVER_THRUST_FADE) != 0
                && airspeed < MANEUVER_NOSE_DROP_TRIGGER_SPEED
                && Math.abs(alphaDeg) > MANEUVER_NOSE_DROP_TRIGGER_ALPHA
                && this.nose.y > 0.0F) {
            float alphaFade = Mth.clamp((Math.abs(alphaDeg) - MANEUVER_NOSE_DROP_ALPHA_START)
                    / (MANEUVER_NOSE_DROP_ALPHA_END - MANEUVER_NOSE_DROP_ALPHA_START), 0.0F, 1.0F);
            pitchRate -= MANEUVER_NOSE_DROP * alphaFade;
        }

        // ---- 地面操纵（ywzj FixedWingVehicle 同式）----
        // ywzj 地面没有 VR 抬轮门、没有强制改平、没有 W 滑行：A/D（地面转向杆）
        // 直接按空速比例转机头，并把速度对齐机头；升力达到重力自然离地。
        if (onGround) {
            float groundSpeed = (float) Math.hypot(airSpeed.x, airSpeed.z);
            if (Math.abs(this.stickYaw) > 0.01F) {
                yawRate += this.stickYaw * (groundSpeed / 1.4F);
            }
            if (pitchDeg <= 0.0F && pitchRate < 0.0F) {
                pitchRate = 0.0F;
            }
            float friction = (!piloted
                    || (this.throttle < 0.05F && !in.has(FlightInput.ACT_THROTTLE_UP)))
                    ? ground.frictionIdle() : ground.frictionRoll();
            if (in.has(FlightInput.ACT_BRAKE)) {
                friction *= 0.86F;
            }
            if (!piloted) {
                friction = ground.parkingFriction();
            }
            airSpeed = new Vec3(airSpeed.x * friction, airSpeed.y, airSpeed.z * friction);
        }

        // 角速率夹紧（保留策略层：上限的 1.6 倍给机动/阵风余量）
        pitchRate = Mth.clamp(pitchRate, -wing.xTurnRate() * 1.6F, wing.xTurnRate() * 1.6F);
        rollRate = Mth.clamp(rollRate, -wing.zTurnRate() * 1.6F, wing.zTurnRate() * 1.6F);
        yawRate = Mth.clamp(yawRate, -Math.max(wing.yTurnRate(), TRACK_YAW_MAX_DEG) * 1.6F,
                Math.max(wing.yTurnRate(), TRACK_YAW_MAX_DEG) * 1.6F);

        this.ratePitch = pitchRate;
        this.rateRoll = rollRate;
        this.rateYaw = yawRate;
        this.lastRollInput = this.stickRoll;

        // ---- 姿态积分：ywzj 的体轴顺序 rotateZ → rotateX → rotateY ----
        orient.rotateZ(-rollRate * DEG).rotateX(pitchRate * DEG).rotateY(-yawRate * DEG).normalize();
        if (Float.isNaN(orient.x) || Float.isNaN(orient.y)
                || Float.isNaN(orient.z) || Float.isNaN(orient.w)) {
            orient.identity().rotateY((float) Math.PI);
            resetMotion();
        }

        // ywzj 地面转向：转向杆（A/D）转机头后把水平速度对齐机头（否则会侧滑着走）
        if (onGround && Math.abs(this.stickYaw) > 0.01F) {
            Vector3f groundNose = orient.transform(new Vector3f(0, 0, -1));
            double h = Math.hypot(groundNose.x, groundNose.z);
            if (h > 1.0E-4D) {
                double speedH = Math.hypot(airSpeed.x, airSpeed.z);
                airSpeed = new Vec3(groundNose.x / h * speedH, airSpeed.y,
                        groundNose.z / h * speedH);
            }
        }

        e.setBodyVelocity(airSpeed);

        // ---- 位移 ----
        Vec3 moveVec = e.bodyVelocity();
        this.lastRequestedMove = (float) Math.sqrt(moveVec.x * moveVec.x + moveVec.z * moveVec.z);
        double px = e.bodyX();
        double pz = e.bodyZ();
        e.moveBody(net.minecraft.world.entity.MoverType.SELF, moveVec);
        double ddx = e.bodyX() - px;
        double ddz = e.bodyZ() - pz;
        this.lastActualMove = (float) Math.sqrt(ddx * ddx + ddz * ddz);
    }

    /** 线性逼近（浮点标量），避免依赖外部实体基类的工具方法。 */
    private static float moveToward(float value, float target, float step) {
        if (value < target) {
            return Math.min(value + step, target);
        }
        return Math.max(value - step, target);
    }

    /**
     * 增量杆量与鼠标瞄准。
     *
     * <p>手动模式：
     * <ul>
     *   <li>按住 W/S/A/D/Q/E：杆量每 tick 累加一步（ywzj {@code ±step}）；</li>
     *   <li>无按键 + 空中：按 ywzj 鼠标瞄准直接生成杆量——
     *       俯仰 = {@code aim·up × step × 40}，滚转目标 = {@code aim·right × step × 4}。
     *       相机指向哪，机头/坡度就追哪；视线回地平线即自动改平；</li>
     *   <li>地面：不用鼠标瞄准；<b>A/D 兼作前轮转向</b>（滚转杆在地面不再累加，
     *       否则离地瞬间会带着地面攒下的满舵突然压坡），Q/E 仍可用；</li>
     *   <li>方向舵的<b>自动协调</b>（侧滑反馈）始终存在，只有 Q/E 手动蹬舵时按
     *       {@link #yawManual} 衰减 —— 鼠标瞄准给的方向舵不计入手动占比。</li>
     * </ul>
     * 机动脚本（{@code maneuverMode != 0}）直接使用脚本杆量，不累加、不追鼠标。
     */
    private void updateStick(FlightInput in, boolean onGround, float pitchDeg, float bankDeg,
                             boolean piloted, Vec3 nose, Vec3 up, Vec3 right) {
        final FlightSpec.Wing wing = this.spec.wing();
        if (this.maneuverMode != 0) {
            this.stickPitch = Mth.clamp(in.pitch, -1.0F, 1.0F);
            this.stickRoll = Mth.clamp(in.turn, -1.0F, 1.0F);
            this.stickYaw = Mth.clamp(in.yaw, -1.0F, 1.0F);
            return;
        }
        // 鼠标瞄准向量（MC 约定：aimPitch 正 = 向下；aimYaw 正 = 右转）
        final Vec3 aim = aimVector(in.aimPitch, in.aimYaw);
        final float aimDotUp = (float) (aim.x * up.x + aim.y * up.y + aim.z * up.z);
        final float aimDotRight = (float) (aim.x * right.x + aim.y * right.y + aim.z * right.z);
        final float horizontalNose = (float) Math.hypot(nose.x, nose.z);
        // 机头接近垂直时航向角退化：此时只让鼠标控制俯仰，滚转回中，
        // 避免机头 90° 附近 bodyYaw 抖动导致机身突然 180° 翻滚。
        final boolean nearVertical = horizontalNose < 0.20F;
        final float bodyYaw = nearVertical ? in.aimYaw
                : (float) Math.toDegrees(Math.atan2(-nose.x, nose.z));
        final float aimYawErr = Mth.wrapDegrees(in.aimYaw - bodyYaw);

        // 俯仰杆
        if (in.pitch > 0.01F || in.pitch < -0.01F) {
            this.stickPitch = Mth.clamp(this.stickPitch
                    + Math.signum(in.pitch) * wing.xRotInputStep(), -1.0F, 1.0F);
        } else if (piloted && !onGround) {
            if (in.hasAim) {
                // ywzj：xRotInput = sign(-aim·up) × min(1, |aim·up| × step × 40)。
                // 本项目正杆量 = 抬头，所以符号取正。
                this.stickPitch = Mth.clamp(aimDotUp * wing.xRotInputStep() * 40.0F, -1.0F, 1.0F);
            } else {
                // 服务端输入超时：没有鼠标瞄准，按当前俯仰自动改平
                this.stickPitch = Mth.clamp(-pitchDeg / 30.0F, -1.0F, 1.0F);
            }
        } else if (piloted) {
            float target = Mth.clamp(-pitchDeg / 15.0F, -1.0F, 1.0F);
            this.stickPitch = moveToward(this.stickPitch, target, wing.xRotInputStep());
        } else {
            this.stickPitch = moveToward(this.stickPitch, 0.0F, wing.xRotInputStep());
        }

        // 地面 A/D 让位给前轮转向（见方向舵段）：地面滚转本来就几乎无效，
        // 累加滚转杆只会在离地瞬间突然压坡。
        final boolean groundSteer = piloted && onGround;
        final boolean turnPressed = in.turn > 0.01F || in.turn < -0.01F;

        // 滚转杆：按住 A/D 累加；松杆后由鼠标指向决定目标坡度
        if (groundSteer) {
            this.stickRoll = moveToward(this.stickRoll, 0.0F, wing.zRotInputStep());
        } else if (turnPressed) {
            this.stickRoll = Mth.clamp(this.stickRoll
                    + Math.signum(in.turn) * wing.zRotInputStep(), -1.0F, 1.0F);
        } else if (piloted && !onGround) {
            if (!in.hasAim || nearVertical) {
                this.stickRoll = moveToward(this.stickRoll, 0.0F, wing.zRotInputStep());
            } else if (Math.abs(aimYawErr) > 5.0F) {
                // ywzj：航向与准星差 >5° 时按 aim·right 直接给滚转杆；
                // 准星几乎在正前后（横向分量≈0）时滚转杆衰减到 1/4，避免乱滚。
                if (Math.abs(aimDotRight) <= 0.05F) {
                    this.stickRoll *= 0.25F;
                } else {
                    this.stickRoll = Math.copySign(
                            Math.min(1.0F, Math.abs(aimDotRight) * wing.zRotInputStep() * 4.0F),
                            aimDotRight);
                }
            } else {
                // ywzj：航向已对准准星（≤5°）→ 滚转杆回中、机翼自动改平。
                // 目标 = -sign(当前坡度) × min(1, |坡度|/128)，每 tick 逼近一个 step。
                float target = -Math.copySign(
                        Math.min(1.0F, Math.abs(bankDeg) / 128.0F), bankDeg);
                this.stickRoll = moveToward(this.stickRoll, target, wing.zRotInputStep());
            }
        } else {
            this.stickRoll = moveToward(this.stickRoll, 0.0F, wing.zRotInputStep());
        }

        // 方向舵杆：手动累加（同时记手动占比，衰减自动协调的侧滑反馈）；
        // 松杆后按鼠标横向分量追准星（ywzj 同链路）；
        // 地面没有鼠标瞄准，A/D 兼作前轮转向。
        // ⚠️ 2026-12-05：喷气机的 Q/E 方向舵键已移除，客户端上报的 in.yaw 恒为 0，
        //    因此手动累加分支只对机动脚本（maneuverMode 直接写 in.yaw）生效。
        if (in.yaw > 0.01F || in.yaw < -0.01F) {
            this.stickYaw = Mth.clamp(this.stickYaw
                    + Math.signum(in.yaw) * wing.yRotInputStep(), -1.0F, 1.0F);
            this.yawManual = Math.abs(this.stickYaw);
        } else if (piloted && !onGround && in.hasAim && !nearVertical) {
            this.stickYaw = Mth.clamp(aimDotRight * wing.yRotInputStep() * 8.0F, -1.0F, 1.0F);
            this.yawManual = moveToward(this.yawManual, 0.0F, wing.yRotInputStep());
        } else if (groundSteer && turnPressed) {
            this.stickYaw = Mth.clamp(this.stickYaw
                    + Math.signum(in.turn) * wing.yRotInputStep(), -1.0F, 1.0F);
            this.yawManual = moveToward(this.yawManual, 0.0F, wing.yRotInputStep());
        } else {
            this.stickYaw = moveToward(this.stickYaw, 0.0F, wing.yRotInputStep());
            this.yawManual = moveToward(this.yawManual, 0.0F, wing.yRotInputStep());
        }
    }

    /** MC 视线角 → 单位方向向量（pitch 正向下，yaw 正右转）。 */
    private static Vec3 aimVector(float aimPitchDeg, float aimYawDeg) {
        double p = Math.toRadians(aimPitchDeg);
        double y = Math.toRadians(aimYawDeg);
        double cp = Math.cos(p);
        return new Vec3(-Math.sin(y) * cp, -Math.sin(p), Math.cos(y) * cp);
    }

    /** 计算横滚角（弧度），右翼下沉为正。 */
    public static float bankAngle(Quaternionf orient) {
        Vector3f r = orient.transform(new Vector3f(1, 0, 0));
        Vector3f u = orient.transform(new Vector3f(0, 1, 0));
        return (float) -Math.atan2(r.y, u.y);
    }

    /** 计算相对地平线的俯仰角（度），抬头为正。 */
    public static float pitchDegrees(Quaternionf orient) {
        Vector3f n = orient.transform(new Vector3f(0, 0, -1));
        return (float) Math.asin(Mth.clamp(n.y, -1.0F, 1.0F)) * RAD;
    }
}
