package chinese.steel.com.client.texture;

import com.mojang.blaze3d.platform.GlStateManager;
import org.lwjgl.opengl.GL11;

/**
 * 纹理上传后的 GL 像素存储复位（结论来自基础项目 {@code F16bGl}）。
 *
 * <p><b>为什么必须做</b>：Minecraft 的 {@code NativeImage.upload} 会把
 * {@code GL_UNPACK_ROW_LENGTH} 设成该纹理宽度，<b>事后不还原</b>。接下来任何
 * 自建紧凑位图（或另一张纹理）的上传都会沿用这个行距，纹理被撕成横向条纹，
 * 表现为“部分位置缺块 / 纹理不完整”。
 *
 * <p>这里只复位 {@code UNPACK_*}，不动纹理绑定 / 活动单元 —— 避免裸 GL 绑定与
 * {@code GlStateManager} 进程级缓存出现分歧（后续绘制采样到错误纹理）。
 */
public final class IcbmGlState {

    public static final int GL_UNPACK_ROW_LENGTH = 3314;
    public static final int GL_UNPACK_SKIP_ROWS = 3315;
    public static final int GL_UNPACK_SKIP_PIXELS = 3316;

    /**
     * 上传完成后复位紧凑像素存储状态。
     *
     * <p>走 {@link GlStateManager#_pixelStore} 而不是裸 GL：MC 的纹理绑定/像素存储
     * 有进程级缓存，裸 {@code glBindTexture} 会造成「GL 已换、缓存还认为没换」，
     * 后续绘制可能采样到错误纹理。这里只改像素存储，不动绑定/活动单元。
     */
    public static void resetUnpackState() {
        GlStateManager._pixelStore(GL11.GL_UNPACK_ALIGNMENT, 4);
        GlStateManager._pixelStore(GL_UNPACK_ROW_LENGTH, 0);
        GlStateManager._pixelStore(GL_UNPACK_SKIP_ROWS, 0);
        GlStateManager._pixelStore(GL_UNPACK_SKIP_PIXELS, 0);
    }

    private IcbmGlState() {
    }
}
