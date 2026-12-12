package chinese.steel.com.entity;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

/**
 * 武器系统「可瞄准目标」的唯一真源，服务端锁定复核、自动截获、客户端索敌、RAM / 近防炮的敌我判定全部走这里。
 *
 * 本项目有三条互不继承的航空器血缘：
 * - {@link AbstractAircraftEntity}：AH-64 / B-2（以及地面载具的另一条线）；
 * - {@link J20Entity} / {@link F14Entity} / {@link F22Entity}：直接继承 {@code Entity}，不是 {@code AbstractAircraftEntity} 的子类。
 *
 * 于是「可打目标」这件事被手抄了五份（J-20 / F-14 / F-22 / AH-64 / RAM），每加一个机型就漏一份：
 * - 2026-11-15：F-14 的清单漏了 J-20 → 「锁了却打不到」；
 * - 2026-11-28：RAM 的 {@code isEnemy} 漏了 J-20 / F-14；
 * - 2026-12-11：J-20 的清单漏了 F-22 / F-14，客户端能锁（它的清单是全的），服务端复核判非法 → 锁被清零 → 导弹 targetId=-1 → 直飞不追、也不打。本次把五处全部改成调用本类，杜绝下
 * 一次「加机型漏一份」。
 *
 * 残骸为什么不是合法目标
 * 击毁后机体仍存活 15~30 s（{@code WreckFx}），但 {@code setInvulnerable(true)} 且 {@code isWrecked} 分支让 {@code hurt} 直接返回 false。若还把残骸算作目标，会出现「HUD 锁得
 * 上、导弹追着烧焦的壳飞、炸了不掉血」的假目标，那正是「导弹无法打击」的另一半。这里统一排除。
 */
public final class CombatTargets {

    private CombatTargets() {
    }

    /**
     * 本模组的载具类目标：五型飞机 + 地面载具 + 洲际导弹。
     *
     * 纯类型判断，不含残骸/存活状态，供 RAM 这类「只打载具」的武器做二级过滤。
     */
    public static boolean isVehicle(Entity e) {
        return e instanceof AbstractAircraftEntity
                || e instanceof J20Entity
                || e instanceof F14Entity
                || e instanceof F22Entity
                || e instanceof TelLauncherEntity
                || e instanceof Type1130Entity
                || e instanceof chinese.steel.com.entity.tank.M1A2Entity
                || e instanceof IcbmMissileEntity;
    }

    /**
     * 通用可瞄准判据（载具 + 活体），并排除自机、射手、自家乘员、各类弹药与残骸。
     * @param e 待判定实体
     * @param self 武器搭载者（飞机 / 炮塔 / 发射器）
     * @param shooter 射手（可为 null：自动武器没有具体射手）
     */
    public static boolean isValid(Entity e, Entity self, @Nullable Entity shooter) {
        if (e == null || e == self || e == shooter || e.isRemoved() || !e.isAlive()) {
            return false;
        }
        if (e.getVehicle() == self) {
            return false;   // 本机乘员
        }
        // 各类弹药不是目标（它们自己会结算）
        if (e instanceof AircraftMissileEntity || e instanceof AircraftRocketEntity
                || e instanceof GravityBombEntity || e instanceof F14GunBulletEntity
                || e instanceof CiwsBulletEntity) {
            return false;
        }
        // 残骸：无敌且不掉血，锁上去就是假目标
        if (WreckFx.isWrecked(e)) {
            return false;
        }
        return isVehicle(e) || e instanceof LivingEntity;
    }
}
