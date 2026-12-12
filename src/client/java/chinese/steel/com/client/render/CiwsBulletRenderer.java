package chinese.steel.com.client.render;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.entity.CiwsBulletEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;

/**
 * 近防炮实体弹的占位渲染器：弹体视觉完全由 {@code CiwsBulletFx} 的世界渲染曳光管线绘制（顶点色光条 + 炮口焰），这里什么都不画。
 *
 * 但注册本身不可省：1.20.1 的 {@code EntityRenderDispatcher.shouldRender} 对「没有注册渲染器的实体类型」不做空检查，直接 NPE 崩掉渲染线程。约定：凡在 {@code IcbmRegistry} 注册
 * 的 EntityType，必须同时在 {@code IcbmClient} 注册一个渲染器，哪怕它是空的。
 */
public class CiwsBulletRenderer extends EntityRenderer<CiwsBulletEntity> {

    public CiwsBulletRenderer(EntityRendererProvider.Context context) {
        super(context);
    }

    /** 无几何：曳光 / 炮口焰 / 弹着特效分别在 CiwsBulletFx 与服务端粒子里。 */
    @Override
    public void render(CiwsBulletEntity entity, float entityYaw, float partialTicks,
                       PoseStack pose, MultiBufferSource buffers, int packedLight) {
    }

    /** 永远不会被采样（render 为空），返回任意有效贴图占位。 */
    @Override
    public ResourceLocation getTextureLocation(CiwsBulletEntity entity) {
        return IcbmMod.id("textures/entity/ordnance.png");
    }
}
