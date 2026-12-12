package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.entity.IcbmMissileEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * <b>洲际导弹尾羽 v2 —— 着色器驱动的体积烟柱</b>（纯客户端）。
 *
 * <h2>为什么要换掉原版粒子</h2>
 * 旧 {@code IcbmMissileRenderer#spawnTrail} 每 tick 生成 FLAME / LARGE_SMOKE /
 * CAMPFIRE_COSY_SMOKE 粒子：粒子是 2D 方片、寿命短、不随气流膨胀，高速飞行时
 * 只能看到一串离散小方块，既没有真实火箭发射那种「白热射流 + 翻滚浓烟柱 +
 * 地面腾起尘云」的体积感，也没有留在空中的连续尾迹。
 *
 * <h2>分层（与 icbm_plume.fsh 一一对应）</h2>
 * <table border="1">
 *   <tr><th>层</th><th>混合</th><th>形态</th></tr>
 *   <tr><td>0 白热核心焰</td><td>加色</td><td>双层开口圆锥壳，马赫钻石驻波 + 喷口 bloom</td></tr>
 *   <tr><td>1 橙黄外焰</td><td>加色</td><td>外层锥壳，GPU 径向湍流翻涌、后掠条纹</td></tr>
 *   <tr><td>2 助推烟柱</td><td>普通半透明</td><td>沿历史轨迹的软烟团，随年龄膨胀/上浮/变冷</td></tr>
 *   <tr><td>3 发射台尘云</td><td>普通半透明</td><td>贴地外扩的暖褐烟环，被火光自下方照亮</td></tr>
 *   <tr><td>4 再入等离子</td><td>加色</td><td>短锥尾迹，随再入加热值转紫白</td></tr>
 *   <tr><td>5 高空凝结尾</td><td>普通半透明</td><td>亚轨道段的稀疏冷白细线</td></tr>
 * </table>
 *
 * <h2>写实化（2026-12-06）</h2>
 * 在原有分层之上补了三处「实拍特征」：
 * <ul>
 *   <li><b>高空风切变</b>：烟团按年龄平方沿 {@link Trail#windX}/{@link Trail#windZ}
 *       漂移（近喷口≈0、柱头十几格），整根烟柱在顶端弯出去 —— 真实发射的烟柱
 *       不会笔直；每发导弹的弯向由种子固定，不会两发同姿态；</li>
 *   <li><b>温度梯度</b>：白热段只占前 1/4，之后橙 → 暗红余烬（着色器重标，
 *       旧实现整根射流保持白热，近场过曝成一整条白带）；</li>
 *   <li><b>激波节距递增</b>：马赫环越远越疏、幅度按 exp(-1.9t) 衰减，喷口 bloom
 *       只贴 1/6 段 —— 旧的常数节距 + 高增益在近场糊成一片。</li>
 * </ul>
 *
 * <h2>轨迹历史</h2>
 * 客户端 tick 按实体真实位移采样一条 ring buffer（{@value #MAX_POINTS} 点），
 * 每点带出生 tick / 阶段 / 加热值。烟团<b>留在世界里</b>而不是跟着弹体走，
 * 因此导弹飞出实体追踪范围后烟柱仍会在原地继续膨胀消散 —— 这是真实尾迹的
 * 关键。弹体只负责近场附着火焰。
 *
 * <h2>光影兼容</h2>
 * 自研程序未加载 / Iris 或 OptiFine 光影启用时走原版发光实体程序：同一份几何，
 * 换颜色贴图、顶点写满亮 UV2，颜色由 CPU 顶点色提供，CPU 端每帧重算烟团形态
 * 保证兼容路径也有翻涌与消散。{@code -Dicbm.plume.compat=true} 可强制回退验证。
 *
 * <p>性能：单发最多约 600 quad，按距离三级 LOD；最多 {@value #MAX_TRAILS} 发同屏。
 */
public final class IcbmPlumeFx {

    /** 轨迹采样点上限（同时决定烟柱最长可见长度）。 */
    private static final int MAX_POINTS = 160;
    /** 单个烟团寿命（tick）。 */
    private static final int SMOKE_LIFE = 160;
    private static final float SMOKE_LIFE_F = SMOKE_LIFE;
    /** 实体失联后烟柱继续存活的 tick 数。 */
    private static final int ORPHAN_LIFE = 150;
    /** 发射台尘云寿命（tick）。 */
    private static final int GROUND_LIFE = 140;
    /** 同屏最多跟踪的导弹数。 */
    private static final int MAX_TRAILS = 4;
    /** 采样最小位移（格）：客户端位置包有重复帧，避免原地堆点吃满 ring buffer。 */
    private static final double MIN_STEP_SQR = 0.35D * 0.35D;
    private static final double MAX_RENDER_DIST = 760.0D;
    /** 弹尾到喷口的距离（与旧粒子尾迹的 6.4 格保持一致）。 */
    private static final double NOZZLE_BACK = 6.4D;

    /** 火焰锥壳：轴向环数 / 周向边数。 */
    private static final int RINGS = 10;
    private static final int SEGS = 12;
    /** 兼容路径整体不透明度缩放（没有自研片元的 1/|N·V| 体积厚度项）。 */
    private static final float COMPAT_ALPHA = 0.62F;

    private static final Map<Integer, Trail> TRAILS = new LinkedHashMap<>();
    private static final float[] COLOR = new float[3];
    private static ClientLevel lastLevel;
    private static int now;
    private static boolean initialized;
    private static boolean loggedFirstRender;

    public static void init() {
        if (initialized) {
            return;
        }
        initialized = true;
        IcbmPlumeShaders.register();
        // 无光影：AFTER_TRANSLUCENT；光影：提前到 BEFORE_ENTITIES（天空之后、
        // 云层之前），避免 Iris 高空云层/天空深度把导弹尾烟硬裁成截断。
        WorldRenderEvents.BEFORE_ENTITIES.register(ctx -> render(ctx, true));
        WorldRenderEvents.AFTER_TRANSLUCENT.register(ctx -> render(ctx, false));
        IcbmMod.LOGGER.info("[IcbmPlume] shader-driven volumetric exhaust plume ready");
    }

    // ---------------------------------------------------------------- 采样

    /** 每客户端 tick 采样一次轨迹并清理过期数据。 */
    public static void tick(Minecraft mc) {
        ClientLevel level = mc.level;
        if (level == null) {
            clear();
            return;
        }
        if (level != lastLevel) {
            clear();
            lastLevel = level;
        }
        now++;
        for (Trail tr : TRAILS.values()) {
            tr.live = null;
        }
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (!(e instanceof IcbmMissileEntity missile) || e.isRemoved()) {
                continue;
            }
            Trail tr = TRAILS.get(missile.getId());
            if (tr == null) {
                if (TRAILS.size() >= MAX_TRAILS) {
                    Iterator<Integer> it = TRAILS.keySet().iterator();
                    if (it.hasNext()) {
                        it.next();
                        it.remove();
                    }
                }
                tr = new Trail(missile.getId(), missile.getId() * 31 + 7);
                TRAILS.put(missile.getId(), tr);
            }
            tr.live = missile;
            tr.lastSeen = now;
            sample(tr, missile);
        }
        Iterator<Map.Entry<Integer, Trail>> it = TRAILS.entrySet().iterator();
        while (it.hasNext()) {
            Trail tr = it.next().getValue();
            while (!tr.points.isEmpty() && now - tr.points.peekFirst().born > SMOKE_LIFE) {
                tr.points.pollFirst();
            }
            if (now - tr.lastSeen > ORPHAN_LIFE && tr.points.isEmpty()) {
                it.remove();
            }
        }
    }

    /** 切换世界 / 断线时清空。 */
    public static void clear() {
        TRAILS.clear();
        lastLevel = null;
        now = 0;
    }

    private static void sample(Trail tr, IcbmMissileEntity m) {
        double x = m.getX();
        double y = m.getY();
        double z = m.getZ();
        Sample last = tr.points.peekLast();
        if (last != null) {
            double dx = x - last.x;
            double dy = y - last.y;
            double dz = z - last.z;
            if (dx * dx + dy * dy + dz * dz < MIN_STEP_SQR) {
                return;
            }
        }
        // 飞行方向取「上一 tick 位置 → 当前位置」的真实位移，不依赖 yaw 约定：
        // 本项目的弹药渲染器存在两套朝向约定，用差分可以绕开这个坑。
        double dx = x - m.xo;
        double dy = y - m.yo;
        double dz = z - m.zo;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        Vec3 dir;
        if (len > 1.0E-4D) {
            dir = new Vec3(dx / len, dy / len, dz / len);
        } else {
            dir = IcbmMissileEntity.dirFromRot(m.getYRot(), m.getXRot());
        }
        if (!tr.hasOrigin) {
            tr.hasOrigin = true;
            tr.originX = x;
            tr.originY = y;
            tr.originZ = z;
            tr.originTick = now;
            tr.originDirX = dir.x;
            tr.originDirY = dir.y;
            tr.originDirZ = dir.z;
        }
        tr.points.addLast(new Sample(x, y, z, dir.x, dir.y, dir.z,
                now, m.phase(), m.heat()));
        while (tr.points.size() > MAX_POINTS) {
            tr.points.pollFirst();
        }
    }

    // ---------------------------------------------------------------- 渲染

    private static void render(WorldRenderContext ctx, boolean early) {
        // 只在当前光影状态对应的那个阶段绘制，避免同一帧画两遍。
        if (IcbmPlumeRenderTypes.compatActive() != early) {
            return;
        }
        if (IcbmShaderCompat.isRenderingShadowPass()) {
            return;
        }
        render(ctx);
    }

    private static void render(WorldRenderContext ctx) {
        if (TRAILS.isEmpty()) {
            return;
        }
        MultiBufferSource buffers = ctx.consumers();
        PoseStack pose = ctx.matrixStack();
        Camera camera = ctx.camera();
        Minecraft mc = Minecraft.getInstance();
        if (buffers == null || pose == null || camera == null || mc.level == null) {
            return;
        }
        RenderType fireType = IcbmPlumeRenderTypes.fire();
        RenderType smokeType = IcbmPlumeRenderTypes.smoke();
        final boolean compat = IcbmPlumeRenderTypes.compatActive();
        if (!loggedFirstRender) {
            loggedFirstRender = true;
            IcbmMod.LOGGER.info("[IcbmPlume] first plume render, path={}",
                    compat ? "compat" : "custom shader");
        }

        Vec3 cam = camera.getPosition();
        float partial = ctx.tickDelta();
        float time = now + partial;
        pose.pushPose();
        pose.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f mat = pose.last().pose();
        VertexConsumer fire = buffers.getBuffer(fireType);
        VertexConsumer smoke = buffers.getBuffer(smokeType);

        for (Trail tr : TRAILS.values()) {
            double anchorX = tr.points.isEmpty() ? tr.originX : tr.points.peekLast().x;
            double anchorY = tr.points.isEmpty() ? tr.originY : tr.points.peekLast().y;
            double anchorZ = tr.points.isEmpty() ? tr.originZ : tr.points.peekLast().z;
            double dist = Math.sqrt((cam.x - anchorX) * (cam.x - anchorX)
                    + (cam.y - anchorY) * (cam.y - anchorY)
                    + (cam.z - anchorZ) * (cam.z - anchorZ));
            if (dist > MAX_RENDER_DIST) {
                continue;
            }
            float fade = (float) Mth.clamp((MAX_RENDER_DIST - dist) / 160.0D, 0.0D, 1.0D);
            int lod = dist > 480.0D ? 2 : (dist > 220.0D ? 1 : 0);

            emitTrailSmoke(smoke, mat, cam, tr, time, fade, lod, compat);
            emitGroundCloud(smoke, mat, cam, tr, time, fade, lod, compat);
            emitAttachedFlame(fire, mat, cam, tr, partial, fade, lod, compat);
        }
        pose.popPose();
    }

    /** 沿轨迹历史生成膨胀/上浮/冷却的烟团。 */
    private static void emitTrailSmoke(VertexConsumer vc, Matrix4f mat, Vec3 cam, Trail tr,
                                       float time, float fade, int lod, boolean compat) {
        int step = lod == 0 ? 1 : (lod == 1 ? 2 : 3);
        int perPoint = lod == 0 ? 2 : 1;
        int index = 0;
        for (Sample s : tr.points) {
            if ((index++ % step) != 0) {
                continue;
            }
            float age = Mth.clamp((time - s.born) / SMOKE_LIFE_F, 0.0F, 1.0F);
            if (age >= 0.995F) {
                continue;
            }
            float phaseAlpha;
            int layer;
            float heat;
            if (s.phase == IcbmMissileEntity.PHASE_BOOST) {
                phaseAlpha = 0.52F;
                layer = 2;
                heat = (1.0F - age) * 0.92F;
            } else if (s.phase == IcbmMissileEntity.PHASE_TERMINAL) {
                phaseAlpha = 0.34F;
                layer = 2;
                heat = Mth.clamp(0.55F + s.heat * 0.45F - age * 0.35F, 0.0F, 1.0F);
            } else {
                // 亚轨道近似真空：只留一条被拉薄的冷凝水汽尾迹
                phaseAlpha = 0.16F;
                layer = 5;
                heat = 0.0F;
            }
            float grow = 1.0F + 3.4F * age;
            float baseSize = layer == 5 ? 0.9F : 1.7F;
            float alpha = phaseAlpha * (1.0F - age) * (1.0F - 0.45F * age) * fade;
            heatColor(heat, layer, COLOR);

            for (int k = 0; k < perPoint; k++) {
                float h1 = rnd(index * 8 + k, tr.seed, 11);
                float h2 = rnd(index * 8 + k, tr.seed, 12);
                float h3 = rnd(index * 8 + k, tr.seed, 13);
                float spread = age * (layer == 5 ? 0.5F : 2.6F);
                // 高空风切变：按年龄平方漂移，柱头弯出去（见 Trail#windX）
                double shear = (double) age * age * 22.0D;
                double px = s.x + (h1 - 0.5D) * spread + s.dx * -age * 1.4D
                        + tr.windX * shear;
                double py = s.y + age * age * (layer == 5 ? 1.1D : 3.2D)
                        + (h2 - 0.5D) * spread * 0.7D;
                double pz = s.z + (h3 - 0.5D) * spread + s.dz * -age * 1.4D
                        + tr.windZ * shear;
                float size = baseSize * grow * (0.78F + 0.45F * h1);
                float a = alpha * (0.80F + 0.35F * h2);
                puff(vc, mat, cam, px, py, pz, size, h3, age, layer, heat,
                        COLOR[0], COLOR[1], COLOR[2], a, index + k, tr.seed, compat);
            }
        }
    }

    /**
     * 发射台尘云：出筒瞬间贴地腾起并向外翻滚的暖褐烟环。
     * 现实里大型固体/液体导弹点火时，导流槽排出的燃气与尘土会形成比弹体
     * 大一个数量级的烟云 —— 这是「威猛感」的主要来源。
     */
    private static void emitGroundCloud(VertexConsumer vc, Matrix4f mat, Vec3 cam, Trail tr,
                                        float time, float fade, int lod, boolean compat) {
        if (!tr.hasOrigin || tr.originY > 200.0D) {
            return;
        }
        float ageTicks = time - tr.originTick;
        if (ageTicks < 0.0F || ageTicks > GROUND_LIFE) {
            return;
        }
        float k = ageTicks / (float) GROUND_LIFE;
        int n = lod == 0 ? 36 : (lod == 1 ? 20 : 10);
        float heat = 0.62F * (1.0F - k);
        heatColor(heat, 3, COLOR);
        float alpha = 0.30F * (1.0F - k) * (1.0F - 0.35F * k) * fade;
        double radius = 3.0D + 15.0D * Math.sqrt(k);
        for (int i = 0; i < n; i++) {
            float h1 = rnd(i, tr.seed, 31);
            float h2 = rnd(i, tr.seed, 32);
            float h3 = rnd(i, tr.seed, 33);
            float ang = (float) (Math.PI * 2.0D * (h1 + i * 0.6180339887D));
            double rr = radius * (0.42D + 0.72D * h2);
            double px = tr.originX + Math.cos(ang) * rr - tr.originDirX * 2.0D;
            double pz = tr.originZ + Math.sin(ang) * rr - tr.originDirZ * 2.0D;
            double py = tr.originY - 1.0D + h3 * (1.6D + 4.5D * k) + k * 2.0D;
            float size = (float) (3.4D + 8.0D * Math.sqrt(k)) * (0.72F + 0.60F * h3);
            puff(vc, mat, cam, px, py, pz, size, h2, k, 3, heat,
                    COLOR[0], COLOR[1], COLOR[2], alpha * (0.75F + 0.35F * h1),
                    i, tr.seed, compat);
        }
    }

    /** 附着在弹尾的近场射流（双层圆锥壳 + 再入等离子短锥）。 */
    private static void emitAttachedFlame(VertexConsumer vc, Matrix4f mat, Vec3 cam, Trail tr,
                                          float partial, float fade, int lod, boolean compat) {
        IcbmMissileEntity missile = tr.live;
        if (missile == null || missile.isRemoved() || tr.points.isEmpty()) {
            return;
        }
        int phase = missile.phase();
        float heat = missile.heat();
        float power;
        int coreLayer;
        if (phase == IcbmMissileEntity.PHASE_BOOST) {
            power = 0.88F + 0.12F * Mth.sin((missile.tickCount + partial) * 0.35F);
            coreLayer = 0;
        } else if (phase == IcbmMissileEntity.PHASE_TERMINAL) {
            // 再入没有发动机：只画一层被压缩加热的等离子体，强度随加热值
            power = 0.25F + 0.55F * heat;
            coreLayer = 4;
        } else {
            // 亚轨道真空段没有燃烧，不画附着火焰（只保留凝结尾）
            return;
        }
        power = Mth.clamp(power, 0.0F, 1.0F) * fade;
        if (power < 0.03F) {
            return;
        }
        Sample last = tr.points.peekLast();
        double ex = Mth.lerp(partial, missile.xo, missile.getX());
        double ey = Mth.lerp(partial, missile.yo, missile.getY());
        double ez = Mth.lerp(partial, missile.zo, missile.getZ());
        Vec3 nozzle = new Vec3(
                ex - last.dx * NOZZLE_BACK,
                ey - last.dy * NOZZLE_BACK,
                ez - last.dz * NOZZLE_BACK);
        Vec3 axis = new Vec3(-last.dx, -last.dy, -last.dz);

        // 盘面基向量：u = axis × viewDir，w = u × axis（都 ⊥ 轴）
        double cx = nozzle.x + axis.x * 0.5D;
        double cy = nozzle.y + axis.y * 0.5D;
        double cz = nozzle.z + axis.z * 0.5D;
        double vxx = cam.x - cx;
        double vyy = cam.y - cy;
        double vzz = cam.z - cz;
        double ux = axis.y * vzz - axis.z * vyy;
        double uy = axis.z * vxx - axis.x * vzz;
        double uz = axis.x * vyy - axis.y * vxx;
        double ul = Math.sqrt(ux * ux + uy * uy + uz * uz);
        if (ul < 1.0E-4D) {
            return;
        }
        ux /= ul;
        uy /= ul;
        uz /= ul;
        double wx = uy * axis.z - uz * axis.y;
        double wy = uz * axis.x - ux * axis.z;
        double wz = ux * axis.y - uy * axis.x;

        double len = coreLayer == 4 ? 5.0D + 9.0D * heat : 9.0D + 13.0D * power;
        double r0 = coreLayer == 4 ? 0.55D : 1.05D * (0.72D + 0.28D * power);
        int seedByte = (missile.getId() * 17 + 5) & 255;
        int rings = lod == 2 ? RINGS / 2 : RINGS;
        int segs = lod == 2 ? SEGS / 2 : SEGS;

        // 外焰：橙红主体；内核：白热（再入段用等离子配色但不叠白核）
        emitCone(vc, mat, nozzle, axis, ux, uy, uz, wx, wy, wz,
                r0, 1.0D, len, 1, power * 0.60F, power,
                1.00F, 0.48F, 0.10F, seedByte, rings, segs, compat);
        if (coreLayer == 0) {
            emitCone(vc, mat, nozzle, axis, ux, uy, uz, wx, wy, wz,
                    r0, 0.50D, len * 0.92D, 0, power * 0.92F, power,
                    0.94F, 0.96F, 1.00F, seedByte, rings, segs, compat);
        } else {
            emitCone(vc, mat, nozzle, axis, ux, uy, uz, wx, wy, wz,
                    r0, 0.62D, len * 0.78D, 4, power * 0.80F, heat,
                    1.00F, 0.42F, 0.18F, seedByte, rings, segs, compat);
        }
    }

    // ---------------------------------------------------------------- 几何

    /** 开口圆锥壳：RINGS×SEGS quad，剖面模拟欠膨胀射流的收—鼓—尖。 */
    private static void emitCone(VertexConsumer vc, Matrix4f mat,
                                 Vec3 nozzle, Vec3 axis,
                                 double ux, double uy, double uz,
                                 double wx, double wy, double wz,
                                 double r0, double scale, double len,
                                 int layer, float alpha, float strength,
                                 float tr, float tg, float tb,
                                 int seedByte, int rings, int segs,
                                 boolean compat) {
        for (int i = 0; i < rings; i++) {
            float t0 = i / (float) rings;
            float t1 = (i + 1) / (float) rings;
            for (int j = 0; j < segs; j++) {
                float a0 = j / (float) segs;
                float a1 = (j + 1) / (float) segs;
                coneVertex(vc, mat, nozzle, axis, ux, uy, uz, wx, wy, wz,
                        r0, scale, len, t0, a0, layer, alpha, strength,
                        tr, tg, tb, seedByte, compat);
                coneVertex(vc, mat, nozzle, axis, ux, uy, uz, wx, wy, wz,
                        r0, scale, len, t1, a0, layer, alpha, strength,
                        tr, tg, tb, seedByte, compat);
                coneVertex(vc, mat, nozzle, axis, ux, uy, uz, wx, wy, wz,
                        r0, scale, len, t1, a1, layer, alpha, strength,
                        tr, tg, tb, seedByte, compat);
                coneVertex(vc, mat, nozzle, axis, ux, uy, uz, wx, wy, wz,
                        r0, scale, len, t0, a1, layer, alpha, strength,
                        tr, tg, tb, seedByte, compat);
            }
        }
    }

    private static void coneVertex(VertexConsumer vc, Matrix4f mat,
                                   Vec3 nozzle, Vec3 axis,
                                   double ux, double uy, double uz,
                                   double wx, double wy, double wz,
                                   double r0, double scale, double len,
                                   float t, float a, int layer,
                                   float alpha, float strength,
                                   float tr, float tg, float tb,
                                   int seedByte, boolean compat) {
        double ang = a * Math.PI * 2.0D;
        double ca = Math.cos(ang);
        double sa = Math.sin(ang);
        // 喷口略收 → 中段鼓出（欠膨胀射流）→ 尾端收尖
        double profile = (0.85D + 0.75D * t) * (1.0D - 0.80D * Math.pow(t, 1.30D));
        double r = r0 * scale * profile;
        double rx = ux * ca + wx * sa;
        double ry = uy * ca + wy * sa;
        double rz = uz * ca + wz * sa;
        double d = 0.15D + len * t;
        double px = nozzle.x + axis.x * d + rx * r;
        double py = nozzle.y + axis.y * d + ry * r;
        double pz = nozzle.z + axis.z * d + rz * r;
        // 兼容路径的整体衰减统一在 vertex() 里做一次，避免锥壳被重复缩放
        float a2 = alpha * (1.0F - 0.22F * t);
        vertex(vc, mat, px, py, pz, a, t, layer, t, a2, strength,
                tr, tg, tb, seedByte, rx, ry, rz, compat);
    }

    /** 相机朝向的软烟团 billboard；v=0 为上边缘（片元据此做顶部受光）。 */
    private static void puff(VertexConsumer vc, Matrix4f mat, Vec3 cam,
                             double cx, double cy, double cz, float size,
                             float seed, float age, int layer, float heat,
                             float red, float green, float blue, float alpha,
                             int index, int trailSeed, boolean compat) {
        if (size <= 0.02F || alpha <= 0.004F) {
            return;
        }
        double vx = cam.x - cx;
        double vy = cam.y - cy;
        double vz = cam.z - cz;
        double len = Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (len < 1.0E-4D) {
            return;
        }
        vx /= len;
        vy /= len;
        vz /= len;
        double uhx = 0.0D;
        double uhy = 1.0D;
        double uhz = 0.0D;
        if (Math.abs(vy) > 0.98D) {
            uhx = 1.0D;
            uhy = 0.0D;
        }
        // right = view × upHint；up = right × view（up 尽量贴近世界 +Y）
        double rx = vy * uhz - vz * uhy;
        double ry = vz * uhx - vx * uhz;
        double rz = vx * uhy - vy * uhx;
        double rl = Math.sqrt(rx * rx + ry * ry + rz * rz);
        if (rl < 1.0E-4D) {
            return;
        }
        rx /= rl;
        ry /= rl;
        rz /= rl;
        double upx = ry * vz - rz * vy;
        double upy = rz * vx - rx * vz;
        double upz = rx * vy - ry * vx;
        double ul = Math.sqrt(upx * upx + upy * upy + upz * upz);
        if (ul < 1.0E-4D) {
            return;
        }
        upx /= ul;
        upy /= ul;
        upz /= ul;

        float rot = seed * 6.2831855F + (age * 9.0F);
        double cs = Math.cos(rot);
        double sn = Math.sin(rot);
        double arx = rx * cs + upx * sn;
        double ary = ry * cs + upy * sn;
        double arz = rz * cs + upz * sn;
        double aux = -rx * sn + upx * cs;
        double auy = -ry * sn + upy * cs;
        double auz = -rz * sn + upz * cs;

        float aspect = 0.80F + 0.40F * seed;
        double sw = size * aspect;
        double sh = size * (1.90F - aspect);
        // 四角：P0 左上 → P1 右上 → P2 右下 → P3 左下
        double x0 = cx - arx * sw + aux * sh;
        double y0 = cy - ary * sw + auy * sh;
        double z0 = cz - arz * sw + auz * sh;
        double x1 = cx + arx * sw + aux * sh;
        double y1 = cy + ary * sw + auy * sh;
        double z1 = cz + arz * sw + auz * sh;
        double x2 = cx + arx * sw - aux * sh;
        double y2 = cy + ary * sw - auy * sh;
        double z2 = cz + arz * sw - auz * sh;
        double x3 = cx - arx * sw - aux * sh;
        double y3 = cy - ary * sw - auy * sh;
        double z3 = cz - arz * sw - auz * sh;

        int seedByte = ((trailSeed + index * 97) ^ (index * 0x9E37)) & 255;
        quad(vc, mat,
                x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3,
                layer, age, alpha, heat, red, green, blue, seedByte, compat,
                vx, vy, vz);
    }

    private static void quad(VertexConsumer vc, Matrix4f mat,
                             double x0, double y0, double z0,
                             double x1, double y1, double z1,
                             double x2, double y2, double z2,
                             double x3, double y3, double z3,
                             int layer, float age, float alpha, float strength,
                             float red, float green, float blue,
                             int seedByte, boolean compat,
                             double nx, double ny, double nz) {
        vertex(vc, mat, x0, y0, z0, 0.0F, 0.0F, layer, age, alpha, strength,
                red, green, blue, seedByte, nx, ny, nz, compat);
        vertex(vc, mat, x1, y1, z1, 1.0F, 0.0F, layer, age, alpha, strength,
                red, green, blue, seedByte, nx, ny, nz, compat);
        vertex(vc, mat, x2, y2, z2, 1.0F, 1.0F, layer, age, alpha, strength,
                red, green, blue, seedByte, nx, ny, nz, compat);
        vertex(vc, mat, x3, y3, z3, 0.0F, 1.0F, layer, age, alpha, strength,
                red, green, blue, seedByte, nx, ny, nz, compat);
    }

    /**
     * 唯一的顶点写入口。
     *
     * <p><b>⚠️ 元素顺序必须严格等于 {@code DefaultVertexFormat.NEW_ENTITY} 的声明顺序</b>：
     * Position → Color → UV0 → UV1(overlay) → UV2(light) → Normal。
     * BufferBuilder 按「当前元素槽位」逐个推进 elementIndex，把 normal 提前会让
     * 索引落在 Padding 槽上，{@code endVertex()} 抛
     * {@code IllegalStateException: Not filled all elements of the vertex}
     * （2026-11-01 J-20 尾焰崩溃的根因，编译期完全看不出来）。
     *
     * <p>自研路径：UV1.x = layer，UV2 = (seed|strength&lt;&lt;8, age)，
     * emissive 片元忽略光照图所以垃圾 UV2 安全；兼容路径：UV1 = 0、
     * UV2 = FULL_BRIGHT，颜色由顶点色提供（原版程序把 UV2 当光照图采样）。
     */
    private static void vertex(VertexConsumer vc, Matrix4f mat,
                               double x, double y, double z, float u, float v,
                               int layer, float ageOrT, float alpha, float strength,
                               float red, float green, float blue,
                               int seedByte, double nx, double ny, double nz,
                               boolean compat) {
        float a = compat ? alpha * COMPAT_ALPHA : alpha;
        VertexConsumer writer = vc.vertex(mat, (float) x, (float) y, (float) z)
                .color(red, green, blue, Mth.clamp(a, 0.0F, 1.0F))
                .uv(u, v);
        if (compat) {
            // 方块光+天光都满：单参 FULL_BRIGHT 会让天光=0，光影包按天光采样
            // 光照图会把羽流压暗/染成暖色
            writer.overlayCoords(0, 0).uv2(240, 240);
        } else {
            int packed = (seedByte & 255)
                    | ((Math.round(Mth.clamp(strength, 0.0F, 1.0F) * 255.0F) & 255) << 8);
            writer.overlayCoords(layer, 0)
                    .uv2(packed, Math.round(Mth.clamp(ageOrT, 0.0F, 1.0F) * 255.0F));
        }
        writer.normal((float) nx, (float) ny, (float) nz).endVertex();
    }

    // ---------------------------------------------------------------- 工具

    /** CPU 侧配色：与 icbm_plume.fsh 的程序化配色同源，供光影兼容路径使用。 */
    private static void heatColor(float heat, int layer, float[] out) {
        float h = Mth.clamp(heat, 0.0F, 1.0F);
        if (layer == 5) {
            out[0] = 0.82F;
            out[1] = 0.88F;
            out[2] = 0.97F;
            return;
        }
        if (layer == 3) {
            out[0] = 0.19F + (0.64F - 0.19F) * h * 0.72F + 0.16F * h;
            out[1] = 0.19F + (0.42F - 0.19F) * h * 0.72F;
            out[2] = 0.20F + (0.27F - 0.20F) * h * 0.72F;
            return;
        }
        float k = smoothstep(0.05F, 0.78F, h);
        out[0] = 0.27F + (0.90F - 0.27F) * k;
        out[1] = 0.28F + (0.78F - 0.28F) * k;
        out[2] = 0.30F + (0.64F - 0.30F) * k;
        float white = smoothstep(0.74F, 1.0F, h) * 0.62F;
        out[0] += (1.00F - out[0]) * white;
        out[1] += (0.96F - out[1]) * white;
        out[2] += (0.88F - out[2]) * white;
    }

    private static float smoothstep(float a, float b, float x) {
        float t = Mth.clamp((x - a) / (b - a), 0.0F, 1.0F);
        return t * t * (3.0F - 2.0F * t);
    }

    /** 确定性伪随机：同一烟团在每帧/每端得到一致形态。 */
    private static float rnd(int i, int seed, int salt) {
        int h = i * 0x9E3779B9 + seed * 0x85EBCA6B + salt * 0xC2B2AE35;
        h ^= h >>> 16;
        h *= 0x7FEB352D;
        h ^= h >>> 15;
        h *= 0x846CA68B;
        h ^= h >>> 16;
        return (h & 0x7FFFFFFF) / (float) Integer.MAX_VALUE;
    }

    private static final class Sample {
        final double x;
        final double y;
        final double z;
        final double dx;
        final double dy;
        final double dz;
        final int born;
        final int phase;
        final float heat;

        Sample(double x, double y, double z, double dx, double dy, double dz,
               int born, int phase, float heat) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
            this.born = born;
            this.phase = phase;
            this.heat = heat;
        }
    }

    private static final class Trail {
        final int entityId;
        final int seed;
        /**
         * 高空风切变方向（单位向量，按 {@link #seed} 固定）。
         *
         * <p>真实发射的烟柱不会笔直上去：低空受地面风、高空受急流，越老的烟被吹得
         * 越远，整条柱子在顶端「弯」出去。烟团位置按年龄的平方乘这个方向偏移
         * （见 {@code emitTrailSmoke}），近喷口几乎零偏移、顶部漂出十几格。
         */
        final float windX;
        final float windZ;
        final ArrayDeque<Sample> points = new ArrayDeque<>();
        IcbmMissileEntity live;
        int lastSeen;
        boolean hasOrigin;
        double originX;
        double originY;
        double originZ;
        double originDirX;
        double originDirY;
        double originDirZ;
        int originTick;

        Trail(int entityId, int seed) {
            this.entityId = entityId;
            this.seed = seed;
            // 方向取自同一套确定性哈希，每发导弹的柱头弯向不同方位
            double a = rnd(seed, 3, 71) * Math.PI * 2.0D;
            float mag = 0.55F + 0.45F * rnd(seed, 3, 73);
            this.windX = (float) (Math.cos(a) * mag);
            this.windZ = (float) (Math.sin(a) * mag);
        }
    }

    private IcbmPlumeFx() {
    }
}
