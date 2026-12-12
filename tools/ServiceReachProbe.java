import chinese.steel.com.block.ServicePipeDock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 离线验证：燃油泵 / 服务管道对 M1A2 的「够不够得着」判据，以及软管末端的坐标系。
 *
 * <p>纯数值，不进游戏。坦克几何取自 {@code TankPhysics} 常量：
 * BODY_WIDTH 3.74 / BODY_HEIGHT 1.55 / BODY_DEPTH 7.45 / CENTER_OFFSET (0, 1.225, -0.05)，
 * 炮口 z = GUN_PIVOT.z(-1.425) - MUZZLE_FORWARD(4.375) = -5.8。
 *
 * <p>用法：见 tools/README 或直接
 * {@code MSYS2_ARG_CONV_EXCL="*" javac @tools/javac.args -d artifacts/probe tools/ServiceReachProbe.java}
 * {@code MSYS2_ARG_CONV_EXCL="*" java -cp "artifacts/probe;<javac.args 里的 -cp>" ServiceReachProbe}
 */
public final class ServiceReachProbe {

    /** 管口 / 直连的服务半径（ServicePipeBranch.MAX_PORT_REACH / 燃油泵 inflate(6)）。 */
    private static final double REACH = 6.0D;

    private ServiceReachProbe() {
    }

    public static void main(String[] args) {
        // 车体物理盒（= 实体包围盒，不含炮管）：x ±1.87 / y 0.45..2.0 / z -3.775..3.675
        AABB hull = new AABB(-1.87D, 0.45D, -3.775D, 1.87D, 2.0D, 3.675D);
        Vec3 tankPos = new Vec3(0.0D, 0.0D, 0.0D);
        double muzzleZ = -5.8D;

        System.out.println("== 管口 → 坦克：旧判据（实体中心）vs 新判据（包围盒最近点）==");
        System.out.println("   管道分支 MAX_PORT_REACH = " + REACH);
        int oldOk = 0;
        int newOk = 0;
        for (int i = 0; i < 4; i++) {
            Vec3 mouth = new Vec3(0.0D, 0.5D, muzzleZ - i);
            double oldDist = tankPos.distanceTo(mouth);
            double newDist = ServicePipeDock.distanceToBox(hull, mouth);
            if (oldDist <= REACH) {
                oldOk++;
            }
            if (newDist <= REACH) {
                newOk++;
            }
            System.out.printf("   mouth z=%-6.1f  center=%-6.2f %-4s  bbox=%-6.2f %-4s%n",
                    mouth.z, oldDist, oldDist <= REACH ? "OK" : "REJECT",
                    newDist, newDist <= REACH ? "OK" : "REJECT");
        }
        System.out.println("   -> old accepts " + oldOk + "/4, new accepts " + newOk + "/4 : "
                + (newOk == 4 && oldOk < 4 ? "PASS" : "CHECK"));

        System.out.println();
        System.out.println("== hose endpoint (ServiceRenderer): world coords used as block-local ==");
        // 存档实测：燃油泵 (40578,-60,47867)，M1A2 (40450.67,-59.99,47959.58)
        Vec3 blockPos = new Vec3(40578.0D, -60.0D, 47867.0D);
        Vec3 tankWorld = new Vec3(40450.67D, -59.99D, 47959.58D);
        Vec3 pumpCenter = blockPos.add(0.5D, 0.5D, 0.5D);
        // 旧代码：end(局部) = 实体世界坐标 → 实际落在 blockPos + 实体世界坐标
        Vec3 oldEnd = blockPos.add(tankWorld);
        // 新代码：end(局部) = 实体世界坐标 - blockPos → 实际落在实体世界坐标
        Vec3 newEnd = tankWorld;
        System.out.printf("   old endpoint world %s  dist %.1f%n", oldEnd, oldEnd.distanceTo(pumpCenter));
        System.out.printf("   new endpoint world %s  dist %.1f%n", newEnd, newEnd.distanceTo(pumpCenter));
        System.out.println("   -> old drags the hose " + Math.round(oldEnd.distanceTo(pumpCenter))
                + " blocks away (the black rod in the screenshot); new lands on the vehicle.");

        System.out.println();
        System.out.println("== dock radius (serviceHullRadius) ==");
        System.out.printf("   fighter default 0.95 ; M1A2 half width %.2f%n", 3.74D / 2.0D);
        System.out.println("   -> old value buries the pipe/hose end "
                + String.format("%.2f", 3.74D / 2.0D - 0.95D) + " blocks inside the armor.");
    }
}
