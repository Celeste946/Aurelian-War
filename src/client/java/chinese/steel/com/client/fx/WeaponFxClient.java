package chinese.steel.com.client.fx;

import chinese.steel.com.net.TankBlastFxPayload;
import chinese.steel.com.net.WeaponFxPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.Minecraft;

/**
 * <b>武器表现事件的客户端入口</b>：收 {@link WeaponFxPayload} → 分发到各 FX 模块，
 * 并在世界渲染阶段统一推进与提交 {@link FxParticles}。
 *
 * <h2>为什么只有一个渲染回调</h2>
 * 粒子池的时间基准（连续游戏时间 → 每帧 dt）只能推进一次；三个 FX 模块共用同一个池，
 * 因此由本类在 {@code AFTER_TRANSLUCENT} 里按固定顺序驱动：
 * <b>取 dt → 推进已有粒子 → 按跨过的 tick 发射新粒子 → 两批次提交</b>。
 *
 * <h2>阶段选择</h2>
 * 无光影与光影下都走 {@code AFTER_TRANSLUCENT}：两个批次都用
 * {@code RENDERTYPE_ENTITY_TRANSLUCENT_EMISSIVE_SHADER}（Iris 必接管），
 * 烟尘层写深度（见 {@link WeaponFxRenderTypes}），因此不需要 {@code END} 直绘。
 *
 * <p>⚠️ {@code WorldRenderEvents} 回调里 {@code isRenderingShadowPass()} 恒为 false
 * （Iris 在 {@code renderSky} 之前就跑完阴影 pass），这里的判断是纯防御。
 */
public final class WeaponFxClient {

    public static void init() {
        WorldRenderEvents.AFTER_TRANSLUCENT.register(WeaponFxClient::render);
        // 坦克主炮命中的爆炸走独立通道（需要「法线 + 来袭方向」两组方向，
        // 塞不进 WeaponFxPayload 的一条 9 字段记录）。逐发一条，不经批量队列。
        ClientPlayNetworking.registerGlobalReceiver(TankBlastFxPayload.TYPE,
                (payload, player, sender) -> TankBlastFx.spawn(
                        payload.x(), payload.y(), payload.z(),
                        payload.nx(), payload.ny(), payload.nz(),
                        payload.dx(), payload.dy(), payload.dz(),
                        payload.surface(), payload.power()));
    }

    /** 收到一批表现事件（在客户端主线程调用）。 */
    public static void accept(WeaponFxPayload payload) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || payload == null) {
            return;
        }
        for (WeaponFxPayload.Entry e : payload.entries()) {
            switch (e.kind()) {
                case WeaponFxPayload.KIND_DETONATION_GROUND ->
                        DetonationFx.spawn(e.x(), e.y(), e.z(), true, e.power(),
                                e.nx(), e.ny(), e.nz());
                case WeaponFxPayload.KIND_DETONATION_AIR ->
                        DetonationFx.spawn(e.x(), e.y(), e.z(), false, e.power(),
                                e.nx(), e.ny(), e.nz());
                case WeaponFxPayload.KIND_IMPACT ->
                        ImpactFx.spawn(e.x(), e.y(), e.z(),
                                e.nx(), e.ny(), e.nz(), e.surface(), e.power());
                case WeaponFxPayload.KIND_MUZZLE ->
                        // 炮口焰：白热核心 + 沿炮管轴的前向锥焰 + 4 条侧向星芒 + 炮口烟。
                        // 口径系数由服务端给（M1A2 主炮传 3.0，MuzzleFlashFx 内部钳到 2.0）。
                        MuzzleFlashFx.spawn(e.x(), e.y(), e.z(),
                                e.nx(), e.ny(), e.nz(), e.power());
                case WeaponFxPayload.KIND_WRECK_BURST ->
                        AircraftCrashFx.spawn(e.x(), e.y(), e.z(),
                                e.nx(), e.ny(), e.nz(), e.power(), AircraftCrashFx.BURST);
                case WeaponFxPayload.KIND_WRECK_POP ->
                        AircraftCrashFx.spawn(e.x(), e.y(), e.z(),
                                e.nx(), e.ny(), e.nz(), Math.max(1.0F, e.power()),
                                AircraftCrashFx.POP);
                case WeaponFxPayload.KIND_WRECK_FINALE ->
                        AircraftCrashFx.spawn(e.x(), e.y(), e.z(),
                                e.nx(), e.ny(), e.nz(), e.power(), AircraftCrashFx.FINALE);
                default -> {
                    // 未知 kind：旧客户端安全忽略
                }
            }
        }
    }

    private static void render(WorldRenderContext ctx) {
        if (ctx.consumers() == null || ctx.matrixStack() == null || ctx.camera() == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        if (IcbmShaderCompat.isRenderingShadowPass()) {
            return;
        }
        float dt = FxParticles.beginFrame(ctx);
        // M1A2 坦克右键缩放：逐帧推进 ZoomController（与 F-14 机炮缩放同一套平滑曲线）。
        // 放在这里是因为本回调是唯一「每渲染帧一次且能拿到 dt」的公共入口。
        if (mc.player != null && mc.player.getVehicle()
                instanceof chinese.steel.com.entity.tank.M1A2Entity) {
            chinese.steel.com.client.weapon.ZoomController.update(dt);
        }
        FxParticles.advance(dt);
        DetonationFx.emit(dt);
        TankBlastFx.emit(dt);
        // 坠毁演出（撞击瞬间 / 二次爆燃 / 收尾爆炸）：与爆炸同一时间基准推进
        AircraftCrashFx.emit(dt);
        ImpactFx.advance(dt);
        ScorchDecalFx.advance(dt);
        // 贴花先画（压暗表面），粒子叠在上面
        ScorchDecalFx.draw(ctx);
        FxParticles.draw(ctx);
    }

    private WeaponFxClient() {
    }
}
