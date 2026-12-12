package chinese.steel.com.entity.flight;

import net.minecraft.world.phys.Vec3;

/**
 * 客户端权威载具的位置裁决器，把「这个位置该不该接受」与「上报位置意味着客户端在哪」从 {@code F14Entity} 里抽成纯逻辑，便于离线断言（不依赖 Minecraft 运行时）。
 *
 * F-14 / J-20 采用客户端权威位移：本地客户端跑 {@code FlightModel.step()}，位置经 {@code ServerboundMoveVehiclePacket} 上报；服务端只做「上报位置 + 一步积分」的延迟补偿。这条链
 * 上服务端→客户端的位置写入有三条，而旧实现只堵住了两条：
 *
 *   ClientboundMoveEntityPacket     → Entity.lerpTo()    predicting 时丢弃
 *   ClientboundSetEntityMotionPacket→ Entity.lerpMotion() predicting 时丢弃
 *   ClientboundMoveVehiclePacket    → Entity.absMoveTo()  没有过滤
 *
 * 第三条是服务端认为本次位移非法时发的校正包（原版 {@code ServerGamePacketListenerImpl.handleMoveVehicle}：沿速度矢量移动后若与方块相交，或「moved wrongly」残差 &gt; 0.0625 格
 * ，就把实体拉回上一位置并回发车辆位置包）。它走 {@code absMoveTo}，而原版 {@code Entity.absMoveTo(DDD)} 的实现是 {@code setPos()} + 把 {@code xo/yo/zo} 一起改成新值，于是渲染
 * 插值被跳过，机体在一帧内平移「服务端位置 − 客户端位置」那么多格。转弯时服务端那一步与客户端航迹的偏差最大，所以现象是 「转向做完的瞬间模型瞬移一下」。
 *
 * 本类只回答两个问题，且都是纯函数/纯状态机：
 * - {@link #acceptsServerPosition(boolean, boolean)}：这次服务端定位要不要落到本地副本；
 * - {@link Reports}：服务端收到的一串（可能不等间隔的）位置上报，等价于客户端当前位置是多少，旧实现的诊断直接拿「最近两次上报之差」当一步位移，上报间隔一旦变成 2 tick 就把偏差高估一
 * 倍（实测日志里 2~4 格「偏差」正是这么来的）。
 */
public final class PositionAuthority {

    /**
     * 预测期间「允许接受」的服务端位置偏差（格）：超过它才认为是真正的强制传送（{@code /tp}、维度切换、重生）。
     *
     * 取值依据（tools/F14_speed_teleport_sim.py）：正常飞行偏差 = 1 tick 位移（2.95 格）；弱网 100~200 ms = 2~4 tick（5.9~11.8 格）；真实传送通常几十格。12 格既覆盖弱网，又
     * 能把 {@code /tp} 30 格区分出来。
     */
    public static final double FORCED_TELEPORT_MIN = 12.0D;

    /**
     * 客户端位置上报的最大可信速度（格/tick）。
     *
     * F-14 加力 2.95、J-20 约 3.0；取 4.0 留约 35% 余量，避免高速俯冲误杀。
     */
    public static final double MAX_REPORT_SPEED = 4.0D;
    /** 单次上报允许的额外位移（格）：覆盖碰撞修正、姿态变化带来的抖动。 */
    public static final double REPORT_SLACK = 2.0D;
    /**
     * 速率闸最多按多少 tick 的间隔累计。
     *
     * 断流恢复时不能拿“100 tick 没上报”洗白一次几百格的传送；服务端镜像本来在 3 tick 后就会冻结，6 tick 已覆盖正常弱网抖动。
     */
    public static final int MAX_GATE_GAP = 6;

    private PositionAuthority() {
    }

    /**
     * 客户端位置上报是否在物理可信范围内。
     *
     * 原版 {@code handleMoveVehicle} 已有“moved too quickly”校验（{@code d² − |v|² > 100} 且非单机房主），但它的上限是每包 10 格，高频发送仍可达 200 格/秒。这里按“最
     * 大速度 × tick 间隔 + 余量”再收紧一层。
     *
     * 只用于有人驾驶的服务端上报；离机末态（{@code setPos}）、{@code /tp}、维度切换都不经过本闸。
     */
    public static boolean isPlausibleReport(double dx, double dy, double dz, int tickGap) {
        int gap = Math.max(1, Math.min(tickGap, MAX_GATE_GAP));
        double allowed = MAX_REPORT_SPEED * gap + REPORT_SLACK;
        return dx * dx + dy * dy + dz * dz <= allowed * allowed;
    }

    /**
     * 服务端定位（{@code absMoveTo} / {@code ClientboundMoveVehiclePacket}）是否允许落到本地副本。
     *
     * 客户端预测期间位置权威在本地：服务端副本是「客户端上一 tick 的位置 + 服务端自己积分的一步」，把它写回本地等于用一条落后且不同的轨迹覆盖权威轨迹，而且 {@code absMoveTo} 会
     * 连带清零渲染插值基准，跳变是一帧内发生的，观感就是瞬移。
     *
     * 非预测端（旁观者、下机后的遗留副本）必须接受：那时服务端才是唯一权威。
     * @param clientSide 当前副本是否在客户端
     * @param predicting 当前客户端是否正在本地预测这架飞机
     */
    public static boolean acceptsServerPosition(boolean clientSide, boolean predicting) {
        return !(clientSide && predicting);
    }

    /**
     * 预测期间收到服务端定位的处置：偏差超过 {@link #FORCED_TELEPORT_MIN} 时当作真实传送接受，其余一律忽略（由调用方决定是否记录日志）。
     * @param deviationSqr 服务端位置与本地位置之差的平方
     * @return true = 这是真正的强制传送，必须立即生效
     */
    public static boolean isForcedTeleport(double deviationSqr) {
        return deviationSqr > FORCED_TELEPORT_MIN * FORCED_TELEPORT_MIN;
    }

    /**
     * 服务端侧的「客户端位置上报」状态机。
     *
     * 它解决的问题
     * 诊断探针原本的做法是：
     *
     *   predicted = last + (last − prev);   // 假定两次上报正好相差 1 tick
     *   dev       = |serverPos − predicted|
     *
     * 但 {@code absMoveTo} 的调用间隔不是恒定的（原版允许同一 tick 多次、也允许隔 tick 一次），一旦间隔变成 2 tick，{@code last − prev} 就是两步位移，预测点被多推一步 ⇒ 偏
     * 差读数 ≈ 一整步（2~4 格），而真实偏差只有 0.004 格。日志因此长期在报「服务端位置偏离预测 2~4 格」，把正常状态渲染成了缺陷。
     *
     * 这里按 tick 数归一化得到「每 tick 位移」，再外推一步，才是「客户端当前在哪」。
     */
    public static final class Reports {

        private Vec3 last = Vec3.ZERO;
        private int lastTick = Integer.MIN_VALUE;
        /** 每 tick 的客户端位移（格/tick）。 */
        private Vec3 velocity = Vec3.ZERO;
        /** 最近两次有效上报之间的 tick 数（>=1）。 */
        private int gap = 1;
        private boolean has;

        /**
         * 记录一次上报（服务端 {@code absMoveTo} 内调用）。
         * @param pos 上报位置
         * @param tick 当前 tick（{@code entity.tickCount}）
         */
        public void sample(Vec3 pos, int tick) {
            if (this.has) {
                int dt = tick - this.lastTick;
                if (dt <= 0) {
                    // 同一 tick 内的重复上报：只更新位置，不污染速度估计
                    this.last = pos;
                    return;
                }
                this.velocity = pos.subtract(this.last).scale(1.0D / dt);
                this.gap = dt;
            }
            this.last = pos;
            this.lastTick = tick;
            this.has = true;
        }

        public boolean hasSample() {
            return this.has;
        }

        /** 最近一次上报位置。 */
        public Vec3 last() {
            return this.last;
        }

        /** 客户端每 tick 位移估计（格/tick）。 */
        public Vec3 velocity() {
            return this.velocity;
        }

        public int gap() {
            return this.gap;
        }

        /** 上一次有效上报的服务端 tick（速率闸算间隔用）。 */
        public int lastTick() {
            return this.lastTick;
        }

        /**
         * 客户端当前位置的线性外推：最近上报 + 一 tick 位移。
         *
         * 这只在「服务端需要替客户端估算当前点」时才用得上（例如离机交接、武器发射点）。不要再用它去和「服务端自己 step 出来的位置」做差当成「分叉」，第七轮就栽在这里：两者的
         * 时间基准（tick 相位、包到达节奏）本来就不对齐，差值既无法收敛也无法观测。判断一致性只有一个正确判据：服务端位置是否等于最近一次上报值（见
         * {@code F14Entity.tickServer} 的镜像段）。
         */
        public Vec3 currentEstimate() {
            return this.has ? this.last.add(this.velocity) : Vec3.ZERO;
        }

        public void reset() {
            this.last = Vec3.ZERO;
            this.lastTick = Integer.MIN_VALUE;
            this.velocity = Vec3.ZERO;
            this.gap = 1;
            this.has = false;
        }
    }
}
