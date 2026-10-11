package dev.fugu.playerux;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;

/** Numeric pet-gear knobs. Missing config falls back to the B-069 table. */
public final class PetGearSettings {
    private final double maxReductionPercent;
    private final double weaponDamageFraction;
    private final Map<String, Map<String, Double>> armor;

    public PetGearSettings(
            double maxReductionPercent, double weaponDamageFraction, Map<String, Map<String, Double>> armor) {
        this.maxReductionPercent = maxReductionPercent;
        this.weaponDamageFraction = weaponDamageFraction;
        this.armor = armor;
    }

    public static PetGearSettings defaults() {
        Map<String, Map<String, Double>> armor = new HashMap<>();
        armor.put("leather", row(3, 5, 4));
        armor.put("gold", row(3, 5, 4));
        armor.put("chainmail", row(3, 5, 4));
        armor.put("iron", row(4, 8, 6));
        armor.put("diamond", row(5, 10, 8));
        armor.put("netherite", row(6, 12, 9));
        return new PetGearSettings(27, 0.5, Map.copyOf(armor));
    }

    public static PetGearSettings from(ConfigurationSection section) {
        PetGearSettings base = defaults();
        if (section == null) {
            return base;
        }
        double max = section.getDouble("max-reduction-percent", base.maxReductionPercent());
        double fraction = section.getDouble("weapon-damage-fraction", base.weaponDamageFraction());
        Map<String, Map<String, Double>> armor = new HashMap<>();
        for (Map.Entry<String, Map<String, Double>> entry : base.armor().entrySet()) {
            armor.put(entry.getKey(), new HashMap<>(entry.getValue()));
        }
        ConfigurationSection table = section.getConfigurationSection("armor-reduction-percent");
        if (table != null) {
            for (String material : table.getKeys(false)) {
                ConfigurationSection row = table.getConfigurationSection(material);
                if (row == null) {
                    continue;
                }
                String key = material.toLowerCase(Locale.ROOT);
                Map<String, Double> slots = new HashMap<>(armor.getOrDefault(key, Map.of()));
                for (String slot : List.of("head", "chest", "legs")) {
                    if (row.contains(slot)) {
                        slots.put(slot, row.getDouble(slot));
                    }
                }
                armor.put(key, slots);
            }
        }
        Map<String, Map<String, Double>> frozen = new HashMap<>();
        for (Map.Entry<String, Map<String, Double>> entry : armor.entrySet()) {
            frozen.put(entry.getKey(), Map.copyOf(entry.getValue()));
        }
        return new PetGearSettings(max, fraction, Map.copyOf(frozen));
    }

    private static Map<String, Double> row(double head, double chest, double legs) {
        return Map.of("head", head, "chest", chest, "legs", legs);
    }

    public double maxReductionPercent() {
        return maxReductionPercent;
    }

    public double weaponDamageFraction() {
        return weaponDamageFraction;
    }

    public Map<String, Map<String, Double>> armor() {
        return Collections.unmodifiableMap(armor);
    }

    public double percent(String family, String slot) {
        if (family == null || slot == null) {
            return 0;
        }
        Map<String, Double> row = armor.get(family);
        if (row == null) {
            return 0;
        }
        Double value = row.get(slot);
        return value == null ? 0 : value;
    }
}
