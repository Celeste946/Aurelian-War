package chinese.steel.com.client.model;

import chinese.steel.com.IcbmMod;
import chinese.steel.com.block.entity.RamMk49BlockEntity;
import net.minecraft.resources.ResourceLocation;
import software.bernie.geckolib.model.GeoModel;

/**
 * RAM Mk 49 的 GeckoLib 模型绑定。
 *
 * <p>资源路径按 GeckoLib 约定：
 * {@code assets/<modid>/geo/ram_mk49.geo.json}、
 * {@code assets/<modid>/animations/ram_mk49.animation.json}、
 * {@code assets/<modid>/textures/block/ram_mk49.png}。
 */
public class RamMk49Model extends GeoModel<RamMk49BlockEntity> {

    private static final ResourceLocation MODEL = IcbmMod.id("geo/ram_mk49.geo.json");
    private static final ResourceLocation TEXTURE = IcbmMod.id("textures/block/ram_mk49.png");
    private static final ResourceLocation ANIMATION = IcbmMod.id("animations/ram_mk49.animation.json");

    @Override
    public ResourceLocation getModelResource(RamMk49BlockEntity animatable) {
        return MODEL;
    }

    @Override
    public ResourceLocation getTextureResource(RamMk49BlockEntity animatable) {
        return TEXTURE;
    }

    @Override
    public ResourceLocation getAnimationResource(RamMk49BlockEntity animatable) {
        return ANIMATION;
    }
}
