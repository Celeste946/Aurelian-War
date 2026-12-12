package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * 机翼翼尖气流线的自研核心着色器注册（与 {@link ExhaustShaders} 同一套路）。
 *
 * <p>程序资源：
 * <pre>
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/j20_trail.json
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/j20_trail.vsh / .fsh
 * </pre>
 *
 * <p>顶点格式必须与 {@link J20TrailRenderTypes#CUSTOM} 一致
 * （{@code NEW_ENTITY}：Position/Color/UV0/UV1/UV2/Normal）；资源重载会重新
 * 回调并替换实例。光影包启用 / 程序未加载时由 {@link J20TrailRenderTypes#active()}
 * 回退到 Iris 必接管的 emissive 实体程序。
 */
public final class J20TrailShaders {

    public static final ResourceLocation TRAIL = IcbmMod.id("j20_trail");

    private static volatile ShaderInstance trailShader;
    private static boolean loggedLoaded;

    public static void register() {
        CoreShaderRegistrationCallback.EVENT.register(context -> {
            try {
                context.register(TRAIL, DefaultVertexFormat.NEW_ENTITY, shader -> {
                    trailShader = shader;
                    if (!loggedLoaded) {
                        loggedLoaded = true;
                        IcbmMod.LOGGER.info("[J20Trail] j20_trail core shader loaded");
                    }
                });
            } catch (Throwable t) {
                IcbmMod.LOGGER.error("[J20Trail] j20_trail shader registration failed", t);
            }
        });
    }

    @Nullable
    public static ShaderInstance trailShader() {
        return trailShader;
    }

    private J20TrailShaders() {
    }
}
