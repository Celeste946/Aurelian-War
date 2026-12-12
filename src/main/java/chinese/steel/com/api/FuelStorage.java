package chinese.steel.com.api;

/**
 * 燃油存储接口：方块实体、物品或未来的载具油箱都可以实现。
 *
 * <p>约定：{@code amount} 单位为 mB（1 个燃油罐 = 1000 mB）。
 * {@code simulate=true} 只试算、不改变状态，供管道/相邻方块预判用。
 */
public interface FuelStorage {

    int getFuel();

    int getCapacity();

    /** 返回实际插入量（0..amount）。 */
    int insertFuel(int amount, boolean simulate);

    /** 返回实际抽出量（0..amount）。 */
    int extractFuel(int amount, boolean simulate);

    default float fuelFraction() {
        int cap = this.getCapacity();
        return cap <= 0 ? 0.0F : (float) this.getFuel() / (float) cap;
    }
}
