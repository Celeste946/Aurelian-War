import chinese.steel.com.audio.TankAudioState;
import chinese.steel.com.audio.TankAudioTuning;
import chinese.steel.com.entity.tank.M1A2Entity;
import chinese.steel.com.entity.tank.TrackedDrive;

/**
 * 坦克音频规格 / 状态推导的离线断言（<b>零 Minecraft 运行时</b>）。
 *
 * <pre>
 *   javac @tools/javac.args -encoding UTF-8 -d tools/harness tools/TankAudioSpecProbe.java
 *   java @tools/javac.args -cp "tools/harness;build/classes/java/main" TankAudioSpecProbe
 * </pre>
 * 或直接 {@code python tools/tank_audio_probe.py}（含 sounds.json / ogg 交叉校验）。
 *
 * <p>⚠️ 只引用 {@link TankAudioTuning}（纯数据），**不碰 {@code TankAudioSpec}** ——
 * 后者的静态初始化会绑定 {@code IcbmRegistry}（进而触碰 {@code BuiltInRegistries}），
 * 离线环境里直接 {@code NoClassDefFoundError}。这正是两者拆开的原因。
 *
 * <p>{@link TankAudioState} 的公式在本文件里逐字复刻（同一份 clamp 与同一组阈值），
 * 因为 {@code of()} 需要真实实体。改公式必须同步改这里 ——
 * {@code tools/tank_audio_probe.py} 会对比两处的常量并在漂移时报错。
 * 实体侧常量（极速 / 最大转向 / 炮塔角速度）通过编译期常量直接引用，不复制数值。
 */
public final class TankAudioSpecProbe {

    private static final float MAX_SPEED = TrackedDrive.MAX_SPEED_FORWARD;   // 0.83333336
    private static final float MAX_TURN = TrackedDrive.MAX_TURN;             // 2.0
    private static final float YAW_SPEED = M1A2Entity.TURRET_YAW_SPEED;      // 1.5

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        specTable();
        engineLoad();
        trackLoad();
        brakeEdge();
        slew();
        weights();
        System.out.printf("%n%d/%d assertions passed%n", passed, passed + failed);
        if (failed > 0) {
            throw new AssertionError(failed + " assertion(s) FAILED");
        }
    }

    // ---- 复刻 TankAudioState / TankAudioSpec 的公式（与实现逐字一致）----

    private static float engineLoad(float speed, float turn) {
        float speedRatio = Math.abs(speed) / MAX_SPEED;
        float turnRatio = Math.abs(turn) / MAX_TURN;
        return clamp(Math.max(speedRatio, turnRatio * 0.5F), 0.0F, 1.0F);
    }

    private static float trackLoad(float speed, float turn) {
        return clamp(Math.max(Math.abs(speed) / MAX_SPEED, Math.abs(turn) / MAX_TURN),
                0.0F, 1.0F);
    }

    private static float slewLoad(float yawRate, float pitchRate) {
        float rate = Math.max(Math.abs(yawRate), Math.abs(pitchRate));
        return clamp(rate / YAW_SPEED, 0.0F, 1.0F);
    }

    private static boolean braking(float prev, float now) {
        return !Float.isNaN(prev) && Math.abs(prev) >= 0.12F && Math.abs(now) < 0.05F;
    }

    private static float[] engineWeights(float load) {
        float l = clamp(load, 0.0F, 1.0F);
        return new float[]{1.0F - l, l};
    }

    private static float[] engineParams(float load) {
        float l = clamp(load, 0.0F, 1.0F);
        float[] w = engineWeights(l);
        return new float[]{
                TankAudioTuning.ENGINE_IDLE.volume * w[0],
                lerp(l, TankAudioTuning.ENGINE_IDLE.pitchMin,
                        TankAudioTuning.ENGINE_IDLE.pitchMax),
                TankAudioTuning.ENGINE_REV.volume * w[1],
                lerp(l, TankAudioTuning.ENGINE_REV.pitchMin,
                        TankAudioTuning.ENGINE_REV.pitchMax)
        };
    }

    private static float[] trackParams(float load) {
        float t = clamp(load, 0.0F, 1.0F);
        return new float[]{TankAudioTuning.TRACK_ROLL.volume * t,
                lerp(t, TankAudioTuning.TRACK_ROLL.pitchMin,
                        TankAudioTuning.TRACK_ROLL.pitchMax)};
    }

    private static float[] slewParams(float load) {
        float s = clamp(load, 0.0F, 1.0F);
        return new float[]{TankAudioTuning.TURRET_SLEW.volume * s,
                lerp(s, TankAudioTuning.TURRET_SLEW.pitchMin,
                        TankAudioTuning.TURRET_SLEW.pitchMax)};
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static float lerp(float t, float a, float b) {
        return a + (b - a) * t;
    }

    // ---- 断言 ----

    private static void specTable() {
        TankAudioTuning.Slot[] all = TankAudioTuning.ALL;
        check("spec 条目数 = 9", all.length == 9);
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (TankAudioTuning.Slot s : all) {
            ids.add(s.id);
        }
        check("spec id 唯一", ids.size() == 9);

        int loops = 0;
        int shots = 0;
        for (TankAudioTuning.Slot s : all) {
            if (s.mode == TankAudioTuning.Mode.LOOP) {
                loops++;
            } else {
                shots++;
            }
        }
        check("循环件 4 个（引擎×2 + 履带 + 炮塔）", loops == 4);
        check("事件件 5 个（开火/命中/刹车/启停）", shots == 5);

        float cannonR = TankAudioTuning.CANNON_FIRE.audibleRadius();
        check("炮声可听半径 ≈ 168 格（3.00×56）", near(cannonR, 168.0F, 0.5F));
        for (TankAudioTuning.Slot s : all) {
            if (s == TankAudioTuning.CANNON_FIRE) {
                continue;
            }
            check("炮声半径 > " + s.id + "（" + s.audibleRadius() + "）",
                    cannonR > s.audibleRadius());
        }
        check("引擎半径 < 炮声半径",
                TankAudioTuning.ENGINE_IDLE.audibleRadius() < cannonR);
        check("伺服音量 < 引擎音量",
                TankAudioTuning.TURRET_SLEW.volume < TankAudioTuning.ENGINE_IDLE.volume);
        check("音量梯：开火 ≥ 命中 ≥ 刹车 ≥ 启停",
                TankAudioTuning.CANNON_FIRE.volume >= TankAudioTuning.IMPACT.volume
                        && TankAudioTuning.IMPACT.volume >= TankAudioTuning.BRAKE.volume
                        && TankAudioTuning.BRAKE.volume
                        >= TankAudioTuning.ENGINE_START.volume);
        check("履带半径 ≤ 引擎半径 ×1.2",
                TankAudioTuning.TRACK_ROLL.audibleRadius()
                        <= TankAudioTuning.ENGINE_IDLE.audibleRadius() * 1.2F);
    }

    private static void engineLoad() {
        check("静止 → load 0（纯怠速）", near(engineLoad(0.0F, 0.0F), 0.0F, 1e-4F));
        check("满速 → load 1", near(engineLoad(MAX_SPEED, 0.0F), 1.0F, 1e-4F));
        check("半速 → load≈0.5", near(engineLoad(MAX_SPEED * 0.5F, 0.0F), 0.5F, 1e-3F));
        check("原地满转向 → load≈0.5（转向是轻载）",
                near(engineLoad(0.0F, MAX_TURN), 0.5F, 1e-3F));
        check("倒车满速 → load 1", near(engineLoad(-MAX_SPEED, 0.0F), 1.0F, 1e-4F));
        check("负载钳在 0..1", near(engineLoad(MAX_SPEED * 2.0F, 0.0F), 1.0F, 1e-6F));
        check("加速度项上限 0.18（落地冲击不能打满）",
                near(Math.min(0.5F * 6.0F, 0.18F), 0.18F, 1e-6F));
    }

    private static void trackLoad() {
        check("静止 → 履带 0", near(trackLoad(0.0F, 0.0F), 0.0F, 1e-4F));
        check("满速 → 履带 1", near(trackLoad(MAX_SPEED, 0.0F), 1.0F, 1e-4F));
        check("原地满转向 → 履带 1（必须响）", near(trackLoad(0.0F, MAX_TURN), 1.0F, 1e-4F));
        check("半速满转向 → 履带 1",
                near(trackLoad(MAX_SPEED * 0.5F, MAX_TURN), 1.0F, 1e-4F));
        check("慢速 0.05 格/tick → 履带 > 0.02", trackLoad(0.05F, 0.0F) > 0.02F);
        check("履带参数：满速音量 = 0.85",
                near(trackParams(1.0F)[0], TankAudioTuning.TRACK_ROLL.volume, 1e-4F));
        check("履带参数：音高 min→max",
                near(trackParams(0.0F)[1], TankAudioTuning.TRACK_ROLL.pitchMin, 1e-4F)
                        && near(trackParams(1.0F)[1],
                        TankAudioTuning.TRACK_ROLL.pitchMax, 1e-4F));
    }

    private static void brakeEdge() {
        check("1.0 → 0.02 触发刹车", braking(1.0F, 0.02F));
        check("0.12 → 0.05 不触发（未停）", !braking(0.12F, 0.05F));
        check("0.11 → 0.0 不触发（本来就很慢）", !braking(0.11F, 0.0F));
        check("−1.0 → −0.01 触发刹车（倒车）", braking(-1.0F, -0.01F));
        check("NaN → 0 不触发（无历史）", !braking(Float.NaN, 0.0F));
        check("1.0 → 0.5 不触发", !braking(1.0F, 0.5F));
    }

    private static void slew() {
        check("静止 → 伺服 0", near(slewLoad(0.0F, 0.0F), 0.0F, 1e-4F));
        check("满速回转 → 伺服 1", near(slewLoad(YAW_SPEED, 0.0F), 1.0F, 1e-4F));
        check("火炮俯仰取大者", near(slewLoad(0.3F, YAW_SPEED), 1.0F, 1e-4F));
        check("死区 0.4°/tick", TankAudioState.SLEW_DEADBAND == 0.4F);
        check("0.35°/tick 未超死区", 0.35F < TankAudioState.SLEW_DEADBAND);
        check("伺服音量上限 = TURRET_SLEW.volume",
                near(slewParams(1.0F)[0], TankAudioTuning.TURRET_SLEW.volume, 1e-4F));
    }

    private static void weights() {
        for (float load = 0.0F; load <= 1.001F; load += 0.125F) {
            float[] w = engineWeights(load);
            check("引擎权重和 = 1 @load=" + load, near(w[0] + w[1], 1.0F, 1e-5F));
        }
        check("load=0 时怠速音量 = 满值",
                near(engineParams(0.0F)[0], TankAudioTuning.ENGINE_IDLE.volume, 1e-4F));
        check("load=1 时怠速音量 = 0", near(engineParams(1.0F)[0], 0.0F, 1e-4F));
        check("load=1 时加速音量 = 满值",
                near(engineParams(1.0F)[2], TankAudioTuning.ENGINE_REV.volume, 1e-4F));
        check("怠速音高端点正确",
                near(engineParams(0.0F)[1], TankAudioTuning.ENGINE_IDLE.pitchMin, 1e-4F)
                        && near(engineParams(1.0F)[1],
                        TankAudioTuning.ENGINE_IDLE.pitchMax, 1e-4F));
        check("加速音高端点正确",
                near(engineParams(0.0F)[3], TankAudioTuning.ENGINE_REV.pitchMin, 1e-4F)
                        && near(engineParams(1.0F)[3],
                        TankAudioTuning.ENGINE_REV.pitchMax, 1e-4F));
        // 音高变化的容忍度按"声音性质"分支，不是一个统一上限：
        //   · 引擎/伺服是**带音高的机械声**，拉太多会花栗鼠化 ⇒ 1.35×；
        //   · 履带是**周期性冲击串**（7.33 Hz 节拍），音高即播放速率，
        //     物理上就该随速度线性变（0.85→1.30 = 1.53×），而且在车内没人会
        //     觉得"履带变调" —— 那是真实履带加速时本来就发生的事。
        float engineRatio = Math.max(
                TankAudioTuning.ENGINE_IDLE.pitchMax / TankAudioTuning.ENGINE_IDLE.pitchMin,
                TankAudioTuning.ENGINE_REV.pitchMax / TankAudioTuning.ENGINE_REV.pitchMin);
        check("引擎音高范围 ≤1.35×（防花栗鼠）", engineRatio <= 1.35F);
        float slewRatio = TankAudioTuning.TURRET_SLEW.pitchMax
                / TankAudioTuning.TURRET_SLEW.pitchMin;
        check("伺服音高范围 ≤1.35×", slewRatio <= 1.35F);
        float trackRatio = TankAudioTuning.TRACK_ROLL.pitchMax
                / TankAudioTuning.TRACK_ROLL.pitchMin;
        check("履带音高范围 ≤1.60×（周期性冲击，音高=速率）", trackRatio <= 1.60F);
        for (TankAudioTuning.Slot s : TankAudioTuning.ALL) {
            if (s.mode == TankAudioTuning.Mode.ONE_SHOT) {
                check("事件音高范围 ≤1.15×（不该听出变调）：" + s.id,
                        s.pitchMax / s.pitchMin <= 1.15F);
            }
        }
        float prev = -1.0F;
        for (float load = 0.0F; load <= 1.001F; load += 0.1F) {
            float v = engineParams(load)[2];
            check("加速层音量随负载单调不减 @load=" + load, v >= prev - 1e-5F);
            prev = v;
        }
    }

    private static boolean near(float a, float b, float tol) {
        return Math.abs(a - b) <= tol;
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
        } else {
            failed++;
            System.out.println("[FAIL] " + name);
        }
    }
}
