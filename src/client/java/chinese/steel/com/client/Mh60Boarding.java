package chinese.steel.com.client;

import chinese.steel.com.entity.Mh60Entity;
import chinese.steel.com.net.Mh60BoardPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * MH-60M 的「右键点击机体任一部位上机 / 换座」客户端入口。
 *
 * 原版只对实体碰撞箱（6×6×4.4）做准星拾取，而机身长 18.7：点座舱、A/B 排时客户端根本不会产生交互，
 * 右键表现为「没有任何反应」。这里在鼠标右键按下的瞬间，按整机包围盒重新投一次射线；命中且无方块遮挡时
 * 改发 {@link Mh60BoardPayload}，由服务端用同一条视线复核并选座（座位判定见
 * {@code Mh60Entity#seatUnderCrosshair}）。
 *
 * 不接管的情况：
 * - 原版已经瞄准了别的实体（交给原版交互）；
 * - 正开着其他载具（右键属于该载具的武器/交互，不能抢）；
 * - 射线先撞上方块（挖放方块等正常操作）。
 */
public final class Mh60Boarding {

    /** 粗筛距离（格）：超过这个距离的机体连坐标变换都不做。 */
    private static final double CULL = 20.0D;

    private Mh60Boarding() {
    }

    /** 右键按下时调用；返回 {@code true} = 已接管这次右键（调用方必须取消原版点击）。 */
    public static boolean onRightClick(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null || mc.screen != null || player.isSpectator()) {
            return false;
        }
        Entity riding = player.getVehicle();
        // 开着其他载具：右键不是「上机」，一律不抢（含 J-20/F-14 的导弹发射）
        if (riding != null && !(riding instanceof Mh60Entity)) {
            return false;
        }
        // 原版已瞄准实体：交给原版发交互包，避免同一次右键发两个请求。
        // 唯一例外是骑着自己这架 MH-60 —— 载具模态会吞掉原版交互，机上换座只能走本通道。
        if (mc.hitResult instanceof EntityHitResult hitEntity
                && !(riding instanceof Mh60Entity && hitEntity.getEntity() == riding)) {
            return false;
        }
        Vec3 eye = player.getEyePosition();
        Vec3 dir = player.getViewVector(1.0F);
        if (dir.lengthSqr() < 1.0E-8D) {
            return false;
        }
        dir = dir.normalize();
        Mh60Entity best = null;
        double bestDist = Double.MAX_VALUE;
        for (Entity e : ClientEntityIndex.all()) {
            if (!(e instanceof Mh60Entity heli) || heli.isRemoved()) {
                continue;
            }
            if (heli.distanceToSqr(eye.x, eye.y, eye.z) > CULL * CULL) {
                continue;
            }
            double d = heli.aimRayDistance(eye, dir, Mh60Entity.BOARD_RANGE);
            if (d >= 0.0D && d < bestDist) {
                bestDist = d;
                best = heli;
            }
        }
        if (best == null) {
            return false;
        }
        // 方块遮挡：机体面前先撞上方块 → 不接管（与服端复核同一口径）
        if (bestDist > 0.05D) {
            Vec3 to = eye.add(dir.scale(bestDist));
            BlockHitResult block = mc.level.clip(new ClipContext(eye, to,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
            if (block.getType() != HitResult.Type.MISS) {
                return false;
            }
        }
        ClientPlayNetworking.send(new Mh60BoardPayload(best.getId()));
        return true;
    }
}
