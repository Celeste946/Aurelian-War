package chinese.steel.com.client.hud;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * J-20 小地图的圆形雷达盘着色器（核心程序，GUI 空间）。
 *
 * <p>程序资源：
 * <pre>
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/j20_minimap.json
 *   .../j20_minimap.vsh   （POSITION_COLOR_TEX，标准 GUI 投影）
 *   .../j20_minimap.fsh   （圆盘遮罩 + 雷达扫掠 + 距离环 + 暗角，全在 UV 里算）
 * </pre>
 *
 * <p><b>为什么用着色器而不是贴图遮罩</b>：圆形遮罩若靠预烘焙 alpha，
 * 边缘会随 HUD 缩放变成硬锯齿；放在片元里按 {@code |uv−0.5|} 算，
 * 任意尺寸都是 1.5 texel 的软边，扫掠带/距离环也无需额外几何。
 *
 * <p>顶点格式用 {@link DefaultVertexFormat#POSITION_COLOR_TEX}（Position/Color/UV0），
 * 与 GUI 的 {@code RenderType.guiTextured} 同源，因此可以直接在
 * {@code HudRenderCallback} 里用 {@code BufferUploader} 立即绘制。
 *
 * <p>光影（Iris/OptiFine）启用时走 {@link chinese.steel.com.client.fx.IcbmShaderCompat}
 * 判定，退回「贴图自带圆形 alpha + 原版 blit」的兼容路径 —— 仍然是圆的，
 * 只是少了扫掠带（见 {@link J20Minimap#render}）。
 */
public final class J20MinimapShaders {

    public static final ResourceLocation MINIMAP = IcbmMod.id("j20_minimap");

    private static volatile ShaderInstance minimapShader;
    private static boolean logged;

    public static void register() {
        CoreShaderRegistrationCallback.EVENT.register(context -> {
            try {
                context.register(MINIMAP, DefaultVertexFormat.POSITION_COLOR_TEX, shader -> {
                    minimapShader = shader;
                    if (!logged) {
                        logged = true;
                        IcbmMod.LOGGER.info("[J20Minimap] j20_minimap core shader loaded");
                    }
                });
            } catch (Throwable t) {
                IcbmMod.LOGGER.error("[J20Minimap] j20_minimap shader registration failed", t);
            }
        });
    }

    @Nullable
    public static ShaderInstance minimapShader() {
        return minimapShader;
    }

    private J20MinimapShaders() {
    }
}
