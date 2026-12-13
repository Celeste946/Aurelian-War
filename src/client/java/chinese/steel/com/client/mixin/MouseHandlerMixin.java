package chinese.steel.com.client.mixin;

import chinese.steel.com.client.HelicopterSeatSwitch;
import chinese.steel.com.client.Mh60Boarding;
import chinese.steel.com.client.camera.AircraftCameraConfig;
import chinese.steel.com.client.camera.JetCameraFollower;
import chinese.steel.com.client.hud.B2WeaponWheel;
import chinese.steel.com.client.input.VehicleInputMode;
import chinese.steel.com.client.weapon.F14WeaponMode;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.JetCockpit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 鼠标输入的四类接管：
 * - turnPlayer（J-20/F-14 第一人称）：取消原版 20Hz 消费，鼠标位移已由 {@code JetCameraFollower} 在渲染帧通过 {@link MouseHandlerAccessor} 直接排空（优化①，延迟 0~50ms → 0~
 * 16ms）；这里只拦原版，防止同一份位移被 tick 再用一次；
 * - onPress：载具模态下把原始鼠标按键喂给本地键表，并吞掉原版点击；
 * - onScroll：B-2 弹舱轮 / AH-64 换座接管，其余模态滚轮一律吞掉。
 *
 * {@code MouseHandler.turnPlayer()} 在 1.20.1 无参数：它读取本帧累积的 {@code accumulatedDX/DY}、按灵敏度换算后调用 {@code player.turn(...)}。这里在 HEAD 取消原逻辑；累积量本
 * 身由渲染帧排空（零丢失：tick 落在两帧之间时，残留位移会被下一帧的排空收走）。
 */
@Mixin(MouseHandler.class)
public abstract class MouseHandlerMixin {

    /**
     * J-20/F-14 第一人称：取消原版鼠标消费（对齐 SuperbWarfare 的 freeCamera）。
     *
     * 不直接把鼠标位移交给 {@code player.turn}，而是由 {@link JetCameraFollower} 在渲染帧上做灵敏度缩放（含响应曲线）、非对称平滑与缓慢回中。条件判定与渲染帧排空侧保持逐项一致
     * ，凡是这里取消的帧，排空侧必然接管；反之亦然。
     *
     * 只在「驾驶喷气机 + 第一人称 + 未打开界面」时接管；其余情况原版逻辑不变。
     */
    @Inject(method = "turnPlayer", at = @At("HEAD"), cancellable = true)
    private void icbm$j20FreeLook(CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.screen != null
                || !mc.options.getCameraType().isFirstPerson()
                || !AircraftCameraConfig.smoothCockpitView()) {
            return;
        }
        // 驾驶身份由 JetCockpit 端口判定：J-20 与 F-14（纯 Entity）共用同一条自由视角通道。
        if (JetCockpit.pilotedBy(player.getRootVehicle(), player) == null) {
            return;
        }
        ci.cancel();
    }

    /**
     * 载具模态：GLFW 原始鼠标按键前置捕获。
     *
     * 与原版 KeyMapping 的 {@code KeyMapping.set/click} 相比，这里的 HEAD 取消更早：载具上按左/右键不会再被原版当成攻击/使用，其他模组注册在鼠标上的 KeyBinding 也不会触发。
     * 载具自己的武器/镜头逻辑从 {@link VehicleInputMode} 的本地键表读取，不经过原版点击队列。
     */
    @Inject(method = "onPress", at = @At("HEAD"), cancellable = true)
    private void icbm$vehicleModalPress(long window, int button, int action,
                                        int modifiers, CallbackInfo ci) {
        // MH-60M：机体比碰撞箱长，右键整机任一部位都要能上机/换座。
        // 必须排在载具模态之前：坐在 MH-60 里时右键本会被模态直接吞掉。
        if (button == org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_RIGHT
                && action == org.lwjgl.glfw.GLFW.GLFW_PRESS
                && Mh60Boarding.onRightClick(Minecraft.getInstance())) {
            ci.cancel();
            return;
        }
        if (VehicleInputMode.onRawMouse(button, action)) {
            ci.cancel();
        }
    }

    /**
     * 滚轮的三种归属（按顺序判定，互斥）：
     * - B-2：右下角弹舱轮切弹种；
     * - AH-64 / F-14：驾驶位 / 副驾驶位切换（2 秒冷却）；
     * - 载具模态：其余情况一律吞掉，避免驾驶中快捷栏跳格。
     *
     * 合并在同一个注入里而不是三条独立 HEAD 注入：Mixin 不保证同一目标上多个 HEAD 注入的执行顺序，拆开会出现「模态先取消、弹舱轮永远收不到滚轮」。
     */
    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void icbm$vehicleScroll(long window, double xOffset, double yOffset,
                                    CallbackInfo ci) {
        if (B2WeaponWheel.onScroll(yOffset)) {
            ci.cancel();
            return;
        }
        // F-14：滚轮切换武器模式（机炮 ↔ 导弹）。必须排在换座之前，
        // F-14 的滚轮语义已从「换座」改成「切武器」，换座移到了 SEAT_SWITCH 键。
        if (icbm$f14WeaponScroll(yOffset)) {
            ci.cancel();
            return;
        }
        // M1A2：滚轮切换武器模式（主炮 ↔ 并列机枪）。只登记意图，
        // 真正的模式由服务端权威写入同步槽（见 TankWeaponMode）。
        if (chinese.steel.com.client.weapon.TankWeaponMode.onScroll(yOffset)) {
            ci.cancel();
            return;
        }
        if (HelicopterSeatSwitch.onScroll(yOffset)) {
            ci.cancel();
            return;
        }
        if (VehicleInputMode.isActive()) {
            ci.cancel();
        }
    }

    /**
     * F-14 驾驶员的滚轮 → 武器模式切换。
     *
     * 只在「坐在 F-14 上 + 无界面 + 有滚轮增量」时消费：两个模式来回切，上滚 = 机炮、下滚 = 导弹。真正的动画在 {@code F14WeaponPanel} 里按帧推进。
     */
    private static boolean icbm$f14WeaponScroll(double yOffset) {
        if (yOffset == 0.0D) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.screen != null) {
            return false;
        }
        if (!(player.getVehicle() instanceof F14Entity)) {
            return false;
        }
        F14WeaponMode.cycle(yOffset < 0.0D ? -1 : 1);
        return true;
    }
}
