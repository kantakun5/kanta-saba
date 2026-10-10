package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class LureScalingTest {
    @Test
    void timingsDecreaseAsSoftRises() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.lure", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);

        LureScaling.Timings low = LureScaling.timings(cfg, 10);
        LureScaling.Timings high = LureScaling.timings(cfg, 500);
        LureScaling.Timings max = LureScaling.timings(cfg, 2048);

        assertTrue(low.maxWaitSeconds() > high.maxWaitSeconds());
        assertTrue(high.shortenPercent() < max.shortenPercent());
        assertTrue(max.instant());
        assertEquals(100, max.shortenPercent());
    }
}
