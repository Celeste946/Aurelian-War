package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * <b>尾烟「光影后直绘层」的自研核心着色器</b>（与 {@link J20TrailShaders} 同一套路）。
 *
 * <h2>⭐ 为什么尾烟在光影下要走自研程序 + 渲染最末段（2026-11-22 色偏的根因）</h2>
 * 旧方案让烟带走 {@code rendertype_entity_translucent_emissive}（Iris 必接管的
 * 原版程序）：几何进 G-Buffer 后，<b>每个光影包自己的 composite/final 链都会对它
 * 做 tonemap / 颜色分级 / bloom / 雾</b> —— BSL、Complementary、SEUS 的曲线各不相同，
 * 于是「同一份顶点色」在不同光影下呈现完全不同的颜色，永远无法与无光影对齐。
 *
 * <p>唯一能做到「100% 不被光影影响」的位置在 <b>Iris 管线之后</b>：
 * Iris 1.6.x 的 {@code MixinLevelRenderer#iris$endLevelRender} 注释明确写着
 * 「Inject a bit early so that we can end our rendering before mods like VoxelMap
 * (which inject at RETURN)」—— 即 {@code finalizeLevelRendering()}（composite→final
 * 全链）保证在所有 {@code @At("RETURN")} 注入的 mod 之前跑完。而 Fabric 的
 * {@code WorldRenderEvents.END} 恰好注入在 {@code renderLevel} 的 RETURN，
 * 在这里用<b>Iris 不认识的自研程序</b>绘制，几何直接进主 framebuffer：
 * 不进 G-Buffer、不吃 tonemap/bloom/颜色分级、不被体积云与空气雾覆盖。
 *
 * <p>本程序逐行复刻 vanilla {@code rendertype_entity_translucent_emissive} 的
 * 输出链（方向光混合 {@code minecraft_mix_light} + 距离雾淡出
 * {@code linear_fog_fade} + alpha 阈值 discard），保证与无光影路径
 * 同一份数据画出同一个颜色 —— 见
 * {@code shaders/core/chbs_exhaust.vsh / .fsh}。
 *
 * <p>程序资源：
 * <pre>
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/chbs_exhaust.json
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/chbs_exhaust.vsh / .fsh
 * </pre>
 *
 * <p>顶点格式必须与 {@link ExhaustRenderTypes#POST_PUFF} 一致
 * （{@code NEW_ENTITY}：Position/Color/UV0/UV1/UV2/Normal）；资源重载会重新
 * 回调并替换实例。注册失败 / 程序未加载时 {@link ExhaustRenderTypes#puff()}
 * 自动回退 vanilla emissive（等价旧行为：光影下会被 tonemap 改色，但不消失）。
 */
public final class ExhaustShaders {

    public static final ResourceLocation EXHAUST = IcbmMod.id("chbs_exhaust");

    private static volatile ShaderInstance exhaustShader;
    private static boolean loggedLoaded;

    public static void register() {
        CoreShaderRegistrationCallback.EVENT.register(context -> {
            try {
                context.register(EXHAUST, DefaultVertexFormat.NEW_ENTITY, shader -> {
                    exhaustShader = shader;
                    if (!loggedLoaded) {
                        loggedLoaded = true;
                        IcbmMod.LOGGER.info("[Exhaust] chbs_exhaust core shader loaded");
                    }
                });
            } catch (Throwable t) {
                IcbmMod.LOGGER.error("[Exhaust] chbs_exhaust shader registration failed", t);
            }
        });
    }

    @Nullable
    public static ShaderInstance exhaustShader() {
        return exhaustShader;
    }

    private ExhaustShaders() {
    }
}
