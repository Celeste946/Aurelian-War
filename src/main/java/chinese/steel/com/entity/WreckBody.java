package chinese.steel.com.entity;

/**
 * 残骸刚体端口：{@link WreckFx} 的翻滚坠毁物理只通过这两个方法写姿态，机型内部怎么存姿态（四元数同步槽 / 欧拉同步槽）是机型自己的事。
 *
 * 为什么需要端口
 * 三型喷气机的姿态是一个四元数（{@code DATA_ATTITUDE}），B-2 / AH-64 是俯仰 + 滚转两个欧拉量（{@code DATA_PITCH} / {@code DATA_ROLL}）。残骸翻滚必须由服务端权威推进并写回
 * 同步槽（客户端在残骸态只读同步值、不预测），所以「谁来改姿态」这件事要有统一入口，而不是在 {@code WreckFx} 里写四条 {@code instanceof} 分支各改各的字段。
 *
 * 符号约定与 {@code AttitudeIntegrator.applyBodyRates} 一致：俯仰正 = 抬头、滚转正 = 右翼下沉、偏航正 = 机头右偏，单位为度。
 *
 * 方法名不得与 {@code Entity} 同名（Loom 会把 {@code Entity} 的方法重映射成 intermediary 名，自定义接口不映射，同名会在服务端抛
 * {@code AbstractMethodError}）。
 */
public interface WreckBody {

    /**
     * 按体轴角速度增量转一帧（空中翻滚）。
     * @param pitchDeg 绕机体右轴，正 = 抬头
     * @param rollDeg 绕机体纵轴，正 = 右翼下沉
     * @param yawDeg 绕机体上轴，正 = 机头右偏
     */
    void wreckRotate(float pitchDeg, float rollDeg, float yawDeg);

    /**
     * 朝「机腹贴地 + 保留当前航向 + 指定残姿态」收敛（触地滑行 / 停稳）。
     * @param k 本 tick 的收敛比例（0..1）
     * @param restPitchDeg 停稳后的俯仰角（度）
     * @param restRollDeg 停稳后的滚转角（度）
     */
    void wreckSettle(float k, float restPitchDeg, float restRollDeg);
}
