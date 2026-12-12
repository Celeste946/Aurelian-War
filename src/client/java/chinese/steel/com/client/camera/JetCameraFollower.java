package chinese.steel.com.client.camera;

import chinese.steel.com.client.input.VehicleInputMode;
import chinese.steel.com.client.input.VehicleKey;
import chinese.steel.com.client.mixin.MouseHandlerAccessor;
import chinese.steel.com.entity.JetCockpit;
import net.minecraft.world.entity.Entity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * <b>驾驶视角跟随（逐帧）</b>的 Minecraft 侧薄门面 —— 只做四件事：
 * <b>推进抖动 → 算 dt → 交给解算器 → 写回玩家朝向</b>。
 * （1:1 复刻自主包 chinese-steel 的 {@code F16bCameraFollower}。）
 *
 * <p>全部数学（角度 wrap、瞬移判定、增量叠加、反解 yaw/pitch）都在
 * {@link CameraFollowSolver} 里，且那个类<b>不依赖 Minecraft</b>、时间步长由外部注入，
 * 因此过顶 / 倒飞 / 低帧率 / 瞬移等场景可以直接在测试里复现，不必实机试手感。
 *
 * <h2>为什么必须逐帧（而不是 tick）</h2>
 * 把姿态增量放在 {@code ClientTickEvents.END_CLIENT_TICK} 里施加，而 tick 固定 20Hz、
 * 渲染 60~144fps：一次 tick 内飞机最多转 10~15°，全部集中在同一帧施加 ⇒ 视觉上
 * 「跟着走三帧、猛跳一下」。且它与鼠标环视共用同一个角度 —— 鼠标逐帧、飞机 20Hz，
 * 速度差一个数量级 ⇒「鼠标顺、机身一顿一顿」。逐帧施加即消除该台阶。
 *
 * <h2>⭐ 与主包唯一的一处实现差异：{@code yRotO} 的同步方式</h2>
 * 主包直接 {@code player.yRotO = player.getYRot()}（把原版插值抹平）。在本项目里这条
 * 被实测证伪：MC 1.20.1 的鼠标转视角发生在 <b>tick</b>（{@code MouseHandler.turnPlayer}），
 * 把 {@code yRotO} 拉平等于<b>关掉原版的 tick 间插值</b> —— 60fps 下鼠标环视变成
 * 「每 3 帧跳一次」，明显一顿一顿。
 *
 * <p>因此这里改为：以<b>玩家原始 yaw/pitch</b>（{@code getYRot/getXRot}）为解算基准
 * （解算器内部维护 aim，需要用原始角度剥离鼠标输入，tick 插值不参与记账），
 * 求出增量后<b>同时加到 {@code yRot} 与 {@code yRotO}</b>：
 * <ul>
 *   <li>机体姿态增量仍然当帧全额生效（两个端点同加 ⇒ 插值结果同加，零滞后）；</li>
 *   <li>鼠标的 tick 间差值原样留给原版插值 ⇒ 环视平滑不受影响；</li>
 *   <li>⭐ 玩家在载具里时 {@code LocalPlayer.getViewYRot} 读的是
 *       {@code yHeadRotO→yHeadRot}，因此 {@link #applyDelta} 必须同时写头部朝向，
 *       否则相机偏航仍是 20Hz 台阶；</li>
 * </ul>
 * 这条约束同样适用于任何需要写回视角的增量（必须两处同加，否则速度会在
 * 一个 tick 内被插值拉回一半）。
 *
 * <h2>无自动回正（第一/第三人称）</h2>
 * 第一人称<b>不做「鼠标停住后缓慢归位」</b>：玩家转开的视角永久保持，与真实座舱一致。
 * 唯一会归位的是「按住环绕观察键离机后松开」的 0.8 s 回座舱过渡（显式按键交互）。
 * 第三人称的「鼠标静止后缓慢回机头」逻辑也已整体移除（2026-11-28 用户要求），
 * 视角只由鼠标与机体跟随驱动。
 *
 * <h2>调用时机</h2>
 * 由 {@code CameraMixin} 在 {@code Camera.setup} 的 <b>HEAD</b> 调用 —— 必须早于原版读取
 * {@code getViewYRot}，否则本帧跟随会被 {@code lerp(yRotO, yRot, partialTick)} 吞掉。
 */
public final class JetCameraFollower {

    /** 解算器实例（状态随其实例生命周期，下机时由 {@link #reset()} 清空）。 */
    private static final CameraFollowSolver SOLVER = new CameraFollowSolver();

    /** 姿态插值输出缓冲。 */
    private static final Quaternionf NOW_Q = new Quaternionf();
    /** 机头方向缓冲（自由视角初始化 / 俯仰包线用）。 */
    private static final Vector3f NOSE = new Vector3f();

    /** 上一帧时刻（纳秒）；{@link #timed} 为 false 时无效。 */
    private static long lastFrameNanos;
    /** 是否已有有效的时间基准（首次调用 / 复位后为 false）。 */
    private static boolean timed;

    // ---- 第三人称自动回中已移除（2026-11-28 用户要求）----
    // 旧实现会在鼠标静止 0.22s 后把视线缓慢贴回机头，转弯/机动时视角持续被
    // 「拉回」机头方向，玩家无法把视线稳定放在侧后方。现在第三人称不再有任何
    // 后台回正：视角只由鼠标与机体跟随驱动。

    // ---- 第一人称「稳定座舱」自由视角（对齐 SuperbWarfare freeCameraYaw/Pitch）----

    /**
     * 自由视角解算器（零 MC 依赖、dt 注入，见 {@link FreeLookSolver}）。
     * 鼠标偏移、平滑、回中、俯仰包线全部在解算器里；本类只负责「读机头 + 施加增量」。
     */
    private static final FreeLookSolver FREE = new FreeLookSolver();

    // ---- 自由视角键（{@link VehicleKey#FREE_LOOK}，默认左 Alt）----

    /** 上一帧是否按住了自由视角键（用于「松开」边沿判定）。 */
    private static boolean freeLookHeld;
    /**
     * 松开自由视角键后的快速回中窗口（纳秒）。
     *
     * <p>窗口内强制「回中 + {@link FreeLookSolver#CENTER_TAU_FAST}」：0.8 s ≈ 4.4τ，
     * 偏移收敛到 1° 以内，手感是「松手即归位」。窗口结束后<b>不再回中</b>：
     * 视线停在玩家转开的方向（第一人称无自动回正）。
     */
    private static long fastRecenterUntil;
    private static final long FAST_RECENTER_WINDOW_NANOS = (long) (0.8 * 1.0E9);

    // ---- 第一人称环视的「纯渲染偏移」（2026-12-06）----
    //
    // ⛔ 旧实现把 FreeLookSolver 的增量经 applyDelta 写进玩家视角角。玩家视角角同时是
    //    客户端上报的**瞄准角**（in.aimYaw/aimPitch），服务端按 aim·up / aim·right /
    //    aimYawErr 生成杆量；视线随机体刚性固连时这三个量在机体旋转下恒定 ⇒ 杆量永不
    //    收敛 ⇒ 飞机持续自转/自俯仰（实机「飞机自己乱晃难控」）。
    //    现在偏移只累加在这两个字段里，由 CameraMixin 在 setup TAIL 施加到**相机朝向**，
    //    玩家视角角只随机体姿态增量走（瞄准角 ≡ 机头）。
    //    MC 的 yaw/pitch 参数化对加法封闭，累加结果与旧实现逐角度等价（视觉不变）。
    private static float lookYaw;
    private static float lookPitch;

    private JetCameraFollower() {
    }

    /**
     * 每渲染帧调用一次。由 {@code CameraMixin} 在 {@code Camera.setup} HEAD 注入。
     *
     * @param partialTick 本帧在 tick 内的插值系数（0~1）
     * @param firstPerson 当前是否第一人称（{@code !camera.isDetached()}）
     */
    public static void onFrame(LocalPlayer player, Entity aircraft, JetCockpit jet, float partialTick,
                               boolean firstPerson) {
        // slerp/nlerp 插值后的机体姿态 —— 逐帧连续，是「无台阶跟随」的前提。
        jet.orientationAt(partialTick, NOW_Q);
        float dt = elapsedSeconds();

        // 机炮缩放：与相機同一 dt 推进（帧率无关），FOV 由 GameRendererMixin 消费。
        chinese.steel.com.client.weapon.ZoomController.update(dt);

        // 开火抖动与本帧同一时间基准推进（渲染线程独占，帧率无关）。
        J20CombatShake.beginFrame(dt);

        // 第一人称座舱动态：读本机飞行模型的过载/侧滑/推力/阻力，生成只影响
        // 相机位置的低频平滑位移（相机朝向与武器出膛方向不变；无抖振噪声）。
        CockpitDynamics.update(jet, partialTick, dt);

        // 解算基准用<b>原始</b> yaw/pitch：解算器内部维护 aim（理想视角），需要从
        // 「玩家原始角度 − 上一帧输出」里剥离鼠标输入；tick 插值不参与这笔账。
        // 增量仍同时写 yRot 与 yRotO，画面上的插值行为保持不变。
        final float rawYaw = player.getYRot();
        final float rawPitch = player.getXRot();

        float maneuverRateDeg = 0.0F;
        if (firstPerson) {
            final CameraFollowSolver.Result r = SOLVER.step(
                    NOW_Q, aircraft.getId(), rawYaw, rawPitch, dt);

            // Result 只在本帧有效，立即取出并写回。
            // 增量同时写 yRot 与 yRotO：跟随即刻生效，鼠标的 tick 间插值保持原样。
            float dYaw = r.yaw - rawYaw;
            float dPitch = r.pitch - rawPitch;
            applyDelta(player, dYaw, dPitch);
            maneuverRateDeg = Math.abs(Mth.wrapDegrees(dYaw)) + Math.abs(dPitch);
        } else {
            // ---- 第三人称：鼠标绝对视角（对齐永无止境）----
            // ywzj 的第三人称相机朝向来自玩家鼠标（cameraAimRot），不会把机体
            // 姿态增量叠加到玩家视角。旧实现每帧把机体旋转加到 yaw/pitch，
            // 导致「鼠标指的目标跟着飞机一起转」：飞机永远在追一个移动目标，
            // 手感表现为俯仰/转向粘滞、跟不上鼠标。这里直接不做姿态叠加，
            // 玩家看到/瞄准的就是鼠标绝对方向；相机位置仍由 chasePos 跟随。
            SOLVER.reset();
        }

        // 自由视角键：按住 = 360° 环视；松开 = 回座舱过渡（仅此一处会归位）。
        // 放在两个分支之前算一次，第三人称的「不回中」判定也要用。
        final boolean freeLook = readFreeLookKey();

        // 环绕观察：第一人称按住 FREE_LOOK 时，相机改成绕飞机 360° 旋转。
        // 必须在机体跟随之后调用（pose() 用本帧已对齐的玩家朝向做座舱端插值）。
        OrbitCamera.onFrame(player, aircraft, jet, partialTick, firstPerson, dt);

        if (firstPerson && AircraftCameraConfig.smoothCockpitView()) {
            // 优化①：先排空本帧累积的鼠标位移（GLFW 逐帧到达，渲染帧即消费），
            // 再推进自由视角——输入到施加的延迟从 0~50ms 降到 0~16ms。
            // 环绕观察期间这段位移同样会在这里排空，但由 onMouseTurn 分流转给
            // OrbitCamera（座舱自由视角清零），因此不会重复消费。
            drainMouseAccumulated();
            if (OrbitCamera.isEngaged()) {
                FREE.reset();
                // 环绕观察期间相机朝向由 OrbitCamera 全权接管；纯渲染偏移必须同步清零，
                // 否则松开回到座舱时「解算器偏移（0）+ 累加器旧值」会合成出一次跳变。
                lookYaw = 0.0F;
                lookPitch = 0.0F;
            }
            // 第一人称「稳定座舱」：鼠标偏移已由 MouseHandlerMixin 接管为
            // freeYaw/freePitch（相对机头），这里做平滑后作为增量施加。
            // 鼠标停住后偏移保持不变 —— 第一人称不做自动回正。
            FreeLookSolver.Result fr = OrbitCamera.isEngaged() ? null : updateFreeLook(player, dt, freeLook);
            if (fr != null) {
                if (AircraftCameraConfig.fpAimLockToNose()) {
                    // 纯渲染偏移：只累加，不写玩家视角角（瞄准角不被环视污染）。
                    lookYaw = FreeLookSolver.wrapDegrees(lookYaw + fr.dYaw);
                    lookPitch = Mth.clamp(lookPitch + fr.dPitch, -90.0F, 90.0F);
                } else {
                    // 旧行为（对照退路）：增量写回玩家朝向，与机体姿态增量同一条通道。
                    applyDelta(player, fr.dYaw, fr.dPitch);
                }
                maneuverRateDeg += Math.abs(fr.dYaw) + Math.abs(fr.dPitch);
            }
        } else {
            FREE.reset();
            // 第三人称：不自动回正（2026-11-28 用户要求移除）。
            // 视角停留在玩家最后指向的方向，只有按住自由视角键才会回座舱。
            // 纯渲染环视偏移只在第一人称有意义，离开第一人称必须清零，
            // 否则再次切回时会把上一段的偏移带进相机朝向。
            lookYaw = 0.0F;
            lookPitch = 0.0F;
        }

        // 视野微动：消费本帧视角角速度（跟随 + 鼠标环视的合成），帧率无关。
        // 放在增量已知之后（角速度才能覆盖跟随分量）；首帧 dt 无效时传 0 自然衰减。
        JetFovController.SHARED.update(dt,
                (float) aircraft.getDeltaMovement().length(),
                jet.camAfterburner(), jet.loadFactor(),
                dt > 1.0E-5F ? maneuverRateDeg / dt : 0.0F);
    }

    /**
     * 把角度增量同时写进 {@code yRot/yRotO} 与 {@code xRot/xRotO}（见类注释）。
     *
     * <p>⭐ <b>必须同时写 {@code yHeadRot/yHeadRotO}</b>：玩家坐在载具里时，
     * {@code LocalPlayer.getViewYRot(partialTicks)} 会走
     * {@code AbstractClientPlayer}（LivingEntity）的<b>头部朝向插值</b>
     * {@code lerp(yHeadRotO, yHeadRot, p)}，而不是 {@code yRot}。相机
     * {@code Camera.setup} 读的正是这个值 —— 只写 yRot/yRotO 的话，逐帧的
     * 机体姿态增量要等下一 tick 头部朝向同步后才进相机，偏航表现为 20Hz 台阶，
     * 与平滑插值的机体/座舱脱节。
     */
    private static void applyDelta(LocalPlayer player, float dYaw, float dPitch) {
        player.setYRot(Mth.wrapDegrees(player.getYRot() + dYaw));
        player.setXRot(Mth.clamp(player.getXRot() + dPitch, -90.0F, 90.0F));
        player.yRotO = Mth.wrapDegrees(player.yRotO + dYaw);
        player.xRotO = Mth.clamp(player.xRotO + dPitch, -90.0F, 90.0F);
        // 载具乘客的相机偏航源（见方法注释）：与 yRot 同步施加同一增量。
        player.yHeadRot = Mth.wrapDegrees(player.yHeadRot + dYaw);
        player.yHeadRotO = Mth.wrapDegrees(player.yHeadRotO + dYaw);
    }

    // ---------------------------------------------------------------- 第一人称自由视角

    /**
     * 优化①：渲染帧排空 {@code MouseHandler} 的累积位移。
     *
     * <p>GLFW 事件逐帧写入 {@code accumulatedDX/DY}，原版 20Hz 的
     * {@code turnPlayer} 已被 {@code MouseHandlerMixin} 取消（只拦不消费），
     * 因此由这里每渲染帧取走——tick 落在两帧之间的残留位移会被本帧或下一帧
     * 收走，<b>构造上零丢失</b>。条件与 Mixin 取消侧逐项一致。
     *
     * <p>打开界面（{@code mc.screen != null}）时不排空：与旧行为一致，
     * 界面态下累积量本来就被 GLFW 的未抓取状态冻结。
     */
    private static void drainMouseAccumulated() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null) {
            return;
        }
        MouseHandlerAccessor mouse = (MouseHandlerAccessor) mc.mouseHandler;
        double dx = mouse.icbm$accumulatedDX();
        double dy = mouse.icbm$accumulatedDY();
        if (dx == 0.0D && dy == 0.0D) {
            return;
        }
        mouse.icbm$setAccumulatedDX(0.0D);
        mouse.icbm$setAccumulatedDY(0.0D);
        onMouseTurn(mc, dx, dy);
    }

    /**
     * 鼠标转向输入（优化①后由 {@link #drainMouseAccumulated} 每渲染帧调用）。
     *
     * <p>只更新<b>目标偏移</b>，不直接改玩家 yaw：真正的施加发生在同帧稍后的
     * {@link #updateFreeLook}，中间经过非对称平滑（τ_apply=0.04s / τ_settle=0.09s）。
     *
     * <p>缩放系数与原版完全一致：{@code sensitivity³ × 8 × 0.15}
     * （{@code MouseHandler.turnPlayer} 的 d2 × {@code Entity.turn} 的 0.15），
     * 再乘载具灵敏度 {@link AircraftCameraConfig#lookSensitivity()}（默认 0.4）；
     * 末级按当前偏移角施加响应曲线增益（优化②：近机头
     * {@link AircraftCameraConfig#lookCenterGain()}，随偏移在 ramp 内升到 1.0）。
     */
    public static void onMouseTurn(Minecraft mc, double dx, double dy) {
        if (mc == null || mc.player == null || !AircraftCameraConfig.smoothCockpitView()) {
            return;
        }
        double s = mc.options.sensitivity().get() * 0.6D + 0.2D;
        double base = s * s * s * 8.0D * 0.15D;
        // 环绕观察：相机已脱离座舱，鼠标直接改环绕角。用原版灵敏度（不乘
        // lookSensitivity 的 0.4）——360° 环视要跟手，且环绕角本身没有回中逻辑，
        // 灵敏度偏低会让「转到背面」变成要甩好几次。
        if (OrbitCamera.isEngaged()) {
            OrbitCamera.addMouse((float) (dx * base), (float) (dy * base));
            return;
        }
        double k = base * AircraftCameraConfig.lookSensitivity();
        // 按住自由视角键时用全增益（跳过近机头的精瞄响应曲线，默认 0.5×）：
        // 环视是「快速转头看六点」，不需要 HUD 精瞄的低增益。
        final boolean freeLook = readFreeLookKey();
        final float centerGain = freeLook ? 1.0F : AircraftCameraConfig.lookCenterGain();
        FREE.addMouse((float) (dx * k), (float) (dy * k),
                centerGain, AircraftCameraConfig.lookGainRampDeg());
    }

    /**
     * 第一人称偏移的平滑 / 包线 / 施加（无自动回正）。
     *
     * <p>优化⑦（默认）：偏移量定义在<b>机体轴</b>上——进入第一人称时把「当前视线
     * 方向」反解到机体系初始化（避免切换视角瞬移），之后每帧由
     * {@link FreeLookSolver#step(Quaternionf, float, boolean)} 用姿态四元数把偏移
     * 合成为世界视角增量，经 {@link #applyDelta} 与机体姿态增量走同一条
     * {@code yRot/yRotO} 通道。压坡/倒飞时「看右」沿翼展方向扫动，与横滚补偿后的
     * 座舱框架一致（真实飞行员的头绕颈部轴转）。关闭开关则回退旧世界系路径
     * （沿地平线扫动 + 机头俯仰 ±89° 包线，对照退路）。
     *
     * @return 本帧自由视角增量（对齐帧返回 {@code null}，不计入机动角速度）
     */
    private static FreeLookSolver.Result updateFreeLook(LocalPlayer player, float dt,
                                                        boolean freeLook) {
        // ---- 回中策略 ----
        // 第一人称<b>永不自动回正</b>：鼠标停住后视线就停在玩家转开的方向，
        // 与真实座舱一致。唯一会归位的是「按住环绕观察键（左 Alt）离机后松开」
        // 的 0.8 s 快速回座舱窗口 —— 那是显式按键交互，不是后台自动回正。
        final boolean justReleased = freeLookHeld && !freeLook;
        final long now = System.nanoTime();
        if (justReleased) {
            fastRecenterUntil = now + FAST_RECENTER_WINDOW_NANOS;
        }
        freeLookHeld = freeLook;
        final boolean fastRecenter = !freeLook && now < fastRecenterUntil;

        final boolean autoCenter = !freeLook && fastRecenter;
        final float centerTau = FreeLookSolver.CENTER_TAU_FAST;

        if (AircraftCameraConfig.bodyFrameFreeLook()) {
            if (!FREE.isActive()) {
                // NOW_Q 是本帧插值姿态（跟随层同源）；玩家角已含本帧跟随增量。
                FREE.begin(NOW_Q, player.getYRot(), player.getXRot());
                return null;
            }
            return FREE.step(NOW_Q, dt, autoCenter, centerTau);
        }
        final float bodyYaw = noseYaw(NOW_Q);
        final float bodyPitch = nosePitch(NOW_Q);
        if (!FREE.isActive()) {
            FREE.begin(player.getYRot() - bodyYaw, player.getXRot() - bodyPitch);
            return null;
        }
        return FREE.step(bodyPitch, dt, autoCenter, centerTau);
    }

    /**
     * 读取自由视角键（按住语义）。
     *
     * <p>{@link VehicleInputMode#isDown} 在模态关闭（不在载具 / 打开界面）时恒为
     * false —— 下机或开界面后不会残留「按住」状态；配合 {@link #freeLookHeld}
     * 的边沿判定，重新上机时不会误触发快回中。
     */
    private static boolean readFreeLookKey() {
        return VehicleInputMode.isDown(VehicleKey.FREE_LOOK);
    }

    /** 机头偏航（MC 约定，度）。 */
    private static float noseYaw(Quaternionf q) {
        q.transform(0.0F, 0.0F, -1.0F, NOSE);
        return (float) Math.toDegrees(Math.atan2(-NOSE.x, NOSE.z));
    }

    /** 机头俯仰（MC 约定：正 = 低头，度）。 */
    private static float nosePitch(Quaternionf q) {
        q.transform(0.0F, 0.0F, -1.0F, NOSE);
        return (float) -Math.toDegrees(Math.asin(Mth.clamp(NOSE.y, -1.0F, 1.0F)));
    }

    /**
     * 距上一帧的秒数。
     *
     * <p>首次调用（或 {@link #reset()} 之后）没有基准，返回 0 交给解算器退回默认步长 ——
     * 那一帧必然是「上机对齐」的 fresh 分支，用不到 dt。
     */
    private static float elapsedSeconds() {
        long now = System.nanoTime();
        float dt = timed ? (now - lastFrameNanos) / 1.0E9F : 0.0F;
        lastFrameNanos = now;
        timed = true;
        return dt;
    }

    /** 是否正在跟踪某个载具（用于下机时判定是否需要复位）。 */
    public static boolean isActive() {
        return SOLVER.isActive();
    }

    /**
     * 第一人称环视的纯渲染偏航偏移（度）。由 {@code CameraMixin} 在
     * {@code Camera.setup} TAIL 叠加到相机朝向；<b>不写玩家视角角</b>。
     */
    public static float lookYaw() {
        return lookYaw;
    }

    /** 第一人称环视的纯渲染俯仰偏移（度）。 */
    public static float lookPitch() {
        return lookPitch;
    }

    /** 离开载具 / 换乘时调用，下次进入强制重新对齐。 */
    public static void reset() {
        SOLVER.reset();
        // 时间基准一并作废：否则下机期间累积的 dt 会污染复位后的第一帧。
        timed = false;
        FREE.reset();
        lookYaw = 0.0F;
        lookPitch = 0.0F;
        JetFovController.SHARED.reset();
        J20CombatShake.reset();
        JetCockpitView.reset();
        CockpitDynamics.reset();
    }
}
