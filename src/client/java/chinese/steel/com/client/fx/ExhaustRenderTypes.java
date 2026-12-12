package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/**
 * <b>尾烟（云团粒子）的渲染类型</b> —— 每种几何两套：无光影走 vanilla emissive，
 * 光影走自研直绘程序。
 *
 * <h2>⭐ 为什么光影下改用「管线后直绘」而不是「写深度」（2026-11-22 色偏的根因）</h2>
 * 旧方案（BEFORE_ENTITIES + emissive + 按浓度写深度）治好了「被体积云/雾吃掉」，
 * 但治不了<b>色偏</b>：几何进 G-Buffer 后，每个光影包自己的 composite/final 链都会对它
 * 做 tonemap / 颜色分级 / bloom —— BSL、Complementary、SEUS 曲线各不相同，
 * 「同一份顶点色」在不同光影下颜色完全不同，永远无法与无光影对齐。
 *
 * <p>新方案：<b>Iris 管线跑完之后再画</b>。Iris 1.6.x {@code MixinLevelRenderer} 的
 * {@code iris$endLevelRender}（finalizeLevelRendering，即 composite→final 全链）
 * 官方注释明确保证在所有 {@code @At("RETURN")} 注入的 mod 之前执行
 * （"Inject a bit early so that we can end our rendering before mods like
 * VoxelMap (which inject at RETURN)"）；而 Fabric {@code WorldRenderEvents.END}
 * 恰好注入在 {@code renderLevel} 的 RETURN。在那里用 <b>Iris 不认识的自研程序</b>
 * {@link ExhaustShaders} 绘制，几何直接进主 framebuffer：不进 G-Buffer、不吃
 * tonemap/bloom/颜色分级、不被体积云与空气雾覆盖 —— 任何光影包下都与无光影
 * 100% 同色同形。
 *
 * <h2>两套类型的对应关系</h2>
 * <ul>
 *   <li>{@link #PUFF}：vanilla emissive 程序，只在无光影（AFTER_TRANSLUCENT
 *       阶段）使用 —— 无光影视觉基线；</li>
 *   <li>{@link #POST_PUFF}：自研 {@code chbs_exhaust} 程序（逐行复刻 vanilla
 *       emissive 的 mix_light + 雾淡出输出链），只在光影（END 阶段）使用。</li>
 * </ul>
 * 顶点数据完全同一份（NEW_ENTITY 满写 6 元素），两个程序输出等价 ⇒
 * 有/无光影视觉一致。烟团恒不写深度（与尾焰几何重叠，写深度会切尾焰）。
 *
 * <h2>贴图</h2>
 * {@link #SMOKE_TEXTURE} 是 18 帧烟雾云团图集（6×3，每帧 16×16，四周 2px
 * 透明留白防止线性过滤串帧）—— 逐帧 UV 由 {@link J20ExhaustFx} 按烟团年龄选取，
 * 复刻「永无止境」{@code changing_cloud} 的翻涌动画。
 */
public final class ExhaustRenderTypes extends RenderType {

    /** 18 帧烟雾云团图集（6×3，帧 16×16，留白 2px）。 */
    public static final ResourceLocation SMOKE_TEXTURE =
            IcbmMod.id("textures/entity/exhaust_smoke.png");

    /** 尾烟云团（无光影）：vanilla emissive，恒定只写颜色（与尾焰几何重叠，写深度会切尾焰）。 */
    public static final RenderType PUFF = puff(
            "chbs_exhaust_puff", RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER);
    /** 尾烟云团（光影）：自研程序直绘，同样不写深度。 */
    public static final RenderType POST_PUFF = puff(
            "chbs_exhaust_post_puff", new ShaderStateShard(ExhaustShaders::exhaustShader));

    /**
     * 当前帧的尾烟云团类型（逐帧判断，支持游戏内开关光影）。
     *
     * <p>⚠️ 判定必须与 {@link J20ExhaustFx} 的阶段选择（END / AFTER_TRANSLUCENT）
     * <b>共用本方法这一个谓词</b> —— 一旦两边依据不同就会出现「类型是直绘、
     * 阶段却进了 Iris 管线」或「阶段是直绘、shader 却没加载」的错位（后者
     * ShaderStateShard 拿到 null 程序直接崩渲染线程）。
     *
     * <p>自研程序未加载（注册失败 / 资源重载中间态）时回退 vanilla emissive
     * （AFTER_TRANSLUCENT，进 Iris 管线被 tonemap —— 等价旧 COMPAT 行为，
     * 至少不消失、无光影下完全正常）。
     */
    public static RenderType puff() {
        return postPathActive() ? POST_PUFF : PUFF;
    }

    /**
     * 光影直绘路径是否生效：光影启用（或强制 compat 调试）且自研程序已加载。
     * 阶段选择与类型选择都必须读本方法，禁止各自重新判定。
     */
    public static boolean postPathActive() {
        return ExhaustShaders.exhaustShader() != null
                && IcbmShaderCompat.compat("smoke", true);
    }

    private static RenderType puff(String name, ShaderStateShard shader) {
        return RenderType.create(
                name,
                DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS,
                2048,
                true,
                true,
                CompositeState.builder()
                        .setShaderState(shader)
                        .setTextureState(new TextureStateShard(SMOKE_TEXTURE, true, false))
                        .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                        .setWriteMaskState(COLOR_WRITE)
                        .setCullState(NO_CULL)
                        .setLightmapState(NO_LIGHTMAP)
                        .setOverlayState(NO_OVERLAY)
                        .setDepthTestState(LEQUAL_DEPTH_TEST)
                        .createCompositeState(false));
    }

    private ExhaustRenderTypes() {
        super("chbs_exhaust_types", DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS, 256, false, true, () -> {
                }, () -> {
                });
    }
}
