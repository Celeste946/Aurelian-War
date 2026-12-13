package chinese.steel.com.block.entity;

import net.minecraft.resources.ResourceLocation;

/** 供 {@code ServiceRenderer} 读取的客户端可见状态（不直接碰具体方块实体类）。 */
public interface ServiceMachine {

    boolean isClientWorking();

    int clientTargetId();

    ResourceLocation pipeTexture();

    ResourceLocation rotorTexture();
}
