package dev.fugu.minion;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Reads FuguServerShop's config. Does not load server-shop classes. */
final class ShopRatesReader {
    private ShopRatesReader() {}

    static JavaPlugin shop() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguServerShop");
        if (plugin instanceof JavaPlugin shop && shop.isEnabled()) {
            return shop;
        }
        return null;
    }

    static MinionPriceMath.ShopRates rates() {
        JavaPlugin shop = shop();
        if (shop == null) {
            return null;
        }
        return MinionPriceMath.rates(
                shop.getConfig().getInt("currency-scale", 2),
                shop.getConfig().getInt("buy-bps", 12_000),
                shop.getConfig().getInt("sell-bps", 8_000),
                shop.getConfig().getLong("oracle-fallback-minor", 100L),
                shop.getConfig().getInt("enchant-bonus-base", 45),
                shop.getConfig().getInt("enchant-bonus-cap-major", 2000));
    }

    static String currencyId(String fallback) {
        JavaPlugin shop = shop();
        String id = shop == null ? fallback : shop.getConfig().getString("currency-id", fallback);
        if (id == null || id.isBlank()) {
            return fallback == null || fallback.isBlank() ? "fugu_coin" : fallback;
        }
        return id;
    }
}
