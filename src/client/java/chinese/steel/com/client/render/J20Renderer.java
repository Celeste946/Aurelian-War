package chinese.steel.com.client.render;

import chinese.steel.com.client.model.IcbmMesh;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.entity.AircraftAmmoBay;
import chinese.steel.com.entity.AircraftMissileEntity;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.J20Stations;
import chinese.steel.com.item.AmmoKind;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.joml.Quaternionf;

/**
 * J-20 渲染器（对齐主包 F16bRenderer：姿态来自四元数，不再用欧拉角）。
 *
 * <pre>
 *   机体     直接 mulPose(orientationAt(partialTick)) —— 四元数即渲染姿态，
 *            天然支持筋斗/横滚全姿态；不再有 Y·X·Z 欧拉分解
 *   鸭翼     绕翼根铰链（烘焙 axis ≈ +X，含俯仰安装角分量）随俯仰偏转 ±24°
 *   垂尾     绕根部竖直铰链随滚转偏转 ±26°
 *   起落架   放下原样绘制；收起 = 折叠 92° + 平移复合藏入机身内腔
 *            （前起 上提 0.25 + 侧移 0.20；主起 内移 0.60 + 前移 1.20）
 *   舱门     前舱门关闭贴合腹下；主舱门板常绘（轮舱盖板视觉）
 *   内饰     interior（座椅/地板/侧台，随环境光）+ interiorPanel（仪表面板，全亮）
 *            走独立贴图 j20_interior.png —— 原网格的座舱内壁没有专属 UV
 *   座舱盖   canopy（玻璃 texel）+ canopyFrame（源贴图玻璃面）双半透明
 * </pre>
 *
 * <p>旋转一律 {@code translate(p) → rotate → translate(−p)}。轴与枢轴来自烘焙文件。
 */
public class J20Renderer extends EntityRenderer<J20Entity> {

    /**
     * <b>翼尖涡参数</b>（单位 = 方块；本渲染器 pose 直接是方块空间，不乘 1/16）。
     *
     * <p>前三项由 {@code j20_mesh.json} 的 body 网格实测：翼展最外 {@code |x|=4.75}，
     * 外侧 4% 顶点 {@code z∈[3.841, 4.992]}、{@code y∈[1.448, 1.627]}
     * ⇒ 翼尖 (4.70, 1.54, 4.95)。
     *
     * <p>末两项是涡核物理参数：初始可见半径 {@code r0=0.050} 方块，湍流扩散系数
     * {@code k=0.070} 方块/√秒，由 {@code r_c(t)=r0+k·√t} 决定涡核随下游逐渐变粗变淡。
     * 涡迹长度由 {@code WingtipVapor.MAX_AGE=6 s} 的时间寿命决定（随空速自然拉长）。
     *（2026-11-28 气流特效已按用户要求移除，spec 保留供恢复。）
     */
    @SuppressWarnings("unused")
    private static final WingtipVapor.Spec WINGTIP_SPEC = new WingtipVapor.Spec(
            4.70F, 1.54F, 4.95F, 0.050F, 0.070F);

    /** 起落架完全收起时的折叠角（度）。 */
    private static final float GEAR_FOLD_DEG = 92.0F;
    /** 前起落架折叠后的上提量（格）。 */
    private static final float GEAR_F_LIFT = 0.25F;
    /**
     * 前起落架折叠后的侧移量（格，+X）。
     * 折叠+上提 0.25 后支柱/轮组下缘仍低于机腹蒙皮最深 0.50 格（裸露 36/576 顶点，
     * tools/j20_gear_bay_preview.py 顶点级仿真）；再向 +X 侧移 0.20 错开中线
     * 轮舱开口后裸露归零（0/576）。
     */
    private static final float GEAR_F_INSET = 0.20F;
    /**
     * 主起落架折叠后的内移量（格，向机身中线）+ 前移量（格，−Z）。
     *
     * <p>机身中央腔顶面起伏：z∈[0.2,0.8] 天花板 2.01（座舱/前机身下方最厚），
     * z∈[1.1,2.2] 仅 0.98~1.50（进气道间凹谷/轮舱区）。旧参数「内移 0.40 + 上提
     * 0.40」把轮组（y 顶 1.99）压进低天花板区 → 俯视穿出机背 0.49 格（实测
     * 「轮子露出机身上方」）。现改为「内移 0.60 + 前移 1.20 + 不上提」：收起位
     * x±[0.50,0.78]、y[1.10,1.59]、z[−0.39,0.93]，完全落入厚腔（天花板 1.71~2.01，
     * 顶部余量 0.12+；机腹 0.85，底部余量 0.23+），顶/底双侧包络。
     */
    private static final float GEAR_SIDE_INSET = 0.60F;
    private static final float GEAR_SIDE_FWD = -1.20F;
    /** 前起舱门关闭角（度）。 */
    private static final float DOOR_CLOSE_DEG = 95.0F;
    /** 起落架收放速度（每帧逼近量）。 */
    private static final float GEAR_ANIM_STEP = 0.03F;
    /** 鸭翼偏转：俯仰角 × 系数。 */
    private static final float CANARD_PER_PITCH = 0.9F;
    private static final float CANARD_LIMIT = 24.0F;
    /** 垂尾偏转：滚转角 × 系数。 */
    private static final float RUDDER_PER_ROLL = 0.9F;
    private static final float RUDDER_LIMIT = 26.0F;

    // ---- 翼下挂载导弹 ----
    // 挂点表唯一真源在 {@link J20Stations}（模型空间，nose −Z / 机体原点在重心底部）：
    // 渲染与发射共用同一张表，杜绝「看得见的弹」与「打出去的弹」错位。

    public J20Renderer(EntityRendererProvider.Context context) {
        super(context);
        this.shadowRadius = 5.5F;
        this.shadowStrength = 0.55F;
    }

    /**
     * 座舱内饰专用贴图（2026-11-14 用户补充的 {@code j-20_glow.png}）。
     *
     * <p>它是一张<b>只有座舱内部有像素</b>的独立图集：座椅盘、仪表面板、地板带。
     * 不与机身共用 j20.png —— 机身图集里那些区域是另一套旧美术，而且内部三角形
     * 在原网格里压根没有专属 UV（实测座舱内壁采样的是机身蒙皮，重合率 0%）。
     */
    private static final ResourceLocation INTERIOR_TEX =
            chinese.steel.com.IcbmMod.id("textures/entity/j20_interior.png");

    @Override
    public ResourceLocation getTextureLocation(J20Entity entity) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.J20);
        return mesh != null ? mesh.texture()
                : chinese.steel.com.IcbmMod.id("textures/entity/j20.png");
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

    @Override
    public void render(J20Entity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
        IcbmMesh mesh = IcbmMeshLibrary.get(IcbmMeshLibrary.J20);
        if (mesh == null) {
            return;
        }
        // 残骸外观：进度化烧焦 / 烧穿 / 自发光热区 + 区域解体（详见 IcbmMesh.setWreckMode）
        IcbmMesh.setWreckMode(entity);
        // ⚠️ 不透明 / 半透明 VertexConsumer 的获取顺序决定 MultiBufferSource 的
        // 批次 flush 顺序（按首次 getBuffer 排列）：半透明必须最后一个创建，
        // 否则座舱盖玻璃批次会排在翼下挂弹等不透明批次之前被 flush（透明先画、
        // 不透明后覆盖的隐患）。vcGlass 延迟到 canopy 绘制前获取（见 render 尾部）。
        // ⛔ 同理，任何**新 RenderType** 都不能在 vc 还要继续用的时候提前 getBuffer：
        // 取新类型会 endBatch 掉当前共享缓冲，之后再用旧 vc 画的顶点会被按新类型
        // flush —— 实测表现为「整个机身变成内饰贴图的黑色」。
        VertexConsumer vc = buffers.getBuffer(RenderType.entityCutoutNoCull(mesh.texture()));

        pose.pushPose();
        // 四元数即渲染姿态（对齐主包 F16bRenderer：orientationAt + mulPose）
        Quaternionf orient = entity.orientationAt(partialTicks, SCRATCH_Q);
        pose.mulPose(orient);

        IcbmMesh.Part body = mesh.part("body");
        if (body != null) {
            body.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        }

        // ---- 解体碎片：被撕开的翼面用同一份几何单独绘制 ----
        // ⚠️ 紧跟 body：后面切贴图/切半透明都会 endBatch，旧 vc 复位后写入无效。
        chinese.steel.com.client.fx.WreckShell.draw(entity, mesh, pose, vc, packedLight, partialTicks);

        // ---- 鸭翼：随俯仰偏转（抬头 → 后缘下压增升）----
        float pitchDeg = FlightModel.pitchDegrees(orient);
        float bankDeg = FlightModel.bankAngle(orient) * Mth.RAD_TO_DEG;
        float canard = Mth.clamp(pitchDeg * CANARD_PER_PITCH, -CANARD_LIMIT, CANARD_LIMIT);
        drawSpun(pose, vc, mesh.part("canardL"), canard, packedLight);
        drawSpun(pose, vc, mesh.part("canardR"), canard, packedLight);

        // ---- 垂尾：随滚转偏转 ----
        float rudder = Mth.clamp(-bankDeg * RUDDER_PER_ROLL, -RUDDER_LIMIT, RUDDER_LIMIT);
        drawSpun(pose, vc, mesh.part("rudderL"), rudder, packedLight);
        drawSpun(pose, vc, mesh.part("rudderR"), rudder, packedLight);

        // ---- 起落架动画（客户端状态机：isGearDown 为目标）----
        // 第一人称驾驶员不绘制起落架：座舱眼位 (0, 2.0, −3.8) 与前起落架
        // gearF（z −3.52~−3.08）近邻，低头即见支柱与轮子穿舱，严重破坏沉浸感。
        // 第三人称/其他玩家视角照常绘制。舱门贴腹下不挡座舱视线，保留。
        if (!isFirstPersonPilot(entity)) {
            float gear = gearAnim(entity);
            IcbmMesh.Part gearF = mesh.part("gearF");
            if (gearF != null) {
                pose.pushPose();
                pose.translate(GEAR_F_INSET * gear, GEAR_F_LIFT * gear, 0.0F);
                if (gearF.ax < 0.0F) {
                    drawSpun(pose, vc, gearF, -GEAR_FOLD_DEG * gear, packedLight);
                } else {
                    drawSpun(pose, vc, gearF, GEAR_FOLD_DEG * gear, packedLight);
                }
                pose.popPose();
            }
            IcbmMesh.Part gearL = mesh.part("gearL");
            if (gearL != null) {
                pose.pushPose();
                pose.translate(GEAR_SIDE_INSET * gear, 0.0F, GEAR_SIDE_FWD * gear);   // 左侧内移+前移
                drawSpun(pose, vc, gearL, GEAR_FOLD_DEG * gear, packedLight);
                pose.popPose();
            }
            IcbmMesh.Part gearR = mesh.part("gearR");
            if (gearR != null) {
                pose.pushPose();
                pose.translate(-GEAR_SIDE_INSET * gear, 0.0F, GEAR_SIDE_FWD * gear);  // 右侧内移+前移
                drawSpun(pose, vc, gearR, GEAR_FOLD_DEG * gear, packedLight);
                pose.popPose();
            }
        }

        // ---- 舱门 ----
        // 主舱门常绘：起落架收起位（x≈±0.7~1.1）与门板（x≈±1.15~1.49）不再重叠，
        // 门板维持轮舱盖板视觉；旧「gear≥0.85 跳绘」是为避免与旧收纳位穿模，已无必要。
        float gear = gearAnim(entity);
        drawSpun(pose, vc, mesh.part("doorF"), -DOOR_CLOSE_DEG * gear, packedLight);
        IcbmMesh.Part doorL = mesh.part("doorL");
        if (doorL != null) {
            doorL.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        }
        IcbmMesh.Part doorR = mesh.part("doorR");
        if (doorR != null) {
            doorR.draw(pose.last().pose(), pose.last().normal(), vc, packedLight);
        }

        // ---- 翼下挂载导弹：必须在所有使用机体贴图的几何之后 ----
        // drawWingOrdnance 会 getBuffer(弹体贴图)（PL-10 → ordnance / AIM-9 → aim9）。
        // 1.20.1 的 MultiBufferSource 在切换 RenderType 时会 endBatch 掉上一个共享缓冲；
        // 如果像旧版那样在机身之后立刻画挂弹，随后再用 vc 画鸭翼/垂尾/起落架/舱门，
        // 这些顶点就会被按**弹体贴图** flush —— 换弹种后机身局部纹理被污染/变黑。
        // 因此这里必须等机体所有 cutout 几何画完，再切到弹体贴图。
        drawWingOrdnance(entity, pose, buffers, packedLight);

        // ---- 座舱内饰：所有 cutout 几何画完之后、玻璃之前 ----
        // 顺序不是审美问题：entitySolid 与 entityCutoutNoCull 共用同一个共享缓冲，
        // getBuffer 切类型会 endBatch 掉上一个类型。如果把 vcInner 放在机身之前取，
        // 之后再用 vc 画机身，机身顶点就会被按内饰贴图 flush（实测：整机变黑）。
        // 因此这里取 vcInner 之后**不再使用 vc**，紧接着才是玻璃。
        //
        // 用 entitySolid 而不是 entityCutoutNoCull：内饰美术的 alpha 只有 30~125，
        // cutout 的 alpha test（阈值 0.5）会把它们全部丢弃，表现为内饰完全消失。
        VertexConsumer vcInner = buffers.getBuffer(RenderType.entitySolid(INTERIOR_TEX));
        // 面板单独用全亮光照：MFD 与仪表是自发光的，跟着环境亮度走夜里就是一块黑板；
        // 座椅/地板仍用环境光照，否则夜里座椅会「发光」。
        IcbmMesh.Part inner = mesh.part("interior");
        if (inner != null) {
            // ⛔ 剔除「贴在眼位正上方 0.1 格的水平内衬面」（y=2.10，眼位 y=2.00）：
            //    它距眼睛太近，抬头即占满整个上方视野，把座舱盖玻璃和天空全挡住；
            //    其采样是内饰贴图的棕色皮革区（RGBA 99,53,25,125），而 entitySolid
            //    忽略 alpha —— 画出来就是一块不透明深褐色板。用户报的
            //    「顶部玻璃是黑色/棕色」实际是它，不是玻璃。
            //    判据用几何（高位 + 水平 + 近中线）而非三角形索引：重烘焙后索引会变。
            inner.drawFiltered(pose.last().pose(), pose.last().normal(), vcInner, packedLight,
                    255, 255, 255, 255,
                    (cx, cy, cz, nx, ny, nz) ->
                            cy > 2.05F && Math.abs(ny) > 0.85F && Math.abs(cx) < 0.25F);
        }
        IcbmMesh.Part innerPanel = mesh.part("interiorPanel");
        if (innerPanel != null) {
            innerPanel.draw(pose.last().pose(), pose.last().normal(), vcInner,
                    LightTexture.FULL_BRIGHT);
        }

        // ---- 座舱盖：舱盖侧框架（源贴图玻璃面）+ 主舱盖（玻璃 texel），最后绘制 ----
        // ⚠️ vcGlass 必须在所有不透明几何（机身/挂弹/起落架/舱门）之后再获取，
        // 保证半透明批次排在最后 flush。
        VertexConsumer vcGlass = buffers.getBuffer(RenderType.entityTranslucentCull(mesh.texture()));
        IcbmMesh.Part canopyFrame = mesh.part("canopyFrame");
        if (canopyFrame != null) {
            // 贴图采样实测该部件 UV 全部落在 RGBA(85,88,90,255) 的「玻璃面」texel
            // 上（不是金属框架）——旧 tint 255 让它以满 alpha 画出一块不透明深灰
            // 玻璃盖住座舱（「机舱玻璃不透明」的直接原因）。按「源贴图玻璃面」
            // 的本意改为半透明：最终 alpha = 95×255/255 ≈ 37%，内部结构可见。
            canopyFrame.drawTinted(pose.last().pose(), pose.last().normal(), vcGlass, packedLight,
                    255, 255, 255, 95);
        }
        IcbmMesh.Part canopy = mesh.part("canopy");
        if (canopy != null) {
            // 玻璃 texel RGBA(70,82,96,112)，tint alpha 118 → 最终 ~20% 透明。
            // ⛔ tint 颜色必须是白色：旧值 (58,78,96) 把贴图色再乘一道
            //    (70,82,96)×(58,78,96)/255 ≈ (16,25,36) —— 等于把玻璃压成近黑，
            //    这正是「顶部玻璃看起来是黑色」的第二层原因。颜色交给贴图，
            //    tint 只负责调制透明度。
            canopy.drawTinted(pose.last().pose(), pose.last().normal(), vcGlass, packedLight,
                    255, 255, 255, 118);
        }

        // ---- 机翼翼尖气流线：2026-11-28 按用户要求移除（WingtipVapor 类保留，
        //      恢复显示 = 在此处重新调用 WingtipVapor.render(...)）----
        // ⚠️ 半透明批次必须在 vcGlass 之后获取，否则会排在座舱盖之前被 flush。

        // ---- 光影阴影代理：只在 Iris shadow pass 执行（主渲染路径直接返回）----
        // 尾焰画在 WorldRenderEvents 上，永远进不了阴影贴图；实体渲染器是 shadow pass
        // 里唯一会被调用的用户代码，且 Iris 在渲染完实体会 endBatch() 提交缓冲。
        // ⚠️ 必须在 popPose 之前调用：代理需要与机体同一份模型空间 pose。
        chinese.steel.com.client.fx.J20FlameFx.emitShadowProxy(entity, pose, buffers);

        pose.popPose();
        IcbmMesh.setWreckMode(null);
        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight);
    }

    /** 客户端起落架动画：进度存在实体实例上（{@link J20Entity#gearAnimClient()}），
     *  随实体回收自动释放，不依赖实体 id（id 复用会让静态 Map 错位）。 */
    private static float gearAnim(J20Entity entity) {
        float target = entity.isGearDown() ? 0.0F : 1.0F;
        float v = entity.gearAnimClient();
        if (v < 0.0F) {
            v = target;   // 首次渲染：从当前目标态开始，无跳变
        }
        v = Mth.approach(v, target, GEAR_ANIM_STEP);
        entity.gearAnimClient(v);
        return v;
    }

    /**
     * 翼下挂载导弹渲染：逐槽按该槽实际装填的弹种选网格、按该槽的挂点绘制。
     *
     * <p>弹种来自同步槽 {@code DATA_SLOT_KINDS}（服务端权威），挂点来自
     * {@link J20Stations#SLOT_STATIONS} 的同一行 —— 发射走的是同一张表，
     * 因此「看得见的弹」与「打出去的弹」永远同源。空槽不画。
     *
     * <p>网格/资源未就绪时静默跳过（与 {@code IcbmMeshLibrary} 的中间态约定
     * 一致）；第一人称不隐藏——真实飞行员低头可见翼下挂弹。
     */
    private static void drawWingOrdnance(J20Entity entity, PoseStack pose,
                                         MultiBufferSource buffers, int light) {
        for (int i = 0; i < J20Stations.SLOT_STATIONS.length; i++) {
            AmmoKind kind = AircraftAmmoBay.unpackKind(
                    entity.slotKinds(i / AircraftAmmoBay.SLOTS_PER_WORD),
                    i % AircraftAmmoBay.SLOTS_PER_WORD);
            if (kind == null) {
                continue;
            }
            AamRenderer.drawAtStation(pose, buffers, light,
                    AamRenderer.meshIdOfModel(AircraftMissileEntity.modelOf(kind)),
                    J20Stations.SLOT_STATIONS[i]);
        }
    }

    /** 当前视角是否为该机驾驶员的第一人称（此时隐藏起落架，避免穿舱入镜）。 */
    private static boolean isFirstPersonPilot(J20Entity entity) {
        Minecraft mc = Minecraft.getInstance();
        return mc.options.getCameraType().isFirstPerson()
                && mc.player != null
                && mc.player == entity.getControllingPassenger();
    }
}
