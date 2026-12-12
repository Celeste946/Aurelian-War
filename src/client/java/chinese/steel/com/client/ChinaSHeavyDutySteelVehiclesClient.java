package chinese.steel.com.client;

import net.fabricmc.api.ClientModInitializer;

/** 客户端入口：渲染器 / 网格资源 / 键位 / HUD 统一由 {@link IcbmClient} 注册。 */
public final class ChinaSHeavyDutySteelVehiclesClient implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        IcbmClient.init();
    }
}
