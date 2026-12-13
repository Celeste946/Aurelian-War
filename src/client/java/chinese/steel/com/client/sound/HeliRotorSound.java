package chinese.steel.com.client.sound;

import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.registry.IcbmRegistry;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * AH-64 / MH-60M 旋翼循环音：每架直升机一个常驻 {@link TickableSoundInstance}。
 *
 * 旋翼是连续声源，且音量/音高要随转速实时变化。用 `playSound` 反复播会在每次重播时回到样本开头（听到周期性"咔"），而且无法做连续的音量渐变。`TickableSoundInstance` 的
 * {@code getVolume()/getPitch()} 每 tick 被声音引擎查询一次，天然支持"转速→响度/音高"的连续映射。
 *
 * {@code Ah64Entity} 在 {@code src/main}，与客户端源集分离，主源集不能引用 {@code client.*} 的类。因此改由客户端全局 tick 扫描，与 {@code RwrModel} 同一套做法。
 *
 * 音高映射的取舍
 * 真实旋翼的"音高"主要是桨叶通过频率（本素材实测 17.2 Hz）。用重采样拉音高会同时改变音色（花栗鼠效应），但在 0.72~1.12 这个窄区间内听感正好对应"起转/满转"，比换多个采样便宜得多。
 *
 * 距离衰减为什么不用原版线性模型（2026-12-12 修复「第三人称只有某些角度听得到旋翼」）
 * 原版世界音的监听者是 <b>主相机</b>（{@code SoundEngine#updateSource(Camera)}），而 {@code Attenuation.LINEAR} 的可听半径是
 * {@code 16 × max(音量, 1)} ≈ 18.4 格。本模组的第三人称机位被拉到 12 格（AH-64）/ 20 格（MH-60M），后者已经超出半径：
 * 相机不撞地形时整段静音，只有相机被地形夹近的某些**角度**才突然有声 —— 这正是玩家看到的现象。
 * 这里改成 {@code Attenuation.NONE}（只关掉 OpenAL 的距离模型，循环音 {@code relative=false}，声像仍随世界坐标左右定位），
 * 再由 {@link Instance#follow} 按「玩家耳边 → 旋翼」的距离自己算增益：机内第三人称始终满音量，机外玩家仍有正常远近衰减。
 */
public final class HeliRotorSound {

    /** 低于此转速视为停车：停止发声（也避免 0 转速时挂一个静音实例）。 */
    private static final float MIN_RPM = 0.04F;
    /** 满转时的基准音量。 */
    private static final float MAX_VOLUME = 1.15F;
    /** 音高区间：起转 0.72 → 满转 1.12。 */
    private static final float PITCH_MIN = 0.72F;
    private static final float PITCH_SPAN = 0.40F;
    /** 满音量半径（格）：覆盖 MH-60M 的 20 格第三人称机位，机内不再因相机后撤而衰减。 */
    private static final double FULL_VOLUME_RANGE = 24.0D;
    /** 可听半径（格）：超出后完全静音（{@code Attenuation.NONE} 不再替我们做距离裁剪）。 */
    private static final double AUDIBLE_RANGE = 128.0D;
    /** 声源相对机体原点的抬高（格）：旋翼在机身上方，别把声源闷在舱内。 */
    private static final double ROTOR_SOUND_LIFT = 1.2D;

    private static final Map<Integer, Instance> ACTIVE = new HashMap<>();

    private HeliRotorSound() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(HeliRotorSound::tick);
    }

    private static void tick(Minecraft mc) {
        if (mc.level == null) {
            stopAll(mc);
            return;
        }
        // 距离增益以「玩家耳边」为基准，而不是声音引擎的相机监听者：第三人称相机会被拉到 12/20 格，
        // 用它算距离会把机内旋翼声一并衰减掉（见类注释）。
        Vec3 listener = mc.player != null
                ? mc.player.getEyePosition()
                : mc.gameRenderer.getMainCamera().getPosition();
        Set<Integer> seen = new HashSet<>();
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (!(e instanceof Ah64Entity heli) || heli.isRemoved()) {
                continue;
            }
            float rpm = heli.rotorRpmForSound();
            if (rpm < MIN_RPM) {
                continue;
            }
            double dx = listener.x - heli.getX();
            double dy = listener.y - (heli.getY() + ROTOR_SOUND_LIFT);
            double dz = listener.z - heli.getZ();
            if (dx * dx + dy * dy + dz * dz > AUDIBLE_RANGE * AUDIBLE_RANGE) {
                continue;   // 超出可听半径：停掉实例，别让远处的直升机白占声道
            }
            seen.add(heli.getId());
            Instance inst = ACTIVE.get(heli.getId());
            if (inst == null) {
                inst = new Instance(heli);
                ACTIVE.put(heli.getId(), inst);
                mc.getSoundManager().play(inst);
            }
            inst.follow(heli, rpm, listener);
        }
        ACTIVE.entrySet().removeIf(entry -> {
            if (seen.contains(entry.getKey())) {
                return false;
            }
            entry.getValue().stop();
            return true;
        });
    }

    private static void stopAll(Minecraft mc) {
        for (Instance inst : ACTIVE.values()) {
            inst.stop();
        }
        ACTIVE.clear();
    }

    private static final class Instance extends AbstractSoundInstance
            implements TickableSoundInstance {

        private boolean stopped;
        private float rpm = 1.0F;
        /** 距离增益 0..1（由 {@link #follow} 每 tick 按玩家耳边距离写入）。 */
        private float distanceGain = 1.0F;

        Instance(Ah64Entity heli) {
            super(IcbmRegistry.HELI_ROTOR, SoundSource.NEUTRAL, RandomSource.create());
            this.looping = true;
            // 不用 LINEAR：原版线性衰减以主相机为监听者、可听半径只有 16×音量 ≈ 18.4 格，
            // 第三人称机位（AH-64 12 格 / MH-60M 20 格）会被整段裁掉。距离增益改由 distanceGain 自己算。
            this.attenuation = SoundInstance.Attenuation.NONE;
            this.relative = false;                                  // 世界音：声像仍随声源坐标定位
            this.volume = 0.0F;
            this.pitch = 1.0F;
            this.x = heli.getX();
            this.y = heli.getY() + ROTOR_SOUND_LIFT;
            this.z = heli.getZ();
        }

        void follow(Ah64Entity heli, float rpm, Vec3 listener) {
            this.rpm = rpm;
            this.x = heli.getX();
            this.y = heli.getY() + ROTOR_SOUND_LIFT;     // 旋翼在机身上方，抬高声源
            this.z = heli.getZ();
            double dx = listener.x - this.x;
            double dy = listener.y - this.y;
            double dz = listener.z - this.z;
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double fade = (dist - FULL_VOLUME_RANGE) / (AUDIBLE_RANGE - FULL_VOLUME_RANGE);
            this.distanceGain = (float) Mth.clamp(1.0D - fade, 0.0D, 1.0D);
        }

        @Override
        public boolean isStopped() {
            return this.stopped;
        }

        @Override
        public void tick() {
            // 位置与转速由 follow() 每 tick 写入；这里无需推进状态
        }

        @Override
        public float getVolume() {
            // 线性映射即可：声音引擎每 tick 查一次，斜坡自然平滑
            return MAX_VOLUME * this.rpm * this.distanceGain;
        }

        @Override
        public float getPitch() {
            return PITCH_MIN + PITCH_SPAN * this.rpm;
        }

        void stop() {
            this.stopped = true;
        }
    }
}
