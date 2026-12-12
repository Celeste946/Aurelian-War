package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * 载具残骸燃烧烟柱的自研核心着色器注册（与 {@link WreckFireShaders} 同一套路）。
 *
 * <p>程序资源：
 * <pre>
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/wreck_smoke.json
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/wreck_smoke.vsh / .fsh
 * </pre>
 *
 * <p>顶点格式 {@code NEW_ENTITY}；片元完全程序化（FBM 翻滚 + 年龄色阶 + alpha 混合）。
 * 程序未加载时 {@link WreckSmokeFx} 直接跳过绘制，不会崩渲染线程。
 */
public final class WreckSmokeShaders {

    public static final ResourceLocation WRECK_SMOKE = IcbmMod.id("wreck_smoke");

    private static volatile ShaderInstance smokeShader;
    private static boolean loggedLoaded;

    public static void register() {
        CoreShaderRegistrationCallback.EVENT.register(context -> {
            try {
                context.register(WRECK_SMOKE, DefaultVertexFormat.NEW_ENTITY, shader -> {
                    smokeShader = shader;
                    if (!loggedLoaded) {
                        loggedLoaded = true;
                        IcbmMod.LOGGER.info("[WreckSmoke] wreck_smoke core shader loaded");
                    }
                });
            } catch (Throwable t) {
                IcbmMod.LOGGER.error("[WreckSmoke] wreck_smoke shader registration failed", t);
            }
        });
    }

    @Nullable
    public static ShaderInstance smokeShader() {
        return smokeShader;
    }

    private WreckSmokeShaders() {
    }
}
