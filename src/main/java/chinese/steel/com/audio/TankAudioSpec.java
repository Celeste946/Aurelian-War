package chinese.steel.com.audio;

import chinese.steel.com.registry.IcbmRegistry;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;

/**
 * <b>坦克音频规格表（唯一真源）</b>：把 {@link TankAudioTuning} 的数值槽位绑定到
 * {@code SoundEvent}，并提供播放参数的换算函数。
 *
 * <h2>空间衰减的机制（用字节码核实过，不是假设）</h2>
 * 1.20.1 的 {@code sounds.json} 支持每音效独立字段 {@code attenuation_distance}
 * （{@code SoundEventRegistrationSerializer} 里默认 <b>16</b>，本模组逐条显式写出）。
 * {@code SoundEngine.play()} 取
 * <pre>
 *   range = soundInstance.getVolume() × sound.getAttenuationDistance()
 * </pre>
 * 交给 OpenAL 的<b>线性距离模型</b>（{@code Channel.linearAttenuation(range)}，
 * AL_LINEAR_DISTANCE + ROLLOFF 1.0）：音量在 〔1, range〕 格之间线性降到 0，
 * 超过 range 完全静音。
 *
 * <p>所以「空间衰减参数」是二元组，两个数都在 {@link TankAudioTuning} 与
 * {@code sounds.json} 里各写一份，由 {@code tools/tank_audio_probe.py} 交叉校验。
 * 只改 volume 会同时改「近处多响」与「多远能听见」；改 attenuation_distance
 * 只改后者 —— 炮声要"远处也像闷雷"，靠拉 distance，不是把 volume 拉到 20。
 *
 * <h2>音量分层（L0–L3）</h2>
 * <pre>
 *   L0 引擎床   engine_idle ≤ 0.85 / engine_rev ≤ 0.95（权重和恒为 1）
 *   L1 履带     track_roll ≤ 0.85
 *   L2 炮塔     turret_slew ≤ 0.60
 *   L3 事件     cannon 3.00 / impact 2.60 / brake 1.10 / start·stop 0.90
 * </pre>
 * L0–L2 是<b>持续态</b>，必须能叠在一起；L3 是<b>事件</b>，峰值要压过 L0–L2
 * 至少 10 dB 才不会被掩蔽（引擎床 RMS −19，炮声峰值 −0.5 ⇒ 差 18 dB）。
 * 若哪天把引擎抬到 −12，炮声必须跟着抬，否则行进中听不见自己开炮。
 *
 * <h2>为什么引擎要两层而不是一层变调</h2>
 * {@code getPitch()} 是重采样：音高一变，共振峰跟着变，拉到 1.4 就是花栗鼠。
 * 怠速与加速在<b>音色</b>上本来就不同（涡轮啸叫 1.15 kHz vs 1.75 kHz、中频厚度差
 * 一倍），拆两层做交叉淡化，音高只做 ±10~25% 的修饰。
 */
public final class TankAudioSpec {

    /** 槽位 + 运行时音效事件。 */
    public static final class Entry {
        public final TankAudioTuning.Slot slot;
        public final SoundEvent event;
        public final SoundSource source;

        Entry(TankAudioTuning.Slot slot, SoundEvent event, SoundSource source) {
            this.slot = slot;
            this.event = event;
            this.source = source;
        }

        public String id() {
            return this.slot.id;
        }

        public TankAudioTuning.Mode mode() {
            return this.slot.mode;
        }

        public TankAudioTuning.Trigger trigger() {
            return this.slot.trigger;
        }

        public float volume() {
            return this.slot.volume;
        }

        public float audibleRadius() {
            return this.slot.audibleRadius();
        }
    }

    public static final Entry ENGINE_IDLE =
            new Entry(TankAudioTuning.ENGINE_IDLE, IcbmRegistry.TANK_ENGINE_IDLE,
                    SoundSource.NEUTRAL);
    public static final Entry ENGINE_REV =
            new Entry(TankAudioTuning.ENGINE_REV, IcbmRegistry.TANK_ENGINE_REV,
                    SoundSource.NEUTRAL);
    public static final Entry TRACK_ROLL =
            new Entry(TankAudioTuning.TRACK_ROLL, IcbmRegistry.TANK_TRACK_ROLL,
                    SoundSource.NEUTRAL);
    public static final Entry TURRET_SLEW =
            new Entry(TankAudioTuning.TURRET_SLEW, IcbmRegistry.TANK_TURRET_SLEW,
                    SoundSource.NEUTRAL);
    public static final Entry CANNON_FIRE =
            new Entry(TankAudioTuning.CANNON_FIRE, IcbmRegistry.TANK_CANNON_FIRE,
                    SoundSource.NEUTRAL);
    public static final Entry IMPACT =
            new Entry(TankAudioTuning.IMPACT, IcbmRegistry.TANK_IMPACT_EXPLODE,
                    SoundSource.NEUTRAL);
    public static final Entry BRAKE =
            new Entry(TankAudioTuning.BRAKE, IcbmRegistry.TANK_BRAKE, SoundSource.NEUTRAL);
    public static final Entry ENGINE_START =
            new Entry(TankAudioTuning.ENGINE_START, IcbmRegistry.TANK_ENGINE_START,
                    SoundSource.NEUTRAL);
    public static final Entry ENGINE_STOP =
            new Entry(TankAudioTuning.ENGINE_STOP, IcbmRegistry.TANK_ENGINE_STOP,
                    SoundSource.NEUTRAL);

    public static final Entry[] ALL = {
            ENGINE_IDLE, ENGINE_REV, TRACK_ROLL, TURRET_SLEW,
            CANNON_FIRE, IMPACT, BRAKE, ENGINE_START, ENGINE_STOP
    };

    private TankAudioSpec() {
    }

    /** 引擎双层交叉淡化权重：返回 {@code {idle, rev}}，和恒为 1。 */
    public static float[] engineWeights(float load) {
        float l = Mth.clamp(load, 0.0F, 1.0F);
        return new float[]{1.0F - l, l};
    }

    /** 履带播放参数：{@code {volume, pitch}}。 */
    public static float[] trackParams(float trackLoad) {
        float t = Mth.clamp(trackLoad, 0.0F, 1.0F);
        return new float[]{TankAudioTuning.TRACK_ROLL.volume * t,
                Mth.lerp(t, TankAudioTuning.TRACK_ROLL.pitchMin,
                        TankAudioTuning.TRACK_ROLL.pitchMax)};
    }

    /** 炮塔伺服播放参数：{@code {volume, pitch}}。 */
    public static float[] slewParams(float slewLoad) {
        float s = Mth.clamp(slewLoad, 0.0F, 1.0F);
        return new float[]{TankAudioTuning.TURRET_SLEW.volume * s,
                Mth.lerp(s, TankAudioTuning.TURRET_SLEW.pitchMin,
                        TankAudioTuning.TURRET_SLEW.pitchMax)};
    }

    /** 引擎层最终音量/音高：{@code {idleVol, idlePitch, revVol, revPitch}}。 */
    public static float[] engineParams(float load) {
        float l = Mth.clamp(load, 0.0F, 1.0F);
        float[] w = engineWeights(l);
        return new float[]{
                TankAudioTuning.ENGINE_IDLE.volume * w[0],
                Mth.lerp(l, TankAudioTuning.ENGINE_IDLE.pitchMin,
                        TankAudioTuning.ENGINE_IDLE.pitchMax),
                TankAudioTuning.ENGINE_REV.volume * w[1],
                Mth.lerp(l, TankAudioTuning.ENGINE_REV.pitchMin,
                        TankAudioTuning.ENGINE_REV.pitchMax)
        };
    }

}
