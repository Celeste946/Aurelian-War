package chinese.steel.com.client.hud;

import chinese.steel.com.entity.AbstractAircraftEntity;
import chinese.steel.com.entity.J20Entity;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 本机 <b>HULL 血条</b> —— 主包 {@code chinese-steel} {@code F16bHud.drawDataBlocks}
 * 中「本机血条」的 1:1 复刻（2026-11-06）。
 *
 * <h2>逐位对齐项</h2>
 * <ul>
 *   <li>锚点 {@code bx=8, by=guiHeight-14, bw=70}，条高 6px；</li>
 *   <li>底色 {@code 0x66000000}（半透明黑）+ 按血量比例从左填充；</li>
 *   <li>1px 绿色描边（主包用 4 条 {@code F16bUiRenderer.line}，等价于 1px 外框）；</li>
 *   <li>颜色阈值：{@code >0.6} 绿 / {@code >0.3} 琥珀 / 其余红；</li>
 *   <li>标签 {@code HULL %d/%d} 位于条上方 11px。</li>
 * </ul>
 *
 * <p>主包同区域上方还有一条 <b>FUEL</b>（燃油）条，它属于燃油显示而非血条，
 * 且扩展包载具没有燃油系统，故不在本次「血条」复刻范围内。
 *
 * <p>绘制改用 {@link GuiGraphics#fill} 与 {@link HudGfx#frame}（扩展包 HUD 原语），
 * 不引入主包的自研 GL 2.0 管线；几何与配色保持逐位一致。
 */
public final class VehicleStatusBarHud {

    /** 以下颜色与主包 {@code F16bHud} / {@code hudBar} 逐位一致。 */
    private static final int GREEN = 0xFF3CFF6E;
    private static final int GREEN_DIM = 0xB42BD45A;
    private static final int AMBER = 0xFFFFC24D;
    private static final int RED = 0xFFFF5A5A;
    private static final int BAR_BG = 0x66000000;

    private static final int BX = 8;
    private static final int BW = 70;
    private static final int BAR_H = 6;

    private VehicleStatusBarHud() {
    }

    public static void register() {
        HudRenderCallback.EVENT.register(VehicleStatusBarHud::render);
    }

    private static void render(GuiGraphics gg, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.options.hideGui || mc.screen != null) {
            return;
        }
        // 第三人称驾驶 J-20 / F-14：只保留 RDR / RWR，HULL 血条隐藏。
        if (AircraftHud.thirdPersonFighterPilot()) {
            return;
        }
        Entity vehicle = player.getVehicle();
        float hp = healthOf(vehicle);
        float max = maxHealthOf(vehicle);
        if (max <= 0.0F) {
            return;   // 未驾驶扩展包航空器
        }

        float ratio = Mth.clamp(hp / max, 0.0F, 1.0F);
        int color = ratio > 0.6F ? GREEN : (ratio > 0.3F ? AMBER : RED);
        int by = gg.guiHeight() - 14;
        hudBar(gg, BX, by, BW, ratio, color);
        // 主包 text() 在自研字体缺失时走 drawString(..., false)，此处保持一致（无阴影）
        gg.drawString(mc.font, String.format("HULL %d/%d", (int) hp, (int) max),
                BX, by - 11, color, false);
    }

    /** 与主包 {@code F16bHud.hudBar} 同构：底 → 比例填充 → 1px 外框。 */
    private static void hudBar(GuiGraphics gg, int x, int y, int w, float ratio, int color) {
        gg.fill(x, y, x + w, y + BAR_H, BAR_BG);
        gg.fill(x, y, x + Math.round(w * Mth.clamp(ratio, 0.0F, 1.0F)), y + BAR_H, color);
        HudGfx.frame(gg, x - 1, y - 1, w + 2, BAR_H + 2, GREEN_DIM);
    }

    private static float healthOf(Entity e) {
        if (e instanceof J20Entity jet) {
            return jet.getHealth();
        }
        if (e instanceof chinese.steel.com.entity.F22Entity raptor) {
            return raptor.getHealth();
        }
        if (e instanceof AbstractAircraftEntity air) {
            return air.health();
        }
        // M1A2 坦克：走同一套 HULL 血条（位置与飞机一致：guiHeight−14）
        if (e instanceof chinese.steel.com.entity.tank.M1A2Entity tank) {
            return tank.health();
        }
        return -1.0F;
    }

    private static float maxHealthOf(Entity e) {
        if (e instanceof J20Entity) {
            return J20Entity.MAX_HEALTH;
        }
        if (e instanceof chinese.steel.com.entity.F22Entity) {
            return chinese.steel.com.entity.F22Entity.MAX_HEALTH;
        }
        if (e instanceof AbstractAircraftEntity air) {
            return air.maxHealth();
        }
        if (e instanceof chinese.steel.com.entity.tank.M1A2Entity) {
            return chinese.steel.com.entity.tank.M1A2Entity.MAX_HEALTH;
        }
        return 0.0F;
    }
}
