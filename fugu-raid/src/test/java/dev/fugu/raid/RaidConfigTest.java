package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** B-133 C-1: raid.enabled wins, legacy enabled is a fallback, faults stay off. */
final class RaidConfigTest {
    private static boolean read(String yaml) throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString(yaml);
        return RaidConfig.readEnabled(config);
    }

    @Test
    void missingKeysStayDisabled() throws Exception {
        assertFalse(read(""));
        assertFalse(read("raid:\n  world: fugu_raid\n"));
    }

    @Test
    void raidEnabledTrueEnables() throws Exception {
        assertTrue(read("raid:\n  enabled: true\n"));
    }

    @Test
    void raidEnabledFalseDisables() throws Exception {
        assertFalse(read("raid:\n  enabled: false\n"));
    }

    @Test
    void legacyEnabledStillWorks() throws Exception {
        assertTrue(read("enabled: true\n"));
        assertFalse(read("enabled: false\n"));
    }

    @Test
    void raidEnabledWinsWhenBothExist() throws Exception {
        assertFalse(read("enabled: true\nraid:\n  enabled: false\n"));
        assertTrue(read("enabled: false\nraid:\n  enabled: true\n"));
    }

    @Test
    void invalidRaidEnabledStaysDisabledAndDoesNotFallBack() throws Exception {
        // Bukkit's YAML loader drops an empty (`enabled:`) value, so only
        // non-null invalid types can be detected; they must win over legacy and
        // stay false. An empty key is loaded as "unset" and may fall back.
        assertFalse(read("enabled: true\nraid:\n  enabled: \"yes\"\n"));
        assertFalse(read("enabled: true\nraid:\n  enabled: 1\n"));
        assertFalse(read("enabled: true\nraid:\n  enabled: [true]\n"));
        assertFalse(read("enabled: true\nraid:\n  enabled: {value: true}\n"));
    }

    @Test
    void invalidLegacyEnabledStaysDisabled() throws Exception {
        assertFalse(read("enabled: \"on\"\n"));
        assertFalse(read("enabled: 1\n"));
        assertFalse(read("enabled:\n"));
    }

    @Test
    void quotedBooleanStringsAreAccepted() throws Exception {
        assertTrue(read("raid:\n  enabled: \"true\"\n"));
        assertFalse(read("raid:\n  enabled: \"false\"\n"));
    }

    @Test
    void newInstallDefaultConfigIsDisabled() throws Exception {
        try (var stream = RaidConfigTest.class.getResourceAsStream("/config.yml")) {
            assertNotNull(stream, "default config.yml must be on the classpath");
            YamlConfiguration yaml =
                    YamlConfiguration.loadConfiguration(
                            new InputStreamReader(stream, StandardCharsets.UTF_8));
            assertFalse(RaidConfig.readEnabled(yaml));
            assertFalse(yaml.getBoolean("raid.enabled", true));
        }
    }
}
