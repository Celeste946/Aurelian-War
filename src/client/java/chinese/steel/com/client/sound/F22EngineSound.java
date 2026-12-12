package chinese.steel.com.client.sound;

import chinese.steel.com.entity.F22Entity;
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

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * F-22 发动机循环音：每架 F-22 一个常驻 {@link TickableSoundInstance}，素材 94 s 整段循环。
 *
 * <h2>为什么必须是循环实例</h2>
 * 素材是一段<b>连续的发动机轰鸣</b>，不是「一次启动声」。用 {@code playSound} 反复触发
 * 每次都会回到素材开头，叠起来是相位噪声；而 {@code TickableSoundInstance} 的
 * {@code getVolume()/getPitch()} 每 tick 被声音引擎查询一次，天然支持
 * 「油门 → 响度/音高」的连续映射。
 *
 * <h2>负载的定义</h2>
 * {@code load = max(油门, 速度×0.8)}：只用油门的话，收油门俯冲（油门 0、速度 3 格/tick）
 * 会突然静音；只用速度的话，地面试车（油门 0.6、速度 0）又没声。两者取大即可覆盖
 * 「滑行 / 爬升 / 俯冲 / 加力」四种状态。
 *
 * <h2>为什么要有淡出</h2>
 * 停机（落地 + 油门 0）时直接 stop 会在循环点上「咔」一下。{@value #FADE_TICKS} tick
 * 线性淡出后销毁，代价是 200 ms 的延迟 —— 对发动机停转来说是合理的听感。
 */
public final class F22EngineSound {

    /** 低于此负载视为停车（配合 onGround 判定）。 */
    private static final float MIN_LOAD = 0.02F;
    /** 怠速音量（滑行/待机时的底噪）。 */
    private static final float IDLE_VOLUME = 0.42F;
    /** 满载（油门 100%）时在怠速之上叠加的音量。 */
    private static final float SPAN_VOLUME = 0.75F;
    /** 加力燃烧室的额外音量与音高。 */
    private static final float AB_BOOST = 0.10F;
    private static final float AB_PITCH = 0.05F;
    /** 音高区间：怠速 0.82 → 满载 1.20。 */
    private static final float PITCH_MIN = 0.82F;
    private static final float PITCH_SPAN = 0.38F;
    /** 停车淡出 tick 数。 */
    private static final int FADE_TICKS = 4;
    /** 速度换算成负载的系数（格/tick → 0..1）。 */
    private static final double SPEED_TO_LOAD = 0.8D;

    private static final Map<Integer, Instance> ACTIVE = new HashMap<>();

    private F22EngineSound() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(F22EngineSound::tick);
    }

    private static void tick(Minecraft mc) {
        if (mc.level == null) {
            stopAll();
            return;
        }
        Set<Integer> seen = new HashSet<>();
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (!(e instanceof F22Entity jet) || jet.isRemoved()
                    || jet.getHealth() <= 0.0F) {
                continue;
            }
            float throttle = Mth.clamp(jet.getThrottle(), 0.0F, 1.0F);
            float speed = (float) Math.min(1.0D, jet.getDeltaMovement().length() * SPEED_TO_LOAD);
            float load = Math.max(throttle, speed);
            // 落地且油门归零 = 停车：不出声（地面停放的 F-22 不该一直嗡嗡响）
            if (load < MIN_LOAD && jet.onGround()) {
                continue;
            }
            seen.add(jet.getId());
            Instance inst = ACTIVE.get(jet.getId());
            if (inst == null) {
                inst = new Instance();
                ACTIVE.put(jet.getId(), inst);
                inst.follow(jet, load, jet.isAfterburnerOn());
                mc.getSoundManager().play(inst);
            } else {
                inst.follow(jet, load, jet.isAfterburnerOn());
            }
            inst.hold();
        }
        ACTIVE.entrySet().removeIf(entry -> {
            Instance inst = entry.getValue();
            if (seen.contains(entry.getKey())) {
                return false;
            }
            return inst.release();      // 淡出完成后返回 true，从表里移除
        });
    }

    private static void stopAll() {
        for (Instance inst : ACTIVE.values()) {
            inst.halt();
        }
        ACTIVE.clear();
    }

    private static final class Instance extends AbstractSoundInstance
            implements TickableSoundInstance {

        private boolean stopped;
        private boolean afterburner;
        private float load;
        private float gain = 1.0F;

        Instance() {
            super(IcbmRegistry.J20_ENGINE, SoundSource.NEUTRAL, RandomSource.create());
            this.looping = true;                                    // 94 s 整段循环
            this.attenuation = SoundInstance.Attenuation.LINEAR;    // 世界音：随距离衰减
            this.relative = false;
            this.volume = 1.0F;
            this.pitch = PITCH_MIN;
        }

        void follow(F22Entity jet, float load, boolean afterburner) {
            this.load = Mth.clamp(load, 0.0F, 1.0F);
            this.x = jet.getX();
            this.y = jet.getY() + 1.0D;     // 发动机在机身中部，抬高一点避免闷在机体里
            this.z = jet.getZ();
            this.afterburner = afterburner;
        }

        /** 本 tick 仍在响：取消淡出。 */
        void hold() {
            this.gain = 1.0F;
        }

        /** 本 tick 不在响：淡出；返回 true 表示已完全停止。 */
        boolean release() {
            this.gain -= 1.0F / FADE_TICKS;
            if (this.gain <= 0.0F) {
                this.gain = 0.0F;
                this.stopped = true;
                return true;
            }
            return false;
        }

        void halt() {
            this.stopped = true;
        }

        @Override
        public boolean isStopped() {
            return this.stopped;
        }

        @Override
        public void tick() {
            // 位置/负载由 F22EngineSound.tick 每 tick 推进（引擎调度时机不保证早于客户端 tick）
        }

        @Override
        public float getVolume() {
            float v = IDLE_VOLUME + SPAN_VOLUME * this.load;
            if (this.afterburner) {
                v += AB_BOOST;
            }
            return v * this.gain;
        }

        @Override
        public float getPitch() {
            return PITCH_MIN + PITCH_SPAN * this.load + (this.afterburner ? AB_PITCH : 0.0F);
        }
    }
}
