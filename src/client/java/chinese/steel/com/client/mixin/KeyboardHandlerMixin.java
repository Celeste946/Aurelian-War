package chinese.steel.com.client.mixin;

import chinese.steel.com.client.input.VehicleInputMode;
import net.minecraft.client.KeyboardHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 载具模态：GLFW 原始键盘前置捕获。
 *
 * {@code KeyboardHandler.keyPress} 是 GLFW 键回调直接落到的位置，原版 {@code KeyMapping.set/click} 与所有其他模组的 KeyBinding 回调都在它之后。在 HEAD 处取消，等价于「这个按键
 * 从未存在过」：
 * - 载具键表里的键 → 只由 {@link VehicleInputMode} 记录状态；
 * - 移动 / 物品栏 / 攻击 / 其他模组技能键 → 全部吞掉；
 * - 聊天 / 指令 / ESC / F1-F3 / F11 / 第三人称 → 由模态选择性放行；
 * - 不在载具上时 {@link VehicleInputMode#onRawKey} 直接返回 false，本注入零影响。
 */
@Mixin(KeyboardHandler.class)
public abstract class KeyboardHandlerMixin {

    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void chinas$vehicleModal(long window, int key, int scanCode, int action,
                                     int modifiers, CallbackInfo ci) {
        if (VehicleInputMode.onRawKey(key, scanCode, action)) {
            ci.cancel();
        }
    }
}
