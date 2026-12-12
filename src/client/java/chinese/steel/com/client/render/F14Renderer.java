package chinese.steel.com.client.render;

import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.AircraftAmmoBay;
import chinese.steel.com.entity.AircraftMissileEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F14Stations;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.item.AmmoKind;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * F-14 渲染器。
 *
 * <pre>
 *   机体     直接 mulPose(orientationAt(partialTick)) —— 四元数即渲染姿态
 *   机翼     绕翼根竖直铰链后掠：左翼 +Δ、右翼 −Δ（模型静态即 20° 展开位）
 *   襟翼     先跟随机翼后掠（外层 pose），再绕自身展向轴偏转（内层 drawSpun）
 *   垂尾舵   绕根部竖直铰链随滚转偏转
 *   平尾     整片绕展向轴随俯仰偏转（全动平尾）
 *   起落架   放下原样；收起 = 前起绕 X 向后、主起绕 Z 向内折叠
 *   舱门     绕纵向 Z 轴关闭贴合腹部
 *   座舱盖   半透明玻璃（专用 texel）；<b>第一人称整片跳绘</b>（眼位在壳内）
 * </pre>
 *
 * <p>旋转一律 {@code translate(p) → rotate → translate(−p)}。轴与枢轴来自烘焙文件
 * （{@code f14_mesh.json}），不在这里硬编码。
 */
public class F14Renderer extends EntityRenderer<F14Entity> {

    /**
     * 模型静态后掠角（度）：烘焙时源模型的机翼就摆在 20° 展开位，
     * 所以渲染旋转量 = 当前后掠角 − 此值（1:1，无缩放）。
     */
    private static final float MODEL_STATIC_SWEEP_DEG =
            chinese.steel.com.entity.FlightSpec.F14_SWEEP_MIN;

    /** 起落架完全收起时的折叠角（度）。 */
    private static final float GEAR_FOLD_DEG = 92.0F;
    /** 起落架动画时间常数（秒）：指数平滑用，与帧率无关。 */
    private static final float GEAR_ANIM_TAU = 0.16F;

    /** 襟翼：随俯仰偏转（阶段 1 简化为按俯仰角比例）。 */
    private static final float FLAP_PER_PITCH = 0.8F;
    private static final float FLAP_LIMIT = 22.0F;
    /** 方向舵：随滚转偏转。 */
    private static final float RUDDER_PER_ROLL = 0.8F;
    private static final float RUDDER_LIMIT = 24.0F;
    /** 全动平尾：与俯仰同向，权限更大（整片可动）。 */
    private static final float STAB_PER_PITCH = 1.0F;
    private static final float STAB_LIMIT = 20.0F;
    /** 舱门关闭角。 */
    private static final float DOOR_CLOSE_DEG = 88.0F;

    // ---- 挂点表 ----
    // ⛔ 不要再在这里写坐标：挂点已收口到 {@link F14Stations#SLOT_STATIONS}（唯一真源），
    //    渲染与发射读同一张表。

    public F14Renderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 6.5F;
        this.shadowStrength = 0.55F;
    }

    @Override
    public ResourceLocation getTextureLocation(F14Entity entity) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.F14);
        return mesh != null ? mesh.texture()
                : chinese.steel.com.IcbmMod.id("textures/entity/f14.png");
    }

    @Override
    public void render(F14Entity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.F14);
        if (mesh == null) {
            return;
        }
        // 残骸外观：进度化烧焦 / 烧穿 / 自发光热区 + 区域解体（详见 IcbmMesh.setWreckMode）
        IcbmMesh.setWreckMode(entity);
        // ⚠️ 半透明 VertexConsumer 最后一个创建：MultiBufferSource 按首次 getBuffer
        // 的顺序 flush 批次，透明批次若抢先创建会被不透明几何覆盖（J-20 同款约束）。
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));

        // ---- 渲染位置跳变探针（诊断用）----
        // 渲染位置 = dispatcher 用的同一条插值：lerp(partialTicks, xo, x)。
        // 正常每帧位移 ≈ 速度/帧率（2.95/60 ≈ 0.05 格）；跳变阈值取 2 格（≈40 帧）。
        // 命中说明「物理连续但渲染跳」——那是插值/相机层的问题，不是物理。
        double rx = Mth.lerp(partialTicks, entity.xo, entity.getX());
        double ry = Mth.lerp(partialTicks, entity.yo, entity.getY());
        double rz = Mth.lerp(partialTicks, entity.zo, entity.getZ());
        if (!Double.isNaN(entity.diagRenderX)) {
            double dx = rx - entity.diagRenderX;
            double dy = ry - entity.diagRenderY;
            double dz = rz - entity.diagRenderZ;
            double jump = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (jump > 2.0D) {
                chinese.steel.com.IcbmMod.LOGGER.debug(
                        "[F14 Render] 渲染位置跳变 {} 格（partialTicks={}）",
                        String.format("%.2f", jump), String.format("%.3f", partialTicks));
            }
        }
        entity.diagRenderX = rx;
        entity.diagRenderY = ry;
        entity.diagRenderZ = rz;

        pose.pushPose();
        Quaternionf orient = entity.orientationAt(partialTicks, SCRATCH_Q);
        pose.mulPose(orient);

        IcbmMesh.Part body = mesh.part("body");
        if (body != null) {
            body.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        }
        // 座椅单独成部件（烘焙时从 body 拆出）：避免座舱内衬压暗把棕色座椅贴图
        // 一起刷成深灰（后座头枕“棕色只填一半”的阶梯边界）。不透明 pass，跟随机体。
        IcbmMesh.Part seat = mesh.part("seat");
        if (seat != null) {
            seat.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        }

        // ---- 解体碎片：机翼被撕开后由这里画成飞出的刚体（wingL/R 从主体剔除）----
        // ⚠️ 紧跟 body/seat：后面切贴图/切半透明都会 endBatch，旧 vc 复位后写入无效。
        chinese.steel.com.client.fx.WreckShell.draw(entity, mesh, pose, vc, packedLight, partialTicks);

        // ---- 可变后掠翼 ----
        // 角度由 partialTicks 在两 tick 之间插值（同步值是 0.5° 量化的台阶，
        // 直接用会一跳一跳）；1:1 映射 —— 模型静态即 20°，旋转量 = 后掠角 − 20°，
        // 这样 75° 甲板位也能画出来（旧的「构型比例 × 48°」会把 75° 截到 68°）。
        float sweepDeg = entity.sweepDegAt(partialTicks);
        float wingDeg = sweepDeg - MODEL_STATIC_SWEEP_DEG;
        IcbmMesh.Part wingL = mesh.part("wingL");
        IcbmMesh.Part wingR = mesh.part("wingR");
        drawSpun(pose, vc, wingL, wingDeg, packedLight);
        drawSpun(pose, vc, wingR, -wingDeg, packedLight);

        // ---- 襟翼：外层跟随机翼后掠 → 内层自身偏转 ----
        float pitchDeg = FlightModel.pitchDegrees(orient);
        float bankDeg = FlightModel.bankAngle(orient) * Mth.RAD_TO_DEG;
        float flapDeg = Mth.clamp(pitchDeg * FLAP_PER_PITCH, -FLAP_LIMIT, FLAP_LIMIT);
        drawFollowingWing(pose, vc, mesh.part("flapL"), wingL, wingDeg, flapDeg, packedLight);
        drawFollowingWing(pose, vc, mesh.part("flapR"), wingR, -wingDeg, flapDeg, packedLight);

        // ---- 双垂尾方向舵（外倾，轴由烘焙文件给出）----
        float rudderDeg = Mth.clamp(-bankDeg * RUDDER_PER_ROLL, -RUDDER_LIMIT, RUDDER_LIMIT);
        drawSpun(pose, vc, mesh.part("rudderL"), rudderDeg, packedLight);
        drawSpun(pose, vc, mesh.part("rudderR"), rudderDeg, packedLight);

        // ---- 全动平尾 ----
        float stabDeg = Mth.clamp(pitchDeg * STAB_PER_PITCH, -STAB_LIMIT, STAB_LIMIT);
        drawSpun(pose, vc, mesh.part("stabL"), stabDeg, packedLight);
        drawSpun(pose, vc, mesh.part("stabR"), stabDeg, packedLight);

        // ---- 起落架（第一人称驾驶员不绘制：眼位在座舱盖内，低头即见支柱穿舱）----
        float gear = gearAnim(entity);
        if (!isFirstPersonPilot(entity)) {
            // 前起：绕 X 轴向后收
            IcbmMesh.Part gearF = mesh.part("gearF");
            if (gearF != null) {
                drawSpun(pose, vc, gearF, -GEAR_FOLD_DEG * gear, packedLight);
            }
            // 主起：绕 Z 轴向内收（左 +、右 −）
            drawSpun(pose, vc, mesh.part("gearL"), GEAR_FOLD_DEG * gear, packedLight);
            drawSpun(pose, vc, mesh.part("gearR"), -GEAR_FOLD_DEG * gear, packedLight);
        }

        // ---- 舱门 ----
        drawSpun(pose, vc, mesh.part("doorF"), -DOOR_CLOSE_DEG * gear, packedLight);
        drawSpun(pose, vc, mesh.part("doorL"), DOOR_CLOSE_DEG * gear, packedLight);
        drawSpun(pose, vc, mesh.part("doorR"), -DOOR_CLOSE_DEG * gear, packedLight);

        // ---- 座舱盖：框架（不透明）+ 玻璃（半透明）是两个部件 ----
        // 2026-11-08 起烘焙把座舱盖拆成 `canopy`（框架，沿用原 UV）与 `canopyGlass`
        // （玻璃，独占 512² 的柱面展开 UV 区）。这么拆的三个理由：
        //   ① 整块舱盖原先只分到 540 texel（2048² 的 0.013%），近看是一团团色块；
        //   ② 玻璃 UV 岛被不透明 texel 包围 → mipmap 把框架色混进来，「脏灰罩子」；
        //   ③ 玻璃与框架同一趟半透明绘制 → 玻璃盖在框架上，框架发灰。
        // ⛔ 不要把玻璃并回 `canopy`：那会同时退回上面三个问题。
        IcbmMesh.Part canopyFrame = mesh.part("canopy");
        if (canopyFrame != null) {
            canopyFrame.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        }

        // ---- 翼下挂弹：必须在所有使用 F-14 机体贴图的几何之后 ----
        // drawOrdnance 会 getBuffer(aim9 / ordnance 贴图)。1.20.1 的 MultiBufferSource
        // 切换 RenderType 时会 endBatch 掉上一个共享缓冲；旧顺序在平尾后立刻画挂弹，
        // 之后再用 vc 画起落架/舱门/舱盖框架，这些顶点会被按**弹体贴图** flush ——
        // 表现为换弹种后机身局部纹理被污染（J-20 同款根因）。
        drawOrdnance(entity, pose, buffers, packedLight);

        // 玻璃必须最后画：半透明批次按 getBuffer 首次调用顺序 flush。
        //
        // ⚠️ 不能跳绘：跳掉会让眼位上方出现「敞篷洞」（bone13 同时覆盖机背蒙皮，
        //    整片挖掉会漏出机体内部）。
        // ⛔ 但必须用**不写深度**的 RenderType（{@link CockpitGlassRenderType}）：
        //    座舱盖是双层壳，从舱内看内层玻璃是正面（背面剔除不会剔掉它），
        //    投影后覆盖约 53% 的前向视野。原版 entityTranslucentCull 会写深度，
        //    于是所有在它之后渲染的**其它生物实体 / 粒子特效**都被深度测试挡掉 ——
        //    实机表现就是「机舱视角只能看到地形，看不到实体和特效」（2026-11-15）。
        VertexConsumer vcGlass = buffers.getBuffer(
                CockpitGlassRenderType.of(mesh.texture()));
        IcbmMesh.Part canopy = mesh.part("canopyGlass");
        if (canopy != null) {
            drawCanopyGlass(canopy, pose, vcGlass, packedLight);
        }

        // ---- 机翼翼尖气流线：2026-11-28 按用户要求移除（WingtipVapor 类与
        //      wingtipSpec 后掠解算保留，恢复显示 = 重新调用 WingtipVapor.render）----
        // ⚠️ 半透明批次必须在 vcGlass 之后获取：否则翼尖涡迹会被座舱玻璃的
        //    批次提前 flush，或反过来覆盖玻璃。

        // ---- 光影阴影代理：只在 Iris shadow pass 执行（主渲染路径直接返回）----
        // 加力羽流的投影必须由实体渲染器提交（详见 EffectShadowProxy 的类注释）；
        // 此时 pose 仍是机体模型空间，喷口坐标与 J20FlameFx 的 F14_* 常量同空间。
        chinese.steel.com.client.fx.J20FlameFx.emitShadowProxy(entity, pose, buffers);

        pose.popPose();
        IcbmMesh.setWreckMode(null);
        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight);
    }

    /**
     * 当前后掠角下的翼尖坐标（模型空间）。
     *
     * <p>左翼尖烘焙位（模型静态 20° 后掠）为 {@code (-7.0, 1.734, 2.7986)}，
     * 实际绘制时绕翼根 {@code (-1.6994, 1.7319, 0.7618)} 的 Y 轴旋转
     * {@code sweepDeg − 20°}（与 {@link #drawSpun} 同一变换）。取镜像后的半翼展
     * 与当前后缘 z 交给 {@link WingtipVapor} —— 左右对称，翼尖随 68° 甲板位
     * 内收后移，白雾不会从旧翼尖位置冒出来。
     *（2026-11-28 气流特效已按用户要求移除，方法保留供恢复。）
     */
    @SuppressWarnings("unused")
    private static WingtipVapor.Spec wingtipSpec(F14Entity entity, float partialTicks) {
        float wingDeg = entity.sweepDegAt(partialTicks) - MODEL_STATIC_SWEEP_DEG;
        double rad = Math.toRadians(wingDeg);
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);
        float px = -1.6994F;
        float pz = 0.7618F;
        float dx = -7.0F - px;
        float dz = 2.7986F - pz;
        float x = px + dx * cos + dz * sin;
        float z = pz - dx * sin + dz * cos;
        return new WingtipVapor.Spec(-x, 1.734F, z, 0.050F, 0.070F);
    }

    // ---------------------------------------------------------------- 座舱玻璃（菲涅尔）

    /** 玻璃着色用的复用缓冲（渲染线程独占）。 */
    private static final Matrix4f GLASS_INV = new Matrix4f();
    private static final Matrix3f GLASS_NRM = new Matrix3f();
    private static final Vector3f GLASS_CAM = new Vector3f();
    private static final Vector3f GLASS_NW = new Vector3f();
    private static final Vector3f GLASS_VW = new Vector3f();

    /** 世界空间光源方向：与 {@code minecraft_mix_light} 的 L0 同侧（机背天光）。 */
    private static final Vector3f GLASS_LIGHT = new Vector3f(0.30F, 0.92F, -0.25F).normalize();

    /** 正视时的透过率（顶点 alpha 上限 × 贴图 alpha）：越小越透。 */
    private static final float GLASS_CLEAR_ALPHA = 28.0F;
    /**
     * 掠射时额外叠加的反射强度。
     *
     * <p>2026-11-13「脏灰罩子」修复：原值 180 让掠射区 alpha 冲到 38+180=218
     * （再乘贴图 alpha 240 ≈ <b>81% 不透明</b>），弧形舱盖对水平视线大部分是掠射
     * ⇒ 从外面看整片灰白蒙罩、座椅/HUD 全糊。对照 AshVehicle 的观感（玻璃面贴图
     * alpha=0 几乎全透，只留少量青色高光 texel），把菲涅尔幅度砍掉 61%：
     * 掠射最高 28+70=98 ≈ 37%，舱内恢复可读；反光「有」但不再糊。
     */
    private static final float GLASS_FRESNEL_ALPHA = 70.0F;
    /**
     * 高光（太阳反光）强度：小片锐利的高光区允许接近不透明 —— 反射辨识度靠它，
     * 且它只占整片玻璃极小面积，不参与「蒙罩」。
     */
    private static final float GLASS_SPEC_ALPHA = 60.0F;

    /**
     * 画座舱玻璃：<b>逐顶点菲涅尔</b>，让玻璃像真玻璃一样随视角变化。
     *
     * <h2>为什么必须逐顶点（不能只靠贴图）</h2>
     * 真玻璃的观感来自两条与<b>视角</b>有关的物理：
     * <ul>
     *   <li><b>菲涅尔反射</b>：正视几乎全透，掠射（视线贴着一层薄膜）强烈反射天光；</li>
     *   <li><b>太阳高光</b>：反射光方向与光源对齐时出现一小片高亮。</li>
     * </ul>
     * 贴图只知道 UV，做出来的是「转到某个角度才亮」的死反光。这里在 CPU 上按顶点算：
     * 顶点 alpha 与颜色随 {@code |N·V|} 变化，贴图只提供一层中性玻璃色。
     *
     * <h2>坐标系（关键）</h2>
     * {@code EntityRenderDispatcher} 已经把实体平移到「相对相机」的位置，所以
     * {@code pose.last().pose()} 是<b>模型 → 相机相对世界</b>的矩阵，<b>相机就在原点</b>。
     * 把它的逆作用到原点上就得到「相机在模型空间的位置」，逐顶点算 {@code V = cam − p}
     * 即可 —— 不需要去读 {@code Camera} 的世界坐标（那样还要再减实体位置，容易错）。
     */
    /**
     * 玻璃是否使用<b>面法线着色</b>（true = 整片三角一个颜色/法线，出现「钻石切面」感；
     * false = 逐顶点插值，连续渐变）。
     *
     * <p>⛔ 2026-11-13 改回 false：面法线让每个三角形一整片同色，近看就是一块块
     * 「纯色灰补丁」（玩家反馈的「座舱玻璃有些地方是纯色灰色」有一半来自这里）。
     * 玻璃三角只有几百个，弧面上相邻面的法线差很小、菲涅尔差异却被量化成台阶；
     * 逐顶点插值后高光带连续，才像真玻璃。离线预览仍用面法线近似（仅诊断用）。
     */
    private static final boolean GLASS_FLAT_SHADING = false;

    private static void drawCanopyGlass(IcbmMesh.Part canopy, PoseStack pose,
                                        VertexConsumer vc, int light) {
        Matrix4f mat = pose.last().pose();
        GLASS_INV.set(mat).invert();
        GLASS_INV.transformPosition(0.0F, 0.0F, 0.0F, GLASS_CAM);
        GLASS_NRM.set(pose.last().normal());
        if (GLASS_FLAT_SHADING) {
            // 面法线：颜色按三角形质心算、法线也写面法线（漫反射一起变硬）⇒ 切面感。
            canopy.drawFlatShaded(mat, pose.last().normal(), vc, light,
                    GLASS_CAM.x, GLASS_CAM.y, GLASS_CAM.z, F14Renderer::glassArgb);
        } else {
            canopy.drawShaded(mat, pose.last().normal(), vc, light,
                    GLASS_CAM.x, GLASS_CAM.y, GLASS_CAM.z, F14Renderer::glassArgb);
        }
    }

    /**
     * 逐顶点玻璃着色（{@link IcbmMesh.Part#drawShaded} 的回调）。
     *
     * @param nx/ny/nz 模型空间法线
     * @param vx/vy/vz 模型空间「顶点 → 相机」
     * @return 打包 ARGB
     */
    private static int glassArgb(float nx, float ny, float nz, float vx, float vy, float vz) {
        float len = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (len < 1.0E-6F) {
            return 0;                        // 退化：完全透明，宁可不画也别糊一屏
        }
        // 菲涅尔：|N·V| 越接近 0（视线越掠）反射越强。三次方近似 Schlick。
        float ndv = Math.abs(nx * vx + ny * vy + nz * vz) / len;
        float inv = 1.0F - Mth.clamp(ndv, 0.0F, 1.0F);
        float fresnel = inv * inv * inv;

        // 世界空间法线 / 视线（法线矩阵对刚体变换就是旋转；只看方向，不归一化缩放）
        GLASS_NW.set(nx, ny, nz).mul(GLASS_NRM).normalize();
        GLASS_VW.set(vx, vy, vz).mul(GLASS_NRM).normalize();
        // 反射方向 R = V − 2(V·N)N（V 是「相机→顶点」，即入射方向）
        float dn = GLASS_VW.dot(GLASS_NW);
        GLASS_VW.fma(-2.0F * dn, GLASS_NW);
        float spec = Math.max(0.0F, GLASS_VW.dot(GLASS_LIGHT));
        spec *= spec;
        spec *= spec;                        // ^4
        spec *= spec;                        // ^8
        spec *= spec;                        // ^16

        float k = Mth.clamp(fresnel + 0.75F * spec, 0.0F, 1.0F);
        // 天空反射随法线朝上程度偏冷白（机背天光 vs 地平线灰）。
        // 反射色的 k 项同步压暗（2026-11-13）：k≈1 的掠射区原来是全白 (0.60+0.40k)，
        // 叠在 81% 不透明 alpha 上就是「白雾罩」；压到 0.85 后是清透的天光带。
        float sky = 0.66F + 0.22F * Mth.clamp(GLASS_NW.y * 0.5F + 0.5F, 0.0F, 1.0F);
        int r = (int) (255.0F * (0.55F + 0.30F * k) * sky);
        int g = (int) (255.0F * (0.62F + 0.26F * k) * sky);
        int b = (int) (255.0F * (0.68F + 0.20F * k) * sky);
        int a = (int) Mth.clamp(GLASS_CLEAR_ALPHA + GLASS_FRESNEL_ALPHA * fresnel
                + GLASS_SPEC_ALPHA * spec, 0.0F, 240.0F);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /** 渲染线程独占的临时四元数：{@code mulPose} 内部立即拷贝，逐帧复用安全。 */
    private static final Quaternionf SCRATCH_Q = new Quaternionf();

    /** 绕部件枢轴 + 自转轴旋转后绘制（pushPose/popPose 自包含）。 */
    private static void drawSpun(PoseStack pose, VertexConsumer vc, IcbmMesh.Part part,
                                 float degrees, int light) {
        if (part == null) {
            return;
        }
        pose.pushPose();
        pose.translate(part.px, part.py, part.pz);
        pose.mulPose(SCRATCH_Q.rotationAxis(
                (float) Math.toRadians(degrees), part.ax, part.ay, part.az));
        pose.translate(-part.px, -part.py, -part.pz);
        part.draw(pose.last().pose(), pose.last().normal(), vc, light);
        pose.popPose();
    }

    /**
     * 跟随主机翼后掠的部件（襟翼）。
     *
     * <p>烘焙时机翼与襟翼是<b>各自独立的部件</b>，枢轴都写在模型空间 —— 机翼绕
     * 翼根旋转时，襟翼不会自动跟随。这里在襟翼自身偏转之外再套一层「绕同一
     * 翼根铰链的后掠旋转」，两层 pose 叠加即等价于「子节点继承父节点变换」。
     *
     * <p>⛔ <b>必须用该侧机翼自己的枢轴</b>。左右机翼的 {@code pivot.x} 符号相反
     * （-1.699 / +1.696），初版用 {@code Math.abs(wingL.px)} 给两侧共用 ——
     * 左翼襟翼于是绕镜像点旋转，后掠 48° 时整个襟翼偏出机身 <b>3.4 格</b>，
     * 表现为「机翼收起时部件纹理位置偏移」（2026-11-07 实机截图）。
     *
     * @param wing 该侧机翼部件（提供翼根铰链的三维位置）；为 null 时退化为襟翼自身枢轴
     */
    private static void drawFollowingWing(PoseStack pose, VertexConsumer vc,
                                          IcbmMesh.Part part, IcbmMesh.Part wing,
                                          float wingDeg, float selfDeg, int light) {
        if (part == null) {
            return;
        }
        float hx = wing != null ? wing.px : part.px;
        float hy = wing != null ? wing.py : part.py;
        float hz = wing != null ? wing.pz : part.pz;
        pose.pushPose();
        pose.translate(hx, hy, hz);
        pose.mulPose(SCRATCH_Q.rotationAxis(
                (float) Math.toRadians(wingDeg), 0.0F, 1.0F, 0.0F));
        pose.translate(-hx, -hy, -hz);
        drawSpun(pose, vc, part, selfDeg, light);
        pose.popPose();
    }

    /**
     * 客户端起落架动画（0 = 放下，1 = 收起），<b>帧率无关</b>。
     *
     * <p>⛔ 不能用 {@code Mth.approach} 的固定步长：那是「每帧加 0.03」，
     * 240 fps 下 0.14 秒收完、30 fps 下 1.1 秒 —— 同一动作的时长随帧率变 8 倍。
     * 这里用指数平滑 {@code 1−exp(−dt/τ)}，τ 固定 0.16 s，任何帧率下都是同一条曲线。
     */
    private static float gearAnim(F14Entity entity) {
        float target = entity.isGearDown() ? 0.0F : 1.0F;
        float v = entity.gearAnimClient();
        if (v < 0.0F) {
            v = target;
        }
        float dt = Minecraft.getInstance().getDeltaFrameTime();
        if (!(dt > 0.0F) || dt > 0.2F) {
            dt = 1.0F / 60.0F;      // 首帧 / 卡顿：退回 60fps 步长，避免一帧到位
        }
        float k = 1.0F - (float) Math.exp(-dt / GEAR_ANIM_TAU);
        v += (target - v) * k;
        entity.gearAnimClient(v);
        return v;
    }

    /**
     * 机身底部挂弹（2×2 机腹挂架）：逐槽按该槽实际装填的弹种选网格、按该槽的挂点绘制。
     *
     * <p>弹种来自同步槽 {@code DATA_SLOT_KINDS}，挂点来自
     * {@link F14Stations#SLOT_STATIONS} 的同一行 —— 发射走的是同一张表。
     */
    private static void drawOrdnance(F14Entity entity, PoseStack pose,
                                     MultiBufferSource buffers, int light) {
        for (int i = 0; i < F14Stations.SLOT_STATIONS.length; i++) {
            AmmoKind kind = AircraftAmmoBay.unpackKind(
                    entity.slotKinds(i / AircraftAmmoBay.SLOTS_PER_WORD),
                    i % AircraftAmmoBay.SLOTS_PER_WORD);
            if (kind == null) {
                continue;
            }
            AamRenderer.drawAtStation(pose, buffers, light,
                    AamRenderer.meshIdOfModel(AircraftMissileEntity.modelOf(kind)),
                    F14Stations.SLOT_STATIONS[i]);
        }
    }

    private static boolean isFirstPersonPilot(F14Entity entity) {
        Minecraft mc = Minecraft.getInstance();
        return mc.options.getCameraType().isFirstPerson()
                && mc.player != null
                && mc.player == entity.getControllingPassenger();
    }
}
