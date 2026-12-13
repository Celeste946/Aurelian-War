package chinese.steel.com;

import chinese.steel.com.command.IcbmCommand;
import chinese.steel.com.entity.IcbmFlightTicker;
import chinese.steel.com.net.IcbmNetwork;
import chinese.steel.com.registry.IcbmRegistry;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;

/**
 * 中国钢铁扩展包入口。
 *
 * 只负责「重型载具 + 战略武器」一条线：洲际导弹车（TEL）、洲际导弹、助推器残骸。不引用基础模组（chinese-steel）的任何类，只复用其「服务端权威 + 客户端表现」的架构约定。
 */
public final class ChinaSHeavyDutySteelVehicles implements ModInitializer {

    @Override
    public void onInitialize() {
        IcbmRegistry.register();
        IcbmNetwork.registerServer();
        // 武器表现事件总线：弹着 / 常规弹爆炸 / 炮口焰（服务端粒子有 32 格广播硬限，
        // 交战距离上原本完全没有反馈；每 tick 批量合成一个 S2C 包）
        chinese.steel.com.net.WeaponFxBus.register();
        IcbmFlightTicker.register();
        // F-14 机炮服务端弹道列表（不再为每发炮弹生成实体）
        chinese.steel.com.entity.F14GunBallistics.register();
        // 雷达扫描（服务端 20 tick 一次，批量处理所有机载雷达）
        chinese.steel.com.radar.RadarService.register();
        IcbmCommand.register();
        // J-20 机动动作系统（/j20 maneuver ...，聊天命令触发，不占按键）
        chinese.steel.com.command.J20ManeuverCommand.register();
        // RAM Mk 49：手动模式下的 /ram confirm <pos> 发射授权
        chinese.steel.com.command.RamMk49Command.register();
        // MH-60M：聊天栏「[索降]」点击后的 /mh60 rope <L|R>（放绳后不自动下人）
        chinese.steel.com.command.Mh60Command.register();
        logOptionalMainMod();
        IcbmMod.LOGGER.info("[ICBM] China's heavy-duty steel vehicles expansion initialized");
    }

    /**
     * 基础模组（{@code chinese-steel}）是可选依赖：本扩展包不引用它的任何类，主包缺席时仍可独立运行（按键会自动退回独立注册）。
     *
     * 但多人/局域网时必须保证两端 mod 集合与版本完全一致。常见误配是：主机装了「主包 + 扩展包」，加入的客户端只装了扩展包，客户端会收到「收到了 N 个此客户端未知的注册表条目（命名
     * 空间 chinese-steel）」，因为主包的物品/实体/音效/菜单它一个都没有。这个提示来自 {@code fabric-registry-sync-v0}，扩展包无法拦截或伪造主包注册项。
     *
     * 这里在启动日志里主动说明，让排查从「进了游戏才看到 41 条未知条目」提前到「看启动日志就能定位」。
     */
    private static void logOptionalMainMod() {
        if (FabricLoader.getInstance().isModLoaded("chinese-steel")) {
            String version = FabricLoader.getInstance().getModContainer("chinese-steel")
                    .map(c -> c.getMetadata().getVersion().getFriendlyString())
                    .orElse("unknown");
            IcbmMod.LOGGER.info("[ICBM] 检测到基础模组 chinese-steel {}（可选依赖）", version);
            return;
        }
        IcbmMod.LOGGER.warn("[ICBM] 未检测到基础模组 chinese-steel。本扩展包可独立运行；"
                + "但若加入装有主包的服务器，客户端会因缺少主包的注册项而提示"
                + "「收到 N 个此客户端未知的注册表条目（chinese-steel）」。"
                + "请保证客户端与服务端的 mods 目录完全一致（主包与扩展包同版本），"
                + "或两端都不装主包。");
    }
}
