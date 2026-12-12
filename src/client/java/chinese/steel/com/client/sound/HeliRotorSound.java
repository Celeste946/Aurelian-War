package chinese.steel.com.client.sound;

import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.registry.IcbmRegistry;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * AH-64 旋翼循环音：每架直升机一个常驻 {@link TickableSoundInstance}。
 *
 * <h2>为什么必须用循环实例，而不是反复 playSound</h2>
 * 旋翼是<b>连续</b>声源，且音量/音高要随转速实时变化。用 `playSound` 反复播会在每次
 * 重播时回到样本开头（听到周期性"咔"），而且无法做连续的音量渐变。
 * `TickableSoundInstance` 的 {@code getVolume()/getPitch()} 每 tick 被声音引擎查询一次，
 * 天然支持"转速→响度/音高"的连续映射。
 *
 * <h2>为什么扫描实体而不是挂在实体 tick 里</h2>
 * {@code Ah64Entity} 在 {@code src/main}，与客户端源集分离 —— 主源集不能引用
 * {@code client.*} 的类。因此改由客户端全局 tick 扫描，与 {@code RwrModel} 同一套做法。
 *
 * <h2>音高映射的取舍</h2>
 * 真实旋翼的"音高"主要是<b>桨叶通过频率</b>（本素材实测 17.2 Hz）。
 * 用重采样拉音高会同时改变音色（花栗鼠效应），但在 0.72~1.12 这个窄区间内
 * 听感正好对应"起转/满转"，比换多个采样便宜得多。
 */
public final class HeliRotorSound {

    /** 低于此转速视为停车：停止发声（也避免 0 转速时挂一个静音实例）。 */
    private static final float MIN_RPM = 0.04F;
    /** 满转时的基准音量。 */
    private static final float MAX_VOLUME = 1.15F;
    /** 音高区间：起转 0.72 → 满转 1.12。 */
    private static final float PITCH_MIN = 0.72F;
    private static final float PITCH_SPAN = 0.40F;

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
        Set<Integer> seen = new HashSet<>();
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (!(e instanceof Ah64Entity heli) || heli.isRemoved()) {
                continue;
            }
            float rpm = heli.rotorRpmForSound();
            if (rpm < MIN_RPM) {
                continue;
            }
            seen.add(heli.getId());
            Instance inst = ACTIVE.get(heli.getId());
            if (inst == null) {
                inst = new Instance(heli);
                ACTIVE.put(heli.getId(), inst);
                mc.getSoundManager().play(inst);
            }
            inst.follow(heli, rpm);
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

        Instance(Ah64Entity heli) {
            super(IcbmRegistry.HELI_ROTOR, SoundSource.NEUTRAL, RandomSource.create());
            this.looping = true;
            this.attenuation = SoundInstance.Attenuation.LINEAR;   // 世界音：随距离衰减
            this.relative = false;
            this.volume = 0.0F;
            this.pitch = 1.0F;
            this.x = heli.getX();
            this.y = heli.getY();
            this.z = heli.getZ();
        }

        void follow(Ah64Entity heli, float rpm) {
            this.rpm = rpm;
            this.x = heli.getX();
            this.y = heli.getY() + 1.2D;     // 旋翼在机身上方，抬高声源
            this.z = heli.getZ();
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
            return MAX_VOLUME * this.rpm;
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
