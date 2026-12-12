package chinese.steel.com.client.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * {@link MouseHandler} 私有鼠标累积量的访问器（优化①：鼠标按渲染帧消费）。
 *
 * <h2>为什么需要它</h2>
 * 原版 {@code MouseHandler.turnPlayer()} 每 tick（20Hz）才消费一次
 * {@code accumulatedDX/DY}——GLFW 事件逐帧到达，却被压到 50ms 一次消费，
 * 固有 0~50ms 输入延迟，再叠加自由视角平滑（τ≈55ms），最坏手感延迟 100ms+。
 *
 * <p>现在 {@code JetCameraFollower.onFrame}（每渲染帧）通过本访问器直接取走
 * 累积量，延迟砍到 0~16ms；{@code turnPlayer} 的 HEAD 注入只负责<b>取消</b>
 * 原版消费（防止同一份位移被用两次），不再读取、不再清零——渲染帧排空之后，
 * tick 到达时累积量本来就是 0，即便 tick 落在两帧之间，残留的几 ms 位移也会
 * 被下一帧的排空收走，<b>构造上零丢失</b>。
 *
 * <p>方法名带 {@code icbm$} 前缀：避免与目标类既有方法/JSR 签名冲突，
 * 与 {@code MouseHandlerMixin} 的注入命名约定一致。
 */
@Mixin(MouseHandler.class)
public interface MouseHandlerAccessor {

    @Accessor("accumulatedDX")
    double icbm$accumulatedDX();

    @Accessor("accumulatedDX")
    void icbm$setAccumulatedDX(double value);

    @Accessor("accumulatedDY")
    double icbm$accumulatedDY();

    @Accessor("accumulatedDY")
    void icbm$setAccumulatedDY(double value);
}
