package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class DropRecoveryConfigTest {
    @Test
    void defaultsEnabled() {
        DropRecoveryConfig cfg = new DropRecoveryConfig(new YamlConfiguration());
        assertTrue(cfg.enabled());
        assertTrue(cfg.particles());
    }

    @Test
    void readsNestedKeys() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("drop-recovery.enabled", false);
        yaml.set("drop-recovery.particles", false);
        DropRecoveryConfig cfg = new DropRecoveryConfig(yaml);
        assertFalse(cfg.enabled());
        assertFalse(cfg.particles());
    }
}
