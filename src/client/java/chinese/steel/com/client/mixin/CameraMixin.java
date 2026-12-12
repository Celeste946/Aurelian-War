package chinese.steel.com.client.mixin;

import chinese.steel.com.client.camera.AircraftCameraConfig;
import chinese.steel.com.client.camera.CockpitDynamics;
import chinese.steel.com.client.camera.CrashShake;
import chinese.steel.com.client.camera.HelicopterCamera;
import chinese.steel.com.client.camera.J20CombatShake;
import chinese.steel.com.client.camera.JetCameraController;
import chinese.steel.com.client.camera.JetCameraFollower;
import chinese.steel.com.client.camera.JetFovController;
import chinese.steel.com.client.camera.OrbitCamera;
import chinese.steel.com.entity.Ah64Entity;
import chinese.steel.com.entity.B2BomberEntity;
import chinese.steel.com.entity.F14Entity;
import chinese.steel.com.entity.J20Entity;
import chinese.steel.com.entity.JetCockpit;
import net.minecraft.client.Camera;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 接管相机位姿：导弹跟拍 + 飞行器驾驶视角 + 载具第三人称距离。
 * （J-20 分支 1:1 复刻自主包 chinese-steel 的 {@code CameraMixin}。）
 *
 * <h2>J-20：两处注入，职责分离</h2>
 * <ul>
 *   <li><b>HEAD —— 朝向</b>：{@link JetCameraFollower} 逐帧把机体姿态<b>增量</b>叠加到
 *       玩家朝向。必须在原版读取 {@code getViewYRot} 之前完成，否则本帧跟随会被
 *       插值吞掉（慢半拍）。逐帧而非逐 tick 是为了消除 20Hz 角度台阶。</li>
 *   <li><b>TAIL —— 位置</b>：第一人称固定座舱机位（{@link J20Entity#cockpitEyePos}）、
 *       第三人称机后跟随机位（{@link JetCameraController#chasePos}）。
 *       放在 TAIL 是因为原版 {@code setup} 内部还会按 {@code getMaxZoom} 移动相机。</li>
 * </ul>
 *
 * <h2>为什么接管位置而不是绝对旋转</h2>
 * 朝向仍走原版「玩家朝向」，而 {@link JetCameraFollower} 只做<b>增量叠加</b>、
 * 从不绝对赋值机头角（除上机/换机的一次性对齐），因此鼠标环视完全保留；
 * 这同时保证了筋斗过顶时机头 yaw 翻转的连续性（绝对制对齐在过顶会瞬间跳 180°）。
 *
 * <h2>为什么判定要用 {@code getRootVehicle()}</h2>
 * 原版 {@code Camera.setup} 收到的实体是 {@code Minecraft.getCameraEntity()}，
 * 而 {@code cameraEntity} 字段<b>从未被赋值为载具</b>，第三人称实际是「绕玩家眼睛」
 * 后移 —— 玩家坐在座舱里，因此画面效果等同于绕载具。
 * 若这里写成 {@code entity instanceof J20Entity}，注入将<b>永远不生效</b>。
 * {@code getRootVehicle()} 对「玩家正驾驶载具」与「实体本身就是载具」都成立。
 */
@Mixin(Camera.class)
public abstract class CameraMixin {

    /**
     * AH-64 第三人称距离（格）：随整机缩放（机身 14.9 长，12 格刚好框住机头与旋翼）。
     * 写死 10 会在放大后变成「贴着机身看」。
     */
    private static final double AH64_CAMERA = 10.0D * Ah64Entity.MODEL_SCALE;
    /** B-2 第三人称距离（格）：翼展 22，16 格才能框住整片机翼。 */
    private static final double B2_CAMERA = 16.0D;
    /**
     * M1A2 第三人称距离（格）：车长 7.45 + 炮管伸出 5.8，10.5 才能框住整车且不插进炮塔。
     * 正面视角同样拉远，否则相机会落在炮管内部。
     */
    private static final double M1A2_CAMERA = 10.5D;
    /** 撞地形时保留的最小距离，避免相机贴脸。 */
    private static final double MIN_CAMERA = 1.5D;
    /** 撞地形时的后撤余量，防止近裁剪面切进方块。 */
    private static final double CLIP_MARGIN = 0.4D;

    @Shadow
    protected abstract void setRotation(float yRot, float xRot);

    @Shadow
    protected abstract void setPosition(double x, double y, double z);

    @Shadow
    public abstract Vec3 getPosition();

    @Shadow
    public abstract float getXRot();

    @Shadow
    public abstract float getYRot();

    @Shadow
    public abstract Vector3f getLookVector();

    @Shadow
    public abstract Vector3f getUpVector();

    /**
     * <b>AH-64 第一人称驾驶视角：逐帧跟随。</b>
     *
     * <p>必须在 HEAD：原版 {@code setup} 紧接着会读取
     * {@code entity.getViewYRot(partialTick)}，而它是 {@code yRotO→yRot} 的插值。
     * 跟随器在 {@link HelicopterCamera#onFrame} 里写回玩家 yaw/pitch 并同步
     * {@code yRotO/xRotO}，所以本帧跟随即刻生效，不会被插值吞掉半拍。
     *
     * <p>原版相机只会「玩家脚底 + 世界竖直眼高」，压机头/压坡度时视点会偏离座舱；
     * 眼位由 TAIL 分支按机体变换链重算，这里只负责朝向增量。
     */
    @Inject(method = "setup", at = @At("HEAD"))
    private void icbm$helicopterFollow(BlockGetter level, Entity entity, boolean detached,
                                       boolean thirdPersonReverse, float partialTick,
                                       CallbackInfo ci) {
        if (!(entity instanceof LocalPlayer player)) {
            return;
        }
        if (!(player.getRootVehicle() instanceof Ah64Entity heli) || heli.isRemoved()) {
            return;
        }
        if (heli.getControllingPassenger() != player) {
            return;
        }
        HelicopterCamera.onFrame(player, heli, partialTick, !detached);
    }

    /**
     * <b>J-20 第一人称座舱：逐帧朝向跟随</b>（{@link JetCameraFollower}）。
     *
     * <p>与 AH-64 分支同机制（姿态增量 + 鼠标自由环视保留），姿态源为四元数。
     * 唯一的相机控制权仲裁也在这里：导弹跟拍激活时一律不碰玩家朝向。
     */
    @Inject(method = "setup", at = @At("HEAD"))
    private void icbm$j20CockpitFollow(BlockGetter level, Entity entity, boolean detached,
                                       boolean thirdPersonReverse, float partialTick,
                                       CallbackInfo ci) {
        if (!(entity instanceof LocalPlayer player)) {
            return;
        }
        // ⛔ 不要写 `instanceof LivingEntity`：F-14 是纯 Entity，那样会把它的
        //    逐帧跟随整条链静默排除（视角不跟机头 ⇒ 转向时机体从画面中心滑出去）。
        //    驾驶身份一律由 JetCockpit 端口 + Entity#getControllingPassenger() 判定。
        Entity vehicle = player.getRootVehicle();
        JetCockpit jet = JetCockpit.pilotedBy(vehicle, player);
        if (jet == null) {
            return;
        }
        JetCameraFollower.onFrame(player, vehicle, jet, partialTick, !detached);
    }

    @Inject(method = "setup", at = @At("TAIL"))
    private void icbm$vehicleCamera(BlockGetter level, Entity entity, boolean detached,
                                    boolean thirdPersonReverse, float partialTick, CallbackInfo ci) {
        // ---- AH-64 第一人称：逐帧座舱眼位（含姿态 + 动态平滑）----
        // 放在第三人称距离之前：第一人称的 cameraDistance() 返回 0，若放在后面
        // 会先 return，座舱眼位永远不生效。
        if (!detached && entity instanceof LocalPlayer player
                && player.getRootVehicle() instanceof Ah64Entity heli
                && !heli.isRemoved()
                && heli.getControllingPassenger() == player) {
            Vec3 eye = HelicopterCamera.eyePosition(heli, player, partialTick);
            this.setPosition(eye.x, eye.y, eye.z);
            return;
        }

        if (!detached && entity instanceof LocalPlayer player
                && player.getVehicle() instanceof chinese.steel.com.entity.tank.M1A2Entity tank
                && !tank.isRemoved()
                && tank.getControllingPassenger() == player) {
            // ---- M1A2 第一人称：炮管机位（炮管前段上方），不再用坐在车内的眼位 ----
            // 朝向仍是玩家视线（鼠标环视 / 瞄准），只接管位置 —— 与 AH-64 同一约定。
            Vec3 eye = tank.barrelCameraPosition(partialTick);
            this.setPosition(eye.x, eye.y, eye.z);
            return;
        }

        // ---- 喷气机（J-20 / F-14）：第一人称固定座舱机位 / 第三人称机后随机位 ----
        // 相机实体在极端时点可能为空（进世界首帧 / 重生）；此时保持原版机位。
        if (entity == null) {
            return;
        }
        // 只接管<b>驾驶员</b>（J-20 / F-14 主驾驶位）的机位。
        // F-14 双座化后，后座 RIO 必须落到原版乘客相机（在自己座位上、可自由视角）——
        // 若仍按「乘客也归座舱」处理，RIO 的相机会被强行拉到<b>前座眼位</b>，
        // 表现为「坐在后座却从机头看出去」。与 AH-64 武器官同一条路径。
        Entity rootVehicle = entity.getRootVehicle();
        JetCockpit jet = JetCockpit.pilotedBy(rootVehicle, entity);
        if (jet != null) {
            // ---- 环绕观察（按住自由视角键）：相机脱离座舱绕飞机 360° ----
            // 必须在座舱机位分支之前：环绕期间相机既不在座舱、也不在机后追击，
            // 位置与朝向都由 OrbitCamera 给出（含进出过渡插值）。
            if (!detached && OrbitCamera.isEngaged() && entity instanceof LocalPlayer pilot) {
                OrbitCamera.Pose pose = OrbitCamera.pose(
                        rootVehicle, jet, partialTick, level, pilot);
                this.setPosition(pose.x(), pose.y(), pose.z());
                this.setRotation(pose.yaw(), pose.pitch());
                return;
            }
            if (!detached) {
                // 固定座舱机位（开关关闭则保持原版眼位）。
                // 位置侧与姿态侧同源：都取 orientationAt(partialTick) + xo→x 插值。
                if (AircraftCameraConfig.cockpitRollView()) {
                    Vec3 eye = jet.cockpitEyePos(partialTick);
                    // 座舱动态只叠位置：俯仰/滚转/过载/失速/接地抖振，不改朝向，
                    // 因此准星与武器出膛方向不受影响。
                    Vec3 dyn = CockpitDynamics.offset();
                    if (dyn.lengthSqr() > 1.0E-10D) {
                        eye = eye.add(dyn);
                    }
                    this.setPosition(eye.x, eye.y, eye.z);
                }

                // ---- 第一人称环视：纯渲染相机偏移（2026-12-06）----
                // 偏移只叠加到**相机朝向**，绝不写玩家视角角：玩家视角角是客户端
                // 上报的瞄准角（in.aimYaw/aimPitch），旧实现把环视写进去会让
                // aim·up / aim·right / aimYawErr 在机体旋转下恒定 ⇒ 杆量永不收敛
                // ⇒ 飞机持续自转/自俯仰。这里 setRotation 会一并刷新
                // rotation/forwards/up/left（1.20.1 Camera.setRotation 已核对），
                // 因此本方法后面的 G 力下沉与后坐偏移仍读到正确方向。
                if (AircraftCameraConfig.fpAimLockToNose()) {
                    float lookYaw = JetCameraFollower.lookYaw();
                    float lookPitch = JetCameraFollower.lookPitch();
                    if (lookYaw != 0.0F || lookPitch != 0.0F) {
                        this.setRotation(
                                Mth.wrapDegrees(this.getYRot() + lookYaw),
                                Mth.clamp(this.getXRot() + lookPitch, -90.0F, 90.0F));
                    }
                }
            } else {
                // 机位几何（ywzj 对齐）：锚点悬在机身上方只随航向，相机沿视线后撤；
                // 距离随视线俯仰自适应、右键缩放平滑拉近（见 JetCameraController）。
                Vec3 pos = JetCameraController.chasePos(rootVehicle, jet, partialTick,
                        thirdPersonReverse, level, toVec3(this.getLookVector()),
                        this.getXRot());
                this.setPosition(pos.x, pos.y, pos.z);
            }

            // ---- 过载镜头下沉：沿相机「下」方向轻推，模拟身体被压向座椅 ----
            // 只改位置、不改朝向；gExcess 已在 JetFovController 内平滑（τ=0.30s），
            // 因此拉杆进入/改出都不会让镜头跳变。
            if (AircraftCameraConfig.gForceEffect()) {
                float excess = JetFovController.SHARED.gExcess();
                if (excess > 0.01F) {
                    Vector3f up = this.getUpVector();
                    Vec3 base = this.getPosition();
                    double drop = JetFovController.G_DROP * excess;
                    this.setPosition(base.x - up.x * drop,
                            base.y - up.y * drop, base.z - up.z * drop);
                }
            }

            // ---- 发射后坐：只动相机位置，不动 yaw/pitch（弹道仍严格沿视线）----
            Vec3 recoil = J20CombatShake.cameraOffset(
                    toVec3(this.getLookVector()), toVec3(this.getUpVector()),
                    detached ? 0.55F : 1.0F);
            if (recoil.lengthSqr() > 1.0E-9D) {
                Vec3 base = this.getPosition();
                this.setPosition(base.x + recoil.x, base.y + recoil.y, base.z + recoil.z);
            }
            return;
        }

        double want = cameraDistance(entity, detached, thirdPersonReverse);
        if (want <= 0.0D) {
            return;
        }
        Vec3 eye = entity.getEyePosition(partialTick);
        // setup 已把相机摆在正后方 4 格，这个偏移方向（含俯仰）就是要用的机位方向
        Vec3 back = this.getPosition().subtract(eye);
        if (back.lengthSqr() < 1.0E-4D) {
            return;
        }
        Vec3 dir = back.normalize();
        Vec3 target = eye.add(dir.scale(want));
        BlockHitResult hit = level.clip(new ClipContext(eye, target,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, entity));
        if (hit.getType() == HitResult.Type.MISS) {
            this.setPosition(target.x, target.y, target.z);
        } else {
            double dist = Math.max(MIN_CAMERA, eye.distanceTo(hit.getLocation()) - CLIP_MARGIN);
            Vec3 safe = eye.add(dir.scale(dist));
            this.setPosition(safe.x, safe.y, safe.z);
        }
    }

    /**
     * <b>坠毁镜头震动</b>：对所有相机模式生效（驾驶 / 步行 / 第一 / 第三人称）。
     *
     * <p>与开火抖动同一条纪律：只叠加相机<b>位置</b>，不改 yaw/pitch ——
     * 视线方向同时是瞄准基准，改朝向会让弹道与锁定基准跟着晃。
     * 必须放在 TAIL：原版 {@code setup} 内部还会按 {@code getMaxZoom} 移动相机，
     * 提前偏移会被覆盖掉。
     */
    @Inject(method = "setup", at = @At("TAIL"))
    private void icbm$crashShake(BlockGetter level, Entity entity, boolean detached,
                                 boolean thirdPersonReverse, float partialTick,
                                 CallbackInfo ci) {
        if (!CrashShake.active()) {
            return;
        }
        CrashShake.beginFrame();
        Vec3 off = CrashShake.offset(toVec3(this.getLookVector()), toVec3(this.getUpVector()),
                detached ? 0.6F : 1.0F);
        if (off.lengthSqr() > 1.0E-9D) {
            Vec3 base = this.getPosition();
            this.setPosition(base.x + off.x, base.y + off.y, base.z + off.z);
        }
    }

    /** JOML 向量 → {@link Vec3}（1.20.1 的 {@code Vec3} 不可变）。 */
    private static Vec3 toVec3(Vector3f v) {
        return new Vec3(v.x, v.y, v.z);
    }

    /** 当前驾驶载具所需的第三人称距离；不在载具上 / 第一人称 / 正视视角返回 0（保持原版）。 */
    private static double cameraDistance(Entity entity, boolean detached, boolean reverse) {
        if (!detached || !(entity instanceof Player player)) {
            return 0.0D;
        }
        // M1A2：正 / 反两种第三人称都拉开距离（近距 4 格会插进炮塔或炮管）
        if (player.getVehicle() instanceof chinese.steel.com.entity.tank.M1A2Entity) {
            return M1A2_CAMERA;
        }
        if (reverse) {
            return 0.0D;
        }
        if (player.getVehicle() instanceof Ah64Entity) {
            return AH64_CAMERA;
        }
        if (player.getVehicle() instanceof B2BomberEntity) {
            return B2_CAMERA;
        }
        // 喷气机（J-20 / F-14）的第三人称由 JetCameraController 接管
        // （随机体姿态而非视线），不在此列。
        return 0.0D;
    }
}
