package dev.fugu.crafting;

import java.util.EnumMap;
import java.util.Map;
import org.bukkit.configuration.file.FileConfiguration;

final class CraftTablesLoader {
    private CraftTablesLoader() {}

    static CraftTables load(FileConfiguration config) {
        if (config == null) {
            return CraftTables.defaults();
        }
        Map<AffixKind, java.util.List<Integer>> percents = new EnumMap<>(AffixKind.class);
        for (AffixKind kind : AffixKind.values()) {
            percents.put(kind, config.getIntegerList("affix-percents." + kind.id()));
        }
        return CraftTables.parse(
                config.getIntegerList("level-thresholds"),
                config.getDoubleList("rarity-weights.level-1"),
                config.getDoubleList("rarity-weights.level-5"),
                config.getInt("slots.common", 1),
                config.getInt("slots.uncommon", 1),
                config.getInt("slots.rare", 1),
                config.getInt("slots.epic", 2),
                config.getInt("slots.legendary", 2),
                config.getDouble("rare-second-slot-chance", 0.5),
                percents,
                config.getInt("defense-max-percent", 20),
                config.getDouble("crit-damage-multiplier", 1.35),
                config.getBoolean("feedback-enabled", true));
    }
}
