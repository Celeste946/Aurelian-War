package chinese.steel.com.client.camera;

import chinese.steel.com.client.input.VehicleInputMode;
import chinese.steel.com.client.input.VehicleKey;
import chinese.steel.com.entity.JetCockpit;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * <b>环绕观察相机</b>（Orbit Camera）—— 按住自由视角键（默认左 Alt）时，相机从座舱
 * 脱离到机体外部，<b>以飞机中心为轴 360° 环绕</b>，松开平滑回座舱。
 *
 * <h2>与「座舱自由视角」的区别</h2>
 * 旧语义（{@link FreeLookSolver}）是<b>机内转头</b>：相机始终钉在座舱眼位，视线相对
 * 机头偏移 —— 最多回头看机尾，看不到飞机本体。本类把相机本身移出机体：
 * <ul>
 *   <li>目标点 = 机体包围盒中上部（{@code position + height × 0.55}），即飞机「重心」；</li>
 *   <li>相机位置 = 目标点 + 环绕方向 × {@link #DISTANCE}（球面，偏航 ±180° 无限、
 *       俯仰 {@link #PITCH_LIMIT}）；</li>
 *   <li>相机朝向 = 看向目标点（角度恰好等于环绕角本身，无需 look-at 反解）。</li>
 * </ul>
 *
 * <h2>为什么偏航可以转整圈、俯仰不能</h2>
 * 偏航是绕世界 Y 轴的方位角，{@code wrapDegrees} 保证 ±180° 处无缝衔接 ——
 * 可以连续转任意多圈。俯仰受两件事限制：视线方向在极点处退化（±90° 时 yaw 无定义），
 * 以及「看飞机正顶/正底」时画面会翻面，因此钳在 ±85°。
 *
 * <h2>过渡</h2>
 * 进/出都走 {@link #blend} 0→1 的一阶平滑（τ_in 0.12 s / τ_out 0.10 s），
 * 位姿在「座舱眼位 + 机头朝向」与「环绕位置 + 看机朝向」之间插值 ——
 * 按下是「镜头从座舱拉出去」，松开是「拉回来」，没有硬切。
 *
 * <p>坐标系与 {@link JetCameraController} 一致：偏移方向
 * {@code (cosP·sinY, sinP, −cosP·cosY)}，yaw 0 = 相机在机尾正后方（与 MC 视线方向互为反向）。
 */
public final class OrbitCamera {

    /**
     * 环绕距离（格）：F-14 机身 13.8 长、翼展 14，18 格在 FOV 70° 下
     * 刚好把整机框进画面（约占 80% 高度），再近会切翼尖、再远细节糊。
     */
    public static final double DISTANCE = 18.0D;
    /** 进入过渡时间常数（秒）。 */
    public static final float BLEND_TAU_IN = 0.12F;
    /** 退出过渡时间常数（秒）。 */
    public static final float BLEND_TAU_OUT = 0.10F;
    /** 俯仰包线（度）：±85° 避免视线在极点退化与画面翻面。 */
    public static final float PITCH_LIMIT = 85.0F;
    /** 进入时的初始俯仰（度，正 = 相机在目标上方俯视）。 */
    public static final float INIT_PITCH = 14.0F;
    /** 地形遮挡时的最小距离（格）。 */
    private static final double MIN_DISTANCE = 2.0D;
    /** 地形遮挡余量（格）：防止近裁剪面切进方块。 */
    private static final double CLIP_MARGIN = 0.4D;

    /** 本帧是否按住（目标态）。 */
    private static boolean held;
    /** 上一帧是否按住（边沿用）。 */
    private static boolean wasHeld;
    /** 0 = 座舱位姿，1 = 完整环绕位姿。 */
    private static float blend;
    /** 环绕方位角（度，MC 约定：0 = 相机在机尾正后方）。 */
    private static float yaw;
    /** 环绕俯仰角（度，正 = 相机在目标上方）。 */
    private static float pitch = INIT_PITCH;

    private OrbitCamera() {
    }

    /**
     * 每渲染帧调用一次（由 {@link JetCameraFollower#onFrame} 在机体跟随之后、
     * 自由视角之前调用——保证本帧的角度初始化用的是已对齐的机头方向）。
     */
    public static void onFrame(LocalPlayer player, Entity aircraft, JetCockpit jet,
                               float partialTick, boolean firstPerson, float dtSeconds) {
        held = firstPerson
                && AircraftCameraConfig.smoothCockpitView()
                && VehicleInputMode.isDown(VehicleKey.FREE_LOOK);

        if (held && !wasHeld) {
            // 进入：相机从机尾正后上方切入（与第三人称机位同向，观感连续）
            yaw = player.getYRot();
            pitch = INIT_PITCH;
        }
        wasHeld = held;

        final float dt = (dtSeconds > 0.0F && Float.isFinite(dtSeconds)) ? dtSeconds : 1.0F / 60.0F;
        final float target = held ? 1.0F : 0.0F;
        final float tau = held ? BLEND_TAU_IN : BLEND_TAU_OUT;
        blend += (target - blend) * (float) (1.0D - Math.exp(-dt / tau));
        if (Math.abs(target - blend) < 1.0E-3F) {
            blend = target;
        }
    }

    /** 当前是否接管相机（含退出过渡期）。 */
    public static boolean isEngaged() {
        return blend > 1.0E-3F;
    }

    /** 是否按住（目标态，不含过渡）。 */
    public static boolean isActive() {
        return held;
    }

    /**
     * 鼠标位移 → 环绕角。
     *
     * <p>偏航 {@code wrapDegrees} 保持最短弧（可连续转整圈）；俯仰钳在
     * {@link #PITCH_LIMIT}。灵敏度由调用方换算好（环绕用原版灵敏度，
     * 不乘 {@code lookSensitivity} 的 0.4 —— 360° 环视要跟手）。
     */
    public static void addMouse(float dYawDeg, float dPitchDeg) {
        if (!isEngaged()) {
            return;
        }
        yaw = Mth.wrapDegrees(yaw + dYawDeg);
        pitch = Mth.clamp(pitch + dPitchDeg, -PITCH_LIMIT, PITCH_LIMIT);
    }

    /** 相机位姿（由 {@code CameraMixin} 写回 {@code Camera}）。 */
    public record Pose(double x, double y, double z, float yaw, float pitch) {
    }

    /**
     * 计算本帧位姿：座舱位姿与环绕位姿按 {@code smoothstep(blend)} 插值。
     *
     * @param level  用于地形遮挡（从机体中心向相机方向 clip）
     * @param player 座舱端朝向的来源（{@code yRot/xRot} 此时已是机头方向）
     */
    public static Pose pose(Entity aircraft, JetCockpit jet, float partialTick,
                            BlockGetter level, LocalPlayer player) {
        final Vec3 cockpit = jet.cockpitEyePos(partialTick);

        // 环绕目标：包围盒中上部（F-14 高 3.6 → 中心约 +2.0 格，重心感更自然）
        final Vec3 center = aircraft.getPosition(partialTick)
                .add(0.0D, aircraft.getBbHeight() * 0.55D, 0.0D);

        final double yawRad = Math.toRadians(yaw);
        final double pitchRad = Math.toRadians(pitch);
        final double cosP = Math.cos(pitchRad);
        // 偏移方向 = 相机相对目标的方向（yaw 0 = 机尾正后方）
        final Vec3 dir = new Vec3(Math.sin(yawRad) * cosP, Math.sin(pitchRad),
                -Math.cos(yawRad) * cosP);

        double dist = DISTANCE;
        Vec3 orbitPos = center.add(dir.scale(dist));
        BlockHitResult hit = level.clip(new ClipContext(center, orbitPos,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, aircraft));
        if (hit.getType() != HitResult.Type.MISS) {
            dist = Math.max(MIN_DISTANCE, center.distanceTo(hit.getLocation()) - CLIP_MARGIN);
            orbitPos = center.add(dir.scale(dist));
        }

        // 过渡：位置线性插值；朝向走最短弧（wrap），避免中途甩一圈
        final float b = smoothstep(blend);
        final Vec3 pos = cockpit.lerp(orbitPos, b);
        final float camYaw = Mth.rotLerp(b, player.getYRot(), yaw);
        final float camPitch = Mth.lerp(b, player.getXRot(), pitch);
        return new Pose(pos.x, pos.y, pos.z, camYaw, camPitch);
    }

    /** 退出/切视角时复位（下机、切第三人称、切其他载具）。 */
    public static void reset() {
        held = false;
        wasHeld = false;
        blend = 0.0F;
        pitch = INIT_PITCH;
    }

    private static float smoothstep(float t) {
        final float x = Mth.clamp(t, 0.0F, 1.0F);
        return x * x * (3.0F - 2.0F * x);
    }
}
