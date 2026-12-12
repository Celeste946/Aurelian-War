// 离线 harness：验证 RWR 状态机的去抖、解除时机与强度门槛。
//
// 纯逻辑，不依赖 Minecraft —— 与 CameraFollowSolverTest 等同一套做法：
//   javac -encoding UTF-8 -d /tmp/rwr \
//     src/client/java/chinese/steel/com/client/rwr/{RwrContact,RwrLevel,RwrState,RwrTracker}.java \
//     tools/RwrTrackerHarness.java
//   java -cp /tmp/rwr RwrTrackerHarness
//
// 断言的是"时序"而不是"数值好看"：去抖窗口、解除延迟、强度门槛三类
// 一旦被改动（哪怕只是把 20 改成 25），这里会立刻失败。

import chinese.steel.com.client.rwr.RwrContact;
import chinese.steel.com.client.rwr.RwrLevel;
import chinese.steel.com.client.rwr.RwrState;
import chinese.steel.com.client.rwr.RwrTracker;

import java.util.List;

public final class RwrTrackerHarness {

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        strengthLaw();
        dwellSuppressesFlicker();
        holdAndClearTiming();
        clearFiresOnce();
        distanceGatesLock();
        missileOutranksEverything();

        System.out.printf("%n===== %d passed, %d failed =====%n", passed, failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------------------------------------------------------------- 场景

    /** 强度必须是 1/R²，且 120 格为参考点。 */
    private static void strengthLaw() {
        section("1/R² 强度律");
        float s60 = contact(1, RwrContact.Kind.SEARCH, 60, 1.0F).strength();
        float s120 = contact(1, RwrContact.Kind.SEARCH, 120, 1.0F).strength();
        float s240 = contact(1, RwrContact.Kind.SEARCH, 240, 1.0F).strength();

        check("120 格强度 = 1.00", near(s120, 1.00F, 0.01F));
        check("240 格强度 = 0.25（距离翻倍功率降为 1/4）", near(s240, 0.25F, 0.01F));
        check("60 格强度被钳到 1.00", near(s60, 1.00F, 0.01F));
        // 对照：若误用 1/R⁴，240 格应为 0.0625 —— 这条断言防的就是那个错误
        check("240 格不是 1/R⁴ 的 0.0625", Math.abs(s240 - 0.0625F) > 0.1F);
    }

    /** 短于 DWELL_SEARCH 的照射不得报警（扫描波束掠过本机时不该响）。 */
    private static void dwellSuppressesFlicker() {
        section("去抖：3 tick 的掠过不报警");
        RwrTracker tr = new RwrTracker();
        RwrContact c = contact(7, RwrContact.Kind.SEARCH, 100, 1.0F);
        RwrLevel seen = RwrLevel.CLEAR;
        for (int i = 0; i < 3; i++) {
            seen = tr.tick(List.of(c)).level();
        }
        check("3 tick 后仍为 CLEAR", seen == RwrLevel.CLEAR);

        RwrLevel after = RwrLevel.CLEAR;
        for (int i = 0; i < 1; i++) {
            after = tr.tick(List.of(c)).level();
        }
        check("第 4 tick 进入 SEARCH（DWELL_SEARCH=4）", after == RwrLevel.SEARCH);
    }

    /** 单源保持 20 tick + 全局解除延迟 30 tick，合计约 2.5 s。 */
    private static void holdAndClearTiming() {
        section("保持与解除时机");
        RwrTracker tr = new RwrTracker();
        // 240 格：s = 0.25 —— 过得了 TRACK(0.12)、过不了 LOCK(0.40)，正好停在 TRACK
        RwrContact c = contact(3, RwrContact.Kind.TRACK, 240, 1.0F);
        for (int i = 0; i < 20; i++) {
            tr.tick(List.of(c));
        }
        RwrState before = tr.tick(List.of(c));
        check("240 格持续照射时为 TRACK（实测 " + before.level() + "）",
                before.level() == RwrLevel.TRACK);

        int holdTicks = 0;
        RwrLevel lv = RwrLevel.TRACK;
        while (lv != RwrLevel.CLEAR && holdTicks < 400) {
            lv = tr.tick(List.of()).level();   // 照射消失
            holdTicks++;
        }
        check("失去照射后保持约 21 tick 才降为 CLEAR（实测 " + holdTicks + "）",
                holdTicks >= 20 && holdTicks <= 22);

        int toClear = 0;
        boolean cleared = false;
        while (!cleared && toClear < 400) {
            cleared = tr.tick(List.of()).justCleared();
            toClear++;
        }
        check("再过约 30 tick 才判定解除（实测 " + toClear + "）", toClear >= 29 && toClear <= 31);

        int total = holdTicks + toClear;
        check("总延迟约 50 tick ≈ 2.5 s（实测 " + total + "）", total >= 49 && total <= 53);
    }

    /** 解除只播一次：之后继续保持 CLEAR 不得重复触发。 */
    private static void clearFiresOnce() {
        section("解除音不重复");
        RwrTracker tr = new RwrTracker();
        RwrContact c = contact(5, RwrContact.Kind.SEARCH, 100, 1.0F);
        for (int i = 0; i < 10; i++) {
            tr.tick(List.of(c));
        }
        int fired = 0;
        for (int i = 0; i < 300; i++) {
            if (tr.tick(List.of()).justCleared()) {
                fired++;
            }
        }
        check("300 tick 内 justCleared 恰好 1 次（实测 " + fired + "）", fired == 1);
    }

    /** 距离决定能否升到 LOCK：240 格的火控照射不够强，150 格才够。 */
    private static void distanceGatesLock() {
        section("强度门槛：距离决定能否 LOCK");
        // 240 格：s = 0.25 < LOCK_STRENGTH(0.40) → 只能到 TRACK
        RwrTracker far = new RwrTracker();
        RwrLevel farLv = RwrLevel.CLEAR;
        for (int i = 0; i < 60; i++) {
            farLv = far.tick(List.of(contact(9, RwrContact.Kind.TRACK, 240, 1.0F))).level();
        }
        check("240 格火控照射最高只到 TRACK（实测 " + farLv + "）", farLv == RwrLevel.TRACK);

        // 150 格：s = 0.64 ≥ 0.40 → 20 tick 后到 LOCK
        RwrTracker near = new RwrTracker();
        RwrLevel nearLv = RwrLevel.CLEAR;
        for (int i = 0; i < 60; i++) {
            nearLv = near.tick(List.of(contact(9, RwrContact.Kind.TRACK, 150, 1.0F))).level();
        }
        check("150 格火控照射升到 LOCK（实测 " + nearLv + "）", nearLv == RwrLevel.LOCK);
    }

    /** 导弹永远优先：近距离 → LAUNCH，远距离 → 至少 LOCK，绝不被搜索源盖过。 */
    private static void missileOutranksEverything() {
        section("导弹优先级");
        RwrTracker tr = new RwrTracker();
        RwrContact missileNear = contact(11, RwrContact.Kind.MISSILE, 120, 0.55F); // s≈0.55
        RwrContact searchFar = contact(12, RwrContact.Kind.SEARCH, 200, 0.85F);
        RwrLevel lv = RwrLevel.CLEAR;
        for (int i = 0; i < 12; i++) {
            lv = tr.tick(List.of(missileNear, searchFar)).level();
        }
        check("近距离导弹 → LAUNCH（实测 " + lv + "）", lv == RwrLevel.LAUNCH);

        // 远距离导弹（s≈0.20 边缘）不得被降级成 SEARCH
        RwrTracker weak = new RwrTracker();
        RwrContact missileFar = contact(13, RwrContact.Kind.MISSILE, 210, 0.55F);
        RwrLevel weakLv = RwrLevel.CLEAR;
        for (int i = 0; i < 12; i++) {
            weakLv = weak.tick(List.of(missileFar, searchFar)).level();
        }
        check("210 格弱制导信号恰为 LOCK（不被搜索源覆盖，实测 " + weakLv + "）",
                weakLv == RwrLevel.LOCK);
    }

    // ---------------------------------------------------------------- 工具

    private static RwrContact contact(int id, RwrContact.Kind kind, double dist, float sig) {
        return new RwrContact(id, kind, 0.0F, dist, sig);
    }

    private static boolean near(float a, float b, float eps) {
        return Math.abs(a - b) <= eps;
    }

    private static void section(String name) {
        System.out.println("\n-- " + name);
    }

    private static void check(String desc, boolean ok) {
        System.out.printf("   [%s] %s%n", ok ? "PASS" : "FAIL", desc);
        if (ok) {
            passed++;
        } else {
            failed++;
        }
    }

    private RwrTrackerHarness() {
    }
}
