package chinese.steel.com;

import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 模组常量（Java 侧入口）。
 *
 * <p>为什么单独一个类：Kotlin 的 {@code object} 成员在 Java 里必须经
 * {@code INSTANCE} 访问，而主/客户端源集是 Java 写的。把 MOD_ID / LOGGER / id()
 * 放在这个 Java 类里，两侧都能直接静态调用。
 */
public final class IcbmMod {

    public static final String MOD_ID = "chinas-heavy-duty-steel-vehicles";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public static ResourceLocation id(String path) {
        return new ResourceLocation(MOD_ID, path);
    }

    private IcbmMod() {
    }
}
