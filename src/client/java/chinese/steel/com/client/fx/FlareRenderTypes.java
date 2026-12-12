package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/**
 * 热诱弹 / 尾烟 / 凝结尾迹的渲染类型（光影兼容版）。
 *
 * <ul>
 *   <li><b>GLOW</b>：加色混合（{@code LIGHTNING_TRANSPARENCY}），只写颜色不写深度、
 *       双面。用于白热核心 / 橙色外晕 / 火星 —— 叠加越多次越亮，天然形成 bloom；</li>
 *   <li><b>SMOKE</b>：普通半透明 + 按距离排序，用于体积烟团。</li>
 * </ul>
 *
 * <h2>⭐ 光影兼容：NEW_ENTITY + emissive + NO_LIGHTMAP</h2>
 * 旧实现用 {@code POSITION_COLOR_TEX} / {@code POSITION_COLOR_LIGHTMAP} 配通用
 * textured 程序，光影包会按 lmcoord 采样光照图（低天光区是暖橙色）→ 白色烟/光晕
 * 被染红。现在统一改为 {@code RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER}
 * （Iris/Oculus 必接管）+ {@code NO_LIGHTMAP}（完全不采光照图）：
 * 颜色只由贴图 × 顶点色决定，任何光影包下都不会被光照图染色。
 *
 * <p>{@code NEW_ENTITY} 必须写全
 * {@code Position → Color → UV0 → UV1(overlay) → UV2(light) → Normal}。
 * 贴图由 {@code tools/gen_flare_textures.py} 生成。
 */
public final class FlareRenderTypes extends RenderType {

    /** 径向白热光晕（RGB 全白，色相由顶点色控制）。 */
    public static final ResourceLocation GLOW_TEXTURE =
            IcbmMod.id("textures/entity/flare_glow.png");
    /** 柔和噪声烟团。 */
    public static final ResourceLocation SMOKE_TEXTURE =
            IcbmMod.id("textures/entity/flare_smoke.png");
    /** 64×1 横向柔边条带贴图（与翼尖涡迹同一张）。 */
    public static final ResourceLocation STRIP_TEXTURE =
            IcbmMod.id("textures/entity/trail_soft.png");

    public static final RenderType GLOW = RenderType.create(
            "chinas_flare_glow",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            512,
            false,
            true,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER)
                    .setTextureState(new TextureStateShard(GLOW_TEXTURE, true, false))
                    .setTransparencyState(LIGHTNING_TRANSPARENCY)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setLightmapState(NO_LIGHTMAP)
                    .setOverlayState(NO_OVERLAY)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .createCompositeState(false));

    public static final RenderType SMOKE = RenderType.create(
            "chinas_flare_smoke",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            2048,
            true,
            true,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER)
                    .setTextureState(new TextureStateShard(SMOKE_TEXTURE, true, false))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setLightmapState(NO_LIGHTMAP)
                    .setOverlayState(NO_OVERLAY)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .createCompositeState(false));

    private FlareRenderTypes() {
        super("chinas_flare_types", DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS, 256, false, true, () -> {
                }, () -> {
                });
    }
}

