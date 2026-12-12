package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/**
 * 机翼翼尖气流线的渲染类型 —— 主包 {@code F16bRenderTypes.TRAIL} 的复刻 + 光影修正。
 *
 * <ul>
 *   <li><b>CUSTOM</b>：自研 {@code j20_trail} 核心程序，{@code NEW_ENTITY}
 *       + 普通半透明混合 + 只写颜色不写深度 + 双面 + LEQUAL 深度测试。</li>
 *   <li><b>COMPAT</b>：光影包启用 / 自研程序未加载时，改用 Iris <b>必接管</b>的
 *       {@code rendertype_entity_translucent_emissive} 程序 + {@code trail_soft.png}。</li>
 * </ul>
 *
 * <h2>⭐ 为什么 compat 必须是 emissive + NEW_ENTITY + NO_LIGHTMAP</h2>
 * 2026-11-21 光影实机反馈「翼尖气流线变成红色」：光影包会按 lmcoord 采样光照图，
 * 而光照图低天光区域是暖橙色 —— 白色顶点色 × 暖橙 = 红色涡迹。
 * 即使把 UV2 写成满亮（240,240），也只是“采样到白色光照图”，仍受光影包
 * lightmap/tonemap 逻辑影响。卓越前线的做法是：
 * 改用 {@code RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER} +
 * <b>{@code NO_LIGHTMAP}</b> —— 完全不采样光照图，自发光特效只由
 * 贴图 × 顶点色决定，任何光影包下都不会被染色。
 *
 * <p>{@code NEW_ENTITY} 必须写全 6 个元素：
 * {@code Position → Color → UV0 → UV1(overlay) → UV2(light) → Normal}，
 * 缺任一元素会触发 {@code Not filled all elements of the vertex}。
 */
public final class J20TrailRenderTypes extends RenderType {

    /** 64×1 横向柔边贴图（与主包同款）。 */
    public static final ResourceLocation TRAIL_COMPAT_TEXTURE =
            IcbmMod.id("textures/entity/trail_soft.png");

    /** 自研路径：与 compat 统一 NEW_ENTITY 顶点格式，同一份顶点写入即可。 */
    public static final RenderType CUSTOM = RenderType.create(
            "chinas_j20_trail",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            65536,
            false,
            true,
            CompositeState.builder()
                    .setShaderState(new ShaderStateShard(J20TrailShaders::trailShader))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .createCompositeState(false));

    /** 光影路径：Iris 必接管的发光实体程序，NO_LIGHTMAP 彻底绕开光照图采样。 */
    public static final RenderType COMPAT = RenderType.create(
            "chinas_j20_trail_compat",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            65536,
            false,
            true,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER)
                    .setTextureState(new TextureStateShard(TRAIL_COMPAT_TEXTURE, false, false))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setLightmapState(NO_LIGHTMAP)
                    .setOverlayState(NO_OVERLAY)
                    .createCompositeState(false));

    /** 是否走兼容路径（逐帧判断，支持游戏内切换光影）。 */
    public static boolean compatActive() {
        return IcbmShaderCompat.compat("j20trail", J20TrailShaders.trailShader() != null);
    }

    public static RenderType active() {
        return compatActive() ? COMPAT : CUSTOM;
    }

    private J20TrailRenderTypes() {
        super("chinas_j20_trail_types", DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS, 256, false, true, () -> {
                }, () -> {
                });
    }
}
