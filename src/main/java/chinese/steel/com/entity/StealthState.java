package chinese.steel.com.entity;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.Mth;

/**
 * <b>雷达隐身状态（服务端权威）</b>——现实 RCS（雷达散射截面）到游戏的映射。
 *
 * <h2>为什么是「缩短探测距离」而不是「消失」</h2>
 * 隐身战机的本质是降低 RCS，让敌方雷达的<b>有效探测距离</b>按
 * {@code √(RCS)} 缩短；机体在光学上仍然可见。所以本类只影响雷达判定，
 * 不影响渲染/碰撞/伤害，客户端 HUD 上的目标点会不会出现由雷达判定决定。
 *
 * <h2>职责边界：只提供「主动隐身」这一项倍率</h2>
 * 本类不再承担整套探测计算。有效 RCS 的合成（方向性机体数据 × 主动隐身 × 弹舱暴露
 * × 速度）与距离律（雷达方程的四次方根）统一在
 * {@link chinese.steel.com.radar.RadarModel} 里，机体侧只回答两件事：
 * <pre>
 *   stealthFactor()  主动隐身把 RCS 压到多少（本类）
 *   rcsProfile()     机体固有方向性 RCS（{@link RcsProfile}，子类提供）
 * </pre>
 * 这样做的原因：把姿态、频段、涂层、弹舱这些「多对多」关系全塞进一个实例字段，
 * 会让同一架飞机在不同雷达视角下得到互相污染的数值；而 {@link #currentRcs} 保留
 * 下来只服务一个消费者 —— 座舱 HUD 上的「标称 RCS」读数。
 *
 * <h2>持久化与同步</h2>
 * 基础值（baseRcs / 能量 / 冷却）走 NBT；实时值（是否开启、当前 RCS）由实体
 * 通过 DataTracker 同步，客户端只读。
 */
public final class StealthState {

    /**
     * 主动隐身的 RCS 压缩系数：把机体 RCS 压到 0.005%（约 −43 dB，迎头 σ ≈ 1.25e-5）。
     *
     * <h2>为什么不是「压到 1%」</h2>
     * 1% 是在旧的 <b>√σ</b> 距离律下反推的数值：{@code √0.0025 = 0.05}，即 226 格雷达
     * 在 11 格处才发现目标。距离律换成物理正确的 <b>σ^(1/4)</b> 后，同样的 1% 会变成
     * {@code 0.0025^0.25 = 0.22}，可探测距离直接涨到 50 格 —— 隐身等于被削弱 4.5 倍。
     *
     * <p>要保持原来的可探测距离，压缩系数必须按 (d_new / d_old)^4 反解：
     * <pre>
     *   目标：45° 方位仍约 15.5 格  ←→  226 · σ^0.25 = 15.5  →  σ ≈ 2.2e-5
     *   σ = 0.4375（45° 的机体系数）× STEALTH_FACTOR  →  STEALTH_FACTOR ≈ 5e-5
     * </pre>
     * 这不是凑数，而是一条通用规律：<b>改距离律必须重标定所有 RCS 类常数</b>，
     * 否则「单位」变了而数值没变，等于偷偷改了平衡。
     *
     * <p>顺带一提，这个量级反而更接近现实：F-22/F-35 的迎头 RCS 通常在 −40 dBsm
     * 以下（σ ≈ 1e-4），而 B-2 约 −10 dBsm（σ ≈ 0.1）。
     */
    public static final float STEALTH_FACTOR = 5.0E-5F;
    /** 隐身能量上限（tick）：600 = 满能量可用 30 秒。 */
    public static final int ENERGY_MAX = 600;
    /** 开启时的消耗（每 tick）。 */
    public static final int ENERGY_DRAIN = 1;
    /** 关闭时的回充（每 tick）。 */
    public static final int ENERGY_REGEN = 2;
    /** 能量耗尽后的冷却（tick），期间无法再开。 */
    public static final int COOLDOWN_TICKS = 100;
    /** 发射武器后隐身「破环」的时长（tick）：期间 RCS 按未隐身计算。 */
    public static final int WEAPON_BREAK_TICKS = 60;

    private final float baseRcs;
    private final boolean capable;

    private boolean active;
    private int energy = ENERGY_MAX;
    private int cooldown;
    private int breakTicks;

    public StealthState(float baseRcs, boolean capable) {
        this.baseRcs = baseRcs;
        this.capable = capable;
    }

    // ---------------------------------------------------------------- 查询

    public float baseRcs() {
        return this.baseRcs;
    }

    /** 该机型是否具备主动隐身（轰炸机/直升机没有）。 */
    public boolean capable() {
        return this.capable;
    }

    public boolean active() {
        return this.active;
    }

    public int energy() {
        return this.energy;
    }

    public int cooldown() {
        return this.cooldown;
    }

    /** 武器破环剩余 tick（>0 时 RCS 按未隐身算）。 */
    public int breakTicks() {
        return this.breakTicks;
    }

    /**
     * 当前 RCS（不含姿态项）。
     *
     * @param airspeed 空速（格/tick）
     */
    public float currentRcs(float airspeed) {
        return this.baseRcs * this.stealthFactor() * speedFactor(airspeed);
    }

    /** 隐身系数：主动隐身开启且未被武器破环时压缩到 {@link #STEALTH_FACTOR}。 */
    public float stealthFactor() {
        return this.active && this.breakTicks <= 0 ? STEALTH_FACTOR : 1.0F;
    }

    /**
     * 速度系数：跨音速/超音速时激波与蒙皮加热显著抬高 RCS。
     *
     * @param airspeed 格/tick（0.8 ≈ 亚音速上限，1.2 ≈ 音障以上）
     */
    public static float speedFactor(float airspeed) {
        if (airspeed < 0.8F) {
            return 1.0F;
        }
        return airspeed <= 1.2F ? 1.8F : 2.5F;
    }

    // ---------------------------------------------------------------- 服务端推进

    /**
     * 服务端每 tick 调用：扣/回能量、推进冷却与武器破环。
     *
     * @param hasPilot 无人时不消耗能量（飞机在滑行/停放不该烧隐身燃料）
     */
    public void tickServer(boolean hasPilot) {
        if (this.cooldown > 0) {
            this.cooldown--;
        }
        if (this.breakTicks > 0) {
            this.breakTicks--;
        }
        if (this.active) {
            if (!hasPilot) {
                this.active = false;
                return;
            }
            this.energy -= ENERGY_DRAIN;
            if (this.energy <= 0) {
                this.energy = 0;
                this.active = false;
                this.cooldown = COOLDOWN_TICKS;
            }
        } else if (this.energy < ENERGY_MAX) {
            this.energy = Math.min(ENERGY_MAX, this.energy + ENERGY_REGEN);
        }
    }

    /** 切换请求（服务端校验后执行）。 */
    public ToggleResult toggle() {
        if (!this.capable) {
            return ToggleResult.NOT_CAPABLE;
        }
        if (this.active) {
            this.active = false;
            return ToggleResult.OFF;
        }
        if (this.cooldown > 0) {
            return ToggleResult.COOLDOWN;
        }
        if (this.energy < ENERGY_MAX / 10) {
            return ToggleResult.NO_ENERGY;
        }
        this.active = true;
        return ToggleResult.ON;
    }

    /** 发射武器：隐身破环（开关不变，但 RCS 立刻回到未隐身水平）。 */
    public void onWeaponFire() {
        if (this.active) {
            this.breakTicks = WEAPON_BREAK_TICKS;
        }
    }

    /** 受伤破环（被打中时隐身失效一小段时间）。 */
    public void onHurt() {
        if (this.active) {
            this.breakTicks = Math.max(this.breakTicks, WEAPON_BREAK_TICKS);
        }
    }

    // ---------------------------------------------------------------- 持久化

    public void save(CompoundTag tag) {
        tag.putBoolean("StealthOn", this.active);
        tag.putInt("StealthEnergy", this.energy);
        tag.putInt("StealthCooldown", this.cooldown);
    }

    public void load(CompoundTag tag) {
        this.active = tag.getBoolean("StealthOn");
        this.energy = tag.contains("StealthEnergy")
                ? Mth.clamp(tag.getInt("StealthEnergy"), 0, ENERGY_MAX) : ENERGY_MAX;
        this.cooldown = Math.max(0, tag.getInt("StealthCooldown"));
    }

    /** 切换结果：客户端据此显示不同提示。 */
    public enum ToggleResult {
        ON, OFF, NOT_CAPABLE, COOLDOWN, NO_ENERGY
    }
}
