package chinese.steel.com.block.entity;

import net.minecraft.resources.ResourceLocation;

/** 供 {@code ServiceRenderer} 读取的客户端可见状态（不直接碰具体方块实体类）。 */
public interface ServiceMachine {

    boolean isClientWorking();

    int clientTargetId();

    ResourceLocation pipeTexture();

    ResourceLocation rotorTexture();

    /**
     * 此刻是否正在向飞机输送（开关打开且锁定了目标）。
     *
     * <p>服务管道用它决定要不要播油流动画：只有真的在流才动，关掉开关就静止。
     */
    boolean isFeeding();
}
