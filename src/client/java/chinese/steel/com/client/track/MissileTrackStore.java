package chinese.steel.com.client.track;

import chinese.steel.com.net.IcbmStatusPayload;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 客户端侧的导弹轨迹缓存（状态包 → 可插值的位置/速度 + 轨迹历史）。
 *
 * <p>服务端每 4 tick（5Hz）推一次 {@link IcbmStatusPayload}。新版状态包携带
 * <b>服务端真实速度</b>与飞行 {@code age}，因此这里不再用相邻包的位移差分估速度，
 * 而是直接用 {@code v} 并由速度差估计 {@code a}，做「位置 + 速度 + 加速度」
 * 二阶外推（上限 20 tick）。导弹飞出加载区后即便丢 1~2 个包，跟拍机位也不会
 * 停在半空；{@code age} 差用作 dt，避免服务端 tick 抖动带来速度缩放错误。
 *
 * <p>另存每发导弹的位置历史（最多 512 点，copy-on-write 不可变快照），供
 * 远程战术跟拍视图画已飞过的弹道曲线。网络线程写、渲染线程读，全程并发安全。
 */
public final class MissileTrackStore {

    /** 单个 track 最多保留的历史点（5Hz × 512 ≈ 102 秒，覆盖近/中距全程）。 */
    private static final int MAX_HISTORY = 512;
    /** 二阶外推最多补偿的客户端 tick。 */
    private static final float MAX_EXTRAPOLATE = 20.0F;

    private static final Map<Integer, Track> TRACKS = new ConcurrentHashMap<>();
    private static final Map<Integer, List<Point>> HISTORY = new ConcurrentHashMap<>();

    public static void onStatus(IcbmStatusPayload p) {
        Track prev = TRACKS.get(p.id());
        // copy-on-write：渲染线程拿到的永远是构造完成的不可变快照
        List<Point> next = HISTORY.compute(p.id(), (id, old) -> {
            List<Point> copy = old == null ? new ArrayList<>() : new ArrayList<>(old);
            copy.add(new Point(p.x(), p.y(), p.z(), p.age()));
            if (copy.size() > MAX_HISTORY) {
                copy.subList(0, copy.size() - MAX_HISTORY).clear();
            }
            return Collections.unmodifiableList(copy);
        });
        TRACKS.put(p.id(), new Track(p, prev, next));
    }

    /** 每客户端 tick：累加年龄并清理过期条目。 */
    public static void tick() {
        if (TRACKS.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<Integer, Track>> it = TRACKS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, Track> entry = it.next();
            Track t = entry.getValue();
            t.ticks++;
            boolean expired;
            if (t.phase == IcbmStatusPayload.PHASE_GONE) {
                expired = t.ticks > 40;
            } else if (t.phase == IcbmStatusPayload.PHASE_IMPACT) {
                // 命中收尾：跟拍相机在爆点停留 IMPACT_HOLD=90 tick，轨迹要留够
                // 这段（+余量）供相机/HUD 读最终落点；命中提示已改为聊天栏
                // （IcbmImpactNotifier），不再需要为屏幕横幅保留 7 秒的显示窗口。
                expired = t.ticks > 140;
            } else {
                // 超远飞行可能有网络抖动：给到 5 秒才判定状态断流
                expired = t.ticks > 100;
            }
            if (expired) {
                it.remove();
                HISTORY.remove(entry.getKey());
            }
        }
    }

    public static Track get(int id) {
        return TRACKS.get(id);
    }

    public static List<Track> all() {
        return new ArrayList<>(TRACKS.values());
    }

    /** 该发导弹的位置历史（不可变快照，可能为空但非 null）。 */
    public static List<Point> history(int id) {
        List<Point> h = HISTORY.get(id);
        return h == null ? List.of() : h;
    }

    public static boolean isEmpty() {
        return TRACKS.isEmpty();
    }

    /** 轨迹历史采样点（世界坐标 + 服务端飞行 tick）。 */
    public record Point(float x, float y, float z, int age) {
    }

    /** 一发导弹的最近状态 + 二阶外推参数。 */
    public static final class Track {
        public final int id;
        public final float x;
        public final float y;
        public final float z;
        public final float tx;
        public final float ty;
        public final float tz;
        /** PHASE_IMPACT 时复用为飞行 tick 数。 */
        public final float speed;
        public final float totalRange;
        public final int phase;
        /** 服务端精确速度（格/tick）。 */
        public final float vx;
        public final float vy;
        public final float vz;
        /** 由相邻包速度差估计的加速度（格/tick²），用于二阶外推。 */
        public final float ax;
        public final float ay;
        public final float az;
        /** 服务端飞行 tick。 */
        public final int age;
        /** 位置历史快照（用于远程战术视图画弹道）。 */
        public final List<Point> history;
        /** 距上次状态包经过的客户端 tick。 */
        public int ticks;

        Track(IcbmStatusPayload p, Track prev, List<Point> history) {
            this.id = p.id();
            this.x = p.x();
            this.y = p.y();
            this.z = p.z();
            this.tx = p.tx();
            this.ty = p.ty();
            this.tz = p.tz();
            this.speed = p.speed();
            this.totalRange = p.totalRange();
            this.phase = p.phase();
            this.age = p.age();
            this.history = history == null ? List.of() : history;
            this.vx = p.vx();
            this.vy = p.vy();
            this.vz = p.vz();
            float dt = prev == null ? 4.0F : Math.max(1, p.age() - prev.age);
            this.ax = prev == null ? 0.0F : (p.vx() - prev.vx) / dt;
            this.ay = prev == null ? 0.0F : (p.vy() - prev.vy) / dt;
            this.az = prev == null ? 0.0F : (p.vz() - prev.vz) / dt;
        }

        /** 外推后的位置（二阶，最多 20 tick，避免包丢失时飞出去）。 */
        private float extrapolateTicks(float partial) {
            return Math.min(MAX_EXTRAPOLATE, this.ticks + partial);
        }

        public double ex(double partial) {
            float t = extrapolateTicks((float) partial);
            return this.x + this.vx * t + 0.5D * this.ax * t * t;
        }

        public double ey(double partial) {
            float t = extrapolateTicks((float) partial);
            return this.y + this.vy * t + 0.5D * this.ay * t * t;
        }

        public double ez(double partial) {
            float t = extrapolateTicks((float) partial);
            return this.z + this.vz * t + 0.5D * this.az * t * t;
        }
    }

    private MissileTrackStore() {
    }
}
