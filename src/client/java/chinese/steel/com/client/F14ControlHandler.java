package chinese.steel.com.client;

import chinese.steel.com.client.fx.F14GunBulletFx;
import chinese.steel.com.client.input.VehicleInputMode;
import chinese.steel.com.client.input.VehicleKey;
import chinese.steel.com.client.weapon.F14WeaponMode;
import chinese.steel.com.client.weapon.F14WeaponPanel;
import chinese.steel.com.client.weapon.ZoomController;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.net.F14WeaponControlPayload;
import chinese.steel.com.net.J20FlightInputPayload;
import chinese.steel.com.net.SeatSwitchPayload;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * F-14 驾驶员操控采集与客户端预测（与 {@link J20ControlHandler} 同构）。
 *
 * <h2>操纵方案（永无止境式增量杆量 + 鼠标瞄准 + 自动改平）</h2>
 * <pre>
 *   鼠标          控制飞机指向（上下 = 俯仰，左右 = 航向/滚转；视线回地平线自动改平）
 *   W / S        油门加 / 减（每 tick ±5%；满油门继续按 W 自动点加力）
 *   空格          抬头（按住累加俯仰杆量；覆盖鼠标俯仰）
 *   左 Ctrl      低头（Shift 被本模组下机占用）
 *   A / D        左滚 / 右滚（按住持续滚转；松手后由鼠标/改平逻辑回平）
 *   Q / E        （已移除）方向舵键不再注册：空中无手动方向舵，地面 A/D 兼作前轮转向
 *   X            减速板 / 刹车
 *   空格          油门 + 加力
 *   R            起落架收放（空速 > 1.6 格/t 时锁定）
 *   [            展翼（后掠角减小，12°/秒）
 *   ]            收翼（后掠角增大，12°/秒；地面可收到 75° 甲板位）
 *   J            热诱弹投放（一波 3 秒、左右成对；弹尽 5 秒后自动补满）
 *   鼠标滚轮     前座驾驶位 / 后座副驾驶位切换（仅地面，另一座位须空）
 *   鼠标滚轮      切换武器模式（机炮 ↔ 导弹，右下角面板有滑动高亮）
 *   鼠标左键      机炮模式 = 机炮连射；导弹模式 = AIM-9 格斗弹
 *   鼠标右键      机炮模式 = 按住缩放（平滑快响应）
 *   （后座有玩家时，以上武器键与索敌全部归后座 RIO，前座武器键失效；后座空着时前座照旧）
 *   Tab           换座（驾驶位 ↔ RIO）
 *   Shift        离机（地面单击；空中需再按确认；双击 Shift 弹射）
 * </pre>
 *
 * <h2>为什么与 J20ControlHandler 分成两个类</h2>
 * 两个类的<b>输入语义</b>不同（F-14 多一条后掠翼通道、少隐身/雷达/热诱弹），
 * 但<b>物理</b>共用同一份 {@code FlightModel.step()}。合在一个类里会让每条通道
 * 都要写「如果是 F-14 则…」的分支，而分开后各自只声明自己有的轴 —— 与
 * {@code FlightSpec} 拆分机型数据的动机一致。
 *
 * <p>后掠翼走<b>按住连续</b>而不是「按一次切换」：12°/秒的机构速率本身就是
 * 连续量，离散档位会让「57° 分界」这类中间构型不可达。
 */
public final class F14ControlHandler {

    private static final FlightInput INPUT = new FlightInput();

    /** 当前正在本地预测的飞机。 */
    private static F14Entity predictedPlane;

    private static boolean fireNeedsRelease;
    private static boolean leftFirePrev;
    private static boolean rightFirePrev;
    private static boolean middleFirePrev;
    private static boolean lastRiding;
    /** 自由视角按住时冻结的鼠标瞄准角。 */
    private static float lastAimPitch;
    private static float lastAimYaw;
    private static boolean aimInitialized;
    /** 换座客户端冷却（与服务端 2 s 一致，避免冷却期连发被拒的包）。 */
    private static long lastSeatSwitchNanos;
    /** 驾驶员控制包发送闸。 */
    private static final NetInputGate NET_GATE = new NetInputGate();
    /** 后座（RIO）武器动作发送闸：服务端每 tick 清零 rioActions，动作非 0 必须重发。 */
    private static final NetInputGate RIO_GATE = new NetInputGate();

    public static void register() {
        ClientTickEvents.START_CLIENT_TICK.register(F14ControlHandler::onStartTick);
    }

    private static void onStartTick(Minecraft mc) {
        LocalPlayer player = mc.player;
        F14Entity ridden = player != null && player.getVehicle() instanceof F14Entity v ? v : null;
        F14Entity jet = ridden != null && ridden.getControllingPassenger() == player ? ridden : null;

        // 副驾驶 / RIO：不参与飞控与本地预测，只上报武器动作（见 tickRioWeapons）。
        if (ridden != null && jet == null && player != null && ridden.hasPassenger(player)) {
            tickRioWeapons(ridden, mc);
        } else {
            resetRioWeapons();
        }

        if (predictedPlane != null && predictedPlane != jet) {
            predictedPlane.setPredicting(false);
            predictedPlane = null;
        }
        if (jet == null) {
            if (lastRiding) {
                lastRiding = false;
                leftFirePrev = false;
                rightFirePrev = false;
                middleFirePrev = false;
                fireNeedsRelease = true;
                aimInitialized = false;
                NET_GATE.reset();
                // 武器模式是「这一次驾驶」的状态，不跨载具继承；
                // 缩放若不复位，下机后 FOV 会停在放大状态。
                F14WeaponMode.reset();
                ZoomController.reset();
                F14WeaponPanel.reset();
                // 环绕相机同样不跨载具继承：否则下次上机第一帧就在机外（blend 残留）。
                chinese.steel.com.client.camera.OrbitCamera.reset();
            }
            return;
        }

        if (!lastRiding) {
            lastRiding = true;
            fireNeedsRelease = true;
            aimInitialized = false;
            NET_GATE.reset();
        }

        FlightInput in = INPUT;
        in.reset();

        float pitch = 0.0F;
        float turn = 0.0F;

        // ywzj 原键位：空格/左 Ctrl = 俯仰，W/S = 油门，A/D = 滚转
        // ⛔ 方向舵键（Q/E）已移除：in.yaw 恒 0，空中不再有手动方向舵；
        //    地面滑跑的前轮转向由 A/D 承担（FlightModel 的 groundSteer 分支）。
        if (VehicleInputMode.isDown(VehicleKey.ASCEND)) {
            pitch += 1.0F;            // 空格 = 抬头
        }
        if (VehicleInputMode.isDown(VehicleKey.DESCEND)) {
            pitch -= 1.0F;            // 左 Ctrl = 低头（Shift 被本模组下机占用）
        }
        if (VehicleInputMode.isDown(VehicleKey.LEFT)) {
            turn -= 1.0F;
        }
        if (VehicleInputMode.isDown(VehicleKey.RIGHT)) {
            turn += 1.0F;
        }
        if (VehicleInputMode.isDown(VehicleKey.BRAKE)) {
            in.set(FlightInput.ACT_BRAKE, true);
        }

        // ---- 发送原始按住状态（-1/0/+1）----
        // 永无止境口径：杆量累加、松杆自动改平全部在 FlightModel 内完成。
        // 与 J-20 共用同一份 step()，这里不再做任何输入低通。
        in.pitch = Mth.clamp(pitch, -1.0F, 1.0F);
        in.turn = Mth.clamp(turn, -1.0F, 1.0F);
        in.yaw = 0.0F;                 // 方向舵键已移除：恒 0（服务端仍接受脚本/鼠标瞄准通道）
        // ywzj 鼠标瞄准：上报玩家原始视线角（第一/第三人称通用）。
        // 自由视角按住时冻结，环视只动相机，不改变飞机指向。
        if (VehicleInputMode.isDown(VehicleKey.FREE_LOOK)) {
            if (!aimInitialized) {
                lastAimPitch = player.getXRot();
                lastAimYaw = player.getYRot();
                aimInitialized = true;
            }
            in.aimPitch = lastAimPitch;
            in.aimYaw = lastAimYaw;
        } else {
            lastAimPitch = player.getXRot();
            lastAimYaw = player.getYRot();
            aimInitialized = true;
            in.aimPitch = lastAimPitch;
            in.aimYaw = lastAimYaw;
        }
        in.hasAim = true;

        // ---- ywzj 油门：W 加、S 减；满油门继续按 W 自动点加力 ----
        if (VehicleInputMode.isDown(VehicleKey.FORWARD)) {
            in.set(FlightInput.ACT_THROTTLE_UP, true);
            if (jet.getThrottle() >= 0.95F) {
                in.set(FlightInput.ACT_AFTERBURNER, true);
            }
        }
        if (VehicleInputMode.isDown(VehicleKey.BACK)) {
            in.set(FlightInput.ACT_THROTTLE_DOWN, true);
        }

        // ---- 起落架 ----
        if (VehicleInputMode.consumeClick(VehicleKey.JET_GEAR)) {
            in.set(FlightInput.ACT_GEAR_TOGGLE, true);
        }

        // ---- 热诱弹（上升沿）：服务端开启一波 3 秒连投（左右成对）----
        if (VehicleInputMode.consumeClick(VehicleKey.FLARE)) {
            in.set(FlightInput.ACT_FLARE, true);
        }

        // ---- 可变后掠翼（按住连续）----
        // 用 isDown 而不是 consumeClick：机构本身是 12°/秒的连续量，
        // 点击式会让「按 2 秒后掠到 45°」变成不可能。
        if (VehicleInputMode.isDown(VehicleKey.SWEEP_IN)) {
            in.set(FlightInput.ACT_SWEEP_IN, true);
        }
        if (VehicleInputMode.isDown(VehicleKey.SWEEP_OUT)) {
            in.set(FlightInput.ACT_SWEEP_OUT, true);
        }

        // ---- 换座（F-14 驾驶位 ↔ RIO）----
        // 滚轮已让位给武器切换，换座改为 SEAT_SWITCH（默认 Tab）单击。
        if (VehicleInputMode.consumeClick(VehicleKey.SEAT_SWITCH) && mc.screen == null) {
            long now = System.nanoTime();
            if (now - lastSeatSwitchNanos >= 2_000_000_000L) {
                lastSeatSwitchNanos = now;
                ClientPlayNetworking.send(new SeatSwitchPayload(jet.getId()));
            }
        }

        // ---- 武器：按当前模式分派 ----
        // 机炮模式：左键 = 机炮连射、右键 = 缩放（纯客户端，不写 FlightInput）；
        // 导弹模式：左 = AIM-9、右 = AIM-54、中 = AIM-7（沿用边沿触发 + 复位锁）。
        // ⚠️ 后座有玩家（RIO）时武器权归后座：前座这里一律不上报武器位，
        //    否则「按了没反应」和「本地多画一条曳光」会同时出现（服务端会丢弃前座位）。
        final boolean pilotHasWeaponControl = !jet.hasRio();
        final boolean gunMode = F14WeaponMode.isGun();
        boolean left = VehicleInputMode.isDown(VehicleKey.PRIMARY);
        boolean right = VehicleInputMode.isDown(VehicleKey.SECONDARY);
        boolean middle = VehicleInputMode.isDown(VehicleKey.TERTIARY);
        if (fireNeedsRelease && !left && !right && !middle) {
            fireNeedsRelease = false;
        }
        if (gunMode) {
            // 机炮是「按住持续」语义：每 tick 置位，服务端每 tick 消费一次。
            if (left && pilotHasWeaponControl && mc.screen == null) {
                in.set(FlightInput.ACT_FIRE_GUN, true);
            }
            // 右键缩放：按住 = 拉到 ZOOM_FACTOR，松开平滑回 1.0（见 ZoomController）。
            ZoomController.setZooming(right && mc.screen == null);
        } else {
            ZoomController.setZooming(false);
            if (!fireNeedsRelease && pilotHasWeaponControl && mc.screen == null) {
                if (left && !leftFirePrev) {
                    in.set(FlightInput.ACT_FIRE_PRIMARY, true);
                }
                if (right && !rightFirePrev) {
                    in.set(FlightInput.ACT_FIRE_SECONDARY, true);
                }
                if (middle && !middleFirePrev) {
                    in.set(FlightInput.ACT_FIRE_TERTIARY, true);
                }
            }
        }
        leftFirePrev = left;
        rightFirePrev = right;
        middleFirePrev = middle;

        // 机炮本地预测弹丸（纯视觉）：必须在提交输入之前生成，本帧就能看到出膛。
        if (pilotHasWeaponControl) {
            tickPredictedGun(jet, mc);
        }

        jet.setLocalInput(in);
        if (!jet.isPredicting()) {
            jet.setPredicting(true);
        }
        // ⛔ 必须回写 predictedPlane：它是上面「换载具/下机时调 setPredicting(false)」的
        //    唯一判据。2026-11-08 之前这里漏了赋值，predictedPlane 恒为 null ⇒ 那条
        //    清理分支是<b>死代码</b> ⇒ predicting 一旦置 true 永不复位。
        //    后果：下机/换机后客户端仍在替这架飞机跑 step()（用上一帧的陈旧输入），
        //    机体在客户端继续飞、服务端却按驻车处理 —— 正是「服务端和客户端位置不一样」。
        //    再上机时 `!isPredicting()` 为假，连 alignForPrediction 都不跑，姿态/油门
        //    会带着上一位驾驶员留下的瞬态直接续算（表现为上机瞬间抽一下）。
        predictedPlane = jet;
        if (NET_GATE.shouldSend(in.actions,
                Math.round(in.pitch * 100.0F),
                Math.round(in.turn * 100.0F),
                Math.round(in.yaw * 100.0F),
                Math.round(in.aimPitch * 10.0F),
                Math.round(in.aimYaw * 10.0F))) {
            ClientPlayNetworking.send(new J20FlightInputPayload(
                    jet.getId(), in.pitch, in.turn, in.yaw, in.actions,
                    in.aimPitch, in.aimYaw));
        }
    }

    /**
     * <b>机炮本地预测曳光</b> —— 修复「第一人称看不到弹道」。
     *
     * <h2>为什么必须本地生成</h2>
     * 服务端弹丸从「服务端 tick 生成 → 发包 → 客户端收到」有 1~2 tick 延迟，
     * 而弹速是 24 格/tick：客户端第一帧看到的弹丸已经在 <b>24~48 格外</b>，
     * 出膛段（炮口 → 24 格）永远是空的 —— 所以不管曳光画多长，驾驶员都看不到
     * 「子弹从机头射出」的过程。本地曳光用同一出膛点/初速/重力/散布公式
     * （{@link F14Entity#gunMuzzleWorld()} 等），零延迟，视觉即所打。
     *
     * <p>服务端那颗照常生成（权威结算），但<b>任何客户端都不画它</b>：24 格/tick
     * 的弹丸跟原版位置同步画会每 2 tick 被传送包拽回 48 格（空中颠簸）。
     * 附近的其他玩家由服务端逐发广播 {@code F14GunFirePayload}，
     * 收到后用 {@code F14GunBulletFx.spawn} 复制一颗同样的曳光。
     *
     * <p>与真实开火的偏差：本地只看输入（左键机炮模式）与弹药余量，
     * 不知道服务端冷却 —— 多预测出几颗的代价是「看起来多打了一发」，
     * 远小于「完全看不到弹道」。
     *
     * <h2>⚠️ 曳光状态不能交给实体（2026-11-15 第二次根因）</h2>
     * 曾经用 {@code ClientLevel.addEntity} 生成本地实体弹，但实体飞出发射区块的
     * entity-ticking 范围（渲染距离边界）后就不再 tick —— 寿命/重力/消失全部停摆，
     * 曳光永久钉在天空里。现在弹道状态只存在 {@link F14GunBulletFx} 的客户端列表里，
     * 与区块加载和实体同步彻底解耦。
     */
    private static void tickPredictedGun(F14Entity jet, Minecraft mc) {
        if (mc.screen != null || jet.gunAmmo() <= 0) {
            return;
        }
        // 机炮只有鼠标左键一个触发源（机炮模式）；旧的 F 键应急通道已移除。
        final boolean leftFire = VehicleInputMode.isDown(VehicleKey.PRIMARY)
                && F14WeaponMode.isGun();
        if (!leftFire) {
            return;
        }
        spawnPredictedGun(jet);
    }

    /** 生成一颗纯视觉曳光（驾驶员与 RIO 共用同一份出膛/散布公式）。 */
    private static void spawnPredictedGun(F14Entity jet) {
        final Vec3 from = jet.gunMuzzleWorld();
        final Vec3 dir = jet.gunFireDirection();
        // 与服务端同一散布公式（视觉，不需要同种子）
        Vec3 side = dir.cross(new Vec3(0.0D, 1.0D, 0.0D));
        side = side.lengthSqr() < 1.0E-6D ? new Vec3(1.0D, 0.0D, 0.0D) : side.normalize();
        final Vec3 up = side.cross(dir).normalize();
        final double spread = F14Entity.gunSpreadDeg();
        final double yawOff = Math.toRadians((jet.level().getRandom().nextDouble() - 0.5D) * 2.0D * spread);
        final double pitchOff = Math.toRadians((jet.level().getRandom().nextDouble() - 0.5D) * 2.0D * spread);
        final Vec3 d = dir.add(side.scale(Math.tan(yawOff)))
                .add(up.scale(Math.tan(pitchOff))).normalize();
        F14GunBulletFx.spawn(from, d, F14Entity.gunMuzzleSpeed());
    }

    // ---------------------------------------------------------------- 副驾驶（RIO）武器通道
    //
    // RIO 不参与飞控：只采集武器开火动作，经 {@link F14WeaponControlPayload} 上报。
    // 服务端按 weaponOperator 判定是否生效（后座有人才归后座），客户端这里只做
    // 「谁在按」的采集与边沿检测，不改变任何权威状态。
    // 武器模式（机炮/导弹）与驾驶员共用 F14WeaponMode：滚轮切换对两名乘员都生效。

    private static boolean rioActive;
    private static boolean rioFireNeedsRelease = true;
    private static boolean rioLeftPrev;
    private static boolean rioRightPrev;
    private static boolean rioMiddlePrev;

    private static void tickRioWeapons(F14Entity jet, Minecraft mc) {
        if (!rioActive) {
            rioActive = true;
            rioFireNeedsRelease = true;
            rioLeftPrev = false;
            rioRightPrev = false;
            rioMiddlePrev = false;
        }
        final boolean gunMode = F14WeaponMode.isGun();
        final boolean left = VehicleInputMode.isDown(VehicleKey.PRIMARY);
        final boolean right = VehicleInputMode.isDown(VehicleKey.SECONDARY);
        final boolean middle = VehicleInputMode.isDown(VehicleKey.TERTIARY);
        if (rioFireNeedsRelease && !left && !right && !middle) {
            rioFireNeedsRelease = false;
        }
        int actions = 0;
        if (gunMode) {
            // 机炮：按住持续（服务端每 tick 消费一次）。
            if (left && mc.screen == null) {
                actions |= FlightInput.ACT_FIRE_GUN;
            }
        } else if (!rioFireNeedsRelease && mc.screen == null) {
            // 导弹：上升沿触发一次。
            if (left && !rioLeftPrev) {
                actions |= FlightInput.ACT_FIRE_PRIMARY;
            }
            if (right && !rioRightPrev) {
                actions |= FlightInput.ACT_FIRE_SECONDARY;
            }
            if (middle && !rioMiddlePrev) {
                actions |= FlightInput.ACT_FIRE_TERTIARY;
            }
        }
        rioLeftPrev = left;
        rioRightPrev = right;
        rioMiddlePrev = middle;
        // 动作非 0 时每 tick 整帧上报（服务端 rioActions 每 tick 清零）；
        // 全 0 时靠变化检测 + 心跳停发，后座挂机不再贡献 20 包/秒。
        if (RIO_GATE.shouldSend(actions, 0, 0, 0, 0, 0)) {
            ClientPlayNetworking.send(new F14WeaponControlPayload(jet.getId(), actions));
        }
        if ((actions & FlightInput.ACT_FIRE_GUN) != 0 && jet.gunAmmo() > 0) {
            spawnPredictedGun(jet);
        }
    }

    private static void resetRioWeapons() {
        rioActive = false;
        rioFireNeedsRelease = true;
        rioLeftPrev = false;
        rioRightPrev = false;
        RIO_GATE.reset();
        rioMiddlePrev = false;
    }

    private F14ControlHandler() {
    }
}
