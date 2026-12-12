import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.joml.Matrix4f;

/**
 * 顶点元素顺序探针：用真实的 BufferBuilder + NEW_ENTITY 复现崩溃/修复。
 *
 * 不触发 GL：只走到 endVertex()，不上传缓冲。
 *
 * <h2>为什么需要它</h2>
 * {@code endVertex()} 只在「本顶点的元素刚好填满格式」时通过。顶点格式是
 * {@code NEW_ENTITY} = Position → Color → UV0 → UV1(overlay) → UV2(light) →
 * Normal → Padding（7 槽）。写入顺序一旦错位，元素索引就停在 Padding 槽上，
 * 抛 {@code IllegalStateException: Not filled all elements of the vertex}。
 * 这个检查只能在运行时触发，编译期完全看不出来（2026-11-01 客户端崩溃）。
 *
 * <h2>如何运行</h2>
 * 需要映射后的 MC jar + 依赖。以 Gradle 缓存为例（Windows 路径分隔符为 ';'）：
 * <pre>
 * javac -cp "$MCL;$MCC;$JOML;$FASTUTIL;$GUAVA;$SLF4J;$LOGGING;$LOADER;$LWJGL;$NAT" \
 *       -d . tools/VertexOrderProbe.java
 * java  -cp ".;$MCL;$MCC;$JOML;$FASTUTIL;$GUAVA;$SLF4J;$LOGGING;$LOADER;$LWJGL;$NAT" \
 *       VertexOrderProbe
 * </pre>
 * 期望输出：[OLD] 抛异常、[NEW] 通过。若 [OLD] 不抛异常，说明探针与当前
 * {@code NEW_ENTITY} 定义已脱节（MC 升版后格式变了），需要重新核对元素序列。
 */
public final class VertexOrderProbe {

    /** 崩溃现场的顺序：Position → Color → UV0 → Normal → overlay → uv2。 */
    private static void oldOrder(BufferBuilder b, Matrix4f mat) {
        VertexConsumer v = b.vertex(mat, 1F, 2F, 3F)
                .color(1F, 0.5F, 0.2F, 1F)
                .uv(0.5F, 0.5F)
                .normal(0F, 1F, 0F);
        v.overlayCoords(0, 0).uv2(0, 0);
        v.endVertex();
    }

    /** 修复后的顺序：Position → Color → UV0 → overlay → uv2 → Normal。 */
    private static void newOrder(BufferBuilder b, Matrix4f mat) {
        VertexConsumer v = b.vertex(mat, 1F, 2F, 3F)
                .color(1F, 0.5F, 0.2F, 1F)
                .uv(0.5F, 0.5F);
        v.overlayCoords(0, 0).uv2(0, 0);
        v.normal(0F, 1F, 0F).endVertex();
    }

    private static BufferBuilder fresh() {
        BufferBuilder b = new BufferBuilder(4096);
        b.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);
        return b;
    }

    public static void main(String[] args) {
        Matrix4f mat = new Matrix4f();
        int failures = 0;

        try {
            oldOrder(fresh(), mat);
            System.out.println("[OLD] 未抛异常（与崩溃日志不符，探针无效）");
            failures++;
        } catch (IllegalStateException e) {
            System.out.println("[OLD] IllegalStateException: " + e.getMessage() + "  ← 复现崩溃");
        }

        try {
            newOrder(fresh(), mat);
            System.out.println("[NEW] endVertex 通过，元素计数归零  ← 修复有效");
        } catch (IllegalStateException e) {
            System.out.println("[NEW] 仍抛异常: " + e.getMessage());
            failures++;
        }

        System.out.println("元素序列: " + DefaultVertexFormat.NEW_ENTITY.getElements());
        System.exit(failures == 0 ? 0 : 1);
    }
}
