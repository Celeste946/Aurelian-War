package chinese.steel.com.client.hud;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.client.texture.IcbmGlState;
import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.AircraftMissileEntity;
import chinese.steel.com.entity.IcbmMissileEntity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.TelLauncherEntity;
import chinese.steel.com.entity.Type1130Entity;
import chinese.steel.com.client.fx.IcbmShaderCompat;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * J-20 座舱小地图（左上角）：地形底图 + 高精度目标点。
 *
 * <p>⛔ <b>2026-11-14 起已下线</b>：J-20 / F-14 的态势显示改由
 * {@link RadarHud}（左下扇形雷达 PPI）与 {@link RwrHud}（右上 RWR 表盘）承担，
 * 与 chinese-steel 扩展包的 {@code F16bRadar} / {@code F16bRwr} 对齐。
 * 本类与 {@link J20MinimapShaders} 保留在仓库中不删（含地形分帧采样与圆盘着色器，
 * 是一套完整可复用的能力）。恢复需要三处接线：
 * {@code IcbmClient.init()} 里的 {@code J20MinimapShaders.register()}、
 * {@code J20ControlHandler.onStartTick} 里的 {@code J20Minimap.tick(mc)}、
 * {@code AircraftHud.renderFighter} 里的 {@code J20Minimap.render(...)}。
 *
 * <h2>与 Xaero 小地图的差别</h2>
 * Xaero 是玩家向的探索地图（缓存方块、路径点）；这里只服务<b>座舱态势</b>：
 * 底图只画「当前加载区块」的地表色 + 高度差阴影，**不做持久化缓存**，
 * 但目标点是每帧实时投影的 —— 敌人一进入范围，小地图上就是它这一刻的位置。
 *
 * <h2>底图为什么分帧重建</h2>
 * 100×100 texel 每个都要做 {@code isLoaded + getHeight + getMapColor}，
 * 一次约 1.5 万次方块查询，单帧做完会掉帧。这里沿用
 * {@link chinese.steel.com.client.gui.IcbmTargetScreen} 的「分帧任务」做法：
 * 每 tick 最多 1.2ms，采样完再整体上传纹理；重建期间继续显示旧图，不闪。
 * 触发条件：载具移动超过 {@link #REBUILD_MOVE} 格，或距上次重建超过
 * {@link #REBUILD_TICKS} tick。
 *
 * <h2>目标点</h2>
 * 每帧遍历渲染实体：<b>敌机 / 防空 / 导弹 = 统一红色实心圆</b>；
 * <b>原版生物 = 原版刷怪蛋物品图标</b>（{@code SpawnEggItem.byId}，不占用红色）；
 * 杂项实体不画。全部按世界坐标直接投影，<b>不经过服务端</b>，刷新率即帧率。
 */
public final class J20Minimap {

    /** 纹理分辨率 = 屏幕尺寸（1 texel = 1 px，避免缩放糊掉）。 */
    private static final int SIZE = 100;
    /** 半宽（格）：地图覆盖 ±RANGE，即 320 格见方。 */
    private static final double RANGE = 160.0D;
    /** 重建触发：中心移动超过该距离（格）。 */
    private static final double REBUILD_MOVE = RANGE * 0.15D;
    /** 重建触发：最长间隔（tick）。 */
    private static final int REBUILD_TICKS = 20;
    /** 每 tick 采样预算（纳秒）。 */
    private static final long BUDGET_NS = 3_000_000L;

    private static final ResourceLocation TEX = IcbmMod.id("textures/gui/j20_minimap");
    /** 本机图标（128² 美术纹理，机头朝上，HUD 按航向旋转）。 */
    private static final ResourceLocation OWNSHIP = IcbmMod.id("textures/gui/j20_ownship.png");

    private static final int UNLOADED_A = 0xFF141B29;
    private static final int UNLOADED_B = 0xFF181F2E;
    /** 外环颜色（比目标点暗，不抢读数）。 */
    private static final int FRAME_RING = 0xC0558A55;
    /** 四方位刻线。 */
    private static final int FRAME_TICK = 0x9070C070;

    /** 敌机 / 防空 / 导弹：统一的红色实心圆（原版生物不占红色）。 */
    private static final int THREAT_RED = 0xFFFF3B30;
    /** 原版生物图标边长（px），由刷怪蛋物品图标缩放而来。 */
    private static final int MOB_ICON_PX = 10;
    /** BlockState → MapColor（ARGB）：同色方块只解析一次，减少每 texel 的方块状态查询。 */
    private static final java.util.IdentityHashMap<BlockState, Integer> MAP_COLORS =
            new java.util.IdentityHashMap<>();

    // ---- 采样任务 ----
    private static Level cachedLevel;
    private static NativeImage image;
    private static DynamicTexture texture;
    private static int[] heights;
    private static int[] colors;
    private static int row;
    private static int phase;
    private static double buildCenterX;
    private static double buildCenterZ;
    private static double texelBlocks = 1.0D;
    private static boolean building;
    private static int sinceBuild;
    private static boolean dirty;

    /** 最近一次重建的中心（渲染时用它把世界坐标换算成像素）。 */
    private static double centerX;
    private static double centerZ;

    private J20Minimap() {
    }

    // ---------------------------------------------------------------- 采样

    /** 客户端每 tick 调用（仅本地驾驶 J-20 时需要；其它情况自动跳过）。 */
    public static void tick(Minecraft mc) {
        if (mc.level == null || mc.player == null) {
            return;
        }
        if (mc.level != cachedLevel) {
            reset(mc.level);
        }
        if (!(mc.player.getVehicle() instanceof J20Entity jet)
                || jet.getControllingPassenger() != mc.player) {
            return;
        }
        if (image == null) {
            return;
        }

        if (!building && shouldRebuild(jet)) {
            startBuild(jet);
        }
        if (building) {
            processBuild(mc.level);
        }
        sinceBuild++;
    }

    private static boolean shouldRebuild(J20Entity jet) {
        double dx = jet.getX() - buildCenterX;
        double dz = jet.getZ() - buildCenterZ;
        return sinceBuild >= REBUILD_TICKS
                || Math.hypot(dx, dz) > REBUILD_MOVE
                || (dirty && !building);
    }

    private static void startBuild(J20Entity jet) {
        buildCenterX = jet.getX();
        buildCenterZ = jet.getZ();
        texelBlocks = RANGE * 2.0D / SIZE;
        heights = new int[SIZE * SIZE];
        colors = new int[SIZE * SIZE];
        row = 0;
        phase = 0;
        building = true;
        sinceBuild = 0;
        dirty = false;
    }

    private static void processBuild(Level level) {
        int minY = level.getMinBuildHeight();
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
        long deadline = System.nanoTime() + BUDGET_NS;
        while (building && System.nanoTime() < deadline) {
            if (phase == 0) {
                if (row >= SIZE) {
                    phase = 1;
                    row = 0;
                    continue;
                }
                int pz = rowOrder(row);
                double wz = buildCenterZ - RANGE + (pz + 0.5D) * texelBlocks;
                int wzi = Mth.floor(wz);
                for (int px = 0; px < SIZE; px++) {
                    double wx = buildCenterX - RANGE + (px + 0.5D) * texelBlocks;
                    int wxi = Mth.floor(wx);
                    int idx = pz * SIZE + px;
                    probe.set(wxi, minY, wzi);
                    if (!level.isLoaded(probe)) {
                        heights[idx] = minY;
                        colors[idx] = (((wxi >> 4) + (wzi >> 4)) & 1) == 0
                                ? UNLOADED_A : UNLOADED_B;
                        continue;
                    }
                    int h = level.getHeight(Heightmap.Types.WORLD_SURFACE, wxi, wzi);
                    heights[idx] = h;
                    if (h - 1 >= minY) {
                        probe.set(wxi, h - 1, wzi);
                        BlockState state = level.getBlockState(probe);
                        Integer cached = MAP_COLORS.get(state);
                        int col;
                        if (cached != null) {
                            col = cached;
                        } else {
                            int raw = state.getMapColor(level, probe).col;
                            col = raw == 0 ? 0xFF20242C : (raw | 0xFF000000);
                            MAP_COLORS.put(state, col);
                        }
                        colors[idx] = col;
                    } else {
                        colors[idx] = UNLOADED_A;
                    }
                }
                row++;
            } else {
                if (row >= SIZE) {
                    finishBuild();
                    return;
                }
                int pz = rowOrder(row);
                // 缩放归一化：每 texel 覆盖的方块越多，高度差着色越淡，
                // 否则远距离地图会变成一片高对比噪点
                float norm = (float) (1.0D / Math.sqrt(Math.max(1.0D, texelBlocks)));
                for (int px = 0; px < SIZE; px++) {
                    int idx = pz * SIZE + px;
                    int h = heights[idx];
                    int hw = heights[pz * SIZE + Math.max(0, px - 1)];
                    int hn = heights[Math.max(0, pz - 1) * SIZE + px];
                    // shade() 已返回 ABGR 打包值（NativeImage.Format.RGBA 是 little-endian ABGR）
                    image.setPixelRGBA(px, pz, shade(colors[idx], h, hw, hn, norm));
                }
                row++;
                // 渐进上传：中心行优先（rowOrder），每 20 行把已完成部分先推上屏，
                // 不必等整张 100×100 构建完才看到新地形。
                if (row % 20 == 0 && texture != null) {
                    texture.upload();
                    IcbmGlState.resetUnpackState();
                }
            }
        }
    }

    private static void finishBuild() {
        building = false;
        centerX = buildCenterX;
        centerZ = buildCenterZ;
        if (texture != null) {
            texture.upload();
            // 必须复位解包状态，否则后续实体纹理会被撕成条纹
            IcbmGlState.resetUnpackState();
        }
    }

    /**
     * 圆盘 alpha 遮罩（贴图层，兼容路径靠它出圆）。
     *
     * <p>边缘留 3% 半径做线性过渡：原版 {@code blit} 没有 SDF，这里是唯一的抗锯齿手段。
     * 走自研着色器时片元还会再算一次遮罩，两者半径一致，叠加不会出现双层边。
     */
    private static int circleMasked(int argb, int px, int pz) {
        double dx = px - (SIZE - 1) * 0.5D;
        double dy = pz - (SIZE - 1) * 0.5D;
        double r = Math.hypot(dx, dy) / (SIZE * 0.5D);
        int alpha;
        if (r >= 1.0D) {
            alpha = 0;
        } else if (r > 0.97D) {
            alpha = (int) (255.0D * (1.0D - (r - 0.97D) / 0.03D));
        } else {
            alpha = 255;
        }
        return (alpha << 24) | (argb & 0x00FFFFFF);
    }

    /**
     * 逻辑 ARGB（{@code 0xAARRGGBB}）→ {@link NativeImage} 写入格式 ABGR（{@code 0xAABBGGRR}）。
     *
     * <p><b>2026-11-06 红色地形根因</b>：{@code NativeImage.Format.RGBA} 在 little-endian
     * 下按 {@code A,B,G,R} 打包（Yarn 文档："RGBA ... so it's ABGR from the biggest to the
     * smallest bits"）。旧代码把 {@code 0xAARRGGBB} 直接喂给 {@code setPixelRGBA}，
     * 结果 R/B 互换：蓝色水面 {@code 0x3F76E4} 显示成橙红 {@code 0xE4763F}，
     * 深蓝灰未加载底色 {@code 0x141B29} 变成棕红 {@code 0x291B14}。
     */
    private static int toAbgr(int argb) {
        return (argb & 0xFF000000)
                | ((argb & 0xFF) << 16)
                | (argb & 0x0000FF00)
                | ((argb >>> 16) & 0xFF);
    }

    /** 高度差着色（与 {@code IcbmTargetScreen#shade} 同一公式），返回 ABGR 写入格式。 */
    private static int shade(int argb, int h, int hw, int hn, float norm) {
        float s = 1.0F
                + Mth.clamp((hw - h) * 0.045F * norm, -0.30F, 0.34F)
                + Mth.clamp((hn - h) * 0.045F * norm, -0.22F, 0.26F);
        s = Mth.clamp(s, 0.55F, 1.45F);
        int r = Math.min(255, (int) (((argb >> 16) & 0xFF) * s));
        int g = Math.min(255, (int) (((argb >> 8) & 0xFF) * s));
        int b = Math.min(255, (int) ((argb & 0xFF) * s));
        return toAbgr(0xFF000000 | (r << 16) | (g << 8) | b);
    }

    /** 换世界 / 退出存档：释放旧纹理并重建画布。 */
    private static void reset(Level level) {
        if (texture != null) {
            Minecraft.getInstance().getTextureManager().release(TEX);
            texture = null;
        }
        cachedLevel = level;
        image = new NativeImage(NativeImage.Format.RGBA, SIZE, SIZE, false);
        // 首次采样完成前先铺一层「无数据」底色：否则会blit出一块全透明黑，
        // 在亮天空背景上像一个洞。
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                image.setPixelRGBA(x, y, toAbgr(UNLOADED_A));
            }
        }
        texture = new DynamicTexture(image);
        texture.setFilter(false, false);   // 地形图用最近邻：像素块边界更清晰
        Minecraft.getInstance().getTextureManager().register(TEX, texture);
        building = false;
        sinceBuild = REBUILD_TICKS;
        dirty = true;
        centerX = 0.0D;
        centerZ = 0.0D;
    }

    // ---------------------------------------------------------------- 渲染

    /** 左上角画小地图 + 目标点；{@code scale} 跟随 HUD 第一人称/第三人称。 */
    public static void render(GuiGraphics gg, Minecraft mc, J20Entity jet, int x, int y,
                              float partialTicks) {
        if (image == null || texture == null || mc.level == null || mc.player == null) {
            return;
        }

        // 原版物品图标走 MC 的 renderItem 管线，统一延后到所有 HUD 绘制结束后，
        // 避免改写 GL 状态影响后续 gg.fill / 文字。
        List<MobBlip> mobBlips = new ArrayList<>();

        double r = SIZE * 0.5D;
        double ccx = x + r;
        double ccy = y + r;

        // ---- 底图：自研着色器（圆盘遮罩 + 扫掠 + 距离环）或原版 blit 兜底 ----
        ShaderInstance shader = J20MinimapShaders.minimapShader();
        if (shader != null && !IcbmShaderCompat.useCompatPath()) {
            drawShaded(gg, x, y, shader);
        } else {
            // 兼容路径：贴图本身已按圆盘写好 alpha（见 circleMasked），
            // 所以原版 blit 出来同样是圆的，只是没有扫掠带。
            gg.blit(TEX, x, y, SIZE, SIZE, 0.0F, 0.0F, SIZE, SIZE, SIZE, SIZE);
        }

        // ---- 外环 + 四方位刻线（Java 侧画，两条路径一致）----
        HudGfx.circle(gg, ccx, ccy, r - 0.5D, FRAME_RING);
        for (int k = 0; k < 4; k++) {
            double a = k * Math.PI * 0.5D;
            double nxp = Math.cos(a);
            double nyp = Math.sin(a);
            HudGfx.line(gg, ccx + nxp * (r + 1.0D), ccy + nyp * (r + 1.0D),
                    ccx + nxp * (r + 5.0D), ccy + nyp * (r + 5.0D), FRAME_TICK);
        }

        // 底图以「上次重建的中心」为原点，自机并不总在正中央：
        // 必须按 (jet − center) 投影，否则飞出去 40 格后三角还钉在中心，
        // 和旁边的目标点差出 12 像素（地图看起来比实际慢半拍）。
        double scale = RANGE * 2.0D / SIZE;
        double selfX = ccx + (Mth.lerp(partialTicks, jet.xo, jet.getX()) - centerX) / scale;
        double selfY = ccy + (Mth.lerp(partialTicks, jet.zo, jet.getZ()) - centerZ) / scale;
        Vec3 fwd = headingXZ(jet, partialTicks);
        drawOwnship(gg, selfX, selfY, fwd.x, fwd.z);

        // ---- 目标点：全部裁剪到圆盘内 ----
        int nearestAir = Integer.MAX_VALUE;
        // 只留 2px 余量：圆盘可见范围是 ±160 格（50px），若按 -3px 裁会把 150~160 格
        // 这一段「看得见地形却点不出目标」，白白丢了一整圈交战距离。
        double maxR = r - 2.0D;
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (e == jet || e.isRemoved() || !e.isAlive() || e.getVehicle() == jet) {
                continue;
            }
            // 空中目标一律交给雷达接触绘制：小地图是雷达显示器，本地实体扫描会让
            // 隐身完全失效（客户端总能"看见"机身，只是看不见雷达回波）。
            if (e instanceof AbstractAircraftEntity || e instanceof J20Entity) {
                continue;
            }
            double dx = e.getX() - centerX;
            double dz = e.getZ() - centerZ;
            if (Math.abs(dx) > RANGE || Math.abs(dz) > RANGE) {
                continue;
            }
            double px = ccx + dx / scale;
            double py = ccy + dz / scale;
            if (Math.hypot(px - ccx, py - ccy) > maxR) {
                continue;   // 圆盘外的目标不画：否则会压在座舱其他 HUD 上
            }
            int ix = (int) Math.round(px);
            int iy = (int) Math.round(py);
            if (isThreat(e)) {
                drawFilledCircle(gg, ix, iy, 3, THREAT_RED);
            } else if (e instanceof LivingEntity && !(e instanceof Player)) {
                mobBlips.add(new MobBlip(e, ix, iy));
            }
        }

        // ---- 雷达接触（服务端判定后的目标）：稳定度低的会在边缘闪烁 ----
        int tick = mc.player.tickCount;
        for (chinese.steel.com.client.track.RadarContactStore.Contact c
                : chinese.steel.com.client.track.RadarContactStore.all()) {
            double dx = c.x() - centerX;
            double dz = c.z() - centerZ;
            if (Math.abs(dx) > RANGE || Math.abs(dz) > RANGE) {
                continue;
            }
            double px = ccx + dx / scale;
            double py = ccy + dz / scale;
            if (Math.hypot(px - ccx, py - ccy) > maxR) {
                continue;
            }
            // 稳定度 <45 视为「临界接触」：2Hz 闪烁，和现实里断续的回波一致
            if (c.stability() < 45 && (tick / 5) % 2 == 0) {
                continue;
            }
            // 低可探测目标（B-2）用空心 + 暖色：只有轮廓、没有实心回波，
            // 和「强反射的直升机方框」「常规战斗机实心菱形」在屏幕上一眼可分。
            drawFilledCircle(gg, (int) Math.round(px), (int) Math.round(py), 3, THREAT_RED);
            nearestAir = Math.min(nearestAir, c.distance());
        }

        // ---- 读数：北向在盘内顶部，量程与目标距离在盘下 ----
        HudGfx.textCentered(gg, mc, "N", (int) Math.round(ccx), y + 3, HudGfx.GREEN_SOFT);
        // 量程前面挂频段标识：CM = 厘米波（火控），M = 米波（反隐身）
        String band = jet.radarBand() == chinese.steel.com.radar.RadarBand.METER ? "M" : "CM";
        String rng = band + " " + (int) RANGE + "m";
        HudGfx.textRight(gg, mc, rng, (int) Math.round(ccx + r - 4), y + SIZE + 1,
                HudGfx.GREEN_DIM);
        if (nearestAir != Integer.MAX_VALUE) {
            HudGfx.text(gg, mc, "TGT " + nearestAir + "m", (int) Math.round(ccx - r + 4),
                    y + SIZE + 1, HudGfx.DANGER);
        } else {
            HudGfx.text(gg, mc, "NO TGT", (int) Math.round(ccx - r + 4), y + SIZE + 1,
                    HudGfx.GREEN_DIM);
        }

        // ---- 原版生物图标最后绘制 ----
        for (MobBlip m : mobBlips) {
            drawMobIcon(gg, m.entity(), m.x(), m.y());
        }
    }

    /** 待绘制的原版生物图标。 */
    private record MobBlip(Entity entity, int x, int y) {
    }

    /**
     * 用自研核心着色器画一次小地图四边形。
     *
     * <p>GUI 空间的顶点已经是「屏幕像素坐标」（PoseStack 里只有 HUD 的平移），
     * 所以这里直接把 {@code pose.last().pose()} 烘进顶点，配合 GUI 的正交投影，
     * 不需要额外的矩阵设置；{@code GameTime} 由 {@code RenderSystem} 每帧自动上传，
     * 扫掠带就是靠它转的。
     */
    private static void drawShaded(GuiGraphics gg, int x, int y, ShaderInstance shader) {
        RenderSystem.setShader(() -> shader);
        RenderSystem.setShaderTexture(0, TEX);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        Matrix4f m = gg.pose().last().pose();
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR_TEX);
        bb.vertex(m, x, y + SIZE, 0.0F).color(255, 255, 255, 255).uv(0.0F, 1.0F).endVertex();
        bb.vertex(m, x + SIZE, y + SIZE, 0.0F).color(255, 255, 255, 255).uv(1.0F, 1.0F).endVertex();
        bb.vertex(m, x + SIZE, y, 0.0F).color(255, 255, 255, 255).uv(1.0F, 0.0F).endVertex();
        bb.vertex(m, x, y, 0.0F).color(255, 255, 255, 255).uv(0.0F, 0.0F).endVertex();
        BufferUploader.drawWithShader(bb.end());
        IcbmGlState.resetUnpackState();
    }

    /**
     * 机头在地面上的投影方向（单位向量）。
     *
     * <p>用渲染同一份插值四元数，而不是 {@code bodyForwardVector()}：J-20 是独立实体
     * （不继承 {@code AbstractAircraftEntity}），姿态只存在四元数里。接近垂直爬升时
     * 水平分量趋零，三角会缩成一点，这里回退成航向角，保证箭头永远可读。
     */
    private static Vec3 headingXZ(J20Entity jet, float partialTicks) {
        Vector3f nose = jet.orientationAt(partialTicks, new Quaternionf())
                .transform(new Vector3f(0.0F, 0.0F, -1.0F));
        double len = Math.hypot(nose.x, nose.z);
        if (len > 0.05D) {
            return new Vec3(nose.x / len, 0.0D, nose.z / len);
        }
        double yawRad = Math.toRadians(jet.getYRot());
        return new Vec3(-Math.sin(yawRad), 0.0D, Math.cos(yawRad));
    }

    /** 只有敌机 / 防空 / 导弹算威胁目标，统一画成红色实心圆。 */
    private static boolean isThreat(Entity e) {
        return e instanceof IcbmMissileEntity || e instanceof AircraftMissileEntity
                || e instanceof TelLauncherEntity || e instanceof Type1130Entity
                || e instanceof AbstractAircraftEntity || e instanceof J20Entity;
    }

    /** 实心圆：逐扫描线填充，比逐像素 put 更省调用（半径 ≤4px）。 */
    private static void drawFilledCircle(GuiGraphics gg, int cx, int cy, int r, int color) {
        for (int dy = -r; dy <= r; dy++) {
            int dx = (int) Math.floor(Math.sqrt(Math.max(0, r * r - dy * dy)));
            gg.fill(cx - dx, cy + dy, cx + dx + 1, cy + dy + 1, color);
        }
    }

    /**
     * 原版生物图标：{@link SpawnEggItem#byId} 给出每种生物对应的原版刷怪蛋物品，
     * 用 {@link GuiGraphics#renderItem} 画其原版图标（无需自制美术资源）。
     * 无对应刷怪蛋的实体退化为灰色小点，不用红色，避免与威胁目标混淆。
     */
    private static void drawMobIcon(GuiGraphics gg, Entity e, int cx, int cy) {
        SpawnEggItem egg = SpawnEggItem.byId(e.getType());
        if (egg == null) {
            gg.fill(cx - 1, cy - 1, cx + 2, cy + 2, 0xFF9AA89A);
            return;
        }
        gg.pose().pushPose();
        gg.pose().translate(cx - MOB_ICON_PX * 0.5F, cy - MOB_ICON_PX * 0.5F, 0.0F);
        float k = MOB_ICON_PX / 16.0F;
        gg.pose().scale(k, k, 1.0F);
        gg.renderItem(new ItemStack(egg), 0, 0);
        gg.pose().popPose();
    }


    /**
     * <b>本机美术图标</b>（2026-11-06）：取代旧的线框三角形。
     *
     * <p>贴图机头朝上（0,-1），屏幕 +x 右、+z 下。绕 Z 轴顺时针旋转 θ 后
     * (0,-1) → (sinθ, -cosθ)，令其等于归一化机头 (fx, fz) 得
     * θ = atan2(fx, -fz)。这样图标始终指向机头。
     */
    private static void drawOwnship(GuiGraphics gg, double cx, double cy,
                                    double fx, double fz) {
        double len = Math.hypot(fx, fz);
        if (len < 1.0E-4D) {
            return;
        }
        float deg = (float) Math.toDegrees(Math.atan2(fx / len, -fz / len));
        int half = 10;
        gg.pose().pushPose();
        gg.pose().rotateAround(Axis.ZP.rotationDegrees(deg),
                (float) cx, (float) cy, 0.0F);
        gg.blit(OWNSHIP,
                (int) Math.round(cx - half), (int) Math.round(cy - half),
                half * 2, half * 2,
                0.0F, 0.0F, 128, 128, 128, 128);
        gg.pose().popPose();
    }


    /** 中心优先行序：50,49,51,48,52,...,99,0 —— 让座舱正下方的地形最先显示。 */
    private static int rowOrder(int k) {
        int mid = SIZE / 2;
        return (k & 1) == 0 ? mid + k / 2 : mid - k / 2 - 1;
    }

}
