package chinese.steel.com.client.track;

import chinese.steel.com.net.RadarContactsPayload;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户端雷达接触缓存（服务端扫描结果的只读副本）。
 *
 * <p>生存期：每次扫描（20 tick）覆盖一次；超过 {@link #STALE_TICKS} 没有新包就清空
 * —— 雷达被摧毁 / 换机 / 断开时，屏幕上不该留着过期目标。
 *
 * <p>这里**不做任何判定**：距离、稳定度都是服务端算好发过来的。客户端只负责
 * 「把点画在正确的位置、按稳定度闪」。
 */
public final class RadarContactStore {

    /** 接触超时（tick）：3 次扫描周期没更新就当失去接触。 */
    public static final int STALE_TICKS = 60;

    public record Contact(int id, double x, double y, double z,
                          int distance, int stability, byte kind) {
    }

    private static final List<Contact> CONTACTS = new ArrayList<>();
    private static int sourceId = -1;
    private static int age = STALE_TICKS;

    public static void onContacts(RadarContactsPayload payload) {
        CONTACTS.clear();
        for (int i = 0; i < payload.count(); i++) {
            CONTACTS.add(new Contact(payload.ids()[i], payload.xs()[i], payload.ys()[i],
                    payload.zs()[i], payload.dists()[i], payload.stabilities()[i],
                    payload.kinds()[i]));
        }
        sourceId = payload.sourceId();
        age = 0;
    }

    /** 每客户端 tick 调用一次。 */
    public static void tick() {
        if (age < STALE_TICKS) {
            age++;
        } else if (!CONTACTS.isEmpty()) {
            CONTACTS.clear();
            sourceId = -1;
        }
    }

    public static List<Contact> all() {
        return CONTACTS;
    }

    public static int sourceId() {
        return sourceId;
    }

    public static boolean isEmpty() {
        return CONTACTS.isEmpty();
    }

    /** 最近一次扫描距今的 tick 数（HUD 用来画扫描脉冲）。 */
    public static int age() {
        return age;
    }

    public static void clear() {
        CONTACTS.clear();
        sourceId = -1;
        age = STALE_TICKS;
    }

    private RadarContactStore() {
    }
}
