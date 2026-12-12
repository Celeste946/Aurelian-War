package chinese.steel.com.entity.tank;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 车体物理盒（自包含实现，<b>不复用</b> {@code entity/hitbox/OBB.java} —— 那是飞机弹道
 * 命中的几何真源，不能被地面载具的接触采样语义污染）。
 *
 * <h2>坐标系</h2>
 * 本地坐标 = <b>模型空间</b>：车头 −Z、{@code _L}（车体左）= +X、+Y 向上、1 单位 = 1 方块。
 * 世界姿态由 {@link #update(Vec3, Vec3, Quaternionf)} 传入的
 * {@code Q = Ry(180° − yaw) · Rx(pitch) · Rz(roll)} 决定 —— 与渲染器
 * {@code pose.mulPose(Axis.YP.rotationDegrees(180 − yaw))} 完全同源。
 *
 * <h2>采样点</h2>
 * 六个面按 1 格间距铺采样点（对齐 ywzj_vehicle 的 {@code VehicleCubeOBB.initCubePoints}：
 * gap 0.1 / slack 0.1 / offset 0.001），接触检测与地形支撑都靠这些点。
 */
public final class TankBodyOBB {

    public enum Face {
        FRONT, BACK, LEFT, RIGHT, TOP, BOTTOM
    }

    /** 六面外法线：{轴下标, 符号}。FRONT = −Z（模型车头）、LEFT = +X。 */
    private static final int[][] FACE_AXIS = {
            {2, -1}, {2, 1}, {0, 1}, {0, -1}, {1, 1}, {1, -1}
    };

    /** 面采样点的外扩（格）：让点略微落在盒外，贴墙时才能采到方块。 */
    private static final float GAP = 0.1F;
    private static final float SLACK = 0.1F;
    private static final float OFFSET = 0.001F;

    /** 一个采样点：本地坐标 + 所属面 + 每 tick 刷新的世界坐标与接触方块。 */
    public static final class SamplePoint {

        public final Vector3f local;
        public final Face face;
        private Vector3f world = new Vector3f();
        private Vec3 blockPos = Vec3.ZERO;
        private BlockState blockState;

        SamplePoint(Vector3f local, Face face) {
            this.local = local;
            this.face = face;
        }

        public Face face() {
            return this.face;
        }

        public Vector3f local() {
            return this.local;
        }

        /** 本 tick 已刷新的世界坐标（先调 {@link TankBodyOBB#update}）。 */
        public Vector3f world() {
            return this.world;
        }

        public Vec3 blockPos() {
            return this.blockPos;
        }

        public BlockState blockState() {
            return this.blockState;
        }

        void setWorld(Vector3f value) {
            this.world = value;
        }

        void setBlock(Vec3 pos, BlockState state) {
            this.blockPos = pos;
            this.blockState = state;
        }
    }

    private final Vector3f extents;
    private final Vector3f center = new Vector3f();
    private final Quaternionf rotation = new Quaternionf();
    private final List<SamplePoint> points = new ArrayList<>();
    private final Map<Face, List<SamplePoint>> byFace = new EnumMap<>(Face.class);

    /** 全尺寸与采样间距（climb / 冲击判据要用）。 */
    public final double width;
    public final double height;
    public final double depth;
    public final double spaceX;
    public final double spaceY;
    public final double spaceZ;

    public TankBodyOBB(double width, double height, double depth) {
        this.extents = new Vector3f((float) (width / 2.0D), (float) (height / 2.0D),
                (float) (depth / 2.0D));
        this.width = width;
        this.height = height;
        this.depth = depth;
        float x1 = -this.extents.x - GAP;
        float x2 = this.extents.x + GAP;
        this.spaceX = (x2 - x1) / Math.ceil(x2 - x1);
        float y1 = -this.extents.y - OFFSET;
        float y2 = this.extents.y + GAP;
        this.spaceY = (y2 - y1) / Math.ceil(y2 - y1);
        float z1 = -this.extents.z - GAP;
        float z2 = this.extents.z + GAP;
        this.spaceZ = (z2 - z1) / Math.ceil(z2 - z1);
        initPoints();
    }

    private void initPoints() {
        for (Face face : Face.values()) {
            this.byFace.put(face, new ArrayList<>());
        }
        float x1 = -this.extents.x - GAP;
        float x2 = this.extents.x + GAP;
        float y1 = -this.extents.y - OFFSET;
        float y2 = this.extents.y + GAP;
        float z1 = -this.extents.z - GAP;
        float z2 = this.extents.z + GAP;
        // 前后（±Z）
        for (float x = x1; x <= x2 + SLACK; x += this.spaceX) {
            for (float y = y1; y <= y2 + SLACK; y += this.spaceY) {
                add(new Vector3f(x, y, -this.extents.z - OFFSET), Face.FRONT);
                add(new Vector3f(x, y, this.extents.z + OFFSET), Face.BACK);
            }
        }
        // 左右（±X）
        for (float y = y1; y <= y2 + SLACK; y += this.spaceY) {
            for (float z = z1; z <= z2 + SLACK; z += this.spaceZ) {
                add(new Vector3f(this.extents.x + OFFSET, y, z), Face.LEFT);
                add(new Vector3f(-this.extents.x - OFFSET, y, z), Face.RIGHT);
            }
        }
        // 上下（±Y）
        for (float x = x1; x <= x2 + SLACK; x += this.spaceX) {
            for (float z = z1; z <= z2 + SLACK; z += this.spaceZ) {
                add(new Vector3f(x, this.extents.y + OFFSET, z), Face.TOP);
                add(new Vector3f(x, -this.extents.y - OFFSET, z), Face.BOTTOM);
            }
        }
    }

    private void add(Vector3f local, Face face) {
        SamplePoint point = new SamplePoint(local, face);
        this.points.add(point);
        this.byFace.get(face).add(point);
    }

    public List<SamplePoint> points() {
        return this.points;
    }

    public List<SamplePoint> pointsByFace(Face face) {
        return this.byFace.get(face);
    }

    public Vector3f extents() {
        return this.extents;
    }

    public Vector3f center() {
        return this.center;
    }

    public Quaternionf rotation() {
        return this.rotation;
    }

    public double volume() {
        return this.width * this.height * this.depth;
    }

    /**
     * 刷新盒心、姿态与全部采样点的世界坐标。
     *
     * @param entityPos    实体位置（模型原点 = 履带接地中心）
     * @param centerOffset 盒心在模型空间中的偏移
     * @param bodyRotation 模型空间 → 世界空间的姿态
     */
    public void update(Vec3 entityPos, Vec3 centerOffset, Quaternionf bodyRotation) {
        this.rotation.set(bodyRotation);
        Vector3f rotated = bodyRotation.transform(new Vector3f((float) centerOffset.x,
                (float) centerOffset.y, (float) centerOffset.z));
        this.center.set((float) (entityPos.x + rotated.x), (float) (entityPos.y + rotated.y),
                (float) (entityPos.z + rotated.z));
        for (SamplePoint point : this.points) {
            point.setWorld(localToWorld(point.local));
        }
    }

    /** 世界坐标下的三根轴（X/Y/Z）。 */
    public Vector3f[] axes() {
        Vector3f x = this.rotation.transform(new Vector3f(1.0F, 0.0F, 0.0F));
        Vector3f y = this.rotation.transform(new Vector3f(0.0F, 1.0F, 0.0F));
        Vector3f z = this.rotation.transform(new Vector3f(0.0F, 0.0F, 1.0F));
        return new Vector3f[]{x, y, z};
    }

    /** 某个面的外法线（世界坐标，未归一化）。 */
    public Vector3f outward(Face face, Vector3f[] axes) {
        int[] def = FACE_AXIS[face.ordinal()];
        return new Vector3f(axes[def[0]]).mul(def[1]);
    }

    public Vector3f localToWorld(Vector3f local) {
        Vector3f rotated = this.rotation.transform(new Vector3f(local));
        return rotated.add(this.center);
    }

    public Vector3f worldToLocal(Vector3f world) {
        return new Quaternionf(this.rotation).invert()
                .transform(new Vector3f(world).sub(this.center));
    }

    public boolean contains(Vector3f world) {
        Vector3f local = worldToLocal(world);
        return Math.abs(local.x) <= this.extents.x
                && Math.abs(local.y) <= this.extents.y
                && Math.abs(local.z) <= this.extents.z;
    }

    /**
     * 任意姿态下的世界 AABB（<b>无状态</b>：直接由位置 + 姿态算出，不依赖缓存）。
     *
     * <p>实体 {@code setPos} 会立刻回调 {@code makeBoundingBox()}，用缓存值会拿到上一
     * tick 的旧盒 —— 因此碰撞箱必须走这里现算。
     */
    public AABB worldAabb(Vec3 entityPos, Vec3 centerOffset, Quaternionf bodyRotation) {
        Vector3f rotated = bodyRotation.transform(new Vector3f((float) centerOffset.x,
                (float) centerOffset.y, (float) centerOffset.z));
        double cx = entityPos.x + rotated.x;
        double cy = entityPos.y + rotated.y;
        double cz = entityPos.z + rotated.z;
        Vector3f ax = bodyRotation.transform(new Vector3f(1.0F, 0.0F, 0.0F));
        Vector3f ay = bodyRotation.transform(new Vector3f(0.0F, 1.0F, 0.0F));
        Vector3f az = bodyRotation.transform(new Vector3f(0.0F, 0.0F, 1.0F));
        double hx = Math.abs(ax.x) * this.extents.x + Math.abs(ay.x) * this.extents.y
                + Math.abs(az.x) * this.extents.z;
        double hy = Math.abs(ax.y) * this.extents.x + Math.abs(ay.y) * this.extents.y
                + Math.abs(az.y) * this.extents.z;
        double hz = Math.abs(ax.z) * this.extents.x + Math.abs(ay.z) * this.extents.y
                + Math.abs(az.z) * this.extents.z;
        return new AABB(cx - hx, cy - hy, cz - hz, cx + hx, cy + hy, cz + hz);
    }
}
