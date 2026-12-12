package chinese.steel.com.client.camera;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * <b>坠毁镜头震动（客户端，2026-12-11 新增）</b>。
 *
 * <h2>为什么不能复用 {@link J20CombatShake}</h2>
 * 那一套只在喷气机驾驶分支里推进（{@code JetCameraFollower}），而且注在
 * {@code Camera.setup} 的机位分支内 —— 站在地面目击坠机的玩家拿不到任何抖动。
 * 本类独立维护自己的幅度/相位，由 {@code CameraMixin} 在 {@code setup} TAIL 统一消费，
 * 因此第一/第三人称、驾驶/步行都生效。
 *
 * <h2>频率纪律（与开火抖动同一条教训）</h2>
 * 位移扰动压到 7~11 Hz：60 fps 下 5.5~8.6 个采样点/周期，30 fps 下 2.7~4.3 ——
 * 采样定理不破产，读作一次可辨识的「轰」，而不是逐帧随机跳动的高频噪点。
 *
 * <h2>只动位置，不动朝向</h2>
 * 朝向由 {@code setRotation} 承担，改它会影响 {@code getLookVector()} 与瞄准基准。
 * 坠机震动只叠加相机位置（±0.12 格），画面表现为「镜头被冲击推了一下」。
 */
public final class CrashShake {

    /** 衰减时间常数（秒）。 */
    private static final float TAU = 0.42F;
    /** 幅度上限。 */
    private static final float MAX_AMP = 1.8F;
    /** 死区。 */
    private static final float AMP_EPS = 1.0E-3F;
    /** 强度 1.0 时的峰值位移（格）。 */
    private static final float KICK = 0.115F;
    private static final float TWO_PI = (float) (Math.PI * 2.0D);

    private static float amp;
    private static double time;
    private static long lastNanos = -1L;

    private CrashShake() {
    }

    /** 触发一次震动（可在任意线程外的客户端逻辑里调用）。 */
    public static void trigger(float power) {
        amp = Math.min(MAX_AMP, amp + Math.max(0.0F, power));
    }

    public static boolean active() {
        return amp > 0.0F;
    }

    /** 每渲染帧推进一次（由 {@code CameraMixin} 在 setup TAIL 调用）。 */
    public static void beginFrame() {
        long now = System.nanoTime();
        float dt = lastNanos < 0L ? 0.0F : (now - lastNanos) / 1.0E9F;
        lastNanos = now;
        dt = Mth.clamp(dt, 0.0F, 0.1F);
        time += dt;
        amp *= (float) Math.exp(-dt / TAU);
        if (amp < AMP_EPS) {
            amp = 0.0F;
        }
    }

    /**
     * 相机位置偏移（世界向量）。
     *
     * @param look      相机视线（单位向量）
     * @param up        相机上方向（单位向量）
     * @param intensity 1 = 第一人称；第三人称建议 0.6
     */
    public static Vec3 offset(Vec3 look, Vec3 up, float intensity) {
        if (amp <= 0.0F || look == null || up == null) {
            return Vec3.ZERO;
        }
        float t = (float) time;
        float side = KICK * amp * intensity * Mth.sin(t * TWO_PI * 9.0F + 0.6F);
        float lift = KICK * amp * intensity * Mth.sin(t * TWO_PI * 11.0F + 2.4F);
        float push = KICK * amp * intensity * 0.6F;

        Vec3 l = look.normalize();
        Vec3 u = up.normalize();
        Vec3 r = l.cross(u);
        if (r.lengthSqr() < 1.0E-6D) {
            r = new Vec3(1.0D, 0.0D, 0.0D);
        } else {
            r = r.normalize();
        }
        return r.scale(side).add(u.scale(lift)).add(l.scale(-push));
    }

    public static void reset() {
        amp = 0.0F;
        time = 0.0D;
        lastNanos = -1L;
    }
}
