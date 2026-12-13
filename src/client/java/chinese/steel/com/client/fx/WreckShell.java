package chinese.steel.com.client.fx;

import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.JetCockpit;
import chinese.steel.com.entity.Mh60Entity;
import chinese.steel.com.entity.WreckFx;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * 残骸状态中枢（客户端）：燃烧进度、机体尺寸、区域解体三者共用一份按实体弱键缓存的状态，避免每个特效模块各算一遍、各记一套「首帧时刻」。
 *
 * - {@link #progress(Entity)}，统一的 0..1 时间轴，火焰 / 烟 / 焦黑 / 解体全读它；
 * - {@link #extents(Entity)}，从烘焙网格包围盒推真实翼展与机高，替代 {@code getBbWidth()*0.5} 那种「火焰只盖住机身中线」的估算；
 * - {@link #cut()} / {@link #hidden()}，**已脱离**的网格区域与整件部件，由 {@code IcbmMesh} 在主体绘制时剔除；
 * - {@link #draw}，用同一份几何把拆走的部分画成世界空间里的刚体碎片（零新资产）。
 *
 * 碎片为什么必须是世界空间
 * 2026-12-12 起残骸本体由服务端按「惯性 + 重力 + 阻力 + 翻滚」积分（{@code WreckFx.tickTumble}），碎片如果还挂在实体姿态里画，会跟着机体一起翻、一起飞。碎片在脱离瞬间记下
 * 自己的世界位置 / 速度 / 姿态，之后完全独立：同样的重力与二次阻力积分、落地后贴地滑行并停转。
 *
 * 两类脱离时机
 * - 击毁瞬间（{@code atImpact=false}）：外翼、鸭翼 / 平尾 / 垂尾、座舱盖等「被打散」的部件，继承机体速度再叠加一个机体轴分离速度；
 * - 触地瞬间（{@code atImpact=true}）：内翼、机头、尾段等「摔断」的部分，继承一部分机体速度后沿水平外抛 + 上抛。
 *
 * 触地判定在客户端做（逐方块碰撞形状），不新增同步槽；判定一直没命中时在燃烧进度 55% 处兜底脱离。
 */
public final class WreckShell {

    /** 碎片重力（格/秒²）：与服务端残骸下坠同量级（0.07 格/tick² = 28 格/秒²）。包级可见，供离线探针核对。 */
    static final float GRAVITY = 28.0F;
    /**
     * 碎片二次阻力系数（1/格，速度单位为格/秒）。
     *
     * 服务端是 {@code v' = v·(1 − 0.035·|v|)}，v 以格/tick 计。换成秒制：加速度 = 400 × (−0.035·v_tick²) = −0.035·v_sec²，
     * 系数与时间单位无关，仍是 0.035。⚠️ 不要画蛇添足再乘 20：乘完之后终端速度只有 6.3 格/秒（残骸本体是 28 格/秒），碎片会像挂在半空。
     */
    static final float DRAG = 0.035F;
    /** 碎片单子步最多吃掉的速度比例。 */
    static final float MAX_DRAG_STEP = 0.5F;
    /** 积分子步长上限（秒）：帧率低时拆成多步，避免大 dt 一步穿过 1 格厚的方块。 */
    private static final float MAX_STEP = 0.02F;
    /** 单帧最多补算的时间（秒）：实体离开视锥后回来，不把离开的那段时间一口气补完。 */
    private static final float MAX_FRAME_DT = 0.1F;
    /** 落地后水平滑行的衰减率（1/秒）。 */
    private static final float SKID = 5.0F;
    /** 落地后姿态放平（模型上轴 → 世界竖直）的松弛率（1/秒）。 */
    private static final float SETTLE = 6.0F;
    /** 碎片落地后离地高度（格）：放平后的翼面 / 蒙皮厚度约 0.1~0.25，贴地不陷地。 */
    private static final float REST = 0.15F;
    /** 找支撑面时向上 / 向下扫描的范围（格）：只认脚下一小块，头顶有东西不算落地。 */
    private static final double SUPPORT_UP = 0.6D;
    private static final double SUPPORT_DOWN = 1.6D;
    /** 机体触地判定：机体包围盒底面离脚下支撑面不超过该值即视为已触地。 */
    private static final double GROUND_EPS = 0.9D;
    /** 机体触地判定的水平采样半径（格）：机体宽 5.5 格，中心柱悬空（搭在崖边）也要算触地。 */
    private static final double GROUND_PROBE = 1.2D;
    /** 触地触发型碎片的最晚脱离时刻（占总时长比例）。 */
    private static final float IMPACT_FALLBACK = 0.55F;
    /** 机体速度估计的合理上限（格/秒）：超过它视为瞬移，不作为碎片初速。 */
    private static final float MAX_BODY_SPEED = 150.0F;

    /** 状态表：客户端实体 → 残骸状态（弱键，实体移除后自动回收）。 */
    private static final Map<Entity, State> STATES = new WeakHashMap<>();

    /** 网格包围盒缓存（按网格 id）。 */
    private static final Map<String, Extents> EXTENTS = new HashMap<>();

    /** 一次性临时对象，避免逐帧分配。 */
    private static final Vector3f SCRATCH = new Vector3f();
    private static final Vector3f SCRATCH2 = new Vector3f();
    private static final Quaternionf SCRATCH_Q = new Quaternionf();
    private static final Quaternionf SCRATCH_Q2 = new Quaternionf();
    private static final Quaternionf SCRATCH_Q3 = new Quaternionf();
    private static final Quaternionf SCRATCH_Q4 = new Quaternionf();
    private static final BlockPos.MutableBlockPos SCRATCH_POS = new BlockPos.MutableBlockPos();

    private WreckShell() {
    }

    // ------------------------------------------------------------------ 尺寸

    /** 机体在模型空间的真实尺寸（格）。 */
    public record Extents(float halfSpan, float halfLen, float top, float bottom) {
    }

    /**
     * 机体尺寸：优先读烘焙网格包围盒，网格未加载时退回 {@link WreckFx} 的常量。
     *
     * 这一步是「火焰只盖住机身」问题的根：F-22 实体 hitbox 宽 5.5、真实翼展 14，用 hitbox 推半径会差 2.5 倍。网格包围盒是唯一权威来源。
     */
    public static Extents extents(Entity e) {
        IcbmMesh mesh = meshOf(e);
        if (mesh != null) {
            Extents cached = EXTENTS.get(mesh.id());
            if (cached != null) {
                return cached;
            }
            float mnx = Float.MAX_VALUE;
            float mxx = -Float.MAX_VALUE;
            float mny = Float.MAX_VALUE;
            float mxy = -Float.MAX_VALUE;
            float mnz = Float.MAX_VALUE;
            float mxz = -Float.MAX_VALUE;
            boolean any = false;
            for (IcbmMesh.Part p : mesh.parts()) {
                if (p.triCount <= 0) {
                    continue;
                }
                any = true;
                mnx = Math.min(mnx, p.minX);
                mxx = Math.max(mxx, p.maxX);
                mny = Math.min(mny, p.minY);
                mxy = Math.max(mxy, p.maxY);
                mnz = Math.min(mnz, p.minZ);
                mxz = Math.max(mxz, p.maxZ);
            }
            if (any) {
                Extents ext = new Extents(Math.max(mxx, -mnx), Math.max(mxz, -mnz), mxy, mny);
                EXTENTS.put(mesh.id(), ext);
                return ext;
            }
        }
        float half = WreckFx.burnRadius(e);
        return new Extents(half, half * 1.6F, WreckFx.burnHeight(e), 0.0F);
    }

    /** 实体对应的网格；地面载具 / 弹药返回 null。 */
    public static IcbmMesh meshOf(Entity e) {
        String key = meshKey(e);
        return key == null ? null : IcbmMeshLibrary.get(key);
    }

    private static String meshKey(Entity e) {
        if (e instanceof F22Entity) {
            return IcbmMeshLibrary.F22;
        }
        if (e instanceof J20Entity) {
            return IcbmMeshLibrary.J20;
        }
        if (e instanceof F14Entity) {
            return IcbmMeshLibrary.F14;
        }
        if (e instanceof B2BomberEntity) {
            return IcbmMeshLibrary.B2;
        }
        if (e instanceof Mh60Entity) {
            return IcbmMeshLibrary.MH60;
        }
        if (e instanceof Ah64Entity) {
            return IcbmMeshLibrary.AH64;
        }
        return null;
    }

    // ------------------------------------------------------------------ 状态

    /** 一架残骸的客户端状态。 */
    public static final class State {
        private final int firstTick;
        private final int duration;
        private final float totalSeconds;
        private final List<Frag> frags;
        /** 已拆走的整件部件（活集合：{@link #hidden()} 返回它的只读视图，脱离时由 {@link WreckShell} 写入）。 */
        private final Set<String> hidden = new HashSet<>();
        private final IcbmMesh.Part.TriFilter cut;

        /** 帧间运动估计（世界速度，格/秒）与触地判定。 */
        private boolean hasMotion;
        private double lastX;
        private double lastY;
        private double lastZ;
        private float lastT = -1.0F;
        private float vx;
        private float vy;
        private float vz;
        private boolean grounded;
        private float impactT = -1.0F;
        /** 上一次推进碎片积分的残骸时刻（秒）。 */
        private float simT = -1.0F;

        State(int firstTick, int duration, List<Frag> frags) {
            this.firstTick = firstTick;
            this.duration = Math.max(1, duration);
            this.totalSeconds = this.duration / 20.0F;
            this.frags = frags;
            this.cut = (cx, cy, cz, nx, ny, nz) -> {
                for (int i = 0; i < frags.size(); i++) {
                    Frag f = frags.get(i);
                    if (f.detached && !f.whole && f.contains(cx, cy, cz)) {
                        return true;
                    }
                }
                return false;
            };
        }

        /** 燃烧进度 0..1。 */
        public float progress() {
            return progress(0.0F);
        }

        /** 带插值的燃烧进度（0..1）。 */
        public float progress(float partialTicks) {
            ClientLevel level = Minecraft.getInstance().level;
            if (level == null) {
                return 0.0F;
            }
            float elapsed = (level.getGameTime() - this.firstTick) + partialTicks;
            return Mth.clamp(elapsed / this.duration, 0.0F, 1.0F);
        }

        /** 燃烧已进行的秒数（帧内插值）。 */
        public float seconds(float partialTicks) {
            return progress(partialTicks) * this.totalSeconds;
        }

        /**
         * 残骸已存在的秒数（帧内插值，**不按燃烧时长截断**）。
         *
         * 碎片积分必须用它而不是 {@link #seconds}：燃烧进度到 1.0 后被钳住，时间不再前进，dt 恒为 0，
         * 还在半空的碎片会被永远冻住。
         */
        public float elapsed(float partialTicks) {
            ClientLevel level = Minecraft.getInstance().level;
            if (level == null) {
                return 0.0F;
            }
            return ((level.getGameTime() - this.firstTick) + partialTicks) / 20.0F;
        }

        /** 主体需要剔除的区域：已脱离的区域碎片的 AABB 并集。 */
        public IcbmMesh.Part.TriFilter cut() {
            return this.cut;
        }

        /** 已拆走的整件部件（只读活视图）。 */
        public Set<String> hidden() {
            return Collections.unmodifiableSet(this.hidden);
        }

        /** 用本帧的机体插值位置更新速度估计与触地判定。 */
        void track(ClientLevel level, double x, double y, double z, float t) {
            if (this.lastT >= 0.0F) {
                float dt = t - this.lastT;
                if (dt > 1.0E-4F && dt < 0.5F) {
                    float vx = (float) ((x - this.lastX) / dt);
                    float vy = (float) ((y - this.lastY) / dt);
                    float vz = (float) ((z - this.lastZ) / dt);
                    // 机体瞬移（区块重载 / 传送包）会让两帧位移变成几百格：这种样本不能当速度用，
                    // 否则碎片会以离谱的初速被甩出去
                    if (vx * vx + vy * vy + vz * vz < MAX_BODY_SPEED * MAX_BODY_SPEED) {
                        this.vx = vx;
                        this.vy = vy;
                        this.vz = vz;
                        this.hasMotion = true;
                    }
                }
            }
            this.lastX = x;
            this.lastY = y;
            this.lastZ = z;
            this.lastT = t;
            // 触地 = 机体底面贴近脚下的支撑方块。硬着陆那一下竖直速度还在 ±6 格/秒量级，
            // 不能附加速度门限，否则二次解体会晚到「弹起来再落下」之后（约 0.5 秒）。
            // 用逐方块碰撞而不是高度图：高度图给的是该列最高方块，机体钻到树冠 / 屋檐 / 桥下时会被误判成已触地。
            boolean near = false;
            for (int i = 0; i < 5 && !near; i++) {
                double ox = i == 1 ? GROUND_PROBE : i == 2 ? -GROUND_PROBE : 0.0D;
                double oz = i == 3 ? GROUND_PROBE : i == 4 ? -GROUND_PROBE : 0.0D;
                float support = supportY(level, x + ox, y, z + oz);
                near = !Float.isNaN(support) && y - support <= GROUND_EPS;
            }
            if (near && !this.grounded) {
                this.impactT = t;
            }
            this.grounded = near;
        }

        /** 这块碎片现在是否该脱离。 */
        boolean ready(Frag f, float t) {
            if (!this.hasMotion) {
                return false;   // 至少要两帧位置样本才能估出机体速度
            }
            if (!f.atImpact) {
                return true;
            }
            return this.impactT >= 0.0F
                    ? t >= this.impactT
                    : t >= this.totalSeconds * IMPACT_FALLBACK;
        }
    }

    /** 一块解体碎片（区域或整件部件）。 */
    private static final class Frag {
        final String[] parts;
        final boolean whole;
        final boolean atImpact;
        final float x0;
        final float y0;
        final float z0;
        final float x1;
        final float y1;
        final float z1;
        /** 枢轴（模型空间）。 */
        final float px;
        final float py;
        final float pz;
        /** 击毁瞬间脱离：机体轴分离速度（格/秒）。 */
        final float sx;
        final float sy;
        final float sz;
        /** 触地脱离：水平外抛 / 竖直上抛速度（格/秒）。 */
        final float out;
        final float up;
        /** 自转轴（机体轴）与角速度（弧度/秒）。 */
        final float ax;
        final float ay;
        final float az;
        final float spin;

        // ---- 运行态（世界空间）----
        boolean detached;
        float wx;
        float wy;
        float wz;
        float vx;
        float vy;
        float vz;
        /** 脱离瞬间的姿态；落地瞬间的姿态与「放平后」的目标姿态。 */
        final Quaternionf q0 = new Quaternionf();
        final Quaternionf qLand = new Quaternionf();
        final Quaternionf qFlat = new Quaternionf();
        float spinAngle;
        /** 脱离后经过的秒数 / 落地时刻（未落地为 −1）。 */
        float age;
        float landAge = -1.0F;
        boolean landed;

        Frag(Spec s, IcbmMesh mesh, int seed) {
            this.parts = s.parts;
            this.whole = s.whole;
            this.atImpact = s.atImpact;
            this.x0 = s.box[0];
            this.y0 = s.box[1];
            this.z0 = s.box[2];
            this.x1 = s.box[3];
            this.y1 = s.box[4];
            this.z1 = s.box[5];
            this.sx = s.vx;
            this.sy = s.vy;
            this.sz = s.vz;
            this.out = s.out;
            this.up = s.up;
            if (s.whole) {
                IcbmMesh.Part anchor = mesh.part(s.parts[0]);
                // 整件碎片绕部件自己的包围盒中心转（旋翼要绕盘面法线自转，用区域盒中心会让盘面进动）
                this.px = anchor.centerX;
                this.py = anchor.centerY;
                this.pz = anchor.centerZ;
            } else {
                this.px = (s.box[0] + s.box[3]) * 0.5F;
                this.py = (s.box[1] + s.box[4]) * 0.5F;
                this.pz = (s.box[2] + s.box[5]) * 0.5F;
            }
            // 自转轴：默认取「分离方向 × 机体上轴」，让碎片像被扯下来那样翻；规则里给了轴就用规则里的
            float ax = s.axis == null ? s.vz : s.axis[0];
            float ay = s.axis == null ? 0.0F : s.axis[1];
            float az = s.axis == null ? -s.vx : s.axis[2];
            if (s.axis == null) {
                // 冲击脱离没有机体轴分离速度：按枢轴的水平方位取切向轴
                if (s.atImpact) {
                    ax = this.pz;
                    az = -this.px;
                }
                ax += (hash01(seed + 3) - 0.5F) * 0.6F;
                ay += (hash01(seed + 5) - 0.5F) * 0.9F;
                az += (hash01(seed + 7) - 0.5F) * 0.6F;
            }
            float len = (float) Math.sqrt(ax * ax + ay * ay + az * az);
            if (len < 1.0E-5F) {
                ax = 1.0F;
                ay = 0.0F;
                az = 0.0F;
                len = 1.0F;
            }
            this.ax = ax / len;
            this.ay = ay / len;
            this.az = az / len;
            this.spin = (hash01(seed + 11) < 0.5F ? -1.0F : 1.0F)
                    * s.spin * (0.75F + 0.5F * hash01(seed + 13));
        }

        boolean contains(float x, float y, float z) {
            return x >= this.x0 && x <= this.x1
                    && y >= this.y0 && y <= this.y1
                    && z >= this.z0 && z <= this.z1;
        }
    }

    /**
     * 解体规则。
     * @param parts 参与该碎片的部件名。整件碎片（{@code whole}）隐藏这些部件；区域碎片（带 {@code box}）从主体剔除盒内三角形、并把盒内三角形画成碎片。
     *              区域碎片的部件名决定「碎片由哪些部件的盒内三角形组成」，剔除则对所有部件生效 —— 所以盒必须避开不该被切走的部件。
     * @param atImpact false = 击毁瞬间脱离（用 {@code vx/vy/vz} 机体轴分离速度），true = 触地瞬间脱离（用 {@code out/up}）
     * @param axis 自转轴（机体轴）；null = 由分离方向推
     */
    private record Spec(String[] parts, boolean whole, boolean atImpact, float[] box,
                        float vx, float vy, float vz, float out, float up, float spin,
                        float[] axis) {

        static Spec kill(String[] parts, boolean whole, float[] box,
                         float vx, float vy, float vz, float spin) {
            return new Spec(parts, whole, false, box, vx, vy, vz, 0.0F, 0.0F, spin, null);
        }

        static Spec killAxis(String[] parts, boolean whole, float[] box,
                             float vx, float vy, float vz, float spin, float[] axis) {
            return new Spec(parts, whole, false, box, vx, vy, vz, 0.0F, 0.0F, spin, axis);
        }

        static Spec impact(String[] parts, boolean whole, float[] box,
                           float out, float up, float spin) {
            return new Spec(parts, whole, true, box, 0.0F, 0.0F, 0.0F, out, up, spin, null);
        }
    }

    /**
     * 取残骸状态；首次调用时按机型和本地首帧时刻建表。
     *
     * 「本地首帧」是客户端唯一能拿到的时间零点：服务端不额外发计时包，进视距较晚的玩家会看到稍快的重播，与旧实现同一取舍，成本为零。
     */
    public static State state(Entity e) {
        State st = STATES.get(e);
        if (st != null) {
            return st;
        }
        ClientLevel level = Minecraft.getInstance().level;
        int now = level == null ? 0 : (int) level.getGameTime();
        st = build(e, now);
        STATES.put(e, st);
        return st;
    }

    /** 燃烧进度（0..1），供火焰 / 烟 / 焦黑共用。 */
    public static float progress(Entity e) {
        return state(e).progress();
    }

    private static State build(Entity e, int now) {
        IcbmMesh mesh = meshOf(e);
        List<Frag> frags = new ArrayList<>(8);
        if (mesh != null) {
            List<Spec> specs = specsFor(e);
            int seed = e.getId() * 131;
            for (Spec s : specs) {
                if (s.whole && mesh.part(s.parts[0]) == null) {
                    continue;
                }
                frags.add(new Frag(s, mesh, seed += 7919));
            }
        }
        return new State(now, WreckFx.burnTicks(e), frags);
    }

    /**
     * 各机型的解体规则：击毁瞬间先掉「被打散」的外翼 / 鸭翼 / 平尾 / 垂尾 / 座舱盖，触地时再摔断内翼、机头与尾段。
     *
     * 区域盒来自烘焙网格的三角形分布实测（见 {@code WreckShell} 的 box 注释）：F-22 / J-20 / B-2 的机翼烘在 {@code body} 里只能按模型空间 AABB 切；F-14 的机翼是独立部件
     * （可变后掠翼），整件拆更干净；F-22 / F-14 的襟翼与机翼必须同组，否则翼被撕走后襟翼会悬在半空。
     */
    private static List<Spec> specsFor(Entity e) {
        List<Spec> out = new ArrayList<>(14);
        if (e instanceof F22Entity) {
            // 机体 x ±7.00 / z −9.65..8.87；外翼 x<-4.40 切走 62 片 body + 10 片 flapL
            out.add(Spec.kill(new String[]{"body", "flapL"}, false,
                    new float[]{-7.0F, 1.0F, -3.2F, -4.4F, 3.2F, 8.9F},
                    -8.0F, 4.5F, 2.0F, 2.6F));
            out.add(Spec.kill(new String[]{"body", "flapR"}, false,
                    new float[]{4.4F, 1.0F, -3.2F, 7.0F, 3.2F, 8.9F},
                    8.0F, 4.5F, 2.0F, 2.6F));
            out.add(Spec.kill(new String[]{"stabL"}, true,
                    new float[]{-4.6F, 2.1F, 5.9F, -2.07F, 2.21F, 9.65F},
                    -5.5F, 5.0F, 4.5F, 4.2F));
            out.add(Spec.kill(new String[]{"stabR"}, true,
                    new float[]{2.07F, 2.1F, 5.9F, 4.6F, 2.21F, 9.65F},
                    5.5F, 5.0F, 4.5F, 4.2F));
            out.add(Spec.kill(new String[]{"rudderL"}, true,
                    new float[]{-3.06F, 2.74F, 5.71F, -1.62F, 5.34F, 7.59F},
                    -4.0F, 8.0F, 4.0F, 3.8F));
            out.add(Spec.kill(new String[]{"rudderR"}, true,
                    new float[]{1.62F, 2.74F, 5.71F, 3.06F, 5.34F, 7.59F},
                    4.0F, 8.0F, 4.0F, 3.8F));
            out.add(Spec.kill(new String[]{"canopy"}, true,
                    new float[]{-0.47F, 2.36F, -7.61F, 0.47F, 3.52F, -4.14F},
                    1.0F, 12.0F, -5.0F, 5.0F));
            // 触地：内翼（含襟翼与平尾根部的盒内三角形）+ 机头 + 尾段
            out.add(Spec.impact(new String[]{"body", "flapL", "stabL"}, false,
                    new float[]{-4.4F, 1.0F, 0.6F, -2.2F, 3.2F, 6.2F}, 8.0F, 10.0F, 3.4F));
            out.add(Spec.impact(new String[]{"body", "flapR", "stabR"}, false,
                    new float[]{2.2F, 1.0F, 0.6F, 4.4F, 3.2F, 6.2F}, 8.0F, 10.0F, 3.4F));
            out.add(Spec.impact(new String[]{"body"}, false,
                    new float[]{-1.4F, 1.0F, -9.7F, 1.4F, 4.0F, -8.1F}, 4.0F, 7.0F, 2.8F));
            out.add(Spec.impact(new String[]{"body"}, false,
                    new float[]{-1.9F, 1.0F, 6.7F, 1.9F, 4.0F, 8.9F}, 4.0F, 6.0F, 2.8F));
        } else if (e instanceof J20Entity) {
            // 机体 x ±4.75 / z ±6.83；外翼 x<-2.95 切走 102 片 body
            out.add(Spec.kill(new String[]{"body"}, false,
                    new float[]{-4.75F, 0.5F, -2.2F, -2.95F, 2.5F, 6.9F},
                    -7.5F, 4.0F, 2.0F, 2.8F));
            out.add(Spec.kill(new String[]{"body"}, false,
                    new float[]{2.95F, 0.5F, -2.2F, 4.75F, 2.5F, 6.9F},
                    7.5F, 4.0F, 2.0F, 2.8F));
            out.add(Spec.kill(new String[]{"canardL"}, true,
                    new float[]{-2.75F, 1.28F, -2.59F, -1.26F, 1.92F, -0.67F},
                    -4.5F, 5.5F, -3.5F, 4.6F));
            out.add(Spec.kill(new String[]{"canardR"}, true,
                    new float[]{1.25F, 1.28F, -2.59F, 2.75F, 1.92F, -0.67F},
                    4.5F, 5.5F, -3.5F, 4.6F));
            out.add(Spec.kill(new String[]{"rudderL"}, true,
                    new float[]{-2.45F, 1.83F, 4.10F, -1.54F, 3.60F, 6.41F},
                    -3.5F, 7.5F, 4.0F, 3.8F));
            out.add(Spec.kill(new String[]{"rudderR"}, true,
                    new float[]{1.54F, 1.83F, 4.10F, 2.45F, 3.60F, 6.41F},
                    3.5F, 7.5F, 4.0F, 3.8F));
            // 座舱盖：框架与玻璃同组（否则只拆玻璃会留下悬空框架）
            out.add(Spec.kill(new String[]{"canopy", "canopyFrame"}, true,
                    new float[]{-0.58F, 1.34F, -5.26F, 0.58F, 2.31F, -2.25F},
                    1.0F, 11.5F, -5.0F, 5.0F));
            // 触地：内翼 + 左右平尾 + 机头雷达罩 + 尾喷口
            out.add(Spec.impact(new String[]{"body"}, false,
                    new float[]{-2.95F, 0.5F, 1.2F, -1.6F, 2.5F, 5.2F}, 8.0F, 10.0F, 3.4F));
            out.add(Spec.impact(new String[]{"body"}, false,
                    new float[]{1.6F, 0.5F, 1.2F, 2.95F, 2.5F, 5.2F}, 8.0F, 10.0F, 3.4F));
            out.add(Spec.impact(new String[]{"body"}, false,
                    new float[]{-2.95F, 0.7F, 5.25F, -1.65F, 1.92F, 6.9F}, 6.5F, 8.0F, 3.8F));
            out.add(Spec.impact(new String[]{"body"}, false,
                    new float[]{1.65F, 0.7F, 5.25F, 2.95F, 1.92F, 6.9F}, 6.5F, 8.0F, 3.8F));
            out.add(Spec.impact(new String[]{"body"}, false,
                    new float[]{-1.1F, 0.5F, -6.9F, 1.1F, 2.5F, -5.7F}, 4.0F, 7.0F, 2.8F));
            out.add(Spec.impact(new String[]{"body"}, false,
                    new float[]{-1.6F, 0.5F, 5.9F, 1.6F, 2.5F, 6.9F}, 4.0F, 6.0F, 2.8F));
        } else if (e instanceof F14Entity) {
            // 整件机翼：后掠翼是独立部件（渲染器还会按后掠角旋转，区域切会与主体错位），拆走后保留全动平尾与垂尾。
            // 襟翼必须同组：只拆 wingL/R 会让 flapL/R 悬在空中。
            out.add(Spec.kill(new String[]{"wingL", "flapL"}, true,
                    new float[]{-7.0F, 1.6F, 0.2F, -1.7F, 1.85F, 3.1F},
                    -8.5F, 4.5F, 2.0F, 3.0F));
            out.add(Spec.kill(new String[]{"wingR", "flapR"}, true,
                    new float[]{1.7F, 1.6F, 0.2F, 7.0F, 1.85F, 3.1F},
                    8.5F, 4.5F, 2.0F, 3.0F));
            out.add(Spec.kill(new String[]{"rudderL"}, true,
                    new float[]{-1.36F, 1.89F, 5.51F, -0.91F, 3.35F, 6.89F},
                    -3.8F, 8.0F, 3.8F, 3.8F));
            out.add(Spec.kill(new String[]{"rudderR"}, true,
                    new float[]{0.99F, 1.89F, 5.52F, 1.33F, 3.34F, 6.88F},
                    3.8F, 8.0F, 3.8F, 3.8F));
            out.add(Spec.kill(new String[]{"canopyGlass"}, true,
                    new float[]{-0.32F, 1.31F, -5.08F, 0.32F, 2.63F, -1.34F},
                    1.0F, 11.5F, -4.5F, 5.0F));
            // 触地：平尾 + 机头 + 尾段
            out.add(Spec.impact(new String[]{"stabL"}, true,
                    new float[]{-3.39F, 1.32F, 3.79F, -1.39F, 1.41F, 6.45F}, 6.5F, 8.0F, 3.8F));
            out.add(Spec.impact(new String[]{"stabR"}, true,
                    new float[]{1.39F, 1.32F, 3.79F, 3.39F, 1.41F, 6.45F}, 6.5F, 8.0F, 3.8F));
            out.add(Spec.impact(new String[]{"body"}, false,
                    new float[]{-1.0F, 0.0F, -6.95F, 1.0F, 3.7F, -5.7F}, 4.0F, 7.0F, 2.8F));
            out.add(Spec.impact(new String[]{"body"}, false,
                    new float[]{-1.5F, 0.0F, 5.9F, 1.5F, 3.7F, 6.95F}, 4.0F, 6.0F, 2.8F));
        } else if (e instanceof B2BomberEntity) {
            // 飞翼机体 x ±11.00 / z ±4.61：外翼 x<-7.2 切走 418 片，中翼 x∈[-7.2,-3.6] 切走 257 片
            out.add(Spec.kill(new String[]{"body"}, false,
                    new float[]{-11.0F, 0.5F, -4.7F, -7.2F, 2.5F, 4.7F},
                    -8.0F, 4.5F, 1.8F, 2.4F));
            out.add(Spec.kill(new String[]{"body"}, false,
                    new float[]{7.2F, 0.5F, -4.7F, 11.0F, 2.5F, 4.7F},
                    8.0F, 4.5F, 1.8F, 2.4F));
            out.add(Spec.impact(new String[]{"body"}, false,
                    new float[]{-7.2F, 0.5F, -4.7F, -3.6F, 2.5F, 4.7F}, 7.5F, 9.5F, 3.2F));
            out.add(Spec.impact(new String[]{"body"}, false,
                    new float[]{3.6F, 0.5F, -4.7F, 7.2F, 2.5F, 4.7F}, 7.5F, 9.5F, 3.2F));
            // 机头段带前起落架（盒内有 70 片 gear 三角形）：随前机身一起摔出去，不会凭空消失
            out.add(Spec.impact(new String[]{"body", "gear"}, false,
                    new float[]{-2.4F, 0.5F, -4.7F, 2.4F, 2.5F, -3.3F}, 4.0F, 7.0F, 2.6F));
            out.add(Spec.impact(new String[]{"body"}, false,
                    new float[]{-2.6F, 0.5F, 3.2F, 2.6F, 2.5F, 4.7F}, 4.0F, 6.0F, 2.6F));
        } else if (e instanceof Mh60Entity) {
            // 旋翼盘整体被打飞：绕盘面法线自转，落地后逐渐停转（盒 = tools/mh60_bake 实测的 rotor 部件包围盒）
            out.add(Spec.killAxis(new String[]{"rotor"}, true,
                    new float[]{-9.4F, 3.3F, -13.1F, 9.4F, 4.7F, 5.6F},
                    2.8F, 4.4F, 0.0F, 7.0F, new float[]{0.0F, 1.0F, 0.0F}));
        } else if (e instanceof Ah64Entity) {
            // 旋翼盘整体被打飞：绕盘面法线自转，落地后逐渐停转
            out.add(Spec.killAxis(new String[]{"rotor"}, true,
                    new float[]{-5.5F, 2.3F, -7.34F, 5.5F, 3.76F, 3.63F},
                    2.8F, 4.4F, 0.0F, 7.0F, new float[]{0.0F, 0.996F, 0.087F}));
        }
        return out;
    }

    // ------------------------------------------------------------------ 绘制

    /**
     * 推进碎片积分并画出这架残骸的所有解体碎片（必须在主体绘制之后、同一份 pose 之内调用）。
     * @param e 残骸实体
     * @param mesh 该实体的网格
     * @param vc 与主体同一个 {@code VertexConsumer}（同贴图同渲染类型）
     * @param light 光照图（碎片同样走残骸的焦黑/自发光规则）
     * @param partial 帧内插值（碎片位置逐帧连续）
     */
    public static void draw(Entity e, IcbmMesh mesh, PoseStack pose,
                            VertexConsumer vc, int light, float partial) {
        State st = STATES.get(e);
        if (st == null || st.frags.isEmpty()) {
            return;
        }
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            return;
        }
        float t = st.elapsed(partial);
        if (t <= 0.001F) {
            return;
        }
        double ex = Mth.lerp(partial, e.xo, e.getX());
        double ey = Mth.lerp(partial, e.yo, e.getY());
        double ez = Mth.lerp(partial, e.zo, e.getZ());
        st.track(level, ex, ey, ez, t);

        float scale = e instanceof Ah64Entity && !(e instanceof Mh60Entity)
                ? (float) Ah64Entity.MODEL_SCALE : 1.0F;
        // 渲染器同源的机体姿态（世界系）与它的逆：世界位移 / 姿态要换算回模型空间
        Quaternionf rot = orientation(e, partial, SCRATCH_Q);
        Quaternionf inv = SCRATCH_Q2.set(rot).invert();

        float dt = st.simT < 0.0F ? 0.0F : Mth.clamp(t - st.simT, 0.0F, MAX_FRAME_DT);
        st.simT = t;

        for (int i = 0; i < st.frags.size(); i++) {
            Frag f = st.frags.get(i);
            if (!f.detached) {
                if (!st.ready(f, t)) {
                    continue;
                }
                detach(f, st, ex, ey, ez, rot, scale);
            }
            if (dt > 0.0F) {
                integrate(f, level, dt);
            }
            drawFrag(f, mesh, pose, vc, light, ex, ey, ez, inv, scale);
        }
    }

    /** 脱离：记下此刻的世界位置 / 速度 / 姿态，整件碎片同时登记到隐藏集合。 */
    private static void detach(Frag f, State st, double ex, double ey, double ez,
                               Quaternionf rot, float scale) {
        f.detached = true;
        Vector3f p = rot.transform(SCRATCH.set(f.px * scale, f.py * scale, f.pz * scale));
        f.wx = (float) (ex + p.x);
        f.wy = (float) (ey + p.y);
        f.wz = (float) (ez + p.z);
        f.q0.set(rot);
        if (f.atImpact) {
            // 外抛方向 = 枢轴相对机体中心的水平方位（世界系）
            Vector3f d = rot.transform(SCRATCH.set(f.px, 0.0F, f.pz));
            d.y = 0.0F;
            float len = d.length();
            if (len < 1.0E-3F) {
                d.set(1.0F, 0.0F, 0.0F);
            } else {
                d.div(len);
            }
            f.vx = st.vx * 0.35F + d.x * f.out;
            f.vy = Math.max(st.vy, 0.0F) * 0.35F + f.up;
            f.vz = st.vz * 0.35F + d.z * f.out;
        } else {
            Vector3f d = rot.transform(SCRATCH.set(f.sx, f.sy, f.sz));
            f.vx = st.vx + d.x;
            f.vy = st.vy + d.y;
            f.vz = st.vz + d.z;
        }
        if (f.whole) {
            for (String name : f.parts) {
                st.hidden.add(name);
            }
        }
    }

    /** 碎片积分：空中受重力 + 二次阻力，触地后贴地滑行、停转并放平。 */
    private static void integrate(Frag f, ClientLevel level, float dt) {
        float remain = dt;
        while (remain > 1.0E-5F) {
            float h = Math.min(remain, MAX_STEP);
            remain -= h;
            f.age += h;
            double px = f.wx;
            double py = f.wy;
            double pz = f.wz;
            if (f.landed) {
                float k = (float) Math.exp(-SKID * h);
                f.vx *= k;
                f.vz *= k;
            } else {
                // 顺序与服务端 airStep 一致：先阻力、后重力。写成「先减重力再乘阻力」时离散映射没有不动点，
                // 速度会在终端值附近来回抖（离线探针实测 27.7 ↔ 28.9 格/秒）。
                float keep = dragKeep(length(f.vx, f.vy, f.vz), h);
                f.vx *= keep;
                f.vy = f.vy * keep - GRAVITY * h;
                f.vz *= keep;
                f.spinAngle += f.spin * h;
            }
            f.wx += f.vx * h;
            f.wy += f.vy * h;
            f.wz += f.vz * h;

            if (!f.landed) {
                // 撞墙：水平方向撞进实心方块 → 退回并清零水平速度（不穿墙）。
                // 高速继承速度下一个子步能走 1 格以上，所以终点之外再查一次中点。
                boolean blocked = solidAt(level, f.wx, f.wy, f.wz)
                        || solidAt(level, (px + f.wx) * 0.5D, f.wy, (pz + f.wz) * 0.5D);
                if (blocked && !solidAt(level, px, py, pz)) {
                    f.wx = (float) px;
                    f.wz = (float) pz;
                    f.vx = 0.0F;
                    f.vz = 0.0F;
                }
                float support = supportY(level, f.wx, f.wy, f.wz);
                if (!Float.isNaN(support) && f.wy <= support + REST) {
                    f.wy = support + REST;
                    f.landed = true;
                    f.landAge = f.age;
                    f.vy = 0.0F;
                    flatten(f);
                } else if (f.wy < level.getMinBuildHeight() - 16.0D) {
                    // 掉出世界：原地冻结，不再参与积分
                    f.landed = true;
                    f.landAge = f.age;
                    f.vx = 0.0F;
                    f.vy = 0.0F;
                    f.vz = 0.0F;
                    flatten(f);
                }
            } else {
                float support = supportY(level, f.wx, f.wy, f.wz);
                if (Float.isNaN(support)) {
                    // 滑出边缘：重新开始下落
                    f.landed = false;
                    f.landAge = -1.0F;
                    f.vy = 0.0F;
                } else if (support > f.wy + 0.35F) {
                    // 滑行撞上台阶 / 墙：停在原地
                    f.wx = (float) px;
                    f.wz = (float) pz;
                    f.vx = 0.0F;
                    f.vz = 0.0F;
                } else {
                    f.wy = support + REST;
                }
            }
        }
    }

    /**
     * 脚下支撑面的高度：在 {@code [y+SUPPORT_UP, y−SUPPORT_DOWN]} 内自上而下找第一块有碰撞形状的方块，返回它的顶面；找不到返回 {@code NaN}。
     *
     * 为什么不能用高度图（{@code Heightmap.MOTION_BLOCKING}）：高度图给的是该列**最高**的方块。碎片飞过树冠、屋檐、桥下时，列顶远高于碎片自己，
     * 旧判据 {@code y <= 列顶} 立刻成立，碎片被直接吸到树顶 / 屋檐上悬在半空 —— 这就是「碎片挂在空中不落下来」的来源。
     */
    private static float supportY(ClientLevel level, double x, double y, double z) {
        BlockPos.MutableBlockPos pos = SCRATCH_POS;
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        int top = Mth.floor(y + SUPPORT_UP);
        int bottom = Mth.floor(y - SUPPORT_DOWN);
        for (int by = top; by >= bottom; by--) {
            if (by > y + 0.3D) {
                continue;   // 方块整个在碎片头顶：那是天花板 / 树冠，不是支撑面
            }
            pos.set(bx, by, bz);
            BlockState state = level.getBlockState(pos);
            if (state.isAir()) {
                continue;
            }
            VoxelShape shape = state.getCollisionShape(level, pos);
            if (shape.isEmpty()) {
                continue;
            }
            return by + (float) shape.max(Direction.Axis.Y);
        }
        return Float.NaN;
    }

    /** 该点所在方块是否有碰撞形状。 */
    private static boolean solidAt(ClientLevel level, double x, double y, double z) {
        BlockPos.MutableBlockPos pos = SCRATCH_POS;
        pos.set(Mth.floor(x), Mth.floor(y), Mth.floor(z));
        BlockState state = level.getBlockState(pos);
        return !state.isAir() && !state.getCollisionShape(level, pos).isEmpty();
    }

    /**
     * 落地瞬间求出「放平」目标姿态：把模型上轴转到离它最近的世界 ±Y（翼面躺平、垂尾侧躺、机头段趴着）。
     *
     * 不放平的话，碎片会按落地瞬间的随机姿态冻结：翼尖可能插进地里一格多，或者整片悬在半空。
     */
    private static void flatten(Frag f) {
        f.qLand.set(f.q0).mul(SCRATCH_Q4.rotationAxis(f.spinAngle, f.ax, f.ay, f.az));
        Vector3f up = f.qLand.transform(SCRATCH.set(0.0F, 1.0F, 0.0F));
        float ty = up.y >= 0.0F ? 1.0F : -1.0F;
        // 旋转轴 = up × target，角度 = atan2(|cross|, dot)
        float cx = up.y * 0.0F - up.z * ty;
        float cy = up.z * 0.0F - up.x * 0.0F;
        float cz = up.x * ty - up.y * 0.0F;
        float sin = length(cx, cy, cz);
        float cos = up.y * ty;
        if (sin < 1.0E-5F) {
            f.qFlat.set(f.qLand);
            return;
        }
        f.qFlat.rotationAxis((float) Math.atan2(sin, cos), cx / sin, cy / sin, cz / sin)
                .mul(f.qLand);
    }

    /** 把一块碎片画进实体当前的模型空间：世界位移与姿态先换算回模型空间，再绕自身枢轴自转。 */
    private static void drawFrag(Frag f, IcbmMesh mesh, PoseStack pose, VertexConsumer vc,
                                int light, double ex, double ey, double ez,
                                Quaternionf inv, float scale) {
        Vector3f d = inv.transform(SCRATCH2.set(
                (float) (f.wx - ex), (float) (f.wy - ey), (float) (f.wz - ez)));
        if (scale != 1.0F) {
            d.div(scale);
        }
        // 自转四元数必须用独立临时量：inv 就是 SCRATCH_Q2，先算自转会把逆姿态覆盖掉
        Quaternionf qWorld;
        if (f.landed) {
            float ease = 1.0F - (float) Math.exp(-SETTLE * Math.max(0.0F, f.age - f.landAge));
            qWorld = SCRATCH_Q3.set(f.qLand).slerp(f.qFlat, ease);
        } else {
            qWorld = SCRATCH_Q3.set(f.q0)
                    .mul(SCRATCH_Q4.rotationAxis(f.spinAngle, f.ax, f.ay, f.az));
        }
        Quaternionf qLocal = inv.mul(qWorld);
        pose.pushPose();
        pose.translate(d.x, d.y, d.z);
        pose.mulPose(qLocal);
        pose.translate(-f.px, -f.py, -f.pz);
        for (String name : f.parts) {
            IcbmMesh.Part part = mesh.part(name);
            if (part == null) {
                continue;
            }
            if (f.whole) {
                part.drawFragment(pose.last().pose(), pose.last().normal(), vc, light,
                        255, 255, 255, 255, null);
            } else {
                part.drawFragment(pose.last().pose(), pose.last().normal(), vc, light,
                        255, 255, 255, 255,
                        (cx, cy, cz, nx, ny, nz) -> !f.contains(cx, cy, cz));
            }
        }
        pose.popPose();
    }

    private static float length(float x, float y, float z) {
        return (float) Math.sqrt(x * x + y * y + z * z);
    }

    /**
     * 空中子步的阻力保留系数（纯函数；{@link #integrate} 与离线探针 {@code tools/WreckFragProbe} 共用）。
     * @param speed 当前合速度（格/秒）
     * @param h 子步长（秒）
     */
    static float dragKeep(float speed, float h) {
        return 1.0F - Math.min(MAX_DRAG_STEP, DRAG * speed * h);
    }

    /**
     * 实体姿态（与渲染器 {@code pose.mulPose(...)} 必须同源），写入 {@code dest} 并返回。
     *
     * 火焰锚点、烟团发射点、碎片脱离姿态共用这一份，避免各模块各推一套姿态。
     */
    public static Quaternionf orientation(Entity e, float partial, Quaternionf dest) {
        if (e instanceof JetCockpit jet) {
            return jet.orientationAt(partial, dest);
        }
        float yaw = Mth.rotLerp(partial, e.yRotO, e.getYRot());
        float pitch = 0.0F;
        float roll = 0.0F;
        if (e instanceof B2BomberEntity b2) {
            pitch = b2.pitch(partial);
            roll = b2.roll(partial);
        } else if (e instanceof Ah64Entity heli) {
            pitch = heli.pitch(partial);
            roll = heli.roll(partial);
        }
        // 与渲染器同一顺序：Y(180−yaw) · X(pitch) · Z(roll)
        dest.identity().rotateY((float) Math.toRadians(180.0F - yaw));
        dest.rotateX((float) Math.toRadians(pitch));
        dest.rotateZ((float) Math.toRadians(roll));
        return dest;
    }

    /** 稳定的 0..1 哈希（同一 seed 每帧返回值相同）。 */
    private static float hash01(int seed) {
        int h = seed * 0x9E3779B9;
        h ^= h >>> 15;
        h *= 0x85EBCA6B;
        h ^= h >>> 13;
        return (h & 0xFFFFFF) / 16777215.0F;
    }

    /** 诊断：当前缓存的残骸数量。 */
    public static int active() {
        return STATES.size();
    }
}
