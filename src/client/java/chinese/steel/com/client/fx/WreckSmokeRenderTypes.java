package chinese.steel.com.client.fx;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderType;

/**
 * 残骸烟柱的渲染类型：自研 {@code wreck_smoke} 程序 + <b>普通 alpha 混合</b>。
 *
 * <ul>
 *   <li>alpha 混合（{@link #TRANSLUCENT_TRANSPARENCY}）：烟是遮挡介质，
 *       用加法会把黑烟变成亮雾；</li>
 *   <li>只写颜色、不写深度：烟团之间柔和过渡，不会互相切出硬边；
 *       深度测试保持开启，机体/地形正确遮挡烟；</li>
 *   <li>双面 + NO_LIGHTMAP / NO_OVERLAY：烟不随光照图变暗（否则夜里整片消失）。</li>
 * </ul>
 */
public final class WreckSmokeRenderTypes extends RenderType {

    public static final RenderType SMOKE = RenderType.create(
            "chinas_wreck_smoke",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            4096,
            false,
            false,
            CompositeState.builder()
                    .setShaderState(new ShaderStateShard(WreckSmokeShaders::smokeShader))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setLightmapState(NO_LIGHTMAP)
                    .setOverlayState(NO_OVERLAY)
                    .createCompositeState(false));

    private WreckSmokeRenderTypes() {
        super("chinas_wreck_smoke_types", DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS, 256, false, false, () -> {
                }, () -> {
                });
    }
}
