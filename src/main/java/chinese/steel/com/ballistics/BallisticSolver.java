package chinese.steel.com.ballistics;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * 外弹道解算器（纯数学：只依赖 {@link Vec3} 与 {@link Mth}，不碰 {@code Level} / 渲染 / 实体，服务端与客户端共用同一份实现）。
 *
 * 弹道由客户端自行推算（服务端只同步炮塔朝向，不逐发发包）。如果服务端用一套公式算提前量、客户端用另一套画轨迹，慢放的抛物线会明显偏离炮口指向，看起来像「炮口指东、弹往西飞」。所以「积
 * 分器 + 瞄准解算」只有这一份实现：服务端拿它算开火诸元，客户端拿它重建轨迹。
 *
 * 物理模型
 *
 *   a = -g·ŷ - k·|v|·v            （二次阻力，30mm 弹跨音速段的主导项）
 *   v ← v + a·dt ;  p ← p + v·dt   （半隐式欧拉，dt = 1/8 tick）
 * 半隐式（先更新速度再更新位置）比显式欧拉稳定；{@code dt} 取 1/8 tick 时与 200 子步参考解的落点差 &lt; 0.01 格，见 {@code tools/ciws_ballistic_sim.py} 的收敛回归。
 *
 * 瞄准解算（为什么不是「直接指向目标」）
 * 有重力就必须抬射角，有飞行时间就必须算提前量，两者互相依赖：
 * - 内层：给定方位角与一个「假定的落点」，用 Illinois 试位法解俯仰角，使弹道恰好穿过该点（残差 &lt; 0.01 格）；
 * - 外层：设目标在 {@code t} 后到达 {@code target + v·t + ½·a·t²}，解出的实际飞行时间应等于 {@code t}。把残差 {@code h(t) = flight(t) − t} 当作一元函数，在 {@code [0, 交战窗口]} 上再
 * 做一次 Illinois 试位。
 *
 * 外层为什么不用「t ← 实际飞行时间」的朴素迭代：{@code h} 的斜率是 {@code v_法向 / v_弹丸 − 1}，对 3 格/tick 的横穿目标斜率只有 −0.06，朴素迭代的收敛率接近 1，并且中间量会甩到
 * 几十 tick 之外（实测 4 次迭代后仍差 3.8 格）。带区间的试位法有单调区间保证，不会甩飞。
 *
 * 几何原点用炮耳（俯仰轴）而不是炮口：炮口在炮管末端、随俯仰角移动，拿它当原点会让「抬高 → 炮口前移 → 所需角度变化 → 再抬高」形成正反馈。炮耳在旋转轴上，用「炮耳 → 目标」解算才是
 * 无反馈的稳定解（与 {@code Type1130Entity} 的注释同源）。
 */
public final class BallisticSolver {

    /** 每 tick 的积分子步数。8 步 = dt 0.125 tick，48 格弹道的落点误差 &lt; 0.01 格。 */
    public static final int SUBSTEPS = 8;
    public static final double DT = 1.0D / SUBSTEPS;

    /** 弹道采样间隔（tick）：0.5 tick 一段，48 格弹道约 30 个采样点。 */
    public static final double SAMPLE_STEP = 0.5D;

    /**
     * 单条弹道最长积算时间（tick）。
     *
     * 120 → 180：300 格交战距离的弹丸要飞 81.5 tick，高抛弹道更长（窗口 120 + 余量）；
     * 上限低于实际飞行时间时，解算器拿不到「飞出斜距」那一刻，只能吐一个错误射角。
     */
    public static final double MAX_FLIGHT_TICKS = 180.0D;

    /** 水平距离小于该值时保持原方位角（目标几乎在正上方时 atan2 会抖）。 */
    private static final double MIN_YAW_HORIZ = 0.10D;

    /** 外层（提前量）试位法迭代上限：斜率平缓时约 6 次收敛，14 只是安全上限。 */
    private static final int LEAD_ITERATIONS = 14;

    /** 内层（俯仰）试位法迭代上限：通常 5 次内收敛。 */
    private static final int ELEVATION_ITERATIONS = 14;

    /** 俯仰解算的收敛阈值（格）：0.01 格在 48 格外是 0.012° 的角误差。 */
    private static final double ELEVATION_TOLERANCE = 0.01D;

    /** 弹着残差超过该值（格）就认为打不中，只能跟踪不能开火。 */
    private static final double HIT_TOLERANCE = 0.60D;

    /**
     * 目标相对炮耳的水平距离小于该值（格）时视为「正上方/正下方」。
     *
     * 这种几何没有可用射角：弹丸在整个上升段必然横向漂移 {@code v·cosθ·t} （72 格高时即使 85° 也要漂 9 格），任何俯仰角都打不中。此处按最大仰角指向（看起来是「抬起来追」），
     * 但标记为不可开火。
     */
    private static final double NEAR_VERTICAL = 2.0D;

    /** 提前量解算的收敛阈值（tick）：0.02 tick 在 3 格/tick 下是 0.06 格。 */
    private static final double LEAD_TOLERANCE = 0.02D;

    // ---------------------------------------------------------------- 数据结构

    /**
     * 发射装置几何 + 交战窗口。
     *
     * {@code maxInterceptTicks} 与炮塔的索敌半径是两个量：索敌半径决定「能不能发现」，交战窗口决定「这一发还追不追得上」。高机动横穿目标的提前量会把拦截点推到几十格之外、飞行时
     * 间急剧变长，超窗就说明目标在弹丸到达前已经离开交战线，此时照窗口边界取瞄准点（炮塔仍然朝正确方向跟），并由 {@link Solution#feasible()} 告诉调用方不要开火。
     * @param pivot 炮耳世界坐标
     * @param barrelLength 炮耳到炮口的距离（格）
     * @param minPitch 最低俯仰角（度）
     * @param maxPitch 最高俯仰角（度）
     * @param maxInterceptTicks 允许的最大弹丸飞行时间（tick）
     */
    public record Mount(Vec3 pivot, double barrelLength, float minPitch, float maxPitch,
                        double maxInterceptTicks) {
    }

    /** 一条解算完成的弹道：等时间间隔的采样点 + 达到的最长飞行时间。 */
    public static final class Path {
        public final Vec3[] points;
        public final float[] times;

        Path(Vec3[] points, float[] times) {
            this.points = points;
            this.times = times;
        }

        public int size() {
            return this.points.length;
        }

        public Vec3 end() {
            return this.points[this.points.length - 1];
        }

        /** 实际积算到的飞行时间（tick）。 */
        public float flightTicks() {
            return this.times[this.times.length - 1];
        }

        /** 按时间线性插值取轨迹上的点（{@code t} 会被夹到 [0, flightTicks]）。 */
        public Vec3 at(double t) {
            int n = this.points.length;
            if (t <= 0.0D) {
                return this.points[0];
            }
            if (t >= this.times[n - 1]) {
                return this.points[n - 1];
            }
            int lo = 0;
            int hi = n - 1;
            while (hi - lo > 1) {
                int mid = (lo + hi) >>> 1;
                if (this.times[mid] <= t) {
                    lo = mid;
                } else {
                    hi = mid;
                }
            }
            double span = this.times[hi] - this.times[lo];
            double f = span <= 1.0E-9D ? 0.0D : (t - this.times[lo]) / span;
            return this.points[lo].lerp(this.points[hi], f);
        }

        /**
         * 截断副本：保留 {@code cutTime} 之前的所有采样点，并把 {@code cutPoint} 作为精确终点追加进去（世界裁剪 / 命中实体时用，避免用采样点近似弹着点）。
         */
        public Path trimmed(double cutTime, Vec3 cutPoint) {
            List<Vec3> pts = new ArrayList<>();
            List<Float> tms = new ArrayList<>();
            for (int i = 0; i < this.points.length; i++) {
                if (this.times[i] >= cutTime) {
                    break;
                }
                pts.add(this.points[i]);
                tms.add(this.times[i]);
            }
            pts.add(cutPoint);
            tms.add((float) Math.max(cutTime, 0.0D));
            return new Path(pts.toArray(new Vec3[0]), toFloats(tms));
        }
    }

    /**
     * 瞄准解：方位角 / 俯仰角（度）+ 到达拦截点的真实飞行时间（tick） + 拦截点距离（格）+ 是否在交战窗口内（false = 追不上，只能跟踪不能开火）。
     */
    public record Solution(float yaw, float pitch, float flight, float range, boolean feasible) {
    }

    /** 内层俯仰解：解出的俯仰角 + 飞行时间 + 该射角下的弹着残差（格）。 */
    private record Elevation(double pitch, double flight, double miss) {
    }

    /** 一次试探积分的结果：高度误差（正=打高）+ 到瞄准点水平距离的飞行时间。 */
    private record Probe(double miss, double flight) {
    }

    /** 一次提前量试探：残差 h = 实际飞行时间 − 假定时间。 */
    private record LeadEval(double residual, float yaw, double pitch, double flight,
                            double range, double miss) {
    }

    // ---------------------------------------------------------------- 发射几何

    /** 炮口方向单位向量。约定：yaw 0 指向 +Z，pitch 正值为抬高（与实体 yRot/xRot 一致）。 */
    public static Vec3 launchDir(float yawDeg, float pitchDeg) {
        double yaw = Math.toRadians(yawDeg);
        double pitch = Math.toRadians(pitchDeg);
        double cp = Math.cos(pitch);
        return new Vec3(-Math.sin(yaw) * cp, Math.sin(pitch), Math.cos(yaw) * cp);
    }

    /** 炮口世界坐标：炮耳 + 沿方位角前伸 {@code L·cos(pitch)} + 垂直 {@code L·sin(pitch)}。 */
    public static Vec3 muzzleOf(Mount mount, float yawDeg, float pitchDeg) {
        double yaw = Math.toRadians(yawDeg);
        double pitch = Math.toRadians(pitchDeg);
        double reach = mount.barrelLength() * Math.cos(pitch);
        Vec3 pivot = mount.pivot();
        return new Vec3(
                pivot.x - Math.sin(yaw) * reach,
                pivot.y + mount.barrelLength() * Math.sin(pitch),
                pivot.z + Math.cos(yaw) * reach);
    }

    // ---------------------------------------------------------------- 积分

    /**
     * 积分一条弹道（自由飞行，不做世界碰撞，碰撞由调用方按需裁剪）。
     * @param origin 起点（炮口）
     * @param dir 方向（应已归一化）
     * @param bp 物理参数
     * @param maxTick 最长积算时间（tick）
     * @return 采样间隔 {@link #SAMPLE_STEP} 的弹道
     */
    public static Path simulate(Vec3 origin, Vec3 dir, BallisticParams bp, double maxTick) {
        double vx = dir.x * bp.muzzleSpeed();
        double vy = dir.y * bp.muzzleSpeed();
        double vz = dir.z * bp.muzzleSpeed();
        double px = origin.x;
        double py = origin.y;
        double pz = origin.z;
        double limit = Math.min(maxTick, MAX_FLIGHT_TICKS);

        List<Vec3> pts = new ArrayList<>();
        List<Float> tms = new ArrayList<>();
        pts.add(origin);
        tms.add(0.0F);

        double t = 0.0D;
        double nextSample = SAMPLE_STEP;
        while (t < limit) {
            double speed = Math.sqrt(vx * vx + vy * vy + vz * vz);
            double k = bp.drag() * speed;
            vx += -k * vx * DT;
            vy += (-k * vy - bp.gravity()) * DT;
            vz += -k * vz * DT;
            px += vx * DT;
            py += vy * DT;
            pz += vz * DT;
            t += DT;
            if (t + 1.0E-9D >= nextSample) {
                pts.add(new Vec3(px, py, pz));
                tms.add((float) t);
                nextSample += SAMPLE_STEP;
            }
        }
        Vec3 last = pts.get(pts.size() - 1);
        if (last.distanceToSqr(px, py, pz) > 1.0E-8D) {
            pts.add(new Vec3(px, py, pz));
            tms.add((float) t);
        }
        return new Path(pts.toArray(new Vec3[0]), toFloats(tms));
    }

    /** 便捷重载：用满 {@link #MAX_FLIGHT_TICKS}。 */
    public static Path simulate(Vec3 origin, Vec3 dir, BallisticParams bp) {
        return simulate(origin, dir, bp, MAX_FLIGHT_TICKS);
    }

    private static float[] toFloats(List<Float> list) {
        float[] out = new float[list.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = list.get(i);
        }
        return out;
    }

    // ---------------------------------------------------------------- 瞄准解算

    /**
     * 解出「打中 {@code target}（含提前量）」所需的方位角与俯仰角。
     *
     * 目标未来位置用二阶外推 {@code target + v·t + ½·a·t²}：洲际导弹的助推段在加速并程序转弯、
     * 中段受自身重力弯弧、末段按转向速率转弯，纯线性外推（{@code a = 0}）在几十 tick 的拦截视界
     * 下会系统性落后/落后下方好几格，表现为「炮塔一直开火但永远打不中」。加速度由调用方按
     * 位置差分估计（见 {@code Type1130Entity} 的运动估计），弹道恒定段（巡航/惯性）a 近似常量，
     * 二阶外推即精确解。
     *
     * @param mount 发射装置几何与交战窗口
     * @param keepYawDeg 水平距离过近时沿用的方位角（通常传当前朝向）
     * @param target 目标点（通常取目标包围盒中心）
     * @param targetVel 目标速度（格/tick）
     * @param targetAccel 目标加速度（格/tick²），恒定机动假设下的二阶项
     */
    public static Solution solveAim(Mount mount, float keepYawDeg, Vec3 target, Vec3 targetVel,
                                    Vec3 targetAccel, BallisticParams bp) {
        // 正上方/正下方：没有可用射角，弹丸在上升段必然横向漂移（72 格高时即使 85°
        // 也要漂 9 格），任何俯仰角都打不中。按最大仰角指向（看起来是"抬起来追"），不开火。
        Vec3 toTarget = target.subtract(mount.pivot());
        if (Math.sqrt(toTarget.x * toTarget.x + toTarget.z * toTarget.z) < NEAR_VERTICAL) {
            return new Solution(keepYawDeg, mount.maxPitch(), 0.0F,
                    (float) toTarget.length(), false);
        }
        double window = Math.min(mount.maxInterceptTicks(), MAX_FLIGHT_TICKS);
        LeadEval atZero = evalLead(mount, keepYawDeg, target, targetVel, targetAccel, 0.0D, bp);
        LeadEval atEnd = evalLead(mount, keepYawDeg, target, targetVel, targetAccel, window, bp);
        if (atEnd.residual() > 0.0D) {
            // 整个窗口内都追不上（目标比弹丸快且正在远离）：按窗口边界瞄准，不开火
            return toSolution(atEnd, window, false);
        }
        if (atZero.residual() <= 0.0D) {
            // 目标迎面扑来，零提前量即可命中
            return toSolution(atZero, window, true);
        }
        // h(t) 在 [0, window] 上单调减（飞行时间随提前量增长得比 t 慢），试位法必收敛
        double a = 0.0D;
        double b = window;
        double fa = atZero.residual();
        double fb = atEnd.residual();
        LeadEval best = atEnd;
        for (int i = 0; i < LEAD_ITERATIONS; i++) {
            double t = b - fb * (b - a) / (fb - fa);
            LeadEval e = evalLead(mount, keepYawDeg, target, targetVel, targetAccel, t, bp);
            best = e;
            if (Math.abs(e.residual()) < LEAD_TOLERANCE) {
                break;
            }
            if (e.residual() > 0.0D) {
                a = t;
                fa = e.residual();
                fb *= 0.5D;
            } else {
                b = t;
                fb = e.residual();
                fa *= 0.5D;
            }
        }
        return toSolution(best, window, true);
    }

    private static Solution toSolution(LeadEval e, double window, boolean feasible) {
        return new Solution(e.yaw(),
                (float) Mth.clamp(e.pitch(), -90.0D, 90.0D),
                (float) e.flight(),
                (float) e.range(),
                feasible && e.flight() <= window + 1.0E-3D
                        && Math.abs(e.miss()) <= HIT_TOLERANCE);
    }

    /**
     * 假定目标 {@code t} 个 tick 后到达 {@code target + v·t + ½·a·t²}，解出该点的俯仰角并回报残差。
     *
     * 二阶项 {@code ½·a·t²} 的 {@code t} 是「假定时间」本身：试位法收缩时 {@code t} 变化，
     * 外推点随之沿加速度方向弯曲，与解出的飞行时间自洽。
     */
    private static LeadEval evalLead(Mount mount, float keepYawDeg, Vec3 target, Vec3 targetVel,
                                     Vec3 targetAccel, double t, BallisticParams bp) {
        Vec3 aim = target.add(targetVel.scale(t)).add(targetAccel.scale(0.5D * t * t));
        Vec3 d = aim.subtract(mount.pivot());
        double horiz = Math.sqrt(d.x * d.x + d.z * d.z);
        float yaw = keepYawDeg;
        if (horiz >= MIN_YAW_HORIZ) {
            yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        }
        Elevation elev = solveElevation(mount, yaw, aim, bp);
        return new LeadEval(elev.flight() - t, yaw, elev.pitch(), elev.flight(),
                aim.distanceTo(mount.pivot()), elev.miss());
    }

    /**
     * 内层：给定方位角，解出让弹道穿过 {@code aim} 的俯仰角。
     *
     * 误差函数 {@code miss(θ)} = 「弹道经过瞄准点的水平距离时，比瞄准点高多少」。在 [minPitch, maxPitch] 上单调递增（射角越高打得越远），所以试位法必定收敛。用 Illinois 变体
     * ：某一端点被连续保留时把它的函数值减半，避免单侧停滞。
     */
    private static Elevation solveElevation(Mount mount, float yaw, Vec3 aim, BallisticParams bp) {
        double lo = mount.minPitch();
        double hi = mount.maxPitch();
        Probe pLo = probe(mount, yaw, lo, aim, bp);
        if (pLo.miss() >= 0.0D) {
            // 最低射角仍打高（目标极近且在高处）：取最低角，让弹道自然下坠
            return new Elevation(lo, pLo.flight(), pLo.miss());
        }
        Probe pHi = probe(mount, yaw, hi, aim, bp);
        if (pHi.miss() <= 0.0D) {
            // 最高射角仍打低（超出最大射程）：取最高角，打不到也要指出方向
            return new Elevation(hi, pHi.flight(), pHi.miss());
        }
        double a = lo;
        double b = hi;
        double fa = pLo.miss();
        double fb = pHi.miss();
        Elevation best = new Elevation(hi, pHi.flight(), pHi.miss());
        for (int i = 0; i < ELEVATION_ITERATIONS; i++) {
            double th = b - fb * (b - a) / (fb - fa);
            Probe p = probe(mount, yaw, th, aim, bp);
            best = new Elevation(th, p.flight(), p.miss());
            if (Math.abs(p.miss()) < ELEVATION_TOLERANCE) {
                return best;
            }
            if (p.miss() < 0.0D) {
                a = th;
                fa = p.miss();
                fb *= 0.5D;
            } else {
                b = th;
                fb = p.miss();
                fa *= 0.5D;
            }
        }
        return best;
    }

    /**
     * 以 {@code pitch} 发射，求弹道与瞄准点在等斜距球面上的垂直偏移。
     *
     * 度量方式：设瞄准方向 {@code u = normalize(aim − muzzle)}、斜距 {@code R}，沿弹道找「到炮口距离首次达到 R」的点 {@code p*}，取 {@code miss = (p* − muzzle) · n}，其
     * 中 {@code n} 是垂直于 {@code u}、朝上的单位向量。正值 = 从瞄准点上方掠过，负值 = 从下方掠过。
     *
     * 为什么不用「在目标的水平距离处比高度」：那样在近垂直射击时会失效，目标几乎在正上方时水平距离只有炮口偏移量（约 0.16 格），弹道刚出膛就"到达"了，于是任何射角都判成「打低」，
     * 解算器直接顶到最大仰角，飞行时间还算出 0.5 tick。等斜距度量对平射与高射是同一套公式，平射时 {@code n ≈ 上}，退化成原来的高度比较。
     *
     * 这里不调用 {@link #simulate}：解算要跑几十次试探，构建折线会产生大量短命对象。标量积分只保留上一步的标量状态，零分配（除返回的记录）。
     */
    private static Probe probe(Mount mount, float yaw, double pitch, Vec3 aim, BallisticParams bp) {
        Vec3 muzzle = muzzleOf(mount, yaw, (float) pitch);
        Vec3 d = aim.subtract(muzzle);
        double slant = d.length();
        if (slant < 1.0E-4D) {
            return new Probe(0.0D, 0.0D);
        }
        Vec3 u = d.scale(1.0D / slant);
        // n = 垂直于瞄准方向的「上」方向；正上/正下时退化，改用水平前向
        Vec3 n = new Vec3(0.0D, 1.0D, 0.0D).subtract(u.scale(u.y));
        if (n.lengthSqr() < 1.0E-4D) {
            n = new Vec3(-Math.sin(Math.toRadians(yaw)), 0.0D, Math.cos(Math.toRadians(yaw)));
        }
        n = n.normalize();
        double nx = n.x;
        double ny = n.y;
        double nz = n.z;

        Vec3 dir = launchDir(yaw, (float) pitch);
        double speed = bp.muzzleSpeed();
        double vx = dir.x * speed;
        double vy = dir.y * speed;
        double vz = dir.z * speed;
        double px = muzzle.x;
        double py = muzzle.y;
        double pz = muzzle.z;
        // 阻力让飞行时间比真空估算长，给 1.8 倍余量确保能飞出斜距（再多只是白烧 CPU：
        // 180 格的探针每次要跑 500 多个子步，解算一次要几十次探针）
        double limit = Math.min(MAX_FLIGHT_TICKS, 1.8D * slant / speed + 3.0D);

        double t = 0.0D;
        double prevDist = 0.0D;
        double prevOff = 0.0D;
        double prevT = 0.0D;
        while (t < limit) {
            double v = Math.sqrt(vx * vx + vy * vy + vz * vz);
            double k = bp.drag() * v;
            vx += -k * vx * DT;
            vy += (-k * vy - bp.gravity()) * DT;
            vz += -k * vz * DT;
            px += vx * DT;
            py += vy * DT;
            pz += vz * DT;
            t += DT;
            double ex = px - muzzle.x;
            double ey = py - muzzle.y;
            double ez = pz - muzzle.z;
            double dist = Math.sqrt(ex * ex + ey * ey + ez * ez);
            double off = ex * nx + ey * ny + ez * nz;
            if (dist >= slant) {
                double span = dist - prevDist;
                double f = span <= 1.0E-9D ? 0.5D : (slant - prevDist) / span;
                return new Probe(prevOff + (off - prevOff) * f, prevT + (t - prevT) * f);
            }
            prevDist = dist;
            prevOff = off;
            prevT = t;
        }
        // 没飞出斜距（初速太低/阻力太大）：用最后一点的偏移，让试位法继续收缩
        return new Probe(prevOff, t);
    }

    private BallisticSolver() {
    }
}
