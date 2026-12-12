package chinese.steel.com.client.hud;

import chinese.steel.com.IcbmMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.CoreShaderRegistrationCallback;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * <b>导弹锁定准星的自研核心着色器</b>（与 {@code J20MinimapShaders} / {@code J20FlameShaders}
 * 同一注册套路）。
 *
 * <p>⛔ <b>2026-11-29 起停止注册</b>：在 {@code HudRenderCallback} 里用本程序立即绘制
 * 与 1.20.1 世界渲染管线互扰 —— 地平线出现横贯全屏的黑色条带；关闭深度测试、复位
 * shader 供应商、光影兼容路径均无法消除。按 {@code J20MinimapShaders} 同一先例退役：
 * 类与着色器资源保留，恢复时在 {@code IcbmClient.init} 放开注册行（该处留有注释）。
 *
 * <p>程序资源：
 * <pre>
 *   assets/chinas-heavy-duty-steel-vehicles/shaders/core/lock_reticle.json
 *   .../lock_reticle.vsh   （POSITION_COLOR_TEX，标准 GUI 正交投影）
 *   .../lock_reticle.fsh   （双圆环 + 索敌计时弧，全在 UV 里算）
 * </pre>
 *
 * <h2>原设计（留档）</h2>
 * 整个准星只提交一个四边形，圆环在片元里按 UV 半径生成，fwidth 做 1px 级抗锯齿；
 * 线宽/颜色/进度全走 uniform。顶点格式 {@link DefaultVertexFormat#POSITION_COLOR_TEX}，
 * 与 GUI 的 {@code guiTextured} 同源。
 */
public final class MissileReticleShaders {

    public static final ResourceLocation RETICLE = IcbmMod.id("lock_reticle");

    private static volatile ShaderInstance reticleShader;
    private static boolean loggedLoaded;

    public static void register() {
        CoreShaderRegistrationCallback.EVENT.register(context -> {
            try {
                context.register(RETICLE, DefaultVertexFormat.POSITION_COLOR_TEX, shader -> {
                    reticleShader = shader;
                    if (!loggedLoaded) {
                        loggedLoaded = true;
                        IcbmMod.LOGGER.info("[MissileReticle] lock_reticle core shader loaded");
                    }
                });
            } catch (Throwable t) {
                IcbmMod.LOGGER.error("[MissileReticle] lock_reticle shader registration failed", t);
            }
        });
    }

    @Nullable
    public static ShaderInstance reticleShader() {
        return reticleShader;
    }

    private MissileReticleShaders() {
    }
}
