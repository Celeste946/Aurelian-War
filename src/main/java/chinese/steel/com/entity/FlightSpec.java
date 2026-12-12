package chinese.steel.com.entity;

import net.minecraft.util.Mth;

/**
 * 机型飞行参数表（对齐 {@code chinese-steel} 架构 §10.2 方案 A / §14.7-C）。
 *
 * <h2>为什么要有这一层</h2>
 * 旧实现的全部气动常数是 {@link FlightModel} 的 {@code public static final}，
 * 全局唯一 ⇒ <b>任何机型共用同一套气动</b>。这与架构文档 §10.1 对 F-22 的批评
 * 完全同构：「F-22 与 F-16B 的极速、盘旋、爬升、失速边界逐项相同」。J-20 此前
 * 同样逐项共用 F-16B 基线，换机型只换外观与武器。
 *
 * <p>本 record 把「机型数据」与「飞控逻辑」拆开：
 * <ul>
 *   <li><b>本表</b>：机型数据（推力、升阻、角速度上限、地面性能）——换机型换表；</li>
 *   <li><b>{@link FlightModel}</b>：飞控逻辑（FBW 分支、协调转弯、机动动作）——
 *       全机型共用同一份 {@code step()}，<b>禁止</b>复制积分体（§10.2 方案 B 的
 *       两条物理必然漂移）。</li>
 * </ul>
 * 与文档的唯一例外：{@code GRAVITY} 仍是 {@link FlightModel#GRAVITY} 的全局常量 ——
 * 它是世界参数而非机型参数，跟着机型变会让同一天空下的重力不一致。
 *
 * <h2>单位制（§2.1，务必先读）</h2>
 * 1 方块 = 1 米，1 tick = 0.05 s。速度 方块/tick（×20 = m/s，×72 = km/h），
 * 加速度 方块/tick²（×400 = m/s²），角速度 度/tick（×20 = 度/秒）。
 *
 * <h2>J-20 的差异化推导（相对 F-16B 基线，温和档 ±10~15%）</h2>
 * <table border="1">
 *   <caption>机型数据来源与映射</caption>
 *   <tr><th>真实差异</th><th>映射到本模型的常数</th><th>取值理由</th></tr>
 *   <tr>
 *     <td>双发大推，推重比略高于 F-16（空载 ≈1.7 vs ≈1.5）</td>
 *     <td>{@code maxThrust} 0.090 → <b>0.094</b></td>
 *     <td>+4.4%。刻意不给满额：推重比再高会让平飞极速直接撞 {@code maxSpeed}
 *         钳制，速度区间失去层次（§7.1 的军推/加力两档会合并成一档）</td>
 *   </tr>
 *   <tr>
 *     <td>大函道比涡扇，加力比低于 F100 的 1.7</td>
 *     <td>{@code abThrustMult} 1.70 → <b>1.66</b></td>
 *     <td>加力总推力仍高 2%，但「军推→加力」的台阶更小，符合双发大推的加速手感</td>
 *   </tr>
 *   <tr>
 *     <td>翼载低于 F-16（空载 ≈233 vs ≈307 kg/m²）</td>
 *     <td>{@code liftK} 0.150 → <b>0.166</b></td>
 *     <td>+10.7%。同速下所需 Cl 更低 ⇒ 平飞最小速度 0.516 → <b>0.461</b> 格/t。
 *         安装角同步由 1.4° 收到 <b>1.1°</b>：升力整体上调后，滑跑「不拉杆」的
 *         升力余量只剩 7%，会把「必须先加速再拉杆」退化成「推油门就起飞」；
 *         收到 1.1° 后余量回到 ~27%（与重构前 31% 同级），配平速度 2.07 格/t
 *         也基本不变（旧 2.02）</td>
 *   </tr>
 *   <tr>
 *     <td>鸭翼 + 边条涡升，升力线斜率高于纯切尖三角翼</td>
 *     <td>{@code liftSlope} 4.0 → <b>4.4</b></td>
 *     <td>+10%。每弧度升力增量更大，大迎角段升力建立更快（2026-11-22 起
 *         Cl 为纯线性，不再有饱和平台）</td>
 *   </tr>
 *   <tr>
 *     <td>内埋弹舱 + 干净外形，零外挂阻力</td>
 *     <td>{@code cd0} 0.030 → <b>0.026</b></td>
 *     <td>−13%。军推平飞极速 2.43 → <b>2.69</b> 格/t（175 → 194 km/h）</td>
 *   </tr>
 *   <tr>
 *     <td>三角翼展弦比低，诱导阻力系数高</td>
 *     <td>{@code inducedK} 0.050 → <b>0.060</b></td>
 *     <td>+20%。大过载盘旋的能量消耗更快 —— 这是 J-20 与 F-16 手感的核心分野：
 *         瞬时指向好、持续盘旋掉速快</td>
 *   </tr>
 *   <tr>
 *     <td>放宽静稳定 + 全动垂尾</td>
 *     <td>{@code ratePitchMax} 2.2 → <b>2.35</b>；{@code rateYawMax} <b>0.60</b>
 *         （2026-11-22 由 0.70 回调：转向收敛）</td>
 *     <td>俯仰 44 → 47°/s；方向舵 12°/s（仍远低于文档 §2.4 的 56/18，
 *         键盘操纵下再高会失去可预测性）</td>
 *   </tr>
 * </table>
 *
 * <h2>调参纪律（§11.1）</h2>
 * 这些常数强耦合，改一处必须复核另一处：
 * <ul>
 *   <li>{@code liftK} × {@code liftSlope} ⇒ 平飞所需迎角与低速升力，同时决定
 *       所有低速门限（{@code liftOff*}、{@code rotate*}）能否实际达到；</li>
 *   <li>{@code cd0} / {@code inducedK} ⇒ 军推极速、滑跑加速、燃油航时；改极速会
 *       连带改变所有盘旋半径（半径 ∝ v²）；</li>
 *   <li>{@code maxBankDeg} ⇒ 需 1/cosφ 的过载，必须 ≤ {@code maxLoadFactor}；</li>
 *   <li>{@code rateXxxMax} ⇒ 与 {@code rateResponse} / {@code rateRollApproach}
 *       共同决定到位时间（步长 = 系数 × 上限），只改上限会让响应「变黏」。</li>
 * </ul>
 *
 * @param aero     气动：推力、升力、阻力（HUD/机动脚本的既有读数口径）
 * @param handling 操纵：权限门限、三轴角速度、坡度回路（HUD/机动脚本的既有读数口径）
 * @param limits   包线：过载上限与加载补偿参考
 * @param ground   地面：摩擦、抬轮、离地
 * @param wing     永无止境式固定翼参数：推力、迎角阻力、升阻比、杆量步进、三轴角速率
 */
public record FlightSpec(Aero aero, Handling handling, Limits limits, Ground ground, Wing wing) {

    /**
     * 气动组：推力 / 升力 / 阻力（§4）。
     *
     * @param maxThrust       军推满油门加速度（方块/tick²）。推重比 = maxThrust / GRAVITY
     * @param abThrustMult    加力推力倍数
     * @param maxSpeed        三维合速度硬上限（方块/tick）——区块加载与碰撞扫掠的安全边界
     * @param liftK           升力系数：lift = liftK · v² · Cl
     * @param liftSlope       升力线斜率（每弧度）
     * @param dragK           阻力系数：drag = dragK · v² · cd
     * @param cd0             寄生阻力（含机翼、进气道、挂架）
     * @param inducedK        诱导阻力系数（∝ Cl²）
     * @param cdGear          起落架放下时的附加寄生阻力（仅空中生效，§13 #7）
     * @param wingIncidenceDeg 机翼安装角：0° 俯仰即为平飞配平（固定气动配平，不是自动回正）
     * @param ceiling         实用升限（方块，ywzj §8.3）：64 格以下空气密度满效率，
     *                        以上按 sqrt((升限−y)/(升限−64)) 衰减，作用于升力
     * @param aoaDragK        迎角阻力系数（ywzj §8.4）：cd += aoaDragK·|sin α|，
     *                        大迎角机动额外掉速（巡航 α≈1° 时几乎无感）
     */
    public record Aero(
            float maxThrust,
            float abThrustMult,
            float maxSpeed,
            float liftK,
            float liftSlope,
            float dragK,
            float cd0,
            float inducedK,
            float cdGear,
            float wingIncidenceDeg,
            float ceiling,
            float aoaDragK) {
    }

    /**
     * 操纵组：权限与三轴角速度（§5）。
     *
     * @param controlRefSpeed  舵面效率满值所需空速（authority 的线性参考点）
     * @param authorityMin     舵面效率下限（低速仍保留的最小操纵力）
     * @param liftAuthSpeedRef 俯仰权限满值门限；低于此值按 (v/ref)² 衰减（§5.1）
     * @param ratePitchMax     俯仰率上限（度/tick），满权限
     * @param rateRollMax      滚转率上限（度/tick），满权限
     * @param rateYawMax       方向舵偏航率上限（度/tick）
     * @param rateResponse     角速度一阶/线性逼近系数（与上限共同决定步长）
     * @param stabPitch        纵向风标增益：机头追随来流 ⇒ 迎角静稳定
     * @param stabYaw          航向风标增益：航向静稳定
     * @param yawDamp          偏航率每 tick 保留比例（补足风标与方向舵的相位滞后）
     * @param maxBankDeg       A/D 满舵对应的目标坡度（度）
     * @param bankPerSpeed     低速坡度限制：目标坡度 ≤ 空速 × 此系数
     * @param minBankLimitDeg  最低坡度上限（度）
     * @param bankGain         坡度误差 → 滚转率（度/tick per 度）
     * @param bankDamp         坡度 PD 微分阻尼
     * @param rateRollApproach 滚转率逼近步长（度/tick per tick），兼作速度剖面的加速度
     * @param rateYawTurnMax   （预留，2026-11-28）运动学协调转弯删除后不再使用，
     *                         record 字段保留避免构造点扩散
     * @param coordMinSpeed    （预留，2026-11-28）同上
     */
    public record Handling(
            float controlRefSpeed,
            float authorityMin,
            float liftAuthSpeedRef,
            float ratePitchMax,
            float rateRollMax,
            float rateYawMax,
            float rateResponse,
            float stabPitch,
            float stabYaw,
            float yawDamp,
            float maxBankDeg,
            float bankPerSpeed,
            float minBankLimitDeg,
            float bankGain,
            float bankDamp,
            float rateRollApproach,
            float rateYawTurnMax,
            float coordMinSpeed) {
    }

    /**
     * 包线组（§6）。
     *
     * @param maxLoadFactor  升力上限（倍重力）。同时是最大可用坡度的约束：
     *                       maxBank ≤ acos(1 / maxLoadFactor)
     * @param compRollRateRef 加载补偿的滚转率参考：|rateRoll| 达到此值时补偿完全淡出
     *                        （防止 360° 横滚时 1/cos 被放大后突然撤销，§3.3 陷阱①）
     */
    public record Limits(
            float maxLoadFactor,
            float compRollRateRef) {
    }

    /**
     * 地面组（§8）。
     *
     * @param frictionRoll     有油门滑跑时每 tick 保留的水平速度比例
     * @param frictionIdle     收油门滑行时的强摩擦
     * @param parkingFriction  无人驾驶驻车摩擦
     * @param steer            前轮转向速率（度/tick）
     * @param maxPitchDeg      地面最大抬轮角（度）
     * @param pitchRate        地面抬轮角速率（度/tick）
     * @param pitchLevel       地面松杆回平增益（仅地面，飞行中绝不自动回正）
     * @param rotateSpeed      抬轮速度 VR：低于此速度升降舵无力
     * @param rotateFullSpeed  允许抬满 maxPitchDeg 的速度
     * @param liftOffSpeed     机轮承重上限：低于此速度升力被钳制
     * @param liftOffReleaseSpeed 离地门完全释放速度（≈VR）
     * @param thrustScale      地面有效推力系数（轮阻/地面效应总损耗）
     */
    public record Ground(
            float frictionRoll,
            float frictionIdle,
            float parkingFriction,
            float steer,
            float maxPitchDeg,
            float pitchRate,
            float pitchLevel,
            float rotateSpeed,
            float rotateFullSpeed,
            float liftOffSpeed,
            float liftOffReleaseSpeed,
            float thrustScale) {
    }

    /**
     * 永无止境式固定翼参数组（{@link FlightModel#step} 的唯一物理入口）。
     *
     * <p>公式口径与 ywzj {@code FixedWingVehicle.tickMove()} 对齐：
     * <ul>
     *   <li>推力 = {@code thrust × 油门}，沿机头（地面取水平投影）；</li>
     *   <li>阻力系数 {@code k = (kMax−kMin)·|sin α| + kMin}，阻力加速度 = {@code v²·k}；</li>
     *   <li>升力加速度 = {@code v²·k·(liftToDragK·空气密度 + 2·α/αMax)}，不再有失速段；</li>
     *   <li>三轴角速率 = 杆量 × min(该轴上限定值, 空气密度·v·turnRateBySpeed×上限定值)；</li>
     *   <li>杆量 = 按键按住时每 tick 累加 step，松杆按坡度/俯仰自动改平（仅手动模式）。</li>
     * </ul>
     *
     * <p>{@code aero}/{@code handling} 组继续保留给 HUD、机动脚本与相机读数，
     * 但不再参与 step 的受力与角速度积分。
     *
     * @param thrust            满油门推力加速度（方块/tick²）
     * @param thrustK           加力推力倍数（油门仍按 0..1 计，乘在推力上）
     * @param ceiling           实用升限（方块）：64 格以下空气密度 1，以上按 sqrt 衰减
     * @param airDragKMin       零迎角阻力系数（方块/tick² per (方块/tick)²）
     * @param airDragKMax       90° 迎角阻力系数
     * @param liftToDragK       零迎角升阻比系数（升力 = 阻力 × 此值）
     * @param angleOfAttackMin  负迎角参考（度）
     * @param angleOfAttackMax  正迎角参考（度）
     * @param xRotInputStep     俯仰杆每 tick 步进
     * @param yRotInputStep     方向舵杆每 tick 步进
     * @param zRotInputStep     滚转杆每 tick 步进
     * @param xRotInputDragK    俯仰满杆附加阻力（× airDragKMin）
     * @param yRotInputDragK    方向舵满杆附加阻力
     * @param zRotInputDragK    滚转满杆附加阻力
     * @param turnRateBySpeed   角速率随空速建立系数（ywzj 默认 1/2.5）
     * @param xTurnRate         满权限俯仰角速率上限（度/tick）
     * @param yTurnRate         满权限偏航角速率上限（度/tick）
     * @param zTurnRate         满权限滚转角速率上限（度/tick）
     */
    public record Wing(
            float thrust,
            float thrustK,
            float ceiling,
            float airDragKMin,
            float airDragKMax,
            float liftToDragK,
            float angleOfAttackMin,
            float angleOfAttackMax,
            float xRotInputStep,
            float yRotInputStep,
            float zRotInputStep,
            float xRotInputDragK,
            float yRotInputDragK,
            float zRotInputDragK,
            float turnRateBySpeed,
            float xTurnRate,
            float yTurnRate,
            float zTurnRate) {
    }

    /**
     * J-20 的永无止境式固定翼参数（按 ywzj 默认 J-10C 的 JSON 折算）。
     *
     * <p>ywzj J-10C：thrust 89000N、mass 9750kg、dragK 19.5/78、L/D 3、
     * turnRate 2.5/3/8、xRotInputStep 0.4。折算到「格/tick²」：
     * 推力 = 89000/9750/400 = 0.0228，阻力系数 = 19.5/9750 = 0.002。
     * 与旧表（推力 0.094 / 阻力 0.013 / L/D 0.64）相比，这是手感差异的根源。
     */
    private static final Wing WING_J20 = new Wing(
            0.0228F,  // thrust（89000N / 9750kg / 400）
            1.52F,    // thrustK（J-10C）
            512.0F,   // ceiling
            0.0020F,  // airDragKMin（19.5 / 9750）
            0.0080F,  // airDragKMax（78 / 9750）
            3.0F,     // liftToDragK（ywzj 固定翼默认 3）
            -10.0F,   // angleOfAttackMin
            25.0F,    // angleOfAttackMax
            0.40F,    // xRotInputStep（J-10C 0.4，比旧 0.2 更快到满杆）
            0.50F,    // yRotInputStep
            0.20F,    // zRotInputStep
            1.2F,     // xRotInputDragK（J-10C）
            0.25F,    // yRotInputDragK
            0.125F,   // zRotInputDragK
            0.40F,    // turnRateBySpeed
            3.00F,    // xTurnRate（J-10C 2.5；鼠标瞄准跟手性 +20%）
            3.00F,    // yTurnRate
            8.00F);   // zTurnRate（J-10C）

    /** F-14A 展开构型（按 ywzj 阵风 JSON 折算：thrust 100000/10000/400）。 */
    private static final Wing WING_F14 = new Wing(
            0.0250F,
            1.50F,
            512.0F,
            0.0020F,  // 20 / 10000
            0.0080F,  // 80 / 10000
            3.0F,
            -12.0F,
            22.0F,
            0.20F,
            0.50F,
            0.20F,
            1.0F,
            0.25F,
            0.125F,
            0.40F,
            2.40F,    // xTurnRate（阵风 2.0；鼠标跟手性 +20%）
            3.00F,
            8.00F);

    /** F-14A 完全后掠构型（68°）的永无止境式参数。 */
    private static final Wing WING_F14_SWEPT = new Wing(
            0.0250F,
            1.50F,
            512.0F,
            0.0019F,
            0.0090F,
            2.6F,
            -12.0F,
            22.0F,
            0.20F,
            0.50F,
            0.20F,
            1.0F,
            0.25F,
            0.125F,
            0.40F,
            2.20F,
            3.00F,
            5.50F);

    /** 变后掠构型的 Wing 插值：滚转上限沿用 57° 折点，其余线性。 */
    private static Wing lerpWing(float t, float rollT) {
        Wing a = WING_F14;
        Wing b = WING_F14_SWEPT;
        return new Wing(
                Mth.lerp(t, a.thrust(), b.thrust()),
                a.thrustK(),
                a.ceiling(),
                Mth.lerp(t, a.airDragKMin(), b.airDragKMin()),
                Mth.lerp(t, a.airDragKMax(), b.airDragKMax()),
                Mth.lerp(t, a.liftToDragK(), b.liftToDragK()),
                Mth.lerp(t, a.angleOfAttackMin(), b.angleOfAttackMin()),
                Mth.lerp(t, a.angleOfAttackMax(), b.angleOfAttackMax()),
                a.xRotInputStep(),
                a.yRotInputStep(),
                a.zRotInputStep(),
                a.xRotInputDragK(),
                a.yRotInputDragK(),
                a.zRotInputDragK(),
                a.turnRateBySpeed(),
                Mth.lerp(t, a.xTurnRate(), b.xTurnRate()),
                Mth.lerp(t, a.yTurnRate(), b.yTurnRate()),
                Mth.lerp(rollT, F14_ROLL_MIN_SWEEP, F14_ROLL_SWEPT_MAX));
    }

    /** 机型：J-20「威龙」（双发鸭式布局 / 大后掠三角翼 / 内埋弹舱）。 */
    public static final FlightSpec J20 = new FlightSpec(
            new Aero(
                    0.0228F,  // maxThrust（与 Wing.thrust 同步，供座舱惯性读数）
                    1.52F,    // abThrustMult
                    // 2026-11-22 用户指定「最快 245 km/h」：HUD 换算 ×72
                    // （1 格/tick = 72 km/h）⇒ 245/72 = 3.40 格/t。
                    // 加力阻力平衡点 3.461（tools/j20_envelope_sim.py）仍高于此值，
                    // 因此只抬硬上限即可达到，不需要加推力；军推极速 2.681 不变。
                    3.40F,    // maxSpeed
                    0.166F,   // liftK
                    4.4F,     // liftSlope
                    0.50F,    // dragK
                    0.026F,   // cd0
                    0.060F,   // inducedK
                    0.010F,   // cdGear
                    1.1F,     // wingIncidenceDeg
                    560.0F,   // ceiling（升限：高空升力按 sqrt 衰减，ywzj §8.3；
                              // 560 让中空 y=200 密度 ≈0.85，筋斗/盘旋能量预算不受压垮）
                    0.015F),  // aoaDragK（迎角阻力：α=10° +10% 寄生阻力；晚调参
                              // 0.030→0.015，初版与操控面阻力叠加压垮筋斗能量）
            new Handling(
                    0.90F,    // controlRefSpeed
                    0.35F,    // authorityMin
                    // 2026-11-28 手感调优（Q2-B）：0.40 → 0.70。
                    // 旧值下 0.4 格/t 以上俯仰权限就已满，起降段毫无重量感；
                    // 0.70 让低速抬头的权限随速度平方建立，巡航以上仍是满权限。
                    0.70F,    // liftAuthSpeedRef
                    2.35F,    // ratePitchMax
                    // 2026-11-22 第二轮：上一轮按「转向过快、幅度过大」收敛到
                    // 11.0 / 64 / 4.3（滚转率 / 坡度 / 协调转弯上限），实测又偏钝，
                    // 本轮上调「一些」，取回约 2/3 的差值：
                    //   滚转率 11.0→12.0（原 12.5），坡度 64→67（原 68），
                    //   协调转弯上限 4.3→5.0（原 5.2），方向舵偏航 0.60→0.66（原 0.70）。
                    // 稳定盘旋 ω = g·tanφ/v：67° 时 tanφ 2.05→2.36（+15%），
                    // 半径 −13%；低速段受 rateYawTurnMax 限制，5.0°/t 比 4.3 快 16%。
                    // 67° 需 2.56g，仍在 maxLoadFactor 3.2g 内、低于载荷补偿淡出区 75°。
                    12.0F,    // rateRollMax
                    0.66F,    // rateYawMax
                    0.20F,    // rateResponse
                    0.40F,    // stabPitch
                    0.40F,    // stabYaw
                    0.90F,    // yawDamp
                    67.0F,    // maxBankDeg
                    55.0F,    // bankPerSpeed
                    40.0F,    // minBankLimitDeg
                    0.80F,    // bankGain
                    // 2026-11-28 手感调优（Q3-A）：0.62 → 0.66。
                    // 阻尼项同时作用于两处：压杆时抑制滚转率冲过头，
                    // 松杆时（tgt = -rateRoll × bankDamp）指数衰减更快、机身停得更干脆。
                    // 再往上调满舵滚转率会掉 10% 以上、手感发钝，不建议超过 0.68。
                    0.66F,    // bankDamp
                    // 2026-11-28 手感调优（Q3-A）：8.0 → 9.5，压坡建立更快、
                    // 协调转弯更早接上（转弯拖沓感的主要来源之一）。
                    9.5F,     // rateRollApproach
                    // 2026-11-28 手感调优（Q3-A）：5.0 → 5.6，协调转弯上限略升。
                    5.6F,     // rateYawTurnMax
                    0.80F),   // coordMinSpeed
            new Limits(
                    3.20F,    // maxLoadFactor
                    6.0F),    // compRollRateRef
            new Ground(
                    0.995F,   // frictionRoll
                    0.88F,    // frictionIdle
                    0.72F,    // parkingFriction
                    1.50F,    // steer
                    15.0F,    // maxPitchDeg
                    0.9F,     // pitchRate
                    0.15F,    // pitchLevel
                    1.45F,    // rotateSpeed
                    1.55F,    // rotateFullSpeed
                    1.30F,    // liftOffSpeed
                    1.45F,    // liftOffReleaseSpeed
                    1.00F),   // thrustScale（ywzj 地面不额外衰减推力）
            WING_J20);

    // ================================================================ F-22

    /**
     * F-22「猛禽」的永无止境式固定翼参数（相对 J-20 小幅上调）。
     *
     * <p>取向：真实 F-22 的推重比、超音速巡航与过失速机动都优于 J-20，但本项目的
     * 速度带受区块加载与碰撞扫掠限制（3.0~3.4 格/tick），因此只在包线内取
     * 「略强于 J-20」：推力 +7%、加力倍数 1.52→1.60、极速 3.40→3.50、
     * 俯仰/滚转/协调转弯上限各 +6~8%、过载 3.2→3.4g。
     *
     * <p>⛔ 极速 3.50 仍低于格斗弹 3.60 / 中距弹 3.80 的极速（出膛初速 = 载机速率，
     * 弹速上限必须高于载机，否则全速发射时导弹反而减速）。
     */
    private static final Wing WING_F22 = new Wing(
            0.0245F,  // thrust（J-20 0.0228，+7%）
            1.60F,    // thrustK（J-20 1.52）
            560.0F,   // ceiling
            0.0019F,  // airDragKMin（内埋挂载更干净）
            0.0080F,  // airDragKMax
            3.2F,     // liftToDragK
            -12.0F,   // angleOfAttackMin
            27.0F,    // angleOfAttackMax
            0.42F,    // xRotInputStep
            0.50F,    // yRotInputStep
            0.22F,    // zRotInputStep
            1.2F,     // xRotInputDragK
            0.25F,    // yRotInputDragK
            0.125F,   // zRotInputDragK
            0.40F,    // turnRateBySpeed
            3.20F,    // xTurnRate
            3.10F,    // yTurnRate
            8.80F);   // zTurnRate

    /** 机型：F-22「猛禽」（双发常规布局 / 内埋弹舱 / 推力矢量）。 */
    public static final FlightSpec F22 = new FlightSpec(
            new Aero(
                    0.0245F,  // maxThrust（与 Wing.thrust 同步，供座舱惯性读数）
                    1.60F,    // abThrustMult
                    // 3.50 格/t ≈ 252 km/h（HUD ×72），高于 J-20 的 3.40（245 km/h）
                    3.50F,    // maxSpeed
                    0.170F,   // liftK
                    4.5F,     // liftSlope
                    0.50F,    // dragK
                    0.024F,   // cd0（内埋挂载，无外挂阻力）
                    0.058F,   // inducedK
                    0.010F,   // cdGear
                    1.1F,     // wingIncidenceDeg
                    600.0F,   // ceiling
                    0.015F),  // aoaDragK
            new Handling(
                    0.90F,    // controlRefSpeed
                    0.35F,    // authorityMin
                    0.70F,    // liftAuthSpeedRef
                    2.50F,    // ratePitchMax
                    13.0F,    // rateRollMax
                    0.70F,    // rateYawMax
                    0.20F,    // rateResponse
                    0.40F,    // stabPitch
                    0.40F,    // stabYaw
                    0.90F,    // yawDamp
                    // 68° 需 2.67g，仍在 maxLoadFactor 3.4g 内
                    68.0F,    // maxBankDeg
                    55.0F,    // bankPerSpeed
                    40.0F,    // minBankLimitDeg
                    0.80F,    // bankGain
                    // ⛔ 不要超过 0.68（满舵滚转率会掉 10%+）
                    0.66F,    // bankDamp
                    10.0F,    // rateRollApproach
                    6.0F,     // rateYawTurnMax
                    0.80F),   // coordMinSpeed
            new Limits(
                    3.40F,    // maxLoadFactor
                    6.0F),    // compRollRateRef
            new Ground(
                    0.995F,   // frictionRoll
                    0.88F,    // frictionIdle
                    0.72F,    // parkingFriction
                    1.50F,    // steer
                    15.0F,    // maxPitchDeg
                    0.9F,     // pitchRate
                    0.15F,    // pitchLevel
                    1.45F,    // rotateSpeed
                    1.55F,    // rotateFullSpeed
                    1.30F,    // liftOffSpeed
                    1.45F,    // liftOffReleaseSpeed
                    1.00F),   // thrustScale
            WING_F22);

    // ================================================================ F-14

    /** F-14 后掠角下限（完全展开，机翼前缘后掠 ≈20°）。 */
    public static final float F14_SWEEP_MIN = 20.0F;
    /** F-14 后掠角上限（正常飞行包线，机翼贴机身）。 */
    public static final float F14_SWEEP_MAX = 68.0F;
    /** F-14 过度后掠位（甲板停放/机库存放；飞行中锁定不可用）。 */
    public static final float F14_SWEEP_OVER = 75.0F;
    /**
     * 滚转控制逻辑分界点（度）。
     *
     * <p>低于该角度时扰流板（spoiler）与差动平尾联动，滚转权限为满值；
     * 高于该角度扰流板失效、仅差动平尾生效，滚转率线性下降到
     * {@link #F14_ROLL_SWEPT_MAX}。这是 F-14 可变后掠翼最显著的操纵差异，
     * 也是俯冲/高速截击时必须先收翼的气动理由。
     */
    public static final float F14_ROLL_SPLIT_DEG = 57.0F;
    /** 20° 时的滚转率上限（度/tick）：8.5 ≈ 170°/s，对齐 F-14A 实机约 180°/s 的滚转率。 */
    public static final float F14_ROLL_MIN_SWEEP = 8.5F;
    /** 68° 时的滚转率上限（度/tick）：仅差动平尾，5.5 ≈ 110°/s（实机大后掠时显著掉滚转）。 */
    public static final float F14_ROLL_SWEPT_MAX = 5.5F;

    /**
     * 机型：F-14A「雄猫」（双发双垂尾 / 可变后掠翼 / 舰载截击机）。
     *
     * <h2>与用户方案的速度重映射（务必先读）</h2>
     * 方案给的是<b>真实世界量级</b>（军推 220 方块/秒、加力 300 方块/秒）。本项目的
     * {@link FlightModel#GRAVITY} 是 0.060
     * 方块/tick²、1 tick = 0.05 s，速度带被刻意压缩到 {@code maxSpeed 3.0~3.4}
     * 方块/tick（216~245 km/h ≈ 60~68 方块/秒）—— 这是区块加载与碰撞扫掠的安全边界，
     * 68 方块/秒已是「12 秒飞过 16 个区块」的量级。
     *
     * <p>300 方块/秒 = 15 方块/tick，是项目上限的 5 倍，直接照搬会让实体每 tick
     * 跨越近一个区块，服务端必须先加载再判断碰撞，必然穿墙/掉区块。因此本表
     * <b>把绝对速度锚定到项目速度带</b>（缩放锚点：加力极速 300 → 2.95 格/tick）：
     * <table border="1">
     *   <caption>方案值 → 项目值</caption>
     *   <tr><th>项目</th><th>方案值</th><th>本表</th><th>换算</th></tr>
     *   <tr><td>加力极速</td><td>300 方块/秒</td><td>2.95 格/tick</td>
     *       <td>锚点。略低于 J-20 的 3.00（TF30 推力不足、机体更重）</td></tr>
     *   <tr><td>军推极速</td><td>220</td><td>2.27</td>
     *       <td>由 1.69 加力比反解，与方案的 220/300=0.733 同阶（2.27/2.95=0.77）</td></tr>
     * </table>
     * <p>2026-11-22 失速模型移除后，方案里的失速速度不再作为机型参数保留。
     *
     * <h2>过载：物理包线与显示分级分离</h2>
     * 方案要 6.5G 告警 / 7.5G 黑视。项目 {@code maxLoadFactor} 是<b>升力上限</b>
     * （J-20 = 3.2），数值直接等于 {@code |升力|/重力}，一旦设成 6.5，F-14 在
     * 2.9 格/tick 下的稳定盘旋半径会缩到 21 格 —— 比重型截击机应有的 45~55 格
     * 小一半，机动性反超 J-20，与机型定位矛盾。
     *
     * <p>因此物理层取 3.00（略低于 J-20，体现更大翼载），HUD 的 G 值按
     * ×2.17 的<b>显示系数</b>映射到 6.5G / 7.5G 告警线（{@code F14_G_DISPLAY_SCALE}）。
     * 显示层不参与物理，符合「表现层不反噬物理」的既有纪律。
     */
    public static final FlightSpec F14 = new FlightSpec(
            new Aero(
                    0.0250F,  // maxThrust（与 Wing.thrust 同步，供座舱惯性读数）
                    1.50F,    // abThrustMult（阵风 1.5）
                    // 3.05（原「略高于 J-20 的 3.00」；2026-11-22 J-20 按用户要求
                    // 提到 3.40，F-14 保持原值，不再与 J-20 比较）
                    3.05F,    // maxSpeed
                    0.133F,   // liftK
                    4.0F,     // liftSlope（常规翼型，低于 J-20 的鸭式 4.4）
                    0.50F,    // dragK
                    0.030F,   // cd0（外挂 6 弹 + 副油箱，高于 J-20 内埋的 0.026）
                    0.045F,   // inducedK（展弦比 7.3，远好于三角翼的 0.060）
                    0.012F,   // cdGear（前三点 + 四块舱门）
                    1.0F,     // wingIncidenceDeg
                    512.0F,   // ceiling（舰载机升限略低于 J-20）
                    0.022F),  // aoaDragK（常规翼型大迎角阻力更陡；初版 0.040 压垮机动能量）
            new Handling(
                    0.90F,    // controlRefSpeed
                    0.35F,    // authorityMin
                    0.42F,    // liftAuthSpeedRef（更重的机体，低速舵效更差）
                    // ---- 转向机动（2026-11-14 按真实 F-14A 下调）----
                    // F-14A 是重型舰载截击机，TF30 推力不足、翼载大，瞬时盘旋约
                    // 18~20°/s、稳定盘旋约 15°/s，滚转率约 180°/s（20° 后掠）。
                    // 旧值（俯仰 40°/s、方向舵 12°/s、坡度 65°）转得比 J-20 还利索，
                    // 与机型定位不符。本轮统一收紧约 10~20%，仍保留「可变后掠翼
                    // 展开时滚转优秀、收翼后明显变钝」的机型特征。
                    1.75F,    // ratePitchMax（35°/s，旧 40）
                    F14_ROLL_MIN_SWEEP,   // rateRollMax（20° 时，170°/s）
                    0.50F,    // rateYawMax（10°/s，旧 12）
                    0.20F,    // rateResponse
                    0.40F,    // stabPitch
                    0.40F,    // stabYaw
                    0.90F,    // yawDamp
                    60.0F,    // maxBankDeg（旧 65；tan60° 比 tan65° 少约 19% 盘旋角速度）
                    50.0F,    // bankPerSpeed
                    38.0F,    // minBankLimitDeg
                    0.75F,    // bankGain
                    0.50F,    // bankDamp
                    7.0F,     // rateRollApproach
                    4.2F,     // rateYawTurnMax（84°/s，旧 96）
                    0.80F),   // coordMinSpeed
            new Limits(
                    3.00F,    // maxLoadFactor（物理包线；HUD 显示另按 2.17× 映射）
                    5.5F),    // compRollRateRef
            new Ground(
                    0.995F,   // frictionRoll
                    0.88F,    // frictionIdle
                    0.72F,    // parkingFriction
                    1.40F,    // steer（舰载机前轮转角略小）
                    14.0F,    // maxPitchDeg
                    0.85F,    // pitchRate
                    0.15F,    // pitchLevel
                    // ---- 起飞门限：2026-11-07 修正「抬不起头」----
                    // 初版 rotateSpeed 1.50 高于军推下的地面平衡速度（1.44）：
                    //   平衡速度 v 满足 T·thrustScale = dragK·v²·cd0 + (1−friction)·v
                    //   0.077×0.50 = 0.015v² + 0.005v → v ≈ 1.44 < 1.50
                    // 于是「不开加力就永远达不到抬轮速度」，玩家体感是飞机滑跑到
                    // 头也不抬头。现在 thrustScale 提到 0.58（地面有效推力 +16%）、
                    // rotateSpeed 降到 1.38，平衡速度 1.57 —— 军推即可离地。
                    // 加力时平衡速度 2.09，仍留有大余量。
                    1.38F,    // rotateSpeed（VR）
                    1.50F,    // rotateFullSpeed
                    1.26F,    // liftOffSpeed（约 2.3× 1G 平飞最小速度，与 J-20 同阶）
                    1.40F,    // liftOffReleaseSpeed
                    1.00F),   // thrustScale（ywzj 地面不额外衰减推力）
            WING_F14);

    /**
     * 后掠角 → 气动参数表（F-14 唯一入口）。
     *
     * <p>线性插值，锚点只有 20°（{@link #F14}）与 68°（{@link #F14_SWEPT}）两条，
     * 中间构型全部由 {@link net.minecraft.util.Mth#lerp} 生成。滚转率在
     * {@link #F14_ROLL_SPLIT_DEG} 处有<b>折点</b>（扰流板失效），不是一条直线。
     *
     * @param sweepDeg 当前后掠角（度）；超出 20~68 一律按端点处理
     */
    public static FlightSpec f14(float sweepDeg) {
        float t = Mth.clamp((sweepDeg - F14_SWEEP_MIN) / (F14_SWEEP_MAX - F14_SWEEP_MIN),
                0.0F, 1.0F);
        if (t <= 0.0F) {
            return F14;
        }
        if (t >= 1.0F) {
            return F14_SWEPT;
        }
        Aero a = F14.aero();
        Aero b = F14_SWEPT.aero();
        Handling ha = F14.handling();
        Handling hb = F14_SWEPT.handling();
        Limits la = F14.limits();
        Limits lb = F14_SWEPT.limits();
        // ---- 升力：liftK 线性插值 ----
        // 旧实现由「目标失速速度」反解 liftK（因失速速度对 liftK 非线性）；
        // 2026-11-22 失速模型移除后不再有失速速度字段，直接线性插值即可。
        // 中间构型的升力会略高于旧的 1/v² 曲线（过渡段约 +20%），属街机化取舍。
        // 滚转率折点：20°~57° 恒为满值，57°~68° 线性衰减到仅差动平尾的权限
        float split = (F14_ROLL_SPLIT_DEG - F14_SWEEP_MIN) / (F14_SWEEP_MAX - F14_SWEEP_MIN);
        float rollT = t <= split ? 0.0F
                : Mth.clamp((t - split) / (1.0F - split), 0.0F, 1.0F);
        return new FlightSpec(
                new Aero(
                        Mth.lerp(t, a.maxThrust(), b.maxThrust()),
                        a.abThrustMult(),   // 加力比是发动机常数，不随后掠变化
                        Mth.lerp(t, a.maxSpeed(), b.maxSpeed()),
                        Mth.lerp(t, a.liftK(), b.liftK()),
                        Mth.lerp(t, a.liftSlope(), b.liftSlope()),
                        a.dragK(),
                        Mth.lerp(t, a.cd0(), b.cd0()),
                        Mth.lerp(t, a.inducedK(), b.inducedK()),
                        a.cdGear(),
                        a.wingIncidenceDeg(),
                        a.ceiling(),        // 升限随机翼后掠不变
                        Mth.lerp(t, a.aoaDragK(), b.aoaDragK())),
                new Handling(
                        ha.controlRefSpeed(),
                        ha.authorityMin(),
                        ha.liftAuthSpeedRef(),
                        Mth.lerp(t, ha.ratePitchMax(), hb.ratePitchMax()),
                        Mth.lerp(rollT, F14_ROLL_MIN_SWEEP, F14_ROLL_SWEPT_MAX),
                        ha.rateYawMax(),
                        ha.rateResponse(),
                        ha.stabPitch(),
                        ha.stabYaw(),
                        ha.yawDamp(),
                        Mth.lerp(t, ha.maxBankDeg(), hb.maxBankDeg()),
                        Mth.lerp(t, ha.bankPerSpeed(), hb.bankPerSpeed()),
                        ha.minBankLimitDeg(),
                        ha.bankGain(),
                        ha.bankDamp(),
                        ha.rateRollApproach(),
                        ha.rateYawTurnMax(),
                        ha.coordMinSpeed()),
                new Limits(
                        Mth.lerp(t, la.maxLoadFactor(), lb.maxLoadFactor()),
                        la.compRollRateRef()),
                F14.ground(),   // 起落架/滑跑特性与后掠角无关
                lerpWing(t, rollT));
    }

    /**
     * F-14 完全后掠（68°）构型。只由 {@link #f14(float)} 使用 —— 与 {@link #F14}
     * 成对出现，两者的插值就是整条变后掠包线。
     *
     * <p>关键差异（全部由 cos(Λ) 的升力损失推出，不是手感调参）：
     * <ul>
     *   <li>liftK 0.133 → <b>0.0448</b>：升力线斜率随 cos(68°) 掉到 0.375 倍，
     *       升力能力同步大幅下降（中间构型线性插值）；</li>
     *   <li>inducedK 0.045 → <b>0.070</b>：有效展弦比随翼展收缩而下降；</li>
     *   <li>cd0 0.030 → <b>0.028</b>：湿面积略减（高速截击构型的真实收益）；</li>
     *   <li>maxLoadFactor 3.00 → <b>2.60</b>：高后掠时结构限制收紧；</li>
     *   <li>maxBankDeg 60 → <b>50</b>：滚转权限下降连带限制可用坡度。</li>
     * </ul>
     */
    public static final FlightSpec F14_SWEPT = new FlightSpec(
            new Aero(
                    0.077F,   // maxThrust（发动机不变）
                    1.69F,    // abThrustMult
                    3.15F,    // maxSpeed（后掠减阻，极速略升）
                    0.0448F,  // liftK（随后掠大幅下降）
                    3.0F,     // liftSlope（cos 律下降）
                    0.50F,    // dragK
                    0.028F,   // cd0（湿面积略减）
                    0.070F,   // inducedK（有效展弦比下降）
                    0.012F,   // cdGear
                    1.0F,     // wingIncidenceDeg
                    512.0F,   // ceiling（发动机不变，升限不变）
                    0.028F),  // aoaDragK（收翼后大迎角阻力更陡）
            new Handling(
                    0.90F,
                    0.35F,
                    0.42F,
                    1.55F,    // ratePitchMax（31°/s；全动平尾在 68° 时效率略降）
                    F14_ROLL_SWEPT_MAX,
                    0.45F,    // rateYawMax（9°/s）
                    0.20F,
                    0.40F,
                    0.40F,
                    0.90F,
                    50.0F,    // maxBankDeg（55 → 50，收翼后转向进一步变钝）
                    45.0F,    // bankPerSpeed
                    38.0F,
                    0.75F,
                    0.50F,
                    7.0F,
                    4.2F,     // rateYawTurnMax（84°/s）
                    0.80F),
            new Limits(
                    2.60F,    // maxLoadFactor
                    5.5F),
            F14.ground(),
            WING_F14_SWEPT);

    /** F-14 过载显示系数：物理 3.0 → HUD 6.5 告警线（方案值）。 */
    public static final float F14_G_DISPLAY_SCALE = 2.17F;
}
