package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShopYamlFileTest {
    @TempDir Path temp;

    @Test
    void writeKeepsOneGenerationBackupAndRemovesTempFile() throws Exception {
        Path main = temp.resolve("shops.yml");
        Path backup = temp.resolve("shops.yml.bak");

        YamlConfiguration first = new YamlConfiguration();
        first.set("shops.first.ownerId", "11111111-1111-1111-1111-111111111111");
        ShopYamlFile.write(main.toFile(), backup.toFile(), first);
        assertTrue(Files.isRegularFile(main));
        assertFalse(Files.exists(backup));

        YamlConfiguration second = new YamlConfiguration();
        second.set("shops.second.ownerId", "22222222-2222-2222-2222-222222222222");
        ShopYamlFile.write(main.toFile(), backup.toFile(), second);

        assertFalse(Files.exists(temp.resolve("shops.yml.tmp")));
        assertTrue(Files.isRegularFile(backup));
        assertEquals(
                "11111111-1111-1111-1111-111111111111",
                ShopYamlFile.read(backup.toFile()).getString("shops.first.ownerId"));
        assertEquals(
                "22222222-2222-2222-2222-222222222222",
                ShopYamlFile.read(main.toFile()).getString("shops.second.ownerId"));
        assertTrue(
                Files.readString(main, StandardCharsets.UTF_8)
                        .contains("22222222-2222-2222-2222-222222222222"));
    }

    @Test
    void readThrowsInvalidConfigurationExceptionOnSyntaxError() throws Exception {
        Path broken = temp.resolve("shops.yml");
        Files.writeString(broken, "shops:\n  bad: [unclosed\n", StandardCharsets.UTF_8);

        assertThrows(
                InvalidConfigurationException.class,
                () -> ShopYamlFile.read(broken.toFile()));
    }
}
