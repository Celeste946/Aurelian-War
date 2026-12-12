package chinese.steel.com.client.sound.tank;

import chinese.steel.com.audio.TankAudioSpec;
import chinese.steel.com.audio.TankAudioState;
import chinese.steel.com.client.ClientEntityIndex;
import chinese.steel.com.entity.tank.M1A2Entity;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * <b>坦克音频导演</b>：每辆 M1A2 一组持续态循环音，逐 tick 更新音量/音高。
 *
 * <h2>职责边界（四层严格分开）</h2>
 * <pre>
 *   TankAudioState（主源集）   实体状态 → 三个负载 0..1        不做音频
 *   TankAudioSpec （主源集）   规格表：衰减/音量/音高/循环方式   不做判定
 *   TankAudioDirector（本类）  谁该响、几层、何时淡出            不做 DSP
 *   TankLoop                  把音量交给声音引擎                不做判定
 * </pre>
 *
 * <h2>为什么在客户端全局 tick 扫描，而不是挂在实体 tick 里</h2>
 * {@code M1A2Entity} 在 {@code src/main}，主源集不能引用 {@code client.*}。
 * 与 {@code HeliRotorSound} / {@code J20EngineSound} 同一套做法：客户端扫描
 * {@link ClientEntityIndex}（每 tick 只建一次快照）。
 *
 * <h2>实例预算</h2>
 * 每辆坦克最多 <b>4 个</b> tickable 实例：怠速、加速、履带、炮塔。
 * 稳态实际只有 2~3 个（停下时加速层与履带层淡出、炮塔不转时伺服淡出）。
 * 超过 {@value #CULL_DISTANCE} 格直接停掉全部实例 —— {@code SoundEngine}
 * 每 tick 遍历所有 tickable，远处的坦克不该占这个循环。
 *
 * <h2>事件音不在这里</h2>
 * 开火 / 命中 / 刹车 / 启停都是<b>服务端</b> {@code Level.playSound}：
 * 那是唯一知道"真的开了一炮"的地方，也是唯一能广播给附近玩家的地方。
 * 客户端若也播一遍，多人游戏里就是双重音。
 */
public final class TankAudioDirector {

    /** 超过此距离（格）停掉该坦克的所有循环音。 */
    private static final float CULL_DISTANCE = 64.0F;
    /** 炮塔"在转"的死区（度/tick）：低于它只是伺服抖动。 */
    private static final float SLEW_DEADBAND = TankAudioState.SLEW_DEADBAND;
    /** 停转后仍保持伺服音若干 tick，避免 1 tick 的间隙造成"咔"。 */
    private static final int SLEW_HOLD_TICKS = 2;
    /** 履带/引擎出声阈值（负载低于它视为停）。 */
    private static final float AUDIBLE_LOAD = 0.02F;

    private static final Map<Integer, Rig> ACTIVE = new HashMap<>();

    private TankAudioDirector() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(TankAudioDirector::tick);
    }

    private static void tick(Minecraft mc) {
        if (mc.level == null || mc.player == null) {
            stopAll(mc);
            return;
        }
        Set<Integer> seen = new HashSet<>();
        for (Entity e : ClientEntityIndex.all()) {
            if (!(e instanceof M1A2Entity tank) || tank.isRemoved()) {
                continue;
            }
            // 残骸不再有任何机械声：引擎停转、履带不动，燃烧声由 WreckFx 负责。
            // 不在这里排除的话，残骸会带着"还在跑"的履带层烧 15 秒。
            if (chinese.steel.com.entity.WreckFx.isWrecked(tank)) {
                continue;
            }
            double dx = tank.getX() - mc.player.getX();
            double dy = tank.getY() - mc.player.getY();
            double dz = tank.getZ() - mc.player.getZ();
            if (dx * dx + dy * dy + dz * dz > CULL_DISTANCE * CULL_DISTANCE) {
                continue;
            }
            seen.add(tank.getId());
            Rig rig = ACTIVE.get(tank.getId());
            if (rig == null) {
                rig = new Rig();
                ACTIVE.put(tank.getId(), rig);
            }
            rig.update(mc, tank);
        }
        ACTIVE.entrySet().removeIf(entry -> {
            if (seen.contains(entry.getKey())) {
                return false;
            }
            entry.getValue().stop(mc);
            return true;
        });
    }

    private static void stopAll(Minecraft mc) {
        for (Rig rig : ACTIVE.values()) {
            rig.stop(mc);
        }
        ACTIVE.clear();
    }

    /** 一辆坦克的一组实例 + 上帧状态。 */
    private static final class Rig {
        private TankLoop idle;
        private TankLoop rev;
        private TankLoop track;
        private TankLoop slew;

        private float prevSpeed = Float.NaN;
        private float prevTurretYaw = Float.NaN;
        private float prevGunPitch = Float.NaN;
        private int slewHold;

        void update(Minecraft mc, M1A2Entity tank) {
            TankAudioState.Frame frame = TankAudioState.of(tank, this.prevSpeed);
            this.prevSpeed = frame.speed;

            float[] eng = TankAudioSpec.engineParams(frame.engineLoad);
            double ax = tank.getX();
            // 引擎在车体中部，抬高 1 格避免"闷在底盘里"
            double ay = tank.getY() + 1.0D;

            // ---- 引擎两层：权重和恒为 1，负载只做音高修饰 ----
            //
            // ⚠️ 两层一旦起播就**常驻到引擎停转**，不按音量是否归零摘除。
            // 早期版本按 `eng[0] > 阈值` 决定怠速层的去留，结果在"接近满速"
            // 时负载在 0.98~1.00 抖动：怠速权重归零 → 淡出 → 摘除 → 下一 tick
            // 权重又 0.02 → 重建。每 4 tick 重启一次采样，听感是持续的"咔哒"。
            // 常驻的代价只是两个 tickable 实例（预算 4 之内），换来的是零重启。
            if (frame.engineRunning) {
                this.idle = this.ensure(mc, this.idle, TankAudioSpec.ENGINE_IDLE);
                this.rev = this.ensure(mc, this.rev, TankAudioSpec.ENGINE_REV);
                this.idle.drive(ax, ay, tank.getZ(), eng[0], eng[1]);
                this.rev.drive(ax, ay, tank.getZ(), eng[2], eng[3]);
            } else {
                this.idle = this.release(mc, this.idle);
                this.rev = this.release(mc, this.rev);
            }

            // ---- 履带：速度/转向取大者；停下后淡出 ----
            if (frame.trackLoad > AUDIBLE_LOAD) {
                this.track = this.ensure(mc, this.track, TankAudioSpec.TRACK_ROLL);
                float[] trk = TankAudioSpec.trackParams(frame.trackLoad);
                this.track.drive(ax, tank.getY() + 0.35D, tank.getZ(), trk[0], trk[1]);
            } else {
                this.track = this.release(mc, this.track);
            }

            // ---- 炮塔伺服：角速度超过死区才响，停转后保持 2 tick 再淡 ----
            float yawNow = tank.turretYaw(1.0F);
            float pitchNow = tank.gunPitch(1.0F);
            float yawRate = Float.isNaN(this.prevTurretYaw)
                    ? 0.0F : Mth.wrapDegrees(yawNow - this.prevTurretYaw);
            float pitchRate = Float.isNaN(this.prevGunPitch)
                    ? 0.0F : pitchNow - this.prevGunPitch;
            this.prevTurretYaw = yawNow;
            this.prevGunPitch = pitchNow;

            if (Math.max(Math.abs(yawRate), Math.abs(pitchRate)) > SLEW_DEADBAND) {
                this.slewHold = SLEW_HOLD_TICKS;
            } else if (this.slewHold > 0) {
                this.slewHold--;
            }
            if (this.slewHold > 0) {
                this.slew = this.ensure(mc, this.slew, TankAudioSpec.TURRET_SLEW);
                float[] sl = TankAudioSpec.slewParams(
                        TankAudioState.slewLoad(yawRate, pitchRate));
                // 炮塔顶面 ≈ y+1.9，声源放这里，仰视/俯视时的方位感才对
                this.slew.drive(ax, tank.getY() + 1.9D, tank.getZ() + 0.5D, sl[0], sl[1]);
            } else {
                this.slew = this.release(mc, this.slew);
            }
        }

        /** 取实例；若已淡出并被摘除则新建（实例不可复用，见 TankLoop.markStopped）。 */
        private TankLoop ensure(Minecraft mc, TankLoop loop, TankAudioSpec.Entry spec) {
            if (loop == null || loop.isStopped()) {
                loop = new TankLoop(spec);
                loop.markPlaying();
                mc.getSoundManager().play(loop);
            }
            return loop;
        }

        /** 归零目标音量；淡出走完后摘除并置 null。 */
        private TankLoop release(Minecraft mc, TankLoop loop) {
            if (loop == null) {
                return null;
            }
            loop.release();
            if (loop.finished()) {
                loop.markStopped();
                mc.getSoundManager().stop(loop);
                return null;
            }
            return loop;
        }

        void stop(Minecraft mc) {
            for (TankLoop loop : new TankLoop[]{this.idle, this.rev, this.track, this.slew}) {
                if (loop != null) {
                    loop.markStopped();
                    mc.getSoundManager().stop(loop);
                }
            }
            this.idle = null;
            this.rev = null;
            this.track = null;
            this.slew = null;
        }
    }
}
