package chinese.steel.com.client.fx;

import chinese.steel.com.IcbmMod;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * <b>光影（Iris / OptiFine）运行状态探测 + 特效渲染路径的唯一判定源</b>。
 *
 * <h2>机制</h2>
 * Iris 加载光影包后接管整条世界管线，但<b>只替换它认识的程序</b>（gbuffers / composite /
 * shadow 家族）。自研核心着色器（{@code nuke_cloud} / {@code icbm_plume}
 * / {@code j20_trail} / {@code chbs_exhaust}）不在映射表里，Iris 只能原样执行：几何体不进 G-Buffer、不参与
 * 阴影、不吃光照与 tonemap —— 这就是「特效不被光影影响」的根因。Iris 官方立场是这个
 * 问题没有通用解（两个任意程序之间不存在自动合并），推荐做法就是<b>提供原版渲染层回退</b>。
 *
 * <p>因此本模组对每个特效维护两条路径：
 * <ul>
 *   <li>{@link Path#CUSTOM} —— 无光影时走自研程序，保留片元层的湍流/侵蚀/激波；</li>
 *   <li>{@link Path#COMPAT} —— 光影生效时改走原版渲染层
 *       （{@code rendertype_entity_translucent_emissive} 等，Iris 必然接管），
 *       几何/贴图/顶点色完全一致，只是少了片元细节，换取「所有光影模式下都不消失」。</li>
 * </ul>
 *
 * <h2>为什么必须逐帧询问</h2>
 * 玩家可以在游戏内直接开关光影包，判定结果不能缓存。这里只缓存<b>反射句柄</b>，
 * 每次 {@link #shaderPackActive()} 都真实调用一次 API。
 *
 * <h2>调试</h2>
 * <pre>
 *   -Dicbm.fx.path=compat   全局强制走原版层（验证 A 路径）
 *   -Dicbm.fx.path=custom   全局强制走自研程序（验证 CUSTOM 路径的观感基线）
 *   -Dicbm.&lt;effect&gt;.compat=true   单项强制（沿用旧键名：j20flame / nukefx / plume / j20trail）
 * </pre>
 * 每次路径切换会打一行 INFO 日志；游戏内 {@code /icbmfx} 可随时查看当前判定与原因。
 */
public final class IcbmShaderCompat {

    /** 单个特效当前的渲染路径。 */
    public enum Path {
        /** 自研核心着色器：完整片元效果，但不被光影包接管。 */
        CUSTOM,
        /** 原版渲染层：Iris 必接管，进 G-Buffer / 吃光照与 tonemap。 */
        COMPAT
    }

    /** 每个特效最近一次判定（诊断命令用，渲染线程写入）。 */
    private static final Map<String, Path> LAST_PATH = new LinkedHashMap<>();
    private static final Map<String, String> LAST_REASON = new LinkedHashMap<>();

    private static boolean irisResolved;
    private static Object irisApi;
    private static Method isShaderPackInUse;
    private static Method shadowPassMethod;
    private static boolean optifineResolved;
    private static boolean optifineLoaded;
    private static Method optifineIsShaders;

    private IcbmShaderCompat() {
    }

    // ------------------------------------------------------------------ 路径判定

    /**
     * 判定某个特效本帧应走的路径 —— <b>全模组唯一入口</b>。
     *
     * <p>判定优先级（从高到低）：
     * <ol>
     *   <li>{@code -Dicbm.fx.path=compat} —— 全局强制回退；</li>
     *   <li>{@code -Dicbm.<effectId>.compat=true} —— 单项强制回退；</li>
     *   <li>{@code -Dicbm.fx.path=custom} —— 全局强制自研（自研程序未加载时仍回退，避免空 shader）；</li>
     *   <li>光影包启用 / OptiFine 已安装 —— 自动回退；</li>
     *   <li>自研程序未加载（资源重载失败、注册被拒）—— 回退；</li>
     *   <li>否则走自研程序。</li>
     * </ol>
     *
     * <p>⚠️ <b>阶段选择必须复用同一次判定的结果</b>：渲染类型 {@code active()} 与
     * {@code BEFORE_ENTITIES / AFTER_TRANSLUCENT} 的阶段选择若各自判一次，一旦判定
     * 依据不同（例如只有一侧读了 {@code -D} 开关），同一帧就会出现「类型是 COMPAT、
     * 阶段却按 CUSTOM 走」的错位 —— 表现为光影下尾焰被云层深度裁断。
     *
     * @param effectId   特效 id（也是 {@code -Dicbm.<id>.compat} 的键名）
     * @param shaderReady 自研 {@code ShaderInstance} 是否已就绪
     * @return true = 必须走原版渲染层
     */
    public static boolean compat(String effectId, boolean shaderReady) {
        String global = System.getProperty("icbm.fx.path");
        Path path;
        String reason;
        if ("compat".equalsIgnoreCase(global)) {
            path = Path.COMPAT;
            reason = "强制 icbm.fx.path=compat";
        } else if (Boolean.getBoolean("icbm." + effectId + ".compat")) {
            path = Path.COMPAT;
            reason = "强制 -Dicbm." + effectId + ".compat";
        } else if ("custom".equalsIgnoreCase(global) && shaderReady) {
            path = Path.CUSTOM;
            reason = "强制 icbm.fx.path=custom";
        } else if (shaderPackActive()) {
            path = Path.COMPAT;
            reason = "光影包启用";
        } else if (optifinePresent()) {
            path = Path.COMPAT;
            reason = "OptiFine 已安装";
        } else if (!shaderReady) {
            path = Path.COMPAT;
            reason = "自研程序未加载";
        } else {
            path = Path.CUSTOM;
            reason = "自研核心程序";
        }
        note(effectId, path, reason);
        return path == Path.COMPAT;
    }

    /**
     * 全局粗判：是否有任何光影管线正在生效。
     *
     * <p>只用于「与具体特效无关」的场合（HUD、亮度补偿）。<b>具体特效请用
     * {@link #compat(String, boolean)}</b>，因为它还要考虑程序是否加载成功与调试开关。
     */
    public static boolean useCompatPath() {
        return shaderPackActive() || optifinePresent();
    }

    /** 记录并（仅在变化时）打印路径切换 —— 光影开关是运行期事件，静默切换很难排查。 */
    private static void note(String effectId, Path path, String reason) {
        Path prev = LAST_PATH.put(effectId, path);
        LAST_REASON.put(effectId, reason);
        if (prev != path) {
            IcbmMod.LOGGER.info("[FX] {} → {}（{}）",
                    effectId, path == Path.COMPAT ? "compat/原版层" : "custom/自研程序", reason);
        }
    }

    /** 诊断快照：effectId → "compat · 光影包启用"。渲染过至少一帧的特效才会有条目。 */
    public static Map<String, String> snapshot() {
        Map<String, String> out = new LinkedHashMap<>();
        LAST_PATH.forEach((id, p) -> out.put(id,
                (p == Path.COMPAT ? "compat" : "custom") + " · "
                        + LAST_REASON.getOrDefault(id, "?")));
        return out;
    }

    /** 全局强制开关的原始值（未设置时为 null）。 */
    public static String forcedGlobalPath() {
        return System.getProperty("icbm.fx.path");
    }

    // ------------------------------------------------------------------ 阴影 pass

    /**
     * 当前是否正在渲染光影包的<b>阴影 pass</b>。
     *
     * <p>⛔ <b>只在实体渲染器 / 方块实体渲染器内才可能为真</b>。Iris 在
     * {@code LevelRenderer.renderLevel} 调用 {@code renderSky} 之前就跑完阴影贴图
     * （{@code WorldRenderingPipeline#renderShadows}），而 Fabric 的
     * {@code WorldRenderEvents}（BEFORE_ENTITIES / AFTER_TRANSLUCENT …）都在同一方法
     * 更靠后的位置才派发 —— 所以世界渲染回调里本方法恒为 false，写在那里的
     * {@code if (isRenderingShadowPass()) return;} 是纯防御、永远不会命中。
     *
     * <p>要让特效进阴影图，必须在<b>实体渲染路径</b>上提交简化几何
     * （见 {@link EffectShadowProxy}）：Iris 的 {@code ShadowRenderer} 会遍历实体并调用
     * 各自的 {@code EntityRenderer#render}，随后统一 {@code bufferSource.endBatch()}。
     *
     * <p>未安装 Iris / 未开光影 / 反射失败时返回 false（不影响无光影路径）。
     */
    public static boolean isRenderingShadowPass() {
        if (!shaderPackActive()) {
            return false;
        }
        resolveIris();
        if (shadowPassMethod == null || irisApi == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(shadowPassMethod.invoke(irisApi));
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ------------------------------------------------------------------ 亮度补偿

    /**
     * 光影下自发光热核的亮度系数。
     *
     * <p>HDR + Bloom 会放大加法混合，尾焰/导弹羽流在光影下容易过曝成光斑；
     * 统一乘 0.5 抑制高光。无光影保持 1.0，视觉不变。
     *
     * <p>判据用「光影管线是否生效」而非单特效路径：强制 {@code custom} 调试时
     * 依然会过曝，需要同样的抑制。
     */
    public static float glowScale() {
        return useCompatPath() ? 0.5F : 1.0F;
    }

    /**
     * 烟体在当前世界位置的亮度系数（0.35~1.0）。
     *
     * <p>兼容路径的烟体用 NO_LIGHTMAP，无法靠光照图随环境变暗；这里按烟团
     * 所在位置的天空光/方块光实时缩放顶点色，夜景和穿云时烟会自然变暗，
     * 与光影的每帧世界光行为一致。无光影时烟本来也走同一顶点色，同样受益。
     */
    public static float smokeLightScale(net.minecraft.world.level.Level level,
                                        double x, double y, double z) {
        if (level == null) {
            return 1.0F;
        }
        net.minecraft.core.BlockPos pos = net.minecraft.core.BlockPos.containing(x, y, z);
        int sky = level.getBrightness(net.minecraft.world.level.LightLayer.SKY, pos);
        int block = level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, pos);
        float f = Math.max(sky / 15.0F, block / 15.0F);
        return net.minecraft.util.Mth.clamp(0.35F + 0.65F * f, 0.35F, 1.0F);
    }

    // ------------------------------------------------------------------ 探测

    /** 当前是否有光影包正在生效（Iris 或 OptiFine）。 */
    public static boolean shaderPackActive() {
        if (!irisResolved) {
            resolveIris();
        }
        boolean active = false;
        if (isShaderPackInUse != null) {
            try {
                active = Boolean.TRUE.equals(isShaderPackInUse.invoke(irisApi));
            } catch (Throwable ignored) {
                // 反射失败：保守走自研路径；真正的光影兼容由下面的 OptiFine 分支兜底
            }
        }
        if (!active) {
            active = optifineShadersActive();
        }
        return active;
    }

    /** Iris 是否安装在当前环境（不代表开了光影）。 */
    public static boolean irisLoaded() {
        if (!irisResolved) {
            resolveIris();
        }
        return irisApi != null;
    }

    /** OptiFine 是否安装（其内部着色器管线始终存在，Fabric 自研核心程序不保证可用）。 */
    public static boolean optifinePresent() {
        resolveOptifine();
        return optifineLoaded;
    }

    private static void resolveIris() {
        irisResolved = true;
        try {
            Class<?> apiClass = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            irisApi = apiClass.getMethod("getInstance").invoke(null);
            Method m = apiClass.getMethod("isShaderPackInUse");
            if (m.getReturnType() == boolean.class) {
                isShaderPackInUse = m;
            }
            Method shadow = apiClass.getMethod("isRenderingShadowPass");
            if (shadow.getReturnType() == boolean.class) {
                shadowPassMethod = shadow;
            }
        } catch (Throwable ignored) {
            irisApi = null;
            isShaderPackInUse = null;
            shadowPassMethod = null;
        }
    }

    private static boolean optifineShadersActive() {
        resolveOptifine();
        if (optifineIsShaders == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(optifineIsShaders.invoke(null));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void resolveOptifine() {
        if (optifineResolved) {
            return;
        }
        optifineResolved = true;
        try {
            Class<?> config = Class.forName("net.optifine.Config");
            optifineLoaded = true;
            Method m = config.getMethod("isShaders");
            if (m.getReturnType() == boolean.class) {
                optifineIsShaders = m;
            }
        } catch (Throwable ignored) {
            optifineLoaded = false;
            optifineIsShaders = null;
        }
    }
}
