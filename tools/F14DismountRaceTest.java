import chinese.steel.com.entity.FlightBody;
import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.FlightSpec;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * <b>离机竞态模拟</b>——按真实 tick 结构复刻「客户端预测 → Shift 离机 → 服务端
 * 无人接管」的完整时序，扫描网络延迟/抖动，观察客户端显示位置是否出现回拉。
 *
 * <h2>复刻的时序要素（与 F14Entity/AircraftDismount 的真实实现一一对应）</h2>
 * <ul>
 *   <li>有人驾驶：客户端权威（本地 step），每 tick 发 MoveVehicle 上报；
 *       服务端镜像（absMoveTo 采纳上报，撤销 step 的位移落位）。</li>
 *   <li>离机瞬间：客户端 dismountPending 冻结（20 tick 超时兜底），但玩家在收到
 *       passengers 包之前<b>仍是乘客</b>——原版 LocalPlayer.tick 仍每 tick 发
 *       MoveVehicle（内容=冻结位置 P0）。</li>
 *   <li>服务端 dismount()：采纳意图末态 → 清驾驶员（此后 MoveVehicle 被原版
 *       controllingPassenger 门控拒绝）→ 无人 step + applySpeedFade。</li>
 *   <li>客户端：收到 passengers 包 → F14ControlHandler 停预测；此后位置只由
 *       服务端位置包驱动（Entity.lerpTo = setPos）。</li>
 * </ul>
 *
 * <h2>观测</h2>
 * 客户端「显示位置」的回拉：沿飞行方向的位置倒退。
 *
 * <p>运行：
 * <pre>
 *   javac @tools/javac.args -d tools/harness tools/F14DismountRaceTest.java
 *   java  -cp @tools/javac.args F14DismountRaceTest
 * </pre>
 */
public final class F14DismountRaceTest {

    private static final int SPEED_FADE_TICKS = 40;
    private static final double SPEED_FADE_FLOOR = 0.15D;
    private static final int DISMOUNT_AT = 30;
    private static final int TICKS = 110;

    // ---------------------------------------------------------------- 事件

    private interface Action {
        void run(Sim s);
    }

    private record Packet(int arrival, Action action) {
    }

    // ---------------------------------------------------------------- 仿真状态

    private static final class Sim {
        final Body client = new Body();
        final Body server = new Body();
        final FlightModel cm = new FlightModel(FlightSpec.f14(20.0F));
        final FlightModel sm = new FlightModel(FlightSpec.f14(20.0F));
        final List<Packet> toServer = new ArrayList<>();
        final List<Packet> toClient = new ArrayList<>();

        boolean predicting = true;
        boolean dismountPending = false;
        int dismountPendingTicks;
        boolean serverPiloted = true;
        boolean clientKnowsDismount = false;
        boolean serverDismountDone = false;
        /** 客户端侧的 DATA_PILOT 同步值（1=有驾驶员；服务端 dismount 后清 0）。 */
        int clientDataPilot = 1;
        double fadeInit = 0.0D;
        int fadeTicks;
        Vec3 lastReported = new Vec3(0.0D, 100.0D, 0.0D);

        int pullbacks = 0;
        double maxPullback = 0.0D;
        double shownAlongPrev = 0.0D;
        boolean first = true;
    }

    // ---------------------------------------------------------------- 主流程

    public static void main(String[] args) {
        for (int lag = 1; lag <= 3; lag++) {
            for (int jitter = 0; jitter <= 1; jitter++) {
                run(lag, jitter, 0);
            }
        }
        // 乘客包延迟超过 dismountPending 20 tick 超时（弱网）：
        // 客户端恢复预测 → 服务端已无人 → 两端分叉 → 12 格强制传送循环
        System.out.println("---- 弱网：乘客包延迟超过 20 tick 冻结窗 ----");
        run(1, 0, 25);
        run(2, 0, 25);
        run(2, 0, 40);
    }

    /** @param passengersDelay 乘客包额外延迟（tick）；0=正常（2·lag） */
    private static void run(int baseLag, int jitter, int passengersDelay) {
        Sim s = new Sim();
        s.client.pos = new Vec3(0.0D, 100.0D, 0.0D);
        s.client.vel = new Vec3(0.0D, 0.0D, -2.0D);
        s.server.pos = new Vec3(0.0D, 100.0D, 0.0D);
        s.server.vel = new Vec3(0.0D, 0.0D, -2.0D);
        s.cm.setThrottle(0.6F);
        s.sm.setThrottle(0.6F);
        int dismountTick = DISMOUNT_AT;

        for (int t = 0; t < TICKS; t++) {
            final int ft = t;
            final int effLag = baseLag + (jitter == 1 ? (t % 7 == 0 ? 1 : 0) : 0);

            // ---------- 客户端 START_CLIENT_TICK（输入层：离机意图）----------
            if (t == dismountTick) {
                s.dismountPending = true;
                s.dismountPendingTicks = 20;
                final Vec3 p = copy(s.client.pos);
                final Vec3 v = copy(s.client.vel);
                // DismountIntentPayload（t 发出，t+lag 服务端处理）
                s.toServer.add(new Packet(t + effLag, sim -> {
                    // AircraftDismount.dismount()：采纳末态 + 清驾驶员 + 起表
                    sim.server.pos = copy(p);
                    sim.server.vel = copy(v);
                    sim.serverPiloted = false;
                    sim.serverDismountDone = true;
                    sim.fadeInit = Math.hypot(v.x, v.z);
                    sim.fadeTicks = SPEED_FADE_TICKS;
                    sim.sm.setThrottle(0.0F);
                    sim.sm.resetControlTransients();
                    // passengers 包 → 客户端知道下机（往返 2·lag + 额外延迟）
                    sim.toClient.add(new Packet(ft + effLag * 2 + passengersDelay, sim2 ->
                            sim2.clientKnowsDismount = true));
                    // SetEntityDataPacket(DATA_PILOT=0)：服务端在 dismount 时写槽，
                    // 同 tick 末由 ServerEntity 广播 → 回程再耗一程 lag。
                    // 与 passengers 包同批到达（TCP 保序，且在本 tick 位置包之前）。
                    sim.toClient.add(new Packet(ft + effLag * 2 + passengersDelay, sim2 ->
                            sim2.clientDataPilot = 0));
                }));
            }
            if (s.dismountPending && --s.dismountPendingTicks <= 0) {
                s.dismountPending = false;
            }
            // 修复 1（F14Entity 客户端 tick）：冻结窗内若 DATA_PILOT 已被服务端
            // 清零（dismount 落地），立即停止预测 —— 不等乘客包、不等 20 tick 超时。
            if (s.dismountPending && s.predicting && s.clientDataPilot == 0) {
                s.dismountPending = false;
                s.predicting = false;
            }
            if (s.predicting && s.clientKnowsDismount) {
                s.predicting = false;   // F14ControlHandler：jet==null → 停预测
            }

            // ---------- 双端处理到达的包（先服务端）----------
            dispatch(s.toServer, t, s);
            dispatch(s.toClient, t, s);

            // ---------- 服务端实体 tick（tickServer 简化复刻）----------
            {
                boolean piloted = s.serverPiloted;
                FlightInput si = new FlightInput();
                if (piloted) {
                    si.pitch = 0.06F;   // 有人：维持高度（与客户端同输入）
                }
                s.sm.step(s.server, si, piloted);
                if (piloted) {
                    // 镜像：撤销 step 的位移落位（位置=最近一次上报）
                    s.server.pos = copy(s.lastReported);
                } else {
                    // 无人：applySpeedFade（内联，含 ticksLeft 递减）
                    if (s.fadeTicks > 0) {
                        if (!s.server.bodyOnGround()) {
                            // 空中不压速度（2026-12-04）：只消耗窗口，保留自然滑翔轨迹
                            if (--s.fadeTicks <= 0) {
                                s.fadeTicks = 0;
                            }
                        } else {
                            double tt = 1.0D - s.fadeTicks / (double) SPEED_FADE_TICKS;
                            double eased = tt * tt * (3.0D - 2.0D * tt);
                            double target = s.fadeInit * (1.0D - (1.0D - SPEED_FADE_FLOOR) * eased);
                            s.fadeTicks--;
                            double ch = Math.hypot(s.server.vel.x, s.server.vel.z);
                            if (!(ch <= target || ch < 1.0E-4D)) {
                                double k = target / ch;
                                s.server.vel = new Vec3(
                                        s.server.vel.x * k, s.server.vel.y, s.server.vel.z * k);
                            }
                        }
                    }
                }
                // ServerEntity：每 tick 广播位置包
                // 真实 lerpTo 语义：predicting 时丢弃，但偏差 > 12 格 = 强制传送，接受
                final Vec3 sp = copy(s.server.pos);
                s.toClient.add(new Packet(t + effLag, sim -> {
                    if (!sim.predicting) {
                        sim.client.pos = copy(sp);   // lerpTo → setPos
                    } else {
                        double dx = sp.x - sim.client.pos.x;
                        double dy = sp.y - sim.client.pos.y;
                        double dz = sp.z - sim.client.pos.z;
                        if (dx * dx + dy * dy + dz * dz > 144.0D) {
                            // isForcedTeleport(12 格)：接受强制传送
                            sim.client.pos = copy(sp);
                        }
                    }
                }));
            }

            // ---------- 客户端实体 tick ----------
            if (s.predicting && !s.dismountPending) {
                FlightInput ci = new FlightInput();
                ci.pitch = 0.06F;
                s.cm.step(s.client, ci, true);
            }

            // ---------- 客户端玩家 tick：仍是乘客 → 每 tick 发 MoveVehicle ----------
            if (!s.clientKnowsDismount) {
                final Vec3 rp = copy(s.client.pos);
                s.toServer.add(new Packet(t + effLag, sim -> {
                    // 原版 handleMoveVehicle：只有 controlling passenger 才被采纳
                    if (sim.serverPiloted) {
                        sim.lastReported = copy(rp);
                        sim.server.pos = copy(rp);
                    }
                }));
            }

            // ---------- 客户端显示位置统计（沿 -Z 飞行方向的分量）----------
            double shownAlong = -s.client.pos.z;
            if (!s.first) {
                double delta = shownAlong - s.shownAlongPrev;
                if (delta < -1.0E-6D) {
                    s.pullbacks++;
                    s.maxPullback = Math.max(s.maxPullback, -delta);
                    System.out.printf("    t=%d 回拉 %.3f 格（client z=%.2f → %.2f, server z=%.2f, predicting=%s, pending=%s, pilotSync=%d)%n",
                            t, -delta, s.shownAlongPrev, shownAlong, -s.server.pos.z,
                            s.predicting, s.dismountPending, s.clientDataPilot);
                }
            }
            s.first = false;
            s.shownAlongPrev = shownAlong;
        }

        System.out.printf("延迟 %d%s 乘客包+%d → 回拉 %2d 次（最大 %.3f 格）；"
                        + "终态 client z=%.1f / server z=%.1f%n",
                baseLag, jitter == 1 ? "±1抖动" : "      ", passengersDelay,
                s.pullbacks, s.maxPullback, -s.client.pos.z, -s.server.pos.z);
    }

    // ---------------------------------------------------------------- 工具

    private static void dispatch(List<Packet> queue, int tick, Sim s) {
        Iterator<Packet> it = queue.iterator();
        while (it.hasNext()) {
            Packet p = it.next();
            if (p.arrival() <= tick) {
                it.remove();
                p.action().run(s);
            }
        }
    }

    private static Vec3 copy(Vec3 v) {
        return new Vec3(v.x, v.y, v.z);
    }

    // ---------------------------------------------------------------- 桩体

    private static final class Body implements FlightBody {
        Vec3 pos = Vec3.ZERO;
        Vec3 vel = Vec3.ZERO;
        final Quaternionf orient = new Quaternionf();

        @Override
        public Quaternionf orientation() {
            return this.orient;
        }

        @Override
        public Vec3 bodyVelocity() {
            return this.vel;
        }

        @Override
        public void setBodyVelocity(Vec3 movement) {
            this.vel = movement;
        }

        @Override
        public void moveBody(MoverType type, Vec3 movement) {
            this.pos = this.pos.add(movement);
        }

        @Override
        public boolean bodyOnGround() {
            return false;
        }

        @Override
        public boolean isGearDown() {
            return true;
        }

        @Override
        public double bodyX() {
            return this.pos.x;
        }

        @Override
        public double bodyY() {
            return this.pos.y;
        }

        @Override
        public double bodyZ() {
            return this.pos.z;
        }
    }

    private F14DismountRaceTest() {
    }
}
