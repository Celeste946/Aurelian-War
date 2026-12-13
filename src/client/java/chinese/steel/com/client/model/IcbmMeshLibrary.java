package chinese.steel.com.client.model;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.client.texture.IcbmGlState;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.fabric.api.resource.IdentifiableResourceReloadListener;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;

import java.io.BufferedReader;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 网格资产库：资源重载时加载 {@code entity/sapsan_mesh.json} 与 {@code entity/icbm_mesh.json}，按名字索引。
 *
 * 资源未就绪时 {@link #get(String)} 返回 null，渲染器直接跳过，不会在资源包重载的中间态崩客户端。
 */
public final class IcbmMeshLibrary extends SimplePreparableReloadListener<Void>
        implements IdentifiableResourceReloadListener {

    public static final String SAPSAN = "sapsan";
    public static final String ICBM = "icbm";
    /** 法塔赫高超音速导弹（单级、无助推器；tools/bake_fattah_missile.py 烘焙）。 */
    public static final String FATTAH = "fattah";
    public static final String TYPE1130 = "type1130";
    public static final String AH64 = "ah64";
    /** MH-60M 黑鹰：body / rotor / tailRotor / doorL / doorR（tools/mh60_bake 烘焙）。 */
    public static final String MH60 = "mh60m";
    public static final String B2 = "b2";
    public static final String J20 = "j20";
    /** F-14 雄猫：可变后掠翼（机翼独立部件，绕翼根竖直铰链）、全动平尾、双垂尾。 */
    public static final String F14 = "f14";
    /** F-22 猛禽：内埋武器舱门（bayMainL/R、baySideL/R）、全动平尾、襟副翼、座舱玻璃。 */
    public static final String F22 = "f22";
    public static final String ROCKET = "rocket";
    public static final String BOMB = "bomb";
    public static final String NUKEBOMB = "nukebomb";
    /** B-2 常规弹（GBU-57 钻地弹，取代程序化金属弹）。 */
    public static final String GBU57 = "gbu57";
    /** AIM-9 响尾蛇格斗弹（J-20 格斗弹槽可选弹种，tools/bake_aircraft.py 烘焙）。 */
    public static final String AIM9 = "aim9";
    /** AIM-120 AMRAAM 中距弹（J-20 中距弹槽可选弹种，与 PL-15 共用 8 个挂位）。 */
    public static final String AIM120 = "aim120";
    /** RIM-116A RAM 舰空导弹（RAM Mk 49 发射器发射，Bedrock 几何经离线烘焙）。 */
    public static final String RAM = "ram";
    /** RAM Mk 49 发射装置方块（Mk49_Root / Traverse / Elevation，tools/bake_ram_mk49.py 烘焙）。 */
    public static final String RAM_MK49 = "ram_mk49";
    /** PL-10 格斗弹（assets/pl10 的 Blockbench cube 导出，tools/bake_pl_missile.py 烘焙）。 */
    public static final String PL10 = "pl10";
    /** PL-11 中距弹（同上）。 */
    public static final String PL11 = "pl11";
    /** PL-12 中距弹（同上）。 */
    public static final String PL12 = "pl12";
    /** PL-15 中距弹（同上）。 */
    public static final String PL15 = "pl15";
    /** 降落伞（GeckoLib 资产经 tools 转换烘焙，单部件、伞绳与挂具已并入）。 */
    public static final String PARACHUTE = "parachute";
    /** M1A2 艾布拉姆斯（Blockbench skinned glTF，tools/bake_m1a2.py 烘焙；部件名 = 骨骼名）。 */
    public static final String M1A2 = "m1a2";

    private static final Map<String, IcbmMesh> MESHES = new HashMap<>();

    public static IcbmMesh get(String id) {
        return MESHES.get(id);
    }

    private static void load(ResourceManager rm) {
        Map<String, IcbmMesh> loaded = new HashMap<>();
        // 与基础项目 VehicleRenderer / MissileLauncherModel 一致：静态资源纹理 +
        // entityCutoutNoCull，不做运行时网格/纹理上传。sapsan_fixed.png 由
        // tools/fix_vehicle_texture.py v4 离线产出（轮胎橡胶化 / 玻璃压暗 /
        // 缺失区内绘 / 色阶拉伸，512 原生分辨率），游戏端走原版 nearest。
        loadOne(rm, loaded, SAPSAN, "entity/sapsan_mesh.json", "textures/entity/sapsan_fixed.png");
        loadOne(rm, loaded, ICBM, "entity/icbm_mesh.json", "textures/entity/icbm.png");
        loadOne(rm, loaded, FATTAH, "entity/fattah_mesh.json", "textures/entity/fattah.png");
        loadOne(rm, loaded, TYPE1130, "entity/type1130_mesh.json",
                "textures/entity/type1130.png");
        // 航空器与弹药：tools/bake_aircraft.py 产出（AH-64 旋翼/尾桨/机炮、
        // B-2 起落架各自独立部件，枢轴取 Blockbench 节点世界平移）
        loadOne(rm, loaded, AH64, "entity/ah64_mesh.json", "textures/entity/ah64.png");
        loadOne(rm, loaded, MH60, "entity/mh60m_mesh.json", "textures/entity/mh60m.png");
        loadOne(rm, loaded, B2, "entity/b2_mesh.json", "textures/entity/b2.png");
        // J-20：tools/bake_aircraft.py 产出（鸭翼/垂尾/起落架独立部件，
        // 铰链枢轴从烘焙后顶点包围盒反推）
        loadOne(rm, loaded, J20, "entity/j20_mesh.json", "textures/entity/j20.png");
        // F-14：可变后掠翼（wingL/wingR 绕翼根竖直铰链）、襟翼、全动平尾、
        // 双垂尾方向舵、起落架与舱门、座舱盖（半透明专用 texel）
        loadOne(rm, loaded, F14, "entity/f14_mesh.json", "textures/entity/f14.png");
        // F-22：tools/bake_f22.py 从 Bedrock geo.json 烘焙（16 部件 / 7356 三角形）
        loadOne(rm, loaded, F22, "entity/f22_mesh.json", "textures/entity/f22.png");
        loadOne(rm, loaded, ROCKET, "entity/rocket_mesh.json", "textures/entity/ordnance.png");
        loadOne(rm, loaded, BOMB, "entity/bomb_mesh.json", "textures/entity/ordnance.png");
        loadOne(rm, loaded, NUKEBOMB, "entity/nukebomb_mesh.json",
                "textures/entity/nukebomb.png");
        loadOne(rm, loaded, GBU57, "entity/gbu57_mesh.json",
                "textures/entity/gbu57.png");
        loadOne(rm, loaded, AIM9, "entity/aim9_mesh.json",
                "textures/entity/aim9.png");
        // AIM-120：与 AIM-9 同一烘焙管线（弹药单部件，弹头 −Z）。
        // 贴图在烘焙时做过透明 texel 回填，源图 75% 是 alpha=0 的 padding，
        // 不回填的话 cutout 的 alpha test 会把弹体面切出破洞。
        loadOne(rm, loaded, AIM120, "entity/aim120_mesh.json",
                "textures/entity/aim120.png");
        // RIM-116A RAM：源资产是 assets/RAM-RIM116A 的 Bedrock 几何（12 cube），
        // 由离线脚本转换成同一 IcbmMesh 格式（弹头 −Z、1 单位 = 1 方块）。
        loadOne(rm, loaded, RAM, "entity/ram_missile_mesh.json",
                "textures/entity/ram_missile.png");
        // RAM Mk 49 发射装置：炮口 −Z、Elevation 烘在静止姿态（炮口抬 18°），
        // 渲染器 RamMk49Renderer 直绘（绕 Traverse 枢轴偏航、绕 Elevation 枢轴俯仰）。
        loadOne(rm, loaded, RAM_MK49, "entity/ram_mk49_mesh.json",
                "textures/entity/ram_mk49.png");
        loadOne(rm, loaded, PARACHUTE, "entity/parachute_mesh.json",
                "textures/entity/parachute.png");
        // M1A2：45 个部件（骨骼名）。炮塔 / 火炮 / 舱盖 / 18 个转动件各自带枢轴与自转轴；
        // Gun / Vehicle 是空骨骼（tris=0），只为渲染器提供枢轴（火炮几何在 GunBarrel +
        // 12 片 Barrel_F 管壁上）。
        loadOne(rm, loaded, M1A2, "entity/m1a2_mesh.json", "textures/entity/m1a2.png");
        // PL 系列（PL-10 / PL-11 / PL-12 / PL-15）：源资产是 assets/plXX 的
        // Blockbench cube 导出（弹头 −Z、挂耳 +Y），由 tools/bake_pl_missile.py
        // 烘焙成同一 IcbmMesh 格式；单部件 body（无活动件）。
        loadOne(rm, loaded, PL10, "entity/pl10_mesh.json", "textures/entity/pl10.png");
        loadOne(rm, loaded, PL11, "entity/pl11_mesh.json", "textures/entity/pl11.png");
        loadOne(rm, loaded, PL12, "entity/pl12_mesh.json", "textures/entity/pl12.png");
        loadOne(rm, loaded, PL15, "entity/pl15_mesh.json", "textures/entity/pl15.png");
        MESHES.clear();
        MESHES.putAll(loaded);
    }

    private static void loadOne(ResourceManager rm, Map<String, IcbmMesh> out,
                                String id, String modelPath, String texturePath) {
        Optional<Resource> res = rm.getResource(IcbmMod.id(modelPath));
        if (res.isEmpty()) {
            IcbmMod.LOGGER.error("[IcbmMesh] 缺少资源 {}", modelPath);
            return;
        }
        try (BufferedReader reader = res.get().openAsReader()) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            Map<String, IcbmMesh.Part> parts = new LinkedHashMap<>();
            JsonArray arr = root.getAsJsonArray("parts");
            int total = 0;
            for (int i = 0; i < arr.size(); i++) {
                JsonObject p = arr.get(i).getAsJsonObject();
                String name = p.get("name").getAsString();
                int tris = p.get("tris").getAsInt();
                JsonArray dataArr = p.getAsJsonArray("data");
                if (dataArr.size() != tris * 24) {
                    throw new IllegalStateException("部件 " + name + " 的 data 长度 "
                            + dataArr.size() + " != tris*24 (" + (tris * 24) + ")");
                }
                float[] data = new float[dataArr.size()];
                for (int k = 0; k < data.length; k++) {
                    data[k] = dataArr.get(k).getAsFloat();
                }
                JsonArray pv = p.getAsJsonArray("pivot");
                // 自转轴可选：sapsan / icbm / type1130 这些老网格没有该字段，
                // 默认 (0,1,0) 与它们原来的绕 Y 行为一致。
                float ax = 0.0F;
                float ay = 1.0F;
                float az = 0.0F;
                if (p.has("axis")) {
                    JsonArray av = p.getAsJsonArray("axis");
                    ax = av.get(0).getAsFloat();
                    ay = av.get(1).getAsFloat();
                    az = av.get(2).getAsFloat();
                }
                parts.put(name, new IcbmMesh.Part(name, tris, data,
                        pv.get(0).getAsFloat(), pv.get(1).getAsFloat(), pv.get(2).getAsFloat(),
                        ax, ay, az));
                total += tris;
            }
            IcbmMesh mesh = new IcbmMesh(id,
                    IcbmMod.id(texturePath),
                    root.get("texW").getAsInt(), root.get("texH").getAsInt(), parts);
            out.put(id, mesh);
            IcbmMod.LOGGER.info(
                    "[IcbmMesh] {} ← {}：{} 部件 / {} 三角形 / 纹理 {}×{}",
                    id, modelPath, parts.size(), total,
                    mesh.texW(), mesh.texH());
        } catch (Exception e) {
            IcbmMod.LOGGER.error("[IcbmMesh] 解析 {} 失败", modelPath, e);
        }
    }

    @Override
    protected Void prepare(ResourceManager resourceManager, ProfilerFiller profilerFiller) {
        return null;
    }

    @Override
    protected void apply(Void unused, ResourceManager resourceManager, ProfilerFiller profilerFiller) {
        load(resourceManager);
    }

    @Override
    public ResourceLocation getFabricId() {
        return IcbmMod.id("icbm_mesh_library");
    }
}
