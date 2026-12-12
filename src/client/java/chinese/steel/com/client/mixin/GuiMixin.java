package chinese.steel.com.client.mixin;

import chinese.steel.com.entity.tank.M1A2Entity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 驾驶 M1A2 时隐藏原版十字准星。
 *
 * <p>坦克有自己的炮口准星（{@code TankAimHud}）：它画在「炮管真实指向」投影处，
 * 而炮塔比视线慢 1.5°/tick。若原版准星仍停留在屏幕正中，玩家会看到两个十字并
 * 误按中心那一个瞄准。永无止境同样在 {@code OverlayHandler} 里屏蔽
 * {@code VanillaGuiOverlay.CROSSHAIR}，此处对齐该行为。
 */
@Mixin(Gui.class)
public class GuiMixin {

    @Inject(method = "renderCrosshair", at = @At("HEAD"), cancellable = true)
    private void icbm$hideTankCrosshair(GuiGraphics gg, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.player.getVehicle() instanceof M1A2Entity) {
            ci.cancel();
        }
    }
}
