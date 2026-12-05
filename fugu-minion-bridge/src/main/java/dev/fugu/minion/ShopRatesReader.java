package dev.fugu.minion;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/** Reads minion sell rates and currency id from this plugin's own configuration. */
final class ShopRatesReader {
    private ShopRatesReader() {}

    static MinionPriceMath.ShopRates rates(JavaPlugin plugin) {
        return plugin == null ? null : rates(plugin.getConfig());
    }

    static MinionPriceMath.ShopRates rates(FileConfiguration config) {
        if (config == null) {
            return null;
        }
        return MinionPriceMath.rates(
                config.getInt("currency-scale", 2),
                config.getInt("buy-bps", 12_000),
                config.getInt("sell-bps", 8_000),
                config.getLong("oracle-fallback-minor", 100L),
                config.getInt("enchant-bonus-base", 45),
                config.getInt("enchant-bonus-cap-major", 2000));
    }

    static String currencyId(JavaPlugin plugin, String fallback) {
        return currencyId(plugin == null ? null : plugin.getConfig(), fallback);
    }

    static String currencyId(FileConfiguration config, String fallback) {
        String id = config == null ? fallback : config.getString("currency-id", fallback);
        if (id == null || id.isBlank()) {
            return fallback == null || fallback.isBlank() ? "fugu_coin" : fallback;
        }
        return id;
    }
}
