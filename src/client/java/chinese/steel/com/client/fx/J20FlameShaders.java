package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * J-20 尾焰的自研核心着色器注册（与 {@link NukeCloudShaders} 同一套路）。
 *
 * <p>程序资源：
 * <pre>
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/j20_flame.json
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/j20_flame.vsh/.fsh
 * </pre>
 *
 * <p>资源重载会重新回调并替换实例；渲染侧每帧通过 {@link #flameShader()} 读取。
 * 光影包启用时 {@link J20FlameRenderTypes#active()} 走原版发光实体兼容路径。
 */
public final class J20FlameShaders {

    public static final ResourceLocation FLAME = IcbmMod.id("j20_flame");

    private static volatile ShaderInstance flameShader;
    private static boolean loggedLoaded;

    public static void register() {
        CoreShaderRegistrationCallback.EVENT.register(context -> {
            try {
                context.register(FLAME, DefaultVertexFormat.NEW_ENTITY, shader -> {
                    flameShader = shader;
                    if (!loggedLoaded) {
                        loggedLoaded = true;
                        IcbmMod.LOGGER.info("[J20Flame] j20_flame core shader loaded");
                    }
                });
            } catch (Throwable t) {
                IcbmMod.LOGGER.error("[J20Flame] j20_flame shader registration failed", t);
            }
        });
    }

    @Nullable
    public static ShaderInstance flameShader() {
        return flameShader;
    }

    private J20FlameShaders() {
    }
}
