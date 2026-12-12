package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * 洲际导弹尾羽的自研核心着色器注册（与 {@link ExhaustShaders} 同一套路）。
 *
 * <p>程序资源：
 * <pre>
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/icbm_plume.json
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/icbm_plume.vsh/.fsh
 * </pre>
 *
 * <p>顶点格式固定 {@link DefaultVertexFormat#NEW_ENTITY}（火焰锥壳与烟团
 * billboard 共用一份几何管线）。资源重载会重新回调并替换实例；
 * 光影包启用时 {@link IcbmPlumeRenderTypes} 自动切到原版发光实体兼容路径。
 */
public final class IcbmPlumeShaders {

    public static final ResourceLocation PLUME = IcbmMod.id("icbm_plume");

    private static volatile ShaderInstance plumeShader;
    private static boolean loggedLoaded;

    public static void register() {
        CoreShaderRegistrationCallback.EVENT.register(context -> {
            try {
                context.register(PLUME, DefaultVertexFormat.NEW_ENTITY, shader -> {
                    plumeShader = shader;
                    if (!loggedLoaded) {
                        loggedLoaded = true;
                        IcbmMod.LOGGER.info("[IcbmPlume] icbm_plume core shader loaded");
                    }
                });
            } catch (Throwable t) {
                IcbmMod.LOGGER.error("[IcbmPlume] icbm_plume shader registration failed", t);
            }
        });
    }

    @Nullable
    public static ShaderInstance plumeShader() {
        return plumeShader;
    }

    private IcbmPlumeShaders() {
    }
}
