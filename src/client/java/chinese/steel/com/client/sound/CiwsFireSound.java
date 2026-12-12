package chinese.steel.com.client.sound;

import chinese.steel.com.entity.Type1130Entity;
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
 * 1130 近防炮开火音：每次「真的打出一发」起一个 {@link TickableSoundInstance}，
 * 停火后 {@value #FADE_TICKS} tick 内淡出并销毁。
 *
 * <h2>旧实现的两个缺陷（用户反馈的「延迟」与「不同步」）</h2>
 * 旧代码在服务端 {@code fireRound} 里用 {@code playSound} 播一段 1.30 s 的录音，
 * 触发条件是 {@code burst == 0}（每轮点射的第一发）：
 * <ol>
 *   <li><b>音频比炮声活得久</b>：录音是按「24 发点射」剪辑的（1.30 s），但炮口可能
 *       在第 3 发就因为目标丢失、视线被挡或炮塔没跟上而停火，剩下的 1 秒录音照样
 *       播完 —— 画面里炮停了，耳朵里还在打。</li>
 *   <li><b>补射无声</b>：{@code burst} 计数只有在打满 24 发或进入 {@code idle()} 时才
 *       归零。点射中途停火再恢复时 {@code burst != 0}，于是<b>后续每一发都不再触发
 *       声音</b>—— 这就是「再次开火音频没有同步响应」。</li>
 * </ol>
 *
 * <h2>新实现为什么能对齐</h2>
 * 声音不再由服务端广播，而是客户端按<b>已同步的开火序号</b> {@code shotSeq()} 驱动：
 * 序号一旦变化就说明这一 tick 有弹丸真的离开了炮口，立刻起新实例；序号停止变化
 * {@value #FADE_TICKS} tick 后淡出。于是：
 * <ul>
 *   <li>起点 = 第一发的 tick（与 {@code IcbmTracerFx} 画曳光用的是同一个序号增量）；</li>
 *   <li>终点 = 最后一发之后 {@value #FADE_TICKS} tick，不再受录音长度支配；</li>
 *   <li>点射中途恢复也能立刻出声（判据是「序号变了」，不是「本轮第几发」）。</li>
 * </ul>
 *
 * <h2>为什么按序号而不是 {@code firing()} 布尔量</h2>
 * {@code firing()} 表示「炮塔允许开火」，在点射之间的 16 tick 停顿、炮塔未对准、
 * 过热锁期间都是 true/false 抖动的中间态；拿它当声音开关会在每一 tick 的边缘
 * 反复起停。序号只在真正出弹时递增，是唯一的「有声"事实"」。
 *
 * <p>淡出 {@value #FADE_TICKS} tick（150 ms）而不是硬切：录音末尾是衰减中的爆音，
 * 直接 stop 会听到「咔」的一下截断。淡出期间音量线性降到 25%，随后销毁。
 */
public final class CiwsFireSound {

    /** 停火后淡出的 tick 数：3 tick = 150 ms。 */
    private static final int FADE_TICKS = 3;
    /** 单个实例的寿命上限（tick）：1.30 s 样本 ≈ 26 tick，留 2 tick 余量。 */
    private static final int MAX_TICKS = 28;
    /** 基准音量：与旧服务端 {@code playSound(..., 1.5F, 1.0F)} 一致。 */
    private static final float VOLUME = 1.5F;
    /** 声源抬高量（格）：炮口在炮耳之上，贴着车体中心播会显得闷。 */
    private static final double MUZZLE_LIFT = 1.55D;

    /** entityId → 该炮的播放状态。 */
    private static final Map<Integer, State> ACTIVE = new HashMap<>();

    private CiwsFireSound() {
    }

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(CiwsFireSound::tick);
    }

    private static void tick(Minecraft mc) {
        if (mc.level == null) {
            haltAll();
            return;
        }
        Set<Integer> seen = new HashSet<>();
        for (Entity e : chinese.steel.com.client.ClientEntityIndex.all()) {
            if (!(e instanceof Type1130Entity gun) || gun.isRemoved()) {
                continue;
            }
            seen.add(gun.getId());
            State st = ACTIVE.computeIfAbsent(gun.getId(), id -> new State());
            if (st.owner.get() != gun) {
                // entityId 复用（区块卸载后新炮拿到同一个 id）：不能继承上一门炮的
                // 序号，否则第一 tick 会判成「序号变了」而凭空响一声。
                st.reset(gun);
            }

            int seq = gun.shotSeq();
            boolean fired;
            if (!st.primed) {
                // 首次看到这门炮：只记基准，不为「正在打的那一发」补声音
                st.primed = true;
                st.lastSeq = seq;
                fired = false;
            } else {
                fired = seq != st.lastSeq;
                st.lastSeq = seq;
            }

            if (fired) {
                st.silence = 0;
                boolean fresh = st.inst == null || st.inst.isStopped();
                if (fresh) {
                    if (st.inst != null) {
                        st.inst.halt();     // 上一段已经过期但引擎未回收：先断掉再起新的
                    }
                    st.inst = new Instance();
                    // 先定坐标再交给声音引擎：位置在 resolve 之前写好，避免首帧从 (0,0,0) 播
                    st.inst.follow(gun);
                    mc.getSoundManager().play(st.inst);
                } else {
                    st.inst.follow(gun);
                }
            } else if (st.inst != null) {
                st.silence++;
                if (st.silence >= FADE_TICKS) {
                    st.inst.halt();
                    st.inst = null;
                } else {
                    // 线性降到 0：silence=1 → 2/3，silence=2 → 1/3，silence=3 直接销毁
                    st.inst.fade(1.0F - st.silence / (float) FADE_TICKS);
                }
            }
        }
        ACTIVE.entrySet().removeIf(entry -> {
            if (seen.contains(entry.getKey())) {
                return false;
            }
            State st = entry.getValue();
            if (st.inst != null) {
                st.inst.halt();
                st.inst = null;
            }
            return true;
        });
    }

    private static void haltAll() {
        for (State st : ACTIVE.values()) {
            if (st.inst != null) {
                st.inst.halt();
                st.inst = null;
            }
        }
        ACTIVE.clear();
    }

    /** 每门炮的播放状态（不挂在实体上：实体在 main 源集，不能反向依赖 client）。 */
    private static final class State {
        /** 弱引用持有实体：id 被复用时才能发现「这不是同一门炮」。 */
        java.lang.ref.WeakReference<Type1130Entity> owner = new java.lang.ref.WeakReference<>(null);
        boolean primed;
        int lastSeq;
        int silence;
        Instance inst;

        void reset(Type1130Entity gun) {
            if (this.inst != null) {
                this.inst.halt();
                this.inst = null;
            }
            this.owner = new java.lang.ref.WeakReference<>(gun);
            this.primed = false;
            this.lastSeq = 0;
            this.silence = 0;
        }
    }

    private static final class Instance extends AbstractSoundInstance
            implements TickableSoundInstance {

        private boolean stopped;
        private float gain = 1.0F;
        private int age;

        Instance() {
            super(IcbmRegistry.CIWS_FIRE, SoundSource.HOSTILE, RandomSource.create());
            this.looping = false;                                  // 一次性样本（1.30 s）
            this.attenuation = SoundInstance.Attenuation.LINEAR;   // 世界音：随距离衰减
            this.relative = false;
            this.volume = VOLUME;
            this.pitch = 1.0F;
        }

        void follow(Type1130Entity gun) {
            this.x = gun.getX();
            this.y = gun.getY() + MUZZLE_LIFT;
            this.z = gun.getZ();
            if (++this.age > MAX_TICKS) {
                this.stopped = true;    // 样本早已放完：回收，避免下次复用一条死通道
            }
        }

        void fade(float g) {
            this.gain = Mth.clamp(g, 0.0F, 1.0F);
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
            // 位置与增益由 CiwsFireSound.tick 每 tick 推进（引擎的 tick 时机不保证
            // 早于客户端 tick，写在这里会让淡出步进依赖引擎调度）
        }

        @Override
        public float getVolume() {
            return VOLUME * this.gain;
        }
    }
}
