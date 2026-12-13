package chinese.steel.com.client;

import chinese.steel.com.client.camera.HelicopterCamera;
import com.mojang.blaze3d.platform.InputConstants;
import org.lwjgl.glfw.GLFW;
import chinese.steel.com.client.camera.JetCameraController;
import chinese.steel.com.client.camera.JetCameraFollower;
import chinese.steel.com.client.fx.IcbmAirburstFx;
import chinese.steel.com.client.fx.IcbmBlastFx;
import chinese.steel.com.client.fx.IcbmBurstFx;
import chinese.steel.com.client.fx.IcbmFlash;
import chinese.steel.com.client.fx.IcbmTracerFx;
import chinese.steel.com.client.fx.IcbmPlumeFx;
import chinese.steel.com.client.fx.FlareDecoyFx;
import chinese.steel.com.client.fx.J20FlameFx;
import chinese.steel.com.client.fx.NukeCloudFx;
import chinese.steel.com.client.gui.B2LoadoutScreen;
import chinese.steel.com.client.gui.IcbmTargetScreen;
import chinese.steel.com.client.gui.VehicleKeysScreen;
import chinese.steel.com.client.hud.AircraftHud;
import chinese.steel.com.client.hud.IcbmHud;
import chinese.steel.com.client.input.VehicleInputMode;
import chinese.steel.com.client.input.VehicleKey;
import chinese.steel.com.client.model.IcbmMeshLibrary;
import chinese.steel.com.client.render.AamRenderer;
import chinese.steel.com.client.render.CiwsBulletRenderer;
import chinese.steel.com.client.render.F14GunBulletRenderer;
import chinese.steel.com.client.render.Ah64Renderer;
import chinese.steel.com.client.render.B2Renderer;
import chinese.steel.com.client.render.IcbmBoosterRenderer;
import chinese.steel.com.client.render.IcbmMissileRenderer;
import chinese.steel.com.client.render.GravityBombRenderer;
import chinese.steel.com.client.render.FlareDecoyRenderer;
import chinese.steel.com.client.render.F14Renderer;
import chinese.steel.com.client.render.F22Renderer;
import chinese.steel.com.client.render.J20Renderer;
import chinese.steel.com.client.render.M1A2Renderer;
import chinese.steel.com.client.render.Mh60Renderer;
import chinese.steel.com.client.render.OrdnanceRenderer;
import chinese.steel.com.client.render.ParachuteRenderer;
import chinese.steel.com.client.render.TelLauncherRenderer;
import chinese.steel.com.client.render.Type1130Renderer;
import chinese.steel.com.client.track.MissileTrackStore;
import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.ParkableVehicle;
import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.JetCockpit;
import chinese.steel.com.entity.Mh60Entity;
import chinese.steel.com.entity.TelLauncherEntity;
import chinese.steel.com.net.AircraftControlPayload;
import chinese.steel.com.net.B2LoadoutOpenPayload;
import chinese.steel.com.net.IcbmEventPayload;
import chinese.steel.com.net.IcbmStatusPayload;
import chinese.steel.com.net.TelControlPayload;
import chinese.steel.com.net.M1A2ControlPayload;
import chinese.steel.com.net.VehicleParkAckPayload;
import chinese.steel.com.net.VehicleParkPayload;
import chinese.steel.com.registry.IcbmRegistry;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import chinese.steel.com.client.gui.PowerSupplyScreen;
import chinese.steel.com.client.gui.RefineryScreen;
import chinese.steel.com.IcbmMod;
import chinese.steel.com.client.render.ServiceRenderer;
import chinese.steel.com.registry.ModBlockEntities;
import chinese.steel.com.registry.ModMenus;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.BlockEntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackType;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * 客户端初始化：渲染器 / 网格资源重载 / 键位 / HUD / 事件表现。
 *
 * 输入链路：每 tick 把「油门 / 转向 / 总距 / 动作」打包成 {@link TelControlPayload}（发射车）或 {@link AircraftControlPayload}（航空器）发给服务端；不依赖原版骑乘输入（原版对非
 * LivingEntity 载具不做 W/S 处理）。
 *
 * 左键 / 右键不再走原版 {@code KeyMapping}：载具模态（{@link VehicleInputMode}）在 GLFW 原始事件处就把鼠标吞掉并写入本地键表，因此原版攻击/使用与其他模组的鼠标绑定都不会触发。
 */
public final class IcbmClient {

    /** 本 tick 是否消费到「左键发射」点击（TEL）。 */
    private static boolean pendingLaunch;
    /** 本 tick 是否消费到「右键跟拍」点击（TEL）。 */
    /** 右键点击（TEL）：只剩「蹲下+右键打开装填」一个用途。 */
    private static boolean pendingReloadClick;
    /** 航空器主/副武器点击。 */
    private static boolean pendingPrimary;
    private static boolean pendingSecondary;
    /** 本 tick 是否消费到「热诱弹投放」（AH-64，驾驶位与武器官位共用）。 */
    private static boolean pendingFlare;
    /** 本 tick 消费到的 MH-60M 一次性动作（舱门 / 索降 / 悬停定高）；一 tick 只发一个。 */
    private static byte pendingMh60 = AircraftControlPayload.ACT_NONE;

    // ---- 下机末态（驻机）回传 ----
    /** 本 tick 仍骑乘、且正在被采样的航空器。 */
    /** 正在跟踪末态的载具（航空器或 TEL，统一按 {@link ParkableVehicle} 处理）。 */
    private static Entity parkTracked;
    /** 上一 tick 采样到的本地权威末态（下机那一 tick 用它，而不是已被服务端纠正后的值）。 */
    private static double parkX;
    private static double parkY;
    private static double parkZ;
    private static float parkYaw;
    private static float parkPitch;
    private static float parkRoll;
    private static double parkVx;
    private static double parkVy;
    private static double parkVz;
    private static boolean parkSnapshotValid;
    /** 离机末态流剩余 tick：按下 Shift 后继续逐 tick 覆盖，直到客户端真正收到下机包。 */
    private static int parkStreamTicks;
    /** 驻机报文序号（全局自增；服务端回执原样带回）。 */
    private static int parkSeq;
    /** 离机末态流的最大时长（tick）：覆盖高延迟下「客户端已下机、服务端回包未到」的窗口。 */
    private static final int PARK_STREAM_TICKS = 40;
    /** 上一条成功发出的驻机末态（变化检测用）。 */
    private static boolean parkSentValid;
    private static double parkSentX;
    private static double parkSentY;
    private static double parkSentZ;
    private static float parkSentYaw;
    private static float parkSentPitch;
    private static float parkSentRoll;
    private static double parkSentVx;
    private static double parkSentVy;
    private static double parkSentVz;
    /** AH-64 / B-2 控制包发送闸。 */
    private static final NetInputGate AIRCRAFT_GATE = new NetInputGate();
    /** TEL 控制包发送闸。 */
    private static final NetInputGate TEL_GATE = new NetInputGate();
    /** M1A2 坦克控制包发送闸。 */
    private static final NetInputGate TANK_GATE = new NetInputGate();
    /** 上一 tick 是否在驾驶 M1A2（离开时复位右键缩放）。 */
    private static boolean tankZoomActive;

    public static void init() {
        EntityRendererRegistry.register(IcbmRegistry.TEL, TelLauncherRenderer::new);
        EntityRendererRegistry.register(IcbmRegistry.MISSILE, IcbmMissileRenderer::new);
        EntityRendererRegistry.register(IcbmRegistry.BOOSTER, IcbmBoosterRenderer::new);
        EntityRendererRegistry.register(IcbmRegistry.TYPE1130, Type1130Renderer::new);
        // M1A2 坦克：分层骨骼 + 程序化动画（轮组 / 炮塔 / 火炮 / 舱盖 / 后座）
        EntityRendererRegistry.register(IcbmRegistry.M1A2, M1A2Renderer::new);
        // 120mm 炮弹：复用火箭弹网格（弹头 −Z，与本实体 yaw/pitch 约定一致）
        EntityRendererRegistry.register(IcbmRegistry.TANK_SHELL,
                ctx -> new OrdnanceRenderer<>(ctx, IcbmMeshLibrary.ROCKET, 0.2F));
        EntityRendererRegistry.register(IcbmRegistry.AH64, Ah64Renderer::new);
        EntityRendererRegistry.register(IcbmRegistry.MH60, Mh60Renderer::new);
        EntityRendererRegistry.register(IcbmRegistry.B2, B2Renderer::new);
        EntityRendererRegistry.register(IcbmRegistry.J20, J20Renderer::new);
        // F-14：可变后掠翼 / 全动平尾 / 双垂尾 / 半透明座舱盖
        EntityRendererRegistry.register(IcbmRegistry.F14, F14Renderer::new);
        // F-22：内埋武器舱门 / 全动平尾 / 襟副翼 / 半透明座舱盖
        EntityRendererRegistry.register(IcbmRegistry.F22, F22Renderer::new);
        // 降落伞：跳机后挂在玩家头顶（网格由 GeckoLib 资产烘焙）
        EntityRendererRegistry.register(IcbmRegistry.PARACHUTE, ParachuteRenderer::new);
        // 供电方块：工作叶轮 + 对接飞机的输电管道
        BlockEntityRendererRegistry.register(ModBlockEntities.POWER_SUPPLY,
                ctx -> new ServiceRenderer<>(ctx));
        // RAM Mk 49：IcbmMesh 网格直绘（无目标循环扫描 / 有目标实时瞄准）+ 弹药模式界面
        BlockEntityRendererRegistry.register(ModBlockEntities.RAM_MK49,
                chinese.steel.com.client.render.RamMk49Renderer::new);
        net.fabricmc.fabric.api.client.screenhandler.v1.ScreenRegistry.register(
                ModMenus.RAM_MK49, chinese.steel.com.client.screen.RamMk49Screen::new);
        // 热诱弹：实体本身无几何，视觉 = 三层加色光晕 + FlareDecoyFx 的烟团/火星
        EntityRendererRegistry.register(IcbmRegistry.FLARE, FlareDecoyRenderer::new);
        EntityRendererRegistry.register(IcbmRegistry.ROCKET,
                ctx -> new OrdnanceRenderer<>(ctx, IcbmMeshLibrary.ROCKET, 0.3F));
        EntityRendererRegistry.register(IcbmRegistry.BOMB, GravityBombRenderer::new);
        // 空空导弹：按型号选网格（PL 系=rocket / AIM-9=aim9）
        EntityRendererRegistry.register(IcbmRegistry.AAM, AamRenderer::new);
        // 近防炮实体弹：占位渲染器（视觉在 CiwsBulletFx），注册不可省，
        // 1.20.1 对无渲染器的实体类型 shouldRender 直接 NPE 崩渲染线程
        EntityRendererRegistry.register(IcbmRegistry.CIWS_BULLET, CiwsBulletRenderer::new);
        // F-14 机炮弹：同样只注册占位渲染器（视觉在 F14GunBulletFx）
        EntityRendererRegistry.register(IcbmRegistry.F14_GUN_BULLET, F14GunBulletRenderer::new);
        // 12.7mm 并列机枪弹：占位渲染器（视觉在 TankMgBulletFx），注册不可省
        EntityRendererRegistry.register(IcbmRegistry.TANK_MG_BULLET,
                chinese.steel.com.client.render.TankMgBulletRenderer::new);

        ResourceManagerHelper.get(PackType.CLIENT_RESOURCES)
                .registerReloadListener(new IcbmMeshLibrary());

        // 载具模态输入：独立键表 + GLFW 原始事件钩子（见 VehicleInputMode）
        VehicleInputMode.init();
        // 机载弹药舱界面（箱子版式；菜单类型在 IcbmRegistry 注册）。
        // MenuScreens.register 在 1.20.1 官方映射里是 private，必须走 Fabric 的公开包装。
        net.fabricmc.fabric.api.client.screenhandler.v1.ScreenRegistry.register(
                IcbmRegistry.AIRCRAFT_AMMO_MENU,
                chinese.steel.com.client.gui.AircraftAmmoScreen::new);
        // TEL 弹位装填：与 J-20 弹药舱同一套箱子式容器
        net.fabricmc.fabric.api.client.screenhandler.v1.ScreenRegistry.register(
                IcbmRegistry.TEL_MISSILE_MENU,
                chinese.steel.com.client.gui.TelMissileBayScreen::new);
        // 坦克弹药架：原版箱子纹理（generic_54 上半 3 行 + 玩家背包段）
        net.fabricmc.fabric.api.client.screenhandler.v1.ScreenRegistry.register(
                IcbmRegistry.TANK_AMMO_MENU,
                chinese.steel.com.client.gui.TankAmmoScreen::new);
        // 供电方块补给界面（电量柱 + 走势）
        net.fabricmc.fabric.api.client.screenhandler.v1.ScreenRegistry.register(
                ModMenus.MACHINE, PowerSupplyScreen::new);
        net.fabricmc.fabric.api.client.screenhandler.v1.ScreenRegistry.register(
                ModMenus.REFINERY, RefineryScreen::new);
        // 核爆体积蘑菇云：注册自定义核心着色器 + 世界渲染回调（光影启用时自动回退）
        NukeCloudFx.init();
        // J-20 加力尾焰：自研着色器（温度分层 / 湍流 / 马赫环），同样带回退
        J20FlameFx.init();
        // 尾烟直绘层自研程序：光影下在 Iris final 之后直绘主 framebuffer，
        // 任何光影包都无法对它做 tonemap / 颜色分级，必须先于 J20ExhaustFx.init() 注册
        chinese.steel.com.client.fx.ExhaustShaders.register();
        // 尾烟带 / 凝结尾迹：有驾驶员即显示，与焰层分开（F-14 怠速浓烟、J-20 低烟）
        chinese.steel.com.client.fx.J20ExhaustFx.init();
        // 载具残骸：GPU 程序化烟柱 + 机身着火（替换原版粒子；光影下 END 直绘）
        // 烟必须先于火焰注册：同一渲染阶段按注册顺序 flush，
        // 烟先画、火后叠上去，火焰才能穿透烟雾发光；反过来烟会把火压成灰雾。
        chinese.steel.com.client.fx.WreckSmokeShaders.register();
        chinese.steel.com.client.fx.WreckSmokeFx.init();
        chinese.steel.com.client.fx.WreckFireShaders.register();
        chinese.steel.com.client.fx.WreckFireFx.init();
        // 洲际导弹尾羽：着色器体积烟柱 + 双层锥焰 + 发射台尘云（替换原版粒子尾迹）
        IcbmPlumeFx.init();
        // 洲际导弹空爆体积蘑菇云：复用 icbm_plume 程序的 layer 7/8，与粒子层叠加
        IcbmBurstFx.init();
        // 热诱弹：体积烟团 + 火星（逐帧模拟，状态按实体 id 缓存）
        FlareDecoyFx.init();
        // 空空导弹尾烟：按距离连续布点 + 白热→暖灰长寿命烟团 + 发动机光晕
        // （参考 SW mediumTrail，管线与 FlareDecoyFx 同构；RAM-RIM116A 不参与）
        chinese.steel.com.client.fx.AamTrailFx.init();
        // J-20 操控采集与客户端预测
        J20ControlHandler.register();
        // F-14 操控采集（后掠翼 / 三类导弹，与 J-20 共用同一份 FlightModel.step）
        F14ControlHandler.register();
        // F-22 操控采集与客户端预测（与 J-20 同构，仅机型类型不同）
        F22ControlHandler.register();
        // 驾驶输入必须在实体 tick 之前写入（START），否则客户端预测会慢一 tick
        ClientTickEvents.START_CLIENT_TICK.register(IcbmClient::startTick);
        ClientTickEvents.END_CLIENT_TICK.register(IcbmClient::endTick);
        IcbmHud.register();
        // 导弹飞出客户端加载区后的远程战术跟拍视图
        // J-20 大过载屏幕暗角：必须早于飞行 HUD 注册，否则会盖在仪表/告警文字上
        chinese.steel.com.client.hud.J20GForceFx.register();
        // RWR 威胁状态机：每 tick 推进一次（HUD 只读快照，不在渲染回调里计时）
        chinese.steel.com.client.rwr.RwrModel.register();
        // 直升机旋翼循环音（AH-64 / MH-60M）：跟随实体、随转速改音量与音高
        chinese.steel.com.client.sound.HeliRotorSound.register();
        // MH-60M 索降绳摆动：客户端 Verlet 链，挂点跟随机体、绳尾带惯性滞后（渲染端只读节点）
        chinese.steel.com.client.Mh60RopePhysics.register();
        // 1130 近防炮开火音：由已同步的开火序号驱动，停火 3 tick 内淡出（见类注释）
        chinese.steel.com.client.sound.CiwsFireSound.register();
        // J-20 发动机循环音：随油门/加力改音量与音高，落地停车淡出
        chinese.steel.com.client.sound.J20EngineSound.register();
        // F-22 发动机循环音（与 J-20 同一素材，机型类型不同）
        chinese.steel.com.client.sound.F22EngineSound.register();
        // 坦克音频：引擎两层 / 履带 / 炮塔伺服（事件音由服务端播，见 TankAudioSpec）
        chinese.steel.com.client.sound.tank.TankAudioDirector.register();
        AircraftHud.register();
        // 座舱仪表：左下扇形雷达 PPI + 右上 RWR 表盘（对齐 chinese-steel 扩展包
        // F16bRadar / F16bRwr）。必须注册在 AircraftHud 之后，两者要压在
        // 姿态梯/读数之上，且各自独立判定「本机是否为 J-20/F-14」（JetCockpit 端口）。
        chinese.steel.com.client.hud.RadarHud.register();
        chinese.steel.com.client.hud.RwrHud.register();
        // MH-60M 专属 360° 雷达盘：右下角圆形盘，只给驾驶位看（喷气机的扇形盘右下角本来就是空的）
        chinese.steel.com.client.hud.Mh60RadarHud.register();
        // 右上角玩家击杀播报（服务端 KillFeedPayload 驱动，任何视角/载具都显示）
        chinese.steel.com.client.hud.KillFeedHud.register();
        // 第三人称导弹锁定准星（J-20 / F-14 导弹模式）：屏幕中心的外环 + 内环，
        // 按住 [Z] 索敌收满即锁定、内环转红。必须晚于 AircraftHud，
        // 第三人称驾驶位 HUD 整体让位后，它是画面上唯一的锁定反馈。
        chinese.steel.com.client.hud.ThirdPersonLockReticle.register();
        // 主包「本机 HULL 血条」与「实体头顶血条 HUD」的 1:1 复刻
        chinese.steel.com.client.hud.VehicleStatusBarHud.register();
        // 燃油/电量：与左下角 HULL 血条同一版式，叠在血条正上方
        chinese.steel.com.client.hud.VehicleResourceHud.register();
        // M1A2 坦克炮术准星：画在「炮口真实指向」的投影处 + 装填进度弧
        // （驾驶坦克时原版十字准星由 GuiMixin 隐藏，避免两个准星打架）
        chinese.steel.com.client.hud.TankAimHud.register();
        // M1A2 武器系统 HUD：白 / 琥珀军用简洁风格，右下角面板（主炮 / 机枪双模式）
        chinese.steel.com.client.hud.M1A2WeaponHud.register();
        chinese.steel.com.client.hud.AircraftHealthBarHud.register();
        // 第三人称导弹来袭告警：红框 + 弹名 + 世界坐标（画在飞行 HUD 之上）
        chinese.steel.com.client.hud.MissileWarningHud.register();
        // 敌机目视标记：驾驶喷气机时给视野内的敌机套白色小方框（POSITION_COLOR 几何直绘）
        chinese.steel.com.client.hud.EnemyBoxHud.register();
        // J20MinimapShaders 于 2026-11-14 停止注册：J-20 的圆形地形小地图已被
        // RadarHud 的扇形雷达盘取代（与 chinese-steel 扩展包对齐）。类与着色器
        // 资源保留在仓库中，需要恢复时把这一行放开 + AircraftHud 里恢复 render 调用。
        //
        // MissileReticleShaders 于 2026-11-29 停止注册：lock_reticle 自研核心程序在
        // HudRenderCallback 里立即绘制会与 1.20.1 世界渲染管线互扰（地平线出现横贯
        // 全屏的黑色条带，关闭深度测试/复位 shader 供应商后仍复现）。第三人称锁定准星
        // 改回 HudGfx 线稿图元（见 ThirdPersonLockReticle）。类与着色器资源保留在
        // 仓库中，需要恢复时把下一行放开：
        // chinese.steel.com.client.hud.MissileReticleShaders.register();

        // 机翼翼尖气流线自研程序（主包 f16b_trail 的 1:1 复刻，光影下走兼容批次）
        chinese.steel.com.client.fx.J20TrailShaders.register();
        HudRenderCallback.EVENT.register(IcbmFlash::renderOverlay);
        // 近防炮曳光（AH-64 直射弹道）：自定义顶点色管线（世界渲染阶段，不走原版粒子）
        WorldRenderEvents.AFTER_TRANSLUCENT.register(IcbmTracerFx::render);
        // 近防炮实体弹曳光：曳光跟着真实弹丸画（弹丸物理两端各算一份，弹着特效服务端广播）
        chinese.steel.com.client.fx.CiwsBulletFx.init();
        // F-14 机炮弹曳光：暖白短光条（1200 发/分下靠密度而不是长度）
        chinese.steel.com.client.fx.F14GunBulletFx.init();
        // M1A2 并列机枪弹曳光：橙红短光条（与近防炮的白热弹幕区分）
        chinese.steel.com.client.fx.TankMgBulletFx.init();
        // 武器表现事件（弹着 / 常规弹爆炸 / 炮口焰）：收 WeaponFxPayload → 三个 FX 模块，
        // 共用一个粒子池与一个 AFTER_TRANSLUCENT 回调（见 WeaponFxClient）
        chinese.steel.com.client.fx.WeaponFxClient.init();
        // 炮口焰：1130 按 shotSeq 增量在炮口生成；F-14 / AH-64 走 F14GunBulletFx.spawn
        chinese.steel.com.client.fx.MuzzleFlashFx.register();
        // /icbmfx：光影兼容诊断（Iris/光影包状态 + 每个特效的 custom/compat 路径与原因）
        chinese.steel.com.client.command.FxDiagCommand.register();

        // F-14 机炮开火事件：服务端每发一次广播（驾驶员本人不收），
        // 附近玩家用同一份运动学本地复制一颗曳光，24 格/tick 的弹丸
        // 跟着实体位置同步画会每 2 tick 被传送包拽回，曳光呈锯齿状颠簸。
        ClientPlayNetworking.registerGlobalReceiver(
                chinese.steel.com.net.F14GunFirePayload.TYPE,
                (payload, player, sender) -> chinese.steel.com.client.fx.F14GunBulletFx.spawn(
                        new net.minecraft.world.phys.Vec3(payload.ox(), payload.oy(), payload.oz()),
                        new net.minecraft.world.phys.Vec3(payload.dx(), payload.dy(), payload.dz()),
                        F14Entity.gunMuzzleSpeed()));

        // 武器表现事件（批量）：弹着 / 常规弹爆炸 / 炮口焰，服务端粒子有 32 格广播硬限，
        // 交战距离上原本完全没有反馈
        ClientPlayNetworking.registerGlobalReceiver(
                chinese.steel.com.net.WeaponFxPayload.TYPE,
                (payload, player, sender) ->
                        chinese.steel.com.client.fx.WeaponFxClient.accept(payload));

        // 击杀播报：右上角信息条（服务端判定，全维度广播）。载具用翻译键，客户端按自己的语言显示
        ClientPlayNetworking.registerGlobalReceiver(
                chinese.steel.com.net.KillFeedPayload.TYPE,
                (payload, player, sender) ->
                        chinese.steel.com.client.hud.KillFeedHud.push(
                                payload.killer(),
                                payload.victimIsVehicle()
                                        ? Component.translatable(payload.victim()).getString()
                                        : payload.victim()));

        ClientPlayNetworking.registerGlobalReceiver(IcbmEventPayload.TYPE,
                (payload, player, sender) -> {
                    switch (payload.type()) {
                        case IcbmEventPayload.EV_LAUNCH ->
                                IcbmFlash.onLaunch(payload.x(), payload.y(), payload.z());
                        case IcbmEventPayload.EV_STAGE ->
                                IcbmFlash.onStage(payload.x(), payload.y(), payload.z());
                        case IcbmEventPayload.EV_DETONATE ->
                                IcbmFlash.onDetonate(payload.x(), payload.y(), payload.z(),
                                        payload.radius());
                        case IcbmEventPayload.EV_DETONATE_ICBM -> {
                            // 命中事件现在是全局广播：近处放完整蘑菇云，几千格外
                            // 只给一声传来的闷响（落点/射程/飞行时间由 IcbmImpactNotifier
                            // 打进聊天栏），不在视距外生成上万粒子。
                            if (player.distanceToSqr(payload.x(), payload.y(), payload.z())
                                    <= 512.0D * 512.0D) {
                                IcbmFlash.onIcbmDetonate(payload.x(), payload.y(),
                                        payload.z(), payload.radius());
                            } else {
                                player.playSound(SoundEvents.LIGHTNING_BOLT_THUNDER,
                                        0.45F, 0.35F);
                            }
                        }
                        default -> {
                        }
                    }
                });

        // 导弹实时状态（5Hz，独立于实体追踪范围）：喂给追踪面板与跟拍相机
        ClientPlayNetworking.registerGlobalReceiver(IcbmStatusPayload.TYPE,
                (payload, player, sender) -> {
                    MissileTrackStore.onStatus(payload);
                    // 命中确认：原先是屏幕中上方的 7 秒横幅（IcbmImpactHud，已移除），
                    // 现改为聊天栏一行提示，不遮挡视野，且可翻记录回看。
                    if (payload.phase() == IcbmStatusPayload.PHASE_IMPACT) {
                        IcbmImpactNotifier.announce(player, payload);
                    }
                });

        // 右键 B-2 → 服务端下发打开挂载界面（实体类在主源集，不能直接 new Screen）
        ClientPlayNetworking.registerGlobalReceiver(B2LoadoutOpenPayload.TYPE,
                (payload, player, sender) -> {
                    if (player.level().getEntity(payload.entityId())
                            instanceof B2BomberEntity bomber) {
                        Minecraft.getInstance().setScreen(new B2LoadoutScreen(bomber));
                    }
                });

        // 蹲下右键 J-20 → 打开空空导弹挂载界面（同 B-2 模式）
        ClientPlayNetworking.registerGlobalReceiver(
                chinese.steel.com.net.J20LoadoutOpenPayload.TYPE,
                (payload, player, sender) -> {
                    if (player.level().getEntity(payload.entityId())
                            instanceof J20Entity jet) {
                        Minecraft.getInstance().setScreen(
                                new chinese.steel.com.client.gui.J20LoadoutScreen(jet));
                    }
                });

        // 右键 1130 → 服务端下发打开火控面板（模式选择 / 自动配置，与 B-2 同一模式）
        ClientPlayNetworking.registerGlobalReceiver(
                chinese.steel.com.net.CiwsOpenScreenPayload.TYPE,
                (payload, player, sender) -> {
                    if (player.level().getEntity(payload.entityId())
                            instanceof chinese.steel.com.entity.Type1130Entity turret) {
                        Minecraft.getInstance().setScreen(
                                new chinese.steel.com.client.gui.CiwsControlScreen(turret));
                    }
                });

        // 雷达接触（服务端 20 tick 一次，只发给雷达持有者）
        ClientPlayNetworking.registerGlobalReceiver(
                chinese.steel.com.net.RadarContactsPayload.TYPE,
                (payload, player, sender) ->
                        chinese.steel.com.client.track.RadarContactStore.onContacts(payload));

        // 雷达告警（RWR）：谁正在照我
        // 打击范围（打开打击地图时一次性拉取）：服务器上各玩家已加载的区块
        ClientPlayNetworking.registerGlobalReceiver(
                chinese.steel.com.net.TelStrikeAreaPayload.TYPE,
                (payload, player, sender) -> strikeArea = payload);

        // 下机末态回执：解除驻机保护，并按服务端采纳的位置钉住机体
        ClientPlayNetworking.registerGlobalReceiver(VehicleParkAckPayload.TYPE,
                (payload, player, sender) -> {
                    // 按接口处理：TEL 与航空器共用同一套驻机回执
                    if (player.level().getEntity(payload.entityId())
                            instanceof ParkableVehicle parkable) {
                        parkable.confirmPark(payload.seq(), payload.accepted(),
                                payload.x(), payload.y(), payload.z());
                    }
                });

        chinese.steel.com.IcbmMod.LOGGER.info(
                "[IcbmClient] renderers / mesh library / keybinds / HUD ready");
    }

    /** 写入本地驾驶输入（客户端预测用）。屏幕打开/未驾驶时强制归零，防止「打开地图后车还在往前滑」。 */
    private static void startTick(Minecraft mc) {
        Player player = mc.player;
        // 地面载具（TEL）的「离开载具」→ 原版 Shift；飞机统一走 DismountIntent。
        VehicleInputMode.syncVanillaShiftDismount(mc);
        // 独立按键面板：属于「普通模式」的 KeyMapping，模态内也放行这个键。
        while (VehicleInputMode.consumeOpenRequest()) {
            if (mc.screen == null) {
                mc.setScreen(new VehicleKeysScreen());
            }
        }
        // 装填窗口打开期间持续续期「抑制 Shift 下车」：关窗那一刻若 Shift 还按着，
        // 也不会立刻把玩家踢下车（给 10 tick 松手时间）。
        if (mc.screen instanceof chinese.steel.com.client.gui.TelMissileBayScreen) {
            suppressShiftTicks = 10;
        }

        // ---- 发射车 ----
        if (player != null && mc.screen == null
                && player.getVehicle() instanceof TelLauncherEntity) {
            // 左键发射 / 右键（配蹲下）开装填：模态已在 GLFW 原始事件处吞掉鼠标，
            // 这里只从本地键表取点击，不再经过原版 keyAttack/keyUse。
            while (VehicleInputMode.consumeClick(VehicleKey.PRIMARY)) {
                pendingLaunch = true;
            }
            // 2026-12-06：「蹲下 + 右键开装填」的点击必须是本 tick 的边沿。
            // 旧实现不清空：上车后随手一次右键会把 pendingReloadClick 永久置 true，
            // 之后每一次按 Shift 下车都被 sendTel 当成「开导弹容器」，
            // 于是既不发 ACT_DISMOUNT（下不去车），又弹出一个弹位容器界面。
            // 这里每 tick 先清掉上一 tick 的残留，再消费本 tick 的点击。
            pendingReloadClick = false;
            while (VehicleInputMode.consumeClick(VehicleKey.SECONDARY)) {
                pendingReloadClick = true;
            }
        } else {
            pendingLaunch = false;
            pendingReloadClick = false;
        }
        if (player != null && mc.screen == null
                && player.getVehicle() instanceof TelLauncherEntity tel) {
            tel.clientThrottle = axis(VehicleKey.FORWARD, VehicleKey.BACK);
            tel.clientSteer = axis(VehicleKey.LEFT, VehicleKey.RIGHT);
            if (VehicleInputMode.isDown(VehicleKey.DISMOUNT) && suppressShiftTicks <= 0
                    && !pendingReloadClick) {
                // 在实体 tick（本地预测）之前冻结：离机末态就是玩家看到的当前位置。
                // pendingReloadClick 表示 Shift 是配合右键开装填菜单，不是下车。
                tel.beginClientDismountFreeze();
            }
        } else if (player != null
                && mc.screen instanceof chinese.steel.com.client.gui.TelMissileBayScreen
                && player.getVehicle() instanceof TelLauncherEntity tel) {
            // 装填菜单打开期间松开油门/方向：否则界面开着而车继续按上一帧输入行驶
            tel.clientThrottle = 0.0F;
            tel.clientSteer = 0.0F;
            tel.cancelClientDismountFreeze();
        }

        // ---- 航空器 ----
        if (player != null && mc.screen == null
                && player.getVehicle() instanceof AbstractAircraftEntity air) {
            while (VehicleInputMode.consumeClick(VehicleKey.PRIMARY)) {
                pendingPrimary = true;
            }
            while (VehicleInputMode.consumeClick(VehicleKey.SECONDARY)) {
                pendingSecondary = true;
            }
            // B-2 座舱是整块不透明蒙皮：不支持第一人称。F5 在模态里被吞掉，
            // 这里每 tick 把相机钉在第三人称背面。
            if (air instanceof B2BomberEntity) {
                if (mc.options.getCameraType() != CameraType.THIRD_PERSON_BACK) {
                    mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
                }
                // 弹种切换走鼠标滚轮 + 右下角 HUD（B2WeaponWheel），不再占用 J 键。
            }
            // AH-64 热诱弹：驾驶位与武器官位都能投，所以这里只按「机型」判断、
            // 不区分是不是 controlling passenger。MH-60M 没有热诱弹，J 键留给它什么也不做。
            if (air instanceof Ah64Entity && !(air instanceof Mh60Entity)) {
                while (VehicleInputMode.consumeClick(VehicleKey.FLARE)) {
                    pendingFlare = true;
                }
            }
            // MH-60M：舱门 / 索降 / 悬停定高都是上升沿动作，同一 tick 只发一个。
            if (air instanceof Mh60Entity) {
                if (VehicleInputMode.consumeClick(VehicleKey.MH60_DOOR_L)) {
                    pendingMh60 = AircraftControlPayload.ACT_MH60_DOOR_L;
                } else if (VehicleInputMode.consumeClick(VehicleKey.MH60_DOOR_R)) {
                    pendingMh60 = AircraftControlPayload.ACT_MH60_DOOR_R;
                } else if (VehicleInputMode.consumeClick(VehicleKey.MH60_ROPE_L)) {
                    pendingMh60 = AircraftControlPayload.ACT_MH60_ROPE_L;
                } else if (VehicleInputMode.consumeClick(VehicleKey.MH60_ROPE_R)) {
                    pendingMh60 = AircraftControlPayload.ACT_MH60_ROPE_R;
                } else if (VehicleInputMode.consumeClick(VehicleKey.MH60_HOVER)) {
                    pendingMh60 = AircraftControlPayload.ACT_MH60_HOVER;
                }
            }
            air.clientThrottle = axis(VehicleKey.FORWARD, VehicleKey.BACK);
            air.clientSteer = axis(VehicleKey.LEFT, VehicleKey.RIGHT);
            air.clientCollective = axis(VehicleKey.ASCEND, VehicleKey.DESCEND);
        } else {
            pendingPrimary = false;
            pendingSecondary = false;
            pendingFlare = false;
            pendingMh60 = AircraftControlPayload.ACT_NONE;
        }
    }

    /** 两键轴：正键 − 负键，取值恒为 -1 / 0 / +1。 */
    private static float axis(VehicleKey positive, VehicleKey negative) {
        return (VehicleInputMode.isDown(positive) ? 1.0F : 0.0F)
                - (VehicleInputMode.isDown(negative) ? 1.0F : 0.0F);
    }

    /** 本机最近一次收到的打击范围（按车 id 缓存，切换载具后自然失效）。 */
    /** 蹲下开窗后短暂抑制 Shift 下车（否则窗口刚开就被踢下车）。 */
    private static int suppressShiftTicks;

    private static chinese.steel.com.net.TelStrikeAreaPayload strikeArea;
    /** 空范围常量：界面每帧都会查一次，不能每次都 new 三个空数组。 */
    private static final chinese.steel.com.net.TelStrikeAreaPayload NO_AREA =
            new chinese.steel.com.net.TelStrikeAreaPayload(-1, new int[0], new int[0], new int[0]);

    /**
     * 由打击地图界面调用：提交锁定坐标（服务端仍做距离/边界校验）。
     *
     * {@code autoHeight=false} 表示客户端已经算好了 Y（本地已加载区块）；打击范围扩展到队友区块后，那些区块客户端没有高度图，必须走 {@link #sendLockAtSurface} 让服务端解算。
     */
    public static void sendLock(TelLauncherEntity tel, double x, double y, double z) {
        ClientPlayNetworking.send(new TelControlPayload(
                tel.getId(), 0.0F, 0.0F, TelControlPayload.ACT_LOCK, x, y, z, false));
    }

    /** 只给 XZ：Y 由服务端按该点地表高度解算（目标区块必须已被某位玩家加载）。 */
    public static void sendLockAtSurface(TelLauncherEntity tel, double x, double z) {
        ClientPlayNetworking.send(new TelControlPayload(
                tel.getId(), 0.0F, 0.0F, TelControlPayload.ACT_LOCK, x, 0.0D, z, true));
    }

    /**
     * 打开打击地图时请求一次最新范围（服务端校验驾驶员身份后回包）。
     *
     * 不清空旧值：新回包到达前继续用上一次的数据，避免「重开地图 → 范围框闪空」。
     */
    public static void requestStrikeArea(TelLauncherEntity tel) {
        ClientPlayNetworking.send(
                new chinese.steel.com.net.TelStrikeAreaRequestPayload(tel.getId()));
    }

    /** 取某台车的打击范围；未回包 / 换了车 → 空（界面按「仅本地已加载」处理）。 */
    public static chinese.steel.com.net.TelStrikeAreaPayload strikeArea(int telId) {
        chinese.steel.com.net.TelStrikeAreaPayload a = strikeArea;
        return a != null && a.telId() == telId ? a : NO_AREA;
    }


    private static void endTick(Minecraft mc) {
        // 实体快照必须在任何消费方之前重建：本帧所有特效/HUD/音效都读同一份。
        ClientEntityIndex.tick(mc);
        if (suppressShiftTicks > 0) {
            suppressShiftTicks--;
        }
        IcbmFlash.tick();
        IcbmBlastFx.tick();
        IcbmAirburstFx.tick();
        IcbmBurstFx.tick();
        NukeCloudFx.tick();
        // 尾羽轨迹采样必须在渲染之前（END_CLIENT_TICK 早于本帧/下一帧的世界渲染）
        IcbmPlumeFx.tick(mc);
        IcbmTracerFx.tick(mc);
        MissileTrackStore.tick();
        chinese.steel.com.client.track.RadarContactStore.tick();
        // AH-64 的 Tab 换座（SEAT_SWITCH）：滚轮换座在 MouseHandlerMixin 里，另走这里
        HelicopterSeatSwitch.tick(mc);

        Player player = mc.player;
        if (player == null) {
            HelicopterCamera.reset();
            resetJetCameras();
            clearParkTracking();
            clearPending();
            return;
        }
        // ---- M1A2 右键缩放：进入/退出坦克时切换 ZoomController 的归属 ----
        // 必须先于「开界面提前 return」：否则开着背包松右键会把缩放锁在放大态。
        boolean inTank = player.getVehicle()
                instanceof chinese.steel.com.entity.tank.M1A2Entity;
        if (tankZoomActive && !inTank) {
            chinese.steel.com.client.weapon.ZoomController.reset();
        }
        tankZoomActive = inTank;
        if (inTank) {
            chinese.steel.com.client.weapon.ZoomController.setZooming(
                    mc.screen == null && VehicleInputMode.isDown(VehicleKey.SECONDARY));
        }
        // 离开 AH-64（或换乘）时清空第一人称相机的平滑/跟随基准。
        // 必须在下面的提前 return 之前：下机那一 tick 的渲染就会回到原版相机。
        if (!(player.getVehicle() instanceof Ah64Entity heli)
                || heli.getControllingPassenger() != player) {
            HelicopterCamera.reset();
        }
        // 喷气机（J-20 / F-14）共用同一套驾驶视角：下机/换乘时都必须复位，
        // 否则下次上机会把「上一架的基准姿态」当成已有状态。
        // 判据必须走 JetCockpit 端口 + Entity#getControllingPassenger()：
        // 旧实现写的是 `instanceof LivingEntity`，而 F-14 是纯 Entity ⇒
        // 条件在 F-14 上每 tick 成立 ⇒ 跟随解算器与机位平滑器每 tick 被复位一次
        // （第三人称距离/耦合系数永远处于「刚初始化」状态，转向时相机与机体脱节）。
        Entity jetVehicle = player.getVehicle();
        if (JetCockpit.pilotedBy(jetVehicle, player) == null) {
            resetJetCameras();
        }
        // 必须在打开界面 / 未骑乘的提前 return 之前：下机发生在上一 tick 时，
        // 这里要把最后一次本地权威末态补发给服务端。
        updateParkTracking(mc, player);
        // 飞机离机意图：必须在 park 末态之后发送（服务端先采纳末态再执行离机）。
        // 所有机型共用同一条服务端权威离机管线；TEL 的离机仍走 TelControlPayload。
        AircraftDismountInput.tick(mc);
        if (mc.screen != null) {
            clearPending();
            return;
        }
        if (player.getVehicle() instanceof AbstractAircraftEntity air) {
            sendAircraft(mc, player, air);
            return;
        }
        if (player.getVehicle() instanceof chinese.steel.com.entity.tank.M1A2Entity tank) {
            sendTank(mc, player, tank);
            return;
        }
        if (player.getVehicle() instanceof chinese.steel.com.entity.Type1130Entity turret) {
            sendCiws(mc, player, turret);
            return;
        }
        if (!(player.getVehicle() instanceof TelLauncherEntity tel)) {
            clearPending();
            return;
        }

        // 蹲下 + 右键（骑乘中）：打开装填窗口。
        // 同时抑制本 tick 的下车动作（Shift 也是下车键），否则玩家会被踢下车而窗口刚打开。
        if (pendingReloadClick && VehicleInputMode.isDown(VehicleKey.DISMOUNT)) {
            pendingReloadClick = false;
            suppressShiftTicks = 8;
            // Shift 用于开菜单而不是下车：撤销可能已经布防的离机冻结
            tel.cancelClientDismountFreeze();
            // 车内右键不到车体：只发打开意图，服务端校验后 openMenu（与 J-20 弹药舱一致）
            ClientPlayNetworking.send(
                    new chinese.steel.com.net.TelAmmoOpenRequestPayload(tel.getId()));
            return;
        }

        byte action = TelControlPayload.ACT_NONE;
        double tx = 0.0D;
        double ty = 0.0D;
        double tz = 0.0D;

        if (VehicleInputMode.consumeClick(VehicleKey.ERECT)) {
            action = TelControlPayload.ACT_ERECT;
        }
        if (VehicleInputMode.consumeClick(VehicleKey.LOCK)) {
            // 打开可视化打击地图（不再直接锁准星点）
            mc.setScreen(new IcbmTargetScreen(tel));
            pendingLaunch = false;
            return;
        }
        if (pendingLaunch) {
            pendingLaunch = false;
            action = TelControlPayload.ACT_LAUNCH;
        }
        if (VehicleInputMode.isDown(VehicleKey.DISMOUNT) && suppressShiftTicks <= 0) {
            action = TelControlPayload.ACT_DISMOUNT;
        }

        // 移动由客户端预测 + 原版载具包同步；这里仍上报输入，供服务端诊断/HUD 使用
        if (TEL_GATE.shouldSend(action,
                Math.round(tel.clientThrottle * 100.0F),
                Math.round(tel.clientSteer * 100.0F), 0, 0, 0)) {
            ClientPlayNetworking.send(new TelControlPayload(
                    tel.getId(), tel.clientThrottle, tel.clientSteer,
                    action, tx, ty, tz, false));
        }
    }

    /**
     * 采样本地权威末态，并在「准备离机 / 刚离机」时回传给服务端。
     *
     * 发送策略：
     * - 仍骑乘且按下 Shift：从这一 tick 开始连续 {@value #PARK_STREAM_TICKS} tick 逐帧回传（即使中途松开 Shift 也继续），携带 {@code finalState = false}。服务端在下机后先
     * 冻结无人物理，中间帧只更新末态、不会产生倒退。
     * - 刚离机：用上一 tick 采样到的最终末态补发一条 {@code finalState = true}。服务端收到后立即解冻，从这一帧开始正常无人物理。此时实体可能已被服务端位置包纠正，不能读当前值，
     * 否则回传的是滞后位置。
     *
     * 服务端冻结窗口只有 40 tick 且有超时兜底，所以即使最终帧丢失也不会永久悬停。
     */
    private static void updateParkTracking(Minecraft mc, Player player) {
        Entity vehicle = player.getVehicle();
        Entity riding = vehicle instanceof ParkableVehicle ? vehicle : null;
        if (riding == null) {
            if (parkTracked != null) {
                if (parkSnapshotValid && mc.getConnection() != null
                        && !parkTracked.isRemoved()
                        && parkTracked.level() == player.level()) {
                    // 离机后的最终末态：服务端仍在冻结等待，收到本条后从这一帧开始物理。
                    sendPark(mc, parkTracked, true);
                } else if (parkTracked instanceof ParkableVehicle parkable) {
                    // 连接已断/实体已移除：没有最终帧可发，直接解除保护避免长期压住位置包
                    parkable.clearParkGuard();
                }
                parkTracked = null;
                parkSnapshotValid = false;
                parkStreamTicks = 0;
            }
            return;
        }
        if (parkTracked != riding) {
            // 换乘另一台载具：旧机的末态已经没意义，不再补发
            if (parkTracked instanceof ParkableVehicle parkable) {
                parkable.clearParkGuard();
            }
            parkTracked = riding;
            parkSnapshotValid = false;
            parkSentValid = false;
            parkStreamTicks = 0;
        }
        capturePark(riding);
        if (mc.screen == null && VehicleInputMode.isDown(VehicleKey.DISMOUNT)) {
            // 按下离机键：从这一 tick 开始持续回传中间末态，直到客户端真正收到下机包。
            if (parkStreamTicks <= 0) {
                parkSentValid = false;      // 新一轮流必须至少发一帧完整末态
            }
            parkStreamTicks = PARK_STREAM_TICKS;
        }
        if (parkStreamTicks > 0) {
            parkStreamTicks--;
            // 只发变化帧 + 每 10 tick 一次保活 + 最后一帧：
            // 静止按住 Shift 时从 40 条降到 2~3 条；TCP 可靠，不需要每帧重发。
            boolean lastFrame = parkStreamTicks == 0;
            boolean heartbeat = parkStreamTicks % 10 == 0;
            if (lastFrame || heartbeat || parkStateChanged()) {
                sendPark(mc, riding, false);
            }
        }
    }

    /** 记录本 tick 玩家看到的机体末态（航空器带姿态；TEL 只有位置/航向/速度）。 */
    private static void capturePark(Entity vehicle) {
        parkX = vehicle.getX();
        parkY = vehicle.getY();
        parkZ = vehicle.getZ();
        parkYaw = vehicle.getYRot();
        if (vehicle instanceof AbstractAircraftEntity air) {
            parkPitch = air.localPitch();
            parkRoll = air.localRoll();
            Vec3 v = air.velocity();
            parkVx = v.x;
            parkVy = v.y;
            parkVz = v.z;
        } else {
            // 地面载具（TEL）：底盘没有独立的姿态通道，俯仰/滚转填 0，
            // 服务端采纳时会忽略这两个字段，只取位置/航向/速度。
            parkPitch = 0.0F;
            parkRoll = 0.0F;
            Vec3 v = vehicle.getDeltaMovement();
            parkVx = v.x;
            parkVy = v.y;
            parkVz = v.z;
        }
        parkSnapshotValid = true;
    }

    /** 当前采样末态与上一条已发报文是否有可见差异（位置 0.05 格 / 姿态 0.5° / 速度 0.05）。 */
    private static boolean parkStateChanged() {
        if (!parkSentValid) {
            return true;
        }
        return Math.abs(parkX - parkSentX) > 0.05D
                || Math.abs(parkY - parkSentY) > 0.05D
                || Math.abs(parkZ - parkSentZ) > 0.05D
                || Math.abs(parkYaw - parkSentYaw) > 0.5F
                || Math.abs(parkPitch - parkSentPitch) > 0.5F
                || Math.abs(parkRoll - parkSentRoll) > 0.5F
                || Math.abs(parkVx - parkSentVx) > 0.05D
                || Math.abs(parkVy - parkSentVy) > 0.05D
                || Math.abs(parkVz - parkSentVz) > 0.05D;
    }

    /** 回传一条驻机报文；服务端采纳后回执解除客户端的驻机保护。 */
    private static boolean sendPark(Minecraft mc, Entity vehicle, boolean finalState) {
        if (!parkSnapshotValid || mc.getConnection() == null || vehicle.isRemoved()
                || !(vehicle instanceof ParkableVehicle parkable)) {
            return false;
        }
        int seq = ++parkSeq;
        parkable.expectParkAck(seq);
        parkSentValid = true;
        parkSentX = parkX;
        parkSentY = parkY;
        parkSentZ = parkZ;
        parkSentYaw = parkYaw;
        parkSentPitch = parkPitch;
        parkSentRoll = parkRoll;
        parkSentVx = parkVx;
        parkSentVy = parkVy;
        parkSentVz = parkVz;
        ClientPlayNetworking.send(new VehicleParkPayload(
                vehicle.getId(), seq, finalState,
                parkX, parkY, parkZ,
                parkYaw, parkPitch, parkRoll,
                parkVx, parkVy, parkVz));
        return true;
    }

    private static void clearParkTracking() {
        if (parkTracked instanceof ParkableVehicle parkable) {
            parkable.clearParkGuard();
        }
        parkTracked = null;
        parkSnapshotValid = false;
        parkSentValid = false;
        parkStreamTicks = 0;
    }

    /** 航空器：上报油门/总距/动作/视线；撞击单独占一帧（collective 字段复用）。 */
    private static void sendAircraft(Minecraft mc, Player player, AbstractAircraftEntity air) {
        float impact = air.consumePendingImpact();
        byte action = AircraftControlPayload.ACT_NONE;
        float collective = air.clientCollective;
        // AH-64 机炮：按住左键持续射击（F-14 同语义）。
        // 客户端每 tick 重发 ACT_FIRE_PRIMARY，服务端按「本 tick 是否收到」决定是否开火；
        // 松开后自然停发，不需要额外的停火包。
        final boolean ah64HoldGun = air instanceof Ah64Entity && !(air instanceof Mh60Entity)
                && VehicleInputMode.isDown(VehicleKey.PRIMARY);

        if (impact > 0.0F) {
            // 撞击优先级最高：服务端按这个速度结算伤害，其余动作下一 tick 再说
            action = AircraftControlPayload.ACT_IMPACT;
            collective = impact;
        } else if (pendingMh60 != AircraftControlPayload.ACT_NONE) {
            // MH-60M 的一次性动作：按键是上升沿、只出现一帧，排在其他动作之前
            action = pendingMh60;
        } else if (pendingFlare) {
            // 热诱弹排在开火之前：按键是上升沿、只出现一帧，丢失无法补发；
            // 开火是按住式，晚一帧不影响。
            action = AircraftControlPayload.ACT_FLARE;
        } else if (pendingPrimary) {
            action = AircraftControlPayload.ACT_FIRE_PRIMARY;
        } else if (pendingSecondary) {
            action = AircraftControlPayload.ACT_FIRE_SECONDARY;
        } else if (air instanceof B2BomberEntity
                ? VehicleInputMode.consumeClick(VehicleKey.JET_GEAR)
                : VehicleInputMode.consumeClick(VehicleKey.GEAR)) {
            // B-2 与 J-20 / F-14 统一用 R 收起落架；AH-64 仍保留 G
            action = AircraftControlPayload.ACT_TOGGLE_GEAR;
        } else if (VehicleInputMode.consumeClick(VehicleKey.BAY)) {
            action = AircraftControlPayload.ACT_TOGGLE_BAY;
        } else if (VehicleInputMode.consumeClick(VehicleKey.EM_SILENT)) {
            action = AircraftControlPayload.ACT_TOGGLE_EM_SILENT;
        }
        if (action == AircraftControlPayload.ACT_NONE && ah64HoldGun) {
            action = AircraftControlPayload.ACT_FIRE_PRIMARY;
        }
        pendingPrimary = false;
        pendingSecondary = false;
        pendingFlare = false;
        pendingMh60 = AircraftControlPayload.ACT_NONE;

        // 动作非 0 每 tick 发（服务端按“本 tick 是否收到”开火/起竖）；
        // 空闲时靠变化检测 + 心跳停发。
        if (AIRCRAFT_GATE.shouldSend(action,
                Math.round(air.clientThrottle * 100.0F),
                Math.round(air.clientSteer * 100.0F),
                Math.round(collective * 100.0F),
                Math.round(player.getYRot() * 10.0F),
                Math.round(player.getXRot() * 10.0F))) {
            ClientPlayNetworking.send(new AircraftControlPayload(
                    air.getId(),
                    air.clientThrottle,
                    air.clientSteer,
                    collective,
                    action,
                    player.getYRot(),
                    player.getXRot()));
        }
    }

    /**
     * M1A2 坦克输入：逐 tick 上报油门 / 转向 / 瞄准方向与动作。
     *
     * 物理与炮塔全部服务端权威，客户端只上报意图；左键开火走 {@link VehicleKey#PRIMARY} 的点击（模态已在 GLFW 原始事件处吞掉鼠标）。下车不经过报文：Shift 由
     * {@code VehicleInputMode.syncVanillaShiftDismount} 镜像给原版，走原版 STOP_RIDING 链路。
     */
    private static void sendTank(Minecraft mc, Player player,
                                 chinese.steel.com.entity.tank.M1A2Entity tank) {
        // 三路输入取或：模态键表 / 原版 KeyMapping / GLFW 物理键。
        // 模态在 GLFW 原始事件处吞掉按键时原版 KeyMapping 收不到事件；反之若模态
        // 索引没建好（BOUND 里没有 A/D）模态表读不到，任何一层失效都不会让坦克失去转向。
        long window = mc.getWindow() != null ? mc.getWindow().getWindow() : 0L;
        boolean forward = VehicleInputMode.isDown(VehicleKey.FORWARD)
                || (mc.options != null && mc.options.keyUp.isDown())
                || InputConstants.isKeyDown(window, GLFW.GLFW_KEY_W);
        boolean back = VehicleInputMode.isDown(VehicleKey.BACK)
                || (mc.options != null && mc.options.keyDown.isDown())
                || InputConstants.isKeyDown(window, GLFW.GLFW_KEY_S);
        boolean left = VehicleInputMode.isDown(VehicleKey.LEFT)
                || (mc.options != null && mc.options.keyLeft.isDown())
                || InputConstants.isKeyDown(window, GLFW.GLFW_KEY_A);
        boolean right = VehicleInputMode.isDown(VehicleKey.RIGHT)
                || (mc.options != null && mc.options.keyRight.isDown())
                || InputConstants.isKeyDown(window, GLFW.GLFW_KEY_D);
        float throttle = (forward ? 1.0F : 0.0F) - (back ? 1.0F : 0.0F);
        float steer = (right ? 1.0F : 0.0F) - (left ? 1.0F : 0.0F);
        byte action = M1A2ControlPayload.ACT_NONE;
        // 武器模式 / 弹种：客户端只报「想要什么」，服务端权威写入同步槽。
        // 期望值由 TankWeaponMode 保留到服务端确认（否则回写晚到会把切换撤销）。
        if (chinese.steel.com.client.weapon.TankWeaponMode.consumeToggle()) {
            chinese.steel.com.client.weapon.TankWeaponMode.toggleMode(tank.weaponMode());
        }
        byte mode = chinese.steel.com.client.weapon.TankWeaponMode.mode(tank.weaponMode());
        if (VehicleInputMode.consumeClick(VehicleKey.TANK_SHELL_KIND)) {
            chinese.steel.com.client.weapon.TankWeaponMode.toggleKind(tank.shellKind());
        }
        byte kind = chinese.steel.com.client.weapon.TankWeaponMode.kind(tank.shellKind());
        // 补给：只发打开意图，服务端校验驾驶员本人后 openMenu（与 TEL 弹位同一管线）
        if (VehicleInputMode.consumeClick(VehicleKey.TANK_AMMO)) {
            ClientPlayNetworking.send(
                    new chinese.steel.com.net.TankAmmoOpenRequestPayload(tank.getId()));
        }
        boolean mgMode = mode == chinese.steel.com.entity.tank.M1A2Entity.WEAPON_COAX_MG;
        if (mgMode) {
            // 机枪是「按住连发」：走持有型字段；点击沿必须排空，否则切回主炮时
            // 会把积压的点击一次性当成主炮开火。
            while (VehicleInputMode.consumeClick(VehicleKey.PRIMARY)) {
                // 排空
            }
        } else {
            while (VehicleInputMode.consumeClick(VehicleKey.PRIMARY)) {
                action = M1A2ControlPayload.ACT_FIRE;
            }
        }
        boolean mgTrigger = mgMode && VehicleInputMode.isDown(VehicleKey.PRIMARY);
        float aimYaw = player.getYRot();
        float aimPitch = player.getXRot();
        // 有操纵输入时每 tick 必发：转向是「服务端保持上一次输入」的语义，
        // 但丢一包就会丢一整 tick 的转向，驾驶时宁多发不漏发。
        boolean force = action != M1A2ControlPayload.ACT_NONE
                || steer != 0.0F || throttle != 0.0F || mgTrigger;
        // 模式 / 弹种 / 扳机也参与变化检测：它们是持有型字段，变化必须立刻上报
        int extra = (mode & 1) | ((kind & 1) << 1) | ((mgTrigger ? 1 : 0) << 2);
        if (force || TANK_GATE.shouldSend(action, Math.round(throttle * 100.0F),
                Math.round(steer * 100.0F), Math.round(aimYaw * 10.0F),
                Math.round(aimPitch * 10.0F), extra)) {
            ClientPlayNetworking.send(new M1A2ControlPayload(tank.getId(), throttle, steer,
                    aimYaw, aimPitch, action, mode, kind, mgTrigger));
        }
    }

    /**
     * 1130 近防炮手动操控：逐 tick 上报视角与扳机。
     *
     * 扳机必须读载具模态键表 {@code VehicleKey.PRIMARY}（默认就是鼠标左键）：
     * 骑乘 1130 时输入模态处于激活态，GLFW 原始鼠标按键在 MouseHandlerMixin 的 HEAD
     * 就被吞掉，原版 {@code keyAttack} 永远收不到按下态——旧实现读 keyAttack，
     * 表现就是「手动模式无法开火」。炮塔回旋/俯仰限速与开火链路（热量/点射/过热）
     * 全部服务端权威；操作员挥拳误触炮体会被实体侧守卫吃掉。
     * 界面打开时不会调用（endTick 提前返回），服务端 4 tick 收不到包自动松扳机。
     */
    private static void sendCiws(Minecraft mc, Player player,
                                 chinese.steel.com.entity.Type1130Entity turret) {
        // 俯仰约定转换：原版玩家 xRot 正值=低头（-90 顶），炮塔 xRot 正值=抬高
        // （launchDir 用 sin(pitch) 作 +Y），所以取负号——不转的话抬头炮口朝下。
        ClientPlayNetworking.send(
                new chinese.steel.com.net.CiwsManualControlPayload(turret.getId(),
                        player.getYRot(), -player.getXRot(),
                        VehicleInputMode.isDown(VehicleKey.PRIMARY)));
    }

    private static void clearPending() {
        pendingLaunch = false;
        pendingReloadClick = false;
        pendingPrimary = false;
        pendingSecondary = false;
        pendingFlare = false;
        pendingMh60 = AircraftControlPayload.ACT_NONE;
        // 坦克武器模式 / 弹种的未确认意图：换乘或开界面时必须丢弃
        chinese.steel.com.client.weapon.TankWeaponMode.reset();
        // 视野/载具切换后第一帧必须完整上报一次输入
        AIRCRAFT_GATE.reset();
        TEL_GATE.reset();
        TANK_GATE.reset();
    }

    /**
     * 重置 J-20 驾驶视角的两套状态：逐帧跟随解算器与第三人称机位平滑器。
     *
     * 两者都在下机/换乘时复位：跟随解算器复位后下一帧走上机一次性对齐；机位平滑器复位后距离直接取当前设置（不从上一架的平滑值缓慢爬升）。
     */
    private static void resetJetCameras() {
        JetCameraFollower.reset();
        JetCameraController.reset();
    }
}
