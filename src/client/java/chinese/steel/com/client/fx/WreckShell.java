package chinese.steel.com.client.fx;

import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.JetCockpit;
import chinese.steel.com.entity.WreckFx;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * <b>残骸状态中枢（客户端）</b> —— 燃烧进度、机体尺寸、区域解体，三者共用一份
 * 按实体弱键缓存的状态，避免每个特效模块各算一遍、各记一套「首帧时刻」。
 *
 * <h2>为什么需要它</h2>
 * 旧实现里燃烧进度只存在于 {@code WreckFireFx.FIRST_SEEN}，焦黑是布尔开关、
 * 火焰半径是手写常量、解体根本不存在。现在：
 * <ul>
 *   <li>{@link #progress(Entity)} —— 统一的 0..1 时间轴，火焰 / 烟 / 焦黑 / 解体全读它；</li>
 *   <li>{@link #extents(Entity)} —— 从烘焙网格包围盒推真实翼展与机高，
 *       替代 {@code getBbWidth()*0.5} 那种「火焰只盖住机身中线」的估算；</li>
 *   <li>{@link #cut()} / {@link #hidden()} —— 被拆走的网格区域与整件部件，
 *       由 {@code IcbmMesh} 在主体绘制时剔除；</li>
 *   <li>{@link #draw} —— 用<b>同一份几何</b>把拆走的部分画成飞出的碎片（零新资产）。</li>
 * </ul>
 *
 * <h2>碎片为什么是「闭式解」而不是逐帧积分</h2>
 * 位置只由「撞击后经过的秒数」决定（{@code p = v₀t + ½gt²}），不保存速度状态。
 * 这样任何一帧、任何帧率下算出的结果都一致，重进视距也不会跳变；
 * 落地时刻一次性解出后冻结，后续只是姿态停转。
 *
 * <h2>为什么偏移量要换到模型空间</h2>
 * 碎片在<b>世界空间</b>飞（受重力），但绘制时 pose 已被实体姿态旋转过。
 * 直接把世界位移 {@code d} 塞进 {@code pose.translate} 会沿机体轴飞出去 ——
 * 必须用姿态四元数的逆把 {@code d} 转回模型空间（{@code d_m = R⁻¹·d}）。
 */
public final class WreckShell {

    /** 碎片重力（格/秒²）。 */
    private static final float GRAVITY = 9.0F;

    /** 状态表：客户端实体 → 残骸状态（弱键，实体移除后自动回收）。 */
    private static final Map<Entity, State> STATES = new WeakHashMap<>();

    /** 网格包围盒缓存（按网格 id）。 */
    private static final Map<String, Extents> EXTENTS = new HashMap<>();

    /** 一次性临时对象，避免逐帧分配。 */
    private static final Vector3f SCRATCH = new Vector3f();
    private static final Quaternionf SCRATCH_Q = new Quaternionf();

    private WreckShell() {
    }

    // ------------------------------------------------------------------ 尺寸

    /** 机体在模型空间的真实尺寸（格）。 */
    public record Extents(float halfSpan, float halfLen, float top, float bottom) {
    }

    /**
     * 机体尺寸：优先读烘焙网格包围盒，网格未加载时退回 {@link WreckFx} 的常量。
     *
     * <p>这一步是「火焰只盖住机身」问题的根：F-22 实体 hitbox 宽 5.5、真实翼展 14，
     * 用 hitbox 推半径会差 2.5 倍。网格包围盒是唯一权威来源。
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
        private final IcbmMesh.Part.TriFilter cut;
        private final Set<String> hidden;
        private final List<Frag> frags;

        State(int firstTick, int duration, IcbmMesh.Part.TriFilter cut,
              Set<String> hidden, List<Frag> frags) {
            this.firstTick = firstTick;
            this.duration = Math.max(1, duration);
            this.totalSeconds = this.duration / 20.0F;
            this.cut = cut;
            this.hidden = hidden;
            this.frags = frags;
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

        public IcbmMesh.Part.TriFilter cut() {
            return this.cut;
        }

        public Set<String> hidden() {
            return this.hidden;
        }
    }

    /** 一块解体碎片（区域或整件部件）。 */
    private static final class Frag {
        final String[] parts;
        final boolean whole;
        final float x0;
        final float y0;
        final float z0;
        final float x1;
        final float y1;
        final float z1;
        final float px;
        final float py;
        final float pz;
        final float vx;
        final float vy;
        final float spin;
        final float ax;
        final float ay;
        final float az;
        float landT = -1.0F;

        Frag(Spec s) {
            this.parts = s.parts;
            this.whole = s.whole;
            this.x0 = s.box[0];
            this.y0 = s.box[1];
            this.z0 = s.box[2];
            this.x1 = s.box[3];
            this.y1 = s.box[4];
            this.z1 = s.box[5];
            this.px = (s.box[0] + s.box[3]) * 0.5F;
            this.py = (s.box[1] + s.box[4]) * 0.5F;
            this.pz = (s.box[2] + s.box[5]) * 0.5F;
            this.vx = s.vx;
            this.vy = s.vy;
            this.spin = s.spin;
            this.ax = s.ax;
            this.ay = s.ay;
            this.az = s.az;
        }

        boolean contains(float x, float y, float z) {
            return x >= this.x0 && x <= this.x1
                    && y >= this.y0 && y <= this.y1
                    && z >= this.z0 && z <= this.z1;
        }
    }

    /**
     * 解体规则（模型空间 AABB + 初速 + 自旋）。
     *
     * @param parts 参与该碎片的部件名：区域碎片固定 {@code {"body"}}；
     *              整件碎片可以带附件（F-14 的机翼 + 襟翼必须同组，
     *              否则翼被撕走后襟翼会悬在半空）
     */
    private record Spec(String[] parts, boolean whole, float[] box,
                        float vx, float vy, float spin,
                        float ax, float ay, float az) {
    }

    /**
     * 取残骸状态；首次调用时按机型和本地首帧时刻建表。
     *
     * <p>「本地首帧」是客户端唯一能拿到的时间零点：服务端不额外发计时包，
     * 进视距较晚的玩家会看到稍快的重播 —— 与旧实现同一取舍，成本为零。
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
        List<Spec> specs = specsFor(e);
        List<Frag> frags = new ArrayList<>(specs.size());
        Set<String> hidden = new HashSet<>();
        for (Spec s : specs) {
            frags.add(new Frag(s));
            if (s.whole) {
                for (String name : s.parts) {
                    hidden.add(name);
                }
            }
        }
        IcbmMesh.Part.TriFilter cut = null;
        if (frags.stream().anyMatch(f -> !f.whole)) {
            cut = (cx, cy, cz, nx, ny, nz) -> {
                for (Frag f : frags) {
                    if (!f.whole && f.contains(cx, cy, cz)) {
                        return true;
                    }
                }
                return false;
            };
        }
        return new State(now, WreckFx.burnTicks(e), cut, Set.copyOf(hidden), frags);
    }

    /**
     * 各机型的解体规则 —— 只拆「被撕开时最显眼」的部分：
     * 外侧翼面（区域切割）或整件部件（F-14 的 wingL/R、AH-64 的旋翼）。
     *
     * <p>F-22 / J-20 / B-2 的机翼烘在 {@code body} 这个大三角形汤里，没有独立部件，
     * 只能按模型空间 AABB 切；F-14 的机翼是独立部件（可变后掠翼），整件拆更干净。
     */
    private static List<Spec> specsFor(Entity e) {
        List<Spec> out = new ArrayList<>(4);
        if (e instanceof F22Entity) {
            out.add(new Spec(new String[]{"body"}, false,
                    new float[]{-7.0F, 1.0F, -3.2F, -4.25F, 3.0F, 6.5F},
                    -4.2F, 2.6F, 3.1F, 0.25F, 0.15F, 1.0F));
            out.add(new Spec(new String[]{"body"}, false,
                    new float[]{4.25F, 1.0F, -3.2F, 7.0F, 3.0F, 6.5F},
                    4.2F, 2.6F, 3.1F, 0.25F, 0.15F, 1.0F));
        } else if (e instanceof J20Entity) {
            out.add(new Spec(new String[]{"body"}, false,
                    new float[]{-4.75F, 0.6F, -2.2F, -2.95F, 2.4F, 6.8F},
                    -4.0F, 2.4F, 2.9F, 0.2F, 0.1F, 1.0F));
            out.add(new Spec(new String[]{"body"}, false,
                    new float[]{2.95F, 0.6F, -2.2F, 4.75F, 2.4F, 6.8F},
                    4.0F, 2.4F, 2.9F, 0.2F, 0.1F, 1.0F));
        } else if (e instanceof F14Entity) {
            // 整件机翼：后掠翼是独立部件，拆走后保留全动平尾与垂尾。
            // ⚠️ 襟翼必须同组：只拆 wingL/R 会让 flapL/R 悬在空中。
            out.add(new Spec(new String[]{"wingL", "flapL"}, true,
                    new float[]{-7.0F, 1.6F, 0.2F, -1.7F, 1.85F, 3.1F},
                    -4.6F, 2.2F, 4.2F, 0.3F, 0.2F, 1.0F));
            out.add(new Spec(new String[]{"wingR", "flapR"}, true,
                    new float[]{1.7F, 1.6F, 0.2F, 7.0F, 1.85F, 3.1F},
                    4.6F, 2.2F, 4.2F, 0.3F, 0.2F, 1.0F));
        } else if (e instanceof B2BomberEntity) {
            out.add(new Spec(new String[]{"body"}, false,
                    new float[]{-11.0F, 0.6F, -4.7F, -6.6F, 2.4F, 4.7F},
                    -3.6F, 2.8F, 2.4F, 0.2F, 0.1F, 1.0F));
            out.add(new Spec(new String[]{"body"}, false,
                    new float[]{6.6F, 0.6F, -4.7F, 11.0F, 2.4F, 4.7F},
                    3.6F, 2.8F, 2.4F, 0.2F, 0.1F, 1.0F));
        } else if (e instanceof Ah64Entity) {
            // 旋翼盘整体被打飞：绕盘面法线自转，落地后逐渐停转
            out.add(new Spec(new String[]{"rotor"}, true,
                    new float[]{-5.5F, 2.3F, -7.34F, 5.5F, 3.76F, 3.63F},
                    2.8F, 4.4F, 7.0F, 0.0F, 0.996F, 0.087F));
        }
        return out;
    }

    // ------------------------------------------------------------------ 绘制

    /**
     * 画出一架残骸的所有解体碎片（必须在主体绘制之后、同一份 pose 之内调用）。
     *
     * @param e      残骸实体
     * @param mesh   该实体的网格
     * @param vc     与主体同一个 {@code VertexConsumer}（同贴图同渲染类型）
     * @param light  光照图（碎片同样走残骸的焦黑/自发光规则）
     * @param partial 帧内插值（碎片位置逐帧连续）
     */
    public static void draw(Entity e, IcbmMesh mesh, PoseStack pose,
                            com.mojang.blaze3d.vertex.VertexConsumer vc,
                            int light, float partial) {
        State st = STATES.get(e);
        if (st == null || st.frags.isEmpty()) {
            return;
        }
        Quaternionf rot = rotationOf(e, partial);
        Quaternionf inv = new Quaternionf(rot).invert();
        float t = st.seconds(partial);
        if (t <= 0.001F) {
            return;
        }
        ClientLevel level = Minecraft.getInstance().level;
        Vec3 origin = new Vec3(e.getX(), e.getY(), e.getZ());

        for (Frag f : st.frags) {
            // 枢轴：整件碎片取第一个部件的包围盒中心（旋翼要绕自己的轴自转，
            // 用区域盒中心会让盘面绕着偏心的点进动）；区域碎片用盒中心。
            IcbmMesh.Part anchor = null;
            for (String name : f.parts) {
                IcbmMesh.Part p = mesh.part(name);
                if (p != null) {
                    anchor = p;
                    break;
                }
            }
            if (anchor == null) {
                continue;
            }
            float px = f.whole ? anchor.centerX : f.px;
            float py = f.whole ? anchor.centerY : f.py;
            float pz = f.whole ? anchor.centerZ : f.pz;
            // 闭式解：世界空间位移 → 模型空间位移
            float dx = f.vx * t;
            float dy = f.vy * t - 0.5F * GRAVITY * t * t;
            float dz = 0.0F;

            // 落地判定：世界坐标下的枢轴高度低于地表即冻结下落与自旋
            if (level != null && f.landT < 0.0F && dy < -0.4F) {
                Vector3f wp = rot.transform(new Vector3f(px + dx, py + dy, pz + dz), SCRATCH);
                int groundY = level.getHeight(Heightmap.Types.MOTION_BLOCKING,
                        Mth.floor(origin.x + wp.x), Mth.floor(origin.z + wp.z));
                if (origin.y + wp.y <= groundY + 0.35D) {
                    f.landT = t;
                }
            }
            if (f.landT >= 0.0F) {
                // 落地后冻结：重新用落地时刻解一次位置，避免「穿地后弹回」
                float lt = f.landT;
                dx = f.vx * lt;
                dy = f.vy * lt - 0.5F * GRAVITY * lt * lt;
                dz = 0.0F;
            }

            SCRATCH.set(dx, dy, dz);
            inv.transform(SCRATCH);   // 世界位移 → 模型空间位移

            float spinT = f.landT >= 0.0F ? f.landT : t;
            pose.pushPose();
            pose.translate(px + SCRATCH.x, py + SCRATCH.y, pz + SCRATCH.z);
            pose.mulPose(new Quaternionf().rotationAxis(
                    f.spin * spinT, f.ax, f.ay, f.az));
            pose.translate(-px, -py, -pz);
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
    }

    /** 实体姿态（与渲染器 {@code pose.mulPose(...)} 必须同源）。 */
    private static Quaternionf rotationOf(Entity e, float partial) {
        if (e instanceof JetCockpit jet) {
            return jet.orientationAt(partial, SCRATCH_Q);
        }
        float yaw = e.getYRot();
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
        // 用单位四元数 + 连续右乘（rotateY/X/Z 是后乘），矩阵即 Ry·Rx·Rz。
        SCRATCH_Q.set(0.0F, 0.0F, 0.0F, 1.0F);
        SCRATCH_Q.rotateY((float) Math.toRadians(180.0F - yaw));
        SCRATCH_Q.rotateX((float) Math.toRadians(pitch));
        SCRATCH_Q.rotateZ((float) Math.toRadians(roll));
        return SCRATCH_Q;
    }

    /** 诊断：当前缓存的残骸数量。 */
    public static int active() {
        return STATES.size();
    }
}
