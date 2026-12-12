package chinese.steel.com.client.camera;

import chinese.steel.com.client.weapon.ZoomController;
import chinese.steel.com.entity.JetCockpit;
import net.minecraft.world.entity.Entity;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * <b>第三人称机位（ywzj「永无止境」几何）</b>：锚点悬在机身上方、只随航向移动，
 * 相机从锚点<b>沿视线方向后撤</b>；距离随视线俯仰自适应，右键缩放平滑拉近。
 * （2026-11-29 对齐 {@code .workbuddy/tmp/ywzj_vehicle} 的
 * {@code AbstractVehicle#thirdPersonPosition / thirdPersonDistance} +
 * {@code CameraMixin#zoomThirdPerson} 三件套。）
 *
 * <h2>与旧「机体坐标系机后机位」的差别</h2>
 * <ul>
 *   <li><b>锚点仅绕航向</b>：旧实现把 (0, up, back) 乘进完整姿态四元数，俯仰/滚转
 *       会把机位甩到机身下方/侧后；ywzj 的锚点是「机体中心上方固定高度」，
 *       姿态只通过视线方向影响机位 —— 大俯仰时机位不再「钻地」或「绕机公转」；</li>
 *   <li><b>沿视线后撤</b>：机位 = 锚点 − 视线 × 距离（等价 ywzj 的
 *       {@code setPosition(anchor); move(-dist)}），鼠标环视即绕机公转；</li>
 *   <li><b>俯仰自适应距离</b>：{@code max(0, 基准 − 俯仰/90° × 锚高)} ——
 *       低头时拉近（地面不再糊满画面）、抬头时拉远（机身不被自己挡住）；</li>
 *   <li><b>缩放拉近</b>：F-14 机炮模式右键缩放时，距离平滑收到 1/4、锚高 +1
 *       （ywzj rafale 的 16→4 / 6→7 比例），由 {@link ZoomController} 自身的
 *       非对称时间常数驱动，无需第二套平滑器。J-20 无机炮缩放，恒为原始距离。</li>
 * </ul>
 *
 * <h2>⭐ 与视角滚转的同源契约（C5 附加）</h2>
 * {@link JetCockpitView} 与 {@code GameRendererMixin} 读取
 * {@link #currentRollCoupling()} 给第三人称视角横滚做缩放。机位几何改为
 * 视线系后<b>不再使用</b>滚转系数（锚点天然无滚转，旧「机位公转+视角滚转=桶滚」
 * 的互扰从根上消失），但耦合值必须继续在本类每帧推进 —— 视角侧的平滑语义
 * 依赖它，删除推进会让视角横滚跳变。
 *
 * <h2>防穿墙</h2>
 * 从锚点沿后撤方向发 {@code VISUAL} 射线（等价原版 {@code getMaxZoom}），
 * 命中则按命中点拉近并夹 {@code minDistance}；命中/未命中走同一条
 * {@link ChaseDistanceSmoother} 路径，避免贴地时机位在两点间逐帧弹跳。
 */
public final class JetCameraController {

    /** 缩放态的机位距离比例（ywzj rafale：16 → 4）。 */
    private static final float ZOOM_DIST_RATIO = 0.25F;
    /** 缩放态的锚高抬升（格，ywzj rafale：6 → 7）。 */
    private static final float ZOOM_ANCHOR_LIFT = 1.0F;
    /** 锚高抬升系数：沿用旧机位公式 {@code upBase + 0.22 × back}，观感基线一致。 */
    private static final float ANCHOR_LIFT_K = 0.22F;
    /** 防穿墙命中回拉余量（格），避免近裁剪面切进方块。 */
    private static final double CLIP_MARGIN = 0.5D;

    /** 防穿墙距离平滑器（实例持有状态，便于单独验证）。 */
    private static final ChaseDistanceSmoother SMOOTHER = new ChaseDistanceSmoother();

    /** 上一帧时刻（纳秒），用于给平滑器算 dt。 */
    private static long lastFrameNanos;

    /** 设置滑块变化时的距离平滑时间常数（秒）。 */
    private static final double DISTANCE_TAU = 0.20D;
    /** 当前平滑后的设置距离；&lt;0 = 尚未初始化。 */
    private static float smoothDistance = -1.0F;
    private static long distanceNanos;

    /** 机位滚转跟随系数的过渡时间常数（秒）。 */
    private static final double COUPLING_TAU = 0.30D;
    /** 当前平滑后的滚转跟随系数（&lt;0 = 尚未初始化）。仅供视角侧消费。 */
    private static float smoothCoupling = -1.0F;
    private static long couplingNanos;

    private JetCameraController() {
    }

    /**
     * 本帧滚转跟随系数（已平滑）。<b>只影响视角横滚</b>（{@link JetCockpitView} /
     * {@code GameRendererMixin} 消费）；机位几何已不含滚转自由度，此处保持推进
     * 仅为满足视角侧同源契约。
     */
    public static float currentRollCoupling() {
        return smoothCoupling >= 0.0F
                ? smoothCoupling : AircraftCameraConfig.thirdPersonRollCoupling();
    }

    /**
     * 计算第三人称机位（世界坐标）。1.20.1 的 {@link Vec3} 不可变，返回新实例。
     *
     * @param aircraft     目标载具（位置从这里读）
     * @param jet          机型视角端口（机位档案）
     * @param partialTicks 帧间插值系数
     * @param reverse      F5 反向视角（true = 机位取视线前方）
     * @param level        防穿墙射线检测
     * @param look         相机视线单位向量（由 {@code CameraMixin} 传入）
     * @param cameraXRot   相机俯仰（度，正 = 低头；俯仰自适应距离用）
     */
    public static Vec3 chasePos(Entity aircraft, JetCockpit jet, float partialTicks,
                                boolean reverse, BlockGetter level, Vec3 look,
                                float cameraXRot) {
        // 视角滚转同源：耦合值必须每帧推进（机位本身已不使用）。
        smoothedCoupling(jet);

        // ---- 基准几何（机型档案 + 设置滑块）----
        JetCockpit.ThirdPersonCamera profile = jet.thirdPersonCamera();
        float dist = smoothedCameraDistance();
        float baseBack = profile.backBase() + profile.distanceScale() * dist;
        float anchorUp = profile.upBase() + ANCHOR_LIFT_K * baseBack;

        // ---- 缩放拉近（F-14 机炮模式右键；J-20 恒 0）----
        final float zoom = zoomProgress();
        if (zoom > 0.0F) {
            baseBack = Mth.lerp(zoom, baseBack, baseBack * ZOOM_DIST_RATIO);
            anchorUp = Mth.lerp(zoom, anchorUp, anchorUp + ZOOM_ANCHOR_LIFT);
        }

        // ---- 俯仰自适应：低头拉近、抬头拉远（ywzj thirdPersonDistance）----
        double back = Math.max(0.0D, baseBack - cameraXRot / 90.0F * anchorUp);

        // ---- 锚点：机体插值中心上方 anchorUp（只随位置，不随姿态）----
        double t = Mth.clamp(partialTicks, 0.0D, 1.0D);
        Vec3 center = new Vec3(
                Mth.lerp(t, aircraft.xo, aircraft.getX()),
                Mth.lerp(t, aircraft.yo, aircraft.getY()) + 1.0D + anchorUp,
                Mth.lerp(t, aircraft.zo, aircraft.getZ()));
        Vec3 dir = look.normalize().scale(reverse ? 1.0D : -1.0D);
        Vec3 full = center.add(dir.scale(back));

        // ---- 防穿墙：锚点 → 机位射线，命中拉近；两条路径共用平滑器 ----
        BlockHitResult hit = level.clip(new ClipContext(center, full,
                ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, aircraft));
        double rawAllowed = (hit.getType() != HitResult.Type.MISS)
                ? Math.max(profile.minDistance(), center.distanceTo(hit.getLocation()) - CLIP_MARGIN)
                : back;

        double allowedNow = SMOOTHER.update(rawAllowed, aircraft.getId(), frameDtSeconds());
        if (allowedNow >= back - 1.0E-4D) {
            return full;      // 未被限制：直接用完整机位
        }
        return center.add(dir.scale(allowedNow));
    }

    /**
     * 右键缩放进度 0..1：直接由 {@link ZoomController} 的平滑倍率反推
     * （factor 1.0→0.45 对应 0→1），与 FOV 缩放严格同步，不引入第二套时间常数。
     */
    private static float zoomProgress() {
        final float span = 1.0F - ZoomController.ZOOM_FACTOR;
        return Mth.clamp((1.0F - ZoomController.factor()) / span, 0.0F, 1.0F);
    }

    /**
     * 设置滑块距离的帧率无关平滑：拖动设置滑块/切换机型时，机位不会瞬跳。
     *
     * <p>只平滑“基准距离”，防穿墙允许距离仍由 {@link ChaseDistanceSmoother} 单独平滑，
     * 两者互不干扰。
     */
    private static float smoothedCameraDistance() {
        float target = AircraftCameraConfig.cameraDistance();
        long now = System.nanoTime();
        double dt = (now - distanceNanos) / 1.0E9D;
        distanceNanos = now;
        if (!(dt > 0.0D) || dt > 0.5D) {
            dt = 1.0D / 60.0D;
        }
        if (smoothDistance < 0.0F) {
            smoothDistance = target;
            return smoothDistance;
        }
        float k = (float) (1.0D - Math.exp(-dt / DISTANCE_TAU));
        smoothDistance += (target - smoothDistance) * k;
        return smoothDistance;
    }

    /**
     * 滚转跟随系数的平滑推进（仅供视角侧消费，见类注释的同源契约）。
     *
     * <p>取配置值（默认 0 = 第三人称地平线锁定，2026-11-28 用户要求移除滚筒视觉）。
     * 旧实现会在驾驶员按 A/D 滚转时强制抬到 1.0，该逻辑已随滚筒视觉一并删除。
     */
    private static float smoothedCoupling(JetCockpit jet) {
        long now = System.nanoTime();
        double dt = (now - couplingNanos) / 1.0E9D;
        couplingNanos = now;
        if (!(dt > 0.0D) || dt > 0.5D) {
            dt = 1.0D / 60.0D;
        }
        float target = AircraftCameraConfig.thirdPersonRollCoupling();
        if (smoothCoupling < 0.0F) {
            smoothCoupling = target;      // 首次直接采用，避免从 0 缓慢爬升
            return smoothCoupling;
        }
        float k = (float) (1.0D - Math.exp(-dt / COUPLING_TAU));
        smoothCoupling += (target - smoothCoupling) * k;
        return smoothCoupling;
    }

    /** 离开载具/切世界：清空全部平滑状态，下次上机从当前设置直接对齐。 */
    public static void reset() {
        smoothDistance = -1.0F;
        distanceNanos = 0L;
        smoothCoupling = -1.0F;
        couplingNanos = 0L;
        lastFrameNanos = 0L;
        SMOOTHER.reset();
    }

    /** 距上一帧的秒数（首次为 0，平滑器会退回默认步长）。 */
    private static double frameDtSeconds() {
        long now = System.nanoTime();
        double dt = (now - lastFrameNanos) / 1.0E9D;
        lastFrameNanos = now;
        return dt;
    }
}
