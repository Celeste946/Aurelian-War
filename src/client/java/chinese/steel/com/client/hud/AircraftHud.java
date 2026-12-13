package chinese.steel.com.client.hud;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.client.seek.MissileSeek;
import chinese.steel.com.client.sound.AircraftAlertSound;
import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.entity.Mh60Entity;
import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.F22Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.JetCockpit;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * 航空器 HUD，版式参照《卓越前线 / SuperbWarfare》的 {@code HelicopterHud} / {@code AircraftHud}。
 *
 * 与旧版（左下角面板）的差别
 * 旧版是「载具状态卡」（标题 + 进度条 + 提示），适合发射车这种地面装备。飞行器需要的是抬头显示：视线不离准星就能读姿态与速度。参考实现的元素是：
 * - 顶部罗盘带：随航向滚动，整 90° 显示方位字母 S/W/N/E（MC 的 yaw 0 = 南）；
 * - 俯仰梯：每 10° 一条横线，随俯仰上下滑动、随滚转整体旋转，负角虚线；
 * - 滚转弧 + 指针：准星上方的 ±70° 弧，指针指向当前坡度；
 * - 功率/总距条：直升机是旋翼转速，轰炸机是油门；
 * - 速度 / 高度框、垂直速度标尺：贴着准星两侧，单位跟在数字后；
 * - 投影准星：AH-64 是机炮指向的落点、B-2 是投弹预测落点，第三人称下按相机基向量把世界坐标投到屏幕，而不是画死在屏幕中心。
 *
 * 第一/第三人称两套版式
 * 第一人称（仅 AH-64）用屏幕中心的完整版；第三人称把整套元素锚定在「机头前方投影点」上，规模缩到 0.78，数值贴在准星两侧，与参考实现的三代目 HUD 一致。B-2 因为禁止第一人称，实际总是用
 * 第三人称版式。
 */
public final class AircraftHud {

    /** 机头投影锚点距离（格）。够远才不会被相机与机体之间的近裁剪挤到屏幕外。 */
    private static final double ANCHOR_RANGE = 220.0D;
    /** 机炮测距上限（格）。 */
    private static final double GUN_RANGE = 256.0D;

    // ---- J-20 右下角武器面板（与 F14WeaponPanel 同一版式）----
    /** 导弹图标：直接复用 F-14 武器面板的线稿贴图。 */
    private static final ResourceLocation MISSILE_ICON =
            IcbmMod.id("textures/gui/weapon/missile.png");
    private static final int WEAPON_TILE = 38;
    private static final int WEAPON_GAP = 5;
    private static final int WEAPON_MARGIN = 12;
    private static final int WEAPON_ICON = 26;

    /** 每 tick 缓存一次的瞄准点（射线/高度图查询不能每帧跑）。 */
    private static int cachedEntityId = -1;
    private static int cachedTick = -1;
    private static Vec3 gunPoint;

    public static void register() {
        HudRenderCallback.EVENT.register(AircraftHud::render);
    }

    private static void render(GuiGraphics gg, float tickDelta) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.options.hideGui || mc.screen != null) {
            return;
        }
        // 第三人称驾驶 J-20 / F-14 / F-22：按用户要求只保留 RDR（RadarHud）与
        // RWR（RwrHud），飞行平显（罗盘/俯仰梯/滚转弧/读数/武器面板）全部让位给
        // 机外视野；只在雷达盘下方补两行纯文本速度/高度，便于判断能量状态。
        if (thirdPersonFighterPilot()) {
            renderThirdPersonJetReadout(gg, mc, player);
            return;
        }
        // J-20 已改为独立实体，须在 AbstractAircraftEntity 分支之前分发
        if (player.getVehicle() instanceof J20Entity fighter) {
            renderFighter(gg, mc, player, fighter, hudFirstPerson(mc), tickDelta);
            return;
        }
        // F-22 与 J-20 是两条独立的实体链（各自 extends Entity），HUD 分别绘制
        if (player.getVehicle() instanceof F22Entity raptor) {
            renderRaptor(gg, mc, player, raptor, hudFirstPerson(mc), tickDelta);
            return;
        }
        // F-14 与 J-20 是两条独立的继承链（各自 extends Entity），HUD 分别绘制
        if (player.getVehicle() instanceof F14Entity tomcat) {
            renderTomcat(gg, mc, tomcat, hudFirstPerson(mc), tickDelta);
            return;
        }
        if (!(player.getVehicle() instanceof AbstractAircraftEntity air)) {
            return;
        }
        boolean firstPerson = hudFirstPerson(mc);
        if (air instanceof Mh60Entity mh) {
            renderTransport(gg, mc, player, mh, firstPerson, tickDelta);
        } else if (air instanceof Ah64Entity heli) {
            // 武器官与驾驶员看到的是两套完全不同的 HUD：飞行信息归驾驶位，
            // 武器状态归武器官位，互不掺杂（见 renderGunner 的注释）。
            if (heli.isGunner(player)) {
                renderGunner(gg, mc, heli, firstPerson);
            } else {
                renderHelicopter(gg, mc, player, heli, firstPerson, tickDelta);
            }
        } else if (air instanceof B2BomberEntity bomber) {
            renderBomber(gg, mc, player, bomber, firstPerson, tickDelta);
        }
    }

    /**
     * HUD 的「第一人称」判定：原版相机是第一人称且没有在环绕观察。
     *
     * 环绕观察时相机在机体外（{@link chinese.steel.com.client.camera.OrbitCamera}），此时必须走第三人称版式：俯仰梯/滚转弧/座舱准星在机外视角下既无意义又遮挡机体。
     */
    private static boolean hudFirstPerson(Minecraft mc) {
        return mc.options.getCameraType().isFirstPerson()
                && !chinese.steel.com.client.camera.OrbitCamera.isEngaged();
    }

    /**
     * 本地玩家是否正以第三人称驾驶 J-20 / F-14。
     *
     * 该视角下按用户要求只保留 RDR（{@link RadarHud}）与 RWR（{@link RwrHud}）：飞行平显、HULL / FUEL / PWR 状态条、第三人称来袭导弹告警全部隐藏。环绕观察（
     * {@link chinese.steel.com.client.camera.OrbitCamera}）相机在机体外，同样按第三人称处理。
     *
     * 只认驾驶位（{@link JetCockpit#pilotedBy}）：F-14 后座武器官不是驾驶视角，保持原有完整 HUD。
     */
    static boolean thirdPersonFighterPilot() {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null) {
            return false;
        }
        Entity vehicle = player.getVehicle();
        if (!(vehicle instanceof J20Entity) && !(vehicle instanceof F14Entity)
                && !(vehicle instanceof F22Entity)) {
            return false;
        }
        if (JetCockpit.pilotedBy(vehicle, player) == null) {
            return false;
        }
        return !hudFirstPerson(mc);
    }

    /**
     * 第三人称喷气机的轻量读数：雷达盘下方两行纯文本（速度 / 高度）。
     *
     * 第三人称下整套飞行平显被刻意隐藏（见 {@link #thirdPersonFighterPilot()}），但速度与高度是判断能量/着陆的唯一两个数，不能一起丢掉。这里不画框、不画条，只用与雷达角标同色的
     * 文字，位置由 {@link RadarHud#panelBottom(int)} 绑定，任何 GUI 缩放下都贴在雷达盘正下方。
     */
    private static void renderThirdPersonJetReadout(GuiGraphics gg, Minecraft mc, Player player) {
        Entity vehicle = player.getVehicle();
        if (vehicle == null) {
            return;
        }
        // 与第一/第三人称平显同一公式：位移速度 × 72 = km/h（20 tick/s × 3.6）。
        double kmh = vehicle.getDeltaMovement().length() * 72.0D;
        int x = RadarHud.panelLeft() + 4;
        int y = RadarHud.panelBottom(gg.guiWidth()) + 5;
        HudGfx.text(gg, mc, "速度 " + HudGfx.fmt0(kmh) + " km/h", x, y, HudGfx.TEXT);
        HudGfx.text(gg, mc, "高度 " + HudGfx.fmt0(vehicle.getY()) + " m", x, y + 10, HudGfx.TEXT);
    }

    // ---------------------------------------------------------------- MH-60M

    /**
     * MH-60M HUD：第三人称才画飞行仪表（罗盘带 / 俯仰梯 / 滚转弧 / 空速 / 高度 / 升降率 / 旋翼功率），
     * 第一人称**整套让位**——座舱视角下只保留右下角的 360° 雷达盘（{@code Mh60RadarHud}），
     * 与喷气机「第三人称只留 RDR/RWR」是同一条口径：座舱里看得见外面，就不该被仪表糊住。
     *
     * 乘员（副驾驶与舱内 10 座）只看得到自己的座位名。
     */
    private static void renderTransport(GuiGraphics gg, Minecraft mc, Player player,
                                        Mh60Entity air, boolean firstPerson, float tickDelta) {
        int w = gg.guiWidth();
        int cx = w / 2;
        int cy = gg.guiHeight() / 2;
        if (air.getControllingPassenger() != player) {
            int seat = air.seatOf(player);
            HudGfx.textCentered(gg, mc, "MH-60M · " + Mh60Entity.seatName(seat),
                    cx, gg.guiHeight() - 40, HudGfx.TEXT);
            // 放绳后不自动下人：绳到位时聊天栏会收到可点击的 [索降]，点它才下滑
            HudGfx.textCentered(gg, mc, "绳索放好后点击聊天栏 [索降] 下滑（舱内乘员限本舷）",
                    cx, gg.guiHeight() - 30, HudGfx.TEXT);
            return;
        }
        if (firstPerson) {
            return;
        }
        float scale = 0.78F;

        int ax = cx;
        int ay = cy;
        {
            int[] anchor = HudGfx.projectClamped(mc, forwardPoint(air), 48);
            if (anchor != null) {
                ax = anchor[0];
                ay = anchor[1];
            }
        }

        float pitch = air.pitch(tickDelta);
        float roll = air.roll(tickDelta);
        HudGfx.compass(gg, mc, cx, 14, air.getViewYRot(tickDelta),
                Math.min(150, Math.max(96, w / 4)));
        HudGfx.ladder(gg, mc, ax, ay, pitch, roll, scale, true);
        HudGfx.rollArc(gg, ax, ay, roll, scale);
        reticle(gg, ax, ay, scale);

        double kmh = air.groundSpeed() * 72.0D;
        int rpmColor = air.rpm(1.0F) > 0.8F ? HudGfx.GREEN
                : (air.rpm(1.0F) > 0.45F ? HudGfx.WARN : HudGfx.DANGER);
        HudGfx.textRight(gg, mc, HudGfx.fmt0(kmh) + " km/h",
                ax - 62, ay - 48, HudGfx.TEXT);
        HudGfx.text(gg, mc, HudGfx.fmt0(air.getY()) + " m",
                ax + 62, ay - 48, HudGfx.TEXT);
        HudGfx.text(gg, mc, HudGfx.fmtP1(air.verticalSpeed() * 20.0D) + " m/s",
                ax + 62, ay - 38, HudGfx.TEXT);
        HudGfx.textRight(gg, mc, "RPM " + Math.round(air.rpm(1.0F) * 100.0F) + "%",
                ax - 62, ay - 38, rpmColor);

        HudGfx.textCentered(gg, mc,
                "舱门 " + doorText(air, Mh60Entity.SIDE_L) + " / " + doorText(air, Mh60Entity.SIDE_R)
                        + "   ·   绳长 " + ropeText(air, Mh60Entity.SIDE_L) + " / "
                        + ropeText(air, Mh60Entity.SIDE_R)
                        + "   ·   悬停定高 " + (air.hoverHold() ? "开" : "关"),
                cx, ay + 42, air.hoverHold() ? HudGfx.GREEN_SOFT : HudGfx.TEXT);

        int wy = ay + 54;
        if (air.rpm(1.0F) < 0.45F && air.isFlying()) {
            warning(gg, mc, "旋翼转速不足", cx, wy, air.tickCount);
        } else if (air.onSolidGround() && air.rpm(1.0F) <= 0.5F) {
            HudGfx.textCentered(gg, mc, "旋翼起转中", cx, wy, HudGfx.GREEN_SOFT);
        }
    }

    private static String doorText(Mh60Entity air, int side) {
        float p = air.doorProgress(side);
        return p <= 0.001F ? "关" : (p >= 0.999F ? "开" : "动作中");
    }

    private static String ropeText(Mh60Entity air, int side) {
        float len = air.ropeLength(side);
        return len <= 0.05F ? "无" : HudGfx.fmt0(len) + " 格";
    }

    // ---------------------------------------------------------------- AH-64

    private static void renderHelicopter(GuiGraphics gg, Minecraft mc, Player player,
                                         Ah64Entity air, boolean firstPerson, float tickDelta) {
        int w = gg.guiWidth();
        int cx = w / 2;
        int cy = gg.guiHeight() / 2;
        float scale = firstPerson ? 1.0F : 0.78F;

        int ax = cx;
        int ay = cy;
        if (!firstPerson) {
            int[] anchor = HudGfx.projectClamped(mc, forwardPoint(air), 48);
            if (anchor != null) {
                ax = anchor[0];
                ay = anchor[1];
            }
        }

        // 姿态读数必须与渲染插值同源：HUD 逐帧绘制，用 tick 值会以 20Hz 台阶
        // 相对平滑的世界/座舱「跳」，观感就是「缺同步」。
        float pitch = air.pitch(tickDelta);
        float roll = air.roll(tickDelta);
        HudGfx.compass(gg, mc, cx, 14, air.getViewYRot(tickDelta),
                Math.min(150, Math.max(96, w / 4)));
        HudGfx.ladder(gg, mc, ax, ay, pitch, roll, scale, true);
        HudGfx.rollArc(gg, ax, ay, roll, scale);
        reticle(gg, ax, ay, scale);

        // 导弹投影准星（座舱锁定，仅驾驶位持有武器操作权时显示；有武器官时归武器官）：
        // 锚点 = 相机 + 机头方向 × ANCHOR_RANGE，与 J-20/F-14 第一人称的 worldToScreen 同源；
        // 偏移软限幅 22% 屏幕宽高，大角度环视时不会飞出视野。
        // 颜色语义：灰白 = 无目标 / 黄 = 索敌中 / 绿 = 已锁定。
        if (!air.hasGunner()) {
            int[] mp = HudGfx.project(mc, noseAnchor(air.forwardVector()));
            if (mp != null) {
                int wx = Math.round(w * 0.22F);
                int wy = Math.round(gg.guiHeight() * 0.22F);
                int mx = Mth.clamp(mp[0], cx - wx, cx + wx);
                int my = Mth.clamp(mp[1], cy - wy, cy + wy);
                int color = MissileSeek.lockedId() >= 0 ? HudGfx.GREEN
                        : (MissileSeek.isSeeking() ? HudGfx.WARN : HudGfx.TEXT);
                missileReticle(gg, mc, mx, my, scale, color);
            }
            // 锁定框：与 J-20/F-14 共用同一套绘制（红 = 已锁定，白 = 候选/索敌中）
            drawMissileLock(gg, mc, -1, scale);
        }

        // 机炮落点：第一人称就在中心，第三人称按真实指向投影。
        // 有武器官时炮塔归他操作，驾驶位不再显示落点圈与弹药行。
        if (!firstPerson && !air.hasGunner()) {
            int[] p = HudGfx.project(mc, gunAim(mc, player, air));
            if (p != null) {
                ring(gg, p[0], p[1], Math.round(7 * scale), HudGfx.GREEN);
                HudGfx.vline(gg, p[0], p[1] - 10, 4, HudGfx.GREEN);
                HudGfx.vline(gg, p[0], p[1] + 7, 4, HudGfx.GREEN);
                HudGfx.textCentered(gg, mc, "GUN", p[0], p[1] + 13, HudGfx.GREEN_SOFT);
            }
        }

        double kmh = air.groundSpeed() * 72.0D;
        int rpmColor = air.rpm(1.0F) > 0.8F ? HudGfx.GREEN
                : (air.rpm(1.0F) > 0.45F ? HudGfx.WARN : HudGfx.DANGER);

        if (firstPerson) {
            HudGfx.readout(gg, mc, HudGfx.fmt0(kmh), "km/h",
                    cx - 178, cy - 40, 74, false, HudGfx.TEXT);
            HudGfx.readout(gg, mc, HudGfx.fmt0(air.getY()), "m",
                    cx + 104, cy - 40, 74, true, HudGfx.TEXT);
            HudGfx.vsi(gg, mc, cx + 188, cy + 6, air.verticalSpeed(), 1.0F);
            HudGfx.powerBar(gg, mc, cx - 212, cy - 48, 6, 96,
                    air.rpm(1.0F), rpmColor, "RPM");
            HudGfx.textCentered(gg, mc, ammoLine(air), cx, cy + 54, HudGfx.TEXT);
        } else {
            HudGfx.textRight(gg, mc, HudGfx.fmt0(kmh) + " km/h",
                    ax - 62, ay - 48, HudGfx.TEXT);
            HudGfx.text(gg, mc, HudGfx.fmt0(air.getY()) + " m",
                    ax + 62, ay - 48, HudGfx.TEXT);
            HudGfx.text(gg, mc, HudGfx.fmtP1(air.verticalSpeed() * 20.0D) + " m/s",
                    ax + 62, ay - 38, HudGfx.TEXT);
            HudGfx.textRight(gg, mc, "RPM " + Math.round(air.rpm(1.0F) * 100.0F) + "%",
                    ax - 62, ay - 38, rpmColor);
            HudGfx.textCentered(gg, mc, ammoLine(air), ax, ay + 42, HudGfx.TEXT);
        }

        // 警告 / 状态
        int wy = firstPerson ? cy + 68 : ay + 54;
        if (air.rpm(1.0F) < 0.45F && air.isFlying()) {
            warning(gg, mc, "旋翼转速不足", cx, wy, air.tickCount);
        } else if (!air.hasGunner() && air.gunAmmo() <= 0) {
            HudGfx.textCentered(gg, mc, "机炮弹药耗尽", cx, wy, HudGfx.WARN);
        } else if (air.onSolidGround() && air.rpm(1.0F) <= 0.5F) {
            // 只留状态（旋翼还没起来），控制键位图例已按需求移除
            HudGfx.textCentered(gg, mc, "旋翼起转中", cx, wy, HudGfx.GREEN_SOFT);
        }
    }

    // ---------------------------------------------------------------- AH-64 武器官

    /**
     * 弹药行文本。
     *
     * {@code 30MM / RKT} 归武器官：有武器官时驾驶位不再显示（避免两人抢同一门炮却各自看到不同读数）。FLR（热诱弹）两个座位都能投，所以始终显示，只显示「武器官专属」会把驾驶位的
     * 投放能力藏起来。
     */
    private static String ammoLine(Ah64Entity air) {
        String flare = "FLR " + air.flareCount() + "/" + Ah64Entity.FLARE_COUNT;
        if (air.hasGunner()) {
            return flare;
        }
        return "30MM " + air.gunAmmo() + "  ·  MSL " + air.rocketSalvos() + "  ·  " + flare;
    }

    /** 武器官 HUD 的目标扫描缓存：4Hz 足够，逐帧扫会把 96 格射线管扫成性能黑洞。 */
    private static Entity gunnerTarget;
    private static int gunnerTargetStamp = Integer.MIN_VALUE;

    /**
     * 武器官 HUD：只呈现武器相关状态与操作反馈。
     *
     * 刻意不画罗盘带、俯仰梯、滚转弧、空速/高度/升降率和旋翼功率条，那些是驾驶位的职责，武器官看它们只会挤占瞄准视野。反过来驾驶位在有武器官时也不再显示弹药与机炮落点圈（见
     * {@link #renderHelicopter}）。
     *
     * 保留的六个元素：
     * - 机炮准星（随炮口真实指向投影，第一人称即屏幕中心）；
     * - 射击线上最近目标的名称与距离；
     * - 30MM 剩余弹药与火箭巢数量；
     * - 射击状态（就绪 / 点射剩余 / 冷却倒计时 / 弹药耗尽 / 转速不足）；
     * - 角色标识，避免与驾驶位 HUD 混淆；
     * - 超出射程提示。
     */
    private static void renderGunner(GuiGraphics gg, Minecraft mc, Ah64Entity air,
                                     boolean firstPerson) {
        int w = gg.guiWidth();
        int cx = w / 2;
        int cy = gg.guiHeight() / 2;
        float scale = firstPerson ? 1.0F : 0.85F;

        int gx = cx;
        int gy = cy;
        if (!firstPerson) {
            int[] p = HudGfx.project(mc, gunAim(mc, mc.player, air));
            if (p != null) {
                gx = p[0];
                gy = p[1];
            }
        }

        HudGfx.textCentered(gg, mc, "武器官 · 30MM 链炮", cx, 16, HudGfx.GREEN_SOFT);
        reticle(gg, gx, gy, scale);

        // 导弹准星与锁定框：武器官有玩家时导弹归武器官，发射方向为其视线，
        // 因此固定画在屏幕中心（相机视线 = 发射方向），与锁定候选的选靶同源。
        int mslColor = MissileSeek.lockedId() >= 0 ? HudGfx.GREEN
                : (MissileSeek.isSeeking() ? HudGfx.WARN : HudGfx.TEXT);
        missileReticle(gg, mc, cx, cy, scale, mslColor);
        drawMissileLock(gg, mc, -1, scale);

        Entity target = gunnerTarget(air);
        if (target != null) {
            int br = Math.round(10 * scale);
            HudGfx.frame(gg, gx - br - 6, gy - br - 6, (br + 6) * 2, (br + 6) * 2, HudGfx.GREEN);
            double dist = air.distanceTo(target);
            HudGfx.textCentered(gg, mc, target.getName().getString(), gx, gy + br + 10,
                    HudGfx.GREEN);
            HudGfx.textCentered(gg, mc, HudGfx.fmt0(dist) + " m", gx, gy + br + 20,
                    HudGfx.GREEN_SOFT);
            if (dist > air.gunRange()) {
                HudGfx.textCentered(gg, mc, "超出射程", gx, gy + br + 30, HudGfx.WARN);
            }
        }

        int baseY = gg.guiHeight() - 46;
        int ammoColor = air.gunAmmo() > 0 ? HudGfx.TEXT : HudGfx.DANGER;
        HudGfx.textCentered(gg, mc,
                "30MM " + air.gunAmmo() + "   ·   MSL " + air.rocketSalvos(),
                cx, baseY, ammoColor);
        // 热诱弹与机炮走同一条按键（J），两个座位都能投；单独一行放在状态行下方，
        // 避免与弹药颜色 / 射击状态文案互相干扰（baseY+12 已被状态占用）。
        HudGfx.textCentered(gg, mc,
                "FLR " + air.flareCount() + "/" + Ah64Entity.FLARE_COUNT,
                cx, baseY + 26,
                air.flareCount() > 0 ? HudGfx.GREEN_SOFT : HudGfx.WARN);
        String state;
        int color;
        if (air.gunAmmo() <= 0) {
            state = "弹药耗尽";
            color = HudGfx.DANGER;
        } else if (air.rpm(1.0F) < 0.5F) {
            state = "旋翼转速不足 · 无法开火";
            color = HudGfx.WARN;
        } else {
            state = "就绪 · 按住左键连射";
            color = HudGfx.GREEN_SOFT;
        }
        HudGfx.textCentered(gg, mc, state, cx, baseY + 12, color);
    }

    /** 炮管射线上最近的实体（4Hz 刷新；与实体弹同一套炮管方向与射程预测）。 */
    private static Entity gunnerTarget(Ah64Entity air) {
        if (air.tickCount - gunnerTargetStamp >= 5) {
            gunnerTargetStamp = air.tickCount;
            Vec3 from = air.gunMuzzle();
            Vec3 dir = air.gunDirectionWorld();
            double range = air.gunRange();
            Vec3 to = from.add(dir.scale(range));
            AABB box = new AABB(from, to).inflate(2.0D);
            Entity best = null;
            double bestProj = Double.MAX_VALUE;
            for (Entity e : air.level().getEntities(air, box,
                    e -> e.isAlive() && e.getVehicle() != air)) {
                Vec3 p = e.position().add(0.0D, e.getBbHeight() * 0.5D, 0.0D);
                double proj = p.subtract(from).dot(dir);
                if (proj < 0.0D || proj > range) {
                    continue;
                }
                double off = p.subtract(from.add(dir.scale(proj))).length();
                if (off > 1.2D + e.getBbWidth() * 0.5D) {
                    continue;
                }
                if (proj < bestProj) {
                    bestProj = proj;
                    best = e;
                }
            }
            gunnerTarget = best;
        }
        return gunnerTarget;
    }

    // ---------------------------------------------------------------- B-2

    private static void renderBomber(GuiGraphics gg, Minecraft mc, Player player,
                                     B2BomberEntity air, boolean firstPerson, float tickDelta) {
        int w = gg.guiWidth();
        int cx = w / 2;
        int cy = gg.guiHeight() / 2;
        float scale = firstPerson ? 1.0F : 0.78F;

        int ax = cx;
        int ay = cy;
        if (!firstPerson) {
            int[] anchor = HudGfx.projectClamped(mc, forwardPoint(air), 48);
            if (anchor != null) {
                ax = anchor[0];
                ay = anchor[1];
            }
        }

        // 与 J-20/F-14 同一规则：HUD 姿态用渲染插值值，避免 20Hz 台阶。
        float pitch = air.pitch(tickDelta);
        float roll = air.roll(tickDelta);
        HudGfx.compass(gg, mc, cx, 14, air.getViewYRot(tickDelta),
                Math.min(150, Math.max(96, w / 4)));
        HudGfx.ladder(gg, mc, ax, ay, pitch, roll, scale, true);
        HudGfx.rollArc(gg, ax, ay, roll, scale);
        reticle(gg, ax, ay, scale);

        double kmh = air.groundSpeed() * 72.0D;
        int speedColor = HudGfx.TEXT;

        if (firstPerson) {
            HudGfx.readout(gg, mc, HudGfx.fmt0(kmh), "km/h",
                    cx - 178, cy - 40, 74, false, speedColor);
            HudGfx.readout(gg, mc, HudGfx.fmt0(air.getY()), "m",
                    cx + 104, cy - 40, 74, true, HudGfx.TEXT);
            HudGfx.vsi(gg, mc, cx + 188, cy + 6, air.verticalSpeed(), 1.0F);
            HudGfx.powerBar(gg, mc, cx - 212, cy - 48, 6, 96,
                    air.rpm(1.0F), HudGfx.GREEN, "THR");
        } else {
            HudGfx.textRight(gg, mc, HudGfx.fmt0(kmh) + " km/h",
                    ax - 62, ay - 48, speedColor);
            HudGfx.text(gg, mc, HudGfx.fmt0(air.getY()) + " m",
                    ax + 62, ay - 48, HudGfx.TEXT);
            HudGfx.text(gg, mc, HudGfx.fmtP1(air.verticalSpeed() * 20.0D) + " m/s",
                    ax + 62, ay - 38, HudGfx.TEXT);
        }

        int wy = firstPerson ? cy + 68 : ay + 54;
        if (air.gear(1.0F) > 0.9F && !air.onSolidGround() && air.verticalSpeed() < -0.12D
                && air.getY() - groundY(mc, air) < 26.0D) {
            warning(gg, mc, "PULL UP", cx, wy, air.tickCount);
            // 声音与文字同源：只在"这一帧确实在闪"时喂给调度器，避免第二份判定
            AircraftAlertSound.pullUp(air);
        }

        // 左下角隐身读数 + 右下角滚轮式弹舱选择器（都不占用准星区域）
        stealthPanel(gg, mc, air);
        B2WeaponWheel.render(gg, mc, air);
    }

    /**
     * B-2 隐身读数（左下角）：RCS / 涂层 / 弹舱暴露 / EMCON。
     *
     * 四项都是态势量而不是仪表盘装饰：RCS 决定「敌人多远能看到我」，涂层决定 RCS 还能不能压住，弹舱暴露是整机唯一的强反射窗口，EMCON 影响米波被动通道。摆在一起，飞行员才能在「要
     * 不要现在开舱」这一秒里做出判断。
     *
     * 配色只表达一件事件：暴露。开舱 / 涂层见底 / EMCON 关闭时转琥珀或红，其余一律绿系，避免整块 HUD 都在闪。
     */
    private static void stealthPanel(GuiGraphics gg, Minecraft mc, B2BomberEntity air) {
        int w = 152;
        int h = 32;
        // 左上角：与 J-20 的小地图同位（B-2 没有雷达，这块区域原本空着）。
        // 刻意不放下方，那里是聊天栏与快捷栏，起飞时正在打字会撞在一起。
        int x = 6;
        int y = 6;
        // 黑色半透明底（alpha 0xC0 ≈ 75% 不透明度），与彩色文字形成对比
        gg.fill(x, y, x + w, y + h, 0xC0000000);

        int coat = air.coatingPct();
        int coatColor = coat >= 70 ? HudGfx.GREEN : (coat >= 35 ? HudGfx.WARN : HudGfx.DANGER);
        HudGfx.text(gg, mc, "RCS " + String.format("%.4f", air.currentRcs()),
                x + 7, y + 4, HudGfx.TEXT);
        HudGfx.textRight(gg, mc, "涂层 " + coat + "%", x + w - 6, y + 4, coatColor);

        float bay = air.bay(1.0F);
        float gain = 1.0F + (B2BomberEntity.BAY_RCS_GAIN - 1.0F) * bay;
        int bayColor = bay > 0.5F ? HudGfx.DANGER : HudGfx.GREEN_SOFT;
        HudGfx.text(gg, mc, "弹舱 ×" + HudGfx.fmt1(gain), x + 7, y + 17, bayColor);
        HudGfx.textRight(gg, mc, air.emSilent() ? "EMCON 静默" : "EMCON 主动",
                x + w - 6, y + 17, air.emSilent() ? HudGfx.WARN : HudGfx.GREEN_DIM);
    }

    // ---------------------------------------------------------------- J-20

    /** J-20 战斗机 HUD：与轰炸机同版式，姿态取自四元数。 */
    // ---------------------------------------------------------------- F-14

    /**
     * F-14 HUD 分发：第一人称走「机炮版式」（卓越前线 A-10 机炮 HUD 的线稿重绘，见 {@link #renderTomcatGunHud}），第三人称保留信息条版式。
     *
     * 与 J-20 面板的差异
     * F-14 没有隐身 / 雷达频段，但多了后掠角这条构型读数，它是本机型唯一「同一架飞机可以有两种气动」的状态量，必须常显：
     * - 后掠角 + 当前档位语义（&lt;57° 扰流板联动 / &gt;57° 仅差动平尾 / 75° 甲板位）；
     * - 气动参数随构型变化，spec 每 tick 由 {@code FlightSpec.f14(sweep)} 重建，升力/滚转权限天然跟着后掠角走；
     * - 过载显示值 = 物理值 × 2.17（方案 6.5G 告警线，见 {@code F14_G_DISPLAY_SCALE}）。
     */
    private static void renderTomcat(GuiGraphics gg, Minecraft mc,
                                     chinese.steel.com.entity.F14Entity air, boolean firstPerson,
                                     float tickDelta) {
        if (firstPerson) {
            renderTomcatGunHud(gg, mc, air, tickDelta);
        } else {
            renderTomcatThirdPerson(gg, mc, air);
        }
        // 右下角武器选择面板：两种视角都画（它是「飞机状态」而不是视野 HUD）。
        chinese.steel.com.client.weapon.F14WeaponPanel.render(gg, mc, air);
        // 导弹锁定框：与 J-20 同一套交互（按住 Z 收拢 → 锁定 → 打的是这个目标）。
        // 缩放口径与其它 F-14 元素一致（第一人称 1.0 / 第三人称 0.78）。
        drawMissileLock(gg, mc, air.lockTargetId(), firstPerson ? 1.0F : 0.78F);
    }

    /** 垂直速度低通（卓越前线 lerpVy 同款）：逐帧直读 deltaMovement 会在末位抖动。 */
    private static float tomcatLerpVy = 1.0F;

    /**
     * F-14 第一人称机炮版式，对齐《卓越前线》A-10 机炮模式的第一人称 HUD （AircraftHud 的 HUD_BASE 底图 / HUD_LINE 俯仰梯 / HUD_BASE2 大圆准星三层）。
     *
     * 版式（自上而下）
     * - 顶部罗盘带：滚动刻度 + 整 90° 方位字母；
     * - 左速度框 / 右高度框：数字框贴 HUD 上沿两角；
     * - 左侧油门标尺：竖尺 + 每 10% 刻度 + 填充条（加力转红）；
     * - 俯仰梯：左右成对横线 + 双侧角度数字，正角实线 / 负角虚线；
     * - 大圆机炮准星：外圈 + 内圈 + 圆内左右刻度 + 水平横杆 + 中心点；
     * - 准星正下方滚转刻度弧：指针随机体滚转扫过 ±60°；
     * - 左下读数：垂直速度 / 马赫 / 过载；
     * - 右中热诱弹读数，耗尽转红字「无可可用干扰弹」；
     * - 底部武器行：「20毫米M61机炮 + 弹量」，弹尽红字提示；
     * - 右下后掠角读数（F-14 特有状态，占参考版式 TGT 标签位）。
     * 与参考实现的差异：参考用整张美术贴图（版权资产，不可复用），此处全部 {@code GuiGraphics.fill} 线稿重绘；参考的准星随炮塔指向滞后偏移（HUD_BASE2 + diffY/diffX），F-14 的
     * M61 固定朝机头、弹道即机头方向，准星恒在屏幕中心，不做偏移。
     */
    private static void renderTomcatGunHud(GuiGraphics gg, Minecraft mc,
                                           chinese.steel.com.entity.F14Entity air, float tickDelta) {
        int w = gg.guiWidth();
        int h = gg.guiHeight();
        int cx = w / 2;
        int cy = h / 2;

        org.joml.Quaternionf orient = air.orientationAt(tickDelta, new org.joml.Quaternionf());
        // 第一人称准星锚定「眼中 + 机头方向 ANCHOR_RANGE 格」的世界投影：
        // 自由环视时准星跟着机头（M61 弹道方向）走，而不是粘在视线中心
        // （与卓越前线 AircraftHud 的 pos = cameraPos + viewVector*512 同一做法）。
        int ax = cx;
        int ay = cy;
        org.joml.Vector3f nose = orient.transform(new org.joml.Vector3f(0, 0, -1));
        int[] anchor = HudGfx.project(mc, noseAnchor(nose));
        if (anchor != null) {
            ax = anchor[0];
            ay = anchor[1];
        }
        // 软限幅：大角度环视时 HUD 平滑跟随，但最多偏移屏幕 22%，不会飞出视野。
        int maxDx = Math.round(w * 0.22F);
        int maxDy = Math.round(h * 0.22F);
        ax = cx + Mth.clamp(ax - cx, -maxDx, maxDx);
        ay = cy + Mth.clamp(ay - cy, -maxDy, maxDy);
        float pitch = chinese.steel.com.entity.FlightModel.pitchDegrees(orient);
        float roll = chinese.steel.com.entity.FlightModel.bankAngle(orient) * Mth.RAD_TO_DEG;
        float speed = (float) air.getDeltaMovement().length();
        double kmh = speed * 72.0D;
        float throttle = air.getThrottle();
        boolean ab = air.isAfterburnerOn();
        float sweep = air.sweepDeg();
        float gDisplay = air.loadFactorDisplay();

        // ---- 顶部罗盘带（5° 密刻度，对齐参考版式 COMPASS 贴条）----
        f14Compass(gg, mc, cx, 18, air.getViewYRot(tickDelta), 150);

        // ---- 左速度框 / 右高度框（HUD 上沿两角，外移避开俯仰梯 ±20° 线）----
        HudGfx.readout(gg, mc, HudGfx.fmt0(kmh), "km/h",
                cx - 190, cy - 64, 78, false, HudGfx.TEXT);
        HudGfx.readout(gg, mc, HudGfx.fmt0(air.getY()), "m",
                cx + 112, cy - 64, 78, true, HudGfx.TEXT);

        // ---- 左侧油门标尺（与速度框右缘对齐）----
        thrustRuler(gg, mc, cx - 118, cy - 32, 76, throttle, ab);

        // ---- 俯仰梯（双侧数字）+ 大圆机炮准星 ----
        tomcatLadder(gg, mc, ax, ay, pitch, roll);
        gunReticle(gg, ax, ay);

        // ---- 准星正下方滚转刻度弧 + 指针 ----
        rollScale(gg, ax, ay, roll);

        // ---- 左下读数：Vy / M / G ----
        tomcatLerpVy += (float) (air.getDeltaMovement().y * 20.0D - tomcatLerpVy) * 0.18F;
        HudGfx.text(gg, mc, HudGfx.fmtP1(tomcatLerpVy), cx - 105, cy + 58, HudGfx.TEXT);
        // 马赫：1 格/tick = 20 m/s，音速取海平面 340 m/s
        float mach = speed * 20.0F / 340.0F;
        HudGfx.text(gg, mc, "M", cx - 105, cy + 68, HudGfx.GREEN_SOFT);
        HudGfx.text(gg, mc, HudGfx.fmt1(mach), cx - 96, cy + 68, HudGfx.TEXT);
        HudGfx.text(gg, mc, "G", cx - 105, cy + 76, HudGfx.GREEN_SOFT);
        HudGfx.text(gg, mc, HudGfx.fmt1(gDisplay), cx - 96, cy + 76,
                gDisplay >= 6.5F ? HudGfx.DANGER : HudGfx.TEXT);

        // ---- 右下：后掠角读数（占参考版式 TGT 标签位）----
        String sweepTag;
        int sweepColor;
        if (air.isSweepOverDeck()) {
            sweepTag = "DECK";
            sweepColor = HudGfx.WARN;
        } else if (sweep > chinese.steel.com.entity.FlightSpec.F14_ROLL_SPLIT_DEG) {
            sweepTag = "STAB ONLY";
            sweepColor = HudGfx.WARN;
        } else {
            sweepTag = "SPL+STAB";
            sweepColor = HudGfx.GREEN;
        }
        HudGfx.text(gg, mc, "SW " + HudGfx.fmt0(sweep) + "°", cx + 76, cy + 58, sweepColor);
        HudGfx.text(gg, mc, sweepTag, cx + 76, cy + 66, HudGfx.GREEN_DIM);

        // ---- 右上空档：热诱弹（+10°/+20° 梯线之间的空档；耗尽转红字，语义同参考）----
        if (air.flareCount() > 0) {
            HudGfx.text(gg, mc, "FLR " + air.flareCount() + "/"
                            + chinese.steel.com.entity.F14Entity.FLARE_COUNT,
                    cx + 60, cy - 30, HudGfx.GREEN_SOFT);
        } else {
            HudGfx.text(gg, mc, "无可可用干扰弹", cx + 60, cy - 30, HudGfx.DANGER);
        }

        // ---- 底部武器行（参考版式 firstPersonAmmoComponent 位）----
        int ammo = air.gunAmmo();
        HudGfx.textCentered(gg, mc, "20毫米M61机炮 " + ammo, cx, cy + 84,
                ammo > 0 ? HudGfx.TEXT : HudGfx.DANGER);
        if (ammo <= 0) {
            HudGfx.textCentered(gg, mc, "机炮弹药耗尽", cx, cy + 95, HudGfx.DANGER);
        }
        String stores = "AIM-9 " + air.aim9Left() + "/"
                + chinese.steel.com.entity.F14Entity.AIM9_CAPACITY
                + "  ·  " + (air.isGearDown() ? "GEAR DOWN" : "GEAR UP");
        HudGfx.textCentered(gg, mc, stores, cx, cy + 106, HudGfx.GREEN_DIM);

        // ---- 中央告警 ----
        if (gDisplay >= 6.5F) {
            HudGfx.textCentered(gg, mc, "OVER-G", cx, cy - 78, HudGfx.DANGER);
        }
    }

    /**
     * F-14 机炮罗盘带（参考版式 COMPASS 贴条的线稿）：与 {@link HudGfx#compass} 同一滚动模型，刻度加密到 5° 一根，参考贴图的刻度密度明显更高，30° 一个标签、15° 中刻度、5°
     * 小刻度三层。
     */
    private static void f14Compass(GuiGraphics gg, Minecraft mc, int cx, int y, float yaw,
                                   int halfWidth) {
        double pxPerDeg = halfWidth / 60.0D;
        gg.fill(cx - halfWidth, y, cx + halfWidth, y + 1, HudGfx.GREEN_DIM);
        for (int deg = -60; deg <= 60; deg += 5) {
            int x = (int) Math.round(cx + deg * pxPerDeg);
            boolean major = deg % 30 == 0;
            boolean mid = deg % 15 == 0;
            int len = major ? 6 : (mid ? 4 : 2);
            HudGfx.vline(gg, x, y - len, len, major ? HudGfx.GREEN : HudGfx.GREEN_SOFT);
            if (major) {
                int heading = Math.floorMod(Math.round(yaw) + deg, 360);
                String label = heading % 90 == 0 ? HudGfx.cardinal(heading)
                        : String.format("%02d", heading / 10);
                HudGfx.textCentered(gg, mc, label, x, y + 4, HudGfx.TEXT);
            }
        }
        // 中心指示（当前航向）
        gg.fill(cx - 2, y - 9, cx + 3, y - 7, HudGfx.TEXT);
        HudGfx.vline(gg, cx, y - 7, 6, HudGfx.TEXT);
    }

    /**
     * 大圆机炮准星（参考版式 HUD_BASE2 的线稿）：外圈 + 内圈 + 圆内左右刻度 + 水平横杆（0° 俯仰基准，roll=0 时与俯仰梯地平线连成一条）+ 中心点。
     */
    private static void gunReticle(GuiGraphics gg, int cx, int cy) {
        HudGfx.circleSeg(gg, cx, cy, 27, 36, 1, HudGfx.GREEN);
        HudGfx.circleSeg(gg, cx, cy, 9, 24, 1, HudGfx.GREEN);
        gg.fill(cx - 1, cy - 1, cx + 1, cy + 1, HudGfx.GREEN);
        // 圆内左右小刻度（内圈与外圈之间）
        HudGfx.hline(gg, cx - 24, cy, 8, HudGfx.GREEN);
        HudGfx.hline(gg, cx + 16, cy, 8, HudGfx.GREEN);
        // 水平横杆：外圆边延伸到 ±96
        HudGfx.hline(gg, cx - 96, cy, 67, HudGfx.GREEN);
        HudGfx.hline(gg, cx + 29, cy, 67, HudGfx.GREEN);
        // 底部短竖线
        HudGfx.vline(gg, cx, cy + 29, 6, HudGfx.GREEN);
    }

    /** 俯仰梯（参考版式 HUD_LINE 的线稿）：左右成对横线、端点外侧各标角度数字；正角实线、负角虚线、地平线（0°）亮色长线，端刺指向地平线一侧。 */
    private static void tomcatLadder(GuiGraphics gg, Minecraft mc, int cx, int cy,
                                     float pitch, float roll) {
        gg.pose().pushPose();
        gg.pose().rotateAround(com.mojang.math.Axis.ZP.rotationDegrees(-roll), cx, cy, 0.0F);
        float pxPerDeg = 3.2F;
        for (int deg = -40; deg <= 40; deg += 10) {
            int y = Math.round(cy + (pitch - deg) * pxPerDeg);
            if (Math.abs(y - cy) > 130) {
                continue;
            }
            String label = Integer.toString(deg);
            if (deg == 0) {
                // 地平线：亮色长线，中央缺口让准星圆穿过
                HudGfx.hline(gg, cx - 96, y, 62, HudGfx.GREEN);
                HudGfx.hline(gg, cx + 34, y, 62, HudGfx.GREEN);
                HudGfx.vline(gg, cx - 96, y, 4, HudGfx.GREEN);
                HudGfx.vline(gg, cx + 96, y, 4, HudGfx.GREEN);
                HudGfx.textRight(gg, mc, label, cx - 98, y - 4, HudGfx.GREEN);
                HudGfx.text(gg, mc, label, cx + 98, y - 4, HudGfx.GREEN);
                continue;
            }
            if (deg > 0) {
                HudGfx.hline(gg, cx - 92, y, 52, HudGfx.GREEN_SOFT);
                HudGfx.hline(gg, cx + 40, y, 52, HudGfx.GREEN_SOFT);
                HudGfx.vline(gg, cx - 92, y - 4, 4, HudGfx.GREEN_SOFT);
                HudGfx.vline(gg, cx + 92, y - 4, 4, HudGfx.GREEN_SOFT);
            } else {
                HudGfx.dashLine(gg, cx - 92, y, cx - 40, y, HudGfx.GREEN_SOFT);
                HudGfx.dashLine(gg, cx + 40, y, cx + 92, y, HudGfx.GREEN_SOFT);
                HudGfx.vline(gg, cx - 92, y, 4, HudGfx.GREEN_SOFT);
                HudGfx.vline(gg, cx + 92, y, 4, HudGfx.GREEN_SOFT);
            }
            HudGfx.textRight(gg, mc, label, cx - 98, y - 4, HudGfx.GREEN_SOFT);
            HudGfx.text(gg, mc, label, cx + 98, y - 4, HudGfx.GREEN_SOFT);
        }
        gg.pose().popPose();
    }

    /**
     * 准星正下方滚转刻度弧 + 指针（参考版式 HELICOPTER_ROLL_IND 的布局：指针绕准星下方旋转中心扫过 ±60° 弧，roll=0 时停在弧底正中）。
     */
    private static void rollScale(GuiGraphics gg, int cx, int cy, float roll) {
        int pivotY = cy + 48;
        int r = 96;
        for (int a = -60; a <= 60; a += 15) {
            double th = Math.toRadians(a);
            double sin = Math.sin(th);
            double cos = Math.cos(th);
            int len = (a == 0 || Math.abs(a) == 30) ? 6 : 4;
            HudGfx.line(gg,
                    cx + (r - len) * sin, pivotY + (r - len) * cos,
                    cx + r * sin, pivotY + r * cos, HudGfx.GREEN_DIM);
        }
        double th = Math.toRadians(Mth.clamp(-roll, -60.0F, 60.0F));
        double sin = Math.sin(th);
        double cos = Math.cos(th);
        int px = (int) Math.round(cx + r * sin);
        int py = (int) Math.round(pivotY + r * cos);
        int tipX = (int) Math.round(cx + (r - 8) * sin);
        int tipY = (int) Math.round(pivotY + (r - 8) * cos);
        HudGfx.line(gg, px, py, tipX, tipY, HudGfx.TEXT);
        gg.fill(px - 2, py - 2, px + 3, py + 3, HudGfx.TEXT);
    }

    /** 左侧油门标尺（参考版式 POWER_RULER 的线稿）：竖基线 + 每 10% 刻度 + 右侧填充条；加力时填充条转红、标题换 AB。 */
    private static void thrustRuler(GuiGraphics gg, Minecraft mc, int x, int top, int height,
                                    float throttle, boolean ab) {
        HudGfx.textCentered(gg, mc, ab ? "AB" : "THR", x + 2, top - 11,
                ab ? HudGfx.DANGER : HudGfx.GREEN);
        HudGfx.vline(gg, x, top, height, HudGfx.GREEN_DIM);
        for (int i = 0; i <= 10; i++) {
            int y = top + Math.round(height * i / 10.0F);
            boolean major = i % 5 == 0;
            HudGfx.hline(gg, x - 5, y, 5, major ? HudGfx.GREEN_SOFT : HudGfx.GREEN_DIM);
            if (major) {
                HudGfx.textRight(gg, mc, Integer.toString(i * 10), x - 7, y - 4, HudGfx.GREEN_DIM);
            }
        }
        float frac = Mth.clamp(throttle, 0.0F, 1.0F);
        int fill = Math.round(height * frac);
        gg.fill(x + 4, top + height - fill, x + 8, top + height,
                ab ? HudGfx.DANGER : HudGfx.GREEN);
        // 百分比放填充条右侧：标尺底部 100 刻度数字已在左下角，同侧会挤在一起
        HudGfx.text(gg, mc, Math.round(frac * 100.0F) + "%", x + 12, top + height - 4,
                HudGfx.TEXT);
    }

    /** F-14 第三人称 HUD：信息条收敛在屏幕边缘（姿态梯与机体重叠，故不画）。 */
    private static void renderTomcatThirdPerson(GuiGraphics gg, Minecraft mc,
                                                chinese.steel.com.entity.F14Entity air) {
        int w = gg.guiWidth();
        int h = gg.guiHeight();
        int cx = w / 2;
        int cy = h / 2;

        float speed = (float) air.getDeltaMovement().length();
        double kmh = speed * 72.0D;
        float throttle = air.getThrottle();
        boolean ab = air.isAfterburnerOn();
        float sweep = air.sweepDeg();
        float gDisplay = air.loadFactorDisplay();
        int speedColor = HudGfx.TEXT;

        // ---- 左侧速度 / 右侧高度 ----
        int boxW = 74;
        HudGfx.readout(gg, mc, HudGfx.fmt0(kmh), "km/h",
                cx - 150, cy + 40, boxW, false, speedColor);
        HudGfx.readout(gg, mc, HudGfx.fmt0(air.getY()), "m",
                cx + 76, cy + 40, boxW, true, HudGfx.TEXT);

        // ---- 后掠翼读数（本机型的核心状态）----
        String sweepTag;
        int sweepColor;
        if (air.isSweepOverDeck()) {
            sweepTag = "DECK";
            sweepColor = HudGfx.WARN;
        } else if (sweep > chinese.steel.com.entity.FlightSpec.F14_ROLL_SPLIT_DEG) {
            sweepTag = "STAB ONLY";
            sweepColor = HudGfx.WARN;
        } else {
            sweepTag = "SPOILER+STAB";
            sweepColor = HudGfx.GREEN;
        }
        HudGfx.textCentered(gg, mc,
                "SWEEP " + HudGfx.fmt0(sweep) + "°  " + sweepTag,
                cx, cy + 66, sweepColor);

        // 后掠角条形条：20°~75° 映射到 120 px
        int barW = 120;
        int bx = cx - barW / 2;
        int by = cy + 78;
        gg.fill(bx, by, bx + barW, by + 3, 0x60000000);
        int filled = Math.round(barW * Mth.clamp(
                (sweep - chinese.steel.com.entity.FlightSpec.F14_SWEEP_MIN)
                        / (chinese.steel.com.entity.FlightSpec.F14_SWEEP_OVER
                        - chinese.steel.com.entity.FlightSpec.F14_SWEEP_MIN), 0.0F, 1.0F));
        gg.fill(bx, by, bx + filled, by + 3, sweepColor);
        // 57° 分界刻度
        int split = Math.round(barW * (chinese.steel.com.entity.FlightSpec.F14_ROLL_SPLIT_DEG
                - chinese.steel.com.entity.FlightSpec.F14_SWEEP_MIN)
                / (chinese.steel.com.entity.FlightSpec.F14_SWEEP_OVER
                - chinese.steel.com.entity.FlightSpec.F14_SWEEP_MIN));
        HudGfx.vline(gg, bx + split, by - 2, 7, HudGfx.WARN);

        // ---- 右侧功率条 ----
        HudGfx.powerBar(gg, mc, w - 118, cy - 40, 10, 96, throttle, ab ? HudGfx.DANGER : HudGfx.GREEN,
                ab ? "AB" : "THR");
        HudGfx.textRight(gg, mc, "G " + HudGfx.fmt1(gDisplay), w - 20, cy + 66,
                gDisplay >= 6.5F ? HudGfx.DANGER : HudGfx.TEXT);
        HudGfx.textRight(gg, mc, "Vy " + HudGfx.fmtP0(air.getDeltaMovement().y * 72.0D),
                w - 20, cy + 78, HudGfx.GREEN_SOFT);

        // ---- 底部：弹量 / 热诱弹 / 起落架 ----
        String ammo = "AIM-9 " + air.aim9Left() + "/" + chinese.steel.com.entity.F14Entity.AIM9_CAPACITY
                + "  ·  M61 " + air.gunAmmo() + "/660"
                + "  ·  FLR " + air.flareCount() + "/" + chinese.steel.com.entity.F14Entity.FLARE_COUNT
                + "  ·  " + (air.isGearDown() ? "GEAR DOWN" : "GEAR UP");
        HudGfx.textCentered(gg, mc, ammo, cx, h - 44,
                air.flareCount() > 0 ? HudGfx.TEXT : HudGfx.WARN);

        if (gDisplay >= 6.5F) {
            HudGfx.textCentered(gg, mc, "OVER-G", cx, cy - 66, HudGfx.DANGER);
        }
        HudGfx.textCentered(gg, mc, "F-14A TOMCAT", cx, h - 58, HudGfx.GREEN_DIM);
    }

    private static void renderFighter(GuiGraphics gg, Minecraft mc, Player player,
                                      J20Entity air, boolean firstPerson, float tickDelta) {
        int w = gg.guiWidth();
        int cx = w / 2;
        int cy = gg.guiHeight() / 2;
        float scale = firstPerson ? 1.0F : 0.78F;

        int ax = cx;
        int ay = cy;
        // HUD 逐帧绘制：姿态必须取渲染插值，否则 20Hz 台阶会与平滑的世界/座舱脱节。
        org.joml.Quaternionf orient = air.orientationAt(tickDelta, new org.joml.Quaternionf());
        if (firstPerson) {
            // 第一人称：准星 / 俯仰梯锚定「眼中 + 机头方向 ANCHOR_RANGE 格」的世界投影。
            // 自由环视时视线偏离机头，准星跟着武器方向走，而不是粘在屏幕中心
            // （与卓越前线 AircraftHud 的 pos = cameraPos + viewVector*512 同一做法）。
            org.joml.Vector3f nose = orient.transform(new org.joml.Vector3f(0, 0, -1));
            int[] anchor = HudGfx.project(mc, noseAnchor(nose));
            if (anchor != null) {
                ax = anchor[0];
                ay = anchor[1];
            }
        } else {
            int[] anchor = HudGfx.projectClamped(mc, forwardPoint(air), 48);
            if (anchor != null) {
                ax = anchor[0];
                ay = anchor[1];
            }
        }
        // 软限幅：大角度环视时 HUD 平滑跟随，但最多偏移屏幕 22%，不会飞出视野。
        int maxDx = Math.round(w * 0.22F);
        int maxDy = Math.round(gg.guiHeight() * 0.22F);
        ax = cx + Mth.clamp(ax - cx, -maxDx, maxDx);
        ay = cy + Mth.clamp(ay - cy, -maxDy, maxDy);
        float pitch = chinese.steel.com.entity.FlightModel.pitchDegrees(orient);
        float roll = chinese.steel.com.entity.FlightModel.bankAngle(orient)
                * Mth.RAD_TO_DEG;
        float speed = (float) air.getDeltaMovement().length();
        double kmh = speed * 72.0D;
        boolean ab = air.isAfterburnerOn();
        int speedColor = HudGfx.TEXT;
        float vy = (float) air.getDeltaMovement().y;
        String gear = air.isGearDown() ? "GEAR DOWN" : "GEAR UP";
        String ammo = (ab ? "AB  " : "")
                + J20Entity.aamModelLabel(air.aamModel()) + " " + air.aamLeft()
                + "/" + J20Entity.AAM_CAPACITY
                + "  ·  " + J20Entity.sramModelLabel(air.sramModel()) + " " + air.sramLeft()
                + "/" + J20Entity.SRAM_CAPACITY
                + "  ·  FLR " + air.flareCount() + "/" + J20Entity.FLARE_COUNT
                + "  ·  " + gear;
        // 隐身读数：拼进弹药行（单独一行会与 cy+68 的底部提示压字）
        int stEnergy = air.stealthEnergy();
        int stPct = Math.round(stEnergy * 100.0F
                / chinese.steel.com.entity.StealthState.ENERGY_MAX);
        String stealthText;
        if (air.stealthActive()) {
            stealthText = "隐身 ON · " + stPct + "%";
        } else if (air.stealthCooldown() > 0) {
            stealthText = "隐身 冷却 " + (air.stealthCooldown() / 20 + 1) + "s";
        } else {
            stealthText = "隐身 OFF · " + stPct + "%";
        }
        ammo = ammo + "  ·  " + stealthText;

        // 侧滑角（机头航向 − 航迹航向）：协调转弯的正常值 <3°，超过 2° 就打读数。
        // 这是「机头转了、飞机没转」唯一的客观指标，出现该体感时先看这个数：
        // β 大 → 航迹没跟上（飞控问题）；β≈0 而观感仍在滑 → 问题在相机/渲染。
        Vec3 vm = air.getDeltaMovement();
        if (Math.hypot(vm.x, vm.z) > 0.2D) {
            double velYaw = Math.toDegrees(Math.atan2(-vm.x, vm.z));
            double beta = velYaw - air.getYRot();
            beta -= 360.0D * Math.round(beta / 360.0D);
            if (Math.abs(beta) > 2.0D) {
                ammo = ammo + "  ·  β " + HudGfx.fmtP0(beta) + "°";
            }
        }

        HudGfx.compass(gg, mc, cx, 14, air.getViewYRot(tickDelta),
                Math.min(150, Math.max(96, w / 4)));
        HudGfx.ladder(gg, mc, ax, ay, pitch, roll, scale, true);
        reticle(gg, ax, ay, scale);

        // 左上角原为地形小地图（J20Minimap）。2026-11-14 起由左下角的
        // RadarHud 扇形雷达盘接管（与 chinese-steel 扩展包 F16bRadar 对齐）：
        // 小地图是「方块地图」，雷达盘是「量程/方位/威胁分级」，后者才是座舱仪表。
        // J20Minimap 类保留在仓库中，恢复时把这一行换回：
        // J20Minimap.render(gg, mc, air, 6, 6, partialTicks);

        // 导弹锁定框：锁定目标存在时画在目标投影点上
        drawMissileLock(gg, mc, air.lockTargetId(), scale);

        // 右下角武器面板：与 F-14 同一版式（J-20 无机炮/模式切换，两格常亮）
        renderJ20WeaponPanel(gg, mc, air);

        if (firstPerson) {
            HudGfx.readout(gg, mc, HudGfx.fmt0(kmh), "km/h",
                    cx - 178, cy - 40, 74, false, speedColor);
            HudGfx.readout(gg, mc, HudGfx.fmt0(air.getY()), "m",
                    cx + 104, cy - 40, 74, true, HudGfx.TEXT);
            HudGfx.vsi(gg, mc, cx + 188, cy + 6, vy, 1.0F);
        } else {
            HudGfx.textRight(gg, mc, HudGfx.fmt0(kmh) + " km/h",
                    ax - 62, ay - 48, speedColor);
            HudGfx.text(gg, mc, HudGfx.fmt0(air.getY()) + " m",
                    ax + 62, ay - 48, HudGfx.TEXT);
            HudGfx.text(gg, mc, HudGfx.fmtP1(vy * 20.0D) + " m/s",
                    ax + 62, ay - 38, HudGfx.TEXT);
            HudGfx.textCentered(gg, mc, ammo, ax, ay + 42, HudGfx.TEXT);
        }

        int wy = firstPerson ? cy + 68 : ay + 54;
        if (!air.isGearDown() && !air.onGround() && vy < -0.12D
                && air.getY() - groundY(mc, air) < 26.0D) {
            warning(gg, mc, "PULL UP", cx, wy, air.tickCount);
            // 声音与文字同源：只在"这一帧确实在闪"时喂给调度器，避免第二份判定
            AircraftAlertSound.pullUp(air);
        }
    }

    // ---------------------------------------------------------------- F-22

    /**
     * F-22 座舱 HUD：与 {@link #renderFighter} 同版式（罗盘 / 俯仰梯 / 准星 / 空速高度 / 垂直速度 / 导弹锁定框 / 右下武器面板 / PULL UP 告警）。
     *
     * 单独一份而不是抽接口：J-20 与 F-22 是两条独立实体链，HUD 读的型号标签与容量常量都是各自的静态成员；抽公共接口属于独立重构任务（见 {@code docs/F-14-接入与方案适配.md} 第四
     * 章「架构债务」）。
     */
    private static void renderRaptor(GuiGraphics gg, Minecraft mc, Player player,
                                     F22Entity air, boolean firstPerson, float tickDelta) {
        int w = gg.guiWidth();
        int cx = w / 2;
        int cy = gg.guiHeight() / 2;
        float scale = firstPerson ? 1.0F : 0.78F;

        int ax = cx;
        int ay = cy;
        org.joml.Quaternionf orient = air.orientationAt(tickDelta, new org.joml.Quaternionf());
        if (firstPerson) {
            org.joml.Vector3f nose = orient.transform(new org.joml.Vector3f(0, 0, -1));
            int[] anchor = HudGfx.project(mc, noseAnchor(nose));
            if (anchor != null) {
                ax = anchor[0];
                ay = anchor[1];
            }
        } else {
            int[] anchor = HudGfx.projectClamped(mc, forwardPoint(air), 48);
            if (anchor != null) {
                ax = anchor[0];
                ay = anchor[1];
            }
        }
        int maxDx = Math.round(w * 0.22F);
        int maxDy = Math.round(gg.guiHeight() * 0.22F);
        ax = cx + Mth.clamp(ax - cx, -maxDx, maxDx);
        ay = cy + Mth.clamp(ay - cy, -maxDy, maxDy);
        float pitch = chinese.steel.com.entity.FlightModel.pitchDegrees(orient);
        float roll = chinese.steel.com.entity.FlightModel.bankAngle(orient)
                * Mth.RAD_TO_DEG;
        float speed = (float) air.getDeltaMovement().length();
        double kmh = speed * 72.0D;
        boolean ab = air.isAfterburnerOn();
        int speedColor = HudGfx.TEXT;
        float vy = (float) air.getDeltaMovement().y;
        String gear = air.isGearDown() ? "GEAR DOWN" : "GEAR UP";
        String bay = air.isMainBayOpen() ? "BAY OPEN" : "BAY CLOSED";
        String ammo = (ab ? "AB  " : "")
                + F22Entity.aamModelLabel(air.aamModel()) + " " + air.aamLeft()
                + "/" + F22Entity.AAM_CAPACITY
                + "  ·  " + F22Entity.sramModelLabel(air.sramModel()) + " " + air.sramLeft()
                + "/" + F22Entity.SRAM_CAPACITY
                + "  ·  FLR " + air.flareCount() + "/" + F22Entity.FLARE_COUNT
                + "  ·  " + gear + "  ·  " + bay;

        int stEnergy = air.stealthEnergy();
        int stPct = Math.round(stEnergy * 100.0F
                / chinese.steel.com.entity.StealthState.ENERGY_MAX);
        String stealthText;
        if (air.stealthActive()) {
            stealthText = "隐身 ON · " + stPct + "%";
        } else if (air.stealthCooldown() > 0) {
            stealthText = "隐身 冷却 " + (air.stealthCooldown() / 20 + 1) + "s";
        } else {
            stealthText = "隐身 OFF · " + stPct + "%";
        }
        ammo = ammo + "  ·  " + stealthText;

        Vec3 vm = air.getDeltaMovement();
        if (Math.hypot(vm.x, vm.z) > 0.2D) {
            double velYaw = Math.toDegrees(Math.atan2(-vm.x, vm.z));
            double beta = velYaw - air.getYRot();
            beta -= 360.0D * Math.round(beta / 360.0D);
            if (Math.abs(beta) > 2.0D) {
                ammo = ammo + "  ·  β " + HudGfx.fmtP0(beta) + "°";
            }
        }

        HudGfx.compass(gg, mc, cx, 14, air.getViewYRot(tickDelta),
                Math.min(150, Math.max(96, w / 4)));
        HudGfx.ladder(gg, mc, ax, ay, pitch, roll, scale, true);
        reticle(gg, ax, ay, scale);

        drawMissileLock(gg, mc, air.lockTargetId(), scale);
        renderF22WeaponPanel(gg, mc, air);

        if (firstPerson) {
            HudGfx.readout(gg, mc, HudGfx.fmt0(kmh), "km/h",
                    cx - 178, cy - 40, 74, false, speedColor);
            HudGfx.readout(gg, mc, HudGfx.fmt0(air.getY()), "m",
                    cx + 104, cy - 40, 74, true, HudGfx.TEXT);
            HudGfx.vsi(gg, mc, cx + 188, cy + 6, vy, 1.0F);
        } else {
            HudGfx.textRight(gg, mc, HudGfx.fmt0(kmh) + " km/h",
                    ax - 62, ay - 48, speedColor);
            HudGfx.text(gg, mc, HudGfx.fmt0(air.getY()) + " m",
                    ax + 62, ay - 48, HudGfx.TEXT);
            HudGfx.text(gg, mc, HudGfx.fmtP1(vy * 20.0D) + " m/s",
                    ax + 62, ay - 38, HudGfx.TEXT);
            HudGfx.textCentered(gg, mc, ammo, ax, ay + 42, HudGfx.TEXT);
        }

        int wy = firstPerson ? cy + 68 : ay + 54;
        if (!air.isGearDown() && !air.onGround() && vy < -0.12D
                && air.getY() - groundY(mc, air) < 26.0D) {
            warning(gg, mc, "PULL UP", cx, wy, air.tickCount);
            AircraftAlertSound.pullUp(air);
        }
    }

    /** F-22 右下角武器面板（与 J-20 同版式；F-22 只有 AIM-9 / AIM-120 两种弹）。 */
    private static void renderF22WeaponPanel(GuiGraphics gg, Minecraft mc, F22Entity air) {
        int x0 = gg.guiWidth() - WEAPON_MARGIN - WEAPON_TILE * 2 - WEAPON_GAP;
        int y0 = gg.guiHeight() - WEAPON_MARGIN - WEAPON_TILE;
        weaponTile(gg, mc, x0, y0, F22Entity.sramModelLabel(air.sramModel()), air.sramLeft(),
                1.0F, 1.0F, 1.0F);
        weaponTile(gg, mc, x0 + WEAPON_TILE + WEAPON_GAP, y0,
                F22Entity.aamModelLabel(air.aamModel()), air.aamLeft(),
                0.60F, 0.88F, 0.55F);
    }

    // ---------------------------------------------------------------- J-20 武器面板

    /**
     * J-20 右下角武器面板（与 {@code F14WeaponPanel} 同一版式）。
     *
     * J-20 没有机炮、也没有「机炮 / 导弹」模式切换：左键格斗弹、右键中距弹始终并存，因此两格都是常亮状态，只用颜色区分弹种，弹尽转红。图标下的型号标签跟随挂载界面所选型号（
     * PL-10/AIM-9、PL-15/AIM-120）。第一/第三人称都绘制，面板是「飞机状态」而不是视野 HUD。
     */
    private static void renderJ20WeaponPanel(GuiGraphics gg, Minecraft mc, J20Entity air) {
        int x0 = gg.guiWidth() - WEAPON_MARGIN - WEAPON_TILE * 2 - WEAPON_GAP;
        int y0 = gg.guiHeight() - WEAPON_MARGIN - WEAPON_TILE;
        weaponTile(gg, mc, x0, y0, J20Entity.sramModelLabel(air.sramModel()), air.sramLeft(),
                1.0F, 1.0F, 1.0F);
        weaponTile(gg, mc, x0 + WEAPON_TILE + WEAPON_GAP, y0,
                J20Entity.aamModelLabel(air.aamModel()), air.aamLeft(),
                0.60F, 0.88F, 0.55F);
    }

    private static void weaponTile(GuiGraphics gg, Minecraft mc, int x, int y,
                                   String label, int count,
                                   float tintR, float tintG, float tintB) {
        gg.fill(x, y, x + WEAPON_TILE, y + WEAPON_TILE, 0x28000000);
        weaponFrame(gg, x, y, WEAPON_TILE, WEAPON_TILE,
                count > 0 ? 0xB0FFFFFF : 0xA0FF5A4A);

        int ix = x + (WEAPON_TILE - WEAPON_ICON) / 2;
        int iy = y + 2;
        gg.setColor(tintR, tintG, tintB, 1.0F);
        gg.blit(MISSILE_ICON, ix, iy, WEAPON_ICON, WEAPON_ICON,
                0.0F, 0.0F, WEAPON_ICON, WEAPON_ICON, WEAPON_ICON, WEAPON_ICON);
        gg.setColor(1.0F, 1.0F, 1.0F, 1.0F);

        gg.drawString(mc.font, label,
                x + (WEAPON_TILE - mc.font.width(label)) / 2, y - 9,
                0xC0DDEEDD, true);
        String ammo = Integer.toString(count);
        gg.drawString(mc.font, ammo,
                x + WEAPON_TILE - 2 - mc.font.width(ammo), y + WEAPON_TILE - 9,
                count > 0 ? 0xFFFFE8B0 : 0xFFFF5A4A, true);
    }

    private static void weaponFrame(GuiGraphics gg, int x, int y, int w, int h, int color) {
        gg.fill(x, y, x + w, y + 1, color);
        gg.fill(x, y + h - 1, x + w, y + h, color);
        gg.fill(x, y, x + 1, y + h, color);
        gg.fill(x + w - 1, y, x + w, y + h, color);
    }

    /**
     * 座舱导弹锁定框（移植《卓越前线》第一人称锁定交互，线稿重绘）。
     *
     * 三段状态
     * 2026-11-14 起样式统一为 {@link TargetDesignator}（白字 + 四角括号），状态靠几何、文案与括号颜色三层表达：
     * - 候选（视线锥内最近的合法目标）：白色括号停在 {@code half + CONVERGE} 外圈，读数照常，框下无状态字；
     * - 索敌中（按住锁定键）：括号保持白色，从外圈向框心收拢，框下白色进度条填充，收满即锁定；
     * - 已锁定：括号转为威胁红、闪烁 LOCK，并按目标速度画一个预测拦截菱形与虚线（导弹会朝这个点拐）。
     *
     * 颜色语义只有一条：红 = 已锁定。候选与索敌中都保持白，若候选就给红，锁定瞬间「变色」这一最廉价、最快被认出的信号就没了，飞行员只能靠收拢动画去猜。这也与来袭导弹告警区分开：那
     * 个恒红，因为它不是「我要打的」，而是「正在冲我来的」。
     *
     * 注意：目标 id 优先取客户端锁定（{@link MissileSeek}），没有锁定才回落到服务端回传的「刚打出去那发锁的是谁」，所以发射前后框不会突然跳一下。
     */
    private static void drawMissileLock(GuiGraphics gg, Minecraft mc, int serverLockId,
                                        float scale) {
        // 目标来源参数化：J-20 与 F-14 都走这里，避免复制一份锁定框绘制。
        // 客户端锁定优先，没有才回落到服务端「刚打出去那发锁的是谁」，
        // 所以发射前后框不会突然跳一下。
        int lockId = MissileSeek.lockedId() >= 0 ? MissileSeek.lockedId() : serverLockId;
        int candId = MissileSeek.candidateId();
        float prog = MissileSeek.progress();

        if (lockId >= 0) {
            net.minecraft.world.entity.Entity target = mc.level != null
                    ? mc.level.getEntity(lockId) : null;
            if (target != null) {
                drawLockedBox(gg, mc, target, scale);
                return;
            }
        }
        if (candId >= 0) {
            net.minecraft.world.entity.Entity cand = mc.level != null
                    ? mc.level.getEntity(candId) : null;
            if (cand != null) {
                drawCandidateBox(gg, mc, cand, prog, MissileSeek.isSeeking(), scale);
                return;
            }
        }
        // 无目标：不画任何东西（旧版在这里画「[Z] 索敌」，按键提示已按需求移除）
    }

    /** 已锁定：红括号 + 白字读数 + 拦截预测菱形与虚线。 */
    private static void drawLockedBox(GuiGraphics gg, Minecraft mc,
                                      net.minecraft.world.entity.Entity target, float scale) {
        int[] p = HudGfx.project(mc, target.getBoundingBox().getCenter());
        if (p == null) {
            return;
        }
        int half = Math.round(22 * scale);
        double dist = mc.player != null ? mc.player.distanceTo(target) : 0.0D;
        double dy = target.getY() - (mc.player != null ? mc.player.getY() : 0.0D);
        TargetDesignator.draw(gg, mc, p[0], p[1], half, kindOf(target),
                target.getName().getString(), dist,
                target.getDeltaMovement().length() * 20.0D, dy,
                TargetDesignator.RED, 1.0F);

        // 拦截预测：按导弹极速 3.4 格/tick 估算飞行时间，把目标当前速度外推。
        double tof = dist / 3.4D;
        Vec3 lead = target.getBoundingBox().getCenter()
                .add(target.getDeltaMovement().scale(tof));
        int[] lp = HudGfx.project(mc, lead);
        int color = TargetDesignator.RED;
        if (lp != null) {
            diamond(gg, lp[0], lp[1], Math.max(3, Math.round(4 * scale)), color);
            // 目标 → 预测点虚线：导弹要「提前量」，这条线就是提前量的可视化
            int dx = lp[0] - p[0];
            int dy2 = lp[1] - p[1];
            double len = Math.hypot(dx, dy2);
            for (double t = half + 2; t < len - 4; t += 5.0D) {
                int x = (int) Math.round(p[0] + dx * t / len);
                int y = (int) Math.round(p[1] + dy2 * t / len);
                gg.fill(x, y, x + 1, y + 1, color);
            }
        }
        if ((target.tickCount / 8) % 2 == 0) {
            HudGfx.textCentered(gg, mc, "LOCK", p[0],
                    p[1] + half + TargetDesignator.LABEL_DOWN + 2, TargetDesignator.WHITE);
        }
    }

    /** 候选 / 索敌中：随进度收拢的四角括号 + 进度条（样式同 {@link TargetDesignator}）。 */
    private static void drawCandidateBox(GuiGraphics gg, Minecraft mc,
                                         net.minecraft.world.entity.Entity target,
                                         float prog, boolean seeking, float scale) {
        int[] p = HudGfx.project(mc, target.getBoundingBox().getCenter());
        if (p == null) {
            return;
        }
        int half = Math.round(20 * scale);
        // 括号半径：索敌中从 half+CONVERGE 收到 half（与参考实现的 IND_1..4 收拢同构）。
        // 读数锚点固定在 half 上，不跟着括号收缩，否则数字会看起来在「呼吸」。
        int r = half + Math.round((1.0F - Mth.clamp(prog, 0.0F, 1.0F))
                * MissileSeek.CONVERGE_PX * scale);
        // 未锁定 = 白括号（锁定成功那一刻才转红，见 drawLockedBox）
        TargetDesignator.brackets(gg, p[0], p[1], r, TargetDesignator.LOCK_FREE, 1.0F);

        double dist = mc.player != null ? mc.player.distanceTo(target) : 0.0D;
        double dy = target.getY() - (mc.player != null ? mc.player.getY() : 0.0D);
        TargetDesignator.labels(gg, mc, p[0], p[1], half, kindOf(target),
                target.getName().getString(), dist,
                target.getDeltaMovement().length() * 20.0D, dy, 1.0F);

        if (seeking) {
            // 进度条放在「角标最外圈」的下方（half + 26 > half + CONVERGE），
            // 否则角标收拢过程中会从进度条上扫过去，看起来像两条线打架。
            int w = half * 2;
            int x0 = p[0] - half;
            int y0 = p[1] + half + 26;
            gg.fill(x0, y0, x0 + w, y0 + 1, TargetDesignator.WHITE_DIM);
            gg.fill(x0, y0, x0 + Math.round(w * Mth.clamp(prog, 0.0F, 1.0F)), y0 + 2,
                    TargetDesignator.LOCK_FREE);
            HudGfx.textCentered(gg, mc, "SEEKING", p[0], y0 + 4, TargetDesignator.WHITE);
        }
    }

    /** 目标类别 → 框下图标（导弹 / 航空器 / 其他）。 */
    private static TargetDesignator.Kind kindOf(net.minecraft.world.entity.Entity target) {
        if (target instanceof chinese.steel.com.entity.AircraftMissileEntity) {
            return TargetDesignator.Kind.MISSILE;
        }
        return RadarHud.isAircraft(target)
                ? TargetDesignator.Kind.AIRCRAFT
                : TargetDesignator.Kind.OTHER;
    }

    /** 菱形标记（拦截预测点）。 */
    private static void diamond(GuiGraphics gg, int cx, int cy, int r, int color) {
        for (int i = 0; i <= r; i++) {
            int w = r - i;
            gg.fill(cx - w, cy - i, cx + w + 1, cy - i + 1, color);
            gg.fill(cx - w, cy + i, cx + w + 1, cy + i + 1, color);
        }
    }

    // ---------------------------------------------------------------- 图形小件

    /** 中心准星：四向刻线 + 小圆（真机 HUD 的水线符号）。 */
    private static void reticle(GuiGraphics gg, int cx, int cy, float scale) {
        int r = Math.round(8 * scale);
        ring(gg, cx, cy, r, HudGfx.GREEN);
        int len = Math.round(9 * scale);
        int gap = r + 3;
        HudGfx.hline(gg, cx - gap - len, cy, len, HudGfx.GREEN);
        HudGfx.hline(gg, cx + gap, cy, len, HudGfx.GREEN);
        HudGfx.vline(gg, cx, cy - gap - len, len, HudGfx.GREEN);
        HudGfx.vline(gg, cx, cy + gap, len, HudGfx.GREEN);
    }

    /** 导弹投影准星（AH-64 座舱锁定）：菱形 + MSL 标签。用菱形与机炮的四向刻线准星区分，避免飞行员混淆两种武器的指向。 */
    private static void missileReticle(GuiGraphics gg, Minecraft mc, int x, int y,
                                       float scale, int color) {
        int r = Math.max(3, Math.round(5 * scale));
        diamond(gg, x, y, r, color);
        HudGfx.textCentered(gg, mc, "MSL", x, y + r + 4, color);
    }

    /** 相机 + 机头方向 × {@link #ANCHOR_RANGE}（AH-64 的 Vec3 机头版本）。 */
    private static Vec3 noseAnchor(Vec3 nose) {
        Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        return cam.add(nose.scale(ANCHOR_RANGE));
    }

    private static void ring(GuiGraphics gg, int cx, int cy, int r, int color) {
        int segments = 24;
        int prevX = cx + r;
        int prevY = cy;
        for (int i = 1; i <= segments; i++) {
            double a = i * Math.PI * 2.0D / segments;
            int x = (int) Math.round(cx + r * Math.cos(a));
            int y = (int) Math.round(cy + r * Math.sin(a));
            HudGfx.line(gg, prevX, prevY, x, y, color);
            prevX = x;
            prevY = y;
        }
    }

    /** 闪烁警告（每 10 tick 亮 5 tick）。 */
    private static void warning(GuiGraphics gg, Minecraft mc, String text, int cx, int y, int tick) {
        if ((tick / 6) % 2 == 0) {
            HudGfx.textCentered(gg, mc, "▲ " + text, cx, y, HudGfx.DANGER);
        }
    }

    // ---------------------------------------------------------------- 瞄准解算

    /** 机头前方锚点（第三人称 HUD 的锚）。 */
    private static Vec3 forwardPoint(AbstractAircraftEntity air) {
        Vec3 fwd = air.forwardVector();
        return air.position().add(fwd.scale(ANCHOR_RANGE)).add(0.0D, 6.0D, 0.0D);
    }

    /** AH-64 机炮落点：从炮口沿驾驶员视线射线，取首个方块命中点（最远 256 格）。 */
    private static Vec3 gunAim(Minecraft mc, Player player, Ah64Entity air) {
        refresh(air);
        if (gunPoint != null) {
            return gunPoint;
        }
        Vec3 from = air.gunMuzzle();
        Vec3 dir = player.getViewVector(1.0F);
        Vec3 to = from.add(dir.scale(GUN_RANGE));
        BlockHitResult hit = air.level().clip(new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, air));
        Vec3 point = hit.getType() == HitResult.Type.MISS ? to : hit.getLocation();
        gunPoint = point;
        return point;
    }

    /** 每 tick 只解算一次（实体或 tick 变化时清缓存）。 */
    private static void refresh(AbstractAircraftEntity air) {
        if (air.getId() != cachedEntityId || air.tickCount != cachedTick) {
            cachedEntityId = air.getId();
            cachedTick = air.tickCount;
            gunPoint = null;
        }
    }

    /** 机体正下方的地表高度（GPWS 用）。 */
    private static double groundY(Minecraft mc, AbstractAircraftEntity air) {
        if (mc.level == null) {
            return 0.0D;
        }
        return mc.level.getHeight(Heightmap.Types.WORLD_SURFACE,
                Mth.floor(air.getX()), Mth.floor(air.getZ()));
    }

    /** J-20 机头前方锚点（四元数机头方向）。 */
    private static Vec3 forwardPoint(J20Entity air) {
        org.joml.Vector3f n = air.orientation().transform(new org.joml.Vector3f(0, 0, -1));
        return air.position().add(n.x * ANCHOR_RANGE, n.y * ANCHOR_RANGE + 6.0D,
                n.z * ANCHOR_RANGE);
    }

    /**
     * 第一人称准星锚点：相机位置 + 机头方向 × {@link #ANCHOR_RANGE}。
     *
     * 与卓越前线 {@code AircraftHud.render} 的 {@code cameraPos.add(vehicle.getViewVector(partialTick).scale(512.0))} 同一做法：锚点跟着武器（机头）方向走，自由环视时视线
     * 偏离机头，HUD 在屏幕上平移，而不是粘死在屏幕中心导致准星与实际开火方向脱节。
     */
    private static Vec3 noseAnchor(org.joml.Vector3f nose) {
        Vec3 cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        return new Vec3(cam.x + nose.x * ANCHOR_RANGE,
                cam.y + nose.y * ANCHOR_RANGE,
                cam.z + nose.z * ANCHOR_RANGE);
    }

    /** J-20 机体正下方的地表高度（GPWS 用）。 */
    private static double groundY(Minecraft mc, J20Entity air) {
        if (mc.level == null) {
            return 0.0D;
        }
        return mc.level.getHeight(Heightmap.Types.WORLD_SURFACE,
                Mth.floor(air.getX()), Mth.floor(air.getZ()));
    }

    /** F-22 机头前方锚点（四元数机头方向）。 */
    private static Vec3 forwardPoint(F22Entity air) {
        org.joml.Vector3f n = air.orientation().transform(new org.joml.Vector3f(0, 0, -1));
        return air.position().add(n.x * ANCHOR_RANGE, n.y * ANCHOR_RANGE + 6.0D,
                n.z * ANCHOR_RANGE);
    }

    /** F-22 机体正下方的地表高度（GPWS 用）。 */
    private static double groundY(Minecraft mc, F22Entity air) {
        if (mc.level == null) {
            return 0.0D;
        }
        return mc.level.getHeight(Heightmap.Types.WORLD_SURFACE,
                Mth.floor(air.getX()), Mth.floor(air.getZ()));
    }

    private AircraftHud() {
    }
}
