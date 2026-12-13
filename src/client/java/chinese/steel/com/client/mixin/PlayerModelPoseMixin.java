package chinese.steel.com.client.mixin;

import chinese.steel.com.client.Mh60RopePose;
import chinese.steel.com.entity.ParachuteEntity;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 伞降时的玩家手臂姿势：双臂上举抓住伞绳。
 *
 * 原版玩家模型的手臂是单段 12 px 刚性段（没有肘关节），握位只能由 {@code xRot} 决定手端高度与前伸距离。取 {@code xRot = −2.36 rad} 时：
 *
 *   handY = 1.375 − 0.75·cos(2.36) ≈ 1.90
 *   handZ = 0.75·sin(2.36)          ≈ 0.53
 *
 * 配合 {@code ParachuteEntity.HANG_OFFSET_Y = 1.45}，手端正好落在挂点与伞沿之间的伞绳段内，第三人称看起来就是「抓着伞绳」而不是「伞扣在头上」。
 *
 * {@code PlayerModel.setupAnim} 会在 {@code super.setupAnim} 之后再处理潜行/骑乘等姿势。注入在 PlayerModel 的 TAIL 才能保证这是最后一次写手臂角度，不会被原版后续逻辑覆盖。
 *
 * 第一人称不受影响：原版第一人称用的是独立的模型实例（{@code ItemInHandRenderer}），本 mixin 只改变第三人称 / F5 看到的全身姿势。
 */
@Mixin(PlayerModel.class)
public abstract class PlayerModelPoseMixin {

    /** 上举抓线：手端约 y=1.90、前 0.53 格。 */
    private static final float GRIP_ARM_X_ROT = -2.36F;
    private static final float GRIP_ARM_Y_ROT = 0.10F;
    private static final float GRIP_ARM_Z_ROT = 0.18F;

    /**
     * 抓绳（MH-60M 索降）：双臂前上举，手端约 y=1.65、前 0.70 格。
     *
     * 下滑者被摆在绳索外侧 0.6 格处并面向机体，绳在胸前；手端略过绳 0.1 格，第三人称看就是「双手抓着绳」。
     */
    private static final float ROPE_ARM_X_ROT = -1.95F;
    private static final float ROPE_ARM_Y_ROT = 0.22F;
    private static final float ROPE_ARM_Z_ROT = 0.10F;

    @Inject(method = "setupAnim", at = @At("TAIL"))
    private void icbm$parachuteGrip(LivingEntity entity, float limbSwing, float limbSwingAmount,
                                    float ageInTicks, float netHeadYaw, float headPitch,
                                    CallbackInfo ci) {
        if (!(entity instanceof Player player)) {
            return;
        }
        if (player.isUsingItem() || player.isSwimming() || player.isPassenger()) {
            return;
        }
        boolean rope = Mh60RopePose.isOnRope(player);
        if (!rope && !ParachuteEntity.isDeployed(player)) {
            return;
        }
        PlayerModel<?> self = (PlayerModel<?>) (Object) this;
        if (rope) {
            self.rightArm.xRot = ROPE_ARM_X_ROT;
            self.rightArm.yRot = -ROPE_ARM_Y_ROT;
            self.rightArm.zRot = ROPE_ARM_Z_ROT;
            self.leftArm.xRot = ROPE_ARM_X_ROT;
            self.leftArm.yRot = ROPE_ARM_Y_ROT;
            self.leftArm.zRot = -ROPE_ARM_Z_ROT;
        } else {
            self.rightArm.xRot = GRIP_ARM_X_ROT;
            self.rightArm.yRot = -GRIP_ARM_Y_ROT;
            self.rightArm.zRot = GRIP_ARM_Z_ROT;
            self.leftArm.xRot = GRIP_ARM_X_ROT;
            self.leftArm.yRot = GRIP_ARM_Y_ROT;
            self.leftArm.zRot = -GRIP_ARM_Z_ROT;
        }
        // 皮肤第二层（袖子）是独立的 ModelPart：原版在 setupAnim 前半段把袖子
        // 从手臂 copyFrom 一次，本 mixin 在 TAIL 改手臂，袖子不会自动跟随，
        // 游戏内表现为「皮肤手臂举起来了，但肩膀外侧的袖子仍然垂着」。
        // 必须在这里重新同步一次（与原版 vanilla 的 copyFrom 同款做法）。
        self.rightSleeve.copyFrom(self.rightArm);
        self.leftSleeve.copyFrom(self.leftArm);
    }
}
