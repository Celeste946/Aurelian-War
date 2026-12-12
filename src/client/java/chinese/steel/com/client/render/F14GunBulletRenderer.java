package chinese.steel.com.client.render;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.entity.F14GunBulletEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;

/**
 * F-14 机炮弹的<b>占位渲染器</b>：弹体视觉完全由 {@code F14GunBulletFx} 的
 * 世界渲染曳光管线绘制，这里什么都不画。
 *
 * <p>⚠️ 注册本身不可省：1.20.1 的 {@code EntityRenderDispatcher.shouldRender}
 * 对「没有注册渲染器的实体类型」不做空检查，直接 NPE 崩掉渲染线程
 * （近防炮同款教训）。约定：{@code IcbmRegistry} 里注册的每个 EntityType，
 * 必须同时在 {@code IcbmClient} 注册渲染器。
 */
public class F14GunBulletRenderer extends EntityRenderer<F14GunBulletEntity> {

    public F14GunBulletRenderer(EntityRendererProvider.Context context) {
        super(context);
    }

    @Override
    public void render(F14GunBulletEntity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
    }

    @Override
    public ResourceLocation getTextureLocation(F14GunBulletEntity entity) {
        return IcbmMod.id("textures/entity/ordnance.png");
    }
}
