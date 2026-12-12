package chinese.steel.com.entity.hitbox;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * <b>有向包围盒（OBB）</b> —— 参照卓越前线
 * {@code com.atsuishio.superbwarfare.tools.OBB} 的精简移植。
 *
 * <h2>为什么需要它</h2>
 * 原版 {@code Entity#getBoundingBox()} 是<b>轴对齐</b>盒（AABB），而飞机是细长的
 * 十字形：机身 14 格长、翼展 14 格、厚度不到 2 格。AABB 只有两种选择：
 * <ul>
 *   <li>取整机外接盒（14×14×3.6）—— 压坡度/筋斗后依然是轴对齐的大方块，
 *       机翼两侧与机身上下大片空白都会「被打中」；</li>
 *   <li>取小盒（现有 5×2.8×5）—— 机头、机尾、机翼全在判定之外，子弹直接从
 *       机翼/机头穿过去。</li>
 * </ul>
 * OBB 用「中心 + 三个半长 + 姿态四元数」描述，跟着机体一起滚转/俯仰/偏航，
 * 弹道求交在盒的本地空间里做（等价于把射线旋转进盒子坐标系）—— 贴机体形状，
 * 且与姿态严格一致。
 *
 * <h2>能力范围（只保留命中判定需要的三条）</h2>
 * <ul>
 *   <li>{@link #clip(Vec3, Vec3)}：线段求交（弹道/扫掠），返回最近交点；</li>
 *   <li>{@link #contains(Vec3)}：点包含（近炸/踩踏判定）；</li>
 *   <li>{@link #worldAabb()}：世界 AABB 包络（粗筛/调试可视化）。</li>
 * </ul>
 * 不做 OBB-OBB 的 MTV 分离（那是载具地形碰撞用的，本项目飞机不与方块做刚体碰撞）。
 */
public final class OBB {

    /** 世界中心。 */
    private final double cx;
    private final double cy;
    private final double cz;
    /** 本地三个轴的半长。 */
    private final double ex;
    private final double ey;
    private final double ez;
    /** 本地 → 世界（机体姿态）。构造时复制并归一化，绝不引用外部可变实例。 */
    private final Quaternionf rotation;

    public OBB(Vec3 center, double ex, double ey, double ez, Quaternionf rotation) {
        this.cx = center.x;
        this.cy = center.y;
        this.cz = center.z;
        this.ex = ex;
        this.ey = ey;
        this.ez = ez;
        this.rotation = new Quaternionf(rotation).normalize();
    }

    public Vec3 center() {
        return new Vec3(this.cx, this.cy, this.cz);
    }

    /** 三个半长整体外扩（负值收缩），返回新实例。 */
    public OBB inflate(double amount) {
        return new OBB(center(), this.ex + amount, this.ey + amount, this.ez + amount,
                this.rotation);
    }

    /** 平移，返回新实例。 */
    public OBB move(Vec3 delta) {
        return new OBB(center().add(delta), this.ex, this.ey, this.ez, this.rotation);
    }

    /**
     * 线段 {@code [from, to]} 与盒的最近交点。
     *
     * <p>做法：把线段两端旋进盒的本地坐标系，再用标准 slab 法求
     * {@code tEnter ∈ [0,1]}。起点已经在盒内时返回起点（tEnter 被钳到 0）。
     *
     * @return 世界坐标交点；无交返回 {@code null}
     */
    @Nullable
    public Vec3 clip(Vec3 from, Vec3 to) {
        return clip(from, to, 0.0D);
    }

    /**
     * 带外扩的线段求交（弹径/引信余量）。不新建实例 —— 命中判定每 tick 会调用
     * 几十次，避免为了外扩再复制一个 OBB。
     */
    @Nullable
    public Vec3 clip(Vec3 from, Vec3 to, double inflate) {
        final double ex = this.ex + inflate;
        final double ey = this.ey + inflate;
        final double ez = this.ez + inflate;
        Vector3f a = toLocal(from);
        Vector3f b = toLocal(to);

        double tEnter = 0.0D;
        double tExit = 1.0D;
        double dx = b.x - a.x;
        double dy = b.y - a.y;
        double dz = b.z - a.z;

        // X slab
        if (Math.abs(dx) < EPS) {
            if (a.x < -ex || a.x > ex) {
                return null;
            }
        } else {
            double t1 = (-ex - a.x) / dx;
            double t2 = (ex - a.x) / dx;
            double tNear = Math.min(t1, t2);
            double tFar = Math.max(t1, t2);
            if (tNear > tEnter) {
                tEnter = tNear;
            }
            if (tFar < tExit) {
                tExit = tFar;
            }
            if (tEnter > tExit) {
                return null;
            }
        }
        // Y slab
        if (Math.abs(dy) < EPS) {
            if (a.y < -ey || a.y > ey) {
                return null;
            }
        } else {
            double t1 = (-ey - a.y) / dy;
            double t2 = (ey - a.y) / dy;
            double tNear = Math.min(t1, t2);
            double tFar = Math.max(t1, t2);
            if (tNear > tEnter) {
                tEnter = tNear;
            }
            if (tFar < tExit) {
                tExit = tFar;
            }
            if (tEnter > tExit) {
                return null;
            }
        }
        // Z slab
        if (Math.abs(dz) < EPS) {
            if (a.z < -ez || a.z > ez) {
                return null;
            }
        } else {
            double t1 = (-ez - a.z) / dz;
            double t2 = (ez - a.z) / dz;
            double tNear = Math.min(t1, t2);
            double tFar = Math.max(t1, t2);
            if (tNear > tEnter) {
                tEnter = tNear;
            }
            if (tFar < tExit) {
                tExit = tFar;
            }
            if (tEnter > tExit) {
                return null;
            }
        }

        Vector3f localHit = new Vector3f(
                (float) (a.x + dx * tEnter),
                (float) (a.y + dy * tEnter),
                (float) (a.z + dz * tEnter));
        this.rotation.transform(localHit);
        return new Vec3(this.cx + localHit.x, this.cy + localHit.y, this.cz + localHit.z);
    }

    /** 点是否在盒内（含边界）。 */
    public boolean contains(Vec3 point) {
        return contains(point, 0.0D);
    }

    /** 带外扩的点包含（近炸引信/贴脸判定）。 */
    public boolean contains(Vec3 point, double inflate) {
        Vector3f local = toLocal(point);
        return Math.abs(local.x) <= this.ex + inflate + EPS
                && Math.abs(local.y) <= this.ey + inflate + EPS
                && Math.abs(local.z) <= this.ez + inflate + EPS;
    }

    /** 世界 AABB 包络（把三个本地半长投影到世界轴上）。 */
    public AABB worldAabb() {
        Matrix3f m = new Matrix3f().rotation(this.rotation);
        double hx = Math.abs(m.m00()) * this.ex + Math.abs(m.m01()) * this.ey
                + Math.abs(m.m02()) * this.ez;
        double hy = Math.abs(m.m10()) * this.ex + Math.abs(m.m11()) * this.ey
                + Math.abs(m.m12()) * this.ez;
        double hz = Math.abs(m.m20()) * this.ex + Math.abs(m.m21()) * this.ey
                + Math.abs(m.m22()) * this.ez;
        return new AABB(this.cx - hx, this.cy - hy, this.cz - hz,
                this.cx + hx, this.cy + hy, this.cz + hz);
    }

    // ---------------------------------------------------------------- 内部

    private static final double EPS = 1.0E-7D;

    /** 世界点 → 盒本地坐标（以中心为原点、按姿态逆旋转）。 */
    private Vector3f toLocal(Vec3 point) {
        Vector3f v = new Vector3f((float) (point.x - this.cx),
                (float) (point.y - this.cy), (float) (point.z - this.cz));
        new Quaternionf(this.rotation).conjugate().transform(v);
        return v;
    }
}
