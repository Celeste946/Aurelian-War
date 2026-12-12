package chinese.steel.com.client.sound.tank;

import chinese.steel.com.audio.TankAudioSpec;
import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;

/**
 * 坦克的<b>持续态循环音</b>（引擎两层 / 履带 / 炮塔伺服共用）。
 *
 * <h2>为什么四种声音共用一个类</h2>
 * 它们的差异只有三处：音效 id、空间衰减、以及「多响」。判定与状态机都在
 * {@link TankAudioDirector} 里，这里只负责「把当帧算好的音量/音高交给声音引擎」。
 * 若给每种声音各写一个 Instance 类，改一处淡出逻辑就要改四遍。
 *
 * <h2>为什么必须 TickableSoundInstance，而不是反复 playSound</h2>
 * 循环素材是<b>连续</b>声源，且音量/音高要逐 tick 连续变化：
 * <ul>
 *   <li>{@code playSound} 每次重播都回到样本开头 → 周期性"咔"；</li>
 *   <li>"起步/停车"需要 3 tick 的淡入淡出 → 一次性播法做不出来。</li>
 * </ul>
 * {@code TickableSoundInstance} 的 {@code getVolume()/getPitch()} 每 tick 被
 * {@code SoundEngine.tickNonPaused()} 查询一次，天然支持连续映射。
 *
 * <h2>衰减</h2>
 * 一律 {@link SoundInstance.Attenuation#LINEAR} + {@code relative=false}：
 * 这是<b>世界音</b>，旁观者按距离听到。可听半径 =
 * {@code volume × attenuation_distance}（见 {@link TankAudioSpec} 类注释）。
 */
final class TankLoop extends AbstractSoundInstance implements TickableSoundInstance {

    /** 淡入淡出步进：3 tick 从 0 到满 —— 直接跳变会在起播/停播时"啪"。 */
    private static final float FADE_STEP = 1.0F / 3.0F;

    private final TankAudioSpec.Entry spec;
    private boolean stopped;
    private boolean playing;
    private float targetVolume;
    private float targetPitch;
    private float currentVolume;

    TankLoop(TankAudioSpec.Entry spec) {
        super(spec.event, spec.source, RandomSource.create());
        this.spec = spec;
        this.looping = true;
        this.attenuation = SoundInstance.Attenuation.LINEAR;
        this.relative = false;
        this.pitch = spec.slot.pitchMin;
        this.volume = 0.0F;
    }

    boolean isPlaying() {
        return this.playing && !this.stopped;
    }

    /** 已交给 {@code SoundManager.play}（不代表已出声：音量仍可为 0）。 */
    void markPlaying() {
        this.playing = true;
    }

    /** 已从 {@code SoundManager} 摘除；之后不可复用，必须新建实例。 */
    void markStopped() {
        this.stopped = true;
        this.playing = false;
    }

    /** 每 tick 由 Director 写入目标值与位置。 */
    void drive(double x, double y, double z, float volume, float pitch) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.targetVolume = Math.min(volume, this.spec.slot.volume);
        this.targetPitch = pitch;
    }

    /** 本 tick 不该出声：目标音量归零（走斜坡淡出，不立即 stop）。 */
    void release() {
        this.targetVolume = 0.0F;
    }

    /** 淡出已走完（可以真正停掉）。 */
    boolean finished() {
        return this.currentVolume <= 1.0E-4F && this.targetVolume <= 1.0E-4F;
    }

    @Override
    public boolean isStopped() {
        return this.stopped;
    }

    /**
     * <b>必须覆写为 true，否则整个循环层根本不会响。</b>
     *
     * <p>{@code SoundEngine.play()} 里有一段（字节码 187~210）：
     * <pre>
     *   if (soundInstance.getVolume() == 0.0F && !soundInstance.canStartSilent()) {
     *       LOGGER.warn("Skipped playing sound {}, volume was zero.", ...);
     *       return;
     *   }
     * </pre>
     * 而 {@code SoundInstance.canStartSilent()} 的默认实现是 {@code return false;}。
     *
     * <p>本类的音量是<b>从 0 淡入</b>的（避免起播时"啪"一下），所以 {@code play()}
     * 那一刻 {@code getVolume()} 恰好是 0 —— 不覆写就会被静默丢弃：
     * 实例进了 {@code SoundManager} 但没有 Channel，日志里只有一行
     * "Skipped playing sound ... volume was zero"，游戏里表现为
     * <b>引擎/履带/炮塔永远没声</b>，且不报错。
     */
    @Override
    public boolean canStartSilent() {
        return true;
    }

    @Override
    public void tick() {
        // ⚠️ 音量斜坡只在声音引擎的 tick 回调里推进。放进 getVolume() 会违反
        // "每帧可能被查多次"的假设（渲染循环也会读），斜坡速度会随帧率漂。
        if (this.currentVolume < this.targetVolume) {
            this.currentVolume = Math.min(this.targetVolume,
                    this.currentVolume + FADE_STEP * this.spec.slot.volume);
        } else if (this.currentVolume > this.targetVolume) {
            this.currentVolume = Math.max(this.targetVolume,
                    this.currentVolume - FADE_STEP * this.spec.slot.volume);
        }
    }

    @Override
    public float getVolume() {
        return this.currentVolume;
    }

    @Override
    public float getPitch() {
        return this.targetPitch;
    }
}
