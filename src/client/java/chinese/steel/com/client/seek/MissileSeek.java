package chinese.steel.com.client.seek;

import chinese.steel.com.client.camera.OrbitCamera;
import chinese.steel.com.client.input.VehicleInputMode;
import chinese.steel.com.client.input.VehicleKey;
import chinese.steel.com.client.weapon.F14WeaponMode;
import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.IcbmMissileEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.JetCockpit;
import chinese.steel.com.entity.SeekLockable;
import chinese.steel.com.net.J20SeekPayload;
import chinese.steel.com.registry.IcbmRegistry;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * 座舱导弹锁定（移植《卓越前线 / SuperbWarfare》第一人称锁定交互）。
 *
 * <h2>参考实现的语义</h2>
 * 原实现在 {@code VehicleMainWeaponHudOverlay} + {@code ClientEventHandler} 里：候选目标
 * 画绿色角框，按住「机载索敌」键后进入 seeking，四个角标从 ±20px <b>向框心收拢</b>，
 * 收满即锁定（{@code seekingTime > seekTime}），锁定后画红框 + 目标名 + 距离，并在
 * 计算命中点时补一个菱形预测点与虚线；中途瞄准偏出视线锥 / 遮挡 / 目标死亡 / 松键
 * 一律 {@code seekFailure()} 回落。音效在 {@code seekingTime == 2}（开始）与锁定两处。
 *
 * <h2>本实现</h2>
 * 同样的状态机、同样的收敛动画，只把美术换成 {@code GuiGraphics.fill} 线稿
 * （参考实现的贴图版权归其制作组，不复制）。锁定结果经 {@link J20SeekPayload}
 * 上送服务端，成为下一发导弹的制导目标——锁定不再只是 HUD 效果。
 *
 * <pre>
 *   [Z] 按住   → 视线锥内最近（角度加权）的合法目标进入 seeking
 *   1.0 s 收满 → LOCKED：框变红、显示名称/距离、播放锁定音
 *   松键       → 保留 1.5 s 宽限（够松手去点鼠标开火），超时才解除
 * </pre>
 *
 * <h2>第三人称导弹模式（2026-11-29）</h2>
 * 驾驶 J-20 / F-14 且相机在机外、处于导弹模式时，第三条 HUD 用屏幕中心的
 * 双圆环准星显示本状态机的候选 / 索敌 / 锁定结果；<b>交互仍是按住 [Z]</b>，
 * 与第一人称完全同一套视线锥、1 秒计时、松键宽限与发包链路。
 */
public final class MissileSeek {

    /** 锁定耗时（tick）：与原实现的 seekTime 同量级（1 秒）。 */
    public static final int SEEK_TICKS = 20;
    /** 角标收拢的起始半径（GUI 像素）。 */
    public static final float CONVERGE_PX = 20.0F;
    /** 锁定结果保活重发间隔（tick）：服务端窗口 40，20 tick 一次足够。 */
    private static final int KEEPALIVE = 20;
    /**
     * 松键后的锁定宽限（tick，1.5 s）。
     *
     * <p>锁定仍是「按住索敌键维持」，但玩家很自然的操作是「看到 LOCKED → 松手 →
     * 左键发射」——旧实现松键立刻发 NO_TARGET 解锁，导弹出膛时没有制导目标，
     * 表现为「明明锁定了却打不中」。宽限窗口内保持锁定并继续保活，窗口过后才
     * 真正解锁；按住期间窗口一直重置，不影响多目标改锁。
     */
    private static final int RELEASE_GRACE = 30;

    private static int jetId = -1;
    private static int candidateId = -1;
    private static int lockedId = -1;
    private static int seekTicks;
    private static int keepAliveTicks;
    private static int graceTicks;
    private static float progress;
    private static int sentTarget = Integer.MIN_VALUE;
    /** 锁定保持音（循环）。锁在则响，脱离跟踪门立刻停。 */
    private static LockTone lockTone;

    // ---------------------------------------------------------------- 查询（HUD 用）

    public static int candidateId() {
        return candidateId;
    }

    public static int lockedId() {
        return lockedId;
    }

    /** 收拢进度 0..1（已做平滑，直接驱动像素偏移）。 */
    public static float progress() {
        return progress;
    }

    /**
     * 锁定计时的<b>原始</b>进度 0..1（未平滑）：供 HUD 计时弧使用。
     *
     * <p>{@link #progress()} 是给第一人称角标收拢动画用的低通值，会滞后约 1.5 tick；
     * 计时弧必须与 {@link #SEEK_TICKS} 的锁定判定同刻走满，所以单独暴露原始比例。
     */
    public static float seekFill() {
        if (seekTicks <= 0) {
            return 0.0F;
        }
        return Mth.clamp(seekTicks / (float) SEEK_TICKS, 0.0F, 1.0F);
    }

    public static boolean isSeeking() {
        return seekTicks > 0;
    }

    /**
     * 当前是否处于<b>第三人称导弹模式</b>（第三人称锁定准星的显示条件）。
     *
     * <p>只决定 HUD 画不画，不改变锁定交互（按住 [Z] 仍然由 {@link #tick} 统一处理）：
     * <ul>
     *   <li>驾驶位是 J-20 / F-14（F-14 后座有 RIO 时武器归后座，前座不出准星）；</li>
     *   <li>F-14 必须切到导弹模式（J-20 无机炮，恒为导弹模式）；</li>
     *   <li>相机在机外（第三人称或环绕观察）；第一人称已有座舱锁定框，不重复画。</li>
     * </ul>
     */
    public static boolean thirdPersonMissileMode(Minecraft mc, net.minecraft.world.entity.Entity jet) {
        if (mc.player == null || mc.level == null) {
            return false;
        }
        if (jet instanceof F14Entity tomcat) {
            // 后座有玩家时武器系统归 RIO：前座不显示第三人称锁定准星。
            if (tomcat.hasRio() || !F14WeaponMode.isMissile()) {
                return false;
            }
        } else if (!(jet instanceof J20Entity) && !(jet instanceof chinese.steel.com.entity.F22Entity)) {
            return false;
        }
        if (JetCockpit.pilotedBy(jet, mc.player) == null) {
            return false;
        }
        return !mc.options.getCameraType().isFirstPerson() || OrbitCamera.isEngaged();
    }

    // ---------------------------------------------------------------- 每 tick 推进

    /** 在 START_CLIENT_TICK 调用：早于实体 tick 与 HUD，键位与状态同帧一致。 */
    public static void tick(Minecraft mc) {
        if (mc.player == null || mc.level == null) {
            reset();
            return;
        }
        net.minecraft.world.entity.Entity jet = mc.player.getVehicle();
        // 认接口不认机型：F-14 与 J-20 走同一套锁定交互，锥角/距离由各自实现给出。
        if (!(jet instanceof SeekLockable host)) {
            reset();
            return;
        }
        // 锁定属于武器系统：F-14 后座有玩家时归 RIO、AH-64 有武器官时归武器官，
        // 其余机型归驾驶员（与各自的右键开火权限同一套判据）。
        final boolean weaponOperator = jet instanceof F14Entity tomcat
                ? tomcat.operatesWeapons(mc.player)
                : jet instanceof chinese.steel.com.entity.Ah64Entity heli
                        ? heli.operatesWeapons(mc.player)
                        : jet.getControllingPassenger() == mc.player;
        if (!weaponOperator) {
            reset();
            return;
        }
        if (jet.getId() != jetId) {
            reset();
            jetId = jet.getId();
        }

        Entity candidate = findCandidate(mc, jet, host.seekConeDeg(), host.seekRange());
        candidateId = candidate == null ? -1 : candidate.getId();

        boolean holding = VehicleInputMode.isDown(VehicleKey.SEEK) && mc.screen == null;
        if (lockedId >= 0) {
            Entity locked = mc.level.getEntity(lockedId);
            if (!isValidTarget(locked, jet, mc)) {
                clearLock(jet);
                return;
            }
            if (holding) {
                // 按住期间宽限一直重置：真正的「按住维持」
                graceTicks = RELEASE_GRACE;
            } else if (graceTicks > 0) {
                // 松键宽限：锁定继续生效（HUD 仍显示 LOCK），给「松手 → 开火」留窗口
                graceTicks--;
            } else {
                clearLock(jet);
                seekTicks = 0;
                progress = Mth.lerp(0.35F, progress, 0.0F);
                return;
            }
            // 保持锁定：定期保活，避免服务端 40 tick 窗口过期。
            // ⚠️ 必须绕过 sentTarget 去重，否则保活包会被当成「状态没变」丢掉，
            // 服务端 40 tick 后自动解锁，而 HUD 还亮着 LOCK（静默失效）。
            if (++keepAliveTicks >= KEEPALIVE) {
                keepAliveTicks = 0;
                sentTarget = Integer.MIN_VALUE;
                send(jet, lockedId);
            }
            progress = Mth.lerp(0.4F, progress, 1.0F);
            return;
        }

        if (!holding) {
            // 松键即解除（没有锁定可宽限时）：参考实现同样在松键时 seekFailure。
            // 锁定是「按住维持」的交互，不是一次性开关，否则玩家无法在多个目标之间改锁。
            seekTicks = 0;
            progress = Mth.lerp(0.35F, progress, 0.0F);
            return;
        }

        if (candidate == null) {
            seekTicks = 0;
            progress = Mth.lerp(0.35F, progress, 0.0F);
            return;
        }

        seekTicks++;
        progress = Mth.lerp(0.4F, progress,
                Mth.clamp(seekTicks / (float) SEEK_TICKS, 0.0F, 1.0F));
        if (seekTicks >= SEEK_TICKS) {
            lockedId = candidate.getId();
            keepAliveTicks = 0;
            graceTicks = RELEASE_GRACE;
            // 锁定警报：直接开始循环播放（radar_lock_hold.ogg 已替换为新的警报音），
            // 解除锁定 / 下机时由 stopLockTone() 立即切断。
            // 旧的两段式「0.45 s 确认音 + 0.6 s 保持循环」已移除 —— 新的警报本身
            // 就承担确认与保持两种语义，再叠旧确认音会变成两层蜂鸣。
            startLockTone();
            send(jet, lockedId);
        }
    }

    /** 离开载具 / 换乘时由外部调用（键位复位）。 */
    public static void reset() {
        jetId = -1;
        candidateId = -1;
        lockedId = -1;
        seekTicks = 0;
        keepAliveTicks = 0;
        graceTicks = 0;
        progress = 0.0F;
        sentTarget = Integer.MIN_VALUE;
        stopLockTone();
    }

    // ---------------------------------------------------------------- 锁定音

    private static void startLockTone() {
        stopLockTone();
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSoundManager() == null) {
            return;
        }
        lockTone = new LockTone();
        mc.getSoundManager().play(lockTone);
    }

    private static void stopLockTone() {
        if (lockTone == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSoundManager() != null) {
            mc.getSoundManager().stop(lockTone);
        }
        lockTone.stop();
        lockTone = null;
    }

    /**
     * 锁定保持音。
     *
     * <p>座舱音而非世界音：{@code relative = true} + {@code Attenuation.NONE}
     * 让它固定在听者位置且不随距离衰减 —— 否则飞出几百格后自己的锁定音会消失，
     * 而锁定其实还在。
     */
    private static final class LockTone extends AbstractSoundInstance
            implements TickableSoundInstance {

        private boolean stopped;

        LockTone() {
            super(IcbmRegistry.RADAR_LOCK_HOLD, SoundSource.PLAYERS, RandomSource.create());
            this.looping = true;
            this.relative = true;
            this.attenuation = SoundInstance.Attenuation.NONE;
            this.volume = 0.55F;
            this.pitch = 1.0F;
        }

        @Override
        public boolean isStopped() {
            return this.stopped;
        }

        @Override
        public void tick() {
            // 音量恒定：音调稳住即代表"锁还在"，变化反而会被误读为状态变化
        }

        void stop() {
            this.stopped = true;
        }
    }

    // ---------------------------------------------------------------- 内部

    private static void clearLock(net.minecraft.world.entity.Entity jet) {
        graceTicks = 0;
        if (lockedId != -1) {
            lockedId = -1;
            stopLockTone();
            send(jet, J20SeekPayload.NO_TARGET);
        }
    }

    /** 只在状态变化时发包（含解除），避免逐 tick 流量。 */
    private static void send(net.minecraft.world.entity.Entity jet, int targetId) {
        if (sentTarget == targetId) {
            return;
        }
        sentTarget = targetId;
        ClientPlayNetworking.send(new J20SeekPayload(jet.getId(), targetId));
    }

    /**
     * 目标在当前几何下的红外可截获距离。
     *
     * <p>只用「传感器的朝向几何」而不是目标当前姿态：红外导引头看的是热源，
     * 蒙皮温度与航向无关，只跟高度差（能否直视尾喷口）和机型红外特征有关。
     *
     * @param target 候选目标
     * @param seekerY 本机（传感器）高度
     */
    private static double irRange(Entity target, double seekerY, double rangeMax) {
        if (target instanceof chinese.steel.com.entity.RadarSignature sig) {
            float factor = chinese.steel.com.radar.RadarModel.irAcquisitionFactor(
                    sig.irSignature(), seekerY, target.getY());
            // 上限钳到 1.0：高红外目标不该因为这条改动反而被锁得更远
            return rangeMax * Mth.clamp(factor, 0.05F, 1.0F);
        }
        return rangeMax;
    }

    /**
     * 视线锥内选目标：评分 = 距离 × (1 + 偏角/60°)。
     *
     * <p>用相机而不是玩家 yaw/pitch：座舱相机在 {@code JetCameraFollower} 里做过姿态
     * 补偿，HUD 画的是相机看到的方向，索敌必须用同一套基向量，否则「框在目标上却
     * 锁不上」。
     */
    private static Entity findCandidate(Minecraft mc, net.minecraft.world.entity.Entity jet,
                                       double coneDeg, double rangeMax) {
        Camera cam = mc.gameRenderer.getMainCamera();
        Vec3 eye = cam.getPosition();
        Vec3 look = new Vec3(cam.getLookVector());
        Entity best = null;
        double bestScore = Double.MAX_VALUE;
        // ⚠️ 不能写 level.getEntities(jet, box.inflate(420))：420 格半径 = 2700+ 个
        // 区块段，逐 tick 做宽相位查询会直接把帧率拖垮。客户端只需考虑「渲染范围内
        // 的实体」——看不见的目标本来也锁不上。
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (!isValidTarget(e, jet, mc)) {
                continue;
            }
            Vec3 to = e.getBoundingBox().getCenter().subtract(eye);
            double d = to.length();
            // 红外截获距离随目标红外特征收缩：B-2 的 0.15 → 约 39% 距离，且从下方看
            // 尾喷口被机身遮住，还要再打折。常规目标（ir = 1.0）不受影响。
            double range = irRange(e, jet.getY(), rangeMax);
            if (d > range || d < 1.0E-3D) {
                continue;
            }
            if (e.distanceToSqr(jet) > range * range) {
                continue;
            }
            double ang = Math.toDegrees(Math.acos(
                    Mth.clamp(to.scale(1.0D / d).dot(look), -1.0D, 1.0D)));
            if (ang > coneDeg) {
                continue;
            }
            // 遮挡：视线被方块切断的目标不参与索敌（与 server 复核同口径）
            if (mc.level.clip(new ClipContext(eye, e.getBoundingBox().getCenter(),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, jet))
                    .getType() == HitResult.Type.BLOCK) {
                continue;
            }
            double score = d * (1.0D + ang / 60.0D);
            if (score < bestScore) {
                bestScore = score;
                best = e;
            }
        }
        return best;
    }

    private static boolean isValidTarget(Entity e, net.minecraft.world.entity.Entity jet,
                                        Minecraft mc) {
        // ⛔ 唯一真源：与服务端 applySeekLock / 自动截获走同一个判据。
        //    这里若手抄一份（历史上抄过三次），必然与服务端漂移 ——
        //    漂移的表现就是「HUD 锁得上、导弹却无锁直射」：
        //    2026-11-15 F-14 漏 J-20；2026-12-11 J-20 漏 F-22 / F-14。
        //    残骸同样在这里被排除（锁上也是打不动的假目标）。
        return chinese.steel.com.entity.CombatTargets.isValid(e, jet, mc.player);
    }

    private MissileSeek() {
    }
}
