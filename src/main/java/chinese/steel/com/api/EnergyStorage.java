package chinese.steel.com.api;

/**
 * 电能存储接口（内部单位 FE，1 个电池 = 10 000 FE）。
 *
 * <p>不依赖 Team Reborn Energy：本项目只需方块之间/物品之间搬运电量，
 * 用最小接口即可，避免为两个方块引入外部 API 依赖。
 */
public interface EnergyStorage {

    int getEnergy();

    int getCapacity();

    int insertEnergy(int amount, boolean simulate);

    int extractEnergy(int amount, boolean simulate);

    default float energyFraction() {
        int cap = this.getCapacity();
        return cap <= 0 ? 0.0F : (float) this.getEnergy() / (float) cap;
    }
}
