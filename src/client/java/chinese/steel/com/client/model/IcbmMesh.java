package chinese.steel.com.client.model;

import chinese.steel.com.client.fx.WreckShell;
import chinese.steel.com.entity.WreckFx;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

import java.util.Set;

/**
 * 运行时网格：按「部件」组织的扁平三角形数组（由 tools/bake_gltf_assets.py 烘焙）。
 *
 * <p>顶点布局（8 float）：
 * <pre>
 *   x y z   u v   nx ny nz
 * </pre>
 * 数据按三角形存储（每 3 顶点一个三角形，无索引缓冲），但**绘制时必须补成四边形**：
 * {@code RenderType.entityCutoutNoCull} / {@code entityTranslucentEmissive} 的
 * {@code VertexFormat.Mode} 是 {@code QUADS}（1.20.1 的实体渲染类型全部如此），
 * 缓冲区按「每 4 个顶点一个 quad，索引 0,1,2 + 0,2,3」消费。若直接塞 3 个顶点，
 * 顶点流会整体错位，只有每第 4 个三角形被完整画出，其余变成跨三角形的扭曲面片 ——
 * 游戏内表现正是「模型全是三角形、面却镂空/撕裂」。因此 {@link Part#drawTinted}
 * 为每个三角形写 4 个顶点（末顶点复用 V2），第二个三角形退化为零面积。
 *
 * <p>坐标系：Y 向上、车头/弹头 −Z、1 单位 = 1 方块（sapsan 原生尺寸即方块）。
 */
public final class IcbmMesh {

    // ==================== 残骸渲染模式（机身烧毁外观） ====================

    /**
     * 当前正在渲染的载具是否为残骸。
     *
     * <p>渲染线程独占的静态开关，由各载具渲染器在 {@code render()} 开头设置、
     * 结尾复位（{@link #setWreckMode(Entity)}，null = 关闭）。开启后所有
     * {@link Part} 的绘制自动变成「烧毁外观」：
     * <ul>
     *   <li><b>进度化焦黑</b>：燃烧进度 0→1 时从机身中线底部向外扩散，
     *       不再「击毁同帧全机变黑」；</li>
     *   <li><b>进度化烧穿</b>：破洞比例随进度从 0 长到 ~22%，且只出现在已烧到的区域；</li>
     *   <li><b>自发光热区</b>：底部余温写 {@code 0xF000F0} 全亮度，夜里不再被光照图压成纯黑；</li>
     *   <li><b>区域解体</b>：{@link WreckShell} 声明的箱体区域与整件部件从主体剔除，
     *       由它用同一份几何画成飞出的碎片。</li>
     * </ul>
     */
    private static boolean wreckMode;

    /** 破损图案种子（实体 id）：同一残骸每帧剔除同一批三角形，不会闪烁。 */
    private static int wreckSeed;

    /** 燃烧进度 0..1（由 {@link WreckShell} 按本地首帧 + 总时长算出）。 */
    private static float wreckProgress;

    /** 主体需要剔除的区域（模型空间 AABB 并集）；null = 无解体。 */
    @Nullable
    private static Part.TriFilter wreckCut;

    /** 整件隐藏的部件名（翼面 / 旋翼等独立部件被拆走时）。 */
    private static Set<String> wreckHidden = Set.of();

    /** 空集合常量：残骸模式关闭时复用，避免每次分配。 */
    private static final Set<String> NONE = Set.of();

    /**
     * 设置当前渲染的载具残骸状态。
     *
     * @param vehicle 正在渲染的载具；<b>null 表示关闭</b>（渲染器结尾必须复位）
     */
    public static void setWreckMode(@Nullable Entity vehicle) {
        if (vehicle == null || !WreckFx.isWrecked(vehicle)) {
            wreckMode = false;
            wreckSeed = 0;
            wreckProgress = 0.0F;
            wreckCut = null;
            wreckHidden = NONE;
            return;
        }
        WreckShell.State state = WreckShell.state(vehicle);
        wreckMode = true;
        wreckSeed = vehicle.getId();
        wreckProgress = state.progress();
        wreckCut = state.cut();
        wreckHidden = state.hidden();
    }

    /**
     * 烧穿剔除：按三角形中心位置哈希。
     *
     * <p>判据只用模型空间坐标 + 实体 id → 同一三角形每帧结果恒定，表现为
     * 「机身上固定的焦黑破洞」，而不是逐帧跳变的噪点。阈值随燃烧进度抬高：
     * 破洞从 0 长到约 22%，且只有已烧到的区域才会出现。
     */
    private static boolean wreckSkip(float cx, float cy, float cz, float burn) {
        if (burn < 0.28F) {
            return false;
        }
        int h = Float.floatToIntBits(cx) * 73856093
                ^ Float.floatToIntBits(cy) * 19349663
                ^ Float.floatToIntBits(cz) * 83492791
                ^ (wreckSeed * 0x9E3779B9);
        h ^= h >>> 13;
        h *= 0x85EBCA6B;
        h ^= h >>> 16;
        return (Math.abs(h) % 256) < 6.0F + 52.0F * burn;
    }

    /**
     * 某一点的「烧毁程度」0..1 —— 起火顺序：机身中线底部最先，翼展外缘最后。
     *
     * <p>用模型空间几何（高度 + 横向偏离）而不是三角形索引，重新烘焙不会改变结果。
     */
    private static float burnAt(float cx, float cy, float cz, float minY, float spanY) {
        if (!wreckMode) {
            return 0.0F;
        }
        float h = Mth.clamp((cy - minY) / Math.max(spanY, 0.001F), 0.0F, 1.0F);
        float lateral = Math.min(1.0F, Math.abs(cx) / 6.0F);
        float delay = 0.62F * h + 0.38F * lateral;
        return Mth.clamp(wreckProgress * 1.55F - delay * 0.62F, 0.0F, 1.0F);
    }

    /** 光照图下限（避免夜里焦黑机身在环境光下压成纯黑看不见轮廓）。 */
    private static int minLight(int light, int sky, int block) {
        int s = Math.max((light >> 20) & 0xF, sky);
        int b = Math.max((light >> 4) & 0xF, block);
        return (s << 20) | (b << 4);
    }

    /** 模型的一个可独立变换的部件（车体 / 发射筒 / 弹体 / 助推器）。 */
    public static final class Part {
        public final String name;
        public final int triCount;
        /** 枢轴（模型空间，方块）。渲染旋转时绕该点。 */
        public final float px;
        public final float py;
        public final float pz;
        /**
         * 自转轴（模型空间，单位向量）。
         *
         * <p>不能默认绕 Y 轴：AH-64 的源模型整机被烘焙了约 5° 抬头，主旋翼盘面
         * 法线因此是 (0, 0.996, 0.087)。绕网格 Y 轴旋转一个倾斜盘面等于让盘面
         * 进动 —— 游戏内就是「桨叶东倒西歪地转」。轴由 tools/bake_aircraft.py
         * 从节点的世界矩阵算出并写进 JSON。
         */
        public final float ax;
        public final float ay;
        public final float az;
        /**
         * 几何包围盒（模型空间）。渲染动画时**优先用这些值**推旋转轴：
         * 烘焙文件里的 pivot 是手工标注的，一旦漏改就会「边转边位移」；
         * 而从顶点算出来的中心/端面永远和网格一致。
         */
        public final float minX;
        public final float maxX;
        public final float minZ;
        public final float maxZ;
        public final float minY;
        public final float maxY;
        public final float centerX;
        public final float centerY;
        public final float centerZ;
        private final float[] data;

        Part(String name, int triCount, float[] data, float px, float py, float pz,
             float ax, float ay, float az) {
            this.name = name;
            this.triCount = triCount;
            this.data = data;
            this.px = px;
            this.py = py;
            this.pz = pz;
            // 归一化兜底：JSON 里写成 0 向量时退回 (0,1,0)，避免旋转轴为零
            float len = (float) Math.sqrt(ax * ax + ay * ay + az * az);
            if (len < 1.0E-6F) {
                ax = 0.0F;
                ay = 1.0F;
                az = 0.0F;
                len = 1.0F;
            }
            this.ax = ax / len;
            this.ay = ay / len;
            this.az = az / len;
            float mnx = Float.MAX_VALUE;
            float mxx = -Float.MAX_VALUE;
            float mny = Float.MAX_VALUE;
            float mxy = -Float.MAX_VALUE;
            float mnz = Float.MAX_VALUE;
            float mxz = -Float.MAX_VALUE;
            for (int t = 0; t < triCount; t++) {
                for (int v = 0; v < 3; v++) {
                    int o = t * 24 + v * 8;
                    float x = data[o];
                    float y = data[o + 1];
                    float z = data[o + 2];
                    mnx = Math.min(mnx, x);
                    mxx = Math.max(mxx, x);
                    mny = Math.min(mny, y);
                    mxy = Math.max(mxy, y);
                    mnz = Math.min(mnz, z);
                    mxz = Math.max(mxz, z);
                }
            }
            this.minX = mnx;
            this.maxX = mxx;
            this.minZ = mnz;
            this.maxZ = mxz;
            this.minY = mny;
            this.maxY = mxy;
            this.centerX = (mnx + mxx) * 0.5F;
            this.centerY = (mny + mxy) * 0.5F;
            this.centerZ = (mnz + mxz) * 0.5F;
        }

        public void draw(Matrix4f pose, Matrix3f normalMat, VertexConsumer vc, int light) {
            this.drawTinted(pose, normalMat, vc, light, 255, 255, 255, 255);
        }

        /**
         * 带顶点色的绘制（再入辉光层使用：同一份几何 + 自发光贴图 + 颜色 tint）。
         *
         * <p><b>每个三角形必须写 4 个顶点</b>：实体 RenderType 的 VertexFormat.Mode
         * 是 QUADS，缓冲区按 4 顶点一个 quad 组装（索引 0,1,2 + 0,2,3）。写 3 个顶点
         * 会让后续所有三角形错位，表现为「只有零散三角形、面被撕开镂空」。
         * 这里重复 V2 作为第 4 个顶点，第二个三角形面积为零，不产生像素。
         *
         * @param light 辉光层传 {@code 0xF000F0}（全亮度），不受环境光影响
         */
        public void drawTinted(Matrix4f pose, Matrix3f normalMat, VertexConsumer vc, int light,
                               int r, int g, int b, int a) {
            this.drawFiltered(pose, normalMat, vc, light, r, g, b, a, null);
        }

        /** 三角形剔除谓词：参数为三角形中心 {@code (cx,cy,cz)} 与单位法线 {@code (nx,ny,nz)}。 */
        @FunctionalInterface
        public interface TriFilter {
            /** @return {@code true} = 跳过该三角形 */
            boolean skip(float cx, float cy, float cz, float nx, float ny, float nz);
        }

        /**
         * 与 {@link #drawTinted} 相同，但允许按<b>三角形几何</b>剔除。
         *
         * <h2>用途：J-20 座舱内衬的「顶棚残留面」</h2>
         * 内衬里有一块贴在<b>眼位正上方 0.1 格</b>的水平面片（y=2.10，眼位 y=2.00，
         * x ±0.10、z −4.26..−3.05）。它距眼睛太近，抬头时占满整个上方视野，
         * 把座舱盖玻璃与天空全部挡住；而它采样的是内饰贴图的<b>棕色皮革</b>区
         * （RGBA 99,53,25,125），用 {@code entitySolid} 画出来就是一块不透明深褐色板 ——
         * 用户看到的「顶部玻璃是黑色/棕色」实际是它。
         *
         * <p>用几何判据（高位 + 水平 + 近中线）而不是三角形索引：索引是烘焙顺序，
         * 重新烘焙就会变，几何判据不会。
         */
        public void drawFiltered(Matrix4f pose, Matrix3f normalMat, VertexConsumer vc, int light,
                                 int r, int g, int b, int a, @Nullable TriFilter filter) {
            drawImpl(pose, normalMat, vc, light, r, g, b, a, filter, false);
        }

        /**
         * 绘制「解体碎片」—— 与 {@link #drawFiltered} 同一套烧焦/烧穿规则，
         * 但<b>忽略整件隐藏与区域剔除</b>。
         *
         * <h2>为什么必须单开一个入口</h2>
         * 碎片正是被 {@link WreckShell} 声明为「隐藏/剔除」的那部分几何：
         * 若沿用 {@code drawFiltered}，整件部件会在第一行就 {@code return}、
         * 区域三角形会被 {@code wreckCut} 逐个跳过 —— 结果就是「碎片永远画不出来」。
         *
         * @param filter 只保留该碎片自己的区域（整件碎片传 null）
         */
        public void drawFragment(Matrix4f pose, Matrix3f normalMat, VertexConsumer vc, int light,
                                 int r, int g, int b, int a, @Nullable TriFilter filter) {
            drawImpl(pose, normalMat, vc, light, r, g, b, a, filter, true);
        }

        private void drawImpl(Matrix4f pose, Matrix3f normalMat, VertexConsumer vc, int light,
                              int r, int g, int b, int a, @Nullable TriFilter filter,
                              boolean fragment) {
            boolean wreck = wreckMode;
            if (wreck && !fragment && wreckHidden.contains(this.name)) {
                return;   // 该部件已被拆走（解体碎片由 WreckShell 单独绘制）
            }
            float spanY = Math.max(this.maxY - this.minY, 0.001F);
            int triLight = wreck ? minLight(light, 6, 4) : light;
            for (int t = 0; t < this.triCount; t++) {
                int base = t * 24;
                float cx = (this.data[base] + this.data[base + 8] + this.data[base + 16]) / 3.0F;
                float cy = (this.data[base + 1] + this.data[base + 9] + this.data[base + 17]) / 3.0F;
                float cz = (this.data[base + 2] + this.data[base + 10] + this.data[base + 18]) / 3.0F;
                if (filter != null) {
                    if (filter.skip(cx, cy, cz,
                            this.data[base + 5], this.data[base + 6], this.data[base + 7])) {
                        continue;
                    }
                }
                int cr = r;
                int cg = g;
                int cb = b;
                int triL = triLight;
                if (wreck) {
                    // 区域解体：被拆走的网格区域从主体剔除（碎片绘制时跳过此步）
                    if (!fragment && wreckCut != null
                            && wreckCut.skip(cx, cy, cz,
                            this.data[base + 5], this.data[base + 6], this.data[base + 7])) {
                        continue;
                    }
                    float burn = burnAt(cx, cy, cz, this.minY, spanY);
                    // 烧穿：进度化破洞（0 → ~22%），只出现在已烧到的区域
                    if (wreckSkip(cx, cy, cz, burn)) {
                        continue;
                    }
                    // 焦黑：贴图色随时间从原色压到 11%（越低烧得越透）
                    float dim = Mth.lerp(burn, 1.0F, 0.11F);
                    cr = Math.round(r * dim);
                    cg = Math.round(g * dim);
                    cb = Math.round(b * dim);
                    // 余温：底部一小段透出暗红，并写全亮度光照图（夜里也不被压死）
                    float h = Mth.clamp((cy - this.minY) / spanY, 0.0F, 1.0F);
                    float heat = burn * Mth.clamp(1.0F - h * 2.8F, 0.0F, 1.0F);
                    if (heat > 0.02F) {
                        cr = Math.min(255, cr + Math.round(190.0F * heat));
                        cg = Math.min(255, cg + Math.round(68.0F * heat));
                        cb = Math.min(255, cb + Math.round(10.0F * heat));
                        triL = 0xF000F0;
                    }
                    // 燃烧锋面：刚被火舌扫过的位置描一圈橙红余烬
                    float front = 1.0F - Math.min(1.0F, Math.abs(burn - 0.55F) / 0.30F);
                    if (front > 0.0F) {
                        cr = Math.min(255, cr + Math.round(70.0F * front));
                        cg = Math.min(255, cg + Math.round(22.0F * front));
                    }
                }
                for (int v = 0; v < 4; v++) {
                    // v == 3 → 复用 V2，与 V2 构成退化三角形
                    int o = base + (v == 3 ? 2 : v) * 8;
                    vc.vertex(pose, this.data[o], this.data[o + 1], this.data[o + 2])
                            .color(cr, cg, cb, a)
                            .uv(this.data[o + 3], this.data[o + 4])
                            .overlayCoords(OverlayTexture.NO_OVERLAY)
                            .uv2(triL)
                            .normal(normalMat, this.data[o + 5], this.data[o + 6], this.data[o + 7])
                            .endVertex();
                }
            }
        }

        /**
         * 逐顶点着色的绘制 —— <b>玻璃等「视角相关」材质用</b>。
         *
         * <h2>为什么需要它</h2>
         * 玻璃的真实感来自<b>菲涅尔</b>：正视时几乎全透，掠射时强反射。这一点与顶点位置
         * 和相机方向有关，贴图里画死做不出来（贴图只知道 UV）。前几轮把反光烘进贴图，
         * 只能得到「转到某些角度才亮」的假反光；这里把逐顶点颜色交给调用方，
         * 玻璃就能像真玻璃一样随视角变化。
         *
         * <h2>坐标系约定</h2>
         * 传进来的 {@code pose} 是<b>相机相对世界空间</b>的模型→世界矩阵（原版
         * {@code EntityRenderDispatcher} 已经把实体平移到「相对相机」的位置，
         * 所以<b>相机在 (0,0,0)</b>）。回调因此可以直接用模型空间坐标算几何：
         * <ul>
         *   <li>{@code nx/ny/nz}：模型空间法线（未归一化，烘焙数据即单位向量）；</li>
         *   <li>{@code vx/vy/vz}：模型空间「顶点 → 相机」向量（未归一化）。</li>
         * </ul>
         * 两者都做 {@code |dot|} 就得到菲涅尔所需的掠射角余弦 —— 与是否变换到世界空间无关。
         *
         * @param camX/camY/camZ 相机在<b>模型空间</b>的位置
         *                      （调用方用 {@code pose.invert().transformPosition(0,0,0)} 求）
         * @param shader        返回打包 ARGB 的逐顶点着色器
         */
        public void drawShaded(Matrix4f pose, Matrix3f normalMat, VertexConsumer vc, int light,
                               float camX, float camY, float camZ, VertexShader shader) {
            boolean wreck = wreckMode;
            if (wreck && wreckHidden.contains(this.name)) {
                return;
            }
            float spanY = Math.max(this.maxY - this.minY, 0.001F);
            int triLight = wreck ? minLight(light, 6, 4) : light;
            for (int t = 0; t < this.triCount; t++) {
                int base = t * 24;
                float burn = 0.0F;
                if (wreck) {
                    // 玻璃同样烧穿（与机体同一套种子 → 破洞位置对齐）
                    float cx = (this.data[base] + this.data[base + 8] + this.data[base + 16]) / 3.0F;
                    float cy = (this.data[base + 1] + this.data[base + 9] + this.data[base + 17]) / 3.0F;
                    float cz = (this.data[base + 2] + this.data[base + 10] + this.data[base + 18]) / 3.0F;
                    if (wreckCut != null && wreckCut.skip(cx, cy, cz,
                            this.data[base + 5], this.data[base + 6], this.data[base + 7])) {
                        continue;
                    }
                    burn = burnAt(cx, cy, cz, this.minY, spanY);
                    if (wreckSkip(cx, cy, cz, burn)) {
                        continue;
                    }
                }
                for (int v = 0; v < 4; v++) {
                    int o = base + (v == 3 ? 2 : v) * 8;
                    int argb = shader.shade(this.data[o + 5], this.data[o + 6], this.data[o + 7],
                            camX - this.data[o], camY - this.data[o + 1], camZ - this.data[o + 2]);
                    int sr = (argb >> 16) & 0xFF;
                    int sg = (argb >> 8) & 0xFF;
                    int sb = argb & 0xFF;
                    int sa = (argb >>> 24) & 0xFF;
                    if (wreck) {
                        // 玻璃熏黑：压到 22%，透明度沿用玻璃材质本身
                        float dim = Mth.lerp(burn, 1.0F, 0.22F);
                        sr = Math.round(sr * dim);
                        sg = Math.round(sg * dim);
                        sb = Math.round(sb * dim);
                    }
                    vc.vertex(pose, this.data[o], this.data[o + 1], this.data[o + 2])
                            .color(sr, sg, sb, sa)
                            .uv(this.data[o + 3], this.data[o + 4])
                            .overlayCoords(OverlayTexture.NO_OVERLAY)
                            .uv2(triLight)
                            .normal(normalMat, this.data[o + 5], this.data[o + 6], this.data[o + 7])
                            .endVertex();
                }
            }
        }

        /** 仅用于诊断：三角形数量。 */
        public int triCount() {
            return this.triCount;
        }

        /**
         * <b>面法线着色（flat shading）</b>：整片三角形只用一个法线、一个颜色。
         *
         * <h2>为什么需要另一个方法</h2>
         * 顶点属性在 GPU 上是<b>插值</b>的：{@link #drawShaded} 给每个顶点不同的颜色与法线，
         * 三角形内部就得到连续渐变（真实玻璃应当如此）。而离线预览
         * {@code tools/f14_cockpit_closeup.py} 用<b>面法线</b>、整片一个颜色，于是有明显的
         * 「钻石切面」感。想让游戏内出现同样的切面感，必须两件事一起做：
         * <ol>
         *   <li>颜色按<b>整片三角形</b>算：用质心取视角方向，3 个顶点写同一个颜色；</li>
         *   <li>{@code vc.normal(...)} 也写<b>面法线</b> —— 否则原版
         *       {@code minecraft_mix_light} 仍用插值后的顶点法线算漫反射，光照依旧是平滑的，
         *       只有玻璃的菲涅尔变硬，两种风格打架。</li>
         * </ol>
         *
         * <p>与 {@link #drawShaded} 参数/坐标系完全一致（相机在模型空间的位置由调用方给）。
         */
        public void drawFlatShaded(Matrix4f pose, Matrix3f normalMat, VertexConsumer vc, int light,
                                   float camX, float camY, float camZ, VertexShader shader) {
            boolean wreck = wreckMode;
            for (int t = 0; t < this.triCount; t++) {
                int base = t * 24;
                float p0x = this.data[base], p0y = this.data[base + 1], p0z = this.data[base + 2];
                float p1x = this.data[base + 8], p1y = this.data[base + 9], p1z = this.data[base + 10];
                float p2x = this.data[base + 16], p2y = this.data[base + 17];
                float p2z = this.data[base + 18];
                // 面法线 = 两条边的叉积（模型空间）。退化三角形（面积 0）直接跳过 ——
                // 烘焙时已经剔除过，这里只是防御。
                float ax = p1x - p0x, ay = p1y - p0y, az = p1z - p0z;
                float bx = p2x - p0x, by = p2y - p0y, bz = p2z - p0z;
                float fnx = ay * bz - az * by;
                float fny = az * bx - ax * bz;
                float fnz = ax * by - ay * bx;
                float flen = (float) Math.sqrt(fnx * fnx + fny * fny + fnz * fnz);
                if (flen < 1.0E-9F) {
                    continue;
                }
                fnx /= flen;
                fny /= flen;
                fnz /= flen;
                float cx = (p0x + p1x + p2x) / 3.0F;
                float cy = (p0y + p1y + p2y) / 3.0F;
                float cz = (p0z + p1z + p2z) / 3.0F;
                float burn = 0.0F;
                if (wreck) {
                    if (wreckCut != null && wreckCut.skip(cx, cy, cz, fnx, fny, fnz)) {
                        continue;
                    }
                    burn = burnAt(cx, cy, cz, this.minY, Math.max(this.maxY - this.minY, 0.001F));
                    if (wreckSkip(cx, cy, cz, burn)) {
                        continue;
                    }
                }
                int argb = shader.shade(fnx, fny, fnz, camX - cx, camY - cy, camZ - cz);
                int cr = (argb >> 16) & 0xFF;
                int cg = (argb >> 8) & 0xFF;
                int cb = argb & 0xFF;
                int ca = (argb >>> 24) & 0xFF;
                if (wreck) {
                    // 玻璃熏黑：与 drawShaded 同一套规则
                    float dim = Mth.lerp(burn, 1.0F, 0.22F);
                    cr = Math.round(cr * dim);
                    cg = Math.round(cg * dim);
                    cb = Math.round(cb * dim);
                }
                int triL = wreck ? minLight(light, 6, 4) : light;
                for (int v = 0; v < 4; v++) {
                    int o = base + (v == 3 ? 2 : v) * 8;
                    vc.vertex(pose, this.data[o], this.data[o + 1], this.data[o + 2])
                            .color(cr, cg, cb, ca)
                            .uv(this.data[o + 3], this.data[o + 4])
                            .overlayCoords(OverlayTexture.NO_OVERLAY)
                            .uv2(triL)
                            .normal(normalMat, fnx, fny, fnz)
                            .endVertex();
                }
            }
        }
    }

    /**
     * 逐顶点着色回调（见 {@link Part#drawShaded}）。
     *
     * @param nx/ny/nz 模型空间法线
     * @param vx/vy/vz 模型空间「顶点 → 相机」向量
     * @return 打包的 ARGB（alpha 在最高 8 位）
     */
    @FunctionalInterface
    public interface VertexShader {
        int shade(float nx, float ny, float nz, float vx, float vy, float vz);
    }

    private final String id;
    private final ResourceLocation texture;
    private final int texW;
    private final int texH;
    private final java.util.Map<String, Part> parts;

    IcbmMesh(String id, ResourceLocation texture, int texW, int texH,
             java.util.Map<String, Part> parts) {
        this.id = id;
        this.texture = texture;
        this.texW = texW;
        this.texH = texH;
        this.parts = parts;
    }

    public String id() {
        return this.id;
    }

    public ResourceLocation texture() {
        return this.texture;
    }

    public int texW() {
        return this.texW;
    }

    public int texH() {
        return this.texH;
    }

    /** 取部件；不存在返回 null（调用方跳过绘制，不崩）。 */
    public Part part(String name) {
        return this.parts.get(name);
    }

    /** 全部部件（残骸包围盒 / 解体区域计算用，只读）。 */
    public java.util.Collection<Part> parts() {
        return this.parts.values();
    }
}
