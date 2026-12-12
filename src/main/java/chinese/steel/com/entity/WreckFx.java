package chinese.steel.com.entity;

import chinese.steel.com.net.WeaponFxBus;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * <b>载具残骸燃烧演出（服务端计时 + 事件驱动）</b> —— 被摧毁后不立即移除模型，
 * 而是原地燃烧一段时间，末段爆炸收尾并移除。
 *
 * <h2>四段式时间轴（2026-12-11 重构）</h2>
 * <table border="1">
 *   <tr><th>段</th><th>进度</th><th>服务端动作</th><th>客户端表现</th></tr>
 *   <tr><td>① 撞击瞬间</td><td>t=0</td><td>弹射乘员、清零速度、关重力、无敌；发
 *       {@code CRASH_BURST} 事件 + 定距爆炸声</td><td>火球 / 冲击尘环 / 烧红金属碎块 /
 *       焦痕 / 镜头震动</td></tr>
 *   <tr><td>② 火势蔓延</td><td>0~2 s</td><td>无（客户端按本地首帧推进）</td>
 *       <td>火焰从撞击点向外铺满机体、焦黑与破洞从机身中部扩散</td></tr>
 *   <tr><td>③ 稳定燃烧</td><td>2 s ~ 75%</td><td>每 25 tick 火焰环境音；进度 22%/42%/62%
 *       各触发一次 {@code CRASH_POP} 二次爆燃</td><td>分区火床 + 烟柱 + 余烬</td></tr>
 *   <tr><td>④ 衰减收尾</td><td>75% ~ 100%</td><td>末刻发 {@code CRASH_FINALE} + 爆炸声，
 *       随后 {@code discard()}</td><td>火势收小、烟变浓、终爆火球 + 焦痕</td></tr>
 * </table>
 *
 * <h2>燃烧时长按机型缩放</h2>
 * 战斗机 20 s、直升机 15 s、B-2 30 s、地面载具 20 s（{@link #burnTicks(Entity)}）。
 * 大机体烧得久，收尾爆炸也更晚 —— 这是「被击毁」的叙事节奏，不是纯装饰。
 *
 * <h2>为什么表现走事件包</h2>
 * {@code ServerLevel.sendParticles} 只发给 32 格内的玩家，{@code explode} 的爆炸包只发给
 * 64 格内 —— 而玩家常在几百格外目击坠机。{@link WeaponFxBus} 按 512 格广播「发生了什么」，
 * 客户端自行决定演出等级（见 {@code AircraftCrashFx}）。
 *
 * <h2>为什么残骸状态表是服务端私有的</h2>
 * 计时与二次爆燃由服务端权威推进；客户端只看同步血量（{@link #isWrecked}）与本地首帧时刻，
 * 不需要新同步槽，也不会破坏现有协议。
 */
public final class WreckFx {

    /** 基础燃烧时长：20 秒（战斗机 / 地面载具）。 */
    public static final int BURN_TICKS = 20 * 20;

    /** 二次爆燃触发进度（占总时长比例）。 */
    private static final float[] POP_AT = {0.22F, 0.42F, 0.62F};

    /**
     * 定距爆炸声：{@code getRange(volume)} 对 {@code createVariableRangeEvent} 返回
     * {@code 16×volume}，{@code ServerLevel.playSound} 用它决定广播半径 —— 原版
     * {@code GENERIC_EXPLODE} 即使用 volume 4.0 也只广播 64 格，几百格外的目击者听不到。
     * 这里用同一个 sound id 建一个定距事件，广播半径与射程对齐。
     */
    private static final SoundEvent BOOM =
            SoundEvent.createFixedRangeEvent(
                    new ResourceLocation("minecraft", "entity.generic.explode"), 200.0F);
    private static final SoundEvent POP =
            SoundEvent.createFixedRangeEvent(
                    new ResourceLocation("minecraft", "entity.generic.explode"), 96.0F);

    /** 服务端残骸计时表（弱键：实体被其它途径移除后自动回收）。 */
    private static final Map<Entity, State> WRECKS = new WeakHashMap<>();

    private static final class State {
        int ticks;
        int nextPop;
    }

    private WreckFx() {
    }

    /** 载具是否已经进入残骸状态（服务端残骸计时中，或同步血量 ≤ 0）。 */
    public static boolean isWrecked(Entity vehicle) {
        // 服务端：以残骸计时表为准 —— 即使中途被维修回血，也必须烧完再爆炸。
        // 客户端用不到这张表（服务端/客户端实体不是同一对象），只看同步血量。
        if (!vehicle.level().isClientSide && WRECKS.containsKey(vehicle)) {
            return true;
        }
        if (vehicle instanceof J20Entity jet) {
            return jet.getHealth() <= 0.0F;
        }
        if (vehicle instanceof F14Entity tomcat) {
            return tomcat.getHealth() <= 0.0F;
        }
        if (vehicle instanceof F22Entity raptor) {
            return raptor.getHealth() <= 0.0F;
        }
        if (vehicle instanceof AbstractAircraftEntity air) {
            return air.health() <= 0.0F;
        }
        if (vehicle instanceof TelLauncherEntity tel) {
            return tel.health() <= 0.0F;
        }
        if (vehicle instanceof Type1130Entity aa) {
            return aa.health() <= 0.0F;
        }
        if (vehicle instanceof chinese.steel.com.entity.tank.M1A2Entity tank) {
            return tank.health() <= 0.0F;
        }
        return false;
    }

    /**
     * 开始残骸燃烧（服务端调用；幂等）。
     *
     * <p>调用方负责把血量打到 0 / 弹射提示；这里统一兜底：
     * J-20 / F-14 / F-22 的致命撞击路径可能还没扣血，由
     * {@code markWreckedForFx()} 同步归零并熄油门/加力。
     */
    public static void begin(Entity vehicle) {
        if (vehicle == null || vehicle.level().isClientSide || vehicle.isRemoved()) {
            return;
        }
        if (WRECKS.containsKey(vehicle)) {
            return;
        }
        if (vehicle instanceof J20Entity jet) {
            jet.markWreckedForFx();
        } else if (vehicle instanceof F14Entity tomcat) {
            tomcat.markWreckedForFx();
        } else if (vehicle instanceof F22Entity raptor) {
            raptor.markWreckedForFx();
        }
        // 弹射所有乘员（各机型 crash() 已带速度弹射，这里是空操作）
        vehicle.ejectPassengers();
        // ⚠️ 撞击来向必须在清零速度<b>之前</b>取：清零后再读只会得到 (0,0,0)，
        //    碎块就永远朝正上方飞（2026-12-11 自查发现）。
        Vec3 dir = impactDir(vehicle);
        vehicle.setDeltaMovement(Vec3.ZERO);
        vehicle.setNoGravity(true);
        vehicle.setInvulnerable(true);
        WRECKS.put(vehicle, new State());

        if (vehicle.level() instanceof ServerLevel sl) {
            double x = vehicle.getX();
            double y = vehicle.getY() + Math.min(1.2D, vehicle.getBbHeight() * 0.5D);
            double z = vehicle.getZ();
            // ① 撞击瞬间：火球 / 冲击环 / 金属碎块 / 焦痕 / 震动全部由客户端分层演出
            WeaponFxBus.queueWreckFx(sl, new Vec3(x, y, z), dir,
                    WeaponFxBus.WRECK_BURST, burnRadius(vehicle));
            sl.playSound(null, x, y, z, BOOM, SoundSource.NEUTRAL, 4.0F, 0.55F);
        }
    }

    /** 撞击来向：取残骸速度方向；速度太小（垂直硬着陆）退化为正上方。 */
    private static Vec3 impactDir(Entity vehicle) {
        Vec3 v = vehicle.getDeltaMovement();
        return v.lengthSqr() < 1.0E-4D ? new Vec3(0.0D, 1.0D, 0.0D) : v.normalize();
    }

    /** 残骸每 tick 推进（由载具 {@code tick()} 的残骸分支调用；客户端直接返回）。 */
    public static void tickWreck(Entity vehicle) {
        if (vehicle.level().isClientSide) {
            return;
        }
        if (vehicle.isRemoved()) {
            WRECKS.remove(vehicle);
            return;
        }
        State st = WRECKS.get(vehicle);
        if (st == null) {
            // 兜底：血量已被其它路径归零但没有走 begin（例如读档后的残骸）
            begin(vehicle);
            st = WRECKS.get(vehicle);
            if (st == null) {
                return;
            }
        }
        st.ticks++;
        int total = burnTicks(vehicle);
        float progress = st.ticks / (float) total;

        // 残骸上不允许再有乘客（防止玩家重新登上一架正在燃烧的飞机）
        if (!vehicle.getPassengers().isEmpty()) {
            vehicle.ejectPassengers();
        }

        // 空中残骸缓慢下坠；落地后停在原地燃烧
        if (!vehicle.onGround()) {
            Vec3 motion = vehicle.getDeltaMovement();
            double vy = Math.max(motion.y - 0.04D, -0.35D);
            vehicle.setDeltaMovement(0.0D, vy, 0.0D);
            vehicle.move(MoverType.SELF, vehicle.getDeltaMovement());
        }

        if (!(vehicle.level() instanceof ServerLevel sl)) {
            WRECKS.remove(vehicle);
            return;
        }

        // ③ 二次爆燃：燃油 / 弹舱 / 液压罐在燃烧中逐次炸开
        while (st.nextPop < POP_AT.length && progress >= POP_AT[st.nextPop]) {
            Vec3 at = new Vec3(vehicle.getX(), vehicle.getY() + 0.8D, vehicle.getZ());
            WeaponFxBus.queueWreckFx(sl, at, Vec3.ZERO, WeaponFxBus.WRECK_POP, 1.0F);
            sl.playSound(null, at.x, at.y, at.z, POP, SoundSource.NEUTRAL, 2.0F,
                    0.85F + sl.random.nextFloat() * 0.3F);
            st.nextPop++;
        }

        // 火焰环境音：只发给附近（定距 96 格以内）的玩家，远处不应有燃烧噼啪
        if (st.ticks % 25 == 0) {
            sl.playSound(null, vehicle.getX(), vehicle.getY() + 1.0D, vehicle.getZ(),
                    SoundEvents.FIRE_AMBIENT, SoundSource.BLOCKS, 0.9F,
                    0.75F + sl.random.nextFloat() * 0.3F);
        }

        if (st.ticks >= total) {
            explodeAndRemove(sl, vehicle);
        }
    }

    /** 时长到点：终爆演出 + 爆炸声，然后移除模型。 */
    private static void explodeAndRemove(ServerLevel sl, Entity vehicle) {
        double x = vehicle.getX();
        double y = vehicle.getY() + 1.0D;
        double z = vehicle.getZ();
        // ④ 收尾：火球 / 冲击环 / 浓烟 / 地面焦痕全部由客户端按机型尺寸绘制。
        // 纯表现，不破坏方块、不伤害实体（避免「飞机掉在基地里把基地炸了」）。
        WeaponFxBus.queueWreckFx(sl, new Vec3(x, y, z), Vec3.ZERO,
                WeaponFxBus.WRECK_FINALE, burnRadius(vehicle));
        sl.playSound(null, x, y, z, BOOM, SoundSource.NEUTRAL, 5.0F, 0.42F);
        WRECKS.remove(vehicle);
        vehicle.discard();
    }

    /** 燃烧总时长（tick）：战斗机 20 s、直升机 15 s、B-2 30 s、地面载具 20 s。 */
    public static int burnTicks(Entity vehicle) {
        if (vehicle instanceof B2BomberEntity) {
            return 30 * 20;
        }
        if (vehicle instanceof Ah64Entity) {
            return 15 * 20;
        }
        return BURN_TICKS;
    }

    /**
     * 燃烧范围半径（格）：<b>机体半翼展</b>，不是半宽。
     *
     * <p>2026-12-11 校正：旧值里 F-22 走 {@code getBbWidth()*0.5} 兜底，而实体 hitbox
     * 只有 5.5 宽、真实翼展 14 —— 火焰只覆盖机身中线 2.75 格，机翼外侧 4 格不着火；
     * B-2 的 8 格也不到 11 格半翼展。下面的常量直接来自烘焙网格包围盒
     * （{@code entity/*_mesh.json} 的顶点统计），改模型时必须同步。
     */
    public static float burnRadius(Entity vehicle) {
        if (vehicle instanceof F22Entity) {
            return 7.0F;
        }
        if (vehicle instanceof J20Entity) {
            return 4.75F;
        }
        if (vehicle instanceof F14Entity) {
            return 7.0F;
        }
        if (vehicle instanceof B2BomberEntity) {
            return 11.0F;
        }
        if (vehicle instanceof Ah64Entity) {
            return 5.5F * (float) Ah64Entity.MODEL_SCALE;
        }
        if (vehicle instanceof TelLauncherEntity) {
            return 2.4F;
        }
        if (vehicle instanceof Type1130Entity) {
            return 1.6F;
        }
        if (vehicle instanceof chinese.steel.com.entity.tank.M1A2Entity) {
            return 1.87F;
        }
        return Math.max(1.0F, vehicle.getBbWidth() * 0.5F);
    }

    /**
     * 燃烧高度（格）：从载具原点到机体上缘（含垂尾）。
     *
     * <p>旧值统一 2.2 格，而 F-22 网格高 5.35、AH-64 3.76 —— 垂尾与旋翼根本不在火里。
     */
    public static float burnHeight(Entity vehicle) {
        if (vehicle instanceof F22Entity) {
            return 5.35F;
        }
        if (vehicle instanceof J20Entity) {
            return 3.60F;
        }
        if (vehicle instanceof F14Entity) {
            return 3.60F;
        }
        if (vehicle instanceof B2BomberEntity) {
            return 2.23F;
        }
        if (vehicle instanceof Ah64Entity) {
            return 3.76F * (float) Ah64Entity.MODEL_SCALE;
        }
        if (vehicle instanceof chinese.steel.com.entity.tank.M1A2Entity) {
            return 3.30F;
        }
        if (vehicle instanceof Type1130Entity) {
            return 1.6F;
        }
        if (vehicle instanceof TelLauncherEntity) {
            return 3.0F;
        }
        return 2.2F;
    }
}
