package chinese.steel.com.client.fx;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;

/**
 * <b>特效的阴影代理（C 路径）</b> —— 把简化几何送进光影包的 shadow map。
 *
 * <h2>为什么需要它</h2>
 * A/B 方案解决的是「特效不被光影影响」（进 G-Buffer、吃光照与 tonemap），
 * 但半透明特效依旧<b>不投影</b>：Iris 的阴影贴图只包含 shadow pass 里提交过的几何，
 * 而我们的特效画在 {@code WorldRenderEvents} 上，那一刻 shadow pass 早已结束。
 *
 * <h2>为什么只能从实体渲染器提交</h2>
 * Iris 1.20.1 的调用链（{@code MixinLevelRenderer}）：
 * <pre>
 *   LevelRenderer.renderLevel(...)
 *     ├─ [INVOKE renderSky 之前]  pipeline.renderShadows(...)   ← shadow pass
 *     │     └─ ShadowRenderer.renderShadows: 地形层 → 实体 → 方块实体
 *     │        → bufferSource.endBatch()  ← 缓冲区在这一刻才真正提交
 *     ├─ renderSky / renderClouds
 *     └─ … Fabric WorldRenderEvents 在这里才派发（BEFORE_ENTITIES / AFTER_TRANSLUCENT）
 * </pre>
 * 所以世界渲染回调里 {@code isRenderingShadowPass()} 恒为 false；唯一能在 shadow pass
 * 执行的用户代码是<b>实体 / 方块实体渲染器</b>。{@code ShadowRenderer} 在遍历实体后
 * 主动 {@code endBatch()}，所以实体渲染器里用 {@code MultiBufferSource} 缓冲的几何
 * 会被一起提交进阴影贴图 —— 这就是本类的立足点。
 *
 * <h2>渲染类型</h2>
 * 用 {@code entity_solid} 程序 + {@code NO_TRANSPARENCY} + {@code COLOR_DEPTH_WRITE}：
 * Iris 在 shadow pass 会把它映射到阴影程序，只写深度。⛔ 不能复用特效自己的
 * 加法/半透明类型 —— 那样写进深度图的会是「整块 quad 的深度」，投影变成方块。
 * 采样贴图只用于满足程序绑定，阴影阶段不读颜色，因此直接借用尾焰兼容贴图。
 *
 * <h2>覆盖范围（诚实边界）</h2>
 * 只有<b>挂在实体上的特效</b>能走这条路：机尾加力羽流（J-20 / F-14）。
 * 纯世界空间的 {@link NukeCloudFx}（无实体锚点）与导弹烟柱在 shadow pass 里
 * 没有任何回调可挂 —— 除非 mixin Iris 内部类，代价与版本脆弱性都不划算，
 * 因此保持「不投影」并在文档中标注为已知边界。
 */
public final class EffectShadowProxy extends RenderType {

    /** 阴影程序不读颜色，只要满足采样器绑定即可（借用尾焰贴图）。 */
    private static final ResourceLocation SAMPLER = J20FlameRenderTypes.TEXTURE;

    private static final int SEGS = 8;
    private static final int RINGS = 3;

    public static final RenderType TYPE = RenderType.create(
            "chbs_fx_shadow_proxy",
            DefaultVertexFormat.NEW_ENTITY,
            VertexFormat.Mode.QUADS,
            512,
            false,
            false,
            CompositeState.builder()
                    .setShaderState(RENDERTYPE_ENTITY_SOLID_SHADER)
                    .setTextureState(new TextureStateShard(SAMPLER, false, false))
                    .setTransparencyState(NO_TRANSPARENCY)
                    .setWriteMaskState(COLOR_DEPTH_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setLightmapState(NO_LIGHTMAP)
                    .setOverlayState(NO_OVERLAY)
                    .createCompositeState(false));

    /**
     * 沿当前 pose 空间的 <b>+Z</b> 发一根锥壳（喷口在 {@code z}，向 +Z 收尖）。
     *
     * <p>调用方必须保证 pose 已处于机体模型空间（已应用姿态四元数，未做局部缩放），
     * 且只在 {@code isRenderingShadowPass()} 为真时调用 —— 本方法内部再判一次，
     * 避免误在主渲染路径留下一个额外的批次。
     *
     * @param x,y,z  喷口中心（模型空间）
     * @param radius 喷口半径
     * @param length 羽流长度
     */
    public static void cone(PoseStack pose, MultiBufferSource buffers,
                            float x, float y, float z, float radius, float length) {
        if (!IcbmShaderCompat.isRenderingShadowPass()) {
            return;
        }
        VertexConsumer vc = buffers.getBuffer(TYPE);
        Matrix4f mat = pose.last().pose();
        for (int i = 0; i < RINGS; i++) {
            float t0 = i / (float) RINGS;
            float t1 = (i + 1) / (float) RINGS;
            for (int j = 0; j < SEGS; j++) {
                float a0 = j / (float) SEGS;
                float a1 = (j + 1) / (float) SEGS;
                vertex(vc, mat, x, y, z, radius, length, t0, a0);
                vertex(vc, mat, x, y, z, radius, length, t1, a0);
                vertex(vc, mat, x, y, z, radius, length, t1, a1);
                vertex(vc, mat, x, y, z, radius, length, t0, a1);
            }
        }
    }

    /** 锥壳顶点：{@code t}=轴向 0..1，{@code a}=周向角 0..1。元素顺序严格按 NEW_ENTITY。 */
    private static void vertex(VertexConsumer vc, Matrix4f mat,
                               float x, float y, float z,
                               float radius, float length, float t, float a) {
        double ang = a * Math.PI * 2.0D;
        float ux = (float) Math.cos(ang);
        float uy = (float) Math.sin(ang);
        // 线性收尖：喷口处全半径，尾端收成一点。真实的鼓包中段对阴影没有意义 ——
        // 阴影图是深度图，轮廓只差几个像素，收尖可以避免尾端出现一块方形截断。
        float r = radius * (1.0F - t);
        vc.vertex(mat, x + ux * r, y + uy * r, z + length * t)
                .color(255, 255, 255, 255)
                .uv(a, t)
                .overlayCoords(0, 0)
                .uv2(0, 0)
                .normal(ux, uy, 0.0F)
                .endVertex();
    }

    private EffectShadowProxy() {
        super("chbs_fx_shadow_proxy_types", DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS, 256, false, false, () -> {
                }, () -> {
                });
    }
}
