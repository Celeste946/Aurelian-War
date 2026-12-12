import chinese.steel.com.entity.hitbox.OBB;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/**
 * OBB 命中盒的零依赖探针：验证「旋转 / 线段求交 / 点包含 / 世界包络」四条数学。
 *
 * <pre>
 *   tools/obb-probe.ps1   （或按 tools/javac.args 的 classpath 手工 javac/java）
 * </pre>
 */
public final class ObbProbe {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        // ---- 1. 无旋转盒的点包含 ----
        OBB box = new OBB(Vec3.ZERO, 1.0D, 2.0D, 3.0D, new Quaternionf());
        check("contains 边角", box.contains(new Vec3(1.0D, 2.0D, 3.0D)));
        check("contains 外部", !box.contains(new Vec3(1.01D, 0.0D, 0.0D)));

        // ---- 2. 无旋转盒的线段求交（返回进入面）----
        Vec3 hit = box.clip(new Vec3(0.0D, 0.0D, -10.0D), new Vec3(0.0D, 0.0D, 10.0D));
        check("clip 命中", hit != null);
        if (hit != null) {
            check("clip 命中点 z=-3", Math.abs(hit.z + 3.0D) < 1.0E-6D);
        }
        check("clip 未命中", box.clip(new Vec3(0.0D, 5.0D, -10.0D),
                new Vec3(0.0D, 5.0D, 10.0D)) == null);
        // 起点在盒内 → 返回起点
        Vec3 inside = box.clip(new Vec3(0.0D, 0.0D, 0.0D), new Vec3(0.0D, 0.0D, 10.0D));
        check("clip 起点在盒内", inside != null && inside.distanceToSqr(Vec3.ZERO) < 1.0E-9D);

        // ---- 3. 绕 Y 轴 90°：本地 +X 变成世界 −Z ----
        // JOML rotationY(+90°) 把 (1,0,0) 映射到 (0,0,-1)
        OBB yawed = new OBB(Vec3.ZERO, 2.0D, 1.0D, 0.5D,
                new Quaternionf().rotationY((float) Math.toRadians(90.0D)));
        check("rot90 本地+X→世界−Z", yawed.contains(new Vec3(0.0D, 0.0D, -2.0D)));
        check("rot90 世界+X 变窄", !yawed.contains(new Vec3(2.0D, 0.0D, 0.0D)));
        check("rot90 世界+Z 变长", yawed.contains(new Vec3(0.0D, 0.0D, 0.5D)));
        Vec3 sideHit = yawed.clip(new Vec3(-10.0D, 0.0D, 0.0D), new Vec3(10.0D, 0.0D, 0.0D));
        check("rot90 沿 X 的命中点 x=-0.5", sideHit != null
                && Math.abs(sideHit.x + 0.5D) < 1.0E-5D);

        // ---- 4. 世界 AABB 包络 ----
        AABB aabb = yawed.worldAabb();
        check("worldAabb 半长 x=0.5", Math.abs((aabb.maxX - aabb.minX) * 0.5D - 0.5D) < 1.0E-5D);
        check("worldAabb 半长 y=1", Math.abs((aabb.maxY - aabb.minY) * 0.5D - 1.0D) < 1.0E-5D);
        check("worldAabb 半长 z=2", Math.abs((aabb.maxZ - aabb.minZ) * 0.5D - 2.0D) < 1.0E-5D);

        // ---- 5. 平移 + 外扩 ----
        OBB moved = box.move(new Vec3(10.0D, 0.0D, 0.0D)).inflate(0.5D);
        check("move+inflate 命中", moved.contains(new Vec3(11.5D, 0.0D, 0.0D)));
        check("move+inflate 原盒位置不中", !moved.contains(new Vec3(1.0D, 0.0D, 0.0D)));

        // ---- 6. 体/翼分离的“空白区”不命中（模拟 F-14 机身盒 2.31 半宽 + 翼盒）----
        OBB fuselage = new OBB(Vec3.ZERO, 2.31D, 1.7D, 6.9D, new Quaternionf());
        OBB wing = new OBB(new Vec3(4.35D, 0.0D, 1.68D), 2.65D, 0.1D, 1.41D,
                new Quaternionf());
        Vec3 gap = new Vec3(3.4D, 0.0D, 4.8D);   // 机身与平尾之间的空白
        check("空白区不属于机身", !fuselage.contains(gap));
        check("空白区不属于机翼", !wing.contains(gap));

        System.out.println();
        System.out.println("ObbProbe: " + passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }

    private ObbProbe() {
    }
}
