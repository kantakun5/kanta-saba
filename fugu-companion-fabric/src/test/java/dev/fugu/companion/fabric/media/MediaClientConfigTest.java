package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MediaClientConfigTest {
    @Test
    void loadOrCreateDefaultsAutoDiscordToFalseAndSavePersistsAtomically(@TempDir Path dir) throws Exception {
        Path cfg = MediaClientConfig.configFile(dir);
        MediaClientConfig.Settings initial = MediaClientConfig.loadOrCreate(cfg);
        assertFalse(initial.autoDiscord());
        assertTrue(initial.autoComplete());

        MediaClientConfig.saveAutoDiscord(cfg, true);
        MediaClientConfig.Settings afterEnable = MediaClientConfig.loadOrCreate(cfg);
        assertTrue(afterEnable.autoDiscord());
        assertTrue(afterEnable.autoComplete());
        assertEquals(initial.gatewayUrl(), afterEnable.gatewayUrl());

        String raw = Files.readString(cfg, StandardCharsets.UTF_8);
        assertTrue(raw.contains("# imageFolders"));
        assertTrue(raw.contains("autoDiscord=true"));
        assertFalse(Files.exists(cfg.resolveSibling(cfg.getFileName() + ".tmp")));

        MediaClientConfig.saveAutoDiscord(cfg, false);
        MediaClientConfig.Settings afterDisable = MediaClientConfig.loadOrCreate(cfg);
        assertFalse(afterDisable.autoDiscord());
    }

    @Test
    void saveAutoDiscordAppendsWhenMissingAndPreservesExistingSettings(@TempDir Path dir) throws Exception {
        Path cfg = MediaClientConfig.configFile(dir);
        Files.createDirectories(cfg.getParent());
        Files.writeString(
                cfg,
                "# custom comment\ngateway=https://media.example.com\nautoComplete=false\ninlineThumbnails=false\n",
                StandardCharsets.UTF_8);

        MediaClientConfig.saveAutoDiscord(cfg, true);
        MediaClientConfig.Settings reloaded = MediaClientConfig.loadOrCreate(cfg);
        assertEquals("https://media.example.com", reloaded.gatewayUrl());
        assertFalse(reloaded.autoComplete());
        assertTrue(reloaded.autoDiscord());

        String raw = Files.readString(cfg, StandardCharsets.UTF_8);
        assertTrue(raw.contains("# custom comment"));
        assertTrue(raw.contains("inlineThumbnails=false"));
        assertTrue(raw.contains("autoDiscord=true"));
    }
}
