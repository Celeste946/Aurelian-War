package chinese.steel.com.client.fx;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;

/**
 * <b>武器特效共用粒子池</b>（纯客户端）：弹着 / 爆炸 / 炮口焰的所有自绘几何都走这里，
 * 一次 {@code draw} 两个批次完成（加色发光 + alpha 烟尘）。
 *
 * <h2>为什么不用原版粒子</h2>
 * <ul>
 *   <li>原版粒子池 16k、寿命/尺寸/混合方式固定，<b>没有加色混合</b> —— 火球与火花叠不出亮度；</li>
 *   <li>服务端粒子还有 32 格广播硬限（见 {@code WeaponFxPayload} 的类注释）；</li>
 *   <li>本池零发包、零 tick 开销，逐渲染帧推进，帧率无关。</li>
 * </ul>
 *
 * <h2>时间基准</h2>
 * 用 {@code level.getGameTime() + tickDelta} 的<b>连续游戏时间</b>求每帧 dt（单位 tick），
 * 而不是真实时间：暂停时特效跟着停，切维度时整池清空。dt 上限 1 tick —— 卡顿或时间同步
 * 跳变后粒子不会瞬移。
 *
 * <h2>两批次的提交顺序</h2>
 * 先写完加色层再取烟尘层的 {@code VertexConsumer}：Iris 的 bufferSource 是 LRU 分桶，
 * <b>同时持有两个 RenderType 的 consumer 会让映射失效</b>。
 *
 * <p>几何：面向相机的 billboard（{@code camera.getLeftVector/getUpVector}），
 * 可选沿速度方向拉伸（火花）。烟雾用 18 帧图集，帧号随年龄推进。
 */
public final class FxParticles {

    /** 加色发光批次（火球 / 闪光 / 火花）。 */
    public static final byte GLOW = 0;
    /** alpha 烟尘批次（尘土环 / 上升烟团）。 */
    public static final byte SMOKE = 1;

    /** 池上限：超出后丢最旧的（6 场爆炸 + 48 个弹着同屏的峰值远低于此）。 */
    private static final int MAX = 3072;

    // ---- 烟雾图集（与 J20ExhaustFx / gen_*_texture.py 同一份布局）----
    private static final int FRAMES = 18;
    private static final int ATLAS_COLS = 6;
    private static final int FRAME_PX = 16;
    private static final int PADDING_PX = 2;
    private static final int CELL_PX = FRAME_PX + PADDING_PX * 2;
    private static final int ATLAS_W = ATLAS_COLS * CELL_PX;
    private static final int ATLAS_H = 3 * CELL_PX;

    private static final List<P> LIVE = new ArrayList<>();
    private static ClientLevel trackedLevel;
    private static double lastClock = -1.0D;
    private static int glowCount;
    private static int smokeCount;

    /** 一个粒子：位置 / 速度 / 寿命 / 尺寸与颜色曲线 / 批次。 */
    public static final class P {
        public float x;
        public float y;
        public float z;
        public float vx;
        public float vy;
        public float vz;
        /** 年龄与寿命（tick）。 */
        public float age;
        public float life;
        /** 半宽（格）：出生 → 消亡线性插值。 */
        public float size0;
        public float size1;
        public float r0;
        public float g0;
        public float b0;
        public float r1;
        public float g1;
        public float b1;
        /** 峰值 alpha（0..1）。 */
        public float alpha;
        /** 淡入占比（寿命比例，0 = 出生即满）。 */
        public float fadeIn;
        /** 尾段衰减指数：alpha ∝ (1-t)^fadePow。 */
        public float fadePow = 1.0F;
        /** 重力（格/tick²，向下为正）。 */
        public float gravity;
        /** 每 tick 速度保留比例（1 = 无阻力）。 */
        public float drag = 1.0F;
        public byte batch;
        /** 沿速度方向拉伸（火花）。 */
        public boolean stretch;
        /** 拉伸长度 = 速度 × 该值（格/tick → 格）。 */
        public float stretchLen = 1.6F;
        /**
         * 固定轴向拉伸（不随速度）：炮口焰的锥焰与侧向星芒用。
         *
         * <p>与 {@link #stretch} 的区别：轴向与半长都是常量，粒子本身不位移，
         * 画出来是「一根固定长度的光条」。轴与视线近乎平行时自动退回普通 billboard
         * （沿视线方向的拉伸在屏幕上会退化成一条零高度的缝）。
         */
        public boolean axisFixed;
        public float ax;
        public float ay;
        public float az;
        /** 固定半长（格）。 */
        public float axisHalf;
        /** 烟雾图集帧区间（0..17）。 */
        public float frame0;
        public float frame1 = FRAMES - 1;
    }

    // ------------------------------------------------------------------ 帧推进

    /**
     * 每渲染帧调用一次：算出本帧 dt（tick）并处理换维度。
     *
     * @return 本帧推进量（tick），首帧 / 暂停 / 时间回退时为 0
     */
    public static float beginFrame(WorldRenderContext ctx) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            clear();
            return 0.0F;
        }
        if (level != trackedLevel) {
            LIVE.clear();
            trackedLevel = level;
            lastClock = -1.0D;
        }
        double now = level.getGameTime() + ctx.tickDelta();
        float dt;
        if (lastClock < 0.0D || now < lastClock) {
            dt = 0.0F;
        } else {
            dt = (float) Math.min(1.0D, now - lastClock);
        }
        lastClock = now;
        return dt;
    }

    /** 推进所有粒子并统计两批次数量。 */
    public static void advance(float dt) {
        int glow = 0;
        int smoke = 0;
        for (int i = LIVE.size() - 1; i >= 0; i--) {
            P p = LIVE.get(i);
            p.age += dt;
            if (p.age >= p.life) {
                LIVE.remove(i);
                continue;
            }
            if (dt > 0.0F) {
                float f = p.drag >= 1.0F ? 1.0F
                        : (p.drag <= 0.0F ? 0.0F : (float) Math.pow(p.drag, dt));
                p.vx *= f;
                p.vz *= f;
                p.vy = p.vy * f - p.gravity * dt;
                p.x += p.vx * dt;
                p.y += p.vy * dt;
                p.z += p.vz * dt;
            }
            if (p.batch == GLOW) {
                glow++;
            } else {
                smoke++;
            }
        }
        glowCount = glow;
        smokeCount = smoke;
    }

    // ------------------------------------------------------------------ 提交

    /** 画两批次。调用前必须已 {@link #advance} 过本帧。 */
    public static void draw(WorldRenderContext ctx) {
        if (LIVE.isEmpty()) {
            return;
        }
        MultiBufferSource buffers = ctx.consumers();
        PoseStack pose = ctx.matrixStack();
        Camera camera = ctx.camera();
        if (buffers == null || pose == null || camera == null) {
            return;
        }
        Vec3 cam = camera.getPosition();
        Vec3 left = new Vec3(camera.getLeftVector());
        Vec3 up = new Vec3(camera.getUpVector());
        pose.pushPose();
        pose.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f mat = pose.last().pose();

        // ⚠️ 必须「取一批 → 写完 → 再取下一批」：Iris 的 bufferSource 是 LRU 分桶，
        //    同时持有两个 RenderType 的 VertexConsumer 会让映射失效。
        if (glowCount > 0) {
            VertexConsumer vc = buffers.getBuffer(WeaponFxRenderTypes.GLOW);
            for (P p : LIVE) {
                if (p.batch == GLOW) {
                    quad(vc, mat, p, cam, left, up);
                }
            }
        }
        if (smokeCount > 0) {
            VertexConsumer vc = buffers.getBuffer(WeaponFxRenderTypes.SMOKE);
            for (P p : LIVE) {
                if (p.batch == SMOKE) {
                    quad(vc, mat, p, cam, left, up);
                }
            }
        }
        pose.popPose();
    }

    private static void quad(VertexConsumer vc, Matrix4f mat, P p,
                             Vec3 cam, Vec3 left, Vec3 up) {
        float t = p.life <= 0.0F ? 1.0F : Mth.clamp(p.age / p.life, 0.0F, 1.0F);
        float fadeOut = p.fadePow <= 0.0F ? (1.0F - t) : (float) Math.pow(1.0F - t, p.fadePow);
        float fadeIn = p.fadeIn > 0.0F ? Math.min(1.0F, t / p.fadeIn) : 1.0F;
        float a = p.alpha * fadeIn * fadeOut;
        if (p.batch == GLOW) {
            // 光影下 HDR + Bloom 会放大加法混合，统一压 0.5（与尾焰/羽流同一份系数）。
            a *= IcbmShaderCompat.glowScale();
        }
        if (a <= 0.004F) {
            return;
        }
        float size = p.size0 + (p.size1 - p.size0) * t;
        if (size <= 1.0E-4F) {
            return;
        }
        int r = to255(p.r0 + (p.r1 - p.r0) * t);
        int g = to255(p.g0 + (p.g1 - p.g0) * t);
        int b = to255(p.b0 + (p.b1 - p.b0) * t);
        int alpha = Mth.clamp(Math.round(a * 255.0F), 0, 255);

        float u0 = 0.0F;
        float v0 = 0.0F;
        float u1 = 1.0F;
        float v1 = 1.0F;
        if (p.batch == SMOKE) {
            int frame = Mth.clamp(Math.round(p.frame0 + (p.frame1 - p.frame0) * t),
                    0, FRAMES - 1);
            int col = frame % ATLAS_COLS;
            int row = frame / ATLAS_COLS;
            u0 = (col * CELL_PX + PADDING_PX) / (float) ATLAS_W;
            v0 = (row * CELL_PX + PADDING_PX) / (float) ATLAS_H;
            u1 = u0 + FRAME_PX / (float) ATLAS_W;
            v1 = v0 + FRAME_PX / (float) ATLAS_H;
        }

        if (p.axisFixed) {
            Vec3 axis = new Vec3(p.ax, p.ay, p.az);
            Vec3 view = cam.subtract(new Vec3(p.x, p.y, p.z));
            double vl = view.length();
            if (vl > 1.0E-4D) {
                view = view.scale(1.0D / vl);
                // 轴与视线近乎平行 → 拉伸在屏幕上退化成零高度的缝：退回 billboard
                if (Math.abs(axis.dot(view)) < 0.90D) {
                    Vec3 side = axis.cross(view);
                    if (side.lengthSqr() < 1.0E-8D) {
                        side = left;
                    } else {
                        side = side.normalize();
                    }
                    double half = Math.max(p.axisHalf, size);
                    Vec3 c = new Vec3(p.x, p.y, p.z);
                    Vec3 tail = c.subtract(axis.scale(half));
                    Vec3 head = c.add(axis.scale(half));
                    vert(vc, mat, tail.add(side.scale(-size)), r, g, b, alpha, u0, v0);
                    vert(vc, mat, head.add(side.scale(-size)), r, g, b, alpha, u1, v0);
                    vert(vc, mat, head.add(side.scale(size)), r, g, b, alpha, u1, v1);
                    vert(vc, mat, tail.add(side.scale(size)), r, g, b, alpha, u0, v1);
                    return;
                }
            }
        }

        if (p.stretch) {
            Vec3 v = new Vec3(p.vx, p.vy, p.vz);
            double sp = v.length();
            if (sp > 1.0E-4D) {
                Vec3 dir = v.scale(1.0D / sp);
                double half = Math.max(size, sp * p.stretchLen) * 0.5D;
                Vec3 view = cam.subtract(new Vec3(p.x, p.y, p.z));
                Vec3 side = dir.cross(view);
                if (side.lengthSqr() < 1.0E-8D) {
                    side = left;
                } else {
                    side = side.normalize();
                }
                Vec3 c = new Vec3(p.x, p.y, p.z);
                Vec3 tail = c.subtract(dir.scale(half));
                Vec3 head = c.add(dir.scale(half));
                // 沿长度方向 u：尾 0 → 头 1；横向 v：侧 0 → 1
                vert(vc, mat, tail.add(side.scale(-size)), r, g, b, alpha, u0, v0);
                vert(vc, mat, head.add(side.scale(-size)), r, g, b, alpha, u1, v0);
                vert(vc, mat, head.add(side.scale(size)), r, g, b, alpha, u1, v1);
                vert(vc, mat, tail.add(side.scale(size)), r, g, b, alpha, u0, v1);
                return;
            }
        }

        float lx = (float) (left.x * size);
        float ly = (float) (left.y * size);
        float lz = (float) (left.z * size);
        float ux = (float) (up.x * size);
        float uy = (float) (up.y * size);
        float uz = (float) (up.z * size);
        float px = p.x;
        float py = p.y;
        float pz = p.z;
        // NEW_ENTITY：Position → Color → UV0 → UV1(overlay) → UV2(light) → Normal
        vc.vertex(mat, px - lx - ux, py - ly - uy, pz - lz - uz)
                .color(r, g, b, alpha).uv(u0, v1).overlayCoords(0, 0).uv2(240, 240)
                .normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, px + lx - ux, py + ly - uy, pz + lz - uz)
                .color(r, g, b, alpha).uv(u1, v1).overlayCoords(0, 0).uv2(240, 240)
                .normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, px + lx + ux, py + ly + uy, pz + lz + uz)
                .color(r, g, b, alpha).uv(u1, v0).overlayCoords(0, 0).uv2(240, 240)
                .normal(0.0F, 1.0F, 0.0F).endVertex();
        vc.vertex(mat, px - lx + ux, py - ly + uy, pz - lz + uz)
                .color(r, g, b, alpha).uv(u0, v0).overlayCoords(0, 0).uv2(240, 240)
                .normal(0.0F, 1.0F, 0.0F).endVertex();
    }

    private static void vert(VertexConsumer vc, Matrix4f mat, Vec3 at,
                             int r, int g, int b, int a, float u, float v) {
        vc.vertex(mat, (float) at.x, (float) at.y, (float) at.z)
                .color(r, g, b, a).uv(u, v).overlayCoords(0, 0).uv2(240, 240)
                .normal(0.0F, 1.0F, 0.0F).endVertex();
    }

    private static int to255(float f) {
        return Mth.clamp(Math.round(f * 255.0F), 0, 255);
    }

    // ------------------------------------------------------------------ 生成

    /** 加色发光粒子（火球 / 闪光 / 火花）。 */
    public static P glow(double x, double y, double z,
                         double vx, double vy, double vz,
                         float life, float size0, float size1,
                         int rgb0, int rgb1, float alpha) {
        return create(GLOW, x, y, z, vx, vy, vz, life, size0, size1, rgb0, rgb1, alpha);
    }

    /** alpha 烟尘粒子（尘土环 / 上升烟团），默认走满 18 帧图集。 */
    public static P smoke(double x, double y, double z,
                          double vx, double vy, double vz,
                          float life, float size0, float size1,
                          int rgb0, int rgb1, float alpha) {
        return create(SMOKE, x, y, z, vx, vy, vz, life, size0, size1, rgb0, rgb1, alpha);
    }

    private static P create(byte batch, double x, double y, double z,
                            double vx, double vy, double vz,
                            float life, float size0, float size1,
                            int rgb0, int rgb1, float alpha) {
        P p = new P();
        p.batch = batch;
        p.x = (float) x;
        p.y = (float) y;
        p.z = (float) z;
        p.vx = (float) vx;
        p.vy = (float) vy;
        p.vz = (float) vz;
        p.life = life;
        p.size0 = size0;
        p.size1 = size1;
        p.r0 = ((rgb0 >> 16) & 0xFF) / 255.0F;
        p.g0 = ((rgb0 >> 8) & 0xFF) / 255.0F;
        p.b0 = (rgb0 & 0xFF) / 255.0F;
        p.r1 = ((rgb1 >> 16) & 0xFF) / 255.0F;
        p.g1 = ((rgb1 >> 8) & 0xFF) / 255.0F;
        p.b1 = (rgb1 & 0xFF) / 255.0F;
        p.alpha = alpha;
        return p;
    }

    /** 入池（超出上限时丢最旧的）。返回同一个粒子，便于链式设置曲线参数。 */
    public static P add(P p) {
        if (LIVE.size() >= MAX) {
            LIVE.remove(0);
        }
        LIVE.add(p);
        return p;
    }

    /** 当前存活粒子数（诊断用）。 */
    public static int size() {
        return LIVE.size();
    }

    /** 清空整池（退服 / 换维度）。 */
    public static void clear() {
        LIVE.clear();
        trackedLevel = null;
        lastClock = -1.0D;
        glowCount = 0;
        smokeCount = 0;
    }

    private FxParticles() {
    }
}
