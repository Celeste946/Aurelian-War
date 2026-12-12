package chinese.steel.com.client;

import chinese.steel.com.client.camera.J20CombatShake;
import chinese.steel.com.client.input.VehicleInputMode;
import chinese.steel.com.client.input.VehicleKey;
import chinese.steel.com.client.seek.MissileSeek;
import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.net.J20FlightInputPayload;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;

/**
 * F-22 驾驶员操控采集与客户端预测（对齐主包 {@code F16bControlHandler} 架构）。
 *
 * <h2>操纵方案（永无止境式增量杆量 + 鼠标瞄准 + 自动改平）</h2>
 * <pre>
 *   鼠标          控制飞机指向（上下 = 俯仰，左右 = 航向/滚转；视线回地平线自动改平）
 *   W / S        油门加 / 减（每 tick ±5%；满油门继续按 W 自动点加力）
 *   空格          抬头（按住累加俯仰杆量；覆盖鼠标俯仰）
 *   左 Ctrl      低头（ywzj 的 Shift 被本模组下机占用）
 *   A / D        左滚 / 右滚（按住持续滚转；松手后由鼠标/改平逻辑回平；地面 A/D 不再转向）
 *   Q / E        方向舵（空中方向舵；地面为前轮转向）
 *   Q / E        （已移除）方向舵键不再注册：空中无手动方向舵，地面 A/D 兼作前轮转向
 *   X            减速板 / 刹车（按住：空中增阻减速、地面机轮刹车）
 *   空格          油门（按住加油门 + 点燃加力燃烧室；每 tick +5%）
 *   左 Ctrl      下降（备用）
 *   R            起落架收放
 *   J            热诱弹投放（一波 3 秒、左右成对；弹尽 5 秒后自动补满）
 *   Z            座舱锁定（按住：视线锥内目标收拢锁定，松键解除；锁定目标优先制导）
 *   鼠标左键      AIM-9 格斗弹
 *   鼠标右键      AIM-120 中距弹
 *   Shift        离机（地面单击；空中需再按确认；双击 Shift 弹射）
 * </pre>
 *
 * <p>本类只负责采集<b>原始按住状态</b>（-1/0/+1）与<b>鼠标视线角</b>并上报；
 * 杆量累积、三轴角速率、鼠标指向 → 俯仰/坡度/方向舵、松杆自动改平全部在
 * {@code FlightModel.step()} 内完成。机动脚本（{@code maneuverMode != 0}）
 * 直接写杆量，不走累加也不追鼠标。
 *
 * <h2>过失速 / 钟摆机动（2026-11-07 已移除）</h2>
 * 原「高速拉杆自动进入 POST-STALL → 顶点推力衰减 → 钟锤低头顶」整条链路已停用：
 * <ul>
 *   <li>按住 S 只会按指令式 FBW 继续抬头，机头不会被飞控自动压下来；</li>
 *   <li>推力全程可用（不再有 79° 以上归零），因此可以稳定保持 <b>90° 垂直爬升</b>
 *       （推重比 ≈2.6，阻力平衡点约 2.7 格/t）；</li>
 *   <li>W/S 全程使用世界语义（倒飞自动翻转），不再有「过失速机体速率」段。</li>
 * </ul>
 * 眼镜蛇、筋斗等仍由 {@code ManeuverController} 脚本驱动，与过失速系统无关。
 *
 * <h2>两阶段设计</h2>
 * <ul>
 *   <li><b>START_CLIENT_TICK</b>：采集输入 → 写入实体（{@code setLocalInput}）→
 *       开启本地预测 → 上报服务端。必须在实体 tick 之前执行，本地预测才能用上
 *       本 tick 的输入；</li>
 *   <li>位置由原版 {@code ServerboundMoveVehiclePacket} 转发（客户端权威）。</li>
 * </ul>
 */
public final class F22ControlHandler {

    private static final FlightInput INPUT = new FlightInput();

    /** 当前正在进行本地预测的飞机，用于下机时关闭预测。 */
    private static F22Entity predictedPlane;

    /** 扳机复位锁：GUI 打开 / 刚上机时置位，须先松开鼠标键才解除。 */
    private static boolean fireNeedsRelease;
    private static boolean leftFirePrev;
    private static boolean rightFirePrev;
    private static boolean lastRiding;
    /** 自由视角按住时冻结的鼠标瞄准角（ywzj freeCamera 的 xRotO/yRotO 等价物）。 */
    private static float lastAimPitch;
    private static float lastAimYaw;
    private static boolean aimInitialized;
    /** 控制包发送闸：动作位非 0 每 tick 发，空闲时 10 tick 心跳。 */
    private static final NetInputGate NET_GATE = new NetInputGate();

    public static void register() {
        ClientTickEvents.START_CLIENT_TICK.register(F22ControlHandler::onStartTick);
    }

    private static void onStartTick(Minecraft mc) {
        // 座舱锁定状态机（含键位与发包）：必须在实体 tick 之前跑，
        // 这样本 tick 的开火拿到的是本 tick 的锁定结论。
        MissileSeek.tick(mc);
        // 小地图地形底图的分帧采样已于 2026-11-14 停用：J-20 的态势显示改由
        // RadarHud 扇形雷达盘承担（不需要每个 tick 去查地形高度/方块色）。
        // 恢复地形小地图时把 J20Minimap.tick(mc) 放回这里。
        LocalPlayer player = mc.player;
        F22Entity jet = null;
        if (player != null && player.getVehicle() instanceof F22Entity vehicle
                && vehicle.getControllingPassenger() == player) {
            jet = vehicle;
        }

        // 换乘/下机：关闭上一预测对象
        if (predictedPlane != null && predictedPlane != jet) {
            predictedPlane.setPredicting(false);
            predictedPlane = null;
        }
        if (jet == null) {
            if (lastRiding) {
                lastRiding = false;
                leftFirePrev = false;
                rightFirePrev = false;
                fireNeedsRelease = true;
                aimInitialized = false;
                NET_GATE.reset();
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
            pitch -= 1.0F;            // 左 Ctrl = 低头（ywzj 的 Shift 被本模组下机占用）
        }
        if (VehicleInputMode.isDown(VehicleKey.LEFT)) {
            turn -= 1.0F;             // A = 左滚转
        }
        if (VehicleInputMode.isDown(VehicleKey.RIGHT)) {
            turn += 1.0F;             // D = 右滚转
        }
        // X = 减速板 / 刹车（按住生效）：空中为减速板增阻，地面为机轮刹车。
        // 物理侧早已实现（FlightModel 的 ACT_BRAKE 分支），此前从未绑定按键。
        if (VehicleInputMode.isDown(VehicleKey.BRAKE)) {
            in.set(FlightInput.ACT_BRAKE, true);
        }

        // ---- 发送原始按住状态（-1/0/+1）----
        // 永无止境口径：杆量累加、松杆自动改平全部在 FlightModel 内完成。
        // 客户端不再做输入低通——否则「按住 0.2 s 到满杆」的增量语义会被平滑层
        // 提前拉满，且松杆后残留的平滑尾巴会把自动改平的目标带偏。
        in.pitch = Mth.clamp(pitch, -1.0F, 1.0F);
        in.turn = Mth.clamp(turn, -1.0F, 1.0F);
        in.yaw = 0.0F;                 // 方向舵键已移除：恒 0（服务端仍接受脚本/鼠标瞄准通道）
        // ywzj 鼠标瞄准：客户端把玩家视线角随输入上报，服务端按机体轴点积
        // 生成「鼠标指向 → 俯仰杆 / 目标坡度」。第一/第三人称都取原始视线，
        // 不做相机向上偏置——本项目第三人称相机本身就跟随机体。
        // 自由视角（左 Alt）按住时冻结瞄准：环视只动相机，不把机头拽向身后。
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
        // 不再有「上机须先松油门」闸门：ywzj 是按住即积分，上机时按着 W 就会起步。
        if (VehicleInputMode.isDown(VehicleKey.FORWARD)) {
            in.set(FlightInput.ACT_THROTTLE_UP, true);
            if (jet.getThrottle() >= 0.95F) {
                in.set(FlightInput.ACT_AFTERBURNER, true);
            }
        }
        if (VehicleInputMode.isDown(VehicleKey.BACK)) {
            in.set(FlightInput.ACT_THROTTLE_DOWN, true);
        }
        // 「G 收油/减速」已按需求移除，不再占用任何按键。
        // （钟摆/过失速自动辅助也已于 2026-11-07 移除，推力不再随仰角衰减。）

        // ---- 主动隐身（上升沿，服务端校验能量/冷却）----
        if (VehicleInputMode.consumeClick(VehicleKey.STEALTH)) {
            ClientPlayNetworking.send(new chinese.steel.com.net.StealthTogglePayload(jet.getId()));
        }

        // ---- 雷达频段切换（厘米波压制常规目标 / 米波撕隐身）----
        if (VehicleInputMode.consumeClick(VehicleKey.RADAR_BAND)) {
            ClientPlayNetworking.send(new chinese.steel.com.net.RadarBandTogglePayload(jet.getId()));
        }

        // ---- 起落架（上升沿）----
        if (VehicleInputMode.consumeClick(VehicleKey.JET_GEAR)) {
            in.set(FlightInput.ACT_GEAR_TOGGLE, true);
        }

        // ---- 热诱弹（上升沿）：服务端开启一波 3 秒连投（左右成对）----
        if (VehicleInputMode.consumeClick(VehicleKey.FLARE)) {
            in.set(FlightInput.ACT_FLARE, true);
        }

        // ---- 武器（边沿触发 + 扳机复位锁）----
        // 发射冲量 → 第一人称座舱抖动 + 屏幕冲击（J20CombatShake，本地零延迟）。
        // 抖动在按键边沿触发（与服务端冷却/弹药结算解耦）；本地弹药同步值为 0 时
        // 不触发，避免空扣扳机也晃。
        boolean left = VehicleInputMode.isDown(VehicleKey.PRIMARY);
        boolean right = VehicleInputMode.isDown(VehicleKey.SECONDARY);
        if (fireNeedsRelease && !left && !right) {
            fireNeedsRelease = false;
        }
        if (!fireNeedsRelease && mc.screen == null) {
            if (left && !leftFirePrev) {
                in.set(FlightInput.ACT_FIRE_PRIMARY, true);
                if (jet.sramLeft() > 0) {
                    J20CombatShake.trigger(0.55F);     // AIM-9：轻抛
                }
            }
            if (right && !rightFirePrev) {
                in.set(FlightInput.ACT_FIRE_SECONDARY, true);
                if (jet.aamLeft() > 0) {
                    J20CombatShake.trigger(0.85F);     // AIM-120：重砸
                }
            }
        }
        leftFirePrev = left;
        rightFirePrev = right;

        // ---- 写入实体 + 上报服务端 ----
        jet.setLocalInput(in);
        if (!jet.isPredicting()) {
            jet.setPredicting(true);
        }
        // ⛔ 必须回写 predictedPlane：它是上面「换乘/下机时调 setPredicting(false)」的
        //    唯一判据。这里漏赋值 ⇒ 该清理分支是死代码 ⇒ predicting 一旦置 true 永不复位，
        //    下机后客户端仍在替这架无人机跑 step()（服务端却已收油 + 减速），两端分叉
        //    超过 12 格就被强制传送拽回 —— 实机表现为「离机后飞机先定住再被拉回」。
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

    private F22ControlHandler() {
    }
}
