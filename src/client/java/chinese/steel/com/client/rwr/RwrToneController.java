package chinese.steel.com.client.rwr;

import chinese.steel.com.registry.IcbmRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;

/**
 * RWR 告警音控制器：同一时刻只挂一个循环实例，等级变化时换文件。
 *
 * <h2>为什么这里是"机型无关"的</h2>
 * 输入只有 {@link RwrLevel} —— 它由 {@link RwrModel} 从<b>载具接口</b>推导，
 * 而 F-14 与 J-20 都实现了 {@code JetCockpit}。因此两个机型（以及以后任何
 * 实现该接口的载具）自动共用同一套 F-14 录音，<b>不需要按机型配置音色</b>。
 *
 * <p>反过来说：如果哪天要为某个机型换一套"更电子"的告警音，正确的切口是给
 * {@code JetCockpit} 加一个 {@code rwrVoice()} 之类的口子，而不是在这里写
 * {@code instanceof} 分支 —— 后者会让"加机型"重新变成改中枢。
 *
 * <h2>为什么只留一个实例</h2>
 * 等级是互斥状态（不可能同时"被搜索"和"被锁定"）。同时挂多个循环会让
 * 低等级音在高等级下继续响，听起来像两个系统在互相打架。
 */
final class RwrToneController {

    /** 座舱告警的基准音量：文件本身已按等级做过 RMS 分级，这里不再加增益。 */
    private static final float VOLUME = 0.95F;

    private static Instance active;
    private static RwrLevel activeLevel = RwrLevel.CLEAR;

    private RwrToneController() {
    }

    /** 每 tick 调用一次；等级不变时什么都不做。 */
    static void update(RwrLevel level) {
        boolean alive = active != null && !active.isStopped();
        if (level == activeLevel && alive) {
            return;
        }
        stop();
        activeLevel = level;
        if (level == RwrLevel.CLEAR) {
            return;
        }
        SoundEvent event = switch (level) {
            case SEARCH -> IcbmRegistry.RWR_SEARCH;
            case TRACK -> IcbmRegistry.RWR_TRACK;
            case LOCK -> IcbmRegistry.RWR_LOCK;
            case LAUNCH -> IcbmRegistry.RWR_LAUNCH;
            case CLEAR -> null;
        };
        if (event == null) {
            return;
        }
        active = new Instance(event);
        Minecraft.getInstance().getSoundManager().play(active);
    }

    /** 离机 / 换载具：连等级状态一起清掉，否则再次上机会误判"等级没变"。 */
    static void reset() {
        stop();
        activeLevel = RwrLevel.CLEAR;
    }

    private static void stop() {
        if (active == null) {
            return;
        }
        if (Minecraft.getInstance().getSoundManager() != null) {
            Minecraft.getInstance().getSoundManager().stop(active);
        }
        active.stop();
        active = null;
    }

    /**
     * 座舱音：{@code relative = true} + {@code Attenuation.NONE}
     * —— 固定在听者位置、不随距离衰减。RWR 是耳机里的告警，不是世界声源。
     */
    private static final class Instance extends AbstractSoundInstance
            implements TickableSoundInstance {

        private boolean stopped;

        Instance(SoundEvent event) {
            super(event, SoundSource.PLAYERS, RandomSource.create());
            this.looping = true;
            this.relative = true;
            this.attenuation = SoundInstance.Attenuation.NONE;
            this.volume = VOLUME;
            this.pitch = 1.0F;
        }

        @Override
        public boolean isStopped() {
            return this.stopped;
        }

        @Override
        public void tick() {
            // 等级切换由 controller 负责，实例本身无需推进状态
        }

        void stop() {
            this.stopped = true;
        }
    }
}
