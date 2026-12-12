package chinese.steel.com.block.entity;

/**
 * 菜单 {@code ContainerData} 的统一取数接口。
 *
 * <p>服务端 {@link #data(int)} 读真实字段；客户端读 {@link #setClientData(int, int)}
 * 写入的缓存（由 {@code AbstractContainerMenu#broadcastChanges} 同步）。
 */
public interface MachineData {

    int data(int index);

    void setClientData(int index, int value);

    int dataCount();

    /**
     * 输送开关是否打开（关闭时不做任何飞机保障，管道也不播油流动画）。
     *
     * <p>默认 {@code true}：只有燃油泵 / 供电方块这类「对外保障」的机器才覆盖它；
     * 提炼机这种不外供的机器沿用默认值即可。
     */
    default boolean dispatchEnabled() {
        return true;
    }

    /** 翻转输送开关；只在服务端由 GUI 按钮触发。不外供的机器默认不动。 */
    default void toggleDispatch() {
    }
}
