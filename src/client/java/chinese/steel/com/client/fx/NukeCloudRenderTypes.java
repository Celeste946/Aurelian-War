package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/**
 * 核爆蘑菇云的渲染类型。
 *
 * <ul>
 *   <li><b>CUSTOM</b>：自研 {@code nuke_cloud} 程序，片元做 fbm 湍流侵蚀 + 白热核心；</li>
 *   <li><b>COMPAT</b>：光影包启用 / 自研程序未加载时，回退到原版发光半透明实体程序。</li>
 * </ul>
 *
 * <p>两者共用 {@link DefaultVertexFormat#NEW_ENTITY} 与同一份几何：
 * 位置/颜色/UV，UV2 携带 {@code seed | heat<<8, age} 给自研片元着色器；
 * 原版程序忽略 UV2，因此兼容路径不需要重复写一套顶点。
 *
 * <p><b>深度</b>：使用 {@code COLOR_DEPTH_WRITE}。光影包的体积云在 composite 阶段
 * 依赖深度缓冲判断遮挡；只写颜色不写深度会让蘑菇云被云海"透明化"。
 * 烟团按距离排序（affectsSorting=true），所以写深度不会出现大面积的错误自遮挡。
 */
public final class NukeCloudRenderTypes extends RenderType {

    /** 软烟团贴图（512×512 RGBA，灰度密度 + alpha）。 */
    public static final ResourceLocation TEXTURE =
            IcbmMod.id("textures/entity/nuke_cloud.png");

    public static final RenderType CUSTOM = RenderType.create(
            "chinese_steel_nuke_cloud",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            1048576,
            true,
            true,
            CompositeState.builder()
                    .setShaderState(new ShaderStateShard(NukeCloudShaders::cloudShader))
                    .setTextureState(new TextureStateShard(TEXTURE, true, false))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setWriteMaskState(COLOR_DEPTH_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setOverlayState(OVERLAY)
                    .createCompositeState(false));

    public static final RenderType COMPAT = RenderType.create(
            "chinese_steel_nuke_cloud_compat",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            1048576,
            true,
            true,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER)
                    .setTextureState(new TextureStateShard(TEXTURE, true, false))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setWriteMaskState(COLOR_DEPTH_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setLightmapState(LIGHTMAP)
                    .setOverlayState(OVERLAY)
                    .createCompositeState(false));

    /** 当前帧是否必须走原版渲染层（逐帧判断，支持游戏内切换光影）。 */
    public static boolean compatActive() {
        return IcbmShaderCompat.compat("nukefx", NukeCloudShaders.cloudShader() != null);
    }

    /** 当前帧应使用的渲染类型。 */
    public static RenderType active() {
        return compatActive() ? COMPAT : CUSTOM;
    }

    private NukeCloudRenderTypes() {
        super("chinese_steel_nuke_cloud_types", DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS, 256, false, false, () -> {
                }, () -> {
                });
    }
}
