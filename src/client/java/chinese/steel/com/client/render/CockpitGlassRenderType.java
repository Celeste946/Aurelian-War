package chinese.steel.com.client.render;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.Util;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

import java.util.function.Function;

/**
 * <b>座舱玻璃专用 RenderType</b>：着色/剔除与 {@code entityTranslucentCull} 完全一致，
 * 唯一区别是<b>不写深度</b>（{@code COLOR_WRITE}）。
 *
 * <h2>为什么必须去掉深度写入</h2>
 * 原版半透明实体类型（{@code entityTranslucentCull}）默认写深度。F-14 的座舱盖是
 * 双层壳：从舱内看，<b>内层玻璃是正面</b>（背面剔除剔不掉它），投影后覆盖约 53%
 * 的前向视野。它一旦写入深度，所有在它之后渲染的东西 —— <b>其它生物实体、粒子特效</b>
 * —— 都会在玻璃覆盖的屏幕区域被深度测试挡掉；而地形在实体之前渲染，于是只剩
 * 「能看到地形、看不到实体和特效」的怪现象（2026-11-15 实机反馈）。
 *
 * <p>玻璃本来就不该遮挡任何东西：改成只写颜色后，玻璃仍然照常按 {@code LEQUAL}
 * 深度测试被地形/机体挡住，但不再往深度缓冲写值，后续实体/粒子可以透过玻璃显示。
 *
 * <p>⚠️ 采样/混合参数沿用原版：不模糊、不 mipmap、半透明混合、背面剔除、
 * 光照贴图与 overlay 均开启 —— 只换写掩码，避免玻璃观感回归（发灰/发黑）。
 *
 * <p>继承 {@link RenderType} 是访问 {@code CompositeState} / {@code TextureStateShard}
 * 等 protected 嵌套类型的唯一通道（与 {@code NukeCloudRenderTypes} 同一做法）。
 */
public final class CockpitGlassRenderType extends RenderType {

    /** 按贴图缓存：RenderType 是批次缓冲区键，逐帧 new 会让批次每帧重建。 */
    private static final Function<ResourceLocation, RenderType> FACTORY =
            Util.memoize(CockpitGlassRenderType::createGlass);

    public static RenderType of(ResourceLocation texture) {
        return FACTORY.apply(texture);
    }

    private static RenderType createGlass(ResourceLocation texture) {
        return RenderType.create(
                "cockpit_glass",
                DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS,
                256,
                true,
                true,
                CompositeState.builder()
                        // 与 entityTranslucentCull 同一着色程序（含逐顶点 alpha / 光照贴图）
                        .setShaderState(new ShaderStateShard(
                                GameRenderer::getRendertypeEntityTranslucentCullShader))
                        .setTextureState(new TextureStateShard(texture, false, false))
                        .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                        .setWriteMaskState(COLOR_WRITE)
                        .setCullState(CULL)
                        .setLightmapState(LIGHTMAP)
                        .setOverlayState(OVERLAY)
                        .createCompositeState(true));
    }

    private CockpitGlassRenderType(String name, VertexFormat format, VertexFormat.Mode mode,
                                   int bufferSize, boolean affectsCrumbling, boolean sortOnUpload,
                                   Runnable setupState, Runnable clearState) {
        super(name, format, mode, bufferSize, affectsCrumbling, sortOnUpload,
                setupState, clearState);
    }
}
