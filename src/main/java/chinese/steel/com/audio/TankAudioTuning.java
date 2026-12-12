package chinese.steel.com.audio;

/**
 * <b>坦克音频数值表（纯数据，零 Minecraft 依赖）</b>。
 *
 * <p>与 {@link TankAudioSpec} 的分工：本类只有数字与枚举，可以在<b>没有注册表</b>
 * 的离线环境里被探针（{@code tools/TankAudioSpecProbe.java}）直接读取；
 * {@code TankAudioSpec} 负责把这些槽位绑定到 {@code SoundEvent} 上。
 *
 * <p>之所以要拆：{@code IcbmRegistry} 的静态初始化会向
 * {@code BuiltInRegistries.SOUND_EVENT} 注册，离线跑 {@code java -cp} 时
 * 直接 {@code NoClassDefFoundError: net/minecraft/core/Registry}。
 * 把数字与绑定分开后，"规格是否自洽"就能脱离游戏验证 —— 这是本类存在的唯一理由。
 *
 * <h2>空间衰减</h2>
 * {@code sounds.json} 的 {@code attenuation_distance}（默认 16 格）与运行时
 * {@code volume} 相乘 = 可听半径。见 {@link #audibleRadius()}。
 */
public final class TankAudioTuning {

    /** 循环方式。 */
    public enum Mode {
        /** 持续态：TickableSoundInstance 常驻，音量/音高每 tick 更新。 */
        LOOP,
        /** 事件：服务端一次 {@code playSound}。 */
        ONE_SHOT
    }

    /** 触发事件（与实现位置一一对应，写在这里是为了让"谁触发"可查）。 */
    public enum Trigger {
        /** 有人驾驶 + 有油 + 未残骸 → 常驻。 */
        ENGINE_RUNNING,
        /** 同上，且负载 > 0.25。 */
        ENGINE_LOADED,
        /** |速度| > 0.03 格/tick 或 |转向| > 0.08°/tick。 */
        TRACK_MOVING,
        /** 炮塔角速度或火炮俯仰速度 > 0.4°/tick。 */
        TURRET_SLEWING,
        /** 无驾驶员 → 有驾驶员（且供电供油）的边沿。 */
        ENGINE_START,
        /** 下车 / 断油 / 变残骸的边沿。 */
        ENGINE_STOP,
        /** |速度| 从 ≥0.12 掉到 <0.05 的边沿。 */
        BRAKE,
        /** {@code M1A2Entity.tryFire()} 开火成功。 */
        CANNON_FIRE,
        /** {@code TankShellEntity.explode()} 命中结算。 */
        IMPACT
    }

    /** 一个音效槽位：id、循环方式、触发、衰减距离、音量、音高范围。 */
    public static final class Slot {
        public final String id;
        public final Mode mode;
        public final Trigger trigger;
        /** {@code sounds.json} 的 attenuation_distance（格），必须与 JSON 一致。 */
        public final int attenuationDistance;
        /** 基准音量（动态权重乘上它才是最终值）。 */
        public final float volume;
        public final float pitchMin;
        public final float pitchMax;
        /** 人读说明，写文档时直接抄。 */
        public final String note;

        Slot(String id, Mode mode, Trigger trigger, int attenuationDistance,
             float volume, float pitchMin, float pitchMax, String note) {
            this.id = id;
            this.mode = mode;
            this.trigger = trigger;
            this.attenuationDistance = attenuationDistance;
            this.volume = volume;
            this.pitchMin = pitchMin;
            this.pitchMax = pitchMax;
            this.note = note;
        }

        /**
         * 可听半径（格）。
         *
         * <p>⚠️ 不是 {@code volume × distance}：反查 {@code SoundEngine.play} 字节码，
         * 第 129~141 字节是
         * <pre>
         *   range = Math.max(volume, 1.0F) × sound.getAttenuationDistance()
         * </pre>
         * —— <b>音量小于 1 时按 1 算</b>。所以 0.85 的引擎层半径 = 24 格（不是 20.4），
         * 而 3.00 的炮声 = 168 格。这条决定了「调 volume 到 1 以下不会缩短半径，
         * 只会让它变轻」。
         */
        public float audibleRadius() {
            return Math.max(this.volume, 1.0F) * this.attenuationDistance;
        }
    }

    // ---- L0 引擎床（两层，权重和恒为 1）----
    public static final Slot ENGINE_IDLE = new Slot(
            "tank/engine_idle", Mode.LOOP, Trigger.ENGINE_RUNNING,
            24, 0.85F, 0.92F, 1.02F,
            "有驾驶员 + 有油 + 未残骸 → 常驻；权重 1−load");
    public static final Slot ENGINE_REV = new Slot(
            "tank/engine_rev", Mode.LOOP, Trigger.ENGINE_LOADED,
            24, 0.95F, 0.95F, 1.25F,
            "负载 > 0.25 时淡入；权重 load");

    // ---- L1 履带 / L2 炮塔伺服 ----
    public static final Slot TRACK_ROLL = new Slot(
            "tank/track_roll", Mode.LOOP, Trigger.TRACK_MOVING,
            20, 0.85F, 0.85F, 1.30F,
            "|速度|>0.03 或 |转向|>0.08 → 音量随速度；原地转向单独出声");
    public static final Slot TURRET_SLEW = new Slot(
            "tank/turret_slew", Mode.LOOP, Trigger.TURRET_SLEWING,
            12, 0.60F, 0.95F, 1.10F,
            "炮塔/火炮角速度 >0.4°/tick → 起播，停转 2 tick 后淡出");

    // ---- L3 事件 ----
    public static final Slot CANNON_FIRE = new Slot(
            "tank/cannon_fire", Mode.ONE_SHOT, Trigger.CANNON_FIRE,
            56, 3.00F, 0.96F, 1.04F,
            "tryFire() 成功一发的同一 tick；从炮口起播，全服按距离衰减");
    public static final Slot IMPACT = new Slot(
            "tank/impact_explode", Mode.ONE_SHOT, Trigger.IMPACT,
            40, 2.60F, 0.94F, 1.06F,
            "TankShellEntity.explode() 命中点；碎片回落余音在素材里");
    public static final Slot BRAKE = new Slot(
            "tank/brake_stop", Mode.ONE_SHOT, Trigger.BRAKE,
            24, 1.10F, 0.97F, 1.03F,
            "速度从 ≥0.12 掉到 <0.05 的边沿；履带抱死 + 液压泄压");
    public static final Slot ENGINE_START = new Slot(
            "tank/engine_start", Mode.ONE_SHOT, Trigger.ENGINE_START,
            28, 0.90F, 1.00F, 1.00F,
            "驾驶员上车的边沿；起动机带转 → 点火 → 涡轮建立");
    public static final Slot ENGINE_STOP = new Slot(
            "tank/engine_stop", Mode.ONE_SHOT, Trigger.ENGINE_STOP,
            28, 0.90F, 1.00F, 1.00F,
            "下车 / 断油 / 变残骸的边沿；涡轮降转 → 停机撞击");

    /** 全部槽位（顺序 = 文档顺序）。 */
    public static final Slot[] ALL = {
            ENGINE_IDLE, ENGINE_REV, TRACK_ROLL, TURRET_SLEW,
            CANNON_FIRE, IMPACT, BRAKE, ENGINE_START, ENGINE_STOP
    };

    private TankAudioTuning() {
    }
}
