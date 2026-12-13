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
 * 载具残骸燃烧演出（服务端计时 + 事件驱动），被摧毁后不立即移除模型，而是原地燃烧一段时间，末段爆炸收尾并移除。
 *
 * 四段式时间轴
 *
 * - ① 撞击瞬间，t=0，弹射乘员、清零速度、关重力、无敌；发 {@code CRASH_BURST} 事件 + 定距爆炸声，火球 / 冲击尘环 / 烧红金属碎块 / 焦痕 / 镜头震动
 * - ② 火势蔓延，0~2 s，无（客户端按本地首帧推进），火焰从撞击点向外铺满机体、焦黑与破洞从机身中部扩散
 * - ③ 稳定燃烧，2 s ~ 75%，每 25 tick 火焰环境音；进度 22%/42%/62% 各触发一次 {@code CRASH_POP} 二次爆燃，分区火床 + 烟柱 + 余烬
 * - ④ 衰减收尾，75% ~ 100%，末刻发 {@code CRASH_FINALE} + 爆炸声，随后 {@code discard()}，火势收小、烟变浓、终爆火球 + 焦痕
 *
 * 燃烧时长按机型缩放
 * 战斗机 20 s、直升机 15 s、B-2 30 s、地面载具 20 s（{@link #burnTicks(Entity)}）。大机体烧得久，收尾爆炸也更晚，这是「被击毁」的叙事节奏，不是纯装饰。
 *
 * {@code ServerLevel.sendParticles} 只发给 32 格内的玩家，{@code explode} 的爆炸包只发给 64 格内，而玩家常在几百格外目击坠机。{@link WeaponFxBus} 按 512 格广播「发生了什么」，
 * 客户端自行决定演出等级（见 {@code AircraftCrashFx}）。
 *
 * 计时与二次爆燃由服务端权威推进；客户端只看同步血量（{@link #isWrecked}）与本地首帧时刻，不需要新同步槽，也不会破坏现有协议。
 *
 * 喷气式飞机的翻滚坠毁（2026-12-12 新增）
 * 旧实现对所有载具一律「清零水平速度 + 竖直匀速下坠（上限 0.35 格/tick）+ 姿态冻结」，空中被击落的飞机于是像块石头一样笔直掉下去。喷气式飞机（J-20 / F-14 / F-22 / B-2）现在走
 * {@link #tickTumble}：保留击毁瞬间的惯性、重力 + 二次阻力（终端速度约 1.4 格/tick）积分、按体轴角速度翻滚、触地反弹 / 滑行 / 停稳，第一次硬着陆额外播一次落地冲击演出。姿态经
 * {@link WreckBody} 写回既有同步槽，客户端不预测、只读同步值。直升机与地面载具保持旧行为不变。
 */
public final class WreckFx {

    /** 基础燃烧时长：20 秒（战斗机 / 地面载具）。 */
    public static final int BURN_TICKS = 20 * 20;

    /** 二次爆燃触发进度（占总时长比例）。 */
    private static final float[] POP_AT = {0.22F, 0.42F, 0.62F};

    // ---------------------------------------------------------------- 翻滚坠毁物理（仅喷气式飞机）

    /** 重力加速度（格/tick²）：略小于原版实体 0.08，让残骸的下坠在目视上留得住。 */
    public static final double GRAVITY = 0.07D;
    /** 二次阻力系数：终端速度 = sqrt(GRAVITY / AIR_DRAG) ≈ 1.41 格/tick。 */
    public static final double AIR_DRAG = 0.035D;
    /** 单 tick 阻力最多吃掉的速度比例（防止极高速时把速度一把清零）。 */
    private static final double MAX_DRAG_STEP = 0.5D;
    /** 触地时竖直速度超过该值算硬着陆（播落地冲击演出 + 反弹），否则直接转为地面滑行。 */
    public static final double HARD_IMPACT = 0.45D;
    /** 硬着陆的竖直恢复系数。 */
    public static final double RESTITUTION = 0.22D;
    /** 硬着陆 / 软着陆的水平速度保留比例。 */
    public static final double IMPACT_KEEP_HARD = 0.60D;
    public static final double IMPACT_KEEP_SOFT = 0.80D;
    /** 地面滑行的水平摩擦（每 tick 保留比例）。 */
    public static final double GROUND_FRICTION = 0.80D;
    /** 触地时角速度保留比例。 */
    private static final float IMPACT_SPIN_KEEP = 0.45F;
    /** B-2 点头往复的相位步长（弧度/tick）：周期约 60 tick，俯仰摆幅 ≈ 幅度×60/2π ≈ 17°，不会顶到 ±90° 钳位。 */
    private static final float PITCH_OSC_STEP = 0.1047F;
    /** 地面滑行 / 停稳时每 tick 的姿态收敛比例。 */
    private static final float SETTLE_SLIDE = 0.10F;
    private static final float SETTLE_REST = 0.25F;
    /** 滑行速度低于该值（格/tick）判定停稳。 */
    private static final double REST_SPEED_SQR = 1.0E-4D;

    /**
     * 定距爆炸声：{@code getRange(volume)} 对 {@code createVariableRangeEvent} 返回 {@code 16×volume}，{@code ServerLevel.playSound} 用它决定广播半径，原版
     * {@code GENERIC_EXPLODE} 即使用 volume 4.0 也只广播 64 格，几百格外的目击者听不到。这里用同一个 sound id 建一个定距事件，广播半径与射程对齐。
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
        // ---- 翻滚坠毁（仅喷气式飞机；其余载具保持旧行为）----
        /** 是否走 {@link WreckFx#tickTumble}。 */
        boolean tumble;
        /** 残骸速度（格/tick）。 */
        Vec3 vel = Vec3.ZERO;
        /** 体轴角速度（度/tick）：俯仰正 = 抬头、滚转正 = 右翼下沉、偏航正 = 机头右偏。 */
        float pitchRate;
        float rollRate;
        float yawRate;
        /** B-2 的俯仰通道钳制 ±90°：改成「点头」式往复（幅度 + 相位），不让机头顶死在竖直位置。 */
        boolean pitchOsc;
        float pitchAmp;
        float pitchPhase;
        /** 停稳后的残姿态（度）。 */
        float restPitch;
        float restRoll;
        /** 已触地（不再做空中积分）。 */
        boolean grounded;
        /** 第一次硬着陆的冲击演出已播。 */
        boolean impactSent;
        /** 已停稳（只剩姿态收敛）。 */
        boolean atRest;
    }

    /** 残骸是否走翻滚坠毁物理：三型喷气战斗机 + B-2 轰炸机。 */
    private static boolean tumbles(Entity vehicle) {
        return vehicle instanceof WreckBody
                && (vehicle instanceof J20Entity || vehicle instanceof F14Entity
                || vehicle instanceof F22Entity || vehicle instanceof B2BomberEntity);
    }

    /**
     * 空中一步：重力 + 二次阻力（显式欧拉，dt = 1 tick）。
     *
     * 阻力按合速度算（水平与竖直分量一起衰减），所以残骸保留击毁瞬间的惯性沿抛物线下坠，而不是被单独钉住竖直方向。
     * 重力必须在阻力之后减：写成 {@code (v−g)·(1−k|v|)} 时离散映射没有不动点（判别式 g²−4g/k < 0），速度会在终端值附近来回抖。
     */
    public static Vec3 airStep(Vec3 v) {
        double keep = 1.0D - Math.min(MAX_DRAG_STEP, AIR_DRAG * v.length());
        return new Vec3(v.x * keep, v.y * keep - GRAVITY, v.z * keep);
    }

    /** 触地一步：硬着陆按恢复系数反弹并损失大部分水平速度，软着陆直接转为地面滑行。 */
    public static Vec3 impactStep(Vec3 v, boolean hard) {
        if (hard) {
            return new Vec3(v.x * IMPACT_KEEP_HARD, -v.y * RESTITUTION, v.z * IMPACT_KEEP_HARD);
        }
        return new Vec3(v.x * IMPACT_KEEP_SOFT, 0.0D, v.z * IMPACT_KEEP_SOFT);
    }

    /** 地面滑行一步：水平摩擦。 */
    public static Vec3 slideStep(Vec3 v) {
        return new Vec3(v.x * GROUND_FRICTION, 0.0D, v.z * GROUND_FRICTION);
    }

    private WreckFx() {
    }

    /** 载具是否已经进入残骸状态（服务端残骸计时中，或同步血量 ≤ 0）。 */
    public static boolean isWrecked(Entity vehicle) {
        // 服务端：以残骸计时表为准，即使中途被维修回血，也必须烧完再爆炸。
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
     * 调用方负责把血量打到 0 / 弹射提示；这里统一兜底：J-20 / F-14 / F-22 的致命撞击路径可能还没扣血，由 {@code markWreckedForFx()} 同步归零并熄油门/加力。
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
        // 撞击来向必须在清零速度之前取：清零后再读只会得到 (0,0,0)，
        // 碎块就永远朝正上方飞。
        Vec3 v0 = vehicle.getDeltaMovement();
        Vec3 dir = impactDir(vehicle);
        State st = new State();
        st.tumble = tumbles(vehicle);
        if (st.tumble) {
            // 喷气式飞机：保留惯性，交给 tickTumble 积分
            st.vel = v0;
            st.grounded = vehicle.onGround();
            var rnd = vehicle.level().random;
            st.rollRate = (rnd.nextBoolean() ? 1.0F : -1.0F) * (3.0F + rnd.nextFloat() * 3.5F);
            st.pitchRate = (rnd.nextBoolean() ? 1.0F : -1.0F) * (0.8F + rnd.nextFloat() * 1.6F);
            st.yawRate = (rnd.nextBoolean() ? 1.0F : -1.0F) * (0.3F + rnd.nextFloat() * 0.9F);
            st.restPitch = -4.0F + rnd.nextFloat() * 10.0F;
            st.restRoll = (rnd.nextBoolean() ? 1.0F : -1.0F) * (6.0F + rnd.nextFloat() * 22.0F);
            st.pitchOsc = vehicle instanceof B2BomberEntity;
            st.pitchAmp = st.pitchRate;
            st.pitchPhase = rnd.nextFloat() * 6.2832F;
            vehicle.setDeltaMovement(v0);
        } else {
            vehicle.setDeltaMovement(Vec3.ZERO);
        }
        vehicle.setNoGravity(true);
        vehicle.setInvulnerable(true);
        WRECKS.put(vehicle, st);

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

        if (!(vehicle.level() instanceof ServerLevel sl)) {
            WRECKS.remove(vehicle);
            return;
        }

        if (st.tumble) {
            tickTumble(sl, vehicle, st);
        } else if (!vehicle.onGround()) {
            // 直升机 / 地面载具：空中残骸缓慢下坠；落地后停在原地燃烧（既有行为）
            Vec3 motion = vehicle.getDeltaMovement();
            double vy = Math.max(motion.y - 0.04D, -0.35D);
            vehicle.setDeltaMovement(0.0D, vy, 0.0D);
            vehicle.move(MoverType.SELF, vehicle.getDeltaMovement());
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

    /**
     * 喷气式飞机残骸的刚体推进（服务端权威，每 tick 一次）。
     *
     * 三段状态机
     * - 空中：{@link #airStep} 积分（惯性 + 重力 + 二次阻力）→ {@code move()} → 按体轴角速度翻滚；触地时按落地速度分「硬着陆」（反弹 + 首次落地冲击演出）与「软着陆」（转滑行）
     * - 滑行：水平摩擦衰减，同时姿态向「机腹贴地 + 残姿态」收敛；滑出地形边缘则回到空中
     * - 停稳：不再位移，只收敛姿态
     *
     * 姿态只经 {@link WreckBody} 写回既有同步槽，不新增槽；客户端在残骸态只读同步位置 / 姿态，不参与预测。
     */
    private static void tickTumble(ServerLevel sl, Entity vehicle, State st) {
        WreckBody body = (WreckBody) vehicle;
        Vec3 v = st.vel;
        if (st.atRest) {
            body.wreckSettle(SETTLE_REST, st.restPitch, st.restRoll);
            return;
        }
        if (!st.grounded) {
            Vec3 before = v;
            v = airStep(before);
            vehicle.setDeltaMovement(v);
            vehicle.move(MoverType.SELF, v);
            if (st.pitchOsc) {
                st.pitchPhase += PITCH_OSC_STEP;
                st.pitchRate = st.pitchAmp * (float) Math.cos(st.pitchPhase);
            }
            body.wreckRotate(st.pitchRate, st.rollRate, st.yawRate);
            boolean landed = vehicle.onGround() || (vehicle.verticalCollision && v.y < 0.0D);
            if (landed) {
                boolean hard = before.y < -HARD_IMPACT;
                if (hard && !st.impactSent) {
                    st.impactSent = true;
                    Vec3 at = vehicle.position();
                    WeaponFxBus.queueWreckFx(sl, at, before.normalize(),
                            WeaponFxBus.WRECK_BURST, burnRadius(vehicle));
                    sl.playSound(null, at.x, at.y, at.z, BOOM, SoundSource.NEUTRAL, 3.5F, 0.75F);
                }
                v = impactStep(before, hard);
                st.pitchRate *= IMPACT_SPIN_KEEP;
                st.pitchAmp *= IMPACT_SPIN_KEEP;
                st.rollRate *= IMPACT_SPIN_KEEP;
                st.yawRate *= IMPACT_SPIN_KEEP;
                if (!hard) {
                    st.grounded = true;
                }
            } else if (vehicle.horizontalCollision) {
                // 撞墙：水平速度被墙吃掉，只剩竖直分量继续掉
                v = new Vec3(0.0D, v.y, 0.0D);
            }
        } else {
            v = slideStep(v);
            if (v.horizontalDistanceSqr() < REST_SPEED_SQR) {
                v = Vec3.ZERO;
                st.atRest = true;
            }
            vehicle.setDeltaMovement(v);
            vehicle.move(MoverType.SELF, v);
            if (!vehicle.onGround()) {
                st.grounded = false;
            } else {
                body.wreckSettle(SETTLE_SLIDE, st.restPitch, st.restRoll);
            }
        }
        st.vel = v;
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
        if (vehicle instanceof Mh60Entity) {
            return 15 * 20;
        }
        if (vehicle instanceof Ah64Entity) {
            return 15 * 20;
        }
        return BURN_TICKS;
    }

    /**
     * 燃烧范围半径（格）：机体半翼展，不是半宽。
     *
     * 2026-12-11 校正：旧值里 F-22 走 {@code getBbWidth()*0.5} 兜底，而实体 hitbox 只有 5.5 宽、真实翼展 14，火焰只覆盖机身中线 2.75 格，机翼外侧 4 格不着火；B-2 的 8 格也
     * 不到 11 格半翼展。下面的常量直接来自烘焙网格包围盒（{@code entity/*_mesh.json} 的顶点统计），改模型时必须同步。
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
        if (vehicle instanceof Mh60Entity) {
            // 机身半宽 2.97（含发动机舱），旋翼盘不计
            return 4.5F;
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
     * 旧值统一 2.2 格，而 F-22 网格高 5.35、AH-64 3.76，垂尾与旋翼根本不在火里。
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
        if (vehicle instanceof Mh60Entity) {
            // 机身高度（不含尾桨顶端）
            return 4.7F;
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
