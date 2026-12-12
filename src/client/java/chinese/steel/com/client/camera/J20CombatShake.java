package chinese.steel.com.client.camera;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * <b>J-20 开火沉浸反馈</b>（对齐主包 {@code F16bCannonFeedback} 的设计语言：
 * 座舱抖动 + 屏幕冲击，本地零延迟，纯客户端）。
 *
 * <h2>模型</h2>
 * <ul>
 *   <li><b>强度冲量 + 指数衰减</b>：发射瞬间叠加冲量（PL-10 轻抛 / PL-15 重砸），
 *       幅度按 {@link #TAU} 指数衰减，帧率无关；</li>
 *   <li><b>相机位置后坐</b>：沿视线反向轻推 + 少量横向/竖向振动（{@link #cameraOffset}），
 *       由 {@code CameraMixin} 在 {@code Camera.setup} TAIL 叠加。只改相机<b>位置</b>，
 *       不改 yaw/pitch —— 弹道与锁定基准（{@code getLookVector()}）不受影响；</li>
 *   <li><b>横滚微扰</b>：±1.2° 内的低频摆动，让地平线跟着"晃一下"（屏幕冲击），
 *       由 {@code JetCockpitView} 叠加到世界 PoseStack（纯渲染）。</li>
 *
 * <h2>为什么频率必须压到 15 Hz 以下</h2>
 * 旧实现用 24/27/31 Hz——60 fps 下分别只有 2.5/2.2/1.9 个采样点/周期，30 fps
 * 下不足 1.3 个，<b>采样定理直接破产</b>：正弦被采成随机跳变，逐帧看就是高频
 * 抖动噪声（玩家描述「不平稳、发飘」），而不是一次可辨识的「冲击」。
 * 9~13 Hz 在 30 fps 下仍有 2.3~2.9 点/周期，读作连续的「咚」，冲击感反而更清楚。
 * </ul>
 *
 * <p>逐帧推进（渲染线程独占）；{@link #trigger} 由输入 tick 调用（零延迟）。
 */
public final class J20CombatShake {

    /** 衰减时间常数（秒）：0.28 s 后衰减到 37%，0.6 s 后基本归零。 */
    private static final float TAU = 0.28F;
    /** 强度上限（连续齐射时叠加但不无限增长）。 */
    private static final float MAX_AMP = 1.2F;
    /** 幅度死区：低于此值归零，避免无限拖尾。 */
    private static final float AMP_EPS = 1.0E-3F;

    /** 后坐位移幅度（方块）：强度 1.0 时的峰值。 */
    private static final float BACK_KICK = 0.055F;
    private static final float SIDE_KICK = 0.012F;
    private static final float LIFT_KICK = 0.009F;
    /** 横滚幅度（度）：强度 1.0 时的峰值。 */
    private static final float ROLL_KICK = 1.2F;

    private static final float TWO_PI = (float) (Math.PI * 2.0D);

    /** 当前抖动强度（0 = 静止）。 */
    private static float amp;
    /** 累积时间（秒），保证多帧间正弦相位连续。 */
    private static double time;

    private J20CombatShake() {
    }

    /** 发射瞬间调用（输入 tick，零延迟）。PL-10 建议 0.55，PL-15 建议 0.85。 */
    public static void trigger(float power) {
        amp = Math.min(MAX_AMP, amp + power);
    }

    /** 每渲染帧推进：时间累积 + 强度衰减。dt 由 {@link JetCameraFollower} 注入（帧率无关）。 */
    public static void beginFrame(float dt) {
        time += dt;
        amp *= (float) Math.exp(-Math.max(dt, 0.0F) / TAU);
        if (amp < AMP_EPS) {
            amp = 0.0F;
        }
    }

    /** 是否活跃（供调用方跳过无意义的向量运算）。 */
    public static boolean active() {
        return amp > 0.0F;
    }

    /**
     * 相机位置后坐偏移（世界向量）：沿视线反向退 + 轻微上抬/横向。
     *
     * <p>与主包 {@code F16bCannonFeedback#cameraOffset} 同构：由 {@code CameraMixin} 在
     * {@code Camera.setup} TAIL 直接加到相机位置上，<b>不改 yaw/pitch</b>，
     * 因此弹道与锁定基准仍严格沿视线。
     *
     * @param look      相机视线（单位向量）
     * @param up        相机上方向（单位向量）
     * @param intensity 1 = 第一人称；第三人称建议 0.55
     */
    public static Vec3 cameraOffset(Vec3 look, Vec3 up, float intensity) {
        if (amp <= 0.0F || look == null || up == null) {
            return Vec3.ZERO;
        }
        float t = (float) time;
        float back = BACK_KICK * amp * intensity;
        float side = SIDE_KICK * amp * intensity * Mth.sin(t * TWO_PI * 13.0F + 0.7F);
        float lift = LIFT_KICK * amp * intensity * Mth.sin(t * TWO_PI * 9.0F + 2.1F);

        Vec3 l = look.normalize();
        Vec3 u = up.normalize();
        Vec3 r = l.cross(u);
        if (r.lengthSqr() < 1.0E-6D) {
            r = new Vec3(1.0D, 0.0D, 0.0D);
        } else {
            r = r.normalize();
        }
        // 后坐 = 沿视线反向退 + 轻微上抬/横向
        return l.scale(-back).add(u.scale(lift)).add(r.scale(side));
    }

    /** 地平线横滚微扰（度）。 */
    public static float rollDeg() {
        if (amp <= 0.0F) {
            return 0.0F;
        }
        float t = (float) time;
        return amp * ROLL_KICK * Mth.sin(t * TWO_PI * 7.0F + 1.3F);
    }

    public static void reset() {
        amp = 0.0F;
        time = 0.0D;
    }
}
