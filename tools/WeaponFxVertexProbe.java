import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.joml.Matrix4f;

/**
 * 武器特效顶点写入探针：用真实 {@link BufferBuilder} + {@code NEW_ENTITY} 复刻
 * {@code FxParticles} / {@code ScorchDecalFx} 的四条写入链，确认元素序列填满。
 *
 * <h2>为什么需要它</h2>
 * {@code endVertex()} 只在「本顶点的元素刚好填满格式」时通过。{@code NEW_ENTITY} =
 * Position → Color → UV0 → UV1(overlay) → UV2(light) → Normal → Padding（7 槽）。
 * 写入顺序一旦错位，元素索引就停在 Padding 槽上，抛
 * {@code IllegalStateException: Not filled all elements of the vertex} ——
 * 编译期完全看不出来，只在运行期第一次画特效时崩渲染线程（2026-11-01 的客户端崩溃）。
 *
 * <h2>覆盖的四条链</h2>
 * <ol>
 *   <li>{@code FxParticles.quad} 的 billboard 四顶点（加色 / 烟尘共用）；</li>
 *   <li>{@code FxParticles.vert} 的速度拉伸四顶点（火花）；</li>
 *   <li>{@code FxParticles.quad} 的固定轴拉伸四顶点（炮口焰锥焰 / 星芒）；</li>
 *   <li>{@code ScorchDecalFx.draw} 的贴花四顶点（法线取贴面法线）。</li>
 * </ol>
 *
 * <h2>如何运行</h2>
 * 需要映射后的 MC jar + JOML（Windows 路径分隔符为 ';'）：
 * <pre>
 * javac -cp "$MCC;$JOML" -d . tools/WeaponFxVertexProbe.java
 * java  -cp ".;$MCC;$JOML" WeaponFxVertexProbe
 * </pre>
 * 期望输出：{@code [OLD] 抛异常}（证明探针与当前 NEW_ENTITY 定义没有脱节）、
 * {@code [1]~[4] 通过}、{@code ALL WEAPON FX VERTEX CHAINS OK}。
 */
public final class WeaponFxVertexProbe {

    /** 崩溃现场的顺序：Position → Color → UV0 → Normal → overlay → uv2。 */
    private static void oldOrder(BufferBuilder b, Matrix4f mat) {
        VertexConsumer v = b.vertex(mat, 1F, 2F, 3F)
                .color(1F, 0.5F, 0.2F, 1F)
                .uv(0.5F, 0.5F)
                .normal(0F, 1F, 0F);
        v.overlayCoords(0, 0).uv2(0, 0);
        v.endVertex();
    }

    /** [1] FxParticles.quad 的 billboard：四角 + 图集 UV。 */
    private static void billboard(VertexConsumer vc, Matrix4f mat) {
        float lx = 1F;
        float ly = 0F;
        float lz = 0F;
        float ux = 0F;
        float uy = 1F;
        float uz = 0F;
        float px = 5F;
        float py = 6F;
        float pz = 7F;
        float u0 = 0.1F;
        float v0 = 0.2F;
        float u1 = 0.3F;
        float v1 = 0.4F;
        vc.vertex(mat, px - lx - ux, py - ly - uy, pz - lz - uz)
                .color(255, 200, 100, 255).uv(u0, v1).overlayCoords(0, 0).uv2(240, 240)
                .normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, px + lx - ux, py + ly - uy, pz + lz - uz)
                .color(255, 200, 100, 255).uv(u1, v1).overlayCoords(0, 0).uv2(240, 240)
                .normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, px + lx + ux, py + ly + uy, pz + lz + uz)
                .color(255, 200, 100, 255).uv(u1, v0).overlayCoords(0, 0).uv2(240, 240)
                .normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, px - lx + ux, py - ly + uy, pz - lz + uz)
                .color(255, 200, 100, 255).uv(u0, v0).overlayCoords(0, 0).uv2(240, 240)
                .normal(0.0F, 1.0F, 0.0F).endVertex();
    }

    /** [2]/[3] FxParticles.vert：沿轴（速度或固定轴）展开的四顶点。 */
    private static void axisQuad(VertexConsumer vc, Matrix4f mat) {
        for (int i = 0; i < 4; i++) {
            vc.vertex(mat, 1F + i, 2F, 3F)
                    .color(255, 240, 184, 255).uv(i == 0 || i == 3 ? 0.0F : 1.0F,
                            i < 2 ? 0.0F : 1.0F)
                    .overlayCoords(0, 0).uv2(240, 240)
                    .normal(0.0F, 1.0F, 0.0F).endVertex();
        }
    }

    /** [4] ScorchDecalFx.draw：贴花四顶点，法线取贴面法线（非固定 (0,1,0)）。 */
    private static void decal(VertexConsumer vc, Matrix4f mat) {
        float nx = 0.0F;
        float ny = 1.0F;
        float nz = 0.0F;
        vc.vertex(mat, 1F, 2F, 3F)
                .color(0, 0, 0, 140).uv(0.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240)
                .normal(nx, ny, nz).endVertex();
        vc.vertex(mat, 2F, 2F, 3F)
                .color(0, 0, 0, 140).uv(1.0F, 1.0F).overlayCoords(0, 0).uv2(240, 240)
                .normal(nx, ny, nz).endVertex();
        vc.vertex(mat, 2F, 2F, 4F)
                .color(0, 0, 0, 140).uv(1.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240)
                .normal(nx, ny, nz).endVertex();
        vc.vertex(mat, 1F, 2F, 4F)
                .color(0, 0, 0, 140).uv(0.0F, 0.0F).overlayCoords(0, 0).uv2(240, 240)
                .normal(nx, ny, nz).endVertex();
    }

    private static BufferBuilder fresh() {
        BufferBuilder b = new BufferBuilder(4096);
        b.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);
        return b;
    }

    public static void main(String[] args) {
        Matrix4f mat = new Matrix4f();
        int failures = 0;

        // 探针自检：错误顺序必须抛异常，否则说明探针与当前 NEW_ENTITY 定义已脱节
        try {
            oldOrder(fresh(), mat);
            System.out.println("[OLD] 未抛异常 —— 探针与 NEW_ENTITY 定义脱节，需重新核对元素序列");
            failures++;
        } catch (IllegalStateException expected) {
            System.out.println("[OLD] 抛异常（预期）：" + expected.getMessage());
        }

        String[] names = {"[1] billboard", "[2] 速度拉伸", "[3] 固定轴拉伸", "[4] 贴花"};
        for (int i = 0; i < names.length; i++) {
            try {
                BufferBuilder b = fresh();
                switch (i) {
                    case 0 -> billboard(b, mat);
                    case 1, 2 -> axisQuad(b, mat);
                    default -> decal(b, mat);
                }
                System.out.println(names[i] + " 通过");
            } catch (Throwable t) {
                System.out.println(names[i] + " 失败：" + t);
                failures++;
            }
        }

        if (failures == 0) {
            System.out.println("ALL WEAPON FX VERTEX CHAINS OK");
        } else {
            System.out.println("FAILURES: " + failures);
            System.exit(1);
        }
    }

    private WeaponFxVertexProbe() {
    }
}
