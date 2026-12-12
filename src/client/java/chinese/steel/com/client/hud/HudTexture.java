package chinese.steel.com.client.hud;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.client.texture.IcbmGlState;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;

import java.io.InputStream;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * HUD 静态贴图的加载器（把 {@code textures/hud/*.png} 上传成自有 GL 纹理）。
 *
 * <h2>为什么不直接用 {@code GuiGraphics.blit} 的自动加载</h2>
 * 1.20.1 的 {@code TextureManager.getTexture(id)} 会新建一个 {@code SimpleTexture} 并注册，
 * 但<b>不会立即读盘上传</b>（{@code AbstractTexture.getId()} 只生成纹理名，图像要等
 * 纹理管理器自己的加载节拍）。首发帧会绑到一张空纹理 —— 表现为「底盘一帧全白/全黑」。
 * 这里改为自己解码 + {@code DynamicTexture}，在注册前就完成上传，行为确定。
 *
 * <p>同时遵循本项目的解包状态纪律：{@code NativeImage.upload} 会把
 * {@code GL_UNPACK_ROW_LENGTH} 改成纹理宽度且事后不还原，必须由
 * {@link IcbmGlState#resetUnpackState()} 复位，否则后续实体纹理会被撕成条纹。
 *
 * <p>失败结果会缓存（缺文件 / 解码失败），避免逐帧重试刷日志；资源管理器尚未就绪
 * 时<b>不缓存</b>，留待下一帧重试。
 */
final class HudTexture {

    private static final Set<ResourceLocation> READY = new HashSet<>();
    private static final Set<ResourceLocation> FAILED = new HashSet<>();

    /**
     * 确保贴图已上传。
     *
     * @param id        纹理路径（含 {@code .png}）
     * @param expectedW 期望宽度（与 {@code tools/gen_hud_textures.py} 的常量一致）
     * @param expectedH 期望高度
     * @return 可用返回 {@code true}
     */
    static boolean ready(ResourceLocation id, int expectedW, int expectedH) {
        if (READY.contains(id)) {
            return true;
        }
        if (FAILED.contains(id)) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getResourceManager() == null) {
            return false;
        }
        Optional<Resource> found = mc.getResourceManager().getResource(id);
        if (found.isEmpty()) {
            FAILED.add(id);
            IcbmMod.LOGGER.error("[HudTexture] HUD 纹理缺失: {}（先跑 tools/gen_hud_textures.py）", id);
            return false;
        }
        try (InputStream in = found.get().open()) {
            NativeImage image = NativeImage.read(in);
            if (image.getWidth() != expectedW || image.getHeight() != expectedH) {
                IcbmMod.LOGGER.error("[HudTexture] 纹理尺寸不符: {} 实际 {}x{}，期望 {}x{}"
                                + "（Java 侧几何常量必须与烘焙脚本同步）",
                        id, image.getWidth(), image.getHeight(), expectedW, expectedH);
                image.close();
                FAILED.add(id);
                return false;
            }
            DynamicTexture texture = new DynamicTexture(image);
            // 线性过滤、不生成 mipmap：与源项目 F16bUiRenderer 的 GL_LINEAR 完全一致。
            // 1024→208 的缩放下细线会有轻微闪烁，但不会出现 mipmap 渗色导致的「灰雾」。
            texture.setFilter(true, false);
            mc.getTextureManager().register(id, texture);
            IcbmGlState.resetUnpackState();
            READY.add(id);
            return true;
        } catch (Exception e) {
            FAILED.add(id);
            IcbmMod.LOGGER.error("[HudTexture] HUD 纹理加载失败: {}", id, e);
            return false;
        }
    }

    /** 换世界 / 重载资源后允许重新加载（纹理管理器已释放旧纹理时调用）。 */
    static void invalidate(ResourceLocation id) {
        READY.remove(id);
        FAILED.remove(id);
    }

    /**
     * 绘制贴图前的状态固定：<b>每次绘制都设，不能只在帧首设一次</b>。
     *
     * <p>2026-11-14 实机症状：表盘里 {@code alpha≈0.79} 的暗绿填充被画成<b>完全不透明</b>、
     * {@code alpha≈0.24} 的外发光被画成<b>纯饱和绿</b>，而 {@code alpha=0} 的方框四角仍是
     * 正常透明 —— 片元 alpha 被整体放大到 ≥1，只有 0 保持 0。能造成这种结果的两条路径
     * 都在 {@code position_tex} 的输出上：
     * <ol>
     *   <li>{@code uColorModulator}（{@code RenderSystem.setShaderColor}）被别的 HUD
     *       元素留下 {@code a>1} 的值 —— GL 状态跨帧留存，上一帧末尾泄漏也会污染本帧；</li>
     *   <li>混合方程被改成 {@code ONE, ONE_MINUS_SRC_ALPHA}（预乘）或加色，
     *       使得 {@code src.a} 不再参与衰减。</li>
     * </ol>
     * 源项目的 {@code F16bUiRenderer.beginDraw} 对每个图元都强制 {@code glBlendFuncSeparate}
     * + 关深度，同一条教训；这里只做贴图需要的两项，避免影响后续 {@code fill}/文字。
     */
    static void beginBlit() {
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();                 // SRC_ALPHA, ONE_MINUS_SRC_ALPHA
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private HudTexture() {
    }
}
