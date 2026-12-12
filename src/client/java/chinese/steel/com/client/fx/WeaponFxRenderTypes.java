package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/**
 * <b>武器特效（弹着 / 爆炸 / 炮口焰）的渲染类型</b> —— 两个批次：
 *
 * <ul>
 *   <li>{@link #GLOW}：<b>加色</b>（{@code LIGHTNING_TRANSPARENCY}）+ 只写颜色 + 双面 +
 *       {@code NO_LIGHTMAP}。用于火球核心、闪光、火花 —— 叠加越多次越亮，天然形成 bloom，
 *       且颜色只由贴图 × 顶点色决定，任何光影包下都不会被光照图染色；</li>
 *   <li>{@link #SMOKE}：<b>alpha</b> + <b>写深度</b>（{@code COLOR_DEPTH_WRITE}）+
 *       按上传排序。用于尘土环、上升烟团。</li>
 * </ul>
 *
 * <h2>为什么烟要写深度</h2>
 * Iris 的 {@code beginTranslucents()} 会 {@code copyPreTranslucentDepth()}，composite 的
 * 体积云/空气雾按深度重建距离 —— 只写颜色的几何会被当成无限远，整片被雾/云覆盖。
 * 爆炸烟团 alpha 足够高（≥0.4），写深度不会像隐形烟带那样在云层上挖洞。
 *
 * <h2>为什么火不写深度</h2>
 * 火球与烟团几何重叠，写深度会形成硬边把火球切掉；加色层后画且不写深度即可。
 *
 * <h2>贴图</h2>
 * {@link #GLOW_TEXTURE} 是径向白热光晕（RGB 全白，色相由顶点色控制）；
 * {@link #SMOKE_TEXTURE} 是 18 帧烟雾云团图集（6×3，每帧 16×16，四周 2px 留白防串帧），
 * 逐帧 UV 由 {@link FxParticles} 按粒子年龄选取 —— 与 {@code J20ExhaustFx} 同一份图集与同一套 UV 公式。
 *
 * <p>⛔ {@code NEW_ENTITY} 必须写全
 * {@code Position → Color → UV0 → UV1(overlay) → UV2(light) → Normal}，漏写运行期报
 * {@code Not filled all elements}（编译期看不出来）。
 */
public final class WeaponFxRenderTypes extends RenderType {

    /** 径向白热光晕（RGB 全白，色相由顶点色控制）。 */
    public static final ResourceLocation GLOW_TEXTURE =
            IcbmMod.id("textures/entity/flare_glow.png");
    /** 18 帧烟雾云团图集（6×3，帧 16×16，留白 2px）。 */
    public static final ResourceLocation SMOKE_TEXTURE =
            IcbmMod.id("textures/entity/exhaust_smoke.png");

    /** 加色发光层：火球 / 闪光 / 火花。恒不写深度。 */
    public static final RenderType GLOW = RenderType.create(
            "chbs_weapon_fx_glow",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            2048,
            false,
            false,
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

    /** 半透明烟尘层：尘土环 / 上升烟团。写深度（见类注释）。 */
    public static final RenderType SMOKE = RenderType.create(
            "chbs_weapon_fx_smoke",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            4096,
            false,
            true,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER)
                    .setTextureState(new TextureStateShard(SMOKE_TEXTURE, true, false))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setWriteMaskState(COLOR_DEPTH_WRITE)
                    .setCullState(NO_CULL)
                    .setLightmapState(NO_LIGHTMAP)
                    .setOverlayState(NO_OVERLAY)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .createCompositeState(false));

    /**
     * 焦痕贴花层：贴地/贴面的黑色软斑。
     *
     * <p>用 {@link #GLOW_TEXTURE}（径向 alpha 衰减）+ 黑色顶点色 + alpha 混合，
     * 不需要额外贴图。{@code POLYGON_OFFSET_LAYERING} + 沿法线外推 0.015 格防 z-fighting；
     * 不写深度（贴花只压暗表面，不参与后续半透明的距离重建）。
     */
    public static final RenderType DECAL = RenderType.create(
            "chbs_weapon_fx_decal",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            1024,
            false,
            false,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER)
                    .setTextureState(new TextureStateShard(GLOW_TEXTURE, true, false))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setLightmapState(NO_LIGHTMAP)
                    .setOverlayState(NO_OVERLAY)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setLayeringState(POLYGON_OFFSET_LAYERING)
                    .createCompositeState(false));

    private WeaponFxRenderTypes() {
        super("chbs_weapon_fx_types", DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS, 256, false, true, () -> {
                }, () -> {
                });
    }
}
