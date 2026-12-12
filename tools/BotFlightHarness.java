import chinese.steel.com.entity.FlightBody;
import chinese.steel.com.entity.FlightInput;
import chinese.steel.com.entity.FlightModel;
import chinese.steel.com.entity.FlightSpec;
import chinese.steel.com.entity.ai.BotFlightLaw;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 人机控制律离线验证台：用<b>真实的</b> {@link FlightModel} + {@link BotFlightLaw} 字节码，
 * 跑「滑跑 → 抬轮 → 爬升 → 巡航 → 特技」全流程并输出可对比指标。
 *
 * <p>载体是桩体（{@link FlightBody}），与 {@code J20ManeuverHarness} 同一套纪律：
 * 这里跑绿 = 游戏里这段代码的数值行为跑绿（Python 复述模型做不到）。
 *
 * <p>接线与实体一致：空中置 {@code MANEUVER_BOT_PILOT}（直控杆量），地面走键盘通道；
 * 起落架动作位由桩体消费。
 *
 * <p>用法（项目根目录）：
 * <pre>
 *   javac -encoding UTF-8 -cp "build/classes/java/main;MC_JAR;JOML;..." -d tools/harness tools/BotFlightHarness.java
 *   java  -cp "tools/harness;build/classes/java/main;MC_JAR;JOML;..." BotFlightHarness
 * </pre>
 */
public final class BotFlightHarness {

    // ---------------------------------------------------------------- 桩体

    static final class Body implements FlightBody {
        final Quaternionf orient = new Quaternionf().rotateY((float) Math.PI);
        final FlightModel model;
        Vec3 vel;
        double x;
        double y;
        double z;
        boolean gearDown = true;
        double groundY;
        /** 前方 3 秒航程处的地表高度（预瞄）；平地为 0。 */
        double groundAhead;

        Body(FlightSpec spec, double alt, double speed, float pitchDeg, float bankDeg) {
            this.model = new FlightModel(spec, true);
            this.y = alt;
            this.vel = new Vec3(0.0D, 0.0D, -speed);
            // 机头指向 −Z（yaw = 180），再叠加俯仰/坡度
            this.orient.rotateY((float) Math.toRadians(180.0D))
                    .rotateX((float) Math.toRadians(pitchDeg))
                    .rotateZ((float) Math.toRadians(-bankDeg))
                    .normalize();
        }

        @Override public Quaternionf orientation() { return this.orient; }
        @Override public Vec3 bodyVelocity() { return this.vel; }
        @Override public void setBodyVelocity(Vec3 v) { this.vel = v; }
        @Override public void moveBody(MoverType type, Vec3 v) {
            this.x += v.x;
            this.y += v.y;
            this.z += v.z;
            if (this.y <= this.groundY) {          // 落地：贴地 + 吃掉向下速度（模拟原版碰撞）
                this.y = this.groundY;
                if (this.vel.y < 0.0D) {
                    this.vel = new Vec3(this.vel.x, 0.0D, this.vel.z);
                }
            }
        }
        @Override public boolean bodyOnGround() { return this.y <= this.groundY + 1.0E-6D; }
        @Override public boolean isGearDown() { return this.gearDown; }
        @Override public double bodyX() { return this.x; }
        @Override public double bodyY() { return this.y; }
        @Override public double bodyZ() { return this.z; }

        float heading() {
            Vector3f n = this.orient.transform(new Vector3f(0.0F, 0.0F, -1.0F));
            return (float) Math.toDegrees(Math.atan2(-n.x, n.z));
        }
        float pitch() { return FlightModel.pitchDegrees(this.orient); }
        float bank() { return FlightModel.bankAngle(this.orient) * Mth.RAD_TO_DEG; }
    }

    /** 地形：平地上的一堵墙（z = wallZ，飞机朝 −Z 飞）。 */
    static final class Wall {
        final double z;
        final double top;
        Wall(double z, double top) { this.z = z; this.top = top; }
        /** 前视净空（格）：墙在探测范围内且墙顶高于当前高度时返回到墙的距离。 */
        double ahead(Body b, double probe) {
            double d = b.z - this.z;
            if (d < 0.0D || d > probe || b.y >= this.top) {
                return probe;
            }
            return d;
        }
        boolean hit(Body b) { return b.z <= this.z && b.y < this.top; }
    }

    static final BotFlightLaw.Sensors S = new BotFlightLaw.Sensors();
    static final BotFlightLaw.Command C = new BotFlightLaw.Command();
    static final FlightInput IN = new FlightInput();

    static void step(Body b, BotFlightLaw law, FlightSpec spec, Wall wall) {
        S.onGround = b.bodyOnGround();
        S.speed = (float) b.vel.length();
        S.vy = (float) b.vel.y;
        S.y = b.y;
        S.groundY = b.groundY;
        S.groundAhead = b.groundAhead;
        S.probe = Math.max(64.0D, S.speed * 150.0D);
        S.terrainAhead = wall == null ? S.probe : wall.ahead(b, S.probe);
        S.heading = b.heading();
        S.pitchDeg = b.pitch();
        S.bankDeg = b.bank();
        S.upY = b.orient.transform(new Vector3f(0.0F, 1.0F, 0.0F)).y;
        S.x = b.x;
        S.z = b.z;
        S.gearDown = b.gearDown;

        law.tick(b.model, spec, S, C);

        IN.reset();
        IN.pitch = C.pitch;
        IN.turn = C.turn;
        IN.actions = C.actions;
        if ((C.actions & FlightInput.ACT_GEAR_TOGGLE) != 0) {
            b.gearDown = !b.gearDown;
        }
        // 与实体同构：AI 驾驶且已离地才置直控标志
        b.model.maneuverMode = S.onGround ? 0 : FlightModel.MANEUVER_BOT_PILOT;
        b.model.step(b, IN, true);
    }

    // ---------------------------------------------------------------- 用例

    static final class Result {
        String name;
        boolean ok;
        String detail = "";
    }

    /** 全流程：停在跑道上 → 起飞 → 爬升 → 巡航（期间自动表演技）。 */
    static Result mission(String name, FlightSpec spec, int ticks) {
        Body b = new Body(spec, 0.0D, 0.0D, 0.0F, 0.0F);
        BotFlightLaw law = new BotFlightLaw(28.0F, 70.0F, 70.0F, 7, 0.0D, 0.0D, 180.0F, 0.0D, 0.0D);
        Result r = new Result();
        r.name = name;
        int liftoff = -1;
        int cruise = -1;
        boolean touchedAfterLiftoff = false;
        boolean crashed = false;
        double maxAgl = 0.0D;
        int aeroDone = 0;
        BotFlightLaw.Aero lastAero = BotFlightLaw.Aero.NONE;
        BotFlightLaw.Aero lastReal = BotFlightLaw.Aero.NONE;
        boolean quiet = true;
        int quietSamples = 0;
        float cruiseAltMin = Float.MAX_VALUE;
        float cruiseAltMax = -Float.MAX_VALUE;
        float cruiseVMin = Float.MAX_VALUE;
        float cruiseVMax = -Float.MAX_VALUE;
        float cruiseBankMax = 0.0F;
        float cruisePitchMax = 0.0F;
        StringBuilder timeline = new StringBuilder();
        for (int t = 0; t < ticks; t++) {
            step(b, law, spec, null);
            double agl = b.y - b.groundY;
            maxAgl = Math.max(maxAgl, agl);
            if (liftoff < 0 && !b.bodyOnGround()) {
                liftoff = t;
            } else if (liftoff >= 0 && t > liftoff + 20 && b.bodyOnGround()) {
                touchedAfterLiftoff = true;
            }
            if (maxAgl > 15.0D && b.bodyOnGround()) {
                crashed = true;
            }
            if (cruise < 0 && law.phase() == BotFlightLaw.Phase.CRUISE) {
                cruise = t;
            }
            BotFlightLaw.Aero a = law.aero();
            if (a != BotFlightLaw.Aero.NONE && a != BotFlightLaw.Aero.RECOVER) {
                lastReal = a;
            }
            if (a != lastAero) {
                if (a == BotFlightLaw.Aero.NONE && lastAero != BotFlightLaw.Aero.NONE) {
                    aeroDone++;
                    timeline.append(" [").append(lastReal).append('@').append(t).append(']');
                }
                lastAero = a;
            }
            if (a != BotFlightLaw.Aero.NONE || law.pending() != BotFlightLaw.Aero.NONE) {
                quiet = false;
            }
            // 稳态指标只取「进入巡航后、第一次特技之前」的安静窗口：
            // 特技本来就会掉/涨高度，不能算进巡航稳定性
            if (quiet && cruise >= 0 && t > cruise + 80) {
                quietSamples++;
                cruiseAltMin = Math.min(cruiseAltMin, (float) agl);
                cruiseAltMax = Math.max(cruiseAltMax, (float) agl);
                cruiseVMin = Math.min(cruiseVMin, (float) b.vel.length());
                cruiseVMax = Math.max(cruiseVMax, (float) b.vel.length());
                cruiseBankMax = Math.max(cruiseBankMax, Math.abs(b.bank()));
                cruisePitchMax = Math.max(cruisePitchMax, Math.abs(b.pitch()));
            }
        }
        float cruiseV = law.cruiseSpeed();
        float endAgl = (float) (b.y - b.groundY);
        float endV = (float) b.vel.length();
        boolean altOk = cruiseAltMax - cruiseAltMin < 6.0F
                && Math.abs((cruiseAltMin + cruiseAltMax) * 0.5F - 70.0F) < 8.0F;
        boolean vOk = cruiseVMax - cruiseVMin < 0.12F && Math.abs(cruiseVMax - cruiseV) < 0.15F;
        boolean attitudeOk = cruiseBankMax < 32.0F && cruisePitchMax < 15.0F;
        // 特技结束后必须自己回到巡逻高度/速度（否则就是「做完动作回不来」）
        boolean recoverOk = Math.abs(endAgl - 70.0F) < 15.0F && Math.abs(endV - cruiseV) < 0.25F;
        r.ok = liftoff >= 0 && liftoff < 400 && !touchedAfterLiftoff && !crashed
                && cruise >= 0 && cruise < 1500 && quietSamples >= 100
                && altOk && vOk && attitudeOk && recoverOk && aeroDone >= 1;
        r.detail = String.format(Locale.ROOT,
                "离地@%d 巡航@%d 触地复飞=%s 坠毁=%s | 安静窗口(%d tick) 高度 %.1f~%.1f 速度 %.2f~%.2f(目标%.2f) "
                        + "坡度≤%.1f 俯仰≤%.1f | 末态 高度 %.1f 速度 %.2f | 特技 %d 次%s",
                liftoff, cruise, touchedAfterLiftoff, crashed, quietSamples, cruiseAltMin, cruiseAltMax,
                cruiseVMin, cruiseVMax, cruiseV, cruiseBankMax, cruisePitchMax, endAgl, endV,
                aeroDone, timeline);
        return r;
    }

    /** 强制单个特技：巡航稳定 200 tick 后开始，跑到动作结束。 */
    static Result aero(String name, FlightSpec spec, BotFlightLaw.Aero a, boolean right) {
        Body b = new Body(spec, 150.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        BotFlightLaw law = new BotFlightLaw(28.0F, 70.0F, 150.0F, 11, 0.0D, 0.0D, 180.0F, 150.0D, 0.0D);
        law.forceCruise(0.0D);
        Result r = new Result();
        r.name = name;
        for (int t = 0; t < 200; t++) {
            step(b, law, spec, null);
        }
        double alt0 = b.y;
        float v0 = (float) b.vel.length();
        law.forceAero(a, right, b.heading());
        int ticks = 0;
        float altMin = (float) b.y;
        float vMin = v0;
        float bankMax = 0.0F;
        boolean crashed = false;
        for (; ticks < 800; ticks++) {
            step(b, law, spec, null);
            altMin = Math.min(altMin, (float) b.y);
            vMin = Math.min(vMin, (float) b.vel.length());
            bankMax = Math.max(bankMax, Math.abs(b.bank()));
            if (b.bodyOnGround()) {
                crashed = true;
                break;
            }
            if (law.aero() == BotFlightLaw.Aero.NONE) {
                break;
            }
        }
        boolean done = law.aero() == BotFlightLaw.Aero.NONE;
        boolean level = Math.abs(b.bank()) < 6.0F && Math.abs(b.pitch()) < 12.0F;
        r.ok = done && !crashed && level;
        r.detail = String.format(Locale.ROOT,
                "完成=%s 坠毁=%s tick=%d | Δ高度 %+.1f 最低 %.1f | v %.2f→%.2f(最低 %.2f) | "
                        + "最大坡度 %.0f° 结束 俯仰 %+.1f 坡度 %+.1f",
                done, crashed, ticks, b.y - alt0, altMin, v0, (float) b.vel.length(), vMin,
                bankMax, b.pitch(), b.bank());
        return r;
    }

    /** 地形回避：巡航高度 70，前方 420 格处一堵 110 格高的墙。 */
    static Result terrain(String name, FlightSpec spec) {
        Body b = new Body(spec, 70.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        BotFlightLaw law = new BotFlightLaw(28.0F, 70.0F, 70.0F, 5, 0.0D, 0.0D, 180.0F, 70.0D, 0.0D);
        law.forceCruise(0.0D);
        Wall wall = new Wall(-420.0D, 110.0D);
        Result r = new Result();
        r.name = name;
        boolean hit = false;
        double altAtWall = 0.0D;
        int tick = 0;
        for (; tick < 600; tick++) {
            step(b, law, spec, wall);
            if (wall.hit(b)) {
                hit = true;
                altAtWall = b.y;
                break;
            }
            if (b.z < wall.z - 40.0D) {
                altAtWall = b.y;
                break;
            }
        }
        r.ok = !hit && altAtWall >= wall.top;
        r.detail = String.format(Locale.ROOT, "撞墙=%s 过墙高度 %.1f（墙顶 %.0f）tick=%d",
                hit, altAtWall, wall.top, tick);
        return r;
    }

    // ---------------------------------------------------------------- PVP 战斗场景

    /** 机头在水平面内的指向偏角（度）：与实体侧 BotCombat.bearingDeg 同口径。 */
    static double bearingTo(Body b, double tx, double tz) {
        double dx = tx - b.x;
        double dz = tz - b.z;
        double len = Math.max(1.0E-4D, Math.hypot(dx, dz));
        Vector3f nose = b.orient.transform(new Vector3f(0.0F, 0.0F, -1.0F));
        double dot = Mth.clamp(((dx / len) * nose.x + (dz / len) * nose.z)
                / Math.max(1.0E-4D, Math.hypot(nose.x, nose.z)), -1.0D, 1.0D);
        return Math.toDegrees(Math.acos(dot));
    }

    /**
     * PVP 追击咬尾：交战一个直线飞行的合成目标（纯数据，不依赖实体），
     * 断言交战生效、机头咬住目标、完成追近、战斗提速、全程不摔。
     */
    static Result combat(String name, FlightSpec spec) {
        Body b = new Body(spec, 70.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        BotFlightLaw law = new BotFlightLaw(28.0F, 70.0F, 70.0F, 5, 0.0D, 0.0D, 180.0F, 70.0D, 0.0D);
        law.forceCruise(0.0D);
        Result r = new Result();
        r.name = name;
        // 合成目标：前方 300 格、1.6 格/t 直线飞走（现实空战里的慢速喷气机；
        // ⚠️ 不能再慢 —— bot 的失速保护地板 ≈1.45，目标更慢时喷气机物理上
        // 无法跟飞，只能绕圈，那是包线边界不是控制律缺陷）
        double tx = 0.0D;
        double ty = 120.0D;
        double tz = -300.0D;
        boolean crashed = false;
        double minDist = Double.MAX_VALUE;
        double finalDist = Double.MAX_VALUE;
        float maxCombatV = 0.0F;
        double endBearing = 180.0D;
        for (int t = 0; t < 1400; t++) {
            step(b, law, spec, null);
            if (t >= 200) {
                law.engage(tx, ty, tz, 0.0D, 0.0D, -1.6D, 0.0D);
            }
            tz -= 1.6D;
            double d = Math.hypot(tx - b.x, tz - b.z);
            minDist = Math.min(minDist, d);
            finalDist = d;
            endBearing = bearingTo(b, tx, tz);
            if (t >= 400) {
                maxCombatV = Math.max(maxCombatV, (float) b.vel.length());
            }
            if (b.bodyOnGround()) {
                crashed = true;
                break;
            }
        }
        law.disengage();
        r.ok = !crashed && endBearing < 40.0D && minDist < 160.0D && finalDist < 320.0D
                && maxCombatV > 1.85F;
        r.detail = String.format(Locale.ROOT,
                "咬合偏角 %.1f° 最小距离 %.0f 末段距离 %.0f 战斗段最大速度 %.2f 坠毁=%s",
                endBearing, minDist, finalDist, maxCombatV, crashed);
        return r;
    }

    /**
     * PVP 规避改出：交战中触发一波规避机动，断言急转真的发生（坡度 &gt; 40°）、
     * 规避结束能改出回平、并重新咬住目标。
     */
    static Result combatEvade(String name, FlightSpec spec) {
        Body b = new Body(spec, 150.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        BotFlightLaw law = new BotFlightLaw(28.0F, 70.0F, 150.0F, 11, 0.0D, 0.0D, 180.0F, 150.0D, 0.0D);
        law.forceCruise(0.0D);
        Result r = new Result();
        r.name = name;
        double tx = 0.0D;
        double ty = 160.0D;
        double tz = -350.0D;
        boolean crashed = false;
        boolean sawEvade = false;
        float bankMaxDuringEvade = 0.0F;
        for (int t = 0; t < 1600; t++) {
            step(b, law, spec, null);
            if (t >= 200) {
                law.engage(tx, ty, tz, 0.0D, 0.0D, -1.6D, 0.0D);
            }
            if (t == 300) {
                law.evade();          // 模拟一波来袭：45 tick 规避
            }
            tz -= 1.6D;
            if (law.evadeTicks() > 0) {
                sawEvade = true;
                bankMaxDuringEvade = Math.max(bankMaxDuringEvade, Math.abs(b.bank()));
            }
            if (b.bodyOnGround()) {
                crashed = true;
                break;
            }
        }
        boolean level = Math.abs(b.bank()) < 10.0F && Math.abs(b.pitch()) < 15.0F;
        double bearing = bearingTo(b, tx, tz);
        r.ok = sawEvade && !crashed && level && bankMaxDuringEvade > 40.0F && bearing < 45.0D;
        r.detail = String.format(Locale.ROOT,
                "规避=%s 规避段最大坡度 %.0f° | 改出后 坡度 %+.1f 俯仰 %+.1f 咬合偏角 %.1f° 坠毁=%s",
                sawEvade, bankMaxDuringEvade, b.bank(), b.pitch(), bearing, crashed);
        return r;
    }

    /**
     * 巡航高度稳态误差回归：长巡航的<b>末段</b>、<b>仅在安静 tick</b>（无特技 /
     * 无备料）采样 —— 特技本来就会爬高掉高，混进来测的是特技不是稳态。
     * 安静样本的高度对目标平均偏差应小于 2.5 格 —— 高度积分修正的直接验证。
     */
    static Result altHold(String name, FlightSpec spec, int ticks) {
        Body b = new Body(spec, 70.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        BotFlightLaw law = new BotFlightLaw(28.0F, 70.0F, 70.0F, 5, 0.0D, 0.0D, 180.0F, 70.0D, 0.0D);
        law.forceCruise(0.0D);
        Result r = new Result();
        r.name = name;
        double sum = 0.0D;
        int n = 0;
        float bandMin = Float.MAX_VALUE;
        float bandMax = -Float.MAX_VALUE;
        for (int t = 0; t < ticks; t++) {
            step(b, law, spec, null);
            boolean quiet = law.aero() == BotFlightLaw.Aero.NONE
                    && law.pending() == BotFlightLaw.Aero.NONE;
            if (t > ticks - 800 && quiet) {
                sum += (b.y - b.groundY) - 70.0D;
                n++;
                bandMin = Math.min(bandMin, (float) (b.y - b.groundY));
                bandMax = Math.max(bandMax, (float) (b.y - b.groundY));
            }
        }
        double meanErr = sum / Math.max(1, n);
        r.ok = n >= 200 && Math.abs(meanErr) < 2.5D && (bandMax - bandMin) < 6.0F;
        r.detail = String.format(Locale.ROOT,
                "安静样本 %d 末段平均偏差 %+.2f 格 高度带 %.1f~%.1f", n, meanErr, bandMin, bandMax);
        return r;
    }

    // ---------------------------------------------------------------- 稳定性复现场景

    /** 坡度翻转计数（带滞回：|坡度|>12° 才算进入一侧，滤掉小幅修正）。 */
    static final class Flip {
        private int sign = 0;
        int count = 0;

        void sample(float bank) {
            int s = bank > 12.0F ? 1 : bank < -12.0F ? -1 : 0;
            if (s != 0) {
                if (this.sign != 0 && s != this.sign) {
                    this.count++;
                }
                this.sign = s;
            }
        }
    }

    /**
     * 复现「离地即交战」：离地瞬间目标就存在（低空慢速目标），验证爬升不被
     * 交战高度环 / 近距速度匹配拖低 —— 修前实测高度被压在 45 格（巡逻是 70）。
     */
    static Result combatClimb(String name, FlightSpec spec) {
        Body b = new Body(spec, 0.0D, 0.0D, 0.0F, 0.0F);
        BotFlightLaw law = new BotFlightLaw(28.0F, 70.0F, 70.0F, 7, 0.0D, 0.0D, 180.0F, 0.0D, 0.0D);
        Result r = new Result();
        r.name = name;
        double tx = 0.0D;
        double ty = 20.0D;
        double tz = -250.0D;
        boolean crashed = false;
        double maxAgl = 0.0D;
        int liftoff = -1;
        Flip flip = new Flip();
        for (int t = 0; t < 1500; t++) {
            // 与实体镜像：只在巡航段交战（BotPilot 同样的门控）
            if (!b.bodyOnGround() && law.phase() == BotFlightLaw.Phase.CRUISE) {
                if (liftoff < 0) {
                    liftoff = t;
                }
                law.engage(tx, ty, tz, 0.0D, 0.0D, -1.6D, 0.0D);
            } else {
                law.disengage();
            }
            tz -= 1.6D;
            step(b, law, spec, null);
            double agl = b.y - b.groundY;
            maxAgl = Math.max(maxAgl, agl);
            if (t > 900) {
                flip.sample(b.bank());
            }
            if (b.bodyOnGround() && t > 200) {
                crashed = true;
                break;
            }
        }
        double endAgl = b.y - b.groundY;
        r.ok = !crashed && maxAgl >= 60.0D && flip.count <= 6;
        r.detail = String.format(Locale.ROOT,
                "巡航段交战@%d 最高离地 %.1f 末态离地 %.1f（巡逻 70） 末段坡度翻转 %d 次/600tick 坠毁=%s",
                liftoff, maxAgl, endAgl, flip.count, crashed);
        return r;
    }

    /** 复现「追击蛇形目标」：目标横移 ±0.25 格/t 蛇形，统计坡度翻转与高度带。 */
    static Result combatJink(String name, FlightSpec spec) {
        Body b = new Body(spec, 70.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        BotFlightLaw law = new BotFlightLaw(28.0F, 70.0F, 70.0F, 5, 0.0D, 0.0D, 180.0F, 70.0D, 0.0D);
        law.forceCruise(0.0D);
        Result r = new Result();
        r.name = name;
        double tx = 0.0D;
        double ty = 110.0D;
        double tz = -300.0D;
        Flip flip = new Flip();
        boolean crashed = false;
        double aglMin = Double.MAX_VALUE;
        double aglMax = -Double.MAX_VALUE;
        for (int t = 0; t < 1400; t++) {
            double vx = 0.25D * Math.sin(t / 23.0D);
            law.engage(tx, ty, tz, vx, 0.0D, -1.8D, 0.0D);
            tx += vx;
            tz -= 1.8D;
            step(b, law, spec, null);
            if (t > 800) {
                flip.sample(b.bank());
                double agl = b.y - b.groundY;
                aglMin = Math.min(aglMin, agl);
                aglMax = Math.max(aglMax, agl);
            }
            if (b.bodyOnGround()) {
                crashed = true;
                break;
            }
        }
        r.ok = !crashed && flip.count <= 12 && (aglMax - aglMin) < 25.0D && aglMin > 40.0D;
        r.detail = String.format(Locale.ROOT,
                "末段坡度翻转 %d 次/600tick 高度带 %.1f~%.1f 坠毁=%s",
                flip.count, aglMin, aglMax, crashed);
        return r;
    }

    /** 复现「持续来袭」：规避被每 tick 刷新 300 tick，统计滚转翻转与掉高。 */
    static Result combatEvadeSustained(String name, FlightSpec spec) {
        Body b = new Body(spec, 150.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        BotFlightLaw law = new BotFlightLaw(28.0F, 70.0F, 150.0F, 11, 0.0D, 0.0D, 180.0F, 150.0D, 0.0D);
        law.forceCruise(0.0D);
        Result r = new Result();
        r.name = name;
        double tx = 0.0D;
        double ty = 160.0D;
        double tz = -600.0D;
        Flip flip = new Flip();
        boolean crashed = false;
        double aglMin = Double.MAX_VALUE;
        for (int t = 0; t < 1000; t++) {
            law.engage(tx, ty, tz, 0.0D, 0.0D, -1.6D, 0.0D);
            tz -= 1.6D;
            if (t >= 300 && t < 600) {
                law.evade();          // 导弹一直咬着：规避被持续刷新
            }
            step(b, law, spec, null);
            if (t >= 300) {
                aglMin = Math.min(aglMin, b.y - b.groundY);
            }
            if (t >= 300 && t < 600) {
                flip.sample(b.bank());
            }
            if (b.bodyOnGround()) {
                crashed = true;
                break;
            }
        }
        r.ok = !crashed && aglMin >= 110.0D && flip.count <= 8;
        r.detail = String.format(Locale.ROOT,
                "规避窗坡度翻转 %d 次/300tick 规避期最低离地 %.1f（起始 150） 坠毁=%s",
                flip.count, aglMin, crashed);
        return r;
    }

    /** 巡逻（无 PVP）走起伏地形：高度跟随 + 高度积分的稳定性回归（只采安静 tick）。 */
    static Result patrolTerrain(String name, FlightSpec spec) {
        Body b = new Body(spec, 70.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        BotFlightLaw law = new BotFlightLaw(28.0F, 70.0F, 70.0F, 5, 0.0D, 0.0D, 180.0F, 70.0D, 0.0D);
        law.forceCruise(0.0D);
        Result r = new Result();
        r.name = name;
        Flip flip = new Flip();
        boolean crashed = false;
        double aglMin = Double.MAX_VALUE;
        double aglMax = -Double.MAX_VALUE;
        float vMin = Float.MAX_VALUE;
        float vMax = -Float.MAX_VALUE;
        int quiet = 0;
        for (int t = 0; t < 2000; t++) {
            b.groundY = 18.0D * Math.sin(b.z / 70.0D) + (b.z < -500.0D ? 25.0D : 0.0D);
            // 预瞄：与 BotPilot 同口径 —— 前方 60 tick 航程处的地表高度
            double za = b.z + b.vel.z * 60.0D;
            b.groundAhead = 18.0D * Math.sin(za / 70.0D) + (za < -500.0D ? 25.0D : 0.0D);
            step(b, law, spec, null);
            boolean calm = law.aero() == BotFlightLaw.Aero.NONE
                    && law.pending() == BotFlightLaw.Aero.NONE;
            if (t > 800 && calm) {
                quiet++;
                flip.sample(b.bank());
                double agl = b.y - b.groundY;
                aglMin = Math.min(aglMin, agl);
                aglMax = Math.max(aglMax, agl);
                vMin = Math.min(vMin, (float) b.vel.length());
                vMax = Math.max(vMax, (float) b.vel.length());
            }
            if (b.bodyOnGround()) {
                crashed = true;
                break;
            }
        }
        r.ok = !crashed && quiet >= 300 && aglMin > 55.0D && (aglMax - aglMin) < 70.0D
                && flip.count <= 6 && (vMax - vMin) < 0.45F;
        r.detail = String.format(Locale.ROOT,
                "安静样本 %d 离地带 %.1f~%.1f 速度 %.2f~%.2f 坡度翻转 %d 次 坠毁=%s",
                quiet, aglMin, aglMax, vMin, vMax, flip.count, crashed);
        return r;
    }

    // ---------------------------------------------------------------- 输出

    /** 逐 tick 轨迹（调试用）：看阶段切换与高度/速度/姿态的收敛过程。 */
    static void trace(FlightSpec spec, int ticks, int every, Wall wall) {
        boolean air = wall != null;
        Body b = air ? new Body(spec, 70.0D, 1.9D, 2.0F, 0.0F) : new Body(spec, 0.0D, 0.0D, 0.0F, 0.0F);
        if (air) {
            b.model.setThrottle(0.30F);
        }
        BotFlightLaw law = new BotFlightLaw(28.0F, 70.0F, 70.0F, air ? 5 : 7,
                0.0D, 0.0D, 180.0F, b.y, 0.0D);
        if (air) {
            law.forceCruise(0.0D);
        }
        System.out.printf(Locale.ROOT, "%5s %-7s %-8s %7s %6s %7s %7s %7s %7s %6s %5s %7s%n",
                "tick", "phase", "aero", "agl", "v", "vy", "pitch", "bank", "alpha", "thr", "gear",
                "ahead");
        for (int t = 0; t < ticks; t++) {
            step(b, law, spec, wall);
            if (t % every == 0) {
                System.out.printf(Locale.ROOT,
                        "%5d %-7s %-8s %7.2f %6.3f %+7.3f %+7.1f %+7.1f %+7.1f %6.2f %5s %7.1f%n",
                        t, law.phase(), law.aero(), b.y - b.groundY, b.vel.length(), b.vel.y,
                        b.pitch(), b.bank(), b.model.angleOfAttackDeg(), b.model.throttle(),
                        b.gearDown ? "down" : "up", S.terrainAhead);
            }
        }
    }

    /** 特技逐 tick 轨迹（调试用）。 */
    static void traceAero(FlightSpec spec, BotFlightLaw.Aero a, int every) {
        Body b = new Body(spec, 150.0D, 1.9D, 2.0F, 0.0F);
        b.model.setThrottle(0.30F);
        BotFlightLaw law = new BotFlightLaw(28.0F, 70.0F, 150.0F, 11, 0.0D, 0.0D, 180.0F, 150.0D, 0.0D);
        law.forceCruise(0.0D);
        for (int t = 0; t < 200; t++) {
            step(b, law, spec, null);
        }
        law.forceAero(a, true, b.heading());
        System.out.printf(Locale.ROOT, "%5s %-8s %7s %6s %7s %7s %7s %7s %6s%n",
                "tick", "aero", "agl", "v", "vy", "pitch", "bank", "alpha", "thr");
        for (int t = 0; t < 700 && law.aero() != BotFlightLaw.Aero.NONE; t++) {
            step(b, law, spec, null);
            if (t % every == 0) {
                System.out.printf(Locale.ROOT,
                        "%5d %-8s %7.2f %6.3f %+7.3f %+7.1f %+7.1f %+7.1f %6.2f%n",
                        t, law.aero(), b.y - b.groundY, b.vel.length(), b.vel.y,
                        b.pitch(), b.bank(), b.model.angleOfAttackDeg(), b.model.throttle());
            }
        }
    }

    static void report(List<Result> rs) {
        int pass = 0;
        for (Result r : rs) {
            System.out.printf(Locale.ROOT, "[%s] %-22s %s%n", r.ok ? "PASS" : "FAIL", r.name, r.detail);
            if (r.ok) {
                pass++;
            }
        }
        System.out.printf(Locale.ROOT, "%n%d / %d PASS%n", pass, rs.size());
    }

    public static void main(String[] args) {
        System.out.println("=== 人机控制律离线验证台（真实 FlightModel + BotFlightLaw）===");
        if (args.length > 0 && args[0].equals("--trace")) {
            FlightSpec spec = args.length > 1 && args[1].equals("f22") ? FlightSpec.F22
                    : args.length > 1 && args[1].equals("f14") ? FlightSpec.F14 : FlightSpec.J20;
            int ticks = args.length > 2 ? Integer.parseInt(args[2]) : 700;
            int every = args.length > 3 ? Integer.parseInt(args[3]) : 10;
            Wall wall = args.length > 5
                    ? new Wall(Double.parseDouble(args[4]), Double.parseDouble(args[5])) : null;
            trace(spec, ticks, every, wall);
            return;
        }
        if (args.length > 0 && args[0].equals("--aero")) {
            FlightSpec spec = args[1].equals("f22") ? FlightSpec.F22
                    : args[1].equals("f14") ? FlightSpec.F14 : FlightSpec.J20;
            BotFlightLaw.Aero a = BotFlightLaw.Aero.valueOf(args[2]);
            int every = args.length > 3 ? Integer.parseInt(args[3]) : 10;
            traceAero(spec, a, every);
            return;
        }
        List<Result> rs = new ArrayList<>();
        rs.add(mission("J-20 全流程", FlightSpec.J20, 4000));
        rs.add(mission("F-22 全流程", FlightSpec.F22, 4000));
        rs.add(mission("F-14 全流程", FlightSpec.F14, 4000));
        for (FlightSpec spec : new FlightSpec[]{FlightSpec.J20, FlightSpec.F22, FlightSpec.F14}) {
            String tag = spec == FlightSpec.J20 ? "J-20" : spec == FlightSpec.F22 ? "F-22" : "F-14";
            rs.add(aero(tag + " 横滚", spec, BotFlightLaw.Aero.ROLL, true));
            rs.add(aero(tag + " 急转弯", spec, BotFlightLaw.Aero.BREAK, true));
            rs.add(aero(tag + " 盘旋", spec, BotFlightLaw.Aero.ORBIT, false));
            rs.add(aero(tag + " 跃升", spec, BotFlightLaw.Aero.ZOOM, true));
            rs.add(aero(tag + " 俯冲", spec, BotFlightLaw.Aero.DIVE, true));
            rs.add(terrain(tag + " 地形回避", spec));
        }
        // PVP 战斗场景（追击收敛 / 规避改出 / 高度稳态积分回归）
        rs.add(combat("J-20 追击咬尾", FlightSpec.J20));
        rs.add(combat("F-22 追击咬尾", FlightSpec.F22));
        rs.add(combatEvade("J-20 规避改出", FlightSpec.J20));
        rs.add(altHold("J-20 高度保持", FlightSpec.J20, 2400));
        // 稳定性复现场景（离地即交战 / 蛇形目标 / 持续规避 / 起伏地形巡逻）
        rs.add(combatClimb("J-20 离地即交战", FlightSpec.J20));
        rs.add(combatJink("J-20 追击蛇形目标", FlightSpec.J20));
        rs.add(combatEvadeSustained("J-20 持续规避", FlightSpec.J20));
        rs.add(patrolTerrain("J-20 起伏地形巡逻", FlightSpec.J20));
        report(rs);
    }
}
