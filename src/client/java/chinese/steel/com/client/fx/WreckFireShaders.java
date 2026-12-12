package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * 载具残骸机身着火的自研核心着色器注册（与 {@link J20TrailShaders} 同一套路）。
 *
 * <p>程序资源：
 * <pre>
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/wreck_fire.json
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/wreck_fire.vsh / .fsh
 * </pre>
 *
 * <p>顶点格式 {@code NEW_ENTITY}（Position/Color/UV0/UV1/UV2/Normal）；
 * 片元完全程序化（FBM 湍流 + 温度色阶 + 加法混合），不需要贴图。
 * 程序未加载（资源重载失败）时 {@link WreckFireFx} 直接跳过绘制，不会崩渲染线程。
 */
public final class WreckFireShaders {

    public static final ResourceLocation WRECK_FIRE = IcbmMod.id("wreck_fire");

    private static volatile ShaderInstance fireShader;
    private static boolean loggedLoaded;

    public static void register() {
        CoreShaderRegistrationCallback.EVENT.register(context -> {
            try {
                context.register(WRECK_FIRE, DefaultVertexFormat.NEW_ENTITY, shader -> {
                    fireShader = shader;
                    if (!loggedLoaded) {
                        loggedLoaded = true;
                        IcbmMod.LOGGER.info("[WreckFire] wreck_fire core shader loaded");
                    }
                });
            } catch (Throwable t) {
                IcbmMod.LOGGER.error("[WreckFire] wreck_fire shader registration failed", t);
            }
        });
    }

    @Nullable
    public static ShaderInstance fireShader() {
        return fireShader;
    }

    private WreckFireShaders() {
    }
}
