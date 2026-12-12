package chinese.steel.com.client.gui;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.client.IcbmClient;
import chinese.steel.com.client.texture.IcbmGlState;
import chinese.steel.com.entity.IcbmMissileEntity;
import chinese.steel.com.entity.TelLauncherEntity;
import chinese.steel.com.net.TelStrikeAreaPayload;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * <b>洲际打击 · 全屏可视化目标选择</b>。
 *
 * <h2>布局</h2>
 * 地形图铺满整个屏幕，所有控件以半透明浮层压在地图上：
 * <ul>
 *   <li><b>顶栏</b>：标题 + 当前比例尺；</li>
 *   <li><b>底左信息卡</b>：目标坐标 / 距离方位 / 地表高度与方块 / 核爆半径；</li>
 *   <li><b>底右按钮</b>：回到载具、确认打击；</li>
 *   <li><b>图上</b>：128 格起步的自适应网格、N 方位、载具标记、最小打击半径虚线环、
 *       核爆范围圆盘、目标十字准星、光标十字。</li>
 * </ul>
 *
 * <h2>底图采样</h2>
 * 每次重建把「屏幕视角覆盖的世界矩形」重采样成一张 {@code texW×texH} 纹理：
 * <ol>
 *   <li>每 texel 取 {@code WORLD_SURFACE} 高度与 {@code getMapColor}（与原版地图同源）；</li>
 *   <li>{@code MapColor.NONE} → 可辨识深灰，未加载区块 → 深蓝灰；</li>
 *   <li>高度差着色按每 texel 覆盖的方块数做归一化，缩放时明暗对比不会忽强忽弱；</li>
 *   <li>上传后复位 {@code UNPACK_ROW_LENGTH}，否则后续实体纹理被撕成条纹。</li>
 * </ol>
 *
 * <h2>性能 / 地形预处理</h2>
 * 纹理分辨率与屏幕解耦（默认屏幕宽的 70%，上限 480×300），避免 1080p 下每帧
 * 百万级采样。重建改成**分帧任务**（{@link #startBuild()} / {@link #processBuild()}）：
 * 阶段 0 采高度/颜色、阶段 1 做高度差着色，每帧最多 6ms，界面显示
 * 「地形预处理 · 采样/着色 xx%」与「地形覆盖 xx%」。拖动时只平移旧纹理保持
 * 60fps，松手后再按新中心重建；缩放即时重建。
 *
 * <p>地图只采样客户端已加载区块；未加载区域画成区块棋盘格，覆盖率会明确显示。
 * 要显示真正无限远的地形，需要服务端按请求推高度图分包（本类之外的工作）。
 */
public class IcbmTargetScreen extends Screen {

    private static final ResourceLocation TEX = IcbmMod.id("textures/gui/icbm_target_map");

    // ---- 配色（与 IcbmHud 同一套军绿 HUD 色板）----
    private static final int PANEL_BG = 0xD2101410;
    private static final int PANEL_BORDER = 0xFF546B4C;
    private static final int TEXT = 0xFFE8E8E8;
    private static final int DIM = 0xFF9AA89A;
    private static final int ACCENT = 0xFF7FBF6A;
    private static final int WARN = 0xFFE0B050;
    private static final int DANGER = 0xFFE06050;
    private static final int UNLOADED = 0xFF141B29;
    private static final int BACKDROP = 0xFF070A08;

    /** 顶栏 / 浮层高度。 */
    private static final int TOP_BAR_H = 18;
    private static final int INFO_W = 208;
    /** 信息卡高度：比旧版多一行「预计飞行 / 拱顶」，让超远射程有量化反馈。 */
    private static final int INFO_H = 78;
    private static final int BTN_W = 84;
    private static final int BTN_H = 18;

    private final TelLauncherEntity tel;
    private NativeImage image;
    private DynamicTexture texture;

    /** 地图区域 = 整个屏幕。 */
    private int mapW;
    private int mapH;
    /** 底图纹理分辨率（与屏幕解耦，按采样成本封顶）。 */
    private int texW = 1;
    private int texH = 1;
    /** 拖动中的纹理临时平移（屏幕像素）；只有 blit 用它，世界坐标换算一律走 center。 */
    private double panX;
    private double panY;

    private double centerX;
    private double centerZ;
    /** 每个屏幕像素代表多少方块。 */
    private double blocksPerPixel = 4.0D;
    /** 每个 texel 代表多少方块（着色归一化用）。 */
    private double texelBlocks = 4.0D;

    private double pendingX;
    private double pendingZ;
    /**
     * 自定义 Y（可空 = 由服务端/本地地表解算）。
     *
     * <p>坐标输入框给了 Y 就用它（{@code sendLock} 带精确高度）；只给 XZ 时
     * 保持原来的「已加载取地表 / 未加载服务端解算」逻辑。
     */
    private Double pendingYOverride;
    private double cursorX;
    private double cursorZ;

    // ---- 自定义坐标输入（X / Y / Z + 定位）----
    private EditBox xField;
    private EditBox yField;
    private EditBox zField;
    private Button applyButton;

    private boolean dragging;
    private boolean dragMoved;
    private double dragLastX;
    private double dragLastY;

    /** 后台分帧重建任务：地形采样/着色不再阻塞单帧。 */
    private BuildJob buildJob;
    private float buildProgress;
    private int coverageLoaded;
    private int coverageTotal;

    /** 拒绝确认时的理由（回车/点击被挡下时显示，约 3 秒后清除）。 */
    private String rejectReason;
    private int rejectTicks;

    /** 地图单帧重建的最大耗时预算（纳秒）。 */
    private static final long BUILD_BUDGET_NS = 6_000_000L;
    /** 最大缩放范围（格/像素）：越大看到的世界范围越广。 */
    private static final double MIN_BLOCKS_PER_PIXEL = 0.5D;
    private static final double MAX_BLOCKS_PER_PIXEL = 64.0D;

    public IcbmTargetScreen(TelLauncherEntity tel) {
        super(Component.literal("洲际打击 · 目标选择"));
        this.tel = tel;
    }

    @Override
    protected void init() {
        super.init();
        this.mapW = this.width;
        this.mapH = this.height;

        // 纹理分辨率：屏幕宽的 70%，上下限 + 总采样数封顶（1080p 下约 13 万 texel）
        this.texW = Mth.clamp(Math.round(this.width * 0.7F), 160, 480);
        this.texH = Math.max(90, Math.round((float) this.texW * this.height / this.width));
        if (this.texH > 300) {
            this.texH = 300;
            this.texW = Math.max(160, Math.round((float) this.texH * this.width / this.height));
        }

        // 初始落点 = 准星射线（最远 2048 格）；没有方块命中就用射线远点
        Vec3 eye = this.minecraft.player.getEyePosition();
        HitResult hit = this.minecraft.player.pick(2048.0D, 0.0F, false);
        Vec3 p = hit.getType() == HitResult.Type.MISS
                ? eye.add(this.minecraft.player.getViewVector(1.0F).scale(1024.0D))
                : hit.getLocation();
        this.pendingX = p.x;
        this.pendingZ = p.z;
        this.cursorX = p.x;
        this.cursorZ = p.z;

        // 让「载具 → 落点」占屏幕宽度的约 1/4：留出更多周边地形，方便选择大范围目标
        double dist = Math.hypot(p.x - this.tel.getX(), p.z - this.tel.getZ());
        this.blocksPerPixel = clampPow2(dist / (this.mapW * 0.26D),
                MIN_BLOCKS_PER_PIXEL, MAX_BLOCKS_PER_PIXEL);
        this.centerX = (this.tel.getX() + p.x) * 0.5D;
        this.centerZ = (this.tel.getZ() + p.z) * 0.5D;
        this.panX = 0.0D;
        this.panY = 0.0D;

        // ---- 自定义坐标输入（X / Y / Z，Y 留空 = 自动地表）----
        int rowY = this.coordRowY();
        this.xField = new EditBox(this.font, 10, rowY, 44, 18, Component.literal("X"));
        this.yField = new EditBox(this.font, 58, rowY, 44, 18, Component.literal("Y"));
        this.zField = new EditBox(this.font, 106, rowY, 44, 18, Component.literal("Z"));
        for (EditBox field : new EditBox[]{this.xField, this.yField, this.zField}) {
            field.setMaxLength(12);
            field.setFilter(s -> s.matches("-?\\d*(\\.\\d*)?"));
        }
        this.xField.setValue(String.valueOf(Math.round(this.pendingX)));
        this.zField.setValue(String.valueOf(Math.round(this.pendingZ)));
        if (this.pendingYOverride != null) {
            this.yField.setValue(String.valueOf(Math.round(this.pendingYOverride)));
        }
        this.addRenderableWidget(this.xField);
        this.addRenderableWidget(this.yField);
        this.addRenderableWidget(this.zField);
        this.applyButton = Button.builder(Component.literal("定位"), b -> this.applyCoordinateInput())
                .bounds(154, rowY, 40, 18).build();
        this.addRenderableWidget(this.applyButton);

        // 窗口缩放会再次调用 init：先释放旧纹理，避免同一 id 重复注册泄漏
        if (this.texture != null) {
            this.minecraft.getTextureManager().release(TEX);
            this.texture = null;
        }
        this.image = new NativeImage(NativeImage.Format.RGBA, this.texW, this.texH, false);
        this.texture = new DynamicTexture(this.image);
        // 俯视高度图用 LINEAR 放大更平滑（与基础项目 F16bRadarMap 一致；
        // 实体车体纹理仍走原版 nearest，两者互不影响）
        this.texture.setFilter(true, false);
        this.minecraft.getTextureManager().register(TEX, this.texture);
        this.startBuild();
        // 向服务端要一次「全体玩家已加载区块」范围。
        // 不清旧值：新回包到达前继续用上一次的范围，避免重开地图时范围框闪空一帧。
        IcbmClient.requestStrikeArea(this.tel);
    }

    // ---------------------------------------------------------------- 地图采样

    /**
     * 启动一次分帧重建。只做参数快照 + 数组分配，真正的地形采样/着色在
     * {@link #processBuild()} 里按每帧 6ms 预算推进，界面显示进度条。
     */
    private void startBuild() {
        BuildJob job = new BuildJob();
        job.n = this.texW;
        job.m = this.texH;
        job.blocksPerPixel = this.blocksPerPixel;
        job.texelBlocks = this.blocksPerPixel * this.mapW / (double) job.n;
        double worldW = this.mapW * this.blocksPerPixel;
        double worldH = this.mapH * this.blocksPerPixel;
        job.originX = this.centerX - worldW * 0.5D;
        job.originZ = this.centerZ - worldH * 0.5D;
        job.heights = new int[job.n * job.m];
        job.colors = new int[job.n * job.m];
        this.texelBlocks = job.texelBlocks;
        this.buildJob = job;
        this.buildProgress = 0.0F;
        this.coverageLoaded = 0;
        this.coverageTotal = job.n * job.m;
    }

    /**
     * 分帧推进地形预处理：阶段 0 采高度/颜色，阶段 1 做高度差着色并写纹理。
     * 拖动/缩放期间会取消旧任务，松手/滚轮后重新开始。
     */
    private void processBuild() {
        BuildJob job = this.buildJob;
        if (job == null) {
            return;
        }
        Level level = this.tel.level();
        int minY = level.getMinBuildHeight();
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
        long deadline = System.nanoTime() + BUILD_BUDGET_NS;
        while (this.buildJob == job && System.nanoTime() < deadline) {
            if (job.phase == 0) {
                if (job.row >= job.m) {
                    job.phase = 1;
                    job.row = 0;
                    continue;
                }
                int pz = job.row;
                int wz = Mth.floor(job.originZ + (pz + 0.5D) * job.texelBlocks);
                for (int px = 0; px < job.n; px++) {
                    int wx = Mth.floor(job.originX + (px + 0.5D) * job.texelBlocks);
                    int idx = pz * job.n + px;
                    probe.set(wx, minY, wz);
                    if (!level.isLoaded(probe)) {
                        job.heights[idx] = minY;
                        job.colors[idx] = unloadedColor(wx, wz);   // 未加载：区块棋盘格
                        continue;
                    }
                    this.coverageLoaded++;
                    int h = level.getHeight(Heightmap.Types.WORLD_SURFACE, wx, wz);
                    job.heights[idx] = h;
                    if (h - 1 >= minY) {
                        probe.set(wx, h - 1, wz);
                        BlockState state = level.getBlockState(probe);
                        int col = state.getMapColor(level, probe).col;
                        job.colors[idx] = col == 0 ? 0xFF20242C : (col | 0xFF000000);
                    } else {
                        job.colors[idx] = unloadedColor(wx, wz);
                    }
                }
                job.row++;
                this.buildProgress = 0.75F * job.row / job.m;
            } else {
                if (job.row >= job.m) {
                    this.finishBuild(job);
                    return;
                }
                int pz = job.row;
                float norm = (float) (1.0D / Math.sqrt(Math.max(1.0D, job.texelBlocks)));
                for (int px = 0; px < job.n; px++) {
                    int idx = pz * job.n + px;
                    int h = job.heights[idx];
                    int hw = job.heights[pz * job.n + Math.max(0, px - 1)];
                    int hn = job.heights[Math.max(0, pz - 1) * job.n + px];
                    this.image.setPixelRGBA(px, pz,
                            shade(job.colors[idx], h, hw, hn, norm));
                }
                job.row++;
                this.buildProgress = 0.75F + 0.25F * job.row / job.m;
                // 每 20 行上传一次：地图从旧图逐渐刷新成新图，有「加载」观感
                if (job.row % 20 == 0) {
                    this.texture.upload();
                    IcbmGlState.resetUnpackState();
                }
            }
        }
    }

    private void finishBuild(BuildJob job) {
        this.texture.upload();
        IcbmGlState.resetUnpackState();
        this.buildProgress = 1.0F;
        this.buildJob = null;
        this.panX = 0.0D;
        this.panY = 0.0D;
    }

    /** 当前底图的地形数据覆盖率（0..100）。 */
    private int coveragePct() {
        return this.coverageTotal <= 0 ? 0
                : Math.round(this.coverageLoaded * 100.0F / this.coverageTotal);
    }

    /**
     * 未加载区块的占位色：按区块奇偶交替，视觉上是一张「区块棋盘」，
     * 一眼能区分「没有地形数据」和「地形本身就是深色」。
     */
    private static int unloadedColor(int wx, int wz) {
        return (((wx >> 4) + (wz >> 4)) & 1) == 0 ? UNLOADED : 0xFF181F2E;
    }

    /** 高度差着色（与基础项目 F16bRadarMap#shade 同源，额外乘缩放归一化系数）。 */
    private static int shade(int argb, int h, int hw, int hn, float norm) {
        float s = 1.0F
                + Mth.clamp((hw - h) * 0.045F * norm, -0.30F, 0.34F)
                + Mth.clamp((hn - h) * 0.045F * norm, -0.22F, 0.26F);
        if (s < 0.55F) {
            s = 0.55F;
        } else if (s > 1.45F) {
            s = 1.45F;
        }
        int r = Math.min(255, (int) (((argb >> 16) & 0xFF) * s));
        int g = Math.min(255, (int) (((argb >> 8) & 0xFF) * s));
        int b = Math.min(255, (int) ((argb & 0xFF) * s));
        // NativeImage.Format.RGBA 是 little-endian ABGR（0xAABBGGRR）。
        // 直接返回 0xAARRGGBB 会让 R/B 互换：蓝色水面显示成橙红色地形。
        return 0xFF000000 | (b << 16) | (g << 8) | r;
    }

    // ---------------------------------------------------------------- 渲染

    @Override
    public void render(GuiGraphics gg, int mouseX, int mouseY, float partialTicks) {
        // 分帧地形预处理：每帧最多 6ms，避免大范围地图一次性采样卡死
        if (this.buildJob != null) {
            this.processBuild();
        }

        gg.fill(0, 0, this.width, this.height, BACKDROP);
        // 底图：显式给出纹理实际尺寸，保证 texW×texH 被拉伸铺满全屏
        // （7 参数 blit 会按 256×256 推断 UV，非 256 尺寸的纹理只会画出左上角一块）
        gg.blit(TEX, Mth.floor(this.panX), Mth.floor(this.panY), this.mapW, this.mapH,
                0.0F, 0.0F, this.texW, this.texH, this.texW, this.texH);
        this.renderGrid(gg);
        this.renderStrikeArea(gg);

        gg.enableScissor(0, 0, this.width, this.height);
        this.renderOverlay(gg);
        gg.disableScissor();

        this.renderCursor(gg, mouseX, mouseY);
        this.renderTopBar(gg);
        this.renderCoordinatePanel(gg);
        this.renderInfoCard(gg);
        this.renderHint(gg);
        this.renderButtons(gg, mouseX, mouseY);
        this.renderLoading(gg);
        super.render(gg, mouseX, mouseY, partialTicks);
    }

    /** 地形预处理进度浮层：采样/着色阶段 + 已加载区块覆盖率。 */
    private void renderLoading(GuiGraphics gg) {
        if (this.buildJob == null) {
            return;
        }
        int pct = Mth.clamp(Math.round(this.buildProgress * 100.0F), 0, 100);
        int w = 240;
        int h = 40;
        int x = (this.width - w) / 2;
        int y = TOP_BAR_H + 10;
        gg.fill(x - 1, y - 1, x + w + 1, y + h + 1, PANEL_BORDER);
        gg.fill(x, y, x + w, y + h, PANEL_BG);
        String title = "地形预处理 · " + (pct < 75 ? "采样" : "着色");
        gg.drawString(this.font, title + " " + pct + "%", x + 9, y + 6, TEXT, false);
        int barW = w - 18;
        gg.fill(x + 9, y + 19, x + 9 + barW, y + 23, 0xFF20261F);
        gg.fill(x + 9, y + 19, x + 9 + (int) (barW * (pct / 100.0F)), y + 23, ACCENT);
        gg.drawString(this.font, "地形覆盖 " + this.coveragePct() + "%",
                x + 9, y + 27, DIM, false);
    }

    /** 自适应网格：保证屏上间距 ≥42px，每隔 4 条标一次坐标。 */
    private void renderGrid(GuiGraphics gg) {
        int step = 32;
        while (step / this.blocksPerPixel < 42.0D && step < 4096) {
            step *= 2;
        }
        int major = step * 4;
        double halfW = this.mapW * 0.5D * this.blocksPerPixel;
        double halfH = this.mapH * 0.5D * this.blocksPerPixel;
        int gx0 = (int) (Math.floor((this.centerX - halfW) / step) * step);
        for (int gx = gx0; gx <= this.centerX + halfW; gx += step) {
            int sx = this.worldToScreenX(gx);
            if (sx <= 0 || sx >= this.mapW) {
                continue;
            }
            boolean big = Math.floorMod(gx, major) == 0;
            gg.fill(sx, 0, sx + 1, this.mapH, big ? 0x2EFFFFFF : 0x14FFFFFF);
            if (big && sx + 24 < this.mapW) {
                gg.drawString(this.font, Integer.toString(gx), sx + 3, TOP_BAR_H + 3,
                        0x70FFFFFF, true);
            }
        }
        int gz0 = (int) (Math.floor((this.centerZ - halfH) / step) * step);
        for (int gz = gz0; gz <= this.centerZ + halfH; gz += step) {
            int sy = this.worldToScreenY(gz);
            if (sy <= 0 || sy >= this.mapH) {
                continue;
            }
            boolean big = Math.floorMod(gz, major) == 0;
            gg.fill(0, sy, this.mapW, sy + 1, big ? 0x2EFFFFFF : 0x14FFFFFF);
            if (big && sy + 10 < this.mapH - INFO_H) {
                gg.drawString(this.font, Integer.toString(gz), 3, sy + 2, 0x70FFFFFF, true);
            }
        }
    }

    // ---------------------------------------------------------------- 打击范围

    /** 当前可打击范围（服务端下发；空 = 只有本地已加载区块）。 */
    private TelStrikeAreaPayload strikeArea() {
        return IcbmClient.strikeArea(this.tel.getId());
    }

    /**
     * 打击范围叠层：把服务端下发的「玩家已加载区块」画成淡绿方形。
     *
     * <p><b>语义变更</b>：以前这片绿框是「可打击范围」，框外一律拒绝确认，
     * 于是洲际导弹只能打约 256 格。现在它只表示<b>侦察覆盖</b>（哪些区域在
     * 地图上有真实地形颜色），<b>不再限制可否打击</b>：任意 XZ 都能锁定，
     * 未侦察区域的高度由服务端生成基准估算、飞行中预载目标区块、末段修正。
     * 这里只画范围框，不伪造地形，避免玩家误以为看到的是真实地形。
     */
    private void renderStrikeArea(GuiGraphics gg) {
        TelStrikeAreaPayload area = this.strikeArea();
        if (area.isEmpty()) {
            return;
        }
        for (int i = 0; i < area.count(); i++) {
            int r = area.radius()[i];
            // 区块 → 世界方块边界（区块 c 覆盖 [c*16, c*16+16)）
            double x0 = (area.chunkX()[i] - r) * 16.0D;
            double z0 = (area.chunkZ()[i] - r) * 16.0D;
            double x1 = (area.chunkX()[i] + r + 1) * 16.0D;
            double z1 = (area.chunkZ()[i] + r + 1) * 16.0D;

            int sx0 = Math.max(0, this.worldToScreenX(x0));
            int sx1 = Math.min(this.mapW - 1, this.worldToScreenX(x1));
            int sy0 = Math.max(0, this.worldToScreenY(z0));
            int sy1 = Math.min(this.mapH - 1, this.worldToScreenY(z1));
            if (sx1 <= sx0 || sy1 <= sy0) {
                continue;   // 整块在屏幕外
            }
            gg.fill(sx0, sy0, sx1, sy1, 0x1255FF55);
            // 细边（1px）：范围边界要看得见，但不能压住地形细节
            gg.fill(sx0, sy0, sx1, sy0 + 1, 0x5855FF55);
            gg.fill(sx0, sy1 - 1, sx1, sy1, 0x5855FF55);
            gg.fill(sx0, sy0, sx0 + 1, sy1, 0x5855FF55);
            gg.fill(sx1 - 1, sy0, sx1, sy1, 0x5855FF55);
        }
    }

    /** 该点所在区块是否在客户端本地已加载（有高度图，可直接取地表 Y）。 */
    private boolean locallyLoaded(double x, double z) {
        Level level = this.tel.level();
        return level.isLoaded(new BlockPos(Mth.floor(x), level.getMinBuildHeight(), Mth.floor(z)));
    }

    /**
     * 该点能否作为打击点：校验<b>最小 / 最大射程</b>与世界边界。
     *
     * <p>最大射程与 {@link TelLauncherEntity#MAX_STRIKE_RANGE} 共用（4500 格）；
     * 服务端在 {@code lockTarget} 会再校验一次，客户端伪造绕不过去。
     */
    private boolean strikable(double x, double z) {
        double dist = Math.hypot(x - this.tel.getX(), z - this.tel.getZ());
        return dist >= TelLauncherEntity.MIN_LOCK_DISTANCE
                && dist <= TelLauncherEntity.MAX_STRIKE_RANGE
                && Math.abs(x) < 3.0E7D && Math.abs(z) < 3.0E7D;
    }

    /** 图内装饰：连线 / 核爆圆盘 / 半径环 / 标记。 */
    private void renderOverlay(GuiGraphics gg) {
        int vx = this.worldToScreenX(this.tel.getX());
        int vz = this.worldToScreenY(this.tel.getZ());
        int tx = this.worldToScreenX(this.pendingX);
        int tz = this.worldToScreenY(this.pendingZ);

        // 载具 → 目标连线（虚线感：每 9px 画 5px）
        dashedLine(gg, vx, vz, tx, tz, 0xB0FFD060);

        // 核爆范围：填充圆盘 + 边缘环，一眼看出覆盖了几个区块角落
        double radiusPx = IcbmMissileEntity.EXPLOSION_RADIUS / this.blocksPerPixel;
        int r = (int) Math.round(radiusPx);
        if (r >= 2) {
            for (int dy = -r; dy <= r; dy++) {
                int half = (int) Math.sqrt(Math.max(0, r * r - dy * dy));
                gg.fill(tx - half, tz + dy, tx + half + 1, tz + dy + 1, 0x24FF5030);
            }
            drawCircle(gg, tx, tz, radiusPx, 0xB0FF5030);
        }

        // 最小打击距离：载具周围虚线环，提醒「这一圈内不能选」
        double minPx = TelLauncherEntity.MIN_LOCK_DISTANCE / this.blocksPerPixel;
        if (minPx >= 8.0D) {
            drawDashedCircle(gg, vx, vz, minPx, 0x7055FF55);
        }

        Vec3 locked = this.tel.target();
        if (locked != null) {
            drawMarker(gg, this.worldToScreenX(locked.x), this.worldToScreenY(locked.z),
                    0xFFFFA040, 3);
            drawLabel(gg, "已锁定", this.worldToScreenX(locked.x) + 7,
                    this.worldToScreenY(locked.z) - 11, 0xFFFFA040);
        }
        drawMarker(gg, vx, vz, 0xFF55FF55, 3);
        drawReticle(gg, tx, tz, 0xFFFF4030);
    }

    private void renderCursor(GuiGraphics gg, int mouseX, int mouseY) {
        if (!this.isInsideMap(mouseX, mouseY)) {
            return;
        }
        this.cursorX = this.screenToWorldX(mouseX);
        this.cursorZ = this.screenToWorldY(mouseY);
        // 细十字（中心留空，避免盖住准星）
        gg.fill(mouseX - 6, mouseY, mouseX - 2, mouseY + 1, 0xE0FFFFFF);
        gg.fill(mouseX + 3, mouseY, mouseX + 7, mouseY + 1, 0xE0FFFFFF);
        gg.fill(mouseX, mouseY - 6, mouseX + 1, mouseY - 2, 0xE0FFFFFF);
        gg.fill(mouseX, mouseY + 3, mouseX + 1, mouseY + 7, 0xE0FFFFFF);
    }

    /** 地图为北朝上：-Z 向上，+X 向右。方位画在顶栏中央（必须在顶栏之后绘制）。 */
    private void renderTopBar(GuiGraphics gg) {
        gg.fill(0, 0, this.width, TOP_BAR_H, 0xC8101410);
        gg.fill(0, TOP_BAR_H - 1, this.width, TOP_BAR_H, PANEL_BORDER);
        gg.drawString(this.font, "洲际打击 · 目标选择", 10, 5, TEXT, false);

        String n = "N ↑";
        gg.drawString(this.font, n, (this.width - this.font.width(n)) / 2, 5, DIM, false);

        String scale = String.format("%.1f 格/px", this.blocksPerPixel);
        gg.drawString(this.font, scale, this.width - 10 - this.font.width(scale), 5, DIM, false);
    }

    /** 坐标输入行：绘制底板与标签；输入框本身由 {@code super.render} 渲染。 */
    private void renderCoordinatePanel(GuiGraphics gg) {
        int rowY = this.coordRowY();
        gg.fill(9, rowY - 13, 203, rowY + 19, PANEL_BG);
        gg.fill(9, rowY - 13, 203, rowY - 12, PANEL_BORDER);
        gg.drawString(this.font, "坐标输入（Y 留空 = 自动地表）", 12, rowY - 11, DIM, false);
    }

    private void renderInfoCard(GuiGraphics gg) {
        int x = 10;
        int w = this.cardW();
        int y = this.height - 10 - INFO_H;
        gg.fill(x - 1, y - 1, x + w + 1, y + INFO_H + 1, PANEL_BORDER);
        gg.fill(x, y, x + w, y + INFO_H, PANEL_BG);

        double dist = Math.hypot(this.pendingX - this.tel.getX(), this.pendingZ - this.tel.getZ());
        double bearing = (Math.toDegrees(Math.atan2(
                this.pendingX - this.tel.getX(), -(this.pendingZ - this.tel.getZ()))) + 360.0D) % 360.0D;
        boolean tooClose = dist < TelLauncherEntity.MIN_LOCK_DISTANCE;
        boolean tooFar = dist > TelLauncherEntity.MAX_STRIKE_RANGE;

        gg.drawString(this.font, String.format("X %.0f   Z %.0f", this.pendingX, this.pendingZ),
                x + 8, y + 7, TEXT, false);
        gg.drawString(this.font, String.format("距离 %.0f / %.0f 格   方位 %.0f°",
                        dist, TelLauncherEntity.MAX_STRIKE_RANGE, bearing),
                x + 8, y + 19, DIM, false);

        int surfaceY = this.surfaceY(this.pendingX, this.pendingZ);
        int bx = Mth.floor(this.pendingX);
        int bz = Mth.floor(this.pendingZ);
        BlockPos pos = new BlockPos(bx,
                Math.max(this.tel.level().getMinBuildHeight(), surfaceY - 1), bz);
        String terrain;
        boolean loaded = this.tel.level().isLoaded(pos);
        if (loaded) {
            BlockState state = this.tel.level().getBlockState(pos);
            String biome = this.tel.level().getBiome(pos).unwrapKey()
                    .map(k -> Component.translatable(
                            "biome." + k.location().getNamespace() + "." + k.location().getPath()).getString())
                    .orElse("未知");
            terrain = biome + " · " + state.getBlock().getName().getString();
        } else {
            terrain = "未加载区域";
        }
        boolean inArea = this.strikeArea().contains(this.pendingX, this.pendingZ);
        if (!loaded && inArea) {
            // 队友已加载：地图上没有地形，但服务端能给出准确地表高度
            terrain = "队友已侦察 · 高度由服务端解算";
        } else if (!loaded) {
            terrain = "未侦察区域 · 高度由服务端解算";
        }
        String yText = this.pendingYOverride != null
                ? String.valueOf(Math.round(this.pendingYOverride))
                : (loaded ? String.valueOf(surfaceY) : "服务端解算");
        String line = "Y " + yText + "  " + terrain;
        int maxW = w - 16;
        if (this.font.width(line) > maxW) {
            line = "Y " + yText + "  " + this.font.plainSubstrByWidth(terrain,
                    maxW - this.font.width("Y " + yText + "  ") - 6) + "…";
        }
        gg.drawString(this.font, line, x + 8, y + 31, 0xFFB8C8B0, false);

        // 超远打击的量化反馈：飞行时间 / 中段拱顶 / 巡航速度，与弹道解算同源
        double flight = IcbmMissileEntity.flightSecondsFor(dist);
        double apogee = IcbmMissileEntity.apogeeFor(dist);
        gg.drawString(this.font, String.format(
                        "飞行 %.0f 秒 · 拱顶 %.0f 格 · 巡航 %.1f 格/t",
                        flight, apogee, IcbmMissileEntity.cruiseFor(dist)),
                x + 8, y + 45, 0xFFB8C8B0, false);

        String warn;
        int warnColor;
        if (this.rejectTicks > 0 && this.rejectReason != null) {
            warn = this.rejectReason;
            warnColor = DANGER;
        } else if (tooClose) {
            warn = "目标过近（最小 " + (int) TelLauncherEntity.MIN_LOCK_DISTANCE + " 格）";
            warnColor = DANGER;
        } else if (tooFar) {
            warn = String.format("超出最大射程 %.0f 格（当前 %.0f 格）",
                    TelLauncherEntity.MAX_STRIKE_RANGE, dist);
            warnColor = DANGER;
        } else if (!loaded && inArea) {
            warn = "侦察覆盖 · " + this.strikeArea().count() + " 名玩家视野";
            warnColor = ACCENT;
        } else if (!loaded) {
            // 不再是拒绝：范围框只决定「地形是否可见」，不决定「能否打击」
            warn = "超远打击 · 目标区块将在飞行中预载";
            warnColor = ACCENT;
        } else {
            warn = String.format("核爆半径 %d 格 · 地形覆盖 %d%%",
                    (int) IcbmMissileEntity.EXPLOSION_RADIUS, this.coveragePct());
            warnColor = DIM;
        }
        gg.drawString(this.font, warn, x + 8, y + 59, warnColor, false);
    }

    /** 底部居中操作提示：信息卡与按钮之间，窄屏空间不足时省略。 */
    private void renderHint(GuiGraphics gg) {
        String help = "左键选点 · 拖拽平移 · 滚轮缩放 · 回车确认 · R 回载具 · 上方可输入坐标";
        int width = this.font.width(help);
        int left = 10 + this.cardW() + 16;
        int right = (this.stacked() ? this.okX() : this.backX()) - 16;
        if (right - left < width) {
            return;             // 空隙放不下就省略，宁可少一行也不要压住卡片/按钮
        }
        int x = left + (right - left - width) / 2;
        gg.drawString(this.font, help, x, this.height - 16, 0xFF7F8F7A, true);
    }

    // ---- 底右按钮（窄屏改为竖排，避免压住信息卡）----

    private boolean stacked() {
        return this.width < 560;
    }

    private int okX() {
        return this.width - 10 - BTN_W;
    }

    private int okY() {
        return this.height - 10 - BTN_H;
    }

    private int backX() {
        return this.stacked() ? this.okX() : this.okX() - 8 - BTN_W;
    }

    private int backY() {
        return this.stacked() ? this.okY() - 4 - BTN_H : this.okY();
    }

    private int cardW() {
        int buttonLeft = this.stacked() ? this.okX() : this.backX();
        return Math.min(INFO_W, buttonLeft - 10 - 12);
    }

    /** 坐标输入行的 y（信息卡上方 26px）。 */
    private int coordRowY() {
        return this.height - 10 - INFO_H - 26;
    }

    private void renderButtons(GuiGraphics gg, int mouseX, int mouseY) {
        int by = this.okY();
        int confirmX = this.okX();
        int centerX = this.backX();
        int centerY = this.backY();

        double dist = Math.hypot(this.pendingX - this.tel.getX(), this.pendingZ - this.tel.getZ());
        boolean tooClose = dist < TelLauncherEntity.MIN_LOCK_DISTANCE;
        // 只有过近 / 越界才置灰：未加载区块现在是合法的超远打击目标
        boolean disabled = !this.strikable(this.pendingX, this.pendingZ);

        // 确认打击
        boolean hoverConfirm = isInside(mouseX, mouseY, confirmX, by, BTN_W, BTN_H);
        gg.fill(confirmX, by, confirmX + BTN_W, by + BTN_H,
                disabled ? 0xFF3A2020 : (hoverConfirm ? 0xFF4F8A3F : 0xFF355E2C));
        gg.fill(confirmX, by, confirmX + BTN_W, by + 1,
                disabled ? 0xFF6A3A30 : ACCENT);
        String confirm = "确认打击";
        gg.drawString(this.font, confirm,
                confirmX + (BTN_W - this.font.width(confirm)) / 2, by + 5,
                disabled ? 0xFF9A6A60 : 0xFFEAFFE4, false);

        // 回到载具
        boolean hoverCenter = isInside(mouseX, mouseY, centerX, centerY, BTN_W, BTN_H);
        gg.fill(centerX, centerY, centerX + BTN_W, centerY + BTN_H,
                hoverCenter ? 0xFF3A4A34 : 0xFF242E20);
        gg.fill(centerX, centerY, centerX + BTN_W, centerY + 1, PANEL_BORDER);
        String center = "回到载具";
        gg.drawString(this.font, center,
                centerX + (BTN_W - this.font.width(center)) / 2, centerY + 5, 0xFFB8C8B0, false);

        String hint = String.format("%.1f 格/像素", this.blocksPerPixel);
        gg.drawString(this.font, hint, confirmX + BTN_W - this.font.width(hint),
                centerY - 11, DIM, false);
    }

    // ---------------------------------------------------------------- 交互

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 1) {
            this.onClose();
            return true;
        }
        // 先让 EditBox / “定位”按钮拿到点击（地图区域没有控件，不会被吞）
        if (super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        int by = this.okY();
        int confirmX = this.okX();
        int centerX = this.backX();
        int centerY = this.backY();
        if (isInside(mouseX, mouseY, confirmX, by, BTN_W, BTN_H)) {
            this.confirm();
            return true;
        }
        if (isInside(mouseX, mouseY, centerX, centerY, BTN_W, BTN_H)) {
            this.centerX = this.tel.getX();
            this.centerZ = this.tel.getZ();
            this.startBuild();
            return true;
        }
        if (this.isInsideMap(mouseX, mouseY)) {
            // 拖动期间只平移旧纹理，不跑预处理；真正移动后再取消任务，松手重建
            this.dragging = true;
            this.dragMoved = false;
            this.dragLastX = mouseX;
            this.dragLastY = mouseY;
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button,
                                double dragX, double dragY) {
        if (this.dragging) {
            double dx = mouseX - this.dragLastX;
            double dy = mouseY - this.dragLastY;
            if (Math.abs(dx) + Math.abs(dy) > 1.0D) {
                if (!this.dragMoved) {
                    this.dragMoved = true;
                    this.buildJob = null;   // 拖动开始，放弃旧任务
                }
                this.centerX -= dx * this.blocksPerPixel;
                this.centerZ -= dy * this.blocksPerPixel;
                // 旧纹理按同样的屏幕位移平移，画面跟手；重建时归零
                this.panX += dx;
                this.panY += dy;
                this.dragLastX = mouseX;
                this.dragLastY = mouseY;
            }
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0 && this.dragging) {
            this.dragging = false;
            if (!this.dragMoved) {
                this.pendingX = this.screenToWorldX(mouseX);
                this.pendingZ = this.screenToWorldY(mouseY);
                // 地图点选 = 自动地表高度；清掉输入框里的自定义 Y
                this.pendingYOverride = null;
                this.xField.setValue(String.valueOf(Math.round(this.pendingX)));
                this.zField.setValue(String.valueOf(Math.round(this.pendingZ)));
                this.yField.setValue("");
            } else {
                this.startBuild();
            }
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (!this.isInsideMap(mouseX, mouseY)) {
            return super.mouseScrolled(mouseX, mouseY, delta);
        }
        double old = this.blocksPerPixel;
        double wx = this.screenToWorldX(mouseX);
        double wz = this.screenToWorldY(mouseY);
        double next = delta > 0 ? old * 0.5D : old * 2.0D;
        this.blocksPerPixel = Mth.clamp(next, MIN_BLOCKS_PER_PIXEL, MAX_BLOCKS_PER_PIXEL);
        // 保持鼠标下的世界点不动
        this.centerX = wx - (mouseX - this.mapW * 0.5D) * this.blocksPerPixel;
        this.centerZ = wz - (mouseY - this.mapH * 0.5D) * this.blocksPerPixel;
        this.startBuild();
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // 焦点在输入框时，键盘事件先给 EditBox：否则输入 B/R/回车会触发地图快捷键
        if (this.getFocused() instanceof EditBox) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                this.applyCoordinateInput();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                this.setFocused(null);
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            this.confirm();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_R) {
            this.centerX = this.tel.getX();
            this.centerZ = this.tel.getZ();
            this.startBuild();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_B) {
            this.onClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private void confirm() {
        double dist = Math.hypot(this.pendingX - this.tel.getX(), this.pendingZ - this.tel.getZ());
        if (dist < TelLauncherEntity.MIN_LOCK_DISTANCE) {
            this.reject("目标过近（最小 " + (int) TelLauncherEntity.MIN_LOCK_DISTANCE + " 格）");
            return;
        }
        if (dist > TelLauncherEntity.MAX_STRIKE_RANGE) {
            this.reject(String.format("超出最大射程 %.0f 格（当前 %.0f 格）",
                    TelLauncherEntity.MAX_STRIKE_RANGE, dist));
            return;
        }
        if (this.pendingYOverride != null) {
            // 玩家给了精确高度：直接按该点锁定（服务端仍会做世界高度校验）
            IcbmClient.sendLock(this.tel, this.pendingX, this.pendingYOverride, this.pendingZ);
        } else if (this.locallyLoaded(this.pendingX, this.pendingZ)) {
            // 本地有高度图：直接算好 Y 发过去（少一次服务端查表）
            IcbmClient.sendLock(this.tel, this.pendingX,
                    this.surfaceY(this.pendingX, this.pendingZ) + 1.0D, this.pendingZ);
        } else {
            // 未加载 / 超远目标：只上报 XZ，由服务端生成基准高度解算 Y。
            // 服务端不再因「区块未加载」拒绝，落点票据会在飞行途中把区块备好。
            IcbmClient.sendLockAtSurface(this.tel, this.pendingX, this.pendingZ);
        }
        this.onClose();
    }

    /**
     * 应用输入框坐标：与地图点选共用同一套「最小 / 最大射程」校验。
     * Y 留空 = 保持自动地表解算；给了 Y 就用精确高度。
     */
    private void applyCoordinateInput() {
        Double x = parseCoord(this.xField.getValue());
        Double z = parseCoord(this.zField.getValue());
        Double y = parseCoord(this.yField.getValue());
        if (x == null || z == null) {
            this.reject("坐标格式错误：X / Z 必填");
            return;
        }
        double dist = Math.hypot(x - this.tel.getX(), z - this.tel.getZ());
        if (dist < TelLauncherEntity.MIN_LOCK_DISTANCE) {
            this.reject("目标过近（最小 " + (int) TelLauncherEntity.MIN_LOCK_DISTANCE + " 格）");
            return;
        }
        if (dist > TelLauncherEntity.MAX_STRIKE_RANGE) {
            this.reject(String.format("超出最大射程 %.0f 格（当前 %.0f 格）",
                    TelLauncherEntity.MAX_STRIKE_RANGE, dist));
            return;
        }
        if (y != null && (y < this.tel.level().getMinBuildHeight() || y > 4096.0D)) {
            this.reject("Y 超出世界高度范围");
            return;
        }
        this.pendingX = x;
        this.pendingZ = z;
        this.pendingYOverride = y;
        this.xField.setValue(String.valueOf(Math.round(x)));
        this.zField.setValue(String.valueOf(Math.round(z)));
        // 视野跟到新落点（与 init 的取景比例一致）
        this.centerX = x;
        this.centerZ = z;
        this.panX = 0.0D;
        this.panY = 0.0D;
        this.blocksPerPixel = clampPow2(dist / (this.mapW * 0.26D),
                MIN_BLOCKS_PER_PIXEL, MAX_BLOCKS_PER_PIXEL);
        this.startBuild();
        this.setFocused(null);
    }

    private static Double parseCoord(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            double v = Double.parseDouble(raw.trim());
            return Double.isFinite(v) ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 记录一次被拒绝的原因（信息卡底部红字显示 3 秒）。 */
    private void reject(String reason) {
        this.rejectReason = reason;
        this.rejectTicks = 60;
    }

    @Override
    public void onClose() {
        if (this.texture != null) {
            this.minecraft.getTextureManager().release(TEX);
            this.texture = null;
            this.image = null;
        }
        super.onClose();
    }

    @Override
    public void tick() {
        super.tick();
        if (this.rejectTicks > 0) {
            this.rejectTicks--;
            if (this.rejectTicks == 0) {
                this.rejectReason = null;
            }
        }
    }

    @Override
    public boolean isPauseScreen() {
        // 不暂停：多人里选点期间世界继续走；单人里输入已归零，车不会乱跑
        return false;
    }

    // ---------------------------------------------------------------- 坐标换算

    private boolean isInsideMap(double mx, double my) {
        return mx >= 0 && mx < this.mapW && my >= 0 && my < this.mapH;
    }

    private static boolean isInside(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private int worldToScreenX(double x) {
        return this.mapW / 2 + (int) Math.round((x - this.centerX) / this.blocksPerPixel);
    }

    private int worldToScreenY(double z) {
        return this.mapH / 2 + (int) Math.round((z - this.centerZ) / this.blocksPerPixel);
    }

    private double screenToWorldX(double sx) {
        return this.centerX + (sx - this.mapW * 0.5D) * this.blocksPerPixel;
    }

    private double screenToWorldY(double sy) {
        return this.centerZ + (sy - this.mapH * 0.5D) * this.blocksPerPixel;
    }

    private int surfaceY(double x, double z) {
        Level level = this.tel.level();
        int bx = Mth.floor(x);
        int bz = Mth.floor(z);
        BlockPos probe = new BlockPos(bx, level.getMinBuildHeight(), bz);
        if (!level.isLoaded(probe)) {
            return Mth.floor(this.tel.getY());
        }
        return level.getHeight(Heightmap.Types.WORLD_SURFACE, bx, bz);
    }

    // ---------------------------------------------------------------- 绘制工具

    private void drawLabel(GuiGraphics gg, String text, int x, int y, int color) {
        gg.fill(x - 2, y - 1, x + this.font.width(text) + 2, y + 9, 0xA0101410);
        gg.drawString(this.font, text, x, y, color, false);
    }

    private static void drawMarker(GuiGraphics gg, int x, int y, int color, int half) {
        gg.fill(x - half - 1, y - half - 1, x + half + 2, y + half + 2, 0xC0000000);
        gg.fill(x - half, y - half, x + half + 1, y + half + 1, color);
    }

    /** 目标十字准星：四段外撇短线 + 中心点，比实心方块更不挡地形。 */
    private static void drawReticle(GuiGraphics gg, int x, int y, int color) {
        int gap = 3;
        int len = 7;
        gg.fill(x - gap - len, y, x - gap, y + 1, color);
        gg.fill(x + gap + 1, y, x + gap + len + 1, y + 1, color);
        gg.fill(x, y - gap - len, x + 1, y - gap, color);
        gg.fill(x, y + gap + 1, x + 1, y + gap + len + 1, color);
        gg.fill(x - 1, y - 1, x + 2, y + 2, color);
    }

    private static void drawCircle(GuiGraphics gg, int cx, int cy, double r, int color) {
        int prevX = Integer.MIN_VALUE;
        int prevY = Integer.MIN_VALUE;
        int steps = Math.max(24, (int) (r * 1.6D));
        for (int i = 0; i <= steps; i++) {
            double a = Math.PI * 2.0D * i / steps;
            int px = cx + (int) Math.round(Math.cos(a) * r);
            int py = cy + (int) Math.round(Math.sin(a) * r);
            if (prevX != Integer.MIN_VALUE) {
                drawLine(gg, prevX, prevY, px, py, color);
            }
            prevX = px;
            prevY = py;
        }
    }

    /** 虚线圆：每 24° 画一段 12° 的弧，用来表达「限制区」而不抢地形。 */
    private static void drawDashedCircle(GuiGraphics gg, int cx, int cy, double r, int color) {
        int segments = 30;
        for (int i = 0; i < segments; i += 2) {
            double a0 = Math.PI * 2.0D * i / segments;
            double a1 = Math.PI * 2.0D * (i + 1) / segments;
            drawLine(gg,
                    cx + (int) Math.round(Math.cos(a0) * r),
                    cy + (int) Math.round(Math.sin(a0) * r),
                    cx + (int) Math.round(Math.cos(a1) * r),
                    cy + (int) Math.round(Math.sin(a1) * r), color);
        }
    }

    /** 整数 Bresenham 线段（地图连线 / 圆环）。 */
    private static void drawLine(GuiGraphics gg, int x0, int y0, int x1, int y1, int color) {
        int dx = Math.abs(x1 - x0);
        int dy = Math.abs(y1 - y0);
        int sx = x0 < x1 ? 1 : -1;
        int sy = y0 < y1 ? 1 : -1;
        int err = dx - dy;
        int guard = 0;
        while (guard++ < 4096) {
            gg.fill(x0, y0, x0 + 1, y0 + 1, color);
            if (x0 == x1 && y0 == y1) {
                break;
            }
            int e2 = err * 2;
            if (e2 > -dy) {
                err -= dy;
                x0 += sx;
            }
            if (e2 < dx) {
                err += dx;
                y0 += sy;
            }
        }
    }

    /** 虚线：按主方向每 9px 画 5px，标识「载具 → 目标」而不是实线遮挡。 */
    private static void dashedLine(GuiGraphics gg, int x0, int y0, int x1, int y1, int color) {
        double len = Math.hypot(x1 - x0, y1 - y0);
        if (len < 1.0D) {
            return;
        }
        int steps = (int) (len / 9.0D);
        for (int i = 0; i <= steps; i++) {
            double t0 = (i * 9.0D) / len;
            double t1 = Math.min(1.0D, (i * 9.0D + 5.0D) / len);
            drawLine(gg,
                    (int) Math.round(x0 + (x1 - x0) * t0),
                    (int) Math.round(y0 + (y1 - y0) * t0),
                    (int) Math.round(x0 + (x1 - x0) * t1),
                    (int) Math.round(y0 + (y1 - y0) * t1), color);
        }
    }

    /** 分帧地图重建参数快照（阶段 0 采样 / 阶段 1 着色）。 */
    private static final class BuildJob {
        int n;
        int m;
        int row;
        int phase;
        double blocksPerPixel;
        double texelBlocks;
        double originX;
        double originZ;
        int[] heights;
        int[] colors;
    }

    private static double clampPow2(double value, double min, double max) {
        if (value <= 0.0D) {
            return min;
        }
        double p = Math.pow(2.0D, Math.round(Math.log(value) / Math.log(2.0D)));
        return Mth.clamp(p, min, max);
    }
}
