package chinese.steel.com.entity;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * 导弹 / 炸弹的「地形破坏」总开关，按世界持久化。
 *
 * <p>只控制<b>弹体爆炸</b>是否挖坑（以及核爆是否点燃地表），不影响：
 * <ul>
 *   <li>实体伤害、冲击波、击退、粒子与音效 —— 关闭后仍然生效；</li>
 *   <li>载具坠毁爆炸 —— 仍然使用 {@link Level.ExplosionInteraction#NONE}；</li>
 *   <li>原版 TNT / 苦力怕等其他爆炸源。</li>
 * </ul>
 *
 * <p>数据存于主世界 {@code data/chinas_heavy_duty_munition_rules.dat}，
 * 由命令 {@code /icbm terrain on|off} 修改，重启后保留。
 */
public final class MunitionRules extends SavedData {

    private static final String DATA_NAME = "chinas_heavy_duty_munition_rules";
    private static final String TAG_TERRAIN = "terrainDestruction";

    /** 默认开启：与普通航弹原有行为一致。 */
    private boolean terrainDestruction = true;

    public static MunitionRules get(MinecraftServer server) {
        return server.overworld().getDataStorage()
                .computeIfAbsent(MunitionRules::load, MunitionRules::new, DATA_NAME);
    }

    private static MunitionRules load(CompoundTag tag) {
        MunitionRules rules = new MunitionRules();
        // 旧世界没有这个字段时保持默认开启。
        if (tag.contains(TAG_TERRAIN)) {
            rules.terrainDestruction = tag.getBoolean(TAG_TERRAIN);
        }
        return rules;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        tag.putBoolean(TAG_TERRAIN, this.terrainDestruction);
        return tag;
    }

    public boolean terrainDestruction() {
        return this.terrainDestruction;
    }

    public void setTerrainDestruction(boolean value) {
        if (this.terrainDestruction == value) {
            return;
        }
        this.terrainDestruction = value;
        this.setDirty();
    }

    /** 开关开启时挖坑，关闭时只保留伤害与演出。 */
    public Level.ExplosionInteraction explosionInteraction() {
        return this.terrainDestruction
                ? Level.ExplosionInteraction.BLOCK
                : Level.ExplosionInteraction.NONE;
    }
}
