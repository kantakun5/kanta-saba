package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class ShopRatesReaderTest {
    @Test
    void readsRatesAndCurrencyFromOwnConfigWithoutServerShop() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("currency-id", "fugu_coin");
        config.set("currency-scale", 2);
        config.set("buy-bps", 12_000);
        config.set("sell-bps", 8_000);
        config.set("oracle-fallback-minor", 100L);
        config.set("enchant-bonus-base", 45);
        config.set("enchant-bonus-cap-major", 2000);

        MinionPriceMath.ShopRates rates = ShopRatesReader.rates(config);
        assertNotNull(rates);
        assertEquals(2, rates.scale());
        assertEquals(12_000, rates.buyBps());
        assertEquals(8_000, rates.sellBps());
        assertEquals(100L, rates.fallbackMinor());
        assertEquals(45, rates.enchantBase());
        assertEquals(2000, rates.enchantCapMajor());
        assertEquals("fugu_coin", ShopRatesReader.currencyId(config, "fallback_coin"));
    }

    @Test
    void usesDefaultsAndRejectsInvalidScale() {
        YamlConfiguration empty = new YamlConfiguration();
        MinionPriceMath.ShopRates defaults = ShopRatesReader.rates(empty);
        assertNotNull(defaults);
        assertEquals(2, defaults.scale());
        assertEquals(8_000, defaults.sellBps());
        assertEquals("fugu_coin", ShopRatesReader.currencyId(empty, ""));

        YamlConfiguration badScale = new YamlConfiguration();
        badScale.set("currency-scale", 10);
        assertNull(ShopRatesReader.rates(badScale));
        assertNull(ShopRatesReader.rates((FileConfiguration) null));
    }
}
