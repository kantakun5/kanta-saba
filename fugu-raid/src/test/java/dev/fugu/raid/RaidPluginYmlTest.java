package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** B-133 C-2: plugin.yml keeps the generation permissions at op. */
final class RaidPluginYmlTest {
    private static YamlConfiguration load() throws Exception {
        try (var stream = RaidPluginYmlTest.class.getResourceAsStream("/plugin.yml")) {
            assertNotNull(stream, "plugin.yml must be on the classpath");
            return YamlConfiguration.loadConfiguration(
                    new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
    }

    @Test
    void generationPermissionsDefaultToOp() throws Exception {
        YamlConfiguration yml = load();
        assertEquals("op", yml.getString("permissions.fugu.raid.use.default"));
        assertEquals("op", yml.getString("permissions.fugu.raid.admin.default"));
    }

    @Test
    void commandItselfDoesNotRelyOnOnePermission() throws Exception {
        YamlConfiguration yml = load();
        // The command must stay reachable so disabled servers can answer every
        // subcommand; RaidCommand checks fugu.raid.admin per subcommand.
        assertNull(yml.getString("commands.raid.permission"));
        assertTrue(yml.getString("commands.raid.usage", "").contains("rebuild"));
        assertFalse(yml.getString("description", "").isBlank());
    }
}
