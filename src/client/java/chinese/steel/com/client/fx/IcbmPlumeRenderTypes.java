package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/**
 * 洲际导弹尾羽的渲染类型（四条批次：火焰/烟 × 自研/兼容）。
 *
 * <ul>
 *   <li><b>FIRE</b>：加色混合（1.20.1 没有 ADDITION_TRANSPARENCY，用原版闪电同款
 *       {@link #LIGHTNING_TRANSPARENCY}），只写颜色不写深度 —— 双层锥壳与沿轴
 *       排列的火焰片元必须互相叠亮，而不是互相切出条纹；</li>
 *   <li><b>SMOKE</b>：普通半透明混合，同样不写深度 —— 浓烟是遮蔽体，但不能
 *       让前排烟团把它后面的整条烟柱从深度缓冲上抹掉；</li>
 *   <li><b>COMPAT</b>：光影包启用 / 程序未加载时回退到原版发光半透明实体程序，
 *       换用<b>颜色贴图</b>（白色软盘），因为原版程序做的是
 *       {@code texture.rgb × vertexColor}，直接采样数据贴图会把噪声通道当颜色用。</li>
 * </ul>
 *
 * <p>四条批次都用 {@link DefaultVertexFormat#NEW_ENTITY}，因此同一份顶点写入逻辑
 * 可以在自研/兼容之间复用；兼容路径用
 * {@link #RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER} + {@code NO_LIGHTMAP} +
 * {@code NO_OVERLAY}，完全不采样光照图，任何光影包下都不会被染红/压暗。
 */
public final class IcbmPlumeRenderTypes extends RenderType {

    /** 自研程序的数据贴图：R/G/B 三频 fbm + A 软圆盘（tools/gen_icbm_plume_texture.py）。 */
    public static final ResourceLocation TEXTURE =
            IcbmMod.id("textures/entity/icbm_plume.png");

    /** 兼容路径的颜色贴图：中性灰白软圆盘，色相由顶点色提供。 */
    public static final ResourceLocation TEXTURE_COMPAT =
            IcbmMod.id("textures/entity/icbm_plume_compat.png");

    /** NEW_ENTITY 顶点约 36 字节；4 发齐射 × ~600 quad ≈ 9600 顶点，预留 1 MiB。 */
    private static final int BUFFER = 1048576;

    public static final RenderType FIRE_CUSTOM = RenderType.create(
            "chinese_steel_icbm_plume_fire",
            DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, BUFFER,
            false, false,
            CompositeState.builder()
                    .setShaderState(new ShaderStateShard(IcbmPlumeShaders::plumeShader))
                    .setTextureState(new TextureStateShard(TEXTURE, true, false))
                    .setTransparencyState(LIGHTNING_TRANSPARENCY)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .createCompositeState(false));

    public static final RenderType SMOKE_CUSTOM = RenderType.create(
            "chinese_steel_icbm_plume_smoke",
            DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, BUFFER,
            false, false,
            CompositeState.builder()
                    .setShaderState(new ShaderStateShard(IcbmPlumeShaders::plumeShader))
                    .setTextureState(new TextureStateShard(TEXTURE, true, false))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .createCompositeState(false));

    public static final RenderType FIRE_COMPAT = RenderType.create(
            "chinese_steel_icbm_plume_fire_compat",
            DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, BUFFER,
            false, false,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER)
                    .setTextureState(new TextureStateShard(TEXTURE_COMPAT, true, true))
                    .setTransparencyState(LIGHTNING_TRANSPARENCY)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setLightmapState(NO_LIGHTMAP)
                    // 完全不采样光照图/overlay：自发光只由贴图 × 顶点色决定，
                    // 任何光影包下都不会被光照图暖橙区染红或被压暗。
                    .setOverlayState(NO_OVERLAY)
                    .createCompositeState(false));

    public static final RenderType SMOKE_COMPAT = RenderType.create(
            "chinese_steel_icbm_plume_smoke_compat",
            DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, BUFFER,
            false, false,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER)
                    .setTextureState(new TextureStateShard(TEXTURE_COMPAT, true, true))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setLightmapState(NO_LIGHTMAP)
                    // 同 FIRE_COMPAT：不采光照图/overlay，烟色只由顶点色控制。
                    .setOverlayState(NO_OVERLAY)
                    .createCompositeState(false));

    /** 当前帧是否必须走原版兼容路径（逐帧判断：玩家可在游戏内开关光影）。 */
    public static boolean compatActive() {
        return IcbmShaderCompat.compat("plume", IcbmPlumeShaders.plumeShader() != null);
    }

    public static RenderType fire() {
        return compatActive() ? FIRE_COMPAT : FIRE_CUSTOM;
    }

    public static RenderType smoke() {
        return compatActive() ? SMOKE_COMPAT : SMOKE_CUSTOM;
    }

    private IcbmPlumeRenderTypes() {
        super("chinese_steel_icbm_plume_types", DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS, 256, false, false, () -> {
                }, () -> {
                });
    }
}
