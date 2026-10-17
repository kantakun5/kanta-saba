package dev.fugu.potions;

import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.configuration.Configuration;
import org.bukkit.configuration.ConfigurationSection;

/** Reads {@link PotionTuning} from the plugin config. Out-of-range values are handled by the loader. */
final class PotionTuningConfig {
    private PotionTuningConfig() {}

    static PotionTuning load(Configuration config) {
        if (config == null) {
            return PotionTuning.defaults();
        }
        return PotionTuning.load(new BukkitNumbers(config));
    }

    private static final class BukkitNumbers implements PotionTuning.ConfigNumbers {
        private final Configuration config;

        private BukkitNumbers(Configuration config) {
            this.config = config;
        }

        @Override
        public boolean contains(String path) {
            return config.contains(path);
        }

        @Override
        public Double number(String path) {
            if (!config.contains(path)) {
                return null;
            }
            Object raw = config.get(path);
            if (!(raw instanceof Number number)) {
                return null;
            }
            double value = number.doubleValue();
            if (!Double.isFinite(value)) {
                return null;
            }
            return value;
        }

        @Override
        public Map<String, Double> section(String path) {
            ConfigurationSection section = config.getConfigurationSection(path);
            if (section == null) {
                return Map.of();
            }
            LinkedHashMap<String, Double> out = new LinkedHashMap<>();
            for (String key : section.getKeys(false)) {
                Object raw = section.get(key);
                if (raw instanceof Number number && Double.isFinite(number.doubleValue())) {
                    out.put(key, number.doubleValue());
                } else {
                    out.put(key, Double.NaN);
                }
            }
            return Map.copyOf(out);
        }
    }
}
