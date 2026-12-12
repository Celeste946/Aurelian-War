package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * 核爆蘑菇云的自研核心着色器注册。
 *
 * <p>程序资源：
 * <pre>
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/nuke_cloud.json
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/nuke_cloud.vsh/.fsh
 * </pre>
 *
 * <p>资源重载会重新回调并替换实例；渲染侧每帧通过 {@link #cloudShader()} 读取。
 * 光影包启用时 {@link NukeCloudRenderTypes#active()} 不会走这个程序。
 */
public final class NukeCloudShaders {

    public static final ResourceLocation CLOUD = IcbmMod.id("nuke_cloud");

    private static volatile ShaderInstance cloudShader;
    private static boolean loggedLoaded;

    public static void register() {
        CoreShaderRegistrationCallback.EVENT.register(context -> {
            try {
                context.register(CLOUD, DefaultVertexFormat.NEW_ENTITY, shader -> {
                    cloudShader = shader;
                    if (!loggedLoaded) {
                        loggedLoaded = true;
                        IcbmMod.LOGGER.info("[NukeCloud] nuke_cloud core shader loaded");
                    }
                });
            } catch (Throwable t) {
                IcbmMod.LOGGER.error("[NukeCloud] nuke_cloud shader registration failed", t);
            }
        });
    }

    @Nullable
    public static ShaderInstance cloudShader() {
        return cloudShader;
    }

    private NukeCloudShaders() {
    }
}
