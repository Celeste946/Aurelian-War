package chinese.steel.com.client.render;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.entity.tank.TankMgBulletEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;

/**
 * 12.7mm 并列机枪弹的<b>占位渲染器</b>：弹体视觉由 {@code TankMgBulletFx} 的世界渲染
 * 曳光管线绘制，这里什么都不画。
 *
 * <p>⚠️ 注册本身不可省：1.20.1 的 {@code EntityRenderDispatcher.shouldRender} 对
 * 「没有注册渲染器的实体类型」不做空检查，直接 NPE 崩掉渲染线程
 * （2026-11-14 近防炮实锤）。约定：凡在 {@code IcbmRegistry} 注册的 EntityType，
 * 必须同时在 {@code IcbmClient} 注册一个渲染器，哪怕它是空的。
 */
public class TankMgBulletRenderer extends EntityRenderer<TankMgBulletEntity> {

    public TankMgBulletRenderer(EntityRendererProvider.Context context) {
        super(context);
    }

    @Override
    public void render(TankMgBulletEntity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
    }

    @Override
    public ResourceLocation getTextureLocation(TankMgBulletEntity entity) {
        return IcbmMod.id("textures/entity/ordnance.png");
    }
}
