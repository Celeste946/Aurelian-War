package chinese.steel.com.client.sound;

import chinese.steel.com.registry.IcbmRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;

/**
 * 座舱语音告警的播放调度（目前只接入了 GPWS「PULL UP」）。
 *
 * <h2>为什么由 HUD 驱动，而不是自己算一遍告警条件</h2>
 * 「拉起」的判定在 {@code AircraftHud} 里<b>已经有两份</b>，而且两份并不相同：
 * J-20/F-14 用 {@code gear(1) > 0.9}（放起落架），B-2 用 {@code !isGearDown()}（收起落架）。
 * 若这里再写第三份，就会出现「屏幕在闪、耳朵却没响」（或反过来）的状态分裂。
 * 因此调度器<b>不持有判定</b>：HUD 每帧在它自己认为该闪的时候调一次
 * {@link #pullUp}，声音与文字由构造保证同源。等两份判定合并成一份后，这里无需改动。
 *
 * <h2>为什么是 relative + Attenuation.NONE，而不是 playLocalSound</h2>
 * 世界坐标音会随飞机以 1~3 格/tick 移动而快速偏离声源点，2.5 s 的播报会明显
 * 「拖在机尾」并在耳机里左右漂。座舱告警在语义上是<b>飞行员耳机里的声音</b>，
 * 不是机外某处的声源，所以固定居中、不做距离衰减。
 * 声源类别取 {@link SoundSource#PLAYERS} 而不是 {@code forUI} 默认的 MASTER ——
 * 玩家调低「玩家」音量时应该能一起调低告警，而不是只有总音量能压住它。
 *
 * <h2>节流</h2>
 * {@value #REPEAT_TICKS} tick（2.5 s）复播一次，与素材时长（2.51 s）对齐，
 * 持续告警时听感是连续的「PULL UP — PULL UP」，不会叠成回声。
 * 判定用 {@code tickCount} 而不是墙钟：暂停时 tick 不走，声音也不会继续播。
 */
public final class AircraftAlertSound {

    /** 复播间隔（tick）：2.5 s，等于素材长度。 */
    private static final int REPEAT_TICKS = 50;

    /** 基准音量。素材门控 RMS 已对齐到 -13.5 dBFS，这里只补一点「盖过发动机」。 */
    private static final float VOLUME = 1.35F;

    /** 上一帧看到的机体 id，换机时重置节流。 */
    private static int entityId = -1;
    /** 上一次被调用的 tick（用于识别「新一轮告警」）。 */
    private static int lastSeenTick = -100_000;
    /** 上一次真正发声的 tick。 */
    private static int lastPlayTick = -100_000;

    private AircraftAlertSound() {
    }

    /**
     * HUD 每次绘制「PULL UP」时调用；内部自行节流，可以每帧调。
     *
     * <p>参数类型必须是 {@link Entity}，不能收窄到 {@code AbstractAircraftEntity}：
     * 本模组的机队分成两支 —— AH-64 / B-2 继承 {@code AbstractAircraftEntity}，
     * 而 <b>F-14 与 J-20 直接继承 {@code Entity}</b>（各自实现 {@code FlightBody} /
     * {@code JetCockpit}）。用父类作参数会让这两型<b>静默失声</b>，编译期看不出来。
     *
     * @param air 当前驾驶的机体
     */
    public static void pullUp(Entity air) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.isPaused()) {
            return;
        }
        int id = air.getId();
        int tick = air.tickCount;
        if (id != entityId) {
            // 换机（或 entityId 被复用）：不能继承上一架飞机的节流状态
            entityId = id;
            lastPlayTick = -100_000;
        }
        if (tick - lastSeenTick > 2) {
            // 上一次调用已经过去 2 tick 以上 = 告警中断过。新一轮要立刻响，
            // 而不是等满 REPEAT_TICKS —— 否则拉起后的第一声会延迟最多 2.5 s。
            lastPlayTick = -100_000;
        }
        lastSeenTick = tick;
        if (tick - lastPlayTick < REPEAT_TICKS) {
            return;
        }
        lastPlayTick = tick;
        play(mc, IcbmRegistry.AIRCRAFT_PULL_UP);
    }

    /** 单发、居中、无衰减地播一段座舱播报。 */
    private static void play(Minecraft mc, SoundEvent sound) {
        mc.getSoundManager().play(new SimpleSoundInstance(
                sound.getLocation(), SoundSource.PLAYERS, VOLUME, 1.0F,
                RandomSource.create(), false, 0,
                SoundInstance.Attenuation.NONE, 0.0D, 0.0D, 0.0D, true));
    }
}
