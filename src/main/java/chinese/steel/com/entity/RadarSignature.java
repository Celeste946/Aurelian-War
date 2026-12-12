package chinese.steel.com.entity;

import chinese.steel.com.radar.RadarBand;
import net.minecraft.world.phys.Vec3;

/**
 * 「可被雷达/红外探测」的载具统一接口。
 *
 * <p>J-20 与 {@link AbstractAircraftEntity} 是两条独立的继承链（前者用四元数姿态，
 * 后者用速度矢量 + 欧拉角），雷达服务不该为它们各写一套扫描代码。这个接口只暴露
 * 雷达判定真正需要的东西：<b>方向性 RCS + 三项状态倍率 + 机头方向 + 空速 + 红外特征</b>。
 *
 * <h2>为什么这么多 default 方法</h2>
 * 三个倍率的默认值都是「不影响」：{@link #stealthRcsFactor()} 取主动隐身状态（无隐身
 * 能力的机型恒为 1），其余四项默认 1 / 0 / false。于是新增机型只需实现
 * {@link #rcsProfile()} 与两个几何量，想要弹舱暴露、电磁静默、低红外才逐项覆写——
 * 接口变宽了，但每个实现类要写的代码反而更少。
 *
 * <p>实现方必须保证：所有倍率在<b>服务端</b>计算后经 DataTracker 同步，客户端只读。
 * {@link #stealth()} 在客户端返回同一个对象（只读视图），不要在客户端调用其写方法。
 */
public interface RadarSignature {

    /** 隐身状态（含基础 RCS、能量、冷却）。 */
    StealthState stealth();

    /**
     * 机体在完好状态下的全向 RCS 三向值。
     *
     * <p>只含「机体固有特征」，不含涂层损耗 / 弹舱 / 速度 —— 这些由下面的倍率表达，
     * 保持单一职责：换涂层、开弹舱不该去改机体数据。
     */
    RcsProfile rcsProfile();

    /**
     * 隐身系统当前的「有效率」——把机体固有 RCS 缩放到原来的多少倍。
     *
     * <p>两种截然不同的机制共用一个出口：J-20 是主动隐身的能量（开启并有效时压到 1%），
     * B-2 是吸波涂层的完整度（涂层掉光 → 回到常规轰炸机量级）。放在同一个槽位是因为
     * 它们在雷达方程里的位置完全一致，都是「机体固有 RCS 的整体缩放」，
     * 不需要为每种机制各开一个乘数槽。
     */
    default float stealthRcsFactor() {
        return this.stealth().stealthFactor();
    }

    /** 弹舱 / 舱门 / 起落架舱等「开口」带来的 RCS 倍率（关闭 = 1）。 */
    default float bayRcsFactor() {
        return 1.0F;
    }

    /** 速度系数：跨音速激波与蒙皮加热抬高 RCS（亚音速轰炸机几乎不吃）。 */
    default float speedRcsFactor() {
        return StealthState.speedFactor(this.airspeed());
    }

    /**
     * 电磁静默对本雷达频段的探测系数（1.0 = 无影响）。
     *
     * @param band 正在照射本机的雷达频段 —— 同一个静默状态对不同频段效果不同
     */
    default float emSilenceFactor(RadarBand band) {
        return 1.0F;
    }

    /** 是否处于电磁静默（关闭主动辐射）。雷达告警（RWR）据此判断能否收到告警。 */
    default boolean silentRunning() {
        return false;
    }

    /** 红外特征（1.0 = 常规战斗机油门状态），红外截获距离 ∝ √此值。 */
    default float irSignature() {
        return 1.0F;
    }

    /** 机头在水平面上的单位向量（用于照射方位角）。 */
    Vec3 noseHorizontal();

    /** 空速（格/tick）：用于速度系数。 */
    float airspeed();
}
