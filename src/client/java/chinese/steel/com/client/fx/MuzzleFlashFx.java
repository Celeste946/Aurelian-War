package chinese.steel.com.client.fx;

import chinese.steel.com.ballistics.BallisticSolver;
import chinese.steel.com.client.ClientEntityIndex;
import chinese.steel.com.entity.Type1130Entity;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * <b>炮口焰</b>（纯客户端）。
 *
 * <h2>旧实现错在哪</h2>
 * 近防炮与 F-14 的「炮口焰」是画在<b>弹头</b>上的一枚圆盘（{@code CiwsBulletFx} /
 * {@code F14GunBulletFx} 里 {@code tickCount < 3} 的那一笔）：弹速 4.4 / 24 格每 tick，
 * 3 tick 内飞出 13 / 48 格 —— 炮口本身从来没有闪光，屏幕上是一枚跟着弹头跑的亮斑。
 * AH-64 的在炮口，但只是一张面向相机的圆盘，没有沿炮管轴的锥焰，也没有侧向星芒。
 *
 * <h2>现在的构成</h2>
 * <table border="1">
 *   <tr><th>部件</th><th>几何</th><th>寿命</th></tr>
 *   <tr><td>白热核心</td><td>面向相机的光盘（任何视角都可见）</td><td>2 tick</td></tr>
 *   <tr><td>前向锥焰</td><td>沿炮管轴的固定长度光条（侧视时是喷出的火舌）</td><td>2 tick</td></tr>
 *   <tr><td>侧向星芒</td><td>垂直炮管的 4 条光条，每发随机旋转（正对炮口时是十字星）</td><td>1.6 tick</td></tr>
 *   <tr><td>炮口烟</td><td>沿炮管方向缓慢前冲的淡灰烟团</td><td>12~18 tick</td></tr>
 * </table>
 *
 * <h2>触发源（零新网络包）</h2>
 * <ul>
 *   <li><b>1130 近防炮</b>：按已同步的 {@code shotSeq()} 增量触发（与 {@code CiwsFireSound}
 *       同一个「真的打出一发」的事实），位置取 {@code muzzle()}，方向取 {@code launchDir}；</li>
 *   <li><b>F-14 机炮</b>：{@code F14GunBulletFx.spawn} 里顺带生成（驾驶员本地预测 + 附近
 *       玩家的开火事件包都走同一个入口）；</li>
 *   <li><b>AH-64 机炮</b>：{@code IcbmTracerFx.spawnGunShot} 里生成。</li>
 * </ul>
 *
 * <p>材质：加色（{@code LIGHTNING_TRANSPARENCY}）+ {@code NO_LIGHTMAP}，不写深度。
 * 距离 &gt;96 格不出烟，&gt;192 格只留核心，&gt;288 格整发丢弃。
 */
public final class MuzzleFlashFx {

    /** 超过该距离不出炮口烟。 */
    private static final double LOD_MID = 96.0D;
    /** 超过该距离只留白热核心。 */
    private static final double LOD_FAR = 192.0D;
    /** 超过该距离整发丢弃。 */
    private static final double LOD_SKIP = 288.0D;
    /** 单 tick 最多补几发（卡顿后不一次性刷满屏）。 */
    private static final int MAX_PER_TICK = 3;

    /** entityId → 该炮的序号监听状态。 */
    private static final Map<Integer, Watch> WATCH = new HashMap<>();

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(MuzzleFlashFx::tick);
    }

    /**
     * 一发炮口焰。
     *
     * @param x,y,z  炮口世界坐标
     * @param dx,dy,dz 炮管指向（单位向量）
     * @param caliber 口径系数（1.0 = 20mm，1.5 = 30mm）
     */
    public static void spawn(double x, double y, double z,
                             double dx, double dy, double dz, float caliber) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            return;
        }
        double dist = mc.player == null ? 0.0D
                : Math.sqrt(mc.player.distanceToSqr(x, y, z));
        if (dist > LOD_SKIP) {
            return;
        }
        Vec3 dir = new Vec3(dx, dy, dz);
        double len = dir.length();
        if (len < 1.0E-4D) {
            return;
        }
        dir = dir.scale(1.0D / len);
        RandomSource rnd = level.random;
        float c = Mth.clamp(caliber, 0.6F, 2.0F);

        // ---- 白热核心：面向相机，任何视角都读得到「这里开火了」----
        // ⚠️ 尺寸按 flare_glow 的实际衰减放大：该贴图 alpha 均值只有 33/255，
        //    约 24% 半径处才到半亮 —— 贴图半径当可见半径用，实际只有 1/4 大。
        FxParticles.add(FxParticles.glow(
                x + dir.x * 0.10D * c, y + dir.y * 0.10D * c, z + dir.z * 0.10D * c,
                0.0D, 0.0D, 0.0D, 2.0F, 0.80F * c, 1.30F * c,
                0xFFFFFF, 0xFFE2B0, 1.0F));
        if (dist > LOD_FAR) {
            return;
        }

        // ---- 前向锥焰：沿炮管轴的固定长度光条 ----
        FxParticles.P jet = FxParticles.add(FxParticles.glow(
                x + dir.x * 0.75D * c, y + dir.y * 0.75D * c, z + dir.z * 0.75D * c,
                0.0D, 0.0D, 0.0D, 2.0F, 0.62F * c, 0.36F * c,
                0xFFF6D0, 0xFF8A2A, 0.95F));
        jet.axisFixed = true;
        jet.ax = (float) dir.x;
        jet.ay = (float) dir.y;
        jet.az = (float) dir.z;
        jet.axisHalf = 1.15F * c;

        // ---- 侧向星芒：垂直炮管的 4 条光条，每发随机旋转 ----
        Vec3 ref = Math.abs(dir.y) < 0.9D
                ? new Vec3(0.0D, 1.0D, 0.0D) : new Vec3(1.0D, 0.0D, 0.0D);
        Vec3 base1 = ref.cross(dir).normalize();
        Vec3 base2 = dir.cross(base1).normalize();
        double ang = rnd.nextDouble() * Math.PI;
        double ca = Math.cos(ang);
        double sa = Math.sin(ang);
        Vec3 s1 = base1.scale(ca).add(base2.scale(sa));
        Vec3 s2 = base2.scale(ca).subtract(base1.scale(sa));
        for (int i = 0; i < 4; i++) {
            Vec3 a = (i % 2 == 0 ? s1 : s2).scale(i < 2 ? 1.0D : -1.0D);
            FxParticles.P p = FxParticles.add(FxParticles.glow(
                    x + a.x * 0.42D * c, y + a.y * 0.42D * c, z + a.z * 0.42D * c,
                    0.0D, 0.0D, 0.0D, 1.6F, 0.40F * c, 0.24F * c,
                    0xFFE9B0, 0xFF7A22, 0.85F));
            p.axisFixed = true;
            p.ax = (float) a.x;
            p.ay = (float) a.y;
            p.az = (float) a.z;
            p.axisHalf = 0.62F * c;
        }

        // ---- 炮口烟：沿炮管方向缓慢前冲的淡灰烟团 ----
        if (dist <= LOD_MID) {
            FxParticles.P sm = FxParticles.add(FxParticles.smoke(
                    x + dir.x * 0.25D * c, y + dir.y * 0.25D * c + 0.05D,
                    z + dir.z * 0.25D * c,
                    dir.x * 0.06D + (rnd.nextDouble() - 0.5D) * 0.03D,
                    dir.y * 0.06D + 0.03D,
                    dir.z * 0.06D + (rnd.nextDouble() - 0.5D) * 0.03D,
                    12.0F + rnd.nextFloat() * 6.0F, 0.12F * c, 0.48F * c,
                    0xB8B2AA, 0x6A6660, 0.35F));
            sm.drag = 0.90F;
            sm.fadeIn = 0.15F;
        }
    }

    /** 每客户端 tick：按 1130 的开火序号增量生成炮口焰。 */
    private static void tick(Minecraft mc) {
        if (mc.level == null) {
            WATCH.clear();
            return;
        }
        Set<Integer> seen = new HashSet<>();
        for (Entity e : ClientEntityIndex.all()) {
            if (!(e instanceof Type1130Entity gun) || gun.isRemoved()) {
                continue;
            }
            seen.add(gun.getId());
            Watch w = WATCH.computeIfAbsent(gun.getId(), id -> new Watch());
            if (w.owner.get() != gun) {
                // entityId 复用（区块卸载后新炮拿到同一个 id）：不能继承上一门炮的序号
                w.owner = new WeakReference<>(gun);
                w.primed = false;
            }
            int seq = gun.shotSeq();
            if (!w.primed) {
                // 首次看到这门炮：只记基准，不为「正在打的那一发」补闪光
                w.primed = true;
                w.lastSeq = seq;
                continue;
            }
            int shots = seq - w.lastSeq;
            w.lastSeq = seq;
            if (shots <= 0) {
                continue;
            }
            Vec3 muzzle = gun.muzzle();
            Vec3 dir = BallisticSolver.launchDir(gun.getYRot(), gun.getXRot());
            int n = Math.min(shots, MAX_PER_TICK);
            for (int i = 0; i < n; i++) {
                spawn(muzzle.x, muzzle.y, muzzle.z, dir.x, dir.y, dir.z, 1.5F);
            }
        }
        WATCH.keySet().removeIf(id -> !seen.contains(id));
    }

    /** 每门炮的序号监听状态（不挂在实体上：实体在 main 源集，不能反向依赖 client）。 */
    private static final class Watch {
        WeakReference<Type1130Entity> owner = new WeakReference<>(null);
        boolean primed;
        int lastSeq;
    }

    private MuzzleFlashFx() {
    }
}
