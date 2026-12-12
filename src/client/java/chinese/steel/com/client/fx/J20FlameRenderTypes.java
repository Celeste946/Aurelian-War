package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/**
 * J-20 / F-14 尾焰的渲染类型 —— 复刻「永无止境」(ywzj_vehicle) 的
 * {@code afterburner_flame} 贴图模型。
 *
 * <p>ywzj 用 {@code RenderType.entityTranslucent(texture)} 画「8 片纵向火焰叶 +
 * 喷口涡轮盘」，靠贴图里的橙色横向条纹与 alpha 渐变表现火焰。本模组用同一条
 * 半透明管线（{@code RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER}）：
 * 贴图原色 × 顶点色，{@code NO_LIGHTMAP} 全亮，双面、不写深度 —— 8 片叶
 * 互相叠加而不是互相遮挡，火焰叠叶处自然更亮。
 *
 * <h2>阶段选择</h2>
 * {@link #earlyPhase()} 决定在 {@code BEFORE_ENTITIES}（光影启用）还是
 * {@code AFTER_TRANSLUCENT}（无光影）绘制：光影包的云层/高空天空在实体之后
 * 才写深度，画晚会被深度硬裁成截断，所以光影下必须提前到实体之前。
 * 判定用 {@link IcbmShaderCompat#compat(String, boolean)}，与阶段选择同源。
 */
public final class J20FlameRenderTypes extends RenderType {

    /** 永无止境的尾焰贴图：左上涡轮盘 + 下方纵向火焰条（256×256）。 */
    public static final ResourceLocation TEXTURE =
            IcbmMod.id("textures/entity/afterburner_flame.png");

    /**
     * 尾焰主体：半透明 alpha 混合、双面、只写颜色不写深度。
     *
     * <p>不写深度是因为 8 片火焰叶在视线方向上互相穿插；写深度会让靠前的叶
     * 遮住靠后的叶，火焰变成一块块硬边板。不写深度时它们按绘制顺序叠加，
     * 配合贴图本身的低 alpha 条纹得到 ywzj 的翻腾观感。
     */
    public static final RenderType FLAME = RenderType.create(
            "chinese_steel_afterburner_flame",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            4096,
            false,
            false,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER)
                    .setTextureState(new TextureStateShard(TEXTURE, true, false))
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    // 全亮：贴图自带火焰颜色，不采样光照图/不按世界光变暗。
                    .setLightmapState(NO_LIGHTMAP)
                    .setOverlayState(NO_OVERLAY)
                    .createCompositeState(false));

    /** 当前帧应使用的渲染类型（只有一种，保留方法便于后续换管线）。 */
    public static RenderType active() {
        return FLAME;
    }

    /**
     * 是否必须提前到 {@code BEFORE_ENTITIES} 阶段绘制（光影启用时）。
     *
     * <p>⛔ 这个判定同时决定<b>用哪个阶段</b>和渲染时序，{@link J20FlameFx}
     * 的分流必须读同一个结果 —— 否则光影下尾焰会被云层深度裁断。
     */
    public static boolean earlyPhase() {
        return IcbmShaderCompat.compat("j20flame", true);
    }

    private J20FlameRenderTypes() {
        super("chinese_steel_afterburner_flame_types", DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS, 256, false, false, () -> {
                }, () -> {
                });
    }
}
