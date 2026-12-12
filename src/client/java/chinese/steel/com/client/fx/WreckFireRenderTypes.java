package chinese.steel.com.client.fx;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;

/**
 * 残骸火焰的渲染类型：自研 {@code wreck_fire} 程序 + <b>加法混合</b>。
 *
 * <ul>
 *   <li>加法混合（{@link #LIGHTNING_TRANSPARENCY}，SRC_ALPHA / ONE）：
 *       多团火焰叠加时自然变亮，不需要排序；</li>
 *   <li>只写颜色、不写深度：火焰之间不会互相遮挡成硬边；深度测试保持开启，
 *       机体/地形会正确挡住火焰；</li>
 *   <li>双面：billboard 从任意方向可见；</li>
 *   <li>NO_LIGHTMAP / NO_OVERLAY：火焰是自发光，不随光照图变暗/染色。</li>
 * </ul>
 */
public final class WreckFireRenderTypes extends RenderType {

    public static final RenderType FIRE = RenderType.create(
            "chinas_wreck_fire",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            4096,
            false,
            false,
            CompositeState.builder()
                    .setShaderState(new ShaderStateShard(WreckFireShaders::fireShader))
                    .setTransparencyState(LIGHTNING_TRANSPARENCY)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setLightmapState(NO_LIGHTMAP)
                    .setOverlayState(NO_OVERLAY)
                    .createCompositeState(false));

    private WreckFireRenderTypes() {
        super("chinas_wreck_fire_types", DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS, 256, false, false, () -> {
                }, () -> {
                });
    }
}
